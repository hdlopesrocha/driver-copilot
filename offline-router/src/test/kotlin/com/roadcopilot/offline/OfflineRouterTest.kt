package com.roadcopilot.offline

import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.LocalPoint
import com.roadcopilot.geo.LocalTangentPlane
import com.roadcopilot.hazard.OsmCorridor
import com.roadcopilot.hazard.OsmNode
import com.roadcopilot.hazard.OsmRestriction
import com.roadcopilot.hazard.OsmWay
import com.roadcopilot.hazard.RoadTags
import com.roadcopilot.routing.ManeuverModifier
import com.roadcopilot.routing.ManeuverType
import com.roadcopilot.routing.RouteRequest
import com.roadcopilot.routing.RoutingProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class OfflineRouterTest {
    private val plane = LocalTangentPlane(GeoPoint(38.70, -9.14))
    private fun geo(x: Double, y: Double): GeoPoint = plane.toGeo(LocalPoint(x, y))
    private val tags = { pairs: Array<Pair<String, String>> -> RoadTags(mapOf(*pairs)) }

    private fun way(id: Long, nodeIds: List<Long>, coords: List<Pair<Double, Double>>, vararg tagPairs: Pair<String, String>): OsmWay =
        OsmWay(id, coords.map { geo(it.first, it.second) }, RoadTags(mapOf(*tagPairs)), nodeIds)

    private fun baseWays(
        way1Tags: Array<Pair<String, String>> = arrayOf("highway" to "residential", "name" to "Rua A", "maxspeed" to "30", "oneway" to "no"),
        way2Tags: Array<Pair<String, String>> = arrayOf("highway" to "secondary", "name" to "Rua B", "maxspeed" to "50", "oneway" to "no"),
        way3Tags: Array<Pair<String, String>> = arrayOf("highway" to "residential", "name" to "Rua C", "maxspeed" to "30", "oneway" to "no"),
    ): List<OsmWay> = listOf(
        way(1, listOf(1, 2, 3, 4), listOf(0.0 to 0.0, 100.0 to 0.0, 200.0 to 0.0, 300.0 to 0.0), *way1Tags),
        way(2, listOf(5, 2, 6), listOf(100.0 to 200.0, 100.0 to 0.0, 100.0 to -200.0), *way2Tags),
        way(3, listOf(4, 6), listOf(300.0 to 0.0, 100.0 to -200.0), *way3Tags),
    )

    private fun corridor(restrictions: List<OsmRestriction> = emptyList(), ways: List<OsmWay> = baseWays()): OsmCorridor = OsmCorridor(
        ways = ways,
        nodes = listOf(
            OsmNode(7, geo(50.0, 50.0), RoadTags(mapOf("amenity" to "fuel", "name" to "Posto A"))),
            OsmNode(8, geo(-50.0, -50.0), RoadTags(mapOf("place" to "village", "name" to "Aldeia"))),
            OsmNode(9, geo(60.0, 20.0), RoadTags(mapOf("highway" to "crossing"))),
        ),
        source = "test",
        restrictions = restrictions,
    )

    private fun routeRequest(from: Pair<Double, Double>, to: Pair<Double, Double>, alternatives: Boolean = false, language: String = "pt-PT", avoidTolls: Boolean = false, avoidHighways: Boolean = false, avoidUnpaved: Boolean = false, rallyMode: Boolean = false) =
        RouteRequest(origin = geo(from.first, from.second), destination = geo(to.first, to.second), language = language, alternatives = alternatives, avoidTolls = avoidTolls, avoidHighways = avoidHighways, avoidUnpaved = avoidUnpaved, rallyMode = rallyMode)

    @Test
    fun buildsDirectedGraphWithPoisAndRoutesThroughJunctions() {
        val graph = OfflineGraphBuilder.build(corridor(), "Lisboa teste", createdAtMillis = 1234L)
        assertEquals(6, graph.nodeCount)
        assertEquals(12, graph.edgeCount) // (3 + 2 + 1) segments * 2 directions
        assertEquals(1234L, graph.createdAtMillis)
        assertTrue(graph.edges.all { it.speedKmh > 0 && it.distanceMeters > 0 })
        assertEquals(2, graph.pois.size)
        val fuel = graph.pois.first { it.category == PoiCategory.FUEL }
        assertEquals("Posto A", fuel.name)
        val village = graph.pois.first { it.category == PoiCategory.PLACE }
        assertEquals("Aldeia", village.name)

        val router = OfflineRouter(graph)
        val result = router.route(routeRequest(5.0 to 2.0, 100.0 to -195.0)).getOrThrow()
        val route = result.route
        assertEquals("offline", route.providerId)
        assertTrue(route.isOffline)
        assertTrue(route.attribution.contains("OpenStreetMap"))
        assertEquals(300.0, route.distanceMeters, 2.0)
        assertEquals(26.4, route.durationSeconds, 1.0) // 100 m at 30 km/h + 200 m at 50 km/h
        assertEquals(3, route.geometry.size)
        assertTrue(GeoMath.haversineMeters(seg_geo(0.0, 0.0), route.geometry[0]) < 0.5)
        assertTrue(GeoMath.haversineMeters(seg_geo(100.0, 0.0), route.geometry[1]) < 0.5)
        assertTrue(GeoMath.haversineMeters(seg_geo(100.0, -200.0), route.geometry[2]) < 0.5)
        assertEquals(5.4, result.originSnapMeters, 0.5)
        assertEquals(5.0, result.destinationSnapMeters, 0.5)
        // 3 steps: depart, turn right onto Rua B, arrive.
        assertEquals(3, route.steps.size)
        val depart = route.steps[0]
        assertEquals(ManeuverType.DEPART, depart.maneuverType)
        assertEquals("Siga pela Rua A", depart.instruction)
        assertEquals("Rua A", depart.roadName)
        assertEquals(0.0, depart.startOffsetMeters, 1e-9)
        assertEquals(100.0, depart.endOffsetMeters, 1.0)
        val turn = route.steps[1]
        assertEquals(ManeuverType.TURN, turn.maneuverType)
        assertEquals(ManeuverModifier.RIGHT, turn.modifier)
        assertEquals("Vire à direita na Rua B", turn.instruction)
        assertEquals(200.0, turn.distanceMeters, 1.0)
        val arrive = route.steps[2]
        assertEquals(ManeuverType.ARRIVE, arrive.maneuverType)
        assertEquals("Chegou ao destino", arrive.instruction)
        assertEquals(route.distanceMeters, arrive.endOffsetMeters, 1e-6)
        assertTrue(result.alternatives.isEmpty())
    }

    private fun seg_geo(x: Double, y: Double): GeoPoint = geo(x, y)

    @Test
    fun instructionsAreLocalizedInEnglish() {
        val router = OfflineRouter(OfflineGraphBuilder.build(corridor(), "test"))
        val route = router.route(routeRequest(0.0 to 0.0, 100.0 to -200.0, language = "en-GB")).getOrThrow().route
        assertEquals("Head out on Rua A", route.steps[0].instruction)
        assertEquals("Turn right onto Rua B", route.steps[1].instruction)
        assertEquals("You have arrived at your destination", route.steps[2].instruction)
    }

    @Test
    fun turnRestrictionsAreEnforced() {
        // no_left_turn (geometrically a right turn here, but the OSM tag is what matters) from way 1 via node 2 to way 2.
        val ban = OsmRestriction(100, fromWayId = 1, viaNodeId = 2, toWayId = 2, restriction = "no_right_turn")
        val bannedGraph = OfflineGraphBuilder.build(corridor(restrictions = listOf(ban)), "restricted")
        assertEquals(1, bannedGraph.restrictions.size)
        assertEquals(TurnRestrictionType.NO_TURN, bannedGraph.restrictions[0].type)
        val router = OfflineRouter(bannedGraph)
        // Without restriction the direct path 1 -> 2 -> 6 is 300 m. With the ban it must detour via 3, 4 and Rua C (~583 m).
        val detour = router.route(routeRequest(0.0 to 0.0, 100.0 to -200.0)).getOrThrow().route
        assertEquals(583.1, detour.distanceMeters, 3.0)
        assertEquals(5, detour.geometry.size) // nodes 1,2,3,4,6
        assertTrue(detour.geometry.any { GeoMath.haversineMeters(it, geo(300.0, 0.0)) < 0.5 })
        assertTrue(detour.steps.any { it.roadName == "Rua C" })
        // The restriction only applies to traffic arriving from way 1: coming from node 5 (way 2) straight through is fine.
        assertEquals(400.0, router.route(routeRequest(100.0 to 200.0, 100.0 to -200.0)).getOrThrow().route.distanceMeters, 2.0)
        // Unrestricted graph takes the short path.
        assertEquals(300.0, OfflineRouter(OfflineGraphBuilder.build(corridor(), "free")).route(routeRequest(0.0 to 0.0, 100.0 to -200.0)).getOrThrow().route.distanceMeters, 2.0)

        // only_straight_on from way 1 via node 2 to way 1 keeps traffic on Rua A; turning onto Rua B is forbidden.
        val only = OsmRestriction(101, fromWayId = 1, viaNodeId = 2, toWayId = 1, restriction = "only_straight_on")
        val onlyRouter = OfflineRouter(OfflineGraphBuilder.build(corridor(restrictions = listOf(only)), "only"))
        val forced = onlyRouter.route(routeRequest(0.0 to 0.0, 100.0 to -200.0)).getOrThrow().route
        assertTrue("distance ${forced.distanceMeters}", forced.distanceMeters > 500.0)
        // Going to node 3 stays on way 1 and is the short direct path.
        assertEquals(200.0, onlyRouter.route(routeRequest(0.0 to 0.0, 200.0 to 0.0)).getOrThrow().route.distanceMeters, 2.0)
    }

    @Test
    fun onewayAccessAndProfileFiltersAreRespected() {
        // One-way forward (west -> east): from node 1 to 6 works, returning from 4 to 1 is impossible.
        val forwardWays = baseWays(way1Tags = arrayOf("highway" to "residential", "name" to "Rua A", "maxspeed" to "30", "oneway" to "yes"))
        val forwardGraph = OfflineGraphBuilder.build(corridor(ways = forwardWays), "oneway")
        val router = OfflineRouter(forwardGraph)
        assertEquals(300.0, router.route(routeRequest(0.0 to 0.0, 100.0 to -200.0)).getOrThrow().route.distanceMeters, 2.0)
        val impossible = router.route(routeRequest(300.0 to 0.0, 0.0 to 0.0))
        assertTrue(impossible.isFailure)
        assertTrue(impossible.exceptionOrNull()!!.message!!.contains("Não foi possível"))
        // Reversed one-way (-1): direction east -> west.
        val reverseWays = baseWays(way1Tags = arrayOf("highway" to "residential", "name" to "Rua A", "maxspeed" to "30", "oneway" to "-1"))
        val reverseRouter = OfflineRouter(OfflineGraphBuilder.build(corridor(ways = reverseWays), "oneway-rev"))
        assertEquals(300.0, reverseRouter.route(routeRequest(300.0 to 0.0, 0.0 to 0.0)).getOrThrow().route.distanceMeters, 2.0)
        assertTrue(reverseRouter.route(routeRequest(0.0 to 0.0, 300.0 to 0.0)).isFailure)

        // Access-restricted ways, footways and construction are excluded from the car graph.
        val excludedWays = baseWays(way3Tags = arrayOf("highway" to "residential", "name" to "Rua C", "access" to "private")) +
            way(4, listOf(1, 4), listOf(0.0 to 0.0, 300.0 to 0.0), "highway" to "footway") +
            way(5, listOf(5, 6), listOf(100.0 to 200.0, 100.0 to -200.0), "highway" to "construction")
        val restrictedGraph = OfflineGraphBuilder.build(OsmCorridor(excludedWays), "private")
        assertTrue(restrictedGraph.edges.none { it.wayId == 4L || it.wayId == 5L })
        assertTrue(restrictedGraph.edges.none { it.wayId == 3L })
        val restrictedRouter = OfflineRouter(restrictedGraph)
        // Direct path along Rua A and Rua B is unaffected; without the private Rua C, reaching node 6 from
        // node 4 must go back along Rua A to the junction and then down Rua B (100 + 100 + 200 m).
        assertEquals(300.0, restrictedRouter.route(routeRequest(0.0 to 0.0, 100.0 to -200.0)).getOrThrow().route.distanceMeters, 2.0)
        assertEquals(400.0, restrictedRouter.route(routeRequest(300.0 to 0.0, 100.0 to -200.0)).getOrThrow().route.distanceMeters, 2.0)

        // Toll avoidance: mark Rua B as toll; avoidTolls forces the Rua C detour, default takes the direct route.
        val tollWays = baseWays(way2Tags = arrayOf("highway" to "secondary", "name" to "Rua B", "maxspeed" to "50", "oneway" to "no", "toll" to "yes"))
        val tollGraph = OfflineGraphBuilder.build(corridor(ways = tollWays), "toll")
        val tollRouter = OfflineRouter(tollGraph)
        assertEquals(300.0, tollRouter.route(routeRequest(0.0 to 0.0, 100.0 to -200.0)).getOrThrow().route.distanceMeters, 2.0)
        val avoidedToll = tollRouter.route(routeRequest(0.0 to 0.0, 100.0 to -200.0, avoidTolls = true)).getOrThrow().route
        assertEquals(583.1, avoidedToll.distanceMeters, 3.0)
        assertTrue(avoidedToll.avoidTolls)

        // Unpaved avoidance: Rua B gravel.
        val gravelWays = baseWays(way2Tags = arrayOf("highway" to "secondary", "name" to "Rua B", "maxspeed" to "50", "oneway" to "no", "surface" to "gravel"))
        val gravelRouter = OfflineRouter(OfflineGraphBuilder.build(corridor(ways = gravelWays), "gravel"))
        assertEquals(583.1, gravelRouter.route(routeRequest(0.0 to 0.0, 100.0 to -200.0, avoidUnpaved = true)).getOrThrow().route.distanceMeters, 3.0)

        // Highway avoidance: Rua B is a motorway.
        val motorwayWays = baseWays(way2Tags = arrayOf("highway" to "motorway", "name" to "Rua B", "maxspeed" to "110", "oneway" to "no"))
        val motorwayRouter = OfflineRouter(OfflineGraphBuilder.build(corridor(ways = motorwayWays), "motorway"))
        val avoidHighway = motorwayRouter.route(routeRequest(0.0 to 0.0, 100.0 to -200.0, avoidHighways = true)).getOrThrow().route
        assertEquals(583.1, avoidHighway.distanceMeters, 3.0)
        assertTrue(avoidHighway.avoidHighways)
    }

    @Test
    fun rallyModePrefersUnpavedTrackOverShorterPavedRoad() {
        val ways = listOf(
            way(10, listOf(1, 2), listOf(0.0 to 0.0, 0.0 to 300.0),
                "highway" to "primary", "surface" to "asphalt", "name" to "Estrada pavimentada", "maxspeed" to "80"),
            way(11, listOf(1, 3, 2), listOf(0.0 to 0.0, 60.0 to 150.0, 0.0 to 300.0),
                "highway" to "track", "surface" to "gravel", "name" to "Trilho de terra"),
        )
        val graph = OfflineGraphBuilder.build(OsmCorridor(ways), "rally")
        val router = OfflineRouter(graph)
        val normal = router.route(routeRequest(0.0 to 0.0, 0.0 to 300.0)).getOrThrow().route
        assertEquals("Estrada pavimentada", normal.steps.first().roadName)
        assertFalse(normal.rallyMode)

        val rally = router.route(routeRequest(0.0 to 0.0, 0.0 to 300.0, rallyMode = true)).getOrThrow().route
        assertTrue(rally.rallyMode)
        assertTrue("Expected dirt track in rally route, got ${rally.steps.map { it.roadName }}", rally.steps.any { it.roadName == "Trilho de terra" })

        // avoidUnpaved is ignored in rally mode (rally prefers dirt tracks instead of forbidding them).
        val avoidedWithRally = router.route(routeRequest(0.0 to 0.0, 0.0 to 300.0, avoidUnpaved = true, rallyMode = true)).getOrThrow().route
        assertTrue(avoidedWithRally.rallyMode)
        assertTrue(avoidedWithRally.steps.any { it.roadName == "Trilho de terra" })
        val avoided = router.route(routeRequest(0.0 to 0.0, 0.0 to 300.0, avoidUnpaved = true)).getOrThrow().route
        assertEquals("Estrada pavimentada", avoided.steps.first().roadName)
    }

    @Test
    fun rallyModeUsesDirtPathOpenToMotorVehiclesButNeverBicycleOnlyPaths() {
        val ways = listOf(
            way(20, listOf(1, 2), listOf(0.0 to 0.0, 0.0 to 260.0),
                "highway" to "primary", "surface" to "asphalt", "name" to "Estrada pavimentada", "maxspeed" to "50"),
            way(21, listOf(1, 3, 2), listOf(0.0 to 0.0, -60.0 to 120.0, 0.0 to 260.0),
                "highway" to "path", "surface" to "dirt", "name" to "Trilho motorizado", "motor_vehicle" to "yes"),
            // No motor access: must stay available to bicycles but never to cars, even in rally mode.
            way(22, listOf(1, 4, 2), listOf(0.0 to 0.0, 80.0 to 130.0, 0.0 to 260.0),
                "highway" to "path", "surface" to "dirt", "name" to "Trilho só bicicletas"),
        )
        val graph = OfflineGraphBuilder.build(OsmCorridor(ways), "dirt-paths")
        assertTrue(graph.edges.any { it.roadClass == "track" && it.name == "Trilho motorizado" })
        assertTrue(graph.edges.any { it.roadClass == "path" && it.name == "Trilho só bicicletas" })
        val router = OfflineRouter(graph)
        val normal = router.route(routeRequest(0.0 to 0.0, 0.0 to 260.0)).getOrThrow().route
        assertEquals("Estrada pavimentada", normal.steps.first().roadName)
        val rally = router.route(routeRequest(0.0 to 0.0, 0.0 to 260.0, rallyMode = true)).getOrThrow().route
        assertTrue(rally.rallyMode)
        assertTrue("Expected motorised dirt path, got ${rally.steps.map { it.roadName }}", rally.steps.any { it.roadName == "Trilho motorizado" })
        assertTrue("Bicycle-only path must never be used by car rally mode", rally.steps.none { it.roadName == "Trilho só bicicletas" })
    }

    @Test
    fun corridorGraphReroutesFromOffRouteSideStreetBackToDestination() {
        // Graph built from an active/saved route's OSM corridor: main road plus a side street where
        // the driver deviated. Local A* must be able to leave the side street and rejoin the route.
        val ways = listOf(
            way(10, listOf(1, 2, 3), listOf(0.0 to 0.0, 150.0 to 0.0, 300.0 to 0.0),
                "highway" to "primary", "name" to "Estrada principal", "maxspeed" to "80", "oneway" to "no"),
            way(11, listOf(2, 4), listOf(150.0 to 0.0, 150.0 to 120.0),
                "highway" to "residential", "name" to "Rua lateral", "maxspeed" to "30", "oneway" to "no"),
        )
        val graph = OfflineGraphBuilder.build(OsmCorridor(ways, source = "route_snapshot"), "Rota guardada")
        val result = OfflineRouter(graph).route(routeRequest(150.0 to 120.0, 300.0 to 0.0)).getOrThrow()
        val route = result.route
        assertEquals(270.0, route.distanceMeters, 2.0)
        val names = route.steps.mapNotNull { it.roadName }
        assertTrue(names.contains("Rua lateral"))
        assertTrue(names.contains("Estrada principal"))
        assertTrue(route.steps.last().maneuverType == ManeuverType.ARRIVE)
    }

    @Test
    fun alternativeRoutesAreComputedWhenAvailable() {
        // Rectangle with a bottom 3-edge primary path and a northern alternative.
        val ways = listOf(
            way(10, listOf(1, 2, 3, 4), listOf(0.0 to 0.0, 100.0 to 0.0, 200.0 to 0.0, 300.0 to 0.0), "highway" to "residential", "name" to "Rua de Baixo", "maxspeed" to "30"),
            way(11, listOf(1, 5), listOf(0.0 to 0.0, 100.0 to 100.0), "highway" to "residential", "name" to "Ligação Oeste", "maxspeed" to "30"),
            way(12, listOf(5, 6), listOf(100.0 to 100.0, 200.0 to 100.0), "highway" to "residential", "name" to "Rua de Cima", "maxspeed" to "30"),
            way(13, listOf(6, 4), listOf(200.0 to 100.0, 300.0 to 0.0), "highway" to "residential", "name" to "Ligação Este", "maxspeed" to "30"),
        )
        val graph = OfflineGraphBuilder.build(OsmCorridor(ways), "grid")
        val router = OfflineRouter(graph)
        val result = router.route(routeRequest(0.0 to 0.0, 300.0 to 0.0, alternatives = true)).getOrThrow()
        assertTrue(result.route.distanceMeters in 295.0..305.0)
        assertEquals(1, result.alternatives.size)
        val alt = result.alternatives[0]
        assertTrue("alt distance ${alt.distanceMeters}", alt.distanceMeters in 370.0..395.0)
        assertEquals(listOf("Ligação Oeste", "Rua de Cima", "Ligação Este"), alt.steps.filter { it.roadName != null && it.maneuverType != ManeuverType.ARRIVE }.map { it.roadName })
        assertTrue(alt.durationSeconds > result.route.durationSeconds)
        // With alternatives disabled only the primary route is returned.
        assertTrue(router.route(routeRequest(0.0 to 0.0, 300.0 to 0.0, alternatives = false)).getOrThrow().alternatives.isEmpty())
    }

    @Test
    fun bicycleProfileRoutesOnRoadsAvoidsMotorwayAndRejectsUnpavedWhenRequested() {
        val ways = listOf(
            way(1, listOf(1, 2), listOf(0.0 to 0.0, 200.0 to 0.0), "highway" to "residential", "name" to "Rua Calma", "surface" to "asphalt"),
            way(2, listOf(2, 3), listOf(200.0 to 0.0, 400.0 to 0.0), "highway" to "cycleway", "name" to "Ciclovia", "surface" to "asphalt"),
            way(3, listOf(1, 4, 3), listOf(0.0 to 0.0, 200.0 to 250.0, 400.0 to 0.0), "highway" to "motorway", "name" to "Autoestrada", "surface" to "asphalt"),
            way(4, listOf(2, 5, 3), listOf(200.0 to 0.0, 300.0 to 120.0, 400.0 to 0.0), "highway" to "track", "name" to "Trilho", "surface" to "dirt"),
        )
        val graph = OfflineGraphBuilder.build(OsmCorridor(ways = ways, nodes = emptyList(), source = "test"), "bike")
        val router = OfflineRouter(graph)
        val request = RouteRequest(geo(0.0, 0.0), geo(400.0, 0.0), profile = RoutingProfile.BICYCLE)
        val route = router.route(request).getOrThrow().route
        assertEquals(RoutingProfile.BICYCLE, route.profile)
        // Bicycle must not use the motorway; primary path is Rua Calma + Ciclovia.
        assertTrue(route.steps.none { it.roadName == "Autoestrada" })
        assertTrue(route.steps.any { it.roadName == "Ciclovia" })
        assertTrue(route.durationSeconds > 60.0) // ~19-20 km/h bicycle model, not 30/50 km/h car speed
        // Avoid unpaved rejects the dirt track alternative.
        val pavedOnly = router.route(request.copy(avoidUnpaved = true)).getOrThrow().route
        assertTrue(pavedOnly.steps.none { it.roadName == "Trilho" })
        // Foot profile remains unsupported offline.
        assertTrue(router.route(request.copy(profile = RoutingProfile.FOOT)).isFailure)
    }

    @Test
    fun snappingAndUnsupportedRequestsFailCleanly() {
        val router = OfflineRouter(OfflineGraphBuilder.build(corridor(), "test"), maxSnapDistanceMeters = 600.0)
        // 5 km away from any graph node.
        val far = router.route(routeRequest(5_000.0 to 5_000.0, 100.0 to -200.0))
        assertTrue(far.isFailure)
        assertTrue(far.exceptionOrNull()!!.message!!.contains("rede rodoviária"))
        // Origin and destination snap to the same node.
        val same = router.route(routeRequest(1.0 to 1.0, 3.0 to -2.0))
        assertTrue(same.isFailure)
        assertTrue(same.exceptionOrNull()!!.message!!.contains("coincidem"))
        // Waypoints / unsupported profiles are rejected with explicit reasons.
        val withWaypoint = RouteRequest(geo(0.0, 0.0), geo(100.0, -200.0), waypoints = listOf(geo(50.0, 0.0)))
        assertTrue(router.route(withWaypoint).exceptionOrNull()!!.message!!.contains("Paragens"))
        val foot = RouteRequest(geo(0.0, 0.0), geo(100.0, -200.0), profile = RoutingProfile.FOOT)
        assertTrue(router.route(foot).exceptionOrNull()!!.message!!.contains("bicicleta"))
        // Empty graph.
        val empty = OfflineRouter(OfflineGraphBuilder.build(OsmCorridor(emptyList()), "empty"))
        assertTrue(empty.route(routeRequest(0.0 to 0.0, 100.0 to -200.0)).isFailure)
    }

    @Test
    fun graphCodecRoundTripIntegrityAndCorruptionDetection() {
        val ban = OsmRestriction(100, 1, 2, 2, "no_right_turn")
        val graph = OfflineGraphBuilder.build(corridor(restrictions = listOf(ban)), "Região Ç", createdAtMillis = 987654321L)
        val bytes = GraphCodec.encode(graph)
        assertTrue(bytes.size > 100)
        assertTrue(bytes.contentEquals(GraphCodec.encode(graph))) // deterministic encoding
        val decoded = GraphCodec.decode(bytes)
        assertEquals(graph, decoded)
        assertEquals(64, GraphCodec.sha256Hex(bytes).length)
        // Corrupt a single payload byte: checksum must reject it.
        val corrupted = bytes.copyOf(); corrupted[40] = (corrupted[40].toInt() xor 0xFF).toByte()
        val checksumError = runCatching { GraphCodec.decode(corrupted) }.exceptionOrNull()
        assertTrue(checksumError is GraphIntegrityException)
        assertTrue(checksumError!!.message!!.contains("checksum"))
        // Truncated data.
        assertTrue(runCatching { GraphCodec.decode(bytes.copyOf(bytes.size - 10)) }.exceptionOrNull() is GraphIntegrityException)
        // Valid checksum but wrong magic is still rejected.
        val wrongMagic = bytes.copyOf(); wrongMagic[0] = 'X'.code.toByte()
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(wrongMagic.copyOfRange(0, wrongMagic.size - 32))
        System.arraycopy(digest, 0, wrongMagic, wrongMagic.size - 32, 32)
        val magicError = runCatching { GraphCodec.decode(wrongMagic) }.exceptionOrNull()
        assertTrue(magicError is GraphIntegrityException)
        assertTrue(magicError!!.message!!.contains("magic"))
    }

    @Test
    fun mergingGraphsUnionsNodesEdgesAndPois() {
        val a = OfflineGraphBuilder.build(corridor(), "A")
        val waysB = listOf(way(21, listOf(101, 102), listOf(500.0 to 0.0, 600.0 to 0.0), "highway" to "residential", "name" to "Rua D", "maxspeed" to "30"))
        val b = OfflineGraphBuilder.build(OsmCorridor(waysB, listOf(OsmNode(201, geo(550.0, 10.0), RoadTags(mapOf("amenity" to "parking", "name" to "Parque"))))), "B")
        val merged = OfflineGraphBuilder.merge(listOf(a, b), "A+B")
        assertEquals(a.nodeCount + b.nodeCount, merged.nodeCount)
        assertEquals(a.edgeCount + b.edgeCount, merged.edgeCount)
        assertEquals(a.pois.size + 1, merged.pois.size)
        assertEquals(a.edgeCount + b.edgeCount, merged.edges.map { it.id }.toSet().size) // edge ids renumbered uniquely
        assertTrue(merged.bounds.east > a.bounds.east)
        // Merged graph is routable in both original areas and encodes/decodes cleanly.
        val router = OfflineRouter(merged)
        assertEquals(300.0, router.route(routeRequest(0.0 to 0.0, 100.0 to -200.0)).getOrThrow().route.distanceMeters, 2.0)
        assertEquals(100.0, router.route(routeRequest(500.0 to 0.0, 600.0 to 0.0)).getOrThrow().route.distanceMeters, 2.0)
        assertEquals(merged, GraphCodec.decode(GraphCodec.encode(merged)))
    }

    @Test
    fun nodeGeometryWithoutNodeReferencesIsHandledWithSyntheticNodes() {
        val noRefs = OsmWay(50, listOf(geo(0.0, 0.0), geo(100.0, 0.0), geo(200.0, 0.0)), RoadTags(mapOf("highway" to "residential", "name" to "Sem Referências", "maxspeed" to "30")), emptyList())
        val graph = OfflineGraphBuilder.build(OsmCorridor(listOf(noRefs)), "synthetic")
        assertEquals(3, graph.nodeCount)
        assertTrue(graph.edges.isNotEmpty())
        assertTrue(graph.nodes.keys.all { it < 0 })
        assertFalse(abs(graph.edgeCount - 4) > 0)
        val router = OfflineRouter(graph)
        val route = router.route(RouteRequest(geo(0.0, 0.0), geo(200.0, 0.0))).getOrThrow().route
        assertEquals(200.0, route.distanceMeters, 2.0)
        assertEquals(2, route.steps.size) // one merged step along the way plus arrival
        assertNotNull(route.geometry)
        assertTrue(route.steps.last().maneuverType == ManeuverType.ARRIVE)
    }
}
