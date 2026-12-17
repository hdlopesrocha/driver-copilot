package com.roadcopilot.hazard

import com.roadcopilot.geo.GeoPoint

enum class HazardCategory { ROAD_GEOMETRY, ELEVATION, INFRASTRUCTURE, ENVIRONMENTAL, ROAD_SURFACE }

enum class HazardSeverity { INFO, LOW, MEDIUM, HIGH, CRITICAL }

enum class HazardSource { OSM_TAG, GEOMETRY_ANALYSIS, ELEVATION_ANALYSIS, ROUTE_SNAPSHOT, USER_REPORT }

/** Explicitly mapped hazards are facts from data; inferred hazards are predictions. Never mix the wording. */
enum class MappingStatus { EXPLICITLY_MAPPED, INFERRED }

enum class HazardType(val category: HazardCategory, val defaultSeverity: HazardSeverity) {
    // Road geometry
    SHARP_BEND(HazardCategory.ROAD_GEOMETRY, HazardSeverity.MEDIUM),
    HAIRPIN(HazardCategory.ROAD_GEOMETRY, HazardSeverity.HIGH),
    CONSECUTIVE_BENDS(HazardCategory.ROAD_GEOMETRY, HazardSeverity.MEDIUM),
    BLIND_BEND(HazardCategory.ROAD_GEOMETRY, HazardSeverity.HIGH),
    SUDDEN_CURVATURE_CHANGE(HazardCategory.ROAD_GEOMETRY, HazardSeverity.MEDIUM),
    WINDING_ROAD(HazardCategory.ROAD_GEOMETRY, HazardSeverity.MEDIUM),
    // Elevation
    STEEP_DESCENT(HazardCategory.ELEVATION, HazardSeverity.MEDIUM),
    STEEP_CLIMB(HazardCategory.ELEVATION, HazardSeverity.LOW),
    ABRUPT_GRADIENT_CHANGE(HazardCategory.ELEVATION, HazardSeverity.MEDIUM),
    MOUNTAIN_ROAD(HazardCategory.ELEVATION, HazardSeverity.MEDIUM),
    DESCENT_BEFORE_SHARP_CURVE(HazardCategory.ELEVATION, HazardSeverity.HIGH),
    // Infrastructure
    NARROW_BRIDGE(HazardCategory.INFRASTRUCTURE, HazardSeverity.MEDIUM),
    NARROW_ROAD(HazardCategory.INFRASTRUCTURE, HazardSeverity.MEDIUM),
    SINGLE_LANE_ROAD(HazardCategory.INFRASTRUCTURE, HazardSeverity.LOW),
    TUNNEL(HazardCategory.INFRASTRUCTURE, HazardSeverity.LOW),
    RAILWAY_CROSSING(HazardCategory.INFRASTRUCTURE, HazardSeverity.HIGH),
    FORD(HazardCategory.INFRASTRUCTURE, HazardSeverity.HIGH),
    ROADWORKS(HazardCategory.INFRASTRUCTURE, HazardSeverity.MEDIUM),
    SPEED_BUMP(HazardCategory.INFRASTRUCTURE, HazardSeverity.LOW),
    TRAFFIC_CALMING(HazardCategory.INFRASTRUCTURE, HazardSeverity.LOW),
    PEDESTRIAN_CROSSING(HazardCategory.INFRASTRUCTURE, HazardSeverity.LOW),
    JUNCTION(HazardCategory.INFRASTRUCTURE, HazardSeverity.LOW),
    ROUNDABOUT(HazardCategory.INFRASTRUCTURE, HazardSeverity.LOW),
    INTERSECTION(HazardCategory.INFRASTRUCTURE, HazardSeverity.LOW),
    // Environmental
    FALLING_ROCKS(HazardCategory.ENVIRONMENTAL, HazardSeverity.HIGH),
    LANDSLIDE(HazardCategory.ENVIRONMENTAL, HazardSeverity.HIGH),
    CLIFF(HazardCategory.ENVIRONMENTAL, HazardSeverity.MEDIUM),
    FLOOD_PRONE_CROSSING(HazardCategory.ENVIRONMENTAL, HazardSeverity.HIGH),
    ANIMAL_CROSSING(HazardCategory.ENVIRONMENTAL, HazardSeverity.MEDIUM),
    DANGEROUS_SECTION(HazardCategory.ENVIRONMENTAL, HazardSeverity.MEDIUM),
    // Road surface
    GRAVEL_ROAD(HazardCategory.ROAD_SURFACE, HazardSeverity.LOW),
    UNPAVED_ROAD(HazardCategory.ROAD_SURFACE, HazardSeverity.MEDIUM),
    COBBLESTONE_ROAD(HazardCategory.ROAD_SURFACE, HazardSeverity.LOW),
    SAND_ROAD(HazardCategory.ROAD_SURFACE, HazardSeverity.MEDIUM),
    MUD_ROAD(HazardCategory.ROAD_SURFACE, HazardSeverity.HIGH),
    POOR_SURFACE(HazardCategory.ROAD_SURFACE, HazardSeverity.MEDIUM),
    OTHER(HazardCategory.INFRASTRUCTURE, HazardSeverity.LOW),
}

/**
 * A road hazard. Geometry can be a point (equal start/end coordinates) or an interval along the
 * road/route. Offsets are relative to the geometry that produced the hazard unless road-analysis
 * has mapped them onto the route.
 */
data class Hazard(
    val id: String,
    val type: HazardType,
    val category: HazardCategory = type.category,
    val severity: HazardSeverity = type.defaultSeverity,
    val confidence: Double,
    val source: HazardSource,
    val mapping: MappingStatus,
    val roadId: String?,
    val location: GeoPoint,
    val startCoord: GeoPoint = location,
    val endCoord: GeoPoint = location,
    val startOffsetMeters: Double? = null,
    val endOffsetMeters: Double? = null,
    val relatedCurveId: String? = null,
    val attributes: Map<String, String> = emptyMap(),
    val timestampMillis: Long? = null,
) {
    val isPoint: Boolean get() = startOffsetMeters == null || endOffsetMeters == null ||
        kotlin.math.abs(endOffsetMeters - startOffsetMeters) < 1.0
    val lengthMeters: Double get() = if (startOffsetMeters != null && endOffsetMeters != null) (endOffsetMeters - startOffsetMeters).coerceAtLeast(0.0) else 0.0
}

/** Immutable OSM tag map; absent keys mean unknown. */
data class RoadTags(val values: Map<String, String> = emptyMap()) {
    operator fun get(key: String): String? = values[key]?.trim()?.takeIf { it.isNotEmpty() }
    fun has(key: String): Boolean = get(key) != null
    fun anyOf(vararg keys: String): Boolean = keys.any { has(it) }
    fun isEmpty(): Boolean = values.isEmpty()
}

data class RoadAttributes(
    val highwayClass: String? = null,
    val name: String? = null,
    val ref: String? = null,
    val maxspeedKph: Double? = null,
    val maxspeedRaw: String? = null,
    val maxspeedAdvisoryKph: Double? = null,
    val surface: String? = null,
    val smoothness: String? = null,
    val widthMeters: Double? = null,
    val maxwidthMeters: Double? = null,
    val lanes: Int? = null,
    val oneway: Boolean? = null,
    val onewayReversed: Boolean = false,
    val inclinePercent: Double? = null,
    val inclineRaw: String? = null,
    val bridge: Boolean? = null,
    val tunnel: Boolean? = null,
    val junction: String? = null,
    val destination: String? = null,
    val access: String? = null,
    val motorVehicleAccess: String? = null,
    val toll: Boolean? = null,
    val ford: Boolean? = null,
    val roundabout: Boolean = false,
    val construction: Boolean = false,
    val tracktype: String? = null,
    val lanesForward: Int? = null,
) {
    val isPaved: Boolean? get() = when (surface?.lowercase()) {
        null -> null
        in setOf("asphalt", "concrete", "concrete:lanes", "concrete:plates", "paved", "paving_stones", "chipseal", "bitmac", "tarmac") -> true
        else -> false
    }
}

data class OsmWay(
    val id: Long,
    val points: List<GeoPoint>,
    val tags: RoadTags,
    val nodeIds: List<Long> = emptyList(),
)

data class OsmNode(val id: Long, val point: GeoPoint, val tags: RoadTags)

data class OsmRestriction(
    val id: Long,
    val fromWayId: Long,
    val viaNodeId: Long,
    val toWayId: Long,
    val restriction: String,
)

data class OsmCorridor(
    val ways: List<OsmWay>,
    val nodes: List<OsmNode> = emptyList(),
    val source: String = "overpass",
    val restrictions: List<OsmRestriction> = emptyList(),
)
