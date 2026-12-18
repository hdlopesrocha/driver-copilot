package com.roadcopilot.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

private data class V3(val x: Float, val y: Float, val z: Float)

private operator fun V3.minus(other: V3): V3 = V3(x - other.x, y - other.y, z - other.z)

private fun V3.dot(other: V3): Float = x * other.x + y * other.y + z * other.z

private fun V3.cross(other: V3): V3 = V3(
    y * other.z - z * other.y,
    z * other.x - x * other.z,
    x * other.y - y * other.x,
)

private fun V3.length(): Float = sqrt(x * x + y * y + z * z).coerceAtLeast(1e-6f)

private fun V3.normalized(): V3 {
    val len = length()
    return V3(x / len, y / len, z / len)
}

private data class RawFace(val indices: List<Int>, val color: Color)

private data class LowPolyMesh(
    val vertices: List<V3>,
    val faces: List<RawFace>,
    val length: Float,
    val width: Float,
    val height: Float,
)

private class MeshBuilder {
    private val vertices = ArrayList<V3>()
    private val faces = ArrayList<RawFace>()
    private var minX = Float.MAX_VALUE
    private var maxX = -Float.MAX_VALUE
    private var minY = Float.MAX_VALUE
    private var maxY = -Float.MAX_VALUE
    private var minZ = Float.MAX_VALUE
    private var maxZ = -Float.MAX_VALUE

    fun vertex(x: Float, y: Float, z: Float): Int {
        vertices.add(V3(x, y, z))
        minX = minOf(minX, x); maxX = maxOf(maxX, x)
        minY = minOf(minY, y); maxY = maxOf(maxY, y)
        minZ = minOf(minZ, z); maxZ = maxOf(maxZ, z)
        return vertices.size - 1
    }

    fun face(indices: List<Int>, color: Color) {
        faces.add(RawFace(indices, color))
    }

    fun box(
        x0: Float, x1: Float, y0: Float, y1: Float, z0: Float, z1: Float,
        color: Color,
        topColor: Color = color,
        bottomColor: Color = color,
        rearColor: Color = color,
        frontColor: Color = color,
        sideColor: Color = color,
    ) {
        val v0 = vertex(x0, y0, z0)
        val v1 = vertex(x1, y0, z0)
        val v2 = vertex(x1, y1, z0)
        val v3 = vertex(x0, y1, z0)
        val v4 = vertex(x0, y0, z1)
        val v5 = vertex(x1, y0, z1)
        val v6 = vertex(x1, y1, z1)
        val v7 = vertex(x0, y1, z1)
        face(listOf(v4, v5, v6, v7), topColor)
        face(listOf(v3, v2, v1, v0), bottomColor)
        face(listOf(v0, v1, v5, v4), rearColor)
        face(listOf(v2, v3, v7, v6), frontColor)
        face(listOf(v3, v0, v4, v7), sideColor)
        face(listOf(v1, v2, v6, v5), sideColor)
    }

    fun frustum(
        z0: Float, z1: Float,
        bx0: Float, bx1: Float, by0: Float, by1: Float,
        tx0: Float, tx1: Float, ty0: Float, ty1: Float,
        color: Color,
        topColor: Color = color,
        bottomColor: Color = color,
        rearColor: Color = color,
        frontColor: Color = color,
        sideColor: Color = color,
        leftColor: Color = sideColor,
        rightColor: Color = sideColor,
    ) {
        val b0 = vertex(bx0, by0, z0)
        val b1 = vertex(bx1, by0, z0)
        val b2 = vertex(bx1, by1, z0)
        val b3 = vertex(bx0, by1, z0)
        val t0 = vertex(tx0, ty0, z1)
        val t1 = vertex(tx1, ty0, z1)
        val t2 = vertex(tx1, ty1, z1)
        val t3 = vertex(tx0, ty1, z1)
        face(listOf(t0, t1, t2, t3), topColor)
        face(listOf(b3, b2, b1, b0), bottomColor)
        face(listOf(b0, b1, t1, t0), rearColor)
        face(listOf(b2, b3, t3, t2), frontColor)
        face(listOf(b3, b0, t0, t3), leftColor)
        face(listOf(b1, b2, t2, t1), rightColor)
    }

    fun cylinderX(
        x0: Float, x1: Float, y: Float, z: Float, radius: Float,
        segments: Int = 8, sideColor: Color, capColor: Color,
    ) {
        val leftRing = ArrayList<Int>()
        val rightRing = ArrayList<Int>()
        for (i in 0 until segments) {
            val angle = (i.toDouble() / segments) * Math.PI * 2.0
            val dy = (cos(angle) * radius).toFloat()
            val dz = (sin(angle) * radius).toFloat()
            leftRing.add(vertex(x0, y + dy, z + dz))
            rightRing.add(vertex(x1, y + dy, z + dz))
        }
        for (i in 0 until segments) {
            val j = (i + 1) % segments
            face(listOf(leftRing[i], rightRing[i], rightRing[j], leftRing[j]), sideColor)
        }
        face(leftRing, capColor)
        face(rightRing.reversed(), capColor)
    }

    fun build(): LowPolyMesh = LowPolyMesh(
        vertices = vertices,
        faces = faces,
        length = (maxY - minY).coerceAtLeast(0.1f),
        width = (maxX - minX).coerceAtLeast(0.1f),
        height = (maxZ - minZ).coerceAtLeast(0.1f),
    )
}

private object LowPolyVehicleFactory {
    private val wheels = Color(0xFF111827)
    private val hub = Color(0xFF4B5563)
    private val glass = Color(0xFF1B2A3A)
    private val darkTrim = Color(0xFF1F2937)
    private val tailLight = Color(0xFFEF4444)
    private val headLight = Color(0xFFFDE68A)
    private val skin = Color(0xFFF2C8A0)
    private val pants = Color(0xFF1F2937)

    private val cache = HashMap<String, LowPolyMesh>()

    fun mesh(kind: String): LowPolyMesh = cache.getOrPut(kind) {
        when (kind) {
            "van" -> van()
            "truck" -> truck()
            "motorcycle" -> motorcycle()
            "bicycle" -> bicycle(ebike = false)
            "ebike" -> bicycle(ebike = true)
            "escooter" -> escooter()
            "pedestrian" -> pedestrian()
            else -> car()
        }
    }

    private fun car(): LowPolyMesh = MeshBuilder().apply {
        val body = Color(0xFF2F8FFF)
        val roof = Color(0xFF6FE7FF)
        // Lower body and tapered cabin.
        box(-0.88f, 0.88f, -2.12f, 2.12f, 0.34f, 0.92f, body)
        frustum(
            0.92f, 1.46f,
            -0.82f, 0.82f, -1.18f, 0.78f,
            -0.66f, 0.66f, -0.86f, 0.28f,
            color = glass, topColor = roof, sideColor = glass,
            rearColor = glass, frontColor = glass, leftColor = glass, rightColor = glass,
        )
        // Wheels (8-sided low-poly cylinders).
        cylinderX(-1.02f, -0.78f, 1.34f, 0.34f, 0.34f, 8, wheels, hub)
        cylinderX(0.78f, 1.02f, 1.34f, 0.34f, 0.34f, 8, wheels, hub)
        cylinderX(-1.02f, -0.78f, -1.34f, 0.34f, 0.34f, 8, wheels, hub)
        cylinderX(0.78f, 1.02f, -1.34f, 0.34f, 0.34f, 8, wheels, hub)
        // Lights and mirrors.
        box(-0.78f, -0.50f, -2.14f, -2.10f, 0.62f, 0.76f, tailLight)
        box(0.50f, 0.78f, -2.14f, -2.10f, 0.62f, 0.76f, tailLight)
        box(-0.78f, -0.50f, 2.10f, 2.14f, 0.62f, 0.76f, headLight)
        box(0.50f, 0.78f, 2.10f, 2.14f, 0.62f, 0.76f, headLight)
        box(0.86f, 1.02f, 0.58f, 0.76f, 0.98f, 1.10f, body)
        box(-1.02f, -0.86f, 0.58f, 0.76f, 0.98f, 1.10f, body)
    }.build()

    private fun van(): LowPolyMesh = MeshBuilder().apply {
        val body = Color(0xFF39D98A)
        val roof = Color(0xFF86EFAC)
        box(-0.96f, 0.96f, -2.62f, 2.62f, 0.40f, 2.16f, body, topColor = roof)
        // Rear doors/window and cab windscreen hints.
        box(-0.72f, 0.72f, -2.65f, -2.60f, 1.36f, 1.94f, glass)
        box(-0.03f, 0.03f, -2.66f, -2.62f, 0.65f, 2.05f, darkTrim)
        box(-0.82f, -0.67f, -2.66f, -2.62f, 0.70f, 0.92f, tailLight)
        box(0.67f, 0.82f, -2.66f, -2.62f, 0.70f, 0.92f, tailLight)
        box(-0.72f, 0.72f, 2.60f, 2.65f, 1.34f, 1.94f, glass)
        cylinderX(-1.08f, -0.82f, 1.70f, 0.38f, 0.38f, 8, wheels, hub)
        cylinderX(0.82f, 1.08f, 1.70f, 0.38f, 0.38f, 8, wheels, hub)
        cylinderX(-1.08f, -0.82f, -1.68f, 0.38f, 0.38f, 8, wheels, hub)
        cylinderX(0.82f, 1.08f, -1.68f, 0.38f, 0.38f, 8, wheels, hub)
        box(0.96f, 1.10f, 0.90f, 1.08f, 1.30f, 1.46f, body)
        box(-1.10f, -0.96f, 0.90f, 1.08f, 1.30f, 1.46f, body)
    }.build()

    private fun truck(): LowPolyMesh = MeshBuilder().apply {
        val cab = Color(0xFFFFB300)
        val cargo = Color(0xFF94A3B8)
        val cargoTop = Color(0xFFCBD5E1)
        // Cargo box behind the cab.
        box(-1.26f, 1.26f, -4.68f, 2.34f, 0.86f, 3.50f, cargo, topColor = cargoTop)
        // Cab at the front.
        box(-1.12f, 1.12f, 2.42f, 4.72f, 0.56f, 2.86f, cab, topColor = Color(0xFFFFD166))
        box(-0.95f, 0.95f, 4.72f, 4.78f, 1.78f, 2.56f, glass)
        box(-0.86f, 0.86f, -4.72f, -4.68f, 1.10f, 1.20f, darkTrim)
        box(-1.02f, -0.78f, -4.74f, -4.68f, 0.95f, 1.15f, tailLight)
        box(0.78f, 1.02f, -4.74f, -4.68f, 0.95f, 1.15f, tailLight)
        // Three axles.
        listOf(4.02f, -2.55f, -3.82f).forEach { axleY ->
            cylinderX(-1.45f, -1.16f, axleY, 0.47f, 0.47f, 8, wheels, hub)
            cylinderX(1.16f, 1.45f, axleY, 0.47f, 0.47f, 8, wheels, hub)
        }
    }.build()

    private fun motorcycle(): LowPolyMesh = MeshBuilder().apply {
        val body = Color(0xFFFF5A5F)
        cylinderX(-0.07f, 0.07f, 0.68f, 0.32f, 0.32f, 8, wheels, hub)
        cylinderX(-0.07f, 0.07f, -0.68f, 0.32f, 0.32f, 8, wheels, hub)
        box(-0.17f, 0.17f, -0.36f, 0.34f, 0.34f, 0.62f, darkTrim)
        frustum(
            0.62f, 0.88f,
            -0.20f, 0.20f, -0.08f, 0.44f,
            -0.14f, 0.14f, 0.02f, 0.34f,
            color = body, topColor = Color(0xFFFF8A8D),
        )
        box(-0.18f, 0.18f, -0.50f, 0.02f, 0.78f, 0.90f, darkTrim)
        box(-0.34f, 0.34f, 0.50f, 0.56f, 1.00f, 1.06f, darkTrim)
        box(-0.03f, 0.03f, 0.56f, 0.72f, 0.34f, 1.02f, Color(0xFF64748B))
        box(-0.10f, 0.10f, -0.78f, -0.72f, 0.67f, 0.78f, tailLight)
    }.build()

    private fun bicycle(ebike: Boolean): LowPolyMesh = MeshBuilder().apply {
        val frame = if (ebike) Color(0xFF22C55E) else Color(0xFF9BE564)
        cylinderX(-0.025f, 0.025f, 0.56f, 0.34f, 0.34f, 10, wheels, Color(0xFF64748B))
        cylinderX(-0.025f, 0.025f, -0.56f, 0.34f, 0.34f, 10, wheels, Color(0xFF64748B))
        val t = 0.055f
        // Main frame tubes as thin boxes.
        box(-t, t, -0.34f, 0.34f, 0.84f, 0.84f + t * 2, frame)
        box(-t, t, -0.34f - t, -0.34f + t, 0.44f, 0.9f, frame)
        box(-t, t, 0.30f - t, 0.30f + t, 0.62f, 0.90f, frame)
        box(-t, t, -0.28f, 0.30f, 0.52f, 0.58f, frame)
        box(-0.04f, 0.04f, 0.40f, 0.50f, 0.34f, 0.92f, Color(0xFF64748B))
        box(-0.25f, 0.25f, 0.47f, 0.51f, 0.96f, 1.01f, darkTrim)
        box(-0.08f, 0.08f, -0.40f, -0.23f, 0.90f, 0.96f, darkTrim)
        if (ebike) box(-0.055f, 0.055f, -0.10f, 0.26f, 0.64f, 0.78f, Color(0xFF334155))
    }.build()

    private fun escooter(): LowPolyMesh = MeshBuilder().apply {
        val deck = Color(0xFF6FE7FF)
        cylinderX(-0.03f, 0.03f, 0.42f, 0.12f, 0.12f, 8, wheels, hub)
        cylinderX(-0.03f, 0.03f, -0.42f, 0.12f, 0.12f, 8, wheels, hub)
        box(-0.13f, 0.13f, -0.24f, 0.26f, 0.10f, 0.18f, deck)
        box(-0.025f, 0.025f, 0.34f, 0.40f, 0.16f, 1.02f, Color(0xFF475569))
        box(-0.21f, 0.21f, 0.34f, 0.40f, 1.00f, 1.05f, darkTrim)
        box(-0.06f, 0.06f, -0.46f, -0.40f, 0.18f, 0.27f, tailLight)
    }.build()

    private fun pedestrian(): LowPolyMesh = MeshBuilder().apply {
        val jacket = Color(0xFF0EA5E9)
        // Walking pose: one leg forward, one back; simple low-poly boxes and an octahedral head.
        box(-0.17f, -0.03f, 0.02f, 0.20f, 0.08f, 0.88f, pants)
        box(0.03f, 0.17f, -0.20f, -0.02f, 0.08f, 0.88f, pants)
        box(-0.18f, -0.02f, 0.0f, 0.26f, 0.03f, 0.10f, darkTrim)
        box(0.02f, 0.18f, -0.26f, 0.0f, 0.03f, 0.10f, darkTrim)
        box(-0.22f, 0.22f, -0.12f, 0.12f, 0.88f, 1.38f, jacket, topColor = Color(0xFF38BDF8))
        box(-0.34f, -0.22f, -0.08f, 0.06f, 0.90f, 1.32f, jacket)
        box(0.22f, 0.34f, -0.06f, 0.08f, 0.90f, 1.32f, jacket)
        // Head octahedron.
        val top = vertex(0f, 0f, 1.76f)
        val bottom = vertex(0f, 0f, 1.44f)
        val ring = listOf(
            vertex(0.14f, 0f, 1.60f),
            vertex(0f, 0.14f, 1.60f),
            vertex(-0.14f, 0f, 1.60f),
            vertex(0f, -0.14f, 1.60f),
        )
        for (i in 0 until 4) {
            val j = (i + 1) % 4
            face(listOf(top, ring[i], ring[j]), skin)
            face(listOf(bottom, ring[j], ring[i]), skin)
        }
    }.build()
}

internal fun DrawScope.drawVehicle3D(kind: String, center: Offset, maxSizePx: Float) {
    val mesh = LowPolyVehicleFactory.mesh(kind)
    val elevation = Math.toRadians(32.0)
    val sinE = sin(elevation).toFloat()
    val cosE = cos(elevation).toFloat()
    val targetHeight = mesh.height * 0.34f
    val distance = max(max(mesh.length * 1.15f, mesh.width * 2.6f), mesh.height * 2.4f) + 0.8f
    val focal = maxSizePx * 1.25f
    val target = V3(0f, 0f, targetHeight)
    val camera = V3(0f, -distance * cosE, targetHeight + distance * sinE)
    val forward = V3(0f, cosE, -sinE)
    val up = V3(0f, sinE, cosE)
    val light = V3(-0.45f, 0.2f, 0.9f).normalized()

    // Ground shadow/aura.
    val groundV = V3(0f, 0f, 0f) - camera
    val groundDepth = groundV.dot(forward).coerceAtLeast(0.1f)
    val groundX = center.x + groundV.x * focal / groundDepth
    val groundY = center.y - groundV.dot(up) * focal / groundDepth
    drawOval(
        color = Color(0x33000000),
        topLeft = Offset(groundX - maxSizePx * 0.30f, groundY - maxSizePx * 0.08f),
        size = androidx.compose.ui.geometry.Size(maxSizePx * 0.60f, maxSizePx * 0.22f),
    )

    data class ProjectedFace(val path: Path, val color: Color, val depth: Float)
    val projected = ArrayList<ProjectedFace>(mesh.faces.size)
    for (face in mesh.faces) {
        val world = face.indices.map { mesh.vertices[it] }
        if (world.size < 3) continue
        val normal = (world[1] - world[0]).cross(world[2] - world[0]).normalized()
        val brightness = (0.58f + 0.42f * abs(normal.dot(light))).coerceIn(0f, 1.25f)
        val shaded = Color(
            red = (face.color.red * brightness).coerceIn(0f, 1f),
            green = (face.color.green * brightness).coerceIn(0f, 1f),
            blue = (face.color.blue * brightness).coerceIn(0f, 1f),
            alpha = face.color.alpha,
        )
        val screenPoints = ArrayList<Offset>(world.size)
        var depthSum = 0f
        var valid = true
        for (vertex in world) {
            val relative = vertex - camera
            val depth = relative.dot(forward)
            if (depth <= 0.05f) { valid = false; break }
            val sx = center.x + relative.x * focal / depth
            val sy = center.y - relative.dot(up) * focal / depth
            screenPoints.add(Offset(sx, sy))
            depthSum += depth
        }
        if (!valid) continue
        val path = Path().apply {
            moveTo(screenPoints[0].x, screenPoints[0].y)
            for (i in 1 until screenPoints.size) lineTo(screenPoints[i].x, screenPoints[i].y)
            close()
        }
        projected.add(ProjectedFace(path, shaded, depthSum / world.size))
    }
    projected.sortByDescending { it.depth }
    val outlineWidth = (maxSizePx * 0.015f).coerceAtLeast(1f)
    for (face in projected) {
        drawPath(face.path, face.color)
        drawPath(
            face.path,
            color = Color(0x44000000),
            style = Stroke(width = outlineWidth, join = androidx.compose.ui.graphics.StrokeJoin.Round),
        )
    }
}

@Composable
fun Vehicle3DMarker(kind: String, modifier: Modifier = Modifier) {
    Box(modifier = modifier) {
        Canvas(modifier = Modifier.matchParentSize()) {
            drawVehicle3D(kind, Offset(size.width / 2f, size.height / 2f), size.minDimension)
        }
    }
}
