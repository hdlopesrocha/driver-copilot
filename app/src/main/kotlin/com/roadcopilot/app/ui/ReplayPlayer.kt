package com.roadcopilot.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.roadcopilot.intelligence.ReplayCameraPose
import com.roadcopilot.intelligence.ReplayPlaybackController
import com.roadcopilot.intelligence.TripReplay
import kotlinx.coroutines.delay
import kotlin.math.sqrt

private data class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
    fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun length() = sqrt(x * x + y * y + z * z)
    fun normalized(): Vec3 { val l = length().takeIf { it > 1e-9 } ?: 1.0; return Vec3(x / l, y / l, z / l) }
}

private class CameraBasis(pose: ReplayCameraPose) {
    val eye = Vec3(pose.eyeX, pose.eyeY, pose.eyeZ)
    private val forward: Vec3
    private val right: Vec3
    private val up: Vec3

    init {
        forward = (Vec3(pose.targetX, pose.targetY, pose.targetZ) - eye).normalized()
        val worldUp = Vec3(0.0, 1.0, 0.0)
        right = forward.cross(worldUp).normalized()
        up = right.cross(forward).normalized()
    }

    /** Returns (screenX, screenY, depth) or null when behind the camera. */
    fun project(point: Vec3, width: Float, height: Float): Triple<Float, Float, Float>? {
        val d = point - eye
        val camZ = d.dot(forward)
        if (camZ <= 0.6) return null
        val camX = d.dot(right)
        val camY = d.dot(up)
        val focal = width * 0.95
        val sx = width / 2f + (camX / camZ * focal).toFloat()
        val sy = height * 0.58f - (camY / camZ * focal).toFloat()
        return Triple(sx, sy, camZ.toFloat())
    }
}

private fun speedColor(speed: Double?): Color = when {
    speed == null -> Color(0xFF6FE7FF)
    speed > 110.0 -> Color(0xFFFF5A5F)
    speed > 80.0 -> Color(0xFFFFB300)
    else -> Color(0xFF6FE7FF)
}

/**
 * Pure Compose 3D-style replay player. Frames are projected with a simple perspective camera
 * following the vehicle. Used for recorded trips and for co-driver simulator previews.
 */
@Composable
fun Replay3DPlayer(replay: TripReplay, modifier: Modifier = Modifier, autoStart: Boolean = false) {
    if (replay.frames.isEmpty()) {
        Text("Sem fotogramas 3D para mostrar.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
        return
    }
    val controller = remember(replay) { ReplayPlaybackController(replay) }
    var tick by remember(replay) { mutableIntStateOf(0) }
    var playing by remember(replay) { mutableStateOf(autoStart) }
    var speedMultiplier by remember(replay) { mutableStateOf(1.0) }

    LaunchedEffect(playing, speedMultiplier, replay) {
        if (playing) {
            controller.play()
            while (controller.playing) {
                delay(50)
                controller.setSpeed(speedMultiplier)
                controller.advance(50)
                tick++
            }
            playing = false
        } else {
            controller.pause()
        }
    }
    // Read tick so recomposition follows playback and seeking.
    @Suppress("UNUSED_VARIABLE") val recomposeKey = tick
    val state = controller.stateAt() ?: return
    val camera = CameraBasis(controller.cameraPose(state))
    val duration = controller.durationMs.coerceAtLeast(1L)

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(modifier = Modifier.fillMaxWidth().height(260.dp)) {
            Canvas(modifier = Modifier.fillMaxWidth().height(260.dp)) {
                drawRect(Color(0xFF0B1117))
                // Horizon glow.
                drawRect(Color(0xFF13212D), topLeft = Offset(0f, 0f), size = size.copy(height = size.height * 0.50f))
                val width = size.width; val height = size.height
                // Road segments, drawn far to near.
                val segments = ArrayList<Triple<Pair<Offset, Offset>, Float, Color>>()
                val frames = replay.frames
                val fromIndex = frames.indexOfFirst { it.index == state.fromFrame.index }.coerceAtLeast(0)
                val toIndex = frames.indexOfFirst { it.index == state.toFrame.index }.coerceAtLeast(0)
                val iStart = (fromIndex - 120).coerceAtLeast(0)
                val iEnd = (toIndex + 140).coerceAtMost(frames.size - 1)
                var i = iStart
                while (i < iEnd) {
                    val a = frames[i]; val b = frames[i + 1]
                    val pa = camera.project(Vec3(a.x, a.y, a.z), width, height)
                    val pb = camera.project(Vec3(b.x, b.y, b.z), width, height)
                    if (pa != null && pb != null) {
                        val depth = (pa.third + pb.third) / 2f
                        if (depth < 260f) {
                            segments.add(Triple(Offset(pa.first, pa.second) to Offset(pb.first, pb.second), depth, speedColor(a.speedKmh)))
                        }
                    }
                    i += 1
                }
                segments.sortedByDescending { it.second }.forEach { (pts, depth, color) ->
                    val a = pts.first; val b = pts.second
                    val stroke = (160f / depth.coerceAtLeast(2f)).coerceIn(1.5f, 18f)
                    drawLine(Color(0xFF202A35), a, b, strokeWidth = stroke + 4f, cap = StrokeCap.Round)
                    drawLine(color, a, b, strokeWidth = stroke, cap = StrokeCap.Round)
                }
                // Markers.
                for (m in replay.markers) {
                    val p = camera.project(Vec3(m.x, m.y, m.z), width, height) ?: continue
                    if (p.third > 220f) continue
                    val color = when (m.severity.uppercase()) { "HIGH", "CRITICAL" -> Color(0xFFFF5A5F); "MEDIUM" -> Color(0xFFFFB300); else -> Color(0xFF39D98A) }
                    drawCircle(color, radius = (10f / p.third.coerceAtLeast(4f) * 18f).coerceIn(4f, 10f), center = Offset(p.first, p.second))
                }
                // Vehicle marker and look-ahead.
                val vehicle = camera.project(Vec3(state.x, state.y, state.z), width, height)
                if (vehicle != null) {
                    val t = Math.toRadians(state.headingDegrees)
                    val fwd = Vec3(kotlin.math.sin(t), 0.0, kotlin.math.cos(t))
                    val ahead = camera.project(Vec3(state.x + fwd.x * 8.0, state.y + 0.5, state.z + fwd.z * 8.0), width, height)
                    if (ahead != null) {
                        drawLine(Color(0xFF39D98A), Offset(vehicle.first, vehicle.second), Offset(ahead.first, ahead.second), strokeWidth = 7f, cap = StrokeCap.Round)
                    }
                    drawCircle(Color.White, radius = 9f, center = Offset(vehicle.first, vehicle.second))
                    drawCircle(Color(0xFF39D98A), radius = 6f, center = Offset(vehicle.first, vehicle.second))
                }
                drawLine(Color(0x33FFFFFF), Offset(0f, height * 0.52f), Offset(width, height * 0.52f), strokeWidth = 1f)
            }
            Column(modifier = Modifier.align(Alignment.TopStart).padding(10.dp)) {
                Text("${formatNumber(state.speedKmh, 0)} km/h · ${state.gear?.let { if (it == 0) "N" else "$it.ª" } ?: "—"} · ${formatNumber(state.rpm, 0)} rpm", color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                Text(state.roadName ?: replay.elevationSource, color = Color(0xFFB8C7D9), style = MaterialTheme.typography.bodyMedium)
            }
            Column(modifier = Modifier.align(Alignment.BottomStart).padding(10.dp)) {
                state.markers.take(2).forEach { m ->
                    Text("● ${m.labelPt.take(90)}", color = Color(0xFFFFD166), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Slider(
            value = (controller.positionMs.toFloat() / duration).coerceIn(0f, 1f),
            onValueChange = { frac ->
                controller.seekToFraction(frac.toDouble())
                tick++
            },
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val fraction = controller.positionMs.toFloat() / duration
            Text("${formatNumber(fraction * 100.0, 0)}%", style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = {
                if (playing) { playing = false; controller.pause() } else {
                    if (controller.positionMs >= duration) { controller.restart(); controller.seekTo(0L) }
                    playing = true
                }
            }) { Text(if (playing) "Pausa" else "Reproduzir") }
            OutlinedButton(onClick = {
                controller.restart(); controller.seekTo(0L); playing = false; tick++
            }) { Text("Reiniciar") }
            OutlinedButton(onClick = {
                speedMultiplier = when (speedMultiplier) { 1.0 -> 2.0; 2.0 -> 4.0; 4.0 -> 0.5; else -> 1.0 }
                controller.setSpeed(speedMultiplier)
            }) { Text("${speedMultiplier}×") }
        }
        Text(
            "Reprodução 3D local · ${replay.frames.size} fotogramas · elevação: " +
                when (replay.elevationSource) {
                    "GPS" -> "GPS"; "ROUTE" -> "perfil da rota"; "GPS_AND_ROUTE" -> "GPS + rota"; else -> "indisponível (vista plana)"
                },
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
