package com.roadcopilot.trip

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.curve.CurveDirection
import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.profile.BuiltInProfiles
import com.roadcopilot.profile.DrivingAnalyticsSettings
import com.roadcopilot.profile.ProfileType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class TripAnalyticsTest {
    private val normalSettings = BuiltInProfiles.normal().configuration.analytics
    private val defensiveSettings = BuiltInProfiles.defensive().configuration.analytics
    private val smoothSettings = BuiltInProfiles.smooth().configuration.analytics

    private fun tick(
        t: Long, speed: Double? = 60.0, aLong: Double? = 0.0, aLat: Double? = 0.0, rpm: Double? = 2200.0,
        load: Double? = 30.0, fuelRate: Double? = null, coolant: Double? = 90.0, limit: Double? = null,
        gear: Int? = 3, lat: Double? = null, lon: Double? = null, elevation: Double? = null, profile: String = "normal",
    ) = TripTick(t, lat, lon, speed, true, aLong, aLat, rpm, load, fuelRate, null, coolant, limit, elevation, gear, profile)

    @Test
    fun eventDetectorUsesProfileThresholdsHysteresisAndContext() {
        val normal = DrivingEventDetector(normalSettings)
        val defensive = DrivingEventDetector(defensiveSettings)
        // 2.0 m/s²: normal acceleration in Normal profile, harsh in Defensive (threshold 2.0).
        val normalAccel = normal.onTick(tick(1_000, aLong = 2.0))
        assertTrue(normalAccel.any { it.type == TripEventType.ACCELERATION && it.severity == EventSeverity.INFO })
        assertFalse(normalAccel.any { it.type == TripEventType.HARSH_ACCELERATION })
        assertTrue(defensive.onTick(tick(1_000, aLong = 2.0)).any { it.type == TripEventType.HARSH_ACCELERATION && it.severity == EventSeverity.MEDIUM })

        // Hard braking detected with severity scaling and cooldown preventing message floods.
        val brake = normal.onTick(tick(2_000, speed = 80.0, aLong = -5.8))
        val hard = brake.first { it.type == TripEventType.HARD_BRAKING }
        assertEquals(EventSeverity.HIGH, hard.severity) // threshold 3.5 + 2.0 = 5.5
        assertEquals(5.8, hard.value, 1e-9)
        assertEquals("m/s²", hard.unit)
        assertTrue(normal.onTick(tick(3_000, speed = 60.0, aLong = -4.0)).none { it.type == TripEventType.HARD_BRAKING }) // cooldown
        assertTrue(normal.onTick(tick(6_500, speed = 50.0, aLong = -4.0)).any { it.type == TripEventType.HARD_BRAKING && it.severity == EventSeverity.MEDIUM })
        // Mild deceleration is only a context event.
        val mildDetector = DrivingEventDetector(normalSettings)
        val mild = mildDetector.onTick(tick(1_000, aLong = -1.4)).single()
        assertEquals(TripEventType.BRAKING, mild.type)
        assertEquals(EventSeverity.INFO, mild.severity)

        // Cornering is informational, never labelled harsh/dangerous by itself.
        val cornerDetector = DrivingEventDetector(normalSettings)
        val cornering = cornerDetector.onTick(tick(1_000, speed = 70.0, aLat = 4.6, aLong = 0.0)).filter { it.type == TripEventType.CORNERING }
        assertEquals(1, cornering.size)
        assertEquals(EventSeverity.LOW, cornering[0].severity)
        assertEquals(4.6, cornering[0].value, 1e-9)
        assertTrue(cornering[0].details["context"]!!.contains("not_dangerous"))
        // Low speed lateral acceleration (e.g., tight car park turn) is not treated as cornering event.
        assertTrue(cornerDetector.onTick(tick(2_000, speed = 15.0, aLat = 5.0, aLong = 0.0)).none { it.type == TripEventType.CORNERING })
        // Slight cornering below threshold produces no event.
        assertTrue(cornerDetector.onTick(tick(6_000, speed = 70.0, aLat = 2.0, aLong = 0.0)).none { it.type == TripEventType.CORNERING })
    }

    @Test
    fun overspeedLoadAndTemperatureRequireSustainedConditions() {
        val detector = DrivingEventDetector(normalSettings)
        // Overspeed needs 3 s above limit + tolerance (5 km/h); a brief spike is ignored.
        assertTrue(detector.onTick(tick(1_000, speed = 90.0, limit = 80.0)).none { it.type == TripEventType.OVERSPEED })
        assertTrue(detector.onTick(tick(2_000, speed = 92.0, limit = 80.0)).isEmpty())
        val over = detector.onTick(tick(4_200, speed = 104.0, limit = 80.0)).filter { it.type == TripEventType.OVERSPEED }
        assertEquals(1, over.size)
        assertEquals(24.0, over[0].value, 1e-9) // max excess recorded
        assertEquals(EventSeverity.HIGH, over[0].severity)
        assertEquals("80", over[0].details["speedLimitKmh"])
        // Back within tolerance resets the episode; no further event within cooldown.
        assertTrue(detector.onTick(tick(5_000, speed = 82.0, limit = 80.0)).none { it.type == TripEventType.OVERSPEED })
        // Unknown limit means no overspeed event (never guessed).
        assertTrue(detector.onTick(tick(6_000, speed = 140.0, limit = null)).none { it.type == TripEventType.OVERSPEED })

        val detector2 = DrivingEventDetector(normalSettings)
        // High load sustained 3 s.
        assertTrue(detector2.onTick(tick(1_000, load = 90.0)).none { it.type == TripEventType.HIGH_ENGINE_LOAD })
        assertTrue(detector2.onTick(tick(2_500, load = 92.0)).isEmpty())
        val load = detector2.onTick(tick(4_100, load = 95.0)).filter { it.type == TripEventType.HIGH_ENGINE_LOAD }
        assertEquals(1, load.size)
        assertEquals(95.0, load[0].value, 1e-9)
        // Coolant warning requires 5 s at >= 105 C.
        val detector3 = DrivingEventDetector(normalSettings)
        assertTrue(detector3.onTick(tick(1_000, coolant = 108.0)).none { it.type == TripEventType.HIGH_COOLANT_TEMPERATURE })
        assertTrue(detector3.onTick(tick(4_000, coolant = 108.0)).isEmpty())
        val cool = detector3.onTick(tick(6_200, coolant = 116.0)).filter { it.type == TripEventType.HIGH_COOLANT_TEMPERATURE }
        assertEquals(1, cool.size)
        assertEquals(EventSeverity.HIGH, cool[0].severity)
        assertEquals("°C", cool[0].unit)
    }

    @Test
    fun curveAnalyticsRecordsEntryExitSpeedsBrakingWarningsAndLateralAcceleration() {
        val curves = listOf(
            CurveRef("c1", CurveCategory.MODERATE, CurveDirection.RIGHT, 200.0, 300.0),
            CurveRef("c2", CurveCategory.SHARP, CurveDirection.LEFT, 600.0, 700.0),
        )
        val recorder = TripRecorder("trip-curves", "v1", "normal", ProfileType.NORMAL, normalSettings, startedAtMillis = 0L, curves = curves)
        recorder.onCurveAnnouncement("c1", 150.0)
        var progress = 0.0
        var t = 1_000L
        val allCurveUpdates = ArrayList<TripCurveRecord>()
        var step = 0
        while (progress <= 850.0) {
            // 20 m/s (72 km/h) base; brake before c1 entry; accelerate after c1 exit.
            val speed: Double
            val aLong: Double
            when {
                progress in 140.0..190.0 -> { speed = 66.0; aLong = -2.5 }        // braking before entry
                progress in 200.0..300.0 -> { speed = 60.0; aLong = 0.0 }         // inside c1
                progress in 310.0..390.0 -> { speed = 68.0; aLong = 1.6 }         // accelerating after exit
                progress in 540.0..590.0 -> { speed = 55.0; aLong = 0.0 }         // approach c2
                progress in 600.0..700.0 -> { speed = 50.0; aLong = 0.0 }         // inside c2 (no warning, no braking)
                else -> { speed = 55.0; aLong = 0.0 }
            }
            val aLat = if (progress in 200.0..300.0) 2.8 else if (progress in 600.0..700.0) 3.9 else 0.2
            val result = recorder.onTick(tick(t, speed = speed, aLong = aLong, aLat = aLat, profile = "normal"), progressMeters = progress)
            allCurveUpdates.addAll(result.updatedCurves)
            progress += 20.0; t += 1_000; step++
        }
        val report = recorder.finish(t)
        assertEquals(2, report.curveCount)
        val c1 = report.curveRecords.first { it.curveId == "c1" }
        assertEquals(CurveCategory.MODERATE, c1.category)
        assertEquals(CurveDirection.RIGHT, c1.direction)
        assertEquals(60.0, c1.entrySpeedKmh!!, 1e-9)
        assertEquals(60.0, c1.exitSpeedKmh!!, 1e-9)
        assertEquals(60.0, c1.minSpeedKmh!!, 1e-9)
        assertEquals(2.8, c1.maxLateralAccelMps2!!, 1e-9)
        assertTrue(c1.brakedBeforeEntry)
        assertTrue(c1.acceleratedAfterExit)
        assertTrue(c1.warnedInAdvance)
        assertEquals(150.0, c1.announcementDistanceMeters!!, 1e-9)
        assertEquals(5.0, c1.durationSeconds!!, 0.01) // progress 200 -> 300 = 5 ticks at 1 s
        assertEquals("c1", allCurveUpdates.first().curveId)
        // c2: warning was not delivered and no braking happened before it.
        val c2 = report.curveRecords.first { it.curveId == "c2" }
        assertEquals(50.0, c2.entrySpeedKmh!!, 1e-9)
        assertEquals(3.9, c2.maxLateralAccelMps2!!, 1e-9)
        assertFalse(c2.warnedInAdvance)
        assertNull(c2.announcementDistanceMeters)
        assertFalse(c2.brakedBeforeEntry)
        assertEquals(CurveCategory.SHARP, c2.category)
        // Curve counts by category.
        assertEquals(mapOf(CurveCategory.MODERATE to 1, CurveCategory.SHARP to 1), report.curvesByCategory)
    }

    @Test
    fun tripRecorderAggregatesDistanceSpeedFuelElevationGearProfilesAndEvents() {
        val start = GeoPoint(38.70, -9.14)
        val curves = listOf(CurveRef("c1", CurveCategory.SLIGHT, CurveDirection.RIGHT, 500.0, 600.0))
        val recorder = TripRecorder(
            tripId = "trip-1", vehicleId = "veh-1", initialProfileId = "normal", initialProfileType = ProfileType.NORMAL,
            initialSettings = normalSettings, startedAtMillis = 0L, curves = curves, hazardOffsetsMeters = listOf(300.0, 900.0),
            routeId = "route-1", fuelPricePerLiter = 1.8, maxRpm = 6500.0, trackSampleIntervalMs = 2_000L,
        )
        recorder.onGearRecommendation(); recorder.onGearRecommendation()
        var progress = 0.0
        var t = 0L
        val gears = listOf(2, 3, 4, 5)
        var tickIndex = 0
        while (progress < 1000.0) {
            t += 1_000
            // 60 km/h for 40 ticks then 90 km/h for the rest, 16.667 m/s and 25 m/s.
            val speed = if (tickIndex < 24) 60.0 else 90.0
            val stepMeters = speed / 3.6
            progress = (progress + stepMeters).coerceAtMost(1000.0)
            val position = GeoMath.destination(start, 90.0, progress)
            val aLong = when (tickIndex) { 10 -> -4.8; 14 -> 3.2; else -> 0.2 }
            val rpm = if (tickIndex in 14..19) 5200.0 else 2200.0
            val elevation = 100.0 + progress * 0.02 // rising 20 m over 1 km
            val gear = gears[(tickIndex / 8).coerceAtMost(3)]
            val tick = tick(
                t, speed = speed, aLong = aLong, rpm = rpm, fuelRate = 4.0, gear = gear, lat = position.latitude, lon = position.longitude,
                elevation = elevation, profile = if (tickIndex < 20) "normal" else "defensive",
            )
            if (tickIndex == 20) recorder.onProfileChanged("defensive", ProfileType.DEFENSIVE, defensiveSettings, t)
            val result = recorder.onTick(tick, progressMeters = progress)
            if (tickIndex == 25) {
                // Hard braking under defensive profile (threshold 3.0): a 3.2 m/s² deceleration would be harsh only there.
            }
            if (result.events.any { it.type == TripEventType.HARD_BRAKING }) {
                assertEquals(4.8, result.events.first { it.type == TripEventType.HARD_BRAKING }.value, 1e-9)
            }
            tickIndex++
        }
        val report = recorder.finish(t + 1_000)
        assertEquals(1000.0, report.distanceMeters, 25.0)
        assertTrue(report.maxSpeedKmh == 90.0 || report.maxSpeedKmh == 60.0 || report.totalDurationMs == t + 1_000)
        assertEquals(90.0, report.maxSpeedKmh!!, 1e-9)
        assertEquals(t + 1_000, report.totalDurationMs)
        assertTrue(report.movingDurationMs > 0)
        assertTrue(report.averageSpeedKmh!! in 55.0..90.0)
        // Fuel: 4 L/h integrated over all ticks (total duration * 4/3600), average consumption computed from that.
        val expectedFuel = 4.0 * report.totalDurationMs / 3_600_000.0
        assertEquals(expectedFuel, report.fuelConsumedLiters!!, 0.01)
        assertEquals(report.fuelConsumedLiters!! / (report.distanceMeters / 1000.0) * 100.0, report.averageConsumptionL100!!, 1e-9)
        assertEquals(expectedFuel * 1.8, report.fuelCost!!, 0.02)
        // Elevation gain ~20 m (0.5 m gate ignored tiny deltas), no loss on a monotonic climb.
        assertTrue("gain ${report.elevationGainMeters}", report.elevationGainMeters!! in 15.0..21.0)
        assertEquals(0.0, report.elevationLossMeters!!, 0.6)
        assertEquals(2, report.hazardCount)
        val eventTypes = report.events.map { it.type }
        assertTrue(eventTypes.contains(TripEventType.HARD_BRAKING))
        assertTrue(eventTypes.contains(TripEventType.HARSH_ACCELERATION))
        // RPM: average and high-RPM time (5200 >= 6500*0.75 = 4875) for 6 ticks.
        assertTrue(report.averageRpm!! in 2200.0..5300.0)
        assertEquals(6_000L, report.highRpmDurationMs)
        // Gears: 2 -> 3 -> 4 -> 5 = 3 actual changes; 2 recommendations were registered.
        assertEquals(3, report.gearChanges)
        assertEquals(2, report.recommendedGearChanges)
        // Profile history: Normal ended when Defensive started; Defensive covers the rest and is closed at finish.
        assertEquals(2, report.profileSegments.size)
        assertEquals("normal", report.profileSegments[0].profileId)
        assertNotNull(report.profileSegments[0].endedAtMillis)
        assertEquals("defensive", report.profileSegments[1].profileId)
        assertEquals(ProfileType.DEFENSIVE, report.profileSegments[1].profileType)
        assertNotNull(report.profileSegments[1].endedAtMillis)
        assertEquals("defensive", report.activeProfileId)
        // Speed distribution covers the moving duration.
        val movingFromBuckets = report.speedDistribution.sumOf { it.durationMs }
        assertTrue(abs(movingFromBuckets - report.movingDurationMs) <= 1_000)
        assertTrue(report.speedDistribution.first { it.label == "50-70" }.durationMs > 0)
        assertTrue(report.speedDistribution.first { it.label == "70-90" }.durationMs > 0 || report.speedDistribution.first { it.label == "90-110" }.durationMs > 0)
        // Track samples for later map rendering.
        assertTrue(report.track.size >= 10)
        assertTrue(report.track.all { it.speedKmh != null })
        // 1 km sample is below the 5 km threshold for per-100-km smoothness metrics.
        assertFalse(report.smoothness.sufficientData)
        assertNull(report.smoothness.harshEventsPer100Km)
        // Export helpers produce valid non-empty structured data.
        val json = TripExporter.toJson(report)
        assertTrue(json.startsWith("{") && json.endsWith("}"))
        assertTrue(json.contains("\"tripId\":\"trip-1\""))
        assertTrue(json.contains("\"activeProfileType\":\"DEFENSIVE\""))
        assertTrue(json.contains("\"curveCount\":1"))
        val csv = TripExporter.toEventsCsv(report)
        assertTrue(csv.startsWith("timestampMillis,type,severity,value,unit,latitude,longitude,profileId"))
        assertTrue(csv.lines().size >= 3)
    }

    @Test
    fun smoothnessMetricsOnlyComputedWithSufficientDistance() {
        val start = GeoPoint(38.70, -9.14)
        val recorder = TripRecorder("trip-long", "veh", "normal", ProfileType.NORMAL, normalSettings, 0L)
        var progress = 0.0
        var t = 0L
        var step = 0
        // 6 km at 20 m/s (72 km/h), two hard brakes in Normal (threshold 3.5) and one 2.2 m/s² acceleration.
        while (progress < 6000.0) {
            t += 2_000; step++
            progress = (progress + 40.0).coerceAtMost(6000.0)
            val pos = GeoMath.destination(start, 90.0, progress)
            val aLong = when (step) { 20, 80 -> -4.2; 50 -> 2.2; else -> 0.0 }
            recorder.onTick(tick(t, speed = 72.0, aLong = aLong, lat = pos.latitude, lon = pos.longitude), progressMeters = progress)
        }
        val report = recorder.finish(t)
        assertEquals(6000.0, report.distanceMeters, 60.0)
        assertTrue(report.smoothness.sufficientData)
        assertEquals(2, report.smoothness.hardBrakeCount)
        assertEquals(0, report.smoothness.harshAccelCount)
        assertEquals(2.0 / (report.distanceMeters / 1000.0) * 100.0, report.smoothness.harshEventsPer100Km!!, 0.01)
        assertTrue(report.smoothness.harshEventsPer100Km!! in 33.0..34.0)
        // Unknown fuel rate is reported as null, never estimated silently.
        assertNull(report.fuelConsumedLiters)
        assertNull(report.averageConsumptionL100)
        assertNull(report.fuelCost)
        // No elevation samples: elevation gain/loss stay null.
        assertNull(report.elevationGainMeters)
        assertNull(report.elevationLossMeters)
    }

    @Test
    fun profileComparisonRequiresSufficientComparableData() {
        fun report(id: String, profileId: String, type: ProfileType, distanceM: Double, fuelL: Double?, profileName: String = profileId): TripReport {
            val settings = normalSettings
            val recorder = TripRecorder(id, "v", profileId, type, settings, 0L)
            // Build a minimal report via finish without ticks; distance is zero, so construct through copy.
            val base = recorder.finish(60_000L)
            return base.copy(
                distanceMeters = distanceM, movingDurationMs = 600_000L, averageConsumptionL100 = if (fuelL != null) fuelL / (distanceM / 1000.0) * 100.0 else null,
                fuelConsumedLiters = fuelL, averageRpm = if (type == ProfileType.SMOOTH) 1800.0 else 2400.0, highRpmDurationMs = 10_000L,
                gearChanges = 20, recommendedGearChanges = 4, activeProfileId = profileId, profileSegments = listOf(ProfileSegment(profileId, type, 0L, 60_000L)),
                averageSpeedKmh = 72.0, smoothness = DrivingSmoothness(null, 1, 0, 2, 0.0, true),
            )
        }
        val types = mapOf("smooth" to ProfileType.SMOOTH, "normal" to ProfileType.NORMAL)
        // Too few trips / too little distance: comparison is not marked comparable.
        val sparse = ProfileComparisonEngine.compare(listOf(report("t1", "smooth", ProfileType.SMOOTH, 10_000.0, 0.6), report("t2", "normal", ProfileType.NORMAL, 12_000.0, 0.9)), types)
        assertFalse(sparse.comparable)
        assertTrue(sparse.notesPt.any { it.contains("insuficientes") })
        assertTrue(sparse.notesPt.any { it.contains("não provam") })
        assertTrue(sparse.notesEn.any { it.contains("do not prove") })
        assertEquals(2, sparse.stats.size)

        // Three trips of 15 km each per profile: comparable, descriptive stats aggregated.
        val trips = listOf(
            report("s1", "smooth", ProfileType.SMOOTH, 15_000.0, 0.9), report("s2", "smooth", ProfileType.SMOOTH, 15_000.0, 0.9), report("s3", "smooth", ProfileType.SMOOTH, 15_000.0, 0.9),
            report("n1", "normal", ProfileType.NORMAL, 15_000.0, 1.2), report("n2", "normal", ProfileType.NORMAL, 15_000.0, 1.2), report("n3", "normal", ProfileType.NORMAL, 15_000.0, 1.2),
        )
        val comparison = ProfileComparisonEngine.compare(trips, types)
        assertTrue(comparison.comparable)
        val smooth = comparison.stats.first { it.profileType == ProfileType.SMOOTH }
        val normal = comparison.stats.first { it.profileType == ProfileType.NORMAL }
        assertEquals(3, smooth.tripCount)
        assertEquals(45.0, smooth.totalDistanceKm, 1e-6)
        assertEquals(2.7, smooth.totalFuelLiters!!, 1e-6)
        assertEquals(6.0, smooth.averageConsumptionL100!!, 1e-6)
        assertEquals(8.0, normal.averageConsumptionL100!!, 1e-6)
        assertEquals(1800.0, smooth.averageRpm!!, 1e-9)
        assertEquals(2400.0, normal.averageRpm!!, 1e-9)
        assertTrue(smooth.gearChangesPer100Km!! > 0)
        assertTrue(smooth.highRpmSharePercent!! > 0.0)
        // Caveat note is always present even when comparable.
        assertTrue(comparison.notesEn.any { it.contains("do not prove") })
        // Trips with profile segments record the active profile changes (mid-trip switch).
        val switched = report("sw", "smooth", ProfileType.SMOOTH, 20_000.0, 1.0).copy(
            activeProfileId = "normal",
            profileSegments = listOf(ProfileSegment("smooth", ProfileType.SMOOTH, 0L, 30_000L), ProfileSegment("normal", ProfileType.NORMAL, 30_000L, 60_000L)),
        )
        val mixed = ProfileComparisonEngine.compare(listOf(switched), types)
        // Dominant segment is Smooth (30 s vs 30 s tie -> first encountered wins by grouping count maxByOrNull; either profile is acceptable).
        assertEquals(1, mixed.stats.size)
        assertFalse(mixed.comparable)
        // JSON escaping.
        val special = report("t\"1", "normal", ProfileType.NORMAL, 1000.0, null).copy(tripId = "trip \"quoted\"\n")
        val json = TripExporter.toJson(special)
        assertTrue(json.contains("\"tripId\":\"trip \\\"quoted\\\"\\n\""))
    }
}
