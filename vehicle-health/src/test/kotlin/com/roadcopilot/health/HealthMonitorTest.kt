package com.roadcopilot.health

import com.roadcopilot.vehicle.ParameterId
import com.roadcopilot.vehicle.TelemetrySample
import com.roadcopilot.vehicle.TelemetrySource
import com.roadcopilot.vehicle.TelemetryStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthMonitorTest {
    private fun sample(id: ParameterId, value: Double?, status: TelemetryStatus = TelemetryStatus.AVAILABLE, estimated: Boolean = false, source: TelemetrySource = TelemetrySource.OBD_II, ts: Long = 1_000L) =
        TelemetrySample(id, value, id.unit, source, ts, status, estimated = estimated)

    @Test
    fun coolantAlertRequiresSustainedReadingsAndUsesNonDefinitiveWording() {
        val monitor = HealthMonitor(HealthThresholds(sustainedSamples = 3))
        val warm = mapOf(ParameterId.COOLANT_TEMPERATURE to sample(ParameterId.COOLANT_TEMPERATURE, 100.0))
        assertTrue(monitor.evaluate(warm, "v1", 1_000).isEmpty())
        val hot = mapOf(ParameterId.COOLANT_TEMPERATURE to sample(ParameterId.COOLANT_TEMPERATURE, 108.0))
        assertTrue(monitor.evaluate(hot, "v1", 2_000).isEmpty())
        assertTrue(monitor.evaluate(hot, "v1", 3_000).isEmpty())
        val alerts = monitor.evaluate(hot, "v1", 4_000)
        assertEquals(1, alerts.size)
        val alert = alerts[0]
        assertEquals("COOLANT_HIGH", alert.type)
        assertEquals(AlertSeverity.WARNING, alert.severity)
        assertEquals(ParameterId.COOLANT_TEMPERATURE, alert.parameterId)
        assertTrue(alert.messagePt.contains("elevada") && alert.messagePt.contains("108"))
        assertTrue(alert.messagePt.contains("Verifique o nível"))
        // Does not repeat while the condition stays active.
        assertTrue(monitor.evaluate(hot, "v1", 5_000).isEmpty())
        // Hysteresis: a small dip below the warning threshold does not clear; a clear drop does.
        val slightlyLower = mapOf(ParameterId.COOLANT_TEMPERATURE to sample(ParameterId.COOLANT_TEMPERATURE, 104.0))
        assertTrue(monitor.evaluate(slightlyLower, "v1", 6_000).isEmpty())
        val normal = mapOf(ParameterId.COOLANT_TEMPERATURE to sample(ParameterId.COOLANT_TEMPERATURE, 95.0))
        assertTrue(monitor.evaluate(normal, "v1", 7_000).isEmpty())
        // Re-crossing the threshold triggers a fresh alert after persistence.
        monitor.evaluate(hot, "v1", 8_000); monitor.evaluate(hot, "v1", 9_000)
        val again = monitor.evaluate(hot, "v1", 10_000)
        assertEquals(1, again.size)
        // Critical threshold escalates severity.
        val critical = mapOf(ParameterId.COOLANT_TEMPERATURE to sample(ParameterId.COOLANT_TEMPERATURE, 118.0, ts = 20_000))
        monitor.evaluate(normal, "v1", 12_000)
        monitor.evaluate(critical, "v1", 20_000); monitor.evaluate(critical, "v1", 21_000)
        val critAlert = monitor.evaluate(critical, "v1", 22_000).single()
        assertEquals("COOLANT_HIGH", critAlert.type)
        assertEquals(AlertSeverity.CRITICAL, critAlert.severity)
    }

    @Test
    fun estimatesStaleAndDisconnectedSamplesNeverTriggerAlerts() {
        val monitor = HealthMonitor(HealthThresholds(sustainedSamples = 1))
        val hot = 110.0
        assertTrue(monitor.evaluate(mapOf(ParameterId.COOLANT_TEMPERATURE to sample(ParameterId.COOLANT_TEMPERATURE, hot, estimated = true)), "v", 1).isEmpty())
        assertTrue(monitor.evaluate(mapOf(ParameterId.COOLANT_TEMPERATURE to sample(ParameterId.COOLANT_TEMPERATURE, hot, status = TelemetryStatus.STALE)), "v", 2).isEmpty())
        assertTrue(monitor.evaluate(mapOf(ParameterId.COOLANT_TEMPERATURE to sample(ParameterId.COOLANT_TEMPERATURE, hot, status = TelemetryStatus.DISCONNECTED)), "v", 4).isEmpty())
        assertTrue(monitor.evaluate(mapOf(ParameterId.COOLANT_TEMPERATURE to sample(ParameterId.COOLANT_TEMPERATURE, hot, source = TelemetrySource.ESTIMATED)), "v", 5).isEmpty())
        assertTrue(monitor.evaluate(emptyMap(), "v", 6).isEmpty())
        // Simulated samples are still measurements for the development mock and can alert when clearly simulated.
        val sim = monitor.evaluate(mapOf(ParameterId.COOLANT_TEMPERATURE to sample(ParameterId.COOLANT_TEMPERATURE, hot, source = TelemetrySource.SIMULATION)), "v", 7)
        assertEquals(1, sim.size)
    }

    @Test
    fun voltageFuelTrimOilAndLoadRules() {
        val monitor = HealthMonitor(HealthThresholds(sustainedSamples = 1))
        val lowVoltage = monitor.evaluate(mapOf(ParameterId.CONTROL_MODULE_VOLTAGE to sample(ParameterId.CONTROL_MODULE_VOLTAGE, 11.0)), "v", 1).single()
        assertEquals("BATTERY_VOLTAGE_LOW", lowVoltage.type)
        assertEquals(AlertSeverity.CRITICAL, lowVoltage.severity) // 11.0 < 11.2 critical
        val highVoltage = monitor.evaluate(mapOf(ParameterId.CONTROL_MODULE_VOLTAGE to sample(ParameterId.CONTROL_MODULE_VOLTAGE, 15.6)), "v", 2).single()
        assertEquals("BATTERY_VOLTAGE_HIGH", highVoltage.type)
        assertEquals(AlertSeverity.WARNING, highVoltage.severity)
        val trims = monitor.evaluate(
            mapOf(
                ParameterId.STFT_BANK1 to sample(ParameterId.STFT_BANK1, -32.0),
                ParameterId.LTFT_BANK1 to sample(ParameterId.LTFT_BANK1, 18.0),
                ParameterId.ENGINE_LOAD to sample(ParameterId.ENGINE_LOAD, 95.0),
                ParameterId.ENGINE_OIL_TEMPERATURE to sample(ParameterId.ENGINE_OIL_TEMPERATURE, 148.0),
            ), "v", 3,
        )
        val types = trims.map { it.type }.toSet()
        assertEquals(setOf("FUEL_TRIM_STFT_HIGH", "ENGINE_LOAD_HIGH", "OIL_TEMP_HIGH"), types)
        assertEquals(AlertSeverity.CRITICAL, trims.first { it.type == "OIL_TEMP_HIGH" }.severity)
        // Normal trim values do not alert.
        val normal = monitor.evaluate(mapOf(ParameterId.LTFT_BANK1 to sample(ParameterId.LTFT_BANK1, 20.0)), "v", 4)
        assertTrue(normal.isEmpty())
        // Hysteresis clears voltage low after recovery above 12.0 + 3%.
        val cleared = monitor.evaluate(mapOf(ParameterId.CONTROL_MODULE_VOLTAGE to sample(ParameterId.CONTROL_MODULE_VOLTAGE, 12.8)), "v", 5)
        assertTrue(cleared.isEmpty())
        // After clearing, a low reading raises a new alert (no stale active state).
        val again = monitor.evaluate(mapOf(ParameterId.CONTROL_MODULE_VOLTAGE to sample(ParameterId.CONTROL_MODULE_VOLTAGE, 11.8)), "v", 6)
        assertEquals(1, again.size)
        assertEquals(AlertSeverity.WARNING, again[0].severity)
    }
}
