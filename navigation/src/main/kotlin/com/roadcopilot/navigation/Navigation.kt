package com.roadcopilot.navigation

import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.LocationFix
import com.roadcopilot.geo.Polyline
import com.roadcopilot.routing.ManeuverType
import com.roadcopilot.routing.RouteStep
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

enum class MatchStatus { ON_ROUTE, DEGRADED, OFF_ROUTE }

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
)

/**
 * Confidence-based map matcher that tracks the vehicle along the planned route polyline.
 * Candidates are restricted to a speed/accuracy window around the previous progress; the cost
 * combines lateral distance relative to GPS accuracy, heading agreement and motion continuity.
 * Off-route is only declared after three consecutive moving fixes far from the route.
 */
class MapMatcher(routeGeometry: List<GeoPoint>, startProgressMeters: Double? = null) {
    private val geometry = routeGeometry.toList()
    private val cumulative = Polyline.cumulativeDistances(geometry)
    val totalMeters: Double = if (cumulative.isEmpty()) 0.0 else cumulative.last()

    private var lastProgress = 0.0
    private var lastTimestamp: Long? = null
    private var lastFixPoint: GeoPoint? = null
    private var lastSpeedMps = 0.0
    private var lastConfidence = 1.0
    private var offRouteStreak = 0
    private var hasFix = false
    private var lastResult: MapMatchResult? = null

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
    }

    fun onFix(fix: LocationFix): MapMatchResult {
        require(geometry.size >= 2) { "Map matching requires a route geometry with at least two points" }
        val accuracy = (fix.accuracyMeters ?: 10.0).coerceIn(2.0, 200.0)
        val fixBearing = fix.bearingDegrees
        val prevTs = lastTimestamp
        val dtSeconds = if (prevTs != null && fix.timestampMillis > prevTs) ((fix.timestampMillis - prevTs) / 1000.0).coerceAtMost(10.0) else 0.0
        // Some devices/providers omit speed or report 0 while moving. Fall back to the observed
        // position displacement so leaving the route is still detected on those fixes.
        val reportedSpeed = (fix.speedMps?.takeIf { it.isFinite() } ?: 0.0).coerceIn(0.0, 70.0)
        val positionSpeed = if (lastFixPoint != null && dtSeconds > 0.0) {
            (GeoMath.haversineMeters(lastFixPoint!!, fix.point) / dtSeconds).coerceIn(0.0, 70.0)
        } else 0.0
        // Reported speed drives the continuity window (avoids accepting implausible jumps);
        // observed displacement is used as a fallback only to determine whether the vehicle is moving.
        val speed = reportedSpeed
        val expectedMove = speed * dtSeconds
        val windowMin = if (hasFix) (lastProgress - 30.0).coerceAtLeast(0.0) else 0.0
        val windowMax = if (hasFix) (lastProgress + expectedMove + accuracy * 1.5 + 45.0).coerceAtMost(totalMeters) else totalMeters
        val nearest = Polyline.nearestPointInWindow(geometry, fix.point, windowMin, windowMax)
        if (nearest == null) {
            // Degenerate geometry: return best effort.
            return MapMatchResult(MatchStatus.DEGRADED, geometry.first(), 0.0, 0.0, Double.MAX_VALUE, 0.0, null, offRouteStreak, timestampMillis = fix.timestampMillis)
        }
        val nearestAlong = nearest.alongMeters

        // Evaluate candidate along-track positions around the nearest projection (coarse-to-fine).
        var bestAlong = nearestAlong
        var bestCost = Double.MAX_VALUE
        var bestLateral = nearest.lateralDistanceMeters
        var bestHeadingDelta: Double? = null
        val span = (accuracy + 20.0).coerceAtMost((windowMax - windowMin).coerceAtLeast(1.0))
        val step = 5.0
        var along = (nearestAlong - span).coerceAtLeast(windowMin)
        val end = (nearestAlong + span).coerceAtMost(windowMax)
        while (along <= end + 1e-6) {
            val candidatePoint = Polyline.pointAt(geometry, along, cumulative)
            val lateral = GeoMath.haversineMeters(fix.point, candidatePoint)
            var headingDelta: Double? = null
            var headingPenalty = 0.0
            if (fixBearing != null && speed > 2.0) {
                val routeHeading = Polyline.headingAt(geometry, along, cumulative)
                val delta = abs(GeoMath.headingDeltaDegrees(routeHeading, fixBearing))
                headingDelta = delta
                headingPenalty = (delta / 90.0).let { it * it } * 1.5
            }
            val lateralPenalty = 0.5 * (lateral / accuracy).let { it * it }
            val continuityPenalty = if (hasFix && dtSeconds > 0.0) {
                val moved = along - lastProgress
                val sigma = accuracy + 10.0
                0.5 * ((moved - expectedMove) / sigma).let { it * it }
            } else 0.0
            val cost = lateralPenalty + headingPenalty + continuityPenalty
            if (cost < bestCost) {
                bestCost = cost; bestAlong = along; bestLateral = lateral; bestHeadingDelta = headingDelta
            }
            along += step
        }
        // Refine locally around the best candidate.
        var refined = bestAlong
        var bestRefinedCost = bestCost
        for (delta in listOf(-3.0, -1.5, -0.5, 0.5, 1.5, 3.0)) {
            val a = (bestAlong + delta).coerceIn(windowMin, windowMax)
            val p = Polyline.pointAt(geometry, a, cumulative)
            val lat = GeoMath.haversineMeters(fix.point, p)
            val latPenalty = 0.5 * (lat / accuracy).let { it * it }
            val headingPenalty = if (fixBearing != null && speed > 2.0) {
                val d = abs(GeoMath.headingDeltaDegrees(Polyline.headingAt(geometry, a, cumulative), fixBearing))
                (d / 90.0).let { it * it } * 1.5
            } else 0.0
            val contPenalty = if (hasFix && dtSeconds > 0.0) {
                val sigma = accuracy + 10.0
                0.5 * (((a - lastProgress) - expectedMove) / sigma).let { it * it }
            } else 0.0
            val cost = latPenalty + headingPenalty + contPenalty
            if (cost < bestRefinedCost) { bestRefinedCost = cost; refined = a; bestLateral = lat }
        }
        bestAlong = refined
        val bestPoint = Polyline.pointAt(geometry, bestAlong, cumulative)
        val routeHeading = Polyline.headingAt(geometry, bestAlong, cumulative)
        val finalHeadingDelta = if (fixBearing != null) abs(GeoMath.headingDeltaDegrees(routeHeading, fixBearing)) else null

        // Confidence components.
        val lateralScore = (1.0 - bestLateral / (accuracy * 2.0 + 10.0)).coerceIn(0.0, 1.0)
        val headingScore = if (finalHeadingDelta != null && speed > 2.0) (1.0 - finalHeadingDelta / 90.0).coerceIn(0.0, 1.0) else 0.7
        val continuityScore = if (hasFix && dtSeconds > 0.0) {
            (1.0 - abs((bestAlong - lastProgress) - expectedMove) / (accuracy + 30.0)).coerceIn(0.0, 1.0)
        } else 0.8
        var confidence = (0.55 * lateralScore + 0.25 * headingScore + 0.20 * continuityScore).coerceIn(0.0, 1.0)

        // Off-route hysteresis. A fix far from the route relative to its accuracy is never allowed to
        // drag route progress forward: progress is frozen until the vehicle returns or is confirmed off-route.
        val offThreshold = max(30.0, 2.5 * accuracy)
        val moving = reportedSpeed > 2.0 || positionSpeed > 2.0 || (hasFix && abs(bestAlong - lastProgress) > 15.0)
        val farOff = bestLateral > offThreshold && moving
        if (farOff) offRouteStreak++ else if (bestLateral <= offThreshold) offRouteStreak = 0
        val status: MatchStatus
        val progress: Double
        when {
            offRouteStreak >= 3 -> {
                status = MatchStatus.OFF_ROUTE
                progress = lastProgress
                confidence = min(confidence, 0.25)
            }
            farOff -> {
                status = MatchStatus.DEGRADED
                progress = lastProgress
                confidence = min(confidence, 0.30)
            }
            else -> {
                val candidate = if (hasFix) max(bestAlong, lastProgress - 15.0) else bestAlong
                progress = candidate.coerceIn(0.0, totalMeters)
                status = if (confidence < 0.35) MatchStatus.DEGRADED else MatchStatus.ON_ROUTE
            }
        }
        lastTimestamp = fix.timestampMillis
        lastFixPoint = fix.point
        val effectiveSpeed = if (reportedSpeed > 0.0) reportedSpeed else positionSpeed
        lastSpeedMps = if (effectiveSpeed > 0.0) effectiveSpeed else lastSpeedMps
        if (!farOff) {
            lastProgress = progress
            lastConfidence = confidence
        }
        hasFix = true
        val result = MapMatchResult(
            status = status, snappedPoint = bestPoint, alongMeters = bestAlong, progressMeters = progress,
            lateralMeters = bestLateral, confidence = confidence, headingDeltaDegrees = finalHeadingDelta,
            offRouteStreak = offRouteStreak, timestampMillis = fix.timestampMillis,
        )
        lastResult = result
        return result
    }

    /**
     * Dead-reckons position along the route during temporary GPS loss using the last known speed.
     * Prediction is capped at [maxDeadReckoningSeconds]; confidence decays with elapsed time.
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
        )
    }

    companion object {
        const val MAX_DEAD_RECKONING_SECONDS = 10.0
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
)

/** Combines map matching with maneuver tracking, route deviation detection and arrival detection. */
class RouteTracker(
    private val routeId: String,
    geometry: List<GeoPoint>,
    private val steps: List<RouteStep> = emptyList(),
    private val arrivalRadiusMeters: Double = 25.0,
    initialProgressMeters: Double = 0.0,
) {
    val matcher = MapMatcher(geometry, initialProgressMeters.takeIf { it > 0.0 })
    val totalMeters: Double get() = matcher.totalMeters

    private var lastProgress: RouteProgress? = null

    fun onFix(fix: LocationFix): RouteProgress {
        val match = matcher.onFix(fix)
        return buildProgress(match, gpsLost = false, arrived = isArrived(match.progressMeters, fix.timestampMillis))
            .also { lastProgress = it }
    }

    /** Call periodically when no GPS fix arrives; returns dead-reckoned / degraded progress. */
    fun onGpsLost(timestampMillis: Long): RouteProgress {
        val last = lastProgress
        val match = matcher.onGpsLost(timestampMillis)
        if (match == null) {
            val base = last ?: RouteProgress(
                routeId, matcher.onGpsLost(timestampMillis)?.progressMeters ?: 0.0, matcher.totalMeters, MatchStatus.DEGRADED, 0.0,
                offRoute = false, gpsLost = true, deadReckoned = false, offRouteStreak = 0, nextManeuver = firstManeuver(0.0),
                distanceToNextManeuverMeters = firstManeuver(0.0)?.let { distanceTo(it, 0.0) }, currentRoadName = null,
                arrived = false, timestampMillis = timestampMillis,
            )
            lastProgress = base
            return base
        }
        val arrived = isArrived(match.progressMeters, timestampMillis) && last?.arrived == true
        val progress = buildProgress(match, gpsLost = true, arrived = arrived)
            .copy(deadReckoned = true, confidence = min(match.confidence, 0.5))
        lastProgress = progress
        return progress
    }

    /** True when three consecutive fixes placed the vehicle far from the route. */
    fun shouldRecalculate(): Boolean = matcher.offRouteCount >= 3

    fun currentProgress(): RouteProgress? = lastProgress

    private fun isArrived(progressMeters: Double, timestamp: Long): Boolean {
        val remaining = (totalMeters - progressMeters).coerceAtLeast(0.0)
        if (remaining > arrivalRadiusMeters) return false
        // If the route has an explicit arrival step, require reaching the end of the route within the radius.
        return true
    }

    private fun firstManeuver(progress: Double): RouteStep? = nextManeuverFor(steps, progress, totalMeters)

    private fun distanceTo(step: RouteStep, progress: Double): Double =
        if (step.maneuverType == ManeuverType.ARRIVE) (step.endOffsetMeters - progress).coerceAtLeast(0.0)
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
        )
    }

    companion object {
        fun nextManeuverFor(steps: List<RouteStep>, progressMeters: Double, totalMeters: Double): RouteStep? {
            // Upcoming maneuver: first non-depart step that is still ahead (arrival uses the route end).
            val ahead = steps.filter { step ->
                when (step.maneuverType) {
                    ManeuverType.DEPART -> false
                    ManeuverType.ARRIVE -> (step.endOffsetMeters.coerceAtLeast(totalMeters) - progressMeters) > 1.0
                    else -> step.startOffsetMeters > progressMeters + 1.0
                }
            }
            return ahead.minByOrNull { step ->
                if (step.maneuverType == ManeuverType.ARRIVE) step.endOffsetMeters.coerceAtLeast(totalMeters) else step.startOffsetMeters
            }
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
