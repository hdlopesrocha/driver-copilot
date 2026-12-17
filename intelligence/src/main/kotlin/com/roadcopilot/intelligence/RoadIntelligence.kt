package com.roadcopilot.intelligence

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.curve.CurveSegment
import com.roadcopilot.curve.CurveShape
import com.roadcopilot.gear.ConservativeSpeedAdvisory
import com.roadcopilot.hazard.Hazard
import com.roadcopilot.hazard.HazardType
import com.roadcopilot.profile.DrivingProfile
import com.roadcopilot.profile.ProfileType
import com.roadcopilot.road.RouteAnalysis
import com.roadcopilot.road.RouteCurve
import com.roadcopilot.road.RouteRoadSegment
import com.roadcopilot.vehicle.VehicleConfig
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class RoadScenarioType {
    STRAIGHT, SINGLE_CURVE, S_BEND, REVERSE_CURVE, CONSECUTIVE_BENDS, LONG_THEN_SHARP, SHARP_THEN_REVERSE,
    TIGHTENING_SEQUENCE, OPENING_SEQUENCE, HAIRPIN, HAIRPIN_AFTER_DESCENT, MULTIPLE_CONSECUTIVE, MOUNTAIN_WINDING,
}

enum class CurvatureTrend { INCREASING, DECREASING, CONSTANT, MIXED }

data class ScenarioRecommendation(
    val category: String,
    val textPt: String,
    val textEn: String,
    val advisoryOnly: Boolean = true,
)

data class RoadScenarioSummary(
    val horizonMeters: Double,
    val scenarioType: RoadScenarioType,
    val curveIds: List<String>,
    val curveCount: Int,
    val maxCategory: CurveCategory?,
    val totalHeadingChangeDeg: Double,
    val minRadiusMeters: Double?,
    val sequenceLengthMeters: Double,
    val firstCurveDistanceMeters: Double?,
    val curvatureTrend: CurvatureTrend,
    val gradientPercent: Double?,
    val upcomingMinGradientPercent: Double?,
    val upcomingMaxGradientPercent: Double?,
    val surfaceFlags: Set<String>,
    val narrow: Boolean,
    val minSpeedLimitKph: Double?,
    val maxSpeedLimitKph: Double?,
    val confidence: Double,
    val recommendations: List<ScenarioRecommendation>,
    val advisoryDisclaimerPt: String,
    val advisoryDisclaimerEn: String,
)

data class LookAheadHorizon(val horizonMeters: Double, val summary: RoadScenarioSummary)

data class LookAheadAnalysis(
    val generatedAtMillis: Long,
    val progressMeters: Double,
    val speedKmh: Double,
    val recommendedHorizonMeters: Double,
    val horizons: List<LookAheadHorizon>,
    val primary: RoadScenarioSummary,
    val voiceSummaryPt: String,
    val voiceSummaryEn: String,
)

/**
 * Predictive Road Intelligence: interprets the road ahead as a continuous scenario for configurable
 * look-ahead horizons (250 m, 500 m, 1 km, 2 km), classifies curve sequences and produces coherent,
 * conservative recommendations for the complete sequence. Every generated recommendation is advisory:
 * legal speed limits are reported separately and no numeric target speed is ever suggested.
 */
class PredictiveRoadIntelligence {
    val horizonOptions: List<Double> = listOf(250.0, 500.0, 1_000.0, 2_000.0)

    fun chooseHorizonMeters(
        speedKmh: Double, profile: DrivingProfile, analysis: RouteAnalysis, confidence: ConfidenceAssessment,
        learnedLeadFactor: Double = 1.0,
    ): Double {
        val speed = speedKmh.coerceIn(0.0, 200.0)
        val seconds = 18.0 * profile.configuration.curveAnnouncement.leadTimeFactor.coerceIn(0.85, 1.5) * learnedLeadFactor.coerceIn(1.0, 1.25)
        val desired = (speed / 3.6 * seconds).coerceIn(250.0, 2_000.0)
        var chosen = horizonOptions.firstOrNull { it >= desired } ?: 2_000.0
        // Low confidence or missing elevation caps the horizon where scenario interpretation relies on those data.
        if (confidence.overall < 0.35) chosen = minOf(chosen, 250.0)
        else if (confidence.overall < 0.52) chosen = minOf(chosen, 500.0)
        if (!analysis.dataQuality.elevationAvailable && chosen > 1_000.0) chosen = 1_000.0
        return chosen
    }

    fun analyze(
        analysis: RouteAnalysis, progressMeters: Double, speedKmh: Double, profile: DrivingProfile, vehicle: VehicleConfig,
        rpm: Double? = null, gear: Int? = null, engineLoadPercent: Double? = null, throttlePercent: Double? = null,
        confidence: ConfidenceAssessment = ConfidenceEngine.assess(ConfidenceInputs()), nowMillis: Long = 0L,
        learnedLeadFactor: Double = 1.0,
    ): LookAheadAnalysis {
        val recommended = chooseHorizonMeters(speedKmh, profile, analysis, confidence, learnedLeadFactor)
        val horizons = horizonOptions.map { h ->
            LookAheadHorizon(h, summarize(analysis, progressMeters, progressMeters + h, h, speedKmh, profile, vehicle, rpm, gear, engineLoadPercent, throttlePercent, confidence))
        }
        val primary = horizons.first { it.horizonMeters == recommended }.summary
        return LookAheadAnalysis(nowMillis, progressMeters, speedKmh, recommended, horizons, primary, voiceSummary(primary, portuguese = true), voiceSummary(primary, portuguese = false))
    }

    fun summarize(
        analysis: RouteAnalysis, fromMeters: Double, toMeters: Double, horizonMeters: Double, speedKmh: Double,
        profile: DrivingProfile, vehicle: VehicleConfig, rpm: Double? = null, gear: Int? = null,
        engineLoadPercent: Double? = null, throttlePercent: Double? = null, confidence: ConfidenceAssessment,
    ): RoadScenarioSummary {
        val curves = analysis.curves.filter { it.exitOffsetMeters >= fromMeters - 1.0 && it.entryOffsetMeters <= toMeters }.sortedBy { it.entryOffsetMeters }
        val hazards = analysis.hazards.filter {
            val s = it.startOffsetMeters ?: return@filter false
            val e = it.endOffsetMeters ?: s
            e >= fromMeters - 1.0 && s <= toMeters
        }
        val segments = analysis.roadSegments.filter { it.endMeters >= fromMeters && it.startMeters <= toMeters }
        val profileElev = analysis.elevationProfile
        val gradientNow = profileElev?.gradientAt(fromMeters)
        val gradients = profileElev?.gradients?.filter { it.distanceMeters in fromMeters..toMeters }.orEmpty()
        val minGrad = gradients.minOfOrNull { it.gradientPercent }
        val maxGrad = gradients.maxOfOrNull { it.gradientPercent }
        val surfaceFlags = LinkedHashSet<String>()
        for (seg in segments) {
            val surface = seg.surface?.lowercase(Locale.ROOT) ?: continue
            when (surface) {
                "gravel", "fine_gravel", "compacted", "pebblestone" -> surfaceFlags.add("GRAVEL")
                "unpaved", "dirt", "earth", "ground", "grass", "mud", "sand", "clay" -> surfaceFlags.add(if (surface == "sand") "SAND" else if (surface == "mud") "MUD" else "UNPAVED")
                "cobblestone", "sett", "cobblestone:flattened" -> surfaceFlags.add("COBBLESTONE")
                "asphalt", "concrete", "paved", "paving_stones" -> surfaceFlags.add("PAVED")
            }
            when (seg.attributes?.smoothness?.lowercase(Locale.ROOT)) {
                "bad", "very_bad", "horrible", "very_horrible", "impassable" -> surfaceFlags.add("POOR_SURFACE")
            }
        }
        val narrow = segments.any { s -> val w = s.widthMeters; w != null && w < 4.5 }
        val limits = segments.mapNotNull { it.maxspeedKph }

        val type = classifyScenario(curves, hazards, gradientNow, minGrad)
        val trend = curvatureTrend(curves)
        val first = curves.firstOrNull()
        val maxCat = curves.map { it.curve.category }.maxByOrNull { it.ordinal }
        val totalHeading = curves.sumOf { it.curve.totalHeadingChangeDeg }
        val minRadius = curves.minOfOrNull { it.curve.minRadiusMeters }
        val sequenceLength = if (curves.size >= 2) (curves.last().exitOffsetMeters - curves.first().entryOffsetMeters).coerceAtLeast(0.0) else 0.0
        val scenarioConfidence = (
            if (curves.isEmpty()) confidence.overall else curves.map { it.curve.confidence }.average().coerceIn(0.0, 1.0) * 0.55 + confidence.overall * 0.45
            ).coerceIn(0.0, 1.0)

        val recs = buildRecommendations(
            scenarioType = type, curves = curves, hazards = hazards, trend = trend, gradientNow = gradientNow, upcomingMinGradient = minGrad,
            upcomingMaxGradient = maxGrad, surfaceFlags = surfaceFlags, narrow = narrow, limits = limits, speedKmh = speedKmh,
            profile = profile, vehicle = vehicle, rpm = rpm, gear = gear, engineLoadPercent = engineLoadPercent,
            throttlePercent = throttlePercent, firstDistance = first?.entryOffsetMeters?.minus(fromMeters), confidence = scenarioConfidence,
            advisorySafe = confidence.advisorySafeToPresent,
        )
        return RoadScenarioSummary(
            horizonMeters = horizonMeters, scenarioType = type, curveIds = curves.map { it.id }, curveCount = curves.size, maxCategory = maxCat,
            totalHeadingChangeDeg = totalHeading, minRadiusMeters = minRadius, sequenceLengthMeters = sequenceLength,
            firstCurveDistanceMeters = first?.entryOffsetMeters?.minus(fromMeters)?.coerceAtLeast(0.0), curvatureTrend = trend,
            gradientPercent = gradientNow, upcomingMinGradientPercent = minGrad, upcomingMaxGradientPercent = maxGrad,
            surfaceFlags = surfaceFlags, narrow = narrow, minSpeedLimitKph = limits.minOrNull(), maxSpeedLimitKph = limits.maxOrNull(),
            confidence = scenarioConfidence, recommendations = recs,
            advisoryDisclaimerPt = "Indicações consultivas baseadas em dados do mapa; não substituem os limites legais nem garantem velocidade segura.",
            advisoryDisclaimerEn = "Advisory guidance based on map data; it does not replace legal limits or guarantee a safe speed.",
        )
    }

    private fun classifyScenario(curves: List<RouteCurve>, hazards: List<Hazard>, gradientNow: Double?, minGradient: Double?): RoadScenarioType {
        if (curves.isEmpty()) return RoadScenarioType.STRAIGHT
        val list = curves.map { it.curve }
        if (list.size == 1) {
            val c = list[0]
            if (c.shape == CurveShape.HAIRPIN) {
                val descentNear = (minGradient ?: gradientNow ?: 0.0) <= -3.5 || hazards.any {
                    it.type == HazardType.STEEP_DESCENT && (it.endOffsetMeters ?: 0.0) >= c.startOffsetMeters - 450.0 && (it.startOffsetMeters ?: 0.0) <= c.startOffsetMeters + 50.0
                }
                return if (descentNear) RoadScenarioType.HAIRPIN_AFTER_DESCENT else RoadScenarioType.HAIRPIN
            }
            return RoadScenarioType.SINGLE_CURVE
        }
        val alternating = (0 until list.size - 1).all { list[it].direction != list[it + 1].direction }
        val hasHairpin = list.any { it.shape == CurveShape.HAIRPIN || it.category == CurveCategory.VERY_SHARP }
        val descentBeforeHairpin = hasHairpin && ((minGradient ?: gradientNow ?: 0.0) <= -3.5 || hazards.any { it.type == HazardType.STEEP_DESCENT || it.type == HazardType.DESCENT_BEFORE_SHARP_CURVE })
        val steepCount = hazards.count { it.category == com.roadcopilot.hazard.HazardCategory.ELEVATION && (it.type == HazardType.STEEP_DESCENT || it.type == HazardType.STEEP_CLIMB || it.type == HazardType.MOUNTAIN_ROAD) }
        val grades = list.map { it.category.ordinal }
        val tightening = grades.zipWithNext().all { (a, b) -> b >= a } && grades.last() > grades.first() ||
            (list.last().maxCurvature > list.first().maxCurvature * 1.25 && list.zipWithNext().all { (a, b) -> abs(b.minRadiusMeters - a.minRadiusMeters) >= -1e-6 || b.category.ordinal >= a.category.ordinal })
        val opening = grades.zipWithNext().all { (a, b) -> b <= a } && grades.last() < grades.first() ||
            (list.last().maxCurvature < list.first().maxCurvature / 1.25 && grades.zipWithNext().all { (a, b) -> b <= a })
        if (list.size >= 2) {
            val first = list[0]
            val second = list[1]
            val severeSecond = second.category == CurveCategory.SHARP || second.category == CurveCategory.VERY_SHARP
            if ((first.lengthMeters >= 100.0 || first.category.ordinal <= CurveCategory.MODERATE.ordinal) && severeSecond && first.category != CurveCategory.SHARP && first.category != CurveCategory.VERY_SHARP) {
                return RoadScenarioType.LONG_THEN_SHARP
            }
            if ((first.category == CurveCategory.SHARP || first.category == CurveCategory.VERY_SHARP) && second.direction != first.direction && second.category.ordinal >= CurveCategory.MODERATE.ordinal) {
                return RoadScenarioType.SHARP_THEN_REVERSE
            }
        }
        if (descentBeforeHairpin && (steepCount > 0 || list.size >= 3)) return RoadScenarioType.MOUNTAIN_WINDING
        if (hasHairpin && alternating && list.size >= 3) return RoadScenarioType.MOUNTAIN_WINDING
        if (hasHairpin && list.size == 2 && alternating) return if (descentBeforeHairpin) RoadScenarioType.HAIRPIN_AFTER_DESCENT else RoadScenarioType.MULTIPLE_CONSECUTIVE
        if (tightening && !opening) return RoadScenarioType.TIGHTENING_SEQUENCE
        if (opening && !tightening) return RoadScenarioType.OPENING_SEQUENCE
        if (alternating) {
            val gaps = (0 until curves.size - 1).map { curves[it + 1].entryOffsetMeters - curves[it].exitOffsetMeters }
            return if (gaps.all { it <= 30.0 }) RoadScenarioType.S_BEND else RoadScenarioType.REVERSE_CURVE
        }
        if (list.count { it.category == CurveCategory.SHARP || it.category == CurveCategory.VERY_SHARP } >= 2) return RoadScenarioType.MULTIPLE_CONSECUTIVE
        return RoadScenarioType.CONSECUTIVE_BENDS
    }

    private fun curvatureTrend(curves: List<RouteCurve>): CurvatureTrend {
        if (curves.isEmpty()) return CurvatureTrend.CONSTANT
        if (curves.size == 1) return when (curves[0].curve.shape) {
            CurveShape.TIGHTENING -> CurvatureTrend.INCREASING
            CurveShape.OPENING -> CurvatureTrend.DECREASING
            else -> CurvatureTrend.CONSTANT
        }
        val k = curves.map { it.curve.maxCurvature }
        val increasing = k.zipWithNext().all { (a, b) -> b >= a * 1.02 } && k.last() > k.first() * 1.15
        val decreasing = k.zipWithNext().all { (a, b) -> b <= a * 0.98 } && k.last() < k.first() / 1.15
        return when {
            increasing -> CurvatureTrend.INCREASING
            decreasing -> CurvatureTrend.DECREASING
            k.last() > k.first() * 1.25 -> CurvatureTrend.INCREASING
            k.last() < k.first() / 1.25 -> CurvatureTrend.DECREASING
            else -> CurvatureTrend.CONSTANT
        }
    }

    private fun formatDistancePt(meters: Double?): String {
        if (meters == null) return ""
        return if (meters >= 1000.0) String.format(Locale.US, "%.1f km", meters / 1000.0) else "${(meters / 10.0).roundToInt().coerceAtLeast(1) * 10} m"
    }

    private fun buildRecommendations(
        scenarioType: RoadScenarioType, curves: List<RouteCurve>, hazards: List<Hazard>, trend: CurvatureTrend, gradientNow: Double?,
        upcomingMinGradient: Double?, upcomingMaxGradient: Double?, surfaceFlags: Set<String>, narrow: Boolean, limits: List<Double>,
        speedKmh: Double, profile: DrivingProfile, vehicle: VehicleConfig, rpm: Double?, gear: Int?, engineLoadPercent: Double?,
        throttlePercent: Double?, firstDistance: Double?, confidence: Double, advisorySafe: Boolean,
    ): List<ScenarioRecommendation> {
        val recs = ArrayList<ScenarioRecommendation>()
        if (curves.isEmpty()) return recs
        fun add(cat: String, pt: String, en: String) { recs.add(ScenarioRecommendation(cat, pt, en)) }
        val first = curves.first().curve
        val maxCat = curves.maxOf { it.curve.category }
        val count = curves.size
        val seqLen = if (count >= 2) curves.last().exitOffsetMeters - curves.first().entryOffsetMeters else first.lengthMeters
        val distanceText = formatDistancePt(firstDistance)
        val defensive = profile.profileType == ProfileType.DEFENSIVE
        val smooth = profile.profileType == ProfileType.SMOOTH
        val dynamic = profile.profileType == ProfileType.DYNAMIC
        val categoryWord = { c: CurveCategory ->
            when (c) {
                CurveCategory.VERY_SLIGHT -> "muito ligeira" to "very slight"
                CurveCategory.SLIGHT -> "ligeira" to "slight"
                CurveCategory.MODERATE -> "moderada" to "moderate"
                CurveCategory.SHARP -> "apertada" to "sharp"
                CurveCategory.VERY_SHARP -> "muito apertada" to "very sharp"
            }
        }
        val dirWord = if (first.direction == com.roadcopilot.curve.CurveDirection.RIGHT) "direita" to "right" else "esquerda" to "left"

        // 1) Sequence-level preparation (one coherent instruction rather than per-curve commands).
        when (scenarioType) {
            RoadScenarioType.STRAIGHT -> {}
            RoadScenarioType.SINGLE_CURVE -> {
                val (ptCat, enCat) = categoryWord(first.category)
                if (first.category == CurveCategory.SHARP || first.category == CurveCategory.VERY_SHARP) {
                    add("PREPARE_CURVE", "Curva $ptCat à ${dirWord.first} em $distanceText: reduza progressivamente a velocidade antes da entrada.", "Sharp ${dirWord.second} curve in $distanceText: reduce speed progressively before entry.")
                } else if (smooth) {
                    add("PREPARE_CURVE", "Curva $ptCat à ${dirWord.first} em $distanceText: mantenha uma condução suave e velocidade estável.", "Slight ${dirWord.second} curve in $distanceText: keep a smooth, steady drive.")
                } else {
                    add("PREPARE_CURVE", "Curva $ptCat à ${dirWord.first} em $distanceText.", "Slight ${dirWord.second} curve in $distanceText.")
                }
            }
            RoadScenarioType.HAIRPIN, RoadScenarioType.HAIRPIN_AFTER_DESCENT -> {
                add("PREPARE_HAIRPIN", "Curva em gancho à ${dirWord.first} em $distanceText. Antecipe a redução de velocidade e prepare a mudança adequada antes da entrada.", "Hairpin to the ${dirWord.second} in $distanceText. Anticipate slowing down and select a suitable gear before entry.")
            }
            RoadScenarioType.MULTIPLE_CONSECUTIVE, RoadScenarioType.CONSECUTIVE_BENDS, RoadScenarioType.MOUNTAIN_WINDING, RoadScenarioType.S_BEND, RoadScenarioType.REVERSE_CURVE, RoadScenarioType.TIGHTENING_SEQUENCE, RoadScenarioType.OPENING_SEQUENCE, RoadScenarioType.LONG_THEN_SHARP, RoadScenarioType.SHARP_THEN_REVERSE -> {
                val distance = if (distanceText.isNotBlank()) " nos próximos ${formatDistancePt((firstDistance ?: 0.0) + seqLen)}" else ""
                add(
                    "SEQUENCE_OVERVIEW",
                    "Sequência de $count curvas$distance (${(seqLen / 10.0).roundToInt().coerceAtLeast(1) * 10} m), a começar em $distanceText. Prepare a primeira curva antes de entrar e ajuste a velocidade de forma progressiva.",
                    "Sequence of $count curves over the next ${formatDistancePt((firstDistance ?: 0.0) + seqLen)}, starting in $distanceText. Prepare for the first curve before entry and adjust speed progressively.",
                )
            }
        }
        // 2) Trend and configuration-specific guidance.
        when (trend) {
            CurvatureTrend.INCREASING -> add("TIGHTENING", "As curvas vão ficando progressivamente mais apertadas: reduza a velocidade à medida que avança.", "The curves get progressively tighter: reduce speed as you progress.")
            CurvatureTrend.DECREASING -> add("OPENING", "As curvas vão abrindo progressivamente; mantenha uma aceleração suave à saída.", "The curves progressively open up; accelerate smoothly on exit.")
            else -> {}
        }
        when (scenarioType) {
            RoadScenarioType.LONG_THEN_SHARP -> add("LONG_THEN_SHARP", "Longa curva seguida de curva apertada: evite entrar demasiado rápido na primeira.", "Long curve followed by a sharp bend: avoid carrying too much speed into the first one.")
            RoadScenarioType.SHARP_THEN_REVERSE -> add("SHARP_THEN_REVERSE", "Curva apertada seguida de curva em sentido contrário: mantenha a trajetória estável e acelere só depois de sair.", "Sharp bend followed by a reverse curve: keep a stable line and accelerate only after exiting.")
            RoadScenarioType.S_BEND -> add("S_BEND", "Curvas em S: mantenha uma velocidade moderada e constante durante toda a sequência.", "S-bends: keep a moderate, steady speed throughout.")
            RoadScenarioType.REVERSE_CURVE -> add("REVERSE_CURVE", "Curvas sucessivas em sentidos opostos: estabilize o veículo entre as curvas.", "Alternating reverse curves: stabilise the car between curves.")
            RoadScenarioType.HAIRPIN_AFTER_DESCENT -> add("DESCENT_ENGINE_BRAKING", "Descida antes de curva em gancho: utilize o travão motor e reduza a velocidade antes da descida.", "Descent before a hairpin: use engine braking and reduce speed before the descent.")
            RoadScenarioType.MOUNTAIN_WINDING -> add("MOUNTAIN_ROAD", "Estrada de montanha com curvas e desníveis: conduza com margem, use o travão motor nas descidas e evite travagens bruscas.", "Mountain road with curves and gradients: drive with margin, use engine braking downhill and avoid harsh braking.")
            RoadScenarioType.TIGHTENING_SEQUENCE -> add("TIGHTENING_SEQUENCE", "Sequência de curvas com raio decrescente: antecipe a redução de velocidade.", "Tightening curve sequence: anticipate slowing down.")
            RoadScenarioType.OPENING_SEQUENCE -> add("OPENING_SEQUENCE", "Sequência de curvas com raio crescente: pode retomar velocidade gradualmente com suavidade.", "Opening curve sequence: resume speed gradually and smoothly.")
            else -> {}
        }
        // 3) Gradient handling.
        val steepGradient = (upcomingMinGradient ?: gradientNow ?: 0.0) <= -4.0
        val steepClimb = (upcomingMaxGradient ?: gradientNow ?: 0.0) >= 4.0
        if (steepGradient) {
            val maxDescent = abs(upcomingMinGradient ?: gradientNow ?: 0.0)
            add("UPCOMING_DESCENT", "Descida acentuada prevista (até ${maxDescent.roundToInt()}% de inclinação): antecipe o travão motor, sem neutralizar a caixa nem depender apenas dos travões.", "Steep descent forecast (up to ${maxDescent.roundToInt()}% gradient): anticipate engine braking without coasting in neutral or relying only on the brakes.")
            if (gear != null && rpm != null && gear >= 3 && rpm < vehicle.safeMaxRpm() * 0.55) {
                add("GEAR_ENGINE_BRAKING", "Considere selecionar uma mudança inferior antes da descida para aproveitar o travão motor.", "Consider selecting a lower gear before the descent to use engine braking.")
            }
        }
        if (steepClimb) {
            add("UPCOMING_CLIMB", "Subida prevista: mantenha uma mudança que preserve resposta do motor e evite subidas de mudança desnecessárias.", "Climb ahead: keep a gear that preserves engine response and avoid unnecessary upshifts.")
            if ((engineLoadPercent ?: 0.0) >= 70.0 && rpm != null && rpm < vehicle.operatingRange().start) {
                add("UPHILL_LOAD", "Carga elevada em subida com rotação baixa: reduza a mudança para evitar esforço excessivo do motor.", "High load on a climb at low RPM: shift down to avoid excessive engine strain.")
            }
        }
        // 4) Surface / width handling.
        if (surfaceFlags.any { it in setOf("GRAVEL", "UNPAVED", "SAND", "MUD", "COBBLESTONE", "POOR_SURFACE") }) {
            add("SURFACE", "Piso degradado ou não pavimentado à frente: reduza a velocidade e aumente a distância de segurança; a aderência é menor.", "Poor or unpaved surface ahead: reduce speed and increase following distance; grip is lower.")
        }
        if (narrow) add("NARROW_ROAD", "Estrada estreita à frente: modere a velocidade e mantenha margem lateral.", "Narrow road ahead: moderate speed and keep lateral margin.")
        // 5) Speed awareness: legal limits first, qualitative advisory second.
        val knownLimit = limits.minOrNull()
        val tolerance = profile.configuration.analytics.overspeedToleranceKmh
        if (knownLimit != null && speedKmh > knownLimit + tolerance && speedKmh > 5.0) {
            add("LEGAL_SPEED_LIMIT", "Limite legal de ${knownLimit.roundToInt()} km/h à frente; a velocidade atual parece superior.", "Legal speed limit ${knownLimit.roundToInt()} km/h ahead; current speed appears above it.")
        }
        if (advisorySafe && curves.isNotEmpty()) {
            val radius = first.minRadiusMeters
            val advisory = ConservativeSpeedAdvisory.upperBoundKmh(radius, surfaceFlags.contains("PAVED").takeIf { it } ?: surfaceFlags.none { it in setOf("GRAVEL", "UNPAVED", "SAND", "MUD", "COBBLESTONE", "POOR_SURFACE") }.takeIf { surfaceFlags.isNotEmpty() }, confidence)
            if (advisory != null && speedKmh > advisory * 1.15 && first.category.ordinal >= CurveCategory.MODERATE.ordinal) {
                add("APPROACH_SPEED_ADVISORY", "A velocidade atual parece elevada para a primeira curva (avaliação consultiva, não é um limite legal nem garante passagem segura): reduza progressivamente.", "Current speed appears high for the first curve (advisory estimate only, not a legal limit nor a guarantee of safe passage): reduce progressively.")
            } else if (smooth && first.category.ordinal <= CurveCategory.SLIGHT.ordinal) {
                add("SMOOTH_DRIVING", "Evite travagens ou acelerações desnecessárias: uma velocidade estável reduz o consumo.", "Avoid unnecessary braking or acceleration: steady speed reduces consumption.")
            }
        }
        if (dynamic && count >= 3 && confidence >= 0.6) {
            add("DYNAMIC_SEQUENCE", "Sequência exigente: mantenha a mudança adequada e antecipe cada entrada.", "Demanding sequence: keep the right gear and anticipate each entry.")
        }
        if (defensive) add("DEFENSIVE_MARGIN", "Mantenha margem de segurança e atenção redobrada durante toda a sequência.", "Keep a safety margin and heightened attention throughout the sequence.")
        if (recs.isEmpty()) add("CRUISE", "Estrada sem configurações exigentes à frente; mantenha uma condução regular.", "No demanding road configuration ahead; keep a steady drive.")
        return recs
    }

    fun voiceSummary(summary: RoadScenarioSummary, portuguese: Boolean): String {
        val pick = { cat: String -> summary.recommendations.firstOrNull { it.category == cat } }
        val lead = when (summary.scenarioType) {
            RoadScenarioType.STRAIGHT -> if (portuguese) "Estrada sem curvas relevantes nos próximos ${formatDistancePt(summary.horizonMeters)}." else "No significant curves over the next ${formatDistancePt(summary.horizonMeters)}."
            RoadScenarioType.SINGLE_CURVE -> {
                val c = summary.maxCategory ?: return ""
                val pt = when (c) { CurveCategory.VERY_SLIGHT -> "muito ligeira"; CurveCategory.SLIGHT -> "ligeira"; CurveCategory.MODERATE -> "moderada"; CurveCategory.SHARP -> "apertada"; CurveCategory.VERY_SHARP -> "muito apertada" }
                val en = when (c) { CurveCategory.VERY_SLIGHT -> "very slight"; CurveCategory.SLIGHT -> "slight"; CurveCategory.MODERATE -> "moderate"; CurveCategory.SHARP -> "sharp"; CurveCategory.VERY_SHARP -> "very sharp" }
                val dist = formatDistancePt(summary.firstCurveDistanceMeters)
                if (portuguese) "Curva $pt a ${dist}." else "A $en curve in $dist."
            }
            else -> {
                val dist = formatDistancePt((summary.firstCurveDistanceMeters ?: 0.0) + summary.sequenceLengthMeters)
                if (portuguese) "Sequência de ${summary.curveCount} curvas nos próximos $dist." else "Sequence of ${summary.curveCount} curves over the next $dist."
            }
        }
        val follow = when {
            summary.curvatureTrend == CurvatureTrend.INCREASING && summary.curveCount >= 2 -> if (portuguese) " As curvas vão ficar mais apertadas." else " The curves get tighter."
            summary.curvatureTrend == CurvatureTrend.DECREASING && summary.curveCount >= 2 -> if (portuguese) " As curvas vão abrindo." else " The curves open up."
            pick("LEGAL_SPEED_LIMIT") != null -> if (portuguese) " Atenção ao limite legal de velocidade." else " Watch the legal speed limit."
            pick("APPROACH_SPEED_ADVISORY") != null || summary.maxCategory == CurveCategory.SHARP || summary.maxCategory == CurveCategory.VERY_SHARP -> if (portuguese) " Reduza progressivamente a velocidade." else " Reduce speed progressively."
            pick("DESCENT_ENGINE_BRAKING") != null || pick("UPCOMING_DESCENT") != null -> if (portuguese) " Descida à frente: antecipe o travão motor." else " Descent ahead: anticipate engine braking."
            else -> ""
        }
        return lead + follow
    }

    fun scenarioKey(primary: RoadScenarioSummary, progressMeters: Double): String {
        val anchor = ((progressMeters + (primary.firstCurveDistanceMeters ?: 0.0)) / 100.0).roundToInt() * 100
        return "scenario:${primary.scenarioType}:${primary.curveIds.joinToString("-")}:$anchor"
    }
}
