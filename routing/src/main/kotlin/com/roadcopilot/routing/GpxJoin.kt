package com.roadcopilot.routing

import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.Polyline
import com.roadcopilot.geo.PolylineProjection
import java.util.Locale

data class GpxTrailJoin(
    val projection: PolylineProjection,
    val alongMeters: Double,
    val distanceToTrailMeters: Double,
    val onTrail: Boolean,
)

/**
 * GPX route joining helpers. Given a position, finds the closest point on the trail and either
 * trims the trail (when already on it) or prepends the shortest connector route to join the trail.
 */
object GpxJoinPlanner {
    const val DEFAULT_ON_TRAIL_TOLERANCE_METERS = 40.0

    fun findJoin(
        trailGeometry: List<GeoPoint>,
        point: GeoPoint,
        onTrailToleranceMeters: Double = DEFAULT_ON_TRAIL_TOLERANCE_METERS,
        minAlongMeters: Double = 0.0,
    ): GpxTrailJoin {
        require(trailGeometry.size >= 2) { "O trilho GPX tem de conter pelo menos dois pontos." }
        val total = Polyline.lengthMeters(trailGeometry)
        val projection = if (minAlongMeters > 0.0 && minAlongMeters < total) {
            Polyline.nearestPointInWindow(trailGeometry, point, minAlongMeters, total)
        } else {
            Polyline.nearestPoint(trailGeometry, point)
        } ?: error("Não foi possível encontrar um ponto no trilho GPX.")
        val along = projection.alongMeters.coerceIn(0.0, total)
        return GpxTrailJoin(
            projection = projection.copy(alongMeters = along),
            alongMeters = along,
            distanceToTrailMeters = projection.lateralDistanceMeters,
            onTrail = projection.lateralDistanceMeters <= onTrailToleranceMeters,
        )
    }

    /** Nearest projection when [point] lies within [toleranceMeters] of the route/trail geometry. */
    fun onRoute(
        routeGeometry: List<GeoPoint>,
        point: GeoPoint,
        toleranceMeters: Double = DEFAULT_ON_TRAIL_TOLERANCE_METERS,
    ): PolylineProjection? {
        if (routeGeometry.size < 2) return null
        val projection = Polyline.nearestPoint(routeGeometry, point) ?: return null
        return projection.takeIf { it.lateralDistanceMeters <= toleranceMeters }
    }

    /** Trims a GPX route so it starts at [startAlongMeters] and still ends at the original destination. */
    fun trimRouteToStart(trailRoute: Route, startAlongMeters: Double, language: String = "pt-PT"): Route {
        val geometry = trailRoute.geometry
        require(geometry.size >= 2) { "O trilho GPX tem de conter pelo menos dois pontos." }
        val total = Polyline.lengthMeters(geometry)
        val along = startAlongMeters.coerceIn(0.0, (total - 1.0).coerceAtLeast(0.0))
        if (along <= 0.5) return trailRoute
        val remainingGeometry = Polyline.slice(geometry, along, total)
        if (remainingGeometry.size < 2) return trailRoute
        val remainingDistance = Polyline.lengthMeters(remainingGeometry)
        if (remainingDistance < 1.0) return trailRoute
        val duration = remainingDistance / trailSpeedMps(trailRoute)
        val routeName = trailRoute.steps.firstOrNull()?.roadName
        val departInstruction = trailRoute.steps.firstOrNull { it.maneuverType == ManeuverType.DEPART }?.instruction
            ?: ManeuverTextGenerator.generate(ManeuverType.DEPART, ManeuverModifier.STRAIGHT, routeName, null, null, language)
        val arriveInstruction = ManeuverTextGenerator.generate(
            ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, null, null, null, language,
        )
        val steps = listOf(
            RouteStep(
                index = 0, instruction = departInstruction, roadName = routeName, distanceMeters = remainingDistance,
                durationSeconds = duration, maneuverType = ManeuverType.DEPART, modifier = ManeuverModifier.STRAIGHT,
                startOffsetMeters = 0.0, endOffsetMeters = remainingDistance, geometry = remainingGeometry,
            ),
            RouteStep(
                index = 1, instruction = arriveInstruction, distanceMeters = 0.0, durationSeconds = 0.0,
                maneuverType = ManeuverType.ARRIVE, modifier = ManeuverModifier.STRAIGHT,
                startOffsetMeters = remainingDistance, endOffsetMeters = remainingDistance,
                geometry = listOf(remainingGeometry.last()),
            ),
        )
        return RouteGeometryReconciler.reconcile(
            trailRoute.copy(
                geometry = remainingGeometry,
                distanceMeters = remainingDistance,
                durationSeconds = duration,
                steps = steps,
            ),
        )
    }

    /**
     * Combines the connector route from the current position to the trail at [joinAlongMeters] with
     * the remaining GPX trail, producing a single navigable route with join and arrival steps.
     */
    fun joinWithConnector(
        trailRoute: Route,
        connectorRoute: Route,
        joinAlongMeters: Double,
        language: String = "pt-PT",
    ): Route {
        val trailGeometry = trailRoute.geometry
        require(trailGeometry.size >= 2) { "O trilho GPX tem de conter pelo menos dois pontos." }
        require(connectorRoute.geometry.size >= 2) { "O percurso até ao trilho não tem geometria suficiente." }
        val trailTotal = Polyline.lengthMeters(trailGeometry)
        val along = joinAlongMeters.coerceIn(0.0, (trailTotal - 1.0).coerceAtLeast(0.0))
        val remainingGeometry = Polyline.slice(trailGeometry, along, trailTotal)
        val geometry = ArrayList<GeoPoint>(connectorRoute.geometry.size + remainingGeometry.size)
        connectorRoute.geometry.forEach { point ->
            if (geometry.isEmpty() || GeoMath.haversineMeters(geometry.last(), point) > 0.5) geometry.add(point)
        }
        remainingGeometry.forEach { point ->
            if (geometry.isEmpty() || GeoMath.haversineMeters(geometry.last(), point) > 0.5) geometry.add(point)
        }
        if (geometry.size < 2) return connectorRoute
        val trailRemainingDistance = Polyline.lengthMeters(remainingGeometry).coerceAtLeast(0.0)
        val trailDuration = trailRemainingDistance / trailSpeedMps(trailRoute)
        val connectorDistance = connectorRoute.distanceMeters.takeIf { it > 0.0 } ?: Polyline.lengthMeters(connectorRoute.geometry)
        val totalDistance = connectorDistance + trailRemainingDistance
        val totalDuration = connectorRoute.durationSeconds.coerceAtLeast(0.0) + trailDuration
        val steps = ArrayList<RouteStep>()
        connectorRoute.steps.filter { it.maneuverType != ManeuverType.ARRIVE }.forEach { step ->
            steps.add(step.copy(index = steps.size))
        }
        if (steps.isEmpty()) {
            val roadName = connectorRoute.steps.firstOrNull()?.roadName
            steps.add(
                RouteStep(
                    index = 0, instruction = ManeuverTextGenerator.generate(
                        ManeuverType.DEPART, ManeuverModifier.STRAIGHT, roadName, null, null, language,
                    ),
                    roadName = roadName, distanceMeters = connectorDistance,
                    durationSeconds = connectorRoute.durationSeconds, maneuverType = ManeuverType.DEPART,
                    modifier = ManeuverModifier.STRAIGHT, startOffsetMeters = 0.0, endOffsetMeters = connectorDistance,
                    geometry = connectorRoute.geometry,
                ),
            )
        }
        val joinStart = connectorDistance
        steps.add(
            RouteStep(
                index = steps.size, instruction = gpxJoinInstruction(language),
                roadName = trailRoute.steps.firstOrNull()?.roadName, distanceMeters = trailRemainingDistance,
                durationSeconds = trailDuration, maneuverType = ManeuverType.CONTINUE,
                modifier = ManeuverModifier.STRAIGHT, startOffsetMeters = joinStart,
                endOffsetMeters = joinStart + trailRemainingDistance, geometry = remainingGeometry,
            ),
        )
        steps.add(
            RouteStep(
                index = steps.size,
                instruction = ManeuverTextGenerator.generate(
                    ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, null, null, null, language,
                ),
                distanceMeters = 0.0, durationSeconds = 0.0, maneuverType = ManeuverType.ARRIVE,
                modifier = ManeuverModifier.STRAIGHT, startOffsetMeters = totalDistance,
                endOffsetMeters = totalDistance, geometry = listOf(geometry.last()),
            ),
        )
        return RouteGeometryReconciler.reconcile(
            trailRoute.copy(
                geometry = geometry,
                distanceMeters = totalDistance,
                durationSeconds = totalDuration,
                steps = steps,
                avoidTolls = connectorRoute.avoidTolls,
                avoidHighways = connectorRoute.avoidHighways,
                avoidUnpaved = connectorRoute.avoidUnpaved,
                rallyMode = connectorRoute.rallyMode,
                isOffline = connectorRoute.isOffline && trailRoute.isOffline,
                dataSource = trailRoute.dataSource,
            ),
        )
    }

    private fun trailSpeedMps(route: Route): Double {
        if (route.durationSeconds > 1e-6 && route.distanceMeters > 1.0) {
            return (route.distanceMeters / route.durationSeconds).coerceIn(2.0 / 3.6, 130.0 / 3.6)
        }
        return 50.0 / 3.6
    }

    private fun gpxJoinInstruction(language: String): String =
        when (language.lowercase(Locale.ROOT).substringBefore('-')) {
            "pt" -> "Junte-se ao trilho GPX"
            "fr" -> "Rejoignez la trace GPX"
            "es" -> "Incorpórese al sendero GPX"
            "it" -> "Unisciti al tracciato GPX"
            "de" -> "Schließen Sie sich dem GPX-Track an"
            "pl" -> "Dołącz do śladu GPX"
            else -> "Join the GPX trail"
        }
}
