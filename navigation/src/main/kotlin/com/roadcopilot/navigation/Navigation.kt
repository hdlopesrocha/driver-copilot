package com.roadcopilot.navigation

import com.roadcopilot.geo.BoundingBox
import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.LocationFix
import com.roadcopilot.geo.Polyline
import com.roadcopilot.geo.SpatialGridIndex
import com.roadcopilot.routing.ManeuverType
import com.roadcopilot.routing.RouteStep
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

enum class MatchStatus { ON_ROUTE, DEGRADED, OFF_ROUTE }

/** Optional nearby non-route road geometry (from the OSM corridor) used for parallel-road discrimination. */
data class RoadAlternative(
    val id: String,
    val points: List<GeoPoint>,
)

data class MapMatchResult(
    val status: MatchStatus,
    val snappedPoint: GeoPoint,
    val alongMeters: Double,
    val progressMeters: Double,
    val lateralMeters: Double,
    val confidence: Double,
    val headingDeltaDegrees: Double?,
    val offRouteStreak: Int,
    val deadReckoned: Boolean = false,
    val timestampMillis: Long,
    val accepted: Boolean = true,
    val rejectionReason: GpsRejectionReason? = null,
    val gpsConfidence: Double = confidence,
    val speedMps: Double = 0.0,
    val headingDegrees: Double? = null,
    val matchedSegmentIndex: Int? = null,
    val competingRoadId: String? = null,
)

/**
 * Confidence-based, route-aware map matcher. It tracks the vehicle along the active route polyline:
 *  - rejects invalid, out-of-order, duplicate and physically implausible fixes before they update progress;
 *  - estimates movement from consecutive positions when reported speed is missing or zero;
 *  - restricts candidates to a continuity window around the previous progress, combining lateral
 *    distance relative to GPS accuracy, heading agreement and plausible progression;
 *  - uses noise-aware backward hysteresis (no arbitrary jumps or GPS-jitter regressions while still
 *    allowing sustained reverse/backward recovery) and template-like topology continuity via the
 *    monotonic window;
 *  - confirms off-route only after three consecutive moving fixes far from the route.
 */
class MapMatcher(
    routeGeometry: List<GeoPoint>,
    startProgressMeters: Double? = null,
    roadAlternatives: List<RoadAlternative> = emptyList(),
) {
    private data class AlternativeGeometry(
        val id: String,
        val points: List<GeoPoint>,
        val cumulative: DoubleArray,
    )

    private val geometry = routeGeometry.toList()
    private val cumulative = Polyline.cumulativeDistances(geometry)
    val totalMeters: Double = if (cumulative.isEmpty()) 0.0 else cumulative.last()
    private val alternativeGrid: SpatialGridIndex<AlternativeGeometry>? = roadAlternatives
        .filter { it.points.size >= 2 }
        .takeIf { it.isNotEmpty() }
        ?.let { list ->
            val grid = SpatialGridIndex<AlternativeGeometry>(cellDegrees = 0.002)
            list.forEach { alt ->
                val geometryAlternative = AlternativeGeometry(alt.id, alt.points.toList(), Polyline.cumulativeDistances(alt.points))
                grid.insert(geometryAlternative, BoundingBox.of(geometryAlternative.points))
            }
            grid
        }
    private var alternativeStreak = 0

    private var lastProgress = 0.0
    private var lastTimestamp: Long? = null
    private var lastFixPoint: GeoPoint? = null
    private var lastSpeedMps = 0.0
    private var lastConfidence = 1.0
    private var offRouteStreak = 0
    private var hasFix = false
    private var lastResult: MapMatchResult? = null
    private var backwardEvidence = 0
    private var lastHeading: Double? = null

    init {
        if (startProgressMeters != null && startProgressMeters > 0.0) {
            lastProgress = startProgressMeters.coerceIn(0.0, totalMeters)
            hasFix = true
        }
    }

    val offRouteCount: Int get() = offRouteStreak

    fun reset(progressMeters: Double = 0.0) {
        lastProgress = progressMeters.coerceIn(0.0, totalMeters)
        lastTimestamp = null; lastFixPoint = null; lastSpeedMps = 0.0; lastConfidence = 1.0; offRouteStreak = 0; hasFix = false; lastResult = null
        backwardEvidence = 0; lastHeading = null; alternativeStreak = 0
    }

    fun onFix(fix: LocationFix): MapMatchResult {
        require(geometry.size >= 2) { "Map matching requires a route geometry with at least two points" }
        if (!fix.latitude.isFinite() || !fix.longitude.isFinite() || fix.latitude !in -90.0..90.0 || fix.longitude !in -180.0..180.0) {
            return rejected(fix, GpsRejectionReason.INVALID_COORDINATES)
        }
        if (fix.timestampMillis <= 0L) return rejected(fix, GpsRejectionReason.INVALID_TIMESTAMP)
        val prevTs = lastTimestamp
        if (prevTs != null && fix.timestampMillis <= prevTs) {
            return rejected(fix, GpsRejectionReason.OUT_OF_ORDER_OR_DUPLICATE)
        }
        val rawAccuracy = fix.accuracyMeters?.takeIf { it.isFinite() && it > 0.0 }
        if (rawAccuracy != null && rawAccuracy > 250.0) return rejected(fix, GpsRejectionReason.POOR_ACCURACY)
        val accuracy = (rawAccuracy ?: 15.0).coerceIn(2.0, 200.0)
        val rawPoint = GeoPoint(fix.latitude, fix.longitude)
        val dtTotal = if (prevTs != null) ((fix.timestampMillis - prevTs) / 1000.0).coerceAtLeast(0.0) else 0.0
        val dtSeconds = dtTotal.coerceAtMost(10.0)

        val previousPoint = lastFixPoint
        val displacement = if (previousPoint != null) GeoMath.haversineMeters(previousPoint, rawPoint) else null
        // Reject physically impossible jumps (e.g. a 400 m teleport within one second) without
        // letting them update progress. Large lateral errors (off-route evidence) are still
        // accepted within the plausible maximum speed envelope.
        if (previousPoint != null && dtTotal > 0.0) {
            val jumpLimit = MAX_PLAUSIBLE_SPEED_MPS * dtTotal + accuracy * 3.0 + 10.0
            if (displacement!! > jumpLimit) {
                return rejected(fix, GpsRejectionReason.IMPLAUSIBLE_JUMP)
            }
        }

        val fixBearing = fix.bearingDegrees?.takeIf { it.isFinite() }?.let { ((it % 360.0) + 360.0) % 360.0 }
        val reportedSpeed = fix.speedMps?.takeIf { it.isFinite() && it >= 0.0 && it <= MAX_PLAUSIBLE_SPEED_MPS } ?: 0.0
        val positionSpeed = if (previousPoint != null && dtTotal > 0.0) {
            (displacement!! / dtTotal).coerceIn(0.0, MAX_PLAUSIBLE_SPEED_MPS)
        } else null
        val noiseMove = max(3.0, accuracy * 1.2)
        val observedSpeed = positionSpeed?.takeIf { displacement != null && displacement > noiseMove && dtTotal > 0.0 }
        // Speed estimation: reported speed is used when present, but a zero/missing reported speed
        // never freezes qualitative movement when valid positions show physical displacement.
        val speed = when {
            reportedSpeed > 0.5 -> reportedSpeed
            observedSpeed != null && observedSpeed > 0.3 -> observedSpeed
            else -> 0.0
        }
        val expectedMove = speed * dtSeconds
        val windowMin = if (hasFix) (lastProgress - max(20.0, min(120.0, expectedMove + accuracy * 2.0))).coerceAtLeast(0.0) else 0.0
        val windowMax = if (hasFix) (lastProgress + expectedMove + accuracy * 2.0 + 25.0).coerceAtMost(totalMeters) else totalMeters
        val nearest = Polyline.nearestPointInWindow(geometry, rawPoint, windowMin, windowMax, cumulative)
        if (nearest == null) {
            return MapMatchResult(
                MatchStatus.DEGRADED, geometry.first(), 0.0, lastProgress, Double.MAX_VALUE, 0.0, null,
                offRouteStreak, timestampMillis = fix.timestampMillis, gpsConfidence = 0.0,
            )
        }
        val nearestAlong = nearest.alongMeters

        var bestAlong = nearestAlong
        var bestCost = Double.MAX_VALUE
        var bestLateral = nearest.lateralDistanceMeters
        var bestHeadingDelta: Double? = null
        val span = (accuracy + 20.0).coerceAtMost((windowMax - windowMin).coerceAtLeast(1.0))
        val step = 5.0
        var along = (nearestAlong - span).coerceAtLeast(windowMin)
        val end = (nearestAlong + span).coerceAtMost(windowMax)
        fun evaluate(a: Double): Triple<Double, Double, Double?> {
            val candidatePoint = Polyline.pointAt(geometry, a, cumulative)
            val lateral = GeoMath.haversineMeters(rawPoint, candidatePoint)
            var headingDelta: Double? = null
            var headingPenalty = 0.0
            if (fixBearing != null && speed > 2.0) {
                val routeHeading = Polyline.headingAt(geometry, a, cumulative)
                val delta = abs(GeoMath.headingDeltaDegrees(routeHeading, fixBearing))
                headingDelta = delta
                headingPenalty = (delta / 90.0).let { it * it } * 1.5
                // Opposite carriageway/direction is strongly down-weighted.
                if (delta > 100.0) headingPenalty += 2.0
            }
            val lateralPenalty = 0.5 * (lateral / accuracy).let { it * it }
            val continuityPenalty = if (hasFix && dtSeconds > 0.0) {
                val moved = a - lastProgress
                val sigma = accuracy + 10.0
                0.5 * ((moved - expectedMove) / sigma).let { it * it }
            } else 0.0
            return Triple(lateralPenalty + headingPenalty + continuityPenalty, lateral, headingDelta)
        }
        while (along <= end + 1e-6) {
            val (cost, lateral, headingDelta) = evaluate(along)
            if (cost < bestCost) {
                bestCost = cost; bestAlong = along; bestLateral = lateral; bestHeadingDelta = headingDelta
            }
            along += step
        }
        var refined = bestAlong
        var bestRefinedCost = bestCost
        for (delta in listOf(-3.0, -1.5, -0.5, 0.5, 1.5, 3.0)) {
            val a = (bestAlong + delta).coerceIn(windowMin, windowMax)
            val (cost, lateral, headingDelta) = evaluate(a)
            if (cost < bestRefinedCost) {
                bestRefinedCost = cost; refined = a; bestLateral = lateral; bestHeadingDelta = headingDelta
            }
        }
        bestAlong = refined
        val bestPoint = Polyline.pointAt(geometry, bestAlong, cumulative)
        val routeHeading = Polyline.headingAt(geometry, bestAlong, cumulative)
        val finalHeadingDelta = if (fixBearing != null) abs(GeoMath.headingDeltaDegrees(routeHeading, fixBearing)) else null

        val lateralScore = (1.0 - bestLateral / (accuracy * 2.0 + 10.0)).coerceIn(0.0, 1.0)
        val headingScore = if (finalHeadingDelta != null && speed > 2.0) (1.0 - finalHeadingDelta / 90.0).coerceIn(0.0, 1.0) else 0.65
        val continuityScore = if (hasFix && dtSeconds > 0.0) {
            (1.0 - abs((bestAlong - lastProgress) - expectedMove) / (accuracy + 30.0)).coerceIn(0.0, 1.0)
        } else 0.8
        var confidence = (0.55 * lateralScore + 0.25 * headingScore + 0.20 * continuityScore).coerceIn(0.0, 1.0)
        val accuracyScore = (1.0 - ((accuracy - 2.0) / 120.0).coerceIn(0.0, 0.85)).coerceIn(0.05, 1.0)
        val gpsConfidence = (confidence * 0.65 + accuracyScore * 0.35).coerceIn(0.0, 1.0)

        // Off-route hysteresis. Progress is frozen until the vehicle returns or three consecutive
        // moving fixes confirm a deviation. A clear direction mismatch (e.g. travelling the wrong
        // way on a parallel carriageway) is deviation evidence even when lateral distance is not
        // enormous, while still requiring temporal confirmation.
        val offThreshold = max(30.0, 2.5 * accuracy)
        val moving = speed > 2.0 || (positionSpeed ?: 0.0) > 2.0 || (hasFix && abs(bestAlong - lastProgress) > 15.0)
        val directionMismatch = finalHeadingDelta != null && speed > 2.0 && finalHeadingDelta > 115.0 &&
            bestLateral > max(8.0, accuracy * 0.8)
        // Parallel-road discrimination: when a nearby non-route OSM geometry is clearly closer and
        // aligned with the direction of travel, do not keep advancing route progress as if the
        // vehicle were on the active route. Temporal confirmation is still required.
        val competingRoad = if (moving && alternativeGrid != null) {
            findCompetingRoad(rawPoint, fixBearing, bestLateral, accuracy)
        } else null
        if (competingRoad != null) alternativeStreak++ else alternativeStreak = 0
        if (directionMismatch || competingRoad != null) confidence = min(confidence, 0.30)
        val farOff = (bestLateral > offThreshold || directionMismatch || competingRoad != null) && moving
        if (farOff) offRouteStreak++ else if (bestLateral <= offThreshold && !directionMismatch) offRouteStreak = 0

        var progress: Double
        var status: MatchStatus
        when {
            offRouteStreak >= 3 || alternativeStreak >= 3 -> {
                status = MatchStatus.OFF_ROUTE
                progress = lastProgress
                confidence = min(confidence, 0.25)
            }
            farOff || competingRoad != null -> {
                status = MatchStatus.DEGRADED
                progress = lastProgress
                confidence = min(confidence, 0.30)
            }
            else -> {
                progress = if (directionMismatch) lastProgress else resolveProgress(bestAlong, bestPoint, routeHeading, fixBearing, speed, accuracy)
                status = if (confidence < 0.35 || directionMismatch) MatchStatus.DEGRADED else MatchStatus.ON_ROUTE
            }
        }
        progress = progress.coerceIn(0.0, totalMeters)

        lastTimestamp = fix.timestampMillis
        lastFixPoint = rawPoint
        lastSpeedMps = if (speed > 0.0) speed else (if (dtTotal > 5.0) 0.0 else lastSpeedMps)
        if (fixBearing != null && speed > 2.0) lastHeading = fixBearing
        if (!farOff) {
            lastProgress = progress
            lastConfidence = confidence
        }
        hasFix = true
        val matchedSegment = segmentIndexAt(bestAlong)
        val result = MapMatchResult(
            status = status, snappedPoint = bestPoint, alongMeters = bestAlong, progressMeters = progress,
            lateralMeters = bestLateral, confidence = confidence, headingDeltaDegrees = finalHeadingDelta,
            offRouteStreak = offRouteStreak, timestampMillis = fix.timestampMillis,
            gpsConfidence = gpsConfidence, speedMps = speed, headingDegrees = fixBearing,
            matchedSegmentIndex = matchedSegment, competingRoadId = competingRoad,
        )
        lastResult = result
        return result
    }

    private fun findCompetingRoad(
        rawPoint: GeoPoint,
        heading: Double?,
        routeLateral: Double,
        accuracy: Double,
    ): String? {
        val grid = alternativeGrid ?: return null
        val searchRadius = max(35.0, accuracy * 4.0)
        val box = BoundingBox.around(rawPoint, searchRadius)
        var bestId: String? = null
        var bestLateral = Double.MAX_VALUE
        for (alt in grid.query(box)) {
            val projection = Polyline.nearestPoint(alt.points, rawPoint, alt.cumulative) ?: continue
            if (projection.lateralDistanceMeters > max(25.0, accuracy * 2.5)) continue
            if (heading != null) {
                val altHeading = Polyline.headingAt(alt.points, projection.alongMeters, alt.cumulative)
                val delta = abs(GeoMath.headingDeltaDegrees(altHeading, heading))
                val undirectedDelta = min(delta, 180.0 - delta)
                if (undirectedDelta > 55.0) continue
            }
            if (projection.lateralDistanceMeters < bestLateral) {
                bestLateral = projection.lateralDistanceMeters
                bestId = alt.id
            }
        }
        if (bestId == null) return null
        val margin = max(12.0, accuracy * 1.5)
        return if (bestLateral + margin < routeLateral) bestId else null
    }

    private fun resolveProgress(
        candidateAlong: Double,
        candidatePoint: GeoPoint,
        routeHeading: Double,
        fixBearing: Double?,
        speed: Double,
        accuracy: Double,
    ): Double {
        if (!hasFix) return candidateAlong
        val deadband = max(2.0, accuracy * 0.6)
        if (candidateAlong >= lastProgress) {
            backwardEvidence = 0
            return candidateAlong
        }
        val backward = lastProgress - candidateAlong
        if (backward <= deadband) return lastProgress
        // Sustained backward motion or a clear reverse heading is required before reducing progress;
        // this preserves legitimate reversing/U-turns while preventing GPS noise from walking back.
        val reverseEvidence = fixBearing != null &&
            abs(GeoMath.headingDeltaDegrees(routeHeading, fixBearing)) > 110.0 && speed > 1.0
        backwardEvidence = if (reverseEvidence || backward > max(15.0, accuracy * 2.0)) backwardEvidence + 1 else 0
        return if (reverseEvidence || backwardEvidence >= 2) {
            backwardEvidence = 0
            candidateAlong
        } else {
            lastProgress
        }
    }

    private fun rejected(fix: LocationFix, reason: GpsRejectionReason): MapMatchResult {
        val point = lastResult?.snappedPoint ?: geometry.first()
        return MapMatchResult(
            status = MatchStatus.DEGRADED,
            snappedPoint = point,
            alongMeters = lastProgress,
            progressMeters = lastProgress,
            lateralMeters = lastResult?.lateralMeters ?: Double.MAX_VALUE,
            confidence = min(lastResult?.confidence ?: 0.0, 0.2),
            headingDeltaDegrees = lastResult?.headingDeltaDegrees,
            offRouteStreak = offRouteStreak,
            timestampMillis = fix.timestampMillis,
            accepted = false,
            rejectionReason = reason,
            gpsConfidence = 0.0,
            speedMps = lastSpeedMps,
            matchedSegmentIndex = lastResult?.matchedSegmentIndex,
        )
    }

    private fun segmentIndexAt(along: Double): Int {
        if (geometry.size < 2) return 0
        var lo = 0
        var hi = cumulative.size - 1
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (cumulative[mid] <= along) lo = mid else hi = mid
        }
        return lo.coerceIn(0, geometry.size - 2)
    }

    /**
     * Dead-reckons position along the route during temporary GPS loss using the last known speed.
     * Prediction is capped at [MAX_DEAD_RECKONING_SECONDS]; confidence decays with elapsed time.
     */
    fun onGpsLost(timestampMillis: Long): MapMatchResult? {
        val prevTs = lastTimestamp ?: return null
        if (geometry.size < 2) return null
        val elapsedSeconds = ((timestampMillis - prevTs) / 1000.0).coerceAtLeast(0.0)
        val extrapolation = min(elapsedSeconds, MAX_DEAD_RECKONING_SECONDS)
        val progress = (lastProgress + lastSpeedMps * extrapolation).coerceIn(0.0, totalMeters)
        val confidence = (lastConfidence * 0.7 * exp(-elapsedSeconds / 6.0)).coerceIn(0.02, 0.6)
        return MapMatchResult(
            status = MatchStatus.DEGRADED, snappedPoint = Polyline.pointAt(geometry, progress, cumulative),
            alongMeters = progress, progressMeters = progress, lateralMeters = 0.0, confidence = confidence,
            headingDeltaDegrees = null, offRouteStreak = 0, deadReckoned = true, timestampMillis = timestampMillis,
            gpsConfidence = min(confidence, 0.4), speedMps = lastSpeedMps,
            matchedSegmentIndex = segmentIndexAt(progress),
        )
    }

    companion object {
        const val MAX_DEAD_RECKONING_SECONDS = 10.0
        const val MAX_PLAUSIBLE_SPEED_MPS = 70.0
    }
}

data class RouteProgress(
    val routeId: String,
    val progressMeters: Double,
    val distanceRemainingMeters: Double,
    val status: MatchStatus,
    val confidence: Double,
    val offRoute: Boolean,
    val gpsLost: Boolean,
    val deadReckoned: Boolean,
    val offRouteStreak: Int,
    val nextManeuver: RouteStep?,
    val distanceToNextManeuverMeters: Double?,
    val currentRoadName: String?,
    val arrived: Boolean,
    val timestampMillis: Long,
    val lateralMeters: Double = 0.0,
    val matchedPoint: GeoPoint? = null,
    val matchedSegmentIndex: Int? = null,
    val gpsConfidence: Double = confidence,
    val speedMps: Double = 0.0,
    val headingDegrees: Double? = null,
    val competingRoadId: String? = null,
)

/** Combines map matching with maneuver tracking, route deviation detection and arrival detection. */
class RouteTracker(
    private val routeId: String,
    geometry: List<GeoPoint>,
    private val steps: List<RouteStep> = emptyList(),
    private val arrivalRadiusMeters: Double = 25.0,
    initialProgressMeters: Double = 0.0,
    roadAlternatives: List<RoadAlternative> = emptyList(),
) {
    val matcher = MapMatcher(geometry, initialProgressMeters.takeIf { it > 0.0 }, roadAlternatives)
    val totalMeters: Double get() = matcher.totalMeters

    private var lastProgress: RouteProgress? = null

    fun onFix(fix: LocationFix): RouteProgress {
        val match = matcher.onFix(fix)
        if (!match.accepted && lastProgress != null) {
            val previous = lastProgress!!
            val degraded = previous.copy(
                status = MatchStatus.DEGRADED,
                confidence = min(previous.confidence, match.confidence),
                timestampMillis = fix.timestampMillis,
                gpsConfidence = match.gpsConfidence,
            )
            return degraded
        }
        return buildProgress(match, gpsLost = false, arrived = isArrived(match.progressMeters, fix.timestampMillis))
            .also { lastProgress = it }
    }

    /** Call periodically when no GPS fix arrives; returns dead-reckoned / degraded progress. */
    fun onGpsLost(timestampMillis: Long): RouteProgress {
        val last = lastProgress
        val match = matcher.onGpsLost(timestampMillis)
        if (match == null) {
            val base = last ?: RouteProgress(
                routeId, 0.0, matcher.totalMeters, MatchStatus.DEGRADED, 0.0,
                offRoute = false, gpsLost = true, deadReckoned = false, offRouteStreak = 0, nextManeuver = firstManeuver(0.0),
                distanceToNextManeuverMeters = firstManeuver(0.0)?.let { distanceTo(it, 0.0) }, currentRoadName = null,
                arrived = false, timestampMillis = timestampMillis, gpsConfidence = 0.0,
            )
            lastProgress = base
            return base
        }
        val arrived = isArrived(match.progressMeters, timestampMillis)
        val progress = buildProgress(match, gpsLost = true, arrived = arrived)
            .copy(deadReckoned = true, gpsLost = true, confidence = min(match.confidence, 0.5), gpsConfidence = min(match.gpsConfidence, 0.4))
        lastProgress = progress
        return progress
    }

    /** True when three consecutive fixes placed the vehicle far from the route. */
    fun shouldRecalculate(): Boolean = matcher.offRouteCount >= 3

    fun currentProgress(): RouteProgress? = lastProgress

    private fun isArrived(progressMeters: Double, timestamp: Long): Boolean {
        val remaining = (totalMeters - progressMeters).coerceAtLeast(0.0)
        return remaining <= arrivalRadiusMeters
    }

    private fun firstManeuver(progress: Double): RouteStep? = nextManeuverFor(steps, progress, totalMeters)

    private fun distanceTo(step: RouteStep, progress: Double): Double =
        if (step.maneuverType == ManeuverType.ARRIVE) (step.endOffsetMeters.coerceAtLeast(totalMeters) - progress).coerceAtLeast(0.0)
        else (step.startOffsetMeters - progress).coerceAtLeast(0.0)

    private fun buildProgress(match: MapMatchResult, gpsLost: Boolean, arrived: Boolean): RouteProgress {
        val progress = match.progressMeters.coerceIn(0.0, totalMeters)
        val next = if (arrived) null else nextManeuverFor(steps, progress, totalMeters)
        val currentRoad = steps.lastOrNull { step ->
            step.maneuverType != ManeuverType.ARRIVE && step.maneuverType != ManeuverType.DEPART &&
                progress >= step.startOffsetMeters && progress <= step.endOffsetMeters && !step.roadName.isNullOrBlank()
        }?.roadName ?: steps.lastOrNull { step ->
            progress >= step.startOffsetMeters && progress <= step.endOffsetMeters && !step.roadName.isNullOrBlank()
        }?.roadName
        return RouteProgress(
            routeId = routeId, progressMeters = progress, distanceRemainingMeters = (totalMeters - progress).coerceAtLeast(0.0),
            status = match.status, confidence = match.confidence, offRoute = match.status == MatchStatus.OFF_ROUTE,
            gpsLost = gpsLost, deadReckoned = match.deadReckoned, offRouteStreak = match.offRouteStreak,
            nextManeuver = next, distanceToNextManeuverMeters = next?.let { distanceTo(it, progress) },
            currentRoadName = currentRoad, arrived = arrived, timestampMillis = match.timestampMillis,
            lateralMeters = match.lateralMeters, matchedPoint = match.snappedPoint, matchedSegmentIndex = match.matchedSegmentIndex,
            gpsConfidence = match.gpsConfidence, speedMps = match.speedMps, headingDegrees = match.headingDegrees,
            competingRoadId = match.competingRoadId,
        )
    }

    companion object {
        fun nextManeuverFor(steps: List<RouteStep>, progressMeters: Double, totalMeters: Double): RouteStep? {
            // Upcoming maneuver: first non-depart step that is still ahead (arrival uses the route end).
            val ahead = steps.filter { step ->
                when (step.maneuverType) {
                    ManeuverType.DEPART -> false
                    ManeuverType.ARRIVE -> (step.endOffsetMeters.coerceAtLeast(totalMeters) - progressMeters) > 0.01
                    else -> step.startOffsetMeters > progressMeters + 0.01
                }
            }
            return ahead.minWithOrNull(compareBy<RouteStep>(
                { if (it.maneuverType == ManeuverType.ARRIVE) it.endOffsetMeters.coerceAtLeast(totalMeters) else it.startOffsetMeters },
                { it.index },
            ))
        }
    }
}

/**
 * Simulates GPS movement along a route for development mode and tests. Generated fixes are clearly
 * marked with provider "simulation". No simulated data is ever produced outside an active simulator.
 */
class RouteSimulator(
    geometry: List<GeoPoint>,
    startOffsetMeters: Double = 0.0,
    initialSpeedKmh: Double = 50.0,
    private val noiseMeters: Double = 0.0,
    seed: Long = 42L,
) {
    private val points = geometry.toList()
    private val cumulative = Polyline.cumulativeDistances(points)
    val totalMeters: Double = if (cumulative.isEmpty()) 0.0 else cumulative.last()
    private val random = Random(seed)

    var progressMeters: Double = startOffsetMeters.coerceIn(0.0, totalMeters)
    var speedKmh: Double = initialSpeedKmh.coerceIn(0.0, 250.0)
    var paused: Boolean = false
    var gpsDropout: Boolean = false
    var timestampMillis: Long = 1_000L
        private set

    val finished: Boolean get() = progressMeters >= totalMeters - 1e-6
    val remainingMeters: Double get() = (totalMeters - progressMeters).coerceAtLeast(0.0)

    fun seek(meters: Double) { progressMeters = meters.coerceIn(0.0, totalMeters) }

    /** Advances the simulation by [dtSeconds]. Returns a fix, or null when paused or during a GPS dropout. */
    fun advance(dtSeconds: Double): LocationFix? {
        require(dtSeconds > 0.0) { "dtSeconds must be positive" }
        timestampMillis += (dtSeconds * 1000.0).toLong()
        if (paused) return null
        progressMeters = (progressMeters + speedKmh / 3.6 * dtSeconds).coerceAtMost(totalMeters)
        if (gpsDropout) return null
        val base = Polyline.pointAt(points, progressMeters, cumulative)
        val heading = if (finished) Polyline.headingAt(points, (totalMeters - 0.5).coerceAtLeast(0.0), cumulative) else Polyline.headingAt(points, progressMeters, cumulative)
        val position = if (noiseMeters > 0.0) {
            val lateral = (random.nextDouble() * 2.0 - 1.0) * noiseMeters
            GeoMath.destination(base, heading + 90.0, lateral)
        } else base
        return LocationFix(
            latitude = position.latitude, longitude = position.longitude, altitudeMeters = null,
            speedMps = speedKmh / 3.6, bearingDegrees = heading, accuracyMeters = 4.0,
            timestampMillis = timestampMillis, provider = "simulation",
        )
    }
}
