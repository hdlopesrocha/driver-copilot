package com.roadcopilot.app.navigation

import com.roadcopilot.copilot.CopilotSnapshot
import com.roadcopilot.copilot.NextCurveUi
import com.roadcopilot.copilot.NextHazardUi
import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.curve.CurveDirection
import com.roadcopilot.curve.CurveProvenance
import com.roadcopilot.curve.CurveSegment
import com.roadcopilot.curve.CurveShape
import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.hazard.HazardSeverity
import com.roadcopilot.hazard.HazardType
import com.roadcopilot.navigation.NavigationManeuver
import com.roadcopilot.navigation.ManeuverLifecycle
import com.roadcopilot.navigation.NavigationSnapshot
import com.roadcopilot.navigation.NavigationState
import com.roadcopilot.road.DataQuality
import com.roadcopilot.road.RouteAnalysis
import com.roadcopilot.road.RouteCurve
import com.roadcopilot.road.RouteManeuver
import com.roadcopilot.road.RouteRoadSegment
import com.roadcopilot.routing.ManeuverModifier
import com.roadcopilot.routing.ManeuverType
import com.roadcopilot.routing.Route
import com.roadcopilot.routing.RoutingProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarNavigationStateMapperTest {
    private val origin = GeoPoint(38.70, -9.14)
    private fun pointAt(m: Double) = GeoMath.destination(origin, 90.0, m)

    private val geometry = (0..100).map { pointAt(it * 10.0) }
    private val route = Route(
        providerId = "test", profile = RoutingProfile.CAR, geometry = geometry,
        distanceMeters = 1_000.0, durationSeconds = 100.0, steps = emptyList(),
    )

    private val analysis: RouteAnalysis
        get() {
            val curve = RouteCurve(
                CurveSegment(
                    id = "c1", roadId = "r", start = pointAt(300.0), end = pointAt(360.0),
                    entry = pointAt(300.0), exit = pointAt(360.0), direction = CurveDirection.RIGHT,
                    category = CurveCategory.SHARP, baseCategory = CurveCategory.SHARP,
                    shape = CurveShape.CONSTANT_RADIUS, lengthMeters = 60.0, minRadiusMeters = 60.0,
                    avgRadiusMeters = 60.0, maxCurvature = 1.0 / 60.0, totalHeadingChangeDeg = 60.0,
                    confidence = 0.9, provenance = CurveProvenance.OSM_ROUTE_GEOMETRY,
                    startOffsetMeters = 300.0, endOffsetMeters = 360.0,
                ),
            )
            return RouteAnalysis(
                routeId = "r", analysisVersion = 1, geometry = geometry, distanceMeters = 1_000.0,
                curves = listOf(curve), sequences = emptyList(), hazards = emptyList(),
                maneuvers = listOf(
                    RouteManeuver(1, "Vire à direita na Rua B", ManeuverType.TURN, ManeuverModifier.RIGHT, "Rua B", 100.0, 300.0, 400.0),
                ),
                roadSegments = listOf(RouteRoadSegment("seg", 1L, "Rua A", "primary", 50.0, "asphalt", null, 0.0, 1_000.0, 0.9)),
                elevationProfile = null, elevationAnalysis = null,
                dataQuality = DataQuality(true, 1.0, 1.0, false),
            )
        }

    private fun snapshot(
        state: NavigationState = NavigationState.NAVIGATING,
        progress: Double = 200.0,
        generation: Long = 1L,
        deadReckoned: Boolean = false,
        routeConfidence: Double = 0.9,
        gpsConfidence: Double = 0.9,
    ) = NavigationSnapshot(
        version = 3L, sessionId = "s1", routeGeneration = generation, routeId = "r", state = state,
        gpsTimestampMillis = 1_000L, rawPosition = pointAt(progress), filteredPosition = pointAt(progress),
        gpsAccuracyMeters = 4.0, speedMps = 10.0, speedConfidence = 0.9, headingDegrees = 90.0,
        filteredHeadingDegrees = 90.0, matchedPosition = pointAt(progress), matchedSegmentIndex = 5,
        distanceAlongRouteMeters = progress, remainingRouteDistanceMeters = 1_000.0 - progress,
        lateralDistanceMeters = 0.0, routeMatchConfidence = routeConfidence, gpsConfidence = gpsConfidence,
        currentRoadName = "Rua A", nextManeuver = NavigationManeuver(
            maneuverId = "m1", stepIndex = 1, instruction = "Vire à direita na Rua B",
            type = ManeuverType.TURN, modifier = ManeuverModifier.RIGHT, roadName = "Rua B",
            startOffsetMeters = 300.0, endOffsetMeters = 400.0, distanceMeters = 100.0,
            lifecycle = ManeuverLifecycle.IMMINENT,
        ), distanceToNextManeuverMeters = 100.0, routeDirectionDegrees = 90.0,
        upcomingEvents = emptyList(), offRouteStreak = 0, deadReckoned = deadReckoned,
        arrived = state == NavigationState.ARRIVED, routeDistanceMeters = 1_000.0,
    )

    private fun copilot(
        curve: NextCurveUi? = null, hazard: NextHazardUi? = null,
    ) = CopilotSnapshot(
        timestampMillis = 1_000L, routeGeneration = 1L, progressMeters = 200.0,
        nextCurve = curve, nextHazard = hazard, nextManeuver = null,
    )

    private fun baseInputs(
        snap: NavigationSnapshot? = snapshot(),
        copilot: CopilotSnapshot? = copilot(),
    ) = AutoNavigationInputs(
        snapshot = snap, analysis = analysis, route = route, copilotSnapshot = copilot,
        destinationName = "Porto", profileName = "Normal", active = true,
        speedKmh = 54.0, speedSourceLabel = "GPS", nowMillis = 10_000L,
    )

    @Test
    fun mapsAuthoritativeSnapshotAndGuidanceToCarState() {
        val mapping = CarNavigationStateMapper.map(baseInputs())
        val state = mapping.state
        assertTrue(state.active)
        assertEquals("Porto", state.destinationName)
        assertEquals("Vire à direita na Rua B", state.instruction)
        assertEquals(100.0, state.distanceToManeuverMeters!!, 1e-6)
        assertEquals(800.0, state.remainingDistanceMeters, 1e-6)
        assertEquals(80.0, state.remainingDurationSeconds, 1e-6)
        assertEquals(10_000L + 80_000L, state.etaMillis)
        assertEquals(54.0, state.speedKmh!!, 1e-6)
        assertEquals(50.0, state.speedLimitKmh!!, 1e-6)
        assertEquals(200.0, state.progressMeters, 1e-6)
        assertEquals("Rua A", state.currentRoadName)
        assertEquals("GPS", state.speedSourceLabel)
        assertEquals(1_000.0, state.routeDistanceMeters, 1e-6)
        assertTrue(state.routeGeometry.isNotEmpty())
    }

    @Test
    fun includesCurveAndHazardTextsAndOnlyAlertsOncePerHazard() {
        val curve = NextCurveUi(
            curveId = "c1", category = CurveCategory.SHARP, direction = CurveDirection.RIGHT,
            distanceToEntryMeters = 100.0, minRadiusMeters = 60.0, insideCurve = false,
        )
        val hazard = NextHazardUi(
            hazardId = "h1", type = HazardType.NARROW_BRIDGE, distanceMeters = 250.0,
            severity = "HIGH", explicitlyMapped = true,
        )
        val first = CarNavigationStateMapper.map(baseInputs(copilot = copilot(curve, hazard)))
        assertEquals("Curva apertada à direita em 100 m", first.state.nextCurveText)
        assertEquals(0.3f, first.state.nextCurveFraction!!, 1e-4f)
        assertEquals("Ponte estreita a 250 m", first.state.nextHazardText)
        assertEquals(0.45f, first.state.nextHazardFraction!!, 1e-4f)
        assertEquals("h1", first.alertHazardId)
        assertEquals("Perigo na estrada", first.state.alertTitle)
        assertNotNull(first.state.alertText)

        val second = CarNavigationStateMapper.map(
            baseInputs(copilot = copilot(curve, hazard)).copy(previousAlertHazardId = first.alertHazardId),
        )
        assertNull(second.state.alertTitle)
        assertEquals(first.alertHazardId, second.alertHazardId)
        assertEquals(1_001L, second.state.alertId)
    }

    @Test
    fun suppressesGuidanceOffRouteReroutingGpsLossAndArrival() {
        for (state in listOf(NavigationState.OFF_ROUTE, NavigationState.REROUTING)) {
            val mapping = CarNavigationStateMapper.map(baseInputs(snap = snapshot(state = state)))
            assertEquals("Fora da rota, a recalcular", mapping.state.instruction)
            assertNull(mapping.state.distanceToManeuverMeters)
            assertFalse(mapping.state.active.not())
        }
        val degraded = CarNavigationStateMapper.map(
            baseInputs(snap = snapshot(state = NavigationState.GPS_DEGRADED, deadReckoned = true, routeConfidence = 0.2)),
        )
        assertNull(degraded.state.distanceToManeuverMeters)
        assertEquals("Siga em frente", degraded.state.instruction)

        val curve = NextCurveUi(
            curveId = "c1", category = CurveCategory.SHARP, direction = CurveDirection.RIGHT,
            distanceToEntryMeters = 10.0, minRadiusMeters = 60.0, insideCurve = false,
        )
        val arrived = CarNavigationStateMapper.map(
            baseInputs(snap = snapshot(state = NavigationState.ARRIVED, progress = 990.0), copilot = copilot(curve)),
        )
        assertEquals("Chegou ao destino", arrived.state.instruction)
        assertNull(arrived.state.distanceToManeuverMeters)
        assertNull(arrived.state.nextCurveText)
        assertNull(arrived.state.nextHazardText)
        assertEquals(10_000L, arrived.state.etaMillis)
    }

    @Test
    fun inactiveOrMissingSnapshotPublishesInactiveBridgeState() {
        val inactive = CarNavigationStateMapper.map(baseInputs().copy(active = false))
        assertFalse(inactive.state.active)
        val missing = CarNavigationStateMapper.map(baseInputs().copy(snapshot = null))
        assertFalse(missing.state.active)
        assertEquals("h1", CarNavigationStateMapper.map(baseInputs(snap = null).copy(previousAlertHazardId = "h1")).alertHazardId)
    }
}
