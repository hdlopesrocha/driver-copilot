package com.roadcopilot.copilot

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.curve.CurveSegment
import com.roadcopilot.curve.CurveSequence
import com.roadcopilot.curve.CurveSequenceType
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.hazard.Hazard
import com.roadcopilot.hazard.HazardSeverity
import com.roadcopilot.hazard.MappingStatus
import com.roadcopilot.navigation.NavigationState
import com.roadcopilot.profile.CopilotPolicy
import com.roadcopilot.profile.CopilotVerbosity
import com.roadcopilot.routing.ManeuverType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Predictive announcement scheduler for curves, hazards and navigation maneuvers.
 *
 * Guarantees:
 *  - every curve ahead of the vehicle receives at least one spoken announcement before its entry
 *    (a catch-up announcement is emitted if a stage was not delivered for any reason);
 *  - delivered stage keys are never repeated for the same route generation (GPS jitter safe);
 *  - curve utterances are marked `mustBeSpoken` and are never dropped from the priority queue;
 *  - a route change cancels queued utterances of the previous generation.
 */
class CopilotEngine(initialPolicy: CopilotPolicy, private var policy: CopilotPolicy = initialPolicy) {
    val queue: AnnouncementQueue = AnnouncementQueue()

    private val _snapshot = MutableStateFlow(CopilotSnapshot(timestampMillis = 0, routeGeneration = 0, progressMeters = 0.0))
    val snapshot: StateFlow<CopilotSnapshot> = _snapshot.asStateFlow()

    private var route: com.roadcopilot.road.RouteAnalysis? = null
    private var generation: Long = 0L
    private var sessionId: String = ""
    private var initialized = false
    @Volatile private var speechActive = false
    @Volatile private var lastMoving = false
    private var nextId = 1L
    private var skippedCurves: Set<String> = emptySet()
    private val externalHistory = HashMap<String, String>()
    private val _decisionLog = ArrayList<DecisionRecord>()
    val decisionLog: List<DecisionRecord> get() = synchronized(_decisionLog) { _decisionLog.toList() }

    val isSpeaking: Boolean get() = speechActive

    private val curvesSorted = ArrayList<com.roadcopilot.road.RouteCurve>()
    private val hazardsSorted = ArrayList<Hazard>()
    private val sequencesById = HashMap<String, CurveSequence>()

    private val deliveredStageKeys = HashSet<String>()
    private val announcedCurves = HashSet<String>()
    private val announcedSequenceSummaries = HashSet<String>()
    private val completedCurves = HashSet<String>()
    private val completedSequences = HashSet<String>()
    private val announcedHazards = HashSet<String>()
    private val repeatedHazards = HashSet<String>()
    private val deliveredManeuverKeys = HashSet<String>()
    private val deferredHazards = LinkedHashMap<String, Hazard>()
    private var deferredSinceProgress: Double? = null
    private var deferredSinceMillis: Long? = null

    private var lastAnnouncementText: String? = null
    private val deliveredCurveIds = LinkedHashSet<String>()

    fun updatePolicy(newPolicy: CopilotPolicy) {
        policy = newPolicy
    }

    fun currentPolicy(): CopilotPolicy = policy

    /** Called by the audio loop when an utterance starts; prevents queuing a backlog while speaking. */
    fun onSpeechStarted() { speechActive = true }

    /** Called by the audio loop when an utterance finishes (or is interrupted/fails). */
    fun onSpeechFinished() { speechActive = false }

    /**
     * Registers a route analysis under [newGeneration] and [newSessionId]. Returns utterances
     * cancelled from the queue because they belonged to a previous route generation or session.
     * Results from an older generation of the same session are rejected.
     */
    fun onRoute(
        analysis: com.roadcopilot.road.RouteAnalysis,
        newGeneration: Long,
        newSessionId: String = sessionId,
    ): List<SpeechRequest> {
        if (newSessionId == sessionId && sessionId.isNotEmpty() && newGeneration < generation) {
            recordDecision(0L, 0.0, null, "REJECTED_STALE_ROUTE", "generation $newGeneration < $generation")
            return emptyList()
        }
        val sessionChanged = newSessionId != sessionId
        if (newSessionId.isNotEmpty()) sessionId = newSessionId
        val cancelled = queue.removeIf { request ->
            (request.routeBound && request.routeGeneration != newGeneration) ||
                (request.sessionId.isNotEmpty() && sessionId.isNotEmpty() && request.sessionId != sessionId)
        }
        route = analysis
        generation = newGeneration
        initialized = false
        lastMoving = true
        skippedCurves = emptySet()
        curvesSorted.clear()
        curvesSorted.addAll(analysis.curves.sortedBy { it.entryOffsetMeters })
        hazardsSorted.clear()
        hazardsSorted.addAll(analysis.hazards.sortedWith(compareBy({ it.startOffsetMeters ?: Double.MAX_VALUE }, { it.severity.ordinal })))
        sequencesById.clear()
        analysis.sequences.associateByTo(sequencesById) { it.id }
        deliveredStageKeys.clear(); announcedCurves.clear(); announcedSequenceSummaries.clear()
        completedCurves.clear(); completedSequences.clear(); announcedHazards.clear(); repeatedHazards.clear()
        deliveredManeuverKeys.clear(); deliveredCurveIds.clear()
        deferredHazards.clear(); deferredSinceProgress = null; deferredSinceMillis = null
        lastAnnouncementText = null
        if (sessionChanged) externalHistory.clear()
        cancelled.forEach { request ->
            recordDecision(request.createdAtMillis, 0.0, null, "QUEUE_CANCELLED", "route_replaced", request.id, request.category, request.targetId)
        }
        _snapshot.value = CopilotSnapshot(
            timestampMillis = 0, routeGeneration = generation, progressMeters = 0.0, hasActiveRoute = true,
            sessionId = sessionId,
        )
        return cancelled
    }

    fun reset() {
        queue.clear()
        route = null
        initialized = false
        lastMoving = false
        speechActive = false
        curvesSorted.clear(); hazardsSorted.clear(); sequencesById.clear()
        deliveredStageKeys.clear(); announcedCurves.clear(); announcedSequenceSummaries.clear()
        completedCurves.clear(); completedSequences.clear(); announcedHazards.clear(); repeatedHazards.clear()
        deliveredManeuverKeys.clear(); deliveredCurveIds.clear()
        deferredHazards.clear(); deferredSinceProgress = null; deferredSinceMillis = null
        skippedCurves = emptySet()
        lastAnnouncementText = null
        externalHistory.clear()
        _snapshot.value = CopilotSnapshot(timestampMillis = 0, routeGeneration = generation, progressMeters = 0.0, sessionId = sessionId)
    }

    fun hasAnnouncedCurve(curveId: String): Boolean = curveId in announcedCurves

    fun deliveredCurves(): Set<String> = deliveredCurveIds.toSet()

    /** Schedules all announcements that become due at [state]. New requests are added to [queue]. */
    fun onVehicleState(state: CopilotVehicleState): List<SpeechRequest> {
        val analysis = route ?: run {
            recordDecision(state.timestampMillis, state.progressMeters, state.navigationState, "SILENT", "NO_ACTIVE_ROUTE")
            return emptyList()
        }
        if (state.sessionId != null && sessionId.isNotEmpty() && state.sessionId != sessionId) {
            recordDecision(state.timestampMillis, state.progressMeters, state.navigationState, "SILENT", "STALE_SESSION_STATE")
            return emptyList()
        }
        if (state.routeGeneration != null && state.routeGeneration != generation) {
            recordDecision(state.timestampMillis, state.progressMeters, state.navigationState, "SILENT", "STALE_ROUTE_GENERATION")
            return emptyList()
        }
        val progress = state.progressMeters
        val speed = state.speedMps.coerceIn(0.0, 70.0)
        if (!initialized) {
            initialized = true
            // Curves completely behind the starting position are not "ahead" and are not announced.
            skippedCurves = curvesSorted.filter { it.exitOffsetMeters < progress - 5.0 && it.entryOffsetMeters < progress - 5.0 }
                .map { it.id }.toSet()
        }
        val newly = ArrayList<SpeechRequest>()
        lastMoving = state.isMoving
        // Prune announcements whose target is already behind the vehicle or expired in time.
        val obsolete = queue.dropObsolete(progress)
        obsolete.forEach { recordDecision(state.timestampMillis, progress, state.navigationState, "QUEUE_CANCELLED", "target_passed", it.id, it.category, it.targetId) }
        val expired = queue.removeIf { it.isExpiredAt(state.timestampMillis) }
        expired.forEach { recordDecision(state.timestampMillis, progress, state.navigationState, "QUEUE_CANCELLED", "expired", it.id, it.category, it.targetId) }

        // Navigation state/confidence invalidation: never speak route guidance off-route, while
        // rerouting or when the authoritative route match is uncertain.
        val stateInvalid = !state.routeValid || (state.navigationState != null && state.navigationState in setOf(
            NavigationState.IDLE, NavigationState.INITIALIZING, NavigationState.WAITING_FOR_GPS,
            NavigationState.OFF_ROUTE, NavigationState.REROUTING, NavigationState.STOPPED,
        ))
        val lowConfidence = state.routeMatchConfidence < 0.35 || state.gpsConfidence < 0.25
        if (stateInvalid || lowConfidence) {
            val reason = if (stateInvalid) "navigation_state_${state.navigationState ?: "invalid"}" else "low_confidence"
            val cancelled = queue.removeIf { it.routeBound }
            cancelled.forEach { recordDecision(state.timestampMillis, progress, state.navigationState, "QUEUE_CANCELLED", reason, it.id, it.category, it.targetId) }
            val remaining = queue.removeIf {
                it.category == AnnouncementCategory.NAVIGATION && (
                    state.routeMatchConfidence < max(0.45, it.requiredConfidence) || state.gpsConfidence < 0.35
                    )
            }
            remaining.forEach { recordDecision(state.timestampMillis, progress, state.navigationState, "QUEUE_CANCELLED", "confidence", it.id, it.category, it.targetId) }
            updateSnapshot(analysis, state, progress, reason)
            recordDecision(state.timestampMillis, progress, state.navigationState, "SILENT", reason)
            return newly
        }

        // A stationary vehicle must stay silent: do not schedule or consume due announcements while
        // stopped, so nothing is marked as delivered before the vehicle actually starts moving.
        if (!state.isMoving) {
            updateSnapshot(analysis, state, progress, "stationary")
            recordDecision(state.timestampMillis, progress, state.navigationState, "SILENT", "STATIONARY")
            return newly
        }
        // Real-time pacing: while TTS is speaking, do not generate more utterances. Once the current
        // utterance ends, the next location tick announces only the next due/nearest event, at most
        // one new request per update. Route maneuvers first so turn-by-turn guidance is never
        // starved by hazard or curve chatter, then hazards/elevation, then curves.
        if (!speechActive) {
            scheduleManeuvers(analysis, state, progress, speed, newly)
            if (newly.isEmpty()) scheduleHazards(state, progress, speed, newly)
            if (newly.isEmpty()) scheduleCurves(analysis, state, progress, speed, newly)
            if (newly.isEmpty()) {
                recordDecision(state.timestampMillis, progress, state.navigationState, "SILENT", "NO_EVENT_DUE")
            } else {
                newly.forEach {
                    recordDecision(state.timestampMillis, progress, state.navigationState, "SCHEDULED", "${it.category}:${it.stage}", it.id, it.category, it.targetId)
                }
            }
        } else {
            recordDecision(state.timestampMillis, progress, state.navigationState, "SILENT", "SPEECH_ACTIVE")
        }
        queue.dropObsolete(progress).forEach {
            recordDecision(state.timestampMillis, progress, state.navigationState, "QUEUE_CANCELLED", "target_passed", it.id, it.category, it.targetId)
        }
        updateSnapshot(analysis, state, progress, if (speechActive) "speech_active" else if (newly.isNotEmpty()) "scheduled" else "no_event_due")
        return newly
    }

    /** Invalidates route-bound queue entries (rerouting, stop, off-route, confidence degradation). */
    fun invalidateRouteGuidance(reason: String, timestampMillis: Long = 0L, progressMeters: Double = 0.0, state: NavigationState? = null): List<SpeechRequest> {
        val cancelled = queue.removeIf { it.routeBound }
        cancelled.forEach {
            recordDecision(timestampMillis, progressMeters, state, "QUEUE_CANCELLED", reason, it.id, it.category, it.targetId)
        }
        return cancelled
    }

    /** Reacts to an authoritative navigation state transition. Stale session/generation events are ignored. */
    fun onNavigationStateChanged(
        sessionId: String,
        routeGeneration: Long,
        state: NavigationState,
        timestampMillis: Long,
        progressMeters: Double,
    ): List<SpeechRequest> {
        if (sessionId.isNotEmpty() && this.sessionId.isNotEmpty() && sessionId != this.sessionId) return emptyList()
        if (routeGeneration != generation) return emptyList()
        if (state in setOf(
                NavigationState.OFF_ROUTE, NavigationState.REROUTING, NavigationState.STOPPED,
                NavigationState.IDLE, NavigationState.INITIALIZING, NavigationState.WAITING_FOR_GPS,
            )
        ) {
            return invalidateRouteGuidance("navigation_state_$state", timestampMillis, progressMeters, state)
        }
        return emptyList()
    }

    /**
     * Re-evaluates an utterance interrupted by stop or preemption instead of blindly retrying it.
     * Returns true only when it is still valid and was placed back in the queue.
     */
    fun reconsiderInterrupted(request: SpeechRequest, context: SpeechValidationContext): Boolean {
        val validation = SpeechRequestValidator.validate(request, context)
        if (!validation.valid) {
            recordDecision(context.nowMillis, context.progressMeters, context.navigationState, "INTERRUPTED_DROPPED", validation.reason, request.id, request.category, request.targetId)
            return false
        }
        if (queue.pendingForTest().any { it.dedupeKey == request.dedupeKey }) return false
        val requeued = queue.enqueue(request)
        recordDecision(
            context.nowMillis, context.progressMeters, context.navigationState,
            if (requeued) "INTERRUPTED_REQUEUED" else "INTERRUPTED_DROPPED", if (requeued) "still_relevant" else "duplicate",
            request.id, request.category, request.targetId,
        )
        return requeued
    }

    // ------------------------------------------------------------------ curves

    private fun scheduleCurves(analysis: com.roadcopilot.road.RouteAnalysis, state: CopilotVehicleState, progress: Double, speed: Double, out: MutableList<SpeechRequest>) {
        if (out.isNotEmpty()) return
        val curves = curvesSorted
        // Only the next/current curve is scheduled at a time. Curves farther ahead wait until the
        // vehicle has passed the current one instead of all being spoken at route start.
        val activeIndex = curves.indexOfFirst { rc ->
            val curve = rc.curve
            curve.id !in skippedCurves && progress <= curve.endOffsetMeters + 5.0
        }
        if (activeIndex >= 0) {
            val routeCurve = curves[activeIndex]
            val curve = routeCurve.curve
            val entry = curve.startOffsetMeters
            val exit = curve.endOffsetMeters
            val d = entry - progress

            // Sequence summary before the first curve of a long / demanding sequence.
            maybeScheduleSequenceSummary(routeCurve, curves, activeIndex, state, progress, speed, out)
            if (out.isNotEmpty()) return

            val specs = CopilotMessages.stageSpecs(curve.category, policy)
            val pending = specs.filter { key(curve.id, it.stage) !in deliveredStageKeys }
            if (pending.isNotEmpty()) {
                val noBaselineYet = curve.id !in announcedCurves
                val insideCurve = progress >= entry - 2.0 && progress <= exit - 3.0
                val nearEntry = (d <= CATCH_UP_DISTANCE && d >= -10.0) || (insideCurve && d < -10.0)
                // Catch-up guarantee: when no announcement has been made and the curve is at the door
                // (or already started), announce it immediately regardless of the regular stage plan.
                if (noBaselineYet && nearEntry) {
                    for (p in pending) if (p.stage != AnnouncementStage.COMPLETION) deliveredStageKeys.add(key(curve.id, p.stage))
                    deliverCurveStage(curve, AnnouncementStage.CATCH_UP, d.coerceAtLeast(0.0), state, progress, speed, curves, activeIndex, out)
                    return
                }
                // Choose the most imminent due stage (latest in the plan) so skipped earlier stages are superseded.
                var dueIndex = -1
                for (i in pending.indices.reversed()) {
                    val lead = CopilotMessages.curveLeadDistance(pending[i], speed, policy)
                    if (d <= lead && d >= -10.0) { dueIndex = i; break }
                }
                if (dueIndex >= 0) {
                    val spec = pending[dueIndex]
                    if (spec.stage != AnnouncementStage.COMPLETION) {
                        // Mark earlier (less imminent) pending stages as superseded.
                        for (j in 0 until dueIndex) deliveredStageKeys.add(key(curve.id, pending[j].stage))
                        deliverCurveStage(curve, spec.stage, d, state, progress, speed, curves, activeIndex, out)
                        return
                    }
                }
            }
        }
        // Completions: scheduled once the vehicle is past a curve / sequence (one per tick).
        for (routeCurve in curves) {
            val curve = routeCurve.curve
            if (curve.id in skippedCurves) continue
            if (curve.id !in announcedCurves) continue
            if (progress <= curve.endOffsetMeters + 5.0 || curve.id in completedCurves) continue
            val sequence = longSequenceForCurve(curve.id)
            val specs = CopilotMessages.stageSpecs(curve.category, policy)
            val wantsCompletion = specs.any { it.stage == AnnouncementStage.COMPLETION }
            if (sequence != null && sequence.type != CurveSequenceType.S_CURVE && sequence.type != CurveSequenceType.REVERSE_CURVE) {
                // Multi-curve run completion.
                if (sequence.id !in completedSequences && progress > sequence.endOffsetMeters + 5.0) {
                    val relevant = curves.filter { it.id in sequence.curveIds && it.id !in skippedCurves }
                    val allAnnounced = relevant.all { it.id in announcedCurves }
                    val wantsSequenceEnd = wantsCompletion || relevant.size >= 3 || policy.profileType == com.roadcopilot.profile.ProfileType.DEFENSIVE
                    if (allAnnounced && wantsSequenceEnd) {
                        completedSequences.add(sequence.id)
                        emit(
                            category = AnnouncementCategory.CURVE, priority = curvePriority(curve.category),
                            stage = AnnouncementStage.COMPLETION, targetType = SpeechTargetType.SEQUENCE, targetId = sequence.id,
                            curveId = null, hazardId = null, targetStart = sequence.endOffsetMeters, targetEnd = sequence.endOffsetMeters,
                            distance = 0.0,
                            text = CopilotMessages.curveCompletionText(policy, sequenceEnd = true),
                            mustBeSpoken = false, createdAtMillis = state.timestampMillis, out = out,
                        )
                        if (out.isNotEmpty()) return
                    }
                }
            }
            if (wantsCompletion) {
                completedCurves.add(curve.id)
                emit(
                    category = AnnouncementCategory.CURVE, priority = curvePriority(curve.category),
                    stage = AnnouncementStage.COMPLETION, targetType = SpeechTargetType.CURVE, targetId = curve.id,
                    curveId = curve.id, hazardId = null, targetStart = curve.endOffsetMeters, targetEnd = curve.endOffsetMeters,
                    distance = 0.0,
                    text = CopilotMessages.curveCompletionText(policy, sequenceEnd = false),
                    mustBeSpoken = false, createdAtMillis = state.timestampMillis, out = out,
                )
                if (out.isNotEmpty()) return
            }
            // Sequences of close curves also get a single end-of-sequence message even if individual
            // completion is not part of the verbosity, when there were at least three curves.
            if (sequence == null) completedCurves.add(curve.id)
            if (specs.none { it.stage == AnnouncementStage.COMPLETION }) completedCurves.add(curve.id)
        }
    }

    private fun maybeScheduleSequenceSummary(
        routeCurve: com.roadcopilot.road.RouteCurve, curves: List<com.roadcopilot.road.RouteCurve>, index: Int,
        state: CopilotVehicleState, progress: Double, speed: Double, out: MutableList<SpeechRequest>,
    ) {
        val curve = routeCurve.curve
        if (curve.id in skippedCurves || curve.id in announcedCurves) return
        // Earliest curve of a sequence: this curve starts the sequence when it is the first curve id of a sequence.
        val sequence = longSequenceForCurve(curve.id) ?: return
        if (sequence.curveIds.firstOrNull() != curve.id) return
        if (sequence.curveIds.size < 3 || sequence.id in announcedSequenceSummaries) return
        if (!policy.sequenceSummaryEnabled) return
        val d = curve.startOffsetMeters - progress
        val scale = CopilotMessages.leadScale(policy)
        val lead = (speed * 16.0 * scale).coerceIn(260.0 * scale.coerceAtMost(1.5), 850.0)
        if (d > lead || d < -5.0) return
        val span = (sequence.endOffsetMeters - progress).coerceAtLeast(d)
        announcedSequenceSummaries.add(sequence.id)
        val priority = when (sequence.maxCategory) {
            CurveCategory.SHARP, CurveCategory.VERY_SHARP -> AnnouncementPriority.UPCOMING_SHARP_CURVE
            CurveCategory.MODERATE -> AnnouncementPriority.MODERATE_CURVE
            else -> AnnouncementPriority.SLIGHT_CURVE
        }
        emit(
            category = AnnouncementCategory.CURVE, priority = priority, stage = AnnouncementStage.SEQUENCE_SUMMARY,
            targetType = SpeechTargetType.SEQUENCE, targetId = sequence.id, curveId = null, hazardId = null,
            targetStart = sequence.startOffsetMeters, targetEnd = sequence.endOffsetMeters, distance = d,
            text = CopilotMessages.sequenceSummaryText(sequence.curveIds.size, span, policy),
            mustBeSpoken = false, createdAtMillis = state.timestampMillis, out = out,
        )
    }

    private fun deliverCurveStage(
        curve: CurveSegment, stage: AnnouncementStage, distanceMeters: Double, state: CopilotVehicleState, progress: Double,
        speed: Double, curves: List<com.roadcopilot.road.RouteCurve>, index: Int, out: MutableList<SpeechRequest>,
    ) {
        val firstAnnouncement = curve.id !in announcedCurves
        val next = curves.getOrNull(index + 1)?.curve
        val nextGap = next?.let { it.startOffsetMeters - curve.endOffsetMeters }
        val mentionNext = firstAnnouncement && next != null && nextGap != null && nextGap <= SEQUENCE_MENTION_GAP && next.id !in announcedCurves
        val previous = curves.getOrNull(index - 1)?.curve
        val prevGap = previous?.let { curve.startOffsetMeters - it.endOffsetMeters }
        val following = firstAnnouncement && previous != null && prevGap != null && prevGap <= SEQUENCE_MENTION_GAP &&
            previous.id in announcedCurves && previous.id !in skippedCurves
        val priority = when {
            stage == AnnouncementStage.CATCH_UP && curve.category == CurveCategory.VERY_SHARP -> AnnouncementPriority.IMMEDIATE_ROAD_HAZARD
            else -> curvePriority(curve.category)
        }
        val text = CopilotMessages.curveText(
            category = curve.category, direction = curve.direction, stage = stage, distanceMeters = distanceMeters,
            policy = policy, followingCurve = following,
            nextCurve = if (mentionNext && next != null) next.category to next.direction else null,
            nextGapMeters = if (mentionNext) nextGap else null,
        )
        deliveredStageKeys.add(key(curve.id, stage))
        announcedCurves.add(curve.id)
        deliveredCurveIds.add(curve.id)
        emit(
            category = AnnouncementCategory.CURVE, priority = priority, stage = stage, targetType = SpeechTargetType.CURVE,
            targetId = curve.id, curveId = curve.id, hazardId = null, targetStart = curve.startOffsetMeters,
            targetEnd = curve.endOffsetMeters, distance = distanceMeters, text = text, mustBeSpoken = true,
            createdAtMillis = state.timestampMillis, out = out,
        )
    }

    private fun longSequenceForCurve(curveId: String): CurveSequence? {
        val analysis = route ?: return null
        return analysis.sequences.filter { curveId in it.curveIds && it.curveIds.size >= 3 }.maxByOrNull { sequencePriority(it.type) }
    }

    private fun sequencePriority(type: CurveSequenceType): Int = when (type) {
        CurveSequenceType.CONSECUTIVE_SHARP -> 4
        CurveSequenceType.S_CURVE, CurveSequenceType.REVERSE_CURVE -> 3
        CurveSequenceType.SEQUENCE -> 2
    }

    private fun curvePriority(category: CurveCategory): AnnouncementPriority = when (category) {
        CurveCategory.SHARP, CurveCategory.VERY_SHARP -> AnnouncementPriority.UPCOMING_SHARP_CURVE
        CurveCategory.MODERATE -> AnnouncementPriority.MODERATE_CURVE
        CurveCategory.SLIGHT, CurveCategory.VERY_SLIGHT -> AnnouncementPriority.SLIGHT_CURVE
    }

    // ------------------------------------------------------------------ hazards

    private data class DueHazard(val hazard: Hazard, val distance: Double, val remainingInterval: Double?, val priority: AnnouncementPriority)

    private fun scheduleHazards(state: CopilotVehicleState, progress: Double, speed: Double, out: MutableList<SpeechRequest>) {
        if (out.isNotEmpty()) return
        val eligible = hazardsSorted.filter { hazard ->
            val start = hazard.startOffsetMeters
            val end = hazard.endOffsetMeters ?: start
            start != null && end != null && end >= progress - 5.0 &&
                hazard.category in policy.enabledHazardCategories &&
                hazard.severity != HazardSeverity.INFO &&
                announcementRelevant(hazard)
        }
        for (hazard in eligible) {
            if (out.isNotEmpty()) return
            val start = hazard.startOffsetMeters!!
            val end = hazard.endOffsetMeters ?: start
            val d = start - progress
            val lead = CopilotMessages.hazardLeadDistance(severityRank(hazard.severity), speed, policy)
            if (hazard.id !in announcedHazards) {
                val alreadyInside = d < -5.0 && progress <= end
                if ((d <= lead && d >= -5.0) || alreadyInside) {
                    val remaining = (end - max(progress, start)).takeIf { it > 30.0 }
                    if (CopilotMessages.isIntervalHazard(hazard, remaining)) {
                        announcedHazards.add(hazard.id)
                        emit(
                            category = hazardCategory(hazard), priority = hazardPriority(hazard), stage = AnnouncementStage.HAZARD,
                            targetType = SpeechTargetType.HAZARD, targetId = hazard.id, curveId = null, hazardId = hazard.id,
                            targetStart = start, targetEnd = end, distance = d.coerceAtLeast(0.0),
                            text = CopilotMessages.hazardText(hazard, d.coerceAtLeast(0.0), remaining, policy),
                            mustBeSpoken = false, createdAtMillis = state.timestampMillis, out = out,
                        )
                    } else if (hazard.id !in deferredHazards) {
                        // Point hazards are batched for a short distance/time window so that hazards close
                        // together can be merged into one coherent announcement.
                        deferredHazards[hazard.id] = hazard
                        if (deferredSinceProgress == null) {
                            deferredSinceProgress = progress
                            deferredSinceMillis = state.timestampMillis
                        }
                    }
                }
            } else if (policy.highSeverityHazardRepeat && hazard.id !in repeatedHazards &&
                (hazard.severity == HazardSeverity.HIGH || hazard.severity == HazardSeverity.CRITICAL) && progress <= end
            ) {
                val repeatLead = max(40.0, min(90.0, lead * 0.25))
                if (d <= repeatLead && d > -5.0) {
                    repeatedHazards.add(hazard.id)
                    emit(
                        category = hazardCategory(hazard), priority = AnnouncementPriority.IMMEDIATE_ROAD_HAZARD,
                        stage = AnnouncementStage.HAZARD_REPEAT, targetType = SpeechTargetType.HAZARD, targetId = hazard.id,
                        curveId = null, hazardId = hazard.id, targetStart = start, distance = d.coerceAtLeast(0.0),
                        text = CopilotMessages.hazardText(hazard, d.coerceAtLeast(0.0), null, policy, repeat = true),
                        mustBeSpoken = false, createdAtMillis = state.timestampMillis, out = out,
                    )
                    return
                }
            }
        }
        if (deferredHazards.isEmpty() || out.isNotEmpty()) return
        val sinceProgress = deferredSinceProgress ?: progress
        val sinceMillis = deferredSinceMillis ?: state.timestampMillis
        val closest = deferredHazards.values.minOf { (it.startOffsetMeters ?: progress) - progress }
        val shouldFlush = progress - sinceProgress >= 45.0 || state.timestampMillis - sinceMillis >= 2_500L || closest <= 90.0
        if (!shouldFlush) return
        val batch = deferredHazards.values.map { hazard ->
            val start = hazard.startOffsetMeters ?: progress
            DueHazard(hazard, (start - progress).coerceAtLeast(0.0), null, hazardPriority(hazard))
        }
        deferredHazards.clear()
        deferredSinceProgress = null
        deferredSinceMillis = null
        val ordered = batch.filter { it.hazard.id !in announcedHazards }
        if (ordered.isEmpty()) return
        emitPointHazards(ordered, state, progress, out)
    }

    private fun emitPointHazards(items: List<DueHazard>, state: CopilotVehicleState, progress: Double, out: MutableList<SpeechRequest>) {
        if (items.isEmpty() || out.isNotEmpty()) return
        // Merge compatible point hazards at the same priority and close distance (up to three), but
        // emit at most one group per state update; remaining groups stay deferred for the next tick.
        val groups = ArrayList<List<DueHazard>>()
        for (item in items.sortedWith(compareBy({ it.priority.rank }, { it.distance }, { it.hazard.id }))) {
            val lastGroup = groups.lastOrNull()
            if (lastGroup != null && lastGroup.first().priority == item.priority &&
                abs(lastGroup.first().distance - item.distance) <= 45.0 && lastGroup.size < 3 &&
                lastGroup.first().hazard.severity == item.hazard.severity
            ) {
                groups[groups.size - 1] = lastGroup + item
            } else groups.add(listOf(item))
        }
        val group = groups.first()
        for (remainingGroup in groups.drop(1)) {
            for (item in remainingGroup) deferredHazards[item.hazard.id] = item.hazard
        }
        if (deferredHazards.isNotEmpty()) {
            deferredSinceProgress = progress
            deferredSinceMillis = state.timestampMillis
        }
        val pt = CopilotMessages.isPortuguese(policy.language)
        val first = group.first()
        val text = if (group.size == 1) {
            CopilotMessages.hazardText(first.hazard, first.distance, null, policy)
        } else {
            val n = CopilotMessages.roundDistance(group.map { it.distance }.average())
            val phrases = group.map { CopilotMessages.hazardPhrase(it.hazard, pt) }
            val joined = if (pt) {
                if (phrases.size == 2) "${phrases[0]} e ${phrases[1]}" else phrases.dropLast(1).joinToString(", ") + " e " + phrases.last()
            } else {
                if (phrases.size == 2) "${phrases[0]} and ${phrases[1]}" else phrases.dropLast(1).joinToString(", ") + " and " + phrases.last()
            }
            when {
                n == 0 -> if (pt) joined.replaceFirstChar { it.titlecase() } + " à frente." else joined.replaceFirstChar { it.titlecase() } + " ahead."
                pt -> "Daqui a $n metros, $joined."
                else -> "In $n meters, $joined."
            }
        }
        group.forEach { announcedHazards.add(it.hazard.id) }
        emit(
            category = hazardCategory(first.hazard), priority = first.priority, stage = AnnouncementStage.HAZARD,
            targetType = SpeechTargetType.HAZARD, targetId = first.hazard.id, curveId = null, hazardId = first.hazard.id,
            targetStart = first.hazard.startOffsetMeters, distance = first.distance, text = text,
            mustBeSpoken = false, createdAtMillis = state.timestampMillis, out = out,
        )
    }

    /**
     * Inferred hazards that merely restate a detected curve are covered by the curve announcements and
     * are not spoken twice. Other hazards tied to curves (e.g. steep descent before a sharp curve) keep
     * their own announcement.
     */
    private fun announcementRelevant(hazard: Hazard): Boolean {
        if (hazard.mapping != MappingStatus.INFERRED || hazard.relatedCurveId == null) return true
        return when (hazard.type) {
            com.roadcopilot.hazard.HazardType.SHARP_BEND, com.roadcopilot.hazard.HazardType.HAIRPIN,
            com.roadcopilot.hazard.HazardType.CONSECUTIVE_BENDS, com.roadcopilot.hazard.HazardType.SUDDEN_CURVATURE_CHANGE,
            com.roadcopilot.hazard.HazardType.WINDING_ROAD -> false
            else -> true
        }
    }

    private fun severityRank(severity: HazardSeverity): Int = when (severity) {
        HazardSeverity.CRITICAL -> 0
        HazardSeverity.HIGH -> 1
        HazardSeverity.MEDIUM -> 2
        HazardSeverity.LOW -> 3
        HazardSeverity.INFO -> 4
    }

    private fun hazardPriority(hazard: Hazard): AnnouncementPriority = when {
        hazard.severity == HazardSeverity.HIGH || hazard.severity == HazardSeverity.CRITICAL -> AnnouncementPriority.IMMEDIATE_ROAD_HAZARD
        hazard.severity == HazardSeverity.MEDIUM -> AnnouncementPriority.UPCOMING_SHARP_CURVE
        else -> AnnouncementPriority.MODERATE_CURVE
    }

    private fun hazardCategory(hazard: Hazard): AnnouncementCategory =
        if (hazard.category == com.roadcopilot.hazard.HazardCategory.ELEVATION) AnnouncementCategory.ELEVATION else AnnouncementCategory.HAZARD

    // ------------------------------------------------------------------ navigation maneuvers

    private fun scheduleManeuvers(analysis: com.roadcopilot.road.RouteAnalysis, state: CopilotVehicleState, progress: Double, speed: Double, out: MutableList<SpeechRequest>) {
        if (out.isNotEmpty()) return
        // Precise turn guidance is never generated from an uncertain route match.
        if (state.routeMatchConfidence < 0.45 || state.gpsConfidence < 0.35) return
        val total = analysis.distanceMeters
        // Authoritative next maneuver supplied by the navigation snapshot: only this maneuver can be
        // selected (never a passed maneuver or a maneuver from an obsolete route).
        val authoritative = state.nextManeuverStepIndex != null || state.nextManeuverDistanceMeters != null
        val depart = analysis.maneuvers.firstOrNull { it.type == ManeuverType.DEPART }
        if (authoritative && depart != null) {
            val departNow = "step:${depart.stepIndex}:NOW"
            val departAdvance = "step:${depart.stepIndex}:ADVANCE"
            if (departNow !in deliveredManeuverKeys) {
                if (progress <= 30.0 && progress <= depart.endOffsetMeters + 30.0) {
                    deliveredManeuverKeys.add(departNow)
                    deliveredManeuverKeys.add(departAdvance)
                    emitManeuver(depart, AnnouncementStage.MANEUVER_NOW, 0.0, state, out)
                    return
                } else {
                    // A route started/rerouted mid-way does not announce a departure from the origin.
                    deliveredManeuverKeys.add(departNow)
                    deliveredManeuverKeys.add(departAdvance)
                }
            }
        }
        if (authoritative) {
            val stepIndex = state.nextManeuverStepIndex
            val maneuver = if (stepIndex != null) {
                analysis.maneuvers.firstOrNull { it.stepIndex == stepIndex }
            } else null
            if (maneuver == null || maneuver.type == ManeuverType.DEPART) {
                // No valid authoritative next maneuver: stay silent rather than guessing.
                return
            }
            val isArrive = maneuver.type == ManeuverType.ARRIVE
            val target = if (isArrive) maneuver.endOffsetMeters.coerceAtLeast(total - 0.5) else maneuver.startOffsetMeters
            val d = state.nextManeuverDistanceMeters ?: (target - progress)
            val advanceKey = "step:${maneuver.stepIndex}:ADVANCE"
            val nowKey = "step:${maneuver.stepIndex}:NOW"
            if (d < -25.0) {
                deliveredManeuverKeys.add(nowKey)
                deliveredManeuverKeys.add(advanceKey)
                return
            }
            val speechSeconds = CopilotMessages.estimateSpeechDurationMillis(
                CopilotMessages.maneuverText(maneuver.instruction, maneuver.type, AnnouncementStage.MANEUVER_NOW, d.coerceAtLeast(0.0), policy),
                policy.speechRate,
            ) / 1000.0
            val baseNowLead = if (isArrive) 20.0 else 28.0
            val nowLead = if (speed > 20.0) max(baseNowLead, min(140.0, speed * (speechSeconds + 0.6))) else baseNowLead
            if (nowKey !in deliveredManeuverKeys && d <= nowLead && d > -25.0) {
                deliveredManeuverKeys.add(nowKey)
                deliveredManeuverKeys.add(advanceKey)
                emitManeuver(maneuver, AnnouncementStage.MANEUVER_NOW, d.coerceAtLeast(0.0), state, out)
                return
            }
            if (d > 900.0) return
            val speechLead = speed * (speechSeconds + 2.0)
            val advanceLead = max(CopilotMessages.maneuverAdvanceLead(speed), speechLead).coerceAtMost(900.0)
            if (advanceKey !in deliveredManeuverKeys && nowKey !in deliveredManeuverKeys && d <= advanceLead && d > nowLead) {
                deliveredManeuverKeys.add(advanceKey)
                emitManeuver(maneuver, AnnouncementStage.MANEUVER_ADVANCE, d, state, out)
            }
            return
        }
        for (maneuver in analysis.maneuvers) {
            val isArrive = maneuver.type == ManeuverType.ARRIVE
            val isDepart = maneuver.type == ManeuverType.DEPART
            val target = if (isArrive) maneuver.endOffsetMeters.coerceAtLeast(total - 0.5) else maneuver.startOffsetMeters
            val d = target - progress
            val advanceKey = "step:${maneuver.stepIndex}:ADVANCE"
            val nowKey = "step:${maneuver.stepIndex}:NOW"
            if (isDepart) {
                if (nowKey in deliveredManeuverKeys) continue
                if (progress <= maneuver.endOffsetMeters + 30.0) {
                    deliveredManeuverKeys.add(nowKey)
                    emitManeuver(maneuver, AnnouncementStage.MANEUVER_NOW, 0.0, state, out)
                } else {
                    deliveredManeuverKeys.add(nowKey)
                    deliveredManeuverKeys.add(advanceKey)
                }
                return
            }
            // A completed maneuver is skipped once the vehicle has reached its target.
            if (nowKey in deliveredManeuverKeys && progress >= target) continue
            if (d < -25.0) {
                deliveredManeuverKeys.add(nowKey)
                deliveredManeuverKeys.add(advanceKey)
                continue
            }
            if (d > 900.0) return
            // Only the next upcoming maneuver is announced; later maneuvers wait until this one is
            // reached, avoiding a burst of every turn instruction in the lead window.
            val nowLead = if (isArrive) 20.0 else 28.0
            if (nowKey !in deliveredManeuverKeys && d <= nowLead && d > -25.0) {
                deliveredManeuverKeys.add(nowKey)
                deliveredManeuverKeys.add(advanceKey)
                emitManeuver(maneuver, AnnouncementStage.MANEUVER_NOW, d.coerceAtLeast(0.0), state, out)
                return
            }
            val advanceLead = CopilotMessages.maneuverAdvanceLead(speed)
            if (advanceKey !in deliveredManeuverKeys && nowKey !in deliveredManeuverKeys && d <= advanceLead && d > nowLead) {
                deliveredManeuverKeys.add(advanceKey)
                emitManeuver(maneuver, AnnouncementStage.MANEUVER_ADVANCE, d, state, out)
            }
            return
        }
    }

    private fun emitManeuver(maneuver: com.roadcopilot.road.RouteManeuver, stage: AnnouncementStage, distance: Double, state: CopilotVehicleState, out: MutableList<SpeechRequest>) {
        emit(
            category = AnnouncementCategory.NAVIGATION, priority = AnnouncementPriority.NAVIGATION_MANEUVER, stage = stage,
            targetType = SpeechTargetType.MANEUVER, targetId = maneuver.stepIndex.toString(), curveId = null, hazardId = null,
            targetStart = if (maneuver.type == ManeuverType.ARRIVE) maneuver.endOffsetMeters else maneuver.startOffsetMeters,
            distance = distance,
            text = CopilotMessages.maneuverText(maneuver.instruction, maneuver.type, stage, distance, policy),
            mustBeSpoken = false, createdAtMillis = state.timestampMillis, out = out,
            requiredConfidence = 0.45,
            expiresAtMillis = state.timestampMillis + if (stage == AnnouncementStage.MANEUVER_NOW) 12_000L else 45_000L,
        )
    }

    // ------------------------------------------------------------------ external speech (gear, vehicle alerts)

    /** Schedules a gear recommendation utterance (informational priority; never pre-empts road warnings). */
    fun announceGearAdvice(voiceTextPt: String?, voiceTextEn: String?, timestampMillis: Long, key: String): SpeechRequest? {
        if (!lastMoving) return null
        val text = CopilotMessages.gearAdviceText(voiceTextPt, voiceTextEn, policy) ?: return null
        if (!recordExternalIfNew("gear:$key", text)) return null
        val request = buildRequest(
            category = AnnouncementCategory.GEAR_ADVICE, priority = AnnouncementPriority.INFO_VEHICLE_UPDATE,
            stage = AnnouncementStage.GEAR, targetType = SpeechTargetType.GEAR, targetId = key, curveId = null,
            hazardId = null, targetStart = null, distance = null, text = text, mustBeSpoken = false, createdAtMillis = timestampMillis,
            routeBound = false,
        )
        return if (queue.enqueue(request)) {
            lastAnnouncementText = text
            recordDecision(timestampMillis, 0.0, null, "QUEUE_INSERTED", "gear_advice", request.id, request.category, request.targetId)
            request
        } else null
    }

    /**
     * Schedules a vehicle warning or informational message from another subsystem (health, fuel,
     * diagnostics, trip). Telemetry info never interrupts critical warnings because of queue priorities.
     */
    fun enqueueExternal(
        category: AnnouncementCategory,
        priority: AnnouncementPriority,
        textPt: String?,
        textEn: String?,
        dedupeKey: String,
        timestampMillis: Long,
        targetOffsetMeters: Double? = null,
        stage: AnnouncementStage = AnnouncementStage.INFO,
    ): SpeechRequest? {
        if (!lastMoving) return null
        val pt = CopilotMessages.isPortuguese(policy.language)
        val text = (if (pt) textPt ?: textEn else textEn ?: textPt) ?: return null
        if (!recordExternalIfNew(dedupeKey, text)) return null
        val request = buildRequest(
            category, priority, stage, SpeechTargetType.INFO, dedupeKey, null, null, targetOffsetMeters, null, text, false, timestampMillis,
            routeBound = false,
        )
        return if (queue.enqueue(request)) {
            lastAnnouncementText = text
            recordDecision(timestampMillis, 0.0, null, "QUEUE_INSERTED", "external_${category.name}", request.id, request.category, request.targetId)
            request
        } else null
    }

    // ------------------------------------------------------------------ internals

    private fun key(curveId: String, stage: AnnouncementStage): String = "$curveId:$stage"

    private fun recordExternalIfNew(dedupeKey: String, text: String): Boolean {
        val previous = externalHistory[dedupeKey]
        if (previous == text) return false
        externalHistory[dedupeKey] = text
        return true
    }

    private fun buildRequest(
        category: AnnouncementCategory, priority: AnnouncementPriority, stage: AnnouncementStage, targetType: SpeechTargetType,
        targetId: String?, curveId: String?, hazardId: String?, targetStart: Double?, distance: Double?, text: String,
        mustBeSpoken: Boolean, createdAtMillis: Long,
        requiredConfidence: Double = 0.0,
        expiresAtMillis: Long? = null,
        routeBound: Boolean = category in setOf(
            AnnouncementCategory.NAVIGATION, AnnouncementCategory.CURVE,
            AnnouncementCategory.HAZARD, AnnouncementCategory.ELEVATION,
        ),
        targetEnd: Double? = null,
    ): SpeechRequest {
        val defaultExpiry = when (category) {
            AnnouncementCategory.NAVIGATION -> if (stage == AnnouncementStage.MANEUVER_NOW) 12_000L else 45_000L
            AnnouncementCategory.CURVE, AnnouncementCategory.HAZARD, AnnouncementCategory.ELEVATION -> 60_000L
            else -> 30_000L
        }
        val defaultConfidence = when (category) {
            AnnouncementCategory.NAVIGATION -> 0.45
            AnnouncementCategory.CURVE -> 0.35
            AnnouncementCategory.HAZARD, AnnouncementCategory.ELEVATION -> 0.30
            else -> 0.0
        }
        return SpeechRequest(
            id = nextId++, routeGeneration = generation, category = category, priority = priority, stage = stage,
            targetType = targetType, targetId = targetId, text = text, language = policy.language,
            speechRate = policy.speechRate, voiceName = policy.voiceName, createdAtMillis = createdAtMillis,
            targetStartOffsetMeters = targetStart, scheduledDistanceMeters = distance, mustBeSpoken = mustBeSpoken,
            curveId = curveId, hazardId = hazardId,
            sessionId = sessionId,
            expiresAtMillis = expiresAtMillis ?: (createdAtMillis + defaultExpiry),
            requiredConfidence = if (requiredConfidence > 0.0) requiredConfidence else defaultConfidence,
            targetEndOffsetMeters = targetEnd,
            routeBound = routeBound,
        )
    }

    private fun emit(
        category: AnnouncementCategory, priority: AnnouncementPriority, stage: AnnouncementStage, targetType: SpeechTargetType,
        targetId: String?, curveId: String?, hazardId: String?, targetStart: Double?, distance: Double?, text: String,
        mustBeSpoken: Boolean, createdAtMillis: Long, out: MutableList<SpeechRequest>,
        requiredConfidence: Double = 0.0, expiresAtMillis: Long? = null,
        targetEnd: Double? = null,
    ): SpeechRequest? {
        val request = buildRequest(
            category, priority, stage, targetType, targetId, curveId, hazardId, targetStart, distance, text,
            mustBeSpoken, createdAtMillis, requiredConfidence, expiresAtMillis, targetEnd = targetEnd,
        )
        if (queue.enqueue(request)) {
            lastAnnouncementText = text
            out.add(request)
            recordDecision(
                createdAtMillis, targetStart ?: 0.0, null, "QUEUE_INSERTED", "${category.name}:${stage.name}",
                request.id, request.category, request.targetId,
            )
            return request
        }
        return null
    }

    private fun updateSnapshot(
        analysis: com.roadcopilot.road.RouteAnalysis,
        state: CopilotVehicleState,
        progress: Double,
        decisionReason: String? = null,
    ) {
        val guidanceVisible = state.routeValid && state.navigationState !in setOf(
            NavigationState.IDLE, NavigationState.INITIALIZING, NavigationState.WAITING_FOR_GPS,
            NavigationState.OFF_ROUTE, NavigationState.REROUTING, NavigationState.STOPPED,
        )
        val nextCurve = if (!guidanceVisible) null else curvesSorted.firstOrNull { it.exitOffsetMeters >= progress - 0.5 && it.id !in skippedCurves }?.let { rc ->
            val inside = progress >= rc.entryOffsetMeters && progress <= rc.exitOffsetMeters
            NextCurveUi(
                curveId = rc.id, category = rc.curve.category, direction = rc.curve.direction,
                distanceToEntryMeters = (rc.entryOffsetMeters - progress).coerceAtLeast(0.0), minRadiusMeters = rc.curve.minRadiusMeters,
                insideCurve = inside,
            )
        }
        val nextHazard = if (!guidanceVisible) null else hazardsSorted.firstOrNull { hazard ->
            val start = hazard.startOffsetMeters ?: return@firstOrNull false
            val end = hazard.endOffsetMeters ?: start
            end >= progress && announcementRelevant(hazard)
        }?.let { h ->
            NextHazardUi(
                hazardId = h.id, type = h.type,
                distanceMeters = ((h.startOffsetMeters ?: progress) - progress).coerceAtLeast(0.0),
                severity = h.severity.name, explicitlyMapped = h.mapping == MappingStatus.EXPLICITLY_MAPPED,
            )
        }
        val nextManeuver = if (!guidanceVisible) null else if (state.nextManeuverStepIndex != null) {
            analysis.maneuvers.firstOrNull { it.stepIndex == state.nextManeuverStepIndex }?.let { m ->
                val target = if (m.type == ManeuverType.ARRIVE) m.endOffsetMeters else m.startOffsetMeters
                NextManeuverUi(m.stepIndex, m.instruction, (state.nextManeuverDistanceMeters ?: (target - progress)).coerceAtLeast(0.0))
            }
        } else {
            analysis.maneuvers.firstOrNull { m ->
                m.type != ManeuverType.DEPART && (if (m.type == ManeuverType.ARRIVE) m.endOffsetMeters else m.startOffsetMeters) > progress + 0.5
            }?.let { m ->
                val target = if (m.type == ManeuverType.ARRIVE) m.endOffsetMeters else m.startOffsetMeters
                NextManeuverUi(m.stepIndex, m.instruction, (target - progress).coerceAtLeast(0.0))
            }
        }
        val curvesAhead = curvesSorted.count { it.id !in skippedCurves && it.exitOffsetMeters >= progress - 0.5 }
        _snapshot.value = CopilotSnapshot(
            timestampMillis = state.timestampMillis, routeGeneration = generation, progressMeters = progress,
            nextCurve = nextCurve, nextHazard = nextHazard, nextManeuver = nextManeuver,
            lastAnnouncementText = lastAnnouncementText, pendingCount = queue.size(),
            spokenCurveIds = deliveredCurveIds.toSet(), curvesAheadCount = curvesAhead, hasActiveRoute = true,
            sessionId = sessionId, navigationState = state.navigationState, snapshotVersion = state.snapshotVersion,
            gpsConfidence = state.gpsConfidence, routeMatchConfidence = state.routeMatchConfidence,
            nextManeuverLifecycle = state.nextManeuverLifecycle, lastDecisionReason = decisionReason,
        )
    }

    private fun recordDecision(
        timestampMillis: Long,
        progressMeters: Double,
        navigationState: NavigationState?,
        action: String,
        reason: String,
        requestId: Long? = null,
        category: AnnouncementCategory? = null,
        targetId: String? = null,
    ) {
        synchronized(_decisionLog) {
            if (_decisionLog.size >= 5_000) _decisionLog.removeAt(0)
            _decisionLog.add(
                DecisionRecord(
                    timestampMillis = timestampMillis,
                    sessionId = sessionId,
                    routeGeneration = generation,
                    progressMeters = progressMeters,
                    navigationState = navigationState,
                    action = action,
                    reason = reason,
                    requestId = requestId,
                    category = category,
                    targetId = targetId,
                ),
            )
        }
    }

    companion object {
        const val CATCH_UP_DISTANCE = 60.0
        const val SEQUENCE_MENTION_GAP = 150.0
    }
}
