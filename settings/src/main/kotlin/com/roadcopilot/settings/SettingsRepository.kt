package com.roadcopilot.settings

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore by preferencesDataStore(name = "road_copilot_settings")

/** DataStore-backed settings persistence. Every field is stored under a stable key. */
class SettingsRepository(context: Context) {
    private val dataStore = context.applicationContext.settingsDataStore

    private object Keys {
        val appLanguage = stringPreferencesKey("app_language")
        val routingProfile = stringPreferencesKey("routing_profile")
        val routingProvider = stringPreferencesKey("routing_provider")
        val avoidTolls = booleanPreferencesKey("avoid_tolls")
        val avoidHighways = booleanPreferencesKey("avoid_highways")
        val avoidUnpaved = booleanPreferencesKey("avoid_unpaved")
        val rallyMode = booleanPreferencesKey("rally_mode")
        val routeStrategy = stringPreferencesKey("route_strategy")
        val vehicleCargoKg = doublePreferencesKey("vehicle_cargo_kg")
        val offlineFirst = booleanPreferencesKey("offline_first")
        val onlineServicesEnabled = booleanPreferencesKey("online_services_enabled")
        val elevationEnabled = booleanPreferencesKey("elevation_enabled")
        val osrmBaseUrl = stringPreferencesKey("osrm_base_url")
        val valhallaBaseUrl = stringPreferencesKey("valhalla_base_url")
        val nominatimBaseUrl = stringPreferencesKey("nominatim_base_url")
        val overpassBaseUrl = stringPreferencesKey("overpass_base_url")
        val elevationBaseUrl = stringPreferencesKey("elevation_base_url")
        val elevationDataset = stringPreferencesKey("elevation_dataset")
        val mapStyleUrl = stringPreferencesKey("map_style_url")
        val weatherBaseUrl = stringPreferencesKey("weather_base_url")
        val learningEnabled = booleanPreferencesKey("learning_enabled")
        val weatherEnabled = booleanPreferencesKey("weather_enabled")
        val weatherCacheMinutes = intPreferencesKey("weather_cache_minutes")
        val tileSourceId = stringPreferencesKey("tile_source_id")
        val customTileUrlTemplate = stringPreferencesKey("custom_tile_url_template")
        val customTileAttribution = stringPreferencesKey("custom_tile_attribution")
        val customTileOfflineAllowed = booleanPreferencesKey("custom_tile_offline_allowed")
        val autoUpdateRegionsOnWifi = booleanPreferencesKey("auto_update_regions_wifi")
        val autoDownloadCurrentRegion = booleanPreferencesKey("auto_download_current_region")
        val autoDownloadRegionRadiusKm = doublePreferencesKey("auto_download_region_radius_km")
        val nationalPackUrl = stringPreferencesKey("national_pack_url")
        val europePackBaseUrl = stringPreferencesKey("europe_pack_base_url")
        val activeProfileId = stringPreferencesKey("active_profile_id")
        val voiceOutputEnabled = booleanPreferencesKey("voice_output_enabled")
        val activeVehicleId = stringPreferencesKey("active_vehicle_id")
        val obdAdapterAddress = stringPreferencesKey("obd_adapter_address")
        val obdAdapterName = stringPreferencesKey("obd_adapter_name")
        val obdTransport = stringPreferencesKey("obd_transport")
        val obdAutoConnect = booleanPreferencesKey("obd_auto_connect")
        val preferredSpeedSource = stringPreferencesKey("preferred_speed_source")
        val consumptionUnit = stringPreferencesKey("consumption_unit")
        val temperatureUnit = stringPreferencesKey("temperature_unit")
        val tirePressureUnit = stringPreferencesKey("tire_pressure_unit")
        val fuelType = stringPreferencesKey("fuel_type")
        val fuelPricePerLiter = doublePreferencesKey("fuel_price_per_liter")
        val tankCapacityLiters = doublePreferencesKey("tank_capacity_liters")
        val themeMode = stringPreferencesKey("theme_mode")
        val nightHighContrast = booleanPreferencesKey("night_high_contrast")
        val widgetOrder = stringPreferencesKey("widget_order")
        val mapOverlayElements = stringPreferencesKey("map_overlay_elements")
        val tripRecordingEnabled = booleanPreferencesKey("trip_recording_enabled")
        val tripRetentionDays = intPreferencesKey("trip_retention_days")
        val telemetryRetentionDays = intPreferencesKey("telemetry_retention_days")
        val developerMode = booleanPreferencesKey("developer_mode")
        val simulationEnabled = booleanPreferencesKey("simulation_enabled")
        val simulatedSpeedKmh = doublePreferencesKey("simulated_speed_kmh")
        val simulationGpsDropout = booleanPreferencesKey("simulation_gps_dropout")
        val mockObdEnabled = booleanPreferencesKey("mock_obd_enabled")
        val showCurveDebugOverlay = booleanPreferencesKey("show_curve_debug_overlay")
        val safetyNoticeAccepted = booleanPreferencesKey("safety_notice_accepted")
    }

    private fun map(prefs: androidx.datastore.preferences.core.Preferences): AppSettings {
        val d = AppSettings()
        return AppSettings(
            appLanguage = LanguageCatalog.normalize(prefs[Keys.appLanguage] ?: d.appLanguage),
            routingProfile = prefs[Keys.routingProfile] ?: d.routingProfile,
            routingProvider = prefs[Keys.routingProvider] ?: d.routingProvider,
            avoidTolls = prefs[Keys.avoidTolls] ?: d.avoidTolls,
            avoidHighways = prefs[Keys.avoidHighways] ?: d.avoidHighways,
            avoidUnpaved = prefs[Keys.avoidUnpaved] ?: d.avoidUnpaved,
            rallyMode = prefs[Keys.rallyMode] ?: d.rallyMode,
            routeStrategy = runCatching { com.roadcopilot.routing.RouteStrategy.fromKey(prefs[Keys.routeStrategy] ?: d.routeStrategy).name }.getOrDefault(d.routeStrategy),
            vehicleCargoKg = (prefs[Keys.vehicleCargoKg] ?: d.vehicleCargoKg).coerceIn(0.0, 2000.0),
            offlineFirst = prefs[Keys.offlineFirst] ?: d.offlineFirst,
            onlineServicesEnabled = prefs[Keys.onlineServicesEnabled] ?: d.onlineServicesEnabled,
            elevationEnabled = prefs[Keys.elevationEnabled] ?: d.elevationEnabled,
            osrmBaseUrl = prefs[Keys.osrmBaseUrl] ?: d.osrmBaseUrl,
            valhallaBaseUrl = prefs[Keys.valhallaBaseUrl] ?: d.valhallaBaseUrl,
            nominatimBaseUrl = prefs[Keys.nominatimBaseUrl] ?: d.nominatimBaseUrl,
            overpassBaseUrl = prefs[Keys.overpassBaseUrl] ?: d.overpassBaseUrl,
            elevationBaseUrl = prefs[Keys.elevationBaseUrl] ?: d.elevationBaseUrl,
            elevationDataset = prefs[Keys.elevationDataset] ?: d.elevationDataset,
            mapStyleUrl = prefs[Keys.mapStyleUrl] ?: d.mapStyleUrl,
            weatherBaseUrl = prefs[Keys.weatherBaseUrl] ?: d.weatherBaseUrl,
            learningEnabled = prefs[Keys.learningEnabled] ?: d.learningEnabled,
            weatherEnabled = prefs[Keys.weatherEnabled] ?: d.weatherEnabled,
            weatherCacheMinutes = prefs[Keys.weatherCacheMinutes] ?: d.weatherCacheMinutes,
            tileSourceId = prefs[Keys.tileSourceId] ?: d.tileSourceId,
            customTileUrlTemplate = prefs[Keys.customTileUrlTemplate] ?: d.customTileUrlTemplate,
            customTileAttribution = prefs[Keys.customTileAttribution] ?: d.customTileAttribution,
            customTileOfflineAllowed = prefs[Keys.customTileOfflineAllowed] ?: d.customTileOfflineAllowed,
            autoUpdateRegionsOnWifi = prefs[Keys.autoUpdateRegionsOnWifi] ?: d.autoUpdateRegionsOnWifi,
            autoDownloadCurrentRegion = prefs[Keys.autoDownloadCurrentRegion] ?: d.autoDownloadCurrentRegion,
            autoDownloadRegionRadiusKm = prefs[Keys.autoDownloadRegionRadiusKm] ?: d.autoDownloadRegionRadiusKm,
            nationalPackUrl = prefs[Keys.nationalPackUrl] ?: d.nationalPackUrl,
            europePackBaseUrl = prefs[Keys.europePackBaseUrl] ?: d.europePackBaseUrl,
            activeProfileId = prefs[Keys.activeProfileId] ?: d.activeProfileId,
            voiceOutputEnabled = prefs[Keys.voiceOutputEnabled] ?: d.voiceOutputEnabled,
            activeVehicleId = prefs[Keys.activeVehicleId] ?: d.activeVehicleId,
            obdAdapterAddress = prefs[Keys.obdAdapterAddress],
            obdAdapterName = prefs[Keys.obdAdapterName],
            obdTransport = prefs[Keys.obdTransport] ?: d.obdTransport,
            obdAutoConnect = prefs[Keys.obdAutoConnect] ?: d.obdAutoConnect,
            preferredSpeedSource = prefs[Keys.preferredSpeedSource] ?: d.preferredSpeedSource,
            consumptionUnit = prefs[Keys.consumptionUnit] ?: d.consumptionUnit,
            temperatureUnit = prefs[Keys.temperatureUnit] ?: d.temperatureUnit,
            tirePressureUnit = prefs[Keys.tirePressureUnit] ?: d.tirePressureUnit,
            fuelType = prefs[Keys.fuelType] ?: d.fuelType,
            fuelPricePerLiter = prefs[Keys.fuelPricePerLiter] ?: d.fuelPricePerLiter,
            tankCapacityLiters = prefs[Keys.tankCapacityLiters],
            themeMode = prefs[Keys.themeMode] ?: d.themeMode,
            nightHighContrast = prefs[Keys.nightHighContrast] ?: d.nightHighContrast,
            widgetOrder = prefs[Keys.widgetOrder] ?: d.widgetOrder,
            mapOverlayElements = MapOverlayElements.cleanup(prefs[Keys.mapOverlayElements] ?: d.mapOverlayElements),
            tripRecordingEnabled = prefs[Keys.tripRecordingEnabled] ?: d.tripRecordingEnabled,
            tripRetentionDays = prefs[Keys.tripRetentionDays] ?: d.tripRetentionDays,
            telemetryRetentionDays = prefs[Keys.telemetryRetentionDays] ?: d.telemetryRetentionDays,
            developerMode = prefs[Keys.developerMode] ?: d.developerMode,
            simulationEnabled = prefs[Keys.simulationEnabled] ?: d.simulationEnabled,
            simulatedSpeedKmh = prefs[Keys.simulatedSpeedKmh] ?: d.simulatedSpeedKmh,
            simulationGpsDropout = prefs[Keys.simulationGpsDropout] ?: d.simulationGpsDropout,
            mockObdEnabled = prefs[Keys.mockObdEnabled] ?: d.mockObdEnabled,
            showCurveDebugOverlay = prefs[Keys.showCurveDebugOverlay] ?: d.showCurveDebugOverlay,
            safetyNoticeAccepted = prefs[Keys.safetyNoticeAccepted] ?: d.safetyNoticeAccepted,
        )
    }

    val settings: Flow<AppSettings> = dataStore.data.map(::map)

    suspend fun current(): AppSettings = settings.first()

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        dataStore.edit { prefs ->
            val s = transform(map(prefs))
            prefs[Keys.appLanguage] = LanguageCatalog.normalize(s.appLanguage)
            prefs[Keys.routingProfile] = s.routingProfile
            prefs[Keys.routingProvider] = s.routingProvider
            prefs[Keys.avoidTolls] = s.avoidTolls
            prefs[Keys.avoidHighways] = s.avoidHighways
            prefs[Keys.avoidUnpaved] = s.avoidUnpaved
            prefs[Keys.rallyMode] = s.rallyMode
            prefs[Keys.routeStrategy] = s.routeStrategy
            prefs[Keys.vehicleCargoKg] = s.vehicleCargoKg.coerceIn(0.0, 2000.0)
            prefs[Keys.offlineFirst] = s.offlineFirst
            prefs[Keys.onlineServicesEnabled] = s.onlineServicesEnabled
            prefs[Keys.elevationEnabled] = s.elevationEnabled
            prefs[Keys.osrmBaseUrl] = s.osrmBaseUrl
            prefs[Keys.valhallaBaseUrl] = s.valhallaBaseUrl
            prefs[Keys.nominatimBaseUrl] = s.nominatimBaseUrl
            prefs[Keys.overpassBaseUrl] = s.overpassBaseUrl
            prefs[Keys.elevationBaseUrl] = s.elevationBaseUrl
            prefs[Keys.elevationDataset] = s.elevationDataset
            prefs[Keys.mapStyleUrl] = s.mapStyleUrl
            prefs[Keys.weatherBaseUrl] = s.weatherBaseUrl
            prefs[Keys.learningEnabled] = s.learningEnabled
            prefs[Keys.weatherEnabled] = s.weatherEnabled
            prefs[Keys.weatherCacheMinutes] = s.weatherCacheMinutes
            prefs[Keys.tileSourceId] = s.tileSourceId
            prefs[Keys.customTileUrlTemplate] = s.customTileUrlTemplate
            prefs[Keys.customTileAttribution] = s.customTileAttribution
            prefs[Keys.customTileOfflineAllowed] = s.customTileOfflineAllowed
            prefs[Keys.autoUpdateRegionsOnWifi] = s.autoUpdateRegionsOnWifi
            prefs[Keys.autoDownloadCurrentRegion] = s.autoDownloadCurrentRegion
            prefs[Keys.autoDownloadRegionRadiusKm] = s.autoDownloadRegionRadiusKm
            prefs[Keys.nationalPackUrl] = s.nationalPackUrl
            prefs[Keys.europePackBaseUrl] = s.europePackBaseUrl
            prefs[Keys.activeProfileId] = s.activeProfileId
            prefs[Keys.voiceOutputEnabled] = s.voiceOutputEnabled
            prefs[Keys.activeVehicleId] = s.activeVehicleId
            s.obdAdapterAddress?.let { prefs[Keys.obdAdapterAddress] = it } ?: prefs.remove(Keys.obdAdapterAddress)
            s.obdAdapterName?.let { prefs[Keys.obdAdapterName] = it } ?: prefs.remove(Keys.obdAdapterName)
            prefs[Keys.obdTransport] = s.obdTransport
            prefs[Keys.obdAutoConnect] = s.obdAutoConnect
            prefs[Keys.preferredSpeedSource] = s.preferredSpeedSource
            prefs[Keys.consumptionUnit] = s.consumptionUnit
            prefs[Keys.temperatureUnit] = s.temperatureUnit
            prefs[Keys.tirePressureUnit] = s.tirePressureUnit
            prefs[Keys.fuelType] = s.fuelType
            prefs[Keys.fuelPricePerLiter] = s.fuelPricePerLiter
            s.tankCapacityLiters?.let { prefs[Keys.tankCapacityLiters] = it } ?: prefs.remove(Keys.tankCapacityLiters)
            prefs[Keys.themeMode] = s.themeMode
            prefs[Keys.nightHighContrast] = s.nightHighContrast
            prefs[Keys.widgetOrder] = s.widgetOrder
            prefs[Keys.mapOverlayElements] = MapOverlayElements.cleanup(s.mapOverlayElements)
            prefs[Keys.tripRecordingEnabled] = s.tripRecordingEnabled
            prefs[Keys.tripRetentionDays] = s.tripRetentionDays
            prefs[Keys.telemetryRetentionDays] = s.telemetryRetentionDays
            prefs[Keys.developerMode] = s.developerMode
            prefs[Keys.simulationEnabled] = s.simulationEnabled
            prefs[Keys.simulatedSpeedKmh] = s.simulatedSpeedKmh
            prefs[Keys.simulationGpsDropout] = s.simulationGpsDropout
            prefs[Keys.mockObdEnabled] = s.mockObdEnabled
            prefs[Keys.showCurveDebugOverlay] = s.showCurveDebugOverlay
            prefs[Keys.safetyNoticeAccepted] = s.safetyNoticeAccepted
        }
    }

    /** Safety invariants that cannot be disabled through settings. */
    suspend fun sanitized(): AppSettings = current().let { s ->
        // Simulation and mock OBD are only effective in developer mode.
        if (!s.developerMode) s.copy(simulationEnabled = false, mockObdEnabled = false, simulationGpsDropout = false) else s
    }
}
