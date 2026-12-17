package com.roadcopilot.hazard

import com.roadcopilot.curve.CurveAnalysisConfig
import com.roadcopilot.curve.CurveAnalyzer
import com.roadcopilot.curve.CurveProvenance
import com.roadcopilot.curve.RoadGeometry
import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import com.roadcopilot.geo.toDegrees
import com.roadcopilot.geo.toRadians

class OsmTagExtractionTest {
    private fun tags(vararg pairs: Pair<String, String>) = RoadTags(mapOf(*pairs))

    @Test
    fun parsesSpeedLimitsAndUnits() {
        assertEquals(50.0, OsmTagExtractor.parseSpeedKph("50")!!, 1e-9)
        assertEquals(50.0, OsmTagExtractor.parseSpeedKph("50 km/h")!!, 1e-9)
        assertEquals(48.3, OsmTagExtractor.parseSpeedKph("30 mph")!!, 0.1)
        assertEquals(30.0, OsmTagExtractor.parseSpeedKph("30")!!, 1e-9)
        assertNull(OsmTagExtractor.parseSpeedKph("none"))
        assertNull(OsmTagExtractor.parseSpeedKph("walk"))
        assertNull(OsmTagExtractor.parseSpeedKph("PT:urban"))
        assertNull(OsmTagExtractor.parseSpeedKph("50;70"))
        assertNull(OsmTagExtractor.parseSpeedKph(null))
        assertNull(OsmTagExtractor.parseSpeedKph("signals"))
    }

    @Test
    fun parsesDimensionsAndFlags() {
        assertEquals(3.5, OsmTagExtractor.parseLengthMeters("3.5")!!, 1e-9)
        assertEquals(4.0, OsmTagExtractor.parseLengthMeters("4 m")!!, 1e-9)
        assertEquals(3.5, OsmTagExtractor.parseLengthMeters("350 cm")!!, 1e-9)
        assertEquals(3.048, OsmTagExtractor.parseLengthMeters("10'")!!, 0.01)
        assertNull(OsmTagExtractor.parseLengthMeters("narrow"))
        val attrs = OsmTagExtractor.attributes(
            tags(
                "highway" to "secondary", "name" to "Estrada Nacional", "maxspeed" to "80", "surface" to "asphalt",
                "width" to "3.2", "lanes" to "1", "oneway" to "-1", "bridge" to "yes", "incline" to "7%",
            ),
        )
        assertEquals("secondary", attrs.highwayClass)
        assertEquals("Estrada Nacional", attrs.name)
        assertEquals(80.0, attrs.maxspeedKph!!, 1e-9)
        assertEquals("asphalt", attrs.surface)
        assertEquals(3.2, attrs.widthMeters!!, 1e-9)
        assertEquals(1, attrs.lanes)
        assertEquals(true, attrs.oneway)
        assertTrue(attrs.onewayReversed)
        assertEquals(true, attrs.bridge)
        assertEquals(7.0, attrs.inclinePercent!!, 1e-9)
        assertEquals(true, attrs.isPaved)
        assertNull(attrs.tunnel)
        assertNull(attrs.junction)
    }

    @Test
    fun unknownAttributesRemainNull() {
        val attrs = OsmTagExtractor.attributes(tags("highway" to "residential"))
        assertNull(attrs.maxspeedKph)
        assertNull(attrs.surface)
        assertNull(attrs.widthMeters)
        assertNull(attrs.lanes)
        assertNull(attrs.oneway)
        assertNull(attrs.isPaved)
        assertNull(attrs.inclinePercent)
        assertFalse(attrs.roundabout)
    }

    @Test
    fun extractsExplicitWayHazards() {
        val p = GeoPoint(38.72, -9.14)
        val way = OsmWay(
            101, listOf(p, GeoMath.destination(p, 90.0, 100.0)),
            tags(
                "highway" to "unclassified", "railway" to "level_crossing", "ford" to "yes",
                "surface" to "gravel", "smoothness" to "bad", "traffic_calming" to "bump",
            ),
        )
        val hazards = OsmTagExtractor.hazardsFromWay(way)
        val types = hazards.map { it.type }.toSet()
        assertTrue(types.containsAll(setOf(HazardType.RAILWAY_CROSSING, HazardType.FORD, HazardType.GRAVEL_ROAD, HazardType.POOR_SURFACE, HazardType.SPEED_BUMP)))
        assertTrue(hazards.all { it.mapping == MappingStatus.EXPLICITLY_MAPPED && it.source == HazardSource.OSM_TAG })
        val crossing = hazards.first { it.type == HazardType.RAILWAY_CROSSING }
        assertEquals(HazardSeverity.HIGH, crossing.severity)
        assertTrue(crossing.confidence >= 0.9)
    }

    @Test
    fun extractsNarrowBridgeAndSingleLaneAndRoundabout() {
        val p = GeoPoint(38.72, -9.14)
        val line = listOf(p, GeoMath.destination(p, 0.0, 80.0))
        val bridge = OsmTagExtractor.hazardsFromWay(
            OsmWay(1, line, tags("highway" to "tertiary", "bridge" to "yes", "width" to "3.4", "lanes" to "1")),
        )
        assertTrue(bridge.any { it.type == HazardType.NARROW_BRIDGE && it.severity == HazardSeverity.HIGH })
        assertTrue(bridge.any { it.type == HazardType.NARROW_ROAD })
        assertTrue(bridge.any { it.type == HazardType.SINGLE_LANE_ROAD })
        val wideBridge = OsmTagExtractor.hazardsFromWay(
            OsmWay(2, line, tags("highway" to "primary", "bridge" to "yes", "width" to "9", "lanes" to "2")),
        )
        assertFalse(wideBridge.any { it.type == HazardType.NARROW_BRIDGE })
        val roundabout = OsmTagExtractor.hazardsFromWay(
            OsmWay(3, line, tags("highway" to "primary", "junction" to "roundabout", "lanes" to "1")),
        )
        assertTrue(roundabout.any { it.type == HazardType.ROUNDABOUT })
        assertFalse(roundabout.any { it.type == HazardType.SINGLE_LANE_ROAD })
    }

    @Test
    fun hazardTagsAndEnvironmentalSigns() {
        val p = GeoPoint(38.72, -9.14)
        val line = listOf(p, GeoMath.destination(p, 90.0, 50.0))
        val way = OsmTagExtractor.hazardsFromWay(
            OsmWay(9, line, tags("highway" to "track", "hazard" to "animal_crossing", "hazard:falling_rocks" to "yes", "natural" to "landslide", "surface" to "mud")),
        )
        val types = way.map { it.type }.toSet()
        assertTrue(types.contains(HazardType.ANIMAL_CROSSING))
        assertTrue(types.contains(HazardType.FALLING_ROCKS))
        assertTrue(types.contains(HazardType.LANDSLIDE))
        assertTrue(types.contains(HazardType.MUD_ROAD))
        val animal = way.first { it.type == HazardType.ANIMAL_CROSSING }
        assertEquals(HazardSource.OSM_TAG, animal.source)
        assertEquals(MappingStatus.EXPLICITLY_MAPPED, animal.mapping)
    }

    @Test
    fun nodeHazards() {
        val p = GeoPoint(38.72, -9.14)
        val crossing = OsmTagExtractor.hazardsFromNode(OsmNode(5, p, tags("railway" to "level_crossing")))
        assertEquals(listOf(HazardType.RAILWAY_CROSSING), crossing.map { it.type })
        val pedestrian = OsmTagExtractor.hazardsFromNode(OsmNode(6, p, tags("highway" to "crossing", "crossing" to "zebra")))
        assertEquals(listOf(HazardType.PEDESTRIAN_CROSSING), pedestrian.map { it.type })
        assertNull(OsmTagExtractor.hazardsFromNode(OsmNode(7, p, tags("highway" to "speed_camera"))).firstOrNull())
    }
}

class ElevationProfileAnalyzerTest {
    private val analyzer = ElevationProfileAnalyzer()

    private fun profile(points: List<Pair<Double, Double>>): List<ElevationSample> =
        points.map { ElevationSample(it.first, it.second) }

    @Test
    fun flatRoadHasNoSteepSections() {
        val samples = (0..20).map { ElevationSample(it * 25.0, 100.0) }
        val analysis = analyzer.analyze(samples)
        assertTrue(analysis.available)
        assertTrue(analysis.sections.none { it.type == HazardType.STEEP_DESCENT || it.type == HazardType.STEEP_CLIMB })
        assertEquals(0.0, analysis.profile!!.totalAscentMeters, 1e-9)
    }

    @Test
    fun constantGradientComputedCorrectly() {
        // 8% descent over 500 m: elevation drops 40 m.
        val samples = (0..20).map { ElevationSample(it * 25.0, 400.0 - it * 25.0 * 0.08) }
        val analysis = analyzer.analyze(samples)
        val p = analysis.profile!!
        assertEquals(-8.0, p.gradientAt(250.0)!!, 0.4)
        val descent = analysis.sections.filter { it.type == HazardType.STEEP_DESCENT }
        assertTrue("sections ${analysis.sections}", descent.size == 1)
        assertTrue("length ${descent[0].lengthMeters}", descent[0].lengthMeters >= 150.0)
        assertEquals(-8.0, descent[0].meanGradientPercent, 0.6)
        assertEquals(40.0, p.totalDescentMeters, 0.5)
        assertEquals(0.0, p.totalAscentMeters, 1e-6)
    }

    @Test
    fun steepClimbAndDescentWithMountainRoad() {
        val samples = mutableListOf<ElevationSample>()
        // 0-500 m climb at 9%, flat 500-700, 700-1400 descent at -7%.
        for (i in 0..56) {
            val d = i * 25.0
            val e = when {
                d <= 500.0 -> 100.0 + d * 0.09
                d <= 700.0 -> 145.0
                else -> 145.0 - (d - 700.0) * 0.07
            }
            samples.add(ElevationSample(d, e))
        }
        val analysis = analyzer.analyze(samples)
        assertTrue(analysis.sections.any { it.type == HazardType.STEEP_CLIMB })
        assertTrue(analysis.sections.any { it.type == HazardType.STEEP_DESCENT })
        val climb = analysis.sections.first { it.type == HazardType.STEEP_CLIMB }
        assertEquals(HazardSeverity.MEDIUM, if (abs(climb.extremeGradientPercent) >= 9.0) HazardSeverity.MEDIUM else HazardSeverity.LOW)
        val p = analysis.profile!!
        assertTrue(p.totalAscentMeters > 40.0)
        assertTrue(p.totalDescentMeters > 40.0)
        val start = samples.first().let { GeoPoint(38.7, -9.1) }
        val mountain = ElevationHazards.mountainRoad(analysis, { GeoMath.destination(start, 90.0, it) }, curveCount = 5, sharpCurveCount = 0)
        assertNotNull(mountain)
        assertEquals(HazardType.MOUNTAIN_ROAD, mountain!!.type)
        assertEquals(MappingStatus.INFERRED, mountain.mapping)
        assertNull(ElevationHazards.mountainRoad(analysis, { start }, curveCount = 1, sharpCurveCount = 0))
    }

    @Test
    fun abruptGradientChangeDetected() {
        val samples = mutableListOf<ElevationSample>()
        var elevation = 200.0
        for (i in 0..40) {
            val d = i * 20.0
            val gradient = if (d < 400.0) 0.0 else -0.09
            elevation += gradient * 20.0 * (if (i == 0) 0.0 else 1.0)
            samples.add(ElevationSample(d, elevation))
        }
        val analysis = analyzer.analyze(samples)
        assertTrue(analysis.sections.any { it.type == HazardType.ABRUPT_GRADIENT_CHANGE })
        assertTrue(analysis.sections.any { it.type == HazardType.STEEP_DESCENT })
    }

    @Test
    fun insufficientElevationDataIsUnknown() {
        val none = analyzer.analyze(emptyList())
        assertFalse(none.available)
        assertTrue(none.warnings.contains("elevation_unavailable"))
        val two = analyzer.analyze(profile(listOf(0.0 to 10.0, 5.0 to 11.0)))
        assertFalse(two.available)
        val withNulls = analyzer.analyze(listOf(ElevationSample(0.0, 10.0), null, ElevationSample(30.0, 12.0), null, ElevationSample(60.0, 14.0)))
        assertTrue(withNulls.available)
    }

    @Test
    fun elevationHazardsCarryOffsetsAndCoordinates() {
        val samples = (0..30).map { ElevationSample(it * 25.0, 300.0 - it * 25.0 * 0.08) }
        val analysis = analyzer.analyze(samples)
        val origin = GeoPoint(38.7, -9.1)
        val hazards = ElevationHazards.fromAnalysis(analysis, "route-1", { GeoMath.destination(origin, 90.0, it) }, routeOffsetMeters = 100.0)
        val descent = hazards.first { it.type == HazardType.STEEP_DESCENT }
        assertTrue(descent.startOffsetMeters!! >= 100.0)
        assertTrue(descent.endOffsetMeters!! > descent.startOffsetMeters!!)
        assertEquals(MappingStatus.INFERRED, descent.mapping)
        assertEquals(HazardSource.ELEVATION_ANALYSIS, descent.source)
        assertTrue(descent.confidence in 0.5..0.9)
    }

    @Test
    fun descentBeforeSharpCurve() {
        val samples = (0..20).map { ElevationSample(it * 25.0, 500.0 - it * 25.0 * 0.08) }
        val profile = analyzer.analyze(samples).profile!!
        val origin = GeoPoint(38.7, -9.1)
        val curve = com.roadcopilot.curve.CurveSegment(
            id = "c1", roadId = "r", start = origin, end = origin, entry = origin, exit = origin,
            direction = com.roadcopilot.curve.CurveDirection.RIGHT, category = com.roadcopilot.curve.CurveCategory.SHARP,
            baseCategory = com.roadcopilot.curve.CurveCategory.SHARP, shape = com.roadcopilot.curve.CurveShape.CONSTANT_RADIUS,
            lengthMeters = 80.0, minRadiusMeters = 70.0, avgRadiusMeters = 75.0, maxCurvature = 0.014,
            totalHeadingChangeDeg = 60.0, confidence = 0.9, provenance = CurveProvenance.SYNTHETIC_TEST,
            startOffsetMeters = 400.0, endOffsetMeters = 480.0,
        )
        val hazard = ElevationHazards.descentBeforeSharpCurve(curve, profile, { GeoMath.destination(origin, 90.0, it) })
        assertNotNull(hazard)
        assertEquals(HazardType.DESCENT_BEFORE_SHARP_CURVE, hazard!!.type)
        assertEquals(HazardSeverity.HIGH, hazard.severity)
        assertEquals("c1", hazard.relatedCurveId)
        val moderate = curve.copy(category = com.roadcopilot.curve.CurveCategory.MODERATE)
        assertNull(ElevationHazards.descentBeforeSharpCurve(moderate, profile, { origin }))
    }
}

class HazardDetectorTest {
    private val analyzer = CurveAnalyzer(CurveAnalysisConfig())

    private fun line(length: Double): List<GeoPoint> {
        val start = GeoPoint(38.7, -9.1)
        return listOf(start, GeoMath.destination(start, 90.0, length))
    }

    @Test
    fun curveDerivedHazardsAreInferredWithCorrectOffsets() {
        // Build geometry: lead-in 40 m, sharp R=60 arc 70 deg, straight, very sharp R=20 arc 150 deg (hairpin-like)
        fun dest(p: GeoPoint, bearing: Double, d: Double) = GeoMath.destination(p, bearing, d)
        val start = GeoPoint(38.70, -9.14)
        val heading0 = 90.0
        var pos = start; var h = heading0
        val pts = mutableListOf(pos)
        fun straight(len: Double) { var r = len; while (r > 1e-9) { val ds = minOf(2.0, r); pos = dest(pos, h, ds); pts.add(pos); r -= ds } }
        fun arc(radius: Double, angleDeg: Double) {
            val sign = if (angleDeg >= 0) 1.0 else -1.0
            var rem = abs(toRadians(angleDeg) * radius)
            while (rem > 1e-9) { val ds = minOf(2.0, rem); h += sign * toDegrees(ds / radius); pos = dest(pos, h, ds); pts.add(pos); rem -= ds }
        }
        straight(40.0); arc(60.0, 70.0); straight(70.0); arc(-18.0, 170.0); straight(40.0)
        val result = analyzer.analyze(RoadGeometry("way-1", pts, CurveProvenance.OSM_WAY_GEOMETRY))
        assertEquals(2, result.curves.size)
        val hazards = HazardDetector.fromCurves(result.curves, result.sequences, routeOffsetMeters = 1000.0)
        val sharp = hazards.filter { it.type == HazardType.SHARP_BEND }
        val hairpins = hazards.filter { it.type == HazardType.HAIRPIN }
        assertTrue(hazards.all { it.mapping == MappingStatus.INFERRED && it.source == HazardSource.GEOMETRY_ANALYSIS })
        assertEquals(1, sharp.size)
        assertEquals(1, hairpins.size)
        assertTrue(hazards.any { it.startOffsetMeters!! > 1000.0 })
        assertTrue(hazards.filter { it.type == HazardType.HAIRPIN || it.type == HazardType.SHARP_BEND }.all { it.relatedCurveId != null })
        assertTrue(hazards.any { it.type == HazardType.CONSECUTIVE_BENDS })
    }

    @Test
    fun mergePrefersExplicitMappingAndCombinesIntervals() {
        val p = GeoPoint(38.7, -9.1)
        val inferred = Hazard(
            id = "geom:1", type = HazardType.SHARP_BEND, severity = HazardSeverity.MEDIUM, confidence = 0.7,
            source = HazardSource.GEOMETRY_ANALYSIS, mapping = MappingStatus.INFERRED, roadId = "r1", location = p,
            startOffsetMeters = 100.0, endOffsetMeters = 180.0, relatedCurveId = "c1",
        )
        val explicit = Hazard(
            id = "osm:1", type = HazardType.SHARP_BEND, severity = HazardSeverity.HIGH, confidence = 0.9,
            source = HazardSource.OSM_TAG, mapping = MappingStatus.EXPLICITLY_MAPPED, roadId = "r1", location = p,
            startOffsetMeters = 120.0, endOffsetMeters = 200.0, attributes = mapOf("hazard" to "curve"),
        )
        val far = inferred.copy(id = "geom:2", startOffsetMeters = 500.0, endOffsetMeters = 560.0)
        val otherType = inferred.copy(id = "geom:3", type = HazardType.TUNNEL, startOffsetMeters = 110.0, endOffsetMeters = 150.0)
        val merged = HazardDetector.merge(listOf(inferred, explicit, far, otherType))
        assertEquals("merged: $merged", 3, merged.size)
        val combined = merged.first { it.type == HazardType.SHARP_BEND && it.startOffsetMeters == 100.0 }
        assertEquals(MappingStatus.EXPLICITLY_MAPPED, combined.mapping)
        assertEquals(HazardSource.OSM_TAG, combined.source)
        assertEquals(HazardSeverity.HIGH, combined.severity)
        assertEquals(100.0, combined.startOffsetMeters!!, 1e-9)
        assertEquals(200.0, combined.endOffsetMeters!!, 1e-9)
        assertEquals("c1", combined.relatedCurveId)
        assertEquals("curve", combined.attributes["hazard"])
        // A hazard of a different type at the same location is never merged.
        assertTrue(merged.any { it.type == HazardType.TUNNEL })
        // The two sharp bends 380 m apart stay separate.
        assertEquals(2, merged.count { it.type == HazardType.SHARP_BEND })
    }

    @Test
    fun corridorWayHazardsMapToLocations() {
        val way = OsmWay(55, line(200.0), RoadTags(mapOf("highway" to "primary", "bridge" to "yes", "width" to "3.2", "name" to "Ponte Velha")))
        val hazards = OsmTagExtractor.hazardsFromWay(way)
        val bridge = hazards.first { it.type == HazardType.NARROW_BRIDGE }
        assertEquals("55", bridge.roadId)
        assertEquals("Ponte Velha", OsmTagExtractor.attributes(way.tags).name)
        assertNull(bridge.startOffsetMeters)
    }
}
