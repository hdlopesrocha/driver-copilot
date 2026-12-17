package com.roadcopilot.copilot

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.curve.CurveProvenance
import com.roadcopilot.gear.GearAdvisorResult
import com.roadcopilot.gear.GearShiftAdvisor
import com.roadcopilot.gear.GearSource
import com.roadcopilot.gear.RecommendationType
import com.roadcopilot.gear.RoadContext
import com.roadcopilot.gear.UpcomingCurveInfo
import com.roadcopilot.gear.VehicleOperatingState
import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.Polyline
import com.roadcopilot.hazard.ElevationSample
import com.roadcopilot.hazard.HazardType
import com.roadcopilot.hazard.OsmCorridor
import com.roadcopilot.hazard.OsmWay
import com.roadcopilot.hazard.RoadTags
import com.roadcopilot.navigation.RouteSimulator
import com.roadcopilot.navigation.RouteTracker
import com.roadcopilot.profile.BuiltInProfiles
import com.roadcopilot.profile.DrivingProfile
import com.roadcopilot.profile.DrivingProfileEngine
import com.roadcopilot.road.RouteAnalysisRequest
import com.roadcopilot.road.RouteAnalyzer
import com.roadcopilot.trip.CurveRef
import com.roadcopilot.trip.TripRecorder
import com.roadcopilot.trip.TripTick
import com.roadcopilot.vehicle.ParameterId
import com.roadcopilot.vehicle.TelemetrySample
import com.roadcopilot.vehicle.TelemetrySource
import com.roadcopilot.vehicle.TelemetryStatus
import com.roadcopilot.vehicle.TransmissionType
import com.roadcopilot.vehicle.VehicleConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import com.roadcopilot.geo.toDegrees
import com.roadcopilot.geo.toRadians

/**
 * End-to-end JVM integration of the acceptance scenario: an offline journey (no network: geometry,
 * synthetic OSM corridor and elevation profile are provided locally), Defensive driving profile,
 * simulated vehicle with mock telemetry, curve and hazard announcements, gear advice and a final
 * trip report. No Android or network dependency is used.
 */
class OfflineJourneyIntegrationTest {
    private val origin = GeoPoint(38.70, -9.14)

    private fun buildGeometry(): List<GeoPoint> {
        var pos = origin; var heading = 90.0
        val pts = mutableListOf(origin)
        fun straight(m: Double) { var r = m; while (r > 1e-9) { val ds = minOf(5.0, r); pos = GeoMath.destination(pos, heading, ds); pts.add(pos); r -= ds } }
        fun arc(radius: Double, deg: Double) { var r = abs(toRadians(deg)) * radius; while (r > 1e-9) { val ds = minOf(2.0, r); heading += toDegrees(ds / radius); pos = GeoMath.destination(pos, heading, ds); pts.add(pos); r -= ds } }
        straight(80.0)
        arc(150.0, 75.0)      // moderate curve ~80..276 m
        straight(420.0)       // ~276..696 m (steep descent starts at 350 m)
        arc(60.0, 68.0)       // sharp curve ~696..767 m after the descent
        straight(330.0)       // to ~1097 m
        return pts
    }

    @Test
    fun offlineDefensiveJourneyAnnouncesEveryCurveAndHazardGivesGearAdviceAndProducesTripReport() {
        val geometry = buildGeometry()
        val total = Polyline.lengthMeters(geometry)
        val corridor = OsmCorridor(
            ways = listOf(
                OsmWay(1, Polyline.slice(geometry, 0.0, 600.0), RoadTags(mapOf("highway" to "secondary", "name" to "Estrada A", "maxspeed" to "70", "oneway" to "no"))),
                OsmWay(2, Polyline.slice(geometry, 600.0, total), RoadTags(mapOf("highway" to "unclassified", "name" to "Estrada B", "maxspeed" to "50", "surface" to "asphalt", "oneway" to "no"))),
            ),
            source = "offline-test-corridor",
        )
        val elevation = (0..(total / 25.0).toInt()).map { i ->
            val d = i * 25.0
            val e = when { d <= 350.0 -> 100.0; d <= 750.0 -> 100.0 - (d - 350.0) * 0.08; else -> 68.0 }
            ElevationSample(d, e)
        }
        // Offline analysis: everything comes from local inputs, no network provider is called.
        val request = RouteAnalysisRequest("route-offline", geometry, corridor = corridor, elevationSamples = elevation, curveProvenance = CurveProvenance.OSM_ROUTE_GEOMETRY, nowMillis = 1_000L)
        val analysis = RouteAnalyzer().analyze(request)
        assertEquals(2, analysis.curves.size)
        assertTrue(analysis.curves.any { it.curve.category == CurveCategory.SHARP || it.curve.category == CurveCategory.VERY_SHARP })
        assertTrue(analysis.dataQuality.matchedWayFraction > 0.9)
        assertTrue(analysis.dataQuality.corridorAvailable && analysis.dataQuality.elevationAvailable)
        assertEquals(70.0, analysis.speedLimitAt(50.0)!!, 1e-9)

        // Defensive profile selected by the driver (policy comes from the profile engine).
        val defensive: DrivingProfile = BuiltInProfiles.defensive()
        val policy = DrivingProfileEngine(defensive).resolveCopilotPolicy()
        val engine = CopilotEngine(policy)
        engine.onRoute(analysis, 1L)

        val vehicle = VehicleConfig(
            id = "manual-test", name = "Veículo de teste", transmissionType = TransmissionType.MANUAL, maxRpm = 6500.0, idleRpm = 800.0,
            gearCount = 6, gearRatios = listOf(3.5, 2.1, 1.4, 1.0, 0.8, 0.65), finalDriveRatio = 4.0, fuelType = com.roadcopilot.vehicle.FuelType.PETROL,
        )
        val gearAdvisor = GearShiftAdvisor()
        val tripId = "trip-offline-1"
        val recorder = TripRecorder(
            tripId = tripId, vehicleId = "vehicle-1", initialProfileId = defensive.profileId, initialProfileType = defensive.profileType,
            initialSettings = defensive.configuration.analytics, startedAtMillis = 1_000L,
            curves = analysis.curves.map { CurveRef(it.id, it.curve.category, it.curve.direction, it.entryOffsetMeters, it.exitOffsetMeters) },
            hazardOffsetsMeters = analysis.hazards.mapNotNull { it.startOffsetMeters }, routeId = "route-offline",
            fuelPricePerLiter = 1.8, maxRpm = vehicle.maxRpm,
        )
        val tracker = RouteTracker("route-offline", geometry)
        val simulator = RouteSimulator(geometry, initialSpeedKmh = 50.0, noiseMeters = 1.5)
        val spoken = ArrayList<SpeechRequest>()
        val gearRecommendations = ArrayList<com.roadcopilot.gear.GearRecommendation>()
        var progressMeters = 0.0
        var lastRpm = 2000.0
        var lastGear = 3

        var now = 1_000L
        var guard = 0
        while (!simulator.finished && guard++ < 400) {
            now += 1_000
            simulator.speedKmh = if (simulator.progressMeters > 720.0 && simulator.progressMeters < 820.0) 38.0 else 55.0
            val fix = simulator.advance(1.0)!!
            val progress = tracker.onFix(fix)
            progressMeters = progress.progressMeters
            val speedKmh = fix.speedMps!! * 3.6
            // Mock vehicle telemetry derived deterministically from speed (clearly simulated).
            lastGear = when { speedKmh < 25 -> 2; speedKmh < 45 -> 3; speedKmh < 65 -> 4; else -> 5 }
            lastRpm = (vehicle.expectedRpmFor(speedKmh.coerceAtLeast(5.0), lastGear) ?: 1800.0).coerceIn(800.0, 6400.0)
            val simSamples = mapOf(
                ParameterId.VEHICLE_SPEED to TelemetrySample(ParameterId.VEHICLE_SPEED, speedKmh, ParameterId.VEHICLE_SPEED.unit, TelemetrySource.SIMULATION, now, TelemetryStatus.AVAILABLE),
                ParameterId.ENGINE_RPM to TelemetrySample(ParameterId.ENGINE_RPM, lastRpm, ParameterId.ENGINE_RPM.unit, TelemetrySource.SIMULATION, now, TelemetryStatus.AVAILABLE),
                ParameterId.ENGINE_LOAD to TelemetrySample(ParameterId.ENGINE_LOAD, 38.0, ParameterId.ENGINE_LOAD.unit, TelemetrySource.SIMULATION, now, TelemetryStatus.AVAILABLE),
                ParameterId.THROTTLE_POSITION to TelemetrySample(ParameterId.THROTTLE_POSITION, 24.0, ParameterId.THROTTLE_POSITION.unit, TelemetrySource.SIMULATION, now, TelemetryStatus.AVAILABLE),
                ParameterId.CURRENT_GEAR to TelemetrySample(ParameterId.CURRENT_GEAR, lastGear.toDouble(), ParameterId.CURRENT_GEAR.unit, TelemetrySource.SIMULATION, now, TelemetryStatus.AVAILABLE),
            )
            val roadContext = RoadContext(
                gradientPercent = analysis.elevationProfile?.gradientAt(progressMeters),
                upcomingCurve = analysis.curves.firstOrNull { it.entryOffsetMeters >= progressMeters - 2.0 && it.entryOffsetMeters - progressMeters <= 400.0 }?.let { rc ->
                    UpcomingCurveInfo(rc.id, rc.curve.category, rc.curve.direction, (rc.entryOffsetMeters - progressMeters).coerceAtLeast(0.0), rc.curve.minRadiusMeters, true, progressMeters in rc.entryOffsetMeters..rc.exitOffsetMeters, rc.curve.confidence)
                },
                upcomingSteepDescent = analysis.hazards.any { it.type == HazardType.STEEP_DESCENT && (it.startOffsetMeters ?: 0.0) - progressMeters <= 350.0 && (it.endOffsetMeters ?: 0.0) >= progressMeters },
            )
            val operating = VehicleOperatingState(
                rpm = lastRpm, speedKmh = speedKmh, currentGear = lastGear, gearSource = GearSource.SIMULATION,
                throttlePercent = 24.0, acceleratorPercent = 24.0, engineLoadPercent = 38.0, coolantTempC = 90.0,
                longitudinalAccelerationMps2 = 0.2, timestampMillis = now,
            )
            val gearResult: GearAdvisorResult = gearAdvisor.evaluate(operating, roadContext, vehicle, defensive)
            gearResult.recommendation?.let { rec ->
                if (gearResult.newRecommendation) {
                    gearRecommendations.add(rec)
                    if (gearResult.shouldSpeak) {
                        val speech = engine.announceGearAdvice(gearResult.voiceTextPt, gearResult.voiceTextEn, now, gearResult.voiceKey ?: rec.recommendationId)
                        if (speech != null) recorder.onGearRecommendation()
                    }
                }
                // Safety invariant: no recommendation ever asks for a gear that overspeeds the engine.
                val suggested = rec.suggestedGear
                val current = rec.currentGear
                if (rec.type == RecommendationType.SHIFT_DOWN && suggested != null && current != null) {
                    val predicted = vehicle.predictedRpmAfterShift(rec.currentRpm ?: lastRpm, current, suggested)
                    if (predicted != null) assertTrue(predicted <= vehicle.safeMaxRpm() * 0.88 + 1e-6)
                }
                assertFalse(rec.suggestionWouldOverRev(vehicle))
            }
            // Copilot scheduling (instant speech: drain queue each second).
            val newRequests = engine.onVehicleState(CopilotVehicleState(now, progressMeters, fix.speedMps!!))
            for (req in newRequests) req.curveId?.let { id -> if (req.stage != AnnouncementStage.COMPLETION) recorder.onCurveAnnouncement(id, req.scheduledDistanceMeters ?: 0.0) }
            while (true) {
                val req = engine.queue.next() ?: break
                spoken.add(req)
            }
            val tick = TripTick(
                timestampMillis = now, latitude = fix.latitude, longitude = fix.longitude, speedKmh = speedKmh, speedValid = true,
                longitudinalAccelMps2 = if (simulator.speedKmh < 40.0) -1.8 else 0.2, lateralAccelMps2 = if (progressMeters in 80.0..276.0) 2.0 else 0.3,
                rpm = lastRpm, engineLoadPercent = 38.0, fuelRateLph = 3.8, fuelLevelPercent = 60.0, coolantTempC = 90.0,
                speedLimitKmh = analysis.speedLimitAt(progressMeters), roadElevationMeters = analysis.elevationProfile?.elevationAt(progressMeters),
                currentGear = lastGear, profileId = defensive.profileId,
            )
            recorder.onTick(tick, progressMeters = progressMeters)
        }
        val report = recorder.finish(now + 1_000L)

        // 1) Every curve was announced before its entry, in Portuguese with Defensive detail.
        val curveSpeech = spoken.filter { it.targetType == SpeechTargetType.CURVE && it.curveId != null && it.stage != AnnouncementStage.COMPLETION }
        for (rc in analysis.curves) {
            val forCurve = curveSpeech.filter { it.curveId == rc.id }
            assertTrue("curve ${rc.id} not announced", forCurve.isNotEmpty())
            assertTrue(forCurve.first().scheduledDistanceMeters!! >= 0.0)
            assertTrue(forCurve.all { it.language == "pt-PT" && it.mustBeSpoken })
        }
        // 2) Hazards from the offline corridor/elevation were announced with provenance-correct wording.
        val hazardTypes = analysis.hazards.associateBy { it.type }
        assertTrue(hazardTypes.containsKey(HazardType.STEEP_DESCENT))
        assertNotNull(hazardTypes[HazardType.DESCENT_BEFORE_SHARP_CURVE])
        assertTrue(spoken.any { it.text.contains("Descida acentuada") })
        assertTrue(spoken.any { it.text.contains("descida acentuada antes de uma curva apertada") || it.text.contains("Descida acentuada antes de uma curva apertada") })
        val descentSpeech = spoken.first { it.category == AnnouncementCategory.ELEVATION && it.text.contains("Descida acentuada") }
        assertEquals(AnnouncementCategory.ELEVATION, descentSpeech.category)
        // 3) Gear advice was generated and spoken (informational priority) and stayed within engine limits.
        assertTrue(gearRecommendations.isNotEmpty())
        val gearSpeech = spoken.filter { it.category == AnnouncementCategory.GEAR_ADVICE || it.targetType == SpeechTargetType.GEAR }
        assertTrue(gearSpeech.isNotEmpty())
        assertTrue(gearSpeech.all { it.priority == AnnouncementPriority.INFO_VEHICLE_UPDATE })
        assertTrue(gearRecommendations.all { (it.predictedRpm ?: 0.0) <= vehicle.maxRpm * 0.90 })
        // 4) Trip report contains the curves, hazards, fuel estimates and the active profile.
        assertEquals(2, report.curveCount)
        assertTrue(report.curveRecords.all { it.warnedInAdvance })
        assertTrue("hazardCount ${report.hazardCount} of ${analysis.hazards.size}", report.hazardCount >= 2)
        assertTrue(report.distanceMeters in 900.0..1250.0)
        assertTrue(report.fuelConsumedLiters!! > 0.0)
        assertTrue(report.averageConsumptionL100!! > 0.0)
        assertTrue(report.averageRpm!! > 800.0)
        assertTrue(report.gearChanges >= 1)
        assertEquals(defensive.profileId, report.activeProfileId)
        assertEquals(1, report.profileSegments.size)
        assertEquals("Defensive Driving", report.profileSegments[0].profileType?.let { com.roadcopilot.profile.DrivingProfiles.builtInFor(it).name })
        assertFalse(report.events.any { it.type == com.roadcopilot.trip.TripEventType.CORNERING && it.severity == com.roadcopilot.trip.EventSeverity.HIGH })
    }
}

private fun com.roadcopilot.gear.GearRecommendation.suggestionWouldOverRev(vehicle: VehicleConfig): Boolean {
    val suggested = suggestedGear ?: return false
    val current = currentGear ?: return false
    val rpm = currentRpm ?: return false
    val predicted = vehicle.predictedRpmAfterShift(rpm, current, suggested) ?: return false
    return predicted > vehicle.safeMaxRpm()
}
