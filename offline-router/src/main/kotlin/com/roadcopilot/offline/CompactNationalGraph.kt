package com.roadcopilot.offline

import com.roadcopilot.geo.BoundingBox
import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.routing.ManeuverModifier
import com.roadcopilot.routing.ManeuverTextGenerator
import com.roadcopilot.routing.ManeuverType
import com.roadcopilot.routing.Route
import com.roadcopilot.routing.RouteRequest
import com.roadcopilot.routing.RouteStep
import com.roadcopilot.routing.RoutingProfile
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.PriorityQueue

/**
 * Memory-compact national road graph loaded from graph.rcn (CSR adjacency + primitive arrays).
 * Designed for country-sized packs built from official Geofabrik extracts: nodes are stored as
 * microdegree integers, edges as fixed 19-byte records and road names/way ids are interned.
 */
class CompactNationalGraph(
    val createdAtMillis: Long,
    val regionName: String,
    val source: String,
    val bounds: BoundingBox,
    val wayIds: LongArray,
    val names: Array<String>,
    val latE7: IntArray,
    val lonE7: IntArray,
    val offsets: IntArray,
    val edgeTo: IntArray,
    val edgeWay: IntArray,
    val edgeName: IntArray,
    val edgeDistanceMeters: FloatArray,
    val edgeSpeedKmh: ByteArray,
    val edgeClass: ByteArray,
    val edgeFlags: ByteArray,
    val restrictionVia: IntArray,
    val restrictionFromWay: IntArray,
    val restrictionToWay: IntArray,
    val restrictionType: ByteArray,
    val incident: BooleanArray,
    val maxSpeedKmh: Double,
) {
    val nodeCount: Int get() = latE7.size
    val edgeCount: Int get() = edgeTo.size

    fun nodePoint(node: Int): GeoPoint = GeoPoint(latE7[node] / 1e7, lonE7[node] / 1e7)

    fun edgeSpeed(edge: Int): Double = (edgeSpeedKmh[edge].toInt() and 0xFF).toDouble()

    fun edgePaved(edge: Int): Boolean? = when (edgeFlags[edge].toInt() and 6) {
        2 -> true
        4 -> false
        else -> null
    }

    fun edgeToll(edge: Int): Boolean = (edgeFlags[edge].toInt() and 1) != 0

    fun edgeRoadClass(edge: Int): String = ROAD_CLASSES.getOrElse(edgeClass[edge].toInt() and 0xFF) { "road" }

    fun edgeNameString(edge: Int): String? {
        val idx = edgeName[edge]
        return if (idx in names.indices) names[idx] else null
    }

    fun edgeWayId(edge: Int): Long = wayIds[edgeWay[edge]]

    companion object {
        val ROAD_CLASSES = arrayOf(
            "motorway", "motorway_link", "trunk", "trunk_link",
            "primary", "primary_link", "secondary", "secondary_link",
            "tertiary", "tertiary_link", "unclassified", "residential",
            "living_street", "service", "road", "track",
            "cycleway", "path", "footway", "pedestrian", "bridleway", "steps",
        )
        private val MAGIC = "RCNATGR1".toByteArray(Charsets.US_ASCII)

        fun load(file: File): CompactNationalGraph {
            FileChannel.open(file.toPath(), StandardOpenOption.READ).use { channel ->
                val size = channel.size()
                if (size < MAGIC.size + 32 || size > Int.MAX_VALUE) throw GraphIntegrityException("Compact national graph size invalid")
                val buffer = channel.map(FileChannel.MapMode.READ_ONLY, 0, size).order(ByteOrder.BIG_ENDIAN)
                val bodyEnd = size.toInt() - 32
                val digest = MessageDigest.getInstance("SHA-256")
                val bodyView = buffer.duplicate()
                bodyView.position(0); bodyView.limit(bodyEnd)
                digest.update(bodyView)
                val expected = digest.digest()
                val trailing = ByteArray(32)
                buffer.position(bodyEnd); buffer.get(trailing)
                if (!MessageDigest.isEqual(expected, trailing)) {
                    throw GraphIntegrityException("Compact national graph checksum mismatch (corrupted data)")
                }
                buffer.position(0)
                val magic = ByteArray(MAGIC.size); buffer.get(magic)
                if (!magic.contentEquals(MAGIC)) throw GraphIntegrityException("Unsupported compact national graph magic")
                val version = buffer.getInt()
                if (version != 1) throw GraphIntegrityException("Unsupported compact national graph version $version")
                val createdAt = buffer.getLong()
                fun readString(): String? {
                    val length = buffer.getInt()
                    if (length == -1) return null
                    if (length < 0 || length > 1_000_000 || length > buffer.remaining()) throw GraphIntegrityException("Invalid string length")
                    val bytes = ByteArray(length); buffer.get(bytes)
                    return String(bytes, Charsets.UTF_8)
                }
                val regionName = readString() ?: ""
                val source = readString() ?: ""
                val bounds = BoundingBox(buffer.getDouble(), buffer.getDouble(), buffer.getDouble(), buffer.getDouble())
                if (!bounds.south.isFinite() || !bounds.west.isFinite() || !bounds.north.isFinite() || !bounds.east.isFinite()) {
                    throw GraphIntegrityException("Invalid compact graph bounds")
                }
                val wayCount = buffer.getInt()
                if (wayCount !in 0..5_000_000) throw GraphIntegrityException("Invalid way count")
                val wayIds = LongArray(wayCount) { buffer.getLong() }
                val nameCount = buffer.getInt()
                if (nameCount !in 0..5_000_000) throw GraphIntegrityException("Invalid name count")
                val names = Array(nameCount) { readString() ?: "" }
                val nodeCount = buffer.getInt()
                if (nodeCount !in 0..50_000_000) throw GraphIntegrityException("Invalid node count")
                val latE7 = IntArray(nodeCount) { buffer.getInt() }
                val lonE7 = IntArray(nodeCount) { buffer.getInt() }
                for (i in 0 until nodeCount) {
                    if (latE7[i] !in -900_000_000..900_000_000 || lonE7[i] !in -1_800_000_000..1_800_000_000) {
                        throw GraphIntegrityException("Invalid compact graph node coordinate")
                    }
                }
                val edgeCount = buffer.getInt()
                if (edgeCount !in 0..50_000_000) throw GraphIntegrityException("Invalid edge count")
                val offsets = IntArray(nodeCount + 1) { buffer.getInt() }
                if (offsets[0] != 0 || offsets[nodeCount] != edgeCount) throw GraphIntegrityException("Invalid CSR offsets")
                for (i in 0 until nodeCount) {
                    if (offsets[i] < 0 || offsets[i] > offsets[i + 1]) throw GraphIntegrityException("Invalid CSR offsets")
                }
                val edgeTo = IntArray(edgeCount)
                val edgeWay = IntArray(edgeCount)
                val edgeName = IntArray(edgeCount)
                val edgeDistance = FloatArray(edgeCount)
                val edgeSpeed = ByteArray(edgeCount)
                val edgeClass = ByteArray(edgeCount)
                val edgeFlags = ByteArray(edgeCount)
                val incident = BooleanArray(nodeCount)
                var maxSpeed = 0.0
                for (e in 0 until edgeCount) {
                    val to = buffer.getInt()
                    val wayIdx = buffer.getInt()
                    val nameIdx = buffer.getInt()
                    val distance = buffer.getFloat()
                    val speed = buffer.get().toInt() and 0xFF
                    val cls = buffer.get().toInt() and 0xFF
                    val flags = buffer.get().toInt() and 0xFF
                    if (to !in 0 until nodeCount || wayIdx !in 0 until wayCount || nameIdx !in -1 until nameCount) {
                        throw GraphIntegrityException("Invalid compact graph edge reference")
                    }
                    if (!distance.isFinite() || distance < 0f || speed <= 0) throw GraphIntegrityException("Invalid compact graph edge attributes")
                    if (cls >= ROAD_CLASSES.size) throw GraphIntegrityException("Invalid compact graph road class")
                    edgeTo[e] = to; edgeWay[e] = wayIdx; edgeName[e] = nameIdx
                    edgeDistance[e] = distance; edgeSpeed[e] = speed.toByte(); edgeClass[e] = cls.toByte(); edgeFlags[e] = flags.toByte()
                    if (speed > maxSpeed) maxSpeed = speed.toDouble()
                }
                // Mark nodes that are incident to at least one edge (for snapping).
                for (node in 0 until nodeCount) {
                    val start = offsets[node]; val end = offsets[node + 1]
                    if (start < end) {
                        incident[node] = true
                        for (e in start until end) incident[edgeTo[e]] = true
                    }
                }
                val restrictionCount = buffer.getInt()
                if (restrictionCount !in 0..5_000_000) throw GraphIntegrityException("Invalid restriction count")
                val rVia = IntArray(restrictionCount)
                val rFrom = IntArray(restrictionCount)
                val rTo = IntArray(restrictionCount)
                val rType = ByteArray(restrictionCount)
                for (i in 0 until restrictionCount) {
                    val via = buffer.getInt(); val from = buffer.getInt(); val to = buffer.getInt(); val kind = buffer.get()
                    if (via !in 0 until nodeCount || from !in 0 until wayCount || to !in 0 until wayCount) {
                        throw GraphIntegrityException("Invalid compact graph restriction reference")
                    }
                    if (kind.toInt() !in 0..1) throw GraphIntegrityException("Invalid compact graph restriction type")
                    rVia[i] = via; rFrom[i] = from; rTo[i] = to; rType[i] = kind
                }
                if (buffer.position() != bodyEnd) throw GraphIntegrityException("Unexpected trailing data in compact national graph")
                return CompactNationalGraph(
                    createdAtMillis = createdAt, regionName = regionName, source = source, bounds = bounds,
                    wayIds = wayIds, names = names, latE7 = latE7, lonE7 = lonE7, offsets = offsets,
                    edgeTo = edgeTo, edgeWay = edgeWay, edgeName = edgeName,
                    edgeDistanceMeters = edgeDistance, edgeSpeedKmh = edgeSpeed, edgeClass = edgeClass, edgeFlags = edgeFlags,
                    restrictionVia = rVia, restrictionFromWay = rFrom, restrictionToWay = rTo, restrictionType = rType,
                    incident = incident, maxSpeedKmh = maxSpeed.coerceAtLeast(10.0),
                )
            }
        }
    }
}

/** A* router over [CompactNationalGraph] with the same semantics as [OfflineRouter]. */
class CompactNationalRouter(
    private val graph: CompactNationalGraph,
    private val maxSnapDistanceMeters: Double = 600.0,
) {
    private data class Rule(val fromWay: Int, val toWay: Int, val type: Int)
    private data class Prev(val key: Long, val edge: Int)
    private data class SearchPath(val edges: IntArray, val nodes: IntArray, val costSeconds: Double)
    private data class QueueEntry(val f: Double, val g: Double, val key: Long, val sequence: Long) : Comparable<QueueEntry> {
        override fun compareTo(other: QueueEntry): Int {
            val c = f.compareTo(other.f); if (c != 0) return c
            val c2 = g.compareTo(other.g); if (c2 != 0) return c2
            return sequence.compareTo(other.sequence)
        }
    }

    private val restrictionsByVia: HashMap<Int, MutableList<Rule>> = HashMap()
    init {
        for (i in graph.restrictionVia.indices) {
            restrictionsByVia.getOrPut(graph.restrictionVia[i]) { ArrayList() }
                .add(Rule(graph.restrictionFromWay[i], graph.restrictionToWay[i], graph.restrictionType[i].toInt()))
        }
    }
    private val maxSpeedMps: Double = graph.maxSpeedKmh / 3.6

    fun route(request: RouteRequest): Result<OfflineRouteResult> = runCatching {
        if (request.profile != RoutingProfile.CAR && request.profile != RoutingProfile.BICYCLE) {
            error("Apenas os perfis de automóvel e bicicleta são suportados fora de linha.")
        }
        if (request.waypoints.isNotEmpty()) error("Paragens intermédias não são suportadas no cálculo offline.")
        if (graph.edgeCount == 0 || graph.nodeCount == 0) error("Não existem dados de estrada descarregados para esta região.")
        val fromSnap = nearestNode(request.origin) ?: error("O ponto de partida está a mais de ${maxSnapDistanceMeters.toInt()} m da rede rodoviária descarregada.")
        val toSnap = nearestNode(request.destination) ?: error("O destino está a mais de ${maxSnapDistanceMeters.toInt()} m da rede rodoviária descarregada.")
        if (fromSnap.first == toSnap.first) error("A partida e o destino coincidem na rede rodoviária.")
        val primary = search(fromSnap.first, toSnap.first, emptySet(), request)
            ?: error("Não foi possível encontrar um trajeto entre a partida e o destino com os dados descarregados e as preferências selecionadas.")
        val primaryRoute = buildRoute(primary, request)
        val alternatives = ArrayList<Route>()
        if (request.alternatives && primary.edges.size >= 3) {
            val candidates = listOf(primary.edges.size * 35 / 100, primary.edges.size * 65 / 100).distinct()
            val primaryKey = primary.edges.joinToString(",")
            val seen = HashSet<String>().apply { add(primaryKey) }
            for (center in candidates) {
                val alt = search(fromSnap.first, toSnap.first, setOf(primary.edges[center]), request) ?: continue
                val key = alt.edges.joinToString(",")
                if (!seen.add(key)) continue
                if (alt.costSeconds > primary.costSeconds * 1.8 + 180.0) continue
                alternatives.add(buildRoute(alt, request))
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

    private fun nearestNode(point: GeoPoint): Pair<Int, GeoPoint>? {
        val targetLat = point.latitude * 1e7
        val targetLon = point.longitude * 1e7
        var bestId = -1
        var bestDistance = Double.MAX_VALUE
        for (node in 0 until graph.nodeCount) {
            if (!graph.incident[node]) continue
            if (kotlin.math.abs(graph.latE7[node] - targetLat) > 200_000.0) continue
            if (kotlin.math.abs(graph.lonE7[node] - targetLon) > 300_000.0) continue
            val p = graph.nodePoint(node)
            val d = GeoMath.haversineMeters(point, p)
            if (d < bestDistance) { bestDistance = d; bestId = node }
        }
        if (bestId < 0 || bestDistance > maxSnapDistanceMeters) return null
        return bestId to graph.nodePoint(bestId)
    }

    private fun edgeAllowed(edge: Int, request: RouteRequest): Boolean {
        val roadClass = graph.edgeRoadClass(edge)
        if (request.profile == RoutingProfile.BICYCLE) {
            if (!OfflineGraphBuilder.isBicycleGraphClass(roadClass)) return false
            return BicycleRouting.isAllowedClass(roadClass, request.avoidUnpaved && !request.rallyMode, graph.edgePaved(edge))
        }
        if (!OfflineGraphBuilder.isCarGraphClass(roadClass)) return false
        if (request.avoidTolls && graph.edgeToll(edge)) return false
        if (request.avoidHighways) {
            val cls = graph.edgeClass[edge].toInt() and 0xFF
            // motorway (0), trunk (2) and any *_link (odd codes 1,3,5,7,9)
            if (cls == 0 || cls == 2 || (cls in 1..9 && cls % 2 == 1)) return false
        }
        if (request.avoidUnpaved && !request.rallyMode) {
            val flag = graph.edgeFlags[edge].toInt() and 6
            if (flag == 4) return false
        }
        return true
    }

    private fun edgeTravelSeconds(edge: Int, request: RouteRequest): Double {
        val distance = graph.edgeDistanceMeters[edge].toDouble()
        return if (request.profile == RoutingProfile.BICYCLE) {
            distance / (BicycleRouting.speedKmh(graph.edgeRoadClass(edge), graph.edgePaved(edge)) / 3.6)
        } else distance / (graph.edgeSpeed(edge) / 3.6)
    }

    private fun edgeCostSeconds(edge: Int, request: RouteRequest): Double {
        val travel = edgeTravelSeconds(edge, request)
        return if (request.profile == RoutingProfile.BICYCLE) {
            travel * BicycleRouting.costMultiplier(graph.edgeRoadClass(edge))
        } else {
            val rallyFactor = if (request.rallyMode) RallyRouting.multiplier(graph.edgePaved(edge), graph.edgeRoadClass(edge)) else 1.0
            travel * rallyFactor
        }
    }

    private fun maxSpeedMpsFor(request: RouteRequest): Double =
        if (request.profile == RoutingProfile.BICYCLE) BicycleRouting.MAX_SPEED_MPS else maxSpeedMps

    private fun turnAllowed(viaNode: Int, incomingWay: Int, outgoingWay: Int): Boolean {
        if (incomingWay < 0) return true
        val rules = restrictionsByVia[viaNode] ?: return true
        var hasOnly = false
        var onlyAllows = false
        for (rule in rules) {
            if (rule.fromWay != incomingWay) continue
            if (rule.type == 0) {
                if (rule.toWay == outgoingWay) return false
            } else {
                hasOnly = true
                if (rule.toWay == outgoingWay) onlyAllows = true
            }
        }
        return !hasOnly || onlyAllows
    }

    private fun stateKey(node: Int, way: Int): Long =
        (node.toLong() shl 32) or ((way + 1).toLong() and 0xFFFFFFFFL)

    private fun keyNode(key: Long): Int = (key ushr 32).toInt()
    private fun keyWay(key: Long): Int = ((key and 0xFFFFFFFFL).toInt()) - 1

    private fun heuristic(node: Int, target: Int, maxMps: Double = maxSpeedMps): Double =
        GeoMath.haversineMeters(graph.nodePoint(node), graph.nodePoint(target)) / maxMps

    private fun search(from: Int, to: Int, bannedEdges: Set<Int>, request: RouteRequest): SearchPath? {
        val gScore = HashMap<Long, Double>()
        val cameFrom = HashMap<Long, Prev>()
        val queue = PriorityQueue<QueueEntry>()
        val start = stateKey(from, -1)
        gScore[start] = 0.0
        var sequence = 0L
        val maxHeuristicMps = maxSpeedMpsFor(request)
        queue.add(QueueEntry(heuristic(from, to, maxHeuristicMps), 0.0, start, sequence++))
        var goal: Long? = null
        while (queue.isNotEmpty()) {
            val current = queue.poll()
            val best = gScore[current.key] ?: continue
            if (current.g > best + 1e-9) continue
            val node = keyNode(current.key)
            if (node == to) { goal = current.key; break }
            val incomingWay = keyWay(current.key)
            val startEdge = graph.offsets[node]
            val endEdge = graph.offsets[node + 1]
            for (edge in startEdge until endEdge) {
                if (edge in bannedEdges) continue
                if (!edgeAllowed(edge, request)) continue
                val nextWay = graph.edgeWay[edge]
                if (!turnAllowed(node, incomingWay, nextWay)) continue
                val nextNode = graph.edgeTo[edge]
                val turnPenalty = if (incomingWay >= 0 && incomingWay != nextWay) OfflineRouter.TURN_PENALTY_SECONDS else 0.0
                val edgeTime = edgeCostSeconds(edge, request)
                val nextKey = stateKey(nextNode, nextWay)
                val tentative = best + edgeTime + turnPenalty
                val existing = gScore[nextKey]
                if (existing == null || tentative < existing - 1e-9) {
                    gScore[nextKey] = tentative
                    cameFrom[nextKey] = Prev(current.key, edge)
                    queue.add(QueueEntry(tentative + heuristic(nextNode, to, maxHeuristicMps), tentative, nextKey, sequence++))
                }
            }
        }
        val end = goal ?: return null
        val edgesReversed = ArrayList<Int>()
        val nodesReversed = ArrayList<Int>()
        nodesReversed.add(keyNode(end))
        var cursor = end
        while (cursor != start) {
            val prev = cameFrom[cursor] ?: return null
            edgesReversed.add(prev.edge)
            cursor = prev.key
            nodesReversed.add(keyNode(cursor))
        }
        edgesReversed.reverse(); nodesReversed.reverse()
        return SearchPath(edgesReversed.toIntArray(), nodesReversed.toIntArray(), gScore.getValue(end))
    }

    private fun buildRoute(path: SearchPath, request: RouteRequest): Route {
        val lang = request.language
        val edges = path.edges
        val nodes = path.nodes
        val coordinates = ArrayList<GeoPoint>(nodes.size)
        for (n in nodes) coordinates.add(graph.nodePoint(n))
        var distance = 0.0
        var duration = 0.0
        for (e in edges) {
            val d = graph.edgeDistanceMeters[e].toDouble()
            distance += d
            duration += edgeTravelSeconds(e, request)
        }
        data class Group(val edges: MutableList<Int> = ArrayList(), var name: String? = null, var wayId: Long = -1, var roadClass: String = "")
        val groups = ArrayList<Group>()
        for (e in edges) {
            val name = graph.edgeNameString(e)
            val wayId = graph.edgeWayId(e)
            val last = groups.lastOrNull()
            if (last != null && last.wayId == wayId && last.name == name) {
                last.edges.add(e)
            } else {
                groups.add(Group(mutableListOf(e), name, wayId, graph.edgeRoadClass(e)))
            }
        }
        val steps = ArrayList<RouteStep>()
        var cumulative = 0.0
        var nodeCursor = 0
        for ((index, group) in groups.withIndex()) {
            val groupStart = cumulative
            var groupDistance = 0.0
            var groupDuration = 0.0
            val geometry = ArrayList<GeoPoint>()
            geometry.add(graph.nodePoint(nodes[nodeCursor]))
            for (e in group.edges) {
                val d = graph.edgeDistanceMeters[e].toDouble()
                groupDistance += d
                groupDuration += edgeTravelSeconds(e, request)
                nodeCursor++
                geometry.add(graph.nodePoint(nodes[nodeCursor]))
            }
            cumulative += groupDistance
            val type: ManeuverType
            val modifier: ManeuverModifier
            val instruction: String
            if (index == 0) {
                type = ManeuverType.DEPART; modifier = ManeuverModifier.STRAIGHT
                instruction = ManeuverTextGenerator.generate(type, modifier, group.name, null, null, lang)
            } else {
                val prevFromNode = nodes[nodeCursor - group.edges.size - 1]
                val prevToNode = nodes[nodeCursor - group.edges.size]
                val firstFromNode = nodes[nodeCursor - group.edges.size]
                val firstToNode = nodes[nodeCursor - group.edges.size + 1]
                val incomingBearing = GeoMath.initialBearingDegrees(graph.nodePoint(prevFromNode), graph.nodePoint(prevToNode))
                val outgoingBearing = GeoMath.initialBearingDegrees(graph.nodePoint(firstFromNode), graph.nodePoint(firstToNode))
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
}
