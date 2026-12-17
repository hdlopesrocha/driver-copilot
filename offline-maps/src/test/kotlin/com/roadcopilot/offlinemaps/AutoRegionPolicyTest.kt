package com.roadcopilot.offlinemaps

import com.roadcopilot.database.OfflineRegionEntity
import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoRegionPolicyTest {
    private val lisbon = GeoPoint(38.7223, -9.1393)

    @Test
    fun buildsDefaultRequestAroundCurrentLocation() {
        val settings = AppSettings()
        val request = AutoRegionPolicy.requestFor(lisbon, settings)
        val box = request.boundingBox
        assertNotNull(box)
        assertTrue(box!!.contains(lisbon))
        assertTrue(request.name.startsWith("Região automática "))
        assertTrue(request.includeMapTiles)
        assertFalse(request.autoUpdate)
        assertEquals(8, request.requestedMinZoom)
        assertEquals(14, request.requestedMaxZoom)
        assertEquals(TileSources.OPENFREEMAP_ID, request.tileSourceId)
        // Default 5 km radius: bounding box ~10 km × ~10 km (~100 km²), safely under the 1,500 km² limit.
        assertTrue(box.areaSquareKm() in 90.0..110.0)
        val north = GeoMath.haversineMeters(lisbon, GeoPoint(box.north, lisbon.longitude))
        assertTrue("north radius ${north}", north in 4_900.0..5_100.0)
    }

    @Test
    fun clampsRadiusAndHonoursConfiguredRadius() {
        assertEquals(AutoRegionPolicy.DEFAULT_RADIUS_KM, AutoRegionPolicy.clampRadius(Double.NaN), 0.001)
        assertEquals(AutoRegionPolicy.MIN_RADIUS_KM, AutoRegionPolicy.clampRadius(-3.0), 0.001)
        assertEquals(AutoRegionPolicy.MAX_RADIUS_KM, AutoRegionPolicy.clampRadius(99.0), 0.001)
        assertEquals(7.5, AutoRegionPolicy.clampRadius(7.5), 0.001)

        val request = AutoRegionPolicy.requestFor(lisbon, AppSettings(autoDownloadRegionRadiusKm = 2.0, autoUpdateRegionsOnWifi = true))
        val box = request.boundingBox!!
        val north = GeoMath.haversineMeters(lisbon, GeoPoint(box.north, lisbon.longitude))
        assertTrue("north radius ${north}", north in 1_950.0..2_050.0)
        assertTrue(request.autoUpdate)
    }

    @Test
    fun omitsTilesWhenTileSourceCannotDownloadOffline() {
        val defaults = AppSettings()
        val customDisallowed = defaults.copy(
            tileSourceId = TileSources.CUSTOM_RASTER_ID,
            customTileUrlTemplate = "https://tiles.example/{z}/{x}/{y}.png",
            customTileOfflineAllowed = false,
        )
        val noTiles = AutoRegionPolicy.requestFor(lisbon, customDisallowed)
        assertFalse(noTiles.includeMapTiles)
        assertEquals(TileSources.CUSTOM_RASTER_ID, noTiles.tileSourceId)
        // Custom raster sources have no vector style URL, so auto mode stays road-only even if allowed.
        val rasterAllowed = customDisallowed.copy(customTileOfflineAllowed = true, customTileAttribution = "© Exemplo")
        assertFalse(AutoRegionPolicy.requestFor(lisbon, rasterAllowed).includeMapTiles)
    }

    @Test
    fun existingRegionCoveringCurrentPositionIsDetectedAndNationalPacksAreIgnored() {
        val national = OfflineRegionEntity(
            regionId = "national-portugal", name = "Portugal", south = 36.8, west = -31.4, north = 42.2, east = -6.0,
            regionType = "NATIONAL", dataVersion = "v",
        )
        assertNull(AutoRegionPolicy.coveringRegion(listOf(national), lisbon))
        val local = OfflineRegionEntity(
            regionId = "reg-1", name = "Lisboa", south = 38.70, west = -9.20, north = 38.75, east = -9.10,
            regionType = "RECTANGLE", dataVersion = "pending",
        )
        assertEquals("reg-1", AutoRegionPolicy.coveringRegion(listOf(national, local), lisbon)?.regionId)
        assertNull(AutoRegionPolicy.coveringRegion(listOf(national, local), GeoPoint(41.15, -8.61)))
        val corridor = local.copy(regionId = "corr", regionType = "CORRIDOR")
        assertEquals("corr", AutoRegionPolicy.coveringRegion(listOf(corridor), lisbon)?.regionId)
        // Malformed bounds are ignored rather than crashing auto-download.
        val malformed = local.copy(regionId = "bad", south = 40.0, north = 30.0)
        assertNull(AutoRegionPolicy.coveringRegion(listOf(malformed), lisbon))
    }

    @Test
    fun autoDownloadSettingsDefaultsAreOffAndBounded() {
        val defaults = AppSettings()
        assertFalse(defaults.autoDownloadCurrentRegion)
        assertEquals(5.0, defaults.autoDownloadRegionRadiusKm, 0.001)
        assertTrue(defaults.copy(autoDownloadCurrentRegion = true).autoDownloadCurrentRegion)
    }
}
