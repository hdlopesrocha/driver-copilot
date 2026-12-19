package com.roadcopilot.app.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.roadcopilot.app.AppViewModel
import com.roadcopilot.app.navigation.NearbyRoad
import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.LocalPoint
import com.roadcopilot.geo.LocalTangentPlane
import com.roadcopilot.geo.LocationFix
import com.roadcopilot.geo.Polyline
import com.roadcopilot.navigation.MatchStatus
import com.roadcopilot.road.DriveWarningSelector
import com.roadcopilot.routing.RoutingProfile
import com.roadcopilot.vehicle.VehicleType
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Black, minimalist, horizontally mirrored windshield HUD. Everything inside the mirrored layer
 * (route/roads map, speed, warnings) appears correctly readable when reflected in the car glass.
 */
@Composable
fun HudScreen(
    vm: AppViewModel,
    modifier: Modifier = Modifier,
    liveMapMode: LiveMapMode = LiveMapMode.GPS_HEADING_UP,
    onLiveMapModeChange: (LiveMapMode) -> Unit = {},
    onOpenMenu: () -> Unit,
    onOpenRouteOverview: () -> Unit,
    onStartNavigation: () -> Unit,
) {
    val context = LocalContext.current
    val navUi by vm.navUi.collectAsStateWithLifecycle()
    val speedState by vm.speedState.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val allVehicleProfiles by vm.allVehicleProfiles.collectAsStateWithLifecycle()
    val hasLocation = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    var liveFix by remember { mutableStateOf<LocationFix?>(null) }
    var previousFix by remember { mutableStateOf<LocationFix?>(null) }
    var liveSpeedKmh by remember { mutableStateOf<Double?>(null) }

    LaunchedEffect(navUi.active, hasLocation) {
        if (navUi.active || !hasLocation) return@LaunchedEffect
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
            liveFix = fix
            previousFix = fix
            liveSpeedKmh = speedFromFix(fix, null)
        }
        runCatching {
            vm.container.locationProvider.locationUpdates(1_000L, 0f).collect { fix ->
                liveSpeedKmh = speedFromFix(fix, previousFix)
                previousFix = fix
                liveFix = fix
            }
        }
    }

    val route = navUi.route ?: navUi.plannedRoutes.getOrNull(navUi.selectedRouteIndex)
    val vehicleKind = remember(settings.activeVehicleId, allVehicleProfiles, route?.profile) {
        if (route?.profile == RoutingProfile.FOOT) {
            "pedestrian"
        } else {
            val profile = allVehicleProfiles.firstOrNull { it.vehicleId == settings.activeVehicleId }
            val type = profile?.let { p -> runCatching { VehicleType.valueOf(p.vehicleType) }.getOrNull() } ?: VehicleType.CAR
            vehicleIconKind(type)
        }
    }
    val progressMeters = navUi.progress?.progressMeters ?: navUi.snapshot.progressMeters
    val lastKnown = remember(hasLocation) {
        runCatching { vm.container.locationProvider.lastKnownFix()?.point }.getOrNull()
    }
    val currentPoint = if (navUi.active) {
        navUi.gpsPosition
            ?: route?.let { runCatching { Polyline.pointAt(it.geometry, progressMeters) }.getOrNull() }
            ?: liveFix?.point ?: lastKnown
    } else {
        liveFix?.point ?: lastKnown ?: route?.geometry?.firstOrNull()
    }
    val routeHeading = route?.let { runCatching { Polyline.headingAt(it.geometry, progressMeters) }.getOrNull() }
    val heading = if (navUi.active) {
        (navUi.gpsBearingDegrees ?: navUi.vehicleBearingDegrees)?.takeIf { it.isFinite() }?.toFloat()
            ?: routeHeading?.toFloat() ?: 0f
    } else {
        liveFix?.bearingDegrees?.takeIf { it.isFinite() }?.toFloat() ?: 0f
    }
    val guidanceAvailable = !navUi.active || (
        navUi.progress?.status != MatchStatus.OFF_ROUTE &&
            navUi.progress?.gpsLost != true &&
            navUi.snapshot.routeMatchConfidence >= 0.35 &&
            navUi.snapshot.navigationState != com.roadcopilot.navigation.NavigationState.OFF_ROUTE &&
            navUi.snapshot.navigationState != com.roadcopilot.navigation.NavigationState.REROUTING &&
            navUi.snapshot.navigationState != com.roadcopilot.navigation.NavigationState.STOPPED
        )
    val warnings = remember(navUi.analysis, navUi.routeGeneration, progressMeters, guidanceAvailable) {
        val raw = DriveWarningSelector.select(navUi.analysis, progressMeters)
        if (guidanceAvailable) raw else com.roadcopilot.road.DriveWarnings(speedLimitKph = raw.speedLimitKph)
    }
    val speedKmh = if (navUi.active) {
        speedState.activeSpeedKmh ?: navUi.gpsSpeedKmh ?: liveSpeedKmh
    } else {
        liveSpeedKmh ?: speedState.activeSpeedKmh
    }
    val speedLimit = warnings.speedLimitKph
    val gpsIssue = navUi.active && (navUi.progress?.gpsLost == true || navUi.progress?.status == MatchStatus.OFF_ROUTE)
    val remainingMeters = if (navUi.active) navUi.progress?.distanceRemainingMeters ?: route?.distanceMeters else route?.distanceMeters
    val viewRadius = (230.0 + (speedKmh ?: 0.0) * 2.2).coerceIn(230.0, 520.0)
    val hasRoute = route != null || navUi.plannedRoutes.isNotEmpty()

    Box(modifier.fillMaxSize().background(Color.Black)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { scaleX = -1f },
        ) {
            HudMapCanvas(
                routeGeometry = route?.geometry,
                progressMeters = progressMeters,
                currentPoint = currentPoint,
                headingDegrees = heading,
                nearbyRoads = navUi.nearbyRoads,
                destination = navUi.destination ?: route?.geometry?.lastOrNull(),
                viewRadiusMeters = viewRadius,
                vehicleKind = vehicleKind,
                mapMode = liveMapMode,
                onMapModeChange = onLiveMapModeChange,
                modifier = Modifier.fillMaxSize(),
            )

            if (warnings.nextCurve != null || warnings.nextCounterCurve != null || warnings.hazards.isNotEmpty() ||
                warnings.nextManeuver != null || gpsIssue
            ) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(top = 16.dp, start = 14.dp, end = 14.dp)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    warnings.nextCurve?.let { DriveCurveBadge(it, primary = true) }
                    warnings.nextCounterCurve?.let { DriveCurveBadge(it, primary = false) }
                    warnings.hazards.forEach { DriveHazardBadge(it) }
                    warnings.nextManeuver?.let { DriveManeuverBadge(it) }
                    if (gpsIssue) DriveStatusBadge(offRoute = navUi.progress?.status == MatchStatus.OFF_ROUTE)
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (remainingMeters != null && route != null) {
                    DriveDistanceChip(remainingMeters, primary = true)
                }
                if (speedKmh != null) {
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = speedKmh.roundToInt().toString(),
                            color = if (speedLimit != null && speedKmh > speedLimit + 3.0) Color(0xFFFF5252) else Color.White,
                            fontSize = 92.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                        Text(
                            text = "km/h",
                            color = Color(0xFF9CA3AF),
                            fontSize = 15.sp,
                            modifier = Modifier.padding(bottom = 14.dp),
                        )
                    }
                }
            }

            if (speedLimit != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .navigationBarsPadding()
                        .padding(end = 14.dp, bottom = 30.dp),
                ) {
                    DriveSpeedLimitSign(speedLimit, overLimit = speedKmh != null && speedKmh > speedLimit + 3.0)
                }
            }

            Text(
                text = "© OpenStreetMap",
                color = Color(0xFF4B5563),
                fontSize = 9.sp,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .navigationBarsPadding()
                    .padding(start = 10.dp, bottom = 6.dp),
            )
        }

        // Non-mirrored subtle controls so the phone can still be operated directly.
        Column(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(
                onClick = onOpenMenu,
                shape = CircleShape,
                color = Color(0x33000000),
                contentColor = Color(0x99FFFFFF),
            ) {
                Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Menu, contentDescription = "Menu")
                }
            }
            if (!navUi.active && hasRoute) {
                Surface(
                    onClick = onStartNavigation,
                    shape = CircleShape,
                    color = Color(0x550B6E4F),
                    contentColor = Color(0xFF8CF0C4),
                ) {
                    Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.PlayArrow, contentDescription = "Iniciar navegação")
                    }
                }
            }
            if (!navUi.active) {
                Surface(
                    onClick = onOpenRouteOverview,
                    shape = CircleShape,
                    color = Color(0x33000000),
                    contentColor = Color(0x99FFFFFF),
                ) {
                    Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.Route, contentDescription = "Rota completa")
                    }
                }
            }
            LiveMapModeButtons(
                mode = liveMapMode,
                onModeChange = onLiveMapModeChange,
                subtle = true,
            )
        }
    }
}

private data class HudMapCamera(
    val center: GeoPoint,
    val zoom: Float = 1f,
    val bearingDegrees: Float = 0f,
    /** Radius kept fixed while the map is free so speed changes do not rescale the user's view. */
    val baseViewRadiusMeters: Double? = null,
)

/** Applies pan / pinch zoom / two-finger rotation around the gesture centroid. */
private fun applyHudMapGesture(
    base: HudMapCamera,
    pan: Offset,
    zoom: Float,
    rotationDegrees: Float,
    centroid: Offset,
    width: Float,
    height: Float,
    viewRadiusMeters: Double,
): HudMapCamera {
    val centerX = width / 2f
    val centerY = height * 0.66f
    val baseScale = (width / (2.0 * viewRadiusMeters)).toFloat() * base.zoom
    if (baseScale <= 1e-4f) return base
    val dx = centroid.x - centerX
    val dy = centroid.y - centerY
    val h0 = Math.toRadians(base.bearingDegrees.toDouble())
    val c0 = cos(h0).toFloat()
    val s0 = sin(h0).toFloat()
    val vx = (dx * c0 - dy * s0) / baseScale
    val vy = (-dx * s0 - dy * c0) / baseScale
    val anchorWorld = LocalTangentPlane(base.center).toGeo(LocalPoint(vx.toDouble(), vy.toDouble()))

    val newBearing = GeoMath.normalizeBearing((base.bearingDegrees - rotationDegrees).toDouble()).toFloat()
    val zoomFactor = if (zoom.isFinite() && zoom > 0f) zoom else 1f
    val newZoom = (base.zoom * zoomFactor).coerceIn(0.35f, 4f)
    val newScale = (width / (2.0 * viewRadiusMeters)).toFloat() * newZoom
    val h1 = Math.toRadians(newBearing.toDouble())
    val c1 = cos(h1).toFloat()
    val s1 = sin(h1).toFloat()
    val dx2 = dx + pan.x
    val dy2 = dy + pan.y
    val vx2 = (dx2 * c1 - dy2 * s1) / newScale
    val vy2 = (-dx2 * s1 - dy2 * c1) / newScale
    val newCenter = LocalTangentPlane(anchorWorld).toGeo(LocalPoint(-vx2.toDouble(), -vy2.toDouble()))
    return HudMapCamera(
        center = newCenter,
        zoom = newZoom,
        bearingDegrees = newBearing,
        baseViewRadiusMeters = viewRadiusMeters,
    )
}

@Composable
private fun HudMapCanvas(
    routeGeometry: List<GeoPoint>?,
    progressMeters: Double,
    currentPoint: GeoPoint?,
    headingDegrees: Float,
    nearbyRoads: List<NearbyRoad>,
    destination: GeoPoint?,
    viewRadiusMeters: Double,
    vehicleKind: String,
    mapMode: LiveMapMode,
    onMapModeChange: (LiveMapMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val lockedCamera = currentPoint?.let {
        HudMapCamera(
            center = it,
            zoom = 1f,
            bearingDegrees = if (mapMode == LiveMapMode.GPS_NORTH_UP) 0f else headingDegrees,
        )
    }
    var freeCamera by remember { mutableStateOf<HudMapCamera?>(null) }
    var lastLockedCamera by remember { mutableStateOf<HudMapCamera?>(null) }
    SideEffect {
        if (mapMode != LiveMapMode.FREE && lockedCamera != null) {
            lastLockedCamera = lockedCamera
        }
    }
    LaunchedEffect(mapMode, currentPoint != null) {
        if (mapMode != LiveMapMode.FREE) {
            freeCamera = null
        } else if (freeCamera == null && currentPoint != null) {
            freeCamera = HudMapCamera(
                center = currentPoint,
                zoom = 1f,
                bearingDegrees = lastLockedCamera?.bearingDegrees ?: headingDegrees,
                baseViewRadiusMeters = viewRadiusMeters,
            )
        }
    }
    val latestMode = rememberUpdatedState(mapMode)
    val latestOnModeChange = rememberUpdatedState(onMapModeChange)
    val latestLockedCamera = rememberUpdatedState(lockedCamera)
    val latestViewRadius = rememberUpdatedState(viewRadiusMeters)
    val gestureModifier = Modifier.pointerInput(Unit) {
        detectTransformGestures { centroid, pan, zoom, rotation ->
            val base = freeCamera ?: latestLockedCamera.value ?: return@detectTransformGestures
            val width = size.width.toFloat()
            val height = size.height.toFloat()
            if (width <= 0f || height <= 0f) return@detectTransformGestures
            freeCamera = applyHudMapGesture(
                base = base,
                pan = pan,
                zoom = zoom,
                rotationDegrees = rotation,
                centroid = centroid,
                width = width,
                height = height,
                viewRadiusMeters = base.baseViewRadiusMeters ?: latestViewRadius.value,
            )
            if (latestMode.value != LiveMapMode.FREE) {
                latestOnModeChange.value(LiveMapMode.FREE)
            }
        }
    }
    val camera = if (mapMode == LiveMapMode.FREE) freeCamera ?: lockedCamera else lockedCamera

    Canvas(modifier = modifier.background(Color.Black).then(gestureModifier)) {
        val activeCamera = camera ?: return@Canvas
        val width = size.width
        val height = size.height
        val centerX = width / 2f
        val centerY = height * 0.66f
        val baseRadius = activeCamera.baseViewRadiusMeters ?: viewRadiusMeters
        val scale = (width / (2.0 * baseRadius)).toFloat() * activeCamera.zoom
        val headingRad = Math.toRadians(activeCamera.bearingDegrees.toDouble())
        val cosH = cos(headingRad).toFloat()
        val sinH = sin(headingRad).toFloat()
        val plane = LocalTangentPlane(activeCamera.center)

        fun project(local: LocalPoint): Offset {
            val lx = local.x.toFloat()
            val ly = local.y.toFloat()
            val right = lx * cosH - ly * sinH
            val forward = lx * sinH + ly * cosH
            return Offset(centerX + right * scale, centerY - forward * scale)
        }

        fun pathFor(points: List<GeoPoint>, maxRadiusMeters: Double): Path {
            val path = Path()
            var open = false
            val maxDistSq = maxRadiusMeters * maxRadiusMeters
            for (p in points) {
                val local = plane.toLocal(p)
                if (local.x * local.x + local.y * local.y > maxDistSq) {
                    open = false
                    continue
                }
                val offset = project(local)
                if (open) path.lineTo(offset.x, offset.y) else {
                    path.moveTo(offset.x, offset.y)
                    open = true
                }
            }
            return path
        }

        val visibleRadius = baseRadius / activeCamera.zoom
        val drawRadius = visibleRadius * 2.4

        // Surrounding roads from the captured OSM corridor, drawn subtly in grey over black.
        nearbyRoads.forEach { road ->
            val path = pathFor(road.points, drawRadius)
            val roadClass = road.roadClass.orEmpty().lowercase()
            val major = roadClass in setOf("motorway", "trunk", "primary", "motorway_link", "trunk_link", "primary_link")
            val secondary = roadClass in setOf("secondary", "tertiary", "secondary_link", "tertiary_link")
            val color = when {
                major -> Color(0xFF6B7280)
                secondary -> Color(0xFF4B5563)
                else -> Color(0xFF343B47)
            }
            val strokeWidth = when {
                major -> 5.5.dp.toPx()
                secondary -> 3.6.dp.toPx()
                else -> 2.4.dp.toPx()
            }
            drawPath(
                path = path,
                color = color,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }

        if (routeGeometry != null && routeGeometry.size >= 2) {
            val total = Polyline.lengthMeters(routeGeometry)
            val progress = progressMeters.coerceIn(0.0, total)
            val basePath = pathFor(routeGeometry, drawRadius)
            // Dark road bed underneath the highlighted route.
            drawPath(
                path = basePath,
                color = Color(0xFF4B5563),
                style = Stroke(width = 30.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            drawPath(
                path = basePath,
                color = Color(0xFF11151B),
                style = Stroke(width = 24.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            // Travelled part: dim dashed-ish grey.
            if (progress > 1.0) {
                val behind = Polyline.slice(routeGeometry, 0.0, progress)
                drawPath(
                    path = pathFor(behind, drawRadius),
                    color = Color(0xFF374151),
                    style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
            // Remaining route ahead: bright cyan with glow.
            if (progress < total - 1.0) {
                val ahead = Polyline.slice(routeGeometry, progress, total)
                val aheadPath = pathFor(ahead, drawRadius)
                drawPath(
                    path = aheadPath,
                    color = Color(0x3300E5FF),
                    style = Stroke(width = 18.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
                drawPath(
                    path = aheadPath,
                    color = Color(0xFF00E5FF),
                    style = Stroke(width = 6.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
            // Destination marker when inside the visible map window.
            val dest = destination
            if (dest != null) {
                val destLocal = plane.toLocal(dest)
                if (destLocal.x * destLocal.x + destLocal.y * destLocal.y <= drawRadius * drawRadius) {
                    val destOffset = project(destLocal)
                    drawCircle(Color.Black, radius = 10.dp.toPx(), center = destOffset)
                    drawCircle(Color(0xFF39D98A), radius = 7.dp.toPx(), center = destOffset)
                    drawCircle(
                        Color.White, radius = 11.dp.toPx(), center = destOffset,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }
        }

        // Low-poly 3D vehicle/pedestrian marker at the current GPS position.
        val gpsPoint = currentPoint
        if (gpsPoint != null) {
            val markerSize = 86.dp.toPx()
            val markerOffset = project(plane.toLocal(gpsPoint))
            if (markerOffset.x >= -markerSize && markerOffset.y >= -markerSize &&
                markerOffset.x <= width + markerSize && markerOffset.y <= height + markerSize
            ) {
                val rotation = headingDegrees - activeCamera.bearingDegrees
                withTransform({ rotate(degrees = rotation, pivot = markerOffset) }) {
                    drawOval(
                        color = Color(0x3300E5FF),
                        topLeft = Offset(markerOffset.x - markerSize * 0.34f, markerOffset.y - markerSize * 0.08f),
                        size = androidx.compose.ui.geometry.Size(markerSize * 0.68f, markerSize * 0.20f),
                    )
                    drawVehicle3D(vehicleKind, markerOffset, markerSize)
                }
            }
        }
    }
}
