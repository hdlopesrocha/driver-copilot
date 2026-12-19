package com.roadcopilot.routing

import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.Polyline
import kotlin.math.abs

/**
 * Reconciles provider step metadata with the decoded route polyline.
 *
 * Routing backends sometimes report step distances that do not exactly match the decoded geometry
 * (rounding, shape simplification, omitted arrival step, etc.). Navigation must use offsets measured
 * on the actual route geometry, so this reconciler:
 *  - removes degenerate/duplicate geometry points and validates the polyline;
 *  - uses the geometry length as the authoritative route distance;
 *  - scales provider offsets if the provider total differs from the geometry length;
 *  - uses each step's maneuver anchor (when present) projected monotonically on the route;
 *  - makes step intervals contiguous, monotonic and clamped to the route;
 *  - guarantees DEPART/ARRIVE steps and re-indexes all steps.
 *
 * It never mutates its input.
 */
object RouteGeometryReconciler {
    const val MAX_ANCHOR_LATERAL_METERS = 40.0

    fun reconcile(route: Route): Route {
        val geometry = cleanGeometry(route.geometry)
        require(geometry.size >= 2) { "Route geometry has fewer than two distinct valid points" }
        val total = Polyline.lengthMeters(geometry)
        require(total.isFinite() && total > 0.01) { "Route geometry has zero or invalid length" }

        val rawSteps = route.steps
        val providerTotal = route.distanceMeters.takeIf { it.isFinite() && it > 0.0 }
            ?: rawSteps.filter { it.maneuverType != ManeuverType.ARRIVE }.sumOf { it.distanceMeters.coerceAtLeast(0.0) }
                .takeIf { it.isFinite() && it > 0.0 }
            ?: total
        val scale = if (providerTotal > 1e-6) total / providerTotal else 1.0

        if (rawSteps.isEmpty()) {
            val departText = ManeuverTextGenerator.generate(ManeuverType.DEPART, ManeuverModifier.STRAIGHT, null, language = "pt-PT")
            val arriveText = ManeuverTextGenerator.generate(ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, null, language = "pt-PT")
            val averageSpeed = if (route.durationSeconds > 1e-6) total / route.durationSeconds else 50.0 / 3.6
            return route.copy(
                geometry = geometry,
                distanceMeters = total,
                durationSeconds = if (route.durationSeconds.isFinite() && route.durationSeconds > 0.0) route.durationSeconds else total / averageSpeed,
                steps = listOf(
                    RouteStep(
                        index = 0, instruction = departText, distanceMeters = total, durationSeconds = total / averageSpeed,
                        maneuverType = ManeuverType.DEPART, modifier = ManeuverModifier.STRAIGHT,
                        startOffsetMeters = 0.0, endOffsetMeters = total, geometry = geometry,
                        maneuverPoint = geometry.first(),
                    ),
                    RouteStep(
                        index = 1, instruction = arriveText, distanceMeters = 0.0, durationSeconds = 0.0,
                        maneuverType = ManeuverType.ARRIVE, modifier = ManeuverModifier.STRAIGHT,
                        startOffsetMeters = total, endOffsetMeters = total, geometry = listOf(geometry.last()),
                        maneuverPoint = geometry.last(),
                    ),
                ),
            )
        }

        // Compute one monotonic boundary (start offset) per step. Boundary 0 is always 0; the
        // interval of a step ends at the next step's boundary (or the route end for the last step).
        val boundaries = DoubleArray(rawSteps.size)
        var previous = 0.0
        var previousScaled = 0.0
        for ((i, step) in rawSteps.withIndex()) {
            val providerStart = if (step.startOffsetMeters.isFinite()) step.startOffsetMeters.coerceAtLeast(0.0) else previousScaled
            val scaled = (providerStart * scale).coerceIn(0.0, total)
            val resolved = when {
                i == 0 -> 0.0
                step.maneuverType == ManeuverType.ARRIVE -> total
                step.maneuverPoint != null -> {
                    val anchor = projectAnchor(geometry, step.maneuverPoint, scaled, total, step.distanceMeters * scale)
                    anchor ?: scaled
                }
                else -> scaled
            }
            val monotonic = resolved.coerceIn(previous, total)
            boundaries[i] = monotonic
            previous = monotonic
            previousScaled = scaled
        }

        val normalized = ArrayList<RouteStep>(rawSteps.size + 1)
        for ((i, step) in rawSteps.withIndex()) {
            val start = boundaries[i]
            val end = when {
                step.maneuverType == ManeuverType.ARRIVE -> total
                i + 1 < rawSteps.size -> boundaries[i + 1]
                else -> total
            }.coerceAtLeast(start)
            val distance = (end - start).coerceAtLeast(0.0)
            val duration = if (step.durationSeconds.isFinite() && step.durationSeconds >= 0.0) {
                // Keep provider durations unless the step is degenerate after reconciliation.
                if (distance <= 1e-6) 0.0 else step.durationSeconds
            } else {
                val avg = if (route.durationSeconds > 1e-6 && providerTotal > 1e-6) route.durationSeconds / providerTotal else 1.0 / 14.0
                distance * avg
            }
            val stepGeometry = step.geometry.takeIf { it.size >= 2 || (step.maneuverType == ManeuverType.ARRIVE && it.size == 1) }.orEmpty()
            normalized.add(
                step.copy(
                    index = i,
                    distanceMeters = distance,
                    durationSeconds = duration,
                    startOffsetMeters = start,
                    endOffsetMeters = end,
                    geometry = stepGeometry,
                    maneuverPoint = step.maneuverPoint?.let { point ->
                        if (point.latitude in -90.0..90.0 && point.longitude in -180.0..180.0) point else null
                    },
                ),
            )
        }
        // Guarantee an explicit ARRIVE step and a DEPART step without losing real maneuvers.
        if (normalized.lastOrNull()?.maneuverType != ManeuverType.ARRIVE) {
            normalized.add(
                RouteStep(
                    index = normalized.size,
                    instruction = ManeuverTextGenerator.generate(ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, null, language = "pt-PT"),
                    distanceMeters = 0.0, durationSeconds = 0.0, maneuverType = ManeuverType.ARRIVE,
                    modifier = ManeuverModifier.STRAIGHT, startOffsetMeters = total, endOffsetMeters = total,
                    geometry = listOf(geometry.last()), maneuverPoint = geometry.last(),
                ),
            )
        }
        if (normalized.firstOrNull()?.maneuverType != ManeuverType.DEPART) {
            val first = normalized.first()
            normalized.add(
                0,
                RouteStep(
                    index = 0,
                    instruction = ManeuverTextGenerator.generate(
                        ManeuverType.DEPART, ManeuverModifier.STRAIGHT, first.roadName, first.ref, language = "pt-PT",
                    ),
                    roadName = first.roadName, ref = first.ref, distanceMeters = 0.0, durationSeconds = 0.0,
                    maneuverType = ManeuverType.DEPART, modifier = ManeuverModifier.STRAIGHT,
                    startOffsetMeters = 0.0, endOffsetMeters = 0.0, geometry = listOf(geometry.first()),
                    maneuverPoint = geometry.first(),
                ),
            )
        }
        val reindexed = normalized.mapIndexed { index, step -> step.copy(index = index) }
        val duration = route.durationSeconds.takeIf { it.isFinite() && it >= 0.0 } ?: (total / (50.0 / 3.6))
        return route.copy(
            geometry = geometry,
            distanceMeters = total,
            durationSeconds = duration,
            steps = reindexed,
        )
    }

    /** Removes consecutive duplicate/near-duplicate points; keeps first and last valid points. */
    fun cleanGeometry(points: List<GeoPoint>): List<GeoPoint> {
        if (points.isEmpty()) return emptyList()
        val output = ArrayList<GeoPoint>(points.size)
        for (point in points) {
            if (!point.latitude.isFinite() || !point.longitude.isFinite()) continue
            if (point.latitude !in -90.0..90.0 || point.longitude !in -180.0..180.0) continue
            val last = output.lastOrNull()
            if (last == null || GeoMath.haversineMeters(last, point) > 0.05) output.add(point)
        }
        // Preserve the original endpoint identity if the last distinct point was trimmed only by fuzzy dedupe.
        if (output.size == 1 && points.size >= 2) {
            val originalLast = points.last()
            if (originalLast != output.first()) output.add(originalLast)
        }
        return output
    }

    private fun projectAnchor(
        geometry: List<GeoPoint>,
        anchor: GeoPoint,
        scaledOffset: Double,
        total: Double,
        stepDistanceScaled: Double,
    ): Double? {
        if (anchor.latitude !in -90.0..90.0 || anchor.longitude !in -180.0..180.0) return null
        // Search near the scaled offset to avoid snapping to a different occurrence of a loop or
        // self-intersecting route. Short steps get a wider minimum search window.
        val window = maxOf(60.0, (stepDistanceScaled * 1.5).coerceIn(60.0, 1_500.0))
        val from = (scaledOffset - window).coerceIn(0.0, total)
        val to = (scaledOffset + window).coerceIn(from, total)
        if (to - from < 1.0) return null
        val projection = Polyline.nearestPointInWindow(geometry, anchor, from, to) ?: return null
        return if (projection.lateralDistanceMeters <= MAX_ANCHOR_LATERAL_METERS && projection.alongMeters.isFinite()) {
            projection.alongMeters.coerceIn(0.0, total)
        } else scaledOffset.coerceIn(0.0, total)
    }
}
