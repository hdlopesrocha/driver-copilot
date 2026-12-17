package com.roadcopilot.intelligence

import com.roadcopilot.vehicle.TransmissionType
import com.roadcopilot.vehicle.VehicleConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

@Serializable
data class GearCalibrationStats(
    val gear: Int,
    val sampleCount: Long = 0,
    val rpmPerKmhSum: Double = 0.0,
    val rpmPerKmhSqSum: Double = 0.0,
    val minRpmPerKmh: Double? = null,
    val maxRpmPerKmh: Double? = null,
    val shiftUpCount: Long = 0,
    val shiftUpRpmSum: Double = 0.0,
    val shiftDownCount: Long = 0,
    val shiftDownRpmSum: Double = 0.0,
) {
    val meanRpmPerKmh: Double? get() = if (sampleCount > 0) rpmPerKmhSum / sampleCount else null
    val stdDevRpmPerKmh: Double? get() = if (sampleCount > 1) {
        val m = rpmPerKmhSum / sampleCount
        sqrt((rpmPerKmhSqSum / sampleCount - m * m).coerceAtLeast(0.0))
    } else null
    val averageShiftUpRpm: Double? get() = if (shiftUpCount > 0) shiftUpRpmSum / shiftUpCount else null
    val averageShiftDownRpm: Double? get() = if (shiftDownCount > 0) shiftDownRpmSum / shiftDownCount else null

    /** Total drive ratio (gearbox * final drive) implied by rpm per km/h and wheel radius. */
    fun inferredTotalRatio(wheelRadiusMeters: Double): Double? {
        val mean = meanRpmPerKmh ?: return null
        val r = wheelRadiusMeters.coerceIn(0.2, 0.6)
        // rpm/speed[km/h] = totalRatio * 60 / (3.6 * 2*pi*r)
        return mean * r * 3.6 * 2.0 * Math.PI / 60.0
    }
}

@Serializable
data class FuelBucketStats(
    val lowerLoadPercent: Int,
    val sampleCount: Long = 0,
    val fuelRateLphSum: Double = 0.0,
    val speedKmhSum: Double = 0.0,
) {
    val averageFuelRateLph: Double? get() = if (sampleCount > 0) fuelRateLphSum / sampleCount else null
    val averageSpeedKmh: Double? get() = if (sampleCount > 0) speedKmhSum / sampleCount else null
}

@Serializable
data class VehicleCalibrationData(
    val vehicleId: String,
    val sampleCount: Long = 0,
    val updatedAtMillis: Long = 0L,
    val idleRpmSampleCount: Long = 0,
    val idleRpmSum: Double = 0.0,
    val idleRpmMin: Double? = null,
    val maxObservedRpm: Double? = null,
    val minObservedRpm: Double? = null,
    val rpmHistogram: List<Long> = List(16) { 0L },
    val cruiseRpmHistogram: List<Long> = List(16) { 0L },
    val gears: Map<String, GearCalibrationStats> = emptyMap(),
    val fuelSampleCount: Long = 0,
    val fuelLiters: Double = 0.0,
    val fuelDistanceKm: Double = 0.0,
    val fuelRateLphSum: Double = 0.0,
    val fuelLoadBuckets: Map<String, FuelBucketStats> = emptyMap(),
) {
    val idleRpmEstimate: Double? get() = if (idleRpmSampleCount >= 10) idleRpmSum / idleRpmSampleCount else null
    val overallFuelL100: Double? get() = if (fuelDistanceKm >= 0.1 && fuelLiters > 0.0) fuelLiters / fuelDistanceKm * 100.0 else null
    val averageFuelRateLph: Double? get() = if (fuelSampleCount > 0) fuelRateLphSum / fuelSampleCount else null
    val modelConfidence: Double get() {
        val countPart = (sampleCount / 1_800.0).coerceAtMost(0.75)
        val gearPart = if (gears.values.any { it.sampleCount >= 30 }) 0.12 else 0.0
        val fuelPart = if (fuelSampleCount >= 30) 0.08 else 0.0
        return (countPart + gearPart + fuelPart).coerceIn(0.0, 0.92)
    }
    fun gear(gear: Int): GearCalibrationStats? = gears[gear.toString()]

    /** Fuel rate model output for a load band, or the overall mean when the band has little data. */
    fun estimatedFuelRateLph(loadPercent: Double?, speedKmh: Double): Double? {
        if (speedKmh < 5.0) return null
        if (loadPercent != null && loadPercent.isFinite()) {
            val lower = (loadPercent / 25.0).toInt().coerceIn(0, 3) * 25
            val bucket = fuelLoadBuckets[lower.toString()]
            if (bucket != null && bucket.sampleCount >= 8) return bucket.averageFuelRateLph
        }
        return if (fuelSampleCount >= 25) averageFuelRateLph else null
    }

    fun estimatedConsumptionL100(speedKmh: Double, loadPercent: Double?): Double? {
        if (speedKmh < 10.0) return null
        val rate = estimatedFuelRateLph(loadPercent, speedKmh) ?: return null
        return (rate / speedKmh * 100.0).takeIf { it.isFinite() && it in 1.0..80.0 }
    }
}

enum class GearConfigConsistency { MATCH, MINOR_DIFFERENCE, INCONSISTENT, CONFIG_MISSING, INSUFFICIENT_OBSERVATIONS }

data class CalibrationProposal(
    val vehicleId: String,
    val ready: Boolean,
    val confidence: Double,
    val consistency: GearConfigConsistency,
    val inferredRpmPerKmh: Map<Int, Double>,
    val configuredRpmPerKmh: Map<Int, Double>,
    val suggestedRpmMin: Double?,
    val suggestedRpmMax: Double?,
    val suggestedGearRatios: List<Double>?,
    val suggestedFinalDriveRatio: Double?,
    val suggestedIdleRpm: Double?,
    val notesPt: List<String>,
    val notesEn: List<String>,
)

/**
 * Vehicle Learning & Calibration: learns vehicle-specific RPM/speed relations per gear, observed
 * idle and operating RPM bands, shift points and an estimated fuel-rate model from live telemetry.
 * Calibration never overwrites the user's vehicle configuration automatically; it produces a
 * proposal that must be explicitly applied, and checks consistency against configured gear ratios.
 */
class VehicleLearning {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val data = HashMap<String, VehicleCalibrationData>()
    private val lastTick = HashMap<String, LastState>()
    private data class LastState(val timestampMillis: Long, val gear: Int?, val rpm: Double?)

    private fun empty(vehicleId: String) = VehicleCalibrationData(vehicleId = vehicleId)

    fun observe(
        vehicleId: String, timestampMillis: Long, rpm: Double?, speedKmh: Double?, gear: Int?,
        engineLoadPercent: Double? = null, fuelRateLph: Double? = null,
    ) {
        val current = data[vehicleId] ?: empty(vehicleId)
        val prev = lastTick[vehicleId]
        val validRpm = rpm?.takeIf { it.isFinite() && it in 200.0..12_000.0 }
        val validSpeed = speedKmh?.takeIf { it.isFinite() && it >= 0.0 }
        val validGear = gear?.takeIf { it in 0..12 }
        val dt = if (prev != null && timestampMillis > prev.timestampMillis) ((timestampMillis - prev.timestampMillis) / 1000.0).coerceAtMost(5.0) else 0.0
        var next = current.copy(sampleCount = current.sampleCount + 1, updatedAtMillis = max(current.updatedAtMillis, timestampMillis))

        if (validRpm != null) {
            val hist = next.rpmHistogram.toMutableList()
            while (hist.size < 16) hist.add(0L)
            val bin = (validRpm / 500.0).toInt().coerceIn(0, 15)
            hist[bin] = hist[bin] + 1
            next = next.copy(
                rpmHistogram = hist,
                maxObservedRpm = max(next.maxObservedRpm ?: validRpm, validRpm),
                minObservedRpm = min(next.minObservedRpm ?: validRpm, validRpm),
            )
            if (validSpeed != null && validSpeed < 2.0 && (validGear == null || validGear == 0) && validRpm in 350.0..1_600.0) {
                next = next.copy(
                    idleRpmSampleCount = next.idleRpmSampleCount + 1, idleRpmSum = next.idleRpmSum + validRpm,
                    idleRpmMin = min(next.idleRpmMin ?: validRpm, validRpm),
                )
            }
            if (validSpeed != null && validSpeed >= 30.0 && validGear != null && validGear >= 2) {
                val cruise = next.cruiseRpmHistogram.toMutableList()
                while (cruise.size < 16) cruise.add(0L)
                cruise[bin] = cruise[bin] + 1
                next = next.copy(cruiseRpmHistogram = cruise)
            }
        }
        if (validRpm != null && validSpeed != null && validSpeed >= 15.0 && validGear != null && validGear >= 1) {
            val ratio = validRpm / validSpeed
            if (ratio in 5.0..250.0) {
                val key = validGear.toString()
                val stat = next.gears[key] ?: GearCalibrationStats(validGear)
                next = next.copy(
                    gears = next.gears + (key to stat.copy(
                        sampleCount = stat.sampleCount + 1, rpmPerKmhSum = stat.rpmPerKmhSum + ratio,
                        rpmPerKmhSqSum = stat.rpmPerKmhSqSum + ratio * ratio,
                        minRpmPerKmh = min(stat.minRpmPerKmh ?: ratio, ratio), maxRpmPerKmh = max(stat.maxRpmPerKmh ?: ratio, ratio),
                    )),
                )
            }
        }
        // Shift learning.
        if (prev?.gear != null && validGear != null && prev.gear != validGear && prev.rpm != null && prev.rpm.isFinite() && prev.gear in 1..12 && validGear >= 1) {
            val key = prev.gear.toString()
            val stat = next.gears[key] ?: GearCalibrationStats(prev.gear)
            next = if (validGear > prev.gear) {
                next.copy(gears = next.gears + (key to stat.copy(shiftUpCount = stat.shiftUpCount + 1, shiftUpRpmSum = stat.shiftUpRpmSum + prev.rpm)))
            } else if (prev.gear >= 1) {
                next.copy(gears = next.gears + (key to stat.copy(shiftDownCount = stat.shiftDownCount + 1, shiftDownRpmSum = stat.shiftDownRpmSum + prev.rpm)))
            } else next
        }
        // Fuel model samples.
        val fuel = fuelRateLph?.takeIf { it.isFinite() && it >= 0.0 }
        if (fuel != null && validSpeed != null && validSpeed > 5.0 && dt > 0.0) {
            val km = validSpeed * dt / 3600.0
            val liters = fuel * dt / 3600.0
            val bucketIndex = if (engineLoadPercent != null && engineLoadPercent.isFinite()) (engineLoadPercent / 25.0).toInt().coerceIn(0, 3) * 25 else 0
            val bucketKey = bucketIndex.toString()
            val bucket = next.fuelLoadBuckets[bucketKey] ?: FuelBucketStats(bucketIndex)
            next = next.copy(
                fuelSampleCount = next.fuelSampleCount + 1, fuelLiters = next.fuelLiters + liters, fuelDistanceKm = next.fuelDistanceKm + km,
                fuelRateLphSum = next.fuelRateLphSum + fuel,
                fuelLoadBuckets = next.fuelLoadBuckets + (bucketKey to bucket.copy(
                    sampleCount = bucket.sampleCount + 1, fuelRateLphSum = bucket.fuelRateLphSum + fuel, speedKmhSum = bucket.speedKmhSum + validSpeed,
                )),
            )
        }
        data[vehicleId] = next
        lastTick[vehicleId] = LastState(timestampMillis, validGear, validRpm)
    }

    fun snapshot(vehicleId: String): VehicleCalibrationData = data[vehicleId] ?: empty(vehicleId)

    fun reset(vehicleId: String) {
        data.remove(vehicleId); lastTick.remove(vehicleId)
    }

    fun resetAll() {
        data.clear(); lastTick.clear()
    }

    fun loadJson(vehicleId: String, raw: String?) {
        if (raw.isNullOrBlank()) return
        runCatching { json.decodeFromString(VehicleCalibrationData.serializer(), raw) }.getOrNull()?.let { data[vehicleId] = it.copy(vehicleId = vehicleId) }
    }

    fun toJson(vehicleId: String): String = json.encodeToString(VehicleCalibrationData.serializer(), snapshot(vehicleId))

    fun allJson(): List<Pair<String, String>> = data.map { (id, _) -> id to toJson(id) }

    /** Histogram percentile (0..1) over a 16-bin 500 RPM histogram. */
    private fun histogramPercentile(hist: List<Long>, fraction: Double): Double? {
        val total = hist.sum()
        if (total < 30) return null
        val target = total * fraction.coerceIn(0.0, 1.0)
        var acc = 0L
        for ((i, count) in hist.withIndex()) {
            acc += count
            if (acc >= target) {
                val binCenter = i * 500.0 + 250.0
                return binCenter.coerceAtLeast(500.0)
            }
        }
        return (hist.size - 1) * 500.0 + 250.0
    }

    /** Builds a calibration proposal for explicit user confirmation; never mutates the vehicle config. */
    fun proposal(vehicleId: String, vehicle: VehicleConfig): CalibrationProposal {
        val snapshot = snapshot(vehicleId)
        val gearCount = vehicle.gearCount ?: 0
        val inferred = snapshot.gears.mapNotNull { (_, stat) ->
            val mean = stat.meanRpmPerKmh
            if (mean != null && stat.sampleCount >= 8) stat.gear to mean else null
        }.toMap()
        val observedForCheck = (if (gearCount > 0) (1..gearCount) else inferred.keys).associateWith { g -> inferred[g] }.filterValues { it != null }.mapValues { it.value!! }
        val configured = if (vehicle.hasGearRatios && gearCount > 0) {
            (1..gearCount).mapNotNull { g -> vehicle.expectedRpmFor(100.0, g)?.let { g to it / 100.0 } }.toMap()
        } else emptyMap()
        var consistency = GearConfigConsistency.INSUFFICIENT_OBSERVATIONS
        val notesPt = ArrayList<String>()
        val notesEn = ArrayList<String>()
        if (configured.isEmpty()) {
            consistency = GearConfigConsistency.CONFIG_MISSING
            notesPt.add("O veículo não tem relações de caixa/final configuradas; as observações podem ser usadas para propor uma calibração.")
            notesEn.add("The vehicle has no gear/final drive ratios configured; observations can be used to propose a calibration.")
        } else if (observedForCheck.isEmpty()) {
            notesPt.add("Ainda não existem amostras suficientes em marcha para comparar com a configuração.")
            notesEn.add("Not enough driving samples yet to compare with the configuration.")
        } else {
            val errors = observedForCheck.mapNotNull { (g, obs) ->
                val cfg = configured[g] ?: return@mapNotNull null
                if (cfg <= 0.0) return@mapNotNull null
                abs(obs - cfg) / cfg
            }
            val meanError = errors.average()
            consistency = when {
                meanError <= 0.08 -> GearConfigConsistency.MATCH
                meanError <= 0.20 -> GearConfigConsistency.MINOR_DIFFERENCE
                else -> GearConfigConsistency.INCONSISTENT
            }
            if (consistency == GearConfigConsistency.INCONSISTENT) {
                notesPt.add("As rotações observadas por km/h diferem da configuração em ${(meanError * 100).roundToInt()}%: confirme pneus, relação final ou configuração do veículo.")
                notesEn.add("Observed RPM per km/h differs from configuration by ${(meanError * 100).roundToInt()}%: check tyres, final drive or vehicle configuration.")
            } else if (consistency == GearConfigConsistency.MINOR_DIFFERENCE) {
                notesPt.add("Pequena diferença (${(meanError * 100).roundToInt()}%) entre rotações observadas e configuradas; pode dever-se a pneus ou arredondamentos.")
                notesEn.add("Small difference (${(meanError * 100).roundToInt()}%) between observed and configured RPM; may be due to tyres or rounding.")
            }
        }
        // Suggested operating band from cruising histogram (10th..80th percentile), clamped conservatively.
        val range = vehicle.operatingRange()
        val maxRpm = vehicle.safeMaxRpm()
        val cruiseLow = histogramPercentile(snapshot.cruiseRpmHistogram, 0.10)
        val cruiseHigh = histogramPercentile(snapshot.cruiseRpmHistogram, 0.80)
        var suggestedMin = cruiseLow?.coerceIn(range.start.coerceAtLeast(vehicle.idleRpmSafe() + 400.0), maxRpm * 0.55)
        var suggestedMax = cruiseHigh?.coerceIn((suggestedMin ?: range.start) + 500.0, maxRpm * 0.78)
        if (suggestedMin != null && suggestedMax != null && suggestedMin >= suggestedMax) suggestedMax = (suggestedMin + 500.0).coerceAtMost(maxRpm * 0.80)
        if (suggestedMin == null || suggestedMax == null) {
            suggestedMin = null; suggestedMax = null
            notesPt.add("Ainda sem amostras de cruzeiro suficientes para propor uma banda de rotação.")
            notesEn.add("Not enough cruising samples yet to propose an RPM band.")
        }
        // Suggested gear ratios only when every configured gear has enough observations.
        var suggestedRatios: List<Double>? = null
        var suggestedFinal: Double? = null
        val wheels = vehicle.wheelRadiusMeters.coerceIn(0.2, 0.6)
        if (vehicle.isManual && gearCount in 2..12) {
            val allObserved = (1..gearCount).map { g -> snapshot.gears[g.toString()]?.takeIf { it.sampleCount >= 12 }?.inferredTotalRatio(wheels) }
            if (allObserved.all { it != null && it > 0.0 }) {
                val totals = allObserved.map { it!! }
                val finalDrive = (vehicle.finalDriveRatio ?: 4.0).coerceIn(1.0, 10.0)
                val ratios = totals.map { it / finalDrive }
                val monotonic = ratios.zipWithNext().all { (a, b) -> a > b }
                val plausible = ratios.all { it in 0.2..8.0 }
                if (monotonic && plausible) {
                    suggestedRatios = ratios
                    suggestedFinal = finalDrive
                    notesPt.add("Relações de caixa propostas a partir de ${snapshot.gears.values.sumOf { it.sampleCount }} amostras; aplicação requer confirmação.")
                    notesEn.add("Proposed gear ratios from ${snapshot.gears.values.sumOf { it.sampleCount }} samples; applying requires confirmation.")
                } else {
                    notesPt.add("As relações observadas não formam uma progressão decrescente plausível; não foi proposta alteração.")
                    notesEn.add("Observed ratios do not form a plausible descending progression; no change proposed.")
                }
            }
        } else if (!vehicle.isManual) {
            notesPt.add("Caixa não manual: a calibração de relações de caixa não é aplicada.")
            notesEn.add("Non-manual transmission: gear ratio calibration is not applied.")
        }
        val ready = snapshot.sampleCount >= 120 && snapshot.modelConfidence >= 0.15
        if (!ready) {
            notesPt.add("Calibração ainda em aprendizagem (${snapshot.sampleCount} amostras).")
            notesEn.add("Calibration still learning (${snapshot.sampleCount} samples).")
        }
        snapshot.idleRpmEstimate?.let { idle ->
            notesPt.add("Ralenti observado: ${idle.roundToInt()} rpm.")
            notesEn.add("Observed idle: ${idle.roundToInt()} rpm.")
        }
        return CalibrationProposal(
            vehicleId = vehicleId, ready = ready, confidence = snapshot.modelConfidence, consistency = consistency,
            inferredRpmPerKmh = inferred, configuredRpmPerKmh = configured,
            suggestedRpmMin = suggestedMin, suggestedRpmMax = suggestedMax,
            suggestedGearRatios = suggestedRatios, suggestedFinalDriveRatio = suggestedFinal,
            suggestedIdleRpm = snapshot.idleRpmEstimate?.let { (it / 10.0).roundToInt() * 10.0 },
            notesPt = notesPt, notesEn = notesEn,
        )
    }

    /**
     * Applies a proposal to a copy of the vehicle configuration, only when [userConfirmed] is true.
     * Never changes engine limits or safety-relevant maxima; updates recommended RPM band, gear
     * ratios (manual only) or idle RPM when present in the proposal.
     */
    fun applyToVehicle(vehicle: VehicleConfig, proposal: CalibrationProposal, userConfirmed: Boolean): VehicleConfig {
        if (!userConfirmed || !proposal.ready) return vehicle
        var updated = vehicle
        if (proposal.suggestedRpmMin != null && proposal.suggestedRpmMax != null) {
            updated = updated.copy(recommendedRpmMin = proposal.suggestedRpmMin, recommendedRpmMax = proposal.suggestedRpmMax)
        }
        val ratios = proposal.suggestedGearRatios
        val finalDrive = proposal.suggestedFinalDriveRatio
        if (vehicle.isManual && ratios != null && finalDrive != null && vehicle.transmissionType != TransmissionType.ELECTRIC) {
            updated = updated.copy(gearRatios = ratios, finalDriveRatio = finalDrive, gearCount = ratios.size)
        }
        val idle = proposal.suggestedIdleRpm
        if (idle != null && idle in 400.0..1_500.0 && idle < updated.maxRpm * 0.4) updated = updated.copy(idleRpm = idle)
        return updated.copy(userValidated = true)
    }

    /** Human-readable summary line values for UI. */
    fun summaryLines(vehicleId: String, vehicle: VehicleConfig): List<String> {
        val s = snapshot(vehicleId)
        val lines = ArrayList<String>()
        s.idleRpmEstimate?.let { lines.add("Ralenti observado: ${it.roundToInt()} rpm") }
        s.maxObservedRpm?.let { lines.add("Rotação máxima observada: ${it.roundToInt()} rpm") }
        s.overallFuelL100?.let { lines.add("Consumo médio observado: ${String.format(Locale.US, "%.1f", it)} L/100 km") }
        for (gear in 1..(vehicle.gearCount ?: 6)) {
            val stat = s.gears[gear.toString()] ?: continue
            val mean = stat.meanRpmPerKmh ?: continue
            val shift = stat.averageShiftUpRpm?.let { " · subida ≈ ${it.roundToInt()} rpm" } ?: ""
            lines.add("${gear}.ª: ${String.format(Locale.US, "%.1f", mean)} rpm/(km/h) em ${stat.sampleCount} amostras$shift")
        }
        return lines
    }
}
