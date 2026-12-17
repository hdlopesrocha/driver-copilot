package com.roadcopilot.geo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

class GeoTest {
    private val lisbon = GeoPoint(38.7223, -9.1393)

    @Test
    fun haversineKnownDistance() {
        // Lisbon -> Porto is about 274 km
        val porto = GeoPoint(41.1579, -8.6291)
        val d = GeoMath.haversineMeters(lisbon, porto)
        assertTrue("distance was $d", d in 270_000.0..278_000.0)
        assertEquals(0.0, GeoMath.haversineMeters(lisbon, lisbon), 1e-9)
    }

    @Test
    fun bearingCardinalDirections() {
        val north = GeoMath.destination(lisbon, 0.0, 1000.0)
        val east = GeoMath.destination(lisbon, 90.0, 1000.0)
        assertEquals(0.0, GeoMath.headingDeltaDegrees(0.0, GeoMath.initialBearingDegrees(lisbon, north)), 0.2)
        assertEquals(90.0, GeoMath.headingDeltaDegrees(0.0, GeoMath.initialBearingDegrees(lisbon, east)), 0.2)
        assertEquals(-90.0, GeoMath.headingDeltaDegrees(350.0, 260.0), 1e-9)
        assertEquals(30.0, GeoMath.headingDeltaDegrees(350.0, 20.0), 1e-9)
    }

    @Test
    fun localTangentPlaneRoundTrip() {
        val plane = LocalTangentPlane(lisbon)
        val p = GeoPoint(38.7300, -9.1300)
        val local = plane.toLocal(p)
        val back = plane.toGeo(local)
        assertEquals(p.latitude, back.latitude, 1e-9)
        assertEquals(p.longitude, back.longitude, 1e-9)
        val d = plane.toLocal(p).length()
        assertEquals(GeoMath.haversineMeters(lisbon, p), d, 1.0)
    }

    @Test
    fun projectOnSegment() {
        val a = GeoPoint(38.72, -9.14)
        val b = GeoPoint(38.72, -9.13)
        val p = GeoPoint(38.721, -9.135)
        val projection = GeoMath.projectOnSegment(p, a, b)
        assertEquals(0.5, projection.fraction, 0.01)
        assertEquals(111.0, projection.lateralDistanceMeters, 2.0)
    }

    @Test
    fun resamplePreservesLengthAndEndpoints() {
        val points = listOf(lisbon, GeoMath.destination(lisbon, 45.0, 37.0), GeoMath.destination(lisbon, 45.0, 100.0))
        val total = Polyline.lengthMeters(points)
        val resampled = Polyline.resample(points, 10.0)
        assertEquals(0.0, resampled.first().distanceMeters, 1e-9)
        assertEquals(total, resampled.last().distanceMeters, 0.01)
        assertEquals(points.first(), resampled.first().point)
        for (i in 1 until resampled.size - 1) {
            assertEquals(10.0, resampled[i].distanceMeters - resampled[i - 1].distanceMeters, 1e-6)
            assertTrue(GeoMath.haversineMeters(resampled[i].point, resampled[i - 1].point) in 9.5..10.5)
        }
    }

    @Test
    fun sliceAndPointAt() {
        val points = (0..10).map { GeoMath.destination(lisbon, 90.0, it * 100.0) }
        val total = Polyline.lengthMeters(points)
        val mid = Polyline.pointAt(points, total / 2)
        val expected = GeoMath.destination(lisbon, 90.0, total / 2)
        assertTrue(GeoMath.haversineMeters(mid, expected) < 1.0)
        val slice = Polyline.slice(points, 150.0, 450.0)
        assertEquals(300.0, Polyline.lengthMeters(slice), 2.0)
    }

    @Test
    fun nearestPointInWindow() {
        val points = (0..20).map { GeoMath.destination(lisbon, 90.0, it * 50.0) }
        val query = GeoMath.destination(Polyline.pointAt(points, 600.0), 0.0, 12.0)
        val free = Polyline.nearestPoint(points, query)!!
        assertEquals(600.0, free.alongMeters, 3.0)
        assertEquals(12.0, free.lateralDistanceMeters, 1.0)
        val windowed = Polyline.nearestPointInWindow(points, query, 0.0, 200.0)!!
        assertTrue(windowed.alongMeters <= 200.0)
    }

    @Test
    fun savitzkyGolayPreservesCubicPolynomial() {
        // A cubic is reproduced exactly by a cubic SG filter, including boundaries.
        val n = 21
        val w = 7
        val order = 3
        val values = DoubleArray(n) { val x = (it - 10).toDouble(); 2.0 - 3.0 * x + 0.5 * x * x + 0.1 * x * x * x }
        val c = SavitzkyGolay.coefficients(w, order)
        val half = (w - 1) / 2
        for (i in 0 until n) {
            val (start, row) = when {
                i < half -> 0 to i
                i >= n - half -> (n - w) to (i - (n - w))
                else -> (i - half) to half
            }
            var smoothed = 0.0
            for (j in 0 until w) smoothed += c[row][j] * values[start + j]
            assertEquals("index $i", values[i], smoothed, 1e-6)
        }
    }

    @Test
    fun savitzkyGolayReducesNoiseOnStraightLine() {
        val n = 120
        val noisy = (0 until n).map { i ->
            val x = i * 5.0
            val y = sin(i * 2.3) * 1.2 + (if (i % 2 == 0) 0.4 else -0.4)
            LocalPoint(x, y)
        }
        val smoothed = SavitzkyGolay.smooth(noisy, windowSize = 7, polyOrder = 3)
        val rawError = noisy.maxOf { abs(it.y - 0.0) }
        val smoothError = smoothed.drop(10).dropLast(10).maxOf { abs(it.y) }
        assertTrue("raw $rawError smooth $smoothError", smoothError < 0.5 && smoothError < rawError * 0.4)
        assertTrue(abs(smoothed.first().y - noisy.first().y) < 1.0) // boundary fit stays close
        assertEquals(noisy.size, smoothed.size)
    }

    @Test
    fun spatialGridReturnsOnlyIntersectingCells() {
        val grid = SpatialGridIndex<String>(cellDegrees = 0.01)
        grid.insert("a", BoundingBox.of(listOf(GeoPoint(38.72, -9.14), GeoPoint(38.721, -9.139))))
        grid.insert("b", BoundingBox.of(listOf(GeoPoint(38.80, -9.10), GeoPoint(38.801, -9.099))))
        val hits = grid.query(BoundingBox(38.719, -9.141, 38.722, -9.138))
        assertEquals(listOf("a"), hits)
        assertEquals(listOf("b"), grid.queryRadius(GeoPoint(38.8005, -9.0995), 200.0))
    }

    @Test
    fun tileMathSlippyValues() {
        // Known zero tile at zoom 0 and Lisbon tile at zoom 12
        assertEquals(0, TileMath.latToTileY(0.0, 0))
        assertEquals(0, TileMath.lonToTileX(0.0, 0))
        val z = 12
        val x = TileMath.lonToTileX(-9.1393, z)
        val y = TileMath.latToTileY(38.7223, z)
        assertEquals(1944, x)
        assertEquals(1569, y)
        assertEquals(-9.140625, TileMath.tileXToLon(x, z), 1e-9)
        assertTrue(abs(TileMath.tileYToLat(y, z) - 38.72) < 0.05)
        assertEquals(1L, TileMath.countTiles(BoundingBox(-1.0, -1.0, 1.0, 1.0), 0))
        val box = BoundingBox(38.70, -9.20, 38.75, -9.10)
        assertTrue(TileMath.countTiles(box, 10, 14) > 0)
        val capped = TileMath.maxZoomForBudget(box, 10, 50, 16)!!
        assertTrue(TileMath.countTiles(box, 10, capped) <= 50)
        assertTrue(TileMath.countTiles(box, 10, capped + 1) > 50)
        val all = TileMath.tilesForBoundingBox(box, 12).toList()
        assertEquals(TileMath.countTiles(box, 12), all.size.toLong())
    }

    @Test
    fun corridorBufferedBoxAndSimplification() {
        val points = (0..100).map { GeoMath.destination(lisbon, 90.0, it * 50.0) }
        val box = RouteCorridor.bufferedBoundingBox(points, 1000.0)
        assertTrue(box.widthMeters() > 5000.0 + 1900.0)
        assertTrue(box.heightMeters() > 1900.0)
        val simplified = RouteCorridor.overpassPolyline(points, 10)
        assertTrue(simplified.size <= 10)
        assertTrue(simplified.first() == points.first())
        assertTrue(abs(simplified.last().longitude - points.last().longitude) < 1e-4)
        assertFalse(RouteCorridor.overpassAroundFragment(points, 5).isBlank())
        assertNotNull(GeoMath.destination(lisbon, 180.0, 10.0))
    }

    @Test
    fun medianFilterRemovesSpike() {
        val filtered = Smoothing.medianFilter(listOf(10.0, 11.0, 95.0, 12.0, 11.0), 3)
        assertEquals(listOf(11.0, 11.0, 12.0, 12.0, 12.0), filtered)
    }
}
