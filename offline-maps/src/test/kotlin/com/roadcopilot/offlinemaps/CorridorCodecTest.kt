package com.roadcopilot.offlinemaps

import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.hazard.OsmCorridor
import com.roadcopilot.hazard.OsmNode
import com.roadcopilot.hazard.OsmRestriction
import com.roadcopilot.hazard.OsmWay
import com.roadcopilot.hazard.RoadTags
import com.roadcopilot.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CorridorCodecTest {
    @Test
    fun corridorFileCodecRoundTripPreservesWaysNodesRestrictionsAndTags() {
        val corridor = OsmCorridor(
            ways = listOf(
                OsmWay(101, listOf(GeoPoint(38.72, -9.14), GeoPoint(38.721, -9.139), GeoPoint(38.722, -9.138)), RoadTags(mapOf("highway" to "secondary", "name" to "Avenida Central", "maxspeed" to "50", "oneway" to "yes")), listOf(1, 2, 3)),
                OsmWay(102, listOf(GeoPoint(38.72, -9.14), GeoPoint(38.72, -9.15)), RoadTags(mapOf("highway" to "residential", "surface" to "gravel")), listOf(1, 4)),
            ),
            nodes = listOf(
                OsmNode(7, GeoPoint(38.7205, -9.1395), RoadTags(mapOf("railway" to "level_crossing"))),
                OsmNode(8, GeoPoint(38.72, -9.14), RoadTags(mapOf("amenity" to "fuel", "name" to "Posto"))),
            ),
            source = "test-fixture",
            restrictions = listOf(OsmRestriction(55, fromWayId = 101, viaNodeId = 2, toWayId = 102, restriction = "no_right_turn")),
        )
        val encoded = CorridorFileCodec.encode(corridor)
        assertTrue(encoded.size > 20)
        // Gzip magic bytes.
        assertEquals(0x1f.toByte(), encoded[0]); assertEquals(0x8b.toByte(), encoded[1])
        val decoded = CorridorFileCodec.decode(encoded)
        assertEquals(corridor, decoded)
        assertEquals(64, CorridorFileCodec.sha256Hex(encoded).length)
        // Corrupted data is rejected by the gzip/json decoder (region loader treats it as unusable).
        val corrupted = encoded.copyOf(); corrupted[corrupted.size / 2] = (corrupted[corrupted.size / 2].toInt() xor 0x7F).toByte()
        assertTrue(runCatching { CorridorFileCodec.decode(corrupted) }.isFailure)
    }

    @Test
    fun geometryJsonRoundTripAndValidation() {
        val points = listOf(GeoPoint(38.72, -9.14), GeoPoint(38.73, -9.13))
        val json = GeometryJson.encode(points)
        assertEquals(points, GeometryJson.decode(json))
        assertTrue(GeometryJson.decode("[]").isEmpty())
        assertTrue(GeometryJson.decode("not json").isEmpty())
        assertTrue(GeometryJson.decode("[[95.0,0.0]]").isEmpty()) // invalid latitude ignored
    }

    @Test
    fun tileSourcePolicyIsHonoured() {
        val defaults = AppSettings()
        val source = TileSources.resolve(defaults)
        assertEquals(TileSources.OPENFREEMAP_ID, source.id)
        assertTrue(source.offlineDownloadAllowed)
        assertEquals(3_000L, source.maxTilesPerDownload)
        assertEquals(50L * 1024 * 1024, source.maxBytesPerDownload)
        assertEquals(4, source.maxConcurrentRequests)
        assertTrue(source.attribution.contains("OpenStreetMap"))
        // Custom tile source without an explicit offline permission cannot be downloaded offline.
        val customWithoutPermission = defaults.copy(tileSourceId = TileSources.CUSTOM_RASTER_ID, customTileUrlTemplate = "https://tiles.example/{z}/{x}/{y}.png", customTileOfflineAllowed = false)
        assertFalse(TileSources.resolve(customWithoutPermission).offlineDownloadAllowed)
        val customAllowed = customWithoutPermission.copy(customTileOfflineAllowed = true, customTileAttribution = "© Exemplo")
        assertTrue(TileSources.resolve(customAllowed).offlineDownloadAllowed)
        assertEquals("© Exemplo", TileSources.resolve(customAllowed).attribution)
        // Empty URL template cannot enable offline downloading.
        assertFalse(TileSources.resolve(customAllowed.copy(customTileUrlTemplate = "   ")).offlineDownloadAllowed)
        // Byte/duration formatting for the region UI.
        assertEquals("1.0 MB", OfflineRegionManager.formatBytes(1024L * 1024))
        assertEquals("2 KB", OfflineRegionManager.formatBytes(2048))
        assertEquals("45 s", OfflineRegionManager.formatDurationSeconds(45.0))
        assertEquals("2 min 5 s", OfflineRegionManager.formatDurationSeconds(125.0))
        assertEquals("—", OfflineRegionManager.formatDurationSeconds(0.0))
        // Outdated rule: completed region older than 90 days.
        val entity = com.roadcopilot.database.OfflineRegionEntity(
            regionId = "r", name = "n", south = 0.0, west = 0.0, north = 1.0, east = 1.0, regionType = "RECTANGLE",
            dataVersion = "v", downloadStatus = "COMPLETED", lastUpdate = 1_000L,
        )
        assertFalse(OfflineRegionManager.isOutdated(entity, 1_000L + 10L * 86_400_000L))
        assertTrue(OfflineRegionManager.isOutdated(entity, 1_000L + 91L * 86_400_000L))
        assertFalse(OfflineRegionManager.isOutdated(entity.copy(downloadStatus = "DOWNLOADING"), 1_000L + 100L * 86_400_000L))
    }
}
