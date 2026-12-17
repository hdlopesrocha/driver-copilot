package com.roadcopilot.vehicle

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

/** Definition of a Mode 01 parameter with SAE J1979 decoding and validation bounds. */
data class PidDefinition(
    val parameter: ParameterId,
    val pid: Int,
    val dataBytes: Int,
    val unit: ParameterUnit,
    val minValue: Double,
    val maxValue: Double,
    val refreshIntervalMs: Long,
    val priority: Int,
    val formula: String,
    val mode: Int = 1,
    val decode: (IntArray) -> Double,
) {
    val command: String get() = String.format(Locale.US, "%02X%02X", mode, pid)
}

/** Registry of standardized OBD-II Mode 01 PIDs. */
object PidRegistry {
    private fun d(parameter: ParameterId, pid: Int, bytes: Int, min: Double, max: Double, refreshMs: Long, priority: Int, formula: String, decode: (IntArray) -> Double) =
        PidDefinition(parameter, pid, bytes, parameter.unit, min, max, refreshMs, priority, formula, decode = decode)

    val definitions: List<PidDefinition> = listOf(
        d(ParameterId.ENGINE_LOAD, 0x04, 1, 0.0, 100.0, 300, 4, "A*100/255") { a -> a[0] * 100.0 / 255.0 },
        d(ParameterId.COOLANT_TEMPERATURE, 0x05, 1, -40.0, 215.0, 3_000, 7, "A-40") { a -> a[0] - 40.0 },
        d(ParameterId.STFT_BANK1, 0x06, 1, -100.0, 99.3, 1_000, 12, "(A-128)*100/128") { a -> (a[0] - 128) * 100.0 / 128.0 },
        d(ParameterId.LTFT_BANK1, 0x07, 1, -100.0, 99.3, 1_500, 12, "(A-128)*100/128") { a -> (a[0] - 128) * 100.0 / 128.0 },
        d(ParameterId.INTAKE_MANIFOLD_PRESSURE, 0x0B, 1, 0.0, 255.0, 500, 6, "A") { a -> a[0].toDouble() },
        d(ParameterId.ENGINE_RPM, 0x0C, 2, 0.0, 12_000.0, 200, 1, "(256A+B)/4") { a -> (256 * a[0] + a[1]) / 4.0 },
        d(ParameterId.VEHICLE_SPEED, 0x0D, 1, 0.0, 300.0, 200, 1, "A") { a -> a[0].toDouble() },
        d(ParameterId.TIMING_ADVANCE, 0x0E, 1, -64.0, 63.5, 1_000, 14, "A/2-64") { a -> a[0] / 2.0 - 64.0 },
        d(ParameterId.INTAKE_AIR_TEMPERATURE, 0x0F, 1, -40.0, 215.0, 3_000, 10, "A-40") { a -> a[0] - 40.0 },
        d(ParameterId.MAF, 0x10, 2, 0.0, 655.35, 500, 5, "(256A+B)/100") { a -> (256 * a[0] + a[1]) / 100.0 },
        d(ParameterId.THROTTLE_POSITION, 0x11, 1, 0.0, 100.0, 250, 2, "A*100/255") { a -> a[0] * 100.0 / 255.0 },
        d(ParameterId.RUN_TIME, 0x1F, 2, 0.0, 65_535.0, 5_000, 20, "256A+B") { a -> (256 * a[0] + a[1]).toDouble() },
        d(ParameterId.DISTANCE_WITH_MIL, 0x21, 2, 0.0, 65_535.0, 30_000, 20, "256A+B") { a -> (256 * a[0] + a[1]).toDouble() },
        d(ParameterId.FUEL_RAIL_PRESSURE_RELATIVE, 0x22, 2, 0.0, 800.0, 1_000, 15, "(256A+B)*0.079") { a -> (256 * a[0] + a[1]) * 0.079 },
        d(ParameterId.FUEL_RAIL_PRESSURE_GAUGE, 0x23, 2, 0.0, 200_000.0, 1_000, 15, "(256A+B)*10") { a -> (256 * a[0] + a[1]) * 10.0 },
        d(ParameterId.FUEL_LEVEL, 0x2F, 1, 0.0, 100.0, 5_000, 11, "A*100/255") { a -> a[0] * 100.0 / 255.0 },
        d(ParameterId.BAROMETRIC_PRESSURE, 0x33, 1, 0.0, 255.0, 10_000, 20, "A") { a -> a[0].toDouble() },
        d(ParameterId.CATALYST_TEMPERATURE, 0x3C, 2, -40.0, 6_000.0, 3_000, 18, "(256A+B)/10-40") { a -> (256 * a[0] + a[1]) / 10.0 - 40.0 },
        d(ParameterId.CONTROL_MODULE_VOLTAGE, 0x42, 2, 0.0, 40.0, 1_000, 8, "(256A+B)/1000") { a -> (256 * a[0] + a[1]) / 1000.0 },
        d(ParameterId.ABSOLUTE_LOAD, 0x43, 2, 0.0, 25_700.0, 500, 9, "(256A+B)*100/255") { a -> (256 * a[0] + a[1]) * 100.0 / 255.0 },
        d(ParameterId.COMMANDED_EQUIVALENCE_RATIO, 0x44, 2, 0.0, 2.0, 1_000, 16, "(256A+B)/32768") { a -> (256 * a[0] + a[1]) / 32768.0 },
        d(ParameterId.RELATIVE_THROTTLE_POSITION, 0x45, 1, 0.0, 100.0, 500, 6, "A*100/255") { a -> a[0] * 100.0 / 255.0 },
        d(ParameterId.AMBIENT_AIR_TEMPERATURE, 0x46, 1, -40.0, 215.0, 10_000, 19, "A-40") { a -> a[0] - 40.0 },
        d(ParameterId.ACCELERATOR_PEDAL_D, 0x49, 1, 0.0, 100.0, 250, 3, "A*100/255") { a -> a[0] * 100.0 / 255.0 },
        d(ParameterId.ACCELERATOR_PEDAL_E, 0x4A, 1, 0.0, 100.0, 250, 3, "A*100/255") { a -> a[0] * 100.0 / 255.0 },
        d(ParameterId.ACCELERATOR_PEDAL_F, 0x4B, 1, 0.0, 100.0, 250, 3, "A*100/255") { a -> a[0] * 100.0 / 255.0 },
        d(ParameterId.FUEL_RAIL_ABSOLUTE_PRESSURE, 0x59, 2, 0.0, 200_000.0, 1_000, 15, "(256A+B)*10") { a -> (256 * a[0] + a[1]) * 10.0 },
        d(ParameterId.HYBRID_BATTERY_LIFE, 0x5B, 1, 0.0, 100.0, 5_000, 16, "A*100/255") { a -> a[0] * 100.0 / 255.0 },
        d(ParameterId.ENGINE_OIL_TEMPERATURE, 0x5C, 1, -40.0, 215.0, 3_000, 8, "A-40") { a -> a[0] - 40.0 },
        d(ParameterId.ENGINE_FUEL_RATE, 0x5E, 2, 0.0, 3_276.75, 500, 9, "(256A+B)/20") { a -> (256 * a[0] + a[1]) / 20.0 },
        d(ParameterId.DRIVER_DEMAND_TORQUE, 0x61, 1, -125.0, 125.0, 500, 10, "A-125") { a -> a[0] - 125.0 },
        d(ParameterId.ACTUAL_ENGINE_TORQUE, 0x62, 1, -125.0, 125.0, 500, 10, "A-125") { a -> a[0] - 125.0 },
        d(ParameterId.ENGINE_REFERENCE_TORQUE, 0x63, 2, 0.0, 65_535.0, 10_000, 20, "256A+B") { a -> (256 * a[0] + a[1]).toDouble() },
    )

    val byParameter: Map<ParameterId, PidDefinition> = definitions.associateBy { it.parameter }
    val byPid: Map<Int, PidDefinition> = definitions.associateBy { it.pid }

    fun isSupported(pid: Int, supportedPids: Set<Int>): Boolean = pid in supportedPids

    /** Decodes the four-bitmask bytes of PIDs 0100/0120/... into the set of supported PIDs. */
    fun decodeSupportedPids(basePid: Int, data: IntArray): Set<Int> {
        require(data.size >= 4) { "PID support response needs 4 data bytes" }
        val result = LinkedHashSet<Int>()
        var index = 0
        for (byteIndex in 0 until 4) {
            for (bit in 7 downTo 0) {
                if ((data[byteIndex] shr bit) and 1 == 1) result.add(basePid + 1 + index)
                index++
            }
        }
        return result
    }
}

// ------------------------------------------------------------------ ELM327 transport & parser

interface Elm327Transport {
    val isOpen: Boolean
    suspend fun open()
    suspend fun write(data: ByteArray)
    /** Suspends until at least one byte is available or [timeoutMs] elapses; null on timeout/EOF. */
    suspend fun read(timeoutMs: Long): ByteArray?
    suspend fun close()
}

sealed interface ElmParseResult {
    /** [payload] is the frame content after the response mode byte (e.g. for mode 01: PID, data...). */
    data class Data(val mode: Int, val payload: List<Int>, val raw: String) : ElmParseResult
    data class NoData(val raw: String) : ElmParseResult
    data class Error(val kind: ObdErrorKind, val raw: String) : ElmParseResult
}

/**
 * Parser for ELM327 ASCII responses. Handles:
 *  - headerless responses (`41 0C 1A F8`),
 *  - 11-bit and 29-bit CAN frames with ISO-TP single and multi-frame responses (`7E8 04 41 0C 1A F8`),
 *  - legacy ISO 9141 / J1850 frames with 3-byte header and trailing checksum (`48 6B 10 41 0C 1A F8 5A`),
 *  - concatenated hex without spaces (`410C1AF8`),
 *  - adapter notices and error messages.
 */
object Elm327Parser {
    fun detectError(raw: String): ObdErrorKind? {
        val text = raw.uppercase(Locale.ROOT)
        return when {
            text.contains("UNABLE TO CONNECT") -> ObdErrorKind.UNABLE_TO_CONNECT
            text.contains("BUS INIT") && text.contains("ERROR") -> ObdErrorKind.BUS_INIT_ERROR
            text.contains("CAN ERROR") -> ObdErrorKind.CAN_ERROR
            text.contains("NO DATA") -> ObdErrorKind.NO_DATA
            Regex("""(^|\s)STOPPED(\s|$)""").containsMatchIn(text) -> ObdErrorKind.STOPPED
            Regex("""(^|\s)\?(\s|$)""").containsMatchIn(text) || text.contains("UNKNOWN") -> ObdErrorKind.UNKNOWN_COMMAND
            text.contains("TIMEOUT") -> ObdErrorKind.TIMEOUT
            text.contains("ERROR") || text.contains("LV RESET") || text.contains("BUFFER FULL") || text.contains("FB ERROR") || text.contains("DATA ERROR") || text.contains("ACT ALERT") ->
                ObdErrorKind.ADAPTER_ERROR
            else -> null
        }
    }

    private data class RawFrame(val header: String?, val bytes: List<Int>)

    /** Splits a line into optional header and raw bytes. Returns null for non-data lines. */
    private fun parseLine(line: String): RawFrame? {
        var text = line.trim().removePrefix(">").trim()
        if (text.isEmpty()) return null
        val upper = text.uppercase(Locale.ROOT)
        if (listOf("SEARCHING", "BUS INIT", "OK", "ELM327", "STN", "UNABLE", "CAN ERROR", "NO DATA", "STOPPED", "ERROR", "LV RESET", "BUFFER FULL", "DATA ERROR", "FB ERROR", "ACT ALERT", "TIMEOUT").any { upper.contains(it) }) return null
        if (upper == "?" || upper.startsWith("AT") || upper.startsWith(">AT")) return null
        text = text.replace(Regex("""^\s*\d+:\s*"""), "").trim()
        val tokens = text.split(Regex("""\s+""")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        // Case 1: CAN header token (3 hex chars for 11-bit, 8 for 29-bit) followed by byte tokens.
        if (tokens.size >= 2 && (tokens[0].length == 3 || tokens[0].length == 8) && tokens[0].all { it.isHexDigit() }) {
            val bytes = ArrayList<Int>()
            for (i in 1 until tokens.size) {
                val t = tokens[i]
                if (t.length == 2 && t.all { it.isHexDigit() }) {
                    bytes.add(t.toInt(16))
                } else if (t.length == 2 && t.endsWith(":")) {
                    // ignore stray line numbers like "0:"
                } else if (t.length == 1 && t[0].isHexDigit()) {
                    bytes.add(t.toInt(16))
                } else if (t.length % 2 == 0 && t.length > 2 && t.all { it.isHexDigit() }) {
                    var k = 0
                    while (k + 1 < t.length) { bytes.add(t.substring(k, k + 2).toInt(16)); k += 2 }
                } else return null
            }
            // Legacy header + data lines start with 3-byte header: e.g. "48 6B 10 41 ..." are already split into byte tokens.
            return RawFrame(tokens[0].uppercase(Locale.ROOT), bytes)
        }
        // Case 2: legacy 3-byte header space separated: 48 6B 10 41 0C 1A F8 5A
        if (tokens.size >= 5 && tokens[0].length == 2 && tokens[1].length == 2 && tokens[2].length == 2 &&
            tokens.all { it.length == 1 || it.length == 2 } && tokens.all { t -> t.all { c -> c.isHexDigit() } }
        ) {
            val bytes = tokens.map { it.toInt(16) }
            // Distinguish legacy header (data mode 0x41..0x4A at index 3) from headerless data.
            if (bytes.size >= 5 && bytes[3] in 0x41..0x4A) {
                val payload = bytes.subList(3, bytes.size - 1) // drop trailing checksum
                return RawFrame("LEGACY:" + tokens.subList(0, 3).joinToString(""), payload)
            }
            return RawFrame(null, bytes)
        }
        // Case 3: headerless byte tokens or a concatenated hex string.
        if (tokens.all { t -> (t.length == 1 || t.length == 2) && t.all { c -> c.isHexDigit() } }) {
            return RawFrame(null, tokens.map { it.toInt(16) })
        }
        if (tokens.size == 1 && tokens[0].length % 2 == 0 && tokens[0].length >= 4 && tokens[0].all { it.isHexDigit() }) {
            val bytes = (0 until tokens[0].length step 2).map { tokens[0].substring(it, it + 2).toInt(16) }
            return RawFrame(null, bytes)
        }
        return null
    }

    private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    private data class Pending(val header: String, val totalLength: Int, val bytes: MutableList<Int>)

    /** Extracts all mode-response payloads (excluding the mode byte) from a raw adapter response. */
    fun extractPayloads(raw: String, expectedMode: Int): List<List<Int>> {
        val payloads = ArrayList<List<Int>>()
        var pending: Pending? = null
        val responseMode = expectedMode + 0x40
        for (line in raw.split('\n', '\r')) {
            val frame = parseLine(line) ?: continue
            val header = frame.header
            val bytes = frame.bytes
            if (bytes.isEmpty()) continue
            if (header != null && header.startsWith("LEGACY:")) {
                if (bytes.isNotEmpty() && bytes[0] == responseMode) payloads.add(bytes.drop(1))
                continue
            }
            if (header != null) {
                // CAN frame with ISO-TP PCI byte.
                val pci = bytes[0]
                val frameType = pci and 0xF0
                val current = pending
                if (frameType == 0x00) {
                    val len = pci and 0x0F
                    val data = bytes.drop(1).take(len)
                    if (data.isNotEmpty() && data[0] == responseMode) payloads.add(data.drop(1))
                } else if (frameType == 0x10) {
                    if (bytes.size < 2) continue
                    val total = ((pci and 0x0F) shl 8) or bytes[1]
                    if (total <= 0 || total > 4095) continue
                    val buf = ArrayList<Int>()
                    buf.addAll(bytes.drop(2))
                    pending = Pending(header, total, buf)
                    if (buf.size >= total) {
                        val data = buf.take(total)
                        if (data.isNotEmpty() && data[0] == responseMode) payloads.add(data.drop(1))
                        pending = null
                    }
                } else if (frameType == 0x20) {
                    if (current != null && current.header == header) {
                        val remaining = current.totalLength - current.bytes.size
                        current.bytes.addAll(bytes.drop(1).take(remaining.coerceAtLeast(0)))
                        if (current.bytes.size >= current.totalLength) {
                            val data = current.bytes.take(current.totalLength)
                            if (data.isNotEmpty() && data[0] == responseMode) payloads.add(data.drop(1))
                            pending = null
                        }
                    }
                }
                continue
            }
            // Headerless payload.
            if (bytes[0] == responseMode) payloads.add(bytes.drop(1))
        }
        return payloads
    }

    /** Parses the first matching payload for [expectedMode] (and optional PID). */
    fun parse(raw: String, expectedMode: Int, expectedPid: Int? = null): ElmParseResult {
        val error = detectError(raw)
        val payloads = extractPayloads(raw, expectedMode).filter { payload ->
            expectedMode != 1 || expectedPid == null || (payload.isNotEmpty() && payload[0] == expectedPid)
        }
        return when {
            payloads.isNotEmpty() -> ElmParseResult.Data(expectedMode, payloads.first(), raw)
            error == ObdErrorKind.NO_DATA -> ElmParseResult.NoData(raw)
            error != null -> ElmParseResult.Error(error, raw)
            else -> ElmParseResult.Error(ObdErrorKind.MALFORMED, raw)
        }
    }

    fun parseVoltage(raw: String): Double? = Regex("""(\d{1,2}\.\d)\s*V""").find(raw)?.groupValues?.get(1)?.toDoubleOrNull()

    fun parseProtocolCode(raw: String): String? {
        val cleaned = raw.replace(">", " ").trim().uppercase(Locale.ROOT)
        val match = Regex("""(?:A)?([0-9A-C])\b""").find(cleaned) ?: return null
        return match.groupValues[1]
    }

    fun describeProtocol(code: String?): Pair<String, Boolean> {
        val c = code?.trim()?.uppercase(Locale.ROOT)?.lastOrNull() ?: return "Desconhecido" to false
        val name = when (c) {
            '1' -> "SAE J1850 PWM"
            '2' -> "SAE J1850 VPW"
            '3' -> "ISO 9141-2"
            '4' -> "ISO 14230-4 KWP (5 baud)"
            '5' -> "ISO 14230-4 KWP (fast)"
            '6' -> "ISO 15765-4 CAN (11 bit, 500 kbaud)"
            '7' -> "ISO 15765-4 CAN (29 bit, 500 kbaud)"
            '8' -> "ISO 15765-4 CAN (11 bit, 250 kbaud)"
            '9' -> "ISO 15765-4 CAN (29 bit, 250 kbaud)"
            'A' -> "SAE J1939 CAN (29 bit, 250 kbaud)"
            'B' -> "USER1 CAN"
            'C' -> "USER2 CAN"
            else -> "Protocolo $c"
        }
        return name to (c in "6789ABC")
    }

    fun parseAdapterIdentifier(raw: String): String {
        val line = raw.split('\n', '\r').map { it.trim().removePrefix(">").trim() }.firstOrNull { it.isNotEmpty() } ?: "ELM327"
        return line.take(64)
    }
}

// ------------------------------------------------------------------ DTC codec

object DtcCodec {
    /** Decodes two DTC bytes (e.g. 0x01 0x33 -> P0133). Returns null for the 0000 empty slot. */
    fun decodeDtc(high: Int, low: Int): String? {
        if (high == 0 && low == 0) return null
        val system = "PCBU"[(high shr 6) and 0x03]
        val digit1 = (high shr 4) and 0x03
        val digit2 = high and 0x0F
        return String.format(Locale.US, "%s%d%X%02X", system, digit1, digit2, low and 0xFF)
    }

    /** Encodes a DTC string such as "P0133" or "C0035" into its two bytes. */
    fun encodeDtc(code: String): Pair<Int, Int>? {
        val c = code.trim().uppercase(Locale.ROOT)
        if (!Regex("""[PCBU][0-3][0-9A-F]{3}""").matches(c)) return null
        val system = "PCBU".indexOf(c[0])
        val d1 = c[1] - '0'
        val d2 = c[2].digitToInt(16)
        val low = c.substring(3, 5).toInt(16)
        val high = (system shl 6) or (d1 shl 4) or d2
        return high to low
    }

    /**
     * Decodes DTC payload bytes (everything after the response mode byte). CAN responses begin
     * with a DTC count byte; legacy ISO/J1850 responses do not.
     */
    fun decodePayload(payloadAfterMode: List<Int>, isCan: Boolean, kind: DtcKind): List<DtcRecord> {
        if (payloadAfterMode.isEmpty()) return emptyList()
        val limit: Int
        val body: List<Int>
        if (isCan) {
            limit = payloadAfterMode[0].coerceIn(0, 127)
            body = payloadAfterMode.drop(1)
        } else {
            limit = Int.MAX_VALUE
            body = payloadAfterMode
        }
        val result = ArrayList<DtcRecord>()
        var i = 0
        var count = 0
        while (i + 1 < body.size && count < limit) {
            val code = decodeDtc(body[i], body[i + 1])
            i += 2
            if (code != null) {
                val record = DtcRecord(code, kind)
                if (record !in result) result.add(record)
                count++
            }
        }
        return result
    }

    private val continuous = listOf(
        Triple("misfire", "Falhas de combustão", "Misfire"),
        Triple("fuel_system", "Sistema de combustível", "Fuel system"),
        Triple("components", "Componentes abrangentes", "Comprehensive components"),
    )
    private val sparkMonitors = listOf(
        Triple("catalyst", "Catalisador", "Catalyst"),
        Triple("heated_catalyst", "Catalisador aquecido", "Heated catalyst"),
        Triple("evap", "Sistema evaporativo", "Evaporative system"),
        Triple("secondary_air", "Ar secundário", "Secondary air system"),
        Triple("ac_refrigerant", "Refrigerante do A/C", "A/C refrigerant"),
        Triple("o2_sensor", "Sensor de oxigénio", "Oxygen sensor"),
        Triple("o2_heater", "Aquecimento do sensor de O2", "Oxygen sensor heater"),
        Triple("egr", "Sistema EGR / VVT", "EGR / VVT system"),
    )
    private val compressionMonitors = listOf(
        Triple("nmhc_catalyst", "Catalisador NMHC", "NMHC catalyst"),
        Triple("nox_scr", "Pós-tratamento NOx/SCR", "NOx / SCR aftertreatment"),
        Triple("", "", ""),
        Triple("boost_pressure", "Sistema de sobrealimentação", "Boost pressure system"),
        Triple("", "", ""),
        Triple("exhaust_gas_sensor", "Sensor de gases de escape", "Exhaust gas sensor"),
        Triple("pm_filter", "Filtro de partículas", "PM filter"),
        Triple("egr_vvt", "Sistema EGR / VVT", "EGR / VVT system"),
    )

    /** Decodes PID 01 (four bytes A B C D) per SAE J1979. */
    fun decodeMonitorStatus(bytes: List<Int>): MonitorStatus? {
        if (bytes.size < 4) return null
        val a = bytes[0] and 0xFF
        val b = bytes[1] and 0xFF
        val c = bytes[2] and 0xFF
        val d = bytes[3] and 0xFF
        val compression = (b and 0x08) != 0
        val monitors = ArrayList<ReadinessMonitor>()
        continuous.forEachIndexed { i, (key, pt, en) ->
            val supported = ((b shr i) and 1) == 1
            val incomplete = ((b shr (i + 4)) and 1) == 1
            monitors.add(ReadinessMonitor(key, pt, en, supported, complete = !incomplete))
        }
        val names = if (compression) compressionMonitors else sparkMonitors
        names.forEachIndexed { i, (key, pt, en) ->
            if (key.isEmpty()) return@forEachIndexed
            val supported = ((c shr i) and 1) == 1
            val complete = ((d shr i) and 1) == 1
            monitors.add(ReadinessMonitor(key, pt, en, supported, complete))
        }
        return MonitorStatus(
            milOn = (a and 0x80) != 0,
            dtcCount = a and 0x7F,
            compressionIgnition = compression,
            monitors = monitors,
            rawBytes = bytes.take(4),
        )
    }
}

// ------------------------------------------------------------------ ELM327 client

/**
 * High-level ELM327 client. Serializes all adapter access, initializes the adapter, discovers
 * supported PIDs and executes queries with timeouts and retries. Works with any [Elm327Transport].
 */
class Elm327Client(
    private val transport: Elm327Transport,
    private val commandTimeoutMs: Long = 3_000,
    private val initTimeoutMs: Long = 8_000,
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    private val mutex = Mutex()

    @Volatile
    var adapterInfo: AdapterInfo? = null
        private set

    @Volatile
    var isCan: Boolean = true
        private set

    suspend fun initialize(): AdapterInfo {
        if (!transport.isOpen) transport.open()
        adapterInfo = null
        send("ATZ", 8_000, 0)
        send("ATE0", 2_000, 0)
        send("ATL0", 2_000, 0)
        send("ATS1", 2_000, 0)
        send("ATH1", 2_000, 0)
        send("ATSP0", 2_000, 0)
        val identifier = Elm327Parser.parseAdapterIdentifier(send("ATI", 2_000, 0))
        val protocolRaw = send("ATDPN", 2_000, 0)
        val protocolCode = Elm327Parser.parseProtocolCode(protocolRaw)
        val (protocolName, can) = Elm327Parser.describeProtocol(protocolCode)
        isCan = can
        val voltage = Elm327Parser.parseVoltage(send("ATRV", 2_000, 0))
        val supported = readSupportedPidsInternalLocked()
        val info = AdapterInfo(
            identifier = identifier,
            firmware = Regex("""v?(\d+\.\d+)""").find(identifier)?.value,
            voltage = voltage,
            protocolCode = protocolCode,
            protocolName = protocolName,
            isCan = can,
            supportedPids = supported,
            isSimulated = false,
        )
        adapterInfo = info
        return info
    }

    /** Raw AT/OBD command exchange. Returns the raw response text including trailing prompt. */
    suspend fun command(command: String, timeoutMs: Long = commandTimeoutMs, retries: Int = 0): String = mutex.withLock {
        send(command, timeoutMs, retries)
    }

    private suspend fun send(command: String, timeoutMs: Long, retries: Int): String {
        check(transport.isOpen) { "Transport is not open" }
        var last = ""
        repeat(retries + 1) {
            transport.write((command.trim() + "\r").toByteArray(Charsets.US_ASCII))
            val sb = StringBuilder()
            val deadline = now() + timeoutMs
            while (true) {
                val remaining = deadline - now()
                if (remaining <= 0) break
                val chunk = transport.read(remaining) ?: break
                if (chunk.isEmpty()) break
                sb.append(String(chunk, Charsets.US_ASCII))
                if (sb.contains(">")) break
            }
            last = sb.toString()
            if (last.isNotBlank() && last.contains(">")) return last
            if (last.isNotBlank() && !last.contains("TIMEOUT") && Elm327Parser.detectError(last) != null) return last
        }
        return last
    }

    private suspend fun readSupportedPidsInternalLocked(): Set<Int> {
        val supported = LinkedHashSet<Int>()
        var base = 0x00
        while (base <= 0xE0) {
            val raw = send(String.format(Locale.US, "01%02X", base), commandTimeoutMs, 1)
            val parsed = Elm327Parser.parse(raw, 1, base)
            if (parsed !is ElmParseResult.Data) break
            val data = parsed.payload.drop(1).take(4).toIntArray()
            if (data.size < 4) break
            val page = PidRegistry.decodeSupportedPids(base, data)
            supported.addAll(page)
            if ((base + 0x20) !in page) break
            base += 0x20
        }
        return supported
    }

    /** Queries one parameter definition, validating the response. */
    suspend fun queryPid(definition: PidDefinition): ObdReadResult {
        val raw = mutex.withLock { send(definition.command, commandTimeoutMs, 1) }
        return when (val parsed = Elm327Parser.parse(raw, definition.mode, definition.pid)) {
            is ElmParseResult.NoData -> ObdReadResult.NoData(raw)
            is ElmParseResult.Error -> ObdReadResult.Error(parsed.kind, raw)
            is ElmParseResult.Data -> {
                val data = parsed.payload.drop(1)
                if (data.size < definition.dataBytes) {
                    ObdReadResult.Error(ObdErrorKind.MALFORMED, raw)
                } else {
                    val value = try {
                        definition.decode(data.take(definition.dataBytes).toIntArray())
                    } catch (e: Exception) {
                        Double.NaN
                    }
                    if (!value.isFinite() || value < definition.minValue || value > definition.maxValue) {
                        ObdReadResult.Error(ObdErrorKind.MALFORMED, raw)
                    } else {
                        ObdReadResult.Value(value, raw)
                    }
                }
            }
        }
    }

    suspend fun readDtcs(kind: DtcKind): Result<List<DtcRecord>> {
        val raw = mutex.withLock { send(String.format(Locale.US, "%02X", kind.mode), commandTimeoutMs, 1) }
        val error = Elm327Parser.detectError(raw)
        if (error == ObdErrorKind.NO_DATA) return Result.success(emptyList())
        val payloads = Elm327Parser.extractPayloads(raw, kind.mode)
        if (payloads.isEmpty()) {
            return Result.failure(IllegalStateException("DTC read failed: ${error?.name ?: "MALFORMED"}"))
        }
        val records = LinkedHashSet<DtcRecord>()
        for (payload in payloads) records.addAll(DtcCodec.decodePayload(payload, isCan, kind))
        return Result.success(records.toList())
    }

    suspend fun clearDtcs(): Boolean {
        val raw = mutex.withLock { send("04", commandTimeoutMs, 1) }
        return Elm327Parser.extractPayloads(raw, 4).isNotEmpty() ||
            (Elm327Parser.detectError(raw) == null && raw.contains("44"))
    }

    suspend fun readMonitorStatus(): Result<MonitorStatus> {
        val raw = mutex.withLock { send("0101", commandTimeoutMs, 1) }
        val parsed = Elm327Parser.parse(raw, 1, 0x01)
        if (parsed !is ElmParseResult.Data) {
            return Result.failure(IllegalStateException("Monitor status unavailable: ${(parsed as? ElmParseResult.Error)?.kind ?: "NO_DATA"}"))
        }
        val bytes = parsed.payload.drop(1).take(4)
        val status = DtcCodec.decodeMonitorStatus(bytes)
        return if (status != null) Result.success(status) else Result.failure(IllegalStateException("Malformed monitor status"))
    }

    suspend fun close() {
        runCatching { transport.close() }
    }
}
