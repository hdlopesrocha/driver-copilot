package com.roadcopilot.intelligence

import com.roadcopilot.copilot.AnnouncementCategory
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.profile.BuiltInProfiles
import com.roadcopilot.routing.Route
import com.roadcopilot.routing.RoutingProfile
import com.roadcopilot.vehicle.VehicleConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ReplayMemoryRouteSimulatorTest {
    private val normal = BuiltInProfiles.normal()

    // ------------------------------------------------------------------ Road memory

    @Test
    fun roadMemoryLearnsRecurringFeaturesAndSuggestsRelevantMemories() {
        val now = Instant.parse("2026-03-10T09:00:00Z").toEpochMilli()
        val geometry = PathBuilder().straight(80.0).arc(40.0, 95.0).straight(450.0).build()
        val analysis = analyzeTestRoute(geometry, tags = mapOf("surface" to "gravel", "ford" to "yes"))
        val memory = RoadIntelligenceMemory()
        val added = memory.recordFromTrip(analysis, setOf("RAIN"), now)
        assertTrue("added=$added entries=${memory.activeEntries().map { it.kind }}", added > 0)
        val kinds = memory.activeEntries().map { it.kind }.toSet()
        assertTrue(kinds.contains(RoadMemoryKind.SHARP_CURVE))
        assertTrue(kinds.contains(RoadMemoryKind.POOR_SURFACE))
        assertTrue(memory.allSegments().isNotEmpty())
        assertTrue(memory.countsByKind().isNotEmpty())

        val sharpEntry = memory.activeEntries().first { it.kind == RoadMemoryKind.SHARP_CURVE }
        val initialConfidence = sharpEntry.confidence
        // Same-day second observation increases count but not day coverage.
        val second = memory.recordFromTrip(analysis, setOf("RAIN"), now + 3_600_000L)
        assertTrue(second > 0)
        val afterSecond = memory.activeEntries().first { it.kind == RoadMemoryKind.SHARP_CURVE }
        assertEquals(2, afterSecond.observationCount)
        assertTrue(afterSecond.confidence > initialConfidence)
        // Observation on a different day adds day coverage.
        memory.recordFromTrip(analysis, emptySet(), now + 86_400_000L)
        val afterThird = memory.activeEntries().first { it.kind == RoadMemoryKind.SHARP_CURVE }
        assertEquals(3, afterThird.observationCount)
        assertTrue(afterThird.dayKeys.size >= 2)
        assertTrue(afterThird.confidence >= afterSecond.confidence)

        // Suggestions for the road ahead include structural memory and distance text.
        val suggestions = memory.suggestionsFor(analysis, 0.0, 500.0, conditions = emptySet(), nowMillis = now + 2 * 86_400_000L, max = 5)
        val sharpSuggestion = suggestions.firstOrNull { it.kind == RoadMemoryKind.SHARP_CURVE }
        assertNotNull("suggestions=${suggestions.map { it.kind }}", sharpSuggestion)
        assertTrue(sharpSuggestion!!.textPt.startsWith("Memória local"))
        assertTrue(sharpSuggestion.textPt.contains("observado"))
        assertTrue(sharpSuggestion.distanceAheadMeters >= 0.0 && sharpSuggestion.distanceAheadMeters <= 500.0)
        assertTrue(sharpSuggestion.confidence > 0.3)

        // Weather-conditioned memory only surfaces under matching conditions.
        val point = analysis.pointAt(400.0)
        val fogEntry = memory.recordObservation(
            RoadMemoryKind.RECURRING_FOG, point.latitude, point.longitude, roadName = "Estrada de Teste",
            textPt = "zona sujeita a nevoeiro em viagens anteriores", textEn = "area prone to fog on previous trips",
            conditions = setOf("FOG"), nowMillis = now,
        )
        val noConditions = memory.suggestionsFor(analysis, 0.0, 500.0, emptySet(), now, max = 10)
        assertTrue(noConditions.none { it.entryId == fogEntry.id })
        val withFog = memory.suggestionsFor(analysis, 0.0, 500.0, setOf("FOG"), now, max = 10)
        assertTrue(withFog.any { it.entryId == fogEntry.id && it.textPt.contains("FOG") })

        // User notes are local memory and surface regardless of weather conditions.
        val note = memory.addUserNote(point.latitude, point.longitude, "Piso escorregadio depois da curva", nowMillis = now)
        assertNotNull(note)
        assertNull(memory.addUserNote(point.latitude, point.longitude, "  ", nowMillis = now))
        val withNote = memory.suggestionsFor(analysis, 0.0, 500.0, emptySet(), now, max = 10)
        assertTrue(withNote.any { it.kind == RoadMemoryKind.USER_NOTE && it.textPt.contains("Piso escorregadio") })

        // Dismiss hides; delete removes.
        assertTrue(memory.dismissEntry(note!!.id))
        assertTrue(memory.suggestionsFor(analysis, 0.0, 500.0, emptySet(), now, max = 10).none { it.entryId == note.id })
        assertTrue(memory.dismissEntry(note.id, dismissed = false))
        assertTrue(memory.deleteEntry(note.id))
        assertNull(memory.entry(note.id))
        assertFalse(memory.deleteEntry("does-not-exist"))

        // JSON persistence roundtrip.
        val entriesJson = memory.encodeEntries()
        val segmentsJson = memory.encodeSegments()
        val restored = RoadIntelligenceMemory()
        restored.loadEntries(memory.decodeEntries(entriesJson))
        restored.loadSegments(memory.decodeSegments(segmentsJson))
        assertEquals(memory.allEntries(includeDismissed = true).size, restored.allEntries(includeDismissed = true).size)
        assertEquals(memory.allSegments().size, restored.allSegments().size)

        // Old entries can be pruned; clear removes everything.
        memory.recordObservation(RoadMemoryKind.ROADWORKS, point.latitude + 0.05, point.longitude + 0.05, textPt = "obras", textEn = "roadworks", nowMillis = now - 400 * 86_400_000L)
        assertTrue(memory.pruneOlderThan(365, now) >= 1)
        assertTrue(memory.clearAll() >= 1)
        assertTrue(memory.activeEntries().isEmpty())
    }

    // ------------------------------------------------------------------ 3D Replay

    private fun replayAnalysis(): com.roadcopilot.road.RouteAnalysis =
        analyzeTestRoute(PathBuilder().straight(1_000.0).build(), tags = mapOf("surface" to "asphalt"), elevation = { d -> 100.0 + d * 0.05 })

    @Test
    fun replayRecordsThrottlesBuilds3dFramesMarkersAndPlaysBack() {
        val analysis = replayAnalysis()
        val recorder = ReplayRecorder("trip-1", routeId = "r1", vehicleId = "veh", profileId = normal.profileId, analysis = analysis, minIntervalMs = 1_000L)
        var storedCount = 0
        for (i in 0..10) {
            val progress = i * 50.0
            val p = analysis.pointAt(progress)
            val stored = recorder.record(
                ReplayFrameInput(
                    timestampMillis = 1_000L + i * 500L, latitude = p.latitude, longitude = p.longitude, speedKmh = 50.0,
                    rpm = 2000.0, gear = 3, throttlePercent = 25.0, engineLoadPercent = 40.0,
                    routeProgressMeters = progress, roadName = "Estrada de Teste",
                ),
            )
            if (stored) storedCount++
            if (i == 1) assertFalse(stored) // 500 ms after previous frame -> throttled
        }
        assertEquals(6, storedCount)
        assertEquals(6, recorder.frameCount)
        val markerPoint = analysis.pointAt(200.0)
        val marker = recorder.addMarker(3_000L, "CURVE", "Curva teste", "Test curve", "MEDIUM", markerPoint.latitude, markerPoint.longitude)
        assertNotNull(marker)
        val routeMarker = recorder.addRouteMarker(4_000L, "HAZARD", "Perigo teste", "Test hazard", "HIGH", 250.0)
        assertNotNull(routeMarker)
        val replay = recorder.build(endedAtMillis = 7_000L, distanceMeters = 500.0)
        assertEquals(6, replay.frames.size)
        assertEquals(2, replay.markers.size)
        assertTrue(replay.hasElevation)
        assertEquals("ROUTE", replay.elevationSource)
        val first = replay.frames.first()
        val last = replay.frames.last()
        assertEquals(0, first.index)
        assertEquals(5, last.index)
        assertTrue("x last=${last.x}", last.x in 490.0..510.0)
        assertTrue("z last=${last.z}", kotlin.math.abs(last.z) < 5.0)
        assertTrue("y last=${last.y}", last.y in 22.0..28.0)
        assertEquals(125.0, last.elevationMeters!!, 1e-6)
        assertTrue(first.headingDegrees in 80.0..100.0)
        assertEquals(50.0, replay.topSpeedKmh!!, 1e-9)
        assertNotNull(replay.bounds)
        assertTrue(replay.durationMs > 0)
        // Marker timestamps: 3000 -> nearest frame at 3000 (index 2); route marker at 4000 -> index 3.
        val curveMarker = replay.markers.first { it.type == "CURVE" }
        assertEquals(2, curveMarker.frameIndex)
        assertTrue("marker x=${curveMarker.x}", curveMarker.x in 190.0..210.0)
        assertTrue("marker z=${curveMarker.z}", kotlin.math.abs(curveMarker.z) < 5.0)
        assertEquals(1, replay.markersNear(3_000L).size)

        // Serialization roundtrip.
        val decoded = ReplayCodec.decode(ReplayCodec.encode(replay))
        assertNotNull(decoded)
        assertEquals(replay, decoded)

        // Playback controller.
        val playback = ReplayPlaybackController(replay)
        assertEquals(6_000L, playback.durationMs)
        val start = playback.stateAt(0L)!!
        assertTrue(start.x in -1.0..1.0)
        val middle = playback.stateAt(3_000L)!!
        assertTrue("middle x=${middle.x}", middle.x in 290.0..310.0)
        assertNotNull(middle.speedKmh)
        assertEquals(50.0, middle.speedKmh!!, 1e-6)
        playback.seekToFraction(0.5)
        assertEquals(3_000L, playback.positionMs)
        playback.play()
        playback.setSpeed(2.0)
        playback.advance(500L)
        assertEquals(4_000L, playback.positionMs)
        playback.advance(10_000L)
        assertEquals(6_000L, playback.positionMs)
        assertFalse(playback.playing)
        val pose = playback.cameraPose(playback.stateAt(3_000L)!!, behindMeters = 20.0, heightMeters = 8.0)
        val state = playback.stateAt(3_000L)!!
        assertTrue(pose.eyeX < state.x)
        assertTrue(pose.targetX > state.x)
        assertEquals(state.y + 8.0, pose.eyeY, 1e-9)
        assertTrue(playback.summaryPt().contains("0.50 km"))

        // GPS-only elevation and no-elevation recordings.
        val gpsRecorder = ReplayRecorder("trip-gps", minIntervalMs = 500L)
        for (i in 0..2) {
            gpsRecorder.record(
                ReplayFrameInput(1_000L + i * 1_000L, 38.70 + i * 0.0001, -9.14, altitudeMeters = 50.0 + i * 2.0, speedKmh = 10.0),
                force = true,
            )
        }
        val gpsReplay = gpsRecorder.build(5_000L, 30.0)
        assertTrue(gpsReplay.hasElevation)
        assertEquals("GPS", gpsReplay.elevationSource)
        assertEquals(4.0, gpsReplay.frames.last().y, 1e-9)

        val flatRecorder = ReplayRecorder("trip-flat", minIntervalMs = 500L)
        flatRecorder.record(ReplayFrameInput(1_000L, 38.70, -9.14, speedKmh = 10.0), force = true)
        val flatReplay = flatRecorder.build(2_000L, 5.0)
        assertFalse(flatReplay.hasElevation)
        assertEquals("UNAVAILABLE", flatReplay.elevationSource)
        assertEquals(0.0, flatReplay.frames.single().y, 1e-9)

        val emptyRecorder = ReplayRecorder("trip-empty", minIntervalMs = 500L)
        val emptyReplay = emptyRecorder.build(2_000L, 0.0)
        assertTrue(emptyReplay.frames.isEmpty())
        assertNull(ReplayPlaybackController(emptyReplay).stateAt(0L))
    }

    // ------------------------------------------------------------------ Intelligent route planning

    private fun candidate(id: String, geometry: List<GeoPoint>, durationSeconds: Double, tags: Map<String, String>, elevation: ((Double) -> Double)?, label: String): RouteCandidate {
        val analysis = analyzeTestRoute(geometry, tags = tags, elevation = elevation, routeId = id)
        val route = Route(
            providerId = "test", profile = RoutingProfile.CAR, geometry = geometry, distanceMeters = analysis.distanceMeters,
            durationSeconds = durationSeconds, steps = emptyList(), dataSource = "test",
        )
        return RouteCandidate(route = route, analysis = analysis, label = label)
    }

    @Test
    fun routePlannerScoresSafetyComfortDataFuelAndRecommendsSaferRoute() {
        val safe = candidate(
            "safe", PathBuilder().straight(3_000.0).build(), 240.0,
            mapOf("maxspeed" to "60", "surface" to "asphalt"), { d -> 100.0 + d * 0.01 }, "Rota Segura",
        )
        val riskyGeometry = PathBuilder().straight(150.0).arc(40.0, 95.0).straight(120.0).arc(45.0, -100.0).straight(1_200.0).build()
        val risky = candidate(
            "risky", riskyGeometry, 180.0,
            mapOf("maxspeed" to "80", "surface" to "gravel", "ford" to "yes"), null, "Rota Rápida",
        )
        assertTrue(safe.analysis.curves.isEmpty())
        assertTrue(risky.analysis.curves.isNotEmpty())
        assertTrue(risky.analysis.hazards.isNotEmpty())

        val vehicle = VehicleConfig.defaultPetrolManual().copy(fuelPricePerLiter = 1.8)
        val advice = AdaptiveDrivingAdvice(
            vehicleId = "veh", profileId = normal.profileId, modelConfidence = 0.5, ready = true, lookAheadLeadFactor = 1.1,
            preferredShiftUpRpm = null, fuelEstimateL100 = 7.0, fuelEstimatesByCondition = mapOf("RURAL_ROAD" to 5.5),
            averageCurveEntryRatioToAdvisory = null, averageBrakedBeforeCurveFraction = null, harshBrakingPer100Km = 1.0,
            smoothnessScore = 0.9, notesPt = emptyList(), notesEn = emptyList(), safetyClampsAppliedPt = emptyList(), safetyClampsAppliedEn = emptyList(),
        )
        val planner = IntelligentRoutePlanner()
        val ranking = planner.rank(listOf(risky, safe), normal, vehicle, advice, fallbackConsumptionL100 = 7.0)
        assertEquals(2, ranking.ranked.size)
        val safeScored = ranking.ranked.first { it.routeId == "safe" }
        val riskyScored = ranking.ranked.first { it.routeId == "risky" }
        assertEquals("safe", ranking.recommendedRouteId)
        assertEquals("Rota Segura", ranking.ranked.first().label)
        assertEquals(1, ranking.ranked.first().rank)
        assertEquals(2, ranking.ranked.last().rank)
        assertTrue("safe=${safeScored.breakdown.safety} risky=${riskyScored.breakdown.safety}", safeScored.breakdown.safety > riskyScored.breakdown.safety + 0.15)
        assertTrue(safeScored.breakdown.comfort > riskyScored.breakdown.comfort)
        assertTrue(safeScored.breakdown.dataConfidence > riskyScored.breakdown.dataConfidence)
        assertEquals("LEARNED_DRIVER_CONDITION", safeScored.fuelEstimateSource)
        assertEquals(5.5, safeScored.estimatedConsumptionL100!!, 1e-6)
        val expectedLiters = 5.5 / 100.0 * 3.0
        assertEquals(expectedLiters, safeScored.estimatedFuelLiters!!, 1e-6)
        assertEquals(expectedLiters * 1.8, safeScored.estimatedFuelCost!!, 1e-6)
        assertTrue(safeScored.badgesPt.any { it.contains("pavimentado") })
        assertTrue(riskyScored.badgesPt.any { it.contains("curvas", ignoreCase = true) || it.contains("pavimentados") || it.contains("ambiental") || it.contains("declives") })
        assertTrue(riskyScored.warningsPt.any { it.contains("Elevação indisponível") })
        assertTrue(riskyScored.warningsEn.any { it.contains("Elevation unavailable") })
        assertTrue(ranking.explanationPt.contains("Rota recomendada"))
        assertTrue(ranking.explanationPt.contains("consultiv"))
        assertTrue(ranking.explanationEn.contains("Advisory"))
        assertTrue(ranking.advisoryDisclaimerPt.contains("não substituem"))
        assertTrue(safeScored.summaryPt.contains("Segurança") && safeScored.summaryPt.contains("L/100 km"))
        assertTrue(safeScored.summaryEn.contains("Safety"))

        // Defensive profile keeps prioritising the safe route.
        val defensiveRanking = planner.rank(listOf(risky, safe), BuiltInProfiles.defensive(), vehicle, advice)
        assertEquals("safe", defensiveRanking.recommendedRouteId)

        // Single candidate evaluation works and fallback consumption is reported honestly.
        val noAdvice = planner.evaluate(safe, normal, vehicle, driverAdvice = null, fallbackConsumptionL100 = 6.5)
        assertEquals("VEHICLE_AVERAGE", noAdvice.fuelEstimateSource)
        assertEquals(6.5, noAdvice.estimatedConsumptionL100!!, 0.5)
        assertEquals(1, noAdvice.rank)
        val noFuel = planner.evaluate(safe, normal, null, driverAdvice = null, fallbackConsumptionL100 = null)
        assertEquals("NOT_AVAILABLE", noFuel.fuelEstimateSource)
        assertNull(noFuel.estimatedFuelLiters)
        assertTrue(noFuel.warningsPt.any { it.contains("Consumo estimado indisponível") })

        // Memory notes are surfaced in warnings.
        val memoryNote = RoadMemorySuggestion("e1", RoadMemoryKind.RECURRING_ICE, 200.0, "Memória local: gelo recorrente", "Local memory: recurring ice", 0.7, 3)
        val withMemory = planner.evaluate(safe, normal, vehicle, driverAdvice = advice, memoryNotes = listOf(memoryNote))
        assertTrue(withMemory.warningsPt.contains("Local memory: recurring ice"))
    }

    // ------------------------------------------------------------------ Co-driver simulator

    @Test
    fun coDriverSimulatorRespectsLimitsSlowsForCurvesAnnouncesAndBuildsReplay() {
        val geometry = PathBuilder().straight(120.0).arc(80.0, 85.0).straight(500.0).build()
        val analysis = analyzeTestRoute(geometry, tags = mapOf("maxspeed" to "60", "surface" to "asphalt"), elevation = { 100.0 })
        assertTrue(analysis.curves.isNotEmpty())
        val vehicle = VehicleConfig.defaultPetrolManual()
        val engine = CoDriverSimulatorEngine()
        val result = engine.simulate(
            analysis, vehicle, normal,
            CoDriverSimulatorConfig(startOffsetMeters = 0.0, initialSpeedKmh = 40.0, cruiseSpeedKmh = 90.0, dtSeconds = 1.0, maxDurationSeconds = 600.0),
            tripId = "sim-test",
        )
        assertTrue(result.samples.size > 10)
        val first = result.samples.first()
        val last = result.samples.last()
        assertEquals(1_000L, first.timestampMillis)
        assertEquals(analysis.distanceMeters, last.progressMeters, 0.05)
        assertEquals(0.0, last.speedKmh, 1e-6)
        assertTrue("duration=${result.stats.durationSeconds}", result.stats.durationSeconds > 20.0)
        assertTrue(result.stats.distanceMeters in analysis.distanceMeters - 1.0..analysis.distanceMeters + 1.0)
        // Cruise was 90 km/h but the mapped 60 km/h limit constrains the whole route.
        assertTrue("max speed=${result.stats.topSpeedKmh}", result.stats.topSpeedKmh <= 60.5)
        assertTrue(result.samples.any { it.speedLimitKmh == 60.0 })
        // Slows for the curve using the conservative advisory.
        val curve = analysis.curves.first()
        val inCurve = result.samples.filter { it.progressMeters in curve.entryOffsetMeters..curve.exitOffsetMeters }
        assertTrue(inCurve.isNotEmpty())
        assertTrue("curve min speed=${inCurve.minOf { it.speedKmh }}", inCurve.minOf { it.speedKmh } <= 45.0)
        assertTrue(inCurve.minOf { it.speedKmh } > 10.0)
        assertTrue(result.samples.any { it.curveAdvisoryKmh != null && it.curveAdvisoryKmh!! < 60.0 })
        // Curve was announced by the real copilot engine before entry.
        val curveAnnouncements = result.announcements.filter { it.category == AnnouncementCategory.CURVE }
        assertTrue("announcements=${result.announcements.map { it.category to it.text }}", curveAnnouncements.isNotEmpty())
        assertTrue(result.stats.allCurvesAnnounced)
        assertTrue(result.stats.curveAnnouncements >= 1)
        assertEquals(result.announcements.size, result.stats.totalAnnouncements)
        // Gear/RPM plausibility.
        assertTrue(result.samples.all { it.gear in 1..6 })
        assertTrue(result.samples.all { it.rpm >= 0.0 && it.rpm <= vehicle.safeMaxRpm() + 1.0 })
        assertTrue(result.samples.map { it.gear }.distinct().size >= 2)
        // Replay matches the simulation.
        assertEquals(result.samples.size, result.replay.frames.size)
        assertEquals(result.announcements.size, result.replay.markers.size)
        assertTrue(result.replay.hasElevation)
        assertEquals("ROUTE", result.replay.elevationSource)
        assertEquals(analysis.distanceMeters, result.replay.distanceMeters, 0.05)
        assertTrue(result.replay.markers.any { it.type == "ANNOUNCEMENT" && it.details["category"] == "CURVE" })
        // Announcements were produced through the production navigation pipeline + scheduler.
        assertTrue(result.replay.markers.filter { it.type == "ANNOUNCEMENT" }.all { it.details["routeGeneration"] == "1" })

        // Electric vehicle: single gear, no shift simulation, still completes.
        val evGeometry = PathBuilder().straight(400.0).build()
        val evAnalysis = analyzeTestRoute(evGeometry, tags = mapOf("maxspeed" to "50"), elevation = { 50.0 })
        val evResult = engine.simulate(evAnalysis, VehicleConfig.defaultElectric(), normal, CoDriverSimulatorConfig(cruiseSpeedKmh = 60.0, dtSeconds = 1.0), "sim-ev")
        assertTrue(evResult.samples.isNotEmpty())
        assertTrue(evResult.samples.all { it.gear == 1 })
        assertEquals(0, evResult.replay.let { r -> r.frames.count { it.gear != 1 } })
        assertEquals(evAnalysis.distanceMeters, evResult.samples.last().progressMeters, 0.05)
    }
}
