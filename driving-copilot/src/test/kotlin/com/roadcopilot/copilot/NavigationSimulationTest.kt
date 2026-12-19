package com.roadcopilot.copilot

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.curve.CurveDirection
import com.roadcopilot.curve.CurveProvenance
import com.roadcopilot.curve.CurveSegment
import com.roadcopilot.curve.CurveShape
import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.LocationFix
import com.roadcopilot.geo.Polyline
import com.roadcopilot.hazard.Hazard
import com.roadcopilot.hazard.HazardCategory
import com.roadcopilot.hazard.HazardSeverity
import com.roadcopilot.hazard.HazardSource
import com.roadcopilot.hazard.HazardType
import com.roadcopilot.hazard.MappingStatus
import com.roadcopilot.navigation.NavigationState
import com.roadcopilot.profile.BuiltInProfiles
import com.roadcopilot.road.DataQuality
import com.roadcopilot.road.RouteAnalysis
import com.roadcopilot.road.RouteCurve
import com.roadcopilot.road.RouteManeuver
import com.roadcopilot.routing.ManeuverModifier
import com.roadcopilot.routing.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationSimulationTest {
    private val origin = GeoPoint(38.70, -9.14)
    private val normal = BuiltInProfiles.normal()
    private val defensive = BuiltInProfiles.defensive()

    private fun pointAt(east: Double, north: Double = 0.0): GeoPoint =
        GeoMath.destination(GeoMath.destination(origin, 90.0, east), 0.0, north)

    private fun line(eastStart: Double, eastEnd: Double, north: Double = 0.0, step: Double = 10.0): List<GeoPoint> {
        val points = ArrayList<GeoPoint>()
        var x = eastStart
        while (x < eastEnd) {
            points.add(pointAt(x, north))
            x += step
        }
        points.add(pointAt(eastEnd, north))
        return points
    }

    private fun curve(
        id: String, geometry: List<GeoPoint>, start: Double, end: Double,
        direction: CurveDirection = CurveDirection.RIGHT,
        category: CurveCategory = CurveCategory.SHARP,
    ): RouteCurve {
        val s = Polyline.pointAt(geometry, start)
        val e = Polyline.pointAt(geometry, end)
        return RouteCurve(
            CurveSegment(
                id = id, roadId = "r", start = s, end = e, entry = s, exit = e, direction = direction,
                category = category, baseCategory = category, shape = CurveShape.CONSTANT_RADIUS,
                lengthMeters = end - start, minRadiusMeters = 60.0, avgRadiusMeters = 60.0,
                maxCurvature = 1.0 / 60.0, totalHeadingChangeDeg = 60.0, confidence = 0.9,
                provenance = CurveProvenance.OSM_ROUTE_GEOMETRY, startOffsetMeters = start, endOffsetMeters = end,
            ),
        )
    }

    private fun hazard(
        id: String, geometry: List<GeoPoint>, start: Double, end: Double? = null,
        type: HazardType = HazardType.NARROW_BRIDGE, severity: HazardSeverity = HazardSeverity.HIGH,
    ): Hazard {
        val p = Polyline.pointAt(geometry, start)
        return Hazard(
            id = id, type = type, category = type.category, severity = severity, confidence = 0.9,
            source = HazardSource.OSM_TAG, mapping = MappingStatus.EXPLICITLY_MAPPED, roadId = "r",
            location = p, startCoord = p, endCoord = end?.let { Polyline.pointAt(geometry, it) } ?: p,
            startOffsetMeters = start, endOffsetMeters = end ?: start,
        )
    }

    private fun maneuver(
        index: Int, type: ManeuverType, modifier: ManeuverModifier, instruction: String,
        geometry: List<GeoPoint>, start: Double, end: Double, roadName: String? = null, exitNumber: Int? = null,
    ) = RouteManeuver(
        stepIndex = index, instruction = instruction, type = type, modifier = modifier, roadName = roadName,
        distanceMeters = end - start, startOffsetMeters = start, endOffsetMeters = end, exitNumber = exitNumber,
    )

    private fun analysis(
        geometry: List<GeoPoint>, maneuvers: List<RouteManeuver>, curves: List<RouteCurve> = emptyList(),
        hazards: List<Hazard> = emptyList(), routeId: String = "route",
    ) = RouteAnalysis(
        routeId = routeId, analysisVersion = 1, geometry = geometry,
        distanceMeters = Polyline.lengthMeters(geometry), curves = curves, sequences = emptyList(),
        hazards = hazards, maneuvers = maneuvers, roadSegments = emptyList(), elevationProfile = null,
        elevationAnalysis = null, dataQuality = DataQuality(false, 0.0, 0.0, false),
    )

    private val simulation = NavigationSimulation()

    private fun speechStarts(result: SimulationResult) = result.logs.filter { it.event == "SPEECH_START" }
    private fun assertNoViolations(name: String, result: SimulationResult, maxPerMinute: Int = 20) {
        val violations = SimulationCorrectnessChecker.check(result.logs, maxPerMinute)
        assertTrue("$name violations: $violations", violations.isEmpty())
    }

    @Test
    fun straightUrbanJourneyIsCorrectTimelyAndExplainable() {
        val geometry = line(0.0, 900.0, step = 5.0)
        val total = Polyline.lengthMeters(geometry)
        val maneuvers = listOf(
            maneuver(0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Siga pela Rua A", geometry, 0.0, 60.0, "Rua A"),
            maneuver(1, ManeuverType.TURN, ManeuverModifier.RIGHT, "Vire à direita na Rua B", geometry, 250.0, 420.0, "Rua B"),
            maneuver(2, ManeuverType.TURN, ManeuverModifier.LEFT, "Vire à esquerda na Rua C", geometry, 560.0, 700.0, "Rua C"),
            maneuver(3, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, "Chegou ao destino", geometry, total, total),
        )
        val a = analysis(
            geometry, maneuvers,
            curves = listOf(
                curve("c1", geometry, 420.0, 480.0, CurveDirection.RIGHT, CurveCategory.SHARP),
                curve("c2", geometry, 700.0, 750.0, CurveDirection.LEFT, CurveCategory.MODERATE),
            ),
            hazards = listOf(hazard("h1", geometry, 500.0)),
        )
        val cfg = SimulationFixConfig(speedKmh = 54.0, accuracyMeters = 4.0, seed = 7L)
        val fixes = simulation.generateFixes(a, cfg)
        val result = simulation.run(
            a, normal, fixes,
            speechConfig = SimulationSpeechConfig(durationMillis = 1_200L),
        )
        assertNoViolations("straight urban", result)
        assertEquals(NavigationState.ARRIVED, result.finalSnapshot.state)
        assertTrue(result.finalSnapshot.distanceAlongRouteMeters > 850.0)
        val starts = speechStarts(result)
        assertTrue(starts.isNotEmpty())
        // Every curve and hazard is spoken before passing its start (or inside an active interval).
        for (id in listOf("c1", "c2")) {
            val curveStart = a.curves.first { it.id == id }.entryOffsetMeters
            val spoken = starts.filter { it.request?.curveId == id && it.request?.stage != AnnouncementStage.COMPLETION }
            assertTrue("$id not announced", spoken.isNotEmpty())
            assertTrue("$id announced late at ${spoken.first().routeProgressMeters}", spoken.first().routeProgressMeters <= curveStart + 1.0)
        }
        val bridge = starts.filter { it.request?.hazardId == "h1" }
        assertTrue(bridge.isNotEmpty())
        assertTrue(bridge.first().routeProgressMeters <= 500.0 + 1.0)
        // Turn instructions are announced before the turn.
        val turnNow = starts.firstOrNull {
            it.request?.targetId == "1" && it.request?.stage == AnnouncementStage.MANEUVER_NOW
        }
        assertTrue(turnNow != null && turnNow!!.routeProgressMeters <= 250.0 + 1.0)
        // Every tick decision is logged with a reason.
        assertTrue(result.logs.any { it.event == "TICK" && it.reason != null })
        assertTrue(result.logs.any { it.event == "SPEECH_COMPLETE" })
    }

    @Test
    fun denseUrbanConsecutiveTurnsAndSharpCurvesDoNotFloodOrDuplicate() {
        val geometry = line(0.0, 700.0, step = 5.0)
        val total = Polyline.lengthMeters(geometry)
        val maneuvers = listOf(
            maneuver(0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Siga", geometry, 0.0, 50.0, "Rua A"),
            maneuver(1, ManeuverType.TURN, ManeuverModifier.RIGHT, "Vire à direita", geometry, 150.0, 220.0, "Rua B"),
            maneuver(2, ManeuverType.TURN, ManeuverModifier.LEFT, "Vire à esquerda", geometry, 260.0, 330.0, "Rua C"),
            maneuver(3, ManeuverType.TURN, ManeuverModifier.RIGHT, "Vire à direita", geometry, 360.0, 430.0, "Rua D"),
            maneuver(4, ManeuverType.TURN, ManeuverModifier.LEFT, "Vire à esquerda", geometry, 470.0, 540.0, "Rua E"),
            maneuver(5, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, "Chegou ao destino", geometry, total, total),
        )
        val curves = listOf(
            curve("c1", geometry, 110.0, 160.0, CurveDirection.RIGHT, CurveCategory.SHARP),
            curve("c2", geometry, 220.0, 270.0, CurveDirection.LEFT, CurveCategory.SHARP),
            curve("c3", geometry, 330.0, 380.0, CurveDirection.RIGHT, CurveCategory.MODERATE),
            curve("c4", geometry, 430.0, 480.0, CurveDirection.LEFT, CurveCategory.SHARP),
        )
        val a = analysis(geometry, maneuvers, curves = curves)
        val fixes = simulation.generateFixes(a, SimulationFixConfig(speedKmh = 30.0, noiseMeters = 2.0, accuracyMeters = 6.0, seed = 21L))
        val result = simulation.run(a, normal, fixes, speechConfig = SimulationSpeechConfig(durationMillis = 1_000L))
        assertNoViolations("dense urban", result, maxPerMinute = 20)
        val starts = speechStarts(result)
        val keys = starts.map { "${it.request!!.routeGeneration}:${it.request.targetType}:${it.request.targetId}:${it.request.stage}" }
        assertEquals("duplicate spoken keys", keys.size, keys.toSet().size)
        // Sharp curve utterances consolidate the slowdown advice into the curve message.
        val sharpSpeech = starts.filter { it.request?.curveId != null && it.request?.stage != AnnouncementStage.COMPLETION }
        assertTrue(sharpSpeech.any { it.text!!.contains("Reduza progressivamente a velocidade") })
        // Every maneuver has at most one ADVANCE and one NOW, in order.
        for (step in 1..4) {
            val stages = starts.filter { it.request?.targetId == step.toString() }.map { it.request!!.stage }
            assertTrue("step $step stages $stages", stages.count { it == AnnouncementStage.MANEUVER_NOW } <= 1)
            assertTrue("step $step stages $stages", stages.count { it == AnnouncementStage.MANEUVER_ADVANCE } <= 1)
        }
    }

    @Test
    fun motorwayHighSpeedExitIsAnnouncedBeforeTheExit() {
        val geometry = line(0.0, 4_000.0, step = 10.0)
        val total = Polyline.lengthMeters(geometry)
        val maneuvers = listOf(
            maneuver(0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Siga pela A1", geometry, 0.0, 100.0, "A1"),
            maneuver(1, ManeuverType.OFF_RAMP, ManeuverModifier.RIGHT, "Saia pela rampa para a A8", geometry, 2_500.0, 2_700.0, "A8"),
            maneuver(2, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, "Chegou ao destino", geometry, total, total),
        )
        val a = analysis(geometry, maneuvers, hazards = listOf(hazard("h1", geometry, 2_400.0, type = HazardType.ROADWORKS, severity = HazardSeverity.HIGH)))
        val fixes = simulation.generateFixes(a, SimulationFixConfig(speedKmh = 120.0, seed = 3L))
        val result = simulation.run(a, normal, fixes, speechConfig = SimulationSpeechConfig(durationMillis = 1_500L))
        assertNoViolations("motorway", result)
        val starts = speechStarts(result)
        val now = starts.first { it.request?.targetId == "1" && it.request?.stage == AnnouncementStage.MANEUVER_NOW }
        assertTrue("exit NOW started at ${now.routeProgressMeters}", now.routeProgressMeters <= 2_500.0 + 1.0)
        assertTrue(now.request!!.text!!.contains("rampa"))
        // The high-speed NOW trigger includes enough lead for the speech duration, so completion is not after the exit.
        val complete = result.logs.first { it.event == "SPEECH_COMPLETE" && it.requestId == now.requestId }
        assertTrue("exit instruction completed late at ${complete.routeProgressMeters}", complete.routeProgressMeters <= 2_500.0 + 25.0)
    }

    @Test
    fun roundaboutExitAndUturnUseValidatedManeuverDetails() {
        val geometry = line(0.0, 1_000.0, step = 5.0)
        val total = Polyline.lengthMeters(geometry)
        val maneuvers = listOf(
            maneuver(0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Siga", geometry, 0.0, 60.0, "Rua A"),
            maneuver(1, ManeuverType.ROUNDABOUT, ManeuverModifier.UNKNOWN, "Na rotunda, saia na 3.ª saída", geometry, 250.0, 300.0, "Rua B", exitNumber = 3),
            maneuver(2, ManeuverType.U_TURN, ManeuverModifier.U_TURN, "Faça inversão de marcha", geometry, 600.0, 660.0, "Rua C"),
            maneuver(3, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, "Chegou ao destino", geometry, total, total),
        )
        val a = analysis(geometry, maneuvers)
        val fixes = simulation.generateFixes(a, SimulationFixConfig(speedKmh = 50.0, noiseMeters = 1.5, seed = 4L))
        val result = simulation.run(a, defensive, fixes, speechConfig = SimulationSpeechConfig(durationMillis = 1_200L))
        assertNoViolations("roundabout uturn", result)
        val starts = speechStarts(result)
        val roundabout = starts.filter { it.request?.targetId == "1" }
        assertTrue(roundabout.isNotEmpty())
        assertTrue(roundabout.all { it.text!!.contains("3.ª saída") })
        val uturn = starts.filter { it.request?.targetId == "2" }
        assertTrue(uturn.isNotEmpty())
        assertTrue(uturn.all { it.text!!.contains("inversão de marcha", ignoreCase = true) })
    }

    @Test
    fun parallelRoadOffsetStaysMatchedAndWrongCarriagewayTriggersDeviation() {
        val geometry = line(0.0, 600.0, step = 5.0)
        val total = Polyline.lengthMeters(geometry)
        val maneuvers = listOf(
            maneuver(0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Siga", geometry, 0.0, 60.0, "Rua A"),
            maneuver(1, ManeuverType.TURN, ManeuverModifier.RIGHT, "Vire à direita", geometry, 350.0, 450.0, "Rua B"),
            maneuver(2, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, "Chegou ao destino", geometry, total, total),
        )
        val a = analysis(geometry, maneuvers)
        // Parallel lane 12 m north travelling in the same direction as the route: stay matched.
        val parallelFixes = (0..30).map { i ->
            val p = pointAt(i * 10.0, north = 12.0)
            LocationFix(p.latitude, p.longitude, null, 10.0, 90.0, 5.0, 1_000L + i * 1_000L, "gps")
        }
        val parallel = simulation.run(a, normal, parallelFixes, speechConfig = SimulationSpeechConfig(durationMillis = 1_000L))
        assertNoViolations("parallel", parallel)
        assertEquals(NavigationState.NAVIGATING, parallel.finalSnapshot.state)
        assertTrue(parallel.finalSnapshot.distanceAlongRouteMeters > 250.0)

        // Wrong carriageway: travelling opposite to the route direction on a parallel carriageway.
        val wrongFixes = (0..12).map { i ->
            val p = pointAt(400.0 - i * 10.0, north = 12.0)
            LocationFix(p.latitude, p.longitude, null, 10.0, 270.0, 5.0, 1_000L + i * 1_000L, "gps")
        }
        val wrong = simulation.run(
            a, normal, wrongFixes,
            rerouteConfig = SimulationRerouteConfig(fail = true, maxReroutes = 1),
            speechConfig = SimulationSpeechConfig(durationMillis = 1_000L),
        )
        assertNoViolations("wrong carriageway", wrong)
        assertTrue(wrong.logs.any { it.event == "REROUTING_STARTED" || it.event == "REROUTE_FAILED" })
        assertTrue(wrong.finalSnapshot.state == NavigationState.OFF_ROUTE || wrong.finalSnapshot.state == NavigationState.REROUTING)
        // No turn instruction was spoken for a route the vehicle is not following.
        assertTrue(speechStarts(wrong).none { it.request?.targetId == "1" && it.routeProgressMeters > 360.0 })
    }

    @Test
    fun gpsOutageDegradesSilencesThenRecovers() {
        val geometry = line(0.0, 900.0, step = 5.0)
        val total = Polyline.lengthMeters(geometry)
        val maneuvers = listOf(
            maneuver(0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Siga", geometry, 0.0, 60.0, "Rua A"),
            maneuver(1, ManeuverType.TURN, ManeuverModifier.RIGHT, "Vire à direita", geometry, 450.0, 550.0, "Rua B"),
            maneuver(2, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, "Chegou ao destino", geometry, total, total),
        )
        val a = analysis(geometry, maneuvers)
        // Outage during the approach to the turn (~440 m at 50 km/h).
        val outageSteps = setOf(32, 33, 34, 35)
        val fixes = simulation.generateFixes(a, SimulationFixConfig(speedKmh = 50.0, seed = 9L, outageSteps = outageSteps))
        val gapIndex = fixes.indices.firstOrNull { i -> i > 0 && fixes[i].timestampMillis - fixes[i - 1].timestampMillis > 1_500L }
        assertTrue("expected an outage gap in generated fixes", gapIndex != null)
        val lostStart = fixes[gapIndex!! - 1].timestampMillis + 1_000L
        val lostTimestamps = (0 until 4).map { lostStart + it * 1_000L }
        val result = simulation.run(
            a, normal, fixes,
            speechConfig = SimulationSpeechConfig(durationMillis = 1_000L),
            gpsLostTimestamps = lostTimestamps,
        )
        assertNoViolations("gps outage", result)
        assertTrue(result.logs.any { it.event == "GPS_LOST" && it.navigationState == NavigationState.GPS_DEGRADED })
        // No speech starts during the outage window.
        assertTrue(speechStarts(result).none { it.timestampMillis >= lostStart && it.timestampMillis <= lostStart + 4_500L })
        // After recovery the journey continues and finishes.
        assertEquals(NavigationState.ARRIVED, result.finalSnapshot.state)
        assertTrue(result.logs.any { it.event == "SPEECH_START" && it.timestampMillis > lostStart + 4_500L })
    }

    @Test
    fun missingReportedSpeedStillAdvancesAndIncorrectHeadingDoesNotBreakTracking() {
        val geometry = line(0.0, 800.0, step = 5.0)
        val total = Polyline.lengthMeters(geometry)
        val maneuvers = listOf(
            maneuver(0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Siga", geometry, 0.0, 50.0, "Rua A"),
            maneuver(1, ManeuverType.TURN, ManeuverModifier.RIGHT, "Vire à direita", geometry, 400.0, 500.0, "Rua B"),
            maneuver(2, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, "Chegou ao destino", geometry, total, total),
        )
        val a = analysis(geometry, maneuvers)
        val noSpeedFixes = simulation.generateFixes(
            a, SimulationFixConfig(speedKmh = 50.0, missingSpeed = true, seed = 12L),
        )
        val noSpeed = simulation.run(a, normal, noSpeedFixes, speechConfig = SimulationSpeechConfig(durationMillis = 1_000L))
        assertNoViolations("missing speed", noSpeed)
        assertTrue(noSpeed.finalSnapshot.distanceAlongRouteMeters > 700.0)
        assertTrue(noSpeed.finalSnapshot.state == NavigationState.ARRIVED || noSpeed.finalSnapshot.state == NavigationState.NAVIGATING)
        val missingSpeech = speechStarts(noSpeed)
        assertTrue(missingSpeech.isNotEmpty())

        // A reported speed of zero must not freeze a moving vehicle.
        val zeroSpeedFixes = simulation.generateFixes(
            a, SimulationFixConfig(speedKmh = 50.0, reportedSpeedKmh = 0.0, seed = 14L),
        )
        val zeroSpeed = simulation.run(a, normal, zeroSpeedFixes, speechConfig = SimulationSpeechConfig(durationMillis = 1_000L))
        assertNoViolations("zero reported speed", zeroSpeed)
        assertTrue("zero reported speed froze progress at ${zeroSpeed.finalSnapshot.distanceAlongRouteMeters}",
            zeroSpeed.finalSnapshot.distanceAlongRouteMeters > 700.0)
        assertTrue(speechStarts(zeroSpeed).isNotEmpty())

        val wrongHeadingFixes = simulation.generateFixes(
            a, SimulationFixConfig(speedKmh = 50.0, headingOffsetDegrees = 140.0, seed = 13L),
        )
        val wrongHeading = simulation.run(
            a, normal, wrongHeadingFixes,
            rerouteConfig = SimulationRerouteConfig(fail = true, maxReroutes = 1),
            speechConfig = SimulationSpeechConfig(durationMillis = 1_000L),
        )
        assertNoViolations("wrong heading", wrongHeading)
        // Incorrect heading is never used to fabricate a different position or progress jump.
        assertTrue(wrongHeading.logs.all { it.routeProgressMeters <= 800.5 })
        assertTrue(wrongHeading.logs.none { it.event == "SPEECH_START" && it.routeProgressMeters > 895.0 && it.request?.category == AnnouncementCategory.NAVIGATION })
    }

    @Test
    fun reroutingSuccessInvalidatesOldGuidanceAndRejectsStaleMessages() {
        val geometry1 = line(0.0, 600.0, step = 10.0)
        val total1 = Polyline.lengthMeters(geometry1)
        val analysis1 = analysis(
            geometry1,
            listOf(
                maneuver(0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Siga", geometry1, 0.0, 50.0, "Rua A"),
                maneuver(1, ManeuverType.TURN, ManeuverModifier.RIGHT, "Vire à direita", geometry1, 300.0, 400.0, "Rua B"),
                maneuver(2, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, "Chegou ao destino", geometry1, total1, total1),
            ),
            curves = listOf(curve("old-curve", geometry1, 180.0, 230.0)),
            routeId = "route-1",
        )
        val geometry2 = line(100.0, 600.0, north = 60.0, step = 10.0)
        val total2 = Polyline.lengthMeters(geometry2)
        val analysis2 = analysis(
            geometry2,
            listOf(
                maneuver(0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Siga", geometry2, 0.0, 50.0, "Rua Nova"),
                maneuver(1, ManeuverType.TURN, ManeuverModifier.LEFT, "Vire à esquerda", geometry2, 250.0, 350.0, "Rua C"),
                maneuver(2, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, "Chegou ao destino", geometry2, total2, total2),
            ),
            curves = listOf(curve("new-curve", geometry2, 120.0, 170.0, CurveDirection.LEFT, CurveCategory.MODERATE)),
            routeId = "route-2",
        )
        val fixes = ArrayList<LocationFix>()
        var t = 1_000L
        // On route 1.
        for (i in 0..9) {
            val p = pointAt(i * 10.0)
            fixes.add(LocationFix(p.latitude, p.longitude, null, 10.0, 90.0, 4.0, t, "gps"))
            t += 1_000L
        }
        // Deviation north.
        for (east in listOf(100.0, 110.0, 120.0)) {
            val p = pointAt(east, north = 60.0)
            fixes.add(LocationFix(p.latitude, p.longitude, null, 10.0, 90.0, 4.0, t, "gps"))
            t += 1_000L
        }
        // Continue along route 2.
        var east = 130.0
        while (east <= 600.0) {
            val p = pointAt(east, north = 60.0)
            fixes.add(LocationFix(p.latitude, p.longitude, null, 10.0, 90.0, 4.0, t, "gps"))
            t += 1_000L
            east += 10.0
        }
        fixes.add(LocationFix(fixes.last().latitude, fixes.last().longitude, null, 0.0, 90.0, 4.0, t, "gps"))
        val result = simulation.run(
            analysis1, normal, fixes,
            speechConfig = SimulationSpeechConfig(durationMillis = 1_000L),
            rerouteConfig = SimulationRerouteConfig(delaySteps = 1, maxReroutes = 1),
            rerouteProvider = { _, _ -> analysis2 },
        )
        assertNoViolations("reroute success", result)
        assertTrue(result.logs.any { it.event == "REROUTING_STARTED" })
        assertTrue(result.logs.any { it.event == "REROUTE_APPLIED" && it.routeGeneration == 2L })
        assertEquals(2L, result.finalSnapshot.routeGeneration)
        assertTrue(result.finalSnapshot.offsetSafe())
        // No speech from the old generation after the new route was installed.
        val appliedIndex = result.logs.indexOfFirst { it.event == "REROUTE_APPLIED" }
        val afterApply = result.logs.drop(appliedIndex + 1)
        assertTrue(afterApply.filter { it.event == "SPEECH_START" }.all { it.request?.routeGeneration == 2L })
        assertTrue(speechStarts(result).any { it.request?.routeGeneration == 2L })
        assertTrue(result.finalSnapshot.state == NavigationState.ARRIVED || result.finalSnapshot.distanceAlongRouteMeters > 350.0)
    }

    private fun com.roadcopilot.navigation.NavigationSnapshot.offsetSafe(): Boolean =
        distanceAlongRouteMeters in 0.0..routeDistanceMeters + 0.01

    @Test
    fun failedReroutingSilencesGuidanceAndDoesNotReviveOldRoute() {
        val geometry = line(0.0, 600.0, step = 10.0)
        val total = Polyline.lengthMeters(geometry)
        val a = analysis(
            geometry,
            listOf(
                maneuver(0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Siga", geometry, 0.0, 50.0, "Rua A"),
                maneuver(1, ManeuverType.TURN, ManeuverModifier.RIGHT, "Vire à direita", geometry, 300.0, 400.0, "Rua B"),
                maneuver(2, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, "Chegou ao destino", geometry, total, total),
            ),
        )
        val fixes = ArrayList<LocationFix>()
        var t = 1_000L
        for (i in 0..9) {
            val p = pointAt(i * 10.0)
            fixes.add(LocationFix(p.latitude, p.longitude, null, 10.0, 90.0, 4.0, t, "gps"))
            t += 1_000L
        }
        for (i in 0..10) {
            val p = pointAt(100.0 + i * 10.0, north = 60.0)
            fixes.add(LocationFix(p.latitude, p.longitude, null, 10.0, 90.0, 4.0, t, "gps"))
            t += 1_000L
        }
        val result = simulation.run(
            a, normal, fixes,
            speechConfig = SimulationSpeechConfig(durationMillis = 1_000L),
            rerouteConfig = SimulationRerouteConfig(fail = true, maxReroutes = 1, delaySteps = 1),
        )
        assertNoViolations("reroute failure", result)
        assertTrue(result.logs.any { it.event == "REROUTE_FAILED" })
        assertEquals(NavigationState.OFF_ROUTE, result.finalSnapshot.state)
        val offRouteAt = result.logs.first { it.event == "REROUTING_STARTED" }.timestampMillis
        assertTrue(speechStarts(result).none { it.timestampMillis >= offRouteAt })
    }

    @Test
    fun reroutingDuringActiveSpeechInterruptsAndReplacesOldGuidance() {
        val geometry = line(0.0, 700.0, step = 10.0)
        val total = Polyline.lengthMeters(geometry)
        val a1 = analysis(
            geometry,
            listOf(
                maneuver(0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Siga", geometry, 0.0, 50.0, "Rua A"),
                maneuver(1, ManeuverType.TURN, ManeuverModifier.RIGHT, "Vire à direita", geometry, 400.0, 500.0, "Rua B"),
                maneuver(2, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, "Chegou ao destino", geometry, total, total),
            ),
            curves = listOf(curve("c-old", geometry, 120.0, 180.0)),
        )
        val geometry2 = line(100.0, 700.0, north = 60.0, step = 10.0)
        val total2 = Polyline.lengthMeters(geometry2)
        val a2 = analysis(
            geometry2,
            listOf(
                maneuver(0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Siga", geometry2, 0.0, 50.0, "Nova"),
                maneuver(1, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, "Chegou ao destino", geometry2, total2, total2),
            ),
            routeId = "route-2",
        )
        val fixes = ArrayList<LocationFix>()
        var t = 1_000L
        for (i in 0..9) {
            val p = pointAt(i * 10.0)
            fixes.add(LocationFix(p.latitude, p.longitude, null, 10.0, 90.0, 4.0, t, "gps"))
            t += 1_000L
        }
        for (east in listOf(100.0, 110.0, 120.0)) {
            val p = pointAt(east, north = 60.0)
            fixes.add(LocationFix(p.latitude, p.longitude, null, 10.0, 90.0, 4.0, t, "gps"))
            t += 1_000L
        }
        var east = 130.0
        while (east <= 700.0) {
            val p = pointAt(east, north = 60.0)
            fixes.add(LocationFix(p.latitude, p.longitude, null, 10.0, 90.0, 4.0, t, "gps"))
            t += 1_000L
            east += 10.0
        }
        val result = simulation.run(
            a1, normal, fixes,
            speechConfig = SimulationSpeechConfig(durationMillis = 15_000L),
            rerouteConfig = SimulationRerouteConfig(delaySteps = 1, maxReroutes = 1),
            rerouteProvider = { _, _ -> a2 },
        )
        assertNoViolations("reroute during speech", result)
        val interrupted = result.logs.filter { it.event == "SPEECH_INTERRUPTED" }
        assertTrue("expected an interrupted old-route utterance", interrupted.isNotEmpty())
        assertTrue(interrupted.any { it.reason == "REROUTING" || it.reason == "STALE_ROUTE" })
        assertTrue(result.logs.any { it.event == "REROUTE_APPLIED" })
    }

    @Test
    fun returningToRouteWhileReroutingCancelsThePendingRecalculation() {
        val geometry = line(0.0, 600.0, step = 10.0)
        val total = Polyline.lengthMeters(geometry)
        val a = analysis(
            geometry,
            listOf(
                maneuver(0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Siga", geometry, 0.0, 50.0, "Rua A"),
                maneuver(1, ManeuverType.TURN, ManeuverModifier.RIGHT, "Vire à direita", geometry, 300.0, 400.0, "Rua B"),
                maneuver(2, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, "Chegou ao destino", geometry, total, total),
            ),
        )
        val fixes = ArrayList<LocationFix>()
        var t = 1_000L
        for (i in 0..9) {
            val p = pointAt(i * 10.0)
            fixes.add(LocationFix(p.latitude, p.longitude, null, 10.0, 90.0, 4.0, t, "gps"))
            t += 1_000L
        }
        for (east in listOf(100.0, 110.0, 120.0)) {
            val p = pointAt(east, north = 60.0)
            fixes.add(LocationFix(p.latitude, p.longitude, null, 10.0, 90.0, 4.0, t, "gps"))
            t += 1_000L
        }
        // Vehicle returns to the active route before the delayed recalculation completes.
        var east = 130.0
        while (east <= 600.0) {
            val p = pointAt(east)
            fixes.add(LocationFix(p.latitude, p.longitude, null, 10.0, 90.0, 4.0, t, "gps"))
            t += 1_000L
            east += 10.0
        }
        var providerCalls = 0
        val result = simulation.run(
            a, normal, fixes,
            speechConfig = SimulationSpeechConfig(durationMillis = 1_000L),
            rerouteConfig = SimulationRerouteConfig(delaySteps = 8, maxReroutes = 1),
            rerouteProvider = { _, _ -> providerCalls++; a },
        )
        assertNoViolations("return to route", result)
        assertEquals(0, providerCalls)
        assertTrue(result.logs.any { it.event == "REROUTE_CANCELLED" })
        assertTrue(result.logs.none { it.event == "REROUTE_APPLIED" })
        assertTrue(result.finalSnapshot.state == NavigationState.NAVIGATING || result.finalSnapshot.state == NavigationState.ARRIVED)
    }

    @Test
    fun navigationStopDuringSpeechCancelsQueueAndSilences() {
        val geometry = line(0.0, 800.0, step = 10.0)
        val total = Polyline.lengthMeters(geometry)
        val a = analysis(
            geometry,
            listOf(
                maneuver(0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Siga", geometry, 0.0, 50.0, "Rua A"),
                maneuver(1, ManeuverType.TURN, ManeuverModifier.RIGHT, "Vire à direita", geometry, 300.0, 400.0, "Rua B"),
                maneuver(2, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, "Chegou ao destino", geometry, total, total),
            ),
        )
        val fixes = simulation.generateFixes(a, SimulationFixConfig(speedKmh = 50.0, seed = 17L))
        val stopAt = 3_000L
        val result = simulation.run(
            a, normal, fixes,
            speechConfig = SimulationSpeechConfig(durationMillis = 20_000L),
            stopAtTimestampMillis = stopAt,
        )
        assertTrue(result.logs.any { it.event == "NAVIGATION_STOPPED" })
        assertTrue(result.logs.any { it.event == "SPEECH_INTERRUPTED" && it.reason == "navigation_stopped" })
        assertTrue(result.logs.none { it.event == "SPEECH_START" && it.timestampMillis > stopAt })
        assertEquals(NavigationState.STOPPED, result.finalSnapshot.state)
    }

    @Test
    fun ttsTimeoutAndFailureAreNotRetriedDuplicate() {
        val geometry = line(0.0, 800.0, step = 5.0)
        val total = Polyline.lengthMeters(geometry)
        val a = analysis(
            geometry,
            listOf(
                maneuver(0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Siga", geometry, 0.0, 50.0, "Rua A"),
                maneuver(1, ManeuverType.TURN, ManeuverModifier.RIGHT, "Vire à direita", geometry, 300.0, 400.0, "Rua B"),
                maneuver(2, ManeuverType.TURN, ManeuverModifier.LEFT, "Vire à esquerda", geometry, 550.0, 650.0, "Rua C"),
                maneuver(3, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, "Chegou ao destino", geometry, total, total),
            ),
        )
        val fixes = simulation.generateFixes(a, SimulationFixConfig(speedKmh = 50.0, seed = 31L))
        val result = simulation.run(
            a, normal, fixes,
            speechConfig = SimulationSpeechConfig(
                durationMillis = 1_500L, failOnSpeechIndices = setOf(1), timeoutOnSpeechIndices = setOf(2),
            ),
        )
        assertNoViolations("tts failures", result)
        val failures = result.logs.filter { it.event == "SPEECH_FAILED" }
        assertTrue(failures.any { it.reason == "tts_error" })
        assertTrue(failures.any { it.reason == "tts_timeout" })
        for (failed in failures) {
            val id = failed.requestId
            assertTrue(id != null)
            assertEquals(1, result.logs.count { it.event == "SPEECH_START" && it.requestId == id })
        }
    }

    @Test
    fun stationaryVehicleWithJitterStaysSilent() {
        val geometry = line(0.0, 500.0, step = 10.0)
        val total = Polyline.lengthMeters(geometry)
        val a = analysis(
            geometry,
            listOf(
                maneuver(0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Siga", geometry, 0.0, 50.0, "Rua A"),
                maneuver(1, ManeuverType.TURN, ManeuverModifier.RIGHT, "Vire à direita", geometry, 100.0, 200.0, "Rua B"),
                maneuver(2, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, "Chegou ao destino", geometry, total, total),
            ),
        )
        val random = kotlin.random.Random(8)
        val fixes = (0..20).map { i ->
            val east = (random.nextDouble() * 2 - 1) * 2.5
            val north = (random.nextDouble() * 2 - 1) * 2.5
            val p = pointAt(maxOf(0.0, east), north)
            LocationFix(p.latitude, p.longitude, null, 0.0, 90.0, 6.0, 1_000L + i * 1_000L, "gps")
        }
        val result = simulation.run(a, normal, fixes, speechConfig = SimulationSpeechConfig(durationMillis = 1_000L))
        assertNoViolations("stationary", result)
        assertTrue(speechStarts(result).isEmpty())
        assertTrue(result.finalSnapshot.distanceAlongRouteMeters < 15.0)
        assertTrue(result.finalSnapshot.state != NavigationState.OFF_ROUTE)
    }

    @Test
    fun longDistanceJourneyHasNoLeaksDriftOrExcessiveFrequency() {
        val geometry = line(0.0, 12_000.0, step = 25.0)
        val total = Polyline.lengthMeters(geometry)
        val maneuvers = ArrayList<RouteManeuver>()
        maneuvers.add(maneuver(0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Siga", geometry, 0.0, 100.0, "A1"))
        var step = 1
        var offset = 1_000.0
        while (offset < total - 500.0) {
            maneuvers.add(
                maneuver(
                    step++, ManeuverType.TURN, if (step % 2 == 0) ManeuverModifier.RIGHT else ManeuverModifier.LEFT,
                    "Vire", geometry, offset, offset + 200.0, "Rua $step",
                ),
            )
            offset += 1_500.0
        }
        maneuvers.add(maneuver(step, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, "Chegou ao destino", geometry, total, total))
        val curves = ArrayList<RouteCurve>()
        var c = 0
        var cOffset = 600.0
        while (cOffset < total - 300.0) {
            curves.add(
                curve(
                    "curve-${c++}", geometry, cOffset, cOffset + 150.0,
                    if (c % 2 == 0) CurveDirection.RIGHT else CurveDirection.LEFT,
                    if (c % 3 == 0) CurveCategory.SHARP else CurveCategory.MODERATE,
                ),
            )
            cOffset += 1_200.0
        }
        val a = analysis(geometry, maneuvers, curves = curves)
        val fixes = simulation.generateFixes(a, SimulationFixConfig(speedKmh = 60.0, noiseMeters = 2.0, seed = 77L))
        val started = System.nanoTime()
        val result = simulation.run(a, normal, fixes, speechConfig = SimulationSpeechConfig(durationMillis = 1_000L))
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertNoViolations("long journey", result, maxPerMinute = 20)
        assertEquals(NavigationState.ARRIVED, result.finalSnapshot.state)
        assertTrue(result.finalSnapshot.distanceAlongRouteMeters > total - 50.0)
        // Hundreds of updates stay bounded and deterministic; generous bound for CI variability.
        assertTrue("long journey simulation took ${elapsedMs} ms", elapsedMs < 15_000)
        assertTrue(result.logs.size < 20_000)
    }

    @Test
    fun correctnessCheckerDetectsInjectedDefects() {
        fun log(
            event: String, request: SpeechRequest?, progress: Double, timestamp: Long = 2_000L,
            generation: Long = 1L, state: NavigationState = NavigationState.NAVIGATING,
        ) = SimulationLogEntry(
            timestampMillis = timestamp, routeGeneration = generation, sessionId = "s",
            navigationState = state, rawPosition = origin, filteredPosition = origin, gpsAccuracyMeters = 4.0,
            speedMps = 10.0, headingDegrees = 90.0, matchedSegmentIndex = 0, routeProgressMeters = progress,
            lateralErrorMeters = 0.0, routeMatchConfidence = 0.9, gpsConfidence = 0.9,
            selectedManeuverId = null, selectedManeuverType = null, distanceToManeuverMeters = null,
            event = event, request = request, requestId = request?.id, text = request?.text,
        )
        val passedManeuver = SpeechRequest(
            id = 1L, routeGeneration = 1L, category = AnnouncementCategory.NAVIGATION,
            priority = AnnouncementPriority.NAVIGATION_MANEUVER, stage = AnnouncementStage.MANEUVER_NOW,
            targetType = SpeechTargetType.MANEUVER, targetId = "1", text = "Agora: Vire à direita",
            language = "pt-PT", speechRate = 1f, voiceName = null, createdAtMillis = 1_000L,
            targetStartOffsetMeters = 100.0, scheduledDistanceMeters = 10.0, sessionId = "s",
            expiresAtMillis = 1_500L,
        )
        val logs = listOf(
            log("SPEECH_START", passedManeuver, progress = 120.0, timestamp = 2_000L),
            log("SPEECH_START", passedManeuver.copy(id = 2L, targetId = "2"), progress = 130.0, timestamp = 2_100L),
            log("SPEECH_START", passedManeuver.copy(id = 3L, targetId = "3", routeGeneration = 2L), progress = 140.0, timestamp = 2_200L, generation = 1L),
        )
        val kinds = SimulationCorrectnessChecker.check(logs).map { it.kind }.toSet()
        assertTrue(kinds.contains("PASSED_MANEUVER"))
        assertTrue(kinds.contains("DELIVERED_AFTER_EXPIRATION"))
        assertTrue(kinds.contains("STALE_ROUTE_ANNOUNCEMENT"))
    }
}
