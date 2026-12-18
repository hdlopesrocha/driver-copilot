package com.roadcopilot.gear

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.curve.CurveDirection

enum class RecommendationType { SHIFT_UP, SHIFT_DOWN, MAINTAIN, NO_RECOMMENDATION, AUTOMATIC_ADVICE, EV_ADVICE, GEAR_SUGGESTION, BICYCLE_GEAR }

enum class GearSource { UNKNOWN, OBD_EXTENSION, DRIVER_SELECTED, SIMULATION }

enum class DrivingSituation { STATIONARY, CRUISING, ACCELERATING, UPHILL, DOWNHILL, ENGINE_BRAKING, CURVE_APPROACH, INSIDE_CURVE }

data class UpcomingCurveInfo(
    val curveId: String?,
    val category: CurveCategory,
    val direction: CurveDirection? = null,
    val distanceToEntryMeters: Double,
    val minRadiusMeters: Double? = null,
    val surfacePaved: Boolean? = null,
    val insideCurve: Boolean = false,
    val confidence: Double = 0.8,
)

/** Road context for gear advice. Missing elevation stays null: gradients are never invented. */
data class RoadContext(
    val gradientPercent: Double? = null,
    val upcomingCurve: UpcomingCurveInfo? = null,
    val upcomingSteepDescent: Boolean = false,
    val upcomingSteepClimb: Boolean = false,
)

/** Live vehicle operating state. Values are real telemetry or simulation, never fabricated in production. */
data class VehicleOperatingState(
    val rpm: Double?,
    val speedKmh: Double?,
    val currentGear: Int? = null,
    val gearSource: GearSource = GearSource.UNKNOWN,
    val throttlePercent: Double? = null,
    val acceleratorPercent: Double? = null,
    val engineLoadPercent: Double? = null,
    val engineTorqueNm: Double? = null,
    val coolantTempC: Double? = null,
    val longitudinalAccelerationMps2: Double? = null,
    val rpmFromObd: Boolean = true,
    val speedSourceValid: Boolean = true,
    val telemetryFresh: Boolean = true,
    val fuelRateLph: Double? = null,
    val batterySocPercent: Double? = null,
    val motorPowerKw: Double? = null,
    val motorSpeedRpm: Double? = null,
    val timestampMillis: Long = 0L,
    val cargoLoadKg: Double? = null,
)

data class GearRecommendation(
    val recommendationId: String,
    val timestampMillis: Long,
    val currentGear: Int?,
    val suggestedGear: Int?,
    val currentRpm: Double?,
    val predictedRpm: Double?,
    val currentSpeedKmh: Double?,
    val engineLoadPercent: Double?,
    val type: RecommendationType,
    val confidence: Double,
    val reasonKey: String,
    val reasonPt: String,
    val reasonEn: String,
    val profileId: String,
    val associatedCurveId: String? = null,
    val situation: DrivingSituation,
    val voiceTextPt: String? = null,
    val voiceTextEn: String? = null,
    /** Bicycle recommendation details (front chainring/rear sprocket teeth, cadence and development). */
    val suggestedChainringTooth: Int? = null,
    val suggestedSprocketTooth: Int? = null,
    val cadenceRpm: Double? = null,
    val developmentMeters: Double? = null,
    val modelBased: Boolean = false,
)

/** Result of one evaluation after hysteresis/persistence/cooldown filtering. */
data class GearAdvisorResult(
    val recommendation: GearRecommendation?,
    val newRecommendation: Boolean,
    val shouldSpeak: Boolean,
    val voiceTextPt: String? = null,
    val voiceTextEn: String? = null,
    val voiceKey: String? = null,
)

/** Optional learned shift preference supplied by the intelligence layer. Always clamped to safe bounds by the advisor. */
data class LearnedGearHint(
    val preferredUpshiftRpm: Double?,
    val confidence: Double,
)
