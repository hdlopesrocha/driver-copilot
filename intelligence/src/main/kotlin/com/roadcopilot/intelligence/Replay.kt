package com.roadcopilot.intelligence

import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.LocalTangentPlane
import com.roadcopilot.geo.Polyline
import com.roadcopilot.geo.toRadians
import com.roadcopilot.road.RouteAnalysis
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

@Serializable
data class ReplayFrame(
    val index: Int,
    val timestampMillis: Long,
    val latitude: Double,
    val longitude: Double,
    val elevationMeters: Double? = null,
    val speedKmh: Double? = null,
    val headingDegrees: Double = 0.0,
    val rpm: Double? = null,
    val gear: Int? = null,
    val throttlePercent: Double? = null,
    val engineLoadPercent: Double? = null,
    val lateralAccelMps2: Double? = null,
    val longitudinalAccelMps2: Double? = null,
    val fuelRateLph: Double? = null,
    val routeProgressMeters: Double? = null,
    val roadName: String? = null,
    /** Local tangent plane coordinates in metres: x = east, y = elevation above origin, z = north. */
    val x: Double = 0.0,
    val y: Double = 0.0,
    val z: Double = 0.0,
)

@Serializable
data class ReplayMarker(
    val id: String,
    val frameIndex: Int = 0,
    val timestampMillis: Long,
    val type: String, // CURVE, HAZARD, EVENT, ANNOUNCEMENT, ENVIRONMENTAL, MEMORY
    val labelPt: String,
    val labelEn: String,
    val severity: String = "INFO",
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val x: Double = 0.0,
    val y: Double = 0.0,
    val z: Double = 0.0,
    val details: Map<String, String> = emptyMap(),
)

@Serializable
data class TripReplay(
    val tripId: String,
    val routeId: String? = null,
    val vehicleId: String = "",
    val profileId: String = "",
    val startedAtMillis: Long,
    val endedAtMillis: Long,
    val distanceMeters: Double,
    val frames: List<ReplayFrame>,
    val markers: List<ReplayMarker> = emptyList(),
    val originLatitude: Double = 0.0,
    val originLongitude: Double = 0.0,
    val hasElevation: Boolean = false,
    val elevationSource: String = "UNAVAILABLE",
    val sampleIntervalMs: Long = 1_000L,
    val version: Int = 1,
) {
    val durationMs: Long get() = (endedAtMillis - startedAtMillis).coerceAtLeast(frames.lastOrNull()?.let { it.timestampMillis - (frames.firstOrNull()?.timestampMillis ?: it.timestampMillis) } ?: 0L)
    val topSpeedKmh: Double? get() = frames.mapNotNull { it.speedKmh }.maxOrNull()
    val maxRpm: Double? get() = frames.mapNotNull { it.rpm }.maxOrNull()
    val averageSpeedKmh: Double? get() {
        val speeds = frames.mapNotNull { it.speedKmh }.filter { it >= 0.0 }
        return if (speeds.isEmpty()) null else speeds.average()
    }
    val bounds: ReplayBounds get() {
        if (frames.isEmpty()) return ReplayBounds(0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        return ReplayBounds(
            frames.minOf { it.x }, frames.maxOf { it.x }, frames.minOf { it.z }, frames.maxOf { it.z },
            frames.minOf { it.y }, frames.maxOf { it.y },
        )
    }
    fun markersNear(timestampMillis: Long, windowMs: Long = 500L): List<ReplayMarker> =
        markers.filter { abs(it.timestampMillis - timestampMillis) <= windowMs }
}

data class ReplayBounds(val minX: Double, val maxX: Double, val minZ: Double, val maxZ: Double, val minY: Double, val maxY: Double)

data class ReplayFrameInput(
    val timestampMillis: Long,
    val latitude: Double,
    val longitude: Double,
    val altitudeMeters: Double? = null,
    val speedKmh: Double? = null,
    val headingDegrees: Double? = null,
    val rpm: Double? = null,
    val gear: Int? = null,
    val throttlePercent: Double? = null,
    val engineLoadPercent: Double? = null,
    val lateralAccelMps2: Double? = null,
    val longitudinalAccelMps2: Double? = null,
    val fuelRateLph: Double? = null,
    val routeProgressMeters: Double? = null,
    val roadName: String? = null,
)

/**
 * Records a trip as timestamped 3D frames for later replay. Sampling is throttled to
 * [minIntervalMs] (1 s by default) so long trips remain compact. Elevation uses GPS altitude when
 * present, otherwise the route elevation profile when the progress along the route is known;
 * if neither exists the replay is honestly marked as having no elevation.
 */
class ReplayRecorder(
    private val tripId: String,
    private val routeId: String? = null,
    private val vehicleId: String = "",
    private val profileId: String = "",
    private val analysis: RouteAnalysis? = null,
    private val minIntervalMs: Long = 1_000L,
) {
    private data class RawFrame(
        val input: ReplayFrameInput,
        val elevationMeters: Double?,
        val progressMeters: Double?,
        val roadName: String?,
        val headingDegrees: Double,
    )
    private data class RawMarker(
        val timestampMillis: Long, val type: String, val labelPt: String, val labelEn: String, val severity: String,
        val latitude: Double, val longitude: Double, val details: Map<String, String>, val id: String,
    )

    private val rawFrames = ArrayList<RawFrame>()
    private val rawMarkers = ArrayList<RawMarker>()
    private var startedAt: Long? = null
    private var lastRecordedAt: Long? = null
    private var markerSeq = 0

    val frameCount: Int get() = rawFrames.size
    val firstTimestamp: Long? get() = startedAt

    private fun resolveProgress(point: GeoPoint, explicit: Double?): Double? {
        if (explicit != null && explicit.isFinite()) return explicit.coerceIn(0.0, analysis?.distanceMeters ?: Double.MAX_VALUE)
        val a = analysis ?: return null
        return runCatching { Polyline.nearestPoint(a.geometry, point)?.alongMeters }.getOrNull()?.coerceIn(0.0, a.distanceMeters)
    }

    private fun resolveElevation(input: ReplayFrameInput, progress: Double?): Double? {
        input.altitudeMeters?.takeIf { it.isFinite() && it in -500.0..9_000.0 }?.let { return it }
        val a = analysis ?: return null
        val p = progress ?: return null
        return a.elevationProfile?.elevationAt(p)
    }

    private fun headingFor(input: ReplayFrameInput, previous: RawFrame?): Double {
        input.headingDegrees?.takeIf { it.isFinite() }?.let { return normalizeHeading(it) }
        val prev = previous
        if (prev != null) {
            val a = GeoPoint(prev.input.latitude, prev.input.longitude)
            val b = GeoPoint(input.latitude, input.longitude)
            if (GeoMath.haversineMeters(a, b) > 1.5) return GeoMath.initialBearingDegrees(a, b)
        }
        val a = analysis
        val progress = resolveProgress(GeoPoint(input.latitude, input.longitude), input.routeProgressMeters)
        if (a != null && progress != null) return a.headingAt(progress)
        return prev?.headingDegrees ?: 0.0
    }

    /** Records a frame; returns true when it was stored (throttled by [minIntervalMs] unless [force]). */
    fun record(input: ReplayFrameInput, force: Boolean = false): Boolean {
        val last = lastRecordedAt
        if (last != null && !force && input.timestampMillis - last < minIntervalMs) return false
        if (startedAt == null) startedAt = input.timestampMillis
        val previous = rawFrames.lastOrNull()
        val progress = resolveProgress(GeoPoint(input.latitude, input.longitude), input.routeProgressMeters)
        val elevation = resolveElevation(input, progress)
        val roadName = input.roadName ?: progress?.let { analysis?.roadSegmentAt(it)?.name } ?: analysis?.let { a -> runCatching { a.roadSegmentAt(progress ?: return@runCatching null)?.name }.getOrNull() }
        val frame = RawFrame(input, elevation, progress, roadName, headingFor(input, previous))
        rawFrames.add(frame)
        lastRecordedAt = input.timestampMillis
        return true
    }

    fun addMarker(
        timestampMillis: Long, type: String, labelPt: String, labelEn: String, severity: String = "INFO",
        latitude: Double, longitude: Double, details: Map<String, String> = emptyMap(),
    ): ReplayMarker {
        markerSeq++
        rawMarkers.add(RawMarker(timestampMillis, type, labelPt, labelEn, severity, latitude, longitude, details, "$tripId-m$markerSeq"))
        return ReplayMarker("$tripId-m$markerSeq", 0, timestampMillis, type, labelPt, labelEn, severity, latitude, longitude, details = details)
    }

    /** Adds a marker by route offset; requires the route analysis passed to the recorder. */
    fun addRouteMarker(
        timestampMillis: Long, type: String, labelPt: String, labelEn: String, severity: String = "INFO",
        offsetMeters: Double, details: Map<String, String> = emptyMap(),
    ): ReplayMarker? {
        val a = analysis ?: return null
        val p = a.pointAt(offsetMeters.coerceIn(0.0, a.distanceMeters))
        return addMarker(timestampMillis, type, labelPt, labelEn, severity, p.latitude, p.longitude, details)
    }

    /** Builds the final replay, assigning local 3D coordinates and mapping markers to frames. */
    fun build(endedAtMillis: Long, distanceMeters: Double): TripReplay {
        if (rawFrames.isEmpty()) {
            return TripReplay(
                tripId = tripId, routeId = routeId, vehicleId = vehicleId, profileId = profileId,
                startedAtMillis = startedAt ?: endedAtMillis, endedAtMillis = endedAtMillis, distanceMeters = distanceMeters,
                frames = emptyList(), markers = emptyList(), sampleIntervalMs = minIntervalMs,
            )
        }
        val originGeo = GeoPoint(rawFrames.first().input.latitude, rawFrames.first().input.longitude)
        val plane = LocalTangentPlane(originGeo)
        // Fill missing elevations by linear interpolation between known samples when possible.
        val elevations = rawFrames.map { it.elevationMeters }.toMutableList()
        val knownIdx = elevations.indices.filter { elevations[it] != null }
        if (knownIdx.isNotEmpty()) {
            for ((a, b) in knownIdx.zipWithNext()) {
                val ea = elevations[a]!!; val eb = elevations[b]!!
                val span = (b - a).toDouble()
                for (i in a + 1 until b) {
                    val f = (i - a) / span
                    elevations[i] = ea + (eb - ea) * f
                }
            }
            // Extend ends with nearest known elevation.
            val firstKnown = knownIdx.first(); val lastKnown = knownIdx.last()
            for (i in 0 until firstKnown) elevations[i] = elevations[firstKnown]
            for (i in lastKnown + 1 until elevations.size) elevations[i] = elevations[lastKnown]
        }
        val baseElevation = elevations.firstOrNull { it != null }
        val hasElevation = baseElevation != null
        val frames = rawFrames.mapIndexed { i, raw ->
            val local = plane.toLocal(GeoPoint(raw.input.latitude, raw.input.longitude))
            val y = if (hasElevation && elevations[i] != null) elevations[i]!! - baseElevation!! else 0.0
            ReplayFrame(
                index = i, timestampMillis = raw.input.timestampMillis, latitude = raw.input.latitude, longitude = raw.input.longitude,
                elevationMeters = raw.elevationMeters ?: elevations[i], speedKmh = raw.input.speedKmh, headingDegrees = raw.headingDegrees,
                rpm = raw.input.rpm, gear = raw.input.gear, throttlePercent = raw.input.throttlePercent,
                engineLoadPercent = raw.input.engineLoadPercent, lateralAccelMps2 = raw.input.lateralAccelMps2,
                longitudinalAccelMps2 = raw.input.longitudinalAccelMps2, fuelRateLph = raw.input.fuelRateLph,
                routeProgressMeters = raw.progressMeters, roadName = raw.roadName,
                x = local.x, y = y, z = local.y,
            )
        }
        fun nearestFrame(ts: Long): Int {
            var best = 0; var bestDiff = Long.MAX_VALUE
            for ((i, f) in frames.withIndex()) {
                val diff = abs(f.timestampMillis - ts)
                if (diff < bestDiff) { bestDiff = diff; best = i }
            }
            return best
        }
        val markers = rawMarkers.map { m ->
            val idx = nearestFrame(m.timestampMillis)
            val local = plane.toLocal(GeoPoint(m.latitude, m.longitude))
            val frame = frames[idx]
            ReplayMarker(
                id = m.id, frameIndex = idx, timestampMillis = m.timestampMillis, type = m.type, labelPt = m.labelPt, labelEn = m.labelEn,
                severity = m.severity, latitude = m.latitude, longitude = m.longitude, x = local.x, y = frame.y, z = local.y, details = m.details,
            )
        }.sortedBy { it.timestampMillis }
        val gpsElevationUsed = rawFrames.any { it.input.altitudeMeters != null }
        val routeElevationUsed = rawFrames.any { it.input.altitudeMeters == null && it.elevationMeters != null }
        val source = when {
            !hasElevation -> "UNAVAILABLE"
            gpsElevationUsed && routeElevationUsed -> "GPS_AND_ROUTE"
            gpsElevationUsed -> "GPS"
            else -> "ROUTE"
        }
        return TripReplay(
            tripId = tripId, routeId = routeId, vehicleId = vehicleId, profileId = profileId,
            startedAtMillis = rawFrames.first().input.timestampMillis, endedAtMillis = maxOf(endedAtMillis, rawFrames.last().input.timestampMillis),
            distanceMeters = distanceMeters, frames = frames, markers = markers, originLatitude = originGeo.latitude,
            originLongitude = originGeo.longitude, hasElevation = hasElevation, elevationSource = source, sampleIntervalMs = minIntervalMs,
        )
    }
}

object ReplayCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    fun encode(replay: TripReplay): String = json.encodeToString(TripReplay.serializer(), replay)
    fun decode(raw: String): TripReplay? = runCatching { json.decodeFromString(TripReplay.serializer(), raw) }.getOrNull()
    fun encodeFrames(frames: List<ReplayFrame>): String = json.encodeToString(ListSerializer(ReplayFrame.serializer()), frames)
    fun encodeMarkers(markers: List<ReplayMarker>): String = json.encodeToString(ListSerializer(ReplayMarker.serializer()), markers)
    fun decodeMarkers(raw: String): List<ReplayMarker> =
        runCatching { json.decodeFromString(ListSerializer(ReplayMarker.serializer()), raw) }.getOrDefault(emptyList())
}

data class ReplayMarkerSnapshot(val markers: List<ReplayMarker>)

data class ReplayPlaybackState(
    val timestampMillis: Long,
    val progressFraction: Double,
    val fromFrame: ReplayFrame,
    val toFrame: ReplayFrame,
    val latitude: Double,
    val longitude: Double,
    val x: Double,
    val y: Double,
    val z: Double,
    val speedKmh: Double?,
    val headingDegrees: Double,
    val rpm: Double?,
    val gear: Int?,
    val throttlePercent: Double?,
    val engineLoadPercent: Double?,
    val roadName: String?,
    val markers: List<ReplayMarker>,
)

data class ReplayCameraPose(
    val eyeX: Double, val eyeY: Double, val eyeZ: Double,
    val targetX: Double, val targetY: Double, val targetZ: Double,
    val yawDegrees: Double,
)

/** Pure playback controller for the 3D replay UI. Supports play/pause, seeking and speed control. */
class ReplayPlaybackController(val replay: TripReplay) {
    var playing: Boolean = false
        private set
    var speedMultiplier: Double = 1.0
        private set
    var positionMs: Long = 0L
        private set

    val durationMs: Long get() = replay.durationMs.coerceAtLeast(1L)

    fun play() { playing = true }
    fun pause() { playing = false }
    fun setSpeed(multiplier: Double) { speedMultiplier = multiplier.coerceIn(0.25, 8.0) }
    fun seekTo(ms: Long) { positionMs = ms.coerceIn(0L, durationMs) }
    fun seekToFraction(fraction: Double) { seekTo((fraction.coerceIn(0.0, 1.0) * durationMs).toLong()) }
    fun restart() { positionMs = 0L }

    /** Advances by wall-clock [deltaMs] when playing; returns the new position. */
    fun advance(deltaMs: Long): Long {
        if (playing) positionMs = (positionMs + (deltaMs * speedMultiplier).toLong()).coerceIn(0L, durationMs)
        if (positionMs >= durationMs) playing = false
        return positionMs
    }

    fun stateAt(positionOverrideMs: Long? = null): ReplayPlaybackState? {
        val frames = replay.frames
        if (frames.isEmpty()) return null
        val pos = (positionOverrideMs ?: positionMs).coerceIn(0L, durationMs)
        val ts = frames.first().timestampMillis + pos
        val first = frames.first(); val last = frames.last()
        if (ts <= first.timestampMillis) return stateFor(frames[0], frames[0], 0.0, ts, pos)
        if (ts >= last.timestampMillis) return stateFor(last, last, 0.0, ts, pos)
        var lo = 0; var hi = frames.size - 1
        while (lo + 1 < hi) {
            val mid = (lo + hi) / 2
            if (frames[mid].timestampMillis <= ts) lo = mid else hi = mid
        }
        val a = frames[lo]; val b = frames[hi]
        val span = (b.timestampMillis - a.timestampMillis).coerceAtLeast(1L)
        val f = ((ts - a.timestampMillis).toDouble() / span).coerceIn(0.0, 1.0)
        return stateFor(a, b, f, ts, pos)
    }

    private fun lerp(a: Double?, b: Double?, f: Double): Double? {
        if (a == null && b == null) return null
        if (a == null) return b
        if (b == null) return a
        return a + (b - a) * f
    }

    private fun stateFor(a: ReplayFrame, b: ReplayFrame, f: Double, ts: Long, pos: Long): ReplayPlaybackState {
        val hA = a.headingDegrees; val hB = b.headingDegrees
        var diff = ((hB - hA + 540.0) % 360.0) - 180.0
        if (diff < -180.0) diff += 360.0
        val heading = normalizeHeading(hA + diff * f)
        val markers = replay.markersNear(ts, windowMs = 600L)
        return ReplayPlaybackState(
            timestampMillis = ts, progressFraction = (pos.toDouble() / durationMs).coerceIn(0.0, 1.0),
            fromFrame = a, toFrame = b, latitude = a.latitude + (b.latitude - a.latitude) * f, longitude = a.longitude + (b.longitude - a.longitude) * f,
            x = a.x + (b.x - a.x) * f, y = a.y + (b.y - a.y) * f, z = a.z + (b.z - a.z) * f,
            speedKmh = lerp(a.speedKmh, b.speedKmh, f), headingDegrees = heading, rpm = lerp(a.rpm, b.rpm, f),
            gear = if (f < 0.5) a.gear else b.gear, throttlePercent = lerp(a.throttlePercent, b.throttlePercent, f),
            engineLoadPercent = lerp(a.engineLoadPercent, b.engineLoadPercent, f),
            roadName = if (f < 0.5) a.roadName else b.roadName ?: a.roadName, markers = markers,
        )
    }

    /** Camera behind and above the vehicle looking ahead along its heading. */
    fun cameraPose(state: ReplayPlaybackState, behindMeters: Double = 22.0, heightMeters: Double = 9.0): ReplayCameraPose {
        val rad = toRadians(state.headingDegrees)
        val forwardX = sin(rad); val forwardZ = cos(rad)
        return ReplayCameraPose(
            eyeX = state.x - forwardX * behindMeters, eyeY = state.y + heightMeters, eyeZ = state.z - forwardZ * behindMeters,
            targetX = state.x + forwardX * 12.0, targetY = state.y + 1.0, targetZ = state.z + forwardZ * 12.0,
            yawDegrees = state.headingDegrees,
        )
    }

    fun summaryPt(): String {
        val km = replay.distanceMeters / 1000.0
        val mins = (replay.durationMs / 60_000.0)
        val max = replay.topSpeedKmh?.let { String.format(Locale.US, "%.0f", it) } ?: "—"
        return String.format(Locale.US, "%.2f km · %.1f min · vel. máx. %s km/h · %d pontos", km, mins, max, replay.frames.size)
    }
}

internal fun normalizeHeading(deg: Double): Double {
    var d = deg % 360.0
    if (d < 0.0) d += 360.0
    return d
}

/** Distance in metres between two local points in the horizontal plane. */
internal fun planarDistance(ax: Double, az: Double, bx: Double, bz: Double): Double {
    val dx = ax - bx; val dz = az - bz
    return sqrt(dx * dx + dz * dz)
}
