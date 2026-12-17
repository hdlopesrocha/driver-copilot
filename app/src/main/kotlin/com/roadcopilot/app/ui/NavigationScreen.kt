package com.roadcopilot.app.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.roadcopilot.app.AppViewModel
import com.roadcopilot.design.AttributionFooter
import com.roadcopilot.design.StatusBadge
import com.roadcopilot.design.curveCategoryLabel
import com.roadcopilot.geo.BoundingBox
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.Polyline
import com.roadcopilot.offlinemaps.NationalPackManifest
import com.roadcopilot.vehicle.ParameterId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

private const val SRC_ROUTE = "rc-route"
private const val SRC_CURVES = "rc-curves"
private const val SRC_HAZARDS = "rc-hazards"
private const val SRC_VEHICLE = "rc-vehicle"
private const val SRC_DEST = "rc-dest"
private const val DEFAULT_ONLINE_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"

private fun installOverlayLayers(style: Style) {
    val empty = FeatureCollection.fromFeatures(emptyArray<Feature>())
    if (style.getSource(SRC_ROUTE) == null) style.addSource(GeoJsonSource(SRC_ROUTE, empty))
    if (style.getSource(SRC_CURVES) == null) style.addSource(GeoJsonSource(SRC_CURVES, empty))
    if (style.getSource(SRC_HAZARDS) == null) style.addSource(GeoJsonSource(SRC_HAZARDS, empty))
    if (style.getSource(SRC_VEHICLE) == null) style.addSource(GeoJsonSource(SRC_VEHICLE, empty))
    if (style.getSource(SRC_DEST) == null) style.addSource(GeoJsonSource(SRC_DEST, empty))
    if (style.getLayer("rc-route-line") == null) {
        style.addLayer(
            LineLayer("rc-route-line", SRC_ROUTE).withProperties(
                PropertyFactory.lineColor(Expression.color(AndroidColor.parseColor("#2F8FFF"))),
                PropertyFactory.lineWidth(6f), PropertyFactory.lineCap("round"), PropertyFactory.lineJoin("round"),
            ),
        )
    }
    if (style.getLayer("rc-curve-dots") == null) {
        style.addLayer(
            CircleLayer("rc-curve-dots", SRC_CURVES).withProperties(
                PropertyFactory.circleColor(Expression.color(AndroidColor.parseColor("#FFB300"))),
                PropertyFactory.circleRadius(7f), PropertyFactory.circleStrokeWidth(2f),
                PropertyFactory.circleStrokeColor(Expression.color(AndroidColor.parseColor("#10161D"))),
            ),
        )
    }
    if (style.getLayer("rc-hazard-dots") == null) {
        style.addLayer(
            CircleLayer("rc-hazard-dots", SRC_HAZARDS).withProperties(
                PropertyFactory.circleColor(Expression.color(AndroidColor.parseColor("#FF5A5F"))),
                PropertyFactory.circleRadius(7f), PropertyFactory.circleStrokeWidth(2f),
                PropertyFactory.circleStrokeColor(Expression.color(AndroidColor.parseColor("#10161D"))),
            ),
        )
    }
    if (style.getLayer("rc-dest-dot") == null) {
        style.addLayer(
            CircleLayer("rc-dest-dot", SRC_DEST).withProperties(
                PropertyFactory.circleColor(Expression.color(AndroidColor.parseColor("#6FE7F2"))),
                PropertyFactory.circleRadius(9f), PropertyFactory.circleStrokeWidth(2f),
                PropertyFactory.circleStrokeColor(Expression.color(AndroidColor.parseColor("#10161D"))),
            ),
        )
    }
    if (style.getLayer("rc-vehicle-dot") == null) {
        style.addLayer(
            CircleLayer("rc-vehicle-dot", SRC_VEHICLE).withProperties(
                PropertyFactory.circleColor(Expression.color(AndroidColor.parseColor("#39D98A"))),
                PropertyFactory.circleRadius(10f), PropertyFactory.circleStrokeWidth(3f),
                PropertyFactory.circleStrokeColor(Expression.color(AndroidColor.parseColor("#FFFFFF"))),
            ),
        )
    }
}

private fun pointsCollection(points: List<GeoPoint>): FeatureCollection =
    if (points.isEmpty()) FeatureCollection.fromFeatures(emptyArray<Feature>())
    else FeatureCollection.fromFeatures(points.map { Feature.fromGeometry(Point.fromLngLat(it.longitude, it.latitude)) }.toTypedArray())

@Composable
fun NavigationScreen(vm: AppViewModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val navUi by vm.navUi.collectAsStateWithLifecycle()
    val searchResults by vm.searchResults.collectAsStateWithLifecycle()
    val searching by vm.searching.collectAsStateWithLifecycle()
    val speedState by vm.speedState.collectAsStateWithLifecycle()
    val samples by vm.samples.collectAsStateWithLifecycle()
    val simulation by vm.simulationActive.collectAsStateWithLifecycle()
    val intelligenceLive by vm.intelligenceLive.collectAsStateWithLifecycle()
    val offlineRegions by vm.offlineRegions.collectAsStateWithLifecycle()

    val lastKnownPoint = remember(offlineRegions) {
        runCatching { vm.container.locationProvider.lastKnownFix()?.point }.getOrNull()
    }
    val nationalRegion = remember(offlineRegions, navUi.destination, navUi.route, lastKnownPoint) {
        val packs = offlineRegions.filter {
            it.regionType == "NATIONAL" && it.downloadStatus == "COMPLETED" && it.mapDataStatus == "COMPLETED" && it.graphPath != null
        }
        if (packs.isEmpty()) return@remember null
        fun contains(region: com.roadcopilot.database.OfflineRegionEntity, point: GeoPoint?): Boolean =
            point != null && point.latitude in region.south..region.north && point.longitude in region.west..region.east
        val routeGeometry = navUi.route?.geometry.orEmpty()
        val origin = routeGeometry.firstOrNull() ?: lastKnownPoint
        val destination = navUi.destination
        val midpoint = if (routeGeometry.size >= 2) routeGeometry[routeGeometry.size / 2] else null
        fun smallestCovering(a: GeoPoint?, b: GeoPoint?): com.roadcopilot.database.OfflineRegionEntity? =
            packs.filter { contains(it, a) && (b == null || contains(it, b)) }
                .minByOrNull { (it.north - it.south) * (it.east - it.west) }
        smallestCovering(origin, destination)
            ?: smallestCovering(lastKnownPoint, null)
            ?: smallestCovering(destination, null)
            ?: smallestCovering(midpoint, null)
            ?: packs.maxByOrNull { it.lastUpdate ?: it.downloadDate ?: 0L }
    }
    val nationalDir = remember(nationalRegion?.graphPath) { nationalRegion?.graphPath?.let { File(it).parentFile } }
    val nationalManifest = remember(nationalDir?.absolutePath) {
        nationalDir?.let { dir -> runCatching { NationalPackManifest.parse(File(dir, "manifest.json").readText()) }.getOrNull() }
    }

    var query by rememberSaveable { mutableStateOf("") }
    var routeTab by rememberSaveable { mutableStateOf("ROTA") }
    var searchExpanded by rememberSaveable { mutableStateOf(true) }
    var is3D by rememberSaveable { mutableStateOf(false) }
    var compassOrientation by rememberSaveable { mutableStateOf(false) }
    var followMovement by rememberSaveable { mutableStateOf(true) }
    var compassHeading by remember { mutableStateOf<Float?>(null) }

    val hasRouteForMap = navUi.active || navUi.route != null || navUi.plannedRoutes.isNotEmpty()
    val selectedRouteForMap = navUi.route ?: navUi.plannedRoutes.getOrNull(navUi.selectedRouteIndex)
    val movementBearing = remember(navUi.vehicleBearingDegrees, navUi.progress?.progressMeters, selectedRouteForMap) {
        navUi.vehicleBearingDegrees?.takeIf { it.isFinite() }?.toFloat()
            ?: runCatching {
                if (selectedRouteForMap != null && selectedRouteForMap.geometry.size >= 2) {
                    Polyline.headingAt(selectedRouteForMap.geometry, navUi.progress?.progressMeters ?: 0.0).toFloat()
                } else null
            }.getOrNull()
            ?: 0f
    }
    LaunchedEffect(navUi.active, navUi.plannedRoutes.isNotEmpty()) {
        if (navUi.active) {
            routeTab = "NAV"
            searchExpanded = false
        } else if (navUi.plannedRoutes.isNotEmpty()) {
            routeTab = "ROTA"
            searchExpanded = false
        } else {
            routeTab = "ROTA"
            searchExpanded = true
        }
    }
    // Device compass for compass-oriented map view (only registered while that mode is selected).
    DisposableEffect(compassOrientation) {
        if (!compassOrientation) {
            compassHeading = null
            return@DisposableEffect onDispose {}
        }
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        if (sensorManager == null) return@DisposableEffect onDispose {}
        val rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val accelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val magSensor = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
        var gravity: FloatArray? = null
        var geomagnetic: FloatArray? = null
        var lastUpdate = 0L
        fun updateAzimuth(azimuthDegrees: Float) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastUpdate < 70L) return
            lastUpdate = now
            val normalized = ((azimuthDegrees % 360f) + 360f) % 360f
            val previous = compassHeading
            compassHeading = if (previous == null) normalized else {
                val delta = ((normalized - previous + 540f) % 360f) - 180f
                (previous + delta * 0.35f + 360f) % 360f
            }
        }
        fun updateFromAccelMag(accel: FloatArray, mag: FloatArray) {
            val rotationMatrix = FloatArray(9)
            val inclination = FloatArray(9)
            if (SensorManager.getRotationMatrix(rotationMatrix, inclination, accel, mag)) {
                val orientation = FloatArray(3)
                SensorManager.getOrientation(rotationMatrix, orientation)
                updateAzimuth(Math.toDegrees(orientation[0].toDouble()).toFloat())
            }
        }
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                runCatching {
                    when (event.sensor.type) {
                        Sensor.TYPE_ROTATION_VECTOR -> {
                            val rotationMatrix = FloatArray(9)
                            val orientation = FloatArray(3)
                            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                            SensorManager.getOrientation(rotationMatrix, orientation)
                            updateAzimuth(Math.toDegrees(orientation[0].toDouble()).toFloat())
                        }
                        Sensor.TYPE_ACCELEROMETER -> {
                            gravity = event.values.clone()
                            val mag = geomagnetic
                            if (mag != null) updateFromAccelMag(gravity!!, mag)
                        }
                        Sensor.TYPE_MAGNETIC_FIELD -> {
                            geomagnetic = event.values.clone()
                            val accel = gravity
                            if (accel != null) updateFromAccelMag(accel, geomagnetic!!)
                        }
                    }
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        if (rotationSensor != null) {
            sensorManager.registerListener(listener, rotationSensor, SensorManager.SENSOR_DELAY_UI)
        } else {
            accelSensor?.let { sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI) }
            magSensor?.let { sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI) }
        }
        onDispose {
            runCatching { sensorManager.unregisterListener(listener) }
        }
    }
    // Creating a MapView can fail on devices with an incompatible/incomplete MapLibre native runtime.
    // Keep that failure local to the map surface instead of taking down the whole app on tab open.
    val mapViewResult = remember { runCatching { MapView(context) } }
    val mapView = mapViewResult.getOrNull()
    var mapFailed by remember { mutableStateOf(mapView == null) }
    var mapRef by remember { mutableStateOf<MapLibreMap?>(null) }
    var styleLoaded by remember { mutableStateOf(false) }
    var mapError by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner, mapView) {
        val view = mapView
        if (view == null) {
            mapFailed = true
            return@DisposableEffect onDispose {}
        }
        val created = runCatching { view.onCreate(null) }.isSuccess
        if (!created) {
            mapFailed = true
            mapError = true
            return@DisposableEffect onDispose {}
        }
        var started = false
        val observer = LifecycleEventObserver { _, event ->
            runCatching {
                when (event) {
                    Lifecycle.Event.ON_START -> { view.onStart(); started = true }
                    Lifecycle.Event.ON_RESUME -> { if (started) view.onResume() else { view.onStart(); view.onResume(); started = true } }
                    Lifecycle.Event.ON_PAUSE -> view.onPause()
                    Lifecycle.Event.ON_STOP -> view.onStop()
                    Lifecycle.Event.ON_DESTROY -> view.onDestroy()
                    else -> {}
                }
            }.onFailure { mapError = true }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        runCatching {
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                view.onStart(); started = true
                if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) view.onResume()
            }
        }.onFailure { mapError = true }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching { view.onStop(); view.onDestroy() }
        }
    }

    LaunchedEffect(Unit, mapView, mapFailed) {
        val view = mapView
        if (view == null || mapFailed) return@LaunchedEffect
        runCatching {
            view.getMapAsync { map ->
                runCatching {
                    mapRef = map
                    map.setMinZoomPreference(3.0); map.setMaxZoomPreference(19.0)
                    runCatching { map.uiSettings.isAttributionEnabled = true; map.uiSettings.isCompassEnabled = true }
                    map.addOnMapLongClickListener { latLng ->
                        if (!vm.navUi.value.active) vm.planRouteToCurrentMapCenter(GeoPoint(latLng.latitude, latLng.longitude), "Ponto no mapa")
                        true
                    }
                    val last = runCatching { vm.container.locationProvider.lastKnownFix()?.point }.getOrNull()
                    if (last != null) {
                        runCatching { map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(last.latitude, last.longitude), 13.0)) }
                    }
                }.onFailure { mapError = true; mapRef = null }
            }
        }.onFailure { mapFailed = true; mapError = true }
    }

    val onlineStyleUrl = settings.mapStyleUrl.ifBlank { DEFAULT_ONLINE_STYLE_URL }
    val useLocalBasemap = nationalManifest != null && nationalDir != null &&
        (settings.mapStyleUrl.isBlank() || settings.mapStyleUrl == DEFAULT_ONLINE_STYLE_URL)
    LaunchedEffect(mapRef, onlineStyleUrl, useLocalBasemap, nationalDir?.absolutePath, nationalManifest?.version) {
        val map = mapRef ?: return@LaunchedEffect
        styleLoaded = false; mapError = false
        if (useLocalBasemap && nationalDir != null && nationalManifest != null) {
            val prepared = withContext(Dispatchers.IO) {
                runCatching { File(nationalDir, nationalManifest.basemapStyle).readText() }
            }
            prepared.onSuccess { styleText ->
                runCatching {
                    map.setStyle(Style.Builder().fromJson(styleText)) { style ->
                        runCatching { installOverlayLayers(style) }.onFailure { mapError = true }
                        styleLoaded = true
                    }
                }.onFailure { mapError = true }
            }.onFailure { mapError = true }
        } else {
            runCatching {
                map.setStyle(Style.Builder().fromUri(onlineStyleUrl)) { style ->
                    runCatching { installOverlayLayers(style) }.onFailure { mapError = true }
                    styleLoaded = true
                }
            }.onFailure { mapError = true }
        }
    }

    var localFocusVersion by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(styleLoaded, useLocalBasemap, nationalManifest?.version, nationalDir?.absolutePath) {
        if (!styleLoaded || !useLocalBasemap || nationalManifest == null) return@LaunchedEffect
        val focusKey = "${nationalDir?.absolutePath}:${nationalManifest.version}"
        if (localFocusVersion == focusKey) return@LaunchedEffect
        localFocusVersion = focusKey
        val map = mapRef ?: return@LaunchedEffect
        val last = runCatching { vm.container.locationProvider.lastKnownFix()?.point }.getOrNull()
        val hasRoute = navUi.route != null || navUi.plannedRoutes.isNotEmpty()
        val lastInsidePack = last != null && nationalManifest.bounds.contains(last)
        if ((last == null || !lastInsidePack) && !hasRoute) {
            val box = nationalManifest.focus ?: nationalManifest.bounds
            runCatching { map.moveCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(box.north, box.east, box.south, box.west), 40)) }
        }
    }

    // Overlay sources update.
    LaunchedEffect(styleLoaded, navUi.route, navUi.plannedRoutes, navUi.analysis, navUi.progress?.progressMeters, navUi.destination, settings.showCurveDebugOverlay) {
        if (!styleLoaded) return@LaunchedEffect
        val style = runCatching { mapRef?.style }.getOrNull() ?: return@LaunchedEffect
        runCatching {
            val route = navUi.route ?: navUi.plannedRoutes.getOrNull(navUi.selectedRouteIndex)
            val routeSource = style.getSourceAs<GeoJsonSource>(SRC_ROUTE)
            if (route != null && route.geometry.size >= 2) {
                val line = LineString.fromLngLats(route.geometry.map { Point.fromLngLat(it.longitude, it.latitude) })
                routeSource?.setGeoJson(FeatureCollection.fromFeatures(arrayOf(Feature.fromGeometry(line))))
            } else routeSource?.setGeoJson(FeatureCollection.fromFeatures(emptyArray<Feature>()))
            val analysis = navUi.analysis
            if (settings.showCurveDebugOverlay && analysis != null) {
                style.getSourceAs<GeoJsonSource>(SRC_CURVES)?.setGeoJson(pointsCollection(analysis.curves.map { it.curve.start }))
                style.getSourceAs<GeoJsonSource>(SRC_HAZARDS)?.setGeoJson(pointsCollection(analysis.hazards.map { it.location }))
            } else {
                style.getSourceAs<GeoJsonSource>(SRC_CURVES)?.setGeoJson(FeatureCollection.fromFeatures(emptyArray<Feature>()))
                style.getSourceAs<GeoJsonSource>(SRC_HAZARDS)?.setGeoJson(FeatureCollection.fromFeatures(emptyArray<Feature>()))
            }
            val dest = navUi.destination ?: route?.geometry?.lastOrNull()
            style.getSourceAs<GeoJsonSource>(SRC_DEST)?.setGeoJson(if (dest != null) pointsCollection(listOf(dest)) else FeatureCollection.fromFeatures(emptyArray<Feature>()))
            val activeRoute = if (navUi.active) route else null
            val vehicle = activeRoute?.let { Polyline.pointAt(it.geometry, navUi.progress?.progressMeters ?: 0.0) }
            style.getSourceAs<GeoJsonSource>(SRC_VEHICLE)?.setGeoJson(if (vehicle != null) pointsCollection(listOf(vehicle)) else FeatureCollection.fromFeatures(emptyArray<Feature>()))
        }
    }

    // Full-route tab: fit the complete planned/active trail in the map view.
    LaunchedEffect(mapRef, styleLoaded, routeTab, navUi.route, navUi.plannedRoutes, navUi.selectedRouteIndex, navUi.currentRouteId) {
        if (routeTab != "ROTA") return@LaunchedEffect
        val map = mapRef ?: return@LaunchedEffect
        val route = navUi.route ?: navUi.plannedRoutes.getOrNull(navUi.selectedRouteIndex) ?: return@LaunchedEffect
        if (route.geometry.size < 2) return@LaunchedEffect
        runCatching {
            val box = BoundingBox.of(route.geometry).expand(150.0)
            val bounds = LatLngBounds.from(box.north, box.east, box.south, box.west)
            map.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds, 70), 500)
        }
    }
    // Close navigation view: follow the vehicle, orient by compass or movement, 2D/3D tilt.
    LaunchedEffect(
        mapRef, styleLoaded, routeTab, navUi.active, navUi.selectedRouteIndex, selectedRouteForMap,
        navUi.progress?.progressMeters, navUi.vehicleBearingDegrees, is3D, compassOrientation, followMovement, compassHeading,
    ) {
        if (routeTab != "NAV") return@LaunchedEffect
        val map = mapRef ?: return@LaunchedEffect
        val route = selectedRouteForMap ?: return@LaunchedEffect
        if (route.geometry.size < 2) return@LaunchedEffect
        val progressMeters = if (navUi.active) (navUi.progress?.progressMeters ?: 0.0) else 0.0
        val target = runCatching { Polyline.pointAt(route.geometry, progressMeters) }.getOrNull()
            ?: route.geometry.firstOrNull() ?: return@LaunchedEffect
        val bearing = when {
            compassOrientation -> compassHeading ?: movementBearing
            followMovement -> movementBearing
            else -> 0f
        }
        val tilt = if (is3D) 50f else 0f
        val zoom = if (navUi.active) { if (is3D) 16.8 else 17.4 } else 15.5
        runCatching {
            val position = CameraPosition.Builder()
                .target(LatLng(target.latitude, target.longitude))
                .zoom(zoom)
                .tilt(tilt.toDouble())
                .bearing(bearing.toDouble())
                .build()
            map.moveCamera(CameraUpdateFactory.newCameraPosition(position))
        }
    }

    val hasLocation = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    Box(modifier = modifier.fillMaxSize()) {
        if (mapView != null && !mapFailed) {
            AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
        } else {
            Box(
                modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "O mapa não está disponível neste dispositivo. A pesquisa e o cálculo de rotas continuam disponíveis.",
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(24.dp),
                )
            }
        }
        Column(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(10.dp).widthIn(max = 560.dp)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.93f), RoundedCornerShape(16.dp))
                    .padding(12.dp).heightIn(max = 450.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!styleLoaded) {
                    Text(if (mapError) "Não foi possível carregar o estilo do mapa. A navegação e a análise continuam a funcionar." else "A carregar o mapa base… (sem Internet os tiles podem não carregar; a análise da rota continua disponível)", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (hasRouteForMap) {
                    TabRow(selectedTabIndex = if (routeTab == "NAV") 0 else 1, modifier = Modifier.fillMaxWidth()) {
                        Tab(selected = routeTab == "NAV", onClick = { routeTab = "NAV" }, text = { Text("Navegação") })
                        Tab(selected = routeTab == "ROTA", onClick = { routeTab = "ROTA" }, text = { Text("Rota completa") })
                    }
                }
                if (settings.rallyMode) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        StatusBadge("RALLY MODE", Color(0xFFB300))
                        Text(
                            if (useLocalBasemap) "Caminhos de terra preferidos · mapa: ${nationalRegion?.name ?: "offline"}"
                            else "Caminhos de terra preferidos · requer mapas offline com trilhos",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Text("Rally mode escolhe caminhos de terra sempre que possível; confirme sempre as condições, a transitabilidade e a legalidade dos trilhos.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!navUi.active) {
                    val showSearchBar = navUi.plannedRoutes.isEmpty() || searchExpanded
                    if (showSearchBar) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("Pesquisar destino") }, modifier = Modifier.weight(1f), singleLine = true)
                            Button(onClick = { vm.search(query) }, enabled = query.isNotBlank() && !searching) { Text(if (searching) "…" else "Procurar") }
                        }
                        if (searchResults.isNotEmpty()) {
                            searchResults.forEach { place ->
                                TextButton(onClick = { searchExpanded = false; vm.planRoute(place) }) { Text(place.displayName.take(110), style = MaterialTheme.typography.bodyLarge) }
                            }
                        }
                        Text("Toque longamente no mapa para escolher um destino, ou pesquise acima. © OpenStreetMap contributors.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Destino: ${navUi.destinationName ?: "escolhido"}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            TextButton(onClick = { searchExpanded = true }) { Text("Novo destino") }
                        }
                    }
                    if (!hasLocation && !(settings.developerMode && settings.simulationEnabled)) {
                        Button(onClick = { permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }) { Text("Conceder permissão de localização") }
                    }
                    if (navUi.planning) Text("A calcular a rota…", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
                    navUi.error?.let { error ->
                        Text(error, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { vm.nav.clearError() }) { Text("Fechar") }
                    }
                    val planned = navUi.plannedRoutes
                    if (planned.isNotEmpty()) {
                        val ranking = navUi.routeRanking
                        val recommendedIndex = ranking?.recommendedRouteId?.removePrefix("plan-")?.toIntOrNull()
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            planned.forEachIndexed { i, r ->
                                FilterChip(selected = navUi.selectedRouteIndex == i, onClick = { vm.selectRoute(i) }, label = { Text("Rota ${i + 1}${if (i == recommendedIndex) " ★" else ""} · ${formatDistance(r.distanceMeters)} · ${formatDuration(r.durationSeconds)}") })
                            }
                        }
                        val selected = planned.getOrNull(navUi.selectedRouteIndex)
                        if (selected != null) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                StatusBadge(if (navUi.offlineRouteUsed) "Rota offline (grafo local)" else "Rota online (${selected.providerId})", if (navUi.offlineRouteUsed) Color(0xFF39D98A) else MaterialTheme.colorScheme.primary)
                                StatusBadge("${selected.steps.size} manobras", MaterialTheme.colorScheme.primary)
                                if (selected.rallyMode) StatusBadge("Rally: caminhos de terra", Color(0xFFB300))
                            }
                            if (ranking != null) {
                                val selectedScore = ranking.ranked.firstOrNull { it.routeId == "plan-${navUi.selectedRouteIndex}" }
                                val recommended = ranking.ranked.firstOrNull()
                                if (recommended != null) {
                                    StatusBadge("Rota recomendada pela análise: ${recommended.label} ★", Color(0xFF39D98A))
                                    Text(ranking.explanationPt, style = MaterialTheme.typography.bodyLarge)
                                    selectedScore?.let { sc ->
                                        val b = sc.breakdown
                                        Text(
                                            "Rota ${navUi.selectedRouteIndex + 1}: segurança ${(b.safety * 100).roundToInt()}% · conforto ${(b.comfort * 100).roundToInt()}% · eficiência ${(b.efficiency * 100).roundToInt()}% · tempo ${(b.time * 100).roundToInt()}% · dados ${(b.dataConfidence * 100).roundToInt()}% · ambiente ${(b.environmentalFit * 100).roundToInt()}%",
                                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        if (sc.badgesPt.isNotEmpty()) Text("Destaques: ${sc.badgesPt.joinToString(" · ")}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                                        if (sc.warningsPt.isNotEmpty()) Text("Avisos: ${sc.warningsPt.joinToString(" ")}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Text(ranking.advisoryDisclaimerPt, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { vm.startNavigation() }, enabled = !navUi.analyzing) { Text(if (navUi.analyzing) "A analisar a estrada…" else "Iniciar navegação") }
                                OutlinedButton(onClick = { vm.planRouteToCurrentMapCenter(GeoPoint(38.7223, -9.1393), "Lisboa (centro)") }) { Text("Exemplo: Lisboa") }
                            }
                            Text("Ao iniciar, a aplicação analisa a geometria da estrada, classifica cada curva, identifica perigos e prepara os anúncios de voz. A rota fica guardada com um instantâneo offline.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    navUi.notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
                } else {
                    val snapshot = navUi.snapshot
                    val progress = navUi.progress
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        StatusBadge(if (navUi.simulation) "SIMULAÇÃO" else if (navUi.offlineMode) "OFFLINE" else "NAVEGAÇÃO", if (navUi.simulation) Color(0xFFB300) else MaterialTheme.colorScheme.primary)
                        Text(navUi.destinationName ?: "Destino", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        progress?.nextManeuver?.let { m -> (progress.distanceToNextManeuverMeters?.let { formatDistance(it) + " · " } ?: "") + m.instruction } ?: "Siga em frente",
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    if (progress?.gpsLost == true) Text("Sinal GPS perdido — posição estimada ao longo da rota.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
                    if (progress?.status == com.roadcopilot.navigation.MatchStatus.OFF_ROUTE) Text("Fora da rota — a recalcular…", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${formatNumber(speedState.activeSpeedKmh, 0)} km/h", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        navUi.analysis?.let { a -> progress?.let { p -> a.speedLimitAt(p.progressMeters) } }?.let { Text("Limite $it", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary) }
                        Text(speedState.activeSource.name.lowercase().replace("none", "sem fonte"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val curve = snapshot.nextCurve
                    Text(
                        curve?.let { "Próxima curva: ${curveCategoryLabel(it.category).lowercase()} à ${if (it.direction == com.roadcopilot.curve.CurveDirection.RIGHT) "direita" else "esquerda"} em ${if (it.insideCurve) "agora" else formatDistance(it.distanceToEntryMeters)} · raio ${formatNumber(it.minRadiusMeters, 0)} m" } ?: "Sem curvas próximas",
                        style = MaterialTheme.typography.bodyLarge, color = Color(0xFFFFB300),
                    )
                    snapshot.nextHazard?.let { h ->
                        Text("Próximo perigo: ${h.type.name.replace('_', ' ').lowercase()} em ${formatDistance(h.distanceMeters)} (${if (h.explicitlyMapped) "mapeado no OSM" else "inferido"})", style = MaterialTheme.typography.bodyLarge, color = Color(0xFFFF7A7A))
                    }
                    snapshot.lastAnnouncementText?.let { Text("🔊 $it", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary) }
                    val live = intelligenceLive
                    if (live.active && live.confidence != null) {
                        val conf = live.confidence!!
                        val confColor = when (conf.level) {
                            com.roadcopilot.intelligence.ConfidenceLevel.HIGH -> Color(0xFF39D98A)
                            com.roadcopilot.intelligence.ConfidenceLevel.MEDIUM -> Color(0xFFFFB300)
                            else -> Color(0xFFFF5A5F)
                        }
                        StatusBadge("Confiança dos dados ${(conf.overall * 100).roundToInt()}% (${conf.level.name.lowercase()})", confColor)
                        live.context?.let { ctx -> Text(ctx.summaryPt, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary) }
                        live.lookAhead?.primary?.let { primary ->
                            if (primary.curveCount > 0 || primary.recommendations.isNotEmpty()) {
                                val firstAdvice = primary.recommendations.firstOrNull()?.textPt
                                Text(
                                    "Previsão (${formatDistance(primary.horizonMeters)}): ${primary.curveCount} curva(s), cenário ${primary.scenarioType.name.lowercase().replace('_', ' ')}" +
                                        (if (primary.minSpeedLimitKph != null) " · limite legal ${formatNumber(primary.minSpeedLimitKph, 0)} km/h" else "") +
                                        (firstAdvice?.let { " — $it" } ?: ""),
                                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        live.environmental?.hazards?.takeIf { it.isNotEmpty() }?.let { hazards ->
                            Text(
                                "Riscos ambientais: " + hazards.take(2).joinToString("; ") { "${it.titlePt} (${it.status.name.lowercase()}, ${it.severity.lowercase()}, confiança ${(it.confidence * 100).roundToInt()}%)" },
                                style = MaterialTheme.typography.bodyMedium, color = Color(0xFFFFB300),
                            )
                        }
                        live.memorySuggestions.firstOrNull()?.let { s -> Text(s.textPt, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        live.weatherFreshness.takeIf { it != com.roadcopilot.intelligence.WeatherFreshness.FRESH }?.let { freshness ->
                            Text(
                                if (freshness == com.roadcopilot.intelligence.WeatherFreshness.STALE) "Meteorologia em cache/desatualizada; confiança reduzida." else "Sem meteorologia atual; análise geométrica e de infraestrutura ativa.",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    InfoRow("Restante", "${formatDistance(progress?.distanceRemainingMeters)} · ${formatDuration(navUi.route?.let { r -> progress?.let { p -> r.durationSeconds * (p.distanceRemainingMeters / r.distanceMeters.coerceAtLeast(1.0)) } })} · ETA ${navUi.route?.let { r -> progress?.let { p -> formatClock(System.currentTimeMillis() + ((r.durationSeconds * (p.distanceRemainingMeters / r.distanceMeters.coerceAtLeast(1.0))) * 1000).toLong()) } } ?: "—"}")
                    InfoRow("Perfil", navUi.profileName)
                    navUi.notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { vm.stopNavigation() }) { Text("Terminar navegação") }
                        OutlinedButton(onClick = { vm.nav.stopNavigation() }) { Text("Parar (mesmo)") }
                    }
                    snapshot.lastAnnouncementText?.let { } // keep compiler happy about smart casts
                }
                // Developer simulation panel.
                if (settings.developerMode && (settings.simulationEnabled || settings.mockObdEnabled)) {
                    Text("Painel de programador — simulação", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    if (simulation || settings.mockObdEnabled) {
                        StatusBadge("DADOS SIMULADOS — não provêm de um veículo real", Color(0xFFB300))
                    }
                    if (settings.simulationEnabled) {
                        Text("Velocidade simulada: ${formatNumber(settings.simulatedSpeedKmh, 0)} km/h${if (navUi.active) " (ativa)" else ""}", style = MaterialTheme.typography.bodyLarge)
                        Slider(value = settings.simulatedSpeedKmh.toFloat(), onValueChange = { vm.updateSimulatedSpeed(it.toDouble()) }, valueRange = 0f..150f)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Switch(checked = settings.simulationGpsDropout, onCheckedChange = { v -> vm.updateSettings { it.copy(simulationGpsDropout = v) } })
                            Text("Simular perda de GPS", style = MaterialTheme.typography.bodyLarge)
                        }
                        if (!navUi.active) Text("A simulação percorre a rota planeada quando inicia a navegação. Sem rota planeada, escolha um destino acima.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        InfoRow("Amostras recebidas", "${samples.size} · RPM ${samples[ParameterId.ENGINE_RPM]?.value?.let { formatNumber(it, 0) } ?: "—"} · carga ${samples[ParameterId.ENGINE_LOAD]?.value?.let { formatNumber(it, 0) } ?: "—"} %")
                    }
                }
            }
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (hasRouteForMap) {
                    Row(
                        modifier = Modifier.align(Alignment.BottomStart).padding(10.dp)
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.92f), RoundedCornerShape(16.dp))
                            .padding(horizontal = 6.dp, vertical = 4.dp).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilterChip(selected = !is3D, onClick = { is3D = false }, label = { Text("2D") })
                        FilterChip(selected = is3D, onClick = { is3D = true }, label = { Text("3D") })
                        FilterChip(
                            selected = compassOrientation,
                            onClick = {
                                compassOrientation = !compassOrientation
                                if (compassOrientation) followMovement = false
                            },
                            label = { Text("Bússola") },
                        )
                        FilterChip(
                            selected = followMovement,
                            onClick = {
                                followMovement = !followMovement
                                if (followMovement) compassOrientation = false
                            },
                            label = { Text("Movimento") },
                        )
                    }
                }
            }
            AttributionFooter(
                if (useLocalBasemap) "© OpenStreetMap contributors · Dados ODbL 1.0 · Mapa base offline: ${nationalRegion?.name ?: "pacote nacional"} (Natural Earth + OSM)"
                else "© OpenStreetMap contributors · Dados ODbL 1.0 · Mapa: MapLibre" + if (styleLoaded) "" else " (base indisponível)",
            )
        }
    }
}
