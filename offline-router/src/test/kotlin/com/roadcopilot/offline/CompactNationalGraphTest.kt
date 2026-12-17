package com.roadcopilot.offline

import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.routing.RouteRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

class CompactNationalGraphTest {
    private data class TestEdge(
        val to: Int, val wayIdx: Int, val nameIdx: Int, val distance: Float, val speed: Int, val roadClass: Int, val flags: Int,
    )

    private fun stringBytes(out: DataOutputStream, value: String?) {
        if (value == null) { out.writeInt(-1); return }
        val bytes = value.toByteArray(Charsets.UTF_8)
        out.writeInt(bytes.size); out.write(bytes)
    }

    private fun buildFile(
        restrictions: List<Pair<Int, Pair<Int, Pair<Int, Int>>>> = emptyList(),
        corrupt: Boolean = false,
    ): File {
        val latE7 = intArrayOf(387_000_000, 387_010_000, 387_020_000, 387_010_000)
        val lonE7 = intArrayOf(-91_400_000, -91_400_000, -91_400_000, -91_390_000)
        val wayIds = longArrayOf(10L, 20L)
        val names = arrayOf("Rua A", "Rua B")
        val adjacency = listOf(
            listOf(TestEdge(1, 0, 0, 111.2f, 50, 4, 0)),
            listOf(TestEdge(0, 0, 0, 111.2f, 50, 4, 0), TestEdge(2, 0, 0, 111.2f, 50, 4, 0), TestEdge(3, 1, 1, 88.6f, 40, 6, 2)),
            listOf(TestEdge(1, 0, 0, 111.2f, 50, 4, 0)),
            listOf(TestEdge(1, 1, 1, 88.6f, 40, 6, 2)),
        )
        val edges = adjacency.flatten()
        val offsets = IntArray(5)
        var acc = 0
        for (i in adjacency.indices) { offsets[i] = acc; acc += adjacency[i].size }
        offsets[4] = acc
        val body = ByteArrayOutputStream()
        DataOutputStream(body).use { out ->
            out.write("RCNATGR1".toByteArray(Charsets.US_ASCII))
            out.writeInt(1)
            out.writeLong(1234L)
            stringBytes(out, "Portugal")
            stringBytes(out, "test")
            out.writeDouble(38.70); out.writeDouble(-9.14); out.writeDouble(38.72); out.writeDouble(-9.13)
            out.writeInt(wayIds.size); wayIds.forEach { out.writeLong(it) }
            out.writeInt(names.size); names.forEach { stringBytes(out, it) }
            out.writeInt(latE7.size); latE7.forEach { out.writeInt(it) }; lonE7.forEach { out.writeInt(it) }
            out.writeInt(edges.size); offsets.forEach { out.writeInt(it) }
            for (e in edges) {
                out.writeInt(e.to); out.writeInt(e.wayIdx); out.writeInt(e.nameIdx)
                out.writeFloat(e.distance); out.writeByte(e.speed); out.writeByte(e.roadClass); out.writeByte(e.flags)
            }
            out.writeInt(restrictions.size)
            for ((via, pair) in restrictions) {
                val (from, toPair) = pair
                out.writeInt(via); out.writeInt(from); out.writeInt(toPair.first); out.writeByte(toPair.second)
            }
        }
        val bodyBytes = body.toByteArray()
        val digest = MessageDigest.getInstance("SHA-256").digest(bodyBytes)
        if (corrupt) bodyBytes[bodyBytes.size / 2] = (bodyBytes[bodyBytes.size / 2].toInt() xor 0x7F).toByte()
        val file = File.createTempFile("compact-national-graph-test", ".rcn")
        file.deleteOnExit()
        FileOutputStream(file).use { it.write(bodyBytes); it.write(digest) }
        return file
    }

    private fun buildRallyFile(): File {
        val latE7 = intArrayOf(387_000_000, 387_020_000, 387_005_000)
        val lonE7 = intArrayOf(-91_400_000, -91_400_000, -91_405_000)
        val wayIds = longArrayOf(10L, 11L)
        val names = arrayOf("Estrada pavimentada", "Trilho de terra")
        // Direct paved primary (way 0, class 4, paved=true flag 2) vs slightly longer/slower track detour
        // via node 2 (way 1, class 15, paved=false flag 4). Normal A* prefers the pavement; rally mode
        // penalises the paved road and chooses the unpaved track.
        val adjacency = listOf(
            listOf(TestEdge(1, 0, 0, 222.4f, 80, 4, 2), TestEdge(2, 1, 1, 70.6f, 20, 15, 4)),
            listOf(TestEdge(0, 0, 0, 222.4f, 80, 4, 2), TestEdge(2, 1, 1, 70.6f, 20, 15, 4)),
            listOf(TestEdge(1, 1, 1, 70.6f, 20, 15, 4), TestEdge(0, 1, 1, 70.6f, 20, 15, 4)),
        )
        val edges = adjacency.flatten()
        val offsets = IntArray(4)
        var acc = 0
        for (i in adjacency.indices) { offsets[i] = acc; acc += adjacency[i].size }
        offsets[3] = acc
        val body = ByteArrayOutputStream()
        DataOutputStream(body).use { out ->
            out.write("RCNATGR1".toByteArray(Charsets.US_ASCII))
            out.writeInt(1)
            out.writeLong(1234L)
            stringBytes(out, "Andorra")
            stringBytes(out, "test")
            out.writeDouble(38.70); out.writeDouble(-91.41); out.writeDouble(38.72); out.writeDouble(-91.40)
            out.writeInt(wayIds.size); wayIds.forEach { out.writeLong(it) }
            out.writeInt(names.size); names.forEach { stringBytes(out, it) }
            out.writeInt(latE7.size); latE7.forEach { out.writeInt(it) }; lonE7.forEach { out.writeInt(it) }
            out.writeInt(edges.size); offsets.forEach { out.writeInt(it) }
            for (e in edges) {
                out.writeInt(e.to); out.writeInt(e.wayIdx); out.writeInt(e.nameIdx)
                out.writeFloat(e.distance); out.writeByte(e.speed); out.writeByte(e.roadClass); out.writeByte(e.flags)
            }
            out.writeInt(0)
        }
        val bodyBytes = body.toByteArray()
        val digest = MessageDigest.getInstance("SHA-256").digest(bodyBytes)
        val file = File.createTempFile("compact-national-rally", ".rcn")
        file.deleteOnExit()
        FileOutputStream(file).use { it.write(bodyBytes); it.write(digest) }
        return file
    }

    private fun request(from: GeoPoint, to: GeoPoint, alternatives: Boolean = false): RouteRequest =
        RouteRequest(origin = from, destination = to, language = "pt-PT", alternatives = alternatives)

    @Test
    fun loadsCompactGraphAndRoutesBetweenNodes() {
        val file = buildFile()
        val graph = CompactNationalGraph.load(file)
        assertEquals(4, graph.nodeCount)
        assertEquals(6, graph.edgeCount)
        assertEquals(50.0, graph.maxSpeedKmh, 0.01)
        assertEquals("Rua A", graph.edgeNameString(0))
        assertEquals("primary", graph.edgeRoadClass(0))
        assertTrue(graph.edgePaved(3) == true)
        assertTrue(graph.edgePaved(0) == null)
        assertEquals(38.702, graph.nodePoint(2).latitude, 1e-6)

        val router = CompactNationalRouter(graph)
        val result = router.route(request(GeoPoint(38.7000, -9.1400), GeoPoint(38.7020, -9.1400))).getOrThrow()
        val route = result.route
        assertEquals("offline", route.providerId)
        assertTrue(route.isOffline)
        assertTrue(route.attribution.contains("OpenStreetMap"))
        assertEquals(222.4, route.distanceMeters, 1.0)
        assertEquals(3, route.geometry.size)
        assertEquals(2, route.steps.size)
        assertTrue(route.dataSource.contains("Portugal"))
        assertTrue(GeoMath.haversineMeters(GeoPoint(38.7000, -9.1400), route.geometry.first()) < 1.0)
    }

    @Test
    fun turnRestrictionBlocksForbiddenTurnAndAlternativesStillWork() {
        // Restriction: arriving at node 1 via way 0 (Rua A) cannot leave into way 1 (Rua B).
        val blocked = buildFile(restrictions = listOf(1 to (0 to (1 to 0))))
        val blockedGraph = CompactNationalGraph.load(blocked)
        val blockedResult = CompactNationalRouter(blockedGraph).route(request(GeoPoint(38.7000, -9.1400), GeoPoint(38.7010, -9.1390)))
        assertTrue(blockedResult.isFailure)
        val open = buildFile()
        val openGraph = CompactNationalGraph.load(open)
        val ok = CompactNationalRouter(openGraph).route(request(GeoPoint(38.7000, -9.1400), GeoPoint(38.7010, -9.1390), alternatives = true)).getOrThrow()
        assertEquals(3, ok.route.geometry.size)
        assertTrue(ok.route.distanceMeters > 190.0)
        assertEquals("Rua B", ok.route.steps[1].roadName)
    }

    @Test
    fun snapsOnlyIncidentNodesAndRejectsCorruptedFiles() {
        val graph = CompactNationalGraph.load(buildFile())
        val far = CompactNationalRouter(graph).route(request(GeoPoint(39.5, -8.5), GeoPoint(39.6, -8.4)))
        assertTrue(far.isFailure)
        val corrupted = buildFile(corrupt = true)
        assertTrue(runCatching { CompactNationalGraph.load(corrupted) }.isFailure)
    }

    @Test
    fun enforcesAvoidHighwaysAndUnpavedPreferences() {
        val graph = CompactNationalGraph.load(buildFile())
        val ok = CompactNationalRouter(graph).route(request(GeoPoint(38.7000, -9.1400), GeoPoint(38.7020, -9.1400))).getOrThrow()
        assertTrue(ok.route.steps.isNotEmpty())
        // The single route uses a primary road (class code 4), so avoidHighways must not exclude it;
        // avoidUnpaved also allows unknown surface.
        val withPrefs = RouteRequest(
            origin = GeoPoint(38.7000, -9.1400), destination = GeoPoint(38.7020, -9.1400),
            language = "pt-PT", avoidTolls = true, avoidHighways = true, avoidUnpaved = true,
        )
        assertFalse(CompactNationalRouter(graph).route(withPrefs).isFailure)
    }

    @Test
    fun rallyModePrefersUnpavedTrackEdges() {
        val graph = CompactNationalGraph.load(buildRallyFile())
        val from = GeoPoint(38.7000, -9.1400)
        val to = GeoPoint(38.7020, -9.1400)
        val router = CompactNationalRouter(graph)
        val normal = router.route(request(from, to)).getOrThrow().route
        assertEquals("Estrada pavimentada", normal.steps.first().roadName)
        assertFalse(normal.rallyMode)
        val rallyRequest = RouteRequest(
            origin = from, destination = to, language = "pt-PT", alternatives = false,
            rallyMode = true, avoidUnpaved = true,
        )
        val rally = router.route(rallyRequest).getOrThrow().route
        assertTrue(rally.rallyMode)
        assertTrue("Expected track, got ${rally.steps.map { it.roadName }}", rally.steps.any { it.roadName == "Trilho de terra" })
        assertTrue(RallyRouting.multiplier(false, "road") == 1.0)
        assertTrue(RallyRouting.multiplier(true, "track") == 1.0)
        assertTrue(RallyRouting.multiplier(true, "primary") > 1.0)
    }
}
