package com.roadcopilot.profile

import com.roadcopilot.hazard.HazardCategory
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DrivingProfileTest {

    @Test
    fun builtInProfilesExistWithDistinctPolicies() {
        val profiles = DrivingProfiles.builtIns()
        assertEquals(setOf(ProfileType.SMOOTH, ProfileType.DEFENSIVE, ProfileType.NORMAL, ProfileType.DYNAMIC), profiles.map { it.profileType }.toSet())
        assertTrue(profiles.all { it.isBuiltIn })
        val policies = profiles.associate { it.profileType to DrivingProfileEngine(it).resolveCopilotPolicy() }
        val smooth = policies.getValue(ProfileType.SMOOTH)
        val defensive = policies.getValue(ProfileType.DEFENSIVE)
        val normal = policies.getValue(ProfileType.NORMAL)
        val dynamic = policies.getValue(ProfileType.DYNAMIC)

        // Defensive has the earliest anticipation and most detailed warnings.
        assertTrue(defensive.curveLeadTimeFactor > smooth.curveLeadTimeFactor)
        assertTrue(smooth.curveLeadTimeFactor > normal.curveLeadTimeFactor)
        assertTrue(normal.curveLeadTimeFactor > dynamic.curveLeadTimeFactor)
        assertTrue(defensive.curveLeadTimeFactor > 1.3)
        assertTrue(defensive.hazardDistanceFactor > normal.hazardDistanceFactor)
        assertTrue(defensive.curveCompletionEnabled)
        assertTrue(defensive.verbosity == CopilotVerbosity.DETAILED)
        assertEquals(ProfileBounds.ESSENTIAL_HAZARD_CATEGORIES, defensive.enabledHazardCategories.intersect(ProfileBounds.ESSENTIAL_HAZARD_CATEGORIES))

        // Smooth prioritises efficiency: economy weight higher, earlier upshift, lower RPM target.
        val smoothEngine = profiles.first { it.profileType == ProfileType.SMOOTH }.configuration.engineOperating
        val normalEngine = profiles.first { it.profileType == ProfileType.NORMAL }.configuration.engineOperating
        val dynamicEngine = profiles.first { it.profileType == ProfileType.DYNAMIC }.configuration.engineOperating
        assertTrue(smoothEngine.economyWeight > normalEngine.economyWeight)
        assertTrue(smoothEngine.upshiftEagerness > normalEngine.upshiftEagerness)
        assertTrue(smoothEngine.rpmTargetOffsetFraction < normalEngine.rpmTargetOffsetFraction)
        assertTrue(dynamicEngine.responseWeight > normalEngine.responseWeight)
        assertTrue(dynamicEngine.upshiftEagerness < normalEngine.upshiftEagerness)
        assertTrue(dynamicEngine.rpmTargetOffsetFraction > normalEngine.rpmTargetOffsetFraction)

        // Dynamic is concise and responsive but never drops essential warnings or shortens hazard margins.
        assertTrue(dynamic.verbosity == CopilotVerbosity.MINIMAL)
        assertTrue(dynamic.hazardDistanceFactor >= 1.0)
        assertEquals(dynamic.enabledHazardCategories, HazardCategory.entries.toSet())
        assertTrue(dynamic.curveLeadTimeFactor >= ProfileBounds.LEAD_TIME_FACTOR_MIN)
        assertTrue(profiles.all { it.configuration.curveAnnouncement.earlyWarningEnabled || it.profileType == ProfileType.DYNAMIC })
    }

    @Test
    fun everyProfilePreservesCurveCoverageAndEssentialHazards() {
        for (profile in DrivingProfiles.builtIns()) {
            val policy = DrivingProfileEngine(profile).resolveCopilotPolicy()
            // Verbosity only changes phrasing/stages: enum always has a value and essential hazards remain.
            assertTrue(policy.enabledHazardCategories.containsAll(ProfileBounds.ESSENTIAL_HAZARD_CATEGORIES))
            assertTrue(policy.curveLeadTimeFactor >= 0.85)
        }
    }

    @Test
    fun sanitizerClampsDangerousCustomSettings() {
        val base = BuiltInProfiles.normal()
        val reckless = base.configuration.copy(
            curveAnnouncement = base.configuration.curveAnnouncement.copy(leadTimeFactor = 0.05),
            hazardAnnouncement = base.configuration.hazardAnnouncement.copy(
                distanceFactor = 0.1,
                enabledCategories = setOf(HazardCategory.ROAD_SURFACE),
            ),
            voice = base.configuration.voice.copy(speechRate = 5.0f, earlyWarningSensitivity = 0.1, verbosity = CopilotVerbosity.MINIMAL),
            gearShift = base.configuration.gearShift.copy(recommendationSensitivity = 9.0, cooldownSeconds = 0.1, rpmDeadband = 1.0),
            engineOperating = base.configuration.engineOperating.copy(rpmTargetOffsetFraction = 3.0, upshiftEagerness = 50.0),
            analytics = base.configuration.analytics.copy(harshBrakingThresholdMps2 = 100.0, overspeedToleranceKmh = 99.0),
        )
        val candidate = DrivingProfile("custom1", "  My profile  ", "", ProfileType.CUSTOM, reckless, false, 1, 2)
        assertTrue(ProfileSanitizer.violations(candidate).isNotEmpty())
        val safe = ProfileSanitizer.sanitize(candidate)
        assertEquals(emptyList<String>(), ProfileSanitizer.violations(safe))
        assertEquals("My profile", safe.name)
        assertEquals(ProfileBounds.LEAD_TIME_FACTOR_MIN, safe.configuration.curveAnnouncement.leadTimeFactor, 1e-9)
        assertEquals(ProfileBounds.HAZARD_DISTANCE_FACTOR_MIN, safe.configuration.hazardAnnouncement.distanceFactor, 1e-9)
        assertTrue(safe.configuration.hazardAnnouncement.enabledCategories.containsAll(ProfileBounds.ESSENTIAL_HAZARD_CATEGORIES))
        assertEquals(ProfileBounds.SPEECH_RATE_MAX.toFloat(), safe.configuration.voice.speechRate, 1e-6f)
        // Verbosity floor never removes curves: MINIMAL stays valid and announcement engine still emits them.
        assertEquals(CopilotVerbosity.MINIMAL, safe.configuration.voice.verbosity)
        assertEquals(ProfileBounds.GEAR_SENSITIVITY_MAX, safe.configuration.gearShift.recommendationSensitivity, 1e-9)
        assertEquals(ProfileBounds.COOLDOWN_MIN, safe.configuration.gearShift.cooldownSeconds, 1e-9)
        assertEquals(ProfileBounds.RPM_TARGET_OFFSET_MAX, safe.configuration.engineOperating.rpmTargetOffsetFraction, 1e-9)
        assertEquals(ProfileBounds.BRAKING_THRESHOLD_MAX, safe.configuration.analytics.harshBrakingThresholdMps2, 1e-9)
        assertEquals(ProfileBounds.OVERSPEED_TOLERANCE_MAX, safe.configuration.analytics.overspeedToleranceKmh, 1e-9)
    }

    @Test
    fun essentialHazardCategoriesCannotBeDisabledEvenIfSanitizerNotCalled() {
        val base = BuiltInProfiles.normal()
        val config = base.configuration.copy(
            hazardAnnouncement = base.configuration.hazardAnnouncement.copy(enabledCategories = emptySet()),
        )
        val engine = DrivingProfileEngine(base.copy(configuration = config))
        val policy = engine.resolveCopilotPolicy()
        assertTrue(policy.enabledHazardCategories.containsAll(ProfileBounds.ESSENTIAL_HAZARD_CATEGORIES))
    }

    @Test
    fun duplicateRenameResetAndDeleteSemantics() {
        val smooth = BuiltInProfiles.smooth()
        val custom = DrivingProfiles.duplicate(smooth, "custom-1", "As minhas curvas", 1000L)
        assertEquals(ProfileType.CUSTOM, custom.profileType)
        assertFalse(custom.isBuiltIn)
        assertEquals(1000L, custom.createdAt)
        // Built-in ids are reserved; custom reset only sanitizes.
        val edited = custom.copy(name = "", configuration = custom.configuration.copy(curveAnnouncement = custom.configuration.curveAnnouncement.copy(leadTimeFactor = 99.0)))
        val reset = DrivingProfiles.reset(edited, 2000L)
        assertEquals("Profile", reset.name)
        assertEquals(ProfileBounds.LEAD_TIME_FACTOR_MAX, reset.configuration.curveAnnouncement.leadTimeFactor, 1e-9)
        // Built-in reset restores factory values.
        val modifiedBuiltIn = BuiltInProfiles.smooth().copy(configuration = BuiltInProfiles.normal().configuration)
        assertEquals(BuiltInProfiles.smooth().configuration, DrivingProfiles.reset(modifiedBuiltIn, 3000L).configuration)
        assertTrue(custom.profileId !in BuiltInProfiles.BUILT_IN_IDS)
        assertTrue(BuiltInProfiles.SMOOTH_ID in BuiltInProfiles.BUILT_IN_IDS)
    }

    @Test
    fun engineSwitchEmitsChangeAndKeepsPolicyInSync() = runBlocking {
        val engine = DrivingProfileEngine(BuiltInProfiles.normal())
        assertEquals(ProfileType.NORMAL, engine.active.value.profileType)
        // Subscribe before switching: the change flow has no replay, so a subscriber must be active.
        val eventDeferred = async(start = CoroutineStart.UNDISPATCHED) { engine.changes.first() }
        val changed = engine.switchTo(BuiltInProfiles.defensive(), timestampMillis = 5000L)
        assertTrue(changed)
        assertEquals(BuiltInProfiles.DEFENSIVE_ID, engine.active.value.profileId)
        val event = eventDeferred.await()
        assertEquals(BuiltInProfiles.NORMAL_ID, event.previousProfileId)
        assertEquals(BuiltInProfiles.DEFENSIVE_ID, event.newProfileId)
        assertEquals(ProfileType.DEFENSIVE, event.newProfileType)
        assertEquals(5000L, event.timestampMillis)
        assertEquals(1.35, engine.resolveCopilotPolicy().curveLeadTimeFactor, 1e-9)
        // Switching to the same profile is a no-op (no duplicate trip-history entries).
        assertFalse(engine.switchTo(BuiltInProfiles.defensive(), timestampMillis = 6000L))
        // Updating configuration sanitises and changes policy.
        val updated = engine.updateActiveConfiguration(
            engine.configuration.copy(curveAnnouncement = engine.configuration.curveAnnouncement.copy(leadTimeFactor = 0.1)),
            timestampMillis = 7000L,
        )
        assertEquals(ProfileBounds.LEAD_TIME_FACTOR_MIN, updated.configuration.curveAnnouncement.leadTimeFactor, 1e-9)
        assertNotEquals(1.35, engine.resolveCopilotPolicy().curveLeadTimeFactor)
        // Language/voice preferences flow into policy.
        val withVoice = engine.updateActiveConfiguration(
            engine.configuration.copy(voice = engine.configuration.voice.copy(language = "en", speechRate = 1.1f, voiceName = "en-gb-x-gba-local")),
            8000L,
        )
        assertEquals("en", engine.resolveCopilotPolicy().language)
        assertEquals("en-gb-x-gba-local", engine.resolveCopilotPolicy().voiceName)
        assertEquals(1.1f, withVoice.configuration.voice.speechRate, 1e-6f)
    }
}
