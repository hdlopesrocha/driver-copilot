package com.roadcopilot.app.navigation

import com.roadcopilot.auto.CarGeoPoint
import com.roadcopilot.auto.CarNavigationState
import com.roadcopilot.copilot.CopilotSnapshot
import com.roadcopilot.geo.Polyline
import com.roadcopilot.hazard.HazardType
import com.roadcopilot.navigation.NavigationSnapshot
import com.roadcopilot.navigation.NavigationState
import com.roadcopilot.navigation.RouteProgress
import com.roadcopilot.road.RouteAnalysis
import com.roadcopilot.routing.Route
import kotlin.math.roundToInt

data class AutoNavigationInputs(
    val snapshot: NavigationSnapshot?,
    val progress: RouteProgress? = null,
    val analysis: RouteAnalysis? = null,
    val route: Route? = null,
    val copilotSnapshot: CopilotSnapshot? = null,
    val destinationName: String? = null,
    val profileName: String? = null,
    val active: Boolean = false,
    val speedKmh: Double? = null,
    val speedSourceLabel: String? = null,
    val nowMillis: Long = 0L,
    val previousAlertHazardId: String? = null,
    val maxRoutePoints: Int = 160,
)

data class AutoNavigationMapping(
    val state: CarNavigationState,
    val alertHazardId: String?,
)

/**
 * Pure mapping from the authoritative navigation snapshot/copilot snapshot to the Android Auto
 * bridge state. Keeping this independent of Android services allows deterministic unit tests for
 * off-route/degraded/arrival suppression and Bluetooth/car publication consistency.
 */
object CarNavigationStateMapper {
    fun map(inputs: AutoNavigationInputs): AutoNavigationMapping {
        val snapshot = inputs.snapshot
        val route = inputs.route
        val analysis = inputs.analysis
        if (!inputs.active || snapshot == null || route == null || analysis == null) {
            return AutoNavigationMapping(CarNavigationState(active = false), inputs.previousAlertHazardId)
        }
        val total = snapshot.routeDistanceMeters.coerceAtLeast(1.0)
        val remaining = snapshot.remainingRouteDistanceMeters.coerceAtLeast(0.0)
        val remainingTime = route.durationSeconds * (remaining / total).coerceIn(0.0, 1.0)
        val simplified = Polyline.simplifyToMaxPoints(route.geometry, inputs.maxRoutePoints)
        val curveUi = inputs.copilotSnapshot?.nextCurve
        val hazardUi = inputs.copilotSnapshot?.nextHazard
        val nextCurveOffset = curveUi?.let { c ->
            analysis.curves.firstOrNull { it.id == c.curveId }?.entryOffsetMeters
                ?: (snapshot.distanceAlongRouteMeters + c.distanceToEntryMeters).coerceIn(0.0, total)
        }
        val nextHazardOffset = hazardUi?.let { h ->
            analysis.hazards.firstOrNull { it.id == h.hazardId }?.startOffsetMeters
                ?: (snapshot.distanceAlongRouteMeters + h.distanceMeters).coerceIn(0.0, total)
        }
        val curveText = curveUi?.let { c ->
            val word = curveCategoryLabelPt(c.category).lowercase()
            val dir = if (c.direction == com.roadcopilot.curve.CurveDirection.RIGHT) "direita" else "esquerda"
            val dist = if (c.insideCurve) "agora" else "${c.distanceToEntryMeters.roundToInt()} m"
            "Curva $word à $dir em $dist"
        }
        val hazardText = hazardUi?.let { h ->
            val phrase = hazardPhrasePt(h.type, h.explicitlyMapped)
            "${phrase.replaceFirstChar { it.uppercase() }} a ${h.distanceMeters.roundToInt()} m"
        }
        val arrived = snapshot.state == NavigationState.ARRIVED || snapshot.arrived
        val guidanceValid = snapshot.state in setOf(
            NavigationState.NAVIGATING, NavigationState.RECOVERING, NavigationState.GPS_DEGRADED,
        ) && !snapshot.deadReckoned && !arrived
        val maneuver = if (guidanceValid) snapshot.nextManeuver else null
        val instruction = when {
            arrived -> "Chegou ao destino"
            snapshot.state == NavigationState.OFF_ROUTE || snapshot.state == NavigationState.REROUTING -> "Fora da rota, a recalcular"
            guidanceValid -> maneuver?.instruction ?: "Siga em frente"
            else -> "Siga em frente"
        }
        var alertId = snapshot.routeGeneration
        var alertTitle: String? = null
        var alertText: String? = null
        var resultingAlertHazardId = inputs.previousAlertHazardId
        if (!arrived && hazardUi != null && hazardUi.distanceMeters <= 450.0 &&
            (hazardUi.severity == "HIGH" || hazardUi.severity == "CRITICAL") &&
            hazardUi.hazardId != inputs.previousAlertHazardId
        ) {
            resultingAlertHazardId = hazardUi.hazardId
            alertId = hazardUi.hazardId.hashCode().toLong()
            alertTitle = "Perigo na estrada"
            alertText = hazardText
        } else {
            alertId = snapshot.routeGeneration * 1_000L + 1
        }
        val speedKmh = inputs.speedKmh?.takeIf { it.isFinite() } ?: (snapshot.speedMps * 3.6)
        val state = CarNavigationState(
            active = true,
            destinationName = inputs.destinationName,
            instruction = instruction,
            distanceToManeuverMeters = if (guidanceValid) snapshot.distanceToNextManeuverMeters else null,
            remainingDistanceMeters = remaining,
            remainingDurationSeconds = remainingTime,
            etaMillis = if (arrived) inputs.nowMillis else inputs.nowMillis + (remainingTime * 1000).toLong(),
            speedKmh = speedKmh,
            speedLimitKmh = analysis.speedLimitAt(snapshot.distanceAlongRouteMeters),
            speedSourceLabel = inputs.speedSourceLabel,
            nextCurveText = if (arrived) null else curveText,
            nextCurveFraction = if (arrived) null else nextCurveOffset?.let { (it / total).toFloat().coerceIn(0f, 1f) },
            nextHazardText = if (arrived) null else hazardText,
            nextHazardFraction = if (arrived) null else nextHazardOffset?.let { (it / total).toFloat().coerceIn(0f, 1f) },
            routeGeometry = simplified.map { CarGeoPoint(it.latitude, it.longitude) },
            routeDistanceMeters = total,
            progressMeters = snapshot.distanceAlongRouteMeters,
            currentRoadName = snapshot.currentRoadName ?: inputs.progress?.currentRoadName,
            profileName = inputs.profileName,
            alertId = alertId,
            alertTitle = alertTitle,
            alertText = alertText,
        )
        return AutoNavigationMapping(state, resultingAlertHazardId)
    }

    private fun curveCategoryLabelPt(category: com.roadcopilot.curve.CurveCategory): String = when (category) {
        com.roadcopilot.curve.CurveCategory.VERY_SLIGHT -> "Muito ligeira"
        com.roadcopilot.curve.CurveCategory.SLIGHT -> "Ligeira"
        com.roadcopilot.curve.CurveCategory.MODERATE -> "Moderada"
        com.roadcopilot.curve.CurveCategory.SHARP -> "Apertada"
        com.roadcopilot.curve.CurveCategory.VERY_SHARP -> "Muito apertada"
    }

    fun hazardPhrasePt(type: HazardType, explicit: Boolean): String = when (type) {
        HazardType.NARROW_BRIDGE -> "ponte estreita"
        HazardType.NARROW_ROAD -> "estrada estreita"
        HazardType.RAILWAY_CROSSING -> "passagem de nível"
        HazardType.STEEP_DESCENT -> "descida acentuada"
        HazardType.STEEP_CLIMB -> "subida acentuada"
        HazardType.HAIRPIN -> "curva em gancho"
        HazardType.SHARP_BEND -> "curva apertada"
        HazardType.DESCENT_BEFORE_SHARP_CURVE -> "descida antes de curva apertada"
        HazardType.ANIMAL_CROSSING -> if (explicit) "zona com passagem de animais" else "possível passagem de animais"
        HazardType.FALLING_ROCKS -> "zona com risco de queda de pedras"
        HazardType.LANDSLIDE -> "zona com risco de deslizamento"
        HazardType.TUNNEL -> "túnel"
        HazardType.FORD -> "vau"
        HazardType.ROADWORKS -> "zona de obras"
        HazardType.GRAVEL_ROAD -> "piso de gravilha"
        HazardType.UNPAVED_ROAD -> "piso não pavimentado"
        HazardType.POOR_SURFACE -> "piso em mau estado"
        HazardType.SPEED_BUMP -> "lombada"
        HazardType.PEDESTRIAN_CROSSING -> "passagem de peões"
        HazardType.ROUNDABOUT -> "rotunda"
        HazardType.JUNCTION -> "cruzamento"
        HazardType.CONSECUTIVE_BENDS -> "curvas consecutivas"
        HazardType.MOUNTAIN_ROAD -> "estrada de montanha"
        HazardType.WINDING_ROAD -> "troço sinuoso"
        HazardType.CLIFF -> "zona de falésia"
        HazardType.FLOOD_PRONE_CROSSING -> "passagem sujeita a inundação"
        HazardType.SINGLE_LANE_ROAD -> "estrada de faixa única"
        HazardType.MUD_ROAD -> "piso de lama"
        HazardType.SAND_ROAD -> "piso de areia"
        HazardType.COBBLESTONE_ROAD -> "piso de calçada"
        HazardType.DANGEROUS_SECTION -> "troço perigoso"
        else -> "perigo na via"
    }
}
