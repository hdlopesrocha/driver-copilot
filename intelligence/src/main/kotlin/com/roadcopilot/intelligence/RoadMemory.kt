package com.roadcopilot.intelligence

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.Polyline
import com.roadcopilot.hazard.HazardSeverity
import com.roadcopilot.hazard.HazardType
import com.roadcopilot.road.RouteAnalysis
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt

@Serializable
enum class RoadMemoryKind(val labelPt: String, val labelEn: String) {
    RECURRING_FOG("Nevoeiro recorrente", "Recurring fog"),
    RECURRING_ICE("Gelo recorrente", "Recurring ice"),
    WET_SURFACE("Piso frequentemente molhado", "Frequently wet surface"),
    POOR_SURFACE("Piso degradado/não pavimentado", "Poor/unpaved surface"),
    NARROW_ROAD("Estrada estreita", "Narrow road"),
    SHARP_CURVE("Curva apertada/gancho", "Sharp curve/hairpin"),
    CURVE_SEQUENCE("Sequência de curvas", "Curve sequence"),
    STEEP_DESCENT("Descida acentuada", "Steep descent"),
    STEEP_CLIMB("Subida acentuada", "Steep climb"),
    FLOOD_PRONE("Zona de vau/inundação", "Ford/flood-prone area"),
    LANDSLIDE_PRONE("Zona de deslizamento/queda de pedras", "Landslide/falling rocks area"),
    FORD("Vau", "Ford"),
    TUNNEL("Túnel", "Tunnel"),
    BRIDGE("Ponte", "Bridge"),
    ROADWORKS("Obras", "Roadworks"),
    USER_NOTE("Nota do condutor", "Driver note"),
}

@Serializable
data class RoadMemoryEntry(
    val id: String,
    val segmentKey: String,
    val kind: RoadMemoryKind,
    val latitude: Double,
    val longitude: Double,
    val radiusMeters: Double = 120.0,
    val roadName: String? = null,
    val textPt: String,
    val textEn: String,
    val conditions: Set<String> = emptySet(),
    val firstSeenAtMillis: Long,
    val lastSeenAtMillis: Long,
    val observationCount: Int = 1,
    val dayKeys: Set<String> = emptySet(),
    val source: String = "TRIP_OBSERVATION",
    val confidence: Double = 0.4,
    val dismissed: Boolean = false,
) {
    val averageDayCoverage: Int get() = dayKeys.size
}

@Serializable
data class RoadMemorySegment(
    val segmentKey: String,
    val centerLat: Double,
    val centerLon: Double,
    val roadName: String? = null,
    val visitCount: Int = 0,
    val firstVisitedAtMillis: Long = 0L,
    val lastVisitedAtMillis: Long = 0L,
    val distanceMeters: Double = 0.0,
    val curveCount: Int = 0,
    val hazardCount: Int = 0,
    val conditionsSeen: Set<String> = emptySet(),
)

data class RoadMemorySuggestion(
    val entryId: String,
    val kind: RoadMemoryKind,
    val distanceAheadMeters: Double,
    val textPt: String,
    val textEn: String,
    val confidence: Double,
    val observationCount: Int,
    val conditions: Set<String> = emptySet(),
    val source: String = "LOCAL_MEMORY",
)

/**
 * Road Intelligence Memory: a local, on-device memory of road segments and recurring features
 * (sharp curve clusters, poor surface, repeatedly wet/foggy/icy stretches, user notes...). Memory
 * entries gain confidence with repeated observations on distinct days and decay slowly when old.
 * Nothing leaves the device; entries can be inspected, dismissed, deleted or cleared. Memory
 * suggestions are always labelled as local memory (not map facts and not real-time observations).
 */
class RoadIntelligenceMemory {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val entries = LinkedHashMap<String, RoadMemoryEntry>()
    private val segments = LinkedHashMap<String, RoadMemorySegment>()

    // ------------------------------------------------------------------ grid helpers

    /** Spatial grid cell key of roughly [cellMeters] resolution. */
    fun segmentKey(latitude: Double, longitude: Double, cellMeters: Double = 250.0): String {
        val latStep = cellMeters / 111_320.0
        val cosLat = cos(Math.toRadians(latitude)).coerceAtLeast(0.05)
        val lonStep = latStep / cosLat
        val latIdx = floor(latitude / latStep).toInt()
        val lonIdx = floor(longitude / lonStep).toInt()
        return "${cellMeters.roundToInt()}:$latIdx:$lonIdx"
    }

    private fun dayKey(ms: Long): String = DateTimeFormatter.ISO_LOCAL_DATE.format(Instant.ofEpochMilli(ms).atOffset(ZoneOffset.UTC))

    private fun confidenceFor(count: Int, days: Int, lastSeenAtMillis: Long, nowMillis: Long): Double {
        val base = 0.32 + 0.48 * (1.0 - exp(-count / 3.2)) + 0.10 * (days.coerceAtMost(4) / 4.0)
        val ageDays = ((nowMillis - lastSeenAtMillis).coerceAtLeast(0L)) / 86_400_000.0
        val decay = when { ageDays <= 90 -> 1.0; ageDays <= 180 -> 0.9; ageDays <= 365 -> 0.72; else -> 0.5 }
        return (base * decay).coerceIn(0.12, 0.94)
    }

    // ------------------------------------------------------------------ entries

    fun allEntries(includeDismissed: Boolean = false): List<RoadMemoryEntry> =
        entries.values.filter { includeDismissed || !it.dismissed }.sortedByDescending { it.lastSeenAtMillis }

    fun activeEntries(): List<RoadMemoryEntry> = entries.values.filter { !it.dismissed }

    fun entry(id: String): RoadMemoryEntry? = entries[id]

    fun loadEntries(rows: List<RoadMemoryEntry>) {
        entries.clear()
        rows.forEach { entries[it.id] = it }
    }

    fun loadSegments(rows: List<RoadMemorySegment>) {
        segments.clear()
        rows.forEach { segments[it.segmentKey] = it }
    }

    fun allSegments(): List<RoadMemorySegment> = segments.values.sortedByDescending { it.lastVisitedAtMillis }

    fun encodeEntries(): String = json.encodeToString(ListSerializer(RoadMemoryEntry.serializer()), entries.values.toList())
    fun encodeSegments(): String = json.encodeToString(ListSerializer(RoadMemorySegment.serializer()), segments.values.toList())

    fun decodeEntries(raw: String): List<RoadMemoryEntry> =
        runCatching { json.decodeFromString(ListSerializer(RoadMemoryEntry.serializer()), raw) }.getOrDefault(emptyList())

    fun decodeSegments(raw: String): List<RoadMemorySegment> =
        runCatching { json.decodeFromString(ListSerializer(RoadMemorySegment.serializer()), raw) }.getOrDefault(emptyList())

    /** Inserts or reinforces an observation. Confidence is recomputed from recurrence, days and age. */
    fun recordObservation(
        kind: RoadMemoryKind, latitude: Double, longitude: Double, roadName: String? = null,
        textPt: String, textEn: String, conditions: Set<String> = emptySet(), nowMillis: Long,
        source: String = "TRIP_OBSERVATION", radiusMeters: Double = 120.0,
    ): RoadMemoryEntry {
        val segKey = segmentKey(latitude, longitude)
        val condSuffix = conditions.sorted().joinToString("+").ifEmpty { "ANY" }
        val id = "${kind.name}:$segKey:$condSuffix"
        val existing = entries[id]
        val today = dayKey(nowMillis)
        val updated = if (existing == null) {
            RoadMemoryEntry(
                id = id, segmentKey = segKey, kind = kind, latitude = latitude, longitude = longitude, radiusMeters = radiusMeters,
                roadName = roadName, textPt = textPt, textEn = textEn, conditions = conditions, firstSeenAtMillis = nowMillis,
                lastSeenAtMillis = nowMillis, observationCount = 1, dayKeys = setOf(today), source = source,
                confidence = confidenceFor(1, 1, nowMillis, nowMillis),
            )
        } else {
            val count = existing.observationCount + 1
            val days = existing.dayKeys + today
            existing.copy(
                lastSeenAtMillis = maxOf(existing.lastSeenAtMillis, nowMillis), observationCount = count, dayKeys = days,
                conditions = existing.conditions + conditions, roadName = existing.roadName ?: roadName,
                textPt = textPt.ifBlank { existing.textPt }, textEn = textEn.ifBlank { existing.textEn },
                source = if (existing.source == "USER_NOTE") existing.source else source,
                confidence = confidenceFor(count, days.size, maxOf(existing.lastSeenAtMillis, nowMillis), nowMillis),
            )
        }
        entries[id] = updated
        return updated
    }

    /** Adds a user note anchored to a location; notes are stored locally as personal memory. */
    fun addUserNote(latitude: Double, longitude: Double, text: String, roadName: String? = null, nowMillis: Long): RoadMemoryEntry? {
        val clean = text.trim()
        if (clean.length < 3) return null
        val segKey = segmentKey(latitude, longitude)
        val id = "USER_NOTE:$segKey:${clean.hashCode().toUInt()}"
        val today = dayKey(nowMillis)
        val existing = entries[id]
        val updated = if (existing == null) {
            RoadMemoryEntry(
                id = id, segmentKey = segKey, kind = RoadMemoryKind.USER_NOTE, latitude = latitude, longitude = longitude,
                radiusMeters = 150.0, roadName = roadName, textPt = clean.take(240), textEn = clean.take(240),
                firstSeenAtMillis = nowMillis, lastSeenAtMillis = nowMillis, observationCount = 1, dayKeys = setOf(today),
                source = "USER_NOTE", confidence = 0.9,
            )
        } else {
            val days = existing.dayKeys + today
            existing.copy(
                lastSeenAtMillis = nowMillis, observationCount = existing.observationCount + 1, dayKeys = days,
                confidence = maxOf(0.9, confidenceFor(existing.observationCount + 1, days.size, nowMillis, nowMillis)),
            )
        }
        entries[id] = updated
        return updated
    }

    fun dismissEntry(id: String, dismissed: Boolean = true): Boolean {
        val existing = entries[id] ?: return false
        entries[id] = existing.copy(dismissed = dismissed)
        return true
    }

    fun deleteEntry(id: String): Boolean = entries.remove(id) != null

    fun clearAll(): Int {
        val n = entries.size
        entries.clear(); segments.clear()
        return n
    }

    /** Removes entries not seen for more than [days] days (user notes are kept unless older than [days]). */
    fun pruneOlderThan(days: Int, nowMillis: Long): Int {
        val cutoff = nowMillis - days.coerceAtLeast(1) * 86_400_000L
        val toRemove = entries.values.filter { it.lastSeenAtMillis < cutoff }.map { it.id }
        toRemove.forEach { entries.remove(it) }
        return toRemove.size
    }

    // ------------------------------------------------------------------ segment visits

    fun visitSegment(
        latitude: Double, longitude: Double, roadName: String?, distanceMeters: Double,
        curveCount: Int = 0, hazardCount: Int = 0, conditions: Set<String> = emptySet(), nowMillis: Long,
    ): RoadMemorySegment {
        val key = segmentKey(latitude, longitude)
        val existing = segments[key]
        val updated = if (existing == null) {
            RoadMemorySegment(
                segmentKey = key, centerLat = latitude, centerLon = longitude, roadName = roadName, visitCount = 1,
                firstVisitedAtMillis = nowMillis, lastVisitedAtMillis = nowMillis, distanceMeters = distanceMeters.coerceAtLeast(0.0),
                curveCount = curveCount, hazardCount = hazardCount, conditionsSeen = conditions,
            )
        } else {
            existing.copy(
                roadName = existing.roadName ?: roadName, visitCount = existing.visitCount + 1, lastVisitedAtMillis = maxOf(existing.lastVisitedAtMillis, nowMillis),
                distanceMeters = existing.distanceMeters + distanceMeters.coerceAtLeast(0.0), curveCount = maxOf(existing.curveCount, curveCount),
                hazardCount = maxOf(existing.hazardCount, hazardCount), conditionsSeen = existing.conditionsSeen + conditions,
            )
        }
        segments[key] = updated
        return updated
    }

    // ------------------------------------------------------------------ learning from trips

    /**
     * Extracts memorable road features from an analysed route (called when a trip finishes and is
     * not excluded from learning). Records notable curves/sequences, steep gradients, poor/narrow
     * surface and mapped environmental/infrastructure hazards. [conditions] describes observed
     * trip conditions (e.g. RAIN, FOG, COLD, NIGHT) and is attached for future relevance filtering.
     */
    fun recordFromTrip(analysis: RouteAnalysis, conditions: Set<String>, nowMillis: Long, routeName: String? = null): Int {
        var added = 0
        fun pointAt(d: Double): GeoPoint = analysis.pointAt(d)
        // Sharp curve clusters / hairpins.
        for (rc in analysis.curves) {
            val c = rc.curve
            if (c.category == CurveCategory.VERY_SHARP || c.shape == com.roadcopilot.curve.CurveShape.HAIRPIN) {
                val mid = ((c.startOffsetMeters + c.endOffsetMeters) / 2.0).coerceIn(0.0, analysis.distanceMeters)
                val p = pointAt(mid)
                recordObservation(
                    RoadMemoryKind.SHARP_CURVE, p.latitude, p.longitude, rc.roadName ?: routeName,
                    textPt = "curva muito apertada${if (c.shape == com.roadcopilot.curve.CurveShape.HAIRPIN) " em gancho" else ""}" + (rc.roadName?.let { " ($it)" } ?: ""),
                    textEn = "very sharp curve${if (c.shape == com.roadcopilot.curve.CurveShape.HAIRPIN) " / hairpin" else ""}" + (rc.roadName?.let { " ($it)" } ?: ""),
                    conditions = emptySet(), nowMillis = nowMillis,
                ); added++
            }
        }
        // Consecutive sharp sequence.
        val sharpCurves = analysis.curves.filter { it.curve.category == CurveCategory.SHARP || it.curve.category == CurveCategory.VERY_SHARP }
        if (sharpCurves.size >= 2) {
            val clusterStart = sharpCurves.first().entryOffsetMeters
            val p = pointAt(clusterStart.coerceIn(0.0, analysis.distanceMeters))
            recordObservation(
                RoadMemoryKind.CURVE_SEQUENCE, p.latitude, p.longitude, sharpCurves.first().roadName ?: routeName,
                textPt = "sequência com ${sharpCurves.size} curvas exigentes",
                textEn = "sequence with ${sharpCurves.size} demanding curves", conditions = emptySet(), nowMillis = nowMillis,
            ); added++
        }
        // Hazards (mapped or inferred, excluding pure curve geometry already covered above).
        for (h in analysis.hazards) {
            val kind = when (h.type) {
                HazardType.STEEP_DESCENT, HazardType.DESCENT_BEFORE_SHARP_CURVE -> RoadMemoryKind.STEEP_DESCENT
                HazardType.STEEP_CLIMB -> RoadMemoryKind.STEEP_CLIMB
                HazardType.GRAVEL_ROAD, HazardType.UNPAVED_ROAD, HazardType.COBBLESTONE_ROAD, HazardType.SAND_ROAD, HazardType.MUD_ROAD, HazardType.POOR_SURFACE -> RoadMemoryKind.POOR_SURFACE
                HazardType.NARROW_ROAD, HazardType.SINGLE_LANE_ROAD, HazardType.NARROW_BRIDGE -> RoadMemoryKind.NARROW_ROAD
                HazardType.FORD, HazardType.FLOOD_PRONE_CROSSING -> RoadMemoryKind.FLOOD_PRONE
                HazardType.LANDSLIDE, HazardType.FALLING_ROCKS -> RoadMemoryKind.LANDSLIDE_PRONE
                HazardType.TUNNEL -> RoadMemoryKind.TUNNEL
                HazardType.ROADWORKS -> RoadMemoryKind.ROADWORKS
                else -> null
            } ?: continue
            if (h.severity == HazardSeverity.INFO && kind != RoadMemoryKind.TUNNEL) continue
            val offset = (h.startOffsetMeters ?: 0.0).coerceIn(0.0, analysis.distanceMeters)
            val p = pointAt(offset)
            val roadName = analysis.roadSegmentAt(offset)?.name ?: routeName
            val (pt, en) = when (kind) {
                RoadMemoryKind.STEEP_DESCENT -> "descida acentuada" to "steep descent"
                RoadMemoryKind.STEEP_CLIMB -> "subida acentuada" to "steep climb"
                RoadMemoryKind.POOR_SURFACE -> "piso degradado ou não pavimentado" to "poor or unpaved surface"
                RoadMemoryKind.NARROW_ROAD -> "troço estreito" to "narrow stretch"
                RoadMemoryKind.FLOOD_PRONE -> "zona de vau/inundação" to "ford/flood-prone area"
                RoadMemoryKind.LANDSLIDE_PRONE -> "zona de risco de deslizamento/queda de pedras" to "landslide/falling rocks risk area"
                RoadMemoryKind.TUNNEL -> "túnel" to "tunnel"
                RoadMemoryKind.ROADWORKS -> "obras na via" to "roadworks"
                else -> kind.labelPt to kind.labelEn
            }
            // Environmental hazards only become recurring memory with observed weather conditions.
            val envConditions = when (h.type) {
                HazardType.FORD, HazardType.FLOOD_PRONE_CROSSING -> conditions.intersect(setOf("RAIN", "STORM", "WET")).ifEmpty { emptySet() }
                else -> emptySet()
            }
            recordObservation(
                kind, p.latitude, p.longitude, roadName, pt + (roadName?.let { " ($it)" } ?: ""), en + (roadName?.let { " ($it)" } ?: ""),
                conditions = envConditions, nowMillis = nowMillis,
            ); added++
        }
        // Weather-conditioned recurring risks along notable segments when the driver actually met them.
        if ("FOG" in conditions) {
            // Only record when route geometry has a depression or bridge-like exposure? Without weather evidence we use hazards.
            val fogHazards = analysis.hazards.filter { it.type == HazardType.FORD || it.category == com.roadcopilot.hazard.HazardCategory.ELEVATION }
            fogHazards.firstOrNull()?.let { h ->
                val p = pointAt((h.startOffsetMeters ?: 0.0).coerceIn(0.0, analysis.distanceMeters))
                recordObservation(
                    RoadMemoryKind.RECURRING_FOG, p.latitude, p.longitude, routeName,
                    "zona sujeita a nevoeiro em viagens anteriores", "area prone to fog on previous trips",
                    conditions = setOf("FOG"), nowMillis = nowMillis,
                ); added++
            }
        }
        if (conditions.any { it == "RAIN" || it == "WET" }) {
            val wetSensitive = analysis.hazards.firstOrNull { it.type == HazardType.FORD || it.type == HazardType.FLOOD_PRONE_CROSSING || it.category == com.roadcopilot.hazard.HazardCategory.ROAD_SURFACE }
            wetSensitive?.let { h ->
                val p = pointAt((h.startOffsetMeters ?: 0.0).coerceIn(0.0, analysis.distanceMeters))
                recordObservation(
                    RoadMemoryKind.WET_SURFACE, p.latitude, p.longitude, routeName,
                    "piso sensível à chuva em viagens anteriores", "rain-sensitive surface on previous trips",
                    conditions = setOf("RAIN"), nowMillis = nowMillis,
                ); added++
            }
        }
        // Segment visits: sample every ~1 km (or fewer for short routes).
        val step = if (analysis.distanceMeters > 30_000.0) 2_000.0 else 1_000.0
        var d = 0.0
        while (d <= analysis.distanceMeters) {
            val p = pointAt(d)
            val seg = analysis.roadSegmentAt(d)
            val curvesHere = analysis.curves.count { d in it.entryOffsetMeters..it.exitOffsetMeters }
            visitSegment(
                p.latitude, p.longitude, seg?.name, distanceMeters = step.coerceAtMost(analysis.distanceMeters - d + 1.0),
                curveCount = curvesHere, hazardCount = analysis.hazards.count { it.startOffsetMeters != null && abs((it.startOffsetMeters ?: 0.0) - d) <= step / 2 }, conditions = conditions, nowMillis = nowMillis,
            )
            d += step
        }
        return added
    }

    // ------------------------------------------------------------------ suggestions for live road

    /**
     * Returns memory suggestions relevant to the road ahead. Conditions filter relevance: memories
     * tied to weather conditions only surface when comparable conditions are known; structural
     * memories surface regardless but with slightly lower confidence.
     */
    fun suggestionsFor(
        analysis: RouteAnalysis, progressMeters: Double, horizonMeters: Double,
        conditions: Set<String> = emptySet(), nowMillis: Long, max: Int = 3,
    ): List<RoadMemorySuggestion> {
        if (entries.isEmpty()) return emptyList()
        val end = (progressMeters + horizonMeters).coerceAtMost(analysis.distanceMeters)
        if (end <= progressMeters + 5.0) return emptyList()
        val sampleCount = ((end - progressMeters) / 50.0).toInt().coerceIn(4, 60)
        val samples = (0..sampleCount).map { i ->
            val d = progressMeters + (end - progressMeters) * i / sampleCount
            d to analysis.pointAt(d)
        }
        val results = ArrayList<RoadMemorySuggestion>()
        for (entry in entries.values) {
            if (entry.dismissed) continue
            val ageDays = ((nowMillis - entry.lastSeenAtMillis).coerceAtLeast(0L)) / 86_400_000.0
            if (ageDays > 730.0) continue
            var bestDistance = Double.MAX_VALUE
            var bestAhead = Double.MAX_VALUE
            val anchor = GeoPoint(entry.latitude, entry.longitude)
            for ((d, p) in samples) {
                val dist = GeoMath.haversineMeters(anchor, p)
                if (dist < bestDistance) { bestDistance = dist; bestAhead = d }
            }
            val tolerance = entry.radiusMeters.coerceAtLeast(90.0)
            if (bestDistance > tolerance) continue
            val conditionsRelevant = when {
                entry.conditions.isEmpty() -> true
                conditions.isEmpty() -> entry.kind == RoadMemoryKind.USER_NOTE // weather-specific memory needs matching conditions
                entry.conditions.any { it in conditions } -> true
                else -> false
            }
            if (!conditionsRelevant) continue
            val relevance = when {
                entry.conditions.isEmpty() -> 1.0
                entry.conditions.any { it in conditions } -> 1.0
                else -> 0.75
            }
            val dec = when { ageDays <= 90 -> 1.0; ageDays <= 180 -> 0.9; ageDays <= 365 -> 0.75; else -> 0.55 }
            val effectiveConfidence = (entry.confidence * relevance * dec).coerceIn(0.0, 0.94)
            if (effectiveConfidence < 0.3) continue
            val ahead = (bestAhead - progressMeters).coerceAtLeast(0.0)
            val distanceTextPt = if (ahead >= 1000.0) String.format(Locale.US, "%.1f km", ahead / 1000.0) else "${(ahead / 10.0).roundToInt().coerceAtLeast(1) * 10} m"
            val recurrencePt = when { entry.observationCount >= 3 -> "observado ${entry.observationCount} vezes"; entry.observationCount == 2 -> "observado 2 vezes"; else -> "registado localmente" }
            val recurrenceEn = when { entry.observationCount >= 3 -> "observed ${entry.observationCount} times"; entry.observationCount == 2 -> "observed twice"; else -> "recorded locally" }
            val condPt = if (entry.conditions.isEmpty()) "" else " em condições ${entry.conditions.joinToString("/")}"
            val condEn = if (entry.conditions.isEmpty()) "" else " in ${entry.conditions.joinToString("/")} conditions"
            results.add(
                RoadMemorySuggestion(
                    entryId = entry.id, kind = entry.kind, distanceAheadMeters = ahead,
                    textPt = "Memória local ($recurrencePt): ${entry.textPt}$condPt a ${distanceTextPt}.",
                    textEn = "Local memory ($recurrenceEn): ${entry.textEn}$condEn in $distanceTextPt.",
                    confidence = effectiveConfidence, observationCount = entry.observationCount, conditions = entry.conditions,
                ),
            )
        }
        // Prefer more confident and closer memories; never repeat more than one suggestion per kind.
        return results.sortedWith(compareByDescending<RoadMemorySuggestion> { it.confidence }.thenBy { it.distanceAheadMeters })
            .distinctBy { it.kind }.take(max.coerceAtLeast(1))
    }

    /** Counts per memory kind for UI summaries. */
    fun countsByKind(): Map<RoadMemoryKind, Int> = activeEntries().groupingBy { it.kind }.eachCount()
}
