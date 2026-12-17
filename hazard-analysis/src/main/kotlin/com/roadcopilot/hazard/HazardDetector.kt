package com.roadcopilot.hazard

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.curve.CurveSegment
import com.roadcopilot.curve.CurveSequence
import com.roadcopilot.curve.CurveSequenceType
import com.roadcopilot.curve.CurveShape
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * Creates geometry-derived (inferred) hazards from curves and merges hazards from different
 * sources. Inferred hazards always keep [MappingStatus.INFERRED] and [HazardSource.GEOMETRY_ANALYSIS].
 */
object HazardDetector {
    private val sharpCategories = setOf(CurveCategory.SHARP, CurveCategory.VERY_SHARP)

    /**
     * @param routeOffsetMeters added to curve offsets when curves were analysed on a sub-geometry.
     */
    fun fromCurves(
        curves: List<CurveSegment>,
        sequences: List<CurveSequence>,
        routeOffsetMeters: Double = 0.0,
    ): List<Hazard> {
        val hazards = ArrayList<Hazard>()
        for (curve in curves) {
            val start = curve.startOffsetMeters + routeOffsetMeters
            val end = curve.endOffsetMeters + routeOffsetMeters
            val type: HazardType?
            val severity: HazardSeverity
            when {
                curve.shape == CurveShape.HAIRPIN -> {
                    type = HazardType.HAIRPIN
                    severity = HazardSeverity.HIGH
                }
                curve.category == CurveCategory.VERY_SHARP -> {
                    type = HazardType.SHARP_BEND
                    severity = HazardSeverity.HIGH
                }
                curve.category == CurveCategory.SHARP -> {
                    type = HazardType.SHARP_BEND
                    severity = HazardSeverity.MEDIUM
                }
                else -> {
                    type = null
                    severity = HazardSeverity.LOW
                }
            }
            if (type != null) {
                hazards.add(
                    Hazard(
                        id = "geom:${curve.id}:${type.name}",
                        type = type,
                        severity = severity,
                        confidence = (curve.confidence * 0.9).coerceIn(0.05, 0.9),
                        source = HazardSource.GEOMETRY_ANALYSIS,
                        mapping = MappingStatus.INFERRED,
                        roadId = curve.roadId,
                        location = curve.entry,
                        startCoord = curve.start,
                        endCoord = curve.end,
                        startOffsetMeters = start,
                        endOffsetMeters = end,
                        relatedCurveId = curve.id,
                        attributes = mapOf(
                            "category" to curve.category.name,
                            "direction" to curve.direction.name,
                            "minRadiusMeters" to String.format(Locale.US, "%.1f", curve.minRadiusMeters),
                            "totalHeadingChangeDeg" to String.format(Locale.US, "%.1f", curve.totalHeadingChangeDeg),
                        ),
                    ),
                )
            }
        }

        // Consecutive bends: sharp-curve runs and generic sequences of three or more curves.
        for (seq in sequences) {
            val isSharpRun = seq.type == CurveSequenceType.CONSECUTIVE_SHARP
            val isLongRun = seq.type == CurveSequenceType.SEQUENCE && seq.curveIds.size >= 3
            if (!isSharpRun && !isLongRun) continue
            val related = curves.filter { it.id in seq.curveIds }
            val confidence = if (related.isEmpty()) 0.5 else (related.map { it.confidence }.average() * 0.85).coerceIn(0.05, 0.85)
            hazards.add(
                Hazard(
                    id = "geom:seq:${seq.id}:CONSECUTIVE_BENDS",
                    type = HazardType.CONSECUTIVE_BENDS,
                    severity = HazardSeverity.MEDIUM,
                    confidence = confidence,
                    source = HazardSource.GEOMETRY_ANALYSIS,
                    mapping = MappingStatus.INFERRED,
                    roadId = seq.roadId,
                    location = seq.startCoordinate,
                    startCoord = seq.startCoordinate,
                    endCoord = seq.endCoordinate,
                    startOffsetMeters = seq.startOffsetMeters + routeOffsetMeters,
                    endOffsetMeters = seq.endOffsetMeters + routeOffsetMeters,
                    attributes = mapOf(
                        "sequenceType" to seq.type.name,
                        "curveCount" to seq.curveIds.size.toString(),
                        "maxCategory" to seq.maxCategory.name,
                    ),
                ),
            )
        }

        // Sudden curvature changes: adjacent curves within 40 m whose peak curvature differs by 3x or more.
        val byStart = curves.sortedBy { it.startOffsetMeters }
        for (i in 0 until byStart.size - 1) {
            val first = byStart[i]
            val second = byStart[i + 1]
            val gap = second.startOffsetMeters - first.endOffsetMeters
            if (gap > 40.0) continue
            val small = minOf(first.maxCurvature, second.maxCurvature)
            val large = maxOf(first.maxCurvature, second.maxCurvature)
            if (small <= 1e-9 || large / small < 3.0) continue
            val offset = second.startOffsetMeters + routeOffsetMeters
            hazards.add(
                Hazard(
                    id = "geom:${second.id}:SUDDEN_CURVATURE_CHANGE",
                    type = HazardType.SUDDEN_CURVATURE_CHANGE,
                    severity = HazardSeverity.MEDIUM,
                    confidence = (minOf(first.confidence, second.confidence) * 0.8).coerceIn(0.05, 0.85),
                    source = HazardSource.GEOMETRY_ANALYSIS,
                    mapping = MappingStatus.INFERRED,
                    roadId = second.roadId,
                    location = second.entry,
                    startCoord = second.start,
                    endCoord = second.start,
                    startOffsetMeters = offset,
                    endOffsetMeters = offset,
                    relatedCurveId = second.id,
                    attributes = mapOf(
                        "previousCurveId" to first.id,
                        "curvatureRatio" to String.format(Locale.US, "%.1f", large / small),
                    ),
                ),
            )
        }
        return hazards
    }

    /**
     * Merges duplicate hazards of the same type whose intervals overlap (within [toleranceMeters]).
     * Explicitly mapped information wins over inferred information; severity takes the maximum.
     */
    fun merge(hazards: List<Hazard>, toleranceMeters: Double = 30.0): List<Hazard> {
        val result = ArrayList<Hazard>()
        val sorted = hazards.sortedWith(
            compareBy<Hazard>({ it.type.ordinal }, { it.startOffsetMeters ?: Double.MAX_VALUE }, { it.id }),
        )
        for (hazard in sorted) {
            val existing = result.indexOfLast { existing ->
                existing.type == hazard.type && sameSpan(existing, hazard, toleranceMeters)
            }
            if (existing < 0) {
                result.add(hazard)
                continue
            }
            val a = result[existing]
            val primary = choosePrimary(a, hazard)
            val secondary = if (primary === a) hazard else a
            val start = listOfNotNull(primary.startOffsetMeters, secondary.startOffsetMeters).minOrNull()
            val end = listOfNotNull(primary.endOffsetMeters, secondary.endOffsetMeters).maxOrNull()
            val mergedStart = if (start != null && primary.startOffsetMeters != null) minOf(primary.startOffsetMeters, secondary.startOffsetMeters ?: primary.startOffsetMeters) else primary.startOffsetMeters
            val merged = primary.copy(
                severity = if (a.severity.ordinal >= hazard.severity.ordinal) a.severity else hazard.severity,
                confidence = max(a.confidence, hazard.confidence).coerceAtMost(if (primary.mapping == MappingStatus.EXPLICITLY_MAPPED) 0.95 else primary.confidence),
                startOffsetMeters = mergedStart,
                endOffsetMeters = if (end != null && primary.startOffsetMeters != null) maxOf(primary.endOffsetMeters ?: end, secondary.endOffsetMeters ?: end) else primary.endOffsetMeters,
                relatedCurveId = primary.relatedCurveId ?: secondary.relatedCurveId,
                attributes = primary.attributes + secondary.attributes,
                source = primary.source,
                mapping = primary.mapping,
                startCoord = primary.startCoord,
                endCoord = primary.endCoord,
            )
            result[existing] = merged
        }
        return result.sortedWith(compareBy({ it.startOffsetMeters ?: Double.MAX_VALUE }, { it.type.ordinal }))
    }

    private fun sameSpan(a: Hazard, b: Hazard, toleranceMeters: Double): Boolean {
        val aStart = a.startOffsetMeters
        val bStart = b.startOffsetMeters
        if (aStart != null && bStart != null) {
            val aEnd = a.endOffsetMeters ?: aStart
            val bEnd = b.endOffsetMeters ?: bStart
            return aStart <= bEnd + toleranceMeters && bStart <= aEnd + toleranceMeters
        }
        if (aStart == null && bStart == null) {
            return a.location.latitude == b.location.latitude && a.location.longitude == b.location.longitude
        }
        return false
    }

    private fun choosePrimary(a: Hazard, b: Hazard): Hazard {
        val aExplicit = a.mapping == MappingStatus.EXPLICITLY_MAPPED
        val bExplicit = b.mapping == MappingStatus.EXPLICITLY_MAPPED
        if (aExplicit != bExplicit) return if (aExplicit) a else b
        return if (a.confidence >= b.confidence) a else b
    }

    /** Convenience: sharpness score used by tests and diagnostics. */
    fun curvatureRatio(a: CurveSegment, b: CurveSegment): Double {
        val small = minOf(abs(a.maxCurvature), abs(b.maxCurvature))
        return if (small <= 1e-9) Double.POSITIVE_INFINITY else max(abs(a.maxCurvature), abs(b.maxCurvature)) / small
    }
}
