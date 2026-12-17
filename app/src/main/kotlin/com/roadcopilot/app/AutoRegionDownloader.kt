package com.roadcopilot.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.location.AndroidLocationProvider
import com.roadcopilot.offlinemaps.AutoRegionPolicy
import com.roadcopilot.offlinemaps.OfflineRegionManager
import com.roadcopilot.settings.AppSettings
import com.roadcopilot.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Optionally downloads the offline region around the current position when Internet is available.
 * The user opts in through [AppSettings.autoDownloadCurrentRegion]; the monitor runs while the app
 * process is alive, reacts to settings/connectivity/location events and delegates the actual region
 * download to the existing WorkManager pipeline. Existing regions covering the position are never
 * duplicated.
 */
class CurrentRegionAutoDownloader(
    context: Context,
    private val regionManager: OfflineRegionManager,
    private val settingsRepository: SettingsRepository,
    private val locationProvider: AndroidLocationProvider,
    private val scope: CoroutineScope,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val appContext = context.applicationContext
    private val connectivity = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val mutex = Mutex()
    private val _status = MutableStateFlow<String?>(null)
    /** Human-readable status of the latest automatic-region check, shown in Mapas offline. */
    val status: StateFlow<String?> = _status.asStateFlow()

    @Volatile private var enabled = false
    private var monitorJob: Job? = null
    private var locationJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var lastAttemptAt = 0L
    private var lastRadius = Double.NaN
    private var lastOnlineServices = true

    /** Called from the app settings collector whenever persisted settings change. */
    fun onSettingsChanged(settings: AppSettings) {
        if (!settings.autoDownloadCurrentRegion) {
            enabled = false
            stopMonitoring()
            lastRadius = Double.NaN
            _status.value = null
            return
        }
        val firstEnable = !enabled
        val radiusChanged = settings.autoDownloadRegionRadiusKm != lastRadius
        val onlineChanged = settings.onlineServicesEnabled != lastOnlineServices
        enabled = true
        lastRadius = settings.autoDownloadRegionRadiusKm
        lastOnlineServices = settings.onlineServicesEnabled
        startMonitoring()
        if (firstEnable || radiusChanged || onlineChanged) triggerCheck(force = firstEnable || radiusChanged)
    }

    /** Requests an immediate check (user pressed "Verificar agora"). */
    fun triggerNow() {
        triggerCheck(force = true)
    }

    private fun startMonitoring() {
        if (monitorJob?.isActive != true) {
            monitorJob = scope.launch {
                while (isActive && enabled) {
                    runCatching { maybeDownload(settingsRepository.current(), force = false) }
                    if (locationJob?.isActive != true) startLocationUpdates()
                    delay(AutoRegionPolicy.CHECK_INTERVAL_MS)
                }
            }
        }
        startLocationUpdates()
        registerNetworkCallback()
    }

    private fun startLocationUpdates() {
        if (locationJob?.isActive == true) return
        locationJob = scope.launch {
            runCatching {
                locationProvider.locationUpdates(minTimeMs = 30_000L, minDistanceMeters = 500f).collect { fix ->
                    if (enabled) {
                        runCatching {
                            maybeDownload(settingsRepository.current(), force = false, pointOverride = fix.point)
                        }
                    }
                }
            }
            // Missing permission/location services are retried by the monitor loop / next setting change.
        }
    }

    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                triggerCheck()
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                ) {
                    triggerCheck()
                }
            }
        }
        val registered = runCatching { connectivity?.registerDefaultNetworkCallback(callback) }.isSuccess
        if (registered) networkCallback = callback
    }

    private fun stopMonitoring() {
        monitorJob?.cancel(); monitorJob = null
        locationJob?.cancel(); locationJob = null
        networkCallback?.let { callback ->
            runCatching { connectivity?.unregisterNetworkCallback(callback) }
        }
        networkCallback = null
    }

    private fun triggerCheck(force: Boolean = false) {
        if (!enabled) return
        scope.launch {
            runCatching { maybeDownload(settingsRepository.current(), force = force) }
        }
    }

    private suspend fun maybeDownload(settings: AppSettings, force: Boolean, pointOverride: GeoPoint? = null) {
        mutex.withLock {
            if (!settings.autoDownloadCurrentRegion) {
                _status.value = null
                return
            }
            if (!settings.onlineServicesEnabled) {
                _status.value = "Download automático inativo: serviços online desativados nas Definições."
                return
            }
            if (!hasInternet()) {
                _status.value = "Sem Internet: download automático da região atual em espera."
                return
            }
            val point = pointOverride ?: runCatching { locationProvider.lastKnownFix()?.point }.getOrNull()
            if (point == null) {
                _status.value = "Localização indisponível: conceda permissão de localização para descarregar a região atual."
                return
            }
            val covering = regionManager.coveringRegion(point)
            if (covering != null) {
                _status.value = when (covering.downloadStatus) {
                    "COMPLETED" -> "A posição atual já está coberta pela região ${covering.name}."
                    "DOWNLOADING", "QUEUED" -> "Descarga da região atual em curso (${covering.name})."
                    "FAILED" -> "A descarga da região atual falhou (${covering.name}); repita em Regiões descarregadas."
                    else -> "Já existe uma região para a posição atual (${covering.name}); não é criada outra."
                }
                return
            }
            val now = clock()
            if (!force && lastAttemptAt > 0L && now - lastAttemptAt < AutoRegionPolicy.ATTEMPT_COOLDOWN_MS) return
            lastAttemptAt = now
            val request = AutoRegionPolicy.requestFor(point, settings)
            regionManager.createRegion(request, settings)
                .onSuccess { region ->
                    _status.value = if (region.includeMapTiles) {
                        "Descarga automática da região atual iniciada: ${region.name}."
                    } else {
                        "Descarga automática da região atual iniciada (apenas dados rodoviários): ${region.name}."
                    }
                }
                .onFailure { error ->
                    _status.value = "Não foi possível descarregar automaticamente a região atual: ${error.message ?: "erro desconhecido"}"
                }
        }
    }

    private fun hasInternet(): Boolean = runCatching {
        val manager = connectivity ?: return false
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)
}
