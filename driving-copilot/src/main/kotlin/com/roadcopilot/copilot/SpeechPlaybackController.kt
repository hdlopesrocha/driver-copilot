package com.roadcopilot.copilot

import com.roadcopilot.navigation.NavigationSnapshot
import com.roadcopilot.navigation.NavigationState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Platform-independent TTS result consumed by the playback controller. */
sealed interface TtsPlaybackResult {
    data object Completed : TtsPlaybackResult
    data object Interrupted : TtsPlaybackResult
    data class Failed(val reason: String) : TtsPlaybackResult
}

/** Minimal audio output boundary implemented by AndroidTtsSpeaker in the app layer. */
interface SpeechOutput {
    suspend fun speak(request: SpeechRequest): TtsPlaybackResult
    fun stop()
}

data class PlaybackContext(
    val navigationActive: Boolean,
    val vehicleMoving: Boolean,
    val snapshot: NavigationSnapshot?,
    val nowMillis: Long,
)

data class PlaybackOutcome(
    val request: SpeechRequest,
    val status: String,
    val deliveredAtMillis: Long? = null,
    val interruptedReason: String? = null,
    val failureReason: String? = null,
    val reconsidered: Boolean = false,
)

/**
 * Coordinates one scheduled utterance: final validation against the authoritative snapshot,
 * single active utterance ownership, route/navigation/stop/preemption watcher, timeout/failure
 * handling without automatic retry, and re-evaluation of interrupted messages.
 */
class SpeechPlaybackController(
    private val engine: CopilotEngine,
    private val scheduler: AnnouncementScheduler,
    private val output: SpeechOutput,
    private val clock: () -> Long,
    private val pollIntervalMillis: Long = 120L,
) {
    fun validationContext(snapshot: NavigationSnapshot, nowMillis: Long): SpeechValidationContext =
        SpeechValidationContext(
            nowMillis = nowMillis,
            progressMeters = snapshot.distanceAlongRouteMeters,
            speedMps = snapshot.speedMps,
            sessionId = snapshot.sessionId,
            routeGeneration = snapshot.routeGeneration,
            navigationState = snapshot.state,
            routeMatchConfidence = snapshot.routeMatchConfidence,
            gpsConfidence = snapshot.gpsConfidence,
        )

    /** Reason why playback of [request] must be stopped when the latest state is inspected. */
    fun stopReason(request: SpeechRequest, context: PlaybackContext): String? {
        if (!context.navigationActive || !context.vehicleMoving) return "STOPPED"
        val snapshot = context.snapshot ?: return "STALE_ROUTE"
        val sessionStale = request.sessionId.isNotEmpty() && snapshot.sessionId != request.sessionId
        val routeStale = request.routeBound && snapshot.routeGeneration != request.routeGeneration
        if (sessionStale || routeStale) return "STALE_ROUTE"
        val navigationInvalid = request.routeBound && (
            snapshot.state in setOf(
                NavigationState.IDLE, NavigationState.INITIALIZING, NavigationState.WAITING_FOR_GPS,
                NavigationState.OFF_ROUTE, NavigationState.REROUTING, NavigationState.STOPPED,
            ) ||
                (snapshot.state == NavigationState.GPS_DEGRADED &&
                    (snapshot.deadReckoned || snapshot.routeMatchConfidence < 0.35))
            )
        if (navigationInvalid) return "NAVIGATION_DEGRADED"
        val watcherContext = validationContext(snapshot, context.nowMillis)
        val pending = engine.queue.pendingForTest()
            .filter { it.isRouteGuidanceSpeech() && SpeechRequestValidator.validate(it, watcherContext).valid }
        val urgent = pending.firstOrNull {
            scheduler.shouldInterrupt(request, it, watcherContext).interrupt
        }
        return if (urgent != null) "PREEMPTED_BY_${urgent.category}_${urgent.stage}" else null
    }

    suspend fun play(
        request: SpeechRequest,
        voiceOutputEnabled: Boolean,
        stateProvider: () -> PlaybackContext,
    ): PlaybackOutcome {
        val initial = stateProvider()
        val initialSnapshot = initial.snapshot
        if (!initial.navigationActive || initialSnapshot == null) {
            return PlaybackOutcome(request, "SKIPPED_NAVIGATION_INACTIVE")
        }
        if (!initial.vehicleMoving) {
            val requeued = engine.reconsiderInterrupted(
                request, validationContext(initialSnapshot, initial.nowMillis),
            )
            return PlaybackOutcome(request, "SKIPPED_STOPPED", reconsidered = requeued)
        }
        val validation = SpeechRequestValidator.validate(
            request, validationContext(initialSnapshot, initial.nowMillis),
        )
        if (!validation.valid) {
            return PlaybackOutcome(request, "SKIPPED_${validation.reason}")
        }
        if (!voiceOutputEnabled) {
            return PlaybackOutcome(request, "SUPPRESSED_VOICE_DISABLED")
        }

        engine.onSpeechStarted()
        var interruptedReason: String? = null
        var result: TtsPlaybackResult = TtsPlaybackResult.Failed("not_started")
        try {
            coroutineScope {
                val watcher = launch {
                    while (isActive) {
                        delay(pollIntervalMillis)
                        val current = stateProvider()
                        val reason = stopReason(request, current)
                        if (reason != null) {
                            interruptedReason = reason
                            output.stop()
                            break
                        }
                    }
                }
                try {
                    result = try {
                        output.speak(request)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        TtsPlaybackResult.Failed("tts_exception:${e.message ?: "unknown"}")
                    }
                } finally {
                    watcher.cancel()
                }
            }
        } finally {
            engine.onSpeechFinished()
        }

        var status: String
        var deliveredAt: Long? = null
        var failureReason: String? = null
        when (result) {
            is TtsPlaybackResult.Completed -> {
                deliveredAt = clock()
                status = "SPOKEN"
            }
            is TtsPlaybackResult.Interrupted -> status = "INTERRUPTED"
            is TtsPlaybackResult.Failed -> {
                failureReason = result.reason
                status = "FAILED:${result.reason}"
            }
        }
        var reconsidered = false
        if (status == "INTERRUPTED" && interruptedReason != "STALE_ROUTE") {
            val latest = stateProvider()
            val snapshot = latest.snapshot
            if (latest.navigationActive && snapshot != null && !request.isExpiredAt(latest.nowMillis)) {
                reconsidered = engine.reconsiderInterrupted(
                    request, validationContext(snapshot, latest.nowMillis),
                )
            }
        }
        return PlaybackOutcome(
            request = request,
            status = status,
            deliveredAtMillis = deliveredAt,
            interruptedReason = interruptedReason,
            failureReason = failureReason,
            reconsidered = reconsidered,
        )
    }
}
