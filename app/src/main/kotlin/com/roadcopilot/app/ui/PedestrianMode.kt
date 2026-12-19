package com.roadcopilot.app.ui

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Navigation
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.roadcopilot.app.navigation.NavigationUiState
import com.roadcopilot.navigation.MatchStatus
import com.roadcopilot.road.DriveWarningSelector

/**
 * Minimal symbol HUD for the pedestrian mode: next pedestrian maneuver arrow, hazards, GPS/off-route
 * status and remaining distance. Text is limited to numeric distance chips.
 */
@Composable
fun PedestrianHud(
    navUi: NavigationUiState,
    hasLocation: Boolean,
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
    val route = navUi.route ?: navUi.plannedRoutes.getOrNull(navUi.selectedRouteIndex)
    val remainingMeters = if (navUi.active) {
        navUi.progress?.distanceRemainingMeters ?: route?.distanceMeters
    } else route?.distanceMeters
    val hasRoute = route != null || navUi.plannedRoutes.isNotEmpty()
    val gpsIssue = navUi.active && (navUi.progress?.gpsLost == true || navUi.progress?.status == MatchStatus.OFF_ROUTE)

    Box(modifier.fillMaxSize()) {
        Vehicle3DMarker(
            kind = "pedestrian",
            modifier = Modifier.align(Alignment.Center).size(96.dp),
        )
        Column(
            modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            DriveCircleButton(onClick = onOpenMenu, color = Color(0xB30A121B)) {
                Icon(Icons.Default.Menu, contentDescription = "Menu", tint = Color.White)
            }
            if (!navUi.active && hasRoute) {
                DriveCircleButton(onClick = onStartNavigation, color = Color(0xCC0B6E4F)) {
                    Icon(Icons.Default.PlayArrow, contentDescription = "Iniciar navegação a pé", tint = Color.White)
                }
            }
            if (!navUi.active) {
                DriveCircleButton(onClick = onOpenRouteOverview, color = Color(0xB30A121B)) {
                    Icon(Icons.Outlined.Route, contentDescription = "Rota completa", tint = Color.White)
                }
            }
            if (!hasLocation && !navUi.active) {
                DriveCircleButton(onClick = onRequestLocation, color = Color(0xCC8A5A00)) {
                    Icon(Icons.Outlined.Navigation, contentDescription = "Ativar localização", tint = Color.White)
                }
            }
        }

        if (warnings.nextManeuver != null || warnings.hazards.isNotEmpty() || gpsIssue) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 8.dp, start = 62.dp, end = 62.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                warnings.nextManeuver?.let { maneuver ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        ManeuverSign(maneuver, size = 62.dp)
                        DriveDistanceChip(maneuver.distanceMeters, primary = true)
                    }
                }
                warnings.hazards.forEach { DriveHazardBadge(it) }
                if (gpsIssue) DriveStatusBadge(offRoute = navUi.progress?.status == MatchStatus.OFF_ROUTE)
            }
        }

        if (remainingMeters != null && hasRoute) {
            Column(
                modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 12.dp, bottom = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                PedestrianDestinationSign(size = 46.dp)
                DriveDistanceChip(remainingMeters, primary = true)
            }
        }

        if (navUi.simulation) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .navigationBarsPadding()
                    .padding(start = 14.dp, bottom = 38.dp)
                    .size(12.dp)
                    .background(Color(0xFFFFB300), androidx.compose.foundation.shape.CircleShape),
            )
        }
    }
}

@Composable
private fun PedestrianDestinationSign(size: Dp) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        drawCircle(Color(0xFF0B6E4F), radius = w * 0.48f, center = Offset(w * 0.5f, h * 0.5f))
        drawCircle(Color.White, radius = w * 0.48f, center = Offset(w * 0.5f, h * 0.5f), style = Stroke(width = w * 0.055f))
        drawLine(Color.White, Offset(w * 0.36f, h * 0.26f), Offset(w * 0.36f, h * 0.74f), strokeWidth = w * 0.07f, cap = StrokeCap.Round)
        val flag = Path().apply {
            moveTo(w * 0.36f, h * 0.28f)
            lineTo(w * 0.68f, h * 0.36f)
            lineTo(w * 0.36f, h * 0.47f)
            close()
        }
        drawPath(flag, Color.White)
    }
}
