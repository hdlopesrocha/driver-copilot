package com.roadcopilot.hazard

import java.util.Locale
import kotlin.math.roundToInt

/**
 * Extracts typed road attributes and explicit (OSM-mapped) hazards from OSM tags. Missing or
 * unparseable values remain null/unknown; no default speed limits or surfaces are invented.
 */
object OsmTagExtractor {

    fun attributes(tags: RoadTags): RoadAttributes {
        val maxspeedRaw = tags["maxspeed"]
        val maxspeed = parseSpeedKph(maxspeedRaw)
        val widthRaw = tags["width"]
        val maxwidthRaw = tags["maxwidth"]
        val lanes = parseLanes(tags["lanes"])
        val (oneway, reversed) = parseOneway(tags["oneway"])
        val junction = tags["junction"]
        return RoadAttributes(
            highwayClass = tags["highway"],
            name = tags["name"],
            ref = tags["ref"],
            maxspeedKph = maxspeed,
            maxspeedRaw = maxspeedRaw,
            maxspeedAdvisoryKph = parseSpeedKph(tags["maxspeed:advisory"]),
            surface = tags["surface"],
            smoothness = tags["smoothness"],
            widthMeters = parseLengthMeters(widthRaw),
            maxwidthMeters = parseLengthMeters(maxwidthRaw),
            lanes = lanes,
            oneway = oneway,
            onewayReversed = reversed,
            inclinePercent = parseInclinePercent(tags["incline"]),
            inclineRaw = tags["incline"],
            bridge = parseBooleanFlag(tags["bridge"]),
            tunnel = parseBooleanFlag(tags["tunnel"]),
            junction = junction,
            destination = tags["destination"],
            access = tags["access"],
            motorVehicleAccess = tags["motor_vehicle"] ?: tags["motorcar"],
            toll = parseBooleanFlag(tags["toll"]),
            ford = parseBooleanFlag(tags["ford"]),
            roundabout = junction == "roundabout" || junction == "circular" || tags["highway"] == "mini_roundabout",
            construction = tags["highway"] == "construction" || tags["highway"] == "proposed" || tags.has("construction"),
            tracktype = tags["tracktype"],
            lanesForward = parseLanes(tags["lanes:forward"]),
        )
    }

    /** Parses explicit speed limits. Unit-less numbers are km/h. Returns null for implicit/unknown values. */
    fun parseSpeedKph(raw: String?): Double? {
        val text = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        if (text in setOf("none", "signals", "variable", "walk", "unknown", "default")) return null
        if (text.contains(";")) return null
        val mph = text.contains("mph")
        val knots = text.contains("knot") || text.contains("kn")
        val numberText = text.removeSuffix("km/h").removeSuffix("kmh").removeSuffix("kph").removeSuffix("mph").removeSuffix("knots").removeSuffix("knots").removeSuffix("knot").trim()
        val value = numberText.toDoubleOrNull() ?: return null
        if (value <= 0.0) return null
        val kph = when {
            mph -> value * 1.609344
            knots -> value * 1.852
            else -> value
        }
        return (kph * 10.0).roundToInt() / 10.0
    }

    fun parseLengthMeters(raw: String?): Double? {
        val text = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        if (text == "narrow" || text == "none") return null
        if (text.endsWith("cm")) return text.removeSuffix("cm").trim().toDoubleOrNull()?.div(100.0)
        if (text.endsWith("mm")) return text.removeSuffix("mm").trim().toDoubleOrNull()?.div(1000.0)
        if (text.contains("'")) return tryFeetInches(text)
        if (text.endsWith("ft") || text.endsWith("feet")) {
            val value = text.removeSuffix("feet").removeSuffix("ft").trim().toDoubleOrNull() ?: return null
            return value * 0.3048
        }
        val meters = text.removeSuffix("meters").removeSuffix("meter").removeSuffix("metres").removeSuffix("metre")
            .removeSuffix("m").trim()
        return meters.toDoubleOrNull()
    }

    private fun tryFeetInches(text: String): Double? {
        val match = Regex("""(\d+)'\s*(\d+(?:\.\d+)?)?""").matchEntire(text) ?: return null
        val feet = match.groupValues[1].toDoubleOrNull() ?: return null
        val inches = match.groupValues[2].toDoubleOrNull() ?: 0.0
        return feet * 0.3048 + inches * 0.0254
    }

    private fun parseLanes(raw: String?): Int? {
        val text = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (text.contains(";") || text.contains("|")) return null
        return text.toIntOrNull()?.takeIf { it in 0..20 }
    }

    private fun parseOneway(raw: String?): Pair<Boolean?, Boolean> = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        "yes", "true", "1" -> true to false
        "-1", "reverse" -> true to true
        "no", "false", "0" -> false to false
        else -> null to false
    }

    private fun parseInclinePercent(raw: String?): Double? {
        val text = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        if (text == "up" || text == "down" || text == "steep") return null
        return text.removeSuffix("%").trim().toDoubleOrNull()
    }

    fun parseBooleanFlag(raw: String?): Boolean? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
        null, "", "no", "false", "0" -> null
        "yes", "true", "1", "viaduct", "boardwalk", "covered", "building_passage", "avalanche_protector" -> true
        else -> true
    }

    // ------------------------------------------------------------------ hazards from ways

    fun hazardsFromWay(way: OsmWay): List<Hazard> {
        val tags = way.tags
        val attrs = attributes(tags)
        val location = way.points.firstOrNull() ?: return emptyList()
        val out = LinkedHashMap<HazardType, Hazard>()

        fun add(
            type: HazardType,
            trigger: Map<String, String>,
            severity: HazardSeverity = type.defaultSeverity,
            confidence: Double = 0.9,
            raw: String? = null,
        ) {
            val existing = out[type]
            val attributes = buildMap {
                putAll(trigger)
                put("osmWayId", way.id.toString())
                if (raw != null) put("value", raw)
                attrs.maxspeedKph?.let { put("maxspeedKph", it.toString()) }
            }
            val candidate = Hazard(
                id = "osm-way-${way.id}-${type.name}",
                type = type,
                severity = severity,
                confidence = confidence,
                source = HazardSource.OSM_TAG,
                mapping = MappingStatus.EXPLICITLY_MAPPED,
                roadId = way.id.toString(),
                location = location,
                startCoord = location,
                endCoord = way.points.lastOrNull() ?: location,
                attributes = attributes,
            )
            if (existing == null || candidate.confidence > existing.confidence) out[type] = candidate
        }

        // Explicit hazard tags: hazard=* and hazard:*=yes/*.
        tags["hazard"]?.let { value ->
            val type = hazardValueToType(value)
            add(type, mapOf("hazard" to value), severityForExplicitHazard(type, value), 0.9, value)
        }
        for ((key, value) in tags.values) {
            if (key.startsWith("hazard:")) {
                val v = value.trim().lowercase(Locale.ROOT)
                if (v in setOf("yes", "true", "1", "both", "left", "right")) {
                    val type = hazardValueToType(key.removePrefix("hazard:"))
                    add(type, mapOf(key to value), severityForExplicitHazard(type, value), 0.85, value)
                }
            }
        }

        // Traffic signs that explicitly denote a hazard zone.
        tags["traffic_sign"]?.lowercase(Locale.ROOT)?.let { sign ->
            when {
                sign.contains("animal") -> add(HazardType.ANIMAL_CROSSING, mapOf("traffic_sign" to sign), raw = sign)
                sign.contains("falling_rock") || sign.contains("rockfall") -> add(HazardType.FALLING_ROCKS, mapOf("traffic_sign" to sign), raw = sign)
                sign.contains("landslide") -> add(HazardType.LANDSLIDE, mapOf("traffic_sign" to sign), raw = sign)
                sign.contains("ford") -> add(HazardType.FORD, mapOf("traffic_sign" to sign), raw = sign)
                sign.contains("level_crossing") -> add(HazardType.RAILWAY_CROSSING, mapOf("traffic_sign" to sign), raw = sign)
            }
        }

        // Railway crossing mapped on a way.
        if (tags["railway"] == "level_crossing" || tags["railway"] == "crossing") {
            add(HazardType.RAILWAY_CROSSING, mapOf("railway" to tags["railway"]!!), HazardSeverity.HIGH, 0.95)
        }

        // Ford.
        tags["ford"]?.lowercase(Locale.ROOT)?.let { v ->
            if (v !in setOf("no", "false")) add(HazardType.FORD, mapOf("ford" to v), HazardSeverity.HIGH, 0.9)
        }

        // Traffic calming.
        tags["traffic_calming"]?.lowercase(Locale.ROOT)?.let { v ->
            val type = if (v in setOf("bump", "table", "cushion", "hump", "rumble_strip", "raised_table")) HazardType.SPEED_BUMP else HazardType.TRAFFIC_CALMING
            add(type, mapOf("traffic_calming" to v), raw = v)
        }

        // Natural features.
        when (tags["natural"]) {
            "cliff" -> add(HazardType.CLIFF, mapOf("natural" to "cliff"), raw = "cliff")
            "landslide" -> add(HazardType.LANDSLIDE, mapOf("natural" to "landslide"), raw = "landslide")
        }
        tags["landslide"]?.let { if (it.lowercase(Locale.ROOT) !in setOf("no", "false")) add(HazardType.LANDSLIDE, mapOf("landslide" to it), raw = it) }

        // Bridge / tunnel.
        if (attrs.bridge == true) {
            val narrowWidth = listOfNotNull(attrs.widthMeters, attrs.maxwidthMeters).minOrNull()
            val narrow = (narrowWidth != null && narrowWidth < 5.0) || attrs.lanes == 1
            if (narrow) {
                val severity = if (narrowWidth != null && narrowWidth < 3.5) HazardSeverity.HIGH else HazardSeverity.MEDIUM
                val trigger = buildMap {
                    put("bridge", tags["bridge"] ?: "yes")
                    attrs.widthRaw()?.let { put("width", it) }
                    tags["maxwidth"]?.let { put("maxwidth", it) }
                    attrs.lanes?.let { put("lanes", it.toString()) }
                }
                add(HazardType.NARROW_BRIDGE, trigger, severity, 0.9)
            }
        }
        if (attrs.tunnel == true && tags["tunnel"]?.lowercase(Locale.ROOT) !in setOf("culvert", "no")) {
            add(HazardType.TUNNEL, mapOf("tunnel" to (tags["tunnel"] ?: "yes")), HazardSeverity.LOW, 0.9)
        }

        // Narrow road / single lane.
        attrs.widthMeters?.let { width ->
            if (width < 4.5) {
                val severity = if (width < 3.0) HazardSeverity.HIGH else HazardSeverity.MEDIUM
                add(HazardType.NARROW_ROAD, mapOf("width" to (tags["width"] ?: width.toString())), severity, 0.9)
            }
        }
        if (attrs.lanes == 1 && !attrs.roundabout && attrs.oneway != false && attrs.highwayClass !in setOf("motorway", "trunk")) {
            add(HazardType.SINGLE_LANE_ROAD, mapOf("lanes" to "1"), HazardSeverity.LOW, 0.85)
        }

        // Roundabout / junction.
        if (attrs.roundabout) add(HazardType.ROUNDABOUT, mapOf("junction" to (attrs.junction ?: "roundabout")), raw = attrs.junction)
        if (attrs.junction == "yes" || tags["highway"] == "motorway_junction") {
            add(HazardType.JUNCTION, mapOf("junction" to (attrs.junction ?: "yes")), raw = attrs.junction)
        }

        // Roadworks.
        if (attrs.construction || tags["roadworks"] == "yes" || tags["hazard"] == "roadworks") {
            add(
                HazardType.ROADWORKS,
                buildMap {
                    tags["highway"]?.let { put("highway", it) }
                    tags["construction"]?.let { put("construction", it) }
                },
                HazardSeverity.MEDIUM, 0.9,
            )
        }

        // Winding road.
        if (tags["winding_road"] == "yes" || tags["hazard"] == "winding_road") {
            add(HazardType.WINDING_ROAD, mapOf("winding_road" to "yes"), HazardSeverity.MEDIUM, 0.85)
        }

        // Surface conditions.
        val surface = attrs.surface?.lowercase(Locale.ROOT)
        if (surface != null) {
            when (surface) {
                "gravel", "fine_gravel", "compacted", "pebblestone" ->
                    add(HazardType.GRAVEL_ROAD, mapOf("surface" to surface), raw = surface)
                "unpaved", "dirt", "earth", "ground", "grass", "grass_paver", "clay" ->
                    add(HazardType.UNPAVED_ROAD, mapOf("surface" to surface), raw = surface)
                "sand" -> add(HazardType.SAND_ROAD, mapOf("surface" to surface), raw = surface)
                "mud" -> add(HazardType.MUD_ROAD, mapOf("surface" to surface), HazardSeverity.HIGH, 0.9, surface)
                "cobblestone", "sett", "unhewn_cobblestone", "cobblestone:flattened" ->
                    add(HazardType.COBBLESTONE_ROAD, mapOf("surface" to surface), raw = surface)
            }
        }
        when (attrs.smoothness?.lowercase(Locale.ROOT)) {
            "bad" -> add(HazardType.POOR_SURFACE, mapOf("smoothness" to "bad"), HazardSeverity.MEDIUM, 0.85)
            "very_bad", "horrible", "very_horrible", "impassable" ->
                add(HazardType.POOR_SURFACE, mapOf("smoothness" to attrs.smoothness!!), HazardSeverity.HIGH, 0.9, attrs.smoothness)
        }
        when (attrs.tracktype?.lowercase(Locale.ROOT)) {
            "grade2", "grade3", "grade4", "grade5" ->
                add(HazardType.UNPAVED_ROAD, mapOf("tracktype" to attrs.tracktype!!), HazardSeverity.MEDIUM, 0.8, attrs.tracktype)
        }

        return out.values.toList()
    }

    private fun RoadAttributes.widthRaw(): String? = widthMeters?.let { String.format(Locale.US, "%.1f", it) }

    // ------------------------------------------------------------------ hazards from nodes

    fun hazardsFromNode(node: OsmNode): List<Hazard> {
        val tags = node.tags
        val out = LinkedHashMap<HazardType, Hazard>()
        fun add(type: HazardType, trigger: Map<String, String>, severity: HazardSeverity = type.defaultSeverity, confidence: Double = 0.9) {
            val hazard = Hazard(
                id = "osm-node-${node.id}-${type.name}",
                type = type, severity = severity, confidence = confidence, source = HazardSource.OSM_TAG,
                mapping = MappingStatus.EXPLICITLY_MAPPED, roadId = null, location = node.point,
                attributes = trigger + ("osmNodeId" to node.id.toString()),
            )
            if (out[type] == null) out[type] = hazard
        }
        when (tags["railway"]) {
            "level_crossing" -> add(HazardType.RAILWAY_CROSSING, mapOf("railway" to "level_crossing"), HazardSeverity.HIGH, 0.95)
        }
        val highway = tags["highway"]
        if (highway == "crossing" || (tags.has("crossing") && highway != "traffic_signals")) {
            val trigger = buildMap {
                put("highway", highway ?: "crossing")
                tags["crossing"]?.let { put("crossing", it) }
                tags["crossing:island"]?.let { put("crossing:island", it) }
            }
            add(HazardType.PEDESTRIAN_CROSSING, trigger, HazardSeverity.LOW, 0.9)
        }
        tags["traffic_calming"]?.lowercase(Locale.ROOT)?.let { v ->
            val type = if (v in setOf("bump", "table", "cushion", "hump", "rumble_strip", "raised_table")) HazardType.SPEED_BUMP else HazardType.TRAFFIC_CALMING
            add(type, mapOf("traffic_calming" to v), rawSeverity(type), 0.9)
        }
        tags["ford"]?.lowercase(Locale.ROOT)?.let { if (it !in setOf("no", "false")) add(HazardType.FORD, mapOf("ford" to it), HazardSeverity.HIGH, 0.9) }
        tags["hazard"]?.let { value ->
            val type = hazardValueToType(value)
            add(type, mapOf("hazard" to value), severityForExplicitHazard(type, value), 0.85)
        }
        tags["traffic_sign"]?.lowercase(Locale.ROOT)?.let { sign ->
            when {
                sign.contains("animal") -> add(HazardType.ANIMAL_CROSSING, mapOf("traffic_sign" to sign))
                sign.contains("falling_rock") || sign.contains("rockfall") -> add(HazardType.FALLING_ROCKS, mapOf("traffic_sign" to sign), HazardSeverity.HIGH)
                sign.contains("landslide") -> add(HazardType.LANDSLIDE, mapOf("traffic_sign" to sign), HazardSeverity.HIGH)
            }
        }
        return out.values.toList()
    }

    private fun rawSeverity(type: HazardType): HazardSeverity = type.defaultSeverity

    fun hazardValueToType(raw: String): HazardType = when (raw.trim().lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')) {
        "animal_crossing", "wildlife_crossing", "animals" -> HazardType.ANIMAL_CROSSING
        "falling_rocks", "rockfall", "rock_fall", "rocks" -> HazardType.FALLING_ROCKS
        "landslide", "landslide_zone" -> HazardType.LANDSLIDE
        "cliff", "cliffs" -> HazardType.CLIFF
        "flooding", "flood", "flood_prone", "flood_prone_crossing", "flooded" -> HazardType.FLOOD_PRONE_CROSSING
        "curve", "bend", "sharp_bend", "sharp_curve", "dangerous_curve", "bad_curve" -> HazardType.SHARP_BEND
        "hairpin" -> HazardType.HAIRPIN
        "blind_bend", "blind_curve" -> HazardType.BLIND_BEND
        "winding_road" -> HazardType.WINDING_ROAD
        "steep_descent", "steep_hill", "descent" -> HazardType.STEEP_DESCENT
        "steep_climb", "climb", "steep_incline" -> HazardType.STEEP_CLIMB
        "narrow_road", "narrow" -> HazardType.NARROW_ROAD
        "narrow_bridge" -> HazardType.NARROW_BRIDGE
        "tunnel" -> HazardType.TUNNEL
        "ford" -> HazardType.FORD
        "level_crossing", "railway_crossing" -> HazardType.RAILWAY_CROSSING
        "roadworks", "road_works", "construction" -> HazardType.ROADWORKS
        "speed_bump", "speed_bumps", "hump" -> HazardType.SPEED_BUMP
        "pedestrian_crossing", "crossing" -> HazardType.PEDESTRIAN_CROSSING
        "roundabout" -> HazardType.ROUNDABOUT
        "junction", "intersection", "crossroads" -> HazardType.JUNCTION
        "dangerous_section", "dangerous_road", "black_spot", "accident_blackspot" -> HazardType.DANGEROUS_SECTION
        "ice", "icy", "slippery", "slippery_road", "loose_gravel", "gravel" -> HazardType.POOR_SURFACE
        "mud" -> HazardType.MUD_ROAD
        "sand" -> HazardType.SAND_ROAD
        else -> HazardType.OTHER
    }

    private fun severityForExplicitHazard(type: HazardType, raw: String): HazardSeverity = when (type) {
        HazardType.OTHER -> HazardSeverity.LOW
        else -> type.defaultSeverity
    }
}
