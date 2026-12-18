package com.roadcopilot.road

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.curve.CurveDirection
import com.roadcopilot.curve.CurveShape
import com.roadcopilot.hazard.HazardSeverity
import com.roadcopilot.hazard.HazardType
import com.roadcopilot.routing.ManeuverModifier
import com.roadcopilot.routing.ManeuverType
import kotlin.math.max

data class DriveCurveWarning(
    val curveId: String,
    val direction: CurveDirection,
    val category: CurveCategory,
    val shape: CurveShape,
    val distanceMeters: Double,
    val insideCurve: Boolean,
    val minRadiusMeters: Double,
    val totalHeadingChangeDeg: Double,
    /** Symbolic strength from 1 (very slight) to 5 (very sharp / hairpin). */
    val strength: Int,
)

data class DriveHazardWarning(
    val hazardId: String,
    val type: HazardType,
    val severity: HazardSeverity,
    val distanceMeters: Double,
    val explicitlyMapped: Boolean,
)

data class DriveManeuverWarning(
    val type: ManeuverType,
    val modifier: ManeuverModifier,
    val distanceMeters: Double,
    val exitNumber: Int? = null,
)

data class DriveWarnings(
    val nextCurve: DriveCurveWarning? = null,
    val nextCounterCurve: DriveCurveWarning? = null,
    val hazards: List<DriveHazardWarning> = emptyList(),
    val nextManeuver: DriveManeuverWarning? = null,
    val speedLimitKph: Double? = null,
)

/**
 * Selects the compact set of upcoming warnings used by the symbol-only "Conduzir" HUD:
 * next curve, next opposite-direction counter-curve, nearest hazards and next maneuver.
 */
object DriveWarningSelector {
    fun select(
        analysis: RouteAnalysis?,
        progressMeters: Double,
        horizonMeters: Double = 2_000.0,
        maxHazards: Int = 2,
    ): DriveWarnings {
        if (analysis == null) return DriveWarnings()
        val progress = progressMeters.coerceAtLeast(0.0)
        val curves = analysis.curves.sortedBy { it.entryOffsetMeters }
        val nextCurveRoute = curves.firstOrNull { it.exitOffsetMeters >= progress - 1.0 }
        val nextCurve = nextCurveRoute?.toDriveWarning(progress)
        val nextCounterCurve = nextCurveRoute?.let { first ->
            val firstIndex = curves.indexOfFirst { it.id == first.id }
            curves.drop(firstIndex + 1)
                .firstOrNull { candidate ->
                    candidate.curve.direction != first.curve.direction &&
                        candidate.entryOffsetMeters - progress <= horizonMeters
                }?.toDriveWarning(progress)
        }
        val hazards = analysis.hazards
            .mapNotNull { hazard ->
                val start = hazard.startOffsetMeters ?: return@mapNotNull null
                val end = hazard.endOffsetMeters ?: start
                if (end < progress - 1.0) return@mapNotNull null
                val distance = (start - progress).coerceAtLeast(0.0)
                if (distance > horizonMeters) return@mapNotNull null
                DriveHazardWarning(
                    hazardId = hazard.id, type = hazard.type, severity = hazard.severity,
                    distanceMeters = distance,
                    explicitlyMapped = hazard.mapping == com.roadcopilot.hazard.MappingStatus.EXPLICITLY_MAPPED,
                )
            }
            .sortedBy { it.distanceMeters }
            .take(maxHazards)
        val maneuver = analysis.maneuvers.firstOrNull { maneuver ->
            if (maneuver.type == ManeuverType.DEPART) return@firstOrNull false
            val target = if (maneuver.type == ManeuverType.ARRIVE) maneuver.endOffsetMeters else maneuver.startOffsetMeters
            target > progress + 0.5
        }?.let { maneuver ->
            val target = if (maneuver.type == ManeuverType.ARRIVE) maneuver.endOffsetMeters else maneuver.startOffsetMeters
            DriveManeuverWarning(
                type = maneuver.type, modifier = maneuver.modifier,
                distanceMeters = (target - progress).coerceAtLeast(0.0), exitNumber = maneuver.exitNumber,
            )
        }
        return DriveWarnings(
            nextCurve = nextCurve,
            nextCounterCurve = nextCounterCurve,
            hazards = hazards,
            nextManeuver = maneuver,
            speedLimitKph = analysis.speedLimitAt(progress),
        )
    }

    private fun RouteCurve.toDriveWarning(progressMeters: Double): DriveCurveWarning {
        val inside = progressMeters >= entryOffsetMeters - 0.5 && progressMeters <= exitOffsetMeters + 0.5
        val distance = if (inside) 0.0 else (entryOffsetMeters - progressMeters).coerceAtLeast(0.0)
        val baseStrength = when (curve.category) {
            CurveCategory.VERY_SLIGHT -> 1
            CurveCategory.SLIGHT -> 2
            CurveCategory.MODERATE -> 3
            CurveCategory.SHARP -> 4
            CurveCategory.VERY_SHARP -> 5
        }
        val strength = if (curve.shape == CurveShape.HAIRPIN) max(baseStrength, 5) else baseStrength
        return DriveCurveWarning(
            curveId = id, direction = curve.direction, category = curve.category, shape = curve.shape,
            distanceMeters = distance, insideCurve = inside, minRadiusMeters = curve.minRadiusMeters,
            totalHeadingChangeDeg = curve.totalHeadingChangeDeg, strength = strength,
        )
    }
}
