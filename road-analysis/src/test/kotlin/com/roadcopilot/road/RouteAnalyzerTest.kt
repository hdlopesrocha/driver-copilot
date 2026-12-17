package com.roadcopilot.road

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.curve.CurveShape
import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.Polyline
import com.roadcopilot.geo.toDegrees
import com.roadcopilot.geo.toRadians
import com.roadcopilot.hazard.ElevationSample
import com.roadcopilot.hazard.HazardCategory
import com.roadcopilot.hazard.HazardSource
import com.roadcopilot.hazard.HazardType
import com.roadcopilot.hazard.MappingStatus
import com.roadcopilot.hazard.OsmCorridor
import com.roadcopilot.hazard.OsmNode
import com.roadcopilot.hazard.OsmWay
import com.roadcopilot.hazard.RoadTags
import com.roadcopilot.routing.ManeuverModifier
import com.roadcopilot.routing.ManeuverType
import com.roadcopilot.routing.RouteStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class RouteAnalyzerTest {
    private val start = GeoPoint(38.70, -9.14)

    private fun buildRoute(): List<GeoPoint> {
        var pos = start
        var heading = 90.0
        val pts = mutableListOf(start)
        fun straight(meters: Double) {
            var remaining = meters
            while (remaining > 1e-9) {
                val ds = minOf(5.0, remaining)
                pos = GeoMath.destination(pos, heading, ds); pts.add(pos); remaining -= ds
            }
        }
        fun arc(radius: Double, angleDeg: Double) {
            val total = abs(toRadians(angleDeg)) * radius
            var remaining = total
            while (remaining > 1e-9) {
                val ds = minOf(2.0, remaining)
                heading += toDegrees(ds / radius)
                pos = GeoMath.destination(pos, heading, ds); pts.add(pos); remaining -= ds
            }
        }
        straight(100.0)      // 0..100
        arc(150.0, 75.0)     // ~100..296 (moderate curve)
        straight(450.0)      // ~296..746
        arc(60.0, 70.0)      // ~746..819 (sharp curve after descent)
        straight(381.0)      // ~819..1200
        return pts
    }

    private fun shifted(points: List<GeoPoint>, meters: Double): List<GeoPoint> =
        points.map { GeoMath.destination(it, 0.0, meters) }

    private fun elevationSamples(total: Double): List<ElevationSample?> =
        (0..(total / 25.0).toInt()).map { i ->
            val d = i * 25.0
            val e = when {
                d <= 350.0 -> 100.0
                d <= 750.0 -> 100.0 - (d - 350.0) * 0.07
                else -> 72.0
            }
            ElevationSample(d, e)
        }

    private fun request(geometry: List<GeoPoint>, withExtras: Boolean = true): RouteAnalysisRequest {
        val total = Polyline.lengthMeters(geometry)
        val corridor = if (withExtras) {
            val way1Points = Polyline.slice(geometry, 0.0, 600.0)
            val way2Points = Polyline.slice(geometry, 620.0, total)
            val decoyPoints = shifted(way1Points, 18.0) // parallel road 18 m north: must lose to the exact match
            val crossingPoint = GeoMath.destination(Polyline.pointAt(geometry, 900.0), 0.0, 4.0)
            OsmCorridor(
                ways = listOf(
                    OsmWay(1, way1Points, RoadTags(mapOf("highway" to "secondary", "name" to "Estrada A", "maxspeed" to "80", "bridge" to "yes", "width" to "3.4", "hazard" to "animal_crossing", "oneway" to "no"))),
                    OsmWay(2, way2Points, RoadTags(mapOf("highway" to "track", "name" to "Estrada B", "surface" to "gravel", "oneway" to "no"))),
                    OsmWay(999, decoyPoints, RoadTags(mapOf("highway" to "residential", "name" to "Rua Paralela", "maxspeed" to "30"))),
                ),
                nodes = listOf(OsmNode(5001, crossingPoint, RoadTags(mapOf("railway" to "level_crossing")))),
                source = "test",
            )
        } else null
        val steps = listOf(
            RouteStep(0, "Siga pela Estrada A", "Estrada A", null, 296.0, 20.0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, 0.0, 296.0),
            RouteStep(1, "Vire à direita na Estrada B", "Estrada B", null, 520.0, 40.0, ManeuverType.TURN, ManeuverModifier.RIGHT, 296.0, 816.0),
            RouteStep(2, "Chegou ao destino", null, null, 384.0, 30.0, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, 816.0, total),
        )
        return RouteAnalysisRequest(
            routeId = "route-test", geometry = geometry, steps = steps, corridor = corridor,
            elevationSamples = if (withExtras) elevationSamples(total) else null, corridorRadiusMeters = 35,
        )
    }

    @Test
    fun fullRouteAnalysisCombinesCurvesCorridorHazardsAndElevation() {
        val geometry = buildRoute()
        val total = Polyline.lengthMeters(geometry)
        assertTrue("total $total", total in 1190.0..1210.0)
        val analysis = RouteAnalyzer().analyze(request(geometry))
        assertEquals(total, analysis.distanceMeters, 1e-6)

        // Curves
        assertEquals("curves: ${analysis.curves.map { it.curve.category to it.curve.minRadiusMeters }}", 2, analysis.curves.size)
        val c1 = analysis.curves[0]
        val c2 = analysis.curves[1]
        assertEquals(CurveCategory.MODERATE, c1.curve.category)
        assertEquals("Estrada B", c2.roadName)
        assertEquals("Estrada A", c1.roadName)
        assertEquals("1", c1.wayId)
        assertEquals(80.0, c1.maxspeedKph!!, 1e-9)
        assertEquals(3.4, c1.roadWidthMeters!!, 1e-9)
        // Sharp curve on gravel road with steep descent approach: base SHARP escalated to VERY_SHARP with note.
        assertEquals(CurveCategory.SHARP, c2.curve.baseCategory)
        assertEquals(CurveCategory.VERY_SHARP, c2.curve.category)
        assertTrue(c2.curve.classificationNote?.contains("steep_descent_approach") == true)
        assertEquals("gravel", c2.surface)
        assertNull(c2.maxspeedKph)
        assertFalse(analysis.roadSegments.any { it.wayId == 999L }) // parallel decoy way not matched
        // Elevation metadata on curves
        assertNotNull(c1.curve.elevationStartMeters)
        assertNotNull(c2.curve.meanGradientPercent)

        // Road segments and speed limits
        assertTrue(analysis.roadSegments.size >= 2)
        assertEquals(80.0, analysis.speedLimitAt(200.0)!!, 1e-9)
        assertNull(analysis.speedLimitAt(900.0))
        assertEquals("Estrada B", analysis.roadSegmentAt(900.0)?.name)
        assertEquals(80.0, analysis.speedLimitAt(50.0)!!, 1e-9)

        // Hazards carry non-null route offsets and correct provenance.
        assertTrue(analysis.hazards.isNotEmpty())
        assertTrue(analysis.hazards.all { it.startOffsetMeters != null && it.endOffsetMeters != null })
        val types = analysis.hazards.map { it.type }
        assertTrue("hazard types $types", types.containsAll(listOf(HazardType.NARROW_BRIDGE, HazardType.ANIMAL_CROSSING, HazardType.GRAVEL_ROAD, HazardType.RAILWAY_CROSSING, HazardType.STEEP_DESCENT, HazardType.DESCENT_BEFORE_SHARP_CURVE)))
        val bridge = analysis.hazards.first { it.type == HazardType.NARROW_BRIDGE }
        assertEquals(MappingStatus.EXPLICITLY_MAPPED, bridge.mapping)
        assertEquals(HazardSource.OSM_TAG, bridge.source)
        assertEquals("1", bridge.roadId)
        assertTrue(bridge.startOffsetMeters!! < 20.0)
        assertTrue(bridge.endOffsetMeters!! in 580.0..610.0)
        val animal = analysis.hazards.first { it.type == HazardType.ANIMAL_CROSSING }
        assertEquals("animal_crossing", animal.attributes["hazard"])
        val crossing = analysis.hazards.first { it.type == HazardType.RAILWAY_CROSSING }
        assertEquals(900.0, crossing.startOffsetMeters!!, 25.0)
        assertEquals(900.0, crossing.endOffsetMeters!!, 25.0)
        assertEquals(HazardSource.OSM_TAG, crossing.source)
        val gravel = analysis.hazards.first { it.type == HazardType.GRAVEL_ROAD }
        assertTrue(gravel.startOffsetMeters!! in 600.0..650.0)
        val inferredSharp = analysis.hazards.filter { it.type == HazardType.SHARP_BEND || it.type == HazardType.HAIRPIN }
        assertTrue(inferredSharp.isNotEmpty())
        assertTrue(inferredSharp.all { it.mapping == MappingStatus.INFERRED && it.source == HazardSource.GEOMETRY_ANALYSIS })
        assertTrue(inferredSharp.all { it.relatedCurveId != null })
        // Curve hazards are linked back onto the curve.
        assertTrue(c2.relatedHazardIds.isNotEmpty())
        // Descent before sharp curve is tied to the sharp curve.
        val descentHazard = analysis.hazards.first { it.type == HazardType.DESCENT_BEFORE_SHARP_CURVE }
        assertEquals(c2.id, descentHazard.relatedCurveId)
        assertEquals(HazardCategory.ELEVATION, descentHazard.category)
        assertTrue(analysis.hazards.any { it.type == HazardType.STEEP_DESCENT && it.startOffsetMeters!! in 300.0..450.0 })

        // Maneuvers
        assertEquals(3, analysis.maneuvers.size)
        assertEquals("Vire à direita na Estrada B", analysis.maneuvers[1].instruction)
        assertEquals(296.0, analysis.maneuvers[0].endOffsetMeters, 1e-9)

        // Elevation
        assertTrue(analysis.dataQuality.elevationAvailable)
        assertTrue(analysis.dataQuality.corridorAvailable)
        assertTrue(analysis.dataQuality.matchedWayFraction > 0.9)
        assertTrue("coverage ${analysis.dataQuality.speedLimitCoverageFraction}", analysis.dataQuality.speedLimitCoverageFraction in 0.4..0.6)
        val profile = analysis.elevationProfile!!
        assertTrue(profile.totalDescentMeters > 25.0)
        assertEquals(72.0, profile.minElevationMeters, 1.0)
        assertTrue(analysis.diagnostics!!.resampledPointCount > 100)
    }

    @Test
    fun geometryOnlyAnalysisStillDetectsCurvesAndReportsMissingData() {
        val geometry = buildRoute()
        val analysis = RouteAnalyzer().analyze(request(geometry, withExtras = false))
        assertEquals(2, analysis.curves.size)
        assertTrue(analysis.curves.isNotEmpty())
        assertTrue(analysis.curves.all { it.roadName == null && it.maxspeedKph == null && it.curve.elevationStartMeters == null })
        assertTrue(analysis.hazards.any { it.type == HazardType.SHARP_BEND || it.type == HazardType.HAIRPIN })
        assertFalse(analysis.hazards.any { it.source == HazardSource.OSM_TAG })
        assertFalse(analysis.hazards.any { it.category == HazardCategory.ELEVATION })
        assertFalse(analysis.dataQuality.corridorAvailable)
        assertFalse(analysis.dataQuality.elevationAvailable)
        assertTrue(analysis.dataQuality.warnings.containsAll(listOf("corridor_missing", "elevation_unavailable")))
        assertNull(analysis.speedLimitAt(100.0))
        assertNull(analysis.elevationProfile)
        assertTrue(analysis.roadSegments.isEmpty())
    }

    @Test
    fun elevationAbsentWhenOnlyNullSamples() {
        val geometry = buildRoute()
        val total = Polyline.lengthMeters(geometry)
        val req = RouteAnalysisRequest(
            routeId = "null-elev", geometry = geometry, corridor = null,
            elevationSamples = listOf(ElevationSample(0.0, 50.0), null, null, ElevationSample(total, 51.0)),
        )
        val analysis = RouteAnalyzer().analyze(req)
        assertFalse(analysis.dataQuality.elevationAvailable)
        assertTrue(analysis.dataQuality.warnings.contains("elevation_unavailable"))
        assertNull(analysis.elevationProfile)
    }

    @Test
    fun cachedAnalyzerReusesAnalysesAndInvalidatesOnChanges() {
        val geometry = buildRoute()
        val cached = CachedRouteAnalyzer()
        val req = request(geometry)
        val a = cached.analyze(req)
        val b = cached.analyze(req.copy())
        assertSame(a, b)
        assertEquals(1, cached.cache.size())
        // Changed geometry (shifted route) yields a different key and a new analysis.
        val otherGeometry = geometry.map { GeoMath.destination(it, 90.0, 3.0) }
        val other = cached.analyze(req.copy(geometry = otherGeometry))
        assertFalse(other === a)
        assertEquals(2, cached.cache.size())
        // Different elevation changes the key.
        val noElev = cached.analyze(req.copy(elevationSamples = req.elevationSamples!!.map { it?.copy(elevationMeters = it.elevationMeters + 0.1) }))
        assertEquals(3, cached.cache.size())
        assertTrue(noElev.curves.isNotEmpty())
        // Cache eviction keeps the bound.
        val small = CachedRouteAnalyzer(cache = RouteAnalysisCache(maxEntries = 2))
        assertNotNull(small.analyze(req))
        assertNotNull(small.analyze(req.copy(routeId = "r2")))
        assertNotNull(small.analyze(req.copy(routeId = "r3")))
        assertEquals(2, small.cache.size())
        small.cache.clear()
        assertEquals(0, small.cache.size())
    }

    @Test
    fun routeCurveWithSteepDescentIsRecognizedAsDemandingCombination() {
        val geometry = buildRoute()
        val analysis = RouteAnalyzer().analyze(request(geometry))
        val steepCurve = analysis.curves.first { it.curve.category == CurveCategory.VERY_SHARP }
        assertTrue(steepCurve.curve.shape == CurveShape.CONSTANT_RADIUS || steepCurve.curve.shape == CurveShape.HAIRPIN)
        val hazards = analysis.hazards.filter { it.relatedCurveId == steepCurve.id }.map { it.type }
        assertTrue(hazards.contains(HazardType.DESCENT_BEFORE_SHARP_CURVE))
    }
}
