package com.roadcopilot.settings

import com.roadcopilot.network.NetworkEndpoints
import com.roadcopilot.profile.BuiltInProfiles

/** All user-configurable preferences stored in DataStore. Active profile configuration lives in the profile engine/DB. */
data class AppSettings(
    // Interface / voice / routing language (BCP-47; see LanguageCatalog)
    val appLanguage: String = LanguageCatalog.DEFAULT_TAG,
    // Navigation & routing
    val routingProfile: String = "CAR",
    val routingProvider: String = "osrm", // osrm | valhalla
    val avoidTolls: Boolean = false,
    val avoidHighways: Boolean = false,
    val avoidUnpaved: Boolean = false,
    val rallyMode: Boolean = false,
    val routeStrategy: String = "BALANCED", // RouteStrategy enum key
    val vehicleCargoKg: Double = 0.0,
    val offlineFirst: Boolean = true,
    val onlineServicesEnabled: Boolean = true,
    val elevationEnabled: Boolean = true,
    // Endpoints (configurable; defaults point to rate-limited community services)
    val osrmBaseUrl: String = NetworkEndpoints().osrmBaseUrl,
    val valhallaBaseUrl: String = NetworkEndpoints().valhallaBaseUrl,
    val nominatimBaseUrl: String = NetworkEndpoints().nominatimBaseUrl,
    val overpassBaseUrl: String = NetworkEndpoints().overpassBaseUrl,
    val elevationBaseUrl: String = NetworkEndpoints().elevationBaseUrl,
    val elevationDataset: String = NetworkEndpoints().elevationDataset,
    val mapStyleUrl: String = NetworkEndpoints().mapStyleUrl,
    val weatherBaseUrl: String = NetworkEndpoints().weatherBaseUrl,
    // Advanced intelligence (all local except optional weather fetch)
    val learningEnabled: Boolean = true,
    val weatherEnabled: Boolean = true,
    val weatherCacheMinutes: Int = 60,
    // Map tiles / offline
    val tileSourceId: String = "openfreemap",
    val customTileUrlTemplate: String = "",
    val customTileAttribution: String = "",
    val customTileOfflineAllowed: Boolean = false,
    val autoUpdateRegionsOnWifi: Boolean = false,
    val autoDownloadCurrentRegion: Boolean = false,
    val autoDownloadRegionRadiusKm: Double = 5.0,
    val nationalPackUrl: String = "https://github.com/hdlopesrocha/driver-copilot/releases/latest/download/portugal-national-pack.zip",
    val europePackBaseUrl: String = "https://github.com/hdlopesrocha/driver-copilot/releases/download/maps-europe/",
    // Driving profile & voice
    val activeProfileId: String = BuiltInProfiles.NORMAL_ID,
    val voiceOutputEnabled: Boolean = true, // mutes audio output; announcements are still generated and logged
    // Vehicle & OBD
    val activeVehicleId: String = "default",
    val obdAdapterAddress: String? = null,
    val obdAdapterName: String? = null,
    val obdTransport: String = "CLASSIC", // CLASSIC | BLE
    val obdAutoConnect: Boolean = false,
    val preferredSpeedSource: String = "PREFER_OBD", // PREFER_OBD | PREFER_GPS
    val consumptionUnit: String = "L_PER_100KM",
    val temperatureUnit: String = "CELSIUS",
    val tirePressureUnit: String = "KPA",
    val fuelType: String = "PETROL",
    val fuelPricePerLiter: Double = 1.75,
    val tankCapacityLiters: Double? = null,
    // Dashboard & theme
    val themeMode: String = "SYSTEM", // SYSTEM | LIGHT | DARK
    val nightHighContrast: Boolean = true,
    val widgetOrder: String = "speed,limit,navigation,next_curve,next_hazard,gear,obd,gps_accuracy,trip_distance,eta",
    // Map overlay customization (see MapOverlayElements)
    val mapOverlayElements: String = MapOverlayElements.default,
    // Analytics & retention
    val tripRecordingEnabled: Boolean = true,
    val tripRetentionDays: Int = 365,
    val telemetryRetentionDays: Int = 7,
    // Developer / simulation (only active when explicitly enabled)
    val developerMode: Boolean = false,
    val simulationEnabled: Boolean = false,
    val simulatedSpeedKmh: Double = 50.0,
    val simulationGpsDropout: Boolean = false,
    val mockObdEnabled: Boolean = false,
    val showCurveDebugOverlay: Boolean = true,
    val safetyNoticeAccepted: Boolean = false,
)

val AppSettings.endpoints: NetworkEndpoints
    get() = NetworkEndpoints(
        osrmBaseUrl = osrmBaseUrl, valhallaBaseUrl = valhallaBaseUrl, nominatimBaseUrl = nominatimBaseUrl,
        overpassBaseUrl = overpassBaseUrl, elevationBaseUrl = elevationBaseUrl, elevationDataset = elevationDataset,
        mapStyleUrl = mapStyleUrl, weatherBaseUrl = weatherBaseUrl,
    )
