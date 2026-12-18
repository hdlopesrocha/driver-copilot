package com.roadcopilot.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.roadcopilot.curve.CurveCategory
import kotlin.math.roundToInt

/** Large automotive speed gauge with optional source label ("OBD", "GPS") and estimate badge. */
@Composable
fun SpeedGauge(
    speedKmh: Double?,
    sourceLabel: String,
    modifier: Modifier = Modifier,
    maxSpeedKmh: Double = 180.0,
    unitLabel: String = "km/h",
    sublabel: String? = null,
) {
    val primary = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.surfaceVariant
    val textColor = MaterialTheme.colorScheme.onSurface
    Box(modifier = modifier.size(230.dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val stroke = 18.dp.toPx()
            val inset = stroke / 2 + 4.dp.toPx()
            val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
            val startAngle = 140f
            val sweep = 260f
            drawArc(track, startAngle, sweep, useCenter = false, topLeft = Offset(inset, inset), size = arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            val fraction = ((speedKmh ?: 0.0) / maxSpeedKmh).coerceIn(0.0, 1.0).toFloat()
            if (fraction > 0f) {
                drawArc(primary, startAngle, sweep * fraction, useCenter = false, topLeft = Offset(inset, inset), size = arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            }
        }
        val loc = LocalAppLocalizer.current
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = speedKmh?.roundToInt()?.toString() ?: "—",
                style = MaterialTheme.typography.displayLarge, color = textColor, fontWeight = FontWeight.Bold,
            )
            Text(unitLabel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (sourceLabel.isNotBlank()) {
                Text(loc(sourceLabel), style = MaterialTheme.typography.labelLarge, color = primary, textAlign = TextAlign.Center)
            }
            if (!sublabel.isNullOrBlank()) {
                Text(loc(sublabel), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
fun MetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    unit: String? = null,
    badge: String? = null,
    badgeColor: Color = MaterialTheme.colorScheme.primary,
    supporting: String? = null,
) {
    val loc = LocalAppLocalizer.current
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), shape = RoundedCornerShape(14.dp)) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text(loc(label), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                if (badge != null) StatusBadge(badge, badgeColor)
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Text(value, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f, fill = false))
                if (unit != null) Text(" $unit", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!supporting.isNullOrBlank()) Text(loc(supporting), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun StatusBadge(text: String, color: Color = MaterialTheme.colorScheme.primary) {
    val loc = LocalAppLocalizer.current
    Surface(color = color.copy(alpha = 0.18f), shape = RoundedCornerShape(8.dp)) {
        Text(
            loc(text), color = color, style = MaterialTheme.typography.labelLarge, maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@Composable
fun SectionCard(title: String?, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val loc = LocalAppLocalizer.current
    Card(modifier = modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), shape = RoundedCornerShape(16.dp)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (title != null) Text(loc(title), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
            content()
        }
    }
}

@Composable
fun AttributionFooter(text: String) {
    Box(modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)).padding(horizontal = 10.dp, vertical = 4.dp)) {
        Text(text, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

fun curveCategoryLabel(category: CurveCategory, portuguese: Boolean = true): String = if (portuguese) when (category) {
    CurveCategory.VERY_SLIGHT -> "Muito ligeira"
    CurveCategory.SLIGHT -> "Ligeira"
    CurveCategory.MODERATE -> "Moderada"
    CurveCategory.SHARP -> "Apertada"
    CurveCategory.VERY_SHARP -> "Muito apertada"
} else when (category) {
    CurveCategory.VERY_SLIGHT -> "Very slight"
    CurveCategory.SLIGHT -> "Slight"
    CurveCategory.MODERATE -> "Moderate"
    CurveCategory.SHARP -> "Sharp"
    CurveCategory.VERY_SHARP -> "Very sharp"
}

fun curveCategoryColor(category: CurveCategory): Color = when (category) {
    CurveCategory.VERY_SLIGHT -> Color(0xFF39D98A)
    CurveCategory.SLIGHT -> Color(0xFF9BE564)
    CurveCategory.MODERATE -> Color(0xFFFFC857)
    CurveCategory.SHARP -> Color(0xFFFF8C42)
    CurveCategory.VERY_SHARP -> Color(0xFFFF5A5F)
}
