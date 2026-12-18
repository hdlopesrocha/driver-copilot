package com.roadcopilot.gear

import com.roadcopilot.profile.DrivingProfile
import com.roadcopilot.vehicle.BikeType
import com.roadcopilot.vehicle.TransmissionType
import com.roadcopilot.vehicle.VehicleConfig
import com.roadcopilot.vehicle.VehicleType
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class ModelAdviceKind { SHIFT_UP, SHIFT_DOWN, MAINTAIN, GEAR_SUGGESTION, AUTOMATIC_ADVICE }

data class BicycleShiftAdvice(
    val chainringTooth: Int,
    val sprocketTooth: Int,
    val sprocketIndex: Int,
    val cadenceRpm: Double,
    val developmentMeters: Double,
    val targetCadenceRpm: Double,
    val ratio: Double,
    val reasonKey: String,
    val reasonPt: String,
    val reasonEn: String,
    val voicePt: String,
    val voiceEn: String,
    val confidence: Double,
    val situation: DrivingSituation,
)

data class CarShiftAdvice(
    val kind: ModelAdviceKind,
    val suggestedGear: Int?,
    val currentGear: Int?,
    val predictedRpm: Double?,
    val engineLoadFraction: Double?,
    val reasonKey: String,
    val reasonPt: String,
    val reasonEn: String,
    val voicePt: String?,
    val voiceEn: String?,
    val confidence: Double,
    val situation: DrivingSituation,
)

/**
 * Vehicle-property-based shift model used when OBD RPM is unavailable (and as a complement to OBD
 * data: inferring the current gear from speed/RPM when the vehicle exposes ratios).
 * Advisory only; uses conservative defaults when properties are missing and lowers confidence.
 */
object VehicleShiftModel {
    private val fallbackRatios = listOf(3.55, 2.05, 1.38, 1.00, 0.80, 0.66)

    private fun fallbackRpm(speedKmh: Double, gear: Int, vehicle: VehicleConfig): Double {
        val ratios = if (vehicle.gearRatios.isNotEmpty()) vehicle.gearRatios else fallbackRatios
        val ratio = ratios.getOrNull(gear - 1) ?: return 1000.0 + gear * 500.0
        val final = vehicle.finalDriveRatio?.takeIf { it > 0.0 } ?: 3.7
        val radius = vehicle.wheelRadiusMeters.coerceIn(0.15, 0.6)
        val wheelRps = (speedKmh / 3.6) / (2.0 * Math.PI * radius)
        return wheelRps * ratio * final * 60.0
    }

    /** Infers the current gear from OBD RPM and speed when ratios are known (complements OBD data). */
    fun inferGearFromObd(speedKmh: Double, rpm: Double, vehicle: VehicleConfig): Int? {
        if (!vehicle.hasGearRatios || speedKmh < 8.0 || rpm < 400.0) return null
        if (rpm > vehicle.safeMaxRpm() * 1.15) return null
        val count = vehicle.gearCount ?: vehicle.gearRatios.size
        var bestGear: Int? = null
        var bestError = Double.MAX_VALUE
        for (gear in 1..count) {
            val expected = vehicle.expectedRpmFor(speedKmh, gear) ?: continue
            if (expected < 300.0) continue
            val error = abs(expected - rpm) / expected
            if (error < bestError) { bestError = error; bestGear = gear }
        }
        return bestGear?.takeIf { bestError <= 0.22 }
    }

    /** Computes how much wheel/engine torque is required for steady speed on a grade with cargo. */
    fun requiredTorqueNm(
        vehicle: VehicleConfig,
        speedKmh: Double,
        gradientPercent: Double,
        cargoLoadKg: Double,
        gear: Int,
        totalMassKg: Double,
    ): Double? {
        val ratio = vehicle.totalRatioFor(gear) ?: return null
        val radius = vehicle.wheelRadiusMeters.coerceIn(0.15, 0.6)
        val speed = (speedKmh / 3.6).coerceAtLeast(0.0)
        val grade = gradientPercent.coerceIn(-25.0, 25.0) / 100.0
        val rolling = totalMassKg * 9.81 * 0.012
        val gradeForce = totalMassKg * 9.81 * grade
        val aero = 0.5 * 1.225 * 0.68 * speed * speed
        val force = rolling + gradeForce + aero
        val wheelTorque = force * radius
        return wheelTorque / (ratio * 0.90)
    }

    fun availableTorqueNm(vehicle: VehicleConfig, rpm: Double): Pair<Double, Boolean> {
        val curve = vehicle.torqueCurve
        if (curve.size >= 2) {
            val sorted = curve.sortedBy { it.rpm }
            val value = when {
                rpm <= sorted.first().rpm -> sorted.first().torqueNm
                rpm >= sorted.last().rpm -> sorted.last().torqueNm
                else -> {
                    val b = sorted.firstOrNull { it.rpm >= rpm } ?: sorted.last()
                    val a = sorted.lastOrNull { it.rpm <= rpm } ?: sorted.first()
                    if (b.rpm <= a.rpm) b.torqueNm else a.torqueNm + (b.torqueNm - a.torqueNm) * ((rpm - a.rpm) / (b.rpm - a.rpm))
                }
            }
            return value.coerceAtLeast(1.0) to true
        }
        // Conservative generic torque when the user has not provided a torque curve.
        val estimated = if (vehicle.engineType == com.roadcopilot.vehicle.EngineType.DIESEL) 220.0 else 170.0
        return estimated to false
    }

    fun bicycleAdvice(
        speedKmh: Double,
        gradientPercent: Double?,
        cargoLoadKg: Double,
        vehicle: VehicleConfig,
    ): BicycleShiftAdvice? {
        if (!vehicle.usesBicycleTransmission) return null
        if (speedKmh < 3.0) return null
        val wing = vehicle.bikeType ?: BikeType.HYBRID
        val baseCadence = when (vehicle.vehicleType) {
            VehicleType.E_BIKE -> 80.0
            else -> when (wing) { BikeType.ROAD -> 88.0; BikeType.MOUNTAIN -> 77.0; BikeType.HYBRID -> 82.0 }
        }
        val grade = gradientPercent ?: 0.0
        val gradeAdjust = when {
            grade >= 7.0 -> -8.0
            grade >= 3.0 -> -5.0
            grade <= -3.0 -> 5.0
            else -> 0.0
        }
        val load = cargoLoadKg.coerceIn(0.0, 60.0)
        val loadAdjust = -min(4.0, load / 15.0)
        val targetCadence = (baseCadence + gradeAdjust + loadAdjust).coerceIn(62.0, 105.0)
        val wheelRps = (speedKmh / 3.6) / (2.0 * Math.PI * vehicle.wheelRadiusMeters.coerceIn(0.15, 0.6))
        val wheelRpm = wheelRps * 60.0
        if (wheelRpm <= 0.0) return null
        data class Combo(val ring: Int, val ringIndex: Int, val sprocket: Int, val sprocketIndex: Int, val ratio: Double, val cadence: Double, val development: Double)
        val combos = ArrayList<Combo>()
        vehicle.chainringsTeeth.distinct().forEachIndexed { ri, ring ->
            vehicle.cassetteTeeth.distinct().forEachIndexed { si, sprocket ->
                if (ring <= 0 || sprocket <= 0) return@forEachIndexed
                val ratio = ring.toDouble() / sprocket.toDouble()
                val cadence = wheelRpm / ratio
                val dev = vehicle.bicycleDevelopmentMeters(ring, sprocket) ?: return@forEachIndexed
                combos.add(Combo(ring, ri, sprocket, si, ratio, cadence, dev))
            }
        }
        if (combos.isEmpty()) return null
        // Choose the combination whose cadence is closest to the target, with a light preference for
        // keeping the chainring near the middle/standard ring to avoid extreme chainline.
        val best = combos.minByOrNull { c ->
            val cadenceError = abs(c.cadence - targetCadence) / targetCadence
            val chainlinePenalty = if (vehicle.chainringsTeeth.distinct().size > 1) 0.015 * abs(c.ringIndex - 0) else 0.0
            cadenceError + chainlinePenalty
        } ?: return null
        val terrain = when {
            grade >= 3.0 -> "subida"
            grade <= -3.0 -> "descida"
            else -> "plano"
        }
        val terrainEn = when {
            grade >= 3.0 -> "uphill"
            grade <= -3.0 -> "downhill"
            else -> "flat"
        }
        val reasonKey = String.format(Locale.US, "bicycle_%d_%d_%s", best.ring, best.sprocket, terrain)
        val typeLabel = when (wing) { BikeType.ROAD -> "estrada"; BikeType.MOUNTAIN -> "montanha"; BikeType.HYBRID -> "híbrida" }
        val typeLabelEn = when (wing) { BikeType.ROAD -> "road"; BikeType.MOUNTAIN -> "mountain"; BikeType.HYBRID -> "hybrid" }
        val reasonPt = String.format(
            Locale.US,
            "Bicicleta %s (%s): use prato %dT e carreto %d de %dT (relação %.2f, desenvolvimento %.2f m) para ~%.0f rpm a %.0f km/h.",
            typeLabel, terrain, best.ring, best.sprocket, vehicle.cassetteTeeth.size, best.ratio, best.development, best.cadence, speedKmh,
        )
        val reasonEn = String.format(
            Locale.US,
            "%s bike (%s): use %dT chainring and %dT rear sprocket (ratio %.2f, development %.2f m) for ~%.0f rpm at %.0f km/h.",
            typeLabelEn.replaceFirstChar { it.uppercase() }, terrainEn, best.ring, best.sprocket, best.ratio, best.development, best.cadence, speedKmh,
        )
        val voicePt = String.format(Locale.US, "Bicicleta: prato %d, carreto %d.", best.ring, best.sprocket)
        val voiceEn = String.format(Locale.US, "Bicycle: %d tooth chainring, %d tooth sprocket.", best.ring, best.sprocket)
        val situation = when {
            grade >= 3.0 -> DrivingSituation.UPHILL
            grade <= -3.0 -> DrivingSituation.DOWNHILL
            else -> DrivingSituation.CRUISING
        }
        val hasTerrain = gradientPercent != null
        return BicycleShiftAdvice(
            chainringTooth = best.ring, sprocketTooth = best.sprocket, sprocketIndex = best.sprocketIndex,
            cadenceRpm = best.cadence, developmentMeters = best.development, targetCadenceRpm = targetCadence,
            ratio = best.ratio, reasonKey = reasonKey, reasonPt = reasonPt, reasonEn = reasonEn,
            voicePt = voicePt, voiceEn = voiceEn, confidence = if (hasTerrain) 0.72 else 0.60, situation = situation,
        )
    }

    fun carAdvice(
        speedKmh: Double,
        gradientPercent: Double?,
        cargoLoadKg: Double,
        vehicle: VehicleConfig,
        profile: DrivingProfile,
        currentGear: Int?,
        plan: RpmPlan,
    ): CarShiftAdvice? {
        if (speedKmh < 3.0) return null
        if (vehicle.isElectric) return null
        val grade = gradientPercent ?: 0.0
        val ratiosAvailable = vehicle.gearRatios.isNotEmpty() && vehicle.finalDriveRatio != null
        val ratios = if (ratiosAvailable) vehicle.gearRatios else fallbackRatios.take(vehicle.gearCount ?: 6)
        val weightAvailable = vehicle.curbWeightKg != null
        val torqueAvailable = vehicle.torqueCurve.size >= 2
        val curb = vehicle.curbWeightKg ?: 1350.0
        val maxLoad = vehicle.maxLoadKg
        val cargo = cargoLoadKg.coerceIn(0.0, maxLoad ?: 2000.0).coerceIn(0.0, 2000.0)
        val totalMass = curb + cargo + 75.0 // model includes a nominal driver/rider mass
        val speed = speedKmh.coerceIn(0.0, 220.0)
        val terrain = when {
            grade >= 3.0 -> "subida"
            grade <= -3.0 -> "descida"
            else -> "plano"
        }
        val terrainEn = when {
            grade >= 3.0 -> "uphill"
            grade <= -3.0 -> "downhill"
            else -> "flat"
        }
        val automatic = vehicle.transmissionType == TransmissionType.AUTOMATIC || vehicle.transmissionType == TransmissionType.CVT ||
            (vehicle.transmissionType == TransmissionType.HYBRID && !vehicle.hasGearRatios)
        if (automatic) {
            val reasonPt = if (grade >= 3.0 || cargo > 0.1 * curb) {
                "Caixa automática em $terrain com carga ${cargo.roundToInt()} kg: o modelo estima maior necessidade de binário — alivie o acelerador e deixe a caixa reduzir se necessário."
            } else if (grade <= -3.0) {
                "Descida: mantenha uma velocidade moderada; a caixa automática gere a relação e o travão motor não substitui os travões."
            } else {
                "Caixa automática: relação gerida pela transmissão; mantenha aceleração suave (carga ${cargo.roundToInt()} kg)."
            }
            val loadEstimate = estimateLoadFraction(vehicle, speed, grade, cargo, totalMass, plan, ratios)
            return CarShiftAdvice(
                kind = ModelAdviceKind.AUTOMATIC_ADVICE, suggestedGear = null, currentGear = currentGear, predictedRpm = null,
                engineLoadFraction = loadEstimate, reasonKey = "model_automatic_${terrain}_${grade.roundToInt()}",
                reasonPt = reasonPt,
                reasonEn = "Automatic gearbox in $terrainEn with ${cargo.roundToInt()} kg cargo: the vehicle model estimates the torque demand; ease the accelerator and let the gearbox downshift if needed.",
                voicePt = null, voiceEn = null, confidence = 0.55, situation = if (grade >= 3.0) DrivingSituation.UPHILL else if (grade <= -3.0) DrivingSituation.DOWNHILL else DrivingSituation.CRUISING,
            )
        }
        val maxGear = min(vehicle.gearCount ?: ratios.size, ratios.size).coerceAtLeast(1)
        val desiredLoad = when {
            grade >= 4.0 -> 0.62
            grade >= 2.0 -> 0.70
            cargo > 0.15 * curb -> 0.68
            grade <= -4.0 -> 0.55 // prefer lower gear for engine braking
            else -> 0.78
        }
        val safeMax = plan.safeMaxRpm
        var bestGear: Int? = null
        var bestRpm: Double? = null
        var bestLoad: Double? = null
        var lowestLoadGear: Int? = null
        var lowestLoad = Double.MAX_VALUE
        for (gear in 1..maxGear) {
            val rpm = fallbackRpmFor(vehicle, speed, gear, ratios, vehicle.finalDriveRatio?.takeIf { it > 0.0 } ?: 3.7)
            if (rpm < max(plan.lugRpm * 0.90, 650.0) || rpm > safeMax * 0.92) continue
            val torqueNeeded = requiredTorqueWithRatios(vehicle, speed, grade, cargo, totalMass, gear, ratios, vehicle.finalDriveRatio?.takeIf { it > 0.0 } ?: 3.7) ?: continue
            val (available, _) = availableTorqueNm(vehicle, rpm)
            val fraction = torqueNeeded / available
            if (fraction < lowestLoad) { lowestLoad = fraction; lowestLoadGear = gear }
            if (fraction <= desiredLoad) {
                // Highest gear that can pull the current speed/grade/load with margin.
                if (bestGear == null || gear > bestGear) {
                    bestGear = gear; bestRpm = rpm; bestLoad = fraction
                }
            }
        }
        val targetGear = bestGear ?: lowestLoadGear
        if (targetGear == null) {
            return CarShiftAdvice(
                kind = ModelAdviceKind.MAINTAIN, suggestedGear = currentGear, currentGear = currentGear, predictedRpm = null,
                engineLoadFraction = null, reasonKey = "model_no_gear_at_speed",
                reasonPt = "Sem dados suficientes para estimar a mudança adequada a esta velocidade.",
                reasonEn = "Not enough vehicle data to estimate a suitable gear at this speed.",
                voicePt = null, voiceEn = null, confidence = 0.35, situation = DrivingSituation.CRUISING,
            )
        }
        val rpm = bestRpm ?: fallbackRpmFor(vehicle, speed, targetGear, ratios, vehicle.finalDriveRatio?.takeIf { it > 0.0 } ?: 3.7)
        val load = bestLoad ?: lowestLoad.takeIf { it.isFinite() }
        val keyBase = "model_${terrain}_${targetGear}_${(cargo / 50.0).roundToInt().coerceIn(0, 20)}_${grade.roundToInt()}"
        val detailPt = String.format(
            Locale.US,
            "Modelo do veículo para %.0f km/h em %s (inclinação %.1f%%, carga %.0f kg, massa %.0f kg): %s mudança, ~%.0f rpm estimados%s.",
            speed, terrain, grade, cargo, totalMass, if (targetGear == 1) "primeira" else "${targetGear}.ª", rpm,
            load?.let { String.format(Locale.US, ", carga do motor ~%.0f%%", (it * 100).coerceIn(0.0, 150.0)) } ?: "",
        )
        val detailEn = String.format(
            Locale.US,
            "Vehicle model for %.0f km/h %s (grade %.1f%%, cargo %.0f kg, mass %.0f kg): gear %d, ~%.0f rpm estimated%s.",
            speed, terrainEn, grade, cargo, totalMass, targetGear, rpm,
            load?.let { String.format(Locale.US, ", engine load ~%.0f%%", (it * 100).coerceIn(0.0, 150.0)) } ?: "",
        )
        val kind: ModelAdviceKind
        val reasonKey: String
        val reasonPt: String
        val reasonEn: String
        if (currentGear == null) {
            kind = ModelAdviceKind.GEAR_SUGGESTION
            reasonKey = "model_suggest_$keyBase"
            reasonPt = detailPt
            reasonEn = detailEn
        } else {
            when {
                targetGear > currentGear -> {
                    kind = ModelAdviceKind.SHIFT_UP
                    reasonKey = "model_upshift_$keyBase"
                    reasonPt = "Sem OBD: o modelo do veículo sugere subir para a ${targetGear}.ª mudança. $detailPt"
                    reasonEn = "Without OBD: the vehicle model suggests shifting up to gear $targetGear. $detailEn"
                }
                targetGear < currentGear -> {
                    kind = ModelAdviceKind.SHIFT_DOWN
                    reasonKey = "model_downshift_$keyBase"
                    reasonPt = "Sem OBD: o modelo do veículo sugere reduzir para a ${targetGear}.ª mudança. $detailPt"
                    reasonEn = "Without OBD: the vehicle model suggests downshifting to gear $targetGear. $detailEn"
                }
                else -> {
                    kind = ModelAdviceKind.MAINTAIN
                    reasonKey = "model_maintain_$keyBase"
                    reasonPt = "Sem OBD: mantenha a ${targetGear}.ª mudança. $detailPt"
                    reasonEn = "Without OBD: hold gear $targetGear. $detailEn"
                }
            }
        }
        val confidence = when {
            ratiosAvailable && weightAvailable && torqueAvailable -> 0.70
            ratiosAvailable && (weightAvailable || torqueAvailable) -> 0.60
            ratiosAvailable -> 0.52
            else -> 0.42
        }
        val voicePt = if (kind == ModelAdviceKind.SHIFT_UP || kind == ModelAdviceKind.SHIFT_DOWN) {
            "Sugestão do modelo do veículo: ${if (kind == ModelAdviceKind.SHIFT_UP) "subir" else "reduzir"} para a ${targetGear}.ª mudança."
        } else if (kind == ModelAdviceKind.GEAR_SUGGESTION) {
            "Sugestão do modelo do veículo: ${targetGear}.ª mudança."
        } else null
        val voiceEn = if (kind == ModelAdviceKind.SHIFT_UP || kind == ModelAdviceKind.SHIFT_DOWN) {
            "Vehicle model suggestion: shift ${if (kind == ModelAdviceKind.SHIFT_UP) "up" else "down"} to gear $targetGear."
        } else if (kind == ModelAdviceKind.GEAR_SUGGESTION) {
            "Vehicle model suggestion: gear $targetGear."
        } else null
        val situation = when {
            grade >= 3.0 -> DrivingSituation.UPHILL
            grade <= -3.0 -> DrivingSituation.DOWNHILL
            else -> DrivingSituation.CRUISING
        }
        return CarShiftAdvice(
            kind = kind, suggestedGear = targetGear, currentGear = currentGear, predictedRpm = rpm,
            engineLoadFraction = load, reasonKey = reasonKey, reasonPt = reasonPt, reasonEn = reasonEn,
            voicePt = voicePt, voiceEn = voiceEn, confidence = confidence, situation = situation,
        )
    }

    private fun fallbackRpmFor(
        vehicle: VehicleConfig, speedKmh: Double, gear: Int, ratios: List<Double>, finalDrive: Double,
    ): Double {
        val ratio = ratios.getOrNull(gear - 1) ?: return 1000.0 + gear * 500.0
        val radius = vehicle.wheelRadiusMeters.coerceIn(0.15, 0.6)
        val wheelRps = (speedKmh / 3.6) / (2.0 * Math.PI * radius)
        return wheelRps * ratio * finalDrive * 60.0
    }

    private fun requiredTorqueWithRatios(
        vehicle: VehicleConfig, speedKmh: Double, gradientPercent: Double, cargoLoadKg: Double,
        totalMassKg: Double, gear: Int, ratios: List<Double>, finalDrive: Double,
    ): Double? {
        val ratio = ratios.getOrNull(gear - 1)?.times(finalDrive) ?: return null
        val radius = vehicle.wheelRadiusMeters.coerceIn(0.15, 0.6)
        val speed = (speedKmh / 3.6).coerceAtLeast(0.0)
        val grade = gradientPercent.coerceIn(-25.0, 25.0) / 100.0
        val rolling = totalMassKg * 9.81 * 0.012
        val gradeForce = totalMassKg * 9.81 * grade
        val aero = 0.5 * 1.225 * 0.68 * speed * speed
        val force = rolling + gradeForce + aero
        return force * radius / (ratio * 0.90)
    }

    private fun estimateLoadFraction(
        vehicle: VehicleConfig, speedKmh: Double, gradientPercent: Double, cargoLoadKg: Double,
        totalMassKg: Double, plan: RpmPlan, ratios: List<Double>,
    ): Double? {
        val gearRatios = if (vehicle.gearRatios.isNotEmpty()) vehicle.gearRatios else ratios
        val finalDrive = vehicle.finalDriveRatio?.takeIf { it > 0.0 } ?: 3.7
        val midGear = ((vehicle.gearCount ?: gearRatios.size) / 2).coerceIn(1, gearRatios.size)
        val torqueNeeded = requiredTorqueWithRatios(vehicle, speedKmh, gradientPercent, cargoLoadKg, totalMassKg, midGear, gearRatios, finalDrive) ?: return null
        val rpm = fallbackRpmFor(vehicle, speedKmh, midGear, gearRatios, finalDrive)
        val (available, _) = availableTorqueNm(vehicle, rpm)
        return (torqueNeeded / available).coerceIn(0.0, 2.0)
    }
}
