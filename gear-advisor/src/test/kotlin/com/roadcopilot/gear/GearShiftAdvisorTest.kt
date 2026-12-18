package com.roadcopilot.gear

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.curve.CurveDirection
import com.roadcopilot.profile.BuiltInProfiles
import com.roadcopilot.profile.CopilotVerbosity
import com.roadcopilot.profile.DrivingProfile
import com.roadcopilot.vehicle.EngineType
import com.roadcopilot.vehicle.FuelType
import com.roadcopilot.vehicle.TransmissionType
import com.roadcopilot.vehicle.VehicleConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GearShiftAdvisorTest {
    private val manual = VehicleConfig(
        id = "test-manual", name = "Test manual", engineType = EngineType.PETROL, fuelType = FuelType.PETROL,
        transmissionType = TransmissionType.MANUAL, maxRpm = 6_500.0, idleRpm = 800.0, gearCount = 6,
        gearRatios = listOf(3.5, 2.1, 1.4, 1.0, 0.8, 0.65), finalDriveRatio = 4.0,
    )
    private val normal = BuiltInProfiles.normal()
    private val smooth = BuiltInProfiles.smooth()
    private val defensive = BuiltInProfiles.defensive()
    private val dynamic = BuiltInProfiles.dynamic()

    private fun operating(
        vehicle: VehicleConfig = manual,
        speedKmh: Double,
        gear: Int?,
        rpmOverride: Double? = null,
        load: Double = 30.0,
        throttle: Double = 20.0,
        accel: Double = 0.0,
        timestamp: Long = 1_000L,
        gearSource: GearSource = GearSource.OBD_EXTENSION,
        fresh: Boolean = true,
        rpmFromObd: Boolean = true,
        gearCountOverride: Int? = null,
    ): VehicleOperatingState {
        val effectiveVehicle = if (gearCountOverride != null) vehicle.copy(gearCount = gearCountOverride) else vehicle
        val rpm = rpmOverride ?: gear?.let { effectiveVehicle.expectedRpmFor(speedKmh, it) } ?: 2_000.0
        return VehicleOperatingState(
            rpm = rpm, speedKmh = speedKmh, currentGear = gear, gearSource = if (gear == null) GearSource.UNKNOWN else gearSource,
            throttlePercent = throttle, acceleratorPercent = throttle, engineLoadPercent = load,
            longitudinalAccelerationMps2 = accel, telemetryFresh = fresh, rpmFromObd = rpmFromObd, timestampMillis = timestamp,
        )
    }

    private fun once(
        state: VehicleOperatingState,
        road: RoadContext = RoadContext(),
        vehicle: VehicleConfig = manual,
        profile: DrivingProfile = normal,
    ): GearAdvisorResult = GearShiftAdvisor(minPersistenceOverride = 1).evaluate(state, road, vehicle, profile)

    private fun curve(category: CurveCategory, distance: Double, inside: Boolean = false, radius: Double? = null, paved: Boolean? = null) =
        UpcomingCurveInfo("curve-1", category, CurveDirection.RIGHT, distance, radius, paved, inside, 0.85)

    // ------------------------------------------------------------------ thresholds & mathematics

    @Test
    fun operatingPlanDerivesFromVehicleAndProfile() {
        val advisor = GearShiftAdvisor()
        val base = advisor.planFor(manual, normal)
        assertTrue(base.bandLow in 1_450.0..1_550.0)
        assertTrue(base.bandHigh in 3_500.0..3_650.0)
        assertTrue(base.upshiftRpm in 3_300.0..3_500.0)
        assertTrue(base.downshiftRpm in 1_500.0..1_650.0)
        assertTrue(base.lugRpm in 950.0..1_050.0)
        assertTrue(base.downshiftCeilingRpm < manual.safeMaxRpm())
        assertTrue(base.upshiftRpm < manual.safeMaxRpm())

        val smoothPlan = advisor.planFor(manual, smooth)
        val defensivePlan = advisor.planFor(manual, defensive)
        val dynamicPlan = advisor.planFor(manual, dynamic)
        assertTrue(smoothPlan.bandLow < base.bandLow)
        assertTrue(smoothPlan.upshiftRpm < base.upshiftRpm)
        assertTrue(dynamicPlan.bandLow > base.bandLow)
        assertTrue(dynamicPlan.bandHigh > base.bandHigh)
        assertTrue(dynamicPlan.upshiftRpm > base.upshiftRpm)
        assertTrue(defensivePlan.downshiftRpm >= smoothPlan.downshiftRpm)
        // Diesel and electric limits come from the vehicle configuration.
        val diesel = VehicleConfig.defaultDieselManual()
        assertTrue(advisor.planFor(diesel, normal).safeMaxRpm <= 4_500.0)
        // No plan ever proposes thresholds above the engine's safe limit.
        for (p in listOf(normal, smooth, defensive, dynamic)) {
            val plan = advisor.planFor(manual, p)
            assertTrue(plan.upshiftRpm < plan.safeMaxRpm)
            assertTrue(plan.downshiftCeilingRpm < plan.safeMaxRpm)
        }
    }

    @Test
    fun predictedRpmAfterShiftIsMathematicallyCorrect() {
        // 3000 rpm in 3rd (ratio 1.4*4) to 2nd (2.1*4): 3000 * (2.1/1.4) = 4500 rpm.
        assertEquals(4_500.0, manual.predictedRpmAfterShift(3_000.0, 3, 2)!!, 1e-9)
        // 2nd to 4th: 3000 * (1.0/2.1) = 1428.57.
        assertEquals(3_000.0 * (1.0 / 2.1), manual.predictedRpmAfterShift(3_000.0, 2, 4)!!, 1e-9)
        // Same gear ratio -> unchanged RPM.
        assertEquals(2_000.0, manual.predictedRpmAfterShift(2_000.0, 2, 2)!!, 1e-9)
        assertNull(manual.predictedRpmAfterShift(2_000.0, 2, 7))
        assertNull(manual.predictedRpmAfterShift(2_000.0, 2, 0))
        assertNull(manual.copy(gearRatios = emptyList()).predictedRpmAfterShift(2_000.0, 2, 1))
        // Expected RPM from speed/gear (used for consistency checks).
        assertEquals(2_395.9, manual.expectedRpmFor(50.0, 3)!!, 1.0)
        assertNull(manual.copy(finalDriveRatio = null).expectedRpmFor(50.0, 3))
        val inconsistent = manual.copy(gearRatios = listOf(3.5, 2.1, 1.4, 1.0), gearCount = 4)
        // 3000 rpm in 3rd at 50 km/h implies expected ~2396: 25% deviation is tolerated by the 40% check.
        assertTrue(abs(inconsistent.expectedRpmFor(50.0, 3)!! - 2_396.0) < 1.0)
    }

    // ------------------------------------------------------------------ manual recommendations

    @Test
    fun highRpmLowLoadCruiseSuggestsUpshift() {
        val state = operating(speedKmh = 100.0, gear = 3, load = 25.0, throttle = 20.0, accel = 0.0)
        val result = once(state)
        val rec = result.recommendation!!
        assertEquals(RecommendationType.SHIFT_UP, rec.type)
        assertEquals(3, rec.currentGear)
        assertEquals(4, rec.suggestedGear)
        assertEquals(4_791.8, rec.currentRpm!!, 2.0)
        assertEquals(4_791.8 * (4.0 / 5.6), rec.predictedRpm!!, 2.0)
        assertTrue(rec.confidence >= 0.85)
        assertTrue(rec.voiceTextPt!!.contains("quarta"))
        assertTrue(rec.voiceTextEn!!.contains("fourth"))
        assertTrue(result.shouldSpeak)
        assertEquals(normal.profileId, rec.profileId)
        assertEquals(DrivingSituation.CRUISING, rec.situation)

        // Smooth profile adds the economy hint; Dynamic announces RPM.
        val smoothRec = once(state, profile = smooth).recommendation!!
        assertEquals(RecommendationType.SHIFT_UP, smoothRec.type)
        assertTrue(smoothRec.voiceTextPt!!.contains("económica"))
        val dynamicRec = once(state, profile = dynamic).recommendation!!
        assertEquals(RecommendationType.SHIFT_UP, dynamicRec.type)
        assertTrue(dynamicRec.voiceTextPt!!.contains("RPM"))
        assertTrue(dynamicRec.voiceTextPt!!.contains("4.792") || dynamicRec.voiceTextPt!!.contains("4.791"))
        assertEquals(smooth.profileId, smoothRec.profileId)
    }

    @Test
    fun dieselAndProfileShiftEagernessChangeThresholds() {
        // At ~3067 rpm in 3rd: Normal/Dynamic hold, Smooth shifts up earlier.
        val state = operating(speedKmh = 64.0, gear = 3, load = 25.0, throttle = 20.0)
        val smoothRec = once(state, profile = smooth).recommendation!!
        val normalRec = once(state, profile = normal).recommendation!!
        assertEquals(RecommendationType.SHIFT_UP, smoothRec.type)
        assertTrue(normalRec.type == RecommendationType.MAINTAIN)
        // At 3450 rpm: Normal shifts up, Dynamic holds longer for response.
        val higher = operating(speedKmh = 72.0, gear = 3, load = 25.0, throttle = 20.0)
        assertTrue(manual.expectedRpmFor(72.0, 3)!! in 3_400.0..3_500.0)
        assertEquals(RecommendationType.SHIFT_UP, once(higher, profile = normal).recommendation!!.type)
        assertEquals(RecommendationType.MAINTAIN, once(higher, profile = dynamic).recommendation!!.type)
    }

    @Test
    fun topGearHighRpmMaintains() {
        val state = operating(speedKmh = 200.0, gear = 6, load = 30.0, throttle = 20.0)
        // At 200 km/h in 6th the engine turns ~4450 rpm (> upshift threshold) and there is no higher gear.
        val rec = once(state).recommendation!!
        assertEquals(RecommendationType.MAINTAIN, rec.type)
        assertEquals("top_gear", rec.reasonKey)
        assertEquals(6, rec.suggestedGear)
        assertNull(rec.voiceTextPt)
    }

    @Test
    fun lowRpmUnderLoadSuggestsDownshift() {
        val state = operating(speedKmh = 35.0, gear = 4, load = 70.0, throttle = 50.0, accel = 0.2)
        val rec = once(state).recommendation!!
        assertEquals(RecommendationType.SHIFT_DOWN, rec.type)
        assertEquals(4, rec.currentGear)
        assertEquals(3, rec.suggestedGear)
        assertEquals("low_rpm_under_load", rec.reasonKey)
        assertEquals(1_197.9 * (5.6 / 4.0), rec.predictedRpm!!, 2.0)
        assertTrue(rec.voiceTextPt!!.contains("terceira"))
        // Lugging prevention just below the lugging threshold.
        val lugging = operating(speedKmh = 30.0, gear = 4, load = 55.0, throttle = 45.0, accel = 0.1, rpmOverride = 1_000.0)
        val lugRec = once(lugging).recommendation!!
        assertEquals(RecommendationType.SHIFT_DOWN, lugRec.type)
        assertEquals("lugging_prevention", lugRec.reasonKey)
        assertEquals(3, lugRec.suggestedGear)
    }

    @Test
    fun slowingDownAloneDoesNotSuggestDownshift() {
        val state = operating(speedKmh = 35.0, gear = 4, load = 8.0, throttle = 3.0, accel = -0.9)
        val rec = once(state).recommendation!!
        assertTrue("was ${rec.type}/${rec.reasonKey}", rec.type == RecommendationType.MAINTAIN)
        assertEquals("coasting_hold", rec.reasonKey)
        assertNull(rec.voiceTextPt)
    }

    @Test
    fun uphillHoldsGearAndDownshiftsWhenStruggling() {
        // Uphill in the operating band under load: hold gear and explain why.
        val uphillCruise = operating(speedKmh = 55.0, gear = 4, load = 70.0, throttle = 55.0, accel = 0.0)
        val hold = once(uphillCruise, RoadContext(gradientPercent = 6.0)).recommendation!!
        assertEquals(RecommendationType.MAINTAIN, hold.type)
        assertEquals("uphill_keep_gear", hold.reasonKey)
        assertEquals(DrivingSituation.UPHILL, hold.situation)
        assertTrue(hold.voiceTextPt!!.contains("quarta"))
        assertTrue(hold.voiceTextPt!!.contains("inclinação"))
        // On the flat with the same inputs the situation is different.
        val flat = once(uphillCruise).recommendation!!
        assertEquals(DrivingSituation.CRUISING, flat.situation)

        // Uphill, low RPM, struggling: shift down to keep power available.
        val struggling = operating(speedKmh = 35.0, gear = 4, load = 80.0, throttle = 65.0, accel = -0.1, rpmOverride = 1_050.0)
        val down = once(struggling, RoadContext(gradientPercent = 8.0)).recommendation!!
        assertEquals(RecommendationType.SHIFT_DOWN, down.type)
        assertEquals("uphill_keep_power", down.reasonKey)
        assertEquals(3, down.suggestedGear)
        assertTrue(down.voiceTextPt!!.contains("Subida"))
        assertTrue(down.voiceTextPt!!.contains("terceira"))
    }

    @Test
    fun uphillAvoidsUnnecessaryUpshift() {
        // 4217 rpm in 3rd with high load: on the flat heavy load still allows an upshift at high enough RPM;
        // on a climb the advisor holds the gear instead.
        val state = operating(speedKmh = 88.0, gear = 3, load = 70.0, throttle = 45.0, accel = 0.3)
        val flat = once(state).recommendation!!
        assertEquals(RecommendationType.SHIFT_UP, flat.type)
        val climb = once(state, RoadContext(gradientPercent = 6.0)).recommendation!!
        assertEquals(RecommendationType.MAINTAIN, climb.type)
        assertTrue(climb.reasonKey == "hold_for_power" || climb.reasonKey == "uphill_keep_gear")
        assertFalse(climb.type == RecommendationType.SHIFT_UP)
    }

    // ------------------------------------------------------------------ downhill & curve awareness

    @Test
    fun downhillSuggestsEngineBrakingGear() {
        val state = operating(speedKmh = 60.0, gear = 4, load = 10.0, throttle = 5.0, accel = 0.1)
        val rec = once(state, RoadContext(gradientPercent = -7.0)).recommendation!!
        assertEquals(RecommendationType.SHIFT_DOWN, rec.type)
        assertEquals("downhill_engine_brake", rec.reasonKey)
        assertEquals(3, rec.suggestedGear)
        assertEquals(DrivingSituation.DOWNHILL, rec.situation)
        assertEquals(2_053.6 * (5.6 / 4.0), rec.predictedRpm!!, 2.0)
        assertTrue(rec.voiceTextPt!!.contains("travão motor"))
        assertTrue(rec.voiceTextEn!!.contains("engine braking"))
        // Upcoming steep descent without a known current gradient also prepares a lower gear.
        val ahead = once(state, RoadContext(upcomingSteepDescent = true)).recommendation!!
        assertEquals("downhill_engine_brake", ahead.reasonKey)
        // Engine braking advice can be disabled in custom profiles (gear advisor still advisory only).
        val noEngineBrake = normal.copy(configuration = normal.configuration.copy(gearShift = normal.configuration.gearShift.copy(engineBrakingAdvice = false)))
        val noAdvice = once(state, RoadContext(gradientPercent = -7.0), profile = noEngineBrake).recommendation!!
        assertFalse(noAdvice.type == RecommendationType.SHIFT_DOWN && noAdvice.reasonKey == "downhill_engine_brake")
    }

    @Test
    fun unsafeDownshiftIsRejectedToPreventEngineOverspeed() {
        // 52 km/h in 2nd at ~3740 rpm; 2nd -> 1st ratio 3.5/2.1 => predicted ~6230 rpm > 5720 ceiling (88% of 6500).
        val state = operating(speedKmh = 52.0, gear = 2, load = 5.0, throttle = 3.0, accel = 0.1)
        assertTrue(state.rpm!! in 3_650.0..3_800.0)
        val predicted = manual.predictedRpmAfterShift(state.rpm!!, 2, 1)!!
        assertTrue("predicted $predicted", predicted > 6_500.0 * 0.88)
        val rec = once(state, RoadContext(gradientPercent = -8.0)).recommendation!!
        assertEquals(RecommendationType.MAINTAIN, rec.type)
        assertEquals("downhill_reduce_speed", rec.reasonKey)
        assertFalse(rec.type == RecommendationType.SHIFT_DOWN)
        assertEquals(2, rec.suggestedGear)
        // At a speed where 1st gear is safe the same situation suggests the downshift.
        val slower = operating(speedKmh = 35.0, gear = 2, load = 5.0, throttle = 3.0, accel = 0.1)
        val safeRec = once(slower, RoadContext(gradientPercent = -8.0)).recommendation!!
        assertEquals(RecommendationType.SHIFT_DOWN, safeRec.type)
        assertEquals(1, safeRec.suggestedGear)
        // Already in first gear on a descent: hold gear, do not suggest neutral.
        val first = operating(speedKmh = 25.0, gear = 1, load = 5.0, throttle = 3.0, accel = 0.0)
        val hold = once(first, RoadContext(gradientPercent = -7.0)).recommendation!!
        assertEquals(RecommendationType.MAINTAIN, hold.type)
        assertEquals(1, hold.suggestedGear)
        assertTrue(hold.reasonKey == "downhill_maintain_gear" || hold.reasonKey == "in_range")
    }

    @Test
    fun curveApproachPreparesGearBeforeEntry() {
        // Moderate curve (R=150) 100 m ahead at 70 km/h in 4th: safe downshift to 3rd before entry.
        val state = operating(speedKmh = 70.0, gear = 4, load = 25.0, throttle = 20.0, accel = 0.0)
        val rec = once(state, RoadContext(upcomingCurve = curve(CurveCategory.MODERATE, 100.0, radius = 150.0, paved = true))).recommendation!!
        assertEquals(RecommendationType.SHIFT_DOWN, rec.type)
        assertEquals("curve_prepare", rec.reasonKey)
        assertEquals(3, rec.suggestedGear)
        assertEquals("curve-1", rec.associatedCurveId)
        assertEquals(DrivingSituation.CURVE_APPROACH, rec.situation)
        assertTrue(rec.voiceTextPt!!.contains("terceira"))
        assertTrue(rec.voiceTextPt!!.contains("curva"))
        assertTrue(rec.voiceTextPt!!.contains("Reduza a velocidade gradualmente")) // 70 km/h exceeds advisory
        // Too far away: no curve preparation yet.
        val far = once(state, RoadContext(upcomingCurve = curve(CurveCategory.MODERATE, 500.0, radius = 150.0))).recommendation!!
        assertFalse(far.reasonKey == "curve_prepare")
        // Slight curves do not trigger gear preparation.
        val slight = once(state, RoadContext(upcomingCurve = curve(CurveCategory.SLIGHT, 80.0, radius = 300.0))).recommendation!!
        assertFalse(slight.reasonKey == "curve_prepare")
    }

    @Test
    fun curveOverspeedWithoutSafeGearAsksToReduceSpeed() {
        // Sharp R=50 curve ahead at 95 km/h in 3rd: 3rd -> 2nd would be ~6830 rpm (> 5720 ceiling).
        val state = operating(speedKmh = 95.0, gear = 3, load = 25.0, throttle = 20.0, accel = 0.0)
        val rec = once(state, RoadContext(upcomingCurve = curve(CurveCategory.SHARP, 120.0, radius = 50.0))).recommendation!!
        assertEquals(RecommendationType.MAINTAIN, rec.type)
        assertEquals("curve_reduce_speed_first", rec.reasonKey)
        assertEquals("curve-1", rec.associatedCurveId)
        assertNull(rec.suggestedGear?.takeIf { it != 3 })
        assertTrue(rec.voiceTextPt!!.contains("Reduza a velocidade"))
        assertTrue(rec.voiceTextEn!!.contains("Reduce speed"))
    }

    @Test
    fun noShiftRecommendationInsideDemandingCurve() {
        // High RPM in 2nd while already inside a sharp curve: must not ask to shift mid-corner.
        val state = operating(speedKmh = 50.0, gear = 2, load = 25.0, throttle = 20.0, accel = 0.0)
        val inside = curve(CurveCategory.SHARP, 0.0, inside = true, radius = 60.0)
        val rec = once(state, RoadContext(upcomingCurve = inside)).recommendation!!
        assertEquals(RecommendationType.MAINTAIN, rec.type)
        assertEquals("in_curve_hold", rec.reasonKey)
        assertEquals(DrivingSituation.INSIDE_CURVE, rec.situation)
        assertNull(rec.voiceTextPt)
        // After the curve ends the same operating state would suggest an upshift.
        val after = once(state).recommendation!!
        assertEquals(RecommendationType.SHIFT_UP, after.type)
    }

    // ------------------------------------------------------------------ missing data, unsupported & invalid inputs

    @Test
    fun missingOrInvalidTelemetryProducesNoShiftAdvice() {
        val valid = operating(speedKmh = 100.0, gear = 3)
        // Without OBD RPM the vehicle-property model now provides an advisory recommendation.
        for (state in listOf(valid.copy(rpm = null), valid.copy(telemetryFresh = false), valid.copy(rpmFromObd = false))) {
            val modelRec = once(state).recommendation!!
            assertTrue(modelRec.reasonKey.startsWith("model_"))
            assertTrue(modelRec.modelBased)
        }
        assertEquals("telemetry_unavailable", once(valid.copy(speedSourceValid = false)).recommendation!!.reasonKey)
        assertEquals("invalid_rpm", once(valid.copy(rpm = 12_000.0)).recommendation!!.reasonKey)
        assertEquals("invalid_speed", once(valid.copy(speedKmh = -5.0)).recommendation!!.reasonKey)
        assertEquals(RecommendationType.NO_RECOMMENDATION, once(valid.copy(rpm = 12_000.0)).recommendation!!.type)
        // With ratios known, OBD RPM + speed can infer a missing current gear; without ratios it stays unknown.
        val inferred = once(operating(speedKmh = 60.0, gear = null)).recommendation!!
        assertFalse(inferred.reasonKey == "gear_unknown")
        val noRatios = manual.copy(gearRatios = emptyList(), finalDriveRatio = null)
        val unknownGear = operating(vehicle = noRatios, speedKmh = 60.0, gear = null)
        val rec = once(unknownGear, vehicle = noRatios).recommendation!!
        assertEquals("gear_unknown", rec.reasonKey)
        assertEquals(RecommendationType.NO_RECOMMENDATION, rec.type)
        assertNull(rec.voiceTextPt)
        // Neutral and reverse.
        assertEquals("neutral_or_reverse", once(operating(speedKmh = 20.0, gear = 0, rpmOverride = 900.0)).recommendation!!.reasonKey)
        assertEquals("neutral_or_reverse", once(operating(speedKmh = 10.0, gear = -1, rpmOverride = 1500.0)).recommendation!!.reasonKey)
        // Gear number beyond configured gear count.
        assertEquals("invalid_gear", once(operating(speedKmh = 60.0, gear = 7, rpmOverride = 2_000.0)).recommendation!!.reasonKey)
        // Stationary vehicle.
        assertEquals("stationary", once(operating(speedKmh = 0.0, gear = 1, rpmOverride = 800.0)).recommendation!!.reasonKey)
        // Advisor disabled by profile setting.
        val disabled = normal.copy(configuration = normal.configuration.copy(gearShift = normal.configuration.gearShift.copy(advisorEnabled = false)))
        assertNull(once(valid, profile = disabled).recommendation)
    }

    @Test
    fun incorrectGearInformationIsDetectedUsingRatios() {
        // 80 km/h in 4th should be ~2738 rpm; a reading of 1200 rpm is > 40% off and flagged.
        val implausible = operating(speedKmh = 80.0, gear = 4, rpmOverride = 1_200.0, load = 60.0, throttle = 50.0)
        val rec = once(implausible).recommendation!!
        assertEquals(RecommendationType.NO_RECOMMENDATION, rec.type)
        assertEquals("inconsistent_gear_rpm", rec.reasonKey)
        assertTrue(rec.confidence < 0.2)
        // Driver-selected gear is accepted as a valid source when consistent.
        val driverSelected = operating(speedKmh = 100.0, gear = 3, gearSource = GearSource.DRIVER_SELECTED)
        assertEquals(RecommendationType.SHIFT_UP, once(driverSelected).recommendation!!.type)
        // Simulation source is accepted too (development mode).
        val simulated = operating(speedKmh = 100.0, gear = 3, gearSource = GearSource.SIMULATION)
        assertEquals(RecommendationType.SHIFT_UP, once(simulated).recommendation!!.type)
    }

    @Test
    fun missingGearRatiosLowersConfidenceAndUsesConservativeBounds() {
        val noRatios = manual.copy(gearRatios = emptyList(), finalDriveRatio = null)
        // High RPM low load: upshift suggested without a predicted RPM.
        val cruise = operating(noRatios, speedKmh = 90.0, gear = 3, rpmOverride = 4_200.0, load = 25.0, throttle = 20.0, accel = 0.0)
        val up = once(cruise, vehicle = noRatios).recommendation!!
        assertEquals(RecommendationType.SHIFT_UP, up.type)
        assertEquals(4, up.suggestedGear)
        assertNull(up.predictedRpm)
        assertTrue(up.confidence in 0.5..0.7)
        // High load without ratios: no upshift without knowing the resulting RPM.
        val loaded = operating(noRatios, speedKmh = 90.0, gear = 3, rpmOverride = 4_200.0, load = 80.0, throttle = 65.0, accel = 0.6)
        val hold = once(loaded, vehicle = noRatios).recommendation!!
        assertEquals(RecommendationType.MAINTAIN, hold.type)
        // Curve preparation without ratios: qualitative target gear, lower confidence.
        val approach = operating(noRatios, speedKmh = 60.0, gear = 4, rpmOverride = 2_000.0, load = 25.0, throttle = 20.0, accel = 0.0)
        val curveRec = once(approach, RoadContext(upcomingCurve = curve(CurveCategory.MODERATE, 100.0, radius = 150.0)), vehicle = noRatios).recommendation!!
        assertEquals(RecommendationType.SHIFT_DOWN, curveRec.type)
        assertEquals(3, curveRec.suggestedGear)
        assertNull(curveRec.predictedRpm)
        assertTrue(curveRec.confidence < 0.7)
    }

    @Test
    fun upshiftThatWouldLugEngineIsRejected() {
        // Large ratio step 2nd (1.5) -> 3rd (0.4): 4000 rpm would drop to ~1067 rpm (< lug min 1150).
        val wide = manual.copy(gearCount = 3, gearRatios = listOf(4.0, 1.5, 0.4), finalDriveRatio = 4.0)
        val state = operating(wide, speedKmh = 77.9, gear = 2, load = 30.0, throttle = 20.0, accel = 0.0, rpmOverride = 4_000.0)
        val rec = once(state, vehicle = wide).recommendation!!
        assertEquals(RecommendationType.MAINTAIN, rec.type)
        assertEquals("upshift_would_lug", rec.reasonKey)
        assertEquals(1_066.7, rec.predictedRpm!!, 5.0)
        assertFalse(rec.type == RecommendationType.SHIFT_UP)
    }

    @Test
    fun automaticTransmissionReceivesAdviceNotGearCommands() {
        val automatic = manual.copy(transmissionType = TransmissionType.AUTOMATIC)
        val lugging = operating(automatic, speedKmh = 60.0, gear = null, rpmOverride = 1_100.0, load = 75.0, throttle = 50.0)
        val adv = once(lugging, vehicle = automatic).recommendation!!
        assertEquals(RecommendationType.AUTOMATIC_ADVICE, adv.type)
        assertEquals("automatic_lugging", adv.reasonKey)
        assertNull(adv.suggestedGear)
        assertTrue(adv.voiceTextPt!!.contains("caixa"))
        val inRange = operating(automatic, speedKmh = 60.0, gear = 5, rpmOverride = 2_200.0, load = 30.0, throttle = 20.0)
        val ok = once(inRange, vehicle = automatic).recommendation!!
        assertEquals(RecommendationType.MAINTAIN, ok.type)
        val neverShift = listOf(lugging, inRange, operating(automatic, speedKmh = 100.0, gear = null, rpmOverride = 4_500.0, load = 10.0, throttle = 5.0))
            .map { once(it, vehicle = automatic).recommendation!! }
        assertTrue(neverShift.none { it.type == RecommendationType.SHIFT_UP || it.type == RecommendationType.SHIFT_DOWN })
        val cvt = manual.copy(transmissionType = TransmissionType.CVT)
        val cvtRec = once(operating(cvt, speedKmh = 60.0, gear = null, rpmOverride = 1_100.0, load = 70.0, throttle = 50.0), vehicle = cvt).recommendation!!
        assertEquals(RecommendationType.AUTOMATIC_ADVICE, cvtRec.type)
        // Dual-clutch with reliable gear information follows the sequential logic.
        val dct = manual.copy(transmissionType = TransmissionType.DUAL_CLUTCH)
        val dctState = operating(dct, speedKmh = 100.0, gear = 3, load = 25.0, throttle = 20.0)
        assertEquals(RecommendationType.SHIFT_UP, once(dctState, vehicle = dct).recommendation!!.type)
    }

    @Test
    fun electricVehicleNeverReceivesShiftSuggestions() {
        val ev = VehicleConfig.defaultElectric()
        val lowBattery = VehicleOperatingState(
            rpm = 0.0, speedKmh = 50.0, currentGear = null, engineLoadPercent = null, batterySocPercent = 15.0,
            motorPowerKw = 20.0, motorSpeedRpm = 4_000.0, timestampMillis = 1_000L,
        )
        val rec = once(lowBattery, vehicle = ev).recommendation!!
        assertEquals(RecommendationType.EV_ADVICE, rec.type)
        assertEquals("ev_low_battery", rec.reasonKey)
        assertNull(rec.suggestedGear)
        assertTrue(rec.voiceTextPt!!.contains("Bateria"))
        val descent = once(lowBattery.copy(batterySocPercent = 60.0), RoadContext(upcomingSteepDescent = true), vehicle = ev).recommendation!!
        assertEquals("ev_regen_downhill", descent.reasonKey)
        val hardAccel = once(
            lowBattery.copy(batterySocPercent = 60.0, motorPowerKw = 60.0, longitudinalAccelerationMps2 = 2.0), vehicle = ev,
        ).recommendation!!
        assertEquals("ev_smooth", hardAccel.reasonKey)
        val cruise = once(lowBattery.copy(batterySocPercent = 60.0, motorPowerKw = 15.0), vehicle = ev).recommendation!!
        assertEquals(RecommendationType.MAINTAIN, cruise.type)
        assertEquals("ev_efficient", cruise.reasonKey)
        // Even with a very high RPM reading, an EV never gets a shift recommendation.
        val highRpm = once(lowBattery.copy(rpm = 9_000.0, batterySocPercent = 60.0), vehicle = ev).recommendation!!
        assertFalse(highRpm.type == RecommendationType.SHIFT_UP || highRpm.type == RecommendationType.SHIFT_DOWN)
        assertNull(highRpm.suggestedGear)
    }

    @Test
    fun hybridInElectricModeReceivesEvAdvice() {
        val hybrid = manual.copy(engineType = EngineType.HYBRID_PETROL, transmissionType = TransmissionType.HYBRID, fuelType = FuelType.PETROL)
        val evMode = VehicleOperatingState(
            rpm = 0.0, speedKmh = 40.0, currentGear = null, engineLoadPercent = null, motorPowerKw = 12.0,
            batterySocPercent = 55.0, timestampMillis = 1_000L,
        )
        val rec = once(evMode, vehicle = hybrid).recommendation!!
        assertTrue(rec.type == RecommendationType.EV_ADVICE || rec.type == RecommendationType.MAINTAIN)
        assertEquals("ev_efficient", rec.reasonKey)
        assertNull(rec.suggestedGear)
    }

    // ------------------------------------------------------------------ hysteresis, persistence, voice

    @Test
    fun recommendationRequiresPersistenceAndRespectsCooldown() {
        val advisor = GearShiftAdvisor() // uses profile minPersistenceEvaluations = 2
        val upState = operating(speedKmh = 100.0, gear = 3, load = 25.0, throttle = 20.0, timestamp = 10_000L)
        val first = advisor.evaluate(upState, RoadContext(), manual, normal)
        assertNull(first.recommendation) // one evaluation is not enough
        assertFalse(first.shouldSpeak)
        assertFalse(first.newRecommendation)
        val second = advisor.evaluate(upState.copy(timestampMillis = 10_200L), RoadContext(), manual, normal)
        assertNotNull(second.recommendation)
        assertTrue(second.newRecommendation)
        assertTrue(second.shouldSpeak)
        assertEquals(RecommendationType.SHIFT_UP, second.recommendation!!.type)
        val third = advisor.evaluate(upState.copy(timestampMillis = 10_400L), RoadContext(), manual, normal)
        assertFalse(third.newRecommendation)
        assertFalse(third.shouldSpeak)
        assertEquals(second.recommendation!!.recommendationId, third.recommendation!!.recommendationId)

        // Different shift suggestion within the 4-second cooldown: candidate persists but active stays.
        val downState = operating(speedKmh = 35.0, gear = 4, load = 70.0, throttle = 50.0, timestamp = 11_000L, rpmOverride = 1_197.9)
        advisor.evaluate(downState, RoadContext(), manual, normal)
        val blocked = advisor.evaluate(downState.copy(timestampMillis = 11_200L), RoadContext(), manual, normal)
        assertFalse(blocked.newRecommendation)
        assertEquals(RecommendationType.SHIFT_UP, blocked.recommendation!!.type)
        // After the cooldown elapsed the confirmed candidate replaces the active recommendation.
        val late = advisor.evaluate(downState.copy(timestampMillis = 14_200L), RoadContext(), manual, normal)
        assertTrue(late.newRecommendation)
        assertEquals(RecommendationType.SHIFT_DOWN, late.recommendation!!.type)
        assertTrue(late.shouldSpeak)
        // Non-shift outcome (driver actually shifted into 4th) replaces the shift suggestion immediately.
        val shifted = operating(speedKmh = 90.0, gear = 4, load = 25.0, throttle = 20.0, timestamp = 14_400L)
        advisor.evaluate(shifted, RoadContext(), manual, normal)
        val maintain = advisor.evaluate(shifted.copy(timestampMillis = 14_600L), RoadContext(), manual, normal)
        assertTrue(maintain.newRecommendation)
        assertEquals(RecommendationType.MAINTAIN, maintain.recommendation!!.type)
    }

    @Test
    fun noiseFluctuationDoesNotFlipRecommendation() {
        val advisor = GearShiftAdvisor()
        val base = operating(speedKmh = 100.0, gear = 3, load = 25.0, throttle = 20.0, timestamp = 1_000L)
        advisor.evaluate(base, RoadContext(), manual, normal)
        val established = advisor.evaluate(base.copy(timestampMillis = 1_200L), RoadContext(), manual, normal)
        assertEquals(RecommendationType.SHIFT_UP, established.recommendation!!.type)
        // Tiny RPM fluctuation around the threshold within cooldown does not flip the active recommendation.
        val jitter = base.copy(rpm = base.rpm!! - 350.0, timestampMillis = 1_500L)
        val r1 = advisor.evaluate(jitter.copy(timestampMillis = 1_600L), RoadContext(), manual, normal)
        assertFalse(r1.newRecommendation)
        assertEquals(RecommendationType.SHIFT_UP, r1.recommendation!!.type)
        advisor.reset()
        assertNull(advisor.evaluate(jitter, RoadContext(), manual, normal).recommendation)
    }

    @Test
    fun voiceIsSuppressedWhenDisabledInProfile() {
        val silent = normal.copy(configuration = normal.configuration.copy(gearShift = normal.configuration.gearShift.copy(voiceEnabled = false)))
        val state = operating(speedKmh = 100.0, gear = 3, load = 25.0, throttle = 20.0)
        val result = once(state, profile = silent)
        assertEquals(RecommendationType.SHIFT_UP, result.recommendation!!.type)
        assertFalse(result.shouldSpeak)
        assertNull(result.voiceTextPt)
    }

    @Test
    fun adviceForDefensiveProfileIsMoreConservative() {
        val state = operating(speedKmh = 35.0, gear = 4, load = 60.0, throttle = 45.0, accel = 0.1)
        // Same state, normal vs defensive: defensive downshifts earlier (higher RPM threshold) with different policy.
        val normalPlan = GearShiftAdvisor().planFor(manual, normal)
        val defensivePlan = GearShiftAdvisor().planFor(manual, defensive)
        assertTrue(defensivePlan.downshiftRpm > normalPlan.downshiftRpm || defensivePlan.bandLow >= normalPlan.bandLow)
        val rec = once(state, profile = defensive).recommendation!!
        assertTrue(rec.type == RecommendationType.SHIFT_DOWN || rec.type == RecommendationType.MAINTAIN)
        assertNotNull(rec.reasonPt)
    }
}
