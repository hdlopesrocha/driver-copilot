package com.roadcopilot.routing

import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.Polyline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteGeometryTest {
    private val start = GeoPoint(38.70, -9.14)
    private fun pointAt(m: Double) = GeoMath.destination(start, 90.0, m)
    private fun geometry(total: Double = 1_000.0, step: Double = 10.0): List<GeoPoint> =
        (0..(total / step).toInt()).map { pointAt(it * step) }

    private fun step(
        index: Int, type: ManeuverType, start: Double, end: Double,
        point: GeoPoint? = null, geometry: List<GeoPoint> = emptyList(),
    ) = RouteStep(
        index = index, instruction = "step $index", distanceMeters = end - start, durationSeconds = 10.0,
        maneuverType = type, modifier = ManeuverModifier.STRAIGHT,
        startOffsetMeters = start, endOffsetMeters = end, geometry = geometry, maneuverPoint = point,
    )

    private fun route(steps: List<RouteStep>, geometry: List<GeoPoint>, distance: Double) = Route(
        providerId = "test", profile = RoutingProfile.CAR, geometry = geometry,
        distanceMeters = distance, durationSeconds = 60.0, steps = steps,
    )

    @Test
    fun reconcilesProviderOffsetsWithAuthoritativeGeometryLength() {
        val geometry = geometry(1_000.0)
        val route = route(
            steps = listOf(
                step(0, ManeuverType.DEPART, 0.0, 160.0),
                step(1, ManeuverType.TURN, 160.0, 400.0),
                step(2, ManeuverType.TURN, 400.0, 640.0),
                step(3, ManeuverType.ARRIVE, 640.0, 800.0),
            ),
            geometry = geometry, distance = 800.0,
        )
        val reconciled = RouteGeometryReconciler.reconcile(route)
        assertEquals(1_000.0, reconciled.distanceMeters, 0.5)
        assertEquals(1_000.0, Polyline.lengthMeters(reconciled.geometry), 0.5)
        assertEquals(4, reconciled.steps.size)
        assertEquals(0.0, reconciled.steps[0].startOffsetMeters, 1e-6)
        assertEquals(200.0, reconciled.steps[0].endOffsetMeters, 1e-6)
        assertEquals(200.0, reconciled.steps[1].startOffsetMeters, 1e-6)
        assertEquals(500.0, reconciled.steps[1].endOffsetMeters, 1e-6)
        assertEquals(500.0, reconciled.steps[2].startOffsetMeters, 1e-6)
        assertEquals(1_000.0, reconciled.steps[2].endOffsetMeters, 1e-6)
        assertEquals(ManeuverType.ARRIVE, reconciled.steps[3].maneuverType)
        assertEquals(1_000.0, reconciled.steps[3].startOffsetMeters, 1e-6)
        assertEquals(1_000.0, reconciled.steps[3].endOffsetMeters, 1e-6)
        for (i in reconciled.steps.indices) {
            assertEquals(i, reconciled.steps[i].index)
            assertEquals(
                reconciled.steps[i].endOffsetMeters - reconciled.steps[i].startOffsetMeters,
                reconciled.steps[i].distanceMeters, 1e-6,
            )
        }
    }

    @Test
    fun maneuverAnchorsCorrectDriftedProviderOffsetsMonotonically() {
        val geometry = geometry(1_000.0)
        val route = route(
            steps = listOf(
                step(0, ManeuverType.DEPART, 0.0, 200.0, point = pointAt(0.0)),
                // Provider claims 200 m but its own maneuver location is at 420 m on the geometry.
                step(1, ManeuverType.TURN, 200.0, 500.0, point = pointAt(420.0)),
                step(2, ManeuverType.TURN, 500.0, 800.0, point = pointAt(760.0)),
                step(3, ManeuverType.ARRIVE, 800.0, 1_000.0, point = pointAt(1_000.0)),
            ),
            geometry = geometry, distance = 1_000.0,
        )
        val reconciled = RouteGeometryReconciler.reconcile(route)
        assertEquals(420.0, reconciled.steps[1].startOffsetMeters, 12.0)
        assertEquals(760.0, reconciled.steps[2].startOffsetMeters, 12.0)
        for (i in 0 until reconciled.steps.size - 1) {
            assertTrue(reconciled.steps[i].endOffsetMeters <= reconciled.steps[i + 1].startOffsetMeters + 1e-6)
        }
        assertNotNull(reconciled.steps[1].maneuverPoint)
    }

    @Test
    fun missingStepsAndDegeneratePointsAreRepairedExplicitly() {
        val geometry = listOf(pointAt(0.0), pointAt(0.0), pointAt(100.0), pointAt(100.0), pointAt(300.0), pointAt(300.0))
        val departOnly = route(
            steps = listOf(step(0, ManeuverType.TURN, 0.0, 300.0)),
            geometry = geometry, distance = 300.0,
        )
        val reconciled = RouteGeometryReconciler.reconcile(departOnly)
        assertEquals(listOf(pointAt(0.0), pointAt(100.0), pointAt(300.0)), reconciled.geometry)
        assertEquals(ManeuverType.DEPART, reconciled.steps.first().maneuverType)
        assertEquals(ManeuverType.ARRIVE, reconciled.steps.last().maneuverType)
        assertEquals(300.0, reconciled.steps.last().startOffsetMeters, 0.5)
        assertEquals(300.0, reconciled.steps.last().endOffsetMeters, 0.5)

        val noSteps = route(emptyList(), geometry, distance = 10.0)
        val synthesized = RouteGeometryReconciler.reconcile(noSteps)
        assertEquals(2, synthesized.steps.size)
        assertEquals(ManeuverType.DEPART, synthesized.steps[0].maneuverType)
        assertEquals(ManeuverType.ARRIVE, synthesized.steps[1].maneuverType)
        assertEquals(300.0, synthesized.distanceMeters, 0.5)
    }

    @Test
    fun invalidGeometryIsRejected() {
        val bad = Route(
            providerId = "test", profile = RoutingProfile.CAR, geometry = listOf(pointAt(0.0)),
            distanceMeters = 0.0, durationSeconds = 0.0, steps = emptyList(),
        )
        assertTrue(runCatching { RouteGeometryReconciler.reconcile(bad) }.isFailure)
        val duplicate = Route(
            providerId = "test", profile = RoutingProfile.CAR, geometry = listOf(pointAt(0.0), pointAt(0.0)),
            distanceMeters = 100.0, durationSeconds = 10.0, steps = emptyList(),
        )
        assertTrue(runCatching { RouteGeometryReconciler.reconcile(duplicate) }.isFailure)
    }

    @Test
    fun osrmProviderParsesManeuverAnchorLocations() {
        val fixture = """
            {"code":"Ok","routes":[{
              "distance":300.0,"duration":30.0,
              "geometry":{"coordinates":[[-9.14,38.70],[-9.13,38.70],[-9.13,38.71]]},
              "legs":[{"steps":[
                {"distance":150.0,"duration":15.0,"name":"Rua A","geometry":{"coordinates":[[-9.14,38.70],[-9.13,38.70]]},
                 "maneuver":{"type":"depart","modifier":"straight","location":[-9.14,38.70]}},
                {"distance":150.0,"duration":15.0,"name":"Rua B","geometry":{"coordinates":[[-9.13,38.70],[-9.13,38.71]]},
                 "maneuver":{"type":"turn","modifier":"left","location":[-9.13,38.70]}},
                {"distance":0.0,"duration":0.0,"name":"","geometry":{"coordinates":[[-9.13,38.71]]},
                 "maneuver":{"type":"arrive","modifier":"straight","location":[-9.13,38.71]}}
              ]}]}]}
        """.trimIndent()
        val provider = OsrmRoutingProvider(
            object : com.roadcopilot.network.JsonHttpClient {
                override suspend fun execute(method: String, url: String, body: String?, headers: Map<String, String>) =
                    error("not used")
            },
            com.roadcopilot.network.NetworkEndpoints(), com.roadcopilot.network.RateLimiter(0),
        )
        val request = RouteRequest(pointAt(0.0), GeoPoint(38.71, -9.13))
        val response = provider.parseResponse(fixture, request, false, false)
        val route = response.primary
        assertNotNull(route.steps[1].maneuverPoint)
        assertEquals(38.70, route.steps[1].maneuverPoint!!.latitude, 1e-6)
        assertTrue(route.steps[1].maneuverPoint!!.longitude > -9.131)
    }
}
