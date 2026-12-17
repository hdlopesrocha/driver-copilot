package com.roadcopilot.auto

import android.content.Intent
import android.graphics.Canvas
import android.graphics.Rect
import androidx.car.app.AppManager
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Alert
import androidx.car.app.model.CarText
import androidx.car.app.model.Distance
import androidx.car.app.model.Template
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.Destination
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

class RoadCopilotCarAppService : CarAppService() {
    // Development/sideload configuration: accepts any host so Desktop Head Unit and head units work.
    // A Play-distributed build should replace this with a restricted host allowlist as required by Google Play policy.
    override fun createHostValidator(): HostValidator = HostValidator.ALLOW_ALL_HOSTS_VALIDATOR

    override fun onCreateSession(): Session = RoadCopilotSession()
}

class RoadCopilotSession : Session() {
    override fun onCreateScreen(intent: Intent): Screen = RoadCopilotNavigationScreen(carContext)
}

/**
 * Driving-safe Android Auto screen built exclusively from the official NavigationTemplate. The
 * schematic map is drawn on the template surface through SurfaceCallback using real route geometry;
 * destination entry is not offered in the car.
 */
class RoadCopilotNavigationScreen(private val carContext: CarContext) : Screen(carContext) {
    private val appManager: AppManager = carContext.getCarService(AppManager::class.java)
    private val navigationManager: NavigationManager = carContext.getCarService(NavigationManager::class.java)
    private val renderer = NavSurfaceRenderer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var surfaceContainer: SurfaceContainer? = null
    private var visibleArea: Rect? = null
    private var stableArea: Rect? = null
    private var navigationActive = false
    private var lastAlertId: Long? = null
    private var collectorJob: Job? = null

    private val surfaceCallback = object : SurfaceCallback {
        override fun onSurfaceAvailable(container: SurfaceContainer) {
            surfaceContainer = container
            drawSurface()
        }

        override fun onVisibleAreaChanged(visibleArea: Rect) {
            this@RoadCopilotNavigationScreen.visibleArea = Rect(visibleArea)
            drawSurface()
        }

        override fun onStableAreaChanged(stableArea: Rect) {
            this@RoadCopilotNavigationScreen.stableArea = Rect(stableArea)
            drawSurface()
        }

        override fun onSurfaceDestroyed(container: SurfaceContainer) {
            if (surfaceContainer === container) surfaceContainer = null
        }
    }

    init {
        appManager.setSurfaceCallback(surfaceCallback)
        navigationManager.setNavigationManagerCallback(object : NavigationManagerCallback {
            override fun onStopNavigation() {
                // The host asked navigation to stop (e.g. another navigation app took over or the user exited).
                CarNavigationBridge.requestStopNavigation()
            }
        })
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                if (collectorJob == null) {
                    collectorJob = scope.launch {
                        CarNavigationBridge.state.collect { state -> onNavigationState(state) }
                    }
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                collectorJob?.cancel(); collectorJob = null
            }

            override fun onDestroy(owner: LifecycleOwner) {
                collectorJob?.cancel()
                scope.cancel()
                navigationManager.clearNavigationManagerCallback()
                runCatching { appManager.setSurfaceCallback(null) }
            }
        })
    }

    private fun onNavigationState(state: CarNavigationState) {
        if (state.active != navigationActive) {
            navigationActive = state.active
            runCatching {
                if (state.active) navigationManager.navigationStarted() else navigationManager.navigationEnded()
            }
        }
        if (state.active) {
            val estimate = travelEstimate(state)
            if (estimate != null) {
                val destinationName = state.destinationName?.takeIf { it.isNotBlank() } ?: "Destino"
                val trip = Trip.Builder()
                    .addDestination(Destination.Builder().setName(destinationName).build(), estimate)
                    .setCurrentRoad(state.currentRoadName ?: "")
                    .setLoading(false)
                    .build()
                runCatching { navigationManager.updateTrip(trip) }
            }
            val alertId = state.alertId
            if (alertId != null && alertId != lastAlertId && !state.alertTitle.isNullOrBlank()) {
                lastAlertId = alertId
                runCatching {
                    appManager.showAlert(
                        Alert.Builder(0, CarText.create(state.alertTitle!!), 8_000L)
                            .setSubtitle(CarText.create(state.alertText ?: ""))
                            .build(),
                    )
                }
            }
        }
        drawSurface()
        invalidate()
    }

    private fun travelEstimate(state: CarNavigationState): TravelEstimate? {
        val eta = state.etaMillis ?: return null
        val distanceKm = (state.remainingDistanceMeters / 1000.0).coerceAtLeast(0.0)
        return TravelEstimate.Builder(
            Distance.create(distanceKm, Distance.UNIT_KILOMETERS),
            ZonedDateTime.ofInstant(Instant.ofEpochMilli(eta), ZoneId.systemDefault()),
        ).setRemainingTimeSeconds(state.remainingDurationSeconds.toLong().coerceAtLeast(0L)).build()
    }

    override fun onGetTemplate(): Template {
        val state = CarNavigationBridge.state.value
        val builder = NavigationTemplate.Builder()
            .setActionStrip(ActionStrip.Builder().addAction(Action.BACK).build())
            .setMapActionStrip(ActionStrip.Builder().addAction(Action.PAN).build())
        if (state.active) travelEstimate(state)?.let { builder.setDestinationTravelEstimate(it) }
        return builder.build()
    }

    private fun drawSurface() {
        val container = surfaceContainer ?: return
        val surface = container.surface ?: return
        val state = CarNavigationBridge.state.value
        val canvas: Canvas = try {
            surface.lockCanvas(null)
        } catch (e: Exception) {
            runCatching { surface.lockHardwareCanvas() }.getOrNull() ?: return
        }
        try {
            renderer.draw(canvas, container.width, container.height, state, carContext.isDarkMode, container.dpi / 160f, visibleArea)
        } finally {
            runCatching { surface.unlockCanvasAndPost(canvas) }
        }
    }
}
