package com.roadcopilot.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Navigation
import androidx.compose.material.icons.outlined.OpenWith
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.roadcopilot.app.navigation.NavigationUiState
import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.curve.CurveDirection
import com.roadcopilot.design.curveCategoryColor
import com.roadcopilot.hazard.HazardSeverity
import com.roadcopilot.hazard.HazardType
import com.roadcopilot.navigation.MatchStatus
import com.roadcopilot.road.DriveCurveWarning
import com.roadcopilot.road.DriveHazardWarning
import com.roadcopilot.road.DriveManeuverWarning
import com.roadcopilot.road.DriveWarningSelector
import com.roadcopilot.routing.ManeuverModifier
import com.roadcopilot.routing.ManeuverType
import com.roadcopilot.vehicle.SpeedState
import com.roadcopilot.vehicle.VehicleType
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private val DriveAmber = Color(0xFFFFB300)
private val DriveRed = Color(0xFFD32F2F)
private val DriveDark = Color(0xB30A121B)
private val DriveCream = Color(0xFFFFF3C4)

internal fun vehicleIconKind(type: VehicleType?): String = when (type) {
    VehicleType.CAR -> "car"
    VehicleType.VAN -> "van"
    VehicleType.TRUCK -> "truck"
    VehicleType.MOTORCYCLE -> "motorcycle"
    VehicleType.BICYCLE -> "bicycle"
    VehicleType.E_BIKE -> "ebike"
    VehicleType.E_SCOOTER -> "escooter"
    null -> "car"
}

internal fun vehicleIconImageName(type: VehicleType?): String = "rc-vehicle-${vehicleIconKind(type)}"

/** Generates a top-down vehicle marker bitmap (forward is up) for the MapLibre symbol layer. */
internal fun createVehicleMarkerBitmap(kind: String): Bitmap {
    val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bitmap)
    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 4.5f; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    val white = AndroidColor.WHITE
    val dark = AndroidColor.parseColor("#111C2A")
    val bodyColor = AndroidColor.parseColor(
        when (kind) {
            "car" -> "#2F8FFF"
            "van" -> "#39D98A"
            "truck" -> "#FFB300"
            "motorcycle" -> "#FF5A5F"
            "bicycle" -> "#9BE564"
            "ebike" -> "#39D98A"
            else -> "#6FE7FF"
        },
    )
    fun body(rect: RectF, radius: Float, color: Int = bodyColor) {
        fill.color = color
        canvas.drawRoundRect(rect, radius, radius, fill)
        stroke.color = white
        canvas.drawRoundRect(rect, radius, radius, stroke)
    }
    fun glass(rect: RectF, radius: Float) {
        fill.color = dark
        canvas.drawRoundRect(rect, radius, radius, fill)
        stroke.color = white
        stroke.strokeWidth = 2.5f
        canvas.drawRoundRect(rect, radius, radius, stroke)
        stroke.strokeWidth = 4.5f
    }
    fun light(x: Float, y: Float, color: Int) {
        fill.color = color
        canvas.drawCircle(x, y, 3.2f, fill)
    }
    when (kind) {
        "pedestrian" -> {
            fill.color = AndroidColor.parseColor("#0EA5E9")
            canvas.drawCircle(48f, 48f, 41f, fill)
            stroke.color = white
            stroke.strokeWidth = 5f
            canvas.drawCircle(48f, 48f, 41f, stroke)
            fill.color = white
            canvas.drawCircle(48f, 30f, 7f, fill)
            stroke.color = white
            stroke.strokeWidth = 6f
            canvas.drawLine(48f, 39f, 48f, 58f, stroke)
            canvas.drawLine(48f, 45f, 36f, 51f, stroke)
            canvas.drawLine(48f, 45f, 60f, 49f, stroke)
            canvas.drawLine(48f, 58f, 40f, 73f, stroke)
            canvas.drawLine(48f, 58f, 57f, 72f, stroke)
        }
        "truck" -> {
            body(RectF(19f, 42f, 77f, 89f), 6f, AndroidColor.parseColor("#E0A100"))
            stroke.color = white
            canvas.drawLine(28f, 56f, 68f, 56f, stroke)
            canvas.drawLine(28f, 74f, 68f, 74f, stroke)
            body(RectF(25f, 8f, 71f, 47f), 8f)
            glass(RectF(30f, 16f, 66f, 31f), 4f)
            light(32f, 13f, AndroidColor.YELLOW)
            light(64f, 13f, AndroidColor.YELLOW)
        }
        "van" -> {
            body(RectF(21f, 10f, 75f, 87f), 10f)
            glass(RectF(26f, 19f, 70f, 36f), 5f)
            fill.color = dark
            canvas.drawRoundRect(RectF(27f, 45f, 69f, 54f), 3f, 3f, fill)
            canvas.drawRoundRect(RectF(27f, 62f, 69f, 73f), 3f, 3f, fill)
            light(31f, 14f, AndroidColor.YELLOW)
            light(65f, 14f, AndroidColor.YELLOW)
        }
        "motorcycle" -> {
            fill.color = dark
            canvas.drawCircle(48f, 20f, 9f, fill)
            canvas.drawCircle(48f, 77f, 10f, fill)
            stroke.color = white
            canvas.drawCircle(48f, 20f, 9f, stroke)
            canvas.drawCircle(48f, 77f, 10f, stroke)
            body(RectF(40f, 25f, 56f, 73f), 7f)
            stroke.color = white
            canvas.drawLine(29f, 28f, 67f, 28f, stroke)
            light(48f, 10f, AndroidColor.YELLOW)
        }
        "bicycle", "ebike" -> {
            stroke.color = white
            stroke.strokeWidth = 4f
            canvas.drawCircle(48f, 20f, 11f, stroke)
            canvas.drawCircle(48f, 78f, 11f, stroke)
            stroke.color = bodyColor
            canvas.drawLine(48f, 20f, 48f, 78f, stroke)
            stroke.color = white
            canvas.drawLine(29f, 23f, 67f, 23f, stroke)
            canvas.drawLine(38f, 70f, 58f, 70f, stroke)
            if (kind == "ebike") {
                fill.color = bodyColor
                canvas.drawRoundRect(RectF(42f, 44f, 54f, 62f), 3f, 3f, fill)
            }
            fill.color = AndroidColor.YELLOW
            canvas.drawCircle(48f, 8f, 2.6f, fill)
        }
        "escooter" -> {
            fill.color = dark
            canvas.drawCircle(48f, 17f, 7f, fill)
            canvas.drawCircle(48f, 80f, 7f, fill)
            stroke.color = white
            canvas.drawCircle(48f, 17f, 7f, stroke)
            canvas.drawCircle(48f, 80f, 7f, stroke)
            body(RectF(42f, 33f, 54f, 70f), 4f)
            stroke.color = white
            canvas.drawLine(48f, 17f, 48f, 33f, stroke)
            canvas.drawLine(32f, 17f, 64f, 17f, stroke)
            light(48f, 8f, AndroidColor.YELLOW)
        }
        else -> {
            body(RectF(23f, 13f, 73f, 85f), 15f)
            glass(RectF(29f, 29f, 67f, 46f), 5f)
            glass(RectF(31f, 65f, 65f, 75f), 4f)
            light(31f, 19f, AndroidColor.YELLOW)
            light(65f, 19f, AndroidColor.YELLOW)
            fill.color = AndroidColor.parseColor("#90FFFFFF")
            canvas.drawRoundRect(RectF(44f, 48f, 52f, 63f), 3f, 3f, fill)
        }
    }
    return bitmap
}

@Composable
fun DriveHud(
    navUi: NavigationUiState,
    speedState: SpeedState,
    fallbackSpeedKmh: Double?,
    hasLocation: Boolean,
    liveMapMode: LiveMapMode,
    onLiveMapModeChange: (LiveMapMode) -> Unit,
    onRequestLocation: () -> Unit,
    onOpenMenu: () -> Unit,
    onOpenRouteOverview: () -> Unit,
    onStartNavigation: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val progressMeters = navUi.progress?.progressMeters ?: navUi.snapshot.progressMeters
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
    val currentSpeed = speedState.activeSpeedKmh ?: fallbackSpeedKmh ?: if (navUi.active) navUi.gpsSpeedKmh else null
    val speedLimit = warnings.speedLimitKph
    val gpsIssue = navUi.active && (navUi.progress?.gpsLost == true || navUi.progress?.status == MatchStatus.OFF_ROUTE)
    val hasRoute = navUi.route != null || navUi.plannedRoutes.isNotEmpty()

    Box(modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            DriveCircleButton(onClick = onOpenMenu, color = DriveDark) {
                Icon(Icons.Default.Menu, contentDescription = "Menu", tint = Color.White)
            }
            if (!navUi.active && hasRoute) {
                DriveCircleButton(onClick = onStartNavigation, color = Color(0xCC0B6E4F)) {
                    Icon(Icons.Default.PlayArrow, contentDescription = "Iniciar navegação", tint = Color.White)
                }
            }
            if (!navUi.active) {
                DriveCircleButton(onClick = onOpenRouteOverview, color = DriveDark) {
                    Icon(Icons.Outlined.Route, contentDescription = "Rota completa", tint = Color.White)
                }
            }
            if (!hasLocation && !navUi.active) {
                DriveCircleButton(onClick = onRequestLocation, color = Color(0xCC8A5A00)) {
                    Icon(Icons.Outlined.Navigation, contentDescription = "Ativar localização", tint = Color.White)
                }
            }
            LiveMapModeButtons(
                mode = liveMapMode,
                onModeChange = onLiveMapModeChange,
            )
        }

        if (warnings.nextCurve != null || warnings.hazards.isNotEmpty() || warnings.nextManeuver != null || gpsIssue) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 8.dp, start = 62.dp, end = 62.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                warnings.nextCurve?.let { DriveCurveBadge(it, primary = true) }
                warnings.nextCounterCurve?.let { DriveCurveBadge(it, primary = false) }
                warnings.hazards.forEach { DriveHazardBadge(it) }
                warnings.nextManeuver?.let { DriveManeuverBadge(it) }
                if (gpsIssue) DriveStatusBadge(offRoute = navUi.progress?.status == MatchStatus.OFF_ROUTE)
            }
        }

        Row(
            modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 12.dp, bottom = 32.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (currentSpeed != null) DriveCurrentSpeed(currentSpeed, overLimit = speedLimit != null && currentSpeed > speedLimit + 3.0)
            if (speedLimit != null) DriveSpeedLimitSign(speedLimit, overLimit = currentSpeed != null && currentSpeed > speedLimit + 3.0)
        }

        if (navUi.simulation) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .navigationBarsPadding()
                    .padding(start = 14.dp, bottom = 38.dp)
                    .size(12.dp)
                    .background(DriveAmber, CircleShape),
            )
        }
    }
}

@Composable
internal fun DriveCircleButton(onClick: () -> Unit, color: Color, content: @Composable () -> Unit) {
    Surface(onClick = onClick, shape = CircleShape, color = color, contentColor = Color.White, shadowElevation = 2.dp) {
        Box(modifier = Modifier.size(44.dp), contentAlignment = Alignment.Center) { content() }
    }
}

/**
 * Three live-map camera modes shared by Conduzir and HUD:
 * GPS heading-up lock, GPS north-up lock, and free pan/zoom/rotate navigation.
 */
@Composable
internal fun LiveMapModeButtons(
    mode: LiveMapMode,
    onModeChange: (LiveMapMode) -> Unit,
    modifier: Modifier = Modifier,
    subtle: Boolean = false,
) {
    val items = listOf(
        Triple(LiveMapMode.GPS_HEADING_UP, Icons.Outlined.Navigation, "GPS bloqueado — orientação pelo movimento"),
        Triple(LiveMapMode.GPS_NORTH_UP, Icons.Outlined.Explore, "GPS bloqueado — mapa orientado a norte"),
        Triple(LiveMapMode.FREE, Icons.Outlined.OpenWith, "Mapa livre — arrastar, rodar e ampliar"),
    )
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        items.forEach { (itemMode, icon, description) ->
            val selected = mode == itemMode
            val background = when {
                selected && subtle -> Color(0x9900B8D4)
                selected -> Color(0xCC1565C0)
                subtle -> Color(0x33000000)
                else -> DriveDark
            }
            val foreground = when {
                selected -> Color.White
                subtle -> Color(0xCCFFFFFF)
                else -> Color.White
            }
            Surface(
                onClick = { onModeChange(itemMode) },
                shape = CircleShape,
                color = background,
                contentColor = foreground,
                shadowElevation = if (subtle) 0.dp else 2.dp,
            ) {
                Box(
                    modifier = Modifier.size(if (subtle) 40.dp else 44.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, contentDescription = description, modifier = Modifier.size(if (subtle) 20.dp else 22.dp))
                }
            }
        }
    }
}

@Composable
internal fun DriveCurveBadge(warning: DriveCurveWarning, primary: Boolean) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        CurveWarningSign(
            direction = warning.direction,
            strength = warning.strength,
            size = if (primary) 60.dp else 45.dp,
            alpha = if (primary) 1f else 0.92f,
        )
        CurveStrengthPips(strength = warning.strength, category = warning.category, width = if (primary) 48.dp else 36.dp)
        if (primary || warning.distanceMeters <= 2_000.0) {
            DriveDistanceChip(warning.distanceMeters, primary)
        }
    }
}

@Composable
private fun CurveWarningSign(direction: CurveDirection, strength: Int, size: Dp, alpha: Float) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val triangle = Path().apply {
            moveTo(w * 0.50f, h * 0.13f)
            lineTo(w * 0.89f, h * 0.85f)
            lineTo(w * 0.11f, h * 0.85f)
            close()
        }
        drawPath(triangle, color = DriveCream.copy(alpha = alpha))
        drawPath(
            triangle,
            color = DriveRed.copy(alpha = alpha),
            style = Stroke(width = w * 0.105f, join = StrokeJoin.Round, cap = StrokeCap.Round),
        )
        val dir = if (direction == CurveDirection.LEFT) -1f else 1f
        val factor = strength.coerceIn(1, 5) / 5f
        val start = Offset(w * 0.50f, h * 0.75f)
        val stem = Offset(w * 0.50f, h * 0.56f)
        val control = Offset(w * 0.50f, h * 0.42f)
        val tip = Offset(w * (0.50f + dir * (0.06f + 0.19f * factor)), h * (0.45f - 0.03f * factor))
        val arrow = Path().apply {
            moveTo(start.x, start.y)
            lineTo(stem.x, stem.y)
            quadraticTo(control.x, control.y, tip.x, tip.y)
        }
        val arrowColor = Color(0xFF111827).copy(alpha = alpha)
        drawPath(
            arrow,
            color = arrowColor,
            style = Stroke(width = w * 0.075f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        val dx = tip.x - control.x
        val dy = tip.y - control.y
        val len = sqrt(dx * dx + dy * dy).coerceAtLeast(1e-3f)
        val ux = dx / len
        val uy = dy / len
        val headLen = w * 0.13f
        val angle = 28.0 * Math.PI / 180.0
        val sinA = sin(angle).toFloat()
        val cosA = cos(angle).toFloat()
        val leftX = tip.x - (ux * cosA - uy * sinA) * headLen
        val leftY = tip.y - (uy * cosA + ux * sinA) * headLen
        val rightX = tip.x - (ux * cosA + uy * sinA) * headLen
        val rightY = tip.y - (uy * cosA - ux * sinA) * headLen
        val head = Path().apply {
            moveTo(leftX, leftY); lineTo(tip.x, tip.y); lineTo(rightX, rightY)
        }
        drawPath(
            head,
            color = arrowColor,
            style = Stroke(width = w * 0.075f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
private fun CurveStrengthPips(strength: Int, category: CurveCategory, width: Dp) {
    val lit = curveCategoryColor(category)
    Canvas(modifier = Modifier.size(width = width, height = 7.dp)) {
        val gap = 2.5f
        val segment = (size.width - gap * 4) / 5f
        for (i in 0 until 5) {
            val x = i * (segment + gap)
            val color = if (i < strength) lit else Color(0x55FFFFFF)
            drawRoundRect(
                color = color,
                topLeft = Offset(x, 1.5f),
                size = androidx.compose.ui.geometry.Size(segment, size.height - 3f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(2f, 2f),
            )
        }
    }
}

@Composable
internal fun DriveDistanceChip(meters: Double, primary: Boolean) {
    val text = when {
        meters <= 0.5 -> "0 m"
        meters >= 1000.0 -> String.format(Locale.US, "%.1f km", meters / 1000.0)
        else -> "${meters.roundToInt()} m"
    }
    Text(
        text = text,
        color = Color.White,
        fontSize = if (primary) 11.sp else 9.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        modifier = Modifier
            .background(DriveDark, RoundedCornerShape(6.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    )
}

@Composable
internal fun DriveHazardBadge(hazard: DriveHazardWarning) {
    val border = when (hazard.severity) {
        HazardSeverity.CRITICAL, HazardSeverity.HIGH -> DriveRed
        HazardSeverity.MEDIUM -> Color(0xFFF57C00)
        else -> DriveAmber
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        HazardWarningSign(type = hazard.type, border = border, size = 48.dp)
        DriveDistanceChip(hazard.distanceMeters, primary = false)
    }
}

@Composable
private fun HazardWarningSign(type: HazardType, border: Color, size: Dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val triangle = Path().apply {
            moveTo(w * 0.50f, h * 0.12f)
            lineTo(w * 0.90f, h * 0.86f)
            lineTo(w * 0.10f, h * 0.86f)
            close()
        }
        drawPath(triangle, color = DriveCream)
        drawPath(
            triangle, color = border,
            style = Stroke(width = w * 0.105f, join = StrokeJoin.Round, cap = StrokeCap.Round),
        )
        val ink = Color(0xFF111827)
        val sw = w * 0.065f
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(ink, Offset(x1 * w, y1 * h), Offset(x2 * w, y2 * h), strokeWidth = sw, cap = StrokeCap.Round)
        fun dot(x: Float, y: Float, r: Float = 0.04f) = drawCircle(ink, radius = r * w, center = Offset(x * w, y * h))
        when (type) {
            HazardType.FORD, HazardType.FLOOD_PRONE_CROSSING, HazardType.MUD_ROAD -> {
                line(0.30f, 0.62f, 0.70f, 0.62f)
                line(0.32f, 0.72f, 0.68f, 0.72f)
                line(0.36f, 0.52f, 0.64f, 0.52f)
            }
            HazardType.STEEP_DESCENT, HazardType.STEEP_CLIMB, HazardType.ABRUPT_GRADIENT_CHANGE,
            HazardType.DESCENT_BEFORE_SHARP_CURVE, HazardType.MOUNTAIN_ROAD -> {
                line(0.30f, 0.68f, 0.70f, 0.52f)
                line(0.50f, 0.40f, 0.50f, 0.60f)
                line(0.42f, 0.53f, 0.50f, 0.61f)
                line(0.58f, 0.53f, 0.50f, 0.61f)
            }
            HazardType.FALLING_ROCKS, HazardType.LANDSLIDE, HazardType.CLIFF -> {
                line(0.30f, 0.72f, 0.62f, 0.38f)
                dot(0.58f, 0.58f, 0.04f); dot(0.68f, 0.68f, 0.045f); dot(0.50f, 0.68f, 0.035f)
            }
            HazardType.NARROW_BRIDGE, HazardType.NARROW_ROAD, HazardType.SINGLE_LANE_ROAD -> {
                line(0.38f, 0.54f, 0.38f, 0.74f)
                line(0.62f, 0.54f, 0.62f, 0.74f)
                line(0.50f, 0.44f, 0.50f, 0.74f)
            }
            HazardType.RAILWAY_CROSSING -> {
                line(0.34f, 0.46f, 0.66f, 0.76f)
                line(0.66f, 0.46f, 0.34f, 0.76f)
            }
            HazardType.PEDESTRIAN_CROSSING -> {
                dot(0.50f, 0.40f, 0.045f)
                line(0.50f, 0.46f, 0.50f, 0.64f)
                line(0.50f, 0.52f, 0.38f, 0.62f)
                line(0.50f, 0.52f, 0.62f, 0.58f)
                line(0.50f, 0.64f, 0.40f, 0.78f)
                line(0.50f, 0.64f, 0.60f, 0.78f)
            }
            HazardType.GRAVEL_ROAD, HazardType.UNPAVED_ROAD, HazardType.COBBLESTONE_ROAD,
            HazardType.SAND_ROAD, HazardType.POOR_SURFACE, HazardType.SPEED_BUMP -> {
                line(0.34f, 0.68f, 0.40f, 0.54f)
                line(0.44f, 0.70f, 0.50f, 0.52f)
                line(0.54f, 0.70f, 0.60f, 0.54f)
                line(0.64f, 0.68f, 0.69f, 0.58f)
            }
            HazardType.ANIMAL_CROSSING -> {
                dot(0.50f, 0.62f, 0.075f)
                line(0.42f, 0.64f, 0.36f, 0.76f)
                line(0.58f, 0.64f, 0.64f, 0.76f)
                line(0.44f, 0.56f, 0.34f, 0.48f)
                line(0.56f, 0.56f, 0.66f, 0.48f)
            }
            else -> {
                line(0.50f, 0.42f, 0.50f, 0.66f)
                dot(0.50f, 0.76f, 0.045f)
            }
        }
    }
}

@Composable
internal fun DriveManeuverBadge(maneuver: DriveManeuverWarning) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        ManeuverSign(maneuver, size = 46.dp)
        DriveDistanceChip(maneuver.distanceMeters, primary = false)
    }
}

@Composable
internal fun ManeuverSign(maneuver: DriveManeuverWarning, size: Dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        drawCircle(Color(0xFF1565C0), radius = w * 0.49f, center = Offset(w * 0.5f, h * 0.5f))
        drawCircle(Color.White, radius = w * 0.49f, center = Offset(w * 0.5f, h * 0.5f), style = Stroke(width = w * 0.055f))
        val white = Color.White
        val sw = w * 0.095f
        fun arrowHead(tip: Offset, dirX: Float, dirY: Float) {
            val len = w * 0.16f
            val ang = 30.0 * Math.PI / 180.0
            val sinA = sin(ang).toFloat()
            val cosA = cos(ang).toFloat()
            val lx = tip.x - (dirX * cosA - dirY * sinA) * len
            val ly = tip.y - (dirY * cosA + dirX * sinA) * len
            val rx = tip.x - (dirX * cosA + dirY * sinA) * len
            val ry = tip.y - (dirY * cosA - dirX * sinA) * len
            val p = Path().apply { moveTo(lx, ly); lineTo(tip.x, tip.y); lineTo(rx, ry) }
            drawPath(p, white, style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        val mod = maneuver.modifier
        val type = maneuver.type
        if (type == ManeuverType.ARRIVE) {
            drawLine(white, Offset(w * 0.40f, h * 0.28f), Offset(w * 0.40f, h * 0.74f), strokeWidth = sw, cap = StrokeCap.Round)
            val flag = Path().apply {
                moveTo(w * 0.40f, h * 0.30f); lineTo(w * 0.70f, h * 0.36f); lineTo(w * 0.40f, h * 0.46f); close()
            }
            drawPath(flag, white)
        } else if (type == ManeuverType.ROUNDABOUT || type == ManeuverType.EXIT_ROUNDABOUT) {
            drawArc(
                color = white, startAngle = 35f, sweepAngle = 285f, useCenter = false,
                topLeft = Offset(w * 0.25f, h * 0.25f), size = androidx.compose.ui.geometry.Size(w * 0.5f, h * 0.5f),
                style = Stroke(width = sw, cap = StrokeCap.Round),
            )
            arrowHead(Offset(w * 0.68f, h * 0.36f), 0.3f, -0.95f)
        } else if (mod == ManeuverModifier.U_TURN || type == ManeuverType.U_TURN) {
            val p = Path().apply {
                moveTo(w * 0.34f, h * 0.72f)
                lineTo(w * 0.34f, h * 0.46f)
                cubicTo(w * 0.34f, h * 0.28f, w * 0.66f, h * 0.28f, w * 0.66f, h * 0.46f)
                lineTo(w * 0.66f, h * 0.58f)
            }
            drawPath(p, white, style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
            arrowHead(Offset(w * 0.66f, h * 0.66f), 0f, 1f)
        } else if (mod == ManeuverModifier.LEFT || mod == ManeuverModifier.SLIGHT_LEFT || mod == ManeuverModifier.SHARP_LEFT) {
            val p = Path().apply {
                moveTo(w * 0.52f, h * 0.76f); lineTo(w * 0.52f, h * 0.50f); lineTo(w * 0.30f, h * 0.50f)
            }
            drawPath(p, white, style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
            arrowHead(Offset(w * 0.24f, h * 0.50f), -1f, 0f)
        } else if (mod == ManeuverModifier.RIGHT || mod == ManeuverModifier.SLIGHT_RIGHT || mod == ManeuverModifier.SHARP_RIGHT) {
            val p = Path().apply {
                moveTo(w * 0.48f, h * 0.76f); lineTo(w * 0.48f, h * 0.50f); lineTo(w * 0.70f, h * 0.50f)
            }
            drawPath(p, white, style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
            arrowHead(Offset(w * 0.76f, h * 0.50f), 1f, 0f)
        } else {
            val p = Path().apply { moveTo(w * 0.50f, h * 0.76f); lineTo(w * 0.50f, h * 0.28f) }
            drawPath(p, white, style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
            arrowHead(Offset(w * 0.50f, h * 0.24f), 0f, -1f)
        }
    }
}

@Composable
internal fun DriveStatusBadge(offRoute: Boolean) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Canvas(modifier = Modifier.size(46.dp)) {
            val w = this.size.width
            val h = this.size.height
            val color = if (offRoute) DriveRed else Color(0xFFF57C00)
            drawCircle(color, radius = w * 0.46f, center = Offset(w * 0.5f, h * 0.5f))
            drawCircle(Color.White, radius = w * 0.46f, center = Offset(w * 0.5f, h * 0.5f), style = Stroke(width = w * 0.055f))
            drawLine(Color.White, Offset(w * 0.5f, h * 0.26f), Offset(w * 0.5f, h * 0.58f), strokeWidth = w * 0.10f, cap = StrokeCap.Round)
            drawCircle(Color.White, radius = w * 0.055f, center = Offset(w * 0.5f, h * 0.73f))
        }
    }
}

@Composable
private fun DriveCurrentSpeed(speedKmh: Double, overLimit: Boolean) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .background(DriveDark, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = speedKmh.roundToInt().toString(),
            color = if (overLimit) Color(0xFFFF6B6B) else Color.White,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        Text(
            text = "km/h",
            color = Color(0xCCFFFFFF),
            fontSize = 8.sp,
            maxLines = 1,
        )
    }
}

@Composable
internal fun DriveSpeedLimitSign(limitKph: Double, overLimit: Boolean) {
    val border = if (overLimit) Color(0xFFFF1744) else Color(0xFFD50000)
    Box(modifier = Modifier.size(58.dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val radius = size.minDimension * 0.47f
            drawCircle(Color.White, radius = radius, center = Offset(size.width / 2f, size.height / 2f))
            drawCircle(border, radius = radius, center = Offset(size.width / 2f, size.height / 2f), style = Stroke(width = size.minDimension * 0.095f))
        }
        Text(
            text = limitKph.roundToInt().toString(),
            color = Color(0xFF111827),
            fontSize = 19.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
        )
    }
}
