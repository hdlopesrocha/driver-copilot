package com.roadcopilot.offlinemaps

import com.roadcopilot.settings.AppSettings

/**
 * Configurable tile source. Empty/usage policies are encoded in the configuration:
 *  - OPENFREEMAP is the default online vector basemap; its current terms allow user-initiated
 *    offline downloads of at most 3,000 tiles and 50 MB per download, at most 4 parallel requests
 *    and with an identifying User-Agent (enforced by the region manager).
 *  - The OSM Foundation raster tile servers are never used as a production or offline backend.
 */
data class TileSource(
    val id: String,
    val displayName: String,
    val styleUrl: String? = null,
    val rasterUrlTemplate: String? = null,
    val attribution: String,
    val offlineDownloadAllowed: Boolean = false,
    val maxTilesPerDownload: Long = 3_000,
    val maxBytesPerDownload: Long = 50L * 1024 * 1024,
    val maxConcurrentRequests: Int = 4,
    val minZoom: Int = 0,
    val maxZoom: Int = 16,
)

object TileSources {
    const val OPENFREEMAP_ID = "openfreemap"
    const val CUSTOM_RASTER_ID = "custom_raster"

    val OPENFREEMAP = TileSource(
        id = OPENFREEMAP_ID,
        displayName = "OpenFreeMap (vetorial, OSM)",
        styleUrl = "https://tiles.openfreemap.org/styles/liberty",
        attribution = "© OpenFreeMap © OpenMapTiles © OpenStreetMap contributors",
        offlineDownloadAllowed = true,
        maxTilesPerDownload = 3_000,
        maxBytesPerDownload = 50L * 1024 * 1024,
        maxConcurrentRequests = 4,
        minZoom = 6,
        maxZoom = 15,
    )

    /** Source of the online style for the map screen (configured style URL or the OpenFreeMap default). */
    fun onlineStyleUrl(settings: AppSettings): String = settings.mapStyleUrl.ifBlank { OPENFREEMAP.styleUrl ?: "" }

    fun resolve(settings: AppSettings): TileSource = when (settings.tileSourceId) {
        OPENFREEMAP_ID -> OPENFREEMAP
        CUSTOM_RASTER_ID -> TileSource(
            id = CUSTOM_RASTER_ID,
            displayName = "Fonte personalizada",
            rasterUrlTemplate = settings.customTileUrlTemplate.trim().ifBlank { null },
            attribution = settings.customTileAttribution.trim().ifBlank { "© OpenStreetMap contributors" },
            // Custom sources can only be downloaded offline when the user explicitly confirms that the provider permits it.
            offlineDownloadAllowed = settings.customTileOfflineAllowed && settings.customTileUrlTemplate.isNotBlank(),
            maxTilesPerDownload = 5_000,
            maxBytesPerDownload = 200L * 1024 * 1024,
        )
        else -> OPENFREEMAP
    }

    /** All selectable sources with their documentation for the settings UI. */
    fun catalog(): List<TileSource> = listOf(OPENFREEMAP)
}
