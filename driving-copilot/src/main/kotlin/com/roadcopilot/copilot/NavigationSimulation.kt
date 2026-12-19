package com.roadcopilot.copilot

import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.LocationFix
import com.roadcopilot.geo.Polyline
import com.roadcopilot.navigation.NavigationPipeline
import com.roadcopilot.navigation.NavigationRoadEvent
import com.roadcopilot.navigation.NavigationSnapshot
import com.roadcopilot.navigation.NavigationState
import com.roadcopilot.navigation.SessionRouteAuthority
import com.roadcopilot.profile.DrivingProfile
import com.roadcopilot.profile.DrivingProfileEngine
import com.roadcopilot.road.RouteAnalysis
import com.roadcopilot.routing.ManeuverModifier
import com.roadcopilot.routing.ManeuverType
import com.roadcopilot.routing.RouteStep
import kotlin.random.Random

data class SimulationFixConfig(
    val startTimestampMillis: Long = 1_000L,
    val dtSeconds: Double = 1.0,
    val speedKmh: Double = 50.0,
    val startOffsetMeters: Double = 0.0,
    val endOffsetMeters: Double? = null,
    val noiseMeters: Double = 0.0,
    val accuracyMeters: Double = 4.0,
    val seed: Long = 42L,
    val outageSteps: Set<Int> = emptySet(),
    val missingSpeed: Boolean = false,
    val reportedSpeedKmh: Double? = null,
    val headingOffsetDegrees: Double = 0.0,
    val headingNoiseDegrees: Double = 0.0,
    val omitHeading: Boolean = false,
    val stopWhenFinished: Boolean = true,
    val jumpsAtStep: Map<Int, GeoPoint> = emptyMap(),
)

data class SimulationSpeechConfig(
    val durationMillis: Long = 2_000L,
    val failOnSpeechIndices: Set<Int> = emptySet(),
    val timeoutOnSpeechIndices: Set<Int> = emptySet(),
)

data class SimulationRerouteConfig(
    val delaySteps: Int = 0,
    val fail: Boolean = false,
    val retryCooldownSteps: Int = 8,
    val maxReroutes: Int = 2,
)

data class SimulationLogEntry(
    val timestampMillis: Long,
    val routeGeneration: Long,
    val sessionId: String,
    val navigationState: NavigationState,
    val rawPosition: GeoPoint?,
    val filteredPosition: GeoPoint?,
    val gpsAccuracyMeters: Double?,
    val speedMps: Double,
    val headingDegrees: Double?,
    val matchedSegmentIndex: Int?,
    val routeProgressMeters: Double,
    val lateralErrorMeters: Double?,
    val routeMatchConfidence: Double,
    val gpsConfidence: Double,
    val selectedManeuverId: String?,
    val selectedManeuverType: ManeuverType?,
    val distanceToManeuverMeters: Double?,
    val event: String,
    val decision: String? = null,
    val reason: String? = null,
    val request: SpeechRequest? = null,
    val text: String? = null,
    val requestId: Long? = null,
)

data class SimulationResult(
    val logs: List<SimulationLogEntry>,
    val finalSnapshot: NavigationSnapshot,
    val rerouteCount: Int,
)

data class SimulationViolation(val kind: String, val timestampMillis: Long, val detail: String)

/**
 * Deterministic navigation/copilot simulation that feeds timestamped location fixes through the real
 * production pipeline (NavigationPipeline -> CopilotEngine -> AnnouncementScheduler) with a
 * simulated TTS endpoint. It does not reimplement navigation or announcement decisions.
 */
class NavigationSimulation {
    fun generateFixes(analysis: RouteAnalysis, config: SimulationFixConfig): List<LocationFix> {
        val geometry = analysis.geometry
        val total = Polyline.lengthMeters(geometry)
        val cumulative = Polyline.cumulativeDistances(geometry)
        val start = config.startOffsetMeters.coerceIn(0.0, (total - 0.5).coerceAtLeast(0.0))
        val end = (config.endOffsetMeters ?: total).coerceIn(start, total)
        val speedMps = (config.speedKmh / 3.6).coerceAtLeast(0.0)
        val random = Random(config.seed)
        val fixes = ArrayList<LocationFix>()
        var progress = start
        var timestamp = config.startTimestampMillis
        var step = 0
        val dt = config.dtSeconds.coerceAtLeast(0.05)
        // Always include an initial fix at the start and a final stop fix at the end.
        while (step < 20_000) {
            val pointAt = Polyline.pointAt(geometry, progress, cumulative)
            val headingBase = Polyline.headingAt(geometry, progress.coerceAtMost((total - 0.5).coerceAtLeast(0.0)), cumulative)
            val heading = GeoMath.normalizeBearing(headingBase + config.headingOffsetDegrees + (if (config.headingNoiseDegrees > 0.0) (random.nextDouble() * 2 - 1) * config.headingNoiseDegrees else 0.0))
            var point = if (config.noiseMeters > 0.0) {
                val lateral = (random.nextDouble() * 2 - 1) * config.noiseMeters
                GeoMath.destination(pointAt, headingBase + 90.0, lateral)
            } else pointAt
            config.jumpsAtStep[step]?.let { point = it }
            if (step !in config.outageSteps) {
                val reportedSpeed = when {
                    config.reportedSpeedKmh != null -> config.reportedSpeedKmh / 3.6
                    config.missingSpeed -> null
                    else -> speedMps
                }
                fixes.add(
                    LocationFix(
                        latitude = point.latitude, longitude = point.longitude,
                        speedMps = reportedSpeed,
                        bearingDegrees = if (config.omitHeading) null else heading,
                        accuracyMeters = config.accuracyMeters,
                        timestampMillis = timestamp,
                        provider = "simulation",
                    ),
                )
            }
            if (progress >= end - 1e-6) {
                if (config.stopWhenFinished) {
                    // Two stationary fixes allow movement hysteresis and arrival handling to settle.
                    repeat(2) { extra ->
                        timestamp += (dt * 1000.0).toLong()
                        val p = Polyline.pointAt(geometry, total, cumulative)
                        val h = Polyline.headingAt(geometry, (total - 0.5).coerceAtLeast(0.0), cumulative)
                        fixes.add(
                            LocationFix(
                                p.latitude, p.longitude, speedMps = 0.0, bearingDegrees = h,
                                accuracyMeters = config.accuracyMeters, timestampMillis = timestamp, provider = "simulation",
                            ),
                        )
                    }
                }
                break
            }
            progress = (progress + speedMps * dt).coerceAtMost(end)
            timestamp += (dt * 1000.0).toLong()
            step++
            if (speedMps <= 1e-6) break
        }
        return fixes
    }

    fun run(
        analysis: RouteAnalysis,
        profile: DrivingProfile,
        fixes: List<LocationFix>,
        speechConfig: SimulationSpeechConfig = SimulationSpeechConfig(),
        rerouteConfig: SimulationRerouteConfig = SimulationRerouteConfig(),
        rerouteProvider: ((NavigationSnapshot, Int) -> RouteAnalysis?)? = null,
        startOffsetMeters: Double = 0.0,
        gpsLostTimestamps: List<Long> = emptyList(),
        stopAtTimestampMillis: Long? = null,
    ): SimulationResult {
        val policy = DrivingProfileEngine(profile).resolveCopilotPolicy()
        val engine = CopilotEngine(policy)
        val scheduler = AnnouncementScheduler()
        val sessionId = "sim-session"
        val authority = SessionRouteAuthority()
        var generation = authority.beginSession(sessionId, analysis.routeId)
        var currentAnalysis = analysis
        var pipeline = createPipeline(analysis, sessionId, generation, startOffsetMeters)
        engine.onRoute(analysis, generation, sessionId)
        val logs = ArrayList<SimulationLogEntry>()
        var lastLoggedDecisionIndex = 0
        var activeSpeech: ActiveSpeech? = null
        var speechIndex = 0
        var rerouteCount = 0
        var rerouteAttempts = 0
        var pendingRerouteStep: Int? = null
        var pendingRerouteToken: SessionRouteAuthority.ResultToken? = null
        var lastRerouteAttemptStep = -1_000
        var fixStep = 0
        var lastSnapshot = pipeline.currentSnapshot!!

        fun log(
            snapshot: NavigationSnapshot,
            event: String,
            decision: String? = null,
            reason: String? = null,
            request: SpeechRequest? = null,
            text: String? = null,
            timestamp: Long = snapshot.gpsTimestampMillis,
        ) {
            logs.add(
                SimulationLogEntry(
                    timestampMillis = timestamp,
                    routeGeneration = snapshot.routeGeneration,
                    sessionId = snapshot.sessionId,
                    navigationState = snapshot.state,
                    rawPosition = snapshot.rawPosition,
                    filteredPosition = snapshot.filteredPosition,
                    gpsAccuracyMeters = snapshot.gpsAccuracyMeters,
                    speedMps = snapshot.speedMps,
                    headingDegrees = snapshot.filteredHeadingDegrees ?: snapshot.headingDegrees,
                    matchedSegmentIndex = snapshot.matchedSegmentIndex,
                    routeProgressMeters = snapshot.distanceAlongRouteMeters,
                    lateralErrorMeters = snapshot.lateralDistanceMeters,
                    routeMatchConfidence = snapshot.routeMatchConfidence,
                    gpsConfidence = snapshot.gpsConfidence,
                    selectedManeuverId = snapshot.nextManeuver?.maneuverId,
                    selectedManeuverType = snapshot.nextManeuver?.type,
                    distanceToManeuverMeters = snapshot.distanceToNextManeuverMeters,
                    event = event,
                    decision = decision,
                    reason = reason,
                    request = request,
                    text = text ?: request?.text,
                    requestId = request?.id,
                ),
            )
        }

        fun flushDecisionLog(snapshot: NavigationSnapshot, timestamp: Long) {
            val decisions = engine.decisionLog
            if (lastLoggedDecisionIndex > decisions.size) lastLoggedDecisionIndex = 0
            for (i in lastLoggedDecisionIndex until decisions.size) {
                val d = decisions[i]
                if (d.action == "QUEUE_INSERTED" || d.action == "QUEUE_CANCELLED" || d.action.startsWith("INTERRUPTED_") || d.action == "REJECTED_STALE_ROUTE") {
                    log(snapshot, d.action, d.action, d.reason, text = d.targetId, timestamp = timestamp)
                }
            }
            lastLoggedDecisionIndex = decisions.size
        }

        fun context(snapshot: NavigationSnapshot, timestamp: Long): SpeechValidationContext = SpeechValidationContext(
            nowMillis = timestamp,
            progressMeters = snapshot.distanceAlongRouteMeters,
            speedMps = snapshot.speedMps,
            sessionId = snapshot.sessionId,
            routeGeneration = snapshot.routeGeneration,
            navigationState = snapshot.state,
            routeMatchConfidence = snapshot.routeMatchConfidence,
            gpsConfidence = snapshot.gpsConfidence,
        )

        fun interruptActive(snapshot: NavigationSnapshot, timestamp: Long, reason: String) {
            val active = activeSpeech ?: return
            log(snapshot, "SPEECH_INTERRUPTED", reason = reason, request = active.request, timestamp = timestamp)
            activeSpeech = null
            engine.onSpeechFinished()
            if (reason != "STALE_ROUTE") {
                engine.reconsiderInterrupted(active.request, context(snapshot, timestamp))
            }
        }

        fun startSpeechIfPossible(snapshot: NavigationSnapshot, timestamp: Long) {
            if (activeSpeech != null) return
            val ctx = context(snapshot, timestamp)
            while (true) {
                val selection = scheduler.selectNext(engine.queue, ctx)
                selection.pruned.forEach { pruned ->
                    log(snapshot, "QUEUE_CANCELLED", "INVALIDATED", "validation", request = pruned, timestamp = timestamp)
                }
                val request = selection.request ?: return
                if (!request.isRouteGuidanceSpeech()) continue
                if (snapshot.state !in setOf(NavigationState.NAVIGATING, NavigationState.RECOVERING, NavigationState.GPS_DEGRADED, NavigationState.ARRIVED)) {
                    log(snapshot, "SPEECH_SKIPPED", "INVALID_STATE", snapshot.state.name, request = request, timestamp = timestamp)
                    continue
                }
                val validation = SpeechRequestValidator.validate(request, ctx)
                if (!validation.valid) {
                    log(snapshot, "SPEECH_SKIPPED", "INVALID", validation.reason, request = request, timestamp = timestamp)
                    continue
                }
                speechIndex++
                log(snapshot, "SPEECH_START", "STARTED", selection.reason, request = request, timestamp = timestamp)
                engine.onSpeechStarted()
                if (speechIndex in speechConfig.failOnSpeechIndices) {
                    log(snapshot, "SPEECH_FAILED", "FAILED", "tts_error", request = request, timestamp = timestamp)
                    engine.onSpeechFinished()
                    continue
                }
                val timeout = speechIndex in speechConfig.timeoutOnSpeechIndices
                activeSpeech = ActiveSpeech(
                    request = request,
                    endTimeMillis = timestamp + speechConfig.durationMillis,
                    timedOutAtMillis = if (timeout) timestamp + speechConfig.durationMillis else null,
                    startedAtMillis = timestamp,
                )
                return
            }
        }

        fun advanceSpeechTo(now: Long) {
            activeSpeech?.let { active ->
                if (now >= active.endTimeMillis) {
                    val timeout = active.timedOutAtMillis != null
                    log(
                        lastSnapshot, if (timeout) "SPEECH_FAILED" else "SPEECH_COMPLETE",
                        if (timeout) "FAILED" else "COMPLETED", if (timeout) "tts_timeout" else null,
                        request = active.request, timestamp = now,
                    )
                    activeSpeech = null
                    engine.onSpeechFinished()
                    // Timeouts and failures are never retried automatically: the original utterance
                    // may already have been played, so a retry could duplicate speech.
                }
            }
        }

        val sortedLostTimestamps = gpsLostTimestamps.sorted()
        var lostIndex = 0
        var stopped = false
        for ((index, fix) in fixes.withIndex()) {
            fixStep = index
            val now = fix.timestampMillis

            // Finish or time out an active utterance as simulated time advances.
            advanceSpeechTo(now)

            if (!stopped && stopAtTimestampMillis != null && now >= stopAtTimestampMillis) {
                stopped = true
                activeSpeech?.let { active ->
                    log(lastSnapshot, "SPEECH_INTERRUPTED", "STOPPED", "navigation_stopped", request = active.request, timestamp = now)
                    activeSpeech = null
                    engine.onSpeechFinished()
                }
                engine.invalidateRouteGuidance("navigation_stopped", now, lastSnapshot.distanceAlongRouteMeters, NavigationState.STOPPED)
                val stoppedSnapshot = pipeline.stop(now)
                lastSnapshot = stoppedSnapshot
                log(stoppedSnapshot, "NAVIGATION_STOPPED", "STOPPED", "user_or_host_stop", timestamp = now)
                engine.reset()
                continue
            }
            if (stopped) continue

            // Simulate GPS loss intervals between fixes using the production pipeline degradation.
            while (lostIndex < sortedLostTimestamps.size && sortedLostTimestamps[lostIndex] <= now) {
                val lostTs = sortedLostTimestamps[lostIndex++]
                advanceSpeechTo(lostTs)
                if (lostTs < 1_000L) continue
                val lostSnap = pipeline.onGpsLost(lostTs)
                lastSnapshot = lostSnap
                log(lostSnap, "GPS_LOST", "DEGRADED", "no_fix", timestamp = lostTs)
                val lostState = CopilotVehicleState(
                    timestampMillis = lostTs, progressMeters = lostSnap.distanceAlongRouteMeters,
                    speedMps = lostSnap.speedMps, speedSourceLabel = "SIMULATION", isMoving = false,
                    sessionId = lostSnap.sessionId, routeGeneration = lostSnap.routeGeneration,
                    navigationState = lostSnap.state, gpsConfidence = lostSnap.gpsConfidence,
                    routeMatchConfidence = lostSnap.routeMatchConfidence, snapshotVersion = lostSnap.version,
                    nextManeuverStepIndex = lostSnap.nextManeuver?.stepIndex,
                    nextManeuverDistanceMeters = lostSnap.distanceToNextManeuverMeters,
                    nextManeuverLifecycle = lostSnap.nextManeuver?.lifecycle, routeValid = false,
                )
                engine.onVehicleState(lostState)
                log(lostSnap, "TICK", decision = "SILENT", reason = "gps_lost", timestamp = lostTs)
            }

            // Apply a pending delayed reroute result.
            if (pendingRerouteStep != null && fixStep >= pendingRerouteStep!!) {
                val token = pendingRerouteToken
                pendingRerouteStep = null
                pendingRerouteToken = null
                if (token != null && authority.isCurrent(token)) {
                    val replacement = if (rerouteConfig.fail) null else rerouteProvider?.invoke(lastSnapshot, rerouteAttempts)
                    if (replacement != null) {
                        rerouteCount++
                        val newGeneration = authority.installRoute(replacement.routeId)
                        generation = newGeneration
                        interruptActive(lastSnapshot, now, "STALE_ROUTE")
                        engine.invalidateRouteGuidance("route_replaced", now, lastSnapshot.distanceAlongRouteMeters, lastSnapshot.state)
                        currentAnalysis = replacement
                        val currentPoint = lastSnapshot.filteredPosition ?: lastSnapshot.rawPosition
                        val initialProgress = currentPoint?.let { p ->
                            Polyline.nearestPoint(replacement.geometry, p)?.let { proj ->
                                if (proj.lateralDistanceMeters <= 120.0) proj.alongMeters else 0.0
                            }
                        } ?: 0.0
                        pipeline = createPipeline(replacement, sessionId, newGeneration, initialProgress, NavigationState.RECOVERING)
                        engine.onRoute(replacement, newGeneration, sessionId)
                        lastSnapshot = pipeline.currentSnapshot!!
                        log(lastSnapshot, "REROUTE_APPLIED", "ROUTE_REPLACED", "generation_$newGeneration", timestamp = now)
                    } else {
                        val failed = pipeline.failRerouting(now)
                        lastSnapshot = failed
                        log(failed, "REROUTE_FAILED", "ROUTE_KEPT_UNUSABLE", "routing_failed_or_timeout", timestamp = now)
                    }
                } else {
                    log(lastSnapshot, "REROUTE_RESULT_REJECTED", "STALE_RESULT", "token_not_current", timestamp = now)
                }
            }

            // Feed the fix through the real navigation pipeline.
            val snapshot = pipeline.onFix(fix)
            lastSnapshot = snapshot
            val rejection = snapshot.gpsRejectionReason
            if (rejection != null) {
                log(snapshot, "GPS_REJECTED", "REJECTED", rejection.name, timestamp = now)
            } else {
                // Recovered onto old route while rerouting: cancel the pending recalculation.
                if (snapshot.state == NavigationState.REROUTING && snapshot.routeMatchConfidence >= 0.45 &&
                    snapshot.gpsRejectionReason == null && pipeline.lastProgress?.status == com.roadcopilot.navigation.MatchStatus.ON_ROUTE
                ) {
                    pendingRerouteStep = null
                    pendingRerouteToken = null
                    val recovered = pipeline.recoverToRoute(now)
                    lastSnapshot = recovered
                    log(recovered, "REROUTE_CANCELLED", "RECOVERED_ON_ROUTE", "returned_to_route", timestamp = now)
                }
            }
            val activeSnapshot = lastSnapshot
            // Confirm deviation and schedule a rerouting transaction once.
            if (activeSnapshot.state == NavigationState.OFF_ROUTE && pipeline.shouldRecalculate &&
                pendingRerouteStep == null && fixStep - lastRerouteAttemptStep >= rerouteConfig.retryCooldownSteps &&
                rerouteAttempts < rerouteConfig.maxReroutes
            ) {
                val token = authority.beginReroute()
                if (token != null) {
                    rerouteAttempts++
                    lastRerouteAttemptStep = fixStep
                    pendingRerouteToken = token
                    pendingRerouteStep = fixStep + rerouteConfig.delaySteps.coerceAtLeast(1) - 1
                    interruptActive(activeSnapshot, now, "REROUTING")
                    engine.invalidateRouteGuidance("rerouting", now, activeSnapshot.distanceAlongRouteMeters, activeSnapshot.state)
                    val rerouting = pipeline.beginRerouting(now)
                    lastSnapshot = rerouting
                    log(rerouting, "REROUTING_STARTED", "GUIDANCE_INVALIDATED", "off_route_confirmed", timestamp = now)
                }
            }

            val current = lastSnapshot
            // Mirror the production coordinator: only schedule while in a usable state.
            val isMoving = current.speedMps >= COPILOT_MOVING_SPEED_MPS
            val routeValid = current.state in setOf(NavigationState.NAVIGATING, NavigationState.RECOVERING, NavigationState.GPS_DEGRADED) &&
                !current.deadReckoned && !current.arrived
            val stateForCopilot = CopilotVehicleState(
                timestampMillis = now,
                progressMeters = current.distanceAlongRouteMeters,
                speedMps = current.speedMps,
                speedSourceLabel = "SIMULATION",
                gpsAccuracyMeters = current.gpsAccuracyMeters,
                isMoving = isMoving,
                sessionId = current.sessionId,
                routeGeneration = current.routeGeneration,
                navigationState = current.state,
                gpsConfidence = current.gpsConfidence,
                routeMatchConfidence = current.routeMatchConfidence,
                snapshotVersion = current.version,
                nextManeuverStepIndex = current.nextManeuver?.stepIndex,
                nextManeuverDistanceMeters = current.distanceToNextManeuverMeters,
                nextManeuverLifecycle = current.nextManeuver?.lifecycle,
                routeValid = routeValid,
            )
            val newRequests = engine.onVehicleState(stateForCopilot)
            newRequests.forEach { req -> log(current, "QUEUE_INSERT", "SCHEDULED", req.stage.name, request = req, timestamp = now) }
            flushDecisionLog(current, now)
            val lastDecision = engine.decisionLog.lastOrNull()
            log(
                current, "TICK",
                decision = if (newRequests.isNotEmpty()) "SCHEDULED" else (lastDecision?.action ?: "SILENT"),
                reason = if (newRequests.isNotEmpty()) newRequests.joinToString(",") { "${it.category}:${it.stage}" } else (lastDecision?.reason ?: "no_event_due"),
                timestamp = now,
            )

            // Controlled pre-emption of an active optional utterance by an urgent message.
            activeSpeech?.let { active ->
                val ctx = context(current, now)
                val pending = engine.queue.pendingForTest()
                    .filter { it.isRouteGuidanceSpeech() && SpeechRequestValidator.validate(it, ctx).valid }
                val urgent = pending.minWithOrNull(
                    compareBy<SpeechRequest>(
                        { scheduler.urgency(it, ctx).rank },
                        { it.targetStartOffsetMeters ?: Double.MAX_VALUE },
                        { it.id },
                    ),
                )
                if (urgent != null) {
                    val decision = scheduler.shouldInterrupt(active.request, urgent, ctx)
                    if (decision.interrupt) {
                        log(current, "SPEECH_INTERRUPTED", "PREEMPTED", decision.reason, request = active.request, timestamp = now)
                        activeSpeech = null
                        engine.onSpeechFinished()
                        engine.reconsiderInterrupted(active.request, ctx)
                    }
                }
            }
            startSpeechIfPossible(current, now)

            if (current.state == NavigationState.ARRIVED && !isMoving && activeSpeech == null) {
                // Keep processing remaining fixes for deterministic logs, but no further speech will start.
            }
        }

        // Complete any utterance still active at the end of the supplied timeline.
        activeSpeech?.let { active ->
            val end = active.endTimeMillis
            val timeout = active.timedOutAtMillis != null
            log(
                lastSnapshot, if (timeout) "SPEECH_FAILED" else "SPEECH_COMPLETE",
                if (timeout) "FAILED" else "COMPLETED", if (timeout) "tts_timeout" else null,
                request = active.request, timestamp = end,
            )
            activeSpeech = null
            engine.onSpeechFinished()
        }
        log(lastSnapshot, "SIMULATION_END", "END", "fixes_exhausted", timestamp = lastSnapshot.gpsTimestampMillis)
        return SimulationResult(logs, lastSnapshot, rerouteCount)
    }

    private data class ActiveSpeech(
        val request: SpeechRequest,
        val endTimeMillis: Long,
        val timedOutAtMillis: Long?,
        val startedAtMillis: Long,
    )

    private fun createPipeline(
        analysis: RouteAnalysis,
        sessionId: String,
        generation: Long,
        initialProgressMeters: Double,
        initialState: NavigationState = NavigationState.INITIALIZING,
    ): NavigationPipeline = NavigationPipeline(
        sessionId = sessionId,
        routeGeneration = generation,
        routeId = analysis.routeId,
        geometry = analysis.geometry,
        steps = analysis.toRouteSteps(),
        events = analysis.toNavigationEvents(),
        initialProgressMeters = initialProgressMeters,
        initialState = initialState,
    )
}

fun RouteAnalysis.toRouteSteps(): List<RouteStep> = maneuvers.map { m ->
    RouteStep(
        index = m.stepIndex,
        instruction = m.instruction,
        roadName = m.roadName,
        distanceMeters = m.distanceMeters,
        durationSeconds = 0.0,
        maneuverType = m.type,
        modifier = m.modifier,
        startOffsetMeters = m.startOffsetMeters,
        endOffsetMeters = m.endOffsetMeters,
        exitNumber = m.exitNumber,
    )
}

fun RouteAnalysis.toNavigationEvents(): List<NavigationRoadEvent> {
    val events = ArrayList<NavigationRoadEvent>(curves.size + hazards.size)
    for (curve in curves) {
        events.add(
            NavigationRoadEvent(
                id = curve.id, category = "CURVE", startOffsetMeters = curve.entryOffsetMeters,
                endOffsetMeters = curve.exitOffsetMeters,
                severityRank = curve.curve.category.ordinal, confidence = curve.curve.confidence,
            ),
        )
    }
    for (hazard in hazards) {
        val start = hazard.startOffsetMeters ?: continue
        events.add(
            NavigationRoadEvent(
                id = hazard.id,
                category = if (hazard.category == com.roadcopilot.hazard.HazardCategory.ELEVATION) "ELEVATION" else "HAZARD",
                startOffsetMeters = start, endOffsetMeters = hazard.endOffsetMeters,
                severityRank = 4 - hazard.severity.ordinal, confidence = hazard.confidence,
            ),
        )
    }
    return events.sortedBy { it.startOffsetMeters }
}

/** Automated correctness checks over deterministic simulation logs. */
object SimulationCorrectnessChecker {
    fun check(logs: List<SimulationLogEntry>, maxAnnouncementsPerMinute: Int = 20): List<SimulationViolation> {
        val violations = ArrayList<SimulationViolation>()
        val speechStarts = ArrayList<SimulationLogEntry>()
        val startsById = HashMap<Long, ArrayList<SimulationLogEntry>>()
        val spokenKeys = HashMap<String, Long>()
        val lastManeuverTargetByGeneration = HashMap<Long, Pair<Double, String?>>()
        val completedById = HashMap<Long, SimulationLogEntry>()

        for (entry in logs) {
            if (entry.event == "SPEECH_COMPLETE" || entry.event == "SPEECH_FAILED" || entry.event == "SPEECH_INTERRUPTED") {
                entry.requestId?.let { completedById.putIfAbsent(it, entry) }
            }
        }

        for (entry in logs) {
            if (entry.event != "SPEECH_START") continue
            val request = entry.request ?: continue
            speechStarts.add(entry)
            startsById.getOrPut(request.id) { ArrayList() }.add(entry)

            if (request.sessionId.isNotEmpty() && request.sessionId != entry.sessionId) {
                violations.add(SimulationViolation("WRONG_SESSION", entry.timestampMillis, "request ${request.id} session ${request.sessionId} vs ${entry.sessionId}"))
            }
            if (request.routeBound && request.routeGeneration != entry.routeGeneration) {
                violations.add(SimulationViolation("STALE_ROUTE_ANNOUNCEMENT", entry.timestampMillis, "request ${request.id} generation ${request.routeGeneration} vs active ${entry.routeGeneration}"))
            }
            if (request.isExpiredAt(entry.timestampMillis)) {
                violations.add(SimulationViolation("DELIVERED_AFTER_EXPIRATION", entry.timestampMillis, "request ${request.id} expired at ${request.expiresAtMillis}"))
            }
            val progress = entry.routeProgressMeters
            val target = request.targetStartOffsetMeters
            if (target != null) {
                when (request.category) {
                    AnnouncementCategory.NAVIGATION -> {
                        // The route-start departure instruction has no target action offset to pass.
                        val isDeparture = target <= 0.01
                        if (!isDeparture && progress > target + 1.0) {
                            violations.add(SimulationViolation("PASSED_MANEUVER", entry.timestampMillis, "request ${request.id} target $target at progress $progress"))
                        }
                        if (!isDeparture && request.stage == AnnouncementStage.MANEUVER_NOW) {
                            val completion = completedById[request.id]
                            if (progress > target + 5.0 || (completion != null && completion.routeProgressMeters > target + 20.0)) {
                                violations.add(SimulationViolation("DELAYED_IMMINENT_MANEUVER", entry.timestampMillis, "NOW maneuver target $target started at $progress completed at ${completion?.routeProgressMeters}"))
                            }
                        }
                    }
                    AnnouncementCategory.CURVE -> {
                        val end = request.targetEndOffsetMeters ?: target
                        if (progress > end + 5.0) {
                            violations.add(SimulationViolation("CURVE_BEHIND_VEHICLE", entry.timestampMillis, "request ${request.id} target $target end $end at progress $progress"))
                        }
                    }
                    AnnouncementCategory.HAZARD, AnnouncementCategory.ELEVATION -> {
                        val end = request.targetEndOffsetMeters
                        val behind = if (end != null) progress > end + 5.0 else progress > target + 1.0
                        if (behind) violations.add(SimulationViolation("EVENT_BEHIND_VEHICLE", entry.timestampMillis, "request ${request.id} target $target end $end at progress $progress"))
                    }
                    else -> Unit
                }
                val scheduled = request.scheduledDistanceMeters
                if (scheduled != null && request.category in setOf(
                        AnnouncementCategory.NAVIGATION, AnnouncementCategory.CURVE,
                        AnnouncementCategory.HAZARD, AnnouncementCategory.ELEVATION,
                    )
                ) {
                    val actual = (target - progress).coerceAtLeast(0.0)
                    if (kotlin.math.abs(actual - scheduled) > 25.0) {
                        violations.add(SimulationViolation("INCORRECT_MANEUVER_DISTANCE", entry.timestampMillis, "request ${request.id} scheduled $scheduled actual $actual"))
                    }
                }
            }
            val key = "${request.routeGeneration}:${request.targetType}:${request.targetId}:${request.stage}"
            val previous = spokenKeys.put(key, request.id)
            if (previous != null && previous != request.id) {
                violations.add(SimulationViolation("DUPLICATE_ANNOUNCEMENT", entry.timestampMillis, "key $key ids $previous/${request.id}"))
            }
            if (request.category == AnnouncementCategory.NAVIGATION && target != null) {
                val last = lastManeuverTargetByGeneration[request.routeGeneration]
                if (last != null && target < last.first - 5.0 && request.targetId != last.second) {
                    violations.add(SimulationViolation("CONTRADICTORY_MANEUVER_ORDER", entry.timestampMillis, "target $target after ${last.first}"))
                }
                if (last == null || target >= last.first) {
                    lastManeuverTargetByGeneration[request.routeGeneration] = target to request.targetId
                }
            }
        }
        startsById.forEach { (id, starts) ->
            if (starts.size > 1) {
                // Re-speaking a request after an explicit interruption is a re-evaluation, not a retry.
                val interruptedBefore = logs.any { it.requestId == id && it.event == "SPEECH_INTERRUPTED" }
                if (!interruptedBefore) {
                    violations.add(SimulationViolation("DUPLICATE_RETRY", starts[0].timestampMillis, "request $id started ${starts.size} times"))
                }
            }
        }
        // Sliding-window speech frequency.
        val times = speechStarts.map { it.timestampMillis }.sorted()
        var left = 0
        for (right in times.indices) {
            while (times[right] - times[left] > 60_000L) left++
            if (right - left + 1 > maxAnnouncementsPerMinute) {
                violations.add(SimulationViolation("EXCESSIVE_FREQUENCY", times[right], "${right - left + 1} utterances in 60 s"))
                break
            }
        }
        return violations
    }
}
