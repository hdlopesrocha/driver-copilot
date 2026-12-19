package com.roadcopilot.routing

import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.network.JsonHttpClient
import com.roadcopilot.network.NetworkEndpoints
import com.roadcopilot.network.RateLimiter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

/** OSRM HTTP routing provider. OSRM public/demo servers are rate-limited and configurable. */
class OsrmRoutingProvider(
    private val client: JsonHttpClient,
    private val endpoints: NetworkEndpoints = NetworkEndpoints(),
    private val rateLimiter: RateLimiter = RateLimiter(1_100),
) : RoutingProvider {
    override val id: String = "osrm"
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override suspend fun route(request: RouteRequest): Result<RouteResponse> = runCatching {
        val all = listOf(request.origin) + request.waypoints + request.destination
        require(all.size >= 2) { "Route needs origin and destination" }
        val coords = all.joinToString(";") { String.format(Locale.US, "%.6f,%.6f", it.longitude, it.latitude) }
        val requestedExcludes = buildList {
            if (request.avoidHighways) add("motorway")
            if (request.avoidTolls) add("toll")
        }.joinToString(",")
        fun url(excludes: String): String {
            val query = buildList {
                add("overview=full")
                add("geometries=geojson")
                add("steps=true")
                add("alternatives=${if (request.alternatives) "true" else "false"}")
                add("annotations=false")
                if (excludes.isNotEmpty()) add("exclude=$excludes")
            }.joinToString("&")
            return endpoints.osrmBaseUrl.trimEnd('/') + "/route/v1/" + request.profile.osrmProfile + "/" + coords + "?" + query
        }
        rateLimiter.acquire()
        var response = client.execute("GET", url(requestedExcludes)).getOrThrow()
        var effectiveExcludes = requestedExcludes
        // Some OSRM profiles do not implement `exclude`; retry without it and record that preferences were not applied.
        if (response.code == 400 && requestedExcludes.isNotEmpty()) {
            rateLimiter.acquire()
            response = client.execute("GET", url("")).getOrThrow()
            effectiveExcludes = ""
        }
        if (!response.isSuccessful) error("OSRM HTTP ${response.code}: ${response.body.take(200)}")
        parseResponse(
            response.body, request,
            avoidTolls = request.avoidTolls && effectiveExcludes.contains("toll"),
            avoidHighways = request.avoidHighways && effectiveExcludes.contains("motorway"),
        )
    }

    internal fun parseResponse(body: String, request: RouteRequest, avoidTolls: Boolean, avoidHighways: Boolean): RouteResponse {
        val root = json.parseToJsonElement(body).jsonObject
        val code = root["code"]?.jsonPrimitive?.contentOrNull
        if (code != "Ok") {
            val message = root["message"]?.jsonPrimitive?.contentOrNull ?: code ?: "unknown error"
            error("OSRM error: $message")
        }
        val routes = root["routes"]?.jsonArray ?: error("OSRM response has no routes")
        if (routes.isEmpty()) error("OSRM returned no routes")
        val parsed = routes.map { parseRoute(it.jsonObject, request, avoidTolls, avoidHighways) }
        return RouteResponse(primary = parsed.first(), alternatives = parsed.drop(1), providerId = id)
    }

    private fun parseRoute(obj: JsonObject, request: RouteRequest, avoidTolls: Boolean, avoidHighways: Boolean): Route {
        val geometry = parseGeoJsonLineString(obj["geometry"]?.jsonObject) ?: error("OSRM route without geometry")
        if (geometry.size < 2) error("OSRM route geometry has fewer than two points")
        val distance = obj["distance"]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val duration = obj["duration"]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val legs = obj["legs"]?.jsonArray ?: JsonArray(emptyList())
        val rawSteps = legs.flatMap { leg -> (leg.jsonObject["steps"] as? JsonArray) ?: JsonArray(emptyList()) }
        var cumulative = 0.0
        val steps = rawSteps.mapIndexed { index, element ->
            val step = element.jsonObject
            val maneuver = step["maneuver"]?.jsonObject
            val typeRaw = maneuver?.get("type")?.jsonPrimitive?.contentOrNull ?: "continue"
            val modifierRaw = maneuver?.get("modifier")?.jsonPrimitive?.contentOrNull
            val (type, modifier) = mapOsrmManeuver(typeRaw, modifierRaw)
            val stepDistance = (step["distance"]?.jsonPrimitive?.doubleOrNull ?: 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            val stepDuration = (step["duration"]?.jsonPrimitive?.doubleOrNull ?: 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            val name = step["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            val ref = step["ref"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            val exit = maneuver?.get("exit")?.jsonPrimitive?.intOrNull
            val stepGeometry = parseGeoJsonLineString(step["geometry"]?.jsonObject) ?: emptyList()
            val maneuverPoint = parseOsrmLocation(maneuver?.get("location"))
            val instruction = ManeuverTextGenerator.generate(type, modifier, name, ref, exit, request.language)
            val start = cumulative
            val end = cumulative + stepDistance
            cumulative += stepDistance
            RouteStep(
                index = index, instruction = instruction, roadName = name, ref = ref, distanceMeters = stepDistance,
                durationSeconds = stepDuration, maneuverType = type, modifier = modifier, startOffsetMeters = start,
                endOffsetMeters = end, geometry = stepGeometry, exitNumber = exit, maneuverPoint = maneuverPoint,
            )
        }
        return Route(
            providerId = id, profile = request.profile, geometry = geometry, distanceMeters = distance,
            durationSeconds = duration, steps = steps, avoidTolls = avoidTolls, avoidHighways = avoidHighways,
            avoidUnpaved = false, dataSource = "OSRM",
        )
    }

    private fun parseGeoJsonLineString(obj: JsonObject?): List<GeoPoint>? {
        val coords = obj?.get("coordinates") as? JsonArray ?: return null
        return coords.mapNotNull { pair ->
            val arr = pair as? JsonArray ?: return@mapNotNull null
            if (arr.size < 2) return@mapNotNull null
            val lon = arr[0].jsonPrimitive.doubleOrNull ?: return@mapNotNull null
            val lat = arr[1].jsonPrimitive.doubleOrNull ?: return@mapNotNull null
            if (lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) GeoPoint(lat, lon) else null
        }
    }

    private fun parseOsrmLocation(element: kotlinx.serialization.json.JsonElement?): GeoPoint? {
        val arr = element as? JsonArray ?: return null
        if (arr.size < 2) return null
        val lon = arr[0].jsonPrimitive.doubleOrNull ?: return null
        val lat = arr[1].jsonPrimitive.doubleOrNull ?: return null
        return if (lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) GeoPoint(lat, lon) else null
    }

    companion object {
        fun mapOsrmManeuver(type: String, modifier: String?): Pair<ManeuverType, ManeuverModifier> {
            val mod = when (modifier?.lowercase(Locale.ROOT)) {
                "uturn" -> ManeuverModifier.U_TURN
                "sharp right" -> ManeuverModifier.SHARP_RIGHT
                "right" -> ManeuverModifier.RIGHT
                "slight right" -> ManeuverModifier.SLIGHT_RIGHT
                "straight" -> ManeuverModifier.STRAIGHT
                "slight left" -> ManeuverModifier.SLIGHT_LEFT
                "left" -> ManeuverModifier.LEFT
                "sharp left" -> ManeuverModifier.SHARP_LEFT
                else -> ManeuverModifier.UNKNOWN
            }
            val t = when (type.lowercase(Locale.ROOT)) {
                "depart" -> ManeuverType.DEPART
                "arrive" -> ManeuverType.ARRIVE
                "turn" -> if (mod == ManeuverModifier.U_TURN) ManeuverType.U_TURN else ManeuverType.TURN
                "new name" -> ManeuverType.NEW_NAME
                "continue" -> if (mod == ManeuverModifier.U_TURN) ManeuverType.U_TURN else ManeuverType.CONTINUE
                "merge" -> ManeuverType.MERGE
                "on ramp" -> ManeuverType.ON_RAMP
                "off ramp" -> ManeuverType.OFF_RAMP
                "fork" -> ManeuverType.FORK
                "end of road" -> ManeuverType.END_OF_ROAD
                "roundabout", "rotary", "roundabout turn" -> ManeuverType.ROUNDABOUT
                "exit roundabout", "exit rotary" -> ManeuverType.EXIT_ROUNDABOUT
                "notification" -> ManeuverType.NOTIFICATION
                else -> ManeuverType.CONTINUE
            }
            return t to mod
        }
    }
}

/**
 * Valhalla HTTP routing provider (native JSON API). Endpoint is configurable; the public Valhalla
 * server is rate-limited and offers no availability guarantees.
 */
class ValhallaRoutingProvider(
    private val client: JsonHttpClient,
    private val endpoints: NetworkEndpoints = NetworkEndpoints(),
    private val rateLimiter: RateLimiter = RateLimiter(1_100),
) : RoutingProvider {
    override val id: String = "valhalla"
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override suspend fun route(request: RouteRequest): Result<RouteResponse> = runCatching {
        val all = listOf(request.origin) + request.waypoints + request.destination
        require(all.size >= 2) { "Route needs origin and destination" }
        val locations = all.joinToString(",") { String.format(Locale.US, "{\"lat\":%.6f,\"lon\":%.6f}", it.latitude, it.longitude) }
        val lang = when {
            request.language.lowercase(Locale.ROOT).startsWith("pt") -> "pt-PT"
            request.language.lowercase(Locale.ROOT).startsWith("en") -> "en-US"
            Regex("[a-zA-Z]{2,3}-[a-zA-Z]{2,4}").matches(request.language) -> request.language
            else -> "en-US"
        }
        val costingOptions = buildList {
            if (request.avoidTolls) add("\"use_tolls\":0")
            if (request.avoidHighways) add("\"use_highways\":0")
            if (request.avoidUnpaved) add("\"use_tracks\":0")
        }.joinToString(",")
        val body = buildString {
            append("{\"locations\":[").append(locations).append("],")
            append("\"costing\":\"").append(request.profile.valhallaCosting).append("\",")
            if (costingOptions.isNotEmpty()) append("\"costing_options\":{\"").append(request.profile.valhallaCosting).append("\":{").append(costingOptions).append("}},")
            append("\"directions_options\":{\"units\":\"kilometers\",\"language\":\"").append(lang).append("\"}")
            append("}")
        }
        rateLimiter.acquire()
        val response = client.execute("POST", endpoints.valhallaBaseUrl.trimEnd('/') + "/route", body = body).getOrThrow()
        if (!response.isSuccessful) error("Valhalla HTTP ${response.code}: ${response.body.take(200)}")
        parseResponse(response.body, request)
    }

    internal fun parseResponse(body: String, request: RouteRequest): RouteResponse {
        val root = json.parseToJsonElement(body).jsonObject
        val trip = root["trip"]?.jsonObject ?: error("Valhalla response missing trip")
        val status = trip["status"]?.jsonPrimitive?.intOrNull ?: 0
        if (status != 0) error("Valhalla error: ${trip["error"]?.jsonPrimitive?.contentOrNull ?: "status $status"}")
        val summary = trip["summary"]?.jsonObject
        val distanceKm = summary?.get("length")?.jsonPrimitive?.doubleOrNull ?: 0.0
        val timeSeconds = summary?.get("time")?.jsonPrimitive?.doubleOrNull ?: 0.0
        val legs = trip["legs"]?.jsonArray ?: JsonArray(emptyList())
        val fullGeometry = ArrayList<GeoPoint>()
        val steps = ArrayList<RouteStep>()
        var cumulative = 0.0
        for (legEl in legs) {
            val leg = legEl.jsonObject
            val legGeometry = when (val shape = leg["shape"]) {
                is JsonArray -> shape.mapNotNull { pair ->
                    val arr = pair as? JsonArray ?: return@mapNotNull null
                    val lon = arr.getOrNull(0)?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                    val lat = arr.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                    GeoPoint(lat, lon)
                }
                is JsonPrimitive -> PolylineCodec.decode(shape.contentOrNull ?: "", 6)
                else -> emptyList()
            }
            if (legGeometry.isNotEmpty()) fullGeometry.addAll(legGeometry)
            val maneuvers = leg["maneuvers"] as? JsonArray ?: JsonArray(emptyList())
            for (mEl in maneuvers) {
                val m = mEl.jsonObject
                val lengthMeters = ((m["length"]?.jsonPrimitive?.doubleOrNull ?: 0.0) * 1000.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                val timeSec = (m["time"]?.jsonPrimitive?.doubleOrNull ?: 0.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                val numericType = m["type"]?.jsonPrimitive?.intOrNull ?: 0
                val (type, modifier) = mapValhallaManeuver(numericType)
                val names = (m["street_names"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                val roadName = names?.firstOrNull()?.takeIf { it.isNotBlank() }
                val exit = m["roundabout_exit_count"]?.jsonPrimitive?.intOrNull ?: m["exit_number"]?.jsonPrimitive?.intOrNull
                val providedInstruction = m["instruction"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                val instruction = providedInstruction ?: ManeuverTextGenerator.generate(type, modifier, roadName, null, exit, request.language)
                val begin = m["begin_shape_index"]?.jsonPrimitive?.intOrNull
                val end = m["end_shape_index"]?.jsonPrimitive?.intOrNull
                val stepGeometry = if (begin != null && end != null && legGeometry.isNotEmpty()) {
                    legGeometry.subList(begin.coerceIn(0, legGeometry.lastIndex), (end + 1).coerceIn(0, legGeometry.size))
                } else emptyList()
                val maneuverPoint = begin?.let { legGeometry.getOrNull(it.coerceIn(0, legGeometry.lastIndex)) }
                val start = cumulative
                cumulative += lengthMeters
                steps.add(
                    RouteStep(
                        index = steps.size, instruction = instruction, roadName = roadName, distanceMeters = lengthMeters,
                        durationSeconds = timeSec, maneuverType = type, modifier = modifier, startOffsetMeters = start,
                        endOffsetMeters = cumulative, geometry = stepGeometry, exitNumber = exit,
                        maneuverPoint = maneuverPoint,
                    ),
                )
            }
        }
        if (fullGeometry.size < 2) error("Valhalla route geometry has fewer than two points")
        val route = Route(
            providerId = id, profile = request.profile, geometry = fullGeometry, distanceMeters = distanceKm * 1000.0,
            durationSeconds = timeSeconds, steps = steps, avoidTolls = request.avoidTolls, avoidHighways = request.avoidHighways,
            avoidUnpaved = request.avoidUnpaved, dataSource = "Valhalla",
        )
        return RouteResponse(primary = route, alternatives = emptyList(), providerId = id)
    }

    companion object {
        fun mapValhallaManeuver(type: Int): Pair<ManeuverType, ManeuverModifier> = when (type) {
            1, 2, 3 -> ManeuverType.DEPART to ManeuverModifier.STRAIGHT
            4, 5, 6 -> ManeuverType.ARRIVE to ManeuverModifier.STRAIGHT
            7 -> ManeuverType.NEW_NAME to ManeuverModifier.STRAIGHT
            8 -> ManeuverType.CONTINUE to ManeuverModifier.STRAIGHT
            9 -> ManeuverType.CONTINUE to ManeuverModifier.SLIGHT_RIGHT
            10 -> ManeuverType.TURN to ManeuverModifier.RIGHT
            11 -> ManeuverType.TURN to ManeuverModifier.SHARP_RIGHT
            12 -> ManeuverType.U_TURN to ManeuverModifier.U_TURN
            13 -> ManeuverType.U_TURN to ManeuverModifier.U_TURN
            14 -> ManeuverType.TURN to ManeuverModifier.SHARP_LEFT
            15 -> ManeuverType.TURN to ManeuverModifier.LEFT
            16 -> ManeuverType.CONTINUE to ManeuverModifier.SLIGHT_LEFT
            17 -> ManeuverType.ON_RAMP to ManeuverModifier.STRAIGHT
            18 -> ManeuverType.ON_RAMP to ManeuverModifier.RIGHT
            19 -> ManeuverType.ON_RAMP to ManeuverModifier.LEFT
            20 -> ManeuverType.OFF_RAMP to ManeuverModifier.RIGHT
            21 -> ManeuverType.OFF_RAMP to ManeuverModifier.LEFT
            22 -> ManeuverType.CONTINUE to ManeuverModifier.STRAIGHT
            23 -> ManeuverType.FORK to ManeuverModifier.RIGHT
            24 -> ManeuverType.FORK to ManeuverModifier.LEFT
            25 -> ManeuverType.MERGE to ManeuverModifier.STRAIGHT
            26 -> ManeuverType.ROUNDABOUT to ManeuverModifier.UNKNOWN
            27 -> ManeuverType.EXIT_ROUNDABOUT to ManeuverModifier.UNKNOWN
            else -> ManeuverType.CONTINUE to ManeuverModifier.STRAIGHT
        }
    }
}
