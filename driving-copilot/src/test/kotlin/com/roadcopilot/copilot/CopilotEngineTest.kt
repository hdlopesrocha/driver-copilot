package com.roadcopilot.copilot

import com.roadcopilot.curve.CurveAnalysisConfig
import com.roadcopilot.curve.CurveAnalyzer
import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.curve.CurveDirection
import com.roadcopilot.curve.CurveProvenance
import com.roadcopilot.curve.CurveSegment
import com.roadcopilot.curve.CurveSequence
import com.roadcopilot.curve.CurveSequenceType
import com.roadcopilot.curve.CurveShape
import com.roadcopilot.curve.RoadGeometry
import com.roadcopilot.geo.BoundingBox
import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.toDegrees
import com.roadcopilot.geo.toRadians
import com.roadcopilot.hazard.ElevationAnalysis
import com.roadcopilot.hazard.Hazard
import com.roadcopilot.hazard.HazardCategory
import com.roadcopilot.hazard.HazardSeverity
import com.roadcopilot.hazard.HazardSource
import com.roadcopilot.hazard.HazardType
import com.roadcopilot.hazard.MappingStatus
import com.roadcopilot.profile.BuiltInProfiles
import com.roadcopilot.profile.CopilotPolicy
import com.roadcopilot.profile.CopilotVerbosity
import com.roadcopilot.profile.DrivingProfile
import com.roadcopilot.profile.DrivingProfileEngine
import com.roadcopilot.profile.DrivingProfiles
import com.roadcopilot.profile.ProfileType
import com.roadcopilot.road.DataQuality
import com.roadcopilot.road.RouteAnalysis
import com.roadcopilot.road.RouteAnalyzer
import com.roadcopilot.road.RouteCurve
import com.roadcopilot.road.RouteManeuver
import com.roadcopilot.road.RouteAnalysisRequest
import com.roadcopilot.routing.ManeuverModifier
import com.roadcopilot.routing.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToLong

class CopilotEngineTest {
    private val origin = GeoPoint(38.70, -9.14)
    private val normal = BuiltInProfiles.normal()
    private val smooth = BuiltInProfiles.smooth()
    private val defensive = BuiltInProfiles.defensive()
    private val dynamic = BuiltInProfiles.dynamic()

    private fun policy(profile: DrivingProfile): CopilotPolicy = DrivingProfileEngine(profile).resolveCopilotPolicy()

    private fun pointAt(meters: Double) = GeoMath.destination(origin, 90.0, meters)

    private fun curve(
        id: String, start: Double, end: Double, category: CurveCategory, direction: CurveDirection = CurveDirection.RIGHT,
        radius: Double = 150.0, shape: CurveShape = CurveShape.CONSTANT_RADIUS, sequenceId: String? = null,
        nextCurveId: String? = null, nextGap: Double? = null,
    ): RouteCurve {
        val segment = CurveSegment(
            id = id, roadId = "road", start = pointAt(start), end = pointAt(end), entry = pointAt(start), exit = pointAt(end),
            direction = direction, category = category, baseCategory = category, shape = shape, lengthMeters = end - start,
            minRadiusMeters = radius, avgRadiusMeters = radius, maxCurvature = 1.0 / radius, totalHeadingChangeDeg = 60.0,
            confidence = 0.9, provenance = CurveProvenance.SYNTHETIC_TEST, startOffsetMeters = start, endOffsetMeters = end,
            nextCurveId = nextCurveId, nextCurveGapMeters = nextGap, sequenceId = sequenceId,
        )
        return RouteCurve(segment)
    }

    private fun sequence(id: String, type: CurveSequenceType, curves: List<RouteCurve>): CurveSequence {
        val first = curves.first().curve
        val last = curves.last().curve
        return CurveSequence(
            id = id, roadId = "road", type = type, curveIds = curves.map { it.id }, startOffsetMeters = first.startOffsetMeters,
            endOffsetMeters = last.endOffsetMeters, startCoordinate = first.start, endCoordinate = last.end,
            totalLengthMeters = last.endOffsetMeters - first.startOffsetMeters, maxCategory = curves.maxByOrNull { it.curve.category.ordinal }!!.curve.category,
        )
    }

    private fun hazard(
        id: String, type: HazardType, severity: HazardSeverity, start: Double, end: Double? = null,
        mapping: MappingStatus = MappingStatus.EXPLICITLY_MAPPED, source: HazardSource = if (mapping == MappingStatus.EXPLICITLY_MAPPED) HazardSource.OSM_TAG else HazardSource.GEOMETRY_ANALYSIS,
        relatedCurveId: String? = null, attributes: Map<String, String> = emptyMap(), category: HazardCategory = type.category,
    ): Hazard = Hazard(
        id = id, type = type, category = category, severity = severity, confidence = 0.9, source = source, mapping = mapping,
        roadId = "road", location = pointAt(start), startCoord = pointAt(start), endCoord = pointAt(end ?: start),
        startOffsetMeters = start, endOffsetMeters = end ?: start, relatedCurveId = relatedCurveId, attributes = attributes,
    )

    private fun maneuver(index: Int, type: ManeuverType, modifier: ManeuverModifier, instruction: String, start: Double, end: Double, road: String? = null) =
        RouteManeuver(index, instruction, type, modifier, road, end - start, start, end)

    private fun analysis(
        total: Double = 1_000.0, curves: List<RouteCurve> = emptyList(), sequences: List<CurveSequence> = emptyList(),
        hazards: List<Hazard> = emptyList(), maneuvers: List<RouteManeuver> = emptyList(), routeId: String = "route-test",
    ): RouteAnalysis = RouteAnalysis(
        routeId = routeId, analysisVersion = 1, geometry = listOf(pointAt(0.0), pointAt(total / 2), pointAt(total)),
        distanceMeters = total, curves = curves, sequences = sequences, hazards = hazards, maneuvers = maneuvers,
        roadSegments = emptyList(), elevationProfile = null, elevationAnalysis = null,
        dataQuality = DataQuality(corridorAvailable = false, matchedWayFraction = 0.0, speedLimitCoverageFraction = 0.0, elevationAvailable = false),
    )

    private data class Spoken(val request: SpeechRequest, val progressMeters: Double)

    /** Simulates instant speech: every tick drains the whole queue. */
    private fun simulate(
        engine: CopilotEngine, totalMeters: Double, speedMps: Double = 16.667, dtSeconds: Double = 1.0,
        startMeters: Double = 0.0, endMeters: Double = totalMeters + 80.0,
    ): List<Spoken> {
        val spoken = ArrayList<Spoken>()
        var progress = startMeters
        var t = 1_000L
        var guard = 0
        while (progress <= endMeters && guard++ < 5_000) {
            engine.onVehicleState(CopilotVehicleState(t, progress, speedMps))
            while (true) {
                val req = engine.queue.next() ?: break
                spoken.add(Spoken(req, progress))
            }
            progress += speedMps * dtSeconds
            t += (dtSeconds * 1000).roundToLong()
        }
        return spoken
    }

    private fun realGeometry(): List<GeoPoint> {
        var pos = origin; var heading = 90.0
        val pts = mutableListOf(origin)
        fun straight(m: Double) { var r = m; while (r > 1e-9) { val ds = minOf(5.0, r); pos = GeoMath.destination(pos, heading, ds); pts.add(pos); r -= ds } }
        fun arc(radius: Double, deg: Double) { var r = abs(toRadians(deg)) * radius; while (r > 1e-9) { val ds = minOf(2.0, r); heading += toDegrees(ds / radius); pos = GeoMath.destination(pos, heading, ds); pts.add(pos); r -= ds } }
        straight(80.0)
        arc(600.0, 38.0)    // very slight
        straight(120.0)
        arc(300.0, 55.0)    // slight
        straight(120.0)
        arc(150.0, 75.0)    // moderate
        straight(140.0)
        arc(60.0, 68.0)     // sharp
        straight(150.0)
        return pts
    }

    // ------------------------------------------------------------------ mandatory acceptance

    @Test
    fun everyCurveOnSimulatedRouteIsAnnouncedForEveryBuiltInProfile() {
        val geometry = realGeometry()
        val analyzed = RouteAnalyzer().analyze(RouteAnalysisRequest("real-route", geometry))
        val curves = analyzed.curves
        assertTrue("expected at least 4 real curves, got ${curves.map { it.curve.category }}", curves.size >= 4)
        assertTrue(curves.any { it.curve.category == CurveCategory.SHARP })
        assertTrue(curves.any { it.curve.category == CurveCategory.MODERATE })

        for (profile in DrivingProfiles.builtIns()) {
            val engine = CopilotEngine(policy(profile))
            engine.onRoute(analyzed, 1L)
            val spoken = simulate(engine, analyzed.distanceMeters, speedMps = 60_000.0 / 3600.0)
            val curveRequests = spoken.filter { it.request.targetType == SpeechTargetType.CURVE && it.request.curveId != null && it.request.stage != AnnouncementStage.COMPLETION }
            for (routeCurve in curves) {
                val forCurve = curveRequests.filter { it.request.curveId == routeCurve.id }
                assertTrue("[${profile.profileType}] curve ${routeCurve.id} was never announced. requests=${curveRequests.map { it.request.text }}", forCurve.isNotEmpty())
                assertTrue("[${profile.profileType}] curve ${routeCurve.id} not marked mustBeSpoken", forCurve.all { it.request.mustBeSpoken })
                val first = forCurve.first()
                assertTrue(
                    "[${profile.profileType}] curve ${routeCurve.id} announced too late at ${first.progressMeters} (entry ${routeCurve.entryOffsetMeters})",
                    first.progressMeters <= routeCurve.entryOffsetMeters + 0.01,
                )
                assertTrue(forCurve.all { it.request.text.isNotBlank() })
            }
            // No exact duplicate utterances (same route generation / target / stage).
            val keys = spoken.map { it.request.dedupeKey }
            assertEquals("duplicate utterance keys for ${profile.profileType}", keys.size, keys.toSet().size)
            // Language and speed come from the active profile policy.
            assertTrue(spoken.all { it.request.language == profile.configuration.voice.language })
            assertTrue(spoken.all { abs(it.request.speechRate - profile.configuration.voice.speechRate) < 1e-6f })
        }
    }

    @Test
    fun everyCurveIsAnnouncedAtLowAndHighSpeedAndInEnglish() {
        val geometry = realGeometry()
        val analyzed = RouteAnalyzer().analyze(RouteAnalysisRequest("real-route-speed", geometry))
        val englishPolicy = policy(normal).copy(language = "en", profileType = ProfileType.NORMAL)
        for (speedKmh in listOf(15.0, 50.0, 110.0)) {
            val engine = CopilotEngine(englishPolicy)
            engine.onRoute(analyzed, 1L)
            val spoken = simulate(engine, analyzed.distanceMeters, speedMps = speedKmh / 3.6, dtSeconds = 1.0)
            val curveRequests = spoken.filter { it.request.targetType == SpeechTargetType.CURVE }
            for (routeCurve in analyzed.curves) {
                assertTrue("speed $speedKmh curve ${routeCurve.id}", curveRequests.any { it.request.curveId == routeCurve.id && it.request.stage != AnnouncementStage.COMPLETION })
            }
            assertTrue(curveRequests.isNotEmpty() && curveRequests.all { it.request.text.any { c -> c.isLetter() } })
            assertTrue(curveRequests.any { it.request.text.contains("curve") || it.request.text.contains("Sequence") || it.request.text.contains("End of") })
        }
    }

    // ------------------------------------------------------------------ curve stages & texts

    @Test
    fun minimalVerbosityStillAnnouncesVerySlightCurveInPortuguese() {
        val engine = CopilotEngine(policy(normal))
        val c = curve("c-very-slight", 300.0, 380.0, CurveCategory.VERY_SLIGHT, CurveDirection.RIGHT, 550.0)
        engine.onRoute(analysis(curves = listOf(c)), 1L)
        val spoken = simulate(engine, 1_000.0)
        val req = spoken.filter { it.request.curveId == "c-very-slight" && it.request.stage != AnnouncementStage.COMPLETION }
        assertEquals(1, req.size)
        val text = req[0].request.text
        assertTrue("text was: $text", text.contains("curva muito ligeira à direita"))
        assertTrue(text.startsWith("Em ") || text.startsWith("Curva"))
        assertEquals(AnnouncementCategory.CURVE, req[0].request.category)
        assertEquals(AnnouncementPriority.SLIGHT_CURVE, req[0].request.priority)
        assertTrue(req[0].request.mustBeSpoken)
        assertTrue(req[0].progressMeters <= 300.0)

        // Very slight curve in DETAILED verbosity receives EARLY and APPROACH.
        val detailed = normal.copy(configuration = normal.configuration.copy(voice = normal.configuration.voice.copy(verbosity = CopilotVerbosity.DETAILED)))
        val engineDetailed = CopilotEngine(policy(normal)) // use minimal-like check for DETAILED via policy
        engineDetailed.updatePolicy(policy(normal).copy(verbosity = CopilotVerbosity.DETAILED))
        engineDetailed.onRoute(analysis(curves = listOf(c)), 1L)
        val spokenDetailed = simulate(engineDetailed, 1_000.0).filter { it.request.curveId == "c-very-slight" }
        assertTrue(spokenDetailed.size >= 2)
        assertEquals(setOf(AnnouncementStage.EARLY, AnnouncementStage.APPROACH), spokenDetailed.map { it.request.stage }.toSet())
        assertTrue(spokenDetailed.first().progressMeters < spokenDetailed.last().progressMeters)
    }

    @Test
    fun sharpCurveReceivesAdvanceAndImmediateStagesWithSlowdownAdvice() {
        val engine = CopilotEngine(policy(normal))
        val c = curve("c-sharp", 500.0, 570.0, CurveCategory.SHARP, CurveDirection.RIGHT, 65.0)
        engine.onRoute(analysis(curves = listOf(c)), 1L)
        val spoken = simulate(engine, 1_000.0)
        val req = spoken.filter { it.request.curveId == "c-sharp" }
        assertEquals(listOf(AnnouncementStage.EARLY, AnnouncementStage.IMMEDIATE), req.map { it.request.stage })
        assertEquals("Em 300 metros, curva apertada à direita.", req[0].request.text)
        assertEquals(200.0, req[0].progressMeters, 0.2) // d = 300 m at 60 km/h
        assertEquals("Curva apertada à direita dentro de 70 metros. Reduza progressivamente a velocidade.", req[1].request.text)
        assertEquals(433.3, req[1].progressMeters, 0.2)
        assertTrue(req.all { it.request.priority == AnnouncementPriority.UPCOMING_SHARP_CURVE })
        assertTrue(req.all { it.request.curveId == "c-sharp" })

        // Defensive adds intermediate stage and an earlier start.
        val defEngine = CopilotEngine(policy(defensive))
        defEngine.onRoute(analysis(curves = listOf(c)), 1L)
        val defReq = simulate(defEngine, 1_000.0).filter { it.request.curveId == "c-sharp" }
        assertTrue(defReq.size >= 3)
        assertTrue(defReq.first().progressMeters < req.first().progressMeters)
        assertTrue(defReq.any { it.request.stage == AnnouncementStage.INTERMEDIATE })
        assertTrue(defReq.any { it.request.stage == AnnouncementStage.COMPLETION && it.request.text == "Fim da curva." })
        assertTrue(defReq.first().request.text.contains("Reduza progressivamente a velocidade") || defReq.any { it.request.text.contains("Reduza progressivamente a velocidade") })
    }

    @Test
    fun verySharpCurveAnnouncedWithSlowdownAndSmoothProfileHint() {
        val c = curve("c-very-sharp", 400.0, 440.0, CurveCategory.VERY_SHARP, CurveDirection.LEFT, 28.0)
        val smoothEngine = CopilotEngine(policy(smooth))
        smoothEngine.onRoute(analysis(curves = listOf(c)), 1L)
        val smoothSpoken = simulate(smoothEngine, 1_000.0).filter { it.request.curveId == "c-very-sharp" && it.request.stage != AnnouncementStage.COMPLETION }
        assertEquals(1, smoothSpoken.size)
        val text = smoothSpoken[0].request.text
        assertTrue("text: $text", text.contains("Daqui a") && text.contains("curva muito apertada à esquerda"))
        assertTrue(text.contains("Reduza progressivamente a velocidade."))
        assertTrue(text.contains("Mantenha uma condução suave."))
        assertTrue(smoothSpoken[0].request.mustBeSpoken)
        assertTrue(smoothSpoken[0].progressMeters <= 400.0)
    }

    @Test
    fun gpsJitterDoesNotDuplicateCurveAnnouncements() {
        val engine = CopilotEngine(policy(normal))
        val c = curve("c-jitter", 500.0, 570.0, CurveCategory.SHARP, CurveDirection.RIGHT, 65.0)
        engine.onRoute(analysis(curves = listOf(c)), 1L)
        val spoken = ArrayList<SpeechRequest>()
        var t = 1_000L
        // Reach EARLY trigger (d <= 300) without draining immediately.
        engine.onVehicleState(CopilotVehicleState(t, 199.0, 16.667))
        repeat(20) {
            // GPS fluctuates around the trigger point by several metres.
            val p = 200.0 + (if (it % 2 == 0) 12.0 else -12.0)
            engine.onVehicleState(CopilotVehicleState(t + it * 100L, p, 16.667))
        }
        while (true) { val r = engine.queue.next() ?: break; spoken.add(r) }
        assertEquals(1, spoken.count { it.stage == AnnouncementStage.EARLY })
        assertEquals(0, spoken.count { it.stage == AnnouncementStage.IMMEDIATE })
        // Continue to immediate zone with jitter.
        repeat(20) {
            val p = 428.0 + (if (it % 2 == 0) 8.0 else -8.0)
            engine.onVehicleState(CopilotVehicleState(t + 5_000L + it * 100L, p, 16.667))
        }
        while (true) { val r = engine.queue.next() ?: break; spoken.add(r) }
        assertEquals(2, spoken.size)
        assertEquals(listOf(AnnouncementStage.EARLY, AnnouncementStage.IMMEDIATE), spoken.map { it.stage })
        assertTrue(engine.hasAnnouncedCurve("c-jitter"))
    }

    @Test
    fun startingRouteInsideCurveAnnouncesItImmediatelyAndSkipsCurvesBehind() {
        val behind = curve("c-behind", 100.0, 160.0, CurveCategory.SHARP, CurveDirection.RIGHT, 60.0)
        val current = curve("c-current", 330.0, 400.0, CurveCategory.MODERATE, CurveDirection.LEFT, 140.0)
        val ahead = curve("c-ahead", 500.0, 560.0, CurveCategory.SHARP, CurveDirection.RIGHT, 65.0)
        val engine = CopilotEngine(policy(normal))
        engine.onRoute(analysis(curves = listOf(behind, current, ahead)), 1L)
        val spoken = simulate(engine, 1_000.0, startMeters = 350.0)
        val ids = spoken.filter { it.request.targetType == SpeechTargetType.CURVE }.mapNotNull { it.request.curveId }.toSet()
        assertFalse("curve behind start must not be announced", "c-behind" in ids)
        assertTrue("current curve must be announced", "c-current" in ids)
        assertTrue("ahead curve must be announced", "c-ahead" in ids)
        val firstCurrent = spoken.first { it.request.curveId == "c-current" }
        assertEquals(AnnouncementStage.CATCH_UP, firstCurrent.request.stage)
        assertEquals(350.0, firstCurrent.progressMeters, 1e-9)
        assertTrue("text: ${firstCurrent.request.text}", firstCurrent.request.text.contains("Curva moderada à esquerda, agora."))
        assertEquals(AnnouncementPriority.MODERATE_CURVE, firstCurrent.request.priority)
        // Snapshot exposes the curve currently being negotiated.
        assertTrue(engine.snapshot.value.nextCurve == null || engine.snapshot.value.nextCurve!!.curveId != "c-behind")
    }

    @Test
    fun barelyBeforeEntryCatchUpGuaranteeAnnouncesBeforePassing() {
        // A large GPS jump lands 25 m before entry with no prior announcement: catch-up fires before entry.
        val engine = CopilotEngine(policy(normal))
        val c = curve("c-jump", 500.0, 570.0, CurveCategory.VERY_SHARP, CurveDirection.RIGHT, 30.0)
        engine.onRoute(analysis(curves = listOf(c)), 1L)
        engine.onVehicleState(CopilotVehicleState(1_000L, 475.0, 16.667))
        val req = engine.queue.next()
        assertNotNull(req)
        assertEquals("c-jump", req!!.curveId)
        assertEquals(AnnouncementStage.CATCH_UP, req.stage)
        assertEquals(AnnouncementPriority.IMMEDIATE_ROAD_HAZARD, req.priority) // very sharp catch-up
        assertEquals("Curva muito apertada à direita, agora. Reduza progressivamente a velocidade.", req.text)
        assertTrue(req.mustBeSpoken)
        assertEquals(25.0, req.scheduledDistanceMeters!!, 1e-9)
    }

    // ------------------------------------------------------------------ sequences

    @Test
    fun consecutiveCurvesAreAnnouncedCoherentlyAndEveryCurveIsStillSpoken() {
        val c1 = curve("c1", 200.0, 260.0, CurveCategory.MODERATE, CurveDirection.RIGHT, 150.0, sequenceId = "seq-main")
        val c2 = curve("c2", 300.0, 360.0, CurveCategory.MODERATE, CurveDirection.LEFT, 150.0, sequenceId = "seq-main", nextCurveId = "c1")
        val c3 = curve("c3", 400.0, 460.0, CurveCategory.MODERATE, CurveDirection.RIGHT, 150.0, sequenceId = "seq-main", nextCurveId = "c2")
        val c4 = curve("c4", 500.0, 560.0, CurveCategory.MODERATE, CurveDirection.LEFT, 150.0, sequenceId = "seq-main", nextCurveId = "c3")
        val curves = listOf(c1, c2, c3, c4).mapIndexed { i, rc ->
            if (i < 3) rc.copy(curve = rc.curve.copy(nextCurveId = listOf("c1", "c2", "c3", "c4")[i + 1], nextCurveGapMeters = 40.0)) else rc
        }
        val seqMain = sequence("seq-main", CurveSequenceType.SEQUENCE, curves)
        val seqRev1 = sequence("seq-rev1", CurveSequenceType.REVERSE_CURVE, curves.take(2))
        val sequences = listOf(seqMain, seqRev1)
        val engine = CopilotEngine(policy(normal))
        engine.onRoute(analysis(curves = curves, sequences = sequences), 1L)
        val spoken = simulate(engine, 1_000.0)
        val curveSpoken = spoken.filter { it.request.targetType == SpeechTargetType.CURVE }
        // Every curve has its own must-be-spoken announcement before entry.
        for (id in listOf("c1", "c2", "c3", "c4")) {
            val req = curveSpoken.filter { it.request.curveId == id && it.request.stage != AnnouncementStage.COMPLETION }
            assertTrue("$id not announced", req.isNotEmpty())
            assertTrue(req.all { it.request.mustBeSpoken })
            assertTrue(req.first().progressMeters <= curves.first { it.id == id }.entryOffsetMeters + 0.01)
        }
        // Sequence summary first.
        val summary = spoken.firstOrNull { it.request.stage == AnnouncementStage.SEQUENCE_SUMMARY }
        assertNotNull(summary)
        assertTrue(summary!!.request.text.startsWith("Sequência de quatro curvas consecutivas nos próximos "))
        assertTrue(summary.request.text.endsWith(" metros."))
        assertEquals(0.0, summary.progressMeters, 1e-9)
        // First curve mentions the immediately following opposite curve with its direction.
        val firstC1 = curveSpoken.first { it.request.curveId == "c1" && it.request.stage != AnnouncementStage.COMPLETION }
        assertTrue("text: ${firstC1.request.text}", firstC1.request.text.contains("curva moderada à direita, seguida de outra curva moderada à esquerda"))
        // Second curve is introduced as a following curve.
        val firstC2 = curveSpoken.first { it.request.curveId == "c2" && it.request.stage != AnnouncementStage.COMPLETION }
        assertTrue("text: ${firstC2.request.text}", firstC2.request.text.contains("segue-se outra curva moderada à esquerda") || firstC2.request.text.contains("Segue-se outra curva moderada à esquerda"))
        // End-of-sequence message after the fourth curve.
        val completion = spoken.firstOrNull { it.request.stage == AnnouncementStage.COMPLETION && it.request.targetType == SpeechTargetType.SEQUENCE }
        assertNotNull(completion)
        assertEquals("Fim da sequência de curvas. Estrada mais aberta à frente.", completion!!.request.text)
        assertTrue(completion.progressMeters > 565.0)
        assertEquals(1, spoken.count { it.request.stage == AnnouncementStage.COMPLETION && it.request.targetType == SpeechTargetType.SEQUENCE })
    }

    // ------------------------------------------------------------------ hazards

    @Test
    fun hazardsAreAnnouncedWithCorrectWordingMergingAndProvenance() {
        val hazards = listOf(
            hazard("h-bridge", HazardType.NARROW_BRIDGE, HazardSeverity.HIGH, 400.0),
            hazard("h-animal", HazardType.ANIMAL_CROSSING, HazardSeverity.HIGH, 420.0, attributes = mapOf("hazard" to "animal_crossing")),
            hazard("h-descent", HazardType.STEEP_DESCENT, HazardSeverity.MEDIUM, 300.0, 1_000.0, mapping = MappingStatus.INFERRED, source = HazardSource.ELEVATION_ANALYSIS),
            hazard("h-gravel", HazardType.GRAVEL_ROAD, HazardSeverity.LOW, 600.0, 700.0, attributes = mapOf("surface" to "gravel")),
            hazard("h-inferred-bend", HazardType.SHARP_BEND, HazardSeverity.HIGH, 500.0, 560.0, mapping = MappingStatus.INFERRED, relatedCurveId = "c1"),
        )
        val c1 = curve("c1", 500.0, 560.0, CurveCategory.SHARP, CurveDirection.RIGHT, 60.0)
        val engine = CopilotEngine(policy(normal))
        engine.onRoute(analysis(curves = listOf(c1), hazards = hazards), 1L)
        val spoken = simulate(engine, 1_000.0)
        val hazardSpeech = spoken.filter { it.request.targetType == SpeechTargetType.HAZARD }
        // Bridge + animal crossing merged into one sentence at the same priority and distance.
        val merged = hazardSpeech.filter { it.request.stage == AnnouncementStage.HAZARD && it.request.text.contains("ponte estreita") }
        assertEquals(1, merged.size)
        val mergedText = merged[0].request.text
        assertTrue("merged text: $mergedText", mergedText.contains("ponte estreita") && mergedText.contains("zona com passagem de animais identificada"))
        assertTrue(mergedText.contains(" e "))
        assertTrue(mergedText.startsWith("Daqui a "))
        assertFalse(mergedText.contains("Há animais"))
        assertEquals(AnnouncementPriority.IMMEDIATE_ROAD_HAZARD, merged[0].request.priority)
        assertEquals(AnnouncementCategory.HAZARD, merged[0].request.category)
        assertFalse(merged[0].request.mustBeSpoken)
        // Steep descent interval wording.
        val descent = hazardSpeech.first { it.request.text.contains("Descida acentuada") }
        assertEquals("Descida acentuada durante os próximos 700 metros.", descent.request.text)
        assertEquals(AnnouncementCategory.ELEVATION, descent.request.category)
        assertEquals(AnnouncementPriority.UPCOMING_SHARP_CURVE, descent.request.priority)
        // Gravel interval.
        val gravel = hazardSpeech.first { it.request.text.contains("gravilha") }
        assertEquals("Durante os próximos 100 metros, piso de gravilha.", gravel.request.text)
        // Inferred geometry hazard tied to a curve is not announced twice; the curve system covers it.
        assertTrue(hazardSpeech.none { it.request.hazardId == "h-inferred-bend" })
        assertTrue(spoken.any { it.request.curveId == "c1" && it.request.mustBeSpoken })
        // Each hazard announced at most once per generation (no repeats unless enabled).
        assertTrue(hazardSpeech.none { it.request.stage == AnnouncementStage.HAZARD_REPEAT })
        // Everything announced before its start offset (point hazards) / entry into interval.
        for (s in hazardSpeech) {
            val start = hazards.first { it.id == s.request.hazardId }.startOffsetMeters!!
            assertTrue("${s.request.hazardId} announced at ${s.progressMeters} after start $start", s.progressMeters <= start + 0.01)
        }
    }

    @Test
    fun highSeverityRepeatAndHazardCategoryFiltering() {
        val hazards = listOf(
            hazard("h-bridge", HazardType.NARROW_BRIDGE, HazardSeverity.HIGH, 400.0),
            hazard("h-descent", HazardType.STEEP_DESCENT, HazardSeverity.MEDIUM, 300.0, 900.0, mapping = MappingStatus.INFERRED, source = HazardSource.ELEVATION_ANALYSIS),
            hazard("h-gravel", HazardType.GRAVEL_ROAD, HazardSeverity.LOW, 600.0, 700.0),
            hazard("h-animal", HazardType.ANIMAL_CROSSING, HazardSeverity.MEDIUM, 750.0),
        )
        val repeatPolicy = policy(normal).copy(highSeverityHazardRepeat = true)
        val engine = CopilotEngine(repeatPolicy)
        engine.onRoute(analysis(hazards = hazards), 1L)
        val spoken = simulate(engine, 1_000.0)
        val repeats = spoken.filter { it.request.stage == AnnouncementStage.HAZARD_REPEAT }
        assertEquals(1, repeats.size)
        assertEquals("h-bridge", repeats[0].request.hazardId)
        assertTrue(repeats[0].request.text.startsWith("Atenção: ") && repeats[0].request.text.contains("ponte estreita"))
        assertTrue(repeats[0].progressMeters in 300.0..400.0)

        // Only essential categories enabled: infrastructure, surface and environmental hazards are skipped.
        val essentialsOnly = policy(normal).copy(enabledHazardCategories = setOf(HazardCategory.ROAD_GEOMETRY, HazardCategory.ELEVATION))
        val engine2 = CopilotEngine(essentialsOnly)
        engine2.onRoute(analysis(hazards = hazards), 1L)
        val texts = simulate(engine2, 1_000.0).filter { it.request.targetType == SpeechTargetType.HAZARD }.map { it.request.text }
        assertTrue(texts.any { it.contains("Descida acentuada") })
        assertTrue(texts.none { it.contains("ponte") || it.contains("gravilha") || it.contains("animais") })
    }

    // ------------------------------------------------------------------ navigation

    @Test
    fun navigationManeuversAreAnnouncedAtAdaptiveDistances() {
        val maneuvers = listOf(
            maneuver(0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Siga pela Rua A", 0.0, 50.0, "Rua A"),
            maneuver(1, ManeuverType.TURN, ManeuverModifier.RIGHT, "Vire à direita na Rua B", 300.0, 500.0, "Rua B"),
            maneuver(2, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, "Chegou ao destino", 500.0, 800.0),
        )
        val engine = CopilotEngine(policy(normal))
        engine.onRoute(analysis(total = 800.0, maneuvers = maneuvers), 1L)
        val spoken = simulate(engine, 800.0)
        val nav = spoken.filter { it.request.category == AnnouncementCategory.NAVIGATION }
        assertTrue(nav.all { it.request.priority == AnnouncementPriority.NAVIGATION_MANEUVER })
        val depart = nav.filter { it.request.targetId == "0" }
        assertEquals(1, depart.size)
        assertEquals(AnnouncementStage.MANEUVER_NOW, depart[0].request.stage)
        assertEquals("Siga pela Rua A.", depart[0].request.text)
        val turn = nav.filter { it.request.targetId == "1" }
        assertEquals(listOf(AnnouncementStage.MANEUVER_ADVANCE, AnnouncementStage.MANEUVER_NOW), turn.map { it.request.stage })
        assertTrue(turn[0].request.text.startsWith("Em ") && turn[0].request.text.endsWith("vire à direita na Rua B."))
        assertTrue(turn[0].progressMeters <= 300.0 - 150.0 + 0.01)
        assertEquals("Agora: Vire à direita na Rua B.", turn[1].request.text)
        assertTrue(turn[1].progressMeters in 271.0..300.0)
        val arrive = nav.filter { it.request.targetId == "2" }
        assertTrue(arrive.any { it.request.stage == AnnouncementStage.MANEUVER_ADVANCE && it.request.text.endsWith("chegará ao destino.") })
        val arrivedNow = arrive.first { it.request.stage == AnnouncementStage.MANEUVER_NOW }
        assertEquals("Chegou ao destino.", arrivedNow.request.text)
        assertTrue(arrivedNow.progressMeters >= 780.0 - 0.01)
    }

    // ------------------------------------------------------------------ queue, route changes, profile switching

    @Test
    fun queueOrdersByPriorityDeduplicatesAndProtectsCurveAnnouncements() {
        val queue = AnnouncementQueue()
        fun req(id: Long, priority: AnnouncementPriority, stage: AnnouncementStage = AnnouncementStage.INFO, mustBeSpoken: Boolean = false, start: Double? = null, generation: Long = 1L) =
            SpeechRequest(id, generation, AnnouncementCategory.TRIP_INFO, priority, stage, SpeechTargetType.INFO, "t$id", "text $id", "pt-PT", 1.0f, null, 0L, start, mustBeSpoken = mustBeSpoken)
        assertTrue(queue.enqueue(req(1, AnnouncementPriority.INFO_VEHICLE_UPDATE, start = 100.0)))
        assertTrue(queue.enqueue(req(2, AnnouncementPriority.UPCOMING_SHARP_CURVE, mustBeSpoken = true, start = 300.0)))
        assertTrue(queue.enqueue(req(3, AnnouncementPriority.CRITICAL_VEHICLE_SAFETY)))
        assertTrue(queue.enqueue(req(4, AnnouncementPriority.NAVIGATION_MANEUVER, start = 500.0)))
        assertTrue(queue.enqueue(req(5, AnnouncementPriority.IMMEDIATE_ROAD_HAZARD, start = 250.0)))
        assertTrue(queue.enqueue(req(6, AnnouncementPriority.MODERATE_CURVE, start = 200.0)))
        assertTrue(queue.enqueue(req(7, AnnouncementPriority.SLIGHT_CURVE, start = 150.0)))
        assertEquals(7, queue.size())
        assertEquals(listOf(3L, 5L, 2L, 4L, 6L, 7L, 1L), queue.pendingForTest().map { it.id })
        // Duplicate key is rejected.
        assertFalse(queue.enqueue(req(3, AnnouncementPriority.CRITICAL_VEHICLE_SAFETY)))
        assertEquals(7, queue.size())
        // Obsolete pruning drops non-essential past targets but never mustBeSpoken curve announcements.
        val dropped = queue.dropObsolete(260.0)
        assertEquals(setOf(1L, 7L, 6L), dropped.map { it.id }.toSet()) // start < 240 (260-20)
        assertTrue(dropped.none { it.mustBeSpoken })
        assertTrue(queue.pendingForTest().any { it.id == 2L && it.mustBeSpoken })
        // Generation cancellation removes other generations only.
        assertTrue(queue.enqueue(req(9, AnnouncementPriority.MODERATE_CURVE, generation = 2L, start = 400.0)))
        val cancelled = queue.removeOtherGenerations(2L)
        assertEquals(setOf(3L, 5L, 2L, 4L), cancelled.map { it.id }.toSet())
        assertEquals(listOf(9L), queue.pendingForTest().map { it.id })
        val next = queue.next()!!
        assertEquals(9L, next.id)
        assertNull(queue.next())
        queue.clear()
        assertEquals(0, queue.size())
    }

    @Test
    fun routeRecalculationCancelsOldPendingSpeechAndAllowsFreshAnnouncements() {
        val analysisA = analysis(routeId = "A", curves = listOf(curve("curve-a", 500.0, 560.0, CurveCategory.SHARP, CurveDirection.RIGHT, 65.0)))
        val analysisB = analysis(routeId = "B", curves = listOf(curve("curve-a", 480.0, 540.0, CurveCategory.SHARP, CurveDirection.LEFT, 60.0)))
        val engine = CopilotEngine(policy(normal))
        engine.onRoute(analysisA, 1L)
        engine.onVehicleState(CopilotVehicleState(1_000L, 200.0, 16.667)) // EARLY due at d=300
        assertTrue(engine.queue.size() >= 1)
        val pending = engine.queue.pendingForTest()
        assertTrue(pending.all { it.routeGeneration == 1L && it.curveId == "curve-a" })
        // Route recalculated: old queued items are cancelled and returned.
        val cancelled = engine.onRoute(analysisB, 2L)
        assertEquals(pending.map { it.id }.toSet(), cancelled.map { it.id }.toSet())
        assertTrue(cancelled.all { it.routeGeneration == 1L })
        assertEquals(0, engine.queue.size())
        assertFalse(engine.hasAnnouncedCurve("curve-a"))
        // New generation announces the recalculated curve from scratch.
        val spoken = simulate(engine, 1_000.0, startMeters = 200.0)
        val req = spoken.filter { it.request.curveId == "curve-a" && it.request.stage != AnnouncementStage.COMPLETION }
        assertTrue(req.isNotEmpty())
        assertTrue(req.all { it.request.routeGeneration == 2L })
        assertTrue(req.first().request.text.contains("esquerda"))
    }

    @Test
    fun switchingDrivingProfileMidNavigationKeepsDeliveredAnnouncementsAndAppliesNewPolicy() {
        val c1 = curve("c1", 300.0, 360.0, CurveCategory.MODERATE, CurveDirection.RIGHT, 150.0)
        val c2 = curve("c2", 800.0, 860.0, CurveCategory.MODERATE, CurveDirection.LEFT, 150.0)
        val route = analysis(total = 1_400.0, curves = listOf(c1, c2))
        // Baseline: Normal policy throughout.
        val baseline = CopilotEngine(policy(normal))
        baseline.onRoute(route, 1L)
        val baselineSpoken = simulate(baseline, 1_400.0, startMeters = 0.0, endMeters = 1_400.0)
        val baselineC2First = baselineSpoken.first { it.request.curveId == "c2" && it.request.stage != AnnouncementStage.COMPLETION }

        // Switching run: Normal until c1 is past, then Defensive for the rest of the trip.
        val engine = CopilotEngine(policy(normal))
        engine.onRoute(route, 1L)
        val spoken = ArrayList<Spoken>()
        var progress = 0.0
        var t = 1_000L
        var switched = false
        while (progress <= 1_400.0) {
            if (!switched && progress >= 400.0) {
                engine.updatePolicy(policy(defensive).copy(language = "en", speechRate = 1.1f))
                switched = true
            }
            engine.onVehicleState(CopilotVehicleState(t, progress, 16.667))
            while (true) { val r = engine.queue.next() ?: break; spoken.add(Spoken(r, progress)) }
            progress += 16.667; t += 1_000
        }
        // c1 announcements delivered under Normal are not repeated after the switch.
        assertEquals(1, spoken.count { it.request.curveId == "c1" && it.request.stage == AnnouncementStage.APPROACH })
        assertEquals(1, spoken.count { it.request.curveId == "c1" && it.request.stage == AnnouncementStage.EARLY })
        assertFalse(spoken.any { it.request.curveId == "c1" && it.request.stage == AnnouncementStage.COMPLETION })
        // c2 gets Defensive's detailed stages, spoken in English at the new rate.
        val c2Spoken = spoken.filter { it.request.curveId == "c2" }
        assertEquals(listOf(AnnouncementStage.EARLY, AnnouncementStage.APPROACH, AnnouncementStage.COMPLETION), c2Spoken.map { it.request.stage })
        assertTrue(c2Spoken.all { it.request.language == "en" && abs(it.request.speechRate - 1.1f) < 1e-6f })
        assertTrue(c2Spoken.first().request.text.startsWith("In "))
        // Defensive anticipation means c2 is announced earlier than in the Normal baseline.
        assertTrue(c2Spoken.first().progressMeters < baselineC2First.progressMeters)
        assertTrue(c2Spoken.first().progressMeters < 400.5)
        // Both curves were still announced.
        assertTrue(engine.deliveredCurves().containsAll(listOf("c1", "c2")))
    }

    // ------------------------------------------------------------------ gear advice & external warnings

    @Test
    fun gearAdviceAndExternalWarningsRespectVoicePriorities() {
        val c = curve("c1", 500.0, 570.0, CurveCategory.SHARP, CurveDirection.RIGHT, 65.0)
        val engine = CopilotEngine(policy(normal))
        engine.onRoute(analysis(curves = listOf(c)), 1L)
        val gear = engine.announceGearAdvice("Pode aumentar para a quarta mudança.", "You can shift up to fourth gear.", 1_000L, "rpm_high_upshift:4")
        assertNotNull(gear)
        assertEquals(AnnouncementCategory.GEAR_ADVICE, gear!!.category)
        assertEquals(AnnouncementPriority.INFO_VEHICLE_UPDATE, gear.priority)
        assertEquals("Pode aumentar para a quarta mudança.", gear.text)
        // Identical dedupe key is not enqueued twice.
        assertNull(engine.announceGearAdvice("Pode aumentar para a quarta mudança.", "en", 1_100L, "rpm_high_upshift:4"))
        val critical = engine.enqueueExternal(AnnouncementCategory.VEHICLE_WARNING, AnnouncementPriority.CRITICAL_VEHICLE_SAFETY, "Temperatura do motor elevada.", "Engine temperature high.", "health:coolant", 1_050L)
        val fuel = engine.enqueueExternal(AnnouncementCategory.FUEL_WARNING, AnnouncementPriority.INFO_VEHICLE_UPDATE, "Nível de combustível baixo.", "Low fuel level.", "fuel:low", 1_060L)
        assertNotNull(critical); assertNotNull(fuel)
        // Sharp curve advance enters the queue later but outranks informational items.
        engine.onVehicleState(CopilotVehicleState(2_000L, 200.0, 16.667))
        val ordered = engine.queue.pendingForTest()
        assertEquals(AnnouncementPriority.CRITICAL_VEHICLE_SAFETY, ordered[0].priority)
        assertEquals(AnnouncementPriority.UPCOMING_SHARP_CURVE, ordered[1].priority)
        assertEquals("c1", ordered[1].curveId)
        assertTrue(ordered.drop(2).all { it.priority == AnnouncementPriority.INFO_VEHICLE_UPDATE })
        // The curve announcement is never dropped by obsolete pruning even if the target was passed.
        assertEquals(0, engine.queue.dropObsolete(600.0).count { it.mustBeSpoken && it.curveId == "c1" && 600.0 < 500.0 })
        // English policy selects the English text for gear advice.
        val englishEngine = CopilotEngine(policy(normal).copy(language = "en"))
        englishEngine.onRoute(analysis(), 1L)
        val enGear = englishEngine.announceGearAdvice("Pode aumentar.", "You can shift up.", 1_000L, "k1")!!
        assertEquals("You can shift up.", enGear.text)
        assertEquals("en", enGear.language)
    }

    @Test
    fun snapshotExposesUpcomingCurveHazardAndManeuver() {
        val c = curve("c-snap", 400.0, 460.0, CurveCategory.MODERATE, CurveDirection.LEFT, 140.0)
        val hazard = hazard("h-snap", HazardType.RAILWAY_CROSSING, HazardSeverity.HIGH, 250.0)
        val maneuver = maneuver(1, ManeuverType.TURN, ManeuverModifier.RIGHT, "Vire à direita", 600.0, 700.0)
        val engine = CopilotEngine(policy(normal))
        engine.onRoute(analysis(curves = listOf(c), hazards = listOf(hazard), maneuvers = listOf(maneuver)), 1L)
        engine.onVehicleState(CopilotVehicleState(5_000L, 100.0, 10.0))
        val snap = engine.snapshot.value
        assertTrue(snap.hasActiveRoute)
        assertEquals(100.0, snap.progressMeters, 1e-9)
        assertEquals("c-snap", snap.nextCurve!!.curveId)
        assertEquals(300.0, snap.nextCurve!!.distanceToEntryMeters, 1e-6)
        assertFalse(snap.nextCurve!!.insideCurve)
        assertEquals("h-snap", snap.nextHazard!!.hazardId)
        assertEquals(150.0, snap.nextHazard!!.distanceMeters, 1e-6)
        assertTrue(snap.nextHazard!!.explicitlyMapped)
        assertEquals(1, snap.nextManeuver!!.stepIndex)
        assertEquals(500.0, snap.nextManeuver!!.distanceMeters, 1e-6)
        assertEquals(1, snap.curvesAheadCount)
        assertNull(snap.lastAnnouncementText) // hazard is still inside the short batching window
        engine.onVehicleState(CopilotVehicleState(5_500L, 200.0, 10.0))
        assertNotNull(engine.snapshot.value.lastAnnouncementText)
        assertTrue(engine.snapshot.value.lastAnnouncementText!!.contains("passagem de nível"))
        // Inside the curve the snapshot distances clamp to zero and flag insideCurve.
        engine.onVehicleState(CopilotVehicleState(6_000L, 420.0, 10.0))
        val inside = engine.snapshot.value.nextCurve!!
        assertTrue(inside.insideCurve)
        assertEquals(0.0, inside.distanceToEntryMeters, 1e-9)
    }

    // ------------------------------------------------------------------ real-time pacing

    @Test
    fun denseRouteEmitsAtMostOneAnnouncementPerTickAndNoneWhileSpeaking() {
        val curves = listOf(
            curve("c1", 80.0, 120.0, CurveCategory.MODERATE, CurveDirection.RIGHT, 150.0),
            curve("c2", 160.0, 200.0, CurveCategory.MODERATE, CurveDirection.LEFT, 150.0),
            curve("c3", 240.0, 280.0, CurveCategory.MODERATE, CurveDirection.RIGHT, 150.0),
        )
        val maneuvers = listOf(
            maneuver(1, ManeuverType.TURN, ManeuverModifier.RIGHT, "Vire à direita", 100.0, 160.0),
            maneuver(2, ManeuverType.TURN, ManeuverModifier.LEFT, "Vire à esquerda", 180.0, 240.0),
        )
        val hazards = listOf(
            hazard("h1", HazardType.NARROW_BRIDGE, HazardSeverity.HIGH, 90.0),
            hazard("h2", HazardType.ANIMAL_CROSSING, HazardSeverity.HIGH, 110.0),
        )
        val engine = CopilotEngine(policy(normal))
        engine.onRoute(analysis(total = 500.0, curves = curves, maneuvers = maneuvers, hazards = hazards), 1L)

        val first = engine.onVehicleState(CopilotVehicleState(1_000L, 0.0, 15.0))
        assertTrue("expected at most one announcement, got ${first.size}: ${first.map { it.text }}", first.size == 1)
        assertTrue("queue must stay small, got ${engine.queue.size()}", engine.queue.size() <= 1)

        // While the TTS utterance is playing, the scheduler must not build a backlog.
        engine.onSpeechStarted()
        var progress = 0.0
        repeat(10) { i ->
            progress += 12.0
            val duringSpeech = engine.onVehicleState(CopilotVehicleState(1_000L + (i + 1) * 1_000L, progress, 15.0))
            assertTrue("nothing may be queued while speaking", duringSpeech.isEmpty())
            assertTrue("queue must not grow while speaking", engine.queue.size() <= 1)
        }
        engine.onSpeechFinished()
        val afterSpeech = engine.onVehicleState(CopilotVehicleState(15_000L, progress + 5.0, 15.0))
        assertTrue("at most one new announcement after speech", afterSpeech.size <= 1)
    }

    @Test
    fun staleTargetsExpireInsteadOfBeingSpokenAfterPassing() {
        val curveRequest = SpeechRequest(
            id = 1L, routeGeneration = 1L, category = AnnouncementCategory.CURVE,
            priority = AnnouncementPriority.UPCOMING_SHARP_CURVE, stage = AnnouncementStage.EARLY,
            targetType = SpeechTargetType.CURVE, targetId = "c1", text = "curva", language = "pt-PT",
            speechRate = 1f, voiceName = null, createdAtMillis = 1_000L, targetStartOffsetMeters = 500.0, mustBeSpoken = true, curveId = "c1",
        )
        assertFalse(curveRequest.isStaleAt(520.0))
        assertTrue(curveRequest.isStaleAt(530.0))
        val queue = AnnouncementQueue()
        queue.enqueue(curveRequest)
        assertEquals(1, queue.dropObsolete(530.0).size)
        assertEquals(0, queue.size())

        val maneuverRequest = curveRequest.copy(
            id = 2L, category = AnnouncementCategory.NAVIGATION, stage = AnnouncementStage.MANEUVER_ADVANCE,
            targetType = SpeechTargetType.MANEUVER, targetId = "2", mustBeSpoken = false, curveId = null,
        )
        assertFalse(maneuverRequest.isStaleAt(520.0))
        assertTrue(maneuverRequest.isStaleAt(530.0))
        // Non-curve requests still expire 20 m after their target.
        assertTrue(queue.enqueue(maneuverRequest))
        assertEquals(1, queue.dropObsolete(530.0).size)
        assertEquals(0, queue.size())
    }

    // ------------------------------------------------------------------ movement gating & route-focused speech

    @Test
    fun stationaryVehicleNeverSchedulesOrDeliversRouteGuidanceUntilMoving() {
        val c = curve("c-stat", 120.0, 180.0, CurveCategory.SHARP, CurveDirection.RIGHT, 65.0)
        val h = hazard("h-stat", HazardType.NARROW_BRIDGE, HazardSeverity.HIGH, 90.0)
        val maneuvers = listOf(
            maneuver(0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Siga pela Rua A", 0.0, 40.0, "Rua A"),
            maneuver(1, ManeuverType.TURN, ManeuverModifier.RIGHT, "Vire à direita na Rua B", 200.0, 300.0, "Rua B"),
        )
        val engine = CopilotEngine(policy(normal))
        engine.onRoute(analysis(total = 400.0, curves = listOf(c), hazards = listOf(h), maneuvers = maneuvers), 1L)
        var t = 1_000L
        repeat(20) {
            val out = engine.onVehicleState(CopilotVehicleState(t, 0.0, 0.0, isMoving = false))
            assertTrue("stationary tick scheduled ${out.map { r -> r.text }}", out.isEmpty())
            assertEquals("queue must stay empty while stationary", 0, engine.queue.size())
            // Even a noisy speed reading is ignored when the app's confirmed movement state is false.
            assertTrue(engine.onVehicleState(CopilotVehicleState(t, 0.0, 15.0, isMoving = false)).isEmpty())
            t += 1_000L
        }
        assertFalse(engine.hasAnnouncedCurve("c-stat"))
        assertNull(engine.snapshot.value.lastAnnouncementText)
        assertEquals("c-stat", engine.snapshot.value.nextCurve?.curveId)
        // External/gear chatter is rejected while stopped.
        assertNull(engine.enqueueExternal(AnnouncementCategory.GEAR_ADVICE, AnnouncementPriority.INFO_VEHICLE_UPDATE, "Mude", "Shift", "k1", t))
        assertNull(engine.announceGearAdvice("Mude", "Shift", t, "k2"))
        // Once really moving, route guidance starts with route-relevant content.
        val moving = engine.onVehicleState(CopilotVehicleState(t + 1_000L, 10.0, 15.0, isMoving = true))
        assertTrue(moving.isNotEmpty())
        assertEquals(1, moving.size)
        assertTrue(moving.first().isRouteGuidanceSpeech())
        assertTrue(moving.first().text.isNotBlank())
    }

    @Test
    fun routeManeuversAreScheduledBeforeCurveChatterWhenBothAreDue() {
        val c = curve("c-dense", 350.0, 420.0, CurveCategory.MODERATE, CurveDirection.RIGHT, 140.0)
        val maneuvers = listOf(
            maneuver(1, ManeuverType.TURN, ManeuverModifier.RIGHT, "Vire à direita na Rua B", 350.0, 430.0, "Rua B"),
        )
        val engine = CopilotEngine(policy(normal))
        engine.onRoute(analysis(total = 600.0, curves = listOf(c), maneuvers = maneuvers), 1L)
        // At 200 m and 15 m/s the turn (150 m ahead) and curve are both due at the same tick.
        val out = engine.onVehicleState(CopilotVehicleState(1_000L, 200.0, 15.0))
        assertEquals(1, out.size)
        assertEquals(AnnouncementCategory.NAVIGATION, out[0].category)
        assertEquals(SpeechTargetType.MANEUVER, out[0].targetType)
        assertTrue(out[0].text.contains("vire à direita na Rua B"))
        // The curve is not lost; it is emitted on the next update after speech ends.
        engine.onSpeechStarted()
        engine.onSpeechFinished()
        val next = engine.onVehicleState(CopilotVehicleState(2_000L, 205.0, 15.0))
        assertTrue(next.isNotEmpty())
        assertEquals(AnnouncementCategory.CURVE, next.first().category)
        assertEquals("c-dense", next.first().curveId)
    }

    @Test
    fun onlyRouteGuidanceAndCriticalSafetySpeechAreSpoken() {
        fun request(category: AnnouncementCategory, priority: AnnouncementPriority) = SpeechRequest(
            id = 1L, routeGeneration = 1L, category = category, priority = priority, stage = AnnouncementStage.INFO,
            targetType = SpeechTargetType.INFO, targetId = "x", text = "x", language = "pt-PT", speechRate = 1f,
            voiceName = null, createdAtMillis = 0L,
        )
        assertTrue(request(AnnouncementCategory.NAVIGATION, AnnouncementPriority.NAVIGATION_MANEUVER).isRouteGuidanceSpeech())
        assertTrue(request(AnnouncementCategory.CURVE, AnnouncementPriority.MODERATE_CURVE).isRouteGuidanceSpeech())
        assertTrue(request(AnnouncementCategory.HAZARD, AnnouncementPriority.IMMEDIATE_ROAD_HAZARD).isRouteGuidanceSpeech())
        assertTrue(request(AnnouncementCategory.ELEVATION, AnnouncementPriority.MODERATE_CURVE).isRouteGuidanceSpeech())
        assertTrue(request(AnnouncementCategory.VEHICLE_WARNING, AnnouncementPriority.CRITICAL_VEHICLE_SAFETY).isRouteGuidanceSpeech())
        assertFalse(request(AnnouncementCategory.VEHICLE_WARNING, AnnouncementPriority.NAVIGATION_MANEUVER).isRouteGuidanceSpeech())
        assertFalse(request(AnnouncementCategory.GEAR_ADVICE, AnnouncementPriority.INFO_VEHICLE_UPDATE).isRouteGuidanceSpeech())
        assertFalse(request(AnnouncementCategory.FUEL_WARNING, AnnouncementPriority.INFO_VEHICLE_UPDATE).isRouteGuidanceSpeech())
        assertFalse(request(AnnouncementCategory.DIAGNOSTIC, AnnouncementPriority.CRITICAL_VEHICLE_SAFETY).isRouteGuidanceSpeech())
        assertFalse(request(AnnouncementCategory.TRIP_INFO, AnnouncementPriority.INFO_VEHICLE_UPDATE).isRouteGuidanceSpeech())
    }
}
