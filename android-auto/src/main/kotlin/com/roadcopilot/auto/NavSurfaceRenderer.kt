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

        val safe = visibleArea ?: Rect(0, 0, width, height)
        val pad = 18f * density
        val panelHeight = (150f * density).coerceAtMost(height * 0.38f)
        val panelTop = (safe.bottom - panelHeight).coerceAtLeast(safe.top + height * 0.35f)
        val mapRect = RectF(safe.left + pad, safe.top + pad, safe.right - pad, panelTop - pad)

        if (!state.active || state.routeGeometry.size < 2) {
            val title = paint(28f, fg, bold = true)
            val body = paint(22f, muted)
            canvas.drawText("Road Copilot", safe.left + pad, safe.centerY() - 30f * density, title)
            canvas.drawText("Sem navegação ativa. Inicie a navegação no telemóvel.", safe.left + pad, safe.centerY() + 10f * density, body)
            canvas.drawText("© OpenStreetMap contributors (ODbL)", safe.left + pad, safe.bottom - pad, paint(16f, muted))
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
        val panel = RectF(safe.left + pad, panelTop, safe.right - pad, safe.bottom - pad)
        canvas.drawRoundRect(panel, 16f * density, 16f * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (dark) Color.rgb(18, 25, 33) else Color.rgb(255, 255, 255) })
        val left = panel.left + 18f * density
        var baseline = panel.top + 42f * density
        val speedText = state.speedKmh?.let { "${it.toInt()} km/h" } ?: "— km/h"
        val limitText = state.speedLimitKmh?.let { "Limite $it" } ?: "Limite —"
        canvas.drawText(speedText, left, baseline, paint(34f, fg, bold = true))
        canvas.drawText(limitText, panel.right - 160f * density, baseline, paint(24f, accent, bold = true))
        state.speedSourceLabel?.let {
            canvas.drawText(it, panel.right - 160f * density, baseline + 26f * density, paint(17f, muted))
        }
        baseline += 34f * density
        val instruction = state.instruction ?: "A seguir a rota"
        val dist = state.distanceToManeuverMeters?.let { if (it >= 1000) String.format(Locale.US, "%.1f km", it / 1000.0) else "${it.toInt()} m" }
        canvas.drawText((if (dist != null) "Em $dist: " else "") + instruction, left, baseline, paint(23f, fg, bold = true))
        baseline += 30f * density
        val curveText = state.nextCurveText ?: "Sem curvas próximas"
        canvas.drawText(curveText.take(54), left, baseline, paint(21f, accent))
        baseline += 26f * density
        val hazardText = state.nextHazardText ?: "Sem perigos próximos"
        canvas.drawText(hazardText.take(54), left, baseline, paint(21f, if (state.nextHazardText != null) danger else muted))
        baseline += 24f * density
        val eta = state.etaMillis?.let { ts -> java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date(ts)) } ?: "—"
        val footer = "${(state.remainingDistanceMeters / 1000.0).let { String.format(Locale.US, "%.1f", it) }} km · ETA $eta · ${state.profileName ?: ""}"
        canvas.drawText(footer, left, baseline, paint(17f, muted))
        canvas.drawText("© OpenStreetMap contributors", panel.right - 220f * density, panel.top - 8f * density, paint(15f, muted))
    }
}
