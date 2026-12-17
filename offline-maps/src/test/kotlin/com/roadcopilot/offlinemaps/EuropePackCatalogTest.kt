package com.roadcopilot.offlinemaps

import com.roadcopilot.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EuropePackCatalogTest {
    @Test
    fun catalogCoversEuropeWithValidGeofabrikPaths() {
        val entries = EuropePackCatalog.entries
        assertTrue("Expected broad Europe coverage, got ${entries.size}", entries.size >= 50)
        assertEquals(entries.size, entries.map { it.regionId }.toSet().size)
        assertEquals(entries.size, entries.map { it.slug }.toSet().size)
        for (spec in entries) {
            assertEquals("national-${spec.slug}", spec.regionId)
            assertTrue(spec.name.isNotBlank())
            assertEquals("europe/${spec.slug}/${spec.slug}-latest.osm.pbf", spec.geofabrikPath)
            assertEquals("https://download.geofabrik.de/${spec.geofabrikPath}", spec.sourceUrl)
            assertTrue(spec.assetName.endsWith(".zip"))
            assertEquals("rally-${spec.slug}.zip", spec.rallyAssetName)
        }
        val slugs = entries.map { it.slug }.toSet()
        for (expected in listOf("portugal", "spain", "france", "germany", "italy", "netherlands", "poland", "sweden", "greece", "united-kingdom", "azores")) {
            assertTrue("Missing $expected", expected in slugs)
        }
        assertEquals("portugal-national-pack.zip", EuropePackCatalog.forSlug("portugal")?.assetName)
        assertEquals("pack-spain.zip", EuropePackCatalog.forSlug("spain")?.assetName)
    }

    @Test
    fun searchIsAccentAndSlugFriendly() {
        assertEquals("Espanha", EuropePackCatalog.search("espanha").first().name)
        assertEquals("Espanha", EuropePackCatalog.search("spain").first().name)
        assertEquals("França", EuropePackCatalog.search("franca").first().name)
        assertEquals("Macedónia do Norte", EuropePackCatalog.search("macedonia").first().name)
        assertTrue(EuropePackCatalog.search("zzz-nothing").isEmpty())
        assertEquals(EuropePackCatalog.entries.size, EuropePackCatalog.search("").size)
    }

    @Test
    fun buildUrlsForStandardAndRallyAssets() {
        val defaults = AppSettings()
        val portugal = EuropePackCatalog.forSlug("portugal")!!
        val spain = EuropePackCatalog.forSlug("spain")!!
        assertEquals(defaults.nationalPackUrl, EuropePackCatalog.packUrl(portugal, defaults))
        assertEquals(
            "https://github.com/hdlopesrocha/driver-copilot/releases/download/maps-europe/rally-portugal.zip",
            EuropePackCatalog.packUrl(portugal, defaults, rally = true),
        )
        assertEquals(
            "https://github.com/hdlopesrocha/driver-copilot/releases/download/maps-europe/pack-spain.zip",
            EuropePackCatalog.packUrl(spain, defaults),
        )
        assertEquals(
            "https://github.com/hdlopesrocha/driver-copilot/releases/download/maps-europe/rally-spain.zip",
            EuropePackCatalog.packUrl(spain, defaults, rally = true),
        )
        val custom = defaults.copy(
            nationalPackUrl = "http://10.0.2.2:8000/portugal-national-pack.zip",
            europePackBaseUrl = "http://10.0.2.2:8000/",
        )
        assertEquals("http://10.0.2.2:8000/portugal-national-pack.zip", EuropePackCatalog.urlForRegion("national-portugal", custom))
        assertEquals("http://10.0.2.2:8000/pack-france.zip", EuropePackCatalog.urlForRegion("national-france", custom))
        assertEquals("http://10.0.2.2:8000/rally-france.zip", EuropePackCatalog.urlForRegion("national-france", custom, rally = true))
    }

    @Test
    fun lookupByRegionIdIsSafe() {
        assertNotNull(EuropePackCatalog.forRegionId("national-germany"))
        assertEquals(null, EuropePackCatalog.forRegionId("national-unknown"))
        assertEquals(null, EuropePackCatalog.urlForRegion("national-unknown", AppSettings()))
    }
}
