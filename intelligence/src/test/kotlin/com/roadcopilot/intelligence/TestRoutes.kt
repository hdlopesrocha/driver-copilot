package com.roadcopilot.intelligence

import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.Polyline
import com.roadcopilot.geo.toDegrees
import com.roadcopilot.geo.toRadians
import com.roadcopilot.hazard.ElevationSample
import com.roadcopilot.hazard.OsmCorridor
import com.roadcopilot.hazard.OsmWay
import com.roadcopilot.hazard.RoadTags
import com.roadcopilot.road.RouteAnalysis
import com.roadcopilot.road.RouteAnalysisRequest
import com.roadcopilot.road.RouteAnalyzer
import kotlin.math.abs
import kotlin.math.min

/** Synthetic path builder in WGS84 degrees (mirrors the curve-analysis test helper). */
class PathBuilder(start: GeoPoint = GeoPoint(38.70, -9.14), initialHeadingDeg: Double = 90.0) {
    private var position = start
    private var heading = initialHeadingDeg
    val points = mutableListOf(start)

    fun straight(meters: Double, step: Double = 10.0): PathBuilder {
        var remaining = meters
        while (remaining > 1e-9) {
            val ds = min(step, remaining)
            position = GeoMath.destination(position, heading, ds)
            points.add(position)
            remaining -= ds
        }
        return this
    }

    /** Positive angle = right (clockwise), negative = left. */
    fun arc(radius: Double, angleDeg: Double, step: Double = 2.0): PathBuilder {
        val total = abs(toRadians(angleDeg) * radius)
        val sign = if (angleDeg >= 0) 1.0 else -1.0
        var remaining = total
        while (remaining > 1e-9) {
            val ds = min(step, remaining)
            heading += sign * toDegrees(ds / radius)
            position = GeoMath.destination(position, heading, ds)
            points.add(position)
            remaining -= ds
        }
        return this
    }

    fun build(): List<GeoPoint> = points.toList()
}

fun analyzeTestRoute(
    geometry: List<GeoPoint>,
    tags: Map<String, String>? = null,
    elevation: ((Double) -> Double)? = null,
    routeId: String = "route-test",
): RouteAnalysis {
    val total = Polyline.lengthMeters(geometry)
    val corridor = tags?.let {
        val fullTags = mapOf("highway" to "secondary", "name" to "Estrada de Teste") + it
        OsmCorridor(ways = listOf(OsmWay(1L, geometry, RoadTags(fullTags))), source = "test")
    }
    val samples = elevation?.let { fn ->
        val count = (total / 25.0).toInt().coerceIn(2, 160)
        (0..count).map { i ->
            val d = if (count > 0) total * i / count else 0.0
            ElevationSample(d, fn(d))
        }
    }
    return RouteAnalyzer().analyze(
        RouteAnalysisRequest(
            routeId = routeId, geometry = geometry, corridor = corridor, elevationSamples = samples,
            corridorRadiusMeters = 40, nowMillis = 1_000L,
        ),
    )
}

fun sCurveGeometry(): List<GeoPoint> =
    PathBuilder().straight(100.0).arc(150.0, 70.0).straight(25.0).arc(85.0, -75.0, 2.0).straight(300.0).build()
