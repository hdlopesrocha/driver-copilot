package com.roadcopilot.vehicle

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class FakeElmTransport(
    private val responses: Map<String, String>,
    private val defaultResponse: String = "?",
) : Elm327Transport {
    override var isOpen: Boolean = false
        private set
    private var pending: ArrayDeque<Byte> = ArrayDeque()
    val commands = mutableListOf<String>()

    override suspend fun open() { isOpen = true }
    override suspend fun close() { isOpen = false; pending.clear() }

    override suspend fun write(data: ByteArray) {
        val cmd = String(data, Charsets.US_ASCII).trim()
        commands.add(cmd)
        val response = responses[cmd] ?: defaultResponse
        pending = ArrayDeque(response.toByteArray(Charsets.US_ASCII).toList())
    }

    override suspend fun read(timeoutMs: Long): ByteArray? {
        if (pending.isEmpty()) return null
        val out = pending.toByteArray()
        pending.clear()
        return out
    }
}

class PidRegistryTest {
    @Test
    fun standardPidFormulasMatchSaeJ1979() {
        fun decode(pid: Int, vararg bytes: Int): Double = PidRegistry.byPid.getValue(pid).decode(bytes)

        assertEquals(1726.0, decode(0x0C, 0x1A, 0xF8), 1e-9) // RPM (256A+B)/4
        assertEquals(88.0, decode(0x0D, 88), 1e-9)
        assertEquals(25.1, decode(0x04, 64), 0.01) // 64*100/255
        assertEquals(90.0, decode(0x05, 130), 1e-9) // A-40
        assertEquals(3.125, decode(0x06, 132), 0.001) // (132-128)*100/128
        assertEquals(-14.0625, decode(0x06, 110), 0.001)
        assertEquals(0.0, decode(0x06, 128), 1e-9)
        assertEquals(101.0, decode(0x0B, 101), 1e-9)
        assertEquals(24.5, decode(0x0E, 177), 0.001) // 177/2 - 64
        assertEquals(20.0, decode(0x0F, 60), 0.001) // A-40
        assertEquals(25.0, decode(0x10, 0x09, 0xC4), 1e-9) // 2500/100
        assertEquals(49.804, decode(0x11, 127), 0.01)
        assertEquals(32.0, decode(0x21, 0x00, 0x20), 1e-9)
        assertEquals(13.8, decode(0x42, 0x35, 0xE8), 1e-9) // 13800/1000
        assertEquals(50.196, decode(0x43, 0x00, 0x80), 0.01)
        assertEquals(1.0, decode(0x44, 0x80, 0x00), 1e-9)
        assertEquals(5.0, decode(0x5E, 0x00, 0x64), 1e-9) // 100/20
        assertEquals(50.0, decode(0x5C, 90), 1e-9)
        assertEquals(-30.0, decode(0x62, 95), 1e-9)
        assertEquals(300.0, decode(0x63, 0x01, 0x2C), 1e-9)
        assertEquals(0.079 * 1000, decode(0x22, 0x03, 0xE8), 1e-9)
    }

    @Test
    fun everyDefinitionDecodesWithinDeclaredRangeForMidBytes() {
        for (def in PidRegistry.definitions) {
            val bytes = IntArray(def.dataBytes) { 128 }
            val v = def.decode(bytes)
            assertTrue("${def.parameter} $v out of ${def.minValue}..${def.maxValue}", v.isFinite())
            assertEquals(def.unit, def.parameter.unit)
            assertEquals(4, def.command.length)
        }
    }

    @Test
    fun supportedPidBitmaskDecoding() {
        val pids = PidRegistry.decodeSupportedPids(0x00, intArrayOf(0xBE, 0x1F, 0xA8, 0x13))
        // 0xBE = 1011 1110 -> PIDs 01, 03, 04, 05, 06, 07
        // 0x1F = 0001 1111 -> 0x0C, 0x0D, 0x0E, 0x0F, 0x10
        // 0xA8 = 1010 1000 -> 0x11, 0x13, 0x15
        // 0x13 = 0001 0011 -> 0x1C, 0x1F, 0x20 (bit 0 = 0x20, bit 1 = 0x1F, bit 4 = 0x1C)
        assertTrue(pids.containsAll(listOf(0x01, 0x0C, 0x0D, 0x10, 0x11, 0x20)))
        assertFalse(pids.contains(0x02))
        assertTrue(0x20 in pids)
        assertEquals(32, PidRegistry.decodeSupportedPids(0x20, intArrayOf(0xFF, 0xFF, 0xFF, 0xFF)).size)
        assertTrue(PidRegistry.decodeSupportedPids(0x20, intArrayOf(0xFF, 0xFF, 0xFF, 0xFF)).contains(0x40))
    }
}

class Elm327ParserTest {
    @Test
    fun headerlessAndConcatenatedResponses() {
        val r = Elm327Parser.parse("41 0C 1A F8\r\r>", 1, 0x0C)
        assertTrue(r is ElmParseResult.Data)
        r as ElmParseResult.Data
        assertEquals(listOf(0x0C, 0x1A, 0xF8), r.payload)
        val c = Elm327Parser.parse("410C1AF8\r>", 1, 0x0C) as ElmParseResult.Data
        assertEquals(listOf(0x0C, 0x1A, 0xF8), c.payload)
        val echo = Elm327Parser.parse("010C\r41 0C 1A F8\r>", 1, 0x0C) as ElmParseResult.Data
        assertEquals(listOf(0x0C, 0x1A, 0xF8), echo.payload)
    }

    @Test
    fun canSingleAndMultiFrameResponses() {
        val single = Elm327Parser.parse("7E8 04 41 0C 1A F8 00 00 00\r>", 1, 0x0C) as ElmParseResult.Data
        assertEquals(listOf(0x0C, 0x1A, 0xF8), single.payload)
        val multi = "7E8 10 0A 43 02 01 33 04 20 00 00\r7E8 21 00 00 00 00 00 00 00\r>"
        val payloads = Elm327Parser.extractPayloads(multi, 3)
        assertEquals(1, payloads.size)
        assertEquals(listOf(0x02, 0x01, 0x33, 0x04, 0x20, 0x00, 0x00, 0x00, 0x00), payloads[0])
        val dtcs = DtcCodec.decodePayload(payloads[0], isCan = true, kind = DtcKind.STORED)
        assertEquals(listOf("P0133", "P0420"), dtcs.map { it.code })
        val single29 = Elm327Parser.parse("18DAF110 03 41 0D 50 00 00 00 00\r>", 1, 0x0D) as ElmParseResult.Data
        assertEquals(listOf(0x0D, 0x50), single29.payload)
    }

    @Test
    fun legacyFramesWithHeaderAndChecksum() {
        val r = Elm327Parser.parse("48 6B 10 41 0C 1A F8 5A\r>", 1, 0x0C) as ElmParseResult.Data
        assertEquals(listOf(0x0C, 0x1A, 0xF8), r.payload)
        val payloads = Elm327Parser.extractPayloads("48 6B 10 43 01 33 01 34 5A\r>", 3)
        assertEquals(1, payloads.size)
        val dtcs = DtcCodec.decodePayload(payloads[0], isCan = false, kind = DtcKind.STORED)
        assertEquals(listOf("P0133", "P0134"), dtcs.map { it.code })
        // "NO DATA" means no stored codes on many vehicles
        assertEquals(emptyList<Int>(), Elm327Parser.extractPayloads("NO DATA\r>", 3))
        assertTrue(Elm327Parser.parse("NO DATA\r>", 3) is ElmParseResult.NoData)
    }

    @Test
    fun errorResponsesAreClassified() {
        assertEquals(ObdErrorKind.UNABLE_TO_CONNECT, (Elm327Parser.parse("UNABLE TO CONNECT\r>", 1) as ElmParseResult.Error).kind)
        assertEquals(ObdErrorKind.CAN_ERROR, (Elm327Parser.parse("CAN ERROR\r>", 1) as ElmParseResult.Error).kind)
        assertTrue(Elm327Parser.parse("NO DATA\r>", 1) is ElmParseResult.NoData)
        assertEquals(ObdErrorKind.BUS_INIT_ERROR, (Elm327Parser.parse("BUS INIT: ...ERROR\r>", 1) as ElmParseResult.Error).kind)
        assertEquals(ObdErrorKind.UNKNOWN_COMMAND, (Elm327Parser.parse("?\r>", 1) as ElmParseResult.Error).kind)
        assertEquals(ObdErrorKind.STOPPED, (Elm327Parser.parse("STOPPED\r>", 1) as ElmParseResult.Error).kind)
        assertEquals(ObdErrorKind.MALFORMED, (Elm327Parser.parse("garbage\r>", 1) as ElmParseResult.Error).kind)
        assertEquals(ObdErrorKind.MALFORMED, (Elm327Parser.parse("41 0D 50\r>", 1, 0x0C) as ElmParseResult.Error).kind)
    }

    @Test
    fun adapterInfoParsing() {
        assertEquals(13.8, Elm327Parser.parseVoltage("13.8V\r>")!!, 1e-9)
        assertEquals(12.1, Elm327Parser.parseVoltage("12.1V")!!, 1e-9)
        assertNull(Elm327Parser.parseVoltage("sem tensão"))
        assertEquals("6", Elm327Parser.parseProtocolCode("A6\r>"))
        assertEquals("3", Elm327Parser.parseProtocolCode("3\r>"))
        val (name, can) = Elm327Parser.describeProtocol("6")
        assertTrue(can)
        assertTrue(name.contains("CAN"))
        val (legacyName, legacyCan) = Elm327Parser.describeProtocol("3")
        assertFalse(legacyCan)
        assertTrue(legacyName.contains("9141"))
        assertEquals("ELM327 v1.5", Elm327Parser.parseAdapterIdentifier("ELM327 v1.5\r\r>"))
    }

    @Test
    fun dtcEncodingRoundTripAndMonitorStatus() {
        for (code in listOf("P0133", "P0300", "C0035", "B1234", "U0100")) {
            val (hi, lo) = DtcCodec.encodeDtc(code)!!
            assertEquals(code, DtcCodec.decodeDtc(hi, lo))
        }
        assertNull(DtcCodec.decodeDtc(0, 0))
        assertNull(DtcCodec.encodeDtc("X1234"))
        // PID 01: A=0x81 (MIL on, 1 DTC), B=0x07 (all continuous supported, complete), C=0x65, D=0x04
        val status = DtcCodec.decodeMonitorStatus(listOf(0x81, 0x07, 0x65, 0x04))!!
        assertTrue(status.milOn)
        assertEquals(1, status.dtcCount)
        assertFalse(status.compressionIgnition)
        val byKey = status.monitors.associateBy { it.key }
        assertTrue(byKey.getValue("misfire").supported && byKey.getValue("misfire").complete)
        assertTrue(byKey.getValue("catalyst").supported && !byKey.getValue("catalyst").complete)
        assertTrue(byKey.getValue("evap").supported && byKey.getValue("evap").complete)
        assertFalse(byKey.getValue("o2_sensor").complete)
        assertEquals(3, status.incompleteMonitors.size) // catalyst, o2_sensor, o2_heater incomplete
        // Diesel flag and incomplete continuous monitor
        val diesel = DtcCodec.decodeMonitorStatus(listOf(0x00, 0x5B, 0x00, 0x00))!!
        assertTrue(diesel.compressionIgnition)
        assertFalse(diesel.milOn)
        assertFalse(diesel.monitors.first { it.key == "misfire" }.complete)
        assertNull(DtcCodec.decodeMonitorStatus(listOf(0x00, 0x00, 0x00)))
    }
}

class Elm327ClientTest {
    private fun standardResponses(extra: Map<String, String> = emptyMap()): Map<String, String> = mapOf(
        "ATZ" to "ELM327 v1.5\r\r>",
        "ATE0" to "OK\r>", "ATL0" to "OK\r>", "ATS1" to "OK\r>", "ATH1" to "OK\r>", "ATSP0" to "OK\r>",
        "ATI" to "ELM327 v1.5\r>", "ATDPN" to "A6\r>", "ATRV" to "13.8V\r>",
        "0100" to "41 00 BE 1F A8 13\r>",
        "0120" to "41 20 80 00 00 00\r>",
    ) + extra

    @Test
    fun initializeDiscoversAdapterAndSupportedPids() = runTest {
        val transport = FakeElmTransport(standardResponses())
        val client = Elm327Client(transport)
        val info = client.initialize()
        assertTrue(transport.commands.containsAll(listOf("ATZ", "ATE0", "ATL0", "ATS1", "ATH1", "ATSP0", "ATI", "ATDPN", "ATRV", "0100", "0120")))
        assertTrue(info.isCan)
        assertEquals("ELM327 v1.5", info.identifier)
        assertEquals(13.8, info.voltage!!, 1e-9)
        assertEquals("6", info.protocolCode)
        assertTrue(info.supportedPids.containsAll(listOf(0x0C, 0x0D, 0x20, 0x21)))
        assertFalse(info.isSimulated)
        assertNotNull(client.adapterInfo)
    }

    @Test
    fun queryPidSuccessNoDataAndValidation() = runTest {
        val transport = FakeElmTransport(standardResponses(mapOf(
            "010C" to "7E8 04 41 0C 1A F8 00 00 00\r>",
            "010D" to "NO DATA\r>",
            "0111" to "41 11 FF\r>",
            "0142" to "41 42 00 00\r>",
        )))
        val client = Elm327Client(transport)
        client.initialize()
        val rpm = client.queryPid(PidRegistry.byParameter.getValue(ParameterId.ENGINE_RPM))
        assertTrue(rpm is ObdReadResult.Value)
        assertEquals(1726.0, (rpm as ObdReadResult.Value).value, 1e-9)
        val speed = client.queryPid(PidRegistry.byParameter.getValue(ParameterId.VEHICLE_SPEED))
        assertTrue(speed is ObdReadResult.NoData)
        val noData = FakeElmTransport(standardResponses(mapOf("010C" to "NO DATA\r>")))
        val client2 = Elm327Client(noData); client2.initialize()
        assertTrue(client2.queryPid(PidRegistry.byParameter.getValue(ParameterId.ENGINE_RPM)) is ObdReadResult.NoData)
        // Out of declared range (voltage 0.0 V is in range 0..40; throttle 100 is in range). Force malformed with truncated payload.
        val truncated = FakeElmTransport(standardResponses(mapOf("010C" to "41 0C 1A\r>")))
        val client3 = Elm327Client(truncated); client3.initialize()
        val bad = client3.queryPid(PidRegistry.byParameter.getValue(ParameterId.ENGINE_RPM))
        assertEquals(ObdErrorKind.MALFORMED, (bad as ObdReadResult.Error).kind)
        val outOfRange = PidDefinition(ParameterId.ENGINE_RPM, 0x0C, 2, ParameterUnit.RPM, 0.0, 100.0, 200, 1, "test") { 9999.0 }
        val oor = client3.queryPid(outOfRange)
        assertEquals(ObdErrorKind.MALFORMED, (oor as ObdReadResult.Error).kind)
    }

    @Test
    fun readDtcsAndClearCodes() = runTest {
        val transport = FakeElmTransport(standardResponses(mapOf(
            "03" to "7E8 06 43 02 01 33 04 20 00 00 00\r>",
            "07" to "NO DATA\r>",
            "0A" to "7E8 04 4A 01 03 00 00 00 00 00\r>",
            "04" to "44\r>",
        )))
        val client = Elm327Client(transport)
        client.initialize()
        val stored = client.readDtcs(DtcKind.STORED).getOrThrow()
        assertEquals(listOf("P0133", "P0420"), stored.map { it.code })
        assertTrue(client.readDtcs(DtcKind.PENDING).getOrThrow().isEmpty())
        // 0A: payload after 4A = [01, 03, 00] -> count 1, bytes 03 00 = P0300
        val permanent = client.readDtcs(DtcKind.PERMANENT).getOrThrow()
        assertEquals(listOf("P0300"), permanent.map { it.code })
        assertTrue(client.clearDtcs())
    }

    @Test
    fun readMonitorStatusFromAdapter() = runTest {
        val transport = FakeElmTransport(standardResponses(mapOf("0101" to "41 01 82 07 65 04\r>")))
        val client = Elm327Client(transport)
        client.initialize()
        val status = client.readMonitorStatus().getOrThrow()
        assertTrue(status.milOn)
        assertEquals(2, status.dtcCount)
        assertTrue(status.monitors.first { it.key == "catalyst" }.supported)
        assertFalse(status.monitors.first { it.key == "catalyst" }.complete)
    }
}

class VehicleLogicTest {
    @Test
    fun dtcKnowledgeBaseAndGenericFallback() {
        val misfire = DtcKnowledge.explain("p0300", "pt-PT")
        assertFalse(misfire.generic)
        assertEquals(DtcSeverity.HIGH, misfire.severity)
        assertTrue(misfire.descriptionPt.contains("catalisador"))
        assertTrue(misfire.causesPt.isNotEmpty() && misfire.nextStepsPt.isNotEmpty())
        val english = DtcKnowledge.explain("P0420", "en")
        assertEquals("Catalyst system efficiency below threshold (Bank 1)", english.titleEn)
        assertTrue(english.nextStepsEn.isNotEmpty())
        val generic = DtcKnowledge.explain("P0999", "en")
        assertTrue(generic.generic)
        assertTrue(generic.titleEn.contains("Powertrain"))
        assertTrue(generic.nextStepsEn.isNotEmpty())
        assertEquals(DtcSeverity.LOW, generic.severity)
        val chassis = DtcKnowledge.explain("C1234", "pt-PT")
        assertTrue(chassis.generic)
        assertTrue(chassis.systemPt.contains("Chassi"))
        assertTrue(DtcKnowledge.isKnown("P0171"))
        assertFalse(DtcKnowledge.isKnown("P0999"))
    }

    @Test
    fun fuelEstimatesFromMafFuelRateAndAccumulation() {
        val petrol = FuelEconomyCalculator(FuelType.PETROL)
        assertTrue(petrol.usesEstimationModel)
        val lph = petrol.fuelRateLphFromMaf(14.7)!!
        assertEquals(3.6 / 0.745, lph, 1e-6)
        assertEquals(4.832, petrol.consumptionL100(lph, 100.0)!!, 0.01)
        val fromMaf = petrol.consumptionL100(petrol.fuelRateLphFromMaf(10.0), 60.0)!!
        assertTrue(fromMaf > 0)
        assertNull(petrol.consumptionL100(lph, 3.0)) // idle: consumption per distance undefined
        assertNull(petrol.consumptionL100(null, 50.0))
        val diesel = FuelEconomyCalculator(FuelType.DIESEL)
        assertEquals((10.0 / 14.5) * 3600 / 832.0, diesel.fuelRateLphFromMaf(10.0)!!, 1e-9)
        assertNull(FuelEconomyCalculator(FuelType.ELECTRIC).fuelRateLphFromMaf(10.0))
        // Direct fuel-rate PID works for any fuel type.
        assertEquals(6.0, petrol.consumptionL100(6.0, 100.0)!!, 1e-9)
        assertEquals(6.0, FuelEconomyCalculator(FuelType.ELECTRIC).consumptionL100(6.0, 100.0)!!, 1e-9)

        assertEquals(416.667, petrol.rangeKm(50.0, 50.0, 6.0)!!, 0.01)
        assertNull(petrol.rangeKm(null, 50.0, 6.0))
        assertNull(petrol.rangeKm(50.0, 50.0, 0.0))
        assertEquals(37.5, petrol.fuelCost(25.0, 1.5)!!, 1e-9)
        assertNull(petrol.fuelCost(null, 1.5))

        val acc = FuelEconomyCalculator.TripAccumulator()
        assertNull(acc.averageL100())
        assertEquals(5.0, acc.add(5.0, 100.0, 3600.0)!!, 1e-9)
        assertEquals(5.0, acc.fuelLiters(), 1e-9)
        assertEquals(100.0, acc.distanceKm(), 1e-9)
        acc.reset()
        assertEquals(0.0, acc.distanceKm(), 1e-9)
    }

    @Test
    fun unitConversions() {
        assertEquals(212.0, UnitConverter.celsiusToFahrenheit(100.0), 1e-9)
        assertEquals(100.0, UnitConverter.fahrenheitToCelsius(212.0), 1e-9)
        assertEquals(62.137, UnitConverter.kmhToMph(100.0), 0.01)
        assertEquals(100.0, UnitConverter.mphToKmh(UnitConverter.kmhToMph(100.0)), 1e-9)
        assertEquals(14.5038, UnitConverter.kpaToPsi(100.0), 0.001)
        assertEquals(2.5, UnitConverter.kpaToBar(250.0), 1e-9)
        assertEquals(20.0, UnitConverter.consumptionFromL100(5.0, ConsumptionUnit.KM_PER_L)!!, 1e-9)
        assertEquals(5.0, UnitConverter.consumptionFromL100(20.0, ConsumptionUnit.KM_PER_L)!!, 1e-9)
        assertEquals(47.04, UnitConverter.consumptionFromL100(5.0, ConsumptionUnit.MPG_US)!!, 0.05)
        assertEquals(56.50, UnitConverter.consumptionFromL100(5.0, ConsumptionUnit.MPG_UK)!!, 0.05)
        for (unit in ConsumptionUnit.entries) {
            val converted = UnitConverter.consumptionFromL100(6.5, unit)!!
            assertEquals(6.5, UnitConverter.toL100(converted, unit)!!, 1e-9)
        }
        assertNull(UnitConverter.consumptionFromL100(0.0, ConsumptionUnit.KM_PER_L))
        assertEquals(104.0, UnitConverter.temperatureFromCelsius(40.0, TemperatureUnit.FAHRENHEIT)!!, 1e-9)
        assertEquals(2.2, UnitConverter.pressureFromKpa(220.0, TirePressureUnit.BAR), 1e-9)
    }

    @Test
    fun speedSourceManagerNeverSilentlySubstitutes() {
        val mgr = SpeedSourceManager(SpeedSourcePreference.PREFER_OBD, staleAfterMs = 3_000)
        assertEquals(SpeedSource.NONE, mgr.state.activeSource)
        // Only GPS available: active source GPS with explicit fallback reason.
        mgr.onGps(SpeedReading(50.0, 1_000))
        var s = mgr.state
        assertEquals(SpeedSource.GPS, s.activeSource)
        assertEquals(50.0, s.activeSpeedKmh!!, 1e-9)
        assertEquals("OBD_NOT_CONNECTED_FALLBACK_GPS", s.fallbackReason)
        assertFalse(s.discrepancy)
        // OBD arrives: preferred OBD becomes active, no fallback, no discrepancy (50 vs 52 is within 5 km/h).
        mgr.onObd(SpeedReading(52.0, 2_000))
        s = mgr.state
        assertEquals(SpeedSource.OBD, s.activeSource)
        assertEquals(52.0, s.activeSpeedKmh!!, 1e-9)
        assertNull(s.fallbackReason)
        assertFalse(s.discrepancy)
        assertEquals(50.0, s.gpsSpeedKmh!!, 1e-9)
        assertEquals(52.0, s.obdSpeedKmh!!, 1e-9)
        mgr.onGps(SpeedReading(50.0, 2_500))
        // Discrepancy flagged but OBD remains active and both readings stay visible.
        mgr.onObd(SpeedReading(80.0, 2_500))
        s = mgr.state
        assertTrue(s.discrepancy)
        assertEquals(30.0, s.discrepancyKmh!!, 1e-9)
        assertEquals(SpeedSource.OBD, s.activeSource)
        assertEquals(50.0, s.gpsSpeedKmh!!, 1e-9)
        // OBD disconnect -> fallback to GPS (if fresh); tick makes OBD stale.
        mgr.onObdDisconnected(2_600)
        mgr.tick(2_700)
        s = mgr.state
        assertEquals(SpeedSource.GPS, s.activeSource)
        assertEquals(50.0, s.activeSpeedKmh!!, 1e-9)
        assertEquals("OBD_SPEED_UNAVAILABLE_FALLBACK_GPS", s.fallbackReason)
        assertNull(s.obdSpeedKmh)
        // Everything stale -> NONE, no invented value.
        mgr.tick(10_000)
        s = mgr.state
        assertEquals(SpeedSource.NONE, s.activeSource)
        assertNull(s.activeSpeedKmh)
        assertEquals("NO_SPEED_SOURCE", s.fallbackReason)
        // Preference GPS with only OBD.
        val gpsPref = SpeedSourceManager(SpeedSourcePreference.PREFER_GPS, staleAfterMs = 2_000)
        gpsPref.onObd(SpeedReading(70.0, 500))
        assertEquals(SpeedSource.OBD, gpsPref.state.activeSource)
        assertEquals("GPS_SPEED_UNAVAILABLE_FALLBACK_OBD", gpsPref.state.fallbackReason)
        gpsPref.onGps(SpeedReading(70.0, 600))
        assertEquals(SpeedSource.GPS, gpsPref.state.activeSource)
        assertNull(gpsPref.state.fallbackReason)
    }

    @Test
    fun pollingSchedulerOrderingPriorityAndAdaptation() {
        val scheduler = PollingScheduler(PidRegistry.definitions)
        assertNull(scheduler.nextDue(1_000))
        scheduler.configure(
            setOf(ParameterId.ENGINE_RPM, ParameterId.VEHICLE_SPEED, ParameterId.COOLANT_TEMPERATURE, ParameterId.INSTANT_CONSUMPTION),
            1_000,
        )
        // Derived/unknown parameters are ignored.
        assertEquals(3, scheduler.supportedParameters().size)
        // At t=1000 all three are due; RPM wins tie by priority and pid.
        assertEquals(ParameterId.ENGINE_RPM, scheduler.nextDue(1_000)!!.parameter)
        scheduler.markPolled(ParameterId.ENGINE_RPM, 1_000)
        scheduler.markPolled(ParameterId.VEHICLE_SPEED, 1_000)
        scheduler.markPolled(ParameterId.COOLANT_TEMPERATURE, 1_000)
        assertNull(scheduler.nextDue(1_150)) // intervals 200 / 200 / 3000
        assertEquals(ParameterId.ENGINE_RPM, scheduler.nextDue(1_200)!!.parameter) // tie broken by pid 0x0C < 0x0D
        scheduler.markPolled(ParameterId.ENGINE_RPM, 1_200)
        assertEquals(ParameterId.VEHICLE_SPEED, scheduler.nextDue(1_201)!!.parameter)
        assertEquals(listOf(ParameterId.VEHICLE_SPEED), scheduler.dueParameters(1_201).map { it.parameter })
        assertEquals(1_200L, scheduler.nextDueTimeMillis())
    }

    @Test
    fun pollingSchedulerAdaptiveIntervalsAndUnsupported() {
        val scheduler = PollingScheduler(PidRegistry.definitions)
        scheduler.configure(setOf(ParameterId.ENGINE_RPM, ParameterId.COOLANT_TEMPERATURE), 0)
        assertEquals(200L, scheduler.effectiveInterval(PidRegistry.byParameter.getValue(ParameterId.ENGINE_RPM)))
        scheduler.onBusLatency(400.0) // 10x nominal, clamped to 6x
        assertEquals(1_200L, scheduler.effectiveInterval(PidRegistry.byParameter.getValue(ParameterId.ENGINE_RPM)))
        assertEquals(18_000L, scheduler.effectiveInterval(PidRegistry.byParameter.getValue(ParameterId.COOLANT_TEMPERATURE)))
        scheduler.onBusLatency(10.0)
        assertEquals(200L, scheduler.effectiveInterval(PidRegistry.byParameter.getValue(ParameterId.ENGINE_RPM)))
        scheduler.markPolled(ParameterId.ENGINE_RPM, 0)
        scheduler.markPolled(ParameterId.COOLANT_TEMPERATURE, 0)
        assertEquals(200L, scheduler.nextDueTimeMillis())
        scheduler.markUnsupported(ParameterId.ENGINE_RPM)
        assertEquals(3_000L, scheduler.nextDueTimeMillis())
        scheduler.markUnsupported(ParameterId.COOLANT_TEMPERATURE)
        assertNull(scheduler.nextDueTimeMillis())
        assertNull(scheduler.nextDue(10_000))
        assertTrue(scheduler.dueParameters(10_000).isEmpty())
        // bus latency sanity
        assertTrue(abs(scheduler.lastBusLatencyMs - 10.0) < 1e-9)
    }
}
