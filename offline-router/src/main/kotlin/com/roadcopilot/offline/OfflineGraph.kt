package com.roadcopilot.offline

import com.roadcopilot.geo.BoundingBox
import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.hazard.OsmCorridor
import com.roadcopilot.hazard.OsmTagExtractor
import com.roadcopilot.hazard.OsmWay
import com.roadcopilot.hazard.RoadAttributes
import java.util.Locale

enum class PoiCategory { FUEL, CHARGING, PARKING, REST_AREA, PLACE, OTHER }

data class PointOfInterest(
    val id: Long,
    val name: String?,
    val category: PoiCategory,
    val point: GeoPoint,
    val tags: Map<String, String> = emptyMap(),
)

/** Directed edge between two graph nodes. Geometry is the sequence of consecutive edges. */
data class GraphEdge(
    val id: Int,
    val from: Long,
    val to: Long,
    val wayId: Long,
    val name: String?,
    val roadClass: String,
    val distanceMeters: Double,
    val speedKmh: Double,
    val toll: Boolean,
    /** null = unknown surface. */
    val paved: Boolean?,
)

enum class TurnRestrictionType { NO_TURN, ONLY_TURN }

data class TurnRestriction(
    val viaNodeId: Long,
    val fromWayId: Long,
    val toWayId: Long,
    val type: TurnRestrictionType,
)

/** Local road graph built from OSM data. Nodes keep OSM node ids (or synthetic negative ids). */
data class OfflineRoadGraph(
    val version: Int = CURRENT_VERSION,
    val regionName: String = "",
    val bounds: BoundingBox,
    val nodes: Map<Long, GeoPoint>,
    val edges: List<GraphEdge>,
    val restrictions: List<TurnRestriction> = emptyList(),
    val pois: List<PointOfInterest> = emptyList(),
    val createdAtMillis: Long = 0L,
    val source: String = "overpass",
) {
    val nodeCount: Int get() = nodes.size
    val edgeCount: Int get() = edges.size
    val maxSpeedKmh: Double get() = edges.maxOfOrNull { it.speedKmh } ?: 100.0

    companion object {
        const val CURRENT_VERSION = 1
    }
}

class GraphIntegrityException(message: String) : Exception(message)

/** Builds a routable directed graph (car profile) from OSM corridor data. */
object OfflineGraphBuilder {
    private val excludedHighways = setOf(
        "footway", "path", "cycleway", "pedestrian", "steps", "bridleway", "corridor", "construction", "proposed",
        "raceway", "bus_guideway", "escape", "platform", "bus_stop", "elevator", "via_ferrata", "abandoned", "disused",
    )
    private val drivableHighways = setOf(
        "motorway", "trunk", "primary", "secondary", "tertiary", "unclassified", "residential", "service",
        "living_street", "motorway_link", "trunk_link", "primary_link", "secondary_link", "tertiary_link", "road", "track",
    )
    private val dirtPathHighways = setOf("path")
    private val explicitAccessValues = setOf("yes", "designated", "permissive", "destination")
    private val defaultSpeeds = mapOf(
        "motorway" to 110.0, "motorway_link" to 70.0, "trunk" to 90.0, "trunk_link" to 60.0, "primary" to 80.0,
        "primary_link" to 50.0, "secondary" to 70.0, "secondary_link" to 45.0, "tertiary" to 60.0, "tertiary_link" to 40.0,
        "unclassified" to 50.0, "residential" to 30.0, "living_street" to 20.0, "service" to 20.0, "road" to 40.0,
        "track" to 20.0, "path" to 15.0,
    )
    private val noAccessValues = setOf("no", "private")

    private val bicycleSharedHighways = drivableHighways - setOf("motorway", "motorway_link", "trunk", "trunk_link")
    private val bicycleOnlyHighways = setOf("cycleway", "path", "footway", "pedestrian", "bridleway")
    private val bicycleHighways = bicycleSharedHighways + bicycleOnlyHighways

    fun isCarGraphClass(roadClass: String): Boolean = roadClass.lowercase(Locale.ROOT) in drivableHighways

    /** Footpaths/trails explicitly open to motor vehicles; routed only in dirt/rally mode. */
    fun isDirtPathClass(roadClass: String): Boolean = roadClass.lowercase(Locale.ROOT) in dirtPathHighways

    fun isDirtPathAccessibleForCar(attrs: RoadAttributes, tags: Map<String, String>): Boolean {
        val highway = attrs.highwayClass?.lowercase(Locale.ROOT) ?: return false
        if (highway !in dirtPathHighways || attrs.construction) return false
        val motor = (tags["motorcar"] ?: tags["motor_vehicle"] ?: tags["vehicle"])?.lowercase(Locale.ROOT)
        val access = tags["access"]?.lowercase(Locale.ROOT)
        return when {
            motor != null -> motor in explicitAccessValues
            access != null && access in noAccessValues -> false
            else -> access != null && access in explicitAccessValues
        }
    }

    fun isBicycleGraphClass(roadClass: String): Boolean = roadClass.lowercase(Locale.ROOT) in bicycleHighways

    fun isDrivableForCar(attrs: RoadAttributes, tags: Map<String, String>): Boolean {
        val highway = attrs.highwayClass ?: return false
        if (highway in excludedHighways || highway !in drivableHighways) return false
        if (attrs.construction) return false
        val motor = tags["motorcar"] ?: tags["motor_vehicle"] ?: tags["vehicle"]
        if (motor != null) return motor.lowercase(Locale.ROOT) !in noAccessValues
        val access = attrs.access?.lowercase(Locale.ROOT)
        if (access != null && access in noAccessValues) return false
        return true
    }

    fun isBicycleAccessible(attrs: RoadAttributes, tags: Map<String, String>): Boolean {
        val highway = attrs.highwayClass ?: return false
        if (attrs.construction) return false
        if (highway !in bicycleHighways) return false
        val bicycle = tags["bicycle"]?.lowercase(Locale.ROOT)
        val access = attrs.access?.lowercase(Locale.ROOT)
        if (bicycle != null && bicycle in noAccessValues) return false
        if (highway in bicycleOnlyHighways) {
            return when (highway) {
                "cycleway", "path", "bridleway" -> bicycle !in noAccessValues && access !in noAccessValues
                "footway", "pedestrian" -> bicycle == "yes" || bicycle == "designated" || bicycle == "permissive"
                else -> false
            }
        }
        if (bicycle == "yes" || bicycle == "designated" || bicycle == "permissive") return true
        if (access != null && access in noAccessValues) return false
        val motor = tags["motorcar"] ?: tags["motor_vehicle"] ?: tags["vehicle"]
        if (motor != null && motor.lowercase(Locale.ROOT) in noAccessValues) return true
        return true
    }

    fun speedKmhFor(attrs: RoadAttributes): Double {
        val mapped = attrs.maxspeedKph
        val base = mapped?.let { it.coerceIn(5.0, 130.0) } ?: defaultSpeeds[attrs.highwayClass] ?: 40.0
        return if (attrs.surface != null && attrs.isPaved == false) minOf(base, 50.0) else base
    }

    fun build(corridor: OsmCorridor, regionName: String, createdAtMillis: Long = 0L, source: String = "overpass"): OfflineRoadGraph {
        val nodes = LinkedHashMap<Long, GeoPoint>()
        val edges = ArrayList<GraphEdge>()
        var nextEdgeId = 1
        var syntheticCounter = -1L

        for (way in corridor.ways.sortedBy { it.id }) {
            val attrs = OsmTagExtractor.attributes(way.tags)
            val carAccess = isDrivableForCar(attrs, way.tags.values) || isDirtPathAccessibleForCar(attrs, way.tags.values)
            val bicycleAccess = isBicycleAccessible(attrs, way.tags.values)
            if (!carAccess && !bicycleAccess) continue
            if (way.points.size < 2) continue
            val nodeIds: List<Long> = if (way.nodeIds.size == way.points.size) way.nodeIds else {
                // Geometry without node refs: synthesise per-way nodes (the way is disconnected from others).
                List(way.points.size) { syntheticCounter-- }
            }
            for (i in way.points.indices) nodes.putIfAbsent(nodeIds[i], way.points[i])
            val onewayAttr = attrs.oneway
            val roundabout = attrs.roundabout
            val forward = when {
                onewayAttr == true -> !attrs.onewayReversed
                roundabout -> true
                else -> true
            }
            val backward = when {
                onewayAttr == true -> attrs.onewayReversed
                roundabout -> false
                else -> true
            }
            val speed = speedKmhFor(attrs)
            val name = attrs.name
            val highwayClass = attrs.highwayClass?.lowercase(Locale.ROOT)
            // A footpath explicitly open to motor vehicles is a drivable dirt track in the car graph.
            val roadClass = if (highwayClass == "path" && isDirtPathAccessibleForCar(attrs, way.tags.values)) "track"
            else attrs.highwayClass ?: "road"
            for (i in 0 until way.points.size - 1) {
                val a = nodeIds[i]; val b = nodeIds[i + 1]
                if (a == b) continue
                val distance = GeoMath.haversineMeters(nodes.getValue(a), nodes.getValue(b))
                if (distance < 0.05) continue
                if (forward) {
                    edges.add(GraphEdge(nextEdgeId++, a, b, way.id, name, roadClass, distance, speed, attrs.toll == true, attrs.isPaved))
                }
                if (backward) {
                    edges.add(GraphEdge(nextEdgeId++, b, a, way.id, name, roadClass, distance, speed, attrs.toll == true, attrs.isPaved))
                }
            }
        }

        val restrictions = ArrayList<TurnRestriction>()
        for (r in corridor.restrictions) {
            val type = when (r.restriction.lowercase(Locale.ROOT)) {
                "no_left_turn", "no_right_turn", "no_straight_on", "no_u_turn", "no_entry", "no_exit" -> TurnRestrictionType.NO_TURN
                "only_left_turn", "only_right_turn", "only_straight_on", "only_u_turn" -> TurnRestrictionType.ONLY_TURN
                else -> null
            } ?: continue
            if (r.viaNodeId in nodes) restrictions.add(TurnRestriction(r.viaNodeId, r.fromWayId, r.toWayId, type))
        }

        val pois = extractPois(corridor)
        val bounds = if (nodes.isEmpty()) BoundingBox(0.0, 0.0, 0.0, 0.0) else BoundingBox.of(nodes.values.toList())
        return OfflineRoadGraph(
            regionName = regionName, bounds = bounds, nodes = nodes.toSortedMap(), edges = edges,
            restrictions = restrictions, pois = pois, createdAtMillis = createdAtMillis, source = source,
        )
    }

    /** Merges graphs of multiple downloaded regions into one graph (edges renumbered, duplicates by way/nodes skipped). */
    fun merge(graphs: List<OfflineRoadGraph>, regionName: String = "merged"): OfflineRoadGraph {
        val nodes = LinkedHashMap<Long, GeoPoint>()
        val edges = ArrayList<GraphEdge>()
        val restrictions = LinkedHashSet<TurnRestriction>()
        val pois = LinkedHashMap<Long, PointOfInterest>()
        val seenEdges = HashSet<String>()
        var edgeId = 1
        for (graph in graphs) {
            for ((id, p) in graph.nodes) nodes.putIfAbsent(id, p)
            for (edge in graph.edges) {
                val key = "${edge.from}>${edge.to}>${edge.wayId}"
                if (seenEdges.add(key)) edges.add(edge.copy(id = edgeId++))
            }
            restrictions.addAll(graph.restrictions)
            for (poi in graph.pois) pois.putIfAbsent(poi.id, poi)
        }
        val bounds = if (nodes.isEmpty()) BoundingBox(0.0, 0.0, 0.0, 0.0) else BoundingBox.of(nodes.values.toList())
        return OfflineRoadGraph(regionName = regionName, bounds = bounds, nodes = nodes.toSortedMap(), edges = edges, restrictions = restrictions.toList(), pois = pois.values.toList(), source = "merged")
    }

    private fun extractPois(corridor: OsmCorridor): List<PointOfInterest> {
        val result = LinkedHashMap<Long, PointOfInterest>()
        fun category(tags: Map<String, String>): PoiCategory? {
            val amenity = tags["amenity"]?.lowercase(Locale.ROOT)
            val highway = tags["highway"]?.lowercase(Locale.ROOT)
            val tourism = tags["tourism"]?.lowercase(Locale.ROOT)
            return when {
                amenity == "fuel" -> PoiCategory.FUEL
                amenity == "charging_station" -> PoiCategory.CHARGING
                amenity == "parking" || amenity == "parking_entrance" || amenity == "motorcycle_parking" -> PoiCategory.PARKING
                highway == "rest_area" || highway == "services" -> PoiCategory.REST_AREA
                tourism == "rest_area" || tourism == "caravan_site" || tourism == "camp_site" -> PoiCategory.REST_AREA
                tags["place"]?.lowercase(Locale.ROOT) in setOf("city", "town", "village", "hamlet", "suburb", "locality") -> PoiCategory.PLACE
                else -> null
            }
        }
        val relevantTags = setOf("amenity", "highway", "tourism", "place", "name")
        for (node in corridor.nodes) {
            val cat = category(node.tags.values) ?: continue
            val tags = node.tags.values.filterKeys { it in relevantTags }
            result[node.id] = PointOfInterest(node.id, node.tags["name"], cat, node.point, tags)
        }
        for (way in corridor.ways) {
            val cat = category(way.tags.values) ?: continue
            // POI areas (e.g., parking polygons) are represented by a representative point (first geometry point).
            val point = way.points.firstOrNull() ?: continue
            if (way.id in result) continue
            val tags = way.tags.values.filterKeys { it in relevantTags }
            result[way.id] = PointOfInterest(way.id, way.tags["name"], cat, point, tags)
        }
        return result.values.toList()
    }
}
