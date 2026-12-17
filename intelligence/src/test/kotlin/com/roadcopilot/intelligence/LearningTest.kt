package com.roadcopilot.intelligence

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.profile.BuiltInProfiles
import com.roadcopilot.profile.DrivingAnalyticsSettings
import com.roadcopilot.vehicle.DtcKind
import com.roadcopilot.vehicle.DtcRecord
import com.roadcopilot.vehicle.ParameterId
import com.roadcopilot.vehicle.VehicleConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LearningTest {
    private val normal = BuiltInProfiles.normal()
    private val vehicle = VehicleConfig.defaultPetrolManual()
    private val analytics = DrivingAnalyticsSettings()

    // ------------------------------------------------------------------ Driver behaviour learning

    private fun fillTrip(learning: DriverBehaviourLearning, tripId: String, vehicleId: String, profileId: String, startMs: Long = 0L): Int {
        learning.beginTrip(tripId, vehicleId, profileId)
        for (i in 0 until 90) {
            val ts = startMs + i * 1000L
            val speed = 40.0 + (i % 20) * 1.0
            val rpm = 1800.0 + (i % 10) * 100.0
            val gear = if (i < 45) 3 else 4
            val aLong = when {
                i > 0 && i % 15 == 0 -> 3.0
                i > 0 && i % 17 == 0 -> -4.0
                else -> 0.1
            }
            learning.observeTick(
                tripId,
                DriverTick(
                    timestampMillis = ts, speedKmh = speed, rpm = rpm, gear = gear, longitudinalAccelMps2 = aLong,
                    lateralAccelMps2 = if (i % 10 == 0) 1.0 else 0.2, fuelRateLph = 6.0, gradientPercent = 4.0,
                    roadClass = "primary", speedLimitKmh = 60.0,
                ),
                analytics,
            )
        }
        repeat(5) {
            learning.recordCurveApproach(
                tripId,
                CurveApproachSample(
                    curveId = "c$it", category = CurveCategory.MODERATE, entrySpeedKmh = 100.0, minSpeedKmh = 75.0,
                    exitSpeedKmh = 85.0, maxLateralAccelMps2 = 2.5, brakedBeforeEntry = it < 2, advisoryUpperBoundKmh = 80.0,
                    timestampMillis = startMs + 10_000L + it * 1000L,
                ),
            )
        }
        return learning.statsFor(vehicleId, profileId).sampleCount.toInt()
    }

    @Test
    fun learningAccumulatesRpmGearsBrakingFuelAndCurves() {
        val learning = DriverBehaviourLearning()
        val vehicleId = "veh-1"
        val profileId = normal.profileId
        learning.beginTrip("trip-1", vehicleId, profileId)
        assertNull(learning.observeTick("unknown", DriverTick(0, 50.0), analytics))
        val count = fillTrip(learning, "trip-2", vehicleId, profileId)
        // Fill trip 2 separately then finish; trip 1 was empty except begin? finish it too.
        learning.discardTrip("trip-1")
        // Recreate the real trip because fillTrip used trip-2.
        val contribution = learning.finishTrip("trip-2", 200_000L)
        assertNotNull(contribution)
        val c = contribution!!
        assertEquals(vehicleId, c.vehicleId)
        assertEquals(profileId, c.profileId)
        assertEquals(1, c.tripsCount)
        assertEquals(200_000L, c.lastTripAtMillis)
        assertTrue("samples=${c.sampleCount}", c.sampleCount >= 89)
        assertTrue(c.distanceKm > 0.8)
        assertTrue(c.averageRpm!! in 1800.0..2800.0)
        assertTrue(c.rpmStdDev!! > 0.0)
        assertEquals(89L, c.gearSamples["3"]!! + c.gearSamples["4"]!!)
        assertEquals(1L, c.gears["3"]!!.shiftUpCount)
        assertEquals(2200.0, c.gears["3"]!!.averageShiftUpRpm!!, 1e-6)
        assertTrue(c.harshAccelCount >= 4)
        assertTrue(c.harshBrakeCount >= 4)
        assertTrue(c.harshBrakingPer100Km!! > 1.0)
        assertTrue(c.smoothnessScore!! in 0.0..1.0)
        val uphill = c.fuelConditions["UPHILL"]
        assertNotNull(uphill)
        assertTrue(uphill!!.consumptionL100!! in 5.0..25.0)
        assertNotNull(c.fuelConditions["RURAL_ROAD"])
        assertEquals(5, c.curves["MODERATE"]!!.count)
        assertEquals(2, c.curves["MODERATE"]!!.brakedBeforeCount)
        assertEquals(5, c.curves["MODERATE"]!!.lateBrakingCount)
        assertEquals(1.25, c.curves["MODERATE"]!!.averageEntryRatioToAdvisory!!, 1e-9)

        val stats = learning.statsFor(vehicleId, profileId)
        assertEquals(1, stats.tripsCount)
        assertEquals(contribution.sampleCount, stats.sampleCount)
        assertEquals(count.toLong(), stats.sampleCount)
    }

    @Test
    fun adaptiveAdviceIsDerivedAndSafetyClamped() {
        val learning = DriverBehaviourLearning()
        val vehicleId = "veh-1"
        fillTrip(learning, "trip-1", vehicleId, normal.profileId)
        val contribution = learning.finishTrip("trip-1", 100_000L)!!
        val advice = learning.advice(vehicleId, normal.profileId, normal, vehicle, conditions = listOf("UPHILL"))
        assertTrue(advice.ready)
        assertTrue(advice.modelConfidence > 0.1)
        assertTrue(advice.lookAheadLeadFactor in 1.0..1.25)
        assertTrue(advice.lookAheadLeadFactor > 1.0)
        assertEquals(2200.0, advice.preferredShiftUpRpm!!, 1e-6)
        assertNotNull(advice.fuelEstimateL100)
        assertTrue(advice.fuelEstimatesByCondition.containsKey("UPHILL"))
        assertNotNull(advice.averageCurveEntryRatioToAdvisory)
        assertEquals(0.4, advice.averageBrakedBeforeCurveFraction!!, 1e-9)
        assertTrue(advice.notesPt.isNotEmpty() && advice.notesEn.isNotEmpty())

        // Extreme observed shift RPM must be clamped to the vehicle's safe band.
        val extreme = DriverBehaviourLearning()
        extreme.beginTrip("extreme", "veh-2", normal.profileId)
        for (i in 0 until 70) {
            extreme.observeTick(
                "extreme",
                DriverTick(
                    timestampMillis = i * 1000L, speedKmh = 90.0, rpm = 9000.0, gear = if (i < 35) 2 else 3,
                    longitudinalAccelMps2 = 0.2,
                ),
                analytics,
            )
        }
        extreme.finishTrip("extreme", 100_000L)
        val extremeAdvice = extreme.advice("veh-2", normal.profileId, normal, vehicle)
        assertTrue(extremeAdvice.ready)
        assertTrue(extremeAdvice.preferredShiftUpRpm!! <= vehicle.safeMaxRpm() * 0.78 + 1e-6)
        assertTrue(extremeAdvice.preferredShiftUpRpm!! >= vehicle.operatingRange().start + 249.0)
        assertTrue(extremeAdvice.safetyClampsAppliedPt.isNotEmpty())
        assertTrue(extremeAdvice.lookAheadLeadFactor <= 1.25)

        // Context-specific fuel estimate is used when requested condition matches.
        val up = learning.advice(vehicleId, normal.profileId, normal, vehicle, conditions = listOf("UPHILL"))
        assertEquals(contribution.fuelConditions["UPHILL"]!!.consumptionL100!!, up.fuelEstimateL100!!, 1e-9)
    }

    @Test
    fun contributionsRebuildExportResetAndPerDriverVehicleSeparation() {
        val learning = DriverBehaviourLearning()
        fillTrip(learning, "t1", "veh-A", normal.profileId)
        val c1 = learning.finishTrip("t1", 100_000L)!!
        fillTrip(learning, "t2", "veh-A", BuiltInProfiles.smooth().profileId, startMs = 200_000L)
        val c2 = learning.finishTrip("t2", 300_000L)!!
        fillTrip(learning, "t3", "veh-B", normal.profileId, startMs = 400_000L)
        val c3 = learning.finishTrip("t3", 500_000L)!!

        assertEquals(1, learning.statsFor("veh-A", normal.profileId).tripsCount)
        assertEquals(1, learning.statsFor("veh-A", BuiltInProfiles.smooth().profileId).tripsCount)
        assertEquals(1, learning.statsFor("veh-B", normal.profileId).tripsCount)

        // Rebuild from included contributions only (simulating exclusion of an excluded trip).
        learning.rebuildFromContributions(listOf(c1, c3))
        assertEquals(1, learning.statsFor("veh-A", normal.profileId).tripsCount)
        assertEquals(0, learning.statsFor("veh-A", BuiltInProfiles.smooth().profileId).tripsCount)
        assertEquals(c1.sampleCount, learning.statsFor("veh-A", normal.profileId).sampleCount)
        assertEquals(1, learning.statsFor("veh-B", normal.profileId).tripsCount)
        assertNull(learning.statsFor("veh-A", BuiltInProfiles.smooth().profileId).takeIf { it.sampleCount > 0 })

        // Export/import roundtrip.
        val exported = learning.exportJson()
        assertTrue(exported.contains("veh-A"))
        val imported = DriverBehaviourLearning()
        assertEquals(2, imported.importJson(exported))
        assertEquals(c1.sampleCount, imported.statsFor("veh-A", normal.profileId).sampleCount)

        // Reset vehicle only clears that vehicle.
        learning.resetVehicle("veh-A")
        assertEquals(0L, learning.statsFor("veh-A", normal.profileId).sampleCount)
        assertEquals(1, learning.statsFor("veh-B", normal.profileId).tripsCount)
        // Reset driver clears all vehicles for that profile.
        learning.resetDriver(normal.profileId)
        assertEquals(0, learning.statsFor("veh-B", normal.profileId).tripsCount)
        learning.resetAll()
        assertTrue(learning.baseData().isEmpty())
    }

    // ------------------------------------------------------------------ Vehicle learning & calibration

    private fun calibratedVehicle() = VehicleConfig.defaultPetrolManual().copy(
        gearRatios = listOf(3.5, 2.1, 1.4, 1.0, 0.8, 0.65), finalDriveRatio = 4.0, gearCount = 6, wheelRadiusMeters = 0.31,
    )

    private fun feedVehicleLearning(learning: VehicleLearning, vehicle: VehicleConfig, vehicleId: String) {
        var ts = 1_000L
        // Idle samples.
        repeat(15) {
            learning.observe(vehicleId, ts, rpm = 800.0, speedKmh = 0.0, gear = 0, engineLoadPercent = 5.0, fuelRateLph = 0.8)
            ts += 1000L
        }
        val speeds = listOf(20.0, 35.0, 50.0, 65.0, 80.0, 100.0)
        for (g in 1..6) {
            val rpm = vehicle.expectedRpmFor(speeds[g - 1], g)!!
            repeat(40) {
                learning.observe(vehicleId, ts, rpm = rpm, speedKmh = speeds[g - 1], gear = g, engineLoadPercent = 25.0, fuelRateLph = 4.0)
                ts += 1000L
            }
        }
    }

    @Test
    fun vehicleLearningCalibratesGearsIdleShiftPointsAndFuelModel() {
        val calibrated = calibratedVehicle()
        val learning = VehicleLearning()
        feedVehicleLearning(learning, calibrated, "veh-1")
        val stats = learning.snapshot("veh-1")
        assertEquals(255L, stats.sampleCount)
        assertEquals(800.0, stats.idleRpmEstimate!!, 1e-6)
        assertEquals(6, stats.gears.size)
        for (g in 1..6) {
            val speed = listOf(20.0, 35.0, 50.0, 65.0, 80.0, 100.0)[g - 1]
            val expectedRatio = calibrated.expectedRpmFor(speed, g)!! / speed
            assertEquals(expectedRatio, stats.gears[g.toString()]!!.meanRpmPerKmh!!, 0.05)
            assertEquals(40L, stats.gears[g.toString()]!!.sampleCount)
        }
        assertTrue(stats.gears["1"]!!.shiftUpCount == 1L)
        assertTrue(stats.gears["1"]!!.averageShiftUpRpm!! in 1000.0..3000.0)
        assertTrue(stats.fuelSampleCount >= 200)
        assertEquals(4.0, stats.estimatedFuelRateLph(25.0, 50.0)!!, 1e-9)
        assertEquals(8.0, stats.estimatedConsumptionL100(50.0, 25.0)!!, 1e-9)
        assertTrue(stats.modelConfidence > 0.25)

        val proposal = learning.proposal("veh-1", calibrated)
        assertTrue(proposal.ready)
        assertEquals(GearConfigConsistency.MATCH, proposal.consistency)
        assertEquals(6, proposal.inferredRpmPerKmh.size)
        assertNotNull(proposal.suggestedRpmMin)
        assertNotNull(proposal.suggestedRpmMax)
        assertTrue(proposal.suggestedRpmMin!! < proposal.suggestedRpmMax!!)
        assertTrue(proposal.suggestedRpmMax!! <= calibrated.safeMaxRpm() * 0.78 + 1e-6)
        assertNotNull(proposal.suggestedGearRatios)
        assertEquals(6, proposal.suggestedGearRatios!!.size)
        calibrated.gearRatios.forEachIndexed { i, ratio -> assertEquals(ratio, proposal.suggestedGearRatios!![i], 0.05) }
        assertTrue(proposal.suggestedIdleRpm!! in 780.0..820.0)

        // Nothing is applied without explicit confirmation.
        val unchanged = learning.applyToVehicle(calibrated, proposal, userConfirmed = false)
        assertEquals(calibrated, unchanged)
        val applied = learning.applyToVehicle(calibrated, proposal, userConfirmed = true)
        assertTrue(applied.userValidated)
        assertEquals(proposal.suggestedRpmMin!!, applied.recommendedRpmMin!!, 1e-9)
        assertEquals(proposal.suggestedRpmMax!!, applied.recommendedRpmMax!!, 1e-9)
        assertTrue(applied.validate().isEmpty())
        assertTrue(learning.summaryLines("veh-1", calibrated).any { it.contains("Ralenti") })

        // Inconsistent configuration detection.
        val different = calibrated.copy(gearRatios = listOf(1.0, 0.95, 0.9, 0.85, 0.8, 0.75))
        val inconsistent = learning.proposal("veh-1", different)
        assertEquals(GearConfigConsistency.INCONSISTENT, inconsistent.consistency)
        assertTrue(inconsistent.notesPt.any { it.contains("diferem") || it.contains("diferença") || it.contains("diferem da configuração") })
    }

    @Test
    fun vehicleLearningHandlesEmptyDataAndPersistence() {
        val learning = VehicleLearning()
        val calibrated = calibratedVehicle()
        val empty = learning.proposal("none", calibrated)
        assertFalse(empty.ready)
        assertEquals(GearConfigConsistency.INSUFFICIENT_OBSERVATIONS, empty.consistency)
        assertTrue(learning.applyToVehicle(calibrated, empty, userConfirmed = true) == calibrated)
        feedVehicleLearning(learning, calibrated, "veh-1")
        val json = learning.toJson("veh-1")
        val other = VehicleLearning()
        other.loadJson("veh-1", json)
        assertEquals(learning.snapshot("veh-1").sampleCount, other.snapshot("veh-1").sampleCount)
        assertEquals(240L, other.snapshot("veh-1").gears.values.sumOf { it.sampleCount })
        other.reset("veh-1")
        assertEquals(0L, other.snapshot("veh-1").sampleCount)
    }

    // ------------------------------------------------------------------ Predictive diagnostics

    @Test
    fun predictiveDiagnosticsDetectsDevelopingBatteryCoolingMixtureAndTyreTrends() {
        val engine = PredictiveDiagnosticsEngine(minSampleGapMs = 0L, minTrendSamples = 5, minTrendSpanSeconds = 20.0)
        val v = VehicleConfig.defaultPetrolManual()
        var t = 1_000_000L
        // Voltage declining from 12.6 V to 11.85 V over 60 s.
        for (i in 0 until 8) {
            engine.observe("veh", t, mapOf(ParameterId.CONTROL_MODULE_VOLTAGE to 12.6 - i * 0.107, ParameterId.ENGINE_RPM to 900.0))
            t += 10_000L
        }
        val lastVoltageTime = t - 10_000L
        val batteryRisks = engine.evaluate("veh", v, emptyList(), lastVoltageTime)
        val battery = batteryRisks.firstOrNull { it.system == VehicleSystem.BATTERY_CHARGING }
        assertNotNull(batteryRisks.map { it.system to it.titlePt }.toString(), battery)
        assertTrue(battery!!.severity == RiskSeverity.HIGH || battery.severity == RiskSeverity.MODERATE)
        assertEquals("trend:voltage:veh", battery.id)
        assertTrue(battery.confidence in 0.3..0.9)
        assertTrue(battery.evidencePt.any { it.contains("tensão") })
        assertTrue(battery.descriptionPt.contains("não uma confirmação"))
        assertTrue(battery.actionsPt.isNotEmpty() && battery.actionsEn.isNotEmpty())
        assertTrue(battery.advisoryOnly)
        val trend = engine.trend("veh", ParameterId.CONTROL_MODULE_VOLTAGE, lastVoltageTime)!!
        assertTrue(trend.slopePerMinute < -0.4)
        assertEquals(8, trend.sampleCount)

        // Coolant rising from 97 to 103.5.
        t = 2_000_000L
        for (i in 0 until 7) {
            engine.observe("veh", t, mapOf(ParameterId.COOLANT_TEMPERATURE to 97.0 + i * 1.1))
            t += 10_000L
        }
        val coolantNow = t - 10_000L
        val coolantRisk = engine.evaluate("veh", v, emptyList(), coolantNow).firstOrNull { it.system == VehicleSystem.COOLING }
        assertNotNull(coolantRisk)
        assertTrue(coolantRisk!!.evidencePt.any { it.contains("°C") })
        assertTrue(coolantRisk.evidencePt.any { it.contains("subida") })

        // Fuel trims both positive and high.
        t = 3_000_000L
        for (i in 0 until 6) {
            engine.observe("veh", t, mapOf(ParameterId.LTFT_BANK1 to 22.0, ParameterId.STFT_BANK1 to 15.0))
            t += 10_000L
        }
        val trimNow = t - 10_000L
        val trimRisk = engine.evaluate("veh", v, emptyList(), trimNow).firstOrNull { it.system == VehicleSystem.FUEL_MIXTURE }
        assertNotNull(trimRisk)
        assertTrue(trimRisk!!.evidencePt.any { it.contains("LTFT") && it.contains("22") })
        assertTrue(trimRisk.descriptionPt.contains("verificação"))

        // Tyre pressure imbalance.
        t = 4_000_000L
        for (i in 0 until 5) {
            engine.observe(
                "veh", t,
                mapOf(
                    ParameterId.TIRE_PRESSURE_FL to 205.0, ParameterId.TIRE_PRESSURE_FR to 202.0,
                    ParameterId.TIRE_PRESSURE_RL to 200.0, ParameterId.TIRE_PRESSURE_RR to 150.0,
                ),
            )
            t += 10_000L
        }
        val tireNow = t - 10_000L
        val tireRisk = engine.evaluate("veh", v, emptyList(), tireNow).firstOrNull { it.system == VehicleSystem.TIRES }
        assertNotNull(tireRisk)
        assertTrue(tireRisk!!.evidencePt.any { it.contains("diferença entre pneus") })
        assertTrue(tireRisk.evidencePt.any { it.contains("genéricos") })

        // Stale samples are not used for trend risks.
        val staleNow = tireNow + 60 * 60_000L
        val staleRisks = engine.evaluate("veh", v, emptyList(), staleNow).filter { it.id.startsWith("trend:") }
        assertTrue(staleRisks.isEmpty())
        engine.reset("veh")
        assertEquals(0, engine.sampleCount("veh", ParameterId.LTFT_BANK1))
    }

    @Test
    fun predictiveDiagnosticsUsesDtcsWithCautiousWordingAndDeduplication() {
        val engine = PredictiveDiagnosticsEngine(minSampleGapMs = 5000L)
        val v = VehicleConfig.defaultPetrolManual()
        val now = 5_000_000L
        // Throttling: second sample 1 s later is ignored.
        engine.observe("veh", now, mapOf(ParameterId.CONTROL_MODULE_VOLTAGE to 13.8))
        engine.observe("veh", now + 1_000L, mapOf(ParameterId.CONTROL_MODULE_VOLTAGE to 13.7))
        assertEquals(1, engine.sampleCount("veh", ParameterId.CONTROL_MODULE_VOLTAGE))

        val risks = engine.evaluate(
            "veh", v,
            listOf(
                DtcRecord("P0301", DtcKind.STORED), DtcRecord("P0301", DtcKind.PENDING),
                DtcRecord("P0420", DtcKind.PENDING), DtcRecord("P3999", DtcKind.STORED),
            ),
            now,
        )
        val ignition = risks.firstOrNull { it.relatedDtcCodes.contains("P0301") }
        assertNotNull(ignition)
        assertEquals(VehicleSystem.IGNITION, ignition!!.system)
        assertEquals(RiskSeverity.HIGH, ignition.severity)
        assertEquals(0.9, ignition.confidence, 1e-9)
        assertTrue(ignition.evidencePt.any { it.contains("P0301") && it.contains("memorizado") })
        assertTrue(ignition.evidencePt.any { it.contains("pendente") })
        assertTrue(ignition.descriptionPt.contains("não identifica por si só"))
        assertTrue(ignition.actionsPt.isNotEmpty())
        // P0301 stored appears once (deduplicated by code+kind).
        assertEquals(1, ignition.relatedDtcCodes.count { it == "P0301" })
        val catalyst = risks.firstOrNull { it.relatedDtcCodes.contains("P0420") }
        assertNotNull(catalyst)
        assertEquals(VehicleSystem.EMISSIONS, catalyst!!.system)
        assertTrue(catalyst.descriptionPt.contains("não identifica"))
        val unknown = risks.firstOrNull { it.relatedDtcCodes.contains("P3999") }
        assertNotNull(unknown)
        assertEquals(RiskSeverity.LOW, unknown!!.severity)
        assertTrue(unknown.evidencePt.any { it.contains("genérica") })
        // Sorted by severity descending.
        assertTrue(risks.zipWithNext().all { (a, b) -> a.severity.ordinal >= b.severity.ordinal })
        // No DTCs and fresh healthy voltage -> no risks.
        assertTrue(engine.evaluate("other", v, emptyList(), now).isEmpty())
    }
}
