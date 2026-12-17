package com.roadcopilot.offlinemaps

import com.roadcopilot.database.OfflineRegionEntity
import com.roadcopilot.geo.BoundingBox
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.settings.AppSettings
import java.util.Locale

/** Pure policy helpers for the optional automatic download of the region around the current position. */
object AutoRegionPolicy {
    const val DEFAULT_RADIUS_KM = 5.0
    const val MIN_RADIUS_KM = 1.0
    const val MAX_RADIUS_KM = 15.0
    const val CHECK_INTERVAL_MS = 30_000L
    const val ATTEMPT_COOLDOWN_MS = 10 * 60_000L

    fun clampRadius(km: Double): Double = if (km.isFinite()) km.coerceIn(MIN_RADIUS_KM, MAX_RADIUS_KM) else DEFAULT_RADIUS_KM

    /**
     * Builds the default region around [location]: configurable radius, road data always, and the
     * embedded/offline vector map pack only when the selected tile source permits offline style downloads.
     */
    fun requestFor(location: GeoPoint, settings: AppSettings): CreateRegionRequest {
        val radiusKm = clampRadius(settings.autoDownloadRegionRadiusKm)
        val source = TileSources.resolve(settings)
        val tilesAllowed = source.offlineDownloadAllowed && source.styleUrl != null
        return CreateRegionRequest(
            name = String.format(Locale.US, "Região automática %.3f, %.3f", location.latitude, location.longitude),
            boundingBox = BoundingBox.around(location, radiusKm * 1000.0),
            includeMapTiles = tilesAllowed,
            requestedMinZoom = 8,
            requestedMaxZoom = 14,
            tileSourceId = source.id,
            autoUpdate = settings.autoUpdateRegionsOnWifi,
        )
    }

    /** Returns an existing non-national region whose bounding box covers [location], if any. */
    fun coveringRegion(regions: List<OfflineRegionEntity>, location: GeoPoint): OfflineRegionEntity? =
        regions.firstOrNull { region ->
            if (region.regionType == "NATIONAL") return@firstOrNull false
            runCatching {
                BoundingBox(region.south, region.west, region.north, region.east).contains(location)
            }.getOrDefault(false)
        }
}
