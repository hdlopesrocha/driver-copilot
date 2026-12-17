package com.roadcopilot.profile

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.hazard.HazardCategory
import kotlinx.serialization.Serializable

enum class ProfileType { SMOOTH, DEFENSIVE, NORMAL, DYNAMIC, CUSTOM }

enum class CopilotVerbosity { MINIMAL, NORMAL, DETAILED }

@Serializable
data class CurveAnnouncementSettings(
    /** Multiplier on stage lead times/distances. Safety floor: >= 0.85 in custom, built-ins >= 0.9. */
    val leadTimeFactor: Double = 1.0,
    val earlyWarningEnabled: Boolean = true,
    val completionEnabled: Boolean = false,
    val sequenceSummaryEnabled: Boolean = true,
)

@Serializable
data class HazardAnnouncementSettings(
    /** Multiplier on hazard lead distances. Lower bound 0.9 ensures safety margins never collapse. */
    val distanceFactor: Double = 1.0,
    val enabledCategories: Set<HazardCategory> = HazardCategory.entries.toSet(),
    val steepDescentWarning: Boolean = true,
    val surfaceHazardEmphasis: Boolean = true,
)

@Serializable
data class VoiceSettings(
    /** Verbosity changes phrasing and stages, never the existence of a curve announcement. */
    val verbosity: CopilotVerbosity = CopilotVerbosity.NORMAL,
    val speechRate: Float = 1.0f,
    val language: String = "pt-PT",
    val voiceName: String? = null,
    val earlyWarningSensitivity: Double = 1.0,
    val highSeverityHazardRepeat: Boolean = false,
)

@Serializable
data class GearShiftSettings(
    val advisorEnabled: Boolean = true,
    /** Scales RPM thresholds and hysteresis: > 1 suggests shifts earlier. */
    val recommendationSensitivity: Double = 1.0,
    val preferredRpmMin: Double? = null,
    val preferredRpmMax: Double? = null,
    val voiceEnabled: Boolean = true,
    val minPersistenceEvaluations: Int = 2,
    val cooldownSeconds: Double = 4.0,
    val rpmDeadband: Double = 120.0,
    val engineBrakingAdvice: Boolean = true,
)

@Serializable
data class EngineOperatingPreferences(
    val economyWeight: Double = 0.6,
    val responseWeight: Double = 0.6,
    /** > 1 upshifts earlier / more readily; < 1 holds gears longer for response. */
    val upshiftEagerness: Double = 1.0,
    /** > 1 downshifts more readily (e.g. engine braking preparation). */
    val downshiftEagerness: Double = 1.0,
    /** Shifts the target operating band by a fraction of the usable RPM span (-0.15..+0.25). */
    val rpmTargetOffsetFraction: Double = 0.0,
)

@Serializable
data class FuelEfficiencyPreferences(
    val ecoAdviceEnabled: Boolean = true,
    val upshiftAdviceEnabled: Boolean = true,
)

@Serializable
data class DrivingAnalyticsSettings(
    val harshBrakingThresholdMps2: Double = 3.5,
    val harshAccelerationThresholdMps2: Double = 2.5,
    val corneringLateralThresholdMps2: Double = 4.0,
    val overspeedToleranceKmh: Double = 5.0,
    val highRpmThresholdFraction: Double = 0.75,
)

@Serializable
data class RoutePreferences(
    val routingProfile: String = "driving",
    val avoidTolls: Boolean = false,
    val avoidHighways: Boolean = false,
    val avoidUnpaved: Boolean = false,
)

@Serializable
data class DashboardPreferences(
    /** AUTOMOTIVE (large gauges) or COMPACT. */
    val density: String = "AUTOMOTIVE",
    val showGearWidget: Boolean = true,
    val showRpmGauge: Boolean = true,
    val showFuelWidget: Boolean = true,
    val emphasizeRpm: Boolean = false,
)

@Serializable
data class ProfileConfiguration(
    val curveAnnouncement: CurveAnnouncementSettings = CurveAnnouncementSettings(),
    val hazardAnnouncement: HazardAnnouncementSettings = HazardAnnouncementSettings(),
    val voice: VoiceSettings = VoiceSettings(),
    val gearShift: GearShiftSettings = GearShiftSettings(),
    val engineOperating: EngineOperatingPreferences = EngineOperatingPreferences(),
    val fuelEfficiency: FuelEfficiencyPreferences = FuelEfficiencyPreferences(),
    val analytics: DrivingAnalyticsSettings = DrivingAnalyticsSettings(),
    val routes: RoutePreferences = RoutePreferences(),
    val dashboard: DashboardPreferences = DashboardPreferences(),
)

@Serializable
data class DrivingProfile(
    val profileId: String,
    val name: String,
    val description: String = "",
    val profileType: ProfileType,
    val configuration: ProfileConfiguration,
    val isBuiltIn: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
)

/** Effective policy consumed by the driving-copilot module. */
data class CopilotPolicy(
    val verbosity: CopilotVerbosity,
    val curveLeadTimeFactor: Double,
    val earlyWarningSensitivity: Double,
    val hazardDistanceFactor: Double,
    val enabledHazardCategories: Set<HazardCategory>,
    val curveCompletionEnabled: Boolean,
    val sequenceSummaryEnabled: Boolean,
    val steepDescentEmphasis: Boolean,
    val surfaceHazardEmphasis: Boolean,
    val highSeverityHazardRepeat: Boolean,
    val speechRate: Float,
    val language: String,
    val voiceName: String?,
    val profileType: ProfileType = ProfileType.NORMAL,
    val profileId: String = "",
    val curveEarlyWarningEnabled: Boolean = true,
)

/**
 * Safe bounds for user-editable profiles. These cannot be widened by configuration: curve
 * announcement coverage and essential hazard categories are structural, not numeric settings.
 */
object ProfileBounds {
    val ESSENTIAL_HAZARD_CATEGORIES: Set<HazardCategory> = setOf(HazardCategory.ROAD_GEOMETRY, HazardCategory.ELEVATION)
    const val LEAD_TIME_FACTOR_MIN = 0.85
    const val LEAD_TIME_FACTOR_MAX = 1.50
    const val HAZARD_DISTANCE_FACTOR_MIN = 0.90
    const val HAZARD_DISTANCE_FACTOR_MAX = 1.60
    const val EARLY_SENSITIVITY_MIN = 0.85
    const val EARLY_SENSITIVITY_MAX = 1.50
    const val SPEECH_RATE_MIN = 0.70
    const val SPEECH_RATE_MAX = 1.40
    const val GEAR_SENSITIVITY_MIN = 0.70
    const val GEAR_SENSITIVITY_MAX = 1.40
    const val UPSHIFT_EAGERNESS_MIN = 0.70
    const val UPSHIFT_EAGERNESS_MAX = 1.40
    const val DOWNSHIFT_EAGERNESS_MIN = 0.70
    const val DOWNSHIFT_EAGERNESS_MAX = 1.50
    const val RPM_TARGET_OFFSET_MIN = -0.15
    const val RPM_TARGET_OFFSET_MAX = 0.25
    const val BRAKING_THRESHOLD_MIN = 2.0
    const val BRAKING_THRESHOLD_MAX = 6.0
    const val ACCEL_THRESHOLD_MIN = 1.5
    const val ACCEL_THRESHOLD_MAX = 5.0
    const val CORNERING_THRESHOLD_MIN = 2.5
    const val CORNERING_THRESHOLD_MAX = 6.0
    const val OVERSPEED_TOLERANCE_MIN = 0.0
    const val OVERSPEED_TOLERANCE_MAX = 20.0
    const val HIGH_RPM_FRACTION_MIN = 0.60
    const val HIGH_RPM_FRACTION_MAX = 0.90
    const val PERSISTENCE_MIN = 1
    const val PERSISTENCE_MAX = 5
    const val COOLDOWN_MIN = 2.0
    const val COOLDOWN_MAX = 20.0
    const val DEADBAND_MIN = 40.0
    const val DEADBAND_MAX = 500.0
}

object ProfileSanitizer {
    /** Clamps every numeric field into safe bounds, enforces essential hazards and valid strings. */
    fun sanitize(profile: DrivingProfile): DrivingProfile {
        val c = profile.configuration
        val curve = c.curveAnnouncement.copy(
            leadTimeFactor = c.curveAnnouncement.leadTimeFactor.coerceIn(
                ProfileBounds.LEAD_TIME_FACTOR_MIN, ProfileBounds.LEAD_TIME_FACTOR_MAX,
            ),
        )
        val hazards = c.hazardAnnouncement.copy(
            distanceFactor = c.hazardAnnouncement.distanceFactor.coerceIn(
                ProfileBounds.HAZARD_DISTANCE_FACTOR_MIN, ProfileBounds.HAZARD_DISTANCE_FACTOR_MAX,
            ),
            enabledCategories = c.hazardAnnouncement.enabledCategories + ProfileBounds.ESSENTIAL_HAZARD_CATEGORIES,
        )
        val voice = c.voice.copy(
            speechRate = c.voice.speechRate.coerceIn(
                ProfileBounds.SPEECH_RATE_MIN.toFloat(), ProfileBounds.SPEECH_RATE_MAX.toFloat(),
            ),
            earlyWarningSensitivity = c.voice.earlyWarningSensitivity.coerceIn(
                ProfileBounds.EARLY_SENSITIVITY_MIN, ProfileBounds.EARLY_SENSITIVITY_MAX,
            ),
            language = c.voice.language.trim().ifBlank { "pt-PT" }.take(12),
            voiceName = c.voice.voiceName?.trim()?.ifBlank { null },
        )
        val gear = c.gearShift.copy(
            recommendationSensitivity = c.gearShift.recommendationSensitivity.coerceIn(
                ProfileBounds.GEAR_SENSITIVITY_MIN, ProfileBounds.GEAR_SENSITIVITY_MAX,
            ),
            preferredRpmMin = c.gearShift.preferredRpmMin?.coerceAtLeast(500.0),
            preferredRpmMax = c.gearShift.preferredRpmMax?.coerceAtMost(12_000.0),
            minPersistenceEvaluations = c.gearShift.minPersistenceEvaluations.coerceIn(
                ProfileBounds.PERSISTENCE_MIN, ProfileBounds.PERSISTENCE_MAX,
            ),
            cooldownSeconds = c.gearShift.cooldownSeconds.coerceIn(ProfileBounds.COOLDOWN_MIN, ProfileBounds.COOLDOWN_MAX),
            rpmDeadband = c.gearShift.rpmDeadband.coerceIn(ProfileBounds.DEADBAND_MIN, ProfileBounds.DEADBAND_MAX),
        ).let { g ->
            val lo = g.preferredRpmMin
            val hi = g.preferredRpmMax
            if (lo != null && hi != null && lo >= hi) g.copy(preferredRpmMin = null, preferredRpmMax = null) else g
        }
        val engine = c.engineOperating.copy(
            economyWeight = c.engineOperating.economyWeight.coerceIn(0.0, 1.0),
            responseWeight = c.engineOperating.responseWeight.coerceIn(0.0, 1.0),
            upshiftEagerness = c.engineOperating.upshiftEagerness.coerceIn(
                ProfileBounds.UPSHIFT_EAGERNESS_MIN, ProfileBounds.UPSHIFT_EAGERNESS_MAX,
            ),
            downshiftEagerness = c.engineOperating.downshiftEagerness.coerceIn(
                ProfileBounds.DOWNSHIFT_EAGERNESS_MIN, ProfileBounds.DOWNSHIFT_EAGERNESS_MAX,
            ),
            rpmTargetOffsetFraction = c.engineOperating.rpmTargetOffsetFraction.coerceIn(
                ProfileBounds.RPM_TARGET_OFFSET_MIN, ProfileBounds.RPM_TARGET_OFFSET_MAX,
            ),
        )
        val analytics = c.analytics.copy(
            harshBrakingThresholdMps2 = c.analytics.harshBrakingThresholdMps2.coerceIn(
                ProfileBounds.BRAKING_THRESHOLD_MIN, ProfileBounds.BRAKING_THRESHOLD_MAX,
            ),
            harshAccelerationThresholdMps2 = c.analytics.harshAccelerationThresholdMps2.coerceIn(
                ProfileBounds.ACCEL_THRESHOLD_MIN, ProfileBounds.ACCEL_THRESHOLD_MAX,
            ),
            corneringLateralThresholdMps2 = c.analytics.corneringLateralThresholdMps2.coerceIn(
                ProfileBounds.CORNERING_THRESHOLD_MIN, ProfileBounds.CORNERING_THRESHOLD_MAX,
            ),
            overspeedToleranceKmh = c.analytics.overspeedToleranceKmh.coerceIn(
                ProfileBounds.OVERSPEED_TOLERANCE_MIN, ProfileBounds.OVERSPEED_TOLERANCE_MAX,
            ),
            highRpmThresholdFraction = c.analytics.highRpmThresholdFraction.coerceIn(
                ProfileBounds.HIGH_RPM_FRACTION_MIN, ProfileBounds.HIGH_RPM_FRACTION_MAX,
            ),
        )
        val routes = c.routes.copy(
            routingProfile = c.routes.routingProfile.trim().ifBlank { "driving" }.take(24),
        )
        val dashboard = c.dashboard.copy(
            density = if (c.dashboard.density == "COMPACT") "COMPACT" else "AUTOMOTIVE",
        )
        return profile.copy(
            name = profile.name.trim().ifEmpty { "Profile" }.take(48),
            description = profile.description.trim().take(240),
            configuration = c.copy(
                curveAnnouncement = curve, hazardAnnouncement = hazards, voice = voice, gearShift = gear,
                engineOperating = engine, analytics = analytics, routes = routes, dashboard = dashboard,
            ),
        )
    }

    /** Returns human-readable bound violations; empty list means the configuration is valid. */
    fun violations(profile: DrivingProfile): List<String> {
        val c = profile.configuration
        val issues = ArrayList<String>()
        if (c.curveAnnouncement.leadTimeFactor !in ProfileBounds.LEAD_TIME_FACTOR_MIN..ProfileBounds.LEAD_TIME_FACTOR_MAX) issues += "curveAnnouncement.leadTimeFactor"
        if (c.hazardAnnouncement.distanceFactor !in ProfileBounds.HAZARD_DISTANCE_FACTOR_MIN..ProfileBounds.HAZARD_DISTANCE_FACTOR_MAX) issues += "hazardAnnouncement.distanceFactor"
        if (!c.hazardAnnouncement.enabledCategories.containsAll(ProfileBounds.ESSENTIAL_HAZARD_CATEGORIES)) issues += "hazardAnnouncement.enabledCategories (essential categories missing)"
        if (c.voice.speechRate !in ProfileBounds.SPEECH_RATE_MIN.toFloat()..ProfileBounds.SPEECH_RATE_MAX.toFloat()) issues += "voice.speechRate"
        if (c.voice.earlyWarningSensitivity !in ProfileBounds.EARLY_SENSITIVITY_MIN..ProfileBounds.EARLY_SENSITIVITY_MAX) issues += "voice.earlyWarningSensitivity"
        if (c.gearShift.recommendationSensitivity !in ProfileBounds.GEAR_SENSITIVITY_MIN..ProfileBounds.GEAR_SENSITIVITY_MAX) issues += "gearShift.recommendationSensitivity"
        if (c.gearShift.rpmDeadband !in ProfileBounds.DEADBAND_MIN..ProfileBounds.DEADBAND_MAX) issues += "gearShift.rpmDeadband"
        if (c.gearShift.cooldownSeconds !in ProfileBounds.COOLDOWN_MIN..ProfileBounds.COOLDOWN_MAX) issues += "gearShift.cooldownSeconds"
        if (c.analytics.harshBrakingThresholdMps2 !in ProfileBounds.BRAKING_THRESHOLD_MIN..ProfileBounds.BRAKING_THRESHOLD_MAX) issues += "analytics.harshBrakingThresholdMps2"
        if (c.analytics.harshAccelerationThresholdMps2 !in ProfileBounds.ACCEL_THRESHOLD_MIN..ProfileBounds.ACCEL_THRESHOLD_MAX) issues += "analytics.harshAccelerationThresholdMps2"
        if (c.analytics.corneringLateralThresholdMps2 !in ProfileBounds.CORNERING_THRESHOLD_MIN..ProfileBounds.CORNERING_THRESHOLD_MAX) issues += "analytics.corneringLateralThresholdMps2"
        return issues
    }
}
