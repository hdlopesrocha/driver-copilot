package com.roadcopilot.gear

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.profile.DrivingProfile
import com.roadcopilot.profile.ProfileType
import com.roadcopilot.vehicle.TransmissionType
import com.roadcopilot.vehicle.VehicleConfig
import com.roadcopilot.vehicle.VehicleType
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Conservative curve speed upper bound used only internally to judge whether a driver is carrying
 * too much speed into a curve. Never spoken as a target and never presented as a safe speed.
 */
object ConservativeSpeedAdvisory {
    /** Upper bound in km/h from lateral acceleration v = sqrt(a_lat * R), or null when radius is unknown. */
    fun upperBoundKmh(minRadiusMeters: Double?, surfacePaved: Boolean?, confidence: Double = 1.0): Double? {
        if (minRadiusMeters == null || !minRadiusMeters.isFinite() || minRadiusMeters <= 0.0) return null
        val aLat = when (surfacePaved) {
            true -> 1.5
            false -> 0.6
            null -> 1.2 // unknown surface: extra conservative
        }
        val confidenceScale = confidence.coerceIn(0.0, 1.0).let { 0.8 + 0.2 * it }
        val v = sqrt(aLat * confidenceScale * minRadiusMeters) // m/s
        return v * 3.6
    }
}

data class RpmPlan(
    val bandLow: Double,
    val bandHigh: Double,
    val lugRpm: Double,
    val upshiftRpm: Double,
    val downshiftRpm: Double,
    val safeMaxRpm: Double,
    val downshiftCeilingRpm: Double,
)

/**
 * Intelligent Gear Shift Advisor.
 *
 * Advisory only: it never commands a transmission. Manual and dual-clutch vehicles with valid gear
 * information receive explicit shift suggestions; automatic/CVT vehicles receive operating advice;
 * electric vehicles receive energy-efficiency advice and never shift suggestions. All thresholds
 * come from the vehicle configuration and the active driving profile.
 */
class GearShiftAdvisor(
    private val minPersistenceOverride: Int? = null,
    private val learnedHintProvider: (() -> LearnedGearHint?)? = null,
) {
    private data class RawDecision(
        val type: RecommendationType,
        val suggestedGear: Int?,
        val predictedRpm: Double?,
        val confidence: Double,
        val reasonKey: String,
        val reasonPt: String,
        val reasonEn: String,
        val voicePt: String?,
        val voiceEn: String?,
        val situation: DrivingSituation,
        val curveId: String? = null,
        val chainringTooth: Int? = null,
        val sprocketTooth: Int? = null,
        val cadenceRpm: Double? = null,
        val developmentMeters: Double? = null,
        val modelBased: Boolean = false,
    )

    private var candidateKey: String? = null
    private var candidateRaw: RawDecision? = null
    private var candidateCount = 0
    private var active: GearRecommendation? = null
    private var lastEmittedAt = 0L
    private var lastSpokenAt = 0L
    private var lastVoiceKey: String? = null
    private var sequence = 0

    var activeRecommendation: GearRecommendation? = null
        private set

    fun reset() {
        candidateKey = null
        candidateRaw = null
        candidateCount = 0
        active = null
        activeRecommendation = null
        lastEmittedAt = 0L
        lastSpokenAt = 0L
        lastVoiceKey = null
    }

    fun planFor(vehicle: VehicleConfig, profile: DrivingProfile): RpmPlan {
        val range = vehicle.operatingRange()
        val idle = vehicle.idleRpmSafe()
        val maxRpm = vehicle.safeMaxRpm()
        val eo = profile.configuration.engineOperating
        val gs = profile.configuration.gearShift
        val shift = eo.rpmTargetOffsetFraction.coerceIn(-0.15, 0.25) * (maxRpm - idle) * 0.5
        var low = range.start + shift
        var high = range.endInclusive + shift
        val userLow = gs.preferredRpmMin
        val userHigh = gs.preferredRpmMax
        if (userLow != null && userHigh != null && userLow < userHigh) {
            low = userLow
            high = userHigh
        }
        low = low.coerceIn(idle + 300.0, maxRpm * 0.70)
        high = high.coerceIn(low + 400.0, maxRpm * 0.82)
        val sensitivity = gs.recommendationSensitivity
        val upFactor = (0.95 - 0.12 * (sensitivity - 1.0)) / max(0.7, 1.0 + 0.35 * (eo.upshiftEagerness - 1.0))
        val upshiftSafeLow = low + 0.4 * (high - low)
        val upshiftSafeHigh = maxRpm * 0.80
        var upshiftRpm = (high * upFactor).coerceIn(upshiftSafeLow, upshiftSafeHigh)
        // Personalised learning may shift the advisory upshift point slightly, only when the user has not
        // set an explicit preferred RPM band and always within the same safe bounds as the base plan.
        val explicitBand = userLow != null && userHigh != null && userLow < userHigh
        if (!explicitBand) {
            val hint = runCatching { learnedHintProvider?.invoke() }.getOrNull()
            val preferred = hint?.preferredUpshiftRpm?.takeIf { it.isFinite() && it > 0.0 }
            if (hint != null && preferred != null && hint.confidence >= 0.10) {
                val influence = (0.15 + 0.25 * hint.confidence.coerceIn(0.0, 1.0)).coerceIn(0.15, 0.35)
                upshiftRpm = (upshiftRpm * (1.0 - influence) + preferred * influence).coerceIn(upshiftSafeLow, upshiftSafeHigh)
            }
        }
        val downFactor = (1.0 - 0.10 * (sensitivity - 1.0)) * (0.9 + 0.15 * eo.downshiftEagerness)
        val downshiftRpm = (low * downFactor).coerceIn(idle + 250.0, high)
        val lugRpm = max(idle + 200.0, low * 0.62)
        return RpmPlan(low, high, lugRpm, upshiftRpm, downshiftRpm, maxRpm, maxRpm * 0.88)
    }

    fun evaluate(
        state: VehicleOperatingState,
        road: RoadContext,
        vehicle: VehicleConfig,
        profile: DrivingProfile,
    ): GearAdvisorResult {
        val now = state.timestampMillis
        val raw = decide(state, road, vehicle, profile)
        if (raw == null) {
            // Missing inputs: never hold a stale recommendation.
            resetCandidate()
            active = null
            activeRecommendation = null
            return GearAdvisorResult(null, false, false)
        }
        val key = identityOf(raw)
        if (key == candidateKey) {
            candidateCount++
        } else {
            candidateKey = key
            candidateRaw = raw
            candidateCount = 1
        }
        val settings = profile.configuration.gearShift
        val minPersistence = (minPersistenceOverride ?: settings.minPersistenceEvaluations).coerceIn(1, 5)
        var newRecommendation = false
        if (candidateCount >= minPersistence) {
            val activeKey = active?.let { identityOf(it) }
            if (active == null || activeKey != key) {
                val isShift = raw.type == RecommendationType.SHIFT_UP || raw.type == RecommendationType.SHIFT_DOWN
                val cooldownMs = (settings.cooldownSeconds * 1000.0).toLong()
                val withinCooldown = lastEmittedAt > 0L && now >= lastEmittedAt && now - lastEmittedAt < cooldownMs
                // Cooldown damps rapid alternation of shift suggestions. Non-shift outcomes (e.g. after the
                // driver actually shifted, or leaving a curve) replace the active suggestion immediately.
                if (!(isShift && withinCooldown && active != null)) {
                    sequence++
                    val rec = GearRecommendation(
                        recommendationId = "rec-$now-$sequence",
                        timestampMillis = now,
                        currentGear = state.currentGear,
                        suggestedGear = raw.suggestedGear,
                        currentRpm = state.rpm?.takeIf { it.isFinite() },
                        predictedRpm = raw.predictedRpm?.takeIf { it.isFinite() },
                        currentSpeedKmh = state.speedKmh?.takeIf { it.isFinite() },
                        engineLoadPercent = state.engineLoadPercent?.takeIf { it.isFinite() },
                        type = raw.type,
                        confidence = raw.confidence.coerceIn(0.0, 1.0),
                        reasonKey = raw.reasonKey,
                        reasonPt = raw.reasonPt,
                        reasonEn = raw.reasonEn,
                        profileId = profile.profileId,
                        associatedCurveId = raw.curveId,
                        situation = raw.situation,
                        voiceTextPt = raw.voicePt,
                        voiceTextEn = raw.voiceEn,
                        suggestedChainringTooth = raw.chainringTooth,
                        suggestedSprocketTooth = raw.sprocketTooth,
                        cadenceRpm = raw.cadenceRpm,
                        developmentMeters = raw.developmentMeters,
                        modelBased = raw.modelBased,
                    )
                    active = rec
                    activeRecommendation = rec
                    lastEmittedAt = now
                    newRecommendation = true
                }
            }
        }
        val current = active
        var shouldSpeak = false
        var voicePt: String? = null
        var voiceEn: String? = null
        var voiceKey: String? = null
        if (newRecommendation && current != null && current.voiceTextPt != null && settings.voiceEnabled) {
            val vKey = "${current.reasonKey}:${current.suggestedGear ?: "-"}"
            val voiceCooldownMs = max(12_000L, (settings.cooldownSeconds * 2000.0).toLong())
            if (lastVoiceKey != vKey || now - lastSpokenAt >= voiceCooldownMs) {
                shouldSpeak = true
                voiceKey = vKey
                voicePt = current.voiceTextPt
                voiceEn = current.voiceTextEn
                lastVoiceKey = vKey
                lastSpokenAt = now
            }
        }
        return GearAdvisorResult(current, newRecommendation, shouldSpeak, voicePt, voiceEn, voiceKey)
    }

    private fun resetCandidate() {
        candidateKey = null
        candidateRaw = null
        candidateCount = 0
    }

    private fun identityOf(raw: RawDecision): String = when (raw.type) {
        RecommendationType.SHIFT_UP, RecommendationType.SHIFT_DOWN -> "${raw.type}:${raw.suggestedGear}:${raw.reasonKey}"
        else -> "${raw.type}:${raw.reasonKey}:${raw.suggestedGear ?: "-"}"
    }

    private fun identityOf(rec: GearRecommendation): String = when (rec.type) {
        RecommendationType.SHIFT_UP, RecommendationType.SHIFT_DOWN -> "${rec.type}:${rec.suggestedGear}:${rec.reasonKey}"
        else -> "${rec.type}:${rec.reasonKey}:${rec.suggestedGear ?: "-"}"
    }

    private fun decide(
        state: VehicleOperatingState,
        road: RoadContext,
        vehicle: VehicleConfig,
        profile: DrivingProfile,
    ): RawDecision? {
        val settings = profile.configuration.gearShift
        if (!settings.advisorEnabled) return null
        val speed = state.speedKmh
        if (speed == null || !state.speedSourceValid) {
            return RawDecision(
                RecommendationType.NO_RECOMMENDATION, null, null, 0.0, "telemetry_unavailable",
                "Dados de velocidade indisponíveis.", "Speed data unavailable.", null, null, DrivingSituation.CRUISING,
            )
        }
        if (!speed.isFinite() || speed < 0.0 || speed > 350.0) {
            return RawDecision(
                RecommendationType.NO_RECOMMENDATION, null, null, 0.0, "invalid_speed",
                "Leitura de velocidade inválida.", "Invalid speed reading.", null, null, DrivingSituation.CRUISING,
            )
        }
        if (speed < 3.0) {
            return RawDecision(
                RecommendationType.NO_RECOMMENDATION, null, null, 0.9, "stationary",
                "Veículo parado.", "Vehicle stationary.", null, null, DrivingSituation.STATIONARY,
            )
        }
        // Bicycle / e-bike: cadence and ratio-based recommendation from chainring/cassette teeth.
        if (vehicle.isBicycleLike) {
            val cargo = state.cargoLoadKg ?: 0.0
            val advice = VehicleShiftModel.bicycleAdvice(speed, road.gradientPercent, cargo, vehicle)
            return if (advice != null) {
                RawDecision(
                    RecommendationType.BICYCLE_GEAR, advice.sprocketIndex + 1, advice.cadenceRpm, advice.confidence,
                    advice.reasonKey, advice.reasonPt, advice.reasonEn, advice.voicePt, advice.voiceEn, advice.situation,
                    chainringTooth = advice.chainringTooth, sprocketTooth = advice.sprocketTooth,
                    cadenceRpm = advice.cadenceRpm, developmentMeters = advice.developmentMeters, modelBased = true,
                )
            } else {
                RawDecision(
                    RecommendationType.NO_RECOMMENDATION, null, null, 0.25, "bicycle_ratios_missing",
                    "Configure os dentes do prato e do carreto da bicicleta para receber recomendações de mudança.",
                    "Configure the bicycle chainring and cassette teeth to receive shift recommendations.",
                    null, null, DrivingSituation.CRUISING,
                )
            }
        }
        // Electric scooter: no conventional gears, battery/efficiency advice only.
        if (vehicle.vehicleType == VehicleType.E_SCOOTER) {
            val plan = planFor(vehicle, profile)
            val ev = evAdvice(state, road, profile, plan, engineOff = false)
            if (ev.type == RecommendationType.EV_ADVICE && ev.reasonKey != "ev_efficient") return ev
            val situation = when {
                (road.gradientPercent ?: 0.0) <= -3.0 -> DrivingSituation.DOWNHILL
                (road.gradientPercent ?: 0.0) >= 3.0 -> DrivingSituation.UPHILL
                else -> DrivingSituation.CRUISING
            }
            return RawDecision(
                RecommendationType.MAINTAIN, null, null, 0.6, "scooter_no_gears",
                "Trotinete elétrica — sem mudanças. Acelere suavemente e antecipe a travagem regenerativa.",
                "Electric scooter — no gears. Accelerate smoothly and anticipate regenerative braking.",
                null, null, situation,
            )
        }
        val plan = planFor(vehicle, profile)
        // Electric vehicles (cars/vans): energy advice without conventional gears, even without OBD RPM.
        if (vehicle.isElectric) return evAdvice(state, road, profile, plan, engineOff = false)
        val rpm = state.rpm?.takeIf { it.isFinite() && state.rpmFromObd && state.telemetryFresh }
        if (rpm == null) {
            // No OBD RPM: use the vehicle-property model (speed, grade, cargo load, ratios/weight/torque).
            val cargo = (state.cargoLoadKg ?: 0.0).coerceAtLeast(0.0)
            val observedGear = state.currentGear?.takeIf { it in 1..12 && state.gearSource != GearSource.UNKNOWN }
            val model = VehicleShiftModel.carAdvice(speed, road.gradientPercent, cargo, vehicle, profile, observedGear, plan)
            return if (model != null) {
                val type = when (model.kind) {
                    ModelAdviceKind.SHIFT_UP -> RecommendationType.SHIFT_UP
                    ModelAdviceKind.SHIFT_DOWN -> RecommendationType.SHIFT_DOWN
                    ModelAdviceKind.MAINTAIN -> RecommendationType.MAINTAIN
                    ModelAdviceKind.GEAR_SUGGESTION -> RecommendationType.GEAR_SUGGESTION
                    ModelAdviceKind.AUTOMATIC_ADVICE -> RecommendationType.AUTOMATIC_ADVICE
                }
                RawDecision(
                    type, model.suggestedGear, model.predictedRpm, model.confidence, model.reasonKey,
                    model.reasonPt, model.reasonEn, model.voicePt, model.voiceEn, model.situation, modelBased = true,
                )
            } else {
                RawDecision(
                    RecommendationType.NO_RECOMMENDATION, null, null, 0.2, "model_insufficient",
                    "Dados insuficientes para estimar uma mudança adequada.", "Insufficient data to estimate a suitable gear.",
                    null, null, DrivingSituation.CRUISING,
                )
            }
        }
        if (rpm < 0.0 || rpm > plan.safeMaxRpm * 1.30) {
            return RawDecision(
                RecommendationType.NO_RECOMMENDATION, null, null, 0.0, "invalid_rpm",
                "Leitura de rotação inválida.", "Invalid RPM reading.", null, null, DrivingSituation.CRUISING,
            )
        }
        if (vehicle.transmissionType == TransmissionType.HYBRID && (rpm < 100.0 || state.motorPowerKw != null && state.engineLoadPercent == null)) {
            return evAdvice(state, road, profile, plan, engineOff = true)
        }
        val throttle = state.throttlePercent ?: state.acceleratorPercent
        val load = state.engineLoadPercent
        val accel = state.longitudinalAccelerationMps2
        val gradient = road.gradientPercent

        val curve = road.upcomingCurve
        val prepareDistance = (speed * 7.0 * profile.configuration.curveAnnouncement.leadTimeFactor).coerceIn(140.0, 380.0)
        val demandingCurveInside = curve != null && curve.insideCurve && curve.category.ordinal >= CurveCategory.MODERATE.ordinal
        val curveApproach = curve != null && !curve.insideCurve && curve.distanceToEntryMeters in -5.0..prepareDistance
        val uphill = (gradient != null && gradient >= 2.0) || road.upcomingSteepClimb
        val downhill = (gradient != null && gradient <= -3.0) || road.upcomingSteepDescent
        val situation = when {
            demandingCurveInside || (curve?.insideCurve == true) -> DrivingSituation.INSIDE_CURVE
            curveApproach -> DrivingSituation.CURVE_APPROACH
            uphill -> DrivingSituation.UPHILL
            downhill -> if ((throttle ?: 0.0) <= 15.0) DrivingSituation.ENGINE_BRAKING else DrivingSituation.DOWNHILL
            accel != null && accel > 0.5 || (accel == null || accel > 0.15) && (throttle ?: 0.0) > 45.0 -> DrivingSituation.ACCELERATING
            else -> DrivingSituation.CRUISING
        }

        // Automatic and CVT transmissions: advice only, never explicit shift commands.
        if (vehicle.transmissionType == TransmissionType.AUTOMATIC || vehicle.transmissionType == TransmissionType.CVT) {
            return automaticAdvice(state, plan, profile, situation, uphill, downhill, rpm, load, throttle)
        }
        // Manual, dual-clutch (sequential with reliable gear) and hybrid with running engine.
        // When the gear is not reported, OBD RPM + speed + known ratios can infer it as a complement.
        val observedGear = state.currentGear?.takeIf { state.gearSource != GearSource.UNKNOWN }
        val inferredGear = if (observedGear == null) VehicleShiftModel.inferGearFromObd(speed, rpm, vehicle) else null
        val gear = observedGear ?: inferredGear
        if (gear == null) {
            return RawDecision(
                RecommendationType.NO_RECOMMENDATION, null, null, 0.2, "gear_unknown",
                "Mudança atual desconhecida — indique a mudança atual para receber sugestões.",
                "Current gear unknown — set the current gear to receive suggestions.",
                null, null, situation,
            )
        }
        if (gear <= 0) {
            return RawDecision(
                RecommendationType.NO_RECOMMENDATION, null, null, 0.9, "neutral_or_reverse",
                "Veículo em ponto morto ou marcha-atrás.", "Vehicle in neutral or reverse.", null, null, situation,
            )
        }
        val gearCount = vehicle.gearCount
        if (gearCount != null && gear > gearCount) {
            return RawDecision(
                RecommendationType.NO_RECOMMENDATION, null, null, 0.9, "invalid_gear",
                "Mudança atual inválida para este veículo.", "Current gear is invalid for this vehicle.", null, null, situation,
            )
        }
        if (vehicle.hasGearRatios && speed > 15.0) {
            val expected = vehicle.expectedRpmFor(speed, gear)
            if (expected != null && expected > 200.0 && abs(rpm - expected) / expected > 0.40) {
                return RawDecision(
                    RecommendationType.NO_RECOMMENDATION, null, null, 0.1, "inconsistent_gear_rpm",
                    "A mudança indicada não é coerente com a rotação e a velocidade.",
                    "The indicated gear is inconsistent with RPM and speed.",
                    null, null, situation,
                )
            }
        }

        // Never suggest shifting during a demanding cornering manoeuvre.
        if (demandingCurveInside) {
            return RawDecision(
                RecommendationType.MAINTAIN, gear, null, 0.8, "in_curve_hold",
                "Curva em curso — mantenha a mudança e a trajetória.",
                "Corner in progress — hold the gear and keep your line.",
                null, null, DrivingSituation.INSIDE_CURVE, curve?.curveId,
            )
        }

        // 1) Curve preparation: choose the gear before entering, never inside the corner.
        if (curveApproach && curve != null && curve.category.ordinal >= CurveCategory.MODERATE.ordinal) {
            val radius = curve.minRadiusMeters ?: radiusForCategory(curve.category, profile)
            val advisory = ConservativeSpeedAdvisory.upperBoundKmh(radius, curve.surfacePaved, curve.confidence)
            val speedExcess = advisory != null && speed > advisory * 1.10
            if (gear > 1) {
                val target = gear - 1
                val (safe, predicted) = canSafelyDownshift(vehicle, rpm, gear, target, plan)
                if (safe) {
                    val eco = profile.configuration.fuelEfficiency.ecoAdviceEnabled && profile.profileType == ProfileType.SMOOTH
                    val pt = "Prepare a ${GearTexts.gearPt(target)} mudança antes da curva." +
                        (if (speedExcess) " Reduza a velocidade gradualmente." else "")
                    val en = "Select ${GearTexts.gearEn(target)} gear before the curve." +
                        (if (speedExcess) " Reduce speed gradually." else "")
                    return RawDecision(
                        RecommendationType.SHIFT_DOWN, target, predicted, if (predicted != null) 0.86 else 0.62,
                        "curve_prepare",
                        "Aproximação a curva — prepare a mudança antes da entrada.",
                        "Approaching a curve — select the gear before entry.",
                        if (speedExcess) pt else if (eco) "Prepare a ${GearTexts.gearPt(target)} mudança antes da curva." else pt,
                        en, DrivingSituation.CURVE_APPROACH, curve.curveId,
                    )
                }
                if (speedExcess || (predicted != null && predicted > plan.downshiftCeilingRpm)) {
                    return RawDecision(
                        RecommendationType.MAINTAIN, gear, predicted, 0.8, "curve_reduce_speed_first",
                        "Reduza a velocidade antes de reduzir a mudança para a curva.",
                        "Reduce speed before selecting a lower gear for the curve.",
                        "Reduza a velocidade e selecione uma mudança adequada antes da curva.",
                        "Reduce speed and select a suitable gear before the curve.",
                        DrivingSituation.CURVE_APPROACH, curve.curveId,
                    )
                }
            } else if (speedExcess) {
                return RawDecision(
                    RecommendationType.MAINTAIN, gear, null, 0.8, "curve_reduce_speed_first",
                    "Reduza a velocidade antes da curva.", "Reduce speed before the curve.",
                    "Reduza a velocidade e selecione uma mudança adequada antes da curva.",
                    "Reduce speed and select a suitable gear before the curve.",
                    DrivingSituation.CURVE_APPROACH, curve.curveId,
                )
            }
        }

        // 2) Downhill / engine braking preparation.
        if (downhill && settings.engineBrakingAdvice) {
            val coasting = (throttle ?: 0.0) <= 15.0 || (load ?: 100.0) <= 25.0
            val prepareForDescent = road.upcomingSteepDescent
            val currentDescent = gradient != null && gradient <= -3.0
            if ((prepareForDescent || currentDescent && coasting) && speed > 18.0) {
                if (gear > 1 && rpm < plan.bandHigh * 1.05) {
                    val target = gear - 1
                    val (safe, predicted) = canSafelyDownshift(vehicle, rpm, gear, target, plan)
                    if (safe) {
                        val pt = "Descida acentuada à frente. Considere reduzir para a ${GearTexts.gearPt(target)} e utilizar o travão motor."
                        val en = "Steep descent ahead. Consider shifting down to ${GearTexts.gearEn(target)} to use engine braking."
                        return RawDecision(
                            RecommendationType.SHIFT_DOWN, target, predicted, if (predicted != null) 0.86 else 0.62,
                            "downhill_engine_brake",
                            "Descida — utilize o travão motor com uma mudança adequada.",
                            "Downhill — use engine braking in a suitable gear.",
                            pt, en, DrivingSituation.DOWNHILL,
                        )
                    }
                    if (predicted != null && predicted > plan.downshiftCeilingRpm) {
                        return RawDecision(
                            RecommendationType.MAINTAIN, gear, predicted, 0.8, "downhill_reduce_speed",
                            "Reduza a velocidade antes de reduzir a mudança na descida.",
                            "Reduce speed before shifting down on the descent.",
                            "Reduza a velocidade antes de reduzir a mudança na descida.",
                            "Reduce speed before shifting down on the descent.",
                            DrivingSituation.DOWNHILL,
                        )
                    }
                }
                if (gear == 1 || rpm >= plan.bandHigh * 1.05) {
                    return RawDecision(
                        RecommendationType.MAINTAIN, gear, null, 0.8, "downhill_maintain_gear",
                        "Descida — mantenha a mudança atual; o travão motor não substitui os travões.",
                        "Downhill — hold the current gear; engine braking does not replace the brakes.",
                        "Mantenha a mudança atual na descida. O travão motor ajuda, mas não substitui os travões.",
                        "Hold the current gear on the descent. Engine braking helps but does not replace the brakes.",
                        DrivingSituation.ENGINE_BRAKING,
                    )
                }
            }
        }

        // 3) Uphill driving: hold power, avoid lugging.
        val struggling = (load ?: 0.0) >= 55.0 || (throttle ?: 0.0) >= 45.0 || (accel != null && accel < 0.15)
        if (uphill) {
            if (rpm < plan.lugRpm + 150.0 && struggling && gear > 1) {
                val target = gear - 1
                val (safe, predicted) = canSafelyDownshift(vehicle, rpm, gear, target, plan)
                if (safe) {
                    return RawDecision(
                        RecommendationType.SHIFT_DOWN, target, predicted, if (predicted != null) 0.85 else 0.6,
                        "uphill_keep_power",
                        "Subida com carga — reduza para manter a disponibilidade de potência.",
                        "Uphill under load — shift down to keep power available.",
                        "Subida acentuada. Reduza para a ${GearTexts.gearPt(target)} para manter a disponibilidade de potência.",
                        "Steep climb. Shift down to ${GearTexts.gearEn(target)} to keep power available.",
                        DrivingSituation.UPHILL,
                    )
                }
                return RawDecision(
                    RecommendationType.MAINTAIN, gear, predicted, 0.7, "uphill_reduce_speed",
                    "Subida acentuada com regime baixo — reduza a velocidade.",
                    "Steep climb at low RPM — reduce speed.",
                    null, null, DrivingSituation.UPHILL,
                )
            }
            if (struggling && rpm in plan.bandLow..plan.upshiftRpm) {
                return RawDecision(
                    RecommendationType.MAINTAIN, gear, null, 0.8, "uphill_keep_gear",
                    "Subida — mantenha a mudança atual.",
                    "Uphill — hold the current gear.",
                    "Está a subir uma inclinação. Mantenha a ${GearTexts.gearPt(gear)} mudança para preservar a disponibilidade de potência.",
                    "You are climbing. Hold ${GearTexts.gearEn(gear)} gear to preserve power availability.",
                    DrivingSituation.UPHILL,
                )
            }
        }

        // 4) Upshift when RPM is high under moderate load.
        val heavyLoad = (load ?: 0.0) >= 70.0 || (throttle ?: 0.0) >= 60.0
        val acceleratingHard = (accel != null && accel > 1.2) || (throttle ?: 0.0) > 70.0
        val canConsiderUpshift = rpm >= plan.upshiftRpm && !(uphill && struggling && rpm < plan.safeMaxRpm * 0.72) &&
            (!heavyLoad || rpm >= plan.upshiftRpm * 1.15) && (!acceleratingHard || rpm >= plan.upshiftRpm * 1.18)
        if (canConsiderUpshift) {
            val top = vehicle.gearCount ?: (gear + 1)
            if (gear >= top) {
                return RawDecision(
                    RecommendationType.MAINTAIN, gear, null, 0.85, "top_gear",
                    "Já está na mudança mais alta.", "Already in the highest gear.", null, null, situation,
                )
            }
            val target = gear + 1
            val predicted = vehicle.predictedRpmAfterShift(rpm, gear, target)
            if (predicted != null) {
                if (predicted < max(plan.lugRpm * 1.15, vehicle.idleRpmSafe() * 1.25)) {
                    return RawDecision(
                        RecommendationType.MAINTAIN, gear, predicted, 0.8, "upshift_would_lug",
                        "Subir agora deixaria o motor em regime demasiado baixo.",
                        "Upshifting now would leave the engine at too low an RPM.",
                        null, null, situation,
                    )
                }
            } else if (heavyLoad || (throttle ?: 0.0) >= 55.0) {
                return RawDecision(
                    RecommendationType.MAINTAIN, gear, null, 0.6, "hold_for_power",
                    "Mantenha a mudança atual para preservar a resposta do motor.",
                    "Hold the current gear to preserve engine response.", null, null, situation,
                )
            }
            val confidence = if (predicted != null) 0.9 else 0.58
            val dynamicStyle = profile.profileType == ProfileType.DYNAMIC
            val eco = profile.configuration.fuelEfficiency.ecoAdviceEnabled && profile.configuration.engineOperating.economyWeight >= 0.75
            val dynamicPt = String.format(Locale.US, "Motor a %s RPM. Considere aumentar para a %s.", GearTexts.thousands(rpm, '.'), GearTexts.gearPt(target))
            val dynamicEn = String.format(Locale.US, "Engine at %s RPM. Consider shifting up to %s.", GearTexts.thousands(rpm, ','), GearTexts.gearEn(target))
            val pt = when {
                dynamicStyle -> dynamicPt
                eco -> "Pode aumentar para a ${GearTexts.gearPt(target)} mudança para uma condução mais económica."
                else -> "Pode aumentar para a ${GearTexts.gearPt(target)} mudança."
            }
            val en = when {
                dynamicStyle -> dynamicEn
                eco -> "You can shift up to ${GearTexts.gearEn(target)} gear for more economical driving."
                else -> "You can shift up to ${GearTexts.gearEn(target)} gear."
            }
            return RawDecision(
                RecommendationType.SHIFT_UP, target, predicted, confidence, "rpm_high_upshift",
                "Regime elevado com carga moderada — pode subir de mudança.",
                "High RPM under moderate load — you can shift up.",
                pt, en, situation,
            )
        }

        // 5) Downshift under load at low RPM (never merely because the car is slowing down).
        val underLoad = (load ?: 0.0) >= 40.0 || (throttle ?: 0.0) >= 25.0
        if (gear > 1 && underLoad && (rpm < plan.downshiftRpm || rpm < plan.lugRpm + 50.0)) {
            val target = gear - 1
            val (safe, predicted) = canSafelyDownshift(vehicle, rpm, gear, target, plan)
            if (safe) {
                val key = if (rpm < plan.lugRpm + 50.0) "lugging_prevention" else "low_rpm_under_load"
                return RawDecision(
                    RecommendationType.SHIFT_DOWN, target, predicted, if (predicted != null) 0.85 else 0.6, key,
                    if (key == "lugging_prevention") "Regime demasiado baixo para a carga — reduza." else "Regime baixo com carga — recomenda-se reduzir.",
                    if (key == "lugging_prevention") "RPM too low for the load — shift down." else "Low RPM under load — downshift recommended.",
                    "Recomenda-se reduzir para a ${GearTexts.gearPt(target)}.",
                    "Downshift to ${GearTexts.gearEn(target)} is recommended.",
                    situation,
                )
            }
            if (predicted != null && predicted > plan.downshiftCeilingRpm) {
                return RawDecision(
                    RecommendationType.MAINTAIN, gear, predicted, 0.7, "reduce_speed_before_downshift",
                    "Reduza a velocidade antes de reduzir a mudança.",
                    "Reduce speed before downshifting.", null, null, situation,
                )
            }
        }

        // 6) Hold / maintain.
        if (rpm in plan.bandLow..plan.bandHigh) {
            val reasonKey = if (situation == DrivingSituation.ACCELERATING) "acceleration_hold" else "in_range"
            return RawDecision(
                RecommendationType.MAINTAIN, gear, null, if (vehicle.hasGearRatios) 0.85 else 0.65, reasonKey,
                if (reasonKey == "acceleration_hold") "Aceleração em curso — mantenha a mudança." else "Regime adequado para as condições atuais.",
                if (reasonKey == "acceleration_hold") "Accelerating — hold the current gear." else "Engine operating in the recommended range.",
                null, null, situation,
            )
        }
        // Above the upshift threshold but suppressed (hard acceleration / heavy load) or below downshift
        // threshold without load: hold gear.
        val key = if (rpm > plan.bandHigh) "hold_for_power" else "coasting_hold"
        return RawDecision(
            RecommendationType.MAINTAIN, gear, null, if (vehicle.hasGearRatios) 0.8 else 0.55, key,
            if (key == "hold_for_power") "Mantenha a mudança atual para preservar a resposta do motor." else "Mantenha a mudança atual.",
            if (key == "hold_for_power") "Hold the current gear to preserve engine response." else "Hold the current gear.",
            null, null, situation,
        )
    }

    /** Returns (safe, predicted RPM). Rejects any downshift that could exceed the safe RPM ceiling. */
    private fun canSafelyDownshift(vehicle: VehicleConfig, rpm: Double, currentGear: Int, targetGear: Int, plan: RpmPlan): Pair<Boolean, Double?> {
        if (targetGear < 1) return false to null
        val predicted = vehicle.predictedRpmAfterShift(rpm, currentGear, targetGear)
        if (predicted != null) {
            if (!predicted.isFinite()) return false to null
            return (predicted <= plan.downshiftCeilingRpm) to predicted
        }
        // Ratios unknown: conservative bound. Lower gears have larger ratios, so RPM will rise.
        return (rpm * 1.7 <= plan.downshiftCeilingRpm) to null
    }

    private fun radiusForCategory(category: CurveCategory, profile: DrivingProfile): Double? = when (category) {
        // Conservative representative radius for advisory bounds when the curve carries no radius:
        // use the upper radius bound of the category so the estimated speed is never too high.
        CurveCategory.MODERATE -> 180.0
        CurveCategory.SHARP -> 90.0
        CurveCategory.VERY_SHARP -> 35.0
        else -> null
    }

    private fun automaticAdvice(
        state: VehicleOperatingState,
        plan: RpmPlan,
        profile: DrivingProfile,
        situation: DrivingSituation,
        uphill: Boolean,
        downhill: Boolean,
        rpm: Double,
        load: Double?,
        throttle: Double?,
    ): RawDecision {
        val gear = state.currentGear
        val l = load ?: 0.0
        val t = throttle ?: 0.0
        val lugging = rpm < plan.lugRpm + 150.0 && (l >= 60.0 || t >= 40.0)
        val highRpmLightLoad = rpm > plan.bandHigh * 1.15 && l < 30.0 && t < 25.0
        return when {
            lugging -> RawDecision(
                RecommendationType.AUTOMATIC_ADVICE, gear, null, 0.75, "automatic_lugging",
                "Regime baixo com carga elevada — deixe a caixa reduzir ou alivie o acelerador.",
                "Low RPM under high load — let the gearbox downshift or ease the accelerator.",
                "Regime baixo com carga elevada. Deixe a caixa reduzir ou alivie o acelerador.",
                "Low RPM under high load. Let the gearbox shift down or ease the accelerator.",
                situation,
            )
            highRpmLightLoad -> RawDecision(
                RecommendationType.AUTOMATIC_ADVICE, gear, null, 0.65, "automatic_high_rpm_light_load",
                "Regime elevado com pouca carga — alivie o acelerador.",
                "High RPM with light load — ease the accelerator.",
                "Regime elevado com pouca carga. Alivie o acelerador.",
                "High RPM with little load. Ease the accelerator.",
                situation,
            )
            uphill && (l >= 55.0 || t >= 45.0) -> RawDecision(
                RecommendationType.MAINTAIN, gear, null, 0.75, "uphill_keep_gear",
                "Subida — mantenha a mudança atual.", "Uphill — hold the current gear.",
                null, null, situation,
            )
            downhill -> RawDecision(
                RecommendationType.MAINTAIN, gear, null, 0.75, "downhill_maintain_gear",
                "Descida — mantenha uma mudança adequada; o travão motor não substitui os travões.",
                "Downhill — hold a suitable gear; engine braking does not replace the brakes.",
                null, null, situation,
            )
            rpm in plan.bandLow..plan.bandHigh -> RawDecision(
                RecommendationType.MAINTAIN, gear, null, 0.7, "automatic_in_range",
                "Regime adequado para as condições atuais.", "Engine operating in the recommended range.",
                null, null, situation,
            )
            else -> RawDecision(
                RecommendationType.MAINTAIN, gear, null, 0.55, "automatic_hold",
                if (rpm > plan.bandHigh) "Regime acima da faixa eficiente — a caixa automática gere a mudança." else "Regime abaixo da faixa eficiente — aumente suavemente o acelerador se necessário.",
                if (rpm > plan.bandHigh) "RPM above the efficient range — the automatic gearbox manages the gear." else "RPM below the efficient range — increase accelerator input smoothly if needed.",
                null, null, situation,
            )
        }
    }

    private fun evAdvice(
        state: VehicleOperatingState,
        road: RoadContext,
        profile: DrivingProfile,
        plan: RpmPlan,
        engineOff: Boolean,
    ): RawDecision {
        val soc = state.batterySocPercent
        val power = state.motorPowerKw
        val accel = state.longitudinalAccelerationMps2
        return when {
            soc != null && soc < 20.0 -> RawDecision(
                RecommendationType.EV_ADVICE, null, null, 0.85, "ev_low_battery",
                "Bateria com carga baixa — considere carregar.",
                "Battery state of charge is low — consider charging.",
                "Bateria com carga baixa (${soc.toInt()}%). Considere carregar.",
                "Low battery (${soc.toInt()}%). Consider charging.",
                DrivingSituation.CRUISING,
            )
            road.upcomingSteepDescent -> RawDecision(
                RecommendationType.EV_ADVICE, null, null, 0.75, "ev_regen_downhill",
                "Descida à frente — aproveite a regeneração para recuperar energia.",
                "Descent ahead — use regenerative braking to recover energy.",
                "Descida à frente. Aproveite a regeneração para recuperar energia.",
                "Descent ahead. Use regenerative braking to recover energy.",
                DrivingSituation.DOWNHILL,
            )
            power != null && power > 40.0 && accel != null && accel > 1.5 -> RawDecision(
                RecommendationType.EV_ADVICE, null, null, 0.65, "ev_smooth",
                "Aceleração forte aumenta o consumo — conduza com suavidade.",
                "Hard acceleration increases consumption — drive smoothly.",
                "Aceleração forte aumenta o consumo. Conduza com suavidade.",
                "Hard acceleration increases consumption. Drive more smoothly.",
                DrivingSituation.ACCELERATING,
            )
            else -> RawDecision(
                RecommendationType.MAINTAIN, null, null, 0.6, "ev_efficient",
                if (engineOff) "Modo elétrico — sem mudanças convencionais." else "Condução eficiente — sem mudanças convencionais num veículo elétrico.",
                if (engineOff) "Electric mode — no conventional gear shifts." else "Efficient driving — no conventional gear shifts in an electric vehicle.",
                null, null, DrivingSituation.CRUISING,
            )
        }
    }
}

/** Localized gear names and number formatting for spoken recommendations. */
object GearTexts {
    fun gearPt(gear: Int): String = when (gear) {
        1 -> "primeira"; 2 -> "segunda"; 3 -> "terceira"; 4 -> "quarta"; 5 -> "quinta"
        6 -> "sexta"; 7 -> "sétima"; 8 -> "oitava"; 9 -> "nona"; 10 -> "décima"
        else -> "$gear.ª"
    }

    fun gearEn(gear: Int): String = when (gear) {
        1 -> "first"; 2 -> "second"; 3 -> "third"; 4 -> "fourth"; 5 -> "fifth"
        6 -> "sixth"; 7 -> "seventh"; 8 -> "eighth"; 9 -> "ninth"; 10 -> "tenth"
        else -> gear.toString()
    }

    fun thousands(value: Double, separator: Char): String {
        val rounded = Math.round(value).toString()
        val sb = StringBuilder()
        for ((i, c) in rounded.withIndex()) {
            if (i > 0 && (rounded.length - i) % 3 == 0) sb.append(separator)
            sb.append(c)
        }
        return sb.toString()
    }
}
