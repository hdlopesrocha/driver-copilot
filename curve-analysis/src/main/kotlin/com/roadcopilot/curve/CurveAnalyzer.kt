package com.roadcopilot.curve

import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.LocalPoint
import com.roadcopilot.geo.LocalTangentPlane
import com.roadcopilot.geo.Polyline
import com.roadcopilot.geo.SavitzkyGolay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import com.roadcopilot.geo.toRadians

/** Radius-based classification thresholds and category escalation helpers. */
object CurveClassifier {
    fun baseCategory(minRadiusMeters: Double, config: CurveAnalysisConfig): CurveCategory = when {
        minRadiusMeters >= config.verySlightMinRadius -> CurveCategory.VERY_SLIGHT
        minRadiusMeters >= config.slightMinRadius -> CurveCategory.SLIGHT
        minRadiusMeters >= config.moderateMinRadius -> CurveCategory.MODERATE
        minRadiusMeters >= config.sharpMinRadius -> CurveCategory.SHARP
        else -> CurveCategory.VERY_SHARP
    }

    /** Lower radius bound of the category: the boundary towards the next more severe category. */
    fun lowerBoundRadius(category: CurveCategory, config: CurveAnalysisConfig): Double = when (category) {
        CurveCategory.VERY_SLIGHT -> config.verySlightMinRadius
        CurveCategory.SLIGHT -> config.slightMinRadius
        CurveCategory.MODERATE -> config.moderateMinRadius
        CurveCategory.SHARP -> config.sharpMinRadius
        CurveCategory.VERY_SHARP -> 0.0
    }

    fun escalate(category: CurveCategory): CurveCategory = when (category) {
        CurveCategory.VERY_SLIGHT -> CurveCategory.SLIGHT
        CurveCategory.SLIGHT -> CurveCategory.MODERATE
        CurveCategory.MODERATE -> CurveCategory.SHARP
        CurveCategory.SHARP, CurveCategory.VERY_SHARP -> CurveCategory.VERY_SHARP
    }

    /**
     * Applies the classification modifiers (large heading change near a boundary, optional road
     * context, hairpin rule) to a base category. Returns the final category and an audit note.
     */
    fun resolveCategory(
        baseCategory: CurveCategory,
        minRadiusMeters: Double,
        totalHeadingChangeDeg: Double,
        shape: CurveShape,
        context: CurveContext,
        config: CurveAnalysisConfig,
    ): Pair<CurveCategory, String?> {
        var category = baseCategory
        val notes = ArrayList<String>()
        if (totalHeadingChangeDeg >= config.largeHeadingChangeDeg && baseCategory != CurveCategory.VERY_SHARP) {
            val lower = lowerBoundRadius(baseCategory, config)
            if (lower > 0 && minRadiusMeters < lower * (1.0 + config.boundaryEscalationMargin)) {
                category = escalate(category)
                notes.add("large_heading_near_boundary")
            }
        }
        val contextReasons = ArrayList<String>()
        if (context.roadWidthMeters != null && context.roadWidthMeters < config.narrowRoadWidthMeters) contextReasons.add("narrow_road")
        if (context.approachGradientPercent != null && context.approachGradientPercent <= config.steepDescentPercent) contextReasons.add("steep_descent_approach")
        if (contextReasons.isNotEmpty() && category != CurveCategory.VERY_SHARP) {
            val lower = lowerBoundRadius(category, config)
            if (category == CurveCategory.SHARP || (lower > 0 && minRadiusMeters < lower * (1.0 + config.contextBoundaryMargin))) {
                category = escalate(category)
                notes.add("context:" + contextReasons.joinToString("+"))
            }
        }
        if (shape == CurveShape.HAIRPIN) category = CurveCategory.VERY_SHARP
        return category to notes.takeIf { it.isNotEmpty() }?.joinToString(";")
    }

    /** Re-evaluates a curve with road context discovered after the initial geometry pass. */
    fun applyContext(curve: CurveSegment, context: CurveContext, config: CurveAnalysisConfig): CurveSegment {
        if (context == CurveContext()) return curve
        val (category, note) = resolveCategory(
            curve.baseCategory, curve.minRadiusMeters, curve.totalHeadingChangeDeg, curve.shape, context, config,
        )
        return curve.copy(category = category, classificationNote = note)
    }
}

/**
 * Mathematical road-geometry curve analyzer.
 *
 * Pipeline: resample at uniform spacing -> project to a local tangent plane -> Savitzky-Golay
 * smoothing -> unwrapped heading -> signed curvature (heading derivative over a centred window)
 * plus Menger circumcircle curvature for cross-validation -> hysteresis segmentation with
 * curvature thresholds -> validation on total heading change and length -> merge -> classification,
 * shape detection, confidence -> sequence relationships.
 *
 * Sign convention: curvature is positive for right turns (heading measured clockwise from north).
 */
class CurveAnalyzer(private val config: CurveAnalysisConfig = CurveAnalysisConfig()) {

    private data class Candidate(var sign: Int, var start: Int, var end: Int, var lastStrong: Int)
    private data class Segment(val start: Int, val end: Int, val sign: Int)

    fun analyze(geometry: RoadGeometry, context: CurveContext = CurveContext()): CurveAnalysisResult =
        analyze(geometry.points, geometry.roadId, geometry.provenance, context)

    fun analyze(
        points: List<GeoPoint>,
        roadId: String = "road",
        provenance: CurveProvenance = CurveProvenance.OSM_ROUTE_GEOMETRY,
        context: CurveContext = CurveContext(),
    ): CurveAnalysisResult {
        val originalLength = Polyline.lengthMeters(points)
        val straightLine = if (points.size >= 2) GeoMath.haversineMeters(points.first(), points.last()) else 0.0
        if (points.size < 3) {
            return CurveAnalysisResult(
                emptyList(), emptyList(),
                CurveDiagnostics(points.size, 0, originalLength, straightLine, listOf("insufficient_geometry_points")),
            )
        }
        val resampled = Polyline.resample(points, config.resampleSpacingMeters)
        if (resampled.size < 5) {
            return CurveAnalysisResult(
                emptyList(), emptyList(),
                CurveDiagnostics(points.size, resampled.size, originalLength, straightLine, listOf("geometry_too_short")),
            )
        }
        val n = resampled.size
        val plane = LocalTangentPlane(resampled.first().point)
        val localRaw = resampled.map { plane.toLocal(it.point) }
        val localSmooth = SavitzkyGolay.smooth(localRaw, config.smoothingWindow, config.smoothingPolyOrder)
        val smoothedGeo = localSmooth.map { plane.toGeo(it) }
        val s = DoubleArray(n) { resampled[it].distanceMeters }

        // Unwrapped heading from smoothed geometry (central differences on neighbours).
        val unwrapped = DoubleArray(n)
        for (i in 0 until n) {
            val heading = when {
                i == 0 -> GeoMath.initialBearingDegrees(smoothedGeo[0], smoothedGeo[1])
                i == n - 1 -> GeoMath.initialBearingDegrees(smoothedGeo[n - 2], smoothedGeo[n - 1])
                else -> GeoMath.initialBearingDegrees(smoothedGeo[i - 1], smoothedGeo[i + 1])
            }
            unwrapped[i] = if (i == 0) heading else GeoMath.unwrapHeading(unwrapped[i - 1], heading)
        }

        // Signed curvature estimates.
        val kappa = DoubleArray(n)
        val kappaCircle = DoubleArray(n)
        for (i in 0 until n) {
            val w = min(config.curvatureHalfWindowSamples, min(i, n - 1 - i))
            if (w > 0) {
                val ds = s[i + w] - s[i - w]
                kappa[i] = if (ds > 1e-9) toRadians(unwrapped[i + w] - unwrapped[i - w]) / ds else 0.0
            }
            val cw = min(config.circleHalfWindowSamples, min(i, n - 1 - i))
            if (cw > 0) kappaCircle[i] = mengerCurvature(localSmooth[i - cw], localSmooth[i], localSmooth[i + cw])
        }

        val enterThreshold = 1.0 / config.enterRadiusMeters
        val exitThreshold = 1.0 / config.exitRadiusMeters

        // 1) Core groups: hysteresis growth with opposite-sign splitting and short-gap bridging.
        val cores = ArrayList<Candidate>()
        var current: Candidate? = null
        fun close() {
            current?.let { cores.add(it) }
            current = null
        }
        for (i in 0 until n) {
            val k = kappa[i]
            val absK = abs(k)
            val sign = if (k >= 0) 1 else -1
            val c = current
            if (absK >= enterThreshold) {
                if (c == null) {
                    current = Candidate(sign, i, i, i)
                } else if (c.sign == sign) {
                    c.end = i
                    c.lastStrong = i
                } else {
                    close()
                    current = Candidate(sign, i, i, i)
                }
            } else if (c != null) {
                if (s[i] - s[c.lastStrong] > config.maxGapMeters) {
                    close()
                } else if (absK >= exitThreshold && sign == c.sign) {
                    c.end = i
                }
            }
        }
        close()

        // 2) Extend boundaries while curvature remains above the exit threshold with the same sign.
        val candidates = ArrayList<Candidate>()
        for (core in cores) {
            var a = core.start
            var b = core.end
            while (a > 0 && abs(kappa[a - 1]) >= exitThreshold && signOf(kappa[a - 1]) == core.sign) a--
            while (b < n - 1 && abs(kappa[b + 1]) >= exitThreshold && signOf(kappa[b + 1]) == core.sign) b++
            val headingChange = abs(unwrapped[b] - unwrapped[a])
            val length = s[b] - s[a]
            if (headingChange >= config.minHeadingChangeDeg && length >= config.minLengthMeters) {
                candidates.add(Candidate(core.sign, a, b, b))
            }
        }

        // 3) Merge adjacent same-direction groups separated by a negligible straight gap.
        val merged = ArrayList<Segment>()
        for (cand in candidates.sortedBy { it.start }) {
            val last = merged.lastOrNull()
            if (last != null && last.sign == cand.sign) {
                val gap = s[cand.start] - s[last.end]
                val gapHeading = abs(unwrapped[cand.start] - unwrapped[last.end])
                if (gap <= config.mergeGapMeters && gapHeading <= config.mergeMaxHeadingChangeDeg) {
                    merged[merged.size - 1] = Segment(last.start, cand.end, last.sign)
                    continue
                }
            }
            merged.add(Segment(cand.start, cand.end, cand.sign))
        }

        // 4) Build CurveSegment objects.
        val curves = ArrayList<CurveSegment>()
        for (seg in merged) {
            buildCurve(seg, s, unwrapped, kappa, kappaCircle, smoothedGeo, roadId, provenance, context)?.let { curves.add(it) }
        }

        // 5) Relationships and sequences.
        val linked = linkCurves(curves)
        return CurveAnalysisResult(
            curves = linked.first,
            sequences = linked.second,
            diagnostics = CurveDiagnostics(points.size, n, originalLength, straightLine),
        )
    }

    private fun buildCurve(
        seg: Segment,
        s: DoubleArray,
        unwrapped: DoubleArray,
        kappa: DoubleArray,
        kappaCircle: DoubleArray,
        smoothedGeo: List<GeoPoint>,
        roadId: String,
        provenance: CurveProvenance,
        context: CurveContext,
    ): CurveSegment? {
        val a = seg.start
        val b = seg.end
        val length = s[b] - s[a]
        if (length <= 0.0) return null
        val dThetaDeg = unwrapped[b] - unwrapped[a]
        val totalDeg = abs(dThetaDeg)
        if (totalDeg < 1e-6) return null
        val absK = (a..b).map { abs(kappa[it]) }
        val maxK = absK.maxOrNull() ?: return null
        if (maxK <= 1e-9) return null
        val minRadius = 1.0 / maxK
        val avgRadius = length / toRadians(dThetaDeg.toDouble()).let { abs(it) }
        val direction = if (dThetaDeg > 0) CurveDirection.RIGHT else CurveDirection.LEFT
        val span = b - a

        // Shape detection from curvature distribution along the curve.
        val third = (span / 3).coerceAtLeast(1)
        val meanFirst = (a..min(b, a + third)).map { abs(kappa[it]) }.average()
        val meanLast = (max(a, b - third)..b).map { abs(kappa[it]) }.average()
        val sortedAbsK = absK.sorted()
        val medianK = sortedAbsK[sortedAbsK.size / 2]
        val enoughForShape = span >= 10 && totalDeg >= 25.0
        val hairpin = totalDeg >= config.hairpinMinHeadingChangeDeg && minRadius <= config.hairpinMaxRadiusMeters
        val tightening = enoughForShape && meanLast >= meanFirst * 1.35 && (meanLast - meanFirst) >= 0.0025
        val opening = enoughForShape && meanFirst >= meanLast * 1.35 && (meanFirst - meanLast) >= 0.0025
        val compound = enoughForShape && !tightening && !opening && maxK >= 1.8 * medianK
        val shape = when {
            hairpin -> CurveShape.HAIRPIN
            tightening -> CurveShape.TIGHTENING
            opening -> CurveShape.OPENING
            compound -> CurveShape.COMPOUND
            else -> CurveShape.CONSTANT_RADIUS
        }

        // Classification (rules live in CurveClassifier so other modules can re-apply context).
        val base = CurveClassifier.baseCategory(minRadius, config)
        val category = CurveClassifier.resolveCategory(
            baseCategory = base, minRadiusMeters = minRadius, totalHeadingChangeDeg = totalDeg, shape = shape,
            context = context, config = config,
        ).first
        val classificationNote = CurveClassifier.resolveCategory(
            baseCategory = base, minRadiusMeters = minRadius, totalHeadingChangeDeg = totalDeg, shape = shape,
            context = context, config = config,
        ).second

        // Confidence from cross-method agreement, curvature consistency, length, sample count, provenance.
        val meanK = absK.average()
        val variance = absK.sumOf { (it - meanK).pow(2) } / absK.size
        val cv = if (meanK > 0) sqrt(variance) / meanK else 1.0
        val consistency = 1.0 / (1.0 + 0.75 * cv)
        val maxKCircle = (a..b).maxOfOrNull { abs(kappaCircle[it]) } ?: 0.0
        val agreement = if (maxKCircle > 1e-9) min(maxK, maxKCircle) / maxOf(maxK, maxKCircle) else 0.0
        val lengthFactor = (length / 50.0).coerceIn(0.0, 1.0)
        val samplesFactor = ((span + 1) / 8.0).coerceIn(0.0, 1.0)
        val provenanceFactor = when (provenance) {
            CurveProvenance.SYNTHETIC_TEST -> 1.0
            CurveProvenance.OSM_ROUTE_GEOMETRY, CurveProvenance.OSM_WAY_GEOMETRY -> 0.95
            CurveProvenance.UNKNOWN -> 0.6
        }
        val confidence = (
            (0.45 * agreement + 0.30 * consistency + 0.15 * lengthFactor + 0.10 * samplesFactor) * provenanceFactor
            ).coerceIn(0.05, 1.0)

        val id = String.format(
            Locale.US, "%s:%.1f:%.1f:%s", roadId, s[a], s[b], direction.name.first(),
        )
        return CurveSegment(
            id = id,
            roadId = roadId,
            start = smoothedGeo[a],
            end = smoothedGeo[b],
            entry = smoothedGeo[a],
            exit = smoothedGeo[b],
            direction = direction,
            category = category,
            baseCategory = base,
            shape = shape,
            lengthMeters = length,
            minRadiusMeters = minRadius,
            avgRadiusMeters = avgRadius,
            maxCurvature = maxK,
            totalHeadingChangeDeg = totalDeg,
            confidence = confidence,
            provenance = provenance,
            startOffsetMeters = s[a],
            endOffsetMeters = s[b],
            classificationNote = classificationNote,
        )
    }

    /** Signed Menger curvature of the circumcircle through three local points (positive = right turn). */
    internal fun mengerCurvature(a: LocalPoint, b: LocalPoint, c: LocalPoint): Double {
        val ab = hypot(b.x - a.x, b.y - a.y)
        val bc = hypot(c.x - b.x, c.y - b.y)
        val ca = hypot(a.x - c.x, a.y - c.y)
        val denom = ab * bc * ca
        if (denom < 1e-9) return 0.0
        val cross = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)
        return -2.0 * cross / denom
    }

    private fun signOf(value: Double): Int = if (value >= 0) 1 else -1

    private fun linkCurves(curves: List<CurveSegment>): Pair<List<CurveSegment>, List<CurveSequence>> {
        if (curves.isEmpty()) return emptyList<CurveSegment>() to emptyList()
        val sorted = curves.sortedBy { it.startOffsetMeters }
        val n = sorted.size
        val gaps = arrayOfNulls<Double>(n)
        val nextIds = arrayOfNulls<String>(n)
        for (i in 0 until n - 1) {
            gaps[i] = (sorted[i + 1].startOffsetMeters - sorted[i].endOffsetMeters).coerceAtLeast(0.0)
            nextIds[i] = sorted[i + 1].id
        }

        data class SeqDraft(val type: CurveSequenceType, val indices: List<Int>)
        val drafts = ArrayList<SeqDraft>()

        // Alternating-direction runs: S-curve (joined) vs reverse curve (short straight between).
        var i = 0
        while (i < n - 1) {
            if (sorted[i].direction == sorted[i + 1].direction) { i++; continue }
            var j = i
            while (j < n - 1 && (gaps[j] ?: Double.MAX_VALUE) <= config.reverseCurveMaxGapMeters &&
                sorted[j].direction != sorted[j + 1].direction
            ) j++
            if (j > i) {
                val run = (i..j).toList()
                val maxGap = (i until j).maxOf { gaps[it] ?: 0.0 }
                val type = if (maxGap <= config.sCurveMaxGapMeters) CurveSequenceType.S_CURVE else CurveSequenceType.REVERSE_CURVE
                drafts.add(SeqDraft(type, run))
                i = j
            } else {
                i++
            }
        }

        // Consecutive sharp curves.
        i = 0
        while (i < n) {
            if (sorted[i].category !in setOf(CurveCategory.SHARP, CurveCategory.VERY_SHARP)) { i++; continue }
            var j = i
            while (j < n - 1 && sorted[j + 1].category in setOf(CurveCategory.SHARP, CurveCategory.VERY_SHARP) &&
                (gaps[j] ?: Double.MAX_VALUE) <= config.consecutiveSharpMaxGapMeters
            ) j++
            if (j > i) drafts.add(SeqDraft(CurveSequenceType.CONSECUTIVE_SHARP, (i..j).toList()))
            i = j + 1
        }

        // Generic sequence runs.
        i = 0
        while (i < n) {
            var j = i
            while (j < n - 1 && (gaps[j] ?: Double.MAX_VALUE) <= config.genericSequenceMaxGapMeters) j++
            if (j - i + 1 >= config.genericSequenceMinCurves) drafts.add(SeqDraft(CurveSequenceType.SEQUENCE, (i..j).toList()))
            i = j + 1
        }

        val priority = mapOf(
            CurveSequenceType.CONSECUTIVE_SHARP to 4,
            CurveSequenceType.S_CURVE to 3,
            CurveSequenceType.REVERSE_CURVE to 3,
            CurveSequenceType.SEQUENCE to 2,
        )
        val sequences = drafts.map { draft ->
            val first = sorted[draft.indices.first()]
            val last = sorted[draft.indices.last()]
            CurveSequence(
                id = String.format(Locale.US, "%s:seq:%s:%.1f", first.roadId, draft.type.name, first.startOffsetMeters),
                roadId = first.roadId,
                type = draft.type,
                curveIds = draft.indices.map { sorted[it].id },
                startOffsetMeters = first.startOffsetMeters,
                endOffsetMeters = last.endOffsetMeters,
                startCoordinate = first.start,
                endCoordinate = last.end,
                totalLengthMeters = last.endOffsetMeters - first.startOffsetMeters,
                maxCategory = draft.indices.map { sorted[it].category }.maxByOrNull { it.ordinal }!!,
            )
        }
        val sequenceByCurve = HashMap<String, CurveSequence>()
        for (seq in sequences) {
            for (curveId in seq.curveIds) {
                val existing = sequenceByCurve[curveId]
                if (existing == null || priority.getValue(seq.type) > priority.getValue(existing.type)) {
                    sequenceByCurve[curveId] = seq
                }
            }
        }
        val linkedCurves = sorted.mapIndexed { idx, curve ->
            curve.copy(
                nextCurveId = nextIds[idx],
                nextCurveGapMeters = gaps[idx],
                sequenceId = sequenceByCurve[curve.id]?.id,
            )
        }
        return linkedCurves to sequences
    }
}
