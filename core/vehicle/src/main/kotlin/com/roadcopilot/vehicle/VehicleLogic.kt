package com.roadcopilot.vehicle

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

// ------------------------------------------------------------------ DTC knowledge base

data class DtcExplanation(
    val code: String,
    val systemPt: String,
    val systemEn: String,
    val titlePt: String,
    val titleEn: String,
    val descriptionPt: String,
    val descriptionEn: String,
    val causesPt: List<String>,
    val causesEn: List<String>,
    val nextStepsPt: List<String>,
    val nextStepsEn: List<String>,
    val severity: DtcSeverity,
    val generic: Boolean = false,
)

/**
 * DTC explanations. Built-in entries cover frequent generic powertrain codes; unknown codes receive
 * a generic explanation based on the code system. No explanation claims a definitive failed part.
 */
object DtcKnowledge {
    private fun systemOf(code: String): Pair<String, String> = when (code.firstOrNull()?.uppercaseChar()) {
        'P' -> "Grupo motopropulsor" to "Powertrain"
        'C' -> "Chassi" to "Chassis"
        'B' -> "Carroçaria" to "Body"
        'U' -> "Rede de comunicação" to "Network"
        else -> "Desconhecido" to "Unknown"
    }

    private fun subsystemPt(code: String): String = when {
        code.startsWith("P00") || code.startsWith("P01") -> "Controlo de combustível e ar / sensores"
        code.startsWith("P02") -> "Sistema de injeção de combustível"
        code.startsWith("P03") -> "Sistema de ignição / falhas de combustão"
        code.startsWith("P04") -> "Sistemas de controlo de emissões"
        code.startsWith("P05") -> "Controlo de velocidade, ralenti e entradas auxiliares"
        code.startsWith("P06") -> "Módulo de controlo do motor / saídas"
        code.startsWith("P07") || code.startsWith("P08") || code.startsWith("P09") -> "Sistema de transmissão"
        else -> "Subsistema do veículo"
    }

    private fun subsystemEn(code: String): String = when {
        code.startsWith("P00") || code.startsWith("P01") -> "Fuel and air metering / sensors"
        code.startsWith("P02") -> "Fuel injection system"
        code.startsWith("P03") -> "Ignition system / misfire"
        code.startsWith("P04") -> "Emission control systems"
        code.startsWith("P05") -> "Speed, idle control and auxiliary inputs"
        code.startsWith("P06") -> "Engine control module / outputs"
        code.startsWith("P07") || code.startsWith("P08") || code.startsWith("P09") -> "Transmission system"
        else -> "Vehicle subsystem"
    }

    private data class Entry(
        val severity: DtcSeverity,
        val titlePt: String, val titleEn: String,
        val descPt: String, val descEn: String,
        val causesPt: List<String>, val causesEn: List<String>,
        val nextPt: List<String>, val nextEn: List<String>,
    )

    private fun e(
        severity: DtcSeverity, titlePt: String, titleEn: String, descPt: String, descEn: String,
        causesPt: List<String>, causesEn: List<String>, nextPt: List<String>, nextEn: List<String>,
    ) = Entry(severity, titlePt, titleEn, descPt, descEn, causesPt, causesEn, nextPt, nextEn)

    private val entries: Map<String, Entry> = mapOf(
        "P0100" to e(DtcSeverity.MEDIUM, "Avaria no circuito do sensor MAF", "Mass Air Flow circuit malfunction",
            "O módulo do motor detetou um sinal fora do esperado no circuito do caudalímetro de ar.",
            "The engine control module detected an unexpected signal in the mass air flow sensor circuit.",
            listOf("Ficha ou cablagem danificada", "Entrada de ar não medida após o MAF", "Sensor MAF com desgaste"),
            listOf("Damaged connector or wiring", "Unmetered air leak after the MAF", "Worn MAF sensor"),
            listOf("Inspecionar ficha e cablagem do MAF", "Verificar fugas de ar na admissão", "Comparar leituras de MAF com valores plausíveis"),
            listOf("Inspect MAF connector and wiring", "Check intake for air leaks", "Compare MAF readings with plausible values")),
        "P0101" to e(DtcSeverity.MEDIUM, "Gama/desempenho do sensor MAF", "Mass Air Flow range/performance",
            "A leitura do MAF não é coerente com outras informações do motor; o código não identifica por si só a peça avariada.",
            "The MAF reading is inconsistent with other engine information; the code alone does not identify a failed component.",
            listOf("Sensor MAF sujo ou envelhecido", "Fuga de ar não medida", "Filtro de ar muito obstruído"),
            listOf("Dirty or aging MAF sensor", "Unmetered air leak", "Heavily restricted air filter"),
            listOf("Verificar filtro e admissão", "Inspecionar o MAF e a sua cablagem", "Confirmar com dados de carga e trims de combustível"),
            listOf("Check air filter and intake", "Inspect MAF and its wiring", "Cross-check with load and fuel trim data")),
        "P0102" to e(DtcSeverity.MEDIUM, "Sinal baixo do sensor MAF", "Mass Air Flow circuit low input",
            "O sinal elétrico do MAF está abaixo do intervalo mínimo esperado.",
            "The MAF electrical signal is below the minimum expected range.",
            listOf("Curto-circuito ou fio aberto", "Sensor MAF avariado", "Alimentação/terra do sensor com defeito"),
            listOf("Short or open circuit", "Faulty MAF sensor", "Faulty sensor power/ground"),
            listOf("Medir alimentação e continuidade do circuito", "Inspecionar o conector", "Substituir apenas após diagnóstico"),
            listOf("Measure supply and circuit continuity", "Inspect the connector", "Replace only after diagnosis")),
        "P0115" to e(DtcSeverity.MEDIUM, "Avaria no circuito da temperatura do líquido de refrigeração", "Engine Coolant Temperature circuit malfunction",
            "O sinal do sensor de temperatura do líquido de refrigeração está fora do intervalo esperado.",
            "The coolant temperature sensor signal is outside the expected range.",
            listOf("Sensor de temperatura avariado", "Cablagem ou conector", "Termóstato ou nível de líquido (sintomas associados)"),
            listOf("Faulty temperature sensor", "Wiring or connector", "Thermostat or coolant level (associated symptoms)"),
            listOf("Comparar temperatura com o motor frio e quente", "Inspecionar circuito do sensor", "Verificar nível e circulação do líquido"),
            listOf("Compare temperature cold and warm", "Inspect sensor circuit", "Check coolant level and circulation")),
        "P0117" to e(DtcSeverity.MEDIUM, "Sinal baixo da temperatura do líquido de refrigeração", "Engine Coolant Temperature circuit low input",
            "O sensor indica uma temperatura inferior à mínima fisicamente plausível.",
            "The sensor reports a temperature below the physically plausible minimum.",
            listOf("Curto-circuito à massa", "Sensor avariado", "Conector com humidade"),
            listOf("Short to ground", "Faulty sensor", "Connector with moisture"),
            listOf("Inspecionar cablagem e conector", "Medir resistência do sensor a frio", "Confirmar leitura com motor em funcionamento"),
            listOf("Inspect wiring and connector", "Measure sensor resistance cold", "Confirm reading with engine running")),
        "P0118" to e(DtcSeverity.MEDIUM, "Sinal alto da temperatura do líquido de refrigeração", "Engine Coolant Temperature circuit high input",
            "O sensor indica uma temperatura superior à máxima fisicamente plausível; pode causar ventoinha sempre ligada ou dificuldade de arranque a frio.",
            "The sensor reports a temperature above the physically plausible maximum; may cause the fan to run continuously or hard cold starts.",
            listOf("Circuito aberto", "Sensor avariado", "Conector solto"),
            listOf("Open circuit", "Faulty sensor", "Loose connector"),
            listOf("Inspecionar ficha e cablagem", "Verificar massa do sensor", "Comparar com temperatura real do motor"),
            listOf("Inspect connector and wiring", "Check sensor ground", "Compare with actual engine temperature")),
        "P0120" to e(DtcSeverity.MEDIUM, "Avaria no circuito do sensor de posição da borboleta", "Throttle Position Sensor circuit malfunction",
            "O sinal do sensor de posição da borboleta está fora do esperado.",
            "The throttle position sensor signal is outside the expected range.",
            listOf("Sensor TPS ou corpo da borboleta", "Cablagem/conector", "Calibração"),
            listOf("TPS or throttle body", "Wiring/connector", "Calibration"),
            listOf("Observar a leitura da borboleta com o pedal", "Inspecionar conector e cablagem", "Verificar alimentação de 5 V e massa"),
            listOf("Watch throttle readings while pressing the pedal", "Inspect connector and wiring", "Check 5 V supply and ground")),
        "P0121" to e(DtcSeverity.MEDIUM, "Gama/desempenho do sensor da borboleta", "Throttle Position Sensor range/performance",
            "As leituras da borboleta não são coerentes entre si ou com a carga do motor.",
            "Throttle readings are inconsistent with each other or with engine load.",
            listOf("Sensor TPS desgastado", "Depósitos no corpo da borboleta", "Cablagem intermitente"),
            listOf("Worn TPS", "Deposits in throttle body", "Intermittent wiring"),
            listOf("Verificar suavidade da leitura ao longo do curso", "Inspecionar o corpo da borboleta", "Testar cablagem"),
            listOf("Check reading smoothness across the range", "Inspect throttle body", "Test wiring")),
        "P0171" to e(DtcSeverity.MEDIUM, "Mistura demasiado pobre (Banco 1)", "System too lean (Bank 1)",
            "O ajuste de combustível está no limite porque o módulo não consegue enriquecer o suficiente a mistura no banco 1.",
            "Fuel trim is at its limit because the module cannot enrich the mixture enough on bank 1.",
            listOf("Entrada de ar não medida", "Pressão de combustível baixa", "Sensor MAF ou sonda lambda"),
            listOf("Unmetered air leak", "Low fuel pressure", "MAF sensor or oxygen sensor"),
            listOf("Verificar fugas na admissão e vácuo", "Comparar trims curto/longo e MAF", "Medir pressão de combustível se disponível"),
            listOf("Check intake and vacuum leaks", "Compare short/long trims and MAF", "Measure fuel pressure if possible")),
        "P0172" to e(DtcSeverity.MEDIUM, "Mistura demasiado rica (Banco 1)", "System too rich (Bank 1)",
            "O ajuste de combustível está no limite porque o módulo não consegue empobrecer o suficiente a mistura no banco 1.",
            "Fuel trim is at its limit because the module cannot lean the mixture enough on bank 1.",
            listOf("Pressão de combustível excessiva", "Injetores que gotejam", "Sensor MAF a sobrestimar"),
            listOf("Excess fuel pressure", "Leaking injectors", "Over-reporting MAF sensor"),
            listOf("Verificar trims e sensor de temperatura", "Testar pressão de combustível", "Inspecionar filtro e injetores"),
            listOf("Check trims and temperature sensor", "Test fuel pressure", "Inspect filter and injectors")),
        "P0300" to e(DtcSeverity.HIGH, "Falhas de combustão aleatórias/múltiplas", "Random/multiple cylinder misfire detected",
            "O módulo detetou falhas de combustão em vários cilindros; falhas severas podem danificar o catalisador.",
            "The module detected misfires across multiple cylinders; severe misfire can damage the catalytic converter.",
            listOf("Velas/bobinas ou alimentação de combustível", "Entrada de ar não medida", "Problema de compressão"),
            listOf("Spark plugs/coils or fuel delivery", "Unmetered air leak", "Compression problem"),
            listOf("Evitar esforço elevado até diagnosticar", "Ler contadores de falhas e trims", "Inspecionar ignição e admissão"),
            listOf("Avoid heavy load until diagnosed", "Read misfire counters and trims", "Inspect ignition and intake")),
        "P0301" to e(DtcSeverity.HIGH, "Falha de combustão no cilindro 1", "Cylinder 1 misfire detected",
            "Foram detetadas falhas de combustão no cilindro 1; a causa pode ser ignição, combustível, admissão ou compressão.",
            "Misfires were detected on cylinder 1; the cause may be ignition, fuel, intake or compression.",
            listOf("Vela/bobina do cilindro 1", "Injetor do cilindro 1", "Compressão ou válvulas"),
            listOf("Plug/coil for cylinder 1", "Injector for cylinder 1", "Compression or valves"),
            listOf("Trocar bobina com outro cilindro para comparar", "Inspecionar vela", "Medir compressão se persistir"),
            listOf("Swap coil with another cylinder to compare", "Inspect spark plug", "Measure compression if it persists")),
        "P0302" to e(DtcSeverity.HIGH, "Falha de combustão no cilindro 2", "Cylinder 2 misfire detected",
            "Foram detetadas falhas de combustão no cilindro 2; a causa pode ser ignição, combustível, admissão ou compressão.",
            "Misfires were detected on cylinder 2; the cause may be ignition, fuel, intake or compression.",
            listOf("Vela/bobina do cilindro 2", "Injetor do cilindro 2", "Compressão ou válvulas"),
            listOf("Plug/coil for cylinder 2", "Injector for cylinder 2", "Compression or valves"),
            listOf("Trocar bobina com outro cilindro para comparar", "Inspecionar vela", "Medir compressão se persistir"),
            listOf("Swap coil with another cylinder to compare", "Inspect spark plug", "Measure compression if it persists")),
        "P0303" to e(DtcSeverity.HIGH, "Falha de combustão no cilindro 3", "Cylinder 3 misfire detected",
            "Foram detetadas falhas de combustão no cilindro 3; a causa pode ser ignição, combustível, admissão ou compressão.",
            "Misfires were detected on cylinder 3; the cause may be ignition, fuel, intake or compression.",
            listOf("Vela/bobina do cilindro 3", "Injetor do cilindro 3", "Compressão ou válvulas"),
            listOf("Plug/coil for cylinder 3", "Injector for cylinder 3", "Compression or valves"),
            listOf("Trocar bobina com outro cilindro para comparar", "Inspecionar vela", "Medir compressão se persistir"),
            listOf("Swap coil with another cylinder to compare", "Inspect spark plug", "Measure compression if it persists")),
        "P0304" to e(DtcSeverity.HIGH, "Falha de combustão no cilindro 4", "Cylinder 4 misfire detected",
            "Foram detetadas falhas de combustão no cilindro 4; a causa pode ser ignição, combustível, admissão ou compressão.",
            "Misfires were detected on cylinder 4; the cause may be ignition, fuel, intake or compression.",
            listOf("Vela/bobina do cilindro 4", "Injetor do cilindro 4", "Compressão ou válvulas"),
            listOf("Plug/coil for cylinder 4", "Injector for cylinder 4", "Compression or valves"),
            listOf("Trocar bobina com outro cilindro para comparar", "Inspecionar vela", "Medir compressão se persistir"),
            listOf("Swap coil with another cylinder to compare", "Inspect spark plug", "Measure compression if it persists")),
        "P0401" to e(DtcSeverity.LOW, "Fluxo insuficiente no sistema EGR", "Exhaust Gas Recirculation flow insufficient",
            "O módulo não deteta o fluxo esperado de gases recirculados.",
            "The module does not detect the expected recirculated gas flow.",
            listOf("Depósitos na válvula EGR ou passagens", "Válvula EGR presa", "Sensor/cablagem associada"),
            listOf("Deposits in EGR valve or passages", "Stuck EGR valve", "Associated sensor/wiring"),
            listOf("Inspecionar e limpar a válvula EGR", "Verificar atuação e cablagem", "Confirmar com leituras do sistema"),
            listOf("Inspect and clean the EGR valve", "Check actuation and wiring", "Confirm with system readings")),
        "P0420" to e(DtcSeverity.MEDIUM, "Eficiência do catalisador abaixo do limite (Banco 1)", "Catalyst system efficiency below threshold (Bank 1)",
            "O módulo considera que o catalisador do banco 1 não está a converter com a eficiência esperada; fugas ou sondas também podem causar o código.",
            "The module considers bank 1 catalyst efficiency to be below expectations; exhaust leaks or sensors can also cause this code.",
            listOf("Fugas no escape antes do catalisador", "Sonda lambda envelhecida", "Catalisador degradado"),
            listOf("Exhaust leak before the catalyst", "Aging oxygen sensor", "Degraded catalytic converter"),
            listOf("Verificar fugas de escape", "Comparar sinais das sondas a montante/jusante", "Confirmar diagnóstico antes de substituir o catalisador"),
            listOf("Check for exhaust leaks", "Compare upstream/downstream sensor signals", "Confirm diagnosis before replacing the catalyst")),
        "P0430" to e(DtcSeverity.MEDIUM, "Eficiência do catalisador abaixo do limite (Banco 2)", "Catalyst system efficiency below threshold (Bank 2)",
            "O módulo considera que o catalisador do banco 2 não está a converter com a eficiência esperada.",
            "The module considers bank 2 catalyst efficiency to be below expectations.",
            listOf("Fugas no escape antes do catalisador", "Sonda lambda envelhecida", "Catalisador degradado"),
            listOf("Exhaust leak before the catalyst", "Aging oxygen sensor", "Degraded catalytic converter"),
            listOf("Verificar fugas de escape", "Comparar sinais das sondas a montante/jusante", "Confirmar diagnóstico antes de substituir"),
            listOf("Check for exhaust leaks", "Compare upstream/downstream sensor signals", "Confirm diagnosis before replacing")),
        "P0442" to e(DtcSeverity.LOW, "Fuga pequena no sistema EVAP", "Evaporative emission system leak detected (small leak)",
            "Foi detetada uma fuga pequena no sistema de recuperação de vapores de combustível.",
            "A small leak was detected in the evaporative emission control system.",
            listOf("Tampa do depósito mal fechada ou vedante danificado", "Mangueiras/ válvulas do EVAP", "Carvão ou válvula de ventilação"),
            listOf("Loose fuel cap or damaged seal", "EVAP hoses/valves", "Canister or vent valve"),
            listOf("Verificar e fechar bem a tampa do combustível", "Inspecionar tubagens do EVAP", "Repetir teste de prontidão após alguns ciclos"),
            listOf("Check and tighten the fuel cap", "Inspect EVAP hoses", "Re-run readiness after a few drive cycles")),
        "P0455" to e(DtcSeverity.LOW, "Fuga grande no sistema EVAP", "Evaporative emission system leak detected (large leak)",
            "Foi detetada uma fuga grande no sistema de vapores de combustível, frequentemente associada à tampa ou a uma mangueira solta.",
            "A large evaporative emission leak was detected, often associated with the fuel cap or a disconnected hose.",
            listOf("Tampa do depósito ausente/mal fechada", "Mangueira desconectada", "Válvula de purga/ventilação"),
            listOf("Missing/loose fuel cap", "Disconnected hose", "Purge/vent valve"),
            listOf("Verificar tampa e tubagens do EVAP", "Inspecionar válvula de purga", "Limpar códigos apenas após reparação"),
            listOf("Check cap and EVAP hoses", "Inspect purge valve", "Clear codes only after repair")),
        "P0500" to e(DtcSeverity.MEDIUM, "Avaria no sensor de velocidade do veículo", "Vehicle Speed Sensor malfunction",
            "O módulo não recebe um sinal de velocidade plausível de uma ou mais fontes.",
            "The module is not receiving a plausible vehicle speed signal from one or more sources.",
            listOf("Sensor de velocidade/cablagem", "Anel de impulsos ou transmissão", "Módulo ABS/velocidade"),
            listOf("Speed sensor/wiring", "Tone ring or transmission", "ABS/speed module"),
            listOf("Comparar velocidade OBD com GPS (o Road Copilot deteta discrepâncias)", "Inspecionar sensor e cablagem", "Verificar outros módulos relacionados"),
            listOf("Compare OBD speed with GPS (Road Copilot flags discrepancies)", "Inspect sensor and wiring", "Check related modules")),
        "P0562" to e(DtcSeverity.MEDIUM, "Tensão do sistema demasiado baixa", "System voltage low",
            "O módulo registou tensão de alimentação abaixo do funcionamento normal.",
            "The module recorded a supply voltage below normal operating range.",
            listOf("Bateria descarregada ou em fim de vida", "Alternador/carregamento", "Ligações oxidadas ou massa"),
            listOf("Discharged or end-of-life battery", "Alternator/charging", "Corroded connections or ground"),
            listOf("Medir tensão em repouso e com motor a trabalhar", "Testar carregamento e bateria", "Inspecionar terminais e massas"),
            listOf("Measure voltage at rest and with engine running", "Test charging and battery", "Inspect terminals and grounds")),
        "P0563" to e(DtcSeverity.MEDIUM, "Tensão do sistema demasiado alta", "System voltage high",
            "O módulo registou tensão de alimentação acima do funcionamento normal; pode indicar regulação de carga.",
            "The module recorded a supply voltage above normal operating range; may indicate charge regulation.",
            listOf("Regulador do alternador", "Bateria ou ligações", "Carregador externo ligado"),
            listOf("Alternator regulator", "Battery or connections", "External charger connected"),
            listOf("Medir tensão com motor a trabalhar", "Verificar sistema de carregamento", "Evitar cargas elétricas desnecessárias até diagnosticar"),
            listOf("Measure voltage with engine running", "Check charging system", "Avoid unnecessary electrical loads until diagnosed")),
        "P0700" to e(DtcSeverity.MEDIUM, "Pedido de avaria da transmissão", "Transmission Control System malfunction (MIL request)",
            "O módulo da transmissão pediu ao módulo do motor que acenda a luz de avaria; este código indica que existem códigos na transmissão, não qual é a avaria.",
            "The transmission module requested the engine module to illuminate the MIL; this code indicates that transmission codes exist, not which fault it is.",
            listOf("Códigos específicos no módulo da transmissão", "Cablagem CAN entre módulos", "Nível/estado do fluido da transmissão"),
            listOf("Specific codes in the transmission module", "CAN wiring between modules", "Transmission fluid level/condition"),
            listOf("Ler códigos com um equipamento que aceda ao módulo da transmissão", "Verificar nível de fluido se aplicável", "Não assumir uma avaria específica sem esses códigos"),
            listOf("Read codes with a tool that accesses the transmission module", "Check fluid level where applicable", "Do not assume a specific fault without those codes")),
    )

    fun isKnown(code: String): Boolean = entries.containsKey(normalize(code))

    fun normalize(code: String): String = code.trim().uppercase(Locale.ROOT)

    fun explain(code: String, language: String = "pt-PT"): DtcExplanation {
        val normalized = normalize(code)
        val (sysPt, sysEn) = systemOf(normalized)
        val entry = entries[normalized]
        if (entry != null) {
            return DtcExplanation(
                code = normalized, systemPt = sysPt, systemEn = sysEn, titlePt = entry.titlePt, titleEn = entry.titleEn,
                descriptionPt = entry.descPt, descriptionEn = entry.descEn, causesPt = entry.causesPt, causesEn = entry.causesEn,
                nextStepsPt = entry.nextPt, nextStepsEn = entry.nextEn, severity = entry.severity, generic = false,
            )
        }
        val titlePt = "Código genérico do sistema $sysPt"
        val titleEn = "Generic $sysEn code"
        val descPt = "Código $normalized do sistema $sysPt. Esta aplicação não possui uma descrição específica para este código; consulte a documentação do fabricante. O código não identifica por si só um componente avariado."
        val descEn = "Code $normalized in the $sysEn system. This application has no specific description for this code; consult the manufacturer documentation. The code alone does not identify a failed component."
        val nextPt = listOf(
            "Registar o código e o contexto em que ocorreu (condições de condução, outros códigos presentes)",
            "Inspecionar visualmente cablagem e conectores do subsistema",
            "Consultar informação técnica específica do fabricante antes de substituir peças",
        )
        val nextEn = listOf(
            "Record the code and the context (driving conditions, other codes present)",
            "Visually inspect wiring and connectors of the subsystem",
            "Consult manufacturer-specific technical information before replacing parts",
        )
        return if (language.lowercase(Locale.ROOT).startsWith("en")) {
            DtcExplanation(normalized, sysPt, sysEn, titleEn, titleEn, descEn, descEn, nextEn, nextEn, nextEn, nextEn, DtcSeverity.LOW, generic = true)
                .copy(titlePt = titlePt, descriptionPt = descPt, causesPt = emptyList(), nextStepsPt = nextPt)
        } else {
            DtcExplanation(normalized, sysPt, sysEn, titlePt, titleEn, descPt, descEn, emptyList(), emptyList(), nextPt, nextEn, DtcSeverity.LOW, generic = true)
        }
    }
}

// ------------------------------------------------------------------ units and fuel

enum class ConsumptionUnit(val symbol: String) { L_PER_100KM("L/100 km"), KM_PER_L("km/L"), MPG_US("MPG (US)"), MPG_UK("MPG (UK)") }
enum class TemperatureUnit(val symbol: String) { CELSIUS("°C"), FAHRENHEIT("°F") }
enum class TirePressureUnit(val symbol: String) { KPA("kPa"), BAR("bar"), PSI("psi") }

object UnitConverter {
    private const val US_GALLON_LITERS = 3.785411784
    private const val UK_GALLON_LITERS = 4.54609188
    private const val KM_PER_MILE = 1.609344

    fun celsiusToFahrenheit(c: Double): Double = c * 9.0 / 5.0 + 32.0
    fun fahrenheitToCelsius(f: Double): Double = (f - 32.0) * 5.0 / 9.0
    fun kmhToMph(kmh: Double): Double = kmh / KM_PER_MILE
    fun mphToKmh(mph: Double): Double = mph * KM_PER_MILE
    fun kpaToPsi(kpa: Double): Double = kpa / 6.894757293168
    fun psiToKpa(psi: Double): Double = psi * 6.894757293168
    fun kpaToBar(kpa: Double): Double = kpa / 100.0

    /** Converts L/100 km to the requested unit; null for non-positive or non-finite consumption. */
    fun consumptionFromL100(l100: Double, unit: ConsumptionUnit): Double? {
        if (!l100.isFinite() || l100 <= 0.0) return null
        return when (unit) {
            ConsumptionUnit.L_PER_100KM -> l100
            ConsumptionUnit.KM_PER_L -> 100.0 / l100
            ConsumptionUnit.MPG_US -> 100.0 / l100 * US_GALLON_LITERS / KM_PER_MILE
            ConsumptionUnit.MPG_UK -> 100.0 / l100 * UK_GALLON_LITERS / KM_PER_MILE
        }
    }

    fun toL100(value: Double, unit: ConsumptionUnit): Double? {
        if (!value.isFinite() || value <= 0.0) return null
        return when (unit) {
            ConsumptionUnit.L_PER_100KM -> value
            ConsumptionUnit.KM_PER_L -> 100.0 / value
            ConsumptionUnit.MPG_US -> 100.0 * US_GALLON_LITERS / (value * KM_PER_MILE)
            ConsumptionUnit.MPG_UK -> 100.0 * UK_GALLON_LITERS / (value * KM_PER_MILE)
        }
    }

    fun temperatureFromCelsius(c: Double, unit: TemperatureUnit): Double =
        if (unit == TemperatureUnit.CELSIUS) c else celsiusToFahrenheit(c)

    fun pressureFromKpa(kpa: Double, unit: TirePressureUnit): Double = when (unit) {
        TirePressureUnit.KPA -> kpa
        TirePressureUnit.BAR -> kpaToBar(kpa)
        TirePressureUnit.PSI -> kpaToPsi(kpa)
    }

    fun format(value: Double, decimals: Int = 1): String = String.format(Locale.US, "%.${decimals}f", value)
}

/**
 * Fuel estimates. Consumption derived from MAF uses assumed stoichiometric AFR and fuel density;
 * such values are estimates and must be labelled as estimated. Returns null when data is lacking.
 */
class FuelEconomyCalculator(private val fuelType: FuelType = FuelType.PETROL) {
    data class FuelProperties(val afr: Double, val densityGramsPerLiter: Double)

    private val properties: FuelProperties? = when (fuelType) {
        FuelType.PETROL -> FuelProperties(14.7, 745.0)
        FuelType.DIESEL -> FuelProperties(14.5, 832.0)
        FuelType.LPG -> FuelProperties(15.5, 510.0)
        else -> null
    }

    val usesEstimationModel: Boolean get() = properties != null

    /** Fuel volumetric flow (L/h) derived from MAF (g/s). Null when the fuel type lacks a model. */
    fun fuelRateLphFromMaf(mafGps: Double): Double? {
        val p = properties ?: return null
        if (!mafGps.isFinite() || mafGps < 0.0) return null
        val fuelGramsPerSecond = mafGps / p.afr
        return fuelGramsPerSecond * 3600.0 / p.densityGramsPerLiter
    }

    /** Instantaneous L/100 km from fuel rate (L/h) and speed (km/h). Null below 5 km/h. */
    fun consumptionL100(fuelRateLph: Double?, speedKmh: Double?): Double? {
        if (fuelRateLph == null || speedKmh == null) return null
        if (!fuelRateLph.isFinite() || !speedKmh.isFinite() || fuelRateLph < 0.0 || speedKmh < 5.0) return null
        return fuelRateLph / speedKmh * 100.0
    }

    fun rangeKm(fuelLevelPercent: Double?, tankCapacityLiters: Double?, averageConsumptionL100: Double?): Double? {
        if (fuelLevelPercent == null || tankCapacityLiters == null || averageConsumptionL100 == null) return null
        if (fuelLevelPercent !in 0.0..100.0 || tankCapacityLiters <= 0.0 || averageConsumptionL100 <= 0.0) return null
        val liters = fuelLevelPercent / 100.0 * tankCapacityLiters
        return liters / averageConsumptionL100 * 100.0
    }

    fun fuelCost(liters: Double?, pricePerLiter: Double?): Double? {
        if (liters == null || pricePerLiter == null) return null
        if (!liters.isFinite() || !pricePerLiter.isFinite() || liters < 0.0 || pricePerLiter < 0.0) return null
        return liters * pricePerLiter
    }

    /** Accumulates fuel used and distance moved from periodic fuel-rate samples. */
    class TripAccumulator {
        private var fuelLiters = 0.0
        private var distanceKm = 0.0
        private var movingSeconds = 0.0

        /** Feeds a sample; [dtSeconds] is the time since the previous sample. */
        @Synchronized
        fun add(fuelRateLph: Double, speedKmh: Double, dtSeconds: Double): Double? {
            if (!fuelRateLph.isFinite() || !speedKmh.isFinite() || fuelRateLph < 0.0 || speedKmh < 0.0 || dtSeconds <= 0.0) return null
            fuelLiters += fuelRateLph * dtSeconds / 3600.0
            distanceKm += speedKmh * dtSeconds / 3600.0
            movingSeconds += dtSeconds
            return if (distanceKm > 0.05) fuelLiters / distanceKm * 100.0 else null
        }

        @Synchronized
        fun averageL100(): Double? = if (distanceKm > 0.05) fuelLiters / distanceKm * 100.0 else null
        @Synchronized
        fun fuelLiters(): Double = fuelLiters
        @Synchronized
        fun distanceKm(): Double = distanceKm
        @Synchronized
        fun movingSeconds(): Double = movingSeconds
        @Synchronized
        fun reset() { fuelLiters = 0.0; distanceKm = 0.0; movingSeconds = 0.0 }
    }
}

// ------------------------------------------------------------------ speed source management

enum class SpeedSourcePreference { PREFER_OBD, PREFER_GPS }
enum class SpeedSource { OBD, GPS, NONE }

data class SpeedReading(val speedKmh: Double?, val timestampMillis: Long)

data class SpeedState(
    val activeSpeedKmh: Double?,
    val activeSource: SpeedSource,
    val gpsSpeedKmh: Double?,
    val obdSpeedKmh: Double?,
    val fallbackReason: String? = null,
    val discrepancy: Boolean = false,
    val discrepancyKmh: Double? = null,
    val evaluatedAtMillis: Long,
) {
    val gpsFresh: Boolean get() = false
}

/**
 * Combines GPS and OBD speed without silently substituting one for the other: the active source is
 * always reported, fallbacks carry a reason, and disagreements are flagged while both readings stay visible.
 */
class SpeedSourceManager(
    private val preference: SpeedSourcePreference = SpeedSourcePreference.PREFER_OBD,
    private val staleAfterMs: Long = 3_000,
    private val discrepancyAbsoluteKmh: Double = 5.0,
    private val discrepancyRelative: Double = 0.10,
) {
    private var gps: SpeedReading? = null
    private var obd: SpeedReading? = null
    private var lastGpsAt = 0L
    private var lastObdAt = 0L
    private var disconnectedAt: Long? = null

    var state: SpeedState = SpeedState(null, SpeedSource.NONE, null, null, null, false, null, 0L)
        private set

    @Synchronized
    fun onGps(reading: SpeedReading) {
        gps = reading
        lastGpsAt = reading.timestampMillis
        recompute(reading.timestampMillis)
    }

    @Synchronized
    fun onObd(reading: SpeedReading) {
        obd = reading
        lastObdAt = reading.timestampMillis
        disconnectedAt = null
        recompute(reading.timestampMillis)
    }

    @Synchronized
    fun onObdDisconnected(timestampMillis: Long) {
        disconnectedAt = timestampMillis
        obd = null
        lastObdAt = timestampMillis
        recompute(timestampMillis)
    }

    /** Re-evaluates staleness at [nowMillis]; call periodically even when no new readings arrive. */
    @Synchronized
    fun tick(nowMillis: Long) {
        if (nowMillis >= lastGpsAt) recompute(nowMillis)
    }

    private fun fresh(reading: SpeedReading?, lastAt: Long, now: Long): Double? {
        if (reading == null) return null
        if (now - lastAt > staleAfterMs) return null
        return reading.speedKmh?.takeIf { it.isFinite() && it >= 0.0 }
    }

    private fun recompute(now: Long) {
        val gpsSpeed = fresh(gps, lastGpsAt, now)
        val obdSpeed = fresh(obd, lastObdAt, now)
        val gpsAge = if (gpsSpeed != null) now - lastGpsAt else null
        val obdAge = if (obdSpeed != null) now - lastObdAt else null
        val gpsAvailable = gpsSpeed != null && gpsAge != null && gpsAge >= 0
        val obdAvailable = obdSpeed != null && obdAge != null && obdAge >= 0

        var discrepancy = false
        var discrepancyKmh: Double? = null
        if (gpsAvailable && obdAvailable) {
            val diff = abs(gpsSpeed!! - obdSpeed!!)
            discrepancyKmh = diff
            val threshold = max(discrepancyAbsoluteKmh, discrepancyRelative * max(gpsSpeed, obdSpeed))
            discrepancy = diff > threshold
        }

        val activeSource: SpeedSource
        val activeSpeed: Double?
        var reason: String? = null
        if (preference == SpeedSourcePreference.PREFER_OBD) {
            when {
                obdAvailable -> { activeSource = SpeedSource.OBD; activeSpeed = obdSpeed }
                gpsAvailable -> {
                    activeSource = SpeedSource.GPS; activeSpeed = gpsSpeed
                    reason = if (disconnectedAt != null || obd != null) "OBD_SPEED_UNAVAILABLE_FALLBACK_GPS" else "OBD_NOT_CONNECTED_FALLBACK_GPS"
                }
                else -> { activeSource = SpeedSource.NONE; activeSpeed = null; reason = "NO_SPEED_SOURCE" }
            }
        } else {
            when {
                gpsAvailable -> { activeSource = SpeedSource.GPS; activeSpeed = gpsSpeed }
                obdAvailable -> { activeSource = SpeedSource.OBD; activeSpeed = obdSpeed; reason = "GPS_SPEED_UNAVAILABLE_FALLBACK_OBD" }
                else -> { activeSource = SpeedSource.NONE; activeSpeed = null; reason = "NO_SPEED_SOURCE" }
            }
        }
        state = SpeedState(
            activeSpeedKmh = activeSpeed, activeSource = activeSource, gpsSpeedKmh = gpsSpeed, obdSpeedKmh = obdSpeed,
            fallbackReason = reason, discrepancy = discrepancy, discrepancyKmh = discrepancyKmh, evaluatedAtMillis = now,
        )
    }
}

// ------------------------------------------------------------------ OBD polling scheduler

/**
 * Priority-aware round-robin polling scheduler. Each supported parameter has its own refresh
 * interval; the adapter is never asked for unsupported parameters. Polling slows down
 * automatically when measured bus latency is high.
 */
class PollingScheduler(
    private val definitions: List<PidDefinition> = PidRegistry.definitions,
    private val minCommandIntervalMs: Long = 60,
) {
    private val byParameter = definitions.associateBy { it.parameter }
    private var supported: Set<ParameterId> = emptySet()
    private val lastPolled = HashMap<ParameterId, Long>()
    private var intervalScale: Double = 1.0
    var lastBusLatencyMs: Double = 0.0
        private set

    fun configure(supportedParameters: Set<ParameterId>, nowMillis: Long) {
        supported = supportedParameters.filter { it in byParameter }.toSet()
        lastPolled.clear()
        // Due immediately: pretend each was polled one interval ago.
        for (p in supported) lastPolled[p] = nowMillis - effectiveInterval(byParameter.getValue(p))
    }

    fun supportedParameters(): Set<ParameterId> = supported

    fun isSupported(parameter: ParameterId): Boolean = parameter in supported

    fun onBusLatency(latencyMs: Double) {
        if (!latencyMs.isFinite() || latencyMs < 0.0) return
        lastBusLatencyMs = latencyMs
        intervalScale = (latencyMs / 40.0).coerceIn(1.0, 6.0)
    }

    fun effectiveInterval(definition: PidDefinition): Long =
        maxOf(definition.refreshIntervalMs, (definition.refreshIntervalMs * intervalScale).toLong(), minCommandIntervalMs)

    fun dueAt(parameter: ParameterId): Long {
        val def = byParameter[parameter] ?: return Long.MAX_VALUE
        return (lastPolled[parameter] ?: 0L) + effectiveInterval(def)
    }

    /** The parameter that should be polled next (most overdue first, then priority). */
    fun nextDue(nowMillis: Long): PidDefinition? {
        if (supported.isEmpty()) return null
        val candidates = supported.mapNotNull { byParameter[it] }.filter { dueAt(it.parameter) <= nowMillis }
        return candidates.minWithOrNull(
            compareBy<PidDefinition>({ dueAt(it.parameter) }, { it.priority }, { it.pid }),
        )
    }

    /** Earliest time at which any supported parameter becomes due; null when nothing is supported. */
    fun nextDueTimeMillis(): Long? = supported.minOfOrNull { dueAt(it) }

    fun dueParameters(nowMillis: Long): List<PidDefinition> =
        supported.mapNotNull { byParameter[it] }.filter { dueAt(it.parameter) <= nowMillis }
            .sortedWith(compareBy<PidDefinition>({ dueAt(it.parameter) }, { it.priority }, { it.pid }))

    fun markPolled(parameter: ParameterId, timestampMillis: Long) {
        lastPolled[parameter] = timestampMillis
    }

    fun markUnsupported(parameter: ParameterId) {
        supported = supported - parameter
        lastPolled.remove(parameter)
    }
}
