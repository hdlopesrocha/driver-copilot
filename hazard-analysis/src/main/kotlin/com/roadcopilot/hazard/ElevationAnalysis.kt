package com.roadcopilot.hazard

import com.roadcopilot.geo.GeoPoint
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class ElevationSample(val distanceMeters: Double, val elevationMeters: Double)

data class GradientPoint(val distanceMeters: Double, val gradientPercent: Double)

data class ElevationSection(
    val type: HazardType,
    val startMeters: Double,
    val endMeters: Double,
    val meanGradientPercent: Double,
    val extremeGradientPercent: Double,
) {
    val lengthMeters: Double get() = (endMeters - startMeters).coerceAtLeast(0.0)
}

data class ElevationConfig(
    val gradientHalfWindowMeters: Double = 50.0,
    val medianWindow: Int = 3,
    val steepPercent: Double = 6.0,
    val heavySteepPercent: Double = 9.0,
    val minSectionMeters: Double = 150.0,
    val sectionMergeGapMeters: Double = 60.0,
    val abruptDeltaPercent: Double = 5.0,
    val abruptWindowMeters: Double = 100.0,
    val abruptMinSeparationMeters: Double = 200.0,
    val minSamples: Int = 3,
    val minProfileLengthMeters: Double = 20.0,
)

data class ElevationProfile(
    val samples: List<ElevationSample>,
    val gradients: List<GradientPoint>,
    val totalAscentMeters: Double,
    val totalDescentMeters: Double,
    val minElevationMeters: Double,
    val maxElevationMeters: Double,
) {
    val analyzed: Boolean get() = samples.size >= 2

    fun elevationAt(distanceMeters: Double): Double? {
        if (samples.isEmpty()) return null
        if (distanceMeters <= samples.first().distanceMeters) return samples.first().elevationMeters
        if (distanceMeters >= samples.last().distanceMeters) return samples.last().elevationMeters
        val idx = samples.indexOfLast { it.distanceMeters <= distanceMeters }
        val a = samples[idx]
        val b = samples[(idx + 1).coerceAtMost(samples.size - 1)]
        val span = b.distanceMeters - a.distanceMeters
        if (span <= 1e-9) return a.elevationMeters
        val f = ((distanceMeters - a.distanceMeters) / span).coerceIn(0.0, 1.0)
        return a.elevationMeters + (b.elevationMeters - a.elevationMeters) * f
    }

    /** Interpolated gradient (%) at [distanceMeters]; null when outside the analyzed range. */
    fun gradientAt(distanceMeters: Double): Double? {
        if (gradients.isEmpty()) return null
        if (distanceMeters < gradients.first().distanceMeters - 1e-6 || distanceMeters > gradients.last().distanceMeters + 1e-6) return null
        val idx = gradients.indexOfLast { it.distanceMeters <= distanceMeters }.coerceAtLeast(0)
        val a = gradients[idx]
        if (a.distanceMeters >= distanceMeters - 1e-9 || idx >= gradients.lastIndex) {
            if (idx + 1 < gradients.size && a.distanceMeters < distanceMeters) {
                val b = gradients[idx + 1]
                val span = b.distanceMeters - a.distanceMeters
                if (span > 1e-9) {
                    val f = ((distanceMeters - a.distanceMeters) / span).coerceIn(0.0, 1.0)
                    return a.gradientPercent + (b.gradientPercent - a.gradientPercent) * f
                }
            }
            return a.gradientPercent
        }
        val b = gradients[idx + 1]
        val span = b.distanceMeters - a.distanceMeters
        if (span <= 1e-9) return a.gradientPercent
        val f = ((distanceMeters - a.distanceMeters) / span).coerceIn(0.0, 1.0)
        return a.gradientPercent + (b.gradientPercent - a.gradientPercent) * f
    }

    /** Distance-weighted mean gradient between two route distances, or null when no data overlaps. */
    fun meanGradient(fromMeters: Double, toMeters: Double): Double? {
        if (toMeters <= fromMeters || gradients.size < 2) return null
        var weighted = 0.0
        var total = 0.0
        for (i in 0 until gradients.size - 1) {
            val a = gradients[i]
            val b = gradients[i + 1]
            val segStart = maxOf(a.distanceMeters, fromMeters)
            val segEnd = minOf(b.distanceMeters, toMeters)
            if (segEnd <= segStart) continue
            val span = b.distanceMeters - a.distanceMeters
            if (span <= 1e-9) continue
            val gStart = a.gradientPercent + (b.gradientPercent - a.gradientPercent) * ((segStart - a.distanceMeters) / span)
            val gEnd = a.gradientPercent + (b.gradientPercent - a.gradientPercent) * ((segEnd - a.distanceMeters) / span)
            val overlap = segEnd - segStart
            weighted += ((gStart + gEnd) / 2.0) * overlap
            total += overlap
        }
        return if (total > 0.0) weighted / total else null
    }
}

data class ElevationAnalysis(
    val profile: ElevationProfile?,
    val sections: List<ElevationSection>,
    val warnings: List<String> = emptyList(),
) {
    val available: Boolean get() = profile != null
}

/**
 * Terrain analysis: median filtering, least-squares gradient estimation over a sliding distance
 * window, steep climb/descent sections, abrupt gradient changes and ascent/descent totals.
 * Missing or insufficient data produces an explicit unavailable result, never a default gradient.
 */
class ElevationProfileAnalyzer(private val config: ElevationConfig = ElevationConfig()) {

    fun analyze(rawSamples: List<ElevationSample?>): ElevationAnalysis {
        val valid = rawSamples.filterNotNull()
            .filter { it.distanceMeters.isFinite() && it.elevationMeters.isFinite() && it.distanceMeters >= 0.0 }
            .sortedBy { it.distanceMeters }
        if (valid.size < config.minSamples || valid.last().distanceMeters - valid.first().distanceMeters < config.minProfileLengthMeters) {
            return ElevationAnalysis(null, emptyList(), listOf("elevation_unavailable"))
        }
        // Median filter elevations (distances preserved). Manual implementation keeps null-free typed list.
        val half = config.medianWindow / 2
        val filteredElevation = valid.indices.map { i ->
            if (i == 0 || i == valid.lastIndex) valid[i].elevationMeters // keep endpoints: no boundary bias
            else {
                val window = (i - half..i + half).mapNotNull { j -> valid.getOrNull(j)?.elevationMeters }.sorted()
                window[window.size / 2]
            }
        }
        val samples = valid.mapIndexed { i, s -> s.copy(elevationMeters = filteredElevation[i]) }
        val s = samples.map { it.distanceMeters }
        val h = samples.map { it.elevationMeters }

        val gradients = ArrayList<GradientPoint>(samples.size)
        for (i in samples.indices) {
            var lo = i
            while (lo > 0 && (lo == i || s[i] - s[lo] < config.gradientHalfWindowMeters)) lo--
            var hi = i
            while (hi < samples.lastIndex && (hi == i || s[hi] - s[i] < config.gradientHalfWindowMeters)) hi++
            if (lo == hi) continue
            var sumX = 0.0
            var sumY = 0.0
            val count = (hi - lo + 1).toDouble()
            for (j in lo..hi) {
                sumX += s[j]
                sumY += h[j]
            }
            val meanX = sumX / count
            val meanY = sumY / count
            var num = 0.0
            var den = 0.0
            for (j in lo..hi) {
                val dx = s[j] - meanX
                num += dx * (h[j] - meanY)
                den += dx * dx
            }
            val gradient = if (den > 1e-9) 100.0 * num / den else 0.0
            gradients.add(GradientPoint(s[i], gradient))
        }
        if (gradients.size < 2) return ElevationAnalysis(null, emptyList(), listOf("elevation_unavailable"))

        // Ascent / descent from filtered samples.
        var ascent = 0.0
        var descent = 0.0
        for (i in 1 until samples.size) {
            val delta = samples[i].elevationMeters - samples[i - 1].elevationMeters
            if (delta > 0) ascent += delta else descent -= delta
        }
        val profile = ElevationProfile(
            samples = samples,
            gradients = gradients,
            totalAscentMeters = ascent,
            totalDescentMeters = descent,
            minElevationMeters = samples.minOf { it.elevationMeters },
            maxElevationMeters = samples.maxOf { it.elevationMeters },
        )

        // Steep sections with run merging.
        data class Run(val sign: Int, var startIdx: Int, var endIdx: Int)
        val runs = ArrayList<Run>()
        var active: Run? = null
        for (i in gradients.indices) {
            val sign = when {
                gradients[i].gradientPercent <= -config.steepPercent -> -1
                gradients[i].gradientPercent >= config.steepPercent -> 1
                else -> 0
            }
            val a = active
            if (sign == 0) {
                if (a != null) {
                    runs.add(a); active = null
                }
            } else if (a == null) {
                active = Run(sign, i, i)
            } else if (a.sign == sign) {
                a.endIdx = i
            } else {
                runs.add(a); active = Run(sign, i, i)
            }
        }
        active?.let { runs.add(it) }

        // Merge same-sign runs separated by short gaps, then filter by minimum length.
        val merged = ArrayList<Run>()
        for (run in runs) {
            val last = merged.lastOrNull()
            if (last != null && last.sign == run.sign && gradients[run.startIdx].distanceMeters - gradients[last.endIdx].distanceMeters <= config.sectionMergeGapMeters) {
                last.endIdx = run.endIdx
            } else merged.add(run)
        }
        val sections = ArrayList<ElevationSection>()
        for (run in merged) {
            val startM = gradients[run.startIdx].distanceMeters
            val endM = gradients[run.endIdx].distanceMeters
            if (endM - startM < config.minSectionMeters) continue
            val values = gradients.subList(run.startIdx, run.endIdx + 1).map { it.gradientPercent }
            val mean = values.average()
            val extreme = if (run.sign < 0) values.minOf { it } else values.maxOf { it }
            val type = if (run.sign < 0) HazardType.STEEP_DESCENT else HazardType.STEEP_CLIMB
            sections.add(ElevationSection(type, startM, endM, mean, extreme))
        }

        // Abrupt gradient changes between consecutive windows.
        val candidates = ArrayList<Pair<Double, Double>>() // distance, delta
        for (gp in gradients) {
            val d = gp.distanceMeters
            val before = gradients.filter { it.distanceMeters >= d - config.abruptWindowMeters && it.distanceMeters < d - 1e-9 }
            val after = gradients.filter { it.distanceMeters > d + 1e-9 && it.distanceMeters <= d + config.abruptWindowMeters }
            if (before.size < 2 || after.size < 2) continue
            val delta = after.map { it.gradientPercent }.average() - before.map { it.gradientPercent }.average()
            if (abs(delta) >= config.abruptDeltaPercent) candidates.add(d to delta)
        }
        val abrupt = ArrayList<Pair<Double, Double>>()
        for (cand in candidates.sortedByDescending { abs(it.second) }) {
            if (abrupt.none { abs(it.first - cand.first) < config.abruptMinSeparationMeters }) abrupt.add(cand)
        }
        for ((d, delta) in abrupt.sortedBy { it.first }) {
            val start = (d - config.abruptWindowMeters / 2.0).coerceAtLeast(0.0)
            val end = d + config.abruptWindowMeters / 2.0
            sections.add(
                ElevationSection(
                    type = HazardType.ABRUPT_GRADIENT_CHANGE,
                    startMeters = start,
                    endMeters = end,
                    meanGradientPercent = delta,
                    extremeGradientPercent = delta,
                ),
            )
        }
        return ElevationAnalysis(profile, sections.sortedBy { it.startMeters })
    }
}

/** Conversion of elevation analysis results into hazards with provenance and coordinates. */
object ElevationHazards {
    fun fromAnalysis(
        analysis: ElevationAnalysis,
        roadId: String,
        pointAt: (Double) -> GeoPoint,
        routeOffsetMeters: Double = 0.0,
    ): List<Hazard> {
        val hazards = ArrayList<Hazard>()
        for (section in analysis.sections) {
            val type = section.type
            val severity = when (type) {
                HazardType.STEEP_DESCENT ->
                    if (abs(section.extremeGradientPercent) >= 9.0) HazardSeverity.HIGH else HazardSeverity.MEDIUM
                HazardType.STEEP_CLIMB ->
                    if (abs(section.extremeGradientPercent) >= 9.0) HazardSeverity.MEDIUM else HazardSeverity.LOW
                else -> type.defaultSeverity
            }
            val start = section.startMeters
            val end = section.endMeters
            val startCoord = pointAt(start)
            val endCoord = pointAt(end)
            hazards.add(
                Hazard(
                    id = String.format(Locale.US, "elev:%s:%s:%.0f", roadId, type.name, start),
                    type = type,
                    severity = severity,
                    confidence = 0.75,
                    source = HazardSource.ELEVATION_ANALYSIS,
                    mapping = MappingStatus.INFERRED,
                    roadId = roadId,
                    location = startCoord,
                    startCoord = startCoord,
                    endCoord = endCoord,
                    startOffsetMeters = start + routeOffsetMeters,
                    endOffsetMeters = end + routeOffsetMeters,
                    attributes = mapOf(
                        "meanGradientPercent" to String.format(Locale.US, "%.1f", section.meanGradientPercent),
                        "extremeGradientPercent" to String.format(Locale.US, "%.1f", section.extremeGradientPercent),
                    ),
                ),
            )
        }
        return hazards
    }

    fun descentBeforeSharpCurve(
        curve: com.roadcopilot.curve.CurveSegment,
        profile: ElevationProfile?,
        pointAt: (Double) -> GeoPoint,
        routeOffsetMeters: Double = 0.0,
        steepPercent: Double = 6.0,
        windowMeters: Double = 300.0,
    ): Hazard? {
        if (profile == null || !profile.analyzed) return null
        if (curve.category != com.roadcopilot.curve.CurveCategory.SHARP &&
            curve.category != com.roadcopilot.curve.CurveCategory.VERY_SHARP
        ) return null
        val curveStart = curve.startOffsetMeters + routeOffsetMeters
        val from = (curveStart - windowMeters).coerceAtLeast(profile.samples.first().distanceMeters)
        val meanGradient = profile.meanGradient(from, curveStart) ?: return null
        if (meanGradient > -steepPercent) return null
        val startCoord = pointAt(from)
        val curveCoord = pointAt(curveStart)
        return Hazard(
            id = String.format(Locale.US, "elev:%s:DESCENT_BEFORE_SHARP_CURVE:%.0f", curve.id, from),
            type = HazardType.DESCENT_BEFORE_SHARP_CURVE,
            severity = HazardSeverity.HIGH,
            confidence = 0.78,
            source = HazardSource.ELEVATION_ANALYSIS,
            mapping = MappingStatus.INFERRED,
            roadId = curve.roadId,
            location = startCoord,
            startCoord = startCoord,
            endCoord = curveCoord,
            startOffsetMeters = from, // profile offsets are route-relative coordinates
            endOffsetMeters = curveStart,
            relatedCurveId = curve.id,
            attributes = mapOf(
                "meanGradientPercent" to String.format(Locale.US, "%.1f", meanGradient),
                "curveCategory" to curve.category.name,
            ),
        )
    }

    fun mountainRoad(
        analysis: ElevationAnalysis,
        pointAt: (Double) -> GeoPoint,
        curveCount: Int,
        sharpCurveCount: Int,
        roadId: String = "route",
    ): Hazard? {
        val steep = analysis.sections.filter { it.type == HazardType.STEEP_CLIMB || it.type == HazardType.STEEP_DESCENT }
        if (steep.none { it.type == HazardType.STEEP_DESCENT } || steep.none { it.type == HazardType.STEEP_CLIMB }) return null
        if (curveCount < 4 && sharpCurveCount < 1) return null
        val start = steep.first().startMeters
        val end = steep.last().endMeters
        return Hazard(
            id = String.format(Locale.US, "elev:%s:MOUNTAIN_ROAD:%.0f", roadId, start),
            type = HazardType.MOUNTAIN_ROAD,
            severity = HazardSeverity.MEDIUM,
            confidence = 0.65,
            source = HazardSource.ELEVATION_ANALYSIS,
            mapping = MappingStatus.INFERRED,
            roadId = roadId,
            location = pointAt(start),
            startCoord = pointAt(start),
            endCoord = pointAt(end),
            startOffsetMeters = start,
            endOffsetMeters = end,
            attributes = mapOf(
                "steepSections" to steep.size.toString(),
                "curveCount" to curveCount.toString(),
            ),
        )
    }

}
