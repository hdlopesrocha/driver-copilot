package com.roadcopilot.gear

import com.roadcopilot.profile.BuiltInProfiles
import com.roadcopilot.vehicle.VehicleCatalog
import com.roadcopilot.vehicle.VehicleConfig
import com.roadcopilot.vehicle.VehicleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleShiftModelTest {
    private val profile = BuiltInProfiles.normal()
    private val advisor = GearShiftAdvisor(minPersistenceOverride = 1)

    private fun state(
        vehicle: VehicleConfig,
        speedKmh: Double,
        rpm: Double? = null,
        gear: Int? = null,
        load: Double? = null,
        cargoKg: Double? = null,
        batterySoc: Double? = null,
    ) = VehicleOperatingState(
        rpm = rpm, speedKmh = speedKmh, currentGear = gear,
        gearSource = if (gear != null) GearSource.OBD_EXTENSION else GearSource.UNKNOWN,
        engineLoadPercent = load, rpmFromObd = rpm != null, telemetryFresh = rpm != null,
        cargoLoadKg = cargoKg, batterySocPercent = batterySoc, speedSourceValid = true, timestampMillis = 10_000L,
    )

    @Test
    fun bicycleRecommendationUsesChainringAndCassetteTeethAndBikeType() {
        val road = VehicleCatalog.byId("trek-domane-al2")!!.toConfig("road")
        val mtb = VehicleCatalog.byId("trek-marlin-6")!!.toConfig("mtb")
        val roadAdvice = VehicleShiftModel.bicycleAdvice(25.0, 0.0, 5.0, road)!!
        assertTrue(roadAdvice.chainringTooth in road.chainringsTeeth)
        assertTrue(roadAdvice.sprocketTooth in road.cassetteTeeth)
        assertTrue(roadAdvice.cadenceRpm in 70.0..105.0)
        assertTrue(roadAdvice.developmentMeters > 1.0)
        val mtbAdvice = VehicleShiftModel.bicycleAdvice(14.0, 0.0, 5.0, mtb)!!
        assertTrue(mtbAdvice.sprocketTooth in mtb.cassetteTeeth)
        assertTrue(mtbAdvice.targetCadenceRpm < roadAdvice.targetCadenceRpm) // road bike higher cadence target
        val uphill = VehicleShiftModel.bicycleAdvice(10.0, 6.0, 10.0, road)!!
        val flat = VehicleShiftModel.bicycleAdvice(10.0, 0.0, 0.0, road)!!
        // Uphill + cargo uses an easier gear (higher front/rear ratio = more teeth at the rear).
        assertTrue(uphill.ratio >= flat.ratio)
        assertTrue(uphill.targetCadenceRpm < flat.targetCadenceRpm)

        val result = advisor.evaluate(state(road, 25.0), RoadContext(gradientPercent = 1.0), road, profile)
        val rec = result.recommendation!!
        assertEquals(RecommendationType.BICYCLE_GEAR, rec.type)
        assertNotNull(rec.suggestedChainringTooth)
        assertNotNull(rec.suggestedSprocketTooth)
        assertTrue(rec.modelBased)
        assertNotNull(rec.voiceTextPt)
        val missing = road.copy(chainringsTeeth = emptyList(), cassetteTeeth = emptyList())
        assertEquals(RecommendationType.NO_RECOMMENDATION, advisor.evaluate(state(missing, 20.0), RoadContext(), missing, profile).recommendation!!.type)
    }

    @Test
    fun carWithoutObdRecommendsGearFromSpeedGradeAndCargo() {
        val golf = VehicleCatalog.byId("vw-golf-20-tdi")!!.toConfig("golf")
        val flat = VehicleShiftModel.carAdvice(90.0, 0.0, 0.0, golf, profile, null, advisor.planFor(golf, profile))!!
        val uphill = VehicleShiftModel.carAdvice(90.0, 6.0, 250.0, golf, profile, null, advisor.planFor(golf, profile))!!
        assertNotNull(flat.suggestedGear)
        assertNotNull(uphill.suggestedGear)
        assertTrue("uphill ${uphill.suggestedGear} vs flat ${flat.suggestedGear}", uphill.suggestedGear!! <= flat.suggestedGear!!)
        assertTrue(uphill.engineLoadFraction!! >= flat.engineLoadFraction!!)
        assertEquals(ModelAdviceKind.GEAR_SUGGESTION, flat.kind)

        // With a known current gear, the same model produces shift down/up when the gear is unsuitable.
        val highGear = VehicleShiftModel.carAdvice(30.0, 0.0, 0.0, golf, profile, 6, advisor.planFor(golf, profile))!!
        val lowGear = VehicleShiftModel.carAdvice(90.0, 0.0, 0.0, golf, profile, 2, advisor.planFor(golf, profile))!!
        assertEquals(ModelAdviceKind.SHIFT_DOWN, highGear.kind)
        assertEquals(ModelAdviceKind.SHIFT_UP, lowGear.kind)

        val result = advisor.evaluate(state(golf, 90.0, rpm = null, gear = null), RoadContext(gradientPercent = 0.0), golf, profile)
        val rec = result.recommendation!!
        assertTrue(rec.modelBased)
        assertTrue(rec.type == RecommendationType.GEAR_SUGGESTION || rec.type == RecommendationType.MAINTAIN || rec.type == RecommendationType.SHIFT_UP || rec.type == RecommendationType.SHIFT_DOWN)
        assertNotNull(rec.suggestedGear)
    }

    @Test
    fun electricScooterAndEbikeUseDifferentAdvicePaths() {
        val scooter = VehicleCatalog.byId("xiaomi-mi-pro-2")!!.toConfig("scooter")
        val scooterResult = advisor.evaluate(state(scooter, 18.0, batterySoc = 15.0), RoadContext(), scooter, profile).recommendation!!
        assertEquals(RecommendationType.EV_ADVICE, scooterResult.type)
        assertNull(scooterResult.suggestedGear)
        val scooterNormal = advisor.evaluate(state(scooter, 18.0, batterySoc = 70.0), RoadContext(), scooter, profile).recommendation!!
        assertEquals("scooter_no_gears", scooterNormal.reasonKey)

        val ebike = VehicleCatalog.byId("trek-allant-7")!!.toConfig("ebike")
        val eResult = advisor.evaluate(state(ebike, 22.0, batterySoc = 70.0), RoadContext(gradientPercent = 2.0), ebike, profile).recommendation!!
        assertEquals(RecommendationType.BICYCLE_GEAR, eResult.type)
        assertNotNull(eResult.suggestedChainringTooth)
        assertEquals(VehicleType.E_BIKE, ebike.vehicleType)
    }

    @Test
    fun infersGearFromObdRpmAndSpeedWhenRatiosAvailable() {
        val golf = VehicleCatalog.byId("vw-golf-20-tdi")!!.toConfig("golf")
        val rpm = golf.expectedRpmFor(80.0, 4)!!
        assertEquals(4, VehicleShiftModel.inferGearFromObd(80.0, rpm, golf))
        assertNull(VehicleShiftModel.inferGearFromObd(80.0, 10_500.0, golf))
        val noRatios = VehicleConfig()
        assertNull(VehicleShiftModel.inferGearFromObd(80.0, 2000.0, noRatios))
    }
}
