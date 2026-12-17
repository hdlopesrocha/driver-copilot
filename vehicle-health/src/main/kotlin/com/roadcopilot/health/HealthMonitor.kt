package com.roadcopilot.health

import com.roadcopilot.vehicle.ParameterId
import com.roadcopilot.vehicle.TelemetrySample
import com.roadcopilot.vehicle.TelemetrySource
import com.roadcopilot.vehicle.TelemetryStatus
import com.roadcopilot.vehicle.UnitConverter
import kotlin.math.abs

enum class AlertSeverity { INFO, WARNING, CRITICAL }

data class HealthThresholds(
    val coolantWarningC: Double = 105.0,
    val coolantCriticalC: Double = 115.0,
    val oilWarningC: Double = 130.0,
    val oilCriticalC: Double = 145.0,
    val voltageLowWarningV: Double = 12.0,
    val voltageLowCriticalV: Double = 11.2,
    val voltageHighWarningV: Double = 15.0,
    val stftAbsWarningPercent: Double = 30.0,
    val ltftAbsWarningPercent: Double = 25.0,
    val highLoadWarningPercent: Double = 92.0,
    val sustainedSamples: Int = 3,
    val clearHysteresisFraction: Double = 0.03,
)

data class HealthAlertDraft(
    val type: String,
    val severity: AlertSeverity,
    val parameterId: ParameterId?,
    val titlePt: String,
    val titleEn: String,
    val messagePt: String,
    val messageEn: String,
    val value: Double?,
    val unit: String?,
    val timestampMillis: Long,
    val vehicleId: String,
)

/**
 * Conservative generic health monitor. Alerts are raised only after sustained abnormal readings,
 * with hysteresis to clear, and always use non-definitive wording ("elevada", "baixa") that points
 * to checks rather than declaring a failed component. Vehicle-specific thresholds can be supplied
 * through the thresholds object.
 */
class HealthMonitor(private val thresholds: HealthThresholds = HealthThresholds()) {
    private val streak = HashMap<String, Int>()
    private val active = HashSet<String>()

    private data class Condition(
        val key: String, val parameter: ParameterId, val value: Double, val limit: Double, val criticalLimit: Double?,
        val isUpper: Boolean, val type: String, val titlePt: String, val titleEn: String,
        val messagePt: (Double) -> String, val messageEn: (Double) -> String, val unit: String,
    )

    fun reset() {
        streak.clear(); active.clear()
    }

    fun evaluate(samples: Map<ParameterId, TelemetrySample>, vehicleId: String, timestampMillis: Long): List<HealthAlertDraft> {
        val alerts = ArrayList<HealthAlertDraft>()
        val conditions = listOfNotNull(
            availableValue(samples, ParameterId.COOLANT_TEMPERATURE)?.takeIf { it >= thresholds.coolantWarningC }?.let { v ->
                Condition("coolant", ParameterId.COOLANT_TEMPERATURE, v, thresholds.coolantWarningC, thresholds.coolantCriticalC, true, "COOLANT_HIGH",
                    "Temperatura do líquido de refrigeração elevada", "Coolant temperature high",
                    { "Temperatura do líquido de refrigeração elevada (${v.toInt()} °C). Verifique o nível do líquido e o sistema de arrefecimento." },
                    { "Coolant temperature is high (${v.toInt()} °C). Check the coolant level and cooling system." }, "°C")
            },
            availableValue(samples, ParameterId.ENGINE_OIL_TEMPERATURE)?.takeIf { it >= thresholds.oilWarningC }?.let { v ->
                Condition("oil", ParameterId.ENGINE_OIL_TEMPERATURE, v, thresholds.oilWarningC, thresholds.oilCriticalC, true, "OIL_TEMP_HIGH",
                    "Temperatura do óleo do motor elevada", "Engine oil temperature high",
                    { "Temperatura do óleo do motor elevada (${v.toInt()} °C). Reduza a carga do motor quando for seguro e verifique o óleo." },
                    { "Engine oil temperature is high (${v.toInt()} °C). Reduce engine load when safe and check the oil." }, "°C")
            },
            availableValue(samples, ParameterId.CONTROL_MODULE_VOLTAGE)?.let { v ->
                if (v < thresholds.voltageLowWarningV) {
                    Condition("voltage_low", ParameterId.CONTROL_MODULE_VOLTAGE, v, thresholds.voltageLowWarningV, thresholds.voltageLowCriticalV, false, "BATTERY_VOLTAGE_LOW",
                        "Tensão do sistema baixa", "System voltage low",
                        { "Tensão do sistema baixa (${UnitConverter.format(v, 1)} V). Verifique a bateria e o carregamento." },
                        { "System voltage is low (${UnitConverter.format(v, 1)} V). Check the battery and charging system." }, "V")
                } else if (v > thresholds.voltageHighWarningV) {
                    Condition("voltage_high", ParameterId.CONTROL_MODULE_VOLTAGE, v, thresholds.voltageHighWarningV, null, true, "BATTERY_VOLTAGE_HIGH",
                        "Tensão do sistema elevada", "System voltage high",
                        { "Tensão do sistema elevada (${UnitConverter.format(v, 1)} V). Verifique o sistema de carregamento." },
                        { "System voltage is high (${UnitConverter.format(v, 1)} V). Check the charging system." }, "V")
                } else null
            },
            availableValue(samples, ParameterId.STFT_BANK1)?.takeIf { abs(it) > thresholds.stftAbsWarningPercent }?.let { v ->
                Condition("stft", ParameterId.STFT_BANK1, v, thresholds.stftAbsWarningPercent, null, true, "FUEL_TRIM_STFT_HIGH",
                    "Ajuste de combustível de curto prazo elevado", "Short-term fuel trim high",
                    { "Ajuste de combustível de curto prazo elevado (${UnitConverter.format(v, 1)} %). Pode indicar fuga de ar ou mistura irregular; verifique a admissão." },
                    { "Short-term fuel trim is high (${UnitConverter.format(v, 1)} %). This may indicate an air leak or mixture issue; check the intake." }, "%")
            },
            availableValue(samples, ParameterId.LTFT_BANK1)?.takeIf { abs(it) > thresholds.ltftAbsWarningPercent }?.let { v ->
                Condition("ltft", ParameterId.LTFT_BANK1, v, thresholds.ltftAbsWarningPercent, null, true, "FUEL_TRIM_LTFT_HIGH",
                    "Ajuste de combustível de longo prazo elevado", "Long-term fuel trim high",
                    { "Ajuste de combustível de longo prazo elevado (${UnitConverter.format(v, 1)} %). Considere uma verificação da mistura e da admissão." },
                    { "Long-term fuel trim is high (${UnitConverter.format(v, 1)} %). Consider checking the mixture and intake." }, "%")
            },
            availableValue(samples, ParameterId.ENGINE_LOAD)?.takeIf { it >= thresholds.highLoadWarningPercent }?.let { v ->
                Condition("load", ParameterId.ENGINE_LOAD, v, thresholds.highLoadWarningPercent, null, true, "ENGINE_LOAD_HIGH",
                    "Carga do motor elevada", "Engine load high",
                    { "Carga do motor elevada (${v.toInt()} %) durante vários segundos." },
                    { "Engine load is high (${v.toInt()} %) for several seconds." }, "%")
            },
        )
        val seenKeys = conditions.map { it.key }.toSet()
        // Conditions whose value is available and normal can clear active alerts after hysteresis.
        for (key in active.toList()) {
            val condition = conditions.firstOrNull { it.key == key }
            if (condition == null) {
                // Check if the underlying parameter has a normal value now.
                val param = parameterForKey(key)
                val value = availableValue(samples, param)
                if (value == null) continue // unknown: do not clear silently while data missing
                val limit = activeLimit(key)
                val clearLimit = if (isUpperCondition(key)) limit - abs(limit) * thresholds.clearHysteresisFraction else limit + abs(limit) * thresholds.clearHysteresisFraction
                val normalNow = if (isUpperCondition(key)) value < clearLimit else value > clearLimit
                if (normalNow) { active.remove(key); streak.remove(key) }
            }
        }
        for (condition in conditions) {
            val count = (streak[condition.key] ?: 0) + 1
            streak[condition.key] = count
            if (count < thresholds.sustainedSamples) continue
            if (condition.key in active) continue
            active.add(condition.key)
            val critical = condition.criticalLimit?.let { limit -> if (condition.isUpper) condition.value >= limit else condition.value <= limit } ?: false
            alerts.add(
                HealthAlertDraft(
                    type = condition.type, severity = if (critical) AlertSeverity.CRITICAL else AlertSeverity.WARNING,
                    parameterId = condition.parameter, titlePt = condition.titlePt, titleEn = condition.titleEn,
                    messagePt = condition.messagePt(condition.value), messageEn = condition.messageEn(condition.value),
                    value = condition.value, unit = condition.unit, timestampMillis = timestampMillis, vehicleId = vehicleId,
                ),
            )
        }
        // Reset streaks for parameters that are present and normal (or absent from conditions).
        for (key in streak.keys.toList()) {
            if (key !in conditions.map { it.key } && key !in active) streak.remove(key)
        }
        // Keep map clean for keys not seen at all.
        for (key in streak.keys.toList()) {
            if (key !in seenKeys && key !in active) {
                val value = availableValue(samples, parameterForKey(key))
                if (value != null) streak.remove(key)
            }
        }
        return alerts
    }

    private fun parameterForKey(key: String): ParameterId = when (key) {
        "coolant" -> ParameterId.COOLANT_TEMPERATURE
        "oil" -> ParameterId.ENGINE_OIL_TEMPERATURE
        "voltage_low", "voltage_high" -> ParameterId.CONTROL_MODULE_VOLTAGE
        "stft" -> ParameterId.STFT_BANK1
        "ltft" -> ParameterId.LTFT_BANK1
        "load" -> ParameterId.ENGINE_LOAD
        else -> ParameterId.ENGINE_RPM
    }

    private fun isUpperCondition(key: String): Boolean = key != "voltage_low"

    private fun activeLimit(key: String): Double = when (key) {
        "coolant" -> thresholds.coolantWarningC
        "oil" -> thresholds.oilWarningC
        "voltage_low" -> thresholds.voltageLowWarningV
        "voltage_high" -> thresholds.voltageHighWarningV
        "stft" -> thresholds.stftAbsWarningPercent
        "ltft" -> thresholds.ltftAbsWarningPercent
        "load" -> thresholds.highLoadWarningPercent
        else -> 0.0
    }

    /** Value of a parameter only when it is a fresh, available, real/simulated measurement (never an estimate). */
    private fun availableValue(samples: Map<ParameterId, TelemetrySample>, parameter: ParameterId): Double? {
        val sample = samples[parameter] ?: return null
        if (sample.status != TelemetryStatus.AVAILABLE || sample.estimated || sample.source == TelemetrySource.ESTIMATED) return null
        return sample.value?.takeIf { it.isFinite() }
    }
}
