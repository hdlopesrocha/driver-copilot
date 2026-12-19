package com.roadcopilot.intelligence

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.hazard.HazardCategory
import com.roadcopilot.hazard.HazardSeverity
import com.roadcopilot.hazard.MappingStatus
import com.roadcopilot.profile.DrivingProfile
import com.roadcopilot.profile.ProfileType
import com.roadcopilot.routing.Route
import com.roadcopilot.routing.RouteStrategy
import com.roadcopilot.road.RouteAnalysis
import com.roadcopilot.vehicle.VehicleConfig
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class RouteCandidate(
    val route: Route,
    val analysis: RouteAnalysis,
    val label: String? = null,
    val environmentalHazards: List<EnvironmentalHazard> = emptyList(),
    val weatherFreshness: WeatherFreshness = WeatherFreshness.UNAVAILABLE,
    val memoryNotes: List<RoadMemorySuggestion> = emptyList(),
)

data class RouteScoreBreakdown(
    val safety: Double,
    val comfort: Double,
    val efficiency: Double,
    val time: Double,
    val dataConfidence: Double,
    val environmentalFit: Double,
    val overall: Double,
)

data class ScoredRoute(
    val routeId: String,
    val label: String,
    val route: Route,
    val analysis: RouteAnalysis,
    val breakdown: RouteScoreBreakdown,
    val distanceMeters: Double,
    val estimatedDurationSeconds: Double,
    val estimatedConsumptionL100: Double?,
    val estimatedFuelLiters: Double?,
    val estimatedFuelCost: Double?,
    val fuelEstimateSource: String,
    val badgesPt: List<String>,
    val badgesEn: List<String>,
    val warningsPt: List<String>,
    val warningsEn: List<String>,
    val summaryPt: String,
    val summaryEn: String,
    val safetyGuardApplied: Boolean = false,
    val rank: Int = 0,
    val totalAscentMeters: Double? = null,
    val unpavedFraction: Double = 0.0,
    val motorwayFraction: Double = 0.0,
    val tollFraction: Double = 0.0,
    val energyMetric: Double? = null,
    val energyUnitLabel: String? = null,
)

data class RouteRanking(
    val ranked: List<ScoredRoute>,
    val recommendedRouteId: String?,
    val explanationPt: String,
    val explanationEn: String,
    val advisoryDisclaimerPt: String,
    val advisoryDisclaimerEn: String,
    val strategy: RouteStrategy = RouteStrategy.BALANCED,
)

/**
 * Intelligent Route Planning: scores route alternatives using road geometry (curves, gradients,
 * surface, width), mapped hazards, optional environmental hazards and weather freshness, data
 * quality, estimated fuel consumption (preferring learned per-condition estimates) and duration.
 * The profile changes the weighting (defensive prioritises safety; smooth prioritises comfort and
 * economy; dynamic accepts more time weight). Recommendations are advisory and never claim a
 * guaranteed safe or fastest route. A safety guard prevents choosing a less safe route for a small
 * time saving.
 */
class IntelligentRoutePlanner {

    private data class RawScore(
        val candidate: RouteCandidate,
        val safety: Double,
        val comfort: Double,
        val efficiencyIndex: Double,
        val effectiveDurationSeconds: Double,
        val consumptionL100: Double?,
        val fuelLiters: Double?,
        val fuelCost: Double?,
        val fuelSource: String,
        val dataConfidence: Double,
        val environmentalFit: Double,
        val environmentalPenalty: Double,
        val curvePenalty: Double,
        val hazardPenalty: Double,
        val surfacePenalty: Double,
        val badgesPt: List<String>,
        val badgesEn: List<String>,
        val warningsPt: List<String>,
        val warningsEn: List<String>,
        val totalAscentMeters: Double?,
        val unpavedFraction: Double,
        val motorwayFraction: Double,
        val tollFraction: Double,
        val energyMetric: Double?,
        val energyUnitLabel: String?,
    )

    fun evaluate(
        candidate: RouteCandidate,
        profile: DrivingProfile,
        vehicle: VehicleConfig? = null,
        driverAdvice: AdaptiveDrivingAdvice? = null,
        fallbackConsumptionL100: Double? = null,
        memoryNotes: List<RoadMemorySuggestion> = candidate.memoryNotes,
        strategy: RouteStrategy = RouteStrategy.BALANCED,
        cargoLoadKg: Double = 0.0,
    ): ScoredRoute = rank(
        candidates = listOf(if (memoryNotes != candidate.memoryNotes) candidate.copy(memoryNotes = memoryNotes) else candidate),
        profile = profile, vehicle = vehicle, driverAdvice = driverAdvice,
        fallbackConsumptionL100 = fallbackConsumptionL100, strategy = strategy, cargoLoadKg = cargoLoadKg,
    ).ranked.firstOrNull() ?: error("Route candidate required")

    fun rank(
        candidates: List<RouteCandidate>,
        profile: DrivingProfile,
        vehicle: VehicleConfig? = null,
        driverAdvice: AdaptiveDrivingAdvice? = null,
        fallbackConsumptionL100: Double? = null,
        strategy: RouteStrategy = RouteStrategy.BALANCED,
        cargoLoadKg: Double = 0.0,
    ): RouteRanking {
        require(candidates.isNotEmpty()) { "At least one route candidate is required" }
        val raws = candidates.map { scoreRaw(it, profile, vehicle, driverAdvice, fallbackConsumptionL100, cargoLoadKg) }
        val bestDuration = raws.minOf { it.effectiveDurationSeconds }.coerceAtLeast(1.0)
        val fuelMetric = { r: RawScore -> r.fuelLiters ?: (r.consumptionL100 ?: (12.0)) * (r.candidate.analysis.distanceMeters / 1000.0) }
        val bestFuel = raws.minOf { fuelMetric(it) }.coerceAtLeast(1e-6)

        val weights = weightsFor(profile.profileType)
        val scored = raws.map { raw ->
            val timeScore = (bestDuration / raw.effectiveDurationSeconds.coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
            val effScore = (bestFuel / fuelMetric(raw).coerceAtLeast(1e-6)).coerceIn(0.0, 1.0)
            val overall = (
                weights.safety * raw.safety + weights.comfort * raw.comfort + weights.efficiency * effScore +
                    weights.time * timeScore + weights.data * raw.dataConfidence + weights.environmental * raw.environmentalFit
                    ).coerceIn(0.0, 1.0)
            val breakdown = RouteScoreBreakdown(
                safety = raw.safety, comfort = raw.comfort, efficiency = if (raw.fuelLiters != null || raw.consumptionL100 != null) effScore else effScore * 0.85,
                time = timeScore, dataConfidence = raw.dataConfidence, environmentalFit = raw.environmentalFit, overall = overall,
            )
            val label = raw.candidate.label ?: raw.candidate.route.providerId
            ScoredRoute(
                routeId = raw.candidate.analysis.routeId, label = label, route = raw.candidate.route, analysis = raw.candidate.analysis,
                breakdown = breakdown, distanceMeters = raw.candidate.analysis.distanceMeters,
                estimatedDurationSeconds = raw.effectiveDurationSeconds, estimatedConsumptionL100 = raw.consumptionL100,
                estimatedFuelLiters = raw.fuelLiters, estimatedFuelCost = raw.fuelCost, fuelEstimateSource = raw.fuelSource,
                badgesPt = raw.badgesPt, badgesEn = raw.badgesEn, warningsPt = raw.warningsPt, warningsEn = raw.warningsEn,
                summaryPt = summaryPt(raw.candidate, breakdown, raw.consumptionL100, raw.fuelSource),
                summaryEn = summaryEn(raw.candidate, breakdown, raw.consumptionL100, raw.fuelSource),
                totalAscentMeters = raw.totalAscentMeters, unpavedFraction = raw.unpavedFraction,
                motorwayFraction = raw.motorwayFraction, tollFraction = raw.tollFraction,
                energyMetric = raw.energyMetric, energyUnitLabel = raw.energyUnitLabel,
            )
        }.sortedWith(compareByDescending<ScoredRoute> { it.breakdown.overall }.thenBy { it.estimatedDurationSeconds })

        if (strategy != RouteStrategy.BALANCED) {
            val ordered = when (strategy) {
                RouteStrategy.SHORTEST_DISTANCE -> scored.sortedWith(
                    compareBy<ScoredRoute> { it.distanceMeters }.thenBy { it.estimatedDurationSeconds },
                )
                RouteStrategy.LOWEST_ELEVATION -> scored.sortedWith(
                    compareBy<ScoredRoute> { it.totalAscentMeters ?: Double.MAX_VALUE }.thenBy { it.distanceMeters },
                )
                RouteStrategy.ROAD -> scored.sortedWith(
                    compareBy<ScoredRoute> { it.unpavedFraction }.thenBy { it.breakdown.surfaceSafetyProxy() }.thenBy { it.estimatedDurationSeconds },
                )
                RouteStrategy.DIRT -> scored.sortedWith(
                    compareByDescending<ScoredRoute> { it.unpavedFraction }.thenBy { it.estimatedDurationSeconds },
                )
                RouteStrategy.EASIEST -> scored.sortedWith(
                    compareByDescending<ScoredRoute> { it.breakdown.comfort + it.breakdown.safety }.thenBy { it.estimatedDurationSeconds },
                )
                RouteStrategy.LOWEST_CONSUMPTION -> scored.sortedWith(
                    compareBy<ScoredRoute> { it.energyMetric ?: it.estimatedFuelLiters ?: it.estimatedConsumptionL100 ?: Double.MAX_VALUE }
                        .thenBy { it.estimatedDurationSeconds },
                )
                RouteStrategy.NO_TOLLS -> scored.sortedWith(
                    compareBy<ScoredRoute> { it.tollFraction }.thenBy { if (it.route.avoidTolls) 0 else 1 }
                        .thenByDescending { it.breakdown.overall }.thenBy { it.estimatedDurationSeconds },
                )
                RouteStrategy.NO_HIGHWAYS -> scored.sortedWith(
                    compareBy<ScoredRoute> { it.motorwayFraction }.thenBy { if (it.route.avoidHighways) 0 else 1 }
                        .thenByDescending { it.breakdown.overall }.thenBy { it.estimatedDurationSeconds },
                )
                RouteStrategy.BALANCED -> scored
            }
            val strategyScored = ordered.mapIndexed { index, route -> route.copy(rank = index + 1) }
            return finishRanking(strategyScored, strategyScored.first(), profile, guardApplied = false, strategy = strategy)
        }

        // Safety guard: do not accept a materially less safe route for a modest time benefit.
        var recommended = scored.first()
        var guardApplied = false
        val safest = scored.maxByOrNull { it.breakdown.safety }
        if (safest != null && safest.routeId != recommended.routeId &&
            recommended.breakdown.safety < safest.breakdown.safety - 0.12 &&
            recommended.estimatedDurationSeconds > safest.estimatedDurationSeconds * 0.88 &&
            recommended.estimatedDurationSeconds <= safest.estimatedDurationSeconds * 1.40 &&
            recommended.estimatedFuelLiters != null && safest.estimatedFuelLiters != null &&
            safest.estimatedFuelLiters <= recommended.estimatedFuelLiters * 1.15 + 0.2
        ) {
            // Rebuild order with the safer route first, preserving the rest.
            val reordered = scored.map { if (it.routeId == safest.routeId) it.copy(safetyGuardApplied = true) else it }
                .sortedWith(compareByDescending<ScoredRoute> { if (it.safetyGuardApplied) 1 else 0 }.thenByDescending { it.breakdown.overall }.thenBy { it.estimatedDurationSeconds })
            recommended = reordered.first()
            guardApplied = true
            return finishRanking(reordered, recommended, profile, guardApplied, strategy)
        }
        return finishRanking(scored, recommended, profile, guardApplied, strategy)
    }

    private fun com.roadcopilot.intelligence.RouteScoreBreakdown.surfaceSafetyProxy(): Double = 1.0 - safety

    private data class Weights(val safety: Double, val comfort: Double, val efficiency: Double, val time: Double, val data: Double, val environmental: Double)

    private fun weightsFor(type: ProfileType): Weights = when (type) {
        ProfileType.DEFENSIVE -> Weights(safety = 0.48, comfort = 0.15, efficiency = 0.10, time = 0.05, data = 0.12, environmental = 0.10)
        ProfileType.SMOOTH -> Weights(safety = 0.28, comfort = 0.27, efficiency = 0.22, time = 0.08, data = 0.09, environmental = 0.06)
        ProfileType.DYNAMIC -> Weights(safety = 0.36, comfort = 0.10, efficiency = 0.12, time = 0.26, data = 0.09, environmental = 0.07)
        ProfileType.NORMAL, ProfileType.CUSTOM -> Weights(safety = 0.36, comfort = 0.18, efficiency = 0.14, time = 0.14, data = 0.10, environmental = 0.08)
    }

    private fun scoreRaw(
        candidate: RouteCandidate,
        profile: DrivingProfile,
        vehicle: VehicleConfig?,
        advice: AdaptiveDrivingAdvice?,
        fallbackConsumption: Double?,
        cargoLoadKg: Double = 0.0,
    ): RawScore {
        val analysis = candidate.analysis
        val totalMeters = analysis.distanceMeters.coerceAtLeast(1.0)
        val totalKm = totalMeters / 1000.0
        val badgesPt = ArrayList<String>(); val badgesEn = ArrayList<String>()
        val warningsPt = ArrayList<String>(); val warningsEn = ArrayList<String>()

        // ---- Curve penalty (safety) and comfort penalty
        val curveSafety = when {
            analysis.curves.isEmpty() -> 0.0
            else -> analysis.curves.sumOf { rc ->
                val c = rc.curve
                val base = when (c.category) {
                    CurveCategory.VERY_SHARP -> 0.14
                    CurveCategory.SHARP -> 0.085
                    CurveCategory.MODERATE -> 0.04
                    CurveCategory.SLIGHT -> 0.013
                    CurveCategory.VERY_SLIGHT -> 0.004
                }
                val shape = when (c.shape) { com.roadcopilot.curve.CurveShape.HAIRPIN -> 1.35; com.roadcopilot.curve.CurveShape.TIGHTENING -> 1.15; else -> 1.0 }
                base * shape * (0.7 + 0.3 * c.confidence.coerceIn(0.0, 1.0))
            }.coerceAtMost(0.60)
        }
        val curveDensity = analysis.curves.size / max(totalKm, 0.2)
        val curveComfort = (
            (analysis.curves.sumOf { rc ->
                when (rc.curve.category) {
                    CurveCategory.VERY_SHARP -> 0.10; CurveCategory.SHARP -> 0.07; CurveCategory.MODERATE -> 0.04; CurveCategory.SLIGHT -> 0.02; CurveCategory.VERY_SLIGHT -> 0.008
                }
            } + (curveDensity * 0.006).coerceAtMost(0.08)).coerceAtMost(0.65)
            )
        val sharpCount = analysis.curves.count { it.curve.category == CurveCategory.SHARP || it.curve.category == CurveCategory.VERY_SHARP }
        val hairpinCount = analysis.curves.count { it.curve.category == CurveCategory.VERY_SHARP || it.curve.shape == com.roadcopilot.curve.CurveShape.HAIRPIN }

        // ---- Mapped hazards penalty (geometry hazards already represented by curves)
        var hazardSafety = 0.0
        var hazardComfort = 0.0
        for (h in analysis.hazards) {
            if (h.category == HazardCategory.ROAD_GEOMETRY) continue
            val severity = when (h.severity) {
                HazardSeverity.CRITICAL -> 0.14; HazardSeverity.HIGH -> 0.085; HazardSeverity.MEDIUM -> 0.045; HazardSeverity.LOW -> 0.018; HazardSeverity.INFO -> 0.0
            }
            val mappingFactor = if (h.mapping == MappingStatus.EXPLICITLY_MAPPED) 1.0 else 0.55
            hazardSafety += severity * mappingFactor * (0.75 + 0.25 * h.confidence.coerceIn(0.0, 1.0))
            hazardComfort += severity * 0.35
        }
        hazardSafety = hazardSafety.coerceAtMost(0.45)
        hazardComfort = hazardComfort.coerceAtMost(0.20)

        // ---- Steep gradients (beyond those already in hazards)
        var gradientPenalty = 0.0
        var climbPercent = 0.0
        analysis.elevationProfile?.let { profileElev ->
            val gradients = profileElev.gradients.map { it.gradientPercent }
            if (gradients.isNotEmpty()) {
                val maxDown = abs(gradients.minOrNull()?.coerceAtMost(0.0) ?: 0.0)
                val maxUp = gradients.maxOrNull()?.coerceAtLeast(0.0) ?: 0.0
                climbPercent = gradients.filter { it > 0.0 }.average().takeIf { !it.isNaN() } ?: 0.0
                if (maxDown > 8.0) gradientPenalty += ((maxDown - 8.0) / 10.0 * 0.04).coerceAtMost(0.10)
                if (maxUp > 10.0) gradientPenalty += ((maxUp - 10.0) / 10.0 * 0.025).coerceAtMost(0.06)
            }
        }

        // ---- Surface and width penalties
        val segments = analysis.roadSegments
        val lengthMatched = segments.sumOf { (it.endMeters - it.startMeters).coerceAtLeast(0.0) }
        val unpavedFraction = if (lengthMatched > 0.0) segments.filter { seg ->
            val s = seg.surface?.lowercase(Locale.ROOT) ?: return@filter false
            s !in setOf("asphalt", "concrete", "paved", "paving_stones", "chipseal", "concrete:lanes", "concrete:plates", "tarmac", "bitmac")
        }.sumOf { (it.endMeters - it.startMeters).coerceAtLeast(0.0) } / lengthMatched else 0.0
        val poorSurfaceFraction = if (lengthMatched > 0.0) segments.filter { seg ->
            seg.attributes?.smoothness?.lowercase(Locale.ROOT) in setOf("bad", "very_bad", "horrible", "very_horrible", "impassable")
        }.sumOf { (it.endMeters - it.startMeters).coerceAtLeast(0.0) } / lengthMatched else 0.0
        val narrowFraction = if (lengthMatched > 0.0) segments.filter { seg -> val w = seg.widthMeters; w != null && w < 4.5 }
            .sumOf { (it.endMeters - it.startMeters).coerceAtLeast(0.0) } / lengthMatched else 0.0
        val surfaceSafety = (unpavedFraction * 0.16 + poorSurfaceFraction * 0.12 + narrowFraction * 0.06).coerceAtMost(0.28)
        val surfaceComfort = (unpavedFraction * 0.22 + poorSurfaceFraction * 0.14 + narrowFraction * 0.05).coerceAtMost(0.32)
        val motorwayFraction = if (lengthMatched > 0.0) segments.filter {
            seg -> seg.roadClass?.lowercase(Locale.ROOT) in setOf("motorway", "trunk", "motorway_link", "trunk_link")
        }.sumOf { (it.endMeters - it.startMeters).coerceAtLeast(0.0) } / lengthMatched else 0.0
        val tollFraction = if (lengthMatched > 0.0) segments.filter { it.attributes?.toll == true }
            .sumOf { (it.endMeters - it.startMeters).coerceAtLeast(0.0) } / lengthMatched else 0.0
        val totalAscent = analysis.elevationProfile?.totalAscentMeters

        // ---- Environmental hazards
        val envPenalty = if (candidate.environmentalHazards.isEmpty()) 0.0 else {
            candidate.environmentalHazards.sumOf { h ->
                val sev = when (h.severity.uppercase(Locale.ROOT)) { "HIGH", "CRITICAL" -> 0.11; "MEDIUM" -> 0.065; else -> 0.025 }
                sev * h.confidence.coerceIn(0.0, 1.0)
            }.coerceAtMost(0.35)
        }
        val envFit = (1.0 - envPenalty * 2.2).coerceIn(0.0, 1.0)

        val safety = (1.0 - curveSafety - hazardSafety - gradientPenalty - surfaceSafety - envPenalty).coerceIn(0.05, 1.0)
        val comfort = (1.0 - curveComfort - hazardComfort - surfaceComfort - (gradientPenalty * 1.5)).coerceIn(0.05, 1.0)

        // ---- Data confidence
        val dq = analysis.dataQuality
        val corridorScore = when {
            !dq.corridorAvailable -> 0.35
            else -> (0.45 + 0.55 * dq.matchedWayFraction.coerceIn(0.0, 1.0)).coerceIn(0.0, 1.0)
        }
        val elevationScore = if (dq.elevationAvailable) 1.0 else 0.5
        val limitScore = 0.5 + 0.5 * dq.speedLimitCoverageFraction.coerceIn(0.0, 1.0)
        val weatherScore = when (candidate.weatherFreshness) { WeatherFreshness.FRESH -> 1.0; WeatherFreshness.STALE -> 0.55; WeatherFreshness.UNAVAILABLE -> 0.4 }
        val dataConfidence = (0.40 * corridorScore + 0.20 * elevationScore + 0.15 * limitScore + 0.15 * weatherScore + 0.10 * 0.9).coerceIn(0.05, 1.0)

        // ---- Duration
        val effectiveDuration = if (candidate.route.durationSeconds > 0.0 && candidate.route.durationSeconds.isFinite()) candidate.route.durationSeconds
        else (analysis.distanceMeters / (50.0 / 3.6)).coerceAtLeast(1.0)

        // ---- Fuel estimate
        var consumption: Double? = null
        var fuelSource = "NOT_AVAILABLE"
        val conditionKeys = buildList {
            analysis.elevationProfile?.let { pe ->
                val meanGrad = runCatching { pe.meanGradient(0.0, analysis.distanceMeters) }.getOrNull()
                if (meanGrad != null) add(
                    when { meanGrad >= 6.0 -> "STEEP_CLIMB"; meanGrad >= 3.0 -> "UPHILL"; meanGrad <= -6.0 -> "STEEP_DESCENT"; meanGrad <= -3.0 -> "DOWNHILL"; else -> "FLAT" },
                )
            }
            val highwayFrac = if (lengthMatched > 0.0) segments.filter { it.roadClass?.lowercase(Locale.ROOT) in setOf("motorway", "trunk", "motorway_link", "trunk_link") }
                .sumOf { (it.endMeters - it.startMeters).coerceAtLeast(0.0) } / lengthMatched else 0.0
            val urbanFrac = if (lengthMatched > 0.0) segments.filter { it.roadClass?.lowercase(Locale.ROOT) in setOf("residential", "living_street", "service", "unclassified", "track", "road") }
                .sumOf { (it.endMeters - it.startMeters).coerceAtLeast(0.0) } / lengthMatched else 0.0
            if (highwayFrac >= 0.5) add("HIGHWAY") else if (urbanFrac >= 0.5) add("URBAN") else if (lengthMatched > 0.0) add("RURAL_ROAD")
        }.distinct()
        if (advice != null && advice.fuelEstimatesByCondition.isNotEmpty()) {
            val matching = conditionKeys.filter { it in advice.fuelEstimatesByCondition }
            if (matching.isNotEmpty()) {
                // Use the most specific single condition if multiple overlap, and average if necessary.
                val values = matching.mapNotNull { advice.fuelEstimatesByCondition[it] }
                if (values.isNotEmpty()) { consumption = values.average(); fuelSource = "LEARNED_DRIVER_CONDITION" }
            } else if (advice.fuelEstimateL100 != null) {
                consumption = advice.fuelEstimateL100; fuelSource = "LEARNED_DRIVER"
            }
        }
        val vehicleTypicalConsumption = vehicle?.typicalConsumptionL100?.takeIf { it > 0.0 }
        if (consumption == null && vehicleTypicalConsumption != null) {
            consumption = vehicleTypicalConsumption; fuelSource = "VEHICLE_PROFILE"
        }
        if (consumption == null && fallbackConsumption != null && fallbackConsumption.isFinite() && fallbackConsumption > 0.0) {
            consumption = fallbackConsumption; fuelSource = "VEHICLE_AVERAGE"
        }
        // Modest terrain/curve correction only when the estimate is not already condition-specific.
        if (consumption != null && fuelSource != "LEARNED_DRIVER_CONDITION") {
            val correction = 1.0 + (climbPercent.coerceIn(0.0, 15.0) * 0.012) + (sharpCount * 0.008).coerceAtMost(0.08) - (if (unpavedFraction > 0.3) 0.0 else 0.0)
            consumption = (consumption * correction).coerceIn(1.0, 80.0)
        }
        // Vehicle-property energy estimate (L for combustion; Wh for electric/bicycle/scooter).
        val energyBase = if (fuelSource == "LEARNED_DRIVER_CONDITION" || fuelSource == "LEARNED_DRIVER" || fuelSource == "VEHICLE_PROFILE" || fuelSource == "VEHICLE_AVERAGE") consumption else fallbackConsumption
        val energyEstimate = VehicleEnergyEstimator.estimate(
            vehicle = vehicle, distanceMeters = analysis.distanceMeters, totalAscentMeters = totalAscent,
            unpavedFraction = unpavedFraction, cargoLoadKg = cargoLoadKg, fallbackConsumptionL100 = energyBase,
        )
        if (vehicle != null && (vehicle.isElectric || vehicle.isCycleLike) && energyEstimate?.energyWh != null) {
            consumption = null
            fuelSource = "ENERGY_MODEL"
        } else if (vehicle != null && energyEstimate?.consumptionL100 != null && vehicleTypicalConsumption != null && fuelSource == "VEHICLE_PROFILE") {
            // Use the vehicle-property + terrain/cargo model when the vehicle profile provides consumption data.
            consumption = energyEstimate.consumptionL100
        }
        val fuelLiters = consumption?.let { it / 100.0 * totalKm }
        val price = vehicle?.fuelPricePerLiter?.takeIf { it > 0.0 }
        val fuelCost = fuelLiters?.let { l -> price?.let { l * it } }
        val energyMetric = when {
            vehicle?.isElectric == true || vehicle?.isCycleLike == true -> energyEstimate?.energyWh
                ?: energyEstimate?.metric
            energyEstimate?.liters != null -> energyEstimate.liters
            else -> fuelLiters
        }
        val energyUnit = if (vehicle?.isElectric == true || vehicle?.isCycleLike == true) energyEstimate?.unitLabel ?: "Wh" else "L"
        val efficiencyIndex = consumption?.let { c -> (1.0 / (c / 8.0)).coerceIn(0.0, 1.0) }
            ?: energyEstimate?.let { est -> (1.0 / (est.metric / 8.0 + 0.5)).coerceIn(0.0, 1.0) }
            ?: (1.0 - (curveComfort * 0.3 + unpavedFraction * 0.2 + envPenalty * 0.2)).coerceIn(0.2, 1.0)

        // ---- Badges & warnings
        if (sharpCount == 0 && curveSafety < 0.02) { badgesPt.add("Poucas curvas exigentes"); badgesEn.add("Few demanding curves") }
        if (unpavedFraction < 0.05 && surfaceSafety < 0.02) { badgesPt.add("Piso pavimentado"); badgesEn.add("Paved surface") }
        if (sharpCount > 0) { badgesPt.add("$sharpCount curvas apertadas"); badgesEn.add("$sharpCount sharp curves") }
        if (hairpinCount > 0) { badgesPt.add("Curvas em gancho"); badgesEn.add("Hairpins") }
        if (unpavedFraction > 0.15) { badgesPt.add("Troços não pavimentados"); badgesEn.add("Unpaved sections") }
        if (envPenalty > 0.08) { badgesPt.add("Risco ambiental previsto"); badgesEn.add("Environmental risk forecast") }
        if (curveSafety > 0.28) { badgesPt.add("Muitas curvas"); badgesEn.add("Many curves") }
        if (gradientPenalty > 0.03) { badgesPt.add("Declives acentuados"); badgesEn.add("Steep gradients") }

        if (!dq.elevationAvailable) { warningsPt.add("Elevação indisponível: análise de declives limitada."); warningsEn.add("Elevation unavailable: gradient analysis limited.") }
        if (!dq.corridorAvailable) { warningsPt.add("Dados de estrada mapeados insuficientes; pontuação com menor confiança."); warningsEn.add("Insufficient mapped road data; lower-confidence score.") }
        else if (dq.matchedWayFraction < 0.5) { warningsPt.add("Cobertura parcial de atributos da estrada."); warningsEn.add("Partial road attribute coverage.") }
        if (dq.speedLimitCoverageFraction < 0.3) { warningsPt.add("Limites de velocidade maioritariamente desconhecidos."); warningsEn.add("Speed limits mostly unknown.") }
        if (candidate.weatherFreshness == WeatherFreshness.STALE) { warningsPt.add("Meteorologia em cache/desatualizada."); warningsEn.add("Cached/stale weather used.") }
        else if (candidate.weatherFreshness == WeatherFreshness.UNAVAILABLE) { warningsPt.add("Sem dados meteorológicos atuais."); warningsEn.add("No current weather data.") }
        if (fuelSource == "NOT_AVAILABLE" && energyEstimate == null) { warningsPt.add("Consumo estimado indisponível (sem histórico suficiente)."); warningsEn.add("Fuel estimate unavailable (not enough history).") }
        for (note in candidate.memoryNotes) {
            val text = note.textEn.ifBlank { note.textPt }
            if (text.isNotBlank()) { warningsPt.add(text); warningsEn.add(text) }
        }

        return RawScore(
            candidate = candidate, safety = safety, comfort = comfort, efficiencyIndex = efficiencyIndex,
            effectiveDurationSeconds = effectiveDuration, consumptionL100 = consumption, fuelLiters = fuelLiters, fuelCost = fuelCost,
            fuelSource = fuelSource, dataConfidence = dataConfidence, environmentalFit = envFit, environmentalPenalty = envPenalty,
            curvePenalty = curveSafety, hazardPenalty = hazardSafety, surfacePenalty = surfaceSafety,
            badgesPt = badgesPt.distinct(), badgesEn = badgesEn.distinct(), warningsPt = warningsPt.distinct(), warningsEn = warningsEn.distinct(),
            totalAscentMeters = totalAscent, unpavedFraction = unpavedFraction, motorwayFraction = motorwayFraction,
            tollFraction = tollFraction, energyMetric = energyMetric, energyUnitLabel = energyUnit,
        )
    }

    private fun finishRanking(
        scored: List<ScoredRoute>,
        recommended: ScoredRoute,
        profile: DrivingProfile,
        guardApplied: Boolean,
        strategy: RouteStrategy = RouteStrategy.BALANCED,
    ): RouteRanking {
        val ranked = scored.mapIndexed { index, s -> s.copy(rank = index + 1, fuelEstimateSource = s.fuelEstimateSource) }
        val recommendedFinal = ranked.first()
        val second = ranked.getOrNull(1)
        val pt = StringBuilder()
        val en = StringBuilder()
        if (strategy != RouteStrategy.BALANCED) {
            pt.append("Tipo de rota selecionado: ${strategy.labelPt}. ")
            en.append("Selected route type: ${strategy.labelEn}. ")
        }
        pt.append("Rota recomendada: ${recommendedFinal.label} (${formatDistance(recommendedFinal.distanceMeters)}, ${formatDuration(recommendedFinal.estimatedDurationSeconds)}).")
        en.append("Recommended route: ${recommendedFinal.label} (${formatDistanceEn(recommendedFinal.distanceMeters)}, ${formatDurationEn(recommendedFinal.estimatedDurationSeconds)}).")
        if (strategy != RouteStrategy.BALANCED) {
            when (strategy) {
                RouteStrategy.SHORTEST_DISTANCE -> { pt.append(" Menor distância total."); en.append(" Shortest total distance.") }
                RouteStrategy.LOWEST_ELEVATION -> {
                    val ascent = recommendedFinal.totalAscentMeters
                    if (ascent != null) { pt.append(" Menor acumulado de elevação: ${ascent.roundToInt()} m."); en.append(" Lowest elevation gain: ${ascent.roundToInt()} m.") }
                    else { pt.append(" Elevação indisponível; desempate por distância."); en.append(" Elevation unavailable; tie-break by distance.") }
                }
                RouteStrategy.ROAD -> { pt.append(" Preferência por estradas pavimentadas (${(recommendedFinal.unpavedFraction * 100).roundToInt()}% não pavimentado)."); en.append(" Preference for paved roads (${(recommendedFinal.unpavedFraction * 100).roundToInt()}% unpaved).") }
                RouteStrategy.DIRT -> { pt.append(" Preferência por caminhos de terra/trilhos (${(recommendedFinal.unpavedFraction * 100).roundToInt()}% não pavimentado)."); en.append(" Preference for dirt roads/tracks (${(recommendedFinal.unpavedFraction * 100).roundToInt()}% unpaved).") }
                RouteStrategy.EASIEST -> { pt.append(" Menor dificuldade: prioridade a conforto e segurança."); en.append(" Easiest: comfort and safety prioritised.") }
                RouteStrategy.LOWEST_CONSUMPTION -> {
                    val em = recommendedFinal.energyMetric
                    if (em != null) { pt.append(" Menor consumo/energia estimado: ${String.format(Locale.US, "%.2f", em)} ${recommendedFinal.energyUnitLabel ?: "L"}."); en.append(" Lowest estimated consumption/energy: ${String.format(Locale.US, "%.2f", em)} ${recommendedFinal.energyUnitLabel ?: "L"}.") }
                }
                RouteStrategy.NO_TOLLS -> { pt.append(" Preferência sem portagens (${(recommendedFinal.tollFraction * 100).roundToInt()}% em vias com portagem)."); en.append(" Toll-free preference (${(recommendedFinal.tollFraction * 100).roundToInt()}% toll roads).") }
                RouteStrategy.NO_HIGHWAYS -> { pt.append(" Preferência sem autoestradas (${(recommendedFinal.motorwayFraction * 100).roundToInt()}% em autoestradas/vias rápidas)."); en.append(" No-highway preference (${(recommendedFinal.motorwayFraction * 100).roundToInt()}% motorway/trunk).") }
                else -> {}
            }
        }
        if (guardApplied) {
            pt.append(" Foi dada prioridade à segurança em vez de um ganho de tempo reduzido noutra alternativa.")
            en.append(" Safety was prioritised over a small time gain on another alternative.")
        }
        val b = recommendedFinal.breakdown
        val reasonsPt = ArrayList<String>(); val reasonsEn = ArrayList<String>()
        if (b.safety >= 0.78) { reasonsPt.add("boa margem de segurança estimada"); reasonsEn.add("good estimated safety margin") }
        if (b.comfort >= 0.75) { reasonsPt.add("traçado mais suave"); reasonsEn.add("smoother alignment") }
        if (b.efficiency >= 0.85 && recommendedFinal.estimatedConsumptionL100 != null) { reasonsPt.add("consumo estimado favorável"); reasonsEn.add("favourable estimated consumption") }
        if (b.time >= 0.97 && ranked.size > 1) { reasonsPt.add("tempo semelhante ao mais rápido"); reasonsEn.add("time close to the fastest") }
        if (b.dataConfidence < 0.55) { reasonsPt.add("confiança limitada dos dados — verifique avisos"); reasonsEn.add("limited data confidence — check warnings") }
        if (reasonsPt.isNotEmpty()) {
            pt.append(" Principais motivos: ").append(reasonsPt.joinToString(", ")).append(".")
            en.append(" Main reasons: ").append(reasonsEn.joinToString(", ")).append(".")
        }
        if (second != null) {
            val comparisonPt = ArrayList<String>(); val comparisonEn = ArrayList<String>()
            if (abs(second.estimatedDurationSeconds - recommendedFinal.estimatedDurationSeconds) >= 30.0) {
                val diffMin = ((second.estimatedDurationSeconds - recommendedFinal.estimatedDurationSeconds) / 60.0).roundToInt()
                if (diffMin > 0) { comparisonPt.add("${diffMin} min mais rápida que a alternativa"); comparisonEn.add("$diffMin min faster than the alternative") }
                else { comparisonPt.add("${-diffMin} min mais lenta, com prioridade de segurança/conforto"); comparisonEn.add("${-diffMin} min slower, prioritising safety/comfort") }
            }
            if (second.breakdown.safety < recommendedFinal.breakdown.safety - 0.08) { comparisonPt.add("menos curvas/perigos que a alternativa"); comparisonEn.add("fewer curves/hazards than the alternative") }
            if (comparisonPt.isNotEmpty()) { pt.append(" ").append(comparisonPt.joinToString("; ").replaceFirstChar { it.uppercase() }).append("."); en.append(" ").append(comparisonEn.joinToString("; ").replaceFirstChar { it.uppercase() }).append(".") }
        }
        pt.append(" Avaliação consultiva baseada em dados do mapa, perfil ${profile.name} e histórico local; não garante segurança nem tempos exatos.")
        en.append(" Advisory assessment based on map data, ${profile.name} profile and local history; it does not guarantee safety or exact times.")
        return RouteRanking(
            ranked = ranked, recommendedRouteId = recommendedFinal.routeId, explanationPt = pt.toString(), explanationEn = en.toString(),
            advisoryDisclaimerPt = "As classificações e recomendações de rota são estimativas consultivas e não substituem os limites legais, sinalização ou o seu julgamento.",
            advisoryDisclaimerEn = "Route scores and recommendations are advisory estimates and do not replace legal limits, signage or your judgement.",
            strategy = strategy,
        )
    }

    private fun summaryPt(c: RouteCandidate, b: RouteScoreBreakdown, consumption: Double?, source: String): String {
        val fuel = consumption?.let { " · ${String.format(Locale.US, "%.1f", it)} L/100 km (${sourceLabelPt(source)})" } ?: ""
        return "Segurança ${pct(b.safety)} · Conforto ${pct(b.comfort)} · Dados ${pct(b.dataConfidence)}$fuel"
    }
    private fun summaryEn(c: RouteCandidate, b: RouteScoreBreakdown, consumption: Double?, source: String): String {
        val fuel = consumption?.let { " · ${String.format(Locale.US, "%.1f", it)} L/100 km (${sourceLabelEn(source)})" } ?: ""
        return "Safety ${pct(b.safety)} · Comfort ${pct(b.comfort)} · Data ${pct(b.dataConfidence)}$fuel"
    }
    private fun pct(v: Double): String = "${(v.coerceIn(0.0, 1.0) * 100).roundToInt()}%"
    private fun sourceLabelPt(s: String): String = when (s) { "LEARNED_DRIVER_CONDITION" -> "aprendido por condição"; "LEARNED_DRIVER" -> "aprendido"; "VEHICLE_PROFILE" -> "ficha do veículo"; "VEHICLE_AVERAGE" -> "média do veículo"; "VEHICLE_MODEL" -> "modelo do veículo"; "ENERGY_MODEL" -> "modelo energético"; else -> "estimativa" }
    private fun sourceLabelEn(s: String): String = when (s) { "LEARNED_DRIVER_CONDITION" -> "learned by condition"; "LEARNED_DRIVER" -> "learned"; "VEHICLE_PROFILE" -> "vehicle profile"; "VEHICLE_AVERAGE" -> "vehicle average"; "VEHICLE_MODEL" -> "vehicle model"; "ENERGY_MODEL" -> "energy model"; else -> "estimate" }
    private fun formatDistance(m: Double): String = if (m >= 1000.0) String.format(Locale.US, "%.1f km", m / 1000.0) else "${m.roundToInt()} m"
    private fun formatDistanceEn(m: Double): String = formatDistance(m)
    private fun formatDuration(s: Double): String {
        val mins = (s / 60.0).roundToInt()
        return if (mins >= 60) "${mins / 60} h ${mins % 60} min" else "$mins min"
    }
    private fun formatDurationEn(s: Double): String = formatDuration(s)
}
