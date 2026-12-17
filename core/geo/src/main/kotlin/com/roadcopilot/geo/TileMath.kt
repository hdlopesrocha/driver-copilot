package com.roadcopilot.geo

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sinh
import kotlin.math.tan

data class TileCoord(val z: Int, val x: Int, val y: Int) {
    fun url(template: String): String = template
        .replace("{z}", z.toString())
        .replace("{x}", x.toString())
        .replace("{y}", y.toString())
}

/** Slippy-map (Web Mercator) tile mathematics. */
object TileMath {
    fun lonToTileX(lon: Double, z: Int): Int {
        val n = 1 shl z
        return floor((lon + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1)
    }

    fun latToTileY(lat: Double, z: Int): Int {
        val n = 1 shl z
        val clamped = lat.coerceIn(-85.05112878, 85.05112878)
        val rad = toRadians(clamped)
        val y = floor((1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0 * n)
        return y.toInt().coerceIn(0, n - 1)
    }

    fun tileXToLon(x: Int, z: Int): Double {
        val n = 1 shl z
        return x.toDouble() / n * 360.0 - 180.0
    }

    fun tileYToLat(y: Int, z: Int): Double {
        val n = 1 shl z
        val latRad = atan(sinh(PI * (1.0 - 2.0 * y / n)))
        return toDegrees(latRad)
    }

    /** All tiles at zoom [z] intersecting the box. */
    fun tilesForBoundingBox(box: BoundingBox, z: Int): Sequence<TileCoord> = sequence {
        val n = 1 shl z
        require(z in 0..22) { "Zoom out of supported range" }
        val xMin = lonToTileX(box.west.coerceIn(-180.0, 180.0), z)
        val xMax = lonToTileX(box.east.coerceIn(-180.0, 180.0), z)
        val yMin = latToTileY(box.north, z)
        val yMax = latToTileY(box.south, z)
        for (x in xMin..xMax) for (y in yMin..yMax) {
            if (x in 0 until n && y in 0 until n) yield(TileCoord(z, x, y))
        }
    }

    fun countTiles(box: BoundingBox, z: Int): Long {
        val xMin = lonToTileX(box.west.coerceIn(-180.0, 180.0), z)
        val xMax = lonToTileX(box.east.coerceIn(-180.0, 180.0), z)
        val yMin = latToTileY(box.north, z)
        val yMax = latToTileY(box.south, z)
        return (xMax - xMin + 1).toLong() * (yMax - yMin + 1).toLong()
    }

    /** Total number of distinct tiles covering the box for zooms [minZoom, maxZoom]. */
    fun countTiles(box: BoundingBox, minZoom: Int, maxZoom: Int): Long {
        if (maxZoom < minZoom) return 0
        var total = 0L
        for (z in minZoom..maxZoom) total += countTiles(box, z)
        return total
    }

    /**
     * Highest zoom in [minZoom, maxZoomLimit] such that the cumulative tile count for
     * [minZoom..zoom] stays within [budgetTiles]. Returns null when even [minZoom] exceeds the budget.
     */
    fun maxZoomForBudget(box: BoundingBox, minZoom: Int, budgetTiles: Long, maxZoomLimit: Int): Int? {
        var total = 0L
        var result: Int? = null
        for (z in minZoom..maxZoomLimit) {
            total += countTiles(box, z)
            if (total <= budgetTiles) result = z else break
        }
        return result
    }

    /** Main zoom level at which the box fits into a viewport of [widthPx] x [heightPx] pixels. */
    fun fitZoom(box: BoundingBox, widthPx: Double, heightPx: Double, maxZoom: Int = 18): Double {
        val lonSpan = max(1e-6, box.longitudeSpan)
        val latSpan = max(1e-6, box.latitudeSpan)
        val zoomLon = ln(360.0 / lonSpan * widthPx / 256.0) / ln(2.0)
        val zoomLat = ln(360.0 / latSpan * heightPx / 256.0) / ln(2.0)
        return min(min(zoomLon, zoomLat), maxZoom.toDouble()).coerceAtLeast(0.0)
    }
}

/**
 * Route corridor geometry: buffered bounding box around a polyline and tile coverage for the
 * buffered corridor. The corridor is the union of the buffered polyline bounding box; for
 * tile downloads this is slightly conservative but simple and safe.
 */
object RouteCorridor {
    /** Bounding box around the polyline expanded by [bufferMeters] on every side. */
    fun bufferedBoundingBox(points: List<GeoPoint>, bufferMeters: Double): BoundingBox {
        require(points.isNotEmpty()) { "Corridor needs at least one point" }
        return BoundingBox.of(points).expand(bufferMeters)
    }

    fun tileSequence(points: List<GeoPoint>, bufferMeters: Double, minZoom: Int, maxZoom: Int): Sequence<TileCoord> = sequence {
        val box = bufferedBoundingBox(points, bufferMeters)
        for (z in minZoom..maxZoom) yieldAll(TileMath.tilesForBoundingBox(box, z))
    }

    fun tileCount(points: List<GeoPoint>, bufferMeters: Double, minZoom: Int, maxZoom: Int): Long {
        val box = bufferedBoundingBox(points, bufferMeters)
        return TileMath.countTiles(box, minZoom, maxZoom)
    }

    /** Simplified polyline suitable for an Overpass `around` filter. */
    fun overpassPolyline(points: List<GeoPoint>, maxPoints: Int = 50): List<GeoPoint> =
        Polyline.simplifyToMaxPoints(points, maxPoints)

    /** Text fragment `lat,lon,lat,lon,...` for Overpass around queries. */
    fun overpassAroundFragment(points: List<GeoPoint>, maxPoints: Int = 50): String =
        overpassPolyline(points, maxPoints).joinToString(",") { "${"%.5f".format(it.latitude)},${"%.5f".format(it.longitude)}" }
}
