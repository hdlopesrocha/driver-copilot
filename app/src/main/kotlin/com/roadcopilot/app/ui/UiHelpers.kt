package com.roadcopilot.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.roadcopilot.vehicle.ConsumptionUnit
import com.roadcopilot.vehicle.TemperatureUnit
import com.roadcopilot.vehicle.TirePressureUnit
import com.roadcopilot.vehicle.UnitConverter
import java.util.Locale
import kotlin.math.roundToInt

fun formatDistance(meters: Double?): String {
    if (meters == null || !meters.isFinite()) return "—"
    return if (meters >= 1000.0) String.format(Locale.US, "%.1f km", meters / 1000.0) else "${meters.roundToInt()} m"
}

fun formatDuration(seconds: Double?): String {
    if (seconds == null || !seconds.isFinite() || seconds < 0) return "—"
    val total = seconds.roundToInt()
    val h = total / 3600; val m = (total % 3600) / 60
    return if (h > 0) "${h} h ${m.toString().padStart(2, '0')} min" else "$m min"
}

fun formatClock(ms: Long): String = java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date(ms))

fun formatDate(ms: Long): String = java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(java.util.Date(ms))

fun formatNumber(value: Double?, decimals: Int = 0): String {
    if (value == null || !value.isFinite()) return "—"
    return String.format(Locale.US, "%.${decimals}f", value)
}

fun formatConsumption(l100: Double?, unitKey: String): String {
    if (l100 == null || !l100.isFinite() || l100 <= 0.0) return "—"
    val unit = runCatching { ConsumptionUnit.valueOf(unitKey) }.getOrDefault(ConsumptionUnit.L_PER_100KM)
    val converted = UnitConverter.consumptionFromL100(l100, unit) ?: return "—"
    return "${String.format(Locale.US, if (converted >= 20) "%.1f" else "%.2f", converted)} ${unit.symbol}"
}

fun formatTemperature(celsius: Double?, unitKey: String): String {
    if (celsius == null || !celsius.isFinite()) return "—"
    val unit = runCatching { TemperatureUnit.valueOf(unitKey) }.getOrDefault(TemperatureUnit.CELSIUS)
    return "${String.format(Locale.US, "%.0f", UnitConverter.temperatureFromCelsius(celsius, unit))} ${unit.symbol}"
}

fun formatPressure(kpa: Double?, unitKey: String): String {
    if (kpa == null || !kpa.isFinite()) return "—"
    val unit = runCatching { TirePressureUnit.valueOf(unitKey) }.getOrDefault(TirePressureUnit.KPA)
    val value = UnitConverter.pressureFromKpa(kpa, unit)
    return "${String.format(Locale.US, if (unit == TirePressureUnit.BAR) "%.2f" else "%.0f", value)} ${unit.symbol}"
}

@Composable
fun ScreenColumn(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
fun InfoRow(label: String, value: String, emphasize: Boolean = false) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(
            value, style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (emphasize) FontWeight.Bold else FontWeight.Medium,
            color = if (emphasize) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
}
