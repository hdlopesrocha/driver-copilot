package com.roadcopilot.intelligence

import com.roadcopilot.hazard.HazardType
import com.roadcopilot.network.HourlyForecastPoint
import com.roadcopilot.network.WeatherBundle
import com.roadcopilot.network.WeatherWarning
import com.roadcopilot.profile.BuiltInProfiles
import com.roadcopilot.profile.DrivingProfileEngine
import com.roadcopilot.vehicle.VehicleConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreIntelligenceTest {
    private val normal = BuiltInProfiles.normal()
    private val vehicle = VehicleConfig.defaultPetrolManual()

    private fun goodConfidence() = ConfidenceEngine.assess(
        ConfidenceInputs(
            geometryConfidence = 0.9, gpsAccuracyMeters = 5.0, matchStatus = "ON_ROUTE", telemetryFresh = true,
            weatherAvailable = true, weatherAgeSeconds = 600.0, learnedSamples = 120, calibrationSamples = 120,
            corridorAvailable = true, elevationAvailable = true,
        ),
    )

    // ------------------------------------------------------------------ Confidence engine

    @Test
    fun confidenceHighWithFreshCompleteDataAndDropsWithMissingSources() {
        val high = goodConfidence()
        assertEquals(ConfidenceLevel.HIGH, high.level)
        assertTrue(high.overall >= 0.72)
        assertTrue(high.advisorySafeToPresent)
        assertTrue(high.limitingFactorsPt.isEmpty())

        val low = ConfidenceEngine.assess(
            ConfidenceInputs(
                geometryConfidence = 0.3, gpsAccuracyMeters = 120.0, gpsLost = true, matchStatus = "OFF_ROUTE",
                telemetryFresh = false, weatherAvailable = true, weatherAgeSeconds = 9 * 3600.0, learnedSamples = 0,
                calibrationSamples = 0, corridorAvailable = false, elevationAvailable = false,
            ),
        )
        assertTrue(low.level == ConfidenceLevel.LOW || low.level == ConfidenceLevel.UNKNOWN)
        assertFalse(low.advisorySafeToPresent)
        assertTrue(low.component("position")!! < 0.3)
        assertTrue(low.component("weather")!! < 0.2)
        assertTrue(low.limitingFactorsPt.any { it.contains("GPS") })
        assertTrue(low.limitingFactorsPt.any { it.contains("Telemetria") })
        assertTrue(low.limitingFactorsEn.any { it.contains("Weather") })
    }

    @Test
    fun confidenceWeatherAgeAndSimulatedTelemetryAreGraded() {
        val fresh = ConfidenceEngine.assess(ConfidenceInputs(weatherAvailable = true, weatherAgeSeconds = 1800.0, telemetryFresh = true))
        val stale = ConfidenceEngine.assess(ConfidenceInputs(weatherAvailable = true, weatherAgeSeconds = 10 * 3600.0, telemetryFresh = true))
        assertEquals(1.0, fresh.component("weather")!!, 1e-9)
        assertTrue(stale.component("weather")!! < 0.2)
        val simulated = ConfidenceEngine.assess(ConfidenceInputs(telemetryFresh = true, telemetrySimulated = true))
        val real = ConfidenceEngine.assess(ConfidenceInputs(telemetryFresh = true, telemetrySimulated = false))
        assertEquals(0.8, simulated.component("telemetry")!!, 1e-9)
        assertEquals(1.0, real.component("telemetry")!!, 1e-9)
        val unknown = ConfidenceEngine.assess(ConfidenceInputs())
        assertTrue(unknown.overall < 0.6)
        assertNotNull(unknown.component("driver_model"))
    }

    // ------------------------------------------------------------------ Predictive Road Intelligence

    @Test
    fun lookAheadProducesFourHorizonsAndCoherentSequenceRecommendations() {
        val geometry = sCurveGeometry()
        val analysis = analyzeTestRoute(geometry, tags = mapOf("maxspeed" to "50", "surface" to "asphalt"))
        val engine = PredictiveRoadIntelligence()
        val result = engine.analyze(analysis, progressMeters = 0.0, speedKmh = 70.0, profile = normal, vehicle = vehicle, confidence = goodConfidence(), nowMillis = 5_000L)
        assertEquals(listOf(250.0, 500.0, 1_000.0, 2_000.0), result.horizons.map { it.horizonMeters })
        assertTrue(result.recommendedHorizonMeters in engine.horizonOptions)
        assertEquals(result.recommendedHorizonMeters, result.primary.horizonMeters, 1e-9)
        val wide = result.horizons.first { it.horizonMeters == 1_000.0 }.summary
        assertTrue("curves=${wide.curveIds}", wide.curveCount >= 2)
        assertTrue(wide.scenarioType != RoadScenarioType.STRAIGHT)
        assertTrue(wide.recommendations.isNotEmpty())
        assertTrue(wide.recommendations.any { it.category == "SEQUENCE_OVERVIEW" })
        assertTrue(wide.advisoryDisclaimerPt.contains("consultiv"))
        assertTrue(wide.recommendations.all { it.advisoryOnly })
        // Legal limit is reported explicitly as legal, separate from advisory wording.
        assertEquals(50.0, wide.minSpeedLimitKph!!, 1e-9)
        val legal = wide.recommendations.firstOrNull { it.category == "LEGAL_SPEED_LIMIT" }
        assertNotNull(legal)
        assertTrue(legal!!.textPt.contains("Limite legal"))
        assertFalse(legal.textEn.contains("guaranteed"))
        assertTrue(result.voiceSummaryPt.isNotBlank())
        assertTrue(result.voiceSummaryEn.isNotBlank())
        // Coherence: sequence overview never suggests both accelerate and brake in one sentence.
        val overview = wide.recommendations.first { it.category == "SEQUENCE_OVERVIEW" }
        assertFalse(overview.textPt.contains("acelere", ignoreCase = true) && overview.textPt.contains("reduza", ignoreCase = true))
    }

    @Test
    fun horizonAdaptsToSpeedProfileConfidenceAndMissingElevation() {
        val geometry = PathBuilder().straight(3_000.0).build()
        val analysis = analyzeTestRoute(geometry, tags = mapOf("maxspeed" to "90"))

        val slow = PredictiveRoadIntelligence().analyze(analysis, 0.0, 20.0, normal, vehicle, confidence = goodConfidence())
        val fast = PredictiveRoadIntelligence().analyze(analysis, 0.0, 120.0, normal, vehicle, confidence = goodConfidence())
        assertEquals(250.0, slow.recommendedHorizonMeters, 1e-9)
        assertTrue(fast.recommendedHorizonMeters > slow.recommendedHorizonMeters)

        // Low confidence caps horizon to 250 m.
        val lowConf = ConfidenceEngine.assess(ConfidenceInputs(geometryConfidence = 0.2, gpsLost = true, telemetryFresh = false, corridorAvailable = false, elevationAvailable = false))
        val capped = PredictiveRoadIntelligence().analyze(analysis, 0.0, 120.0, normal, vehicle, confidence = lowConf)
        assertEquals(250.0, capped.recommendedHorizonMeters, 1e-9)

        // No elevation caps at 1 km even at high speed.
        val noElevationAnalysis = analyzeTestRoute(geometry, tags = null, elevation = null)
        val noElev = PredictiveRoadIntelligence().analyze(noElevationAnalysis, 0.0, 120.0, normal, vehicle, confidence = goodConfidence())
        assertTrue(noElev.recommendedHorizonMeters <= 1_000.0)

        // Defensive profile requests at least as much anticipation as a smooth one.
        val defensive = PredictiveRoadIntelligence().analyze(analysis, 0.0, 90.0, BuiltInProfiles.defensive(), vehicle, confidence = goodConfidence())
        val smooth = PredictiveRoadIntelligence().analyze(analysis, 0.0, 90.0, BuiltInProfiles.smooth(), vehicle, confidence = goodConfidence())
        assertTrue(defensive.recommendedHorizonMeters >= smooth.recommendedHorizonMeters)
    }

    @Test
    fun everyCurveInHorizonIsIncludedAndGroupedNotDropped() {
        val geometry = sCurveGeometry()
        val analysis = analyzeTestRoute(geometry, tags = mapOf("maxspeed" to "60"))
        val engine = PredictiveRoadIntelligence()
        val summary = engine.summarize(
            analysis, 0.0, analysis.distanceMeters, analysis.distanceMeters, 60.0, normal, vehicle,
            confidence = goodConfidence(),
        )
        val curveIdsAhead = analysis.curves.filter { it.exitOffsetMeters >= -1.0 && it.entryOffsetMeters <= analysis.distanceMeters }.map { it.id }
        assertEquals(curveIdsAhead.toSet(), summary.curveIds.toSet())
        assertEquals(curveIdsAhead.size, summary.curveCount)
        assertNotNull(summary.maxCategory)
        assertTrue(summary.minRadiusMeters != null && summary.minRadiusMeters!! > 0.0)
    }

    // ------------------------------------------------------------------ Environmental/weather hazards

    private fun weather(
        now: Long, code: Int = 3, temp: Double? = 12.0, humidity: Double? = 60.0,
        precip: Double? = 0.0, wind: Double? = 10.0, gust: Double? = 15.0, windDir: Double? = 90.0,
        visibility: Double? = 10_000.0, hourly: List<HourlyForecastPoint> = emptyList(), fetchedAt: Long = now,
        warnings: List<WeatherWarning> = emptyList(),
    ) = WeatherBundle(
        latitude = 38.7, longitude = -9.1, observedAtMillis = fetchedAt, fetchedAtMillis = fetchedAt, source = "TestWeather",
        temperatureC = temp, humidityPercent = humidity, precipitationMm = precip, windSpeedKmh = wind, windGustKmh = gust,
        windDirectionDeg = windDir, visibilityMeters = visibility, weatherCode = code, hourly = hourly, warnings = warnings,
    )

    @Test
    fun fogIsReportedAsObservedWithEvidenceAndFreshness() {
        val now = 1_000_000L
        val geometry = PathBuilder().straight(2_000.0).build()
        val analysis = analyzeTestRoute(geometry, tags = mapOf("surface" to "asphalt"))
        val bundle = weather(now, code = 45, visibility = 150.0, temp = 8.0)
        val assessment = EnvironmentalHazardEngine().assess(analysis, 0.0, 2_000.0, 50.0, bundle, now, normal)
        assertEquals(WeatherFreshness.FRESH, assessment.weatherStatus)
        val fog = assessment.hazards.firstOrNull { it.type == EnvironmentalHazardType.FOG }
        assertNotNull(fog)
        assertEquals("OBSERVED", fog!!.status.name)
        assertEquals("HIGH", fog.severity)
        assertTrue(fog.confidence >= 0.7)
        assertTrue(fog.evidencePt.isNotEmpty() && fog.evidenceEn.isNotEmpty())
        assertTrue(fog.source.contains("TestWeather"))
        assertTrue(fog.messagePt.contains("Visibilidade reduzida"))
        assertEquals(now, fog.predictedAtMillis)
        assertTrue(assessment.weatherSummaryPt.contains("TestWeather"))
        assertTrue(assessment.weatherSummaryPt.contains("15 °C") || assessment.weatherSummaryPt.contains("8 °C"))
    }

    @Test
    fun potentialIceIsNeverClaimedAsPresentWithoutDirectEvidence() {
        val now = 2_000_000L
        val geometry = PathBuilder().straight(1_500.0).build()
        val analysis = analyzeTestRoute(geometry, tags = mapOf("surface" to "asphalt", "bridge" to "yes"))
        val forecast = listOf(
            HourlyForecastPoint(now + 3_600_000L, temperatureC = -2.0, precipitationMm = 1.5, weatherCode = 71, windSpeedKmh = 10.0),
        )
        // Overcast, freezing temperatures and snowfall forecast: ice is a FORECAST risk, not observed.
        val bundle = weather(now, code = 3, temp = -1.5, humidity = 90.0, precip = 0.0, hourly = forecast)
        val assessment = EnvironmentalHazardEngine().assess(analysis, 0.0, 1_500.0, 40.0, bundle, now, normal)
        val ice = assessment.hazards.firstOrNull { it.type == EnvironmentalHazardType.ICE_POSSIBLE }
        assertNotNull(ice)
        assertTrue(ice!!.status == com.roadcopilot.network.WeatherEvidence.FORECAST || ice.status == com.roadcopilot.network.WeatherEvidence.INFERRED)
        assertTrue(ice.messagePt.contains("Não há confirmação de gelo"))
        assertTrue(ice.evidencePt.any { it.contains("temperatura") })
        assertTrue(ice.evidencePt.any { it.contains("ponte") })
        assertTrue(ice.confidence < 0.9)
    }

    @Test
    fun heavyRainCombinedWithFordAndDepressionProducesWaterFloodAndAquaplaningRisks() {
        val now = 3_000_000L
        val geometry = PathBuilder().straight(2_000.0).build()
        val analysis = analyzeTestRoute(
            geometry,
            tags = mapOf("surface" to "asphalt", "ford" to "yes"),
            elevation = { d -> if (d in 300.0..700.0) 70.0 else 100.0 },
        )
        assertTrue(analysis.hazards.any { it.type == HazardType.FORD })
        val forecast = listOf(HourlyForecastPoint(now + 3_600_000L, temperatureC = 12.0, precipitationMm = 12.0, weatherCode = 65, visibilityMeters = 4_000.0))
        val bundle = weather(now, code = 65, temp = 12.0, humidity = 95.0, precip = 6.0, hourly = forecast)
        val assessment = EnvironmentalHazardEngine().assess(analysis, 0.0, 1_500.0, 50.0, bundle, now, normal)
        val types = assessment.hazards.map { it.type }.toSet()
        assertTrue("types=$types", EnvironmentalHazardType.WATER_ACCUMULATION in types)
        assertTrue("types=$types", EnvironmentalHazardType.AQUAPLANING_RISK in types)
        assertTrue("types=$types", EnvironmentalHazardType.FLOOD_RISK in types)
        val aqua = assessment.hazards.first { it.type == EnvironmentalHazardType.AQUAPLANING_RISK }
        assertEquals("OBSERVED", aqua.status.name) // 6 mm current precipitation observed
        assertTrue(aqua.evidencePt.any { it.contains("piso pavimentado") })
        val flood = assessment.hazards.first { it.type == EnvironmentalHazardType.FLOOD_RISK }
        assertTrue(flood.evidencePt.any { it.contains("OSM") })
        assertTrue(flood.messagePt.contains("profundidade desconhecida"))
    }

    @Test
    fun crosswindOnBridgeIsComputedFromRoadOrientation() {
        val now = 4_000_000L
        // Road heads east (90 deg); wind from south (180) is perpendicular at 90 deg.
        val geometry = PathBuilder(initialHeadingDeg = 90.0).straight(2_000.0).build()
        val analysis = analyzeTestRoute(geometry, tags = mapOf("surface" to "asphalt", "bridge" to "yes"), elevation = { 120.0 })
        val bundle = weather(now, code = 2, temp = 15.0, precip = 0.0, wind = 40.0, gust = 60.0, windDir = 180.0)
        val assessment = EnvironmentalHazardEngine().assess(analysis, 0.0, 1_500.0, 80.0, bundle, now, normal)
        val wind = assessment.hazards.firstOrNull { it.type == EnvironmentalHazardType.LATERAL_WIND }
        assertNotNull(wind)
        assertEquals("OBSERVED", wind!!.status.name)
        assertTrue(wind.evidencePt.any { it.contains("exposição lateral") && it.contains("100%") })
        assertTrue(wind.evidencePt.any { it.contains("ponte") })
        assertTrue(wind.messagePt.contains("Mantenha as duas mãos"))

        // Wind parallel to the road (east/west) should not be flagged as crosswind.
        val parallel = weather(now, code = 2, temp = 15.0, precip = 0.0, wind = 40.0, gust = 60.0, windDir = 270.0)
        val noCross = EnvironmentalHazardEngine().assess(analysis, 0.0, 1_500.0, 80.0, parallel, now, normal)
        assertTrue(noCross.hazards.none { it.type == EnvironmentalHazardType.LATERAL_WIND && it.status != com.roadcopilot.network.WeatherEvidence.INFERRED })
    }

    @Test
    fun staleWeatherReducesConfidenceAndTooOldWeatherFallsBackToGeometry() {
        val now = 5_000_000L
        val geometry = PathBuilder().straight(2_000.0).build()
        val analysis = analyzeTestRoute(geometry, tags = mapOf("surface" to "asphalt", "ford" to "yes"))
        val fresh = EnvironmentalHazardEngine().assess(analysis, 0.0, 1_500.0, 50.0, weather(now, code = 45, visibility = 200.0), now, normal)
        val staleBundle = weather(now, code = 45, visibility = 200.0, fetchedAt = now - 5 * 3_600_000L)
        val stale = EnvironmentalHazardEngine().assess(analysis, 0.0, 1_500.0, 50.0, staleBundle, now, normal)
        assertEquals(WeatherFreshness.STALE, stale.weatherStatus)
        val freshFog = fresh.hazards.first { it.type == EnvironmentalHazardType.FOG }
        val staleFog = stale.hazards.first { it.type == EnvironmentalHazardType.FOG }
        assertTrue(staleFog.confidence < freshFog.confidence)
        assertTrue(stale.weatherSummaryPt.contains("desatualizada"))
        assertEquals(now - 5 * 3_600_000L, stale.weatherFetchedAtMillis)

        val oldBundle = weather(now, code = 45, visibility = 200.0, fetchedAt = now - 13 * 3_600_000L)
        val old = EnvironmentalHazardEngine().assess(analysis, 0.0, 1_500.0, 50.0, oldBundle, now, normal)
        assertEquals(WeatherFreshness.UNAVAILABLE, old.weatherStatus)
        assertTrue(old.hazards.none { it.type == EnvironmentalHazardType.FOG })
        assertTrue(old.hazards.any { it.type == EnvironmentalHazardType.FLOOD_RISK && it.status == com.roadcopilot.network.WeatherEvidence.INFERRED })
        assertTrue(old.weatherSummaryPt.contains("demasiado antiga"))
    }

    @Test
    fun offlineWithoutWeatherStillPerformsGeometricAndInfrastructureAnalysis() {
        val now = 6_000_000L
        val geometry = PathBuilder().straight(2_000.0).build()
        val analysis = analyzeTestRoute(
            geometry, tags = mapOf("surface" to "asphalt", "ford" to "yes", "bridge" to "yes"), elevation = { 100.0 },
        )
        val assessment = EnvironmentalHazardEngine().assess(analysis, 0.0, 1_500.0, 50.0, null, now, normal)
        assertEquals(WeatherFreshness.UNAVAILABLE, assessment.weatherStatus)
        assertTrue(assessment.weatherSummaryPt.contains("análise geométrica"))
        val inferred = assessment.hazards.filter { it.status == com.roadcopilot.network.WeatherEvidence.INFERRED }
        assertTrue(inferred.any { it.type == EnvironmentalHazardType.FLOOD_RISK || it.type == EnvironmentalHazardType.WATER_ACCUMULATION || it.type == EnvironmentalHazardType.LATERAL_WIND })
        assertTrue(inferred.all { it.evidencePt.isNotEmpty() && it.evidencePt.any { e -> e.contains("desconhecid") } })
        assertTrue(inferred.all { it.source.contains("geométrica") })
        // Category disabled in profile yields nothing.
        val dynamicDisabled = normal.copy(
            configuration = normal.configuration.copy(
                hazardAnnouncement = normal.configuration.hazardAnnouncement.copy(
                    enabledCategories = normal.configuration.hazardAnnouncement.enabledCategories - com.roadcopilot.hazard.HazardCategory.ENVIRONMENTAL,
                ),
            ),
        )
        // Sanitizer/engine check: ENVIRONMENTAL is not essential, so disabling removes environmental hazards.
        val disabled = EnvironmentalHazardEngine().assess(analysis, 0.0, 1_500.0, 50.0, weather(now, code = 45, visibility = 100.0), now, dynamicDisabled)
        assertTrue(disabled.hazards.isEmpty())
    }

    // ------------------------------------------------------------------ Predictive Context Engine

    @Test
    fun predictiveContextCombinesRoadEnvironmentVehicleAndConfidence() {
        val now = 7_000_000L
        val geometry = sCurveGeometry()
        val analysis = analyzeTestRoute(geometry, tags = mapOf("maxspeed" to "60", "surface" to "asphalt"))
        val confidence = goodConfidence()
        val road = PredictiveRoadIntelligence().analyze(analysis, 0.0, 65.0, normal, vehicle, confidence = confidence, nowMillis = now)
        val fog = weather(now, code = 45, visibility = 180.0, temp = 4.0)
        val env = EnvironmentalHazardEngine().assess(analysis, 0.0, road.recommendedHorizonMeters, 65.0, fog, now, normal)
        val risk = PredictiveRisk(
            id = "dtc:test", vehicleId = "default", system = VehicleSystem.FUEL_MIXTURE, severity = RiskSeverity.MODERATE,
            titlePt = "x", titleEn = "x", descriptionPt = "x", descriptionEn = "x", evidencePt = emptyList(), evidenceEn = emptyList(),
            actionsPt = emptyList(), actionsEn = emptyList(), confidence = 0.7, horizonPt = "x", horizonEn = "x", detectedAtMillis = now,
        )
        val context = PredictiveContextEngine().evaluate(
            ContextInputs(
                progressMeters = 0.0, speedKmh = 65.0, scenario = road.primary, environmental = env, vehicleRisks = listOf(risk),
                confidence = confidence, profile = normal, hourOfDay = 23, nowMillis = now,
            ),
        )
        assertEquals(DrivingSituationType.LOW_VISIBILITY_RISK, context.situation)
        assertTrue(context.secondarySituations.contains(DrivingSituationType.WINDING_ROAD))
        assertTrue(context.informationPriorities.contains("ENVIRONMENTAL_HAZARDS"))
        assertTrue(context.informationPriorities.contains("VEHICLE_RISK"))
        assertTrue(context.informationPriorities.contains("NAVIGATION"))
        assertTrue(context.riskScore in 0.0..1.0)
        assertTrue(context.riskLevel != ContextRiskLevel.LOW)
        assertTrue(context.summaryPt.contains("risco"))
        assertTrue(context.summaryEn.contains("confidence"))
        assertTrue(context.voiceGuidanceBudget in setOf("LOW", "NORMAL", "ELEVATED"))

        // Defensive profile never gets a reduced voice budget.
        val defensive = BuiltInProfiles.defensive()
        val clear = EnvironmentalHazardEngine().assess(analysis, 0.0, 500.0, 30.0, weather(now, code = 0, temp = 20.0), now, defensive)
        val contextDefensive = PredictiveContextEngine().evaluate(
            ContextInputs(0.0, 30.0, road.horizons.first { it.horizonMeters == 250.0 }.summary, clear, emptyList(), confidence, defensive, 12, nowMillis = now),
        )
        assertTrue(contextDefensive.voiceGuidanceBudget != "LOW" || contextDefensive.riskLevel == ContextRiskLevel.LOW)
    }
}
