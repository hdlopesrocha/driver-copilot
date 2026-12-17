package com.roadcopilot.intelligence

import kotlin.math.min

enum class ConfidenceLevel { HIGH, MEDIUM, LOW, UNKNOWN }

/** Inputs to the unified confidence engine. Null means "not available" and is treated conservatively. */
data class ConfidenceInputs(
    val geometryConfidence: Double? = null,
    val gpsAccuracyMeters: Double? = null,
    val gpsLost: Boolean = false,
    val matchStatus: String? = null,
    val telemetryFresh: Boolean? = null,
    val telemetrySimulated: Boolean = false,
    val weatherAgeSeconds: Double? = null,
    val weatherAvailable: Boolean = false,
    val learnedSamples: Int = 0,
    val calibrationSamples: Int = 0,
    val corridorAvailable: Boolean? = null,
    val elevationAvailable: Boolean? = null,
    val activeEnvironmentalHazards: Int = 0,
)

data class ConfidenceAssessment(
    val overall: Double,
    val level: ConfidenceLevel,
    val components: Map<String, Double>,
    val limitingFactorsPt: List<String>,
    val limitingFactorsEn: List<String>,
    val advisorySafeToPresent: Boolean,
) {
    fun component(name: String): Double? = components[name]
}

/**
 * Aggregates the reliability of every information source used by predictive features. Confidence is
 * about data certainty, not about risk; low confidence never hides a hazard, it changes wording and
 * suppresses optional advisory estimates.
 */
object ConfidenceEngine {
    fun assess(inputs: ConfidenceInputs): ConfidenceAssessment {
        val components = LinkedHashMap<String, Double>()
        fun clamp(v: Double) = v.coerceIn(0.0, 1.0)
        // Geometry / road data quality
        val corridorFactor = when (inputs.corridorAvailable) { true -> 1.0; false -> 0.55; null -> 0.6 }
        val elevationFactor = when (inputs.elevationAvailable) { true -> 1.0; false -> 0.75; null -> 0.8 }
        val geometry = clamp((inputs.geometryConfidence ?: 0.75) * (0.6 + 0.4 * corridorFactor) * (0.8 + 0.2 * elevationFactor))
        components["geometry"] = geometry
        // Position / GPS
        val position = when {
            inputs.gpsLost -> 0.2
            inputs.gpsAccuracyMeters == null -> 0.5
            else -> {
                val a = inputs.gpsAccuracyMeters
                when { a <= 8.0 -> 1.0; a <= 20.0 -> 0.75; a <= 50.0 -> 0.4; else -> 0.15 }
            }
        } * when (inputs.matchStatus?.uppercase()) { "OFF_ROUTE" -> 0.3; "DEGRADED" -> 0.75; else -> 1.0 }
        components["position"] = clamp(position)
        // Telemetry
        val telemetry = when (inputs.telemetryFresh) {
            true -> if (inputs.telemetrySimulated) 0.8 else 1.0
            false -> 0.35
            null -> 0.3
        }
        components["telemetry"] = telemetry
        // Weather / environment (age-dependent)
        val weather = when {
            !inputs.weatherAvailable || inputs.weatherAgeSeconds == null -> 0.25
            else -> {
                val hours = inputs.weatherAgeSeconds / 3600.0
                when { hours <= 1.0 -> 1.0; hours <= 3.0 -> 0.7; hours <= 6.0 -> 0.45; else -> 0.15 }
            }
        }
        components["weather"] = weather
        // Personal learning maturity
        val learned = when { inputs.learnedSamples >= 60 -> 1.0; inputs.learnedSamples >= 25 -> 0.75; inputs.learnedSamples >= 8 -> 0.45; inputs.learnedSamples > 0 -> 0.25; else -> 0.15 }
        components["driver_model"] = learned
        // Vehicle calibration maturity
        val calibration = when { inputs.calibrationSamples >= 60 -> 1.0; inputs.calibrationSamples >= 25 -> 0.7; inputs.calibrationSamples >= 8 -> 0.4; inputs.calibrationSamples > 0 -> 0.25; else -> 0.15 }
        components["vehicle_calibration"] = calibration

        val overall = clamp(
            0.28 * geometry + 0.20 * components.getValue("position") + 0.15 * telemetry + 0.15 * weather + 0.10 * learned + 0.12 * calibration,
        )
        val level = when {
            overall >= 0.72 -> ConfidenceLevel.HIGH
            overall >= 0.46 -> ConfidenceLevel.MEDIUM
            overall >= 0.2 -> ConfidenceLevel.LOW
            else -> ConfidenceLevel.UNKNOWN
        }
        val labels = mapOf(
            "geometry" to ("Dados da estrada" to "Road data"),
            "position" to ("Posição GPS" to "GPS position"),
            "telemetry" to ("Telemetria do veículo" to "Vehicle telemetry"),
            "weather" to ("Informação meteorológica" to "Weather information"),
            "driver_model" to ("Modelo de condução aprendido" to "Learned driving model"),
            "vehicle_calibration" to ("Calibração do veículo" to "Vehicle calibration"),
        )
        val limitingPt = ArrayList<String>()
        val limitingEn = ArrayList<String>()
        for ((key, value) in components) {
            if (value < 0.5) {
                labels[key]?.let { limitingPt.add(it.first); limitingEn.add(it.second) }
            }
        }
        return ConfidenceAssessment(
            overall = overall, level = level, components = components,
            limitingFactorsPt = limitingPt, limitingFactorsEn = limitingEn,
            advisorySafeToPresent = geometry >= 0.45 && components.getValue("position") >= 0.35 && overall >= 0.42,
        )
    }

    fun scale(value: Double, maxBoost: Double = 0.1, boost: Double = 0.0): Double = min(1.0, value + maxBoost * boost.coerceIn(0.0, 1.0))
}
