package com.roadcopilot.offline

import com.roadcopilot.geo.BoundingBox
import com.roadcopilot.geo.GeoPoint
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest

/**
 * Binary graph codec with a trailing SHA-256 checksum. Decoding verifies magic, version and
 * checksum; corrupted data is rejected with [GraphIntegrityException] instead of being used.
 */
object GraphCodec {
    private val MAGIC = byteArrayOf('R'.code.toByte(), 'C'.code.toByte(), 'G'.code.toByte(), 'R'.code.toByte(), 'A'.code.toByte(), 'P'.code.toByte(), 'H'.code.toByte(), '1'.code.toByte())

    fun encode(graph: OfflineRoadGraph): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { out ->
            out.write(MAGIC)
            out.writeInt(graph.version)
            out.writeLong(graph.createdAtMillis)
            writeString(out, graph.regionName)
            writeString(out, graph.source)
            out.writeDouble(graph.bounds.south); out.writeDouble(graph.bounds.west)
            out.writeDouble(graph.bounds.north); out.writeDouble(graph.bounds.east)
            out.writeInt(graph.nodes.size)
            for ((id, p) in graph.nodes) { out.writeLong(id); out.writeDouble(p.latitude); out.writeDouble(p.longitude) }
            out.writeInt(graph.edges.size)
            for (e in graph.edges) {
                out.writeInt(e.id); out.writeLong(e.from); out.writeLong(e.to); out.writeLong(e.wayId)
                writeString(out, e.name); writeString(out, e.roadClass)
                out.writeDouble(e.distanceMeters); out.writeDouble(e.speedKmh)
                out.writeBoolean(e.toll)
                out.writeByte(when (e.paved) { true -> 1; false -> 0; null -> -1 })
            }
            out.writeInt(graph.restrictions.size)
            for (r in graph.restrictions) {
                out.writeLong(r.viaNodeId); out.writeLong(r.fromWayId); out.writeLong(r.toWayId); out.writeByte(r.type.ordinal)
            }
            out.writeInt(graph.pois.size)
            for (p in graph.pois) {
                out.writeLong(p.id); writeString(out, p.name); out.writeByte(p.category.ordinal)
                out.writeDouble(p.point.latitude); out.writeDouble(p.point.longitude)
                out.writeInt(p.tags.size)
                for ((k, v) in p.tags) { writeString(out, k); writeString(out, v) }
            }
        }
        val body = buffer.toByteArray()
        val checksum = MessageDigest.getInstance("SHA-256").digest(body)
        return body + checksum
    }

    fun decode(data: ByteArray): OfflineRoadGraph {
        if (data.size < MAGIC.size + 32 + 8) throw GraphIntegrityException("Offline graph data is truncated")
        val body = data.copyOfRange(0, data.size - 32)
        val checksum = data.copyOfRange(data.size - 32, data.size)
        val expected = MessageDigest.getInstance("SHA-256").digest(body)
        if (!MessageDigest.isEqual(checksum, expected)) throw GraphIntegrityException("Offline graph checksum mismatch (corrupted data)")
        try {
            val input = DataInputStream(ByteArrayInputStream(body))
            val magic = ByteArray(MAGIC.size); input.readFully(magic)
            if (!magic.contentEquals(MAGIC)) throw GraphIntegrityException("Unsupported offline graph magic")
            val version = input.readInt()
            if (version != OfflineRoadGraph.CURRENT_VERSION) throw GraphIntegrityException("Unsupported offline graph version $version")
            val createdAt = input.readLong()
            val regionName = readString(input) ?: throw GraphIntegrityException("Missing region name")
            val source = readString(input) ?: "unknown"
            val bounds = BoundingBox(input.readDouble(), input.readDouble(), input.readDouble(), input.readDouble())
            val nodeCount = input.readInt()
            if (nodeCount < 0 || nodeCount > 20_000_000) throw GraphIntegrityException("Invalid node count")
            val nodes = LinkedHashMap<Long, GeoPoint>(nodeCount)
            repeat(nodeCount) {
                val id = input.readLong(); val lat = input.readDouble(); val lon = input.readDouble()
                if (lat !in -90.0..90.0 || lon !in -180.0..180.0) throw GraphIntegrityException("Invalid node coordinate")
                nodes[id] = GeoPoint(lat, lon)
            }
            val edgeCount = input.readInt()
            if (edgeCount < 0 || edgeCount > 50_000_000) throw GraphIntegrityException("Invalid edge count")
            val edges = ArrayList<GraphEdge>(edgeCount)
            repeat(edgeCount) {
                val id = input.readInt(); val from = input.readLong(); val to = input.readLong(); val wayId = input.readLong()
                val name = readString(input)
                val roadClass = readString(input) ?: throw GraphIntegrityException("Missing road class")
                val distance = input.readDouble(); val speed = input.readDouble()
                if (from !in nodes || to !in nodes) throw GraphIntegrityException("Edge references a missing node")
                if (!distance.isFinite() || distance < 0.0 || !speed.isFinite() || speed <= 0.0) throw GraphIntegrityException("Invalid edge attributes")
                val toll = input.readBoolean()
                val paved = when (input.readByte().toInt()) { 1 -> true; 0 -> false; -1 -> null; else -> throw GraphIntegrityException("Invalid surface flag") }
                edges.add(GraphEdge(id, from, to, wayId, name, roadClass, distance, speed, toll, paved))
            }
            val restrictionCount = input.readInt()
            if (restrictionCount < 0 || restrictionCount > 5_000_000) throw GraphIntegrityException("Invalid restriction count")
            val restrictions = ArrayList<TurnRestriction>(restrictionCount)
            repeat(restrictionCount) {
                val via = input.readLong(); val from = input.readLong(); val to = input.readLong()
                val ordinal = input.readByte().toInt()
                val type = TurnRestrictionType.entries.getOrNull(ordinal) ?: throw GraphIntegrityException("Invalid restriction type")
                restrictions.add(TurnRestriction(via, from, to, type))
            }
            val poiCount = input.readInt()
            if (poiCount < 0 || poiCount > 5_000_000) throw GraphIntegrityException("Invalid POI count")
            val pois = ArrayList<PointOfInterest>(poiCount)
            repeat(poiCount) {
                val id = input.readLong(); val name = readString(input); val ordinal = input.readByte().toInt()
                val category = PoiCategory.entries.getOrNull(ordinal) ?: throw GraphIntegrityException("Invalid POI category")
                val lat = input.readDouble(); val lon = input.readDouble()
                if (lat !in -90.0..90.0 || lon !in -180.0..180.0) throw GraphIntegrityException("Invalid POI coordinate")
                val tagCount = input.readInt()
                if (tagCount < 0 || tagCount > 1000) throw GraphIntegrityException("Invalid POI tag count")
                val tags = LinkedHashMap<String, String>(tagCount)
                repeat(tagCount) {
                    val key = readString(input) ?: throw GraphIntegrityException("Missing POI tag key")
                    val value = readString(input) ?: ""
                    tags[key] = value
                }
                pois.add(PointOfInterest(id, name, category, GeoPoint(lat, lon), tags))
            }
            if (input.available() != 0) throw GraphIntegrityException("Unexpected trailing data in offline graph")
            return OfflineRoadGraph(version, regionName, bounds, nodes, edges, restrictions, pois, createdAt, source)
        } catch (e: GraphIntegrityException) {
            throw e
        } catch (e: Exception) {
            throw GraphIntegrityException("Malformed offline graph: ${e.message}")
        }
    }

    private fun writeString(out: DataOutputStream, value: String?) {
        if (value == null) { out.writeInt(-1) } else {
            val bytes = value.toByteArray(Charsets.UTF_8)
            out.writeInt(bytes.size); out.write(bytes)
        }
    }

    private fun readString(input: DataInputStream): String? {
        val length = input.readInt()
        if (length == -1) return null
        if (length < 0 || length > 1_000_000) throw GraphIntegrityException("Invalid string length")
        val bytes = ByteArray(length); input.readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    fun sha256Hex(data: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
}
