package com.roadcopilot.offline

import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.routing.ManeuverModifier
import com.roadcopilot.routing.ManeuverTextGenerator
import com.roadcopilot.routing.ManeuverType
import com.roadcopilot.routing.Route
import com.roadcopilot.routing.RouteRequest
import com.roadcopilot.routing.RouteStep
import com.roadcopilot.routing.RoutingProfile
import java.util.PriorityQueue

data class OfflineRouteResult(
    val route: Route,
    val alternatives: List<Route>,
    val snappedOrigin: GeoPoint,
    val snappedDestination: GeoPoint,
    val originSnapMeters: Double,
    val destinationSnapMeters: Double,
)

/**
 * On-device routing engine for downloaded road graphs: A* with a haversine/max-speed heuristic,
 * state (node, incoming way) so OSM turn restrictions are enforced, one-way and access filtering,
 * profile filters (tolls, highways, unpaved), alternative routes via edge penalisation/bans and
 * localized turn-by-turn instructions. No network access is required.
 */
class OfflineRouter(
    private val graph: OfflineRoadGraph,
    private val maxSnapDistanceMeters: Double = 600.0,
) {
    private val outgoing: Map<Long, List<GraphEdge>> = graph.edges.groupBy { it.from }
    private val incidentNodes: Set<Long> = graph.edges.flatMap { listOf(it.from, it.to) }.toSet()
    private val restrictionsByVia: Map<Long, List<TurnRestriction>> = graph.restrictions.groupBy { it.viaNodeId }
    private val maxSpeedMps: Double = (graph.maxSpeedKmh.coerceAtLeast(10.0)) / 3.6

    private data class StateKey(val nodeId: Long, val incomingWayId: Long)
    private data class QueueEntry(val f: Double, val g: Double, val key: StateKey, val sequence: Long) : Comparable<QueueEntry> {
        override fun compareTo(other: QueueEntry): Int {
            val c = f.compareTo(other.f); if (c != 0) return c
            val c2 = g.compareTo(other.g); if (c2 != 0) return c2
            return sequence.compareTo(other.sequence)
        }
    }

    private data class Prev(val key: StateKey, val edgeId: Int)
    private data class SearchPath(val edges: List<GraphEdge>, val costSeconds: Double, val drivingSeconds: Double)

    fun route(request: RouteRequest): Result<OfflineRouteResult> = runCatching {
        if (request.profile != RoutingProfile.CAR && request.profile != RoutingProfile.BICYCLE) {
            error("Apenas os perfis de automóvel e bicicleta são suportados fora de linha.")
        }
        if (request.waypoints.isNotEmpty()) error("Paragens intermédias não são suportadas no cálculo offline.")
        if (graph.edges.isEmpty() || graph.nodes.isEmpty()) error("Não existem dados de estrada descarregados para esta região.")
        val fromSnap = nearestNode(request.origin) ?: error("O ponto de partida está a mais de ${maxSnapDistanceMeters.toInt()} m da rede rodoviária descarregada.")
        val toSnap = nearestNode(request.destination) ?: error("O destino está a mais de ${maxSnapDistanceMeters.toInt()} m da rede rodoviária descarregada.")
        if (fromSnap.first == toSnap.first) error("A partida e o destino coincidem na rede rodoviária.")
        val allowedEdges = graph.edges.filter { edge -> edgeAllowed(edge, request) }
        val primary = search(fromSnap.first, toSnap.first, allowedEdges, emptySet(), request)
            ?: error("Não foi possível encontrar um trajeto entre a partida e o destino com os dados descarregados e as preferências selecionadas.")
        val primaryRoute = buildRoute(primary.edges, request, snapped = true)
        val alternatives = ArrayList<Route>()
        if (request.alternatives && primary.edges.size >= 3) {
            val candidates = listOf(primary.edges.size * 35 / 100, primary.edges.size * 65 / 100).distinct()
            val primaryKey = primary.edges.joinToString(",") { it.id.toString() }
            val seen = HashSet<String>().apply { add(primaryKey) }
            for (center in candidates) {
                // Ban the selected primary edge so the search must find a genuinely different path.
                val banned = setOf(primary.edges[center].id)
                val alt = search(fromSnap.first, toSnap.first, allowedEdges, banned, request) ?: continue
                val key = alt.edges.joinToString(",") { it.id.toString() }
                if (!seen.add(key)) continue
                if (alt.costSeconds > primary.costSeconds * 1.8 + 180.0) continue
                alternatives.add(buildRoute(alt.edges, request, snapped = true))
                if (alternatives.size >= 2) break
            }
        }
        OfflineRouteResult(
            route = primaryRoute, alternatives = alternatives.sortedBy { it.durationSeconds },
            snappedOrigin = fromSnap.second, snappedDestination = toSnap.second,
            originSnapMeters = GeoMath.haversineMeters(request.origin, fromSnap.second),
            destinationSnapMeters = GeoMath.haversineMeters(request.destination, toSnap.second),
        )
    }

    private fun nearestNode(point: GeoPoint): Pair<Long, GeoPoint>? {
        var bestId: Long? = null
        var bestDistance = Double.MAX_VALUE
        var bestPoint: GeoPoint? = null
        for ((id, p) in graph.nodes) {
            if (id !in incidentNodes) continue
            // Cheap bounding pre-filter using latitude difference.
            if (kotlin.math.abs(p.latitude - point.latitude) > 0.02) continue
            val d = GeoMath.haversineMeters(point, p)
            if (d < bestDistance) { bestDistance = d; bestId = id; bestPoint = p }
        }
        val id = bestId ?: return null
        if (bestDistance > maxSnapDistanceMeters) return null
        return id to bestPoint!!
    }

    private fun edgeAllowed(edge: GraphEdge, request: RouteRequest): Boolean {
        if (request.profile == RoutingProfile.BICYCLE) {
            if (!OfflineGraphBuilder.isBicycleGraphClass(edge.roadClass)) return false
            return BicycleRouting.isAllowedClass(edge.roadClass, request.avoidUnpaved && !request.rallyMode, edge.paved)
        }
        if (!OfflineGraphBuilder.isCarGraphClass(edge.roadClass)) return false
        if (request.avoidTolls && edge.toll) return false
        if (request.avoidHighways && (edge.roadClass == "motorway" || edge.roadClass == "trunk" || edge.roadClass.endsWith("_link"))) return false
        if (request.avoidUnpaved && !request.rallyMode && edge.paved == false) return false
        return true
    }

    private fun edgeTravelSeconds(edge: GraphEdge, request: RouteRequest): Double =
        if (request.profile == RoutingProfile.BICYCLE) {
            val speed = BicycleRouting.speedKmh(edge.roadClass, edge.paved)
            edge.distanceMeters / (speed / 3.6)
        } else edge.distanceMeters / (edge.speedKmh / 3.6)

    private fun edgeCostSeconds(edge: GraphEdge, request: RouteRequest): Double =
        if (request.profile == RoutingProfile.BICYCLE) {
            edgeTravelSeconds(edge, request) * BicycleRouting.costMultiplier(edge.roadClass)
        } else {
            val rallyFactor = if (request.rallyMode) RallyRouting.multiplier(edge.paved, edge.roadClass) else 1.0
            edgeTravelSeconds(edge, request) * rallyFactor
        }

    private fun maxSpeedMpsFor(request: RouteRequest): Double =
        if (request.profile == RoutingProfile.BICYCLE) BicycleRouting.MAX_SPEED_MPS else maxSpeedMps

    private fun turnAllowed(viaNodeId: Long, incomingWayId: Long, outgoingWayId: Long): Boolean {
        if (incomingWayId == 0L) return true
        val rules = restrictionsByVia[viaNodeId] ?: return true
        if (rules.isEmpty()) return true
        var hasOnly = false
        var onlyAllows = false
        for (rule in rules) {
            if (rule.fromWayId != incomingWayId) continue
            when (rule.type) {
                TurnRestrictionType.NO_TURN -> if (rule.toWayId == outgoingWayId) return false
                TurnRestrictionType.ONLY_TURN -> {
                    hasOnly = true
                    if (rule.toWayId == outgoingWayId) onlyAllows = true
                }
            }
        }
        return !hasOnly || onlyAllows
    }

    private fun search(from: Long, to: Long, allowedEdges: List<GraphEdge>, bannedEdgeIds: Set<Int>, request: RouteRequest): SearchPath? {
        val outgoingAllowed: Map<Long, List<GraphEdge>> = allowedEdges.filter { it.id !in bannedEdgeIds }.groupBy { it.from }
        val targetPoint = graph.nodes.getValue(to)
        val gScore = HashMap<StateKey, Double>()
        val cameFrom = HashMap<StateKey, Prev>()
        val queue = PriorityQueue<QueueEntry>()
        val start = StateKey(from, 0L)
        gScore[start] = 0.0
        var sequence = 0L
        val maxHeuristicMps = maxSpeedMpsFor(request)
        queue.add(QueueEntry(heuristic(graph.nodes.getValue(from), targetPoint, maxHeuristicMps), 0.0, start, sequence++))
        var goal: StateKey? = null
        while (queue.isNotEmpty()) {
            val current = queue.poll()
            val best = gScore[current.key] ?: continue
            if (current.g > best + 1e-9) continue
            if (current.key.nodeId == to) { goal = current.key; break }
            val nodePoint = graph.nodes[current.key.nodeId] ?: continue
            for (edge in outgoingAllowed[current.key.nodeId].orEmpty()) {
                if (!turnAllowed(current.key.nodeId, current.key.incomingWayId, edge.wayId)) continue
                val nextPoint = graph.nodes[edge.to] ?: continue
                val turnPenalty = if (current.key.incomingWayId != 0L && current.key.incomingWayId != edge.wayId) TURN_PENALTY_SECONDS else 0.0
                val edgeTime = edgeCostSeconds(edge, request)
                val nextKey = StateKey(edge.to, edge.wayId)
                val tentative = best + edgeTime + turnPenalty
                val existing = gScore[nextKey]
                if (existing == null || tentative < existing - 1e-9) {
                    gScore[nextKey] = tentative
                    cameFrom[nextKey] = Prev(current.key, edge.id)
                    queue.add(QueueEntry(tentative + heuristic(nextPoint, targetPoint, maxHeuristicMps), tentative, nextKey, sequence++))
                }
            }
        }
        val end = goal ?: return null
        val edgesReversed = ArrayList<GraphEdge>()
        val edgeById = allowedEdges.associateBy { it.id }
        var cursor = end
        while (cursor != start) {
            val prev = cameFrom[cursor] ?: return null
            edgesReversed.add(edgeById.getValue(prev.edgeId))
            cursor = prev.key
        }
        val edges = edgesReversed.reversed()
        val driving = edges.sumOf { edgeTravelSeconds(it, request) }
        return SearchPath(edges, gScore.getValue(end), driving)
    }

    /** Admissible heuristic: straight-line distance divided by the fastest speed in the graph. */
    private fun heuristic(from: GeoPoint, to: GeoPoint, maxMps: Double = maxSpeedMps): Double = GeoMath.haversineMeters(from, to) / maxMps

    private fun buildRoute(edges: List<GraphEdge>, request: RouteRequest, snapped: Boolean): Route {
        val lang = request.language
        val coordinates = ArrayList<GeoPoint>()
        coordinates.add(graph.nodes.getValue(edges.first().from))
        edges.forEach { coordinates.add(graph.nodes.getValue(it.to)) }
        val distance = edges.sumOf { it.distanceMeters }
        val duration = edges.sumOf { edgeTravelSeconds(it, request) }

        // Group consecutive edges of the same way/name into instruction steps.
        data class Group(val edges: MutableList<GraphEdge> = ArrayList(), var name: String? = null, var wayId: Long = -1, var roadClass: String = "")
        val groups = ArrayList<Group>()
        for (edge in edges) {
            val last = groups.lastOrNull()
            if (last != null && last.wayId == edge.wayId && last.name == edge.name) {
                last.edges.add(edge)
            } else {
                groups.add(Group(mutableListOf(edge), edge.name, edge.wayId, edge.roadClass))
            }
        }
        val steps = ArrayList<RouteStep>()
        var cumulative = 0.0
        for ((index, group) in groups.withIndex()) {
            val groupStart = cumulative
            val groupDistance = group.edges.sumOf { it.distanceMeters }
            val groupDuration = group.edges.sumOf { edgeTravelSeconds(it, request) }
            cumulative += groupDistance
            val geometry = ArrayList<GeoPoint>()
            geometry.add(graph.nodes.getValue(group.edges.first().from))
            group.edges.forEach { geometry.add(graph.nodes.getValue(it.to)) }
            val type: ManeuverType
            val modifier: ManeuverModifier
            val instruction: String
            if (index == 0) {
                type = ManeuverType.DEPART; modifier = ManeuverModifier.STRAIGHT
                instruction = ManeuverTextGenerator.generate(type, modifier, group.name, null, null, lang)
            } else {
                val previous = groups[index - 1].edges.last()
                val first = group.edges.first()
                val incomingBearing = GeoMath.initialBearingDegrees(graph.nodes.getValue(previous.from), graph.nodes.getValue(previous.to))
                val outgoingBearing = GeoMath.initialBearingDegrees(graph.nodes.getValue(first.from), graph.nodes.getValue(first.to))
                val delta = GeoMath.headingDeltaDegrees(incomingBearing, outgoingBearing)
                val absDelta = kotlin.math.abs(delta)
                modifier = when {
                    absDelta <= 20.0 -> ManeuverModifier.STRAIGHT
                    delta > 0 -> when { absDelta <= 45.0 -> ManeuverModifier.SLIGHT_RIGHT; absDelta >= 160.0 -> ManeuverModifier.U_TURN; absDelta >= 135.0 -> ManeuverModifier.SHARP_RIGHT; else -> ManeuverModifier.RIGHT }
                    else -> when { absDelta <= 45.0 -> ManeuverModifier.SLIGHT_LEFT; absDelta >= 160.0 -> ManeuverModifier.U_TURN; absDelta >= 135.0 -> ManeuverModifier.SHARP_LEFT; else -> ManeuverModifier.LEFT }
                }
                type = if (modifier == ManeuverModifier.STRAIGHT) ManeuverType.CONTINUE else ManeuverType.TURN
                instruction = ManeuverTextGenerator.generate(type, modifier, group.name, null, null, lang)
            }
            steps.add(
                RouteStep(
                    index = steps.size, instruction = instruction, roadName = group.name, ref = null,
                    distanceMeters = groupDistance, durationSeconds = groupDuration, maneuverType = type, modifier = modifier,
                    startOffsetMeters = groupStart, endOffsetMeters = cumulative, geometry = geometry, exitNumber = null,
                ),
            )
        }
        steps.add(
            RouteStep(
                index = steps.size, instruction = ManeuverTextGenerator.generate(ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, null, null, null, lang),
                roadName = null, ref = null, distanceMeters = 0.0, durationSeconds = 0.0, maneuverType = ManeuverType.ARRIVE,
                modifier = ManeuverModifier.STRAIGHT, startOffsetMeters = cumulative, endOffsetMeters = cumulative,
                geometry = listOf(coordinates.last()), exitNumber = null,
            ),
        )
        return Route(
            providerId = "offline", profile = request.profile, geometry = coordinates, distanceMeters = distance,
            durationSeconds = duration, steps = steps, attribution = "© OpenStreetMap contributors (ODbL)",
            avoidTolls = request.avoidTolls, avoidHighways = request.avoidHighways, avoidUnpaved = request.avoidUnpaved,
            rallyMode = request.rallyMode, isOffline = true, dataSource = "Offline road graph" + if (graph.regionName.isNotBlank()) " (${graph.regionName})" else "",
        )
    }

    companion object {
        const val TURN_PENALTY_SECONDS = 3.0
    }
}
