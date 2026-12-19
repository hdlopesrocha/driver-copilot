package com.roadcopilot.copilot

import com.roadcopilot.navigation.NavigationState
import kotlin.math.max

/** Context used to validate a message when it is created and again immediately before playback. */
data class SpeechValidationContext(
    val nowMillis: Long,
    val progressMeters: Double,
    val speedMps: Double = 0.0,
    val sessionId: String = "",
    val routeGeneration: Long = 0L,
    val navigationState: NavigationState? = null,
    val routeMatchConfidence: Double = 1.0,
    val gpsConfidence: Double = 1.0,
)

data class SpeechValidation(val valid: Boolean, val reason: String)

/** Validates message relevance, confidence, route/session generation and expiration. */
object SpeechRequestValidator {
    private val routeGuidanceCategories = setOf(
        AnnouncementCategory.NAVIGATION, AnnouncementCategory.CURVE,
        AnnouncementCategory.HAZARD, AnnouncementCategory.ELEVATION,
    )

    fun validate(request: SpeechRequest, context: SpeechValidationContext): SpeechValidation {
        if (request.sessionId.isNotEmpty() && context.sessionId.isNotEmpty() && request.sessionId != context.sessionId) {
            return SpeechValidation(false, "SESSION_MISMATCH")
        }
        if (request.routeBound && context.routeGeneration > 0L && request.routeGeneration != context.routeGeneration) {
            return SpeechValidation(false, "ROUTE_GENERATION_MISMATCH")
        }
        if (request.isExpiredAt(context.nowMillis)) return SpeechValidation(false, "EXPIRED")
        val routeGuidance = request.category in routeGuidanceCategories
        if (request.routeBound && routeGuidance) {
            val state = context.navigationState
            if (state != null && state in setOf(
                    NavigationState.IDLE, NavigationState.INITIALIZING, NavigationState.WAITING_FOR_GPS,
                    NavigationState.OFF_ROUTE, NavigationState.REROUTING, NavigationState.STOPPED,
                )
            ) {
                return SpeechValidation(false, "NAVIGATION_STATE_INVALID")
            }
            if (state == NavigationState.GPS_DEGRADED) {
                val minRoute = when (request.category) {
                    AnnouncementCategory.NAVIGATION -> max(0.45, request.requiredConfidence)
                    AnnouncementCategory.CURVE -> max(0.35, request.requiredConfidence)
                    else -> max(0.30, request.requiredConfidence)
                }
                val minGps = if (request.category == AnnouncementCategory.NAVIGATION) max(0.35, request.requiredConfidence) else 0.25
                if (context.routeMatchConfidence < minRoute || context.gpsConfidence < minGps) {
                    return SpeechValidation(false, "LOW_CONFIDENCE")
                }
            }
        }
        if (request.requiredConfidence > 0.0 && context.routeMatchConfidence < request.requiredConfidence) {
            return SpeechValidation(false, "LOW_CONFIDENCE")
        }
        if (request.isStaleAt(context.progressMeters)) return SpeechValidation(false, "TARGET_ALREADY_PASSED")
        return SpeechValidation(true, "OK")
    }
}

enum class PlaybackUrgency(val rank: Int) {
    CRITICAL_SAFETY(0),
    MANDATORY_IMMINENT_MANEUVER(1),
    SAFETY_ALERT(2),
    OPTIONAL_INFO(3),
    INFORMATIONAL(4),
}

data class SchedulerSelection(
    val request: SpeechRequest?,
    val pruned: List<SpeechRequest> = emptyList(),
    val reason: String,
)

data class InterruptionDecision(val interrupt: Boolean, val reason: String)

/**
 * Central playback scheduler. It validates queued messages against the latest authoritative
 * snapshot, removes obsolete entries, selects the next utterance using urgency (not only static
 * category rank) and decides controlled interruption. It never talks to TTS directly.
 */
class AnnouncementScheduler {
    fun pruneInvalid(queue: AnnouncementQueue, context: SpeechValidationContext): List<SpeechRequest> {
        val removed = ArrayList<SpeechRequest>()
        val pending = queue.pendingForTest()
        for (request in pending) {
            if (!SpeechRequestValidator.validate(request, context).valid) {
                if (queue.remove(request.id)) removed.add(request)
            }
        }
        return removed
    }

    fun selectNext(queue: AnnouncementQueue, context: SpeechValidationContext): SchedulerSelection {
        val pruned = pruneInvalid(queue, context)
        val valid = queue.pendingForTest().filter { SpeechRequestValidator.validate(it, context).valid }
        if (valid.isEmpty()) {
            return SchedulerSelection(null, pruned, if (pruned.isNotEmpty()) "ALL_PENDING_INVALIDATED" else "NO_PENDING")
        }
        val critical = valid.filter { it.priority == AnnouncementPriority.CRITICAL_VEHICLE_SAFETY }
            .minWithOrNull(playbackOrder())
        val selected: SpeechRequest
        val reason: String
        if (critical != null) {
            selected = critical
            reason = "SELECTED_CRITICAL_SAFETY"
        } else {
            val imminent = valid.filter { it.category == AnnouncementCategory.NAVIGATION && isMandatoryImminent(it, context) }
                .minWithOrNull(compareBy<SpeechRequest>({ distanceToTarget(it, context.progressMeters) }, { it.id }))
            if (imminent != null) {
                selected = imminent
                reason = "SELECTED_MANDATORY_IMMINENT_MANEUVER"
            } else {
                selected = valid.minWithOrNull(playbackOrder())!!
                reason = "SELECTED_BY_PRIORITY"
            }
        }
        queue.remove(selected.id)
        return SchedulerSelection(selected, pruned, reason)
    }

    fun shouldInterrupt(
        active: SpeechRequest?,
        candidate: SpeechRequest,
        context: SpeechValidationContext,
    ): InterruptionDecision {
        if (active == null) return InterruptionDecision(false, "NO_ACTIVE_UTTERANCE")
        if (!SpeechRequestValidator.validate(candidate, context).valid) {
            return InterruptionDecision(false, "CANDIDATE_INVALID")
        }
        val activeMandatory = active.category == AnnouncementCategory.NAVIGATION ||
            active.priority == AnnouncementPriority.CRITICAL_VEHICLE_SAFETY
        val candidateCritical = candidate.priority == AnnouncementPriority.CRITICAL_VEHICLE_SAFETY
        if (candidateCritical) {
            return if (active.priority == AnnouncementPriority.CRITICAL_VEHICLE_SAFETY) {
                InterruptionDecision(false, "ALREADY_CRITICAL")
            } else {
                InterruptionDecision(true, "CRITICAL_SAFETY_PREEMPTS")
            }
        }
        val candidateMandatoryImminent = candidate.category == AnnouncementCategory.NAVIGATION && isMandatoryImminent(candidate, context)
        if (candidateMandatoryImminent && !activeMandatory) {
            return InterruptionDecision(true, "MANDATORY_IMMINENT_MANEUVER_PREEMPTS_OPTIONAL")
        }
        if (activeMandatory) {
            return InterruptionDecision(false, "OPTIONAL_CANNOT_INTERRUPT")
        }
        if (!candidate.routeBound || candidate.category !in setOf(
                AnnouncementCategory.NAVIGATION, AnnouncementCategory.CURVE,
                AnnouncementCategory.HAZARD, AnnouncementCategory.ELEVATION,
            )
        ) {
            return InterruptionDecision(false, "OPTIONAL_CANNOT_INTERRUPT")
        }
        return InterruptionDecision(false, "KEEP_ACTIVE_UTTERANCE")
    }

    fun urgency(request: SpeechRequest, context: SpeechValidationContext): PlaybackUrgency = when {
        request.priority == AnnouncementPriority.CRITICAL_VEHICLE_SAFETY -> PlaybackUrgency.CRITICAL_SAFETY
        request.category == AnnouncementCategory.NAVIGATION && isMandatoryImminent(request, context) -> PlaybackUrgency.MANDATORY_IMMINENT_MANEUVER
        request.category in setOf(AnnouncementCategory.CURVE, AnnouncementCategory.HAZARD, AnnouncementCategory.ELEVATION) -> PlaybackUrgency.SAFETY_ALERT
        request.category == AnnouncementCategory.NAVIGATION -> PlaybackUrgency.SAFETY_ALERT
        request.category in setOf(AnnouncementCategory.GEAR_ADVICE, AnnouncementCategory.DIAGNOSTIC, AnnouncementCategory.TRIP_INFO) -> PlaybackUrgency.INFORMATIONAL
        else -> PlaybackUrgency.OPTIONAL_INFO
    }

    fun isMandatoryImminent(request: SpeechRequest, context: SpeechValidationContext): Boolean {
        if (request.category != AnnouncementCategory.NAVIGATION) return false
        if (request.stage == AnnouncementStage.MANEUVER_NOW) return true
        val target = request.targetStartOffsetMeters ?: return false
        val distance = (target - context.progressMeters).coerceAtLeast(0.0)
        val speed = context.speedMps.coerceIn(0.0, 70.0)
        val timeToEvent = distance / max(speed, 2.0)
        return distance <= max(90.0, speed * 5.0) && timeToEvent <= 10.0
    }

    private fun distanceToTarget(request: SpeechRequest, progressMeters: Double): Double =
        (request.targetStartOffsetMeters ?: Double.MAX_VALUE) - progressMeters

    private fun playbackOrder(): Comparator<SpeechRequest> = compareBy(
        { it.priority.rank },
        { it.targetStartOffsetMeters ?: Double.MAX_VALUE },
        { it.id },
    )
}
