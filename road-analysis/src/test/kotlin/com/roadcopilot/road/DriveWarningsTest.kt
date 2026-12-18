package com.roadcopilot.road

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.curve.CurveDirection
import com.roadcopilot.curve.CurveProvenance
import com.roadcopilot.curve.CurveSegment
import com.roadcopilot.curve.CurveShape
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.hazard.Hazard
import com.roadcopilot.hazard.HazardSeverity
import com.roadcopilot.hazard.HazardSource
import com.roadcopilot.hazard.HazardType
import com.roadcopilot.hazard.MappingStatus
import com.roadcopilot.routing.ManeuverModifier
import com.roadcopilot.routing.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DriveWarningsTest {
    private val p = GeoPoint(38.70, -9.14)

    private fun curve(
        id: String, direction: CurveDirection, category: CurveCategory, shape: CurveShape,
        start: Double, end: Double,
    ): RouteCurve = RouteCurve(
        curve = CurveSegment(
            id = id, roadId = "way-1", start = p, end = p, entry = p, exit = p,
            direction = direction, category = category, baseCategory = category, shape = shape,
            lengthMeters = end - start, minRadiusMeters = 80.0, avgRadiusMeters = 100.0, maxCurvature = 0.01,
            totalHeadingChangeDeg = 45.0, confidence = 0.9, provenance = CurveProvenance.OSM_ROUTE_GEOMETRY,
            startOffsetMeters = start, endOffsetMeters = end,
        ),
    )

    private fun analysis(
        curves: List<RouteCurve>, hazards: List<Hazard> = emptyList(), maneuvers: List<RouteManeuver> = emptyList(),
        speedLimit: Double? = null,
    ): RouteAnalysis = RouteAnalysis(
        routeId = "r", analysisVersion = 1, geometry = listOf(p, p), distanceMeters = 2000.0,
        curves = curves, sequences = emptyList(), hazards = hazards, maneuvers = maneuvers,
        roadSegments = if (speedLimit != null) listOf(
            RouteRoadSegment("seg", 1L, "Rua", "primary", speedLimit, null, null, 0.0, 2000.0, 0.9),
        ) else emptyList(),
        elevationProfile = null, elevationAnalysis = null,
        dataQuality = DataQuality(true, 1.0, if (speedLimit != null) 1.0 else 0.0, false),
    )

    @Test
    fun selectsNextCurveAndNextOppositeCounterCurveWithSymbolicStrength() {
        val curves = listOf(
            curve("c1", CurveDirection.RIGHT, CurveCategory.MODERATE, CurveShape.CONSTANT_RADIUS, 100.0, 160.0),
            curve("c2", CurveDirection.RIGHT, CurveCategory.SLIGHT, CurveShape.CONSTANT_RADIUS, 200.0, 240.0),
            curve("c3", CurveDirection.LEFT, CurveCategory.SHARP, CurveShape.TIGHTENING, 260.0, 340.0),
        )
        val result = DriveWarningSelector.select(analysis(curves), progressMeters = 40.0)
        val next = result.nextCurve!!
        assertEquals("c1", next.curveId)
        assertEquals(CurveDirection.RIGHT, next.direction)
        assertEquals(60.0, next.distanceMeters, 0.1)
        assertEquals(3, next.strength)
        val counter = result.nextCounterCurve!!
        assertEquals("c3", counter.curveId)
        assertEquals(CurveDirection.LEFT, counter.direction)
        assertEquals(220.0, counter.distanceMeters, 0.1)
        assertEquals(4, counter.strength)

        val inside = DriveWarningSelector.select(analysis(curves), progressMeters = 130.0)
        assertEquals("c1", inside.nextCurve!!.curveId)
        assertEquals(0.0, inside.nextCurve!!.distanceMeters, 0.1)
        assertEquals(true, inside.nextCurve!!.insideCurve)
        // Still the next opposite-direction curve after c1.
        assertEquals("c3", inside.nextCounterCurve!!.curveId)
    }

    @Test
    fun hairpinIsAlwaysMaximumStrengthAndHazardsManeuverAndLimitAreSelected() {
        val curves = listOf(
            curve("hairpin", CurveDirection.LEFT, CurveCategory.SHARP, CurveShape.HAIRPIN, 150.0, 210.0),
        )
        val hazards = listOf(
            Hazard(
                id = "h1", type = HazardType.FORD, severity = HazardSeverity.HIGH, confidence = 0.9,
                source = HazardSource.OSM_TAG, mapping = MappingStatus.EXPLICITLY_MAPPED,
                roadId = null, location = p, startOffsetMeters = 300.0, endOffsetMeters = 320.0,
            ),
            Hazard(
                id = "h2", type = HazardType.STEEP_DESCENT, severity = HazardSeverity.MEDIUM, confidence = 0.8,
                source = HazardSource.ELEVATION_ANALYSIS, mapping = MappingStatus.INFERRED,
                roadId = null, location = p, startOffsetMeters = 500.0, endOffsetMeters = 500.0,
            ),
            Hazard(
                id = "h3", type = HazardType.MUD_ROAD, severity = HazardSeverity.HIGH, confidence = 0.9,
                source = HazardSource.OSM_TAG, mapping = MappingStatus.EXPLICITLY_MAPPED,
                roadId = null, location = p, startOffsetMeters = 900.0, endOffsetMeters = 900.0,
            ),
        )
        val maneuvers = listOf(
            RouteManeuver(
                stepIndex = 1, instruction = "Vire à direita", type = ManeuverType.TURN,
                modifier = ManeuverModifier.RIGHT, roadName = "Rua B", distanceMeters = 100.0,
                startOffsetMeters = 400.0, endOffsetMeters = 500.0, exitNumber = null,
            ),
        )
        val result = DriveWarningSelector.select(
            analysis(curves, hazards, maneuvers, speedLimit = 70.0), progressMeters = 100.0,
        )
        assertEquals(5, result.nextCurve!!.strength)
        assertEquals(50.0, result.nextCurve!!.distanceMeters, 0.1)
        assertNull(result.nextCounterCurve)
        assertEquals(listOf("h1", "h2"), result.hazards.map { it.hazardId })
        assertEquals(200.0, result.hazards.first().distanceMeters, 0.1)
        assertNotNull(result.nextManeuver)
        assertEquals(ManeuverType.TURN, result.nextManeuver!!.type)
        assertEquals(ManeuverModifier.RIGHT, result.nextManeuver!!.modifier)
        assertEquals(300.0, result.nextManeuver!!.distanceMeters, 0.1)
        assertEquals(70.0, result.speedLimitKph!!, 0.01)
    }
}
