package com.roadcopilot.navigation

import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.LocationFix
import com.roadcopilot.geo.Polyline
import com.roadcopilot.routing.ManeuverModifier
import com.roadcopilot.routing.ManeuverType
import com.roadcopilot.routing.RouteStep
import kotlin.math.max
import kotlin.math.roundToLong

/** Explicit navigation lifecycle states. */
enum class NavigationState {
    IDLE,
    INITIALIZING,
    WAITING_FOR_GPS,
    NAVIGATING,
    GPS_DEGRADED,
    OFF_ROUTE,
    REROUTING,
    RECOVERING,
    ARRIVED,
    STOPPED,
}

/** Lifecycle of a maneuver within one active route generation. */
enum class ManeuverLifecycle {
    UPCOMING,
    APPROACHING,
    IMMINENT,
    EXECUTING,
    COMPLETED,
    PASSED,
    CANCELLED,
    SUPERSEDED,
}

/** Immutable selection of the next valid maneuver, derived from authoritative route progress. */
data class NavigationManeuver(
    val maneuverId: String,
    val stepIndex: Int,
    val instruction: String,
    val type: ManeuverType,
    val modifier: ManeuverModifier,
    val roadName: String? = null,
    val ref: String? = null,
    val exitNumber: Int? = null,
    val startOffsetMeters: Double,
    val endOffsetMeters: Double,
    val distanceMeters: Double,
    val lifecycle: ManeuverLifecycle,
)

/** Generic road event descriptor exposed in the authoritative navigation snapshot. */
data class NavigationRoadEvent(
    val id: String,
    val category: String,
    val startOffsetMeters: Double,
    val endOffsetMeters: Double? = null,
    val severityRank: Int = 0,
    val confidence: Double = 1.0,
    val label: String? = null,
)

data class RouteEventSnapshot(
    val id: String,
    val category: String,
    val startOffsetMeters: Double,
    val endOffsetMeters: Double? = null,
    val distanceAheadMeters: Double,
    val severityRank: Int = 0,
    val confidence: Double = 1.0,
    val label: String? = null,
)

data class ManeuverLifecycleEntry(
    val maneuverId: String,
    val stepIndex: Int,
    val lifecycle: ManeuverLifecycle,
)

enum class ManeuverInvalidation { ROUTE_REPLACED, NAVIGATION_CANCELLED }

/**
 * Authoritative, immutable navigation snapshot. Every downstream decision (UI, Android Auto,
 * copilot scheduling and speech validation) refers to one snapshot version rather than
 * independently recalculating position, progress or maneuvers.
 */
data class NavigationSnapshot(
    val version: Long,
    val sessionId: String,
    val routeGeneration: Long,
    val routeId: String,
    val state: NavigationState,
    val gpsTimestampMillis: Long,
    val rawPosition: GeoPoint?,
    val filteredPosition: GeoPoint?,
    val gpsAccuracyMeters: Double?,
    val speedMps: Double,
    val speedConfidence: Double,
    val headingDegrees: Double?,
    val filteredHeadingDegrees: Double?,
    val matchedPosition: GeoPoint?,
    val matchedSegmentIndex: Int?,
    val distanceAlongRouteMeters: Double,
    val remainingRouteDistanceMeters: Double,
    val lateralDistanceMeters: Double?,
    val routeMatchConfidence: Double,
    val gpsConfidence: Double,
    val currentRoadName: String?,
    val nextManeuver: NavigationManeuver?,
    val distanceToNextManeuverMeters: Double?,
    val routeDirectionDegrees: Double?,
    val upcomingEvents: List<RouteEventSnapshot> = emptyList(),
    val offRouteStreak: Int = 0,
    val deadReckoned: Boolean = false,
    val arrived: Boolean = false,
    val routeDistanceMeters: Double = 0.0,
    val gpsRejectionReason: GpsRejectionReason? = null,
    val maneuverLifecycles: List<ManeuverLifecycleEntry> = emptyList(),
    val competingRoadId: String? = null,
)

/**
 * Deterministic navigation state machine. Transitions are validated against an explicit table and
 * reject stale session/generation results and events older than the last accepted transition.
 */
class NavigationStateMachine(
    val sessionId: String,
    val routeGeneration: Long,
    initialState: NavigationState = NavigationState.IDLE,
) {
    var state: NavigationState = initialState
        private set
    var version: Long = 0L
        private set
    var lastTransitionTimestampMillis: Long = Long.MIN_VALUE
        private set
    var lastReason: String? = null
        private set

    fun tryTransition(
        to: NavigationState,
        timestampMillis: Long,
        reason: String,
        sessionId: String = this.sessionId,
        routeGeneration: Long = this.routeGeneration,
    ): Boolean {
        if (sessionId != this.sessionId || routeGeneration != this.routeGeneration) return false
        if (timestampMillis < lastTransitionTimestampMillis) return false
        if (to == state) return false
        if (!isAllowed(state, to)) return false
        state = to
        version++
        lastTransitionTimestampMillis = timestampMillis
        lastReason = reason
        return true
    }

    /** Transitions that are allowed by the navigation state machine. */
    fun isAllowed(from: NavigationState, to: NavigationState): Boolean {
        if (to == NavigationState.STOPPED) return from != NavigationState.STOPPED
        return when (from) {
            NavigationState.IDLE -> to == NavigationState.INITIALIZING
            NavigationState.INITIALIZING -> to in setOf(
                NavigationState.WAITING_FOR_GPS, NavigationState.NAVIGATING,
                NavigationState.GPS_DEGRADED, NavigationState.RECOVERING,
            )
            NavigationState.WAITING_FOR_GPS -> to in setOf(NavigationState.NAVIGATING, NavigationState.GPS_DEGRADED)
            NavigationState.NAVIGATING -> to in setOf(
                NavigationState.GPS_DEGRADED, NavigationState.OFF_ROUTE, NavigationState.ARRIVED,
            )
            NavigationState.GPS_DEGRADED -> to in setOf(
                NavigationState.NAVIGATING, NavigationState.OFF_ROUTE, NavigationState.ARRIVED,
            )
            NavigationState.OFF_ROUTE -> to in setOf(
                NavigationState.REROUTING, NavigationState.NAVIGATING, NavigationState.GPS_DEGRADED,
            )
            NavigationState.REROUTING -> to in setOf(
                NavigationState.RECOVERING, NavigationState.OFF_ROUTE, NavigationState.NAVIGATING,
                NavigationState.GPS_DEGRADED, NavigationState.ARRIVED,
            )
            NavigationState.RECOVERING -> to in setOf(
                NavigationState.NAVIGATING, NavigationState.GPS_DEGRADED, NavigationState.OFF_ROUTE,
                NavigationState.ARRIVED,
            )
            NavigationState.ARRIVED -> false
            NavigationState.STOPPED -> false
        }
    }
}

/**
 * Authority over session identity, route generation and asynchronous rerouting results. Any result
 * carries the token under which it was started; only a token that is still current can be applied.
 */
class SessionRouteAuthority {
    data class ResultToken(
        val sessionId: String,
        val routeGeneration: Long,
        val routeId: String,
        val rerouteRequestId: Long,
    )

    var sessionId: String = ""
        private set
    var generation: Long = 0L
        private set
    var routeId: String? = null
        private set
    var active: Boolean = false
        private set
    var rerouteRequestId: Long = 0L
        private set

    fun beginSession(newSessionId: String, initialRouteId: String): Long {
        sessionId = newSessionId
        generation += 1
        routeId = initialRouteId
        active = true
        rerouteRequestId += 1
        return generation
    }

    fun installRoute(newRouteId: String): Long {
        require(active) { "Cannot install a route without an active session" }
        generation += 1
        routeId = newRouteId
        rerouteRequestId += 1
        return generation
    }

    fun beginReroute(): ResultToken? {
        if (!active) return null
        val currentRouteId = routeId ?: return null
        rerouteRequestId += 1
        return ResultToken(sessionId, generation, currentRouteId, rerouteRequestId)
    }

    fun isCurrent(token: ResultToken): Boolean =
        active && token.sessionId == sessionId && token.routeGeneration == generation &&
            token.routeId == routeId && token.rerouteRequestId == rerouteRequestId

    fun endSession() {
        active = false
        rerouteRequestId += 1
        routeId = null
    }

    fun currentToken(): ResultToken? {
        if (!active) return null
        return ResultToken(sessionId, generation, routeId ?: "", rerouteRequestId)
    }
}

/** Selects the next valid maneuver and its lifecycle from authoritative route progress. */
object ManeuverSelector {
    fun select(
        steps: List<RouteStep>,
        totalMeters: Double,
        progressMeters: Double,
        speedMps: Double,
        routeGeneration: Long = 0L,
    ): NavigationManeuver? {
        if (steps.isEmpty()) return null
        val progress = progressMeters.coerceIn(0.0, max(0.0, totalMeters))
        val next = steps.filter { step ->
            if (step.maneuverType == ManeuverType.DEPART) return@filter false
            val target = targetOffset(step, totalMeters)
            target > progress + 0.01
        }.minWithOrNull(compareBy<RouteStep>({ targetOffset(it, totalMeters) }, { it.index })) ?: return null
        val target = targetOffset(next, totalMeters)
        val distance = (target - progress).coerceAtLeast(0.0)
        val lifecycle = lifecycleFor(distance, speedMps)
        return NavigationManeuver(
            maneuverId = maneuverId(next, routeGeneration),
            stepIndex = next.index,
            instruction = next.instruction,
            type = next.maneuverType,
            modifier = next.modifier,
            roadName = next.roadName,
            ref = next.ref,
            exitNumber = next.exitNumber,
            startOffsetMeters = next.startOffsetMeters.coerceIn(0.0, totalMeters),
            endOffsetMeters = next.endOffsetMeters.coerceIn(0.0, totalMeters),
            distanceMeters = distance,
            lifecycle = lifecycle,
        )
    }

    fun targetOffset(step: RouteStep, totalMeters: Double): Double = when (step.maneuverType) {
        ManeuverType.ARRIVE -> step.endOffsetMeters.coerceAtLeast(totalMeters - 0.5).coerceIn(0.0, max(totalMeters, step.endOffsetMeters))
        else -> step.startOffsetMeters
    }

    fun maneuverId(step: RouteStep, routeGeneration: Long): String =
        "g$routeGeneration:step${step.index}:${step.maneuverType}:${step.startOffsetMeters.roundToLong()}"

    fun lifecycleFor(distanceMeters: Double, speedMps: Double): ManeuverLifecycle {
        val speed = speedMps.coerceIn(0.0, 70.0)
        val imminentDistance = max(35.0, speed * 4.0).coerceAtMost(160.0)
        val approachingDistance = max(200.0, speed * 12.0).coerceAtMost(800.0)
        return when {
            distanceMeters <= 1.0 -> ManeuverLifecycle.EXECUTING
            distanceMeters <= imminentDistance -> ManeuverLifecycle.IMMINENT
            distanceMeters <= approachingDistance -> ManeuverLifecycle.APPROACHING
            else -> ManeuverLifecycle.UPCOMING
        }
    }
}

/**
 * Tracks the lifecycle of every maneuver in the active route generation. Maneuvers transition
 * through UPCOMING/APPROACHING/IMMINENT/EXECUTING and then COMPLETED or PASSED; route replacement
 * or cancellation marks still-pending maneuvers SUPERSEDED/CANCELLED.
 */
class ManeuverLifecycleTracker(
    private val steps: List<RouteStep>,
    private val totalMeters: Double,
    val routeGeneration: Long,
) {
    private val observedAhead = HashSet<String>()
    private val states = LinkedHashMap<String, ManeuverLifecycle>()
    private val ids = HashMap<Int, String>()

    init {
        for (step in steps) {
            if (step.maneuverType == ManeuverType.DEPART) continue
            val id = ManeuverSelector.maneuverId(step, routeGeneration)
            ids[step.index] = id
            states[id] = ManeuverLifecycle.UPCOMING
        }
    }

    fun update(progressMeters: Double, speedMps: Double): List<ManeuverLifecycleEntry> {
        val next = ManeuverSelector.select(steps, totalMeters, progressMeters, speedMps, routeGeneration)
        if (next != null) observedAhead.add(next.maneuverId)
        for (step in steps) {
            if (step.maneuverType == ManeuverType.DEPART) continue
            val id = ids[step.index] ?: continue
            val target = ManeuverSelector.targetOffset(step, totalMeters)
            states[id] = when {
                target <= progressMeters + 0.01 -> {
                    if (id in observedAhead) ManeuverLifecycle.COMPLETED else ManeuverLifecycle.PASSED
                }
                id == next?.maneuverId -> ManeuverSelector.lifecycleFor(target - progressMeters, speedMps)
                else -> ManeuverLifecycle.UPCOMING
            }
        }
        return states.map { (id, lifecycle) ->
            ManeuverLifecycleEntry(id, steps.first { ids[it.index] == id }.index, lifecycle)
        }
    }

    fun invalidate(reason: ManeuverInvalidation): List<ManeuverLifecycleEntry> {
        val replacement = when (reason) {
            ManeuverInvalidation.ROUTE_REPLACED -> ManeuverLifecycle.SUPERSEDED
            ManeuverInvalidation.NAVIGATION_CANCELLED -> ManeuverLifecycle.CANCELLED
        }
        for ((id, lifecycle) in states) {
            if (lifecycle != ManeuverLifecycle.COMPLETED && lifecycle != ManeuverLifecycle.PASSED) {
                states[id] = replacement
            }
        }
        return states.map { (id, lifecycle) ->
            ManeuverLifecycleEntry(id, steps.first { ids[it.index] == id }.index, lifecycle)
        }
    }

    fun currentStates(): List<ManeuverLifecycleEntry> = states.map { (id, lifecycle) ->
        ManeuverLifecycleEntry(id, steps.first { ids[it.index] == id }.index, lifecycle)
    }
}

/**
 * Production navigation pipeline: validated GPS/filter -> route-aware map matching -> route
 * progress and maneuver selection -> explicit state machine -> immutable versioned snapshot.
 */
class NavigationPipeline(
    val sessionId: String,
    val routeGeneration: Long,
    val routeId: String,
    geometry: List<GeoPoint>,
    steps: List<RouteStep>,
    events: List<NavigationRoadEvent> = emptyList(),
    initialProgressMeters: Double = 0.0,
    initialState: NavigationState = NavigationState.INITIALIZING,
    initialSpeedMps: Double = 0.0,
    roadAlternatives: List<RoadAlternative> = emptyList(),
) {
    private val tracker = RouteTracker(
        routeId, geometry, steps, initialProgressMeters = initialProgressMeters, roadAlternatives = roadAlternatives,
    )
    private val filter = GpsPositionFilter()
    private val events = events.sortedBy { it.startOffsetMeters }
    private val stateMachine = NavigationStateMachine(sessionId, routeGeneration, initialState)
    private var snapshotVersion = 0L
    private var rejectedStreak = 0
    private var lastSnapshot: NavigationSnapshot? = null
    private var lastAcceptedRawFix: LocationFix? = null
    private val geometry: List<GeoPoint> = geometry.toList()
    private val steps: List<RouteStep> = steps.toList()
    private val lifecycleTracker = ManeuverLifecycleTracker(this.steps, tracker.totalMeters, routeGeneration)
    private var maneuverLifecycles: List<ManeuverLifecycleEntry> = lifecycleTracker.update(initialProgressMeters, initialSpeedMps)

    val state: NavigationState get() = stateMachine.state
    val routeTotalMeters: Double get() = tracker.totalMeters
    val lastProgress: RouteProgress? get() = tracker.currentProgress()
    val lastAcceptedFix: LocationFix? get() = lastAcceptedRawFix
    val shouldRecalculate: Boolean get() = state == NavigationState.OFF_ROUTE || tracker.shouldRecalculate()
    val currentSnapshot: NavigationSnapshot? get() = lastSnapshot

    init {
        // Emit an initial snapshot so consumers always have a valid session/generation/state.
        lastSnapshot = buildSnapshot(
            progress = tracker.currentProgress(),
            filtered = null,
            acceptedFix = null,
            rejection = null,
            deadReckoned = false,
        )
    }

    fun markWaitingForGps(timestampMillis: Long): NavigationSnapshot {
        stateMachine.tryTransition(NavigationState.WAITING_FOR_GPS, timestampMillis, "waiting_for_gps")
        return buildSnapshot(
            progress = tracker.currentProgress(),
            filtered = filter.lastFiltered,
            acceptedFix = null,
            rejection = null,
            deadReckoned = false,
        ).also { lastSnapshot = it }
    }

    fun onFix(fix: LocationFix, referenceNowMillis: Long? = null): NavigationSnapshot {
        val filtered = filter.onFix(fix, referenceNowMillis)
        val timestamp = fix.timestampMillis
        if (!filtered.accepted) {
            rejectedStreak++
            if (rejectedStreak >= 2 && stateMachine.state == NavigationState.NAVIGATING) {
                stateMachine.tryTransition(NavigationState.GPS_DEGRADED, timestamp, "gps_rejected:${filtered.rejectionReason}")
            }
            return buildSnapshot(
                progress = tracker.currentProgress(),
                filtered = filtered,
                acceptedFix = null,
                rejection = filtered.rejectionReason,
                deadReckoned = false,
            ).also { lastSnapshot = it }
        }
        rejectedStreak = 0
        lastAcceptedRawFix = fix
        val filteredPoint = filtered.filteredPoint ?: fix.point
        val filteredFix = fix.copy(
            latitude = filteredPoint.latitude,
            longitude = filteredPoint.longitude,
            speedMps = filtered.speedMps,
            bearingDegrees = filtered.filteredHeadingDegrees,
            accuracyMeters = filtered.accuracyMeters,
        )
        val progress = tracker.onFix(filteredFix)
        val effectiveGpsConfidence = filtered.gpsConfidence
        val matchConfidence = progress.confidence
        maneuverLifecycles = lifecycleTracker.update(progress.progressMeters, filtered.speedMps)
        val arrived = progress.arrived || progress.distanceRemainingMeters <= 25.0
        val timestampForTransition = timestamp
        if (stateMachine.state == NavigationState.REROUTING) {
            // The rerouting transaction owns the state until it installs a new route or fails;
            // periodic fixes during recalculation must not revert the transaction state.
        } else when {
            arrived -> {
                stateMachine.tryTransition(NavigationState.ARRIVED, timestampForTransition, "arrived")
            }
            progress.status == MatchStatus.OFF_ROUTE -> {
                stateMachine.tryTransition(NavigationState.OFF_ROUTE, timestampForTransition, "off_route")
            }
            progress.status == MatchStatus.DEGRADED || effectiveGpsConfidence < 0.35 || matchConfidence < 0.35 -> {
                if (stateMachine.state == NavigationState.INITIALIZING || stateMachine.state == NavigationState.WAITING_FOR_GPS ||
                    stateMachine.state == NavigationState.RECOVERING || stateMachine.state == NavigationState.NAVIGATING ||
                    stateMachine.state == NavigationState.GPS_DEGRADED
                ) {
                    stateMachine.tryTransition(NavigationState.GPS_DEGRADED, timestampForTransition, "degraded")
                }
            }
            else -> {
                if (stateMachine.state in setOf(
                        NavigationState.INITIALIZING, NavigationState.WAITING_FOR_GPS,
                        NavigationState.RECOVERING, NavigationState.GPS_DEGRADED, NavigationState.OFF_ROUTE,
                    ) && effectiveGpsConfidence >= 0.4 && matchConfidence >= 0.45
                ) {
                    stateMachine.tryTransition(NavigationState.NAVIGATING, timestampForTransition, "on_route")
                } else if (stateMachine.state == NavigationState.INITIALIZING || stateMachine.state == NavigationState.WAITING_FOR_GPS) {
                    // First fix always establishes an initial navigation state even if confidence is still recovering.
                    stateMachine.tryTransition(
                        if (effectiveGpsConfidence >= 0.4 && matchConfidence >= 0.45) NavigationState.NAVIGATING else NavigationState.GPS_DEGRADED,
                        timestampForTransition, "initial_fix",
                    )
                }
            }
        }
        return buildSnapshot(
            progress = progress,
            filtered = filtered,
            acceptedFix = fix,
            rejection = null,
            deadReckoned = false,
        ).also { lastSnapshot = it }
    }

    fun onGpsLost(timestampMillis: Long): NavigationSnapshot {
        val progress = tracker.onGpsLost(timestampMillis)
        maneuverLifecycles = lifecycleTracker.update(progress.progressMeters, progress.speedMps)
        if (stateMachine.state != NavigationState.ARRIVED && stateMachine.state != NavigationState.REROUTING) {
            stateMachine.tryTransition(NavigationState.GPS_DEGRADED, timestampMillis, "gps_lost")
        }
        return buildSnapshot(
            progress = progress,
            filtered = filter.lastFiltered,
            acceptedFix = null,
            rejection = null,
            deadReckoned = true,
            gpsConfidenceOverride = minOf(filter.lastFiltered?.gpsConfidence ?: 0.0, progress.gpsConfidence),
        ).also { lastSnapshot = it }
    }

    fun beginRerouting(timestampMillis: Long): NavigationSnapshot {
        stateMachine.tryTransition(NavigationState.REROUTING, timestampMillis, "rerouting")
        return buildSnapshot(
            progress = tracker.currentProgress(),
            filtered = filter.lastFiltered,
            acceptedFix = null,
            rejection = null,
            deadReckoned = false,
        ).also { lastSnapshot = it }
    }

    fun failRerouting(timestampMillis: Long): NavigationSnapshot {
        stateMachine.tryTransition(NavigationState.OFF_ROUTE, timestampMillis, "reroute_failed")
        return buildSnapshot(
            progress = tracker.currentProgress(),
            filtered = filter.lastFiltered,
            acceptedFix = null,
            rejection = null,
            deadReckoned = false,
        ).also { lastSnapshot = it }
    }

    fun recoverToRoute(timestampMillis: Long): NavigationSnapshot {
        if (stateMachine.state == NavigationState.REROUTING) {
            stateMachine.tryTransition(NavigationState.RECOVERING, timestampMillis, "returned_to_route")
        }
        return buildSnapshot(
            progress = tracker.currentProgress(),
            filtered = filter.lastFiltered,
            acceptedFix = null,
            rejection = null,
            deadReckoned = false,
        ).also { lastSnapshot = it }
    }

    fun stop(timestampMillis: Long): NavigationSnapshot {
        maneuverLifecycles = lifecycleTracker.invalidate(ManeuverInvalidation.NAVIGATION_CANCELLED)
        stateMachine.tryTransition(NavigationState.STOPPED, timestampMillis, "stopped")
        return buildSnapshot(
            progress = tracker.currentProgress(),
            filtered = filter.lastFiltered,
            acceptedFix = null,
            rejection = null,
            deadReckoned = false,
        ).also { lastSnapshot = it }
    }

    private fun buildSnapshot(
        progress: RouteProgress?,
        filtered: FilteredLocation?,
        acceptedFix: LocationFix?,
        rejection: GpsRejectionReason?,
        deadReckoned: Boolean,
        gpsConfidenceOverride: Double? = null,
    ): NavigationSnapshot {
        snapshotVersion++
        val total = tracker.totalMeters
        val progressMeters: Double
        val remaining: Double
        val currentRoad: String?
        val trackerStatus: MatchStatus
        val matchConfidence: Double
        val lateral: Double?
        val matchedPoint: GeoPoint?
        val matchedSegment: Int?
        val offRouteStreak: Int
        val arrived: Boolean
        if (progress != null) {
            progressMeters = progress.progressMeters.coerceIn(0.0, total)
            remaining = (total - progressMeters).coerceAtLeast(0.0)
            currentRoad = progress.currentRoadName
            trackerStatus = progress.status
            matchConfidence = progress.confidence
            lateral = progress.lateralMeters
            matchedPoint = progress.matchedPoint
            matchedSegment = progress.matchedSegmentIndex
            offRouteStreak = progress.offRouteStreak
            arrived = progress.arrived || (total > 0.0 && remaining <= 25.0)
        } else {
            progressMeters = 0.0
            remaining = total
            currentRoad = null
            trackerStatus = MatchStatus.DEGRADED
            matchConfidence = 0.0
            lateral = null
            matchedPoint = geometry.firstOrNull()
            matchedSegment = null
            offRouteStreak = 0
            arrived = false
        }
        val gpsConfidence = (gpsConfidenceOverride ?: filtered?.gpsConfidence) ?: 0.0
        val effectiveMatchConfidence = if (filtered?.accepted == true) matchConfidence else minOf(matchConfidence, 0.25)
        val speed = filtered?.speedMps ?: 0.0
        val rawPosition = acceptedFix?.point ?: filtered?.rawFix?.takeIf { filtered.accepted }?.point ?: lastSnapshot?.rawPosition
        val filteredPosition = filtered?.filteredPoint ?: lastSnapshot?.filteredPosition
        val headingRaw = filtered?.rawHeadingDegrees ?: acceptedFix?.bearingDegrees
        val headingFiltered = filtered?.filteredHeadingDegrees ?: lastSnapshot?.filteredHeadingDegrees
        val stateNow = stateMachine.state
        val suppressGuidance = arrived || stateNow in setOf(
            NavigationState.IDLE, NavigationState.INITIALIZING, NavigationState.WAITING_FOR_GPS,
            NavigationState.OFF_ROUTE, NavigationState.REROUTING, NavigationState.STOPPED,
        ) || (stateNow == NavigationState.GPS_DEGRADED && (effectiveMatchConfidence < 0.35 || gpsConfidence < 0.25))
        val maneuver = if (suppressGuidance) null else ManeuverSelector.select(
            steps = steps,
            totalMeters = total,
            progressMeters = progressMeters,
            speedMps = speed,
            routeGeneration = routeGeneration,
        )
        val routeDirection = if (geometry.size >= 2) runCatching { Polyline.headingAt(geometry, progressMeters) }.getOrNull() else null
        val upcoming = events.mapNotNull { event ->
            val end = event.endOffsetMeters ?: event.startOffsetMeters
            if (end < progressMeters - 0.5) return@mapNotNull null
            val distance = (event.startOffsetMeters - progressMeters).coerceAtLeast(0.0)
            if (distance > EVENT_HORIZON_METERS) return@mapNotNull null
            RouteEventSnapshot(
                id = event.id, category = event.category, startOffsetMeters = event.startOffsetMeters,
                endOffsetMeters = event.endOffsetMeters, distanceAheadMeters = distance,
                severityRank = event.severityRank, confidence = event.confidence, label = event.label,
            )
        }.sortedBy { it.distanceAheadMeters }.take(8)
        return NavigationSnapshot(
            version = snapshotVersion,
            sessionId = sessionId,
            routeGeneration = routeGeneration,
            routeId = routeId,
            state = stateMachine.state,
            gpsTimestampMillis = filtered?.takeIf { it.accepted }?.timestampMillis ?: lastSnapshot?.gpsTimestampMillis ?: 0L,
            rawPosition = rawPosition,
            filteredPosition = filteredPosition,
            gpsAccuracyMeters = filtered?.takeIf { it.accepted }?.accuracyMeters ?: lastSnapshot?.gpsAccuracyMeters,
            speedMps = speed,
            speedConfidence = filtered?.speedConfidence ?: 0.0,
            headingDegrees = headingRaw,
            filteredHeadingDegrees = headingFiltered,
            matchedPosition = matchedPoint,
            matchedSegmentIndex = matchedSegment,
            distanceAlongRouteMeters = progressMeters,
            remainingRouteDistanceMeters = remaining,
            lateralDistanceMeters = lateral,
            routeMatchConfidence = effectiveMatchConfidence,
            gpsConfidence = gpsConfidence,
            currentRoadName = currentRoad,
            nextManeuver = maneuver,
            distanceToNextManeuverMeters = maneuver?.distanceMeters,
            routeDirectionDegrees = routeDirection,
            upcomingEvents = upcoming,
            offRouteStreak = offRouteStreak,
            deadReckoned = deadReckoned,
            arrived = arrived,
            routeDistanceMeters = total,
            gpsRejectionReason = rejection,
            maneuverLifecycles = maneuverLifecycles,
            competingRoadId = progress?.competingRoadId,
        )
    }

    companion object {
        const val EVENT_HORIZON_METERS = 2_500.0
    }
}
