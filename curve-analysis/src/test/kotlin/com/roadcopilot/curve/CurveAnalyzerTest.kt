package com.roadcopilot.curve

import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.min
import com.roadcopilot.geo.toDegrees
import com.roadcopilot.geo.toRadians

/** Builds synthetic road geometry in WGS84 by integrating heading along straights, arcs and spirals. */
class PathBuilder(start: GeoPoint = GeoPoint(38.70, -9.14), initialHeadingDeg: Double = 90.0) {
    private var position = start
    private var heading = initialHeadingDeg
    val points = mutableListOf(start)

    fun straight(meters: Double, step: Double = 10.0): PathBuilder {
        var remaining = meters
        while (remaining > 1e-9) {
            val ds = min(step, remaining)
            position = GeoMath.destination(position, heading, ds)
            points.add(position)
            remaining -= ds
        }
        return this
    }

    /** Positive angle = right (clockwise), negative = left. */
    fun arc(radius: Double, angleDeg: Double, step: Double = 2.0): PathBuilder {
        val total = abs(toRadians(angleDeg) * radius)
        val sign = if (angleDeg >= 0) 1.0 else -1.0
        var remaining = total
        while (remaining > 1e-9) {
            val ds = min(step, remaining)
            heading += sign * toDegrees(ds / radius)
            position = GeoMath.destination(position, heading, ds)
            points.add(position)
            remaining -= ds
        }
        return this
    }

    fun spiral(lengthMeters: Double, startRadius: Double, endRadius: Double, step: Double = 2.0, right: Boolean = true): PathBuilder {
        val k0 = 1.0 / startRadius
        val k1 = 1.0 / endRadius
        val sign = if (right) 1.0 else -1.0
        var s = 0.0
        while (s < lengthMeters - 1e-9) {
            val ds = min(step, lengthMeters - s)
            val kMid = k0 + (k1 - k0) * ((s + ds / 2) / lengthMeters)
            heading += sign * toDegrees(kMid * ds)
            position = GeoMath.destination(position, heading, ds)
            points.add(position)
            s += ds
        }
        return this
    }

    fun build(): List<GeoPoint> = points.toList()
}

class CurveAnalyzerTest {
    private val analyzer = CurveAnalyzer()

    private fun analyze(points: List<GeoPoint>, context: CurveContext = CurveContext()) =
        analyzer.analyze(RoadGeometry("test-road", points, CurveProvenance.SYNTHETIC_TEST), context)

    @Test
    fun straightRoadHasNoCurves() {
        val result = analyze(PathBuilder().straight(1000.0).build())
        assertTrue(result.curves.isEmpty())
        assertTrue(result.sequences.isEmpty())
        assertEquals(1000.0, result.diagnostics.analyzedLengthMeters, 10.0)
    }

    @Test
    fun verySlightCurveIsDetectedAndClassified() {
        val result = analyze(PathBuilder().straight(80.0).arc(600.0, 40.0).straight(80.0).build())
        assertEquals(1, result.curves.size)
        val c = result.curves[0]
        assertEquals(CurveCategory.VERY_SLIGHT, c.category)
        assertEquals(CurveDirection.RIGHT, c.direction)
        assertTrue("heading ${c.totalHeadingChangeDeg}", c.totalHeadingChangeDeg in 28.0..55.0)
        assertTrue("radius ${c.minRadiusMeters}", c.minRadiusMeters in 450.0..800.0)
        assertTrue("confidence ${c.confidence}", c.confidence > 0.5)
        assertEquals(CurveShape.CONSTANT_RADIUS, c.shape)
    }

    @Test
    fun slightCurveRadius300() {
        val result = analyze(PathBuilder().straight(60.0).arc(300.0, 60.0).straight(60.0).build())
        assertEquals(1, result.curves.size)
        val c = result.curves[0]
        assertEquals(CurveCategory.SLIGHT, c.category)
        assertEquals(CurveDirection.RIGHT, c.direction)
        assertTrue("min radius ${c.minRadiusMeters}", c.minRadiusMeters in 240.0..380.0)
        assertTrue("avg radius ${c.avgRadiusMeters}", c.avgRadiusMeters in 240.0..380.0)
        assertEquals(c.lengthMeters, c.endOffsetMeters - c.startOffsetMeters, 1e-6)
        assertTrue(c.lengthMeters in 250.0..380.0)
    }

    @Test
    fun moderateCurveRadius150() {
        val result = analyze(PathBuilder().straight(60.0).arc(150.0, 80.0).straight(60.0).build())
        assertEquals(1, result.curves.size)
        val c = result.curves[0]
        assertEquals(CurveCategory.MODERATE, c.category)
        assertTrue("min radius ${c.minRadiusMeters}", c.minRadiusMeters in 120.0..185.0)
        assertEquals(CurveDirection.RIGHT, c.direction)
    }

    @Test
    fun sharpCurveRadius65() {
        val result = analyze(PathBuilder().straight(60.0).arc(65.0, 70.0).straight(60.0).build())
        assertEquals(1, result.curves.size)
        val c = result.curves[0]
        assertEquals(CurveCategory.SHARP, c.category)
        assertTrue("min radius ${c.minRadiusMeters}", c.minRadiusMeters in 50.0..85.0)
        assertTrue("heading ${c.totalHeadingChangeDeg}", c.totalHeadingChangeDeg in 55.0..95.0)
        assertEquals(CurveShape.CONSTANT_RADIUS, c.shape)
    }

    @Test
    fun verySharpCurveRadius30IsLeft() {
        val result = analyze(PathBuilder().straight(60.0).arc(-30.0, 95.0).straight(60.0).build())
        assertEquals(1, result.curves.size)
        val c = result.curves[0]
        assertEquals(CurveCategory.VERY_SHARP, c.category)
        assertEquals(CurveDirection.LEFT, c.direction)
        assertTrue("heading ${c.totalHeadingChangeDeg}", c.totalHeadingChangeDeg in 75.0..120.0)
        // 95 degrees total: below the hairpin threshold of 120 degrees.
        assertTrue(c.shape != CurveShape.HAIRPIN)
    }

    @Test
    fun hairpinIsDetectedAsVerySharpHairpin() {
        val result = analyze(PathBuilder().straight(60.0).arc(-16.0, 175.0).straight(60.0).build())
        assertEquals(1, result.curves.size)
        val c = result.curves[0]
        assertEquals(CurveCategory.VERY_SHARP, c.category)
        assertEquals(CurveShape.HAIRPIN, c.shape)
        assertEquals(CurveDirection.LEFT, c.direction)
        assertTrue("heading ${c.totalHeadingChangeDeg}", c.totalHeadingChangeDeg >= 120.0)
        assertTrue("min radius ${c.minRadiusMeters}", c.minRadiusMeters < 30.0)
    }

    @Test
    fun sCurveProducesTwoOppositeCurvesAndSequence() {
        val geometry = PathBuilder().straight(40.0).arc(120.0, 70.0).straight(10.0).arc(120.0, -70.0).straight(40.0).build()
        val result = analyze(geometry)
        assertEquals("curves: ${result.curves.map { it.category to it.direction }}", 2, result.curves.size)
        assertEquals(CurveDirection.RIGHT, result.curves[0].direction)
        assertEquals(CurveDirection.LEFT, result.curves[1].direction)
        assertEquals(result.curves[1].id, result.curves[0].nextCurveId)
        assertNotNull(result.curves[0].nextCurveGapMeters)
        val s = result.sequences.filter { it.type == CurveSequenceType.S_CURVE }
        assertEquals("sequences: ${result.sequences.map { it.type to it.curveIds.size }}", 1, s.size)
        assertEquals(2, s[0].curveIds.size)
        assertNotNull(result.curves[0].sequenceId)
        assertNull(result.curves[1].nextCurveId)
    }

    @Test
    fun reverseCurveWithStraightBetween() {
        val geometry = PathBuilder().straight(40.0).arc(140.0, 55.0).straight(90.0).arc(140.0, -55.0).straight(40.0).build()
        val result = analyze(geometry)
        assertEquals(2, result.curves.size)
        val seq = result.sequences.firstOrNull { it.type == CurveSequenceType.REVERSE_CURVE }
        assertNotNull("sequences: ${result.sequences.map { it.type }}", seq)
        assertEquals(2, seq!!.curveIds.size)
    }

    @Test
    fun tighteningCurveIsDetectedAndClassifiedByMinimumRadius() {
        val geometry = PathBuilder().straight(60.0).spiral(220.0, 250.0, 55.0).straight(60.0).build()
        val result = analyze(geometry)
        assertEquals(1, result.curves.size)
        val c = result.curves[0]
        assertEquals(CurveShape.TIGHTENING, c.shape)
        assertEquals(CurveCategory.SHARP, c.category) // min radius around 55 m, heading change < 100 deg threshold check below
        assertTrue(c.minRadiusMeters < 80.0)
        assertTrue("min radius ${c.minRadiusMeters}", c.minRadiusMeters > 35.0)
    }

    @Test
    fun openingCurveIsDetected() {
        val geometry = PathBuilder().straight(60.0).spiral(220.0, 55.0, 250.0).straight(60.0).build()
        val result = analyze(geometry)
        assertEquals(1, result.curves.size)
        assertEquals(CurveShape.OPENING, result.curves[0].shape)
        assertEquals(CurveCategory.SHARP, result.curves[0].category)
    }

    @Test
    fun largeHeadingChangeNearBoundaryEscalatesCategory() {
        // Base SLIGHT (radius 225 >= 220) but 110 degrees heading change near the 220 m boundary.
        val result = analyze(PathBuilder().straight(60.0).arc(225.0, 110.0).straight(60.0).build())
        val curves = result.curves
        assertEquals(1, curves.size)
        val c = curves[0]
        assertEquals(CurveCategory.SLIGHT, c.baseCategory)
        assertEquals(CurveCategory.MODERATE, c.category)
        assertTrue(c.classificationNote?.contains("large_heading_near_boundary") == true)
    }

    @Test
    fun ninetyDegreeLargeRadiusStaysSlightButHairpinIsVerySharp() {
        val large = analyze(PathBuilder().straight(60.0).arc(300.0, 90.0).straight(60.0).build()).curves.single()
        assertEquals(CurveCategory.SLIGHT, large.category)
        val hairpin = analyze(PathBuilder().straight(60.0).arc(15.0, 100.0).straight(60.0).build()).curves.single()
        assertEquals(CurveCategory.VERY_SHARP, hairpin.category)
    }

    @Test
    fun contextNarrowRoadOrSteepApproachEscalatesSharpCurve() {
        val geometry = PathBuilder().straight(60.0).arc(80.0, 55.0).straight(60.0).build()
        val plain = analyze(geometry).curves.single()
        assertEquals(CurveCategory.SHARP, plain.category)
        val narrow = analyze(geometry, CurveContext(roadWidthMeters = 3.8)).curves.single()
        assertEquals(CurveCategory.SHARP, narrow.baseCategory)
        assertEquals(CurveCategory.VERY_SHARP, narrow.category)
        val descent = analyze(geometry, CurveContext(approachGradientPercent = -8.5)).curves.single()
        assertEquals(CurveCategory.VERY_SHARP, descent.category)
        assertTrue(descent.classificationNote?.contains("steep_descent_approach") == true)
        // Gentle curve is not escalated by context unless it is near the boundary.
        val gentleGeom = PathBuilder().straight(60.0).arc(300.0, 50.0).straight(60.0).build()
        val gentle = analyze(gentleGeom, CurveContext(roadWidthMeters = 3.5)).curves.single()
        assertEquals(CurveCategory.SLIGHT, gentle.category)
    }

    @Test
    fun noisyStraightRoadDoesNotProduceFalseCurves() {
        val base = PathBuilder().straight(900.0, step = 10.0).build()
        // Deterministic pseudo-random lateral jitter of +-0.35 m, typical of noisy digitisation.
        var seed = 12345L
        val noisy = base.map { p ->
            seed = (seed * 6364136223846793005L + 1442695040888963407L)
            val r = ((seed ushr 11).toDouble() / (1L shl 53).toDouble()) - 0.5
            GeoMath.destination(p, 0.0, r * 0.7)
        }
        val result = analyze(noisy)
        assertTrue("unexpected curves: ${result.curves.map { it.category to it.minRadiusMeters }}", result.curves.isEmpty())
    }

    @Test
    fun incompleteGeometryIsHandledSafely() {
        val result = analyzer.analyze(RoadGeometry("short", listOf(GeoPoint(38.7, -9.1), GeoPoint(38.701, -9.1))))
        assertTrue(result.curves.isEmpty())
        assertTrue(result.diagnostics.warnings.isNotEmpty())
        val empty = analyzer.analyze(RoadGeometry("empty", emptyList()))
        assertTrue(empty.curves.isEmpty())
        val tiny = analyze(PathBuilder().straight(8.0, step = 4.0).build())
        assertTrue(tiny.curves.isEmpty())
        assertTrue(tiny.diagnostics.warnings.contains("geometry_too_short"))
    }

    @Test
    fun curveAtRouteStartIsDetected() {
        val geometry = PathBuilder().arc(150.0, 60.0).straight(80.0).build()
        val result = analyze(geometry)
        assertEquals(1, result.curves.size)
        assertEquals(CurveCategory.MODERATE, result.curves[0].category)
        assertEquals(0.0, result.curves[0].startOffsetMeters, 10.0)
    }

    @Test
    fun analysisIsDeterministic() {
        val geometry = PathBuilder().straight(40.0).arc(100.0, 60.0).straight(30.0).arc(-130.0, 50.0).straight(40.0).build()
        val a = analyze(geometry)
        val b = analyze(geometry)
        assertEquals(a.curves, b.curves)
        assertEquals(a.sequences, b.sequences)
    }

    @Test
    fun consecutiveSharpCurvesFormRun() {
        val geometry = PathBuilder().straight(30.0).arc(70.0, 60.0).straight(25.0).arc(-65.0, 60.0).straight(25.0).arc(60.0, 60.0).straight(30.0).build()
        val result = analyze(geometry)
        assertEquals(3, result.curves.size)
        assertTrue(result.curves.all { it.category == CurveCategory.SHARP || it.category == CurveCategory.VERY_SHARP })
        val sharp = result.sequences.filter { it.type == CurveSequenceType.CONSECUTIVE_SHARP }
        assertEquals(1, sharp.size)
        assertEquals(3, sharp[0].curveIds.size)
        assertTrue(sharp[0].totalLengthMeters > 200.0)
        // Generic sequence as well (three curves within 200 m gaps).
        assertTrue(result.sequences.any { it.type == CurveSequenceType.SEQUENCE && it.curveIds.size == 3 })
    }

    @Test
    fun mengerCurvatureSignAndMagnitude() {
        // Points on a circle of radius 100 m around (0,-100): headings turn right.
        val r = 100.0
        val a = com.roadcopilot.geo.LocalPoint(r * Math.sin(-0.3), -r + r * Math.cos(-0.3))
        val b = com.roadcopilot.geo.LocalPoint(0.0, 0.0)
        val c = com.roadcopilot.geo.LocalPoint(r * Math.sin(0.3), -r + r * Math.cos(0.3))
        val k = analyzer.mengerCurvature(a, b, c)
        assertEquals(1.0 / r, k, 1e-6)
        val left = analyzer.mengerCurvature(a.copy(y = -a.y), b, c.copy(y = -c.y))
        assertEquals(-1.0 / r, left, 1e-6)
        assertEquals(0.0, analyzer.mengerCurvature(com.roadcopilot.geo.LocalPoint(0.0, 0.0), com.roadcopilot.geo.LocalPoint(10.0, 0.0), com.roadcopilot.geo.LocalPoint(20.0, 0.0)), 1e-9)
    }

    @Test
    fun segmentLengthMatchesArcLengthWithinTolerance() {
        val geometry = PathBuilder().straight(50.0).arc(100.0, 90.0).straight(50.0).build()
        val c = analyze(geometry).curves.single()
        val expectedArc = Math.PI / 2 * 100.0 // 157.08 m
        assertTrue("length ${c.lengthMeters} expected ~$expectedArc", abs(c.lengthMeters - expectedArc) < 45.0)
        assertTrue(c.avgRadiusMeters in 85.0..115.0)
    }
}
