package com.roadcopilot.intelligence

import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.profile.BuiltInProfiles
import com.roadcopilot.routing.Route
import com.roadcopilot.routing.RouteStrategy
import com.roadcopilot.routing.RoutingProfile
import com.roadcopilot.vehicle.VehicleCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteStrategyTest {
    private val planner = IntelligentRoutePlanner()
    private val profile = BuiltInProfiles.normal()
    private val golf = VehicleCatalog.byId("vw-golf-20-dci")?.toConfig("g") ?: VehicleCatalog.byId("vw-golf-20-tdi")!!.toConfig("g")

    private fun candidate(
        id: String, geometry: List<GeoPoint>, durationSeconds: Double, tags: Map<String, String>,
        elevation: ((Double) -> Double)? = null,
    ): RouteCandidate {
        val analysis = analyzeTestRoute(geometry, tags = tags, elevation = elevation, routeId = id)
        val route = Route(
            providerId = "test", profile = RoutingProfile.CAR, geometry = geometry,
            distanceMeters = analysis.distanceMeters, durationSeconds = durationSeconds, steps = emptyList(), dataSource = "test",
        )
        return RouteCandidate(route, analysis, label = id)
    }

    @Test
    fun strategySelectsExpectedAlternative() {
        val shortSteep = candidate(
            "shortSteep", PathBuilder().straight(2_000.0).build(), 140.0,
            mapOf("highway" to "secondary", "surface" to "asphalt"), { d -> d * 0.06 },
        )
        val longFlat = candidate(
            "longFlat", PathBuilder().straight(3_000.0).build(), 220.0,
            mapOf("highway" to "secondary", "surface" to "asphalt"), { _ -> 100.0 },
        )
        val unpaved = candidate(
            "unpaved", PathBuilder().straight(2_600.0).build(), 210.0,
            mapOf("highway" to "track", "surface" to "gravel"), { _ -> 100.0 },
        )
        val curves = candidate(
            "curves", PathBuilder().straight(100.0).arc(40.0, 95.0).straight(25.0).arc(45.0, -100.0).straight(2_200.0).build(), 190.0,
            mapOf("highway" to "secondary", "surface" to "asphalt"), { _ -> 100.0 },
        )
        val toll = candidate(
            "toll", PathBuilder().straight(2_100.0).build(), 130.0,
            mapOf("highway" to "motorway", "surface" to "asphalt", "toll" to "yes"), { _ -> 100.0 },
        )
        val freeRoad = candidate(
            "freeRoad", PathBuilder().straight(2_500.0).build(), 190.0,
            mapOf("highway" to "primary", "surface" to "asphalt"), { _ -> 100.0 },
        )
        val pool = listOf(shortSteep, longFlat, unpaved, curves, toll, freeRoad)

        val shortest = planner.rank(pool, profile, golf, strategy = RouteStrategy.SHORTEST_DISTANCE)
        assertEquals("shortSteep", shortest.recommendedRouteId)
        assertEquals(RouteStrategy.SHORTEST_DISTANCE, shortest.strategy)
        assertTrue(shortest.explanationPt.contains("Tipo de rota selecionado"))

        val lowElevation = planner.rank(listOf(shortSteep, longFlat), profile, golf, strategy = RouteStrategy.LOWEST_ELEVATION)
        assertEquals("longFlat", lowElevation.recommendedRouteId)

        val road = planner.rank(listOf(unpaved, longFlat), profile, golf, strategy = RouteStrategy.ROAD)
        assertEquals("longFlat", road.recommendedRouteId)

        val easiest = planner.rank(listOf(curves, longFlat), profile, golf, strategy = RouteStrategy.EASIEST)
        assertEquals("longFlat", easiest.recommendedRouteId)

        val noTolls = planner.rank(listOf(toll, freeRoad), profile, golf, strategy = RouteStrategy.NO_TOLLS)
        assertEquals("freeRoad", noTolls.recommendedRouteId)

        val noHighways = planner.rank(listOf(toll, freeRoad), profile, golf, strategy = RouteStrategy.NO_HIGHWAYS)
        assertEquals("freeRoad", noHighways.recommendedRouteId)

        val consumption = planner.rank(listOf(shortSteep, longFlat), profile, golf, strategy = RouteStrategy.LOWEST_CONSUMPTION)
        // The steep short route consumes more than a longer flat route for a combustion car model.
        assertTrue(consumption.ranked.first().energyMetric!! <= consumption.ranked.last().energyMetric!!)
        assertTrue(consumption.ranked.first().energyUnitLabel != null)
    }

    @Test
    fun bicycleVehicleUsesEnergyModelAndCargoLoadInRanking() {
        val bike = VehicleCatalog.byId("trek-marlin-6")!!.toConfig("mtb")
        val shortSteep = candidate(
            "shortSteep", PathBuilder().straight(2_000.0).build(), 480.0,
            mapOf("highway" to "track", "surface" to "gravel"), { d -> d * 0.06 },
        )
        val longFlat = candidate(
            "longFlat", PathBuilder().straight(3_000.0).build(), 600.0,
            mapOf("highway" to "residential", "surface" to "asphalt"), { _ -> 100.0 },
        )
        val ranking = planner.rank(listOf(shortSteep, longFlat), profile, bike, strategy = RouteStrategy.LOWEST_CONSUMPTION, cargoLoadKg = 15.0)
        assertEquals(RouteStrategy.LOWEST_CONSUMPTION, ranking.strategy)
        assertTrue(ranking.ranked.all { it.energyUnitLabel?.contains("Wh") == true })
        assertTrue(ranking.ranked.first().energyMetric!! <= ranking.ranked.last().energyMetric!!)
    }
}
