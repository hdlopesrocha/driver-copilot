package com.roadcopilot.intelligence

import com.roadcopilot.vehicle.DtcKnowledge
import com.roadcopilot.vehicle.DtcRecord
import com.roadcopilot.vehicle.DtcSeverity
import com.roadcopilot.vehicle.ParameterId
import com.roadcopilot.vehicle.VehicleConfig
import kotlinx.serialization.Serializable
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@Serializable
enum class RiskSeverity { LOW, MODERATE, HIGH, CRITICAL }

@Serializable
enum class VehicleSystem(val labelPt: String, val labelEn: String) {
    BATTERY_CHARGING("Bateria e carregamento", "Battery and charging"),
    COOLING("Arrefecimento", "Cooling"),
    LUBRICATION("Lubrificação", "Lubrication"),
    FUEL_MIXTURE("Mistura de combustível / admissão", "Fuel mixture / intake"),
    IGNITION("Ignição / combustão", "Ignition / combustion"),
    EMISSIONS("Controlo de emissões", "Emission control"),
    TRANSMISSION("Transmissão", "Transmission"),
    TIRES("Pneus", "Tyres"),
    CHARGING("Sistema elétrico", "Electrical system"),
    OTHER("Outro sistema", "Other system"),
}

/**
 * A predictive risk derived from telemetry trends or diagnostic trouble codes. Predictive risks are
 * advisory indicators: they never declare a confirmed failed component and always carry evidence,
 * a confidence and a recommended verification.
 */
@Serializable
data class PredictiveRisk(
    val id: String,
    val vehicleId: String,
    val system: VehicleSystem,
    val severity: RiskSeverity,
    val titlePt: String,
    val titleEn: String,
    val descriptionPt: String,
    val descriptionEn: String,
    val evidencePt: List<String>,
    val evidenceEn: List<String>,
    val actionsPt: List<String>,
    val actionsEn: List<String>,
    val confidence: Double,
    val horizonPt: String,
    val horizonEn: String,
    val detectedAtMillis: Long,
    val parameterValues: Map<String, Double> = emptyMap(),
    val relatedDtcCodes: List<String> = emptyList(),
    val advisoryOnly: Boolean = true,
)

data class ParameterTrend(
    val parameter: ParameterId,
    val sampleCount: Int,
    val firstValue: Double,
    val lastValue: Double,
    val minValue: Double,
    val maxValue: Double,
    val meanValue: Double,
    val slopePerMinute: Double,
    val windowSeconds: Double,
)

/**
 * Predictive Vehicle Diagnostics: looks for developing trends in live telemetry (charging voltage,
 * cooling temperature, fuel trims, oil temperature/pressure, tyre pressures) and combines them with
 * diagnostic trouble codes. Every conclusion is probabilistic, evidence-based and worded as a risk
 * to verify, never as a confirmed failure. Missing parameters produce no conclusions.
 */
class PredictiveDiagnosticsEngine(
    private val maxSamplesPerParameter: Int = 360,
    private val minSampleGapMs: Long = 5_000L,
    private val minTrendSamples: Int = 5,
    private val minTrendSpanSeconds: Double = 20.0,
    private val maxSampleAgeMs: Long = 15 * 60_000L,
) {
    private data class TimedValue(val timestampMillis: Long, val value: Double)

    private val seriesByVehicle = HashMap<String, HashMap<ParameterId, ArrayDeque<TimedValue>>>()

    @Synchronized
    fun observe(vehicleId: String, timestampMillis: Long, values: Map<ParameterId, Double>) {
        val map = seriesByVehicle.getOrPut(vehicleId) { HashMap() }
        for ((param, value) in values) {
            if (!value.isFinite()) continue
            val deque = map.getOrPut(param) { ArrayDeque() }
            val last = deque.lastOrNull()
            if (last != null && timestampMillis - last.timestampMillis < minSampleGapMs) continue
            // Ignore samples that go backwards in time relative to the latest stored sample.
            if (last != null && timestampMillis <= last.timestampMillis) continue
            deque.addLast(TimedValue(timestampMillis, value))
            while (deque.size > maxSamplesPerParameter) deque.removeFirst()
        }
    }

    @Synchronized
    fun reset(vehicleId: String) {
        seriesByVehicle.remove(vehicleId)
    }

    @Synchronized
    fun resetAll() {
        seriesByVehicle.clear()
    }

    @Synchronized
    fun trend(vehicleId: String, parameter: ParameterId, nowMillis: Long): ParameterTrend? {
        val deque = seriesByVehicle[vehicleId]?.get(parameter) ?: return null
        val values = deque.filter { nowMillis - it.timestampMillis in 0..maxSampleAgeMs }
        if (values.size < 2) return null
        val nums = values.map { it.value }
        val t0 = values.first().timestampMillis
        val xs = values.map { (it.timestampMillis - t0) / 60_000.0 }
        val ys = nums
        val mx = xs.average(); val my = ys.average()
        val sxx = xs.sumOf { (it - mx) * (it - mx) }
        val sxy = xs.zip(ys).sumOf { (x, y) -> (x - mx) * (y - my) }
        val slope = if (sxx > 1e-9) sxy / sxx else 0.0
        return ParameterTrend(
            parameter = parameter, sampleCount = values.size, firstValue = ys.first(), lastValue = ys.last(),
            minValue = ys.min(), maxValue = ys.max(), meanValue = my, slopePerMinute = slope,
            windowSeconds = (values.last().timestampMillis - values.first().timestampMillis) / 1000.0,
        )
    }

    @Synchronized
    fun sampleCount(vehicleId: String, parameter: ParameterId): Int = seriesByVehicle[vehicleId]?.get(parameter)?.size ?: 0

    @Synchronized
    fun evaluate(
        vehicleId: String,
        vehicle: VehicleConfig,
        dtcs: List<DtcRecord>,
        nowMillis: Long,
        maintenanceNotes: List<String> = emptyList(),
    ): List<PredictiveRisk> {
        val risks = ArrayList<PredictiveRisk>()
        val map = seriesByVehicle[vehicleId].orEmpty()

        fun freshTrend(parameter: ParameterId): ParameterTrend? {
            val deque = map[parameter] ?: return null
            val last = deque.lastOrNull() ?: return null
            if (nowMillis - last.timestampMillis !in 0..maxSampleAgeMs) return null
            return trend(vehicleId, parameter, nowMillis)
        }

        fun trendStable(t: ParameterTrend?): Boolean = t != null && t.sampleCount >= minTrendSamples && t.windowSeconds >= minTrendSpanSeconds
        fun fmt(v: Double, decimals: Int = 1): String = String.format(Locale.US, "%.${decimals}f", v)

        // ---------------------------------------------------------------- DTC-based risks
        val explained = dtcs.distinctBy { it.code.uppercase(Locale.ROOT) + it.kind }
            .map { it to DtcKnowledge.explain(it.code, "pt-PT") }
        val bySystem = explained.groupBy { classifySystem(it.first.code) }
        for ((system, entries) in bySystem) {
            val worstSeverity = entries.maxOf { (record, ex) ->
                when {
                    ex.severity == DtcSeverity.HIGH -> 3
                    ex.severity == DtcSeverity.MEDIUM -> 2
                    ex.severity == DtcSeverity.LOW -> 1
                    else -> 0
                }
            }
            if (worstSeverity == 0 && entries.none { it.first.kind == com.roadcopilot.vehicle.DtcKind.STORED }) continue
            val stored = entries.any { it.first.kind == com.roadcopilot.vehicle.DtcKind.STORED || it.first.kind == com.roadcopilot.vehicle.DtcKind.PERMANENT }
            val severity = when (worstSeverity) {
                3 -> RiskSeverity.HIGH
                2 -> RiskSeverity.MODERATE
                else -> RiskSeverity.LOW
            }
            val titles = entries.joinToString("; ") { it.second.titlePt }
            val titlesEn = entries.joinToString("; ") { it.second.titleEn }
            val codes = entries.map { it.first.code.uppercase(Locale.ROOT) }.distinct()
            val evidencePt = entries.map { (record, ex) ->
                "código ${record.code.uppercase(Locale.ROOT)} (${kindPt(record)})${if (ex.generic) ", descrição genérica" else ""}: ${ex.titlePt}"
            }
            val evidenceEn = entries.map { (record, ex) ->
                "code ${record.code.uppercase(Locale.ROOT)} (${kindEn(record)})${if (ex.generic) ", generic description" else ""}: ${ex.titleEn}"
            }
            val explanation = entries.first().second
            val notePt = explanation.descriptionPt
            val noteEn = explanation.descriptionEn
            risks.add(
                PredictiveRisk(
                    id = "dtc:$vehicleId:${system.name}:${codes.joinToString("-")}", vehicleId = vehicleId, system = system,
                    severity = severity, titlePt = "Códigos de diagnóstico: $titles", titleEn = "Diagnostic codes: $titlesEn",
                    descriptionPt = "Foram lidos códigos neste sistema ($titles). $notePt O código não identifica por si só uma peça avariada; requer verificação.",
                    descriptionEn = "Codes were read in this system ($titlesEn). $noteEn The code alone does not identify a failed component; verification is required.",
                    evidencePt = evidencePt, evidenceEn = evidenceEn,
                    actionsPt = explanation.nextStepsPt.take(3), actionsEn = explanation.nextStepsEn.take(3),
                    confidence = if (stored) 0.9 else 0.72, horizonPt = "Presente — verificar", horizonEn = "Present — verify",
                    detectedAtMillis = nowMillis, relatedDtcCodes = codes,
                ),
            )
        }

        // ---------------------------------------------------------------- Charging voltage
        val voltageTrend = freshTrend(ParameterId.CONTROL_MODULE_VOLTAGE)
        if (voltageTrend != null) {
            val lowVoltage = voltageTrend.lastValue < 12.3 || (voltageTrend.lastValue < 12.6 && trendStable(voltageTrend) && voltageTrend.slopePerMinute <= -0.05)
            if (lowVoltage) {
                val declining = trendStable(voltageTrend) && voltageTrend.slopePerMinute <= -0.05
                val severity = when {
                    voltageTrend.lastValue < 11.6 -> RiskSeverity.HIGH
                    voltageTrend.lastValue < 12.0 && declining -> RiskSeverity.HIGH
                    else -> RiskSeverity.MODERATE
                }
                val confidence = (0.45 + 0.04 * min(voltageTrend.sampleCount, 12) + if (declining) 0.15 else 0.0).coerceIn(0.3, 0.85)
                val evidencePt = buildList {
                    add("tensão atual ${fmt(voltageTrend.lastValue, 2)} V (mínimo ${fmt(voltageTrend.minValue, 2)} V em ${voltageTrend.sampleCount} amostras)")
                    if (declining) add("tendência de descida ${fmt(voltageTrend.slopePerMinute, 3)} V/min durante ${fmt(voltageTrend.windowSeconds, 0)} s")
                    if (entriesContainDtc(explained, listOf("P0562", "P0563"))) add("existe código de tensão do sistema")
                }
                val evidenceEn = buildList {
                    add("current voltage ${fmt(voltageTrend.lastValue, 2)} V (minimum ${fmt(voltageTrend.minValue, 2)} V over ${voltageTrend.sampleCount} samples)")
                    if (declining) add("downward trend ${fmt(voltageTrend.slopePerMinute, 3)} V/min over ${fmt(voltageTrend.windowSeconds, 0)} s")
                    if (entriesContainDtc(explained, listOf("P0562", "P0563"))) add("a system voltage code is present")
                }
                risks.add(
                    PredictiveRisk(
                        id = "trend:voltage:$vehicleId", vehicleId = vehicleId, system = VehicleSystem.BATTERY_CHARGING, severity = severity,
                        titlePt = "Possível degradação da bateria ou do carregamento", titleEn = "Possible battery or charging degradation",
                        descriptionPt = "A tensão do sistema está baixa ou a descer. Isto é um indicador de tendência, não uma confirmação de avaria da bateria ou do alternador.",
                        descriptionEn = "System voltage is low or falling. This is a trend indicator, not a confirmation of a battery or alternator fault.",
                        evidencePt = evidencePt, evidenceEn = evidenceEn,
                        actionsPt = listOf("Verificar tensão em repouso e com o motor a trabalhar", "Inspecionar terminais, massas e correia do alternador", "Testar bateria e sistema de carregamento"),
                        actionsEn = listOf("Check voltage at rest and with the engine running", "Inspect terminals, grounds and alternator belt", "Test the battery and charging system"),
                        confidence = confidence, horizonPt = "Curto prazo (próximos dias)", horizonEn = "Short term (next days)", detectedAtMillis = nowMillis,
                        parameterValues = mapOf("voltage_v" to voltageTrend.lastValue),
                    ),
                )
            }
            val highVoltage = voltageTrend.lastValue > 15.0 || (trendStable(voltageTrend) && voltageTrend.slopePerMinute >= 0.08 && voltageTrend.lastValue > 14.8)
            if (highVoltage) {
                risks.add(
                    PredictiveRisk(
                        id = "trend:voltage_high:$vehicleId", vehicleId = vehicleId, system = VehicleSystem.CHARGING, severity = RiskSeverity.MODERATE,
                        titlePt = "Tensão de carregamento possivelmente excessiva", titleEn = "Possibly excessive charging voltage",
                        descriptionPt = "A tensão de carregamento está acima do habitual; pode indicar regulação de carga a verificar.",
                        descriptionEn = "Charging voltage is above the usual range; charge regulation should be verified.",
                        evidencePt = listOf("tensão atual ${fmt(voltageTrend.lastValue, 2)} V; máxima ${fmt(voltageTrend.maxValue, 2)} V"),
                        evidenceEn = listOf("current voltage ${fmt(voltageTrend.lastValue, 2)} V; maximum ${fmt(voltageTrend.maxValue, 2)} V"),
                        actionsPt = listOf("Medir tensão com diferentes cargas elétricas", "Verificar sistema de carregamento"),
                        actionsEn = listOf("Measure voltage under different electrical loads", "Check the charging system"),
                        confidence = (0.4 + 0.04 * min(voltageTrend.sampleCount, 10)).coerceIn(0.3, 0.8),
                        horizonPt = "Curto prazo", horizonEn = "Short term", detectedAtMillis = nowMillis,
                        parameterValues = mapOf("voltage_v" to voltageTrend.lastValue),
                    ),
                )
            }
        }

        // ---------------------------------------------------------------- Cooling
        val coolant = freshTrend(ParameterId.COOLANT_TEMPERATURE)
        if (coolant != null) {
            val rising = trendStable(coolant) && coolant.slopePerMinute >= 0.15
            if (coolant.lastValue >= 100.0 && (rising || coolant.lastValue >= 103.0)) {
                val severity = when {
                    coolant.lastValue >= 115.0 -> RiskSeverity.CRITICAL
                    coolant.lastValue >= 108.0 -> RiskSeverity.HIGH
                    else -> RiskSeverity.MODERATE
                }
                val evidencePt = buildList {
                    add("temperatura do líquido de refrigeração ${fmt(coolant.lastValue, 0)} °C (máxima ${fmt(coolant.maxValue, 0)} °C)")
                    if (rising) add("subida estimada +${fmt(coolant.slopePerMinute, 2)} °C/min em ${coolant.sampleCount} amostras")
                }
                val evidenceEn = buildList {
                    add("coolant temperature ${fmt(coolant.lastValue, 0)} °C (maximum ${fmt(coolant.maxValue, 0)} °C)")
                    if (rising) add("estimated rise +${fmt(coolant.slopePerMinute, 2)} °C/min over ${coolant.sampleCount} samples")
                }
                risks.add(
                    PredictiveRisk(
                        id = "trend:coolant:$vehicleId", vehicleId = vehicleId, system = VehicleSystem.COOLING, severity = severity,
                        titlePt = "Tendência de aquecimento do motor", titleEn = "Engine warming trend",
                        descriptionPt = "A temperatura do líquido de refrigeração está elevada ou a subir de forma sustentada. Reduza a carga do motor quando for seguro e verifique o sistema de arrefecimento; não é um diagnóstico definitivo.",
                        descriptionEn = "Coolant temperature is high or rising steadily. Reduce engine load when safe and check the cooling system; this is not a definitive diagnosis.",
                        evidencePt = evidencePt, evidenceEn = evidenceEn,
                        actionsPt = listOf("Verificar nível e estado do líquido de refrigeração", "Confirmar funcionamento da ventoinha e termóstato", "Reduzir carga e parar em local seguro se a temperatura continuar a subir"),
                        actionsEn = listOf("Check coolant level and condition", "Confirm fan and thermostat operation", "Reduce load and stop safely if temperature keeps rising"),
                        confidence = (0.4 + 0.04 * min(coolant.sampleCount, 12) + if (rising) 0.1 else 0.0).coerceIn(0.3, 0.88),
                        horizonPt = "Imediato se continuar a subir", horizonEn = "Immediate if it keeps rising", detectedAtMillis = nowMillis,
                        parameterValues = mapOf("coolant_c" to coolant.lastValue),
                    ),
                )
            }
        }
        val oil = freshTrend(ParameterId.ENGINE_OIL_TEMPERATURE)
        if (oil != null) {
            val rising = trendStable(oil) && oil.slopePerMinute >= 0.2
            if (oil.lastValue >= 118.0 && (rising || oil.lastValue >= 125.0)) {
                risks.add(
                    PredictiveRisk(
                        id = "trend:oil_temp:$vehicleId", vehicleId = vehicleId, system = VehicleSystem.LUBRICATION, severity = if (oil.lastValue >= 135.0) RiskSeverity.HIGH else RiskSeverity.MODERATE,
                        titlePt = "Temperatura do óleo do motor elevada", titleEn = "Engine oil temperature high",
                        descriptionPt = "A temperatura do óleo está acima do habitual ou a subir. Reduza a carga do motor quando for seguro e verifique o nível e o sistema de lubrificação.",
                        descriptionEn = "Oil temperature is above usual or rising. Reduce engine load when safe and check oil level and lubrication.",
                        evidencePt = listOf("óleo ${fmt(oil.lastValue, 0)} °C (máx. ${fmt(oil.maxValue, 0)} °C)" + if (rising) "; subida +${fmt(oil.slopePerMinute, 2)} °C/min" else ""),
                        evidenceEn = listOf("oil ${fmt(oil.lastValue, 0)} °C (max ${fmt(oil.maxValue, 0)} °C)" + if (rising) "; rise +${fmt(oil.slopePerMinute, 2)} °C/min" else ""),
                        actionsPt = listOf("Verificar nível e especificação do óleo", "Reduzir carga prolongada e verificar pressão do óleo se disponível"),
                        actionsEn = listOf("Check oil level and specification", "Reduce sustained load and check oil pressure if available"),
                        confidence = (0.42 + 0.04 * min(oil.sampleCount, 10)).coerceIn(0.3, 0.85),
                        horizonPt = "Curto prazo", horizonEn = "Short term", detectedAtMillis = nowMillis,
                        parameterValues = mapOf("oil_temp_c" to oil.lastValue),
                    ),
                )
            }
        }
        val oilPressure = freshTrend(ParameterId.OIL_PRESSURE)
        if (oilPressure != null) {
            val rpm = freshTrend(ParameterId.ENGINE_RPM)?.lastValue
            val lowAtOperatingRpm = oilPressure.lastValue < 100.0 && (rpm == null || rpm > 900.0)
            if (lowAtOperatingRpm) {
                risks.add(
                    PredictiveRisk(
                        id = "trend:oil_pressure:$vehicleId", vehicleId = vehicleId, system = VehicleSystem.LUBRICATION, severity = RiskSeverity.HIGH,
                        titlePt = "Pressão de óleo baixa (indicador)", titleEn = "Low oil pressure indicator",
                        descriptionPt = "A leitura de pressão de óleo está baixa face ao esperado. Confirme com o indicador do veículo e pare em local seguro se a pressão continuar baixa ou surgir aviso.",
                        descriptionEn = "Oil pressure reading is low relative to the expected range. Confirm with the vehicle indicator and stop safely if pressure stays low or a warning appears.",
                        evidencePt = listOf("pressão de óleo ${fmt(oilPressure.lastValue, 0)} kPa" + (rpm?.let { "; rotação ${fmt(it, 0)} rpm" } ?: "") + " (${oilPressure.sampleCount} amostras)"),
                        evidenceEn = listOf("oil pressure ${fmt(oilPressure.lastValue, 0)} kPa" + (rpm?.let { "; engine speed ${fmt(it, 0)} rpm" } ?: "") + " (${oilPressure.sampleCount} samples)"),
                        actionsPt = listOf("Verificar nível de óleo com o motor frio e em piso plano", "Confirmar com o indicador do painel", "Se persistir, não continuar a conduzir sob carga e procurar assistência"),
                        actionsEn = listOf("Check oil level with a cold engine on level ground", "Confirm with the dashboard indicator", "If persistent, do not keep driving under load and seek assistance"),
                        confidence = (0.5 + 0.04 * min(oilPressure.sampleCount, 8)).coerceIn(0.4, 0.85),
                        horizonPt = "Imediato", horizonEn = "Immediate", detectedAtMillis = nowMillis,
                        parameterValues = mapOf("oil_pressure_kpa" to oilPressure.lastValue),
                    ),
                )
            }
        }

        // ---------------------------------------------------------------- Fuel mixture
        val ltft = freshTrend(ParameterId.LTFT_BANK1)
        val stft = freshTrend(ParameterId.STFT_BANK1)
        if (ltft != null) {
            val lt = ltft.lastValue
            val st = stft?.lastValue
            val sameSign = st != null && abs(st) >= 8.0 && (st > 0) == (lt > 0)
            val deviating = abs(lt) >= 20.0 || (abs(lt) >= 12.0 && sameSign)
            if (deviating) {
                val severity = when {
                    abs(lt) >= 30.0 && sameSign -> RiskSeverity.HIGH
                    abs(lt) >= 25.0 || sameSign -> RiskSeverity.MODERATE
                    else -> RiskSeverity.LOW
                }
                val evidencePt = buildList {
                    add("ajuste longo (LTFT) ${fmt(lt, 1)}%")
                    if (st != null) add("ajuste curto (STFT) ${fmt(st, 1)}%")
                    if (trendStable(ltft) && abs(ltft.slopePerMinute) >= 0.05) add("variação de ${fmt(ltft.slopePerMinute, 2)} %/min em ${ltft.sampleCount} amostras")
                }
                val evidenceEn = buildList {
                    add("long-term trim (LTFT) ${fmt(lt, 1)}%")
                    if (st != null) add("short-term trim (STFT) ${fmt(st, 1)}%")
                    if (trendStable(ltft) && abs(ltft.slopePerMinute) >= 0.05) add("change of ${fmt(ltft.slopePerMinute, 2)} %/min over ${ltft.sampleCount} samples")
                }
                risks.add(
                    PredictiveRisk(
                        id = "trend:fuel_trim:$vehicleId", vehicleId = vehicleId, system = VehicleSystem.FUEL_MIXTURE, severity = severity,
                        titlePt = "Mistura de combustível fora do intervalo esperado", titleEn = "Fuel mixture outside the expected range",
                        descriptionPt = "Os ajustes de combustível indicam uma mistura desviada de forma sustentada. Pode estar relacionada com entrada de ar não medida, sensor MAF, pressão de combustível ou escape; requer verificação.",
                        descriptionEn = "Fuel trims show a sustained mixture deviation. It may relate to unmetered air, the MAF sensor, fuel pressure or exhaust; verification is required.",
                        evidencePt = evidencePt, evidenceEn = evidenceEn,
                        actionsPt = listOf("Verificar fugas de ar na admissão e estado do filtro", "Inspecionar o sensor MAF e a sua cablagem", "Confirmar pressão de combustível e fugas no escape"),
                        actionsEn = listOf("Check intake air leaks and air filter condition", "Inspect the MAF sensor and its wiring", "Confirm fuel pressure and exhaust leaks"),
                        confidence = (0.42 + 0.04 * min(ltft.sampleCount, 10) + if (sameSign) 0.1 else 0.0).coerceIn(0.3, 0.85),
                        horizonPt = "Curto/médio prazo", horizonEn = "Short/medium term", detectedAtMillis = nowMillis,
                        parameterValues = buildMap { put("ltft_percent", lt); st?.let { put("stft_percent", it) } },
                    ),
                )
            }
        }

        // ---------------------------------------------------------------- Tyre pressures
        val tireParams = listOf(
            ParameterId.TIRE_PRESSURE_FL, ParameterId.TIRE_PRESSURE_FR, ParameterId.TIRE_PRESSURE_RL, ParameterId.TIRE_PRESSURE_RR,
        )
        val tireTrends = tireParams.mapNotNull { p -> freshTrend(p)?.let { p to it } }
        if (tireTrends.size >= 2) {
            val values = tireTrends.map { it.second.lastValue }
            val mean = values.average()
            val spread = values.max() - values.min()
            val low = values.min()
            val relativeSpread = if (mean > 0) spread / mean else 0.0
            val dropping = tireTrends.firstOrNull { (_, t) -> trendStable(t) && t.slopePerMinute <= -2.0 } // kPa per minute
            if (low < 170.0 || relativeSpread > 0.15 || dropping != null) {
                val severity = when {
                    low < 140.0 -> RiskSeverity.HIGH
                    low < 170.0 || relativeSpread > 0.22 -> RiskSeverity.MODERATE
                    else -> RiskSeverity.LOW
                }
                val names = mapOf(
                    ParameterId.TIRE_PRESSURE_FL to "dianteiro esquerdo", ParameterId.TIRE_PRESSURE_FR to "dianteiro direito",
                    ParameterId.TIRE_PRESSURE_RL to "traseiro esquerdo", ParameterId.TIRE_PRESSURE_RR to "traseiro direito",
                )
                val namesEn = mapOf(
                    ParameterId.TIRE_PRESSURE_FL to "front-left", ParameterId.TIRE_PRESSURE_FR to "front-right",
                    ParameterId.TIRE_PRESSURE_RL to "rear-left", ParameterId.TIRE_PRESSURE_RR to "rear-right",
                )
                val evidencePt = buildList {
                    add("pressões: " + tireTrends.joinToString(", ") { (p, t) -> "${names[p]} ${fmt(t.lastValue, 0)} kPa" })
                    if (relativeSpread > 0.15) add("diferença entre pneus ${fmt(relativeSpread * 100, 0)}% (${fmt(spread, 0)} kPa)")
                    dropping?.let { (p, t) -> add("${names[p]} em descida (${fmt(t.slopePerMinute, 1)} kPa/min)") }
                    add("os valores-limite são genéricos; confirme com a pressão recomendada pelo fabricante")
                }
                val evidenceEn = buildList {
                    add("pressures: " + tireTrends.joinToString(", ") { (p, t) -> "${namesEn[p]} ${fmt(t.lastValue, 0)} kPa" })
                    if (relativeSpread > 0.15) add("tyre difference ${fmt(relativeSpread * 100, 0)}% (${fmt(spread, 0)} kPa)")
                    dropping?.let { (p, t) -> add("${namesEn[p]} falling (${fmt(t.slopePerMinute, 1)} kPa/min)") }
                    add("thresholds are generic; confirm against the manufacturer's recommended pressure")
                }
                risks.add(
                    PredictiveRisk(
                        id = "trend:tires:$vehicleId", vehicleId = vehicleId, system = VehicleSystem.TIRES, severity = severity,
                        titlePt = "Pressão dos pneus baixa ou desigual", titleEn = "Low or uneven tyre pressure",
                        descriptionPt = "As pressões medidas indicam um pneu baixo ou uma diferença relevante entre pneus. Verifique a pressão a frio com um manómetro.",
                        descriptionEn = "Measured pressures indicate a low tyre or a relevant difference between tyres. Check pressure cold with a gauge.",
                        evidencePt = evidencePt, evidenceEn = evidenceEn,
                        actionsPt = listOf("Verificar pressão a frio com manómetro e comparar com a placa do veículo", "Inspecionar visualmente o pneu e procurar fugas ou objetos encravados"),
                        actionsEn = listOf("Check cold pressure with a gauge against the vehicle placard", "Visually inspect the tyre and look for leaks or embedded objects"),
                        confidence = (0.4 + 0.05 * min(tireTrends.sumOf { it.second.sampleCount }, 10)).coerceIn(0.3, 0.82),
                        horizonPt = "Curto prazo", horizonEn = "Short term", detectedAtMillis = nowMillis,
                        parameterValues = tireTrends.associate { (p, t) -> p.name to t.lastValue },
                    ),
                )
            }
        }

        // ---------------------------------------------------------------- DTC-augmented evidence notes (non-duplicating)
        // If maintenance notes mention recent work on a system with an active risk, add context.
        if (maintenanceNotes.isNotEmpty()) {
            // Notes are informational only: we do not raise a risk solely from a note.
            // They are exposed through the UI alongside risks.
        }

        return risks.sortedWith(compareByDescending<PredictiveRisk> { it.severity.ordinal }.thenByDescending { it.confidence })
    }

    private fun entriesContainDtc(entries: List<Pair<DtcRecord, com.roadcopilot.vehicle.DtcExplanation>>, codes: List<String>): Boolean =
        entries.any { it.first.code.uppercase(Locale.ROOT) in codes }

    private fun classifySystem(codes: List<String>): VehicleSystem = classifySystem(codes.firstOrNull().orEmpty())

    private fun classifySystem(code: String): VehicleSystem {
        val c = code.uppercase(Locale.ROOT)
        return when {
            c.startsWith("P03") -> VehicleSystem.IGNITION
            c.startsWith("P042") || c.startsWith("P043") || c.startsWith("P044") || c.startsWith("P045") || c.startsWith("P040") -> VehicleSystem.EMISSIONS
            c.startsWith("P00") || c.startsWith("P01") || c.startsWith("P02") -> VehicleSystem.FUEL_MIXTURE
            c.startsWith("P011") || c.startsWith("P012") || c.startsWith("P021") || c.startsWith("P048") || c.startsWith("P0128") -> VehicleSystem.COOLING
            c.startsWith("P07") || c.startsWith("P08") || c.startsWith("P09") -> VehicleSystem.TRANSMISSION
            c.startsWith("P056") || c.startsWith("P062") || c.startsWith("P250") -> VehicleSystem.BATTERY_CHARGING
            c.startsWith("P052") || c.startsWith("P06") -> VehicleSystem.LUBRICATION
            c.startsWith("C") -> VehicleSystem.OTHER
            else -> VehicleSystem.OTHER
        }
    }

    private fun kindPt(record: DtcRecord): String = when (record.kind) {
        com.roadcopilot.vehicle.DtcKind.STORED -> "memorizado"
        com.roadcopilot.vehicle.DtcKind.PENDING -> "pendente"
        com.roadcopilot.vehicle.DtcKind.PERMANENT -> "permanente"
    }

    private fun kindEn(record: DtcRecord): String = when (record.kind) {
        com.roadcopilot.vehicle.DtcKind.STORED -> "stored"
        com.roadcopilot.vehicle.DtcKind.PENDING -> "pending"
        com.roadcopilot.vehicle.DtcKind.PERMANENT -> "permanent"
    }
}
