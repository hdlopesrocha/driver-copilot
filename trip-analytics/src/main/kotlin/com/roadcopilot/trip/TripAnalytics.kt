package com.roadcopilot.trip

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.curve.CurveDirection
import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.profile.DrivingAnalyticsSettings
import com.roadcopilot.profile.ProfileType
import java.util.Locale
import kotlin.math.max

enum class TripEventType {
    BRAKING, HARD_BRAKING, ACCELERATION, HARSH_ACCELERATION, CORNERING, OVERSPEED,
    HIGH_ENGINE_LOAD, HIGH_COOLANT_TEMPERATURE, SPEED_CHANGE,
}

enum class EventSeverity { INFO, LOW, MEDIUM, HIGH }

data class TripEventDraft(
    val type: TripEventType,
    val timestampMillis: Long,
    val latitude: Double?,
    val longitude: Double?,
    val severity: EventSeverity,
    val value: Double,
    val unit: String,
    val profileId: String,
    val details: Map<String, String> = emptyMap(),
)

/** One processed telemetry/GPS sample during a trip. Missing values stay null (never fabricated). */
data class TripTick(
    val timestampMillis: Long,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val speedKmh: Double? = null,
    val speedValid: Boolean = true,
    val longitudinalAccelMps2: Double? = null,
    val lateralAccelMps2: Double? = null,
    val rpm: Double? = null,
    val engineLoadPercent: Double? = null,
    val fuelRateLph: Double? = null,
    val fuelLevelPercent: Double? = null,
    val coolantTempC: Double? = null,
    val speedLimitKmh: Double? = null,
    val roadElevationMeters: Double? = null,
    val currentGear: Int? = null,
    val profileId: String,
)

data class CurveRef(
    val curveId: String,
    val category: CurveCategory,
    val direction: CurveDirection,
    val entryMeters: Double,
    val exitMeters: Double,
)

data class TripCurveRecord(
    val tripId: String,
    val curveId: String,
    val category: CurveCategory,
    val direction: CurveDirection,
    val entrySpeedKmh: Double?,
    val exitSpeedKmh: Double?,
    val minSpeedKmh: Double?,
    val maxLateralAccelMps2: Double?,
    val brakedBeforeEntry: Boolean,
    val acceleratedAfterExit: Boolean,
    val durationSeconds: Double?,
    val warnedInAdvance: Boolean,
    val announcementDistanceMeters: Double?,
    val profileId: String,
    val timestampMillis: Long,
)

data class ProfileSegment(val profileId: String, val profileType: ProfileType?, val startedAtMillis: Long, val endedAtMillis: Long?)

data class SpeedBucket(val label: String, val minKmh: Double, val maxKmh: Double?, val durationMs: Long)

data class TripTrackPoint(val latitude: Double, val longitude: Double, val speedKmh: Double?, val timestampMillis: Long)

data class DrivingSmoothness(
    val harshEventsPer100Km: Double?,
    val hardBrakeCount: Int,
    val harshAccelCount: Int,
    val corneringEvents: Int,
    val overspeedSeconds: Double,
    val sufficientData: Boolean,
)

data class TripReport(
    val tripId: String,
    val vehicleId: String,
    val routeId: String?,
    val startedAtMillis: Long,
    val endedAtMillis: Long,
    val totalDurationMs: Long,
    val movingDurationMs: Long,
    val distanceMeters: Double,
    val averageSpeedKmh: Double?,
    val maxSpeedKmh: Double?,
    val fuelConsumedLiters: Double?,
    val averageConsumptionL100: Double?,
    val fuelCost: Double?,
    val fuelPricePerLiter: Double?,
    val elevationGainMeters: Double?,
    val elevationLossMeters: Double?,
    val curveCount: Int,
    val curvesByCategory: Map<CurveCategory, Int>,
    val curveRecords: List<TripCurveRecord>,
    val hazardCount: Int,
    val events: List<TripEventDraft>,
    val averageRpm: Double?,
    val highRpmDurationMs: Long,
    val gearChanges: Int,
    val recommendedGearChanges: Int,
    val activeProfileId: String,
    val profileSegments: List<ProfileSegment>,
    val speedDistribution: List<SpeedBucket>,
    val smoothness: DrivingSmoothness,
    val track: List<TripTrackPoint>,
)

/**
 * Detects driving events with profile-driven thresholds, hysteresis and cooldowns. Normal cornering
 * is recorded as informational context rather than a dangerous event; no aggressive driver score
 * is derived from unreliable sensor data.
 */
class DrivingEventDetector(initialSettings: DrivingAnalyticsSettings) {
    private var settings = initialSettings
    private val lastEmittedAt = HashMap<TripEventType, Long>()
    private var overspeedStart: Long? = null
    private var overspeedMaxExcess = 0.0
    private var loadHighSince: Long? = null
    private var coolantHighSince: Long? = null
    private var lastSpeed: Double? = null

    fun updateSettings(newSettings: DrivingAnalyticsSettings) { settings = newSettings }

    fun onTick(tick: TripTick): List<TripEventDraft> {
        val events = ArrayList<TripEventDraft>()
        val now = tick.timestampMillis
        val speed = tick.speedKmh?.takeIf { tick.speedValid && it.isFinite() && it >= 0.0 }
        val lat = tick.latitude; val lon = tick.longitude
        fun cooldownOk(type: TripEventType, cooldownMs: Long): Boolean {
            val last = lastEmittedAt[type]
            return last == null || now - last >= cooldownMs
        }
        fun emit(type: TripEventType, severity: EventSeverity, value: Double, unit: String, cooldownMs: Long = 2_500L, details: Map<String, String> = emptyMap()) {
            lastEmittedAt[type] = now
            events.add(TripEventDraft(type, now, lat, lon, severity, value, unit, tick.profileId, details))
        }
        val aLong = tick.longitudinalAccelMps2?.takeIf { it.isFinite() }
        // Normal braking / acceleration context events (not labelled harsh).
        if (aLong != null) {
            if (aLong <= -1.0 && aLong > -settings.harshBrakingThresholdMps2) {
                if (cooldownOk(TripEventType.BRAKING, 2_500L)) {
                    lastEmittedAt[TripEventType.BRAKING] = now
                    events.add(TripEventDraft(TripEventType.BRAKING, now, lat, lon, EventSeverity.INFO, -aLong, "m/s²", tick.profileId))
                }
            }
            if (aLong >= 1.0 && aLong < settings.harshAccelerationThresholdMps2) {
                if (cooldownOk(TripEventType.ACCELERATION, 2_500L)) {
                    lastEmittedAt[TripEventType.ACCELERATION] = now
                    events.add(TripEventDraft(TripEventType.ACCELERATION, now, lat, lon, EventSeverity.INFO, aLong, "m/s²", tick.profileId))
                }
            }
            if (aLong <= -settings.harshBrakingThresholdMps2 && cooldownOk(TripEventType.HARD_BRAKING, 4_000L)) {
                val severity = if (aLong <= -(settings.harshBrakingThresholdMps2 + 2.0)) EventSeverity.HIGH else EventSeverity.MEDIUM
                emit(TripEventType.HARD_BRAKING, severity, -aLong, "m/s²", 4_000L)
            }
            if (aLong >= settings.harshAccelerationThresholdMps2 && cooldownOk(TripEventType.HARSH_ACCELERATION, 4_000L)) {
                val severity = if (aLong >= settings.harshAccelerationThresholdMps2 + 1.5) EventSeverity.HIGH else EventSeverity.MEDIUM
                emit(TripEventType.HARSH_ACCELERATION, severity, aLong, "m/s²", 4_000L)
            }
        }
        // Cornering: informational; a lateral acceleration above the profile threshold while moving.
        val aLat = tick.lateralAccelMps2?.takeIf { it.isFinite() }
        if (aLat != null && speed != null && speed > 20.0 && kotlin.math.abs(aLat) >= settings.corneringLateralThresholdMps2 && cooldownOk(TripEventType.CORNERING, 4_000L)) {
            emit(TripEventType.CORNERING, EventSeverity.LOW, kotlin.math.abs(aLat), "m/s²", 4_000L, mapOf("context" to "cornering_not_dangerous_by_itself"))
        }
        // Overspeed relative to the mapped limit, sustained for at least 3 seconds.
        val limit = tick.speedLimitKmh
        if (speed != null && limit != null && speed > limit + settings.overspeedToleranceKmh) {
            val start = overspeedStart
            if (start == null) {
                overspeedStart = now
                overspeedMaxExcess = speed - limit
            } else {
                overspeedMaxExcess = max(overspeedMaxExcess, speed - limit)
                if (now - start >= 3_000L && cooldownOk(TripEventType.OVERSPEED, 10_000L)) {
                    emit(
                        TripEventType.OVERSPEED, if (overspeedMaxExcess > 20.0) EventSeverity.HIGH else EventSeverity.MEDIUM,
                        overspeedMaxExcess, "km/h", 10_000L, mapOf("speedLimitKmh" to String.format(Locale.US, "%.0f", limit)),
                    )
                    overspeedStart = null; overspeedMaxExcess = 0.0
                }
            }
        } else {
            overspeedStart = null; overspeedMaxExcess = 0.0
        }
        // High engine load sustained for 3 seconds.
        val load = tick.engineLoadPercent
        if (load != null && load >= 85.0) {
            val start = loadHighSince
            if (start == null) loadHighSince = now
            else if (now - start >= 3_000L && cooldownOk(TripEventType.HIGH_ENGINE_LOAD, 10_000L)) {
                emit(TripEventType.HIGH_ENGINE_LOAD, EventSeverity.LOW, load, "%", 10_000L)
                loadHighSince = null
            }
        } else loadHighSince = null
        // High coolant temperature sustained for 5 seconds (conservative generic threshold).
        val coolant = tick.coolantTempC
        if (coolant != null && coolant >= 105.0) {
            val start = coolantHighSince
            if (start == null) coolantHighSince = now
            else if (now - start >= 5_000L && cooldownOk(TripEventType.HIGH_COOLANT_TEMPERATURE, 30_000L)) {
                emit(TripEventType.HIGH_COOLANT_TEMPERATURE, if (coolant >= 115.0) EventSeverity.HIGH else EventSeverity.MEDIUM, coolant, "°C", 30_000L)
                coolantHighSince = null
            }
        } else coolantHighSince = null
        // Large speed change over a short interval is recorded as context.
        val prev = lastSpeed
        if (speed != null && prev != null && kotlin.math.abs(speed - prev) >= 25.0 && cooldownOk(TripEventType.SPEED_CHANGE, 5_000L)) {
            emit(TripEventType.SPEED_CHANGE, EventSeverity.INFO, speed - prev, "km/h", 5_000L)
        }
        if (speed != null) lastSpeed = speed
        return events
    }
}

/** Per-curve negotiation analytics driven by trip ticks along the route. */
class CurveAnalyticsEngine(private val tripId: String, curves: List<CurveRef>) {
    private data class State(
        val ref: CurveRef, var entrySpeed: Double? = null, var exitSpeed: Double? = null, var minSpeed: Double? = null,
        var maxLateral: Double? = null, var brakedBefore: Boolean = false, var speedDropBefore: Double? = null,
        var acceleratedAfter: Boolean = false, var exitTime: Long? = null, var entryTime: Long? = null,
        var warned: Boolean = false, var announcementDistance: Double? = null, var lastSpeed: Double? = null,
        var maxAccelAfter: Double? = null, var profileId: String = "", var startTimestamp: Long = 0L,
    )

    private val states = curves.sortedBy { it.entryMeters }.map { State(it) }
    private val emitted = HashSet<String>()
    private val completed = ArrayList<TripCurveRecord>()

    fun onWarning(curveId: String, distanceAtAnnouncementMeters: Double) {
        states.firstOrNull { it.ref.curveId == curveId }?.let { st ->
            if (!st.warned) {
                st.warned = true
                st.announcementDistance = distanceAtAnnouncementMeters
            }
        }
    }

    fun onTick(tick: TripTick, progressMeters: Double): List<TripCurveRecord> {
        val now = tick.timestampMillis
        val speed = tick.speedKmh?.takeIf { tick.speedValid && it.isFinite() }
        val aLong = tick.longitudinalAccelMps2?.takeIf { it.isFinite() }
        val aLat = tick.lateralAccelMps2?.takeIf { it.isFinite() }
        val newlyCompleted = ArrayList<TripCurveRecord>()

        for (st in states) {
            val ref = st.ref
            if (ref.curveId in emitted) continue
            // Approach window: 150 m before entry.
            if (progressMeters < ref.entryMeters && ref.entryMeters - progressMeters <= 150.0 && speed != null) {
                if (aLong != null && aLong <= -1.5) st.brakedBefore = true
                val prev = st.lastSpeed
                if (prev != null && prev - speed >= 5.0) {
                    st.brakedBefore = true
                    st.speedDropBefore = max(st.speedDropBefore ?: 0.0, prev - speed)
                }
                st.lastSpeed = speed
            }
            // Inside the curve [entry, exit].
            if (progressMeters >= ref.entryMeters && progressMeters <= ref.exitMeters) {
                if (st.entrySpeed == null) {
                    st.entrySpeed = speed
                    st.entryTime = now
                    st.profileId = tick.profileId
                    st.startTimestamp = now
                }
                if (speed != null) st.minSpeed = st.minSpeed?.let { minOf(it, speed) } ?: speed
                if (aLat != null) st.maxLateral = max(st.maxLateral ?: 0.0, kotlin.math.abs(aLat))
                st.exitSpeed = speed
                st.exitTime = now
                st.lastSpeed = speed
            }
            // First tick after the curve exit (or at/after exit boundary).
            if (progressMeters > ref.exitMeters && ref.curveId !in emitted) {
                // If no tick landed inside the curve, use the last recorded values rather than inventing data.
                emitted.add(ref.curveId)
                val duration = if (st.entryTime != null && st.exitTime != null) (st.exitTime!! - st.entryTime!!) / 1000.0 else null
                val record = TripCurveRecord(
                    tripId = tripId, curveId = ref.curveId, category = ref.category, direction = ref.direction,
                    entrySpeedKmh = st.entrySpeed, exitSpeedKmh = st.exitSpeed, minSpeedKmh = st.minSpeed,
                    maxLateralAccelMps2 = st.maxLateral, brakedBeforeEntry = st.brakedBefore,
                    acceleratedAfterExit = false, durationSeconds = duration, warnedInAdvance = st.warned,
                    announcementDistanceMeters = st.announcementDistance, profileId = st.profileId.ifBlank { tick.profileId },
                    timestampMillis = st.startTimestamp.takeIf { it > 0L } ?: now,
                )
                completed.add(record); newlyCompleted.add(record)
            }
        }
        // Acceleration after exit: within 100 m after exit of a curve; update the record if still in memory.
        for (st in states) {
            if (st.ref.curveId !in emitted) continue
            if (progressMeters > st.ref.exitMeters && progressMeters - st.ref.exitMeters <= 100.0 && aLong != null && aLong >= 1.0) {
                st.maxAccelAfter = max(st.maxAccelAfter ?: 0.0, aLong)
                val idx = completed.indexOfLast { it.curveId == st.ref.curveId }
                if (idx >= 0 && !completed[idx].acceleratedAfterExit) {
                    completed[idx] = completed[idx].copy(acceleratedAfterExit = true)
                    newlyCompleted.add(completed[idx])
                }
            }
        }
        return newlyCompleted
    }

    fun snapshot(): List<TripCurveRecord> = completed.toList()
}

/** Records a trip tick by tick and produces a complete [TripReport]. */
class TripRecorder(
    val tripId: String,
    val vehicleId: String,
    initialProfileId: String,
    private val initialProfileType: ProfileType?,
    initialSettings: DrivingAnalyticsSettings,
    val startedAtMillis: Long,
    private val curves: List<CurveRef> = emptyList(),
    private val hazardOffsetsMeters: List<Double> = emptyList(),
    private val routeId: String? = null,
    private val fuelPricePerLiter: Double? = null,
    private val maxRpm: Double? = null,
    private val highRpmThresholdFraction: Double = 0.75,
    private val trackSampleIntervalMs: Long = 5_000L,
) {
    private val eventDetector = DrivingEventDetector(initialSettings)
    private val curveEngine = CurveAnalyticsEngine(tripId, curves)
    private val events = ArrayList<TripEventDraft>()
    private val completedCurves = LinkedHashMap<String, TripCurveRecord>()
    private val profileSegments = ArrayList<ProfileSegment>()
    private var currentProfileId = initialProfileId
    private var currentSettings = initialSettings
    private var totalDurationMs = 0L
    private var movingDurationMs = 0L
    private var distanceMeters = 0.0
    private val distanceAt = HashMap<String, Double>()

    private var lastTimestamp: Long? = null
    private var lastPosition: GeoPoint? = null
    private var lastElevation: Double? = null
    private var maxSpeedKmh: Double? = null
    private var fuelLiters = 0.0
    private var hasFuelRate = false
    private var fuelLevelStart: Double? = null
    private var fuelLevelEnd: Double? = null
    private var rpmSum = 0.0
    private var rpmCount = 0
    private var highRpmDurationMs = 0L
    private var lastGear: Int? = null
    private var gearChanges = 0
    private var recommendedGearChanges = 0
    private var elevationGain = 0.0
    private var elevationLoss = 0.0
    private var hasElevation = false
    private var hazardsEncountered = 0
    private var lastSpeedSample: Double? = null
    private var lastProgress: Double? = null
    private var lastTrackAt = 0L
    private val track = ArrayList<TripTrackPoint>()
    private val bucketDurations = LongArray(SPEED_BUCKETS.size)
    private var lastCurveRecords: List<TripCurveRecord> = emptyList()
    private var finished = false

    init {
        profileSegments.add(ProfileSegment(initialProfileId, initialProfileType, startedAtMillis, null))
    }

    fun onProfileChanged(profileId: String, profileType: ProfileType?, settings: DrivingAnalyticsSettings, timestampMillis: Long) {
        if (profileId == currentProfileId) return
        closeProfileSegment(timestampMillis)
        profileSegments.add(ProfileSegment(profileId, profileType, timestampMillis, null))
        currentProfileId = profileId
        currentSettings = settings
        eventDetector.updateSettings(settings)
    }

    private fun closeProfileSegment(timestampMillis: Long) {
        val last = profileSegments.lastOrNull() ?: return
        if (last.endedAtMillis == null) profileSegments[profileSegments.size - 1] = last.copy(endedAtMillis = timestampMillis)
    }

    /** Informs the recorder that the copilot announced [curveId] at [distanceMeters] before entry. */
    fun onCurveAnnouncement(curveId: String, distanceMeters: Double) {
        curveEngine.onWarning(curveId, distanceMeters)
        lastCurveRecords = curveEngine.snapshot()
        lastCurveRecords.forEach { completedCurves[it.curveId] = it }
    }

    /** Registers a gear recommendation emitted during the trip (for recommended-vs-actual statistics). */
    fun onGearRecommendation() { recommendedGearChanges++ }

    data class TickResult(val events: List<TripEventDraft>, val updatedCurves: List<TripCurveRecord>)

    fun onTick(tick: TripTick, progressMeters: Double? = null): TickResult {
        check(!finished) { "Trip already finished" }
        val now = tick.timestampMillis
        val prevTs = lastTimestamp
        val dtMs = if (prevTs != null && now > prevTs) (now - prevTs).coerceAtMost(5_000L) else 0L
        totalDurationMs = (now - startedAtMillis).coerceAtLeast(totalDurationMs)
        val speed = tick.speedKmh?.takeIf { tick.speedValid && it.isFinite() && it >= 0.0 }
        if (speed != null) {
            maxSpeedKmh = max(maxSpeedKmh ?: 0.0, speed)
            lastSpeedSample = speed
        }
        val position = if (tick.latitude != null && tick.longitude != null) GeoPoint(tick.latitude, tick.longitude) else null
        // Distance: from consecutive positions when plausible, otherwise from speed * dt.
        var stepMeters = 0.0
        if (dtMs > 0) {
            val prev = lastPosition
            if (position != null && prev != null) {
                val haversine = GeoMath.haversineMeters(prev, position)
                val speedDistance = (speed ?: 0.0) / 3.6 * dtMs / 1000.0
                // Reject GPS jumps larger than physically plausible to avoid inflating trip distance.
                stepMeters = if (haversine <= speedDistance + 60.0) haversine else speedDistance
            } else if (speed != null) {
                stepMeters = speed / 3.6 * dtMs / 1000.0
            }
        }
        distanceMeters += stepMeters
        if (speed != null && speed > 3.0) movingDurationMs += dtMs
        if (speed != null && dtMs > 0) {
            val bucket = SPEED_BUCKETS.indexOfLast { speed >= it.first }
            if (bucket >= 0) bucketDurations[bucket] += dtMs
        }
        // Fuel: integrate fuel rate when reported; fuel level difference is a fallback indicator only.
        val fuelRate = tick.fuelRateLph?.takeIf { it.isFinite() && it >= 0.0 }
        if (fuelRate != null && dtMs > 0) {
            hasFuelRate = true
            fuelLiters += fuelRate * dtMs / 3_600_000.0
        }
        tick.fuelLevelPercent?.let { level ->
            if (fuelLevelStart == null) fuelLevelStart = level
            fuelLevelEnd = level
        }
        // Elevation gain/loss from filtered road elevation with a 0.5 m noise gate.
        tick.roadElevationMeters?.takeIf { it.isFinite() }?.let { elevation ->
            hasElevation = true
            val anchor = lastElevation
            if (anchor == null) {
                lastElevation = elevation
            } else {
                // Only sustained changes beyond the 0.5 m noise gate are accumulated as gain/loss.
                val delta = elevation - anchor
                if (delta > ELEVATION_NOISE_GATE_METERS) {
                    elevationGain += delta
                    lastElevation = elevation
                } else if (delta < -ELEVATION_NOISE_GATE_METERS) {
                    elevationLoss -= delta
                    lastElevation = elevation
                }
            }
        }
        // Engine statistics.
        tick.rpm?.takeIf { it.isFinite() && it >= 0.0 }?.let { rpm ->
            rpmSum += rpm; rpmCount++
            val max = maxRpm
            if (max != null && dtMs > 0 && rpm >= max * currentSettings.highRpmThresholdFraction) highRpmDurationMs += dtMs
        }
        val gear = tick.currentGear?.takeIf { it in 1..12 }
        if (gear != null) {
            val prevGear = lastGear
            if (prevGear != null && prevGear != gear) gearChanges++
            lastGear = gear
        }
        // Hazards encountered along the route.
        if (progressMeters != null) {
            val prevProgress = lastProgress
            if (prevProgress != null) {
                hazardOffsetsMeters.forEachIndexed { index, offset ->
                    val key = "hazard:$index"
                    if (key !in distanceAt && prevProgress < offset && progressMeters >= offset) {
                        distanceAt[key] = progressMeters
                        hazardsEncountered++
                    }
                }
            }
            lastProgress = progressMeters
        }
        // Driving events.
        val newEvents = eventDetector.onTick(tick)
        events.addAll(newEvents)
        // Curve analytics updates.
        var updatedCurveList = emptyList<TripCurveRecord>()
        if (progressMeters != null) {
            updatedCurveList = curveEngine.onTick(tick, progressMeters)
            for (record in updatedCurveList) {
                completedCurves[record.curveId] = record
                lastCurveRecords = curveEngine.snapshot()
            }
        }
        // Simplified track sample for later map rendering (every ~5 s).
        if (position != null && now - lastTrackAt >= trackSampleIntervalMs) {
            track.add(TripTrackPoint(position.latitude, position.longitude, speed, now))
            lastTrackAt = now
        }
        lastTimestamp = now
        if (position != null) lastPosition = position
        return TickResult(newEvents, updatedCurveList)
    }

    fun finish(endedAtMillis: Long): TripReport {
        finished = true
        closeProfileSegment(endedAtMillis)
        val finalTicks = track.toList()
        val duration = (endedAtMillis - startedAtMillis).coerceAtLeast(totalDurationMs)
        val movingSec = movingDurationMs / 1000.0
        val avgSpeed = if (movingSec > 1.0) (distanceMeters / 1000.0) / (movingSec / 3600.0) else null
        // Fuel consumed is reported only when a real fuel-rate signal was available; a drop in fuel
        // level percentage is not converted to litres without a tank capacity and is never presented as fuel used.
        val fuelConsumed = if (hasFuelRate) fuelLiters else null
        val avgConsumption = if (hasFuelRate && distanceMeters > 50.0 && fuelLiters >= 0.0) fuelLiters / (distanceMeters / 1000.0) * 100.0 else null
        val fuelCost = if (fuelPricePerLiter != null && fuelConsumed != null) fuelConsumed * fuelPricePerLiter else null
        val curveRecords = curves.mapNotNull { completedCurves[it.curveId] }
        val harshCount = events.count { it.type == TripEventType.HARD_BRAKING || it.type == TripEventType.HARSH_ACCELERATION }
        val per100 = if (distanceMeters >= 5_000.0) harshCount / (distanceMeters / 1000.0) * 100.0 else null
        val smoothness = DrivingSmoothness(
            harshEventsPer100Km = per100,
            hardBrakeCount = events.count { it.type == TripEventType.HARD_BRAKING },
            harshAccelCount = events.count { it.type == TripEventType.HARSH_ACCELERATION },
            corneringEvents = events.count { it.type == TripEventType.CORNERING },
            overspeedSeconds = 0.0,
            sufficientData = distanceMeters >= 5_000.0,
        )
        return TripReport(
            tripId = tripId, vehicleId = vehicleId, routeId = routeId, startedAtMillis = startedAtMillis,
            endedAtMillis = endedAtMillis, totalDurationMs = duration, movingDurationMs = movingDurationMs,
            distanceMeters = distanceMeters, averageSpeedKmh = avgSpeed, maxSpeedKmh = maxSpeedKmh,
            fuelConsumedLiters = fuelConsumed, averageConsumptionL100 = avgConsumption, fuelCost = fuelCost,
            fuelPricePerLiter = fuelPricePerLiter, elevationGainMeters = if (hasElevation) elevationGain else null,
            elevationLossMeters = if (hasElevation) elevationLoss else null, curveCount = curveRecords.size,
            curvesByCategory = curveRecords.groupingBy { it.category }.eachCount(), curveRecords = curveRecords,
            hazardCount = hazardsEncountered, events = events.toList(), averageRpm = if (rpmCount > 0) rpmSum / rpmCount else null,
            highRpmDurationMs = highRpmDurationMs, gearChanges = gearChanges, recommendedGearChanges = recommendedGearChanges,
            activeProfileId = profileSegments.lastOrNull()?.profileId ?: currentProfileId, profileSegments = profileSegments.toList(),
            speedDistribution = SPEED_BUCKETS.mapIndexed { i, b -> SpeedBucket(b.third, b.first, b.second, bucketDurations[i]) },
            smoothness = smoothness, track = finalTicks,
        )
    }

    companion object {
        private const val ELEVATION_NOISE_GATE_METERS = 0.5
        /** (minKmh, maxKmhExclusiveOrNull, label) */
        val SPEED_BUCKETS = listOf(
            Triple(0.0, 30.0, "0-30"), Triple(30.0, 50.0, "30-50"), Triple(50.0, 70.0, "50-70"),
            Triple(70.0, 90.0, "70-90"), Triple(90.0, 110.0, "90-110"), Triple(110.0, 130.0, "110-130"),
            Triple(130.0, null, ">130"),
        )
    }
}

// ------------------------------------------------------------------ profile comparison

data class ProfileStats(
    val profileType: ProfileType,
    val tripCount: Int,
    val totalDistanceKm: Double,
    val averageConsumptionL100: Double?,
    val totalFuelLiters: Double?,
    val averageRpm: Double?,
    val highRpmSharePercent: Double?,
    val averageSpeedKmh: Double?,
    val gearChangesPer100Km: Double?,
    val recommendedGearChangesPer100Km: Double?,
    val hardBrakingEvents: Int,
    val harshAccelerationEvents: Int,
    val curveApproachBrakedSharePercent: Double?,
    val averageSmoothnessHarshPer100Km: Double?,
    val averageDurationMinutes: Double,
)

data class ProfileComparison(
    val stats: List<ProfileStats>,
    val comparable: Boolean,
    val notesPt: List<String>,
    val notesEn: List<String>,
)

object ProfileComparisonEngine {
    private fun typeOf(report: TripReport, typeByProfileId: Map<String, ProfileType>): ProfileType? {
        val segmentCounts = report.profileSegments.groupingBy { it.profileId }.eachCount()
        val dominant = segmentCounts.maxByOrNull { it.value }?.key ?: report.activeProfileId
        return typeByProfileId[dominant] ?: typeByProfileId[report.activeProfileId]
    }

    /**
     * Aggregates trips per profile. Comparisons are only marked comparable when every reported
     * profile has at least three trips and at least 30 km; the notes always state that correlation
     * does not prove that a profile causes lower consumption or higher safety.
     */
    fun compare(reports: List<TripReport>, typeByProfileId: Map<String, ProfileType>, builtInTypes: Set<ProfileType> = setOf(ProfileType.SMOOTH, ProfileType.DEFENSIVE, ProfileType.NORMAL, ProfileType.DYNAMIC)): ProfileComparison {
        val grouped = reports.mapNotNull { report -> typeOf(report, typeByProfileId)?.let { it to report } }
            .filter { it.first in builtInTypes || true }
            .groupBy({ it.first }, { it.second })
        val stats = grouped.map { (type, trips) ->
            val distanceKm = trips.sumOf { it.distanceMeters } / 1000.0
            val fuelReports = trips.mapNotNull { r -> r.fuelConsumedLiters?.let { r to it } }
            val fuel = fuelReports.sumOf { it.second }
            val consumption = fuelReports.filter { it.first.distanceMeters > 50.0 }.let { list ->
                val d = list.sumOf { it.first.distanceMeters } / 1000.0
                if (d > 0.0 && list.isNotEmpty()) list.sumOf { it.second } / d * 100.0 else null
            }
            val rpmReports = trips.filter { it.averageRpm != null }
            val avgRpm = rpmReports.takeIf { it.isNotEmpty() }?.let { l -> l.sumOf { it.averageRpm!! * (it.movingDurationMs.coerceAtLeast(1)) } / l.sumOf { it.movingDurationMs.coerceAtLeast(1) } }
            val movingMs = trips.sumOf { it.movingDurationMs }.coerceAtLeast(1L)
            val highRpmShare = if (rpmReports.isNotEmpty()) trips.sumOf { it.highRpmDurationMs }.toDouble() / movingMs * 100.0 else null
            val avgSpeed = trips.mapNotNull { it.averageSpeedKmh }.takeIf { it.isNotEmpty() }?.average()
            val gearPer100 = if (distanceKm > 0.0) trips.sumOf { it.gearChanges } / distanceKm * 100.0 else null
            val recPer100 = if (distanceKm > 0.0) trips.sumOf { it.recommendedGearChanges } / distanceKm * 100.0 else null
            val curveRecords = trips.flatMap { it.curveRecords }.filter { it.entrySpeedKmh != null }
            val brakedShare = if (curveRecords.isNotEmpty()) curveRecords.count { it.brakedBeforeEntry }.toDouble() / curveRecords.size * 100.0 else null
            val per100Values = trips.mapNotNull { it.smoothness.harshEventsPer100Km }
            ProfileStats(
                profileType = type, tripCount = trips.size, totalDistanceKm = distanceKm,
                averageConsumptionL100 = consumption, totalFuelLiters = if (fuelReports.isNotEmpty()) fuel else null,
                averageRpm = avgRpm, highRpmSharePercent = highRpmShare, averageSpeedKmh = avgSpeed,
                gearChangesPer100Km = gearPer100, recommendedGearChangesPer100Km = recPer100,
                hardBrakingEvents = trips.sumOf { it.smoothness.hardBrakeCount },
                harshAccelerationEvents = trips.sumOf { it.smoothness.harshAccelCount },
                curveApproachBrakedSharePercent = brakedShare,
                averageSmoothnessHarshPer100Km = per100Values.takeIf { it.isNotEmpty() }?.average(),
                averageDurationMinutes = trips.map { it.totalDurationMs / 60_000.0 }.average(),
            )
        }.sortedBy { it.profileType.ordinal }
        val comparable = stats.size >= 2 && stats.all { it.tripCount >= 3 && it.totalDistanceKm >= 30.0 }
        val insufficient = stats.filter { it.tripCount < 3 || it.totalDistanceKm < 30.0 }.map { it.profileType.name }
        val notesPt = ArrayList<String>()
        val notesEn = ArrayList<String>()
        if (!comparable) {
            notesPt.add("Dados insuficientes para comparar perfis: são necessárias pelo menos 3 viagens e 30 km por perfil." +
                if (insufficient.isNotEmpty()) " Perfis com amostra insuficiente: ${insufficient.joinToString(", ")}." else "")
            notesEn.add("Insufficient data for profile comparison: at least 3 trips and 30 km per profile are required." +
                if (insufficient.isNotEmpty()) " Profiles with insufficient samples: ${insufficient.joinToString(", ")}." else "")
        }
        notesPt.add("As diferenças observadas descrevem estas viagens e não provam que um perfil seja mais económico ou mais seguro.")
        notesEn.add("Observed differences describe these trips only and do not prove that any profile is more economical or safer.")
        if (stats.any { it.averageConsumptionL100 != null && it.totalDistanceKm < 100.0 }) {
            notesPt.add("Consumo médio baseado em amostras curtas; interprete com cautela.")
            notesEn.add("Average consumption is based on short samples; interpret with caution.")
        }
        return ProfileComparison(stats, comparable, notesPt, notesEn)
    }
}

/** Local data export helpers (JSON and CSV). No network transmission is involved. */
object TripExporter {
    private fun esc(text: String): String = buildString {
        append('"')
        for (c in text) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
            }
        }
        append('"')
    }

    private fun num(value: Double?): String = value?.takeIf { it.isFinite() }?.let { String.format(Locale.US, "%.3f", it) } ?: "null"

    fun toJson(report: TripReport): String = buildString {
        append("{")
        append("\"tripId\":${esc(report.tripId)},")
        append("\"vehicleId\":${esc(report.vehicleId)},")
        append("\"routeId\":${report.routeId?.let(::esc) ?: "null"},")
        append("\"startedAtMillis\":${report.startedAtMillis},")
        append("\"endedAtMillis\":${report.endedAtMillis},")
        append("\"totalDurationMs\":${report.totalDurationMs},")
        append("\"movingDurationMs\":${report.movingDurationMs},")
        append("\"distanceMeters\":${num(report.distanceMeters)},")
        append("\"averageSpeedKmh\":${num(report.averageSpeedKmh)},")
        append("\"maxSpeedKmh\":${num(report.maxSpeedKmh)},")
        append("\"fuelConsumedLiters\":${num(report.fuelConsumedLiters)},")
        append("\"averageConsumptionL100\":${num(report.averageConsumptionL100)},")
        append("\"fuelCost\":${num(report.fuelCost)},")
        append("\"elevationGainMeters\":${num(report.elevationGainMeters)},")
        append("\"elevationLossMeters\":${num(report.elevationLossMeters)},")
        append("\"curveCount\":${report.curveCount},")
        append("\"hazardCount\":${report.hazardCount},")
        append("\"averageRpm\":${num(report.averageRpm)},")
        append("\"highRpmDurationMs\":${report.highRpmDurationMs},")
        append("\"gearChanges\":${report.gearChanges},")
        append("\"recommendedGearChanges\":${report.recommendedGearChanges},")
        append("\"activeProfileId\":${esc(report.activeProfileId)},")
        append("\"activeProfileType\":${esc(report.profileSegments.lastOrNull()?.profileType?.name ?: "")},")
        append("\"events\":[")
        report.events.forEachIndexed { i, e ->
            if (i > 0) append(",")
            append("{\"type\":${esc(e.type.name)},\"timestampMillis\":${e.timestampMillis},\"severity\":${esc(e.severity.name)},\"value\":${num(e.value)},\"unit\":${esc(e.unit)},\"profileId\":${esc(e.profileId)}}")
        }
        append("],")
        append("\"curveRecords\":[")
        report.curveRecords.forEachIndexed { i, c ->
            if (i > 0) append(",")
            append("{\"curveId\":${esc(c.curveId)},\"category\":${esc(c.category.name)},\"direction\":${esc(c.direction.name)},")
            append("\"entrySpeedKmh\":${num(c.entrySpeedKmh)},\"exitSpeedKmh\":${num(c.exitSpeedKmh)},\"minSpeedKmh\":${num(c.minSpeedKmh)},")
            append("\"maxLateralAccelMps2\":${num(c.maxLateralAccelMps2)},\"brakedBeforeEntry\":${c.brakedBeforeEntry},")
            append("\"acceleratedAfterExit\":${c.acceleratedAfterExit},\"durationSeconds\":${num(c.durationSeconds)},")
            append("\"warnedInAdvance\":${c.warnedInAdvance},\"announcementDistanceMeters\":${num(c.announcementDistanceMeters)}}")
        }
        append("],")
        val distribution = report.speedDistribution.joinToString(",") { b -> "{\"label\":${esc(b.label)},\"durationMs\":${b.durationMs}}" }
        append("\"speedDistribution\":[$distribution],")
        val profiles = report.profileSegments.joinToString(",") { p ->
            "{\"profileId\":${esc(p.profileId)},\"startedAtMillis\":${p.startedAtMillis},\"endedAtMillis\":${p.endedAtMillis ?: "null"}}"
        }
        append("\"profileSegments\":[$profiles],")
        val trackJson = report.track.joinToString(",") { t ->
            "{\"lat\":${num(t.latitude)},\"lon\":${num(t.longitude)},\"speedKmh\":${num(t.speedKmh)},\"timestampMillis\":${t.timestampMillis}}"
        }
        append("\"track\":[$trackJson]")
        append("}")
    }

    fun toEventsCsv(report: TripReport): String = buildString {
        appendLine("timestampMillis,type,severity,value,unit,latitude,longitude,profileId")
        for (e in report.events) {
            appendLine(listOf(e.timestampMillis, e.type.name, e.severity.name, String.format(Locale.US, "%.3f", e.value), e.unit, e.latitude ?: "", e.longitude ?: "", e.profileId).joinToString(","))
        }
    }
}
