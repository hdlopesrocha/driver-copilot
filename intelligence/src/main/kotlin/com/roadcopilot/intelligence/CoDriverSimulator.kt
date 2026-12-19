package com.roadcopilot.intelligence

import com.roadcopilot.copilot.AnnouncementCategory
import com.roadcopilot.copilot.AnnouncementPriority
import com.roadcopilot.copilot.AnnouncementScheduler
import com.roadcopilot.copilot.AnnouncementStage
import com.roadcopilot.copilot.COPILOT_MOVING_SPEED_MPS
import com.roadcopilot.copilot.CopilotEngine
import com.roadcopilot.copilot.CopilotVehicleState
import com.roadcopilot.copilot.SpeechValidationContext
import com.roadcopilot.copilot.isRouteGuidanceSpeech
import com.roadcopilot.copilot.toNavigationEvents
import com.roadcopilot.copilot.toRouteSteps
import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.gear.ConservativeSpeedAdvisory
import com.roadcopilot.geo.LocationFix
import com.roadcopilot.navigation.NavigationPipeline
import com.roadcopilot.navigation.NavigationState
import com.roadcopilot.profile.DrivingProfile
import com.roadcopilot.profile.DrivingProfileEngine
import com.roadcopilot.profile.ProfileType
import com.roadcopilot.road.RouteAnalysis
import com.roadcopilot.road.RouteCurve
import com.roadcopilot.vehicle.VehicleConfig
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class CoDriverSimulatorConfig(
    val startOffsetMeters: Double = 0.0,
    val initialSpeedKmh: Double = 40.0,
    val cruiseSpeedKmh: Double = 70.0,
    val curveSpeedFactor: Double = 1.0,
    val dtSeconds: Double = 1.0,
    val maxDurationSeconds: Double = 7_200.0,
    val startTimestampMillis: Long = 1_000L,
    val reactionSeconds: Double = 0.8,
)

data class SimulatedSample(
    val timestampMillis: Long,
    val progressMeters: Double,
    val speedKmh: Double,
    val targetSpeedKmh: Double,
    val rpm: Double,
    val gear: Int,
    val longitudinalAccelMps2: Double,
    val lateralAccelMps2: Double,
    val throttlePercent: Double,
    val brakePercent: Double,
    val engineLoadPercent: Double,
    val speedLimitKmh: Double?,
    val curveAdvisoryKmh: Double?,
    val upcomingCurveId: String?,
    val insideCurveId: String?,
    val roadName: String?,
    val elevationMeters: Double?,
)

data class SimulationAnnouncement(
    val timestampMillis: Long,
    val progressMeters: Double,
    val category: AnnouncementCategory,
    val priority: AnnouncementPriority,
    val stage: AnnouncementStage,
    val targetType: String,
    val targetId: String?,
    val text: String,
    val mustBeSpoken: Boolean,
    val curveId: String? = null,
    val hazardId: String? = null,
)

data class SimulatorEvent(
    val timestampMillis: Long,
    val progressMeters: Double,
    val type: String, // HARD_BRAKING, SPEED_LIMIT_EXCEEDED, ...
    val severity: String,
    val labelPt: String,
    val labelEn: String,
    val value: Double,
)

data class SimulationStats(
    val durationSeconds: Double,
    val distanceMeters: Double,
    val topSpeedKmh: Double,
    val averageSpeedKmh: Double,
    val maxLateralAccelMps2: Double,
    val maxRpm: Double,
    val gearShifts: Int,
    val hardBrakingEvents: Int,
    val curveAnnouncements: Int,
    val hazardAnnouncements: Int,
    val maneuverAnnouncements: Int,
    val totalAnnouncements: Int,
    val curveCount: Int,
    val allCurvesAnnounced: Boolean,
)

data class SimulationResult(
    val tripId: String,
    val samples: List<SimulatedSample>,
    val announcements: List<SimulationAnnouncement>,
    val events: List<SimulatorEvent>,
    val replay: TripReplay,
    val stats: SimulationStats,
)

/**
 * Co-driver Simulator: drives a virtual vehicle along an analysed route using a deterministic,
 * conservative speed controller (respects mapped speed limits, slows for curves using the
 * conservative radius-based advisory and profile factor, anticipates with braking distance).
 * It feeds the real [CopilotEngine] with simulated vehicle states and records every queued
 * announcement, producing a replayable 3D preview and statistics for validating co-driver timing
 * without any real vehicle, GPS or OBD connection. Simulated data is always kept separate and is
 * never presented as real telemetry.
 */
class CoDriverSimulatorEngine {

    fun defaultAcceleration(profile: DrivingProfile): Double = when (profile.profileType) {
        ProfileType.DEFENSIVE -> 1.1
        ProfileType.SMOOTH -> 1.2
        ProfileType.DYNAMIC -> 2.2
        else -> 1.5
    }

    fun curveFactor(profile: DrivingProfile): Double = when (profile.profileType) {
        ProfileType.DEFENSIVE -> 0.82
        ProfileType.SMOOTH -> 0.90
        ProfileType.DYNAMIC -> 1.05
        else -> 0.95
    }

    fun simulate(
        analysis: RouteAnalysis,
        vehicle: VehicleConfig,
        profile: DrivingProfile,
        config: CoDriverSimulatorConfig = CoDriverSimulatorConfig(),
        tripId: String = "sim-" + (config.startTimestampMillis),
    ): SimulationResult {
        require(analysis.distanceMeters > 1.0) { "Route analysis must have a positive distance" }
        val total = analysis.distanceMeters
        val start = config.startOffsetMeters.coerceIn(0.0, max(0.0, total - 0.5))
        val cruise = config.cruiseSpeedKmh.coerceIn(10.0, 160.0)
        val dt = config.dtSeconds.coerceIn(0.1, 2.0)
        val profileEngine = DrivingProfileEngine(profile)
        val sessionId = "co-driver-sim:$tripId"
        val routeGeneration = 1L
        val copilot = CopilotEngine(profileEngine.resolveCopilotPolicy())
        copilot.onRoute(analysis, routeGeneration, sessionId)
        val scheduler = AnnouncementScheduler()
        val navigationPipeline = NavigationPipeline(
            sessionId = sessionId, routeGeneration = routeGeneration, routeId = analysis.routeId,
            geometry = analysis.geometry, steps = analysis.toRouteSteps(), events = analysis.toNavigationEvents(),
            initialProgressMeters = start, initialState = NavigationState.INITIALIZING,
        )
        val braking = 2.6
        val accelMax = defaultAcceleration(profile)
        val curveFactor = curveFactor(profile) * config.curveSpeedFactor.coerceIn(0.7, 1.15)
        val recorder = ReplayRecorder(
            tripId = tripId, routeId = analysis.routeId, vehicleId = vehicle.id, profileId = profile.profileId,
            analysis = analysis, minIntervalMs = (dt * 1000.0).toLong().coerceAtLeast(200L),
        )

        val samples = ArrayList<SimulatedSample>()
        val announcements = ArrayList<SimulationAnnouncement>()
        val events = ArrayList<SimulatorEvent>()
        val announcedCurveIds = HashSet<String>()

        var ts = config.startTimestampMillis
        var progress = start
        var speed = config.initialSpeedKmh.coerceIn(0.0, 160.0)
        var gear = if (vehicle.isElectric) 1 else 1
        var previousGear = gear
        var gearShifts = 0
        val maxSteps = (config.maxDurationSeconds / dt).toInt().coerceAtLeast(1)

        fun advisoryFor(curve: RouteCurve): Double {
            val paved = when (curve.surface?.lowercase(Locale.ROOT)) {
                null -> null
                in setOf("asphalt", "concrete", "paved", "paving_stones", "chipseal", "concrete:lanes", "concrete:plates", "tarmac", "bitmac") -> true
                else -> false
            }
            val upper = ConservativeSpeedAdvisory.upperBoundKmh(curve.curve.minRadiusMeters, paved, curve.curve.confidence)
            val base = upper ?: when (curve.curve.category) {
                CurveCategory.VERY_SHARP -> 25.0; CurveCategory.SHARP -> 40.0; CurveCategory.MODERATE -> 60.0
                CurveCategory.SLIGHT -> 80.0; CurveCategory.VERY_SLIGHT -> 100.0
            }
            val minByProfile = when (profile.profileType) { ProfileType.DYNAMIC -> 18.0; else -> 15.0 }
            return (base * curveFactor).coerceAtLeast(minByProfile)
        }

        fun chooseGear(speedKmh: Double, current: Int): Int {
            if (vehicle.isElectric) return 1
            val count = (vehicle.gearCount ?: 6).coerceIn(1, 12)
            if (vehicle.hasGearRatios) {
                val range = vehicle.operatingRange()
                val maxRpm = vehicle.safeMaxRpm()
                var g = current.coerceIn(1, min(count, vehicle.gearRatios.size))
                var guard = 0
                while (guard++ < 8) {
                    val rpm = vehicle.expectedRpmFor(speedKmh, g) ?: break
                    if (rpm > maxRpm * 0.72 && g < min(count, vehicle.gearRatios.size)) {
                        val next = vehicle.expectedRpmFor(speedKmh, g + 1)
                        if (next != null && next >= range.start * 0.75) { g++; continue }
                    }
                    if (rpm < range.start * 0.82 && g > 1) {
                        val lower = vehicle.expectedRpmFor(speedKmh, g - 1)
                        if (lower != null && lower <= maxRpm * 0.78) { g--; continue }
                    }
                    break
                }
                return g
            }
            // No ratios configured: heuristic speed bands, clearly a simulation approximation.
            return when {
                speedKmh < 12.0 -> 1
                speedKmh < 26.0 -> 2
                speedKmh < 42.0 -> 3
                speedKmh < 60.0 -> 4
                speedKmh < 82.0 -> 5
                else -> 6
            }.coerceIn(1, count)
        }

        fun rpmFor(speedKmh: Double, g: Int): Double {
            if (vehicle.isElectric) return (800.0 + speedKmh * 55.0).coerceIn(0.0, vehicle.safeMaxRpm())
            val ratioRpm = vehicle.expectedRpmFor(speedKmh, g)
            if (ratioRpm != null) return ratioRpm.coerceIn(vehicle.idleRpmSafe() * 0.8, vehicle.safeMaxRpm())
            val idle = vehicle.idleRpmSafe()
            return (idle + (speedKmh / g.coerceAtLeast(1)) * 78.0 + 350.0).coerceIn(idle, vehicle.safeMaxRpm())
        }

        fun constraintTarget(nowProgress: Double, nowSpeedKmh: Double): Pair<Double, Pair<RouteCurve, Double>?> {
            val vMps = nowSpeedKmh / 3.6
            val reactionDist = vMps * config.reactionSeconds
            val lookahead = (vMps * vMps / (2.0 * braking) * 1.25 + reactionDist + 90.0).coerceIn(90.0, 600.0)
            val target: Double
            val currentLimit = analysis.speedLimitAt(nowProgress)
            // Speed limits ahead that require anticipation.
            var cruiseTarget = if (currentLimit != null) min(cruise, currentLimit) else cruise
            for (seg in analysis.roadSegments) {
                val limit = seg.maxspeedKph ?: continue
                val startDist = seg.startMeters - nowProgress
                if (startDist in -1.0..lookahead) {
                    val d = max(0.0, startDist)
                    val allowed = sqrt((limit / 3.6).pow(2) + 2.0 * braking * max(0.0, d - reactionDist)) * 3.6
                    cruiseTarget = min(cruiseTarget, min(limit, allowed))
                }
            }
            // Curves ahead with advisory speed.
            var bestCurve: Pair<RouteCurve, Double>? = null
            var curveTarget = Double.MAX_VALUE
            for (rc in analysis.curves) {
                val d = rc.entryOffsetMeters - nowProgress
                if (d > lookahead + 10.0) continue
                if (nowProgress > rc.exitOffsetMeters + 5.0) continue
                val advisory = advisoryFor(rc)
                if (currentLimit != null) {
                    // Legal limit remains a hard constraint; the curve advisory is advisory only.
                }
                val allowed = if (d <= 0.0) advisory else sqrt((advisory / 3.6).pow(2) + 2.0 * braking * max(0.0, d - reactionDist)) * 3.6
                val limitHere = analysis.speedLimitAt(max(nowProgress, rc.entryOffsetMeters))
                val effective = if (limitHere != null) min(allowed, limitHere) else allowed
                if (effective < curveTarget) {
                    curveTarget = effective
                    bestCurve = rc to advisory
                }
            }
            // Stop at the end of the route.
            val remaining = total - nowProgress
            val stopDist = vMps * config.reactionSeconds + vMps * vMps / (2.0 * braking) + 1.0
            val endTarget = if (remaining <= stopDist) 0.0 else Double.MAX_VALUE
            target = listOf(cruiseTarget, curveTarget, endTarget).minOrNull() ?: cruise
            return target.coerceIn(0.0, 180.0) to bestCurve
        }

        var stoppedAtEnd = false
        var steps = 0
        var firstTimestamp: Long? = null
        while (steps < maxSteps) {
            val tsNow = ts
            val (target, curveInfo) = constraintTarget(progress, speed)
            val vMps = speed / 3.6
            val targetMps = target / 3.6
            val desiredAccel = if (targetMps > vMps) min(accelMax, max(0.15, (targetMps - vMps) / 2.5)) else max(-braking, (targetMps - vMps) / max(dt, 0.25))
            val a = desiredAccel.coerceIn(-braking, accelMax)
            var newSpeed = (vMps + a * dt).coerceAtLeast(0.0)
            if (a < 0.0 && newSpeed < targetMps) newSpeed = targetMps
            if (a > 0.0 && newSpeed > targetMps) newSpeed = targetMps
            val newSpeedKmh = (newSpeed * 3.6).coerceIn(0.0, 200.0)
            val ds = (vMps + newSpeed) / 2.0 * dt
            var newProgress = min(total, progress + ds)
            if (newProgress >= total - 0.01) {
                newProgress = total
                newSpeed = 0.0
            }
            val actualSpeedKmh = if (newProgress >= total) 0.0 else newSpeedKmh
            val aLong = if (dt > 0) (newSpeed - vMps) / dt else 0.0
            // Gear/RPM.
            val newGear = if (newProgress >= total) gear else chooseGear(actualSpeedKmh, gear)
            if (newGear != previousGear) { gearShifts++; previousGear = newGear }
            gear = newGear
            val rpm = rpmFor(actualSpeedKmh, gear)
            // Inside curve detection and lateral acceleration estimate.
            val inside = analysis.curves.firstOrNull { newProgress in it.entryOffsetMeters..it.exitOffsetMeters }
            val lateral = inside?.let { rc -> (newSpeed * newSpeed) / max(rc.curve.minRadiusMeters, 4.0) } ?: 0.0
            val limit = analysis.speedLimitAt(newProgress)
            val upcomingCurve = analysis.curves.firstOrNull { it.entryOffsetMeters >= newProgress - 5.0 && it.exitOffsetMeters >= newProgress } ?: curveInfo?.first
            val advisory = upcomingCurve?.let { advisoryFor(it) }
            val roadSegment = analysis.roadSegmentAt(newProgress)
            val elevation = analysis.elevationProfile?.elevationAt(newProgress)
            val throttle = if (aLong > 0.05) (10.0 + (aLong / accelMax) * 80.0).coerceIn(0.0, 100.0) else if (actualSpeedKmh > 1.0) 8.0 else 0.0
            val brake = if (aLong < -0.35) ((-aLong / braking) * 100.0).coerceIn(0.0, 100.0) else 0.0
            val gradient = analysis.elevationProfile?.gradientAt(newProgress) ?: 0.0
            val load = (18.0 + throttle * 0.62 + gradient.coerceIn(0.0, 15.0) * 3.5 + if (actualSpeedKmh > 100.0) 12.0 else 0.0)
                .coerceIn(0.0, 100.0)
            if (firstTimestamp == null) firstTimestamp = tsNow
            val point = analysis.pointAt(newProgress)
            val heading = if (newProgress >= total) analysis.headingAt((total - 0.5).coerceAtLeast(0.0)) else analysis.headingAt(newProgress)
            val sample = SimulatedSample(
                timestampMillis = tsNow, progressMeters = newProgress, speedKmh = actualSpeedKmh, targetSpeedKmh = target,
                rpm = rpm, gear = gear, longitudinalAccelMps2 = aLong, lateralAccelMps2 = lateral,
                throttlePercent = throttle, brakePercent = brake, engineLoadPercent = load, speedLimitKmh = limit,
                curveAdvisoryKmh = advisory, upcomingCurveId = upcomingCurve?.id, insideCurveId = inside?.id,
                roadName = roadSegment?.name, elevationMeters = elevation,
            )
            samples.add(sample)
            recorder.record(
                ReplayFrameInput(
                    timestampMillis = tsNow, latitude = point.latitude, longitude = point.longitude, altitudeMeters = null,
                    speedKmh = actualSpeedKmh, headingDegrees = heading, rpm = rpm, gear = gear, throttlePercent = throttle,
                    engineLoadPercent = load, lateralAccelMps2 = lateral, longitudinalAccelMps2 = aLong,
                    routeProgressMeters = newProgress, roadName = roadSegment?.name,
                ), force = true,
            )
            // Hard braking event (simulation diagnostics).
            if (aLong <= -3.5 && newProgress > 1.0) {
                events.add(
                    SimulatorEvent(tsNow, newProgress, "HARD_BRAKING", "MEDIUM",
                        "Travagem simulada forte (${String.format(Locale.US, "%.1f", -aLong)} m/s²)",
                        "Simulated hard braking (${String.format(Locale.US, "%.1f", -aLong)} m/s²)", -aLong),
                )
            }
            if (limit != null && actualSpeedKmh > limit + 8.0) {
                events.add(
                    SimulatorEvent(tsNow, newProgress, "OVER_LIMIT", "MEDIUM",
                        "Velocidade simulada ${actualSpeedKmh.roundToInt()} km/h acima do limite mapeado ${limit.roundToInt()} km/h",
                        "Simulated speed ${actualSpeedKmh.roundToInt()} km/h above mapped limit ${limit.roundToInt()} km/h", actualSpeedKmh - limit),
                )
            }
            // Feed the real production navigation pipeline with a simulated GPS fix, then feed the
            // real copilot with the authoritative snapshot and drain through the central scheduler.
            val fix = LocationFix(
                latitude = point.latitude, longitude = point.longitude, altitudeMeters = null,
                speedMps = actualSpeedKmh / 3.6, bearingDegrees = heading, accuracyMeters = 4.0,
                timestampMillis = tsNow, provider = "simulation",
            )
            val navigationSnapshot = navigationPipeline.onFix(fix)
            val speedMps = actualSpeedKmh / 3.6
            val routeValid = navigationSnapshot.state in setOf(
                NavigationState.NAVIGATING, NavigationState.RECOVERING, NavigationState.GPS_DEGRADED,
            ) && !navigationSnapshot.deadReckoned && !navigationSnapshot.arrived
            val requests = copilot.onVehicleState(
                CopilotVehicleState(
                    timestampMillis = tsNow, progressMeters = navigationSnapshot.distanceAlongRouteMeters,
                    speedMps = speedMps, speedSourceLabel = "SIMULATION",
                    gpsAccuracyMeters = navigationSnapshot.gpsAccuracyMeters,
                    isMoving = speedMps >= COPILOT_MOVING_SPEED_MPS,
                    sessionId = navigationSnapshot.sessionId,
                    routeGeneration = navigationSnapshot.routeGeneration,
                    navigationState = navigationSnapshot.state,
                    gpsConfidence = navigationSnapshot.gpsConfidence,
                    routeMatchConfidence = navigationSnapshot.routeMatchConfidence,
                    snapshotVersion = navigationSnapshot.version,
                    nextManeuverStepIndex = navigationSnapshot.nextManeuver?.stepIndex,
                    nextManeuverDistanceMeters = navigationSnapshot.distanceToNextManeuverMeters,
                    nextManeuverLifecycle = navigationSnapshot.nextManeuver?.lifecycle,
                    routeValid = routeValid,
                ),
            )
            val validationContext = SpeechValidationContext(
                nowMillis = tsNow, progressMeters = navigationSnapshot.distanceAlongRouteMeters,
                speedMps = speedMps, sessionId = navigationSnapshot.sessionId,
                routeGeneration = navigationSnapshot.routeGeneration,
                navigationState = navigationSnapshot.state,
                routeMatchConfidence = navigationSnapshot.routeMatchConfidence,
                gpsConfidence = navigationSnapshot.gpsConfidence,
            )
            val scheduledThisTick = LinkedHashSet<Long>()
            requests.forEach { req -> scheduledThisTick.add(req.id) }
            while (true) {
                val selection = scheduler.selectNext(copilot.queue, validationContext)
                val req = selection.request ?: break
                if (!req.isRouteGuidanceSpeech()) continue
                scheduledThisTick.remove(req.id)
                req.curveId?.let { announcedCurveIds.add(it) }
                announcements.add(
                    SimulationAnnouncement(
                        timestampMillis = tsNow, progressMeters = navigationSnapshot.distanceAlongRouteMeters,
                        category = req.category, priority = req.priority, stage = req.stage,
                        targetType = req.targetType.name, targetId = req.targetId, text = req.text,
                        mustBeSpoken = req.mustBeSpoken, curveId = req.curveId, hazardId = req.hazardId,
                    ),
                )
                recorder.addMarker(
                    tsNow, "ANNOUNCEMENT", req.text, req.text, severityFor(req.priority), point.latitude, point.longitude,
                    details = mapOf(
                        "category" to req.category.name, "stage" to req.stage.name,
                        "targetId" to (req.targetId ?: ""), "routeGeneration" to req.routeGeneration.toString(),
                    ),
                )
            }
            // Defensive fallback for any request returned directly that was not queued (e.g. deduped).
            for (req in requests) {
                if (req.id !in scheduledThisTick) continue
                if (announcements.none { it.timestampMillis == tsNow && it.targetId == req.targetId && it.stage == req.stage && it.category == req.category }) {
                    announcements.add(
                        SimulationAnnouncement(
                            timestampMillis = tsNow, progressMeters = navigationSnapshot.distanceAlongRouteMeters,
                            category = req.category, priority = req.priority, stage = req.stage,
                            targetType = req.targetType.name, targetId = req.targetId, text = req.text,
                            mustBeSpoken = req.mustBeSpoken, curveId = req.curveId, hazardId = req.hazardId,
                        ),
                    )
                }
            }
            progress = newProgress
            speed = actualSpeedKmh
            ts += (dt * 1000.0).toLong()
            steps++
            if (newProgress >= total - 0.01) { stoppedAtEnd = true; break }
        }
        val endTs = ts
        val startedAt = samples.firstOrNull()?.timestampMillis ?: config.startTimestampMillis
        val replay = recorder.build(endTs, total - start)
        val speeds = samples.map { it.speedKmh }
        val curveAnnouncements = announcements.count { it.category == AnnouncementCategory.CURVE }
        val hazardAnnouncements = announcements.count { it.category == AnnouncementCategory.HAZARD || it.category == AnnouncementCategory.ELEVATION }
        val maneuverAnnouncements = announcements.count { it.category == AnnouncementCategory.NAVIGATION }
        val duration = (endTs - startedAt) / 1000.0
        val expectedCurves = analysis.curves.filter { it.exitOffsetMeters >= start }.map { it.id }
        val allAnnounced = expectedCurves.all { it in announcedCurveIds }
        return SimulationResult(
            tripId = tripId, samples = samples, announcements = announcements, events = events, replay = replay,
            stats = SimulationStats(
                durationSeconds = duration, distanceMeters = total - start, topSpeedKmh = speeds.maxOrNull() ?: 0.0,
                averageSpeedKmh = if (speeds.isEmpty()) 0.0 else speeds.average(), maxLateralAccelMps2 = samples.maxOfOrNull { it.lateralAccelMps2 } ?: 0.0,
                maxRpm = samples.maxOfOrNull { it.rpm } ?: 0.0, gearShifts = gearShifts, hardBrakingEvents = events.count { it.type == "HARD_BRAKING" },
                curveAnnouncements = curveAnnouncements, hazardAnnouncements = hazardAnnouncements, maneuverAnnouncements = maneuverAnnouncements,
                totalAnnouncements = announcements.size, curveCount = expectedCurves.size, allCurvesAnnounced = allAnnounced,
            ),
        )
    }

    private fun severityFor(priority: AnnouncementPriority): String = when (priority) {
        AnnouncementPriority.CRITICAL_VEHICLE_SAFETY, AnnouncementPriority.IMMEDIATE_ROAD_HAZARD -> "HIGH"
        AnnouncementPriority.UPCOMING_SHARP_CURVE -> "MEDIUM"
        else -> "INFO"
    }
}
