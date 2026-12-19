package com.roadcopilot.copilot

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.curve.CurveDirection
import com.roadcopilot.curve.CurveProvenance
import com.roadcopilot.curve.CurveSegment
import com.roadcopilot.curve.CurveShape
import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.navigation.NavigationSnapshot
import com.roadcopilot.navigation.NavigationState
import com.roadcopilot.profile.BuiltInProfiles
import com.roadcopilot.profile.DrivingProfileEngine
import com.roadcopilot.road.DataQuality
import com.roadcopilot.road.RouteAnalysis
import com.roadcopilot.road.RouteCurve
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SpeechPlaybackControllerTest {
    private val origin = GeoPoint(38.70, -9.14)
    private fun pointAt(m: Double) = GeoMath.destination(origin, 90.0, m)

    private fun engineAndCurveRequest(): Triple<CopilotEngine, AnnouncementScheduler, SpeechRequest> {
        val curve = RouteCurve(
            CurveSegment(
                id = "c1", roadId = "r", start = pointAt(300.0), end = pointAt(360.0),
                entry = pointAt(300.0), exit = pointAt(360.0), direction = CurveDirection.RIGHT,
                category = CurveCategory.SHARP, baseCategory = CurveCategory.SHARP,
                shape = CurveShape.CONSTANT_RADIUS, lengthMeters = 60.0, minRadiusMeters = 60.0,
                avgRadiusMeters = 60.0, maxCurvature = 1.0 / 60.0, totalHeadingChangeDeg = 60.0,
                confidence = 0.9, provenance = CurveProvenance.OSM_ROUTE_GEOMETRY,
                startOffsetMeters = 300.0, endOffsetMeters = 360.0,
            ),
        )
        val analysis = RouteAnalysis(
            routeId = "r", analysisVersion = 1, geometry = listOf(pointAt(0.0), pointAt(500.0), pointAt(1000.0)),
            distanceMeters = 1000.0, curves = listOf(curve), sequences = emptyList(), hazards = emptyList(),
            maneuvers = emptyList(), roadSegments = emptyList(), elevationProfile = null,
            elevationAnalysis = null, dataQuality = DataQuality(false, 0.0, 0.0, false),
        )
        val engine = CopilotEngine(DrivingProfileEngine(BuiltInProfiles.normal()).resolveCopilotPolicy())
        engine.onRoute(analysis, 1L, "s1")
        val request = SpeechRequest(
            id = 1L, routeGeneration = 1L, category = AnnouncementCategory.CURVE,
            priority = AnnouncementPriority.UPCOMING_SHARP_CURVE, stage = AnnouncementStage.EARLY,
            targetType = SpeechTargetType.CURVE, targetId = "c1", text = "Curva apertada à direita.",
            language = "pt-PT", speechRate = 1f, voiceName = null, createdAtMillis = 1_000L,
            targetStartOffsetMeters = 300.0, targetEndOffsetMeters = 360.0, scheduledDistanceMeters = 100.0,
            mustBeSpoken = true, curveId = "c1", sessionId = "s1", expiresAtMillis = 60_000L,
            requiredConfidence = 0.35,
        )
        return Triple(engine, AnnouncementScheduler(), request)
    }

    private fun snapshot(
        progress: Double = 200.0,
        state: NavigationState = NavigationState.NAVIGATING,
        session: String = "s1",
        generation: Long = 1L,
        routeConfidence: Double = 0.9,
        gpsConfidence: Double = 0.9,
        deadReckoned: Boolean = false,
    ) = NavigationSnapshot(
        version = 1L, sessionId = session, routeGeneration = generation, routeId = "r", state = state,
        gpsTimestampMillis = 1_000L, rawPosition = pointAt(progress), filteredPosition = pointAt(progress),
        gpsAccuracyMeters = 4.0, speedMps = 10.0, speedConfidence = 0.9, headingDegrees = 90.0,
        filteredHeadingDegrees = 90.0, matchedPosition = pointAt(progress), matchedSegmentIndex = 0,
        distanceAlongRouteMeters = progress, remainingRouteDistanceMeters = 1_000.0 - progress,
        lateralDistanceMeters = 0.0, routeMatchConfidence = routeConfidence, gpsConfidence = gpsConfidence,
        currentRoadName = "Rua A", nextManeuver = null, distanceToNextManeuverMeters = null,
        routeDirectionDegrees = 90.0, upcomingEvents = emptyList(), offRouteStreak = 0,
        deadReckoned = deadReckoned, arrived = false, routeDistanceMeters = 1_000.0,
    )

    private class FakeOutput(
        private val autoResult: TtsPlaybackResult? = null,
        private val exception: Throwable? = null,
        private val hold: Boolean = false,
    ) : SpeechOutput {
        val spoken = ArrayList<SpeechRequest>()
        var stops = 0
        var inFlight = false
        var maxConcurrent = 0
        private var gate: CompletableDeferred<TtsPlaybackResult>? = null

        override suspend fun speak(request: SpeechRequest): TtsPlaybackResult {
            spoken.add(request)
            inFlight = true
            maxConcurrent = maxOf(maxConcurrent, 1)
            if (exception != null) throw exception
            if (autoResult != null) {
                inFlight = false
                return autoResult
            }
            if (!hold) {
                inFlight = false
                return TtsPlaybackResult.Completed
            }
            val deferred = CompletableDeferred<TtsPlaybackResult>()
            gate = deferred
            return try {
                deferred.await()
            } finally {
                inFlight = false
            }
        }

        override fun stop() {
            stops++
            gate?.complete(TtsPlaybackResult.Interrupted)
        }
    }

    @Test
    fun successfulPlaybackEmitsOnceAndReportsSpoken() = runTest {
        val (engine, scheduler, request) = engineAndCurveRequest()
        val output = FakeOutput(autoResult = TtsPlaybackResult.Completed)
        val controller = SpeechPlaybackController(engine, scheduler, output, clock = { 5_000L }, pollIntervalMillis = 50L)
        val context = PlaybackContext(true, true, snapshot(), 2_000L)
        val outcome = controller.play(request, voiceOutputEnabled = true) { context }
        assertEquals("SPOKEN", outcome.status)
        assertEquals(5_000L, outcome.deliveredAtMillis)
        assertEquals(1, output.spoken.size)
        assertFalse(outcome.reconsidered)
        assertEquals(0, output.stops)
        assertFalse(engine.isSpeaking)
    }

    @Test
    fun validationAndVoiceDisabledPreventOutput() = runTest {
        val (engine, scheduler, request) = engineAndCurveRequest()
        val output = FakeOutput(autoResult = TtsPlaybackResult.Completed)
        val controller = SpeechPlaybackController(engine, scheduler, output, clock = { 5_000L })
        // Stale/expired request.
        val stale = request.copy(expiresAtMillis = 1_500L)
        val skipped = controller.play(stale, voiceOutputEnabled = true) {
            PlaybackContext(true, true, snapshot(), 2_000L)
        }
        assertEquals("SKIPPED_EXPIRED", skipped.status)
        assertEquals(0, output.spoken.size)
        // Off-route state invalid.
        val offRoute = controller.play(request, voiceOutputEnabled = true) {
            PlaybackContext(true, true, snapshot(state = NavigationState.OFF_ROUTE), 2_000L)
        }
        assertEquals("SKIPPED_NAVIGATION_STATE_INVALID", offRoute.status)
        // Voice disabled is suppressed.
        val suppressed = controller.play(request, voiceOutputEnabled = false) {
            PlaybackContext(true, true, snapshot(), 2_000L)
        }
        assertEquals("SUPPRESSED_VOICE_DISABLED", suppressed.status)
        assertEquals(0, output.spoken.size)
    }

    @Test
    fun stopWhileStationaryReevaluatesAndRequeuesOnlyWhenStillValid() = runTest {
        val (engine, scheduler, request) = engineAndCurveRequest()
        val output = FakeOutput(hold = true)
        val controller = SpeechPlaybackController(engine, scheduler, output, clock = { 5_000L }, pollIntervalMillis = 50L)
        var context = PlaybackContext(true, true, snapshot(), 2_000L)
        val job = async { controller.play(request, voiceOutputEnabled = true) { context } }
        runCurrent()
        assertEquals(1, output.spoken.size)
        // Vehicle stops while utterance is active: watcher stops TTS and output returns Interrupted.
        context = context.copy(vehicleMoving = false)
        advanceTimeBy(60L)
        runCurrent()
        val outcome = job.await()
        assertEquals("INTERRUPTED", outcome.status)
        assertEquals("STOPPED", outcome.interruptedReason)
        assertEquals(1, output.stops)
        assertTrue(outcome.reconsidered)
        // Requeued for later playback while still moving state becomes true.
        assertEquals(1, engine.queue.size())
        assertFalse(engine.isSpeaking)
    }

    @Test
    fun routeReplacementStopsSpeechWithoutRequeueingAndNavigationStopDropsIt() = runTest {
        val (engine, scheduler, request) = engineAndCurveRequest()
        val output = FakeOutput(hold = true)
        val controller = SpeechPlaybackController(engine, scheduler, output, clock = { 5_000L }, pollIntervalMillis = 50L)
        var context = PlaybackContext(true, true, snapshot(), 2_000L)
        val job = async { controller.play(request, voiceOutputEnabled = true) { context } }
        runCurrent()
        context = context.copy(snapshot = snapshot(generation = 2L))
        advanceTimeBy(60L)
        runCurrent()
        val outcome = job.await()
        assertEquals("INTERRUPTED", outcome.status)
        assertEquals("STALE_ROUTE", outcome.interruptedReason)
        assertFalse(outcome.reconsidered)
        assertEquals(0, engine.queue.size())

        val output2 = FakeOutput(hold = true)
        val controller2 = SpeechPlaybackController(engine, scheduler, output2, clock = { 5_000L }, pollIntervalMillis = 50L)
        var context2 = PlaybackContext(true, true, snapshot(), 2_000L)
        val job2 = async { controller2.play(request, voiceOutputEnabled = true) { context2 } }
        runCurrent()
        context2 = context2.copy(navigationActive = false, snapshot = null)
        advanceTimeBy(60L)
        runCurrent()
        val outcome2 = job2.await()
        assertEquals("INTERRUPTED", outcome2.status)
        assertEquals("STOPPED", outcome2.interruptedReason)
        assertFalse(outcome2.reconsidered)
        assertEquals(0, engine.queue.size())
    }

    @Test
    fun imminentMandatoryManeuverPreemptsOptionalCurveSpeech() = runTest {
        val (engine, scheduler, request) = engineAndCurveRequest()
        val output = FakeOutput(hold = true)
        val controller = SpeechPlaybackController(engine, scheduler, output, clock = { 5_000L }, pollIntervalMillis = 50L)
        val mandatory = SpeechRequest(
            id = 2L, routeGeneration = 1L, category = AnnouncementCategory.NAVIGATION,
            priority = AnnouncementPriority.NAVIGATION_MANEUVER, stage = AnnouncementStage.MANEUVER_NOW,
            targetType = SpeechTargetType.MANEUVER, targetId = "1", text = "Agora: Vire à direita.",
            language = "pt-PT", speechRate = 1f, voiceName = null, createdAtMillis = 1_000L,
            targetStartOffsetMeters = 212.0, scheduledDistanceMeters = 12.0, sessionId = "s1",
            expiresAtMillis = 60_000L, requiredConfidence = 0.45,
        )
        engine.queue.enqueue(mandatory)
        var context = PlaybackContext(true, true, snapshot(progress = 200.0), 2_000L)
        val job = async { controller.play(request, voiceOutputEnabled = true) { context } }
        runCurrent()
        advanceTimeBy(60L)
        runCurrent()
        val outcome = job.await()
        assertEquals("INTERRUPTED", outcome.status)
        assertEquals("PREEMPTED_BY_NAVIGATION_MANEUVER_NOW", outcome.interruptedReason)
        assertEquals(1, output.stops)
        // The urgent maneuver remains queued for the scheduler.
        assertTrue(engine.queue.pendingForTest().any { it.id == 2L })
    }

    @Test
    fun timeoutFailureAndExceptionsAreNotRetriedAndThrowDoesNotEscape() = runTest {
        val (engine, scheduler, request) = engineAndCurveRequest()
        for ((result, expected) in listOf(
            TtsPlaybackResult.Failed("tts_timeout") to "FAILED:tts_timeout",
            TtsPlaybackResult.Failed("language_unavailable_pt-PT") to "FAILED:language_unavailable_pt-PT",
        )) {
            val output = FakeOutput(autoResult = result)
            val controller = SpeechPlaybackController(engine, scheduler, output, clock = { 5_000L })
            val outcome = controller.play(request, voiceOutputEnabled = true) {
                PlaybackContext(true, true, snapshot(), 2_000L)
            }
            assertEquals(expected, outcome.status)
            assertEquals(result.reason, outcome.failureReason)
            assertEquals(1, output.spoken.size)
            assertEquals(0, engine.queue.size())
        }
        val outputException = FakeOutput(exception = IllegalStateException("engine exploded"))
        val controller = SpeechPlaybackController(engine, scheduler, outputException, clock = { 5_000L })
        val outcome = controller.play(request, voiceOutputEnabled = true) {
            PlaybackContext(true, true, snapshot(), 2_000L)
        }
        assertEquals("FAILED:tts_exception:engine exploded", outcome.status)
        assertEquals(1, outputException.spoken.size)
        assertFalse(engine.isSpeaking)
    }

    @Test
    fun degradedNavigationStateInterruptsSpeechAndDropsWithoutRequeue() = runTest {
        val (engine, scheduler, request) = engineAndCurveRequest()
        val output = FakeOutput(hold = true)
        val controller = SpeechPlaybackController(engine, scheduler, output, clock = { 5_000L }, pollIntervalMillis = 50L)
        var context = PlaybackContext(true, true, snapshot(), 2_000L)
        val job = async { controller.play(request, voiceOutputEnabled = true) { context } }
        runCurrent()
        context = context.copy(snapshot = snapshot(state = NavigationState.GPS_DEGRADED, deadReckoned = true, gpsConfidence = 0.1))
        advanceTimeBy(60L)
        runCurrent()
        val outcome = job.await()
        assertEquals("INTERRUPTED", outcome.status)
        assertEquals("NAVIGATION_DEGRADED", outcome.interruptedReason)
        assertFalse(outcome.reconsidered)
        assertFalse(engine.isSpeaking)
        assertEquals(1, output.stops)
    }
}
