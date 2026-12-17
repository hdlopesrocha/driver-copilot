package com.roadcopilot.auto

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Draws the schematic navigation surface on the Android Auto NavigationTemplate: actual route
 * geometry, travelled progress, vehicle marker, next curve/hazard markers, speed with its source,
 * next instruction, upcoming curve/hazard text, profile name and the OpenStreetMap attribution.
 * Uses large text and honours the host light/dark theme and visible-area insets.
 */
class NavSurfaceRenderer {
    fun draw(canvas: Canvas, width: Int, height: Int, state: CarNavigationState, dark: Boolean, density: Float, visibleArea: Rect?) {
        val bg = if (dark) Color.rgb(8, 12, 16) else Color.rgb(240, 244, 248)
        val fg = if (dark) Color.WHITE else Color.rgb(15, 23, 32)
        val muted = if (dark) Color.rgb(190, 202, 214) else Color.rgb(70, 84, 98)
        val accent = if (dark) Color.rgb(255, 179, 0) else Color.rgb(11, 92, 142)
        val routeColor = if (dark) Color.rgb(110, 190, 255) else Color.rgb(30, 110, 190)
        val danger = Color.rgb(255, 90, 95)
        val good = Color.rgb(57, 217, 138)
        canvas.drawColor(bg)

        fun paint(sizeSp: Float, color: Int, bold: Boolean = false): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color; textSize = sizeSp * density
            typeface = Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }

        fun fit(text: String, textPaint: Paint, maxWidth: Float): String {
            if (maxWidth <= 0f) return ""
            if (textPaint.measureText(text) <= maxWidth) return text
            val ellipsis = "…"
            var low = 0
            var high = text.length
            while (low < high) {
                val mid = (low + high + 1) / 2
                if (textPaint.measureText(text.substring(0, mid).trimEnd() + ellipsis) <= maxWidth) low = mid else high = mid - 1
            }
            return if (low == 0) "" else text.substring(0, low).trimEnd() + ellipsis
        }

        fun wrap(text: String, textPaint: Paint, maxWidth: Float): List<String> {
            if (maxWidth <= 0f) return emptyList()
            val lines = mutableListOf<String>()
            for (paragraph in text.split('\n')) {
                var current = ""
                for (word in paragraph.split(' ')) {
                    val candidate = if (current.isEmpty()) word else "$current $word"
                    if (textPaint.measureText(candidate) <= maxWidth) {
                        current = candidate
                    } else {
                        if (current.isNotEmpty()) lines.add(current)
                        current = if (textPaint.measureText(word) <= maxWidth) word else fit(word, textPaint, maxWidth)
                    }
                }
                if (current.isNotEmpty()) lines.add(current)
            }
            return lines
        }

        val safe = visibleArea ?: Rect(0, 0, width, height)
        val pad = 18f * density
        val safeWidth = (safe.width().toFloat()).coerceAtLeast(1f)
        val safeHeight = (safe.height().toFloat()).coerceAtLeast(1f)
        val panelHeight = (184f * density).coerceAtMost(safeHeight * 0.46f)
        val panelTop = (safe.bottom - panelHeight).coerceAtLeast(safe.top + safeHeight * 0.35f)
        val panel = RectF(safe.left + pad, panelTop, safe.right - pad, safe.bottom - pad)
        val mapRect = RectF(safe.left + pad, safe.top + pad, safe.right - pad, panelTop - pad)

        if (!state.active || state.routeGeometry.size < 2) {
            val title = paint(28f, fg, bold = true)
            val body = paint(22f, muted)
            val maxWidth = (safeWidth - 2f * pad).coerceAtLeast(1f)
            canvas.drawText(fit("Road Copilot", title, maxWidth), safe.left + pad, safe.centerY() - 30f * density, title)
            var bodyBaseline = safe.centerY() + 10f * density
            wrap("Sem navegação ativa. Inicie a navegação no telemóvel.", body, maxWidth).take(3).forEach { line ->
                canvas.drawText(line, safe.left + pad, bodyBaseline, body)
                bodyBaseline += 28f * density
            }
            val attributionPaint = paint(16f, muted)
            canvas.drawText(fit("© OpenStreetMap contributors (ODbL)", attributionPaint, maxWidth), safe.left + pad, safe.bottom - pad, attributionPaint)
            return
        }

        val projection = CarMapProjection.fit(state.routeGeometry, mapRect.left.toDouble(), mapRect.top.toDouble(), mapRect.right.toDouble(), mapRect.bottom.toDouble())
        val routePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = routeColor; style = Paint.Style.STROKE; strokeWidth = 9f * density; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        val path = Path()
        if (projection != null) {
            state.routeGeometry.forEachIndexed { index, p ->
                val (x, y) = projection.project(p.latitude, p.longitude)
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            canvas.save()
            canvas.clipRect(mapRect)
            canvas.drawPath(path, routePaint)

            val progressFraction = if (state.routeDistanceMeters > 1.0) (state.progressMeters / state.routeDistanceMeters).coerceIn(0.0, 1.0) else 0.0
            // Next curve and hazard markers along the route.
            state.nextCurveFraction?.let { f ->
                val idx = (f.coerceIn(0f, 1f) * (state.routeGeometry.size - 1)).toInt()
                val p = state.routeGeometry[idx]
                val (x, y) = projection.project(p.latitude, p.longitude)
                canvas.drawCircle(x, y, 13f * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent })
                canvas.drawCircle(x, y, 6f * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bg })
            }
            state.nextHazardFraction?.let { f ->
                val idx = (f.coerceIn(0f, 1f) * (state.routeGeometry.size - 1)).toInt()
                val p = state.routeGeometry[idx]
                val (x, y) = projection.project(p.latitude, p.longitude)
                canvas.drawCircle(x, y, 12f * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = danger })
            }
            // Vehicle marker: positioned at the closest route point to the current progress fraction.
            val vIdx = (progressFraction * (state.routeGeometry.size - 1)).toInt().coerceIn(0, state.routeGeometry.lastIndex)
            val vp = state.routeGeometry[vIdx]
            val next = state.routeGeometry[(vIdx + 1).coerceAtMost(state.routeGeometry.lastIndex)]
            val (vx, vy) = projection.project(vp.latitude, vp.longitude)
            val (nx, ny) = projection.project(next.latitude, next.longitude)
            val angle = atan2((ny - vy).toDouble(), (nx - vx).toDouble())
            val marker = Path()
            val size = 20f * density
            marker.moveTo(vx + (cos(angle) * size).toFloat(), vy + (sin(angle) * size).toFloat())
            marker.lineTo(vx + (cos(angle + 2.5) * size * 0.75).toFloat(), vy + (sin(angle + 2.5) * size * 0.75).toFloat())
            marker.lineTo(vx + (cos(angle - 2.5) * size * 0.75).toFloat(), vy + (sin(angle - 2.5) * size * 0.75).toFloat())
            marker.close()
            canvas.drawPath(marker, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = good })
            canvas.restore()
        }

        // Bottom information panel.
        canvas.drawRoundRect(panel, 16f * density, 16f * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (dark) Color.rgb(18, 25, 33) else Color.rgb(255, 255, 255) })
        val panelPad = 18f * density
        val left = panel.left + panelPad
        val right = panel.right - panelPad
        val maxWidth = (right - left).coerceAtLeast(1f)
        val panelHeightPx = panel.height().coerceAtLeast(1f)
        fun row(fraction: Float): Float = panel.top + panelHeightPx * fraction

        val speedPaint = paint(34f, fg, bold = true)
        val limitPaint = paint(24f, accent, bold = true)
        val limitText = state.speedLimitKmh?.let { "Limite $it" } ?: "Limite —"
        val limitWidth = limitPaint.measureText(limitText)
        val speedBaseline = row(0.24f)
        val speedWidthAllowed = (maxWidth - limitWidth - 12f * density).coerceAtLeast(1f)
        val speedText = fit(state.speedKmh?.let { "${it.toInt()} km/h" } ?: "— km/h", speedPaint, speedWidthAllowed)
        canvas.drawText(speedText, left, speedBaseline, speedPaint)
        if (speedText.isNotEmpty()) {
            val speedWidth = speedPaint.measureText(speedText)
            val sourceMaxWidth = (left + speedWidthAllowed - (left + speedWidth) - 8f * density).coerceAtLeast(0f)
            state.speedSourceLabel?.takeIf { sourceMaxWidth > 24f * density }?.let { source ->
                val sourcePaint = paint(17f, muted)
                val sourceText = fit(source, sourcePaint, sourceMaxWidth)
                if (sourceText.isNotEmpty()) canvas.drawText(sourceText, left + speedWidth + 8f * density, speedBaseline - 2f * density, sourcePaint)
            }
        }
        canvas.drawText(limitText, right - limitWidth, speedBaseline, limitPaint)

        val instruction = state.instruction ?: "A seguir a rota"
        val dist = state.distanceToManeuverMeters?.let { if (it >= 1000) String.format(Locale.US, "%.1f km", it / 1000.0) else "${it.toInt()} m" }
        val instructionPaint = paint(23f, fg, bold = true)
        canvas.drawText(fit((if (dist != null) "Em $dist: " else "") + instruction, instructionPaint, maxWidth), left, row(0.45f), instructionPaint)

        val curvePaint = paint(21f, accent)
        canvas.drawText(fit(state.nextCurveText ?: "Sem curvas próximas", curvePaint, maxWidth), left, row(0.63f), curvePaint)

        val hazardPaint = paint(21f, if (state.nextHazardText != null) danger else muted)
        canvas.drawText(fit(state.nextHazardText ?: "Sem perigos próximos", hazardPaint, maxWidth), left, row(0.78f), hazardPaint)

        val eta = state.etaMillis?.let { ts -> java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date(ts)) } ?: "—"
        val footer = "${(state.remainingDistanceMeters / 1000.0).let { String.format(Locale.US, "%.1f", it) }} km · ETA $eta · ${state.profileName ?: ""}"
        val footerPaint = paint(17f, muted)
        canvas.drawText(fit(footer, footerPaint, maxWidth), left, row(0.92f), footerPaint)

        val attributionPaint = paint(15f, muted)
        val attribution = fit("© OpenStreetMap contributors", attributionPaint, maxWidth)
        if (attribution.isNotEmpty()) {
            canvas.drawText(attribution, right - attributionPaint.measureText(attribution), panel.top - 8f * density, attributionPaint)
        }
    }
}
