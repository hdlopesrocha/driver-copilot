package com.roadcopilot.profile

import com.roadcopilot.hazard.HazardCategory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ProfileChangeSource { USER, TRIP_START, RESTORED }

data class ProfileChange(
    val previousProfileId: String,
    val newProfileId: String,
    val newProfileType: ProfileType,
    val timestampMillis: Long,
    val source: ProfileChangeSource,
)

object BuiltInProfiles {
    const val SMOOTH_ID = "builtin_smooth"
    const val DEFENSIVE_ID = "builtin_defensive"
    const val NORMAL_ID = "builtin_normal"
    const val DYNAMIC_ID = "builtin_dynamic"
    val BUILT_IN_IDS = setOf(SMOOTH_ID, DEFENSIVE_ID, NORMAL_ID, DYNAMIC_ID)

    fun smooth(now: Long = 0L): DrivingProfile = DrivingProfile(
        profileId = SMOOTH_ID,
        name = "Smooth Driving",
        description = "Comfort, fuel efficiency and progressive driving.",
        profileType = ProfileType.SMOOTH,
        isBuiltIn = true,
        createdAt = now,
        updatedAt = now,
        configuration = ProfileConfiguration(
            curveAnnouncement = CurveAnnouncementSettings(
                leadTimeFactor = 1.15, earlyWarningEnabled = true, completionEnabled = false, sequenceSummaryEnabled = true,
            ),
            hazardAnnouncement = HazardAnnouncementSettings(
                distanceFactor = 1.05, enabledCategories = HazardCategory.entries.toSet(),
                steepDescentWarning = true, surfaceHazardEmphasis = true,
            ),
            voice = VoiceSettings(
                verbosity = CopilotVerbosity.MINIMAL, speechRate = 0.98f, earlyWarningSensitivity = 1.15,
            ),
            gearShift = GearShiftSettings(
                recommendationSensitivity = 0.9, minPersistenceEvaluations = 2, cooldownSeconds = 5.0, rpmDeadband = 140.0,
                engineBrakingAdvice = true,
            ),
            engineOperating = EngineOperatingPreferences(
                economyWeight = 0.9, responseWeight = 0.3, upshiftEagerness = 1.25, downshiftEagerness = 0.85,
                rpmTargetOffsetFraction = -0.10,
            ),
            fuelEfficiency = FuelEfficiencyPreferences(ecoAdviceEnabled = true, upshiftAdviceEnabled = true),
            analytics = DrivingAnalyticsSettings(
                harshBrakingThresholdMps2 = 3.2, harshAccelerationThresholdMps2 = 2.2,
                corneringLateralThresholdMps2 = 3.8, overspeedToleranceKmh = 5.0, highRpmThresholdFraction = 0.75,
            ),
            dashboard = DashboardPreferences(density = "AUTOMOTIVE", showGearWidget = true, showRpmGauge = true, showFuelWidget = true),
        ),
    )

    fun defensive(now: Long = 0L): DrivingProfile = DrivingProfile(
        profileId = DEFENSIVE_ID,
        name = "Defensive Driving",
        description = "Maximum anticipation and conservative safety margins.",
        profileType = ProfileType.DEFENSIVE,
        isBuiltIn = true,
        createdAt = now,
        updatedAt = now,
        configuration = ProfileConfiguration(
            curveAnnouncement = CurveAnnouncementSettings(
                leadTimeFactor = 1.35, earlyWarningEnabled = true, completionEnabled = true, sequenceSummaryEnabled = true,
            ),
            hazardAnnouncement = HazardAnnouncementSettings(
                distanceFactor = 1.35, enabledCategories = HazardCategory.entries.toSet(),
                steepDescentWarning = true, surfaceHazardEmphasis = true,
            ),
            voice = VoiceSettings(
                verbosity = CopilotVerbosity.DETAILED, speechRate = 0.95f, earlyWarningSensitivity = 1.35,
            ),
            gearShift = GearShiftSettings(
                recommendationSensitivity = 1.15, minPersistenceEvaluations = 2, cooldownSeconds = 5.0, rpmDeadband = 150.0,
                engineBrakingAdvice = true,
            ),
            engineOperating = EngineOperatingPreferences(
                economyWeight = 0.7, responseWeight = 0.45, upshiftEagerness = 0.85, downshiftEagerness = 1.2,
                rpmTargetOffsetFraction = 0.0,
            ),
            fuelEfficiency = FuelEfficiencyPreferences(ecoAdviceEnabled = true, upshiftAdviceEnabled = true),
            analytics = DrivingAnalyticsSettings(
                harshBrakingThresholdMps2 = 3.0, harshAccelerationThresholdMps2 = 2.0,
                corneringLateralThresholdMps2 = 3.5, overspeedToleranceKmh = 3.0, highRpmThresholdFraction = 0.70,
            ),
            dashboard = DashboardPreferences(density = "AUTOMOTIVE", showGearWidget = true, showRpmGauge = true, showFuelWidget = true),
        ),
    )

    fun normal(now: Long = 0L): DrivingProfile = DrivingProfile(
        profileId = NORMAL_ID,
        name = "Normal Driving",
        description = "Balanced everyday driving.",
        profileType = ProfileType.NORMAL,
        isBuiltIn = true,
        createdAt = now,
        updatedAt = now,
        configuration = ProfileConfiguration(),
    )

    fun dynamic(now: Long = 0L): DrivingProfile = DrivingProfile(
        profileId = DYNAMIC_ID,
        name = "Dynamic / Sport Driving",
        description = "Responsive information and performance-oriented advice within legal and safety limits.",
        profileType = ProfileType.DYNAMIC,
        isBuiltIn = true,
        createdAt = now,
        updatedAt = now,
        configuration = ProfileConfiguration(
            curveAnnouncement = CurveAnnouncementSettings(
                leadTimeFactor = 0.9, earlyWarningEnabled = false, completionEnabled = false, sequenceSummaryEnabled = true,
            ),
            hazardAnnouncement = HazardAnnouncementSettings(
                distanceFactor = 1.0, enabledCategories = HazardCategory.entries.toSet(),
                steepDescentWarning = true, surfaceHazardEmphasis = true,
            ),
            voice = VoiceSettings(
                verbosity = CopilotVerbosity.MINIMAL, speechRate = 1.05f, earlyWarningSensitivity = 1.0,
            ),
            gearShift = GearShiftSettings(
                recommendationSensitivity = 1.2, minPersistenceEvaluations = 2, cooldownSeconds = 3.0, rpmDeadband = 100.0,
                engineBrakingAdvice = true,
            ),
            engineOperating = EngineOperatingPreferences(
                economyWeight = 0.3, responseWeight = 0.9, upshiftEagerness = 0.8, downshiftEagerness = 1.15,
                rpmTargetOffsetFraction = 0.15,
            ),
            fuelEfficiency = FuelEfficiencyPreferences(ecoAdviceEnabled = false, upshiftAdviceEnabled = false),
            analytics = DrivingAnalyticsSettings(
                harshBrakingThresholdMps2 = 3.5, harshAccelerationThresholdMps2 = 2.5,
                corneringLateralThresholdMps2 = 4.0, overspeedToleranceKmh = 5.0, highRpmThresholdFraction = 0.70,
            ),
            dashboard = DashboardPreferences(
                density = "AUTOMOTIVE", showGearWidget = true, showRpmGauge = true, showFuelWidget = true, emphasizeRpm = true,
            ),
        ),
    )
}

object DrivingProfiles {
    fun builtIns(now: Long = 0L): List<DrivingProfile> = listOf(
        BuiltInProfiles.smooth(now), BuiltInProfiles.defensive(now), BuiltInProfiles.normal(now), BuiltInProfiles.dynamic(now),
    )

    fun builtInFor(type: ProfileType, now: Long = 0L): DrivingProfile = when (type) {
        ProfileType.SMOOTH -> BuiltInProfiles.smooth(now)
        ProfileType.DEFENSIVE -> BuiltInProfiles.defensive(now)
        ProfileType.DYNAMIC -> BuiltInProfiles.dynamic(now)
        else -> BuiltInProfiles.normal(now)
    }

    /** Creates a custom profile by duplicating [source] under a new id and name. */
    fun duplicate(source: DrivingProfile, newId: String, newName: String, now: Long): DrivingProfile =
        ProfileSanitizer.sanitize(
            source.copy(
                profileId = newId, name = newName, profileType = ProfileType.CUSTOM, isBuiltIn = false,
                createdAt = now, updatedAt = now,
            ),
        )

    /** Resets a built-in profile to its factory configuration; custom profiles are sanitized as-is. */
    fun reset(profile: DrivingProfile, now: Long): DrivingProfile = when {
        profile.isBuiltIn && profile.profileId in BuiltInProfiles.BUILT_IN_IDS ->
            builtInFor(profile.profileType, now).copy(createdAt = profile.createdAt)
        profile.isBuiltIn -> builtInFor(profile.profileType, now)
        else -> ProfileSanitizer.sanitize(profile.copy(updatedAt = now))
    }
}

/**
 * Central profile engine. Every behaviour-affecting subsystem receives its policy from here; no
 * profile-specific branching lives in the copilot, gear advisor, analytics or dashboard.
 */
class DrivingProfileEngine(initialProfile: DrivingProfile = BuiltInProfiles.normal()) {
    private val _active = MutableStateFlow(ProfileSanitizer.sanitize(initialProfile))
    val active: StateFlow<DrivingProfile> = _active.asStateFlow()

    private val _changes = MutableSharedFlow<ProfileChange>(extraBufferCapacity = 32)
    val changes: Flow<ProfileChange> = _changes.asSharedFlow()

    val configuration: ProfileConfiguration get() = _active.value.configuration

    /** Switches the active profile. Returns false when the profile is identical to the active one. */
    fun switchTo(profile: DrivingProfile, timestampMillis: Long, source: ProfileChangeSource = ProfileChangeSource.USER): Boolean {
        val sanitized = ProfileSanitizer.sanitize(profile)
        val previous = _active.value
        if (previous.profileId == sanitized.profileId && previous.configuration == sanitized.configuration) return false
        _active.value = sanitized
        _changes.tryEmit(
            ProfileChange(previous.profileId, sanitized.profileId, sanitized.profileType, timestampMillis, source),
        )
        return true
    }

    /** Applies a user edit to the active profile (custom profiles only; built-in edits sanitize and are returned). */
    fun updateActiveConfiguration(config: ProfileConfiguration, timestampMillis: Long): DrivingProfile {
        val updated = ProfileSanitizer.sanitize(_active.value.copy(configuration = config, updatedAt = timestampMillis))
        _active.value = updated
        return updated
    }

    fun resolveCopilotPolicy(): CopilotPolicy {
        val c = configuration
        return CopilotPolicy(
            verbosity = c.voice.verbosity,
            curveLeadTimeFactor = c.curveAnnouncement.leadTimeFactor.coerceIn(
                ProfileBounds.LEAD_TIME_FACTOR_MIN, ProfileBounds.LEAD_TIME_FACTOR_MAX,
            ),
            earlyWarningSensitivity = c.voice.earlyWarningSensitivity.coerceIn(
                ProfileBounds.EARLY_SENSITIVITY_MIN, ProfileBounds.EARLY_SENSITIVITY_MAX,
            ),
            hazardDistanceFactor = c.hazardAnnouncement.distanceFactor.coerceIn(
                ProfileBounds.HAZARD_DISTANCE_FACTOR_MIN, ProfileBounds.HAZARD_DISTANCE_FACTOR_MAX,
            ),
            enabledHazardCategories = c.hazardAnnouncement.enabledCategories + ProfileBounds.ESSENTIAL_HAZARD_CATEGORIES,
            curveCompletionEnabled = c.curveAnnouncement.completionEnabled,
            sequenceSummaryEnabled = c.curveAnnouncement.sequenceSummaryEnabled,
            steepDescentEmphasis = c.hazardAnnouncement.steepDescentWarning,
            surfaceHazardEmphasis = c.hazardAnnouncement.surfaceHazardEmphasis,
            highSeverityHazardRepeat = c.voice.highSeverityHazardRepeat,
            speechRate = c.voice.speechRate,
            language = c.voice.language,
            voiceName = c.voice.voiceName,
            profileType = _active.value.profileType,
            profileId = _active.value.profileId,
            curveEarlyWarningEnabled = c.curveAnnouncement.earlyWarningEnabled,
        )
    }
}
