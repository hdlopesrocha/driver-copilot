package com.roadcopilot.intelligence

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.profile.DrivingAnalyticsSettings
import com.roadcopilot.profile.DrivingProfile
import com.roadcopilot.profile.ProfileType
import com.roadcopilot.vehicle.VehicleConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

@Serializable
data class DriverConditionStats(
    val distanceKm: Double = 0.0,
    val fuelLiters: Double = 0.0,
    val movingSeconds: Double = 0.0,
) {
    val consumptionL100: Double? get() = if (distanceKm >= 0.05 && fuelLiters > 0.0) fuelLiters / distanceKm * 100.0 else null
}

@Serializable
data class GearLearningStats(
    val samples: Long = 0,
    val shiftUpCount: Long = 0,
    val shiftUpRpmSum: Double = 0.0,
    val shiftDownCount: Long = 0,
    val shiftDownRpmSum: Double = 0.0,
    val shiftDownNewRpmSum: Double = 0.0,
    val shiftDownNewRpmCount: Long = 0,
) {
    val averageShiftUpRpm: Double? get() = if (shiftUpCount > 0) shiftUpRpmSum / shiftUpCount else null
    val averageShiftDownRpm: Double? get() = if (shiftDownCount > 0) shiftDownRpmSum / shiftDownCount else null
    val averageShiftDownNewRpm: Double? get() = if (shiftDownNewRpmCount > 0) shiftDownNewRpmSum / shiftDownNewRpmCount else null
}

@Serializable
data class CurveLearningStats(
    val count: Int = 0,
    val brakedBeforeCount: Int = 0,
    val lateBrakingCount: Int = 0,
    val entrySpeedSum: Double = 0.0,
    val entrySpeedSamples: Int = 0,
    val minSpeedSum: Double = 0.0,
    val minSpeedSamples: Int = 0,
    val exitSpeedSum: Double = 0.0,
    val exitSpeedSamples: Int = 0,
    val lateralMaxSum: Double = 0.0,
    val lateralSamples: Int = 0,
    val advisoryRatioSum: Double = 0.0,
    val advisoryRatioSamples: Int = 0,
) {
    val averageEntrySpeedKmh: Double? get() = if (entrySpeedSamples > 0) entrySpeedSum / entrySpeedSamples else null
    val averageMinSpeedKmh: Double? get() = if (minSpeedSamples > 0) minSpeedSum / minSpeedSamples else null
    val averageExitSpeedKmh: Double? get() = if (exitSpeedSamples > 0) exitSpeedSum / exitSpeedSamples else null
    val averageLateralMaxMps2: Double? get() = if (lateralSamples > 0) lateralMaxSum / lateralSamples else null
    val averageEntryRatioToAdvisory: Double? get() = if (advisoryRatioSamples > 0) advisoryRatioSum / advisoryRatioSamples else null
    val brakedBeforeFraction: Double? get() = if (count > 0) brakedBeforeCount.toDouble() / count else null
    val lateBrakingFraction: Double? get() = if (count > 0) lateBrakingCount.toDouble() / count else null
}

/**
 * Incrementally accumulated driver statistics for one vehicle/profile pair. All fields are additive
 * (so per-trip contributions can be combined or excluded), except RPM min/max which combine by
 * extremum. No cloud data is involved; the structure is serializable for local export and storage.
 */
@Serializable
data class DriverLearningData(
    val vehicleId: String = "",
    val profileId: String = "",
    val sampleCount: Long = 0,
    val movingSeconds: Double = 0.0,
    val distanceKm: Double = 0.0,
    val rpmSampleCount: Long = 0,
    val rpmSum: Double = 0.0,
    val rpmSqSum: Double = 0.0,
    val rpmMin: Double? = null,
    val rpmMax: Double? = null,
    val rpmHistogram: List<Long> = List(16) { 0L },
    val gearSamples: Map<String, Long> = emptyMap(),
    val gears: Map<String, GearLearningStats> = emptyMap(),
    val accelSampleCount: Long = 0,
    val accelSum: Double = 0.0,
    val accelMax: Double = 0.0,
    val harshAccelCount: Int = 0,
    val brakeSampleCount: Long = 0,
    val brakeSum: Double = 0.0,
    val brakeMax: Double = 0.0,
    val harshBrakeCount: Int = 0,
    val corneringSampleCount: Long = 0,
    val harshCorneringCount: Int = 0,
    val fuelSampleCount: Long = 0,
    val fuelLiters: Double = 0.0,
    val fuelDistanceKm: Double = 0.0,
    val fuelConditions: Map<String, DriverConditionStats> = emptyMap(),
    val curves: Map<String, CurveLearningStats> = emptyMap(),
    val tripsCount: Int = 0,
    val lastTripAtMillis: Long? = null,
    val lastUpdatedAtMillis: Long = 0L,
) {
    val averageRpm: Double? get() = if (rpmSampleCount > 0) rpmSum / rpmSampleCount else null
    val rpmStdDev: Double? get() = if (rpmSampleCount > 1) {
        val mean = rpmSum / rpmSampleCount
        val variance = (rpmSqSum / rpmSampleCount - mean * mean).coerceAtLeast(0.0)
        sqrt(variance)
    } else null
    val overallFuelL100: Double? get() = if (fuelDistanceKm >= 0.05 && fuelLiters > 0.0) fuelLiters / fuelDistanceKm * 100.0 else null
    val harshBrakingPer100Km: Double? get() = if (distanceKm >= 0.5) harshBrakeCount / distanceKm * 100.0 else null
    val harshAccelerationPer100Km: Double? get() = if (distanceKm >= 0.5) harshAccelCount / distanceKm * 100.0 else null
    val harshCorneringPer100Km: Double? get() = if (distanceKm >= 0.5) harshCorneringCount / distanceKm * 100.0 else null

    /** 0..1 smoothness indicator from harsh-event rates; null until enough distance was observed. */
    val smoothnessScore: Double? get() {
        if (distanceKm < 0.5) return null
        val brake = harshBrakingPer100Km ?: 0.0
        val accel = harshAccelerationPer100Km ?: 0.0
        val corner = harshCorneringPer100Km ?: 0.0
        val penalty = brake * 0.06 + accel * 0.05 + corner * 0.02
        return (1.0 - penalty).coerceIn(0.0, 1.0)
    }

    /** Maturity of the learned model (0..1), based on samples and completed trips. */
    val modelConfidence: Double get() {
        val samplePart = (sampleCount / 1_200.0).coerceAtMost(0.7)
        val tripPart = (tripsCount.coerceAtMost(5)) * 0.06
        return (samplePart + tripPart).coerceIn(0.0, 0.9)
    }

    fun shiftUpAverage(gear: Int): Double? = gears[gear.toString()]?.averageShiftUpRpm
    fun shiftDownAverage(gear: Int): Double? = gears[gear.toString()]?.averageShiftDownRpm
    fun curveStats(category: CurveCategory): CurveLearningStats? = curves[category.name]
}

/** One driving sample fed into the learner. Missing fields stay null and are never invented. */
data class DriverTick(
    val timestampMillis: Long,
    val speedKmh: Double,
    val rpm: Double? = null,
    val gear: Int? = null,
    val engineLoadPercent: Double? = null,
    val throttlePercent: Double? = null,
    val longitudinalAccelMps2: Double? = null,
    val lateralAccelMps2: Double? = null,
    val fuelRateLph: Double? = null,
    val gradientPercent: Double? = null,
    val roadClass: String? = null,
    val speedLimitKmh: Double? = null,
)

data class CurveApproachSample(
    val curveId: String,
    val category: CurveCategory,
    val entrySpeedKmh: Double? = null,
    val minSpeedKmh: Double? = null,
    val exitSpeedKmh: Double? = null,
    val maxLateralAccelMps2: Double? = null,
    val brakedBeforeEntry: Boolean = false,
    /** Conservative advisory upper bound from the curve radius (never a legal limit). */
    val advisoryUpperBoundKmh: Double? = null,
    val timestampMillis: Long = 0L,
)

/**
 * Adaptive, advisory-only output derived from learned behaviour. Safety limits are enforced here:
 * look-ahead can only be extended (never shortened), gear suggestions are clamped to the vehicle's
 * safe operating band and fuel estimates are only returned when enough data exists.
 */
data class AdaptiveDrivingAdvice(
    val vehicleId: String,
    val profileId: String,
    val modelConfidence: Double,
    val ready: Boolean,
    val lookAheadLeadFactor: Double,
    val preferredShiftUpRpm: Double?,
    val fuelEstimateL100: Double?,
    val fuelEstimatesByCondition: Map<String, Double>,
    val averageCurveEntryRatioToAdvisory: Double?,
    val averageBrakedBeforeCurveFraction: Double?,
    val harshBrakingPer100Km: Double?,
    val smoothnessScore: Double?,
    val notesPt: List<String>,
    val notesEn: List<String>,
    val safetyClampsAppliedPt: List<String>,
    val safetyClampsAppliedEn: List<String>,
)

/**
 * Personalized Driving Behaviour Learning. Locally accumulates per-vehicle/profile statistics:
 * RPM usage, gear and shift patterns, acceleration/braking smoothness, fuel by condition
 * (uphill/downhill/road type) and curve approach style. Supports export and complete resets.
 * The data never leaves the device. Safety announcements and legal limits are never weakened by
 * learned preferences.
 */
class DriverBehaviourLearning {
    private data class TripContext(val tripId: String, val vehicleId: String, val profileId: String)
    private data class PreviousTick(val timestampMillis: Long, val speedKmh: Double, val gear: Int?, val rpm: Double?)
    private class LiveTrip(val vehicleId: String, val profileId: String, var data: DriverLearningData)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val base = HashMap<String, DriverLearningData>()
    private val liveTrips = LinkedHashMap<String, LiveTrip>()
    private val previousTicks = HashMap<String, PreviousTick>()
    private val curveApproaches = HashMap<String, MutableList<CurveApproachSample>>()

    private fun key(vehicleId: String, profileId: String): String = "$vehicleId|$profileId"
    private fun pairOf(k: String): Pair<String, String> = k.substringBefore("|") to k.substringAfter("|")

    // ------------------------------------------------------------------ base management

    fun rebuildFromContributions(contributions: List<DriverLearningData>) {
        base.clear()
        for (c in contributions) {
            if (c.vehicleId.isEmpty() || c.profileId.isEmpty()) continue
            val k = key(c.vehicleId, c.profileId)
            base[k] = combine(base[k] ?: DriverLearningData(vehicleId = c.vehicleId, profileId = c.profileId), c)
        }
    }

    fun loadBase(rows: List<DriverLearningData>) {
        base.clear()
        for (row in rows) if (row.vehicleId.isNotEmpty() && row.profileId.isNotEmpty()) base[key(row.vehicleId, row.profileId)] = row
    }

    fun baseData(): List<DriverLearningData> = base.values.toList()

    /** Combined persisted + live statistics for a vehicle/profile pair. */
    fun statsFor(vehicleId: String, profileId: String): DriverLearningData {
        var result = base[key(vehicleId, profileId)] ?: DriverLearningData(vehicleId = vehicleId, profileId = profileId)
        for ((_, live) in liveTrips) {
            if (live.vehicleId == vehicleId && live.profileId == profileId) result = combine(result, live.data)
        }
        return result
    }

    fun liveTripIds(): Set<String> = liveTrips.keys.toSet()

    fun hasActiveTrip(tripId: String): Boolean = tripId in liveTrips

    // ------------------------------------------------------------------ live trip accumulation

    fun beginTrip(tripId: String, vehicleId: String, profileId: String) {
        if (tripId in liveTrips) return
        liveTrips[tripId] = LiveTrip(vehicleId, profileId, DriverLearningData(vehicleId = vehicleId, profileId = profileId))
    }

    /** Observes one sample for [tripId]. Returns the updated live data (or null when the trip is unknown). */
    fun observeTick(tripId: String, tick: DriverTick, analytics: DrivingAnalyticsSettings): DriverLearningData? {
        val live = liveTrips[tripId] ?: return null
        val ts = tick.timestampMillis
        val prev = previousTicks[tripId]
        val dtRaw = if (prev != null && ts > prev.timestampMillis) (ts - prev.timestampMillis) / 1000.0 else 0.0
        val dt = dtRaw.coerceIn(0.0, 5.0)
        val speed = tick.speedKmh.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val moving = speed > 3.0 && dt > 0.0
        var d = live.data
        if (dt > 0.0) {
            d = d.copy(
                sampleCount = d.sampleCount + 1,
                movingSeconds = d.movingSeconds + if (moving) dt else 0.0,
                distanceKm = d.distanceKm + (if (moving) speed * dt / 3600.0 else 0.0),
                lastUpdatedAtMillis = max(d.lastUpdatedAtMillis, ts),
            )
        }
        val rpm = tick.rpm?.takeIf { it.isFinite() && it in 200.0..12_000.0 }
        if (rpm != null) {
            val bin = (rpm / 500.0).toInt().coerceIn(0, 15)
            val hist = d.rpmHistogram.toMutableList()
            while (hist.size < 16) hist.add(0L)
            hist[bin] = hist[bin] + 1
            d = d.copy(
                rpmSampleCount = d.rpmSampleCount + 1, rpmSum = d.rpmSum + rpm, rpmSqSum = d.rpmSqSum + rpm * rpm,
                rpmMin = d.rpmMin?.let { min(it, rpm) } ?: rpm, rpmMax = d.rpmMax?.let { max(it, rpm) } ?: rpm,
                rpmHistogram = hist,
            )
        }
        val gear = tick.gear?.takeIf { it in 0..12 }
        if (gear != null && dt > 0.0) {
            d = d.copy(gearSamples = d.gearSamples + (gear.toString() to ((d.gearSamples[gear.toString()] ?: 0L) + 1L)))
        }
        if (prev != null && prev.gear != null && gear != null && prev.gear >= 1 && gear >= 1 && prev.gear != gear && prev.rpm != null && prev.rpm.isFinite()) {
            val fromKey = prev.gear.toString()
            val stat = d.gears[fromKey] ?: GearLearningStats()
            d = if (gear > prev.gear) {
                d.copy(gears = d.gears + (fromKey to stat.copy(shiftUpCount = stat.shiftUpCount + 1, shiftUpRpmSum = stat.shiftUpRpmSum + prev.rpm)))
            } else if (prev.gear > 0) {
                val newRpm = rpm
                d.copy(
                    gears = d.gears + (fromKey to stat.copy(
                        shiftDownCount = stat.shiftDownCount + 1, shiftDownRpmSum = stat.shiftDownRpmSum + prev.rpm,
                        shiftDownNewRpmSum = stat.shiftDownNewRpmSum + (newRpm ?: 0.0),
                        shiftDownNewRpmCount = stat.shiftDownNewRpmCount + (if (newRpm != null) 1L else 0L),
                    )),
                )
            } else d
        }
        // Longitudinal acceleration: prefer measured value, otherwise derive from speed delta.
        val aLong = tick.longitudinalAccelMps2?.takeIf { it.isFinite() }
            ?: if (prev != null && dt > 0.0) ((speed - prev.speedKmh) / 3.6) / dt else null
        if (aLong != null && moving) {
            d = if (aLong >= 0.3) {
                d.copy(
                    accelSampleCount = d.accelSampleCount + 1, accelSum = d.accelSum + aLong, accelMax = max(d.accelMax, aLong),
                    harshAccelCount = d.harshAccelCount + if (aLong >= analytics.harshAccelerationThresholdMps2) 1 else 0,
                )
            } else if (aLong <= -0.3) {
                val decel = abs(aLong)
                d.copy(
                    brakeSampleCount = d.brakeSampleCount + 1, brakeSum = d.brakeSum + decel, brakeMax = max(d.brakeMax, decel),
                    harshBrakeCount = d.harshBrakeCount + if (decel >= analytics.harshBrakingThresholdMps2) 1 else 0,
                )
            } else d
        }
        val aLat = tick.lateralAccelMps2?.takeIf { it.isFinite() }
        if (aLat != null && moving && abs(aLat) >= 0.5) {
            d = d.copy(
                corneringSampleCount = d.corneringSampleCount + 1,
                harshCorneringCount = d.harshCorneringCount + if (abs(aLat) >= analytics.corneringLateralThresholdMps2) 1 else 0,
            )
        }
        // Fuel by condition.
        val fuelRate = tick.fuelRateLph?.takeIf { it.isFinite() && it >= 0.0 }
        if (fuelRate != null && moving) {
            val liters = fuelRate * dt / 3600.0
            val km = speed * dt / 3600.0
            if (km > 0.0) {
                val conditions = conditionKeys(tick.gradientPercent, tick.roadClass)
                var condMap = d.fuelConditions
                for (c in conditions) {
                    val prevStat = condMap[c] ?: DriverConditionStats()
                    condMap = condMap + (c to DriverConditionStats(
                        distanceKm = prevStat.distanceKm + km, fuelLiters = prevStat.fuelLiters + liters,
                        movingSeconds = prevStat.movingSeconds + dt,
                    ))
                }
                d = d.copy(
                    fuelSampleCount = d.fuelSampleCount + 1, fuelLiters = d.fuelLiters + liters, fuelDistanceKm = d.fuelDistanceKm + km,
                    fuelConditions = condMap,
                )
            }
        }
        live.data = d
        previousTicks[tripId] = PreviousTick(ts, speed, gear, rpm)
        return d
    }

    private fun conditionKeys(gradientPercent: Double?, roadClass: String?): Set<String> {
        val keys = LinkedHashSet<String>()
        if (gradientPercent != null && gradientPercent.isFinite()) {
            keys.add(
                when {
                    gradientPercent >= 6.0 -> "STEEP_CLIMB"
                    gradientPercent >= 3.0 -> "UPHILL"
                    gradientPercent <= -6.0 -> "STEEP_DESCENT"
                    gradientPercent <= -3.0 -> "DOWNHILL"
                    else -> "FLAT"
                },
            )
        }
        if (roadClass != null) {
            when (roadClass.lowercase(Locale.ROOT)) {
                "motorway", "trunk", "motorway_link", "trunk_link" -> keys.add("HIGHWAY")
                "primary", "secondary", "tertiary", "primary_link", "secondary_link", "tertiary_link" -> keys.add("RURAL_ROAD")
                "residential", "living_street", "service", "unclassified", "track", "road" -> keys.add("URBAN")
            }
        }
        return keys
    }

    /** Records a completed curve negotiation for the active trip (no-op when the trip is not active). */
    fun recordCurveApproach(tripId: String, sample: CurveApproachSample): Boolean {
        val live = liveTrips[tripId] ?: return false
        val stat = live.data.curves[sample.category.name] ?: CurveLearningStats()
        val advisory = sample.advisoryUpperBoundKmh?.takeIf { it.isFinite() && it > 5.0 }
        val entry = sample.entrySpeedKmh?.takeIf { it.isFinite() && it > 0.0 }
        val ratio = if (advisory != null && entry != null) entry / advisory else null
        val updated = stat.copy(
            count = stat.count + 1,
            brakedBeforeCount = stat.brakedBeforeCount + if (sample.brakedBeforeEntry) 1 else 0,
            lateBrakingCount = stat.lateBrakingCount + if (ratio != null && ratio > 1.15) 1 else 0,
            entrySpeedSum = stat.entrySpeedSum + (entry ?: 0.0), entrySpeedSamples = stat.entrySpeedSamples + if (entry != null) 1 else 0,
            minSpeedSum = stat.minSpeedSum + (sample.minSpeedKmh?.takeIf { it.isFinite() } ?: 0.0),
            minSpeedSamples = stat.minSpeedSamples + if (sample.minSpeedKmh != null && sample.minSpeedKmh.isFinite()) 1 else 0,
            exitSpeedSum = stat.exitSpeedSum + (sample.exitSpeedKmh?.takeIf { it.isFinite() } ?: 0.0),
            exitSpeedSamples = stat.exitSpeedSamples + if (sample.exitSpeedKmh != null && sample.exitSpeedKmh.isFinite()) 1 else 0,
            lateralMaxSum = stat.lateralMaxSum + (sample.maxLateralAccelMps2?.takeIf { it.isFinite() }?.let { abs(it) } ?: 0.0),
            lateralSamples = stat.lateralSamples + if (sample.maxLateralAccelMps2 != null && sample.maxLateralAccelMps2.isFinite()) 1 else 0,
            advisoryRatioSum = stat.advisoryRatioSum + (ratio ?: 0.0), advisoryRatioSamples = stat.advisoryRatioSamples + if (ratio != null) 1 else 0,
        )
        live.data = live.data.copy(curves = live.data.curves + (sample.category.name to updated))
        curveApproaches.getOrPut(tripId) { mutableListOf() }.add(sample)
        return true
    }

    /**
     * Finishes [tripId] and commits its live delta into the persisted base state. Returns the
     * finalized per-trip contribution (with tripsCount = 1) for local persistence, or null when
     * the trip was unknown. The caller decides whether to persist it (e.g. excluded trips).
     */
    fun finishTrip(tripId: String, atMillis: Long): DriverLearningData? {
        val live = liveTrips.remove(tripId) ?: return null
        previousTicks.remove(tripId)
        curveApproaches.remove(tripId)
        val contribution = live.data.copy(tripsCount = 1, lastTripAtMillis = atMillis, lastUpdatedAtMillis = max(live.data.lastUpdatedAtMillis, atMillis))
        val k = key(live.vehicleId, live.profileId)
        val merged = combine(base[k] ?: DriverLearningData(vehicleId = live.vehicleId, profileId = live.profileId), contribution)
        base[k] = merged
        return contribution
    }

    /** Discards a live trip without committing any contribution. */
    fun discardTrip(tripId: String) {
        liveTrips.remove(tripId)
        previousTicks.remove(tripId)
        curveApproaches.remove(tripId)
    }

    // ------------------------------------------------------------------ resets / export

    fun resetVehicle(vehicleId: String) {
        base.keys.filter { pairOf(it).first == vehicleId }.forEach { base.remove(it) }
        liveTrips.entries.filter { it.value.vehicleId == vehicleId }.forEach { liveTrips.remove(it.key) }
    }

    fun resetDriver(profileId: String) {
        base.keys.filter { pairOf(it).second == profileId }.forEach { base.remove(it) }
        liveTrips.entries.filter { it.value.profileId == profileId }.forEach { liveTrips.remove(it.key) }
    }

    fun resetAll() {
        base.clear(); liveTrips.clear(); previousTicks.clear(); curveApproaches.clear()
    }

    fun exportJson(vehicleId: String? = null, profileId: String? = null): String {
        val rows = base.values.filter { (vehicleId == null || it.vehicleId == vehicleId) && (profileId == null || it.profileId == profileId) }
            .map { stat ->
                var combined = stat
                for ((_, live) in liveTrips) {
                    if (live.vehicleId == stat.vehicleId && live.profileId == stat.profileId) combined = combine(combined, live.data)
                }
                combined
            }
        return json.encodeToString(kotlinx.serialization.builtins.ListSerializer(DriverLearningData.serializer()), rows)
    }

    fun importJson(text: String): Int {
        val rows = json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(DriverLearningData.serializer()), text)
        for (row in rows) {
            if (row.vehicleId.isEmpty() || row.profileId.isEmpty()) continue
            base[key(row.vehicleId, row.profileId)] = row
        }
        return rows.size
    }

    // ------------------------------------------------------------------ adaptive advice

    /**
     * Produces safety-clamped adaptive advice. Look-ahead can only be extended (factor >= 1.0),
     * shift RPM suggestions stay inside the safe operating band, and no legal limit or mandatory
     * safety announcement is ever modified.
     */
    fun advice(
        vehicleId: String, profileId: String, profile: DrivingProfile, vehicle: VehicleConfig,
        conditions: List<String> = emptyList(),
    ): AdaptiveDrivingAdvice {
        val data = statsFor(vehicleId, profileId)
        val confidence = data.modelConfidence
        val ready = data.sampleCount >= 60 && data.modelConfidence >= 0.1
        val clampsPt = ArrayList<String>()
        val clampsEn = ArrayList<String>()
        var lookAhead = 1.0
        if (ready) {
            val curves = data.curves.values
            val totalCurves = curves.sumOf { it.count }
            val lateBraking = curves.sumOf { it.lateBrakingCount }
            val lateRate = if (totalCurves >= 4) lateBraking.toDouble() / totalCurves else 0.0
            val harshBrakeRate = (data.harshBrakingPer100Km ?: 0.0).coerceAtMost(12.0)
            val extension = 0.16 * lateRate.coerceIn(0.0, 1.0) + 0.09 * (harshBrakeRate / 12.0)
            // Conservative/dynamic profiles already have their own lead factors; adaptive look-ahead only adds margin.
            lookAhead = (1.0 + extension).coerceIn(1.0, 1.25)
        }
        if (lookAhead < 1.0) { lookAhead = 1.0; clampsPt.add("antecipação nunca inferior ao perfil"); clampsEn.add("look-ahead never shorter than profile") }

        val range = vehicle.operatingRange()
        val maxRpm = vehicle.safeMaxRpm()
        val observedShiftUps = data.gears.values.mapNotNull { it.averageShiftUpRpm }.takeIf { it.isNotEmpty() }
        val rawShift = observedShiftUps?.average()
        val preferredShift = rawShift?.let { rpm ->
            val lowLimit = (range.start + 250.0).coerceAtMost(maxRpm * 0.6)
            val highLimit = (maxRpm * 0.78).coerceAtLeast(lowLimit + 200.0)
            val clamped = rpm.coerceIn(lowLimit, highLimit)
            if (abs(clamped - rpm) > 1.0) {
                clampsPt.add("rotação de mudança limitada à banda segura do motor")
                clampsEn.add("shift RPM clamped to the engine's safe band")
            }
            clamped
        }

        val estimateByCondition = data.fuelConditions.mapNotNull { (k, stat) ->
            val l100 = stat.consumptionL100
            if (l100 != null && stat.distanceKm >= 0.2 && l100 in 1.0..80.0) k to l100 else null
        }.toMap()
        val requested = conditions.filter { it in estimateByCondition }
        val conditionEstimate = if (requested.isNotEmpty()) {
            val dist = requested.sumOf { data.fuelConditions[it]?.distanceKm ?: 0.0 }
            val liters = requested.sumOf { data.fuelConditions[it]?.fuelLiters ?: 0.0 }
            if (dist >= 0.2) liters / dist * 100.0 else null
        } else null
        val fuelEstimate = conditionEstimate ?: data.overallFuelL100?.takeIf { data.fuelDistanceKm >= 0.3 && it in 1.0..80.0 }

        val curveRatios = data.curves.values.mapNotNull { s -> s.averageEntryRatioToAdvisory?.let { it to s.advisoryRatioSamples } }
        val weightedRatio = if (curveRatios.isNotEmpty()) {
            curveRatios.sumOf { it.first * it.second } / curveRatios.sumOf { it.second }
        } else null
        val brakedFraction = data.curves.values.filter { it.count > 0 }.let { list ->
            if (list.isEmpty()) null else list.sumOf { it.brakedBeforeCount }.toDouble() / list.sumOf { it.count }
        }

        val notesPt = ArrayList<String>()
        val notesEn = ArrayList<String>()
        if (!ready) {
            notesPt.add("Ainda sem dados suficientes para personalizar sugestões (${data.sampleCount} amostras).")
            notesEn.add("Not enough data to personalise suggestions yet (${data.sampleCount} samples).")
        } else {
            data.smoothnessScore?.let {
                notesPt.add("Suavidade estimada: ${(it * 100).toInt()}%.")
                notesEn.add("Estimated smoothness: ${(it * 100).toInt()}%.")
            }
            data.harshBrakingPer100Km?.let {
                notesPt.add("Travagens fortes: ${String.format(Locale.US, "%.1f", it)}/100 km.")
                notesEn.add("Harsh braking: ${String.format(Locale.US, "%.1f", it)}/100 km.")
            }
            lookAhead.takeIf { it > 1.01 }?.let {
                notesPt.add("Antecipação de curvas alargada em ${((it - 1.0) * 100).toInt()}% com base nas suas aproximações.")
                notesEn.add("Curve look-ahead extended by ${((it - 1.0) * 100).toInt()}% based on your approaches.")
            }
            fuelEstimate?.let {
                notesPt.add("Estimativa de consumo aprendida neste contexto: ${String.format(Locale.US, "%.1f", it)} L/100 km (estimativa).")
                notesEn.add("Learned consumption estimate in this context: ${String.format(Locale.US, "%.1f", it)} L/100 km (estimate).")
            }
            if (brakedFraction != null && brakedFraction < 0.5 && data.curves.values.sumOf { it.count } >= 4) {
                notesPt.add("Em várias curvas não abrandou antes da entrada; mantenha margem adicional.")
                notesEn.add("On several curves you did not slow before entry; keep extra margin.")
            }
        }
        if (profile.profileType == ProfileType.DEFENSIVE) {
            notesPt.add("Perfil defensivo: prioridade de segurança mantida sobre qualquer adaptação.")
            notesEn.add("Defensive profile: safety priority kept over any adaptation.")
        }
        return AdaptiveDrivingAdvice(
            vehicleId = vehicleId, profileId = profileId, modelConfidence = confidence, ready = ready, lookAheadLeadFactor = lookAhead,
            preferredShiftUpRpm = preferredShift, fuelEstimateL100 = fuelEstimate, fuelEstimatesByCondition = estimateByCondition,
            averageCurveEntryRatioToAdvisory = weightedRatio, averageBrakedBeforeCurveFraction = brakedFraction,
            harshBrakingPer100Km = data.harshBrakingPer100Km, smoothnessScore = data.smoothnessScore,
            notesPt = notesPt, notesEn = notesEn, safetyClampsAppliedPt = clampsPt, safetyClampsAppliedEn = clampsEn,
        )
    }

    companion object {
        /** Combines two additive learning datasets for the same vehicle/profile pair. */
        fun combine(a: DriverLearningData, b: DriverLearningData): DriverLearningData {
            fun <T> combineMaps(ma: Map<String, T>, mb: Map<String, T>, add: (T, T) -> T): Map<String, T> {
                val out = LinkedHashMap(ma)
                for ((k, v) in mb) out[k] = if (out.containsKey(k)) add(out.getValue(k), v) else v
                return out
            }
            val histSize = max(a.rpmHistogram.size, b.rpmHistogram.size).coerceAtLeast(16)
            val hist = List(histSize) { i -> (a.rpmHistogram.getOrNull(i) ?: 0L) + (b.rpmHistogram.getOrNull(i) ?: 0L) }
            return DriverLearningData(
                vehicleId = a.vehicleId.ifEmpty { b.vehicleId }, profileId = a.profileId.ifEmpty { b.profileId },
                sampleCount = a.sampleCount + b.sampleCount, movingSeconds = a.movingSeconds + b.movingSeconds,
                distanceKm = a.distanceKm + b.distanceKm, rpmSampleCount = a.rpmSampleCount + b.rpmSampleCount,
                rpmSum = a.rpmSum + b.rpmSum, rpmSqSum = a.rpmSqSum + b.rpmSqSum,
                rpmMin = listOfNotNull(a.rpmMin, b.rpmMin).minOrNull(), rpmMax = listOfNotNull(a.rpmMax, b.rpmMax).maxOrNull(),
                rpmHistogram = hist,
                gearSamples = combineMaps(a.gearSamples, b.gearSamples) { x, y -> x + y },
                gears = combineMaps(a.gears, b.gears) { x, y ->
                    GearLearningStats(
                        samples = x.samples + y.samples, shiftUpCount = x.shiftUpCount + y.shiftUpCount, shiftUpRpmSum = x.shiftUpRpmSum + y.shiftUpRpmSum,
                        shiftDownCount = x.shiftDownCount + y.shiftDownCount, shiftDownRpmSum = x.shiftDownRpmSum + y.shiftDownRpmSum,
                        shiftDownNewRpmSum = x.shiftDownNewRpmSum + y.shiftDownNewRpmSum, shiftDownNewRpmCount = x.shiftDownNewRpmCount + y.shiftDownNewRpmCount,
                    )
                },
                accelSampleCount = a.accelSampleCount + b.accelSampleCount, accelSum = a.accelSum + b.accelSum,
                accelMax = max(a.accelMax, b.accelMax), harshAccelCount = a.harshAccelCount + b.harshAccelCount,
                brakeSampleCount = a.brakeSampleCount + b.brakeSampleCount, brakeSum = a.brakeSum + b.brakeSum,
                brakeMax = max(a.brakeMax, b.brakeMax), harshBrakeCount = a.harshBrakeCount + b.harshBrakeCount,
                corneringSampleCount = a.corneringSampleCount + b.corneringSampleCount, harshCorneringCount = a.harshCorneringCount + b.harshCorneringCount,
                fuelSampleCount = a.fuelSampleCount + b.fuelSampleCount, fuelLiters = a.fuelLiters + b.fuelLiters,
                fuelDistanceKm = a.fuelDistanceKm + b.fuelDistanceKm,
                fuelConditions = combineMaps(a.fuelConditions, b.fuelConditions) { x, y ->
                    DriverConditionStats(x.distanceKm + y.distanceKm, x.fuelLiters + y.fuelLiters, x.movingSeconds + y.movingSeconds)
                },
                curves = combineMaps(a.curves, b.curves) { x, y ->
                    CurveLearningStats(
                        count = x.count + y.count, brakedBeforeCount = x.brakedBeforeCount + y.brakedBeforeCount,
                        lateBrakingCount = x.lateBrakingCount + y.lateBrakingCount,
                        entrySpeedSum = x.entrySpeedSum + y.entrySpeedSum, entrySpeedSamples = x.entrySpeedSamples + y.entrySpeedSamples,
                        minSpeedSum = x.minSpeedSum + y.minSpeedSum, minSpeedSamples = x.minSpeedSamples + y.minSpeedSamples,
                        exitSpeedSum = x.exitSpeedSum + y.exitSpeedSum, exitSpeedSamples = x.exitSpeedSamples + y.exitSpeedSamples,
                        lateralMaxSum = x.lateralMaxSum + y.lateralMaxSum, lateralSamples = x.lateralSamples + y.lateralSamples,
                        advisoryRatioSum = x.advisoryRatioSum + y.advisoryRatioSum, advisoryRatioSamples = x.advisoryRatioSamples + y.advisoryRatioSamples,
                    )
                },
                tripsCount = a.tripsCount + b.tripsCount,
                lastTripAtMillis = listOfNotNull(a.lastTripAtMillis, b.lastTripAtMillis).maxOrNull(),
                lastUpdatedAtMillis = max(a.lastUpdatedAtMillis, b.lastUpdatedAtMillis),
            )
        }
    }
}
