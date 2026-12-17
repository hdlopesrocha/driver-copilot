package com.roadcopilot.road

import com.roadcopilot.curve.CurveAnalysisConfig
import com.roadcopilot.curve.CurveAnalysisResult
import com.roadcopilot.curve.CurveAnalyzer
import com.roadcopilot.curve.CurveClassifier
import com.roadcopilot.curve.CurveContext
import com.roadcopilot.curve.CurveDiagnostics
import com.roadcopilot.curve.CurveProvenance
import com.roadcopilot.curve.CurveSegment
import com.roadcopilot.curve.CurveSequence
import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.LocalTangentPlane
import com.roadcopilot.geo.Polyline
import com.roadcopilot.geo.SpatialGridIndex
import com.roadcopilot.hazard.ElevationAnalysis
import com.roadcopilot.hazard.ElevationConfig
import com.roadcopilot.hazard.ElevationHazards
import com.roadcopilot.hazard.ElevationProfile
import com.roadcopilot.hazard.ElevationProfileAnalyzer
import com.roadcopilot.hazard.ElevationSample
import com.roadcopilot.hazard.Hazard
import com.roadcopilot.hazard.HazardCategory
import com.roadcopilot.hazard.HazardDetector
import com.roadcopilot.hazard.HazardSource
import com.roadcopilot.hazard.MappingStatus
import com.roadcopilot.hazard.OsmCorridor
import com.roadcopilot.hazard.OsmWay
import com.roadcopilot.hazard.OsmTagExtractor
import com.roadcopilot.hazard.RoadAttributes
import com.roadcopilot.routing.ManeuverModifier
import com.roadcopilot.routing.ManeuverType
import com.roadcopilot.routing.RouteStep

data class RouteCurve(
    val curve: CurveSegment,
    val roadName: String? = null,
    val roadClass: String? = null,
    val maxspeedKph: Double? = null,
    val surface: String? = null,
    val roadWidthMeters: Double? = null,
    val wayId: String? = null,
    val relatedHazardIds: List<String> = emptyList(),
) {
    val id: String get() = curve.id
    val entryOffsetMeters: Double get() = curve.startOffsetMeters
    val exitOffsetMeters: Double get() = curve.endOffsetMeters
}

data class RouteManeuver(
    val stepIndex: Int,
    val instruction: String,
    val type: ManeuverType,
    val modifier: ManeuverModifier,
    val roadName: String?,
    val distanceMeters: Double,
    val startOffsetMeters: Double,
    val endOffsetMeters: Double,
    val exitNumber: Int? = null,
)

data class RouteRoadSegment(
    val roadId: String,
    val wayId: Long?,
    val name: String?,
    val roadClass: String?,
    val maxspeedKph: Double?,
    val surface: String?,
    val widthMeters: Double?,
    val startMeters: Double,
    val endMeters: Double,
    val matchConfidence: Double,
    val attributes: RoadAttributes? = null,
)

data class DataQuality(
    val corridorAvailable: Boolean,
    val matchedWayFraction: Double,
    val speedLimitCoverageFraction: Double,
    val elevationAvailable: Boolean,
    val warnings: List<String> = emptyList(),
)

data class RouteAnalysis(
    val routeId: String,
    val analysisVersion: Int,
    val geometry: List<GeoPoint>,
    val distanceMeters: Double,
    val curves: List<RouteCurve>,
    val sequences: List<CurveSequence>,
    val hazards: List<Hazard>,
    val maneuvers: List<RouteManeuver>,
    val roadSegments: List<RouteRoadSegment>,
    val elevationProfile: ElevationProfile?,
    val elevationAnalysis: ElevationAnalysis?,
    val dataQuality: DataQuality,
    val diagnostics: CurveDiagnostics? = null,
    val analyzedAtMillis: Long = 0L,
    val corridorSource: String? = null,
) {
    fun pointAt(distanceMeters: Double): GeoPoint = Polyline.pointAt(geometry, distanceMeters)

    fun headingAt(distanceMeters: Double): Double = Polyline.headingAt(geometry, distanceMeters)

    /** Road segment matched at [distanceMeters], or null when no OSM way matched. */
    fun roadSegmentAt(distanceMeters: Double): RouteRoadSegment? =
        roadSegments.firstOrNull { distanceMeters >= it.startMeters && distanceMeters <= it.endMeters }
            ?: roadSegments.minByOrNull { minOf(Math.abs(it.startMeters - distanceMeters), Math.abs(it.endMeters - distanceMeters)) }
                ?.takeIf { distanceMeters >= it.startMeters - 15.0 && distanceMeters <= it.endMeters + 15.0 }

    /** Explicitly mapped (OSM) speed limit at [distanceMeters], or null when unknown. Never guessed. */
    fun speedLimitAt(distanceMeters: Double): Double? = roadSegmentAt(distanceMeters)?.maxspeedKph
}

data class RouteAnalysisRequest(
    val routeId: String,
    val geometry: List<GeoPoint>,
    val steps: List<RouteStep> = emptyList(),
    val corridor: OsmCorridor? = null,
    /** Elevation samples at route distances; null when elevation was not requested or unavailable. */
    val elevationSamples: List<ElevationSample?>? = null,
    val context: CurveContext = CurveContext(),
    val curveConfig: CurveAnalysisConfig = CurveAnalysisConfig(),
    val elevationConfig: ElevationConfig = ElevationConfig(),
    val corridorRadiusMeters: Int = 35,
    val curveProvenance: CurveProvenance = CurveProvenance.OSM_ROUTE_GEOMETRY,
    val analysisVersion: Int = 1,
    val nowMillis: Long = 0L,
)

/**
 * Orchestrates route-level road analysis: mathematical curvature from route geometry, OSM corridor
 * matching for road attributes and explicit hazards, elevation/gradient hazards, inferred geometry
 * hazards and deduplication. Pure and deterministic; no Android or network dependency.
 */
class RouteAnalyzer(
    private val curveAnalyzer: (CurveAnalysisConfig) -> CurveAnalyzer = { CurveAnalyzer(it) },
) {
    data class WayMatchInterval(val way: OsmWay, val startMeters: Double, val endMeters: Double, val meanLateralMeters: Double)

    fun analyze(request: RouteAnalysisRequest): RouteAnalysis {
        val geometry = request.geometry
        require(geometry.size >= 2) { "Route geometry needs at least two points" }
        val total = Polyline.lengthMeters(geometry)
        val pointAt = { d: Double -> Polyline.pointAt(geometry, d) }
        val headingAt = { d: Double -> Polyline.headingAt(geometry, d) }

        // 1) OSM corridor matching and explicit hazards.
        val intervals = matchCorridor(request, geometry, total, headingAt)
        val roadSegments = intervals.map { interval ->
            val attrs = OsmTagExtractor.attributes(interval.way.tags)
            RouteRoadSegment(
                roadId = interval.way.id.toString(), wayId = interval.way.id, name = attrs.name ?: interval.way.tags["name"],
                roadClass = attrs.highwayClass, maxspeedKph = attrs.maxspeedKph, surface = attrs.surface,
                widthMeters = attrs.widthMeters, startMeters = interval.startMeters, endMeters = interval.endMeters,
                matchConfidence = (1.0 - interval.meanLateralMeters / (request.corridorRadiusMeters + 1.0)).coerceIn(0.15, 0.98),
                attributes = attrs,
            )
        }
        val osmHazards = buildOsmHazards(request, intervals, geometry, total, roadSegments)

        // 2) Elevation analysis.
        val elevationAnalysis = request.elevationSamples
            ?.takeIf { list -> list.any { it != null } }
            ?.let { ElevationProfileAnalyzer(request.elevationConfig).analyze(it) }
        val elevationProfile = elevationAnalysis?.profile

        // 3) Curves from geometry.
        val curveResult: CurveAnalysisResult = curveAnalyzer(request.curveConfig).analyze(
            com.roadcopilot.curve.RoadGeometry(request.routeId, geometry, request.curveProvenance), request.context,
        )
        // Re-evaluate each curve with matched road width and approach gradient when available.
        val adjustedCurves = curveResult.curves.map { curve ->
            val segment = roadSegments.firstOrNull { curveMid(curve) in it.startMeters - 20.0..it.endMeters + 20.0 }
            val approachGradient = elevationProfile?.meanGradient(
                (curve.startOffsetMeters - 300.0).coerceAtLeast(0.0), curve.startOffsetMeters,
            )
            val ctx = CurveContext(
                roadWidthMeters = segment?.widthMeters,
                roadClass = segment?.roadClass,
                approachGradientPercent = approachGradient,
                surface = segment?.surface,
            )
            CurveClassifier.applyContext(curve, ctx, request.curveConfig)
        }

        // 4) Hazards from geometry and elevation.
        val curveHazards = HazardDetector.fromCurves(adjustedCurves, curveResult.sequences, routeOffsetMeters = 0.0)
        val elevationHazards = ArrayList<Hazard>()
        if (elevationAnalysis != null) {
            elevationHazards.addAll(ElevationHazards.fromAnalysis(elevationAnalysis, request.routeId, pointAt, 0.0))
            for (curve in adjustedCurves) {
                ElevationHazards.descentBeforeSharpCurve(curve, elevationProfile, pointAt)?.let { elevationHazards.add(it) }
            }
            val sharpCount = adjustedCurves.count { it.category == com.roadcopilot.curve.CurveCategory.SHARP || it.category == com.roadcopilot.curve.CurveCategory.VERY_SHARP }
            ElevationHazards.mountainRoad(elevationAnalysis, pointAt, adjustedCurves.size, sharpCount, request.routeId)?.let { elevationHazards.add(it) }
        }
        val allHazards = HazardDetector.merge(osmHazards + curveHazards + elevationHazards)

        // 5) Curve metadata and hazard relationships.
        val curves = adjustedCurves.map { curve ->
            val segment = roadSegments.firstOrNull { curveMid(curve) in it.startMeters - 20.0..it.endMeters + 20.0 }
            val hazardsForCurve = allHazards.filter { it.relatedCurveId == curve.id }.map { it.id }
            val elevationStart = elevationProfile?.elevationAt(curve.startOffsetMeters)
            val elevationEnd = elevationProfile?.elevationAt(curve.endOffsetMeters)
            val meanGradient = elevationProfile?.meanGradient(curve.startOffsetMeters, curve.endOffsetMeters)
            RouteCurve(
                curve = curve.copy(
                    elevationStartMeters = elevationStart,
                    elevationEndMeters = elevationEnd,
                    meanGradientPercent = meanGradient,
                    relatedHazardIds = hazardsForCurve,
                ),
                roadName = segment?.name, roadClass = segment?.roadClass, maxspeedKph = segment?.maxspeedKph,
                surface = segment?.surface, roadWidthMeters = segment?.widthMeters, wayId = segment?.wayId?.toString(),
                relatedHazardIds = hazardsForCurve,
            )
        }

        // 6) Maneuvers.
        val maneuvers = request.steps.map { step ->
            RouteManeuver(
                stepIndex = step.index, instruction = step.instruction, type = step.maneuverType, modifier = step.modifier,
                roadName = step.roadName, distanceMeters = step.distanceMeters,
                startOffsetMeters = step.startOffsetMeters.coerceIn(0.0, total),
                endOffsetMeters = step.endOffsetMeters.coerceIn(0.0, total), exitNumber = step.exitNumber,
            )
        }

        // 7) Data quality / provenance.
        val matchedLength = roadSegments.sumOf { (it.endMeters - it.startMeters).coerceAtLeast(0.0) }
        val limitLength = roadSegments.filter { it.maxspeedKph != null }.sumOf { (it.endMeters - it.startMeters).coerceAtLeast(0.0) }
        val warnings = ArrayList<String>()
        if (request.corridor == null || request.corridor.ways.isEmpty()) warnings.add("corridor_missing")
        if (request.corridor != null && roadSegments.isEmpty()) warnings.add("no_way_matched")
        if (elevationProfile == null) warnings.add("elevation_unavailable")
        val quality = DataQuality(
            corridorAvailable = request.corridor != null && request.corridor.ways.isNotEmpty(),
            matchedWayFraction = if (total > 0) (matchedLength / total).coerceIn(0.0, 1.5) else 0.0,
            speedLimitCoverageFraction = if (total > 0) (limitLength / total).coerceIn(0.0, 1.0) else 0.0,
            elevationAvailable = elevationProfile != null,
            warnings = warnings,
        )
        return RouteAnalysis(
            routeId = request.routeId, analysisVersion = request.analysisVersion, geometry = geometry, distanceMeters = total,
            curves = curves, sequences = curveResult.sequences, hazards = allHazards, maneuvers = maneuvers,
            roadSegments = roadSegments.sortedBy { it.startMeters }, elevationProfile = elevationProfile,
            elevationAnalysis = elevationAnalysis, dataQuality = quality, diagnostics = curveResult.diagnostics,
            analyzedAtMillis = request.nowMillis, corridorSource = request.corridor?.source,
        )
    }

    private fun curveMid(curve: CurveSegment): Double = (curve.startOffsetMeters + curve.endOffsetMeters) / 2.0

    /** Matches evenly spaced route samples to OSM ways with lateral-distance and heading checks. */
    internal fun matchCorridor(
        request: RouteAnalysisRequest,
        geometry: List<GeoPoint>,
        total: Double,
        headingAt: (Double) -> Double,
    ): List<WayMatchInterval> {
        val corridor = request.corridor ?: return emptyList()
        if (corridor.ways.isEmpty() || total <= 1.0) return emptyList()
        val radius = request.corridorRadiusMeters.toDouble()
        val grid = SpatialGridIndex<OsmWay>(cellDegrees = 0.003)
        val wayBoxes = corridor.ways.associateWith { way ->
            val box = com.roadcopilot.geo.BoundingBox.of(way.points)
            grid.insert(way, box)
            box
        }
        val precomputed = corridor.ways.associateWith { way ->
            val attrs = OsmTagExtractor.attributes(way.tags)
            Triple(attrs.oneway == true, attrs.onewayReversed, Polyline.cumulativeDistances(way.points))
        }
        val spacing = 20.0
        val sampleCount = (total / spacing).toInt() + 1
        val samples = (0 until sampleCount).map { (it * spacing).coerceAtMost(total) } + total
        data class Sample(val distance: Double, val way: OsmWay?, val lateral: Double, val weightedLateral: Double)

        val assigned = samples.distinct().map { d ->
            val point = Polyline.pointAt(geometry, d)
            val routeHeading = headingAt(d)
            val queryBox = com.roadcopilot.geo.BoundingBox.around(point, radius + 5.0)
            var bestWay: OsmWay? = null
            var bestScore = Double.MAX_VALUE
            var bestLateral = Double.MAX_VALUE
            for (way in grid.query(queryBox)) {
                val box = wayBoxes.getValue(way)
                if (!box.intersects(queryBox)) continue
                val projection = Polyline.nearestPoint(way.points, point, precomputed.getValue(way).third) ?: continue
                val lateral = projection.lateralDistanceMeters
                if (lateral > radius) continue
                val (oneway, reversed, cum) = precomputed.getValue(way)
                val wayHeading = Polyline.headingAt(way.points, projection.alongMeters, cum)
                val delta = GeoMath.headingDeltaDegrees(wayHeading, routeHeading)
                val headingError = when {
                    oneway && reversed -> Math.abs(GeoMath.headingDeltaDegrees(wayHeading + 180.0, routeHeading))
                    oneway -> Math.abs(delta)
                    else -> minOf(Math.abs(delta), 180.0 - Math.abs(delta))
                }
                if (headingError > 50.0) continue
                val score = lateral + headingError * 0.25
                if (score < bestScore) {
                    bestScore = score
                    bestWay = way
                    bestLateral = lateral
                }
            }
            Sample(d, bestWay, bestLateral, bestLateral)
        }

        // Group consecutive samples assigned to the same way.
        val intervals = ArrayList<WayMatchInterval>()
        var runStart = -1
        var currentWay: OsmWay? = null
        fun flush(endIndex: Int) {
            val way = currentWay ?: return
            if (runStart < 0) return
            val startM = assigned[runStart].distance
            val endM = assigned[endIndex].distance
            if (endM - startM >= 1.0) {
                val meanLat = assigned.subList(runStart, endIndex + 1).filter { it.way == way }.map { it.lateral }.average()
                intervals.add(WayMatchInterval(way, startM, endM, if (meanLat.isFinite()) meanLat else 0.0))
            }
        }
        for ((index, sample) in assigned.withIndex()) {
            if (sample.way != null && sample.way == currentWay) {
                continue
            }
            if (currentWay != null) flush(index - 1)
            if (sample.way != null) {
                currentWay = sample.way
                runStart = index
            } else {
                currentWay = null
                runStart = -1
            }
        }
        if (currentWay != null) flush(assigned.size - 1)
        // Merge intervals of the same way separated by a tiny gap (<= 25 m, e.g. a junction blip).
        val merged = ArrayList<WayMatchInterval>()
        for (interval in intervals.sortedBy { it.startMeters }) {
            val last = merged.lastOrNull()
            if (last != null && last.way.id == interval.way.id && interval.startMeters - last.endMeters <= 25.0) {
                val lenA = last.endMeters - last.startMeters
                val lenB = interval.endMeters - interval.startMeters
                val mean = (last.meanLateralMeters * lenA + interval.meanLateralMeters * lenB) / (lenA + lenB).coerceAtLeast(1e-6)
                merged[merged.size - 1] = WayMatchInterval(last.way, last.startMeters, interval.endMeters, mean)
            } else merged.add(interval)
        }
        return merged
    }

    private fun buildOsmHazards(
        request: RouteAnalysisRequest,
        intervals: List<WayMatchInterval>,
        geometry: List<GeoPoint>,
        total: Double,
        roadSegments: List<RouteRoadSegment>,
    ): List<Hazard> {
        val corridor = request.corridor ?: return emptyList()
        val hazards = ArrayList<Hazard>()
        val pointAt = { d: Double -> Polyline.pointAt(geometry, d) }
        val byWay = intervals.groupBy { it.way.id }
        for ((wayId, runs) in byWay) {
            val way = runs.first().way
            val extracted = OsmTagExtractor.hazardsFromWay(way)
            val sorted = runs.sortedBy { it.startMeters }
            for (hazard in extracted) {
                sorted.forEachIndexed { index, run ->
                    val start = run.startMeters
                    val end = run.endMeters
                    hazards.add(
                        hazard.copy(
                            id = if (sorted.size > 1) "${hazard.id}-$index" else hazard.id,
                            startOffsetMeters = start, endOffsetMeters = end, startCoord = pointAt(start), endCoord = pointAt(end),
                            location = pointAt(start),
                            attributes = hazard.attributes + mapOf(
                                "matchedLateralMeters" to String.format(java.util.Locale.US, "%.1f", run.meanLateralMeters),
                            ),
                        ),
                    )
                }
            }
        }
        // Tagged nodes near the route become point hazards at their projected route offset.
        val radius = request.corridorRadiusMeters.toDouble()
        for (node in corridor.nodes) {
            val extracted = OsmTagExtractor.hazardsFromNode(node)
            if (extracted.isEmpty()) continue
            val projection = Polyline.nearestPoint(geometry, node.point) ?: continue
            if (projection.lateralDistanceMeters > radius) continue
            val offset = projection.alongMeters.coerceIn(0.0, total)
            val nearSegment = roadSegments.firstOrNull { offset >= it.startMeters - 10.0 && offset <= it.endMeters + 10.0 }
            for (hazard in extracted) {
                hazards.add(
                    hazard.copy(
                        roadId = nearSegment?.roadId,
                        startOffsetMeters = offset, endOffsetMeters = offset, startCoord = node.point, endCoord = node.point,
                        location = node.point,
                        attributes = hazard.attributes + mapOf("routeOffsetMeters" to String.format(java.util.Locale.US, "%.1f", offset)),
                    ),
                )
            }
        }
        return hazards
    }
}

/** Small thread-safe LRU cache for route analyses keyed by a deterministic request hash. */
class RouteAnalysisCache(private val maxEntries: Int = 8) {
    private val map = object : LinkedHashMap<String, RouteAnalysis>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, RouteAnalysis>?): Boolean = size > maxEntries
    }

    @Synchronized
    fun get(key: String): RouteAnalysis? = map[key]

    @Synchronized
    fun put(key: String, analysis: RouteAnalysis) {
        map[key] = analysis
    }

    @Synchronized
    fun clear() = map.clear()

    @Synchronized
    fun size(): Int = map.size
}

/** Wraps [RouteAnalyzer] with an in-memory cache keyed by geometry, corridor, elevation and config. */
class CachedRouteAnalyzer(
    private val analyzer: RouteAnalyzer = RouteAnalyzer(),
    val cache: RouteAnalysisCache = RouteAnalysisCache(),
) {
    fun analyze(request: RouteAnalysisRequest): RouteAnalysis {
        val key = cacheKey(request)
        cache.get(key)?.let { return it }
        val analysis = analyzer.analyze(request)
        cache.put(key, analysis)
        return analysis
    }

    fun cacheKey(request: RouteAnalysisRequest): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        fun feed(text: String) {
            digest.update(text.toByteArray(Charsets.UTF_8))
            digest.update(0)
        }
        feed("v${request.analysisVersion}")
        feed(request.routeId)
        request.geometry.forEach { feed(String.format(java.util.Locale.US, "%.6f,%.6f", it.latitude, it.longitude)) }
        feed(request.steps.joinToString("|") { "${it.index}:${it.maneuverType}:${it.startOffsetMeters}:${it.endOffsetMeters}:${it.instruction}" })
        request.corridor?.let { corridor ->
            feed("corridor:${corridor.ways.size}:${corridor.nodes.size}")
            corridor.ways.sortedBy { it.id }.forEach { way ->
                feed("w${way.id}:${way.points.size}:${way.points.first()}:${way.points.last()}:${way.tags.values.toSortedMap()}")
            }
            corridor.nodes.sortedBy { it.id }.forEach { node -> feed("n${node.id}:${node.point}:${node.tags.values.toSortedMap()}") }
        }
        request.elevationSamples?.let { samples ->
            feed("elev:${samples.size}")
            samples.forEach { s -> feed(s?.let { "${it.distanceMeters}:${it.elevationMeters}" } ?: "null") }
        }
        feed("ctx:${request.context}")
        feed("cfg:${request.curveConfig}")
        feed("elevcfg:${request.elevationConfig}")
        feed("radius:${request.corridorRadiusMeters}")
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
