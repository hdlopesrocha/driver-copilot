package com.roadcopilot.gear

import com.roadcopilot.profile.BuiltInProfiles
import com.roadcopilot.vehicle.VehicleConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnedGearHintTest {
    private val vehicle = VehicleConfig.defaultPetrolManual()
    private val normal = BuiltInProfiles.normal()

    @Test
    fun learnedHintMovesUpshiftWithinSafeBounds() {
        val baseline = GearShiftAdvisor().planFor(vehicle, normal)
        val lowHint = GearShiftAdvisor(learnedHintProvider = { LearnedGearHint(1_800.0, 0.3) }).planFor(vehicle, normal)
        val highHint = GearShiftAdvisor(learnedHintProvider = { LearnedGearHint(5_500.0, 0.3) }).planFor(vehicle, normal)
        assertTrue(lowHint.upshiftRpm < baseline.upshiftRpm)
        assertTrue(highHint.upshiftRpm > baseline.upshiftRpm)
        val safeLow = baseline.bandLow + 0.4 * (baseline.bandHigh - baseline.bandLow)
        for (plan in listOf(baseline, lowHint, highHint)) {
            assertTrue(plan.upshiftRpm >= safeLow - 1e-6)
            assertTrue(plan.upshiftRpm <= vehicle.safeMaxRpm() * 0.80 + 1e-6)
        }
        // Low confidence or missing hint leaves the base plan untouched.
        val lowConfidence = GearShiftAdvisor(learnedHintProvider = { LearnedGearHint(1_800.0, 0.05) }).planFor(vehicle, normal)
        assertEquals(baseline.upshiftRpm, lowConfidence.upshiftRpm, 1e-9)
        val noHint = GearShiftAdvisor(learnedHintProvider = { null }).planFor(vehicle, normal)
        assertEquals(baseline.upshiftRpm, noHint.upshiftRpm, 1e-9)
    }

    @Test
    fun explicitUserBandIsNotOverriddenByLearning() {
        val custom = normal.copy(
            configuration = normal.configuration.copy(
                gearShift = normal.configuration.gearShift.copy(preferredRpmMin = 1_800.0, preferredRpmMax = 2_800.0),
            ),
        )
        val baseline = GearShiftAdvisor().planFor(vehicle, custom)
        val withHint = GearShiftAdvisor(learnedHintProvider = { LearnedGearHint(4_500.0, 0.9) }).planFor(vehicle, custom)
        assertEquals(baseline, withHint)
    }

    @Test
    fun providerFailureFallsBackToBasePlan() {
        val baseline = GearShiftAdvisor().planFor(vehicle, normal)
        val failing = GearShiftAdvisor(learnedHintProvider = { error("boom") }).planFor(vehicle, normal)
        assertEquals(baseline, failing)
    }
}
