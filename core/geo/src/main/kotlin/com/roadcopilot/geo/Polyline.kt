package com.roadcopilot.geo

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

data class ResampledPoint(val point: GeoPoint, val distanceMeters: Double)

data class PolylineProjection(
    val snappedPoint: GeoPoint,
    val lateralDistanceMeters: Double,
    val alongMeters: Double,
    val segmentIndex: Int,
)

/** Polyline utilities. All distances are metres along the polyline using haversine segment lengths. */
object Polyline {
    fun cumulativeDistances(points: List<GeoPoint>): DoubleArray {
        val cum = DoubleArray(points.size)
        for (i in 1 until points.size) {
            cum[i] = cum[i - 1] + GeoMath.haversineMeters(points[i - 1], points[i])
        }
        return cum
    }

    fun lengthMeters(points: List<GeoPoint>): Double {
        if (points.size < 2) return 0.0
        return cumulativeDistances(points).last()
    }

    /** Point at [distanceMeters] along the polyline. Distances outside [0, length] are clamped. */
    fun pointAt(points: List<GeoPoint>, distanceMeters: Double, cumulative: DoubleArray = cumulativeDistances(points)): GeoPoint {
        require(points.isNotEmpty()) { "Empty polyline" }
        if (points.size == 1) return points[0]
        val total = cumulative.last()
        val d = distanceMeters.coerceIn(0.0, total)
        var lo = 0
        var hi = points.size - 1
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (cumulative[mid] <= d) lo = mid else hi = mid
        }
        val segLen = cumulative[hi] - cumulative[lo]
        if (segLen <= 1e-9) return points[lo]
        val f = ((d - cumulative[lo]) / segLen).coerceIn(0.0, 1.0)
        return GeoMath.interpolate(points[lo], points[hi], f)
    }

    fun pointAt(points: List<GeoPoint>, distanceMeters: Double): GeoPoint = pointAt(points, distanceMeters, cumulativeDistances(points))

    /** Heading (degrees clockwise from north) of travel at [distanceMeters] along the polyline. */
    fun headingAt(points: List<GeoPoint>, distanceMeters: Double, cumulative: DoubleArray = cumulativeDistances(points)): Double {
        if (points.size < 2) return 0.0
        val total = cumulative.last()
        val d = distanceMeters.coerceIn(0.0, total)
        var lo = 0
        var hi = points.size - 1
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (cumulative[mid] <= d) lo = mid else hi = mid
        }
        // Use a small lookahead/lookbehind for stable heading, clamped to the polyline.
        val d0 = (d - 0.5).coerceAtLeast(0.0)
        val d1 = (d + 0.5).coerceAtMost(total)
        if (d1 - d0 < 1e-6) {
            return if (lo + 1 < points.size) GeoMath.initialBearingDegrees(points[lo], points[lo + 1])
            else GeoMath.initialBearingDegrees(points[lo - 1], points[lo])
        }
        return GeoMath.initialBearingDegrees(pointAt(points, d0, cumulative), pointAt(points, d1, cumulative))
    }

    /** Sub-polyline between two along-track distances, including exact cut points. */
    fun slice(points: List<GeoPoint>, fromMeters: Double, toMeters: Double): List<GeoPoint> {
        if (points.size < 2) return points
        val cum = cumulativeDistances(points)
        val total = cum.last()
        val from = fromMeters.coerceIn(0.0, total)
        val to = toMeters.coerceIn(0.0, total)
        if (to <= from) return listOf(pointAt(points, from, cum))
        val result = ArrayList<GeoPoint>()
        result.add(pointAt(points, from, cum))
        for (i in points.indices) {
            if (cum[i] > from + 1e-6 && cum[i] < to - 1e-6) result.add(points[i])
        }
        result.add(pointAt(points, to, cum))
        return result
    }

    /**
     * Uniformly resamples the polyline at [spacingMeters]. The first point is always included at
     * distance 0; the final point is included when [includeEnd] is true and the last step is not
     * already at the end. Distances are measured on the original geometry.
     */
    fun resample(points: List<GeoPoint>, spacingMeters: Double, includeEnd: Boolean = true): List<ResampledPoint> {
        require(spacingMeters > 0) { "spacing must be positive" }
        if (points.isEmpty()) return emptyList()
        if (points.size == 1) return listOf(ResampledPoint(points[0], 0.0))
        val cum = cumulativeDistances(points)
        val total = cum.last()
        val result = ArrayList<ResampledPoint>()
        var d = 0.0
        while (d < total - 1e-9) {
            result.add(ResampledPoint(pointAt(points, d, cum), d))
            d += spacingMeters
        }
        if (includeEnd) {
            val last = result.lastOrNull()
            if (last == null || abs(last.distanceMeters - total) > 1e-6) {
                result.add(ResampledPoint(pointAt(points, total, cum), total))
            }
        }
        return result
    }

    /** Closest point on the polyline to [point]. */
    fun nearestPoint(points: List<GeoPoint>, point: GeoPoint, cumulative: DoubleArray = cumulativeDistances(points)): PolylineProjection? {
        if (points.isEmpty()) return null
        if (points.size == 1) {
            return PolylineProjection(points[0], GeoMath.haversineMeters(point, points[0]), 0.0, 0)
        }
        var best: PolylineProjection? = null
        for (i in 0 until points.size - 1) {
            val proj = GeoMath.projectOnSegment(point, points[i], points[i + 1])
            if (best == null || proj.lateralDistanceMeters < best!!.lateralDistanceMeters) {
                val along = cumulative[i] + proj.fraction * (cumulative[i + 1] - cumulative[i])
                best = PolylineProjection(proj.snappedPoint, proj.lateralDistanceMeters, along, i)
            }
        }
        return best
    }

    /**
     * Closest point restricted to the along-track window [minAlong, maxAlong]. Uses the supplied
     * precomputed cumulative distances and only visits segments overlapping the window, avoiding
     * O(n) slicing/cumulative recomputation for every GPS fix on long routes.
     */
    fun nearestPointInWindow(
        points: List<GeoPoint>,
        point: GeoPoint,
        minAlong: Double,
        maxAlong: Double,
        cumulative: DoubleArray = cumulativeDistances(points),
    ): PolylineProjection? {
        if (points.isEmpty()) return null
        val total = if (cumulative.isNotEmpty()) cumulative.last() else 0.0
        val lo = minAlong.coerceIn(0.0, total)
        val hi = maxAlong.coerceIn(lo, total)
        if (points.size == 1) {
            return PolylineProjection(points[0], GeoMath.haversineMeters(point, points[0]), 0.0, 0)
        }
        if (hi - lo <= 1e-9) {
            val snapped = pointAt(points, lo, cumulative)
            val seg = segmentIndexFor(points, cumulative, lo)
            return PolylineProjection(snapped, GeoMath.haversineMeters(point, snapped), lo, seg)
        }
        // Binary-search the first segment whose end lies inside/after the window start.
        var low = 0
        var high = points.size - 2
        while (low < high) {
            val mid = (low + high) ushr 1
            if (cumulative[mid + 1] < lo) low = mid + 1 else high = mid
        }
        var best: PolylineProjection? = null
        for (i in low until points.size - 1) {
            if (cumulative[i] > hi) break
            val segStart = cumulative[i]
            val segEnd = cumulative[i + 1]
            val segLen = segEnd - segStart
            if (segLen <= 1e-9) continue
            val proj = GeoMath.projectOnSegment(point, points[i], points[i + 1])
            var along = segStart + proj.fraction * segLen
            if (along < lo || along > hi) {
                along = along.coerceIn(lo, hi)
                val f = ((along - segStart) / segLen).coerceIn(0.0, 1.0)
                val snappedAt = GeoMath.interpolate(points[i], points[i + 1], f)
                val lateralAt = GeoMath.haversineMeters(point, snappedAt)
                if (best == null || lateralAt < best!!.lateralDistanceMeters) {
                    best = PolylineProjection(snappedAt, lateralAt, along, i)
                }
            } else if (best == null || proj.lateralDistanceMeters < best!!.lateralDistanceMeters) {
                best = PolylineProjection(proj.snappedPoint, proj.lateralDistanceMeters, along, i)
            }
        }
        return best
    }

    private fun segmentIndexFor(points: List<GeoPoint>, cumulative: DoubleArray, along: Double): Int {
        var low = 0
        var high = points.size - 2
        while (low < high) {
            val mid = (low + high) ushr 1
            if (cumulative[mid + 1] <= along) low = mid + 1 else high = mid
        }
        return low
    }

    /** Ramer-Douglas-Peucker simplification in a local metric plane; keeps endpoints. */
    fun simplifyDouglasPeucker(points: List<GeoPoint>, epsilonMeters: Double): List<GeoPoint> {
        if (points.size <= 2) return points
        val plane = LocalTangentPlane(points.first())
        val local = plane.toLocalAll(points)
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.size - 1] = true
        fun recurse(start: Int, end: Int) {
            if (end <= start + 1) return
            var maxDist = -1.0
            var index = -1
            val a = local[start]
            val b = local[end]
            val abx = b.x - a.x
            val aby = b.y - a.y
            val lenSq = abx * abx + aby * aby
            for (i in start + 1 until end) {
                val p = local[i]
                val dist = if (lenSq < 1e-12) sqrt((p.x - a.x) * (p.x - a.x) + (p.y - a.y) * (p.y - a.y))
                else abs(aby * (p.x - a.x) - abx * (p.y - a.y)) / sqrt(lenSq)
                if (dist > maxDist) {
                    maxDist = dist
                    index = i
                }
            }
            if (maxDist > epsilonMeters && index > 0) {
                keep[index] = true
                recurse(start, index)
                recurse(index, end)
            }
        }
        recurse(0, points.size - 1)
        return points.filterIndexed { i, _ -> keep[i] }
    }

    /** Simplifies to at most [maxPoints] by binary-searching the tolerance. */
    fun simplifyToMaxPoints(points: List<GeoPoint>, maxPoints: Int = 60): List<GeoPoint> {
        if (points.size <= maxPoints) return points
        var lo = 0.1
        var hi = 100_000.0
        var best = listOf(points.first(), points.last())
        repeat(24) {
            val mid = (lo + hi) / 2
            val simplified = simplifyDouglasPeucker(points, mid)
            if (simplified.size <= maxPoints) {
                best = simplified
                hi = mid
            } else {
                lo = mid
            }
        }
        return best
    }
}
