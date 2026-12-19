package com.roadcopilot.network

import com.roadcopilot.geo.BoundingBox
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.Polyline
import com.roadcopilot.geo.RouteCorridor
import com.roadcopilot.hazard.OsmCorridor
import com.roadcopilot.hazard.OsmNode
import com.roadcopilot.hazard.OsmRestriction
import com.roadcopilot.hazard.OsmWay
import com.roadcopilot.hazard.RoadTags
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.net.URLEncoder
import java.util.Locale

// ------------------------------------------------------------------ places

data class Place(
    val placeId: String,
    val displayName: String,
    val latitude: Double,
    val longitude: Double,
    val boundingBox: BoundingBox? = null,
    val category: String? = null,
    val placeType: String? = null,
) {
    val point: GeoPoint get() = GeoPoint(latitude, longitude)
}

interface PlaceSearchProvider {
    /**
     * Explicit, user-triggered place search. Autocomplete is intentionally not supported
     * (Nominatim usage policy forbids client-side autocomplete).
     */
    suspend fun search(
        query: String,
        limit: Int = 5,
        language: String = "pt",
        countryCodes: String? = null,
        featureType: String? = null,
    ): Result<List<Place>>
}

class NominatimPlaceSearch(
    private val client: JsonHttpClient,
    private val endpoints: NetworkEndpoints = NetworkEndpoints(),
    private val rateLimiter: RateLimiter = RateLimiter(1_100),
) : PlaceSearchProvider {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override suspend fun search(query: String, limit: Int, language: String, countryCodes: String?, featureType: String?): Result<List<Place>> {
        val q = query.trim()
        if (q.isEmpty()) return Result.success(emptyList())
        rateLimiter.acquire()
        val params = buildList {
            add("q=" + enc(q))
            add("format=jsonv2")
            add("limit=${limit.coerceIn(1, 10)}")
            add("addressdetails=0")
            add("accept-language=" + enc(language))
            if (!countryCodes.isNullOrBlank()) add("countrycodes=" + enc(countryCodes))
            if (!featureType.isNullOrBlank()) add("featureType=" + enc(featureType))
        }.joinToString("&")
        val url = endpoints.nominatimBaseUrl.trimEnd('/') + "/search?" + params
        return client.execute("GET", url).mapCatching { result ->
            if (!result.isSuccessful) error("Nominatim HTTP ${result.code}")
            parseSearchResults(result.body)
        }
    }

    internal fun parseSearchResults(body: String): List<Place> {
        val root = json.parseToJsonElement(body) as? JsonArray ?: return emptyList()
        return root.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val lat = obj["lat"]?.primitiveString()?.toDoubleOrNull() ?: return@mapNotNull null
            val lon = obj["lon"]?.primitiveString()?.toDoubleOrNull() ?: return@mapNotNull null
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return@mapNotNull null
            val bbox = obj["boundingbox"]?.let { el ->
                val arr = el as? JsonArray ?: return@let null
                if (arr.size < 4) return@let null
                val s = arr[0].primitiveString()?.toDoubleOrNull()
                val n = arr[1].primitiveString()?.toDoubleOrNull()
                val w = arr[2].primitiveString()?.toDoubleOrNull()
                val e = arr[3].primitiveString()?.toDoubleOrNull()
                if (s != null && n != null && w != null && e != null && s <= n && w <= e) BoundingBox(s, w, n, e) else null
            }
            Place(
                placeId = obj["place_id"]?.primitiveString() ?: "",
                displayName = obj["display_name"]?.primitiveString() ?: "",
                latitude = lat,
                longitude = lon,
                boundingBox = bbox,
                category = obj["category"]?.primitiveString() ?: obj["class"]?.primitiveString(),
                placeType = obj["type"]?.primitiveString(),
            )
        }
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
}

private fun JsonElement.primitiveString(): String? {
    val p = this as? JsonPrimitive ?: return null
    return p.contentOrNull ?: p.doubleOrNull?.toString()
}

// ------------------------------------------------------------------ Overpass corridor

interface CorridorProvider {
    suspend fun corridor(routeGeometry: List<GeoPoint>, radiusMeters: Int = 35): Result<OsmCorridor>
}

/**
 * Fetches OSM highway ways and relevant tagged nodes along the route polyline using an Overpass
 * `around` corridor query. No default attributes are added here: all interpretation is done by
 * hazard-analysis.
 */
class OverpassCorridorProvider(
    private val client: JsonHttpClient,
    private val endpoints: NetworkEndpoints = NetworkEndpoints(),
    private val rateLimiter: RateLimiter = RateLimiter(1_100),
    private val maxPolylinePoints: Int = 40,
) : CorridorProvider {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override suspend fun corridor(routeGeometry: List<GeoPoint>, radiusMeters: Int): Result<OsmCorridor> {
        if (routeGeometry.isEmpty()) return Result.success(OsmCorridor(emptyList(), emptyList(), "overpass"))
        rateLimiter.acquire()
        val query = buildQuery(routeGeometry, radiusMeters.coerceIn(10, 150))
        return client.execute(
            "POST",
            endpoints.overpassBaseUrl,
            body = "data=" + URLEncoder.encode(query, "UTF-8"),
            headers = mapOf("Content-Type" to "application/x-www-form-urlencoded"),
        ).mapCatching { result ->
            if (!result.isSuccessful) error("Overpass HTTP ${result.code}")
            parseCorridor(result.body)
        }
    }

    /**
     * Fetches a wider corridor around a route specifically to find dirt tracks/paths for
     * "Caminhos de terra" planning. Points are resampled so consecutive `around` circles overlap
     * even on curved routes; long routes are rejected with a clear message instead of silently
     * returning a tiny incomplete graph (offline rally packs cover long distances).
     */
    suspend fun dirtCorridor(
        routeGeometry: List<GeoPoint>,
        radiusMeters: Int = 200,
        maxPoints: Int = 80,
        endpointPoints: List<GeoPoint> = emptyList(),
        endpointRadiusMeters: Int = 500,
    ): Result<OsmCorridor> = runCatching {
        if (routeGeometry.isEmpty()) return@runCatching OsmCorridor(emptyList(), emptyList(), "overpass")
        val total = Polyline.lengthMeters(routeGeometry)
        val radius = radiusMeters.coerceIn(50, 400)
        val spacing = (radius * 1.4).coerceAtLeast(80.0)
        val maxCoverage = spacing * (maxPoints - 1)
        if (total > maxCoverage) {
            error("rota demasiado longa para buscar caminhos de terra online (${(total / 1000.0).toInt()} km > ${(maxCoverage / 1000.0).toInt()} km); descarregue um mapa rally em Mapas offline")
        }
        val count = ((total / spacing).toInt() + 2).coerceIn(2, maxPoints)
        val points = List(count) { i -> Polyline.pointAt(routeGeometry, total * i / (count - 1)) }
        rateLimiter.acquire()
        val query = buildDirtQuery(points, radius, maxPoints, endpointPoints, endpointRadiusMeters)
        val result = client.execute(
            "POST",
            endpoints.overpassBaseUrl,
            body = "data=" + URLEncoder.encode(query, "UTF-8"),
            headers = mapOf("Content-Type" to "application/x-www-form-urlencoded"),
        ).getOrThrow()
        if (!result.isSuccessful) error("Overpass HTTP ${result.code}")
        parseCorridor(result.body)
    }

    private fun buildDirtQuery(
        points: List<GeoPoint>,
        radiusMeters: Int,
        maxPoints: Int,
        endpointPoints: List<GeoPoint>,
        endpointRadiusMeters: Int,
    ): String {
        val around = RouteCorridor.overpassPolyline(points, maxPoints).joinToString(",") {
            String.format(Locale.US, "%.5f,%.5f", it.latitude, it.longitude)
        }
        val areas = ArrayList<String>()
        areas.add("around:$radiusMeters,$around")
        val endpoints = endpointPoints.take(4)
        if (endpoints.isNotEmpty()) {
            val endpointArea = endpoints.joinToString(",") {
                String.format(Locale.US, "%.5f,%.5f", it.latitude, it.longitude)
            }
            areas.add("around:${endpointRadiusMeters.coerceIn(50, 1000)},$endpointArea")
        }
        return "[out:json][timeout:60];(" +
            areas.joinToString("") { area -> "way($area)[\"highway\"];" } +
            ");out body geom;"
    }

    internal fun buildQuery(points: List<GeoPoint>, radiusMeters: Int, maxPoints: Int = maxPolylinePoints): String {
        val around = RouteCorridor.overpassPolyline(points, maxPoints).joinToString(",") {
            String.format(Locale.US, "%.5f,%.5f", it.latitude, it.longitude)
        }
        val area = "around:$radiusMeters,$around"
        return "[out:json][timeout:60];(" +
            "way($area)[\"highway\"];" +
            "node($area)[\"railway\"=\"level_crossing\"];" +
            "node($area)[\"highway\"=\"crossing\"];" +
            "node($area)[\"traffic_calming\"];" +
            "node($area)[\"ford\"];" +
            "node($area)[\"hazard\"];" +
            "node($area)[\"traffic_sign\"];" +
            "relation($area)[\"type\"=\"restriction\"];" +
            ");out body geom;"
    }

    /** Downloads the full road network, points of interest and turn restrictions inside a bounding box. */
    suspend fun bboxCorridor(box: BoundingBox): Result<OsmCorridor> {
        rateLimiter.acquire()
        val bbox = String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f", box.south, box.west, box.north, box.east)
        val query = "[out:json][timeout:180];(" +
            "way[\"highway\"]($bbox);" +
            "node[\"railway\"=\"level_crossing\"]($bbox);" +
            "node[\"highway\"=\"crossing\"]($bbox);" +
            "node[\"traffic_calming\"]($bbox);" +
            "node[\"ford\"]($bbox);" +
            "node[\"hazard\"]($bbox);" +
            "node[\"traffic_sign\"]($bbox);" +
            "node[\"amenity\"~\"^(fuel|charging_station|parking|parking_entrance)$\"]($bbox);" +
            "node[\"place\"~\"^(city|town|village|hamlet|suburb|locality)$\"]($bbox);" +
            "way[\"amenity\"~\"^(fuel|charging_station|parking)$\"]($bbox);" +
            "relation[\"type\"=\"restriction\"]($bbox);" +
            ");out body geom;"
        return client.execute(
            "POST", endpoints.overpassBaseUrl, body = "data=" + URLEncoder.encode(query, "UTF-8"),
            headers = mapOf("Content-Type" to "application/x-www-form-urlencoded"),
        ).mapCatching { result ->
            if (!result.isSuccessful) error("Overpass HTTP ${result.code}")
            parseCorridor(result.body)
        }
    }

    /** Parses an Overpass JSON response produced by the corridor/bbox queries. */
    fun parseCorridorResponse(body: String): OsmCorridor = parseCorridor(body)

    internal fun parseCorridor(body: String): OsmCorridor {
        val root = json.parseToJsonElement(body).jsonObject
        val elements = root["elements"]?.jsonArray ?: return OsmCorridor(emptyList(), emptyList(), "overpass")
        val ways = ArrayList<OsmWay>()
        val nodes = ArrayList<OsmNode>()
        val restrictions = ArrayList<OsmRestriction>()
        for (element in elements) {
            val obj = element.jsonObject
            val type = obj["type"]?.jsonPrimitive?.contentOrNull
            val id = obj["id"]?.jsonPrimitive?.longOrNull ?: continue
            val tags = parseTags(obj["tags"] as? JsonObject)
            when (type) {
                "way" -> {
                    val points = (obj["geometry"] as? JsonArray)?.mapNotNull { g ->
                        val go = g as? JsonObject ?: return@mapNotNull null
                        val lat = go["lat"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                        val lon = go["lon"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                        if (lat in -90.0..90.0 && lon in -180.0..180.0) GeoPoint(lat, lon) else null
                    } ?: emptyList()
                    if (points.size >= 2) {
                        val nodeIds = (obj["nodes"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.longOrNull } ?: emptyList()
                        ways.add(OsmWay(id, points, RoadTags(tags), nodeIds))
                    }
                }
                "node" -> {
                    val lat = obj["lat"]?.jsonPrimitive?.doubleOrNull ?: continue
                    val lon = obj["lon"]?.jsonPrimitive?.doubleOrNull ?: continue
                    if (lat in -90.0..90.0 && lon in -180.0..180.0) nodes.add(OsmNode(id, GeoPoint(lat, lon), RoadTags(tags)))
                }
                "relation" -> {
                    if (tags["type"] != "restriction") continue
                    val restriction = tags["restriction"] ?: continue
                    val members = (obj["members"] as? JsonArray) ?: continue
                    var fromWay: Long? = null
                    var viaNode: Long? = null
                    var toWay: Long? = null
                    for (memberEl in members) {
                        val m = memberEl as? JsonObject ?: continue
                        val role = m["role"]?.jsonPrimitive?.contentOrNull ?: continue
                        val ref = m["ref"]?.jsonPrimitive?.longOrNull ?: continue
                        when (role) {
                            "from" -> if (fromWay == null) fromWay = ref
                            "via" -> if (viaNode == null && m["type"]?.jsonPrimitive?.contentOrNull == "node") viaNode = ref
                            "to" -> if (toWay == null) toWay = ref
                        }
                    }
                    if (fromWay != null && viaNode != null && toWay != null) {
                        restrictions.add(OsmRestriction(id, fromWay, viaNode, toWay, restriction))
                    }
                }
            }
        }
        return OsmCorridor(ways, nodes, "overpass", restrictions)
    }

    private fun parseTags(tags: JsonObject?): Map<String, String> {
        if (tags == null) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for ((k, v) in tags) {
            val s = (v as? JsonPrimitive)?.contentOrNull ?: continue
            out[k] = s
        }
        return out
    }
}

// ------------------------------------------------------------------ elevation

interface ElevationProvider {
    /** Returns one elevation (metres) per input point; null entries mean "unknown at this point". */
    suspend fun elevations(points: List<GeoPoint>): Result<List<Double?>>
}

/**
 * OpenTopoData-compatible elevation client. Requests are chunked to at most 100 points and
 * rate-limited; results are cached in memory. Missing data stays null.
 */
class OpenTopoDataElevationProvider(
    private val client: JsonHttpClient,
    private val endpoints: NetworkEndpoints = NetworkEndpoints(),
    private val rateLimiter: RateLimiter = RateLimiter(1_100),
    private val batchSize: Int = 100,
) : ElevationProvider {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val cache = object : LinkedHashMap<Long, Double?>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Double?>?): Boolean = size > 20_000
    }

    private fun cacheKey(p: GeoPoint): Long =
        (Math.round(p.latitude * 100_000.0) shl 32) xor (Math.round(p.longitude * 100_000.0) and 0xFFFFFFFFL)

    override suspend fun elevations(points: List<GeoPoint>): Result<List<Double?>> = runCatching {
        if (points.isEmpty()) return@runCatching emptyList()
        val result = arrayOfNulls<Double>(points.size)
        val missing = ArrayList<Int>()
        for ((i, p) in points.withIndex()) {
            val key = cacheKey(p)
            if (cache.containsKey(key)) result[i] = cache[key] else missing.add(i)
        }
        var index = 0
        while (index < missing.size) {
            val chunk = missing.subList(index, minOf(index + batchSize.coerceIn(1, 100), missing.size))
            rateLimiter.acquire()
            val locations = chunk.joinToString("|") { String.format(Locale.US, "%.5f,%.5f", points[it].latitude, points[it].longitude) }
            val url = endpoints.elevationBaseUrl.trimEnd('/') + "/v1/" + endpoints.elevationDataset + "?locations=" + URLEncoder.encode(locations, "UTF-8")
            val response = client.execute("GET", url).getOrThrow()
            if (!response.isSuccessful) error("Elevation service HTTP ${response.code}")
            val results = json.parseToJsonElement(response.body).jsonObject["results"]?.jsonArray
                ?: error("Elevation response missing results")
            if (results.size != chunk.size) error("Elevation response size mismatch")
            for ((j, element) in results.withIndex()) {
                val obj = element.jsonObject
                val elevation = (obj["elevation"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
                val pointIndex = chunk[j]
                result[pointIndex] = elevation
                cache[cacheKey(points[pointIndex])] = elevation
            }
            index += chunk.size
        }
        result.toList()
    }
}
