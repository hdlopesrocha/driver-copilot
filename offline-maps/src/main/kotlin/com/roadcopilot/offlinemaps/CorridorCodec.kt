package com.roadcopilot.offlinemaps

import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.hazard.OsmCorridor
import com.roadcopilot.hazard.OsmNode
import com.roadcopilot.hazard.OsmRestriction
import com.roadcopilot.hazard.OsmWay
import com.roadcopilot.hazard.RoadTags
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Gzip-compressed JSON codec for stored OSM corridor data (ways, nodes, turn restrictions). */
object CorridorFileCodec {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun encode(corridor: OsmCorridor): ByteArray {
        val root = buildJsonObject {
            put("source", corridor.source)
            putJsonArray("ways") {
                for (way in corridor.ways) addJsonObject {
                    put("id", way.id)
                    putJsonArray("nodeIds") { way.nodeIds.forEach { add(it) } }
                    putJsonArray("points") { way.points.forEach { p -> addJsonArray { add(p.latitude); add(p.longitude) } } }
                    putJsonObject("tags") { way.tags.values.forEach { (k, v) -> put(k, v) } }
                }
            }
            putJsonArray("nodes") {
                for (node in corridor.nodes) addJsonObject {
                    put("id", node.id); put("lat", node.point.latitude); put("lon", node.point.longitude)
                    putJsonObject("tags") { node.tags.values.forEach { (k, v) -> put(k, v) } }
                }
            }
            putJsonArray("restrictions") {
                for (r in corridor.restrictions) addJsonObject {
                    put("id", r.id); put("from", r.fromWayId); put("via", r.viaNodeId); put("to", r.toWayId); put("restriction", r.restriction)
                }
            }
        }
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(root.toString().toByteArray(Charsets.UTF_8)) }
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): OsmCorridor {
        val text = GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes().toString(Charsets.UTF_8) }
        val root = json.parseToJsonElement(text).jsonObject
        fun parseTags(obj: JsonObject?): RoadTags {
            if (obj == null) return RoadTags()
            val map = LinkedHashMap<String, String>()
            for ((k, v) in obj) (v as? JsonPrimitive)?.contentOrNull?.let { map[k] = it }
            return RoadTags(map)
        }
        val ways = (root["ways"] as? JsonArray)?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = o["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            val nodeIds = (o["nodeIds"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.longOrNull } ?: emptyList()
            val points = (o["points"] as? JsonArray)?.mapNotNull { p ->
                val arr = p as? JsonArray ?: return@mapNotNull null
                val lat = arr.getOrNull(0)?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val lon = arr.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                if (lat in -90.0..90.0 && lon in -180.0..180.0) GeoPoint(lat, lon) else null
            } ?: emptyList()
            if (points.size < 2) null else OsmWay(id, points, parseTags(o["tags"] as? JsonObject), nodeIds)
        } ?: emptyList()
        val nodes = (root["nodes"] as? JsonArray)?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = o["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            val lat = o["lat"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val lon = o["lon"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            if (lat in -90.0..90.0 && lon in -180.0..180.0) OsmNode(id, GeoPoint(lat, lon), parseTags(o["tags"] as? JsonObject)) else null
        } ?: emptyList()
        val restrictions = (root["restrictions"] as? JsonArray)?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val id = o["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            val from = o["from"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            val via = o["via"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            val to = o["to"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            val restriction = o["restriction"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            OsmRestriction(id, from, via, to, restriction)
        } ?: emptyList()
        return OsmCorridor(ways, nodes, root["source"]?.jsonPrimitive?.contentOrNull ?: "offline", restrictions)
    }

    fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

/** File helpers with atomic write (temporary file + rename) so readers never observe partial data. */
object AtomicFiles {
    fun write(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(bytes); out.flush()
            runCatching { out.fd.sync() }
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) { tmp.delete(); error("Não foi possível gravar ${file.name}") }
        }
    }

    fun directorySize(dir: File): Long = if (!dir.exists()) 0L else dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
}

/** Parses/serialises route geometry in corridor packages. */
object GeometryJson {
    fun encode(points: List<GeoPoint>): String = points.joinToString(",", "[", "]") { "[${it.latitude},${it.longitude}]" }

    fun decode(text: String?): List<GeoPoint> {
        if (text.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = Json.parseToJsonElement(text) as JsonArray
            arr.mapNotNull { el ->
                val pair = el as? JsonArray ?: return@mapNotNull null
                val lat = pair.getOrNull(0)?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val lon = pair.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                if (lat in -90.0..90.0 && lon in -180.0..180.0) GeoPoint(lat, lon) else null
            }
        }.getOrDefault(emptyList())
    }
}
