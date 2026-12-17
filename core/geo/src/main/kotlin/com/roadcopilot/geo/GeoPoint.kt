package com.roadcopilot.geo

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Geographic point in WGS84 degrees. */
data class GeoPoint(val latitude: Double, val longitude: Double) {
    init {
        require(latitude in -90.0..90.0) { "Latitude out of range: $latitude" }
        require(longitude in -180.0..180.0) { "Longitude out of range: $longitude" }
    }
}

/** Metric point in a local tangent plane: x = east (m), y = north (m). */
data class LocalPoint(val x: Double, val y: Double) {
    operator fun plus(other: LocalPoint) = LocalPoint(x + other.x, y + other.y)
    operator fun minus(other: LocalPoint) = LocalPoint(x - other.x, y - other.y)
    operator fun times(k: Double) = LocalPoint(x * k, y * k)
    fun length(): Double = sqrt(x * x + y * y)
    fun distanceTo(other: LocalPoint): Double = (this - other).length()
}

/** Axis-aligned geographic bounding box (degrees). */
data class BoundingBox(
    val south: Double,
    val west: Double,
    val north: Double,
    val east: Double,
) {
    init {
        require(south <= north) { "south > north" }
        require(west <= east) { "west > east" }
    }

    fun contains(point: GeoPoint): Boolean =
        point.latitude in south..north && point.longitude in west..east

    fun intersects(other: BoundingBox): Boolean =
        south <= other.north && north >= other.south && west <= other.east && east >= other.west

    fun union(other: BoundingBox): BoundingBox = BoundingBox(
        min(south, other.south), min(west, other.west), max(north, other.north), max(east, other.east),
    )

    fun expand(meters: Double): BoundingBox {
        val dLat = toDegrees(meters / GeoMath.EARTH_RADIUS_METERS)
        val centerLat = (south + north) / 2.0
        val cosLat = cos(toRadians(centerLat)).coerceAtLeast(0.01)
        val dLon = toDegrees(meters / (GeoMath.EARTH_RADIUS_METERS * cosLat))
        return BoundingBox(
            (south - dLat).coerceAtLeast(-90.0),
            (west - dLon).coerceAtLeast(-180.0),
            (north + dLat).coerceAtMost(90.0),
            (east + dLon).coerceAtMost(180.0),
        )
    }

    val center: GeoPoint get() = GeoPoint((south + north) / 2.0, (west + east) / 2.0)
    val latitudeSpan: Double get() = north - south
    val longitudeSpan: Double get() = east - west

    fun widthMeters(): Double {
        val cosLat = cos(toRadians(center.latitude)).coerceAtLeast(0.01)
        return GeoMath.EARTH_RADIUS_METERS * toRadians(longitudeSpan) * cosLat
    }

    fun heightMeters(): Double = GeoMath.EARTH_RADIUS_METERS * toRadians(latitudeSpan)

    fun areaSquareKm(): Double = widthMeters() * heightMeters() / 1_000_000.0

    companion object {
        fun around(center: GeoPoint, radiusMeters: Double): BoundingBox =
            BoundingBox(center.latitude, center.longitude, center.latitude, center.longitude).expand(radiusMeters)

        fun of(points: List<GeoPoint>): BoundingBox {
            require(points.isNotEmpty()) { "Cannot build a bounding box from no points" }
            return BoundingBox(
                points.minOf { it.latitude }, points.minOf { it.longitude },
                points.maxOf { it.latitude }, points.maxOf { it.longitude },
            )
        }
    }
}

/**
 * Equirectangular local tangent plane around an origin. Accurate to a few centimetres over
 * road-scale distances (a few kilometres) at non-polar latitudes.
 */
class LocalTangentPlane(val origin: GeoPoint) {
    private val cosLat = cos(toRadians(origin.latitude)).coerceAtLeast(1e-6)

    fun toLocal(point: GeoPoint): LocalPoint = LocalPoint(
        x = GeoMath.EARTH_RADIUS_METERS * toRadians(point.longitude - origin.longitude) * cosLat,
        y = GeoMath.EARTH_RADIUS_METERS * toRadians(point.latitude - origin.latitude),
    )

    fun toGeo(local: LocalPoint): GeoPoint = GeoPoint(
        latitude = origin.latitude + toDegrees(local.y / GeoMath.EARTH_RADIUS_METERS),
        longitude = origin.longitude + toDegrees(local.x / (GeoMath.EARTH_RADIUS_METERS * cosLat)),
    )

    fun toLocalAll(points: List<GeoPoint>): List<LocalPoint> = points.map(::toLocal)
}

data class SegmentProjection(
    val snappedPoint: GeoPoint,
    val lateralDistanceMeters: Double,
    val fraction: Double,
)

object GeoMath {
    const val EARTH_RADIUS_METERS = 6_371_008.8

    fun haversineMeters(a: GeoPoint, b: GeoPoint): Double {
        val lat1 = toRadians(a.latitude)
        val lat2 = toRadians(b.latitude)
        val dLat = lat2 - lat1
        val dLon = toRadians(b.longitude - a.longitude)
        val h = sin(dLat / 2).pow(2) + cos(lat1) * cos(lat2) * sin(dLon / 2).pow(2)
        return 2 * EARTH_RADIUS_METERS * asin(sqrt(min(1.0, h)))
    }

    /** Initial great-circle bearing from [a] to [b], in degrees clockwise from true north [0, 360). */
    fun initialBearingDegrees(a: GeoPoint, b: GeoPoint): Double {
        if (a == b) return 0.0
        val lat1 = toRadians(a.latitude)
        val lat2 = toRadians(b.latitude)
        val dLon = toRadians(b.longitude - a.longitude)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        return normalizeBearing(toDegrees(atan2(y, x)))
    }

    fun normalizeBearing(degrees: Double): Double {
        val r = degrees % 360.0
        return if (r < 0) r + 360.0 else r
    }

    /** Signed shortest rotation in degrees from [fromDeg] to [toDeg]; positive = clockwise (right turn). */
    fun headingDeltaDegrees(fromDeg: Double, toDeg: Double): Double {
        var d = (toDeg - fromDeg) % 360.0
        if (d > 180.0) d -= 360.0
        if (d <= -180.0) d += 360.0
        return d
    }

    /** Applies a shortest-rotation delta to an unwrapped heading so small changes never wrap. */
    fun unwrapHeading(previousUnwrappedDeg: Double, newHeadingDeg: Double): Double =
        previousUnwrappedDeg + headingDeltaDegrees(normalizeBearing(previousUnwrappedDeg), newHeadingDeg)

    fun interpolate(a: GeoPoint, b: GeoPoint, fraction: Double): GeoPoint {
        val f = fraction.coerceIn(0.0, 1.0)
        return GeoPoint(
            a.latitude + (b.latitude - a.latitude) * f,
            a.longitude + (b.longitude - a.longitude) * f,
        )
    }

    /** Destination reached from [point] along [bearingDegrees] for [distanceMeters]. */
    fun destination(point: GeoPoint, bearingDegrees: Double, distanceMeters: Double): GeoPoint {
        val ang = distanceMeters / EARTH_RADIUS_METERS
        val brg = toRadians(bearingDegrees)
        val lat1 = toRadians(point.latitude)
        val lon1 = toRadians(point.longitude)
        val lat2 = asin(sin(lat1) * cos(ang) + cos(lat1) * sin(ang) * cos(brg))
        val lon2 = lon1 + atan2(sin(brg) * sin(ang) * cos(lat1), cos(ang) - sin(lat1) * sin(lat2))
        val lonDeg = ((toDegrees(lon2) + 540.0) % 360.0) - 180.0
        return GeoPoint(toDegrees(lat2).coerceIn(-90.0, 90.0), lonDeg)
    }

    /** Perpendicular projection of [point] onto the segment [a]-[b] in a local metric plane. */
    fun projectOnSegment(point: GeoPoint, a: GeoPoint, b: GeoPoint): SegmentProjection {
        val plane = LocalTangentPlane(point)
        val p = LocalPoint(0.0, 0.0)
        val pa = plane.toLocal(a)
        val pb = plane.toLocal(b)
        val ab = pb - pa
        val lengthSq = ab.x * ab.x + ab.y * ab.y
        val t = if (lengthSq < 1e-12) 0.0 else {
            (((p.x - pa.x) * ab.x + (p.y - pa.y) * ab.y) / lengthSq).coerceIn(0.0, 1.0)
        }
        val snapped = plane.toGeo(LocalPoint(pa.x + ab.x * t, pa.y + ab.y * t))
        return SegmentProjection(snapped, haversineMeters(point, snapped), t)
    }

    fun distancePointToSegmentMeters(point: GeoPoint, a: GeoPoint, b: GeoPoint): Double =
        projectOnSegment(point, a, b).lateralDistanceMeters

    fun distancePointToPolylineMeters(point: GeoPoint, polyline: List<GeoPoint>): Double {
        if (polyline.isEmpty()) return Double.POSITIVE_INFINITY
        if (polyline.size == 1) return haversineMeters(point, polyline[0])
        var best = Double.POSITIVE_INFINITY
        for (i in 0 until polyline.size - 1) {
            val d = distancePointToSegmentMeters(point, polyline[i], polyline[i + 1])
            if (d < best) best = d
        }
        return best
    }
}

/** Generic uniform grid index over geographic bounding boxes. Cell size in degrees. */
class SpatialGridIndex<T>(private val cellDegrees: Double = 0.002) {
    private data class CellKey(val lat: Int, val lon: Int)
    private class Entry<T>(val item: T, val box: BoundingBox)
    private val cells = HashMap<CellKey, MutableList<Entry<T>>>()

    private fun key(lat: Double, lon: Double) =
        CellKey(floor(lat / cellDegrees).toInt(), floor(lon / cellDegrees).toInt())

    private fun forEachCell(box: BoundingBox, block: (CellKey) -> Unit) {
        val minLat = floor(box.south / cellDegrees).toInt()
        val maxLat = floor(box.north / cellDegrees).toInt()
        val minLon = floor(box.west / cellDegrees).toInt()
        val maxLon = floor(box.east / cellDegrees).toInt()
        for (lat in minLat..maxLat) for (lon in minLon..maxLon) block(CellKey(lat, lon))
    }

    fun insert(item: T, box: BoundingBox) {
        val entry = Entry(item, box)
        forEachCell(box) { key -> cells.getOrPut(key) { ArrayList() }.add(entry) }
    }

    fun query(box: BoundingBox): List<T> {
        val seen = HashSet<Entry<T>>()
        val result = ArrayList<T>()
        forEachCell(box) { key ->
            cells[key]?.forEach { entry ->
                if (seen.add(entry) && entry.box.intersects(box)) result.add(entry.item)
            }
        }
        return result
    }

    fun queryRadius(center: GeoPoint, radiusMeters: Double): List<T> =
        query(BoundingBox.around(center, radiusMeters))

    val size: Int get() = cells.values.sumOf { it.size }

    fun clear() = cells.clear()
}

/** Angle conversion helpers (degrees <-> radians). */
fun toRadians(degrees: Double): Double = degrees * kotlin.math.PI / 180.0
fun toDegrees(radians: Double): Double = radians * 180.0 / kotlin.math.PI
