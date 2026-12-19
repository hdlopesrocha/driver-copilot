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
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.IntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.roadcopilot.app.AppViewModel
import com.roadcopilot.app.navigation.NavigationUiState
import com.roadcopilot.design.SectionCard
import com.roadcopilot.design.StatusBadge
import com.roadcopilot.design.curveCategoryLabel
import com.roadcopilot.geo.BoundingBox
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.LocationFix
import com.roadcopilot.geo.Polyline
import com.roadcopilot.offlinemaps.NationalPackManifest
import com.roadcopilot.routing.RoutePlanOptions
import com.roadcopilot.routing.RoutePlanPolicy
import com.roadcopilot.routing.RouteStrategy
import com.roadcopilot.routing.RoutingProfile
import com.roadcopilot.settings.AppSettings
import com.roadcopilot.settings.MapOverlayElements
import com.roadcopilot.vehicle.ParameterId
import com.roadcopilot.vehicle.VehicleConfig
import com.roadcopilot.vehicle.VehicleType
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
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import java.io.File
import kotlin.math.roundToInt

private const val SRC_ROUTE = "rc-route"
private const val SRC_CURVES = "rc-curves"
private const val SRC_HAZARDS = "rc-hazards"
private const val SRC_VEHICLE = "rc-vehicle"
private const val SRC_DEST = "rc-dest"
private const val DEFAULT_ONLINE_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"

private val Amber = Color(0xFFFFB300)
private val Danger = Color(0xFFFF5A5F)
private val Success = Color(0xFF39D98A)

/** Camera orientation/tilt preferences shared between the map and route screens. */
data class MapCameraPreferences(
    val is3D: Boolean = false,
    val compassOrientation: Boolean = false,
    val followMovement: Boolean = true,
)

/** Orientation/follow behaviour for the Conduzir and HUD live maps. */
enum class LiveMapMode(val label: String) {
    GPS_HEADING_UP("GPS"),
    GPS_NORTH_UP("Norte"),
    FREE("Livre"),
}

private enum class MapDisplayMode { MAP, ROUTE_OVERVIEW, DRIVE, PEDESTRIAN }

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
    listOf("car", "van", "truck", "motorcycle", "bicycle", "ebike", "escooter", "pedestrian").forEach { kind ->
        runCatching { style.addImage("rc-vehicle-$kind", createVehicleMarkerBitmap(kind)) }
            .onFailure { Log.e("RoadCopilot", "Falha ao adicionar ícone de veículo $kind", it) }
    }
    if (style.getLayer("rc-vehicle-symbol") == null) {
        style.addLayer(
            SymbolLayer("rc-vehicle-symbol", SRC_VEHICLE).withProperties(
                PropertyFactory.iconImage("rc-vehicle-car"),
                PropertyFactory.iconRotationAlignment("viewport"),
                PropertyFactory.iconPitchAlignment("viewport"),
                PropertyFactory.iconSize(0.85f),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
                PropertyFactory.iconKeepUpright(true),
                PropertyFactory.iconAnchor("center"),
                PropertyFactory.visibility("none"),
            ),
        )
    }
}

private fun pointsCollection(points: List<GeoPoint>): FeatureCollection =
    if (points.isEmpty()) FeatureCollection.fromFeatures(emptyArray<Feature>())
    else FeatureCollection.fromFeatures(points.map { Feature.fromGeometry(Point.fromLngLat(it.longitude, it.latitude)) }.toTypedArray())

@Composable
fun MapScreen(
    vm: AppViewModel,
    modifier: Modifier = Modifier,
    cameraPreferences: MapCameraPreferences,
    onCameraPreferencesChange: (MapCameraPreferences) -> Unit,
    onOpenMenu: () -> Unit,
    onOpenRouteOverview: () -> Unit,
) {
    NavigationMapHost(
        vm = vm,
        modifier = modifier,
        displayMode = MapDisplayMode.MAP,
        cameraPreferences = cameraPreferences,
        onCameraPreferencesChange = onCameraPreferencesChange,
        onOpenMenu = onOpenMenu,
        onOpenRouteOverview = onOpenRouteOverview,
        onOpenMap = {},
    )
}

@Composable
fun RouteOverviewScreen(
    vm: AppViewModel,
    modifier: Modifier = Modifier,
    onOpenMap: () -> Unit,
) {
    NavigationMapHost(
        vm = vm,
        modifier = modifier,
        displayMode = MapDisplayMode.ROUTE_OVERVIEW,
        cameraPreferences = MapCameraPreferences(),
        onCameraPreferencesChange = {},
        onOpenMenu = {},
        onOpenRouteOverview = {},
        onOpenMap = onOpenMap,
    )
}

@Composable
fun DriveScreen(
    vm: AppViewModel,
    modifier: Modifier = Modifier,
    liveMapMode: LiveMapMode = LiveMapMode.GPS_HEADING_UP,
    onLiveMapModeChange: (LiveMapMode) -> Unit = {},
    onOpenMenu: () -> Unit,
    onOpenRouteOverview: () -> Unit,
    onStartNavigation: () -> Unit,
) {
    NavigationMapHost(
        vm = vm,
        modifier = modifier,
        displayMode = MapDisplayMode.DRIVE,
        cameraPreferences = MapCameraPreferences(is3D = true, compassOrientation = false, followMovement = true),
        onCameraPreferencesChange = {},
        liveMapMode = liveMapMode,
        onLiveMapModeChange = onLiveMapModeChange,
        onOpenMenu = onOpenMenu,
        onOpenRouteOverview = onOpenRouteOverview,
        onOpenMap = {},
        onStartNavigation = onStartNavigation,
    )
}

@Composable
fun PedestrianScreen(
    vm: AppViewModel,
    modifier: Modifier = Modifier,
    onOpenMenu: () -> Unit,
    onOpenRouteOverview: () -> Unit,
    onStartNavigation: () -> Unit,
) {
    NavigationMapHost(
        vm = vm,
        modifier = modifier,
        displayMode = MapDisplayMode.PEDESTRIAN,
        cameraPreferences = MapCameraPreferences(is3D = false, compassOrientation = false, followMovement = true),
        onCameraPreferencesChange = {},
        onOpenMenu = onOpenMenu,
        onOpenRouteOverview = onOpenRouteOverview,
        onOpenMap = {},
        onStartNavigation = onStartNavigation,
    )
}

@Composable
private fun MapCanvas(mapView: MapView?, mapFailed: Boolean, modifier: Modifier = Modifier) {
    if (mapView != null && !mapFailed) {
        AndroidView(factory = { mapView }, modifier = modifier)
    } else {
        Box(
            modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "O mapa não está disponível neste dispositivo. A pesquisa e o cálculo de rotas continuam disponíveis.",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(24.dp),
            )
        }
    }
}

@Composable
private fun MapHudSurface(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 2.dp,
        content = content,
    )
}

@Composable
private fun MapHudChip(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurface) {
    MapHudSurface(modifier) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = color,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun MapMetricTile(label: String, value: String, modifier: Modifier = Modifier, accent: Color? = null) {
    MapHudSurface(modifier) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            Text(
                value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = accent ?: MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun HudToggle(label: String, selected: Boolean, onClick: () -> Unit) {
    val background = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
    val foreground = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = foreground)
    }
}

@Composable
private fun MapAttribution(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.80f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun NavigationMapHost(
    vm: AppViewModel,
    modifier: Modifier,
    displayMode: MapDisplayMode,
    cameraPreferences: MapCameraPreferences,
    onCameraPreferencesChange: (MapCameraPreferences) -> Unit,
    liveMapMode: LiveMapMode = LiveMapMode.GPS_HEADING_UP,
    onLiveMapModeChange: (LiveMapMode) -> Unit = {},
    onOpenMenu: () -> Unit,
    onOpenRouteOverview: () -> Unit,
    onOpenMap: () -> Unit,
    onStartNavigation: () -> Unit = {},
) {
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
    val vehicles by vm.vehicles.collectAsStateWithLifecycle()
    val allVehicleProfiles by vm.allVehicleProfiles.collectAsStateWithLifecycle()
    val activeVehicleType = remember(settings.activeVehicleId, allVehicleProfiles) {
        val profile = allVehicleProfiles.firstOrNull { it.vehicleId == settings.activeVehicleId }
        profile?.let { p ->
            runCatching { VehicleType.valueOf(p.vehicleType) }.getOrNull()
        } ?: VehicleType.CAR
    }
    var driveFix by remember { mutableStateOf<LocationFix?>(null) }
    var liveSpeedKmh by remember { mutableStateOf<Double?>(null) }
    var previousDriveFix by remember { mutableStateOf<LocationFix?>(null) }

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
    var searchExpanded by rememberSaveable { mutableStateOf(true) }
    var compassHeading by remember { mutableStateOf<Float?>(null) }
    val overlayKeys = remember(settings.mapOverlayElements) { MapOverlayElements.parse(settings.mapOverlayElements) }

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
    LaunchedEffect(navUi.active, navUi.planning, navUi.plannedRoutes.isEmpty(), navUi.route == null) {
        searchExpanded = when {
            navUi.active -> false
            navUi.plannedRoutes.isEmpty() && navUi.route == null && !navUi.planning -> true
            else -> searchExpanded
        }
    }

    // In "Conduzir"/"Pedestre" mode without active navigation, follow the live GPS position.
    LaunchedEffect(displayMode, navUi.active, settings.developerMode, settings.simulationEnabled) {
        if ((displayMode != MapDisplayMode.DRIVE && displayMode != MapDisplayMode.PEDESTRIAN) || navUi.active) return@LaunchedEffect
        if (settings.developerMode && settings.simulationEnabled) return@LaunchedEffect
        fun speedFromFix(fix: LocationFix, previous: LocationFix?): Double? {
            val reported = fix.speedMps?.takeIf { it.isFinite() && it >= 0.0 }?.times(3.6)?.takeIf { it <= 300.0 }
            val derived = previous?.let { prev ->
                val dt = (fix.timestampMillis - prev.timestampMillis) / 1000.0
                if (dt in 0.2..10.0) {
                    (com.roadcopilot.geo.GeoMath.haversineMeters(prev.point, fix.point) / dt * 3.6)
                        .takeIf { it.isFinite() && it <= 300.0 }
                } else null
            }
            return reported ?: derived
        }
        runCatching { vm.container.locationProvider.lastKnownFix() }.getOrNull()?.let { fix ->
            driveFix = fix
            previousDriveFix = fix
            liveSpeedKmh = speedFromFix(fix, null)
        }
        val hasPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (hasPermission) {
            runCatching {
                vm.container.locationProvider.locationUpdates(1_000L, 0f).collect { fix ->
                    liveSpeedKmh = speedFromFix(fix, previousDriveFix)
                    previousDriveFix = fix
                    driveFix = fix
                }
            }
        }
    }

    // Device compass for compass-oriented map view (only registered while that mode is selected).
    DisposableEffect(displayMode, cameraPreferences.compassOrientation) {
        if (displayMode != MapDisplayMode.MAP || !cameraPreferences.compassOrientation) {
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
    val mapMoveTick = remember { mutableIntStateOf(0) }
    val latestDisplayMode = rememberUpdatedState(displayMode)
    val latestLiveMapMode = rememberUpdatedState(liveMapMode)
    val latestOnLiveMapModeChange = rememberUpdatedState(onLiveMapModeChange)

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
                    runCatching {
                        map.uiSettings.isAttributionEnabled = true
                        map.uiSettings.isCompassEnabled = true
                        map.uiSettings.isScrollGesturesEnabled = true
                        map.uiSettings.isZoomGesturesEnabled = true
                        map.uiSettings.isRotateGesturesEnabled = true
                        map.uiSettings.isTiltGesturesEnabled = true
                        map.uiSettings.isDoubleTapGesturesEnabled = true
                        map.uiSettings.isQuickZoomGesturesEnabled = true
                    }
                    // Touching the map in Conduzir unlocks it to free navigation; GPS/Norte buttons re-lock.
                    map.addOnCameraMoveStartedListener { reason ->
                        if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE &&
                            latestDisplayMode.value == MapDisplayMode.DRIVE &&
                            latestLiveMapMode.value != LiveMapMode.FREE
                        ) {
                            latestOnLiveMapModeChange.value(LiveMapMode.FREE)
                        }
                    }
                    map.addOnCameraMoveListener { mapMoveTick.intValue++ }
                    map.addOnCameraIdleListener { mapMoveTick.intValue++ }
                    map.addOnMapLongClickListener { latLng ->
                        if (!vm.navUi.value.active) {
                            when (displayMode) {
                                MapDisplayMode.PEDESTRIAN -> {
                                    vm.planPedestrianRouteToPoint(GeoPoint(latLng.latitude, latLng.longitude), "Ponto no mapa")
                                    searchExpanded = false
                                }
                                MapDisplayMode.MAP -> {
                                    vm.planRouteToCurrentMapCenter(GeoPoint(latLng.latitude, latLng.longitude), "Ponto no mapa")
                                    searchExpanded = false
                                    vm.clearSearch()
                                    onOpenRouteOverview()
                                }
                                else -> {}
                            }
                        }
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
                        runCatching { installOverlayLayers(style) }
                            .onFailure { mapError = true; Log.e("RoadCopilot", "Falha ao instalar camadas do mapa", it) }
                        styleLoaded = true
                    }
                }.onFailure { mapError = true }
            }.onFailure { mapError = true }
        } else {
            runCatching {
                map.setStyle(Style.Builder().fromUri(onlineStyleUrl)) { style ->
                    runCatching { installOverlayLayers(style) }
                        .onFailure { mapError = true; Log.e("RoadCopilot", "Falha ao instalar camadas do mapa", it) }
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
    LaunchedEffect(
        styleLoaded, displayMode, navUi.route, navUi.plannedRoutes, navUi.analysis,
        navUi.progress?.progressMeters, navUi.destination, settings.showCurveDebugOverlay,
        driveFix, navUi.vehicleBearingDegrees, navUi.gpsPosition, navUi.gpsBearingDegrees, movementBearing,
    ) {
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
            val vehiclePoint = when {
                navUi.active -> navUi.gpsPosition
                    ?: activeRoute?.let { Polyline.pointAt(it.geometry, navUi.progress?.progressMeters ?: 0.0) }
                    ?: driveFix?.point ?: lastKnownPoint
                displayMode == MapDisplayMode.DRIVE || displayMode == MapDisplayMode.PEDESTRIAN -> driveFix?.point ?: lastKnownPoint
                else -> null
            }
            val vehicleBearing = when {
                navUi.active -> navUi.vehicleBearingDegrees?.takeIf { it.isFinite() } ?: movementBearing.toDouble()
                displayMode == MapDisplayMode.DRIVE || displayMode == MapDisplayMode.PEDESTRIAN -> driveFix?.bearingDegrees?.takeIf { it.isFinite() } ?: 0.0
                else -> movementBearing.toDouble()
            }
            val vehicleFeature = vehiclePoint?.let { point ->
                Feature.fromGeometry(Point.fromLngLat(point.longitude, point.latitude)).apply {
                    addNumberProperty("bearing", vehicleBearing)
                }
            }
            val vehicleSource = style.getSourceAs<GeoJsonSource>(SRC_VEHICLE)
            vehicleSource?.setGeoJson(
                if (vehicleFeature != null) FeatureCollection.fromFeatures(arrayOf(vehicleFeature))
                else FeatureCollection.fromFeatures(emptyArray<Feature>()),
            )
            val isLiveFollowMode = displayMode == MapDisplayMode.DRIVE || displayMode == MapDisplayMode.PEDESTRIAN
            // Drive/Pedestrian render the centered vehicle/pedestrian marker in Compose HUD.
            style.getLayerAs<SymbolLayer>("rc-vehicle-symbol")?.setProperties(
                PropertyFactory.visibility("none"),
            )
            style.getLayerAs<CircleLayer>("rc-vehicle-dot")?.setProperties(
                PropertyFactory.visibility(if (isLiveFollowMode) "none" else "visible"),
            )
        }.onFailure { Log.e("RoadCopilot", "Falha ao atualizar sobreposições do mapa", it) }
    }

    // Full-route framing for the route overview screen and for a planned (not yet active) route on the map.
    LaunchedEffect(mapRef, styleLoaded, displayMode, navUi.active, navUi.route, navUi.plannedRoutes, navUi.selectedRouteIndex, navUi.currentRouteId) {
        if (!styleLoaded) return@LaunchedEffect
        val showFullRoute = displayMode == MapDisplayMode.ROUTE_OVERVIEW ||
            (displayMode == MapDisplayMode.MAP && !navUi.active && hasRouteForMap)
        // In drive/pedestrian modes the camera always follows the live GPS position instead.
        if (!showFullRoute) return@LaunchedEffect
        val map = mapRef ?: return@LaunchedEffect
        val route = navUi.route ?: navUi.plannedRoutes.getOrNull(navUi.selectedRouteIndex) ?: return@LaunchedEffect
        if (route.geometry.size < 2) return@LaunchedEffect
        runCatching {
            val box = BoundingBox.of(route.geometry).expand(150.0)
            val bounds = LatLngBounds.from(box.north, box.east, box.south, box.west)
            map.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds, 70), 500)
        }
    }

    // Close navigation / drive view: focus the current GPS position. "Conduzir" can be locked
    // heading-up/north-up or unlocked to free pan/zoom/rotate/tilt.
    LaunchedEffect(
        mapRef, styleLoaded, displayMode, liveMapMode, navUi.active, navUi.selectedRouteIndex, selectedRouteForMap,
        navUi.progress?.progressMeters, navUi.vehicleBearingDegrees, navUi.gpsPosition, navUi.gpsBearingDegrees,
        cameraPreferences, compassHeading, driveFix, lastKnownPoint,
    ) {
        val driveMode = displayMode == MapDisplayMode.DRIVE
        val pedestrianMode = displayMode == MapDisplayMode.PEDESTRIAN
        if (displayMode != MapDisplayMode.MAP && !driveMode && !pedestrianMode) return@LaunchedEffect
        if (!navUi.active && !driveMode && !pedestrianMode) return@LaunchedEffect
        if (driveMode && liveMapMode == LiveMapMode.FREE) return@LaunchedEffect
        val map = mapRef ?: return@LaunchedEffect
        val route = selectedRouteForMap
        val routePoint = if (navUi.active && route != null && route.geometry.size >= 2) {
            runCatching { Polyline.pointAt(route.geometry, navUi.progress?.progressMeters ?: 0.0) }.getOrNull()
                ?: route.geometry.firstOrNull()
        } else null
        val target = if (navUi.active) navUi.gpsPosition ?: routePoint ?: driveFix?.point ?: lastKnownPoint
        else if (driveMode || pedestrianMode) driveFix?.point ?: lastKnownPoint
        else null
        target ?: return@LaunchedEffect
        val liveVehicleHeading = if (navUi.active) {
            navUi.gpsBearingDegrees?.takeIf { it.isFinite() }?.toFloat()
                ?: navUi.vehicleBearingDegrees?.takeIf { it.isFinite() }?.toFloat()
                ?: movementBearing
        } else {
            driveFix?.bearingDegrees?.takeIf { it.isFinite() }?.toFloat() ?: 0f
        }
        val bearing = when {
            driveMode -> if (liveMapMode == LiveMapMode.GPS_NORTH_UP) 0f else liveVehicleHeading
            pedestrianMode -> liveVehicleHeading
            cameraPreferences.compassOrientation -> compassHeading ?: movementBearing
            cameraPreferences.followMovement -> movementBearing
            else -> 0f
        }
        val tilt = when {
            driveMode -> 58f
            pedestrianMode -> 0f
            cameraPreferences.is3D -> 50f
            else -> 0f
        }
        val zoom = when {
            driveMode -> 18.2
            pedestrianMode -> 18.6
            cameraPreferences.is3D -> 16.8
            else -> 17.4
        }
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

    val attribution = if (useLocalBasemap) {
        "© OpenStreetMap contributors · ODbL 1.0 · Offline: ${nationalRegion?.name ?: "pacote nacional"}"
    } else {
        "© OpenStreetMap contributors · Dados ODbL 1.0 · MapLibre" + if (styleLoaded) "" else " (base indisponível)"
    }

    val hasLocation = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    if (displayMode == MapDisplayMode.DRIVE) {
        val driveRoute = selectedRouteForMap
        val activeRoutePoint = if (navUi.active && driveRoute != null && driveRoute.geometry.size >= 2) {
            runCatching { Polyline.pointAt(driveRoute.geometry, navUi.progress?.progressMeters ?: 0.0) }.getOrNull()
                ?: driveRoute.geometry.firstOrNull()
        } else null
        val driveVehiclePoint = if (navUi.active) {
            navUi.gpsPosition ?: activeRoutePoint ?: driveFix?.point ?: lastKnownPoint
        } else {
            driveFix?.point ?: lastKnownPoint ?: driveRoute?.geometry?.firstOrNull()
        }
        val driveVehicleHeading = when {
            navUi.active -> navUi.gpsBearingDegrees?.takeIf { it.isFinite() }?.toFloat()
                ?: navUi.vehicleBearingDegrees?.takeIf { it.isFinite() }?.toFloat()
                ?: movementBearing
            driveFix != null -> driveFix?.bearingDegrees?.takeIf { it.isFinite() }?.toFloat() ?: movementBearing
            else -> movementBearing
        }
        Box(modifier = modifier.fillMaxSize()) {
            MapCanvas(mapView, mapFailed, Modifier.fillMaxSize())
            DriveVehicleOverlay(
                map = mapRef,
                point = driveVehiclePoint,
                headingDegrees = driveVehicleHeading,
                vehicleKind = vehicleIconKind(activeVehicleType),
                mapMoveTick = mapMoveTick,
                modifier = Modifier.fillMaxSize(),
            )
            DriveHud(
                navUi = navUi,
                speedState = speedState,
                fallbackSpeedKmh = liveSpeedKmh,
                hasLocation = hasLocation,
                liveMapMode = liveMapMode,
                onLiveMapModeChange = onLiveMapModeChange,
                onRequestLocation = {
                    permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                },
                onOpenMenu = onOpenMenu,
                onOpenRouteOverview = onOpenRouteOverview,
                onStartNavigation = onStartNavigation,
                modifier = Modifier.fillMaxSize(),
            )
            MapAttribution(attribution, Modifier.align(Alignment.BottomStart).padding(6.dp))
        }
        return
    }

    if (displayMode == MapDisplayMode.PEDESTRIAN) {
        Box(modifier = modifier.fillMaxSize()) {
            MapCanvas(mapView, mapFailed, Modifier.fillMaxSize())
            PedestrianHud(
                navUi = navUi,
                hasLocation = hasLocation,
                onRequestLocation = {
                    permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                },
                onOpenMenu = onOpenMenu,
                onOpenRouteOverview = onOpenRouteOverview,
                onStartNavigation = onStartNavigation,
                modifier = Modifier.fillMaxSize(),
            )
            if (!navUi.active && MapOverlayElements.SEARCH in overlayKeys) {
                Column(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(top = 64.dp, start = 10.dp, end = 10.dp),
                ) {
                    if (searchExpanded) {
                        MapSearchField(
                            vm = vm,
                            query = query,
                            onQueryChange = { query = it },
                            searching = searching,
                            onCollapse = {
                                searchExpanded = false
                                query = ""
                                vm.clearSearch()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Surface(
                            onClick = { searchExpanded = true },
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            shadowElevation = 2.dp,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("Pesquisar", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
                if (searchExpanded && searchResults.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                        shadowElevation = 4.dp,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .statusBarsPadding()
                            .padding(top = 124.dp, start = 10.dp, end = 10.dp)
                            .fillMaxWidth()
                            .heightIn(max = 260.dp),
                    ) {
                        Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                            searchResults.forEach { place ->
                                TextButton(
                                    onClick = {
                                        query = ""
                                        searchExpanded = false
                                        vm.clearSearch()
                                        vm.planPedestrianRoute(place)
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        place.displayName.take(110),
                                        style = MaterialTheme.typography.bodyLarge,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (navUi.planning) {
                MapHudChip(
                    "A calcular a rota a pé…",
                    modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 62.dp),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            navUi.error?.let { error ->
                MapHudSurface(
                    Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 62.dp, start = 12.dp, end = 12.dp)
                        .fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            error,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { vm.nav.clearError() }) { Text("Fechar") }
                    }
                }
            }
            MapAttribution(attribution, Modifier.align(Alignment.BottomStart).padding(6.dp))
        }
        return
    }

    if (displayMode == MapDisplayMode.ROUTE_OVERVIEW) {
        Column(modifier = modifier.fillMaxSize()) {
            Box(modifier = Modifier.weight(0.38f).fillMaxWidth()) {
                MapCanvas(mapView, mapFailed, Modifier.fillMaxSize())
                MapAttribution(attribution, Modifier.align(Alignment.BottomStart).padding(8.dp))
            }
            Column(
                modifier = Modifier.weight(0.62f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val devInfo = if (settings.developerMode && (settings.simulationEnabled || settings.mockObdEnabled)) {
                    "Amostras ${samples.size} · RPM ${samples[ParameterId.ENGINE_RPM]?.value?.let { formatNumber(it, 0) } ?: "—"} · carga ${samples[ParameterId.ENGINE_LOAD]?.value?.let { formatNumber(it, 0) } ?: "—"} %"
                } else null
                RouteOverviewContent(
                    vm = vm,
                    navUi = navUi,
                    settings = settings,
                    onOpenMap = onOpenMap,
                    simulation = simulation,
                    developerInfo = devInfo,
                )
            }
        }
        return
    }

    // ------------------------------------------------------------------ clean map surface + customizable HUD
    Box(modifier = modifier.fillMaxSize()) {
        MapCanvas(mapView, mapFailed, Modifier.fillMaxSize())

        val noRouteYet = navUi.plannedRoutes.isEmpty() && navUi.route == null && !navUi.planning
        val showSearchOverlay = MapOverlayElements.SEARCH in overlayKeys && !navUi.active

        // Top overlay: floating menu, destination search (only without a planned/active route) and optional badges.
        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    onClick = onOpenMenu,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    shadowElevation = 2.dp,
                ) {
                    Box(modifier = Modifier.size(46.dp), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Menu, contentDescription = "Menu")
                    }
                }
                if (showSearchOverlay) {
                    if (searchExpanded) {
                        MapSearchField(
                            vm = vm,
                            query = query,
                            onQueryChange = { query = it },
                            searching = searching,
                            onCollapse = {
                                searchExpanded = false
                                query = ""
                                vm.clearSearch()
                            },
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        Surface(
                            onClick = { searchExpanded = true },
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            shadowElevation = 2.dp,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("Pesquisar", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
            if (showSearchOverlay && searchExpanded && searchResults.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                    shadowElevation = 4.dp,
                    modifier = Modifier.fillMaxWidth().padding(start = 54.dp).heightIn(max = 260.dp),
                ) {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        searchResults.forEach { place ->
                            TextButton(
                                onClick = {
                                    query = ""
                                    searchExpanded = false
                                    vm.clearSearch()
                                    vm.planRoute(place)
                                    onOpenRouteOverview()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    place.displayName.take(110),
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
            if (!styleLoaded) {
                MapHudChip(
                    if (mapError) "Mapa base indisponível — navegação e análise continuam a funcionar."
                    else "A carregar o mapa base…",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (navUi.planning) {
                MapHudChip("A calcular a rota…", color = MaterialTheme.colorScheme.primary)
            }
            navUi.error?.let { error ->
                MapHudSurface(Modifier.fillMaxWidth().widthIn(max = 560.dp)) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            error,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { vm.nav.clearError() }) { Text("Fechar") }
                    }
                }
            }
            if (!hasLocation && noRouteYet && !(settings.developerMode && settings.simulationEnabled)) {
                MapHudSurface {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Localização necessária", style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = {
                            permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                        }) { Text("Conceder") }
                    }
                }
            }
            if ((settings.rallyMode || RouteStrategy.fromKey(settings.routeStrategy) == RouteStrategy.DIRT) &&
                MapOverlayElements.RALLY in overlayKeys
            ) {
                MapHudSurface {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusBadge("RALLY MODE", Color(0xFFB300))
                        Text(
                            if (useLocalBasemap) "Mapa: ${nationalRegion?.name ?: "offline"}" else "Caminhos de terra preferidos",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            if (navUi.active || selectedRouteForMap != null) {
                val badges = buildList {
                    if (MapOverlayElements.DESTINATION in overlayKeys) {
                        add("Destino: ${navUi.destinationName ?: "—"}" to MaterialTheme.colorScheme.primary)
                    }
                    if (MapOverlayElements.STATUS in overlayKeys && navUi.active) {
                        add(
                            (if (navUi.simulation) "SIMULAÇÃO" else if (navUi.offlineMode) "OFFLINE" else "NAVEGAÇÃO") to
                                if (navUi.simulation) Amber else MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (MapOverlayElements.PROFILE in overlayKeys && navUi.profileName.isNotBlank()) {
                        add("Perfil: ${navUi.profileName}" to MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (badges.isNotEmpty()) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        badges.forEach { (text, color) -> MapHudChip(text, color = color) }
                    }
                }
            }
            if (navUi.active && MapOverlayElements.MANEUVER in overlayKeys) {
                val progress = navUi.progress
                MapHudSurface(Modifier.fillMaxWidth().widthIn(max = 560.dp)) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        progress?.distanceToNextManeuverMeters?.let { distance ->
                            Text(formatDistance(distance), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                        Text(
                            progress?.nextManeuver?.instruction ?: "Siga em frente",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }

        // Bottom overlay: optional live alerts, customizable metric tiles, compact camera controls and attribution.
        val activeRoute = navUi.route ?: navUi.plannedRoutes.getOrNull(navUi.selectedRouteIndex)
        val remainingMeters = if (navUi.active) navUi.progress?.distanceRemainingMeters ?: activeRoute?.distanceMeters else activeRoute?.distanceMeters
        val remainingSeconds = activeRoute?.let { route ->
            if (navUi.active && navUi.progress != null) {
                val fraction = (navUi.progress!!.distanceRemainingMeters / route.distanceMeters.coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
                route.durationSeconds * fraction
            } else route.durationSeconds
        }
        val etaMillis = remainingSeconds?.let { System.currentTimeMillis() + (it * 1000).toLong() }
        val speedLimit = if (navUi.active || activeRoute != null) {
            navUi.analysis?.speedLimitAt(navUi.progress?.progressMeters ?: 0.0)
        } else null
        val showMetrics = remainingMeters != null || speedLimit != null ||
            (MapOverlayElements.SPEED in overlayKeys && speedState.activeSpeedKmh != null)

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (navUi.active) {
                val progress = navUi.progress
                val snapshot = navUi.snapshot
                if (MapOverlayElements.GPS in overlayKeys) {
                    if (progress?.gpsLost == true) {
                        MapHudChip("Sinal GPS perdido — posição estimada ao longo da rota.", color = MaterialTheme.colorScheme.error)
                    }
                    if (progress?.status == com.roadcopilot.navigation.MatchStatus.OFF_ROUTE) {
                        MapHudChip("Fora da rota — a recalcular…", color = MaterialTheme.colorScheme.error)
                    }
                }
                if (MapOverlayElements.CURVE in overlayKeys) {
                    snapshot.nextCurve?.let { curve ->
                        MapHudChip(
                            "Próxima curva: ${curveCategoryLabel(curve.category).lowercase()} à ${if (curve.direction == com.roadcopilot.curve.CurveDirection.RIGHT) "direita" else "esquerda"} em ${if (curve.insideCurve) "agora" else formatDistance(curve.distanceToEntryMeters)} · raio ${formatNumber(curve.minRadiusMeters, 0)} m",
                            color = Amber,
                        )
                    }
                }
                if (MapOverlayElements.HAZARD in overlayKeys) {
                    snapshot.nextHazard?.let { hazard ->
                        MapHudChip(
                            "Próximo perigo: ${hazard.type.name.replace('_', ' ').lowercase()} em ${formatDistance(hazard.distanceMeters)} (${if (hazard.explicitlyMapped) "mapeado no OSM" else "inferido"})",
                            color = Color(0xFFFF7A7A),
                        )
                    }
                }
                if (MapOverlayElements.VOICE in overlayKeys) {
                    snapshot.lastAnnouncementText?.let { announcement ->
                        MapHudChip("🔊 $announcement", color = MaterialTheme.colorScheme.primary)
                    }
                }
                if (MapOverlayElements.INTELLIGENCE in overlayKeys) {
                    val live = intelligenceLive
                    if (live.active && live.confidence != null) {
                        val conf = live.confidence!!
                        val confColor = when (conf.level) {
                            com.roadcopilot.intelligence.ConfidenceLevel.HIGH -> Success
                            com.roadcopilot.intelligence.ConfidenceLevel.MEDIUM -> Amber
                            else -> Danger
                        }
                        MapHudSurface(Modifier.fillMaxWidth().widthIn(max = 560.dp)) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                StatusBadge("Confiança dos dados ${(conf.overall * 100).roundToInt()}% (${conf.level.name.lowercase()})", confColor)
                                live.context?.let { ctx ->
                                    Text(ctx.summaryPt, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                                }
                                live.lookAhead?.primary?.let { primary ->
                                    if (primary.curveCount > 0 || primary.recommendations.isNotEmpty()) {
                                        val firstAdvice = primary.recommendations.firstOrNull()?.textPt
                                        Text(
                                            "Previsão (${formatDistance(primary.horizonMeters)}): ${primary.curveCount} curva(s), cenário ${primary.scenarioType.name.lowercase().replace('_', ' ')}" +
                                                (if (primary.minSpeedLimitKph != null) " · limite legal ${formatNumber(primary.minSpeedLimitKph, 0)} km/h" else "") +
                                                (firstAdvice?.let { " — $it" } ?: ""),
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                    }
                                }
                                live.environmental?.hazards?.takeIf { it.isNotEmpty() }?.let { hazards ->
                                    Text(
                                        "Riscos ambientais: " + hazards.take(2).joinToString("; ") { "${it.titlePt} (${it.status.name.lowercase()}, ${it.severity.lowercase()}, confiança ${(it.confidence * 100).roundToInt()}%)" },
                                        style = MaterialTheme.typography.bodyMedium, color = Amber,
                                    )
                                }
                                live.memorySuggestions.firstOrNull()?.let { s ->
                                    Text(s.textPt, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                live.weatherFreshness.takeIf { it != com.roadcopilot.intelligence.WeatherFreshness.FRESH }?.let { freshness ->
                                    Text(
                                        if (freshness == com.roadcopilot.intelligence.WeatherFreshness.STALE) "Meteorologia em cache/desatualizada; confiança reduzida." else "Sem meteorologia atual; análise geométrica e de infraestrutura ativa.",
                                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (showMetrics) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (MapOverlayElements.DISTANCE in overlayKeys && remainingMeters != null) {
                        MapMetricTile("Restante", formatDistance(remainingMeters))
                    }
                    if (MapOverlayElements.DURATION in overlayKeys && remainingSeconds != null) {
                        MapMetricTile("Tempo", formatDuration(remainingSeconds))
                    }
                    if (MapOverlayElements.SPEED_LIMIT in overlayKeys && speedLimit != null) {
                        MapMetricTile("Limite", "${formatNumber(speedLimit, 0)} km/h", accent = MaterialTheme.colorScheme.primary)
                    }
                    if (MapOverlayElements.SPEED in overlayKeys && speedState.activeSpeedKmh != null) {
                        MapMetricTile("Velocidade", "${formatNumber(speedState.activeSpeedKmh, 0)} km/h")
                    }
                    if (MapOverlayElements.ETA in overlayKeys && etaMillis != null) {
                        MapMetricTile("Chegada", formatClock(etaMillis))
                    }
                }
            }
            if (navUi.active && MapOverlayElements.CAMERA_CONTROLS in overlayKeys) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HudToggle("2D", !cameraPreferences.is3D) {
                        onCameraPreferencesChange(cameraPreferences.copy(is3D = false))
                    }
                    HudToggle("3D", cameraPreferences.is3D) {
                        onCameraPreferencesChange(cameraPreferences.copy(is3D = true))
                    }
                    HudToggle("Bússola", cameraPreferences.compassOrientation) {
                        val next = !cameraPreferences.compassOrientation
                        onCameraPreferencesChange(
                            cameraPreferences.copy(
                                compassOrientation = next,
                                followMovement = if (next) false else cameraPreferences.followMovement,
                            ),
                        )
                    }
                    HudToggle("Movimento", cameraPreferences.followMovement) {
                        val next = !cameraPreferences.followMovement
                        onCameraPreferencesChange(
                            cameraPreferences.copy(
                                followMovement = next,
                                compassOrientation = if (next) false else cameraPreferences.compassOrientation,
                            ),
                        )
                    }
                }
            }
            MapAttribution(attribution)
        }
    }
}

@Composable
private fun DriveVehicleOverlay(
    map: MapLibreMap?,
    point: GeoPoint?,
    headingDegrees: Float,
    vehicleKind: String,
    mapMoveTick: IntState,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        if (mapMoveTick.intValue < 0) return@Canvas
        val markerPx = 124.dp.toPx()
        val projected = if (map != null && point != null) {
            runCatching {
                val screen = map.projection.toScreenLocation(LatLng(point.latitude, point.longitude))
                Offset(screen.x, screen.y)
            }.getOrNull()
        } else null
        val center = projected ?: Offset(size.width / 2f, size.height / 2f)
        if (center.x < -markerPx || center.y < -markerPx ||
            center.x > size.width + markerPx || center.y > size.height + markerPx
        ) return@Canvas
        val mapBearing = if (map != null) {
            runCatching { map.cameraPosition.bearing.toFloat() }.getOrDefault(0f)
        } else 0f
        val rotation = if (projected != null) headingDegrees - mapBearing else 0f
        withTransform({ rotate(degrees = rotation, pivot = center) }) {
            drawVehicle3D(vehicleKind, center, markerPx)
        }
    }
}

@Composable
private fun MapSearchField(
    vm: AppViewModel,
    query: String,
    onQueryChange: (String) -> Unit,
    searching: Boolean,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier,
        singleLine = true,
        placeholder = { Text("Pesquisar destino") },
        shape = RoundedCornerShape(24.dp),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { if (query.isNotBlank() && !searching) vm.search(query) }),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
            unfocusedContainerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
            focusedBorderColor = MaterialTheme.colorScheme.primary,
            unfocusedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
        ),
        trailingIcon = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (searching) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    IconButton(onClick = { if (query.isNotBlank()) vm.search(query) }, enabled = query.isNotBlank()) {
                        Icon(Icons.Default.Search, contentDescription = "Procurar")
                    }
                }
                IconButton(onClick = onCollapse) {
                    Icon(Icons.Default.Close, contentDescription = "Fechar pesquisa")
                }
            }
        },
    )
}

@Composable
private fun RouteOverviewContent(
    vm: AppViewModel,
    navUi: NavigationUiState,
    settings: AppSettings,
    onOpenMap: () -> Unit,
    simulation: Boolean,
    developerInfo: String?,
) {
    navUi.error?.let { error ->
        SectionCard(title = null) {
            Text(error, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { vm.nav.clearError() }) { Text("Fechar") }
        }
    }
    if (navUi.planning) {
        SectionCard(title = "Rota completa") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                Text("A calcular a rota…", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
    val route = navUi.route ?: navUi.plannedRoutes.getOrNull(navUi.selectedRouteIndex)
    val vehicles by vm.vehicles.collectAsStateWithLifecycle()
    val allVehicleProfiles by vm.allVehicleProfiles.collectAsStateWithLifecycle()
    val originResults by vm.plannerOriginResults.collectAsStateWithLifecycle()
    val destinationResults by vm.plannerDestinationResults.collectAsStateWithLifecycle()
    val activeVehicleEntity = vehicles.firstOrNull { it.id == settings.activeVehicleId } ?: vehicles.firstOrNull()
    val activeVehicleConfig = allVehicleProfiles.firstOrNull { it.vehicleId == settings.activeVehicleId }
        ?.let { profile -> vm.container.run { profile.toConfig() } } ?: VehicleConfig.defaultPetrolManual()
    val requestedProfile = route?.profile ?: RoutingProfile.fromKey(settings.routingProfile)
    val supportedStrategies = RoutePlanPolicy.supportedStrategies(requestedProfile, activeVehicleConfig)
    val selectedStrategy = RouteStrategy.fromKey(settings.routeStrategy).takeIf { it in supportedStrategies } ?: RouteStrategy.BALANCED
    val normalizedOptions = RoutePlanPolicy.normalize(
        RoutePlanOptions(
            strategy = selectedStrategy, profile = requestedProfile,
            avoidTolls = settings.avoidTolls, avoidHighways = settings.avoidHighways,
            avoidUnpaved = settings.avoidUnpaved,
            rallyMode = settings.rallyMode, cargoLoadKg = settings.vehicleCargoKg,
        ),
        activeVehicleConfig,
    )
    var originQuery by rememberSaveable { mutableStateOf("") }
    var destinationQuery by rememberSaveable { mutableStateOf("") }
    var selectedOrigin by remember { mutableStateOf<Pair<String, GeoPoint>?>(null) }
    var selectedDestination by remember { mutableStateOf<Pair<String, GeoPoint>?>(null) }
    var editOriginQuery by rememberSaveable { mutableStateOf("") }
    var editDestinationQuery by rememberSaveable { mutableStateOf("") }
    var editOrigin by remember { mutableStateOf<Pair<String, GeoPoint>?>(null) }
    var editDestination by remember { mutableStateOf<Pair<String, GeoPoint>?>(null) }
    var cargoDraft by rememberSaveable { mutableStateOf(if (settings.vehicleCargoKg > 0.0) formatNumber(settings.vehicleCargoKg, 0) else "") }

    SectionCard(title = "Veículo e tipo de rota") {
        Text("Veículo ativo", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            vehicles.forEach { vehicle ->
                FilterChip(
                    selected = vehicle.id == settings.activeVehicleId,
                    onClick = {
                        vm.selectVehicle(vehicle.id, replanIfPlanned = !navUi.active && route != null && !navUi.planning)
                    },
                    label = { Text(vehicle.name) },
                )
            }
        }
        val activeLabel = buildString {
            append(activeVehicleEntity?.name ?: "O meu veículo")
            append(" · ").append(activeVehicleConfig.vehicleType.labelPt)
            activeVehicleConfig.bikeType?.let { append(" (").append(it.labelPt).append(")") }
            if (activeVehicleConfig.usesBicycleTransmission) {
                append(" · prato ").append(activeVehicleConfig.chainringsTeeth.joinToString("/")).append("T")
                append(" · cassete ").append(activeVehicleConfig.cassetteTeeth.first()).append("-").append(activeVehicleConfig.cassetteTeeth.last()).append("T")
            }
            if (normalizedOptions.profile == RoutingProfile.BICYCLE) append(" · perfil bicicleta")
        }
        Text(activeLabel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)

        Text("Tipo de rota (ajustado ao veículo)", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            supportedStrategies.forEach { strategy ->
                FilterChip(
                    selected = selectedStrategy == strategy,
                    enabled = !navUi.active,
                    onClick = {
                        vm.setRouteStrategy(strategy, replanIfPlanned = route != null && !navUi.planning)
                    },
                    label = { Text(strategy.labelPt) },
                )
            }
        }
        Text(selectedStrategy.descriptionPt, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val adjusted = buildList {
            add(
                when (normalizedOptions.profile) {
                    RoutingProfile.BICYCLE -> "perfil bicicleta"
                    RoutingProfile.FOOT -> "perfil a pé"
                    RoutingProfile.CAR -> when (activeVehicleConfig.vehicleType) {
                        com.roadcopilot.vehicle.VehicleType.MOTORCYCLE -> "perfil motociclo (automóvel)"
                        com.roadcopilot.vehicle.VehicleType.TRUCK -> "perfil camião (automóvel)"
                        else -> "perfil automóvel"
                    }
                },
            )
            if (normalizedOptions.avoidHighways) add("sem autoestradas")
            if (normalizedOptions.avoidTolls) add("sem portagens")
            if (normalizedOptions.avoidUnpaved) add("sem não pavimentado")
            if (normalizedOptions.rallyMode) add(if (selectedStrategy == RouteStrategy.DIRT) "caminhos de terra" else "Rally mode")
            if (normalizedOptions.cargoLoadKg > 0.0) add("carga ${formatNumber(normalizedOptions.cargoLoadKg, 0)} kg")
        }.joinToString(" · ")
        Text("Ajustado: $adjusted", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            value = cargoDraft,
            onValueChange = { text ->
                cargoDraft = text.filter { it.isDigit() || it == '.' || it == ',' }
                cargoDraft.replace(',', '.').toDoubleOrNull()?.takeIf { it in 0.0..2000.0 }?.let { kg ->
                    vm.updateSettings { it.copy(vehicleCargoKg = kg) }
                }
            },
            label = { Text("Carga do veículo (kg) — usada no modelo de mudanças e consumo") },
            modifier = Modifier.fillMaxWidth(), singleLine = true,
        )
        if (route != null && !navUi.active) {
            OutlinedButton(onClick = { vm.replanCurrentRoute() }, enabled = !navUi.planning) {
                Text(if (navUi.planning) "A recalcular…" else "Recalcular rota com estas opções")
            }
        } else if (navUi.active) {
            Text("Navegação em curso: pode trocar de veículo para ajustar as recomendações de mudanças; termine a navegação para recalcular a rota.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    if (route == null) {
        if (!navUi.planning) {
            SectionCard(title = "Planear rota (origem / destino)") {
                Text("Indique a origem (por predefinição a posição atual) e o destino, escolha o veículo e o tipo de rota acima e calcule. Também pode pesquisar diretamente no mapa.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Origem: ${selectedOrigin?.first ?: "Posição atual"}", style = MaterialTheme.typography.bodyLarge)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(originQuery, { originQuery = it }, label = { Text("Pesquisar origem") }, modifier = Modifier.weight(1f), singleLine = true)
                    TextButton(onClick = { if (originQuery.isNotBlank()) vm.searchPlannerOrigin(originQuery) }) { Text("Procurar") }
                }
                originResults.take(4).forEach { place ->
                    TextButton(onClick = {
                        selectedOrigin = place.displayName.substringBefore(',').ifBlank { place.displayName } to place.point
                        originQuery = place.displayName.take(60)
                        vm.clearPlannerSearch()
                    }) { Text(place.displayName.take(100)) }
                }
                Text("Destino: ${selectedDestination?.first ?: "—"}", style = MaterialTheme.typography.bodyLarge)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(destinationQuery, { destinationQuery = it }, label = { Text("Pesquisar destino") }, modifier = Modifier.weight(1f), singleLine = true)
                    TextButton(onClick = { if (destinationQuery.isNotBlank()) vm.searchPlannerDestination(destinationQuery) }) { Text("Procurar") }
                }
                destinationResults.take(4).forEach { place ->
                    TextButton(onClick = {
                        selectedDestination = place.displayName.substringBefore(',').ifBlank { place.displayName } to place.point
                        destinationQuery = place.displayName.take(60)
                        vm.clearPlannerSearch()
                    }) { Text(place.displayName.take(100)) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val dest = selectedDestination ?: return@Button
                            val origin = selectedOrigin
                            vm.clearPlannerSearch()
                            if (origin != null) {
                                vm.planRouteFromTo(origin.second, origin.first, dest.second, dest.first)
                            } else {
                                vm.planRouteToCurrentMapCenter(dest.second, dest.first)
                            }
                        },
                        enabled = selectedDestination != null,
                    ) { Text("Calcular rota") }
                    OutlinedButton(onClick = onOpenMap) { Text("Abrir mapa") }
                    OutlinedButton(onClick = { vm.planRouteToCurrentMapCenter(GeoPoint(38.7223, -9.1393), "Lisboa (centro)") }) { Text("Exemplo: Lisboa") }
                }
            }
        }
        return
    }

    val progress = navUi.progress
    val remainingSeconds = if (navUi.active && progress != null) {
        route.durationSeconds * (progress.distanceRemainingMeters / route.distanceMeters.coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
    } else route.durationSeconds
    val etaMillis = System.currentTimeMillis() + (remainingSeconds * 1000).toLong()

    SectionCard(title = navUi.destinationName ?: "Rota completa") {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            StatusBadge(if (navUi.active) "NAVEGAÇÃO ATIVA" else "ROTA PLANEADA", if (navUi.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            if (simulation) StatusBadge("SIMULAÇÃO", Amber)
            StatusBadge(
                if (navUi.offlineRouteUsed) "Rota offline (grafo local)" else "Rota online (${route.providerId})",
                if (navUi.offlineRouteUsed) Success else MaterialTheme.colorScheme.primary,
            )
            if (route.rallyMode) StatusBadge("Rally: caminhos de terra", Color(0xFFB300))
            StatusBadge("${route.steps.size} manobras", MaterialTheme.colorScheme.primary)
        }
        InfoRow("Origem", navUi.originName ?: "Posição atual")
        InfoRow("Distância total", formatDistance(route.distanceMeters))
        InfoRow("Duração estimada", formatDuration(route.durationSeconds))
        if (navUi.active) {
            InfoRow("Distância restante", formatDistance(progress?.distanceRemainingMeters), emphasize = true)
            InfoRow("Tempo restante", formatDuration(remainingSeconds))
            InfoRow("Chegada estimada", formatClock(etaMillis))
        }
        InfoRow("Perfil de condução", navUi.profileName.ifBlank { "—" })
        navUi.notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
        if (navUi.active && progress?.gpsLost == true) {
            Text("Sinal GPS perdido — posição estimada ao longo da rota.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
        }
        if (navUi.active && progress?.status == com.roadcopilot.navigation.MatchStatus.OFF_ROUTE) {
            Text("Fora da rota — a recalcular…", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
        }
    }

    if (!navUi.active) {
        SectionCard(title = "Alterar origem e destino") {
            Text(
                "Origem atual: ${navUi.originName ?: "Posição atual"} · Destino atual: ${navUi.destinationName ?: "—"}",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary,
            )
            if (route.providerId == "gpx") {
                Text(
                    "Modo GPX: ao alterar a origem é calculado o caminho mais curto até ao trilho e depois segue o trilho até ao fim. Alterar o destino recalcula um percurso rodoviário normal entre a origem e o novo destino.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    "Pode alterar o ponto inicial, o ponto final ou ambos; a rota é recalculada com as opções atuais do veículo.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text("Nova origem: ${editOrigin?.first ?: "manter atual"}", style = MaterialTheme.typography.bodyMedium)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    editOriginQuery, { editOriginQuery = it }, label = { Text("Pesquisar nova origem") },
                    modifier = Modifier.weight(1f), singleLine = true,
                )
                TextButton(onClick = { if (editOriginQuery.isNotBlank()) vm.searchPlannerOrigin(editOriginQuery) }) { Text("Procurar") }
            }
            originResults.take(4).forEach { place ->
                TextButton(onClick = {
                    val label = place.displayName.substringBefore(',').ifBlank { place.displayName }
                    editOrigin = label to place.point
                    editOriginQuery = place.displayName.take(60)
                    vm.clearPlannerSearch()
                }) { Text(place.displayName.take(100)) }
            }
            if (editOrigin != null) {
                OutlinedButton(onClick = { editOrigin = null; editOriginQuery = "" }) { Text("Cancelar nova origem") }
            }
            OutlinedButton(
                onClick = {
                    vm.setRouteOriginToCurrentGps()
                    editOrigin = null; editOriginQuery = ""; editDestination = null; editDestinationQuery = ""
                    vm.clearPlannerSearch()
                },
                enabled = !navUi.planning,
            ) { Text("Usar posição atual (GPS) como origem") }
            Text("Novo destino: ${editDestination?.first ?: "manter atual"}", style = MaterialTheme.typography.bodyMedium)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    editDestinationQuery, { editDestinationQuery = it }, label = { Text("Pesquisar novo destino") },
                    modifier = Modifier.weight(1f), singleLine = true,
                )
                TextButton(onClick = { if (editDestinationQuery.isNotBlank()) vm.searchPlannerDestination(editDestinationQuery) }) { Text("Procurar") }
            }
            destinationResults.take(4).forEach { place ->
                TextButton(onClick = {
                    val label = place.displayName.substringBefore(',').ifBlank { place.displayName }
                    editDestination = label to place.point
                    editDestinationQuery = place.displayName.take(60)
                    vm.clearPlannerSearch()
                }) { Text(place.displayName.take(100)) }
            }
            if (editDestination != null) {
                OutlinedButton(onClick = { editDestination = null; editDestinationQuery = "" }) { Text("Cancelar novo destino") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val newOrigin = editOrigin
                        val newDestination = editDestination
                        if (newOrigin != null || newDestination != null) {
                            vm.updateRouteEndpoints(
                                origin = newOrigin?.second, originName = newOrigin?.first,
                                destination = newDestination?.second, destinationName = newDestination?.first,
                            )
                            editOrigin = null; editDestination = null
                            editOriginQuery = ""; editDestinationQuery = ""
                            vm.clearPlannerSearch()
                        }
                    },
                    enabled = (editOrigin != null || editDestination != null) && !navUi.planning,
                ) { Text(if (navUi.planning) "A recalcular…" else "Aplicar e recalcular") }
                OutlinedButton(onClick = {
                    editOrigin = null; editDestination = null
                    editOriginQuery = ""; editDestinationQuery = ""
                    vm.clearPlannerSearch()
                }) { Text("Limpar seleção") }
            }
        }
    } else {
        Text(
            "Navegação ativa: a rota é recalculada automaticamente a partir da posição atual se sair da rota. Termine a navegação para alterar os pontos inicial e final.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    val planned = navUi.plannedRoutes
    if (planned.isNotEmpty()) {
        SectionCard(title = "Alternativas de rota") {
            val ranking = navUi.routeRanking
            val recommendedIndex = ranking?.recommendedRouteId?.removePrefix("plan-")?.toIntOrNull()
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                planned.forEachIndexed { i, r ->
                    FilterChip(
                        selected = navUi.selectedRouteIndex == i,
                        onClick = { vm.selectRoute(i) },
                        label = { Text("Rota ${i + 1}${if (i == recommendedIndex) " ★" else ""} · ${formatDistance(r.distanceMeters)} · ${formatDuration(r.durationSeconds)}") },
                    )
                }
            }
            if (ranking != null) {
                val selectedScore = ranking.ranked.firstOrNull { it.routeId == "plan-${navUi.selectedRouteIndex}" }
                val recommended = ranking.ranked.firstOrNull()
                if (recommended != null) {
                    StatusBadge("Rota recomendada pela análise: ${recommended.label} ★", Success)
                    Text(ranking.explanationPt, style = MaterialTheme.typography.bodyLarge)
                    selectedScore?.let { sc ->
                        val b = sc.breakdown
                        Text(
                            "Rota ${navUi.selectedRouteIndex + 1}: segurança ${(b.safety * 100).roundToInt()}% · conforto ${(b.comfort * 100).roundToInt()}% · eficiência ${(b.efficiency * 100).roundToInt()}% · tempo ${(b.time * 100).roundToInt()}% · dados ${(b.dataConfidence * 100).roundToInt()}% · ambiente ${(b.environmentalFit * 100).roundToInt()}%",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (sc.badgesPt.isNotEmpty()) Text("Destaques: ${sc.badgesPt.joinToString(" · ")}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                        sc.totalAscentMeters?.let { ascent -> Text("Subida acumulada estimada: ${formatNumber(ascent, 0)} m", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        sc.energyMetric?.let { energy -> Text("Consumo/energia estimado (${selectedStrategy.labelPt}): ${formatNumber(energy, 2)} ${sc.energyUnitLabel ?: "L"}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        if (sc.warningsPt.isNotEmpty()) Text("Avisos: ${sc.warningsPt.joinToString(" ")}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(ranking.advisoryDisclaimerPt, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }

    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (navUi.active) {
            OutlinedButton(onClick = { vm.stopNavigation() }) { Text("Terminar navegação") }
            OutlinedButton(onClick = { vm.nav.stopNavigation() }) { Text("Parar (mesmo)") }
        } else {
            Button(
                onClick = {
                    vm.startNavigation()
                    onOpenMap()
                },
                enabled = !navUi.analyzing,
            ) { Text(if (navUi.analyzing) "A analisar a estrada…" else "Iniciar navegação") }
            OutlinedButton(onClick = onOpenMap) { Text("Novo destino no mapa") }
        }
    }
    if (!navUi.active) {
        Text(
            "Ao iniciar, a aplicação analisa a geometria da estrada, classifica cada curva, identifica perigos e prepara os anúncios de voz. A rota fica guardada com um instantâneo offline.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    SectionCard(title = "Itinerário completo") {
        if (route.steps.isEmpty()) {
            Text("Sem indicações detalhadas para esta rota.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            route.steps.forEachIndexed { index, step ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${index + 1}.", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(step.instruction, style = MaterialTheme.typography.bodyLarge)
                        val meta = listOfNotNull(
                            step.roadName?.takeIf { it.isNotBlank() },
                            formatDistance(step.distanceMeters),
                            formatDuration(step.durationSeconds),
                        ).joinToString(" · ")
                        if (meta.isNotBlank()) {
                            Text(meta, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (index != route.steps.lastIndex) HorizontalDivider()
            }
        }
    }

    if (developerInfo != null) {
        SectionCard(title = "Programador — simulação") {
            StatusBadge("DADOS SIMULADOS — não provêm de um veículo real", Amber)
            Text(developerInfo, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                "Os ajustes de simulação estão em Definições → Modo de programador e simulação.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

