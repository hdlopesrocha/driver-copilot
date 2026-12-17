package com.roadcopilot.auto

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class CarGeoPoint(val latitude: Double, val longitude: Double)

/** Driving-safe snapshot of the active navigation session, published by the phone coordinator. */
data class CarNavigationState(
    val active: Boolean = false,
    val destinationName: String? = null,
    val instruction: String? = null,
    val distanceToManeuverMeters: Double? = null,
    val remainingDistanceMeters: Double = 0.0,
    val remainingDurationSeconds: Double = 0.0,
    val etaMillis: Long? = null,
    val speedKmh: Double? = null,
    val speedLimitKmh: Double? = null,
    val speedSourceLabel: String? = null,
    val nextCurveText: String? = null,
    val nextCurveFraction: Float? = null,
    val nextHazardText: String? = null,
    val nextHazardFraction: Float? = null,
    val routeGeometry: List<CarGeoPoint> = emptyList(),
    val routeDistanceMeters: Double = 0.0,
    val progressMeters: Double = 0.0,
    val currentRoadName: String? = null,
    val profileName: String? = null,
    val alertId: Long? = null,
    val alertTitle: String? = null,
    val alertText: String? = null,
)

/**
 * Process-local bridge between the phone navigation coordinator and the Car App Library session
 * (both live in the same application process). No Android Auto class leaks into domain modules.
 */
object CarNavigationBridge {
    private val _state = MutableStateFlow(CarNavigationState())
    val state: StateFlow<CarNavigationState> = _state.asStateFlow()

    /** Set by the phone coordinator to stop navigation when the car host requests it. */
    @Volatile var onStopNavigationRequested: (() -> Unit)? = null

    fun update(state: CarNavigationState) {
        _state.value = state
    }

    fun requestStopNavigation() {
        onStopNavigationRequested?.invoke()
    }
}

/** Pure equirectangular fitting helper shared by the car renderer and its unit tests. */
data class CarMapProjection(
    val originLat: Double,
    val originLon: Double,
    val xScale: Double,
    val yScale: Double,
    val offsetX: Double,
    val offsetY: Double,
) {
    fun project(latitude: Double, longitude: Double): Pair<Float, Float> {
        val x = (longitude - originLon) * 111_320.0 * kotlin.math.cos(Math.toRadians(originLat))
        val y = (latitude - originLat) * 110_540.0
        return (offsetX + x * xScale).toFloat() to (offsetY - y * yScale).toFloat()
    }

    companion object {
        fun fit(points: List<CarGeoPoint>, left: Double, top: Double, right: Double, bottom: Double): CarMapProjection? {
            if (points.isEmpty()) return null
            val originLat = points.first().latitude
            val originLon = points.first().longitude
            val cosLat = kotlin.math.cos(Math.toRadians(originLat)).coerceAtLeast(0.05)
            val local = points.map { (it.longitude - originLon) * 111_320.0 * cosLat to (it.latitude - originLat) * 110_540.0 }
            val minX = local.minOf { it.first }; val maxX = local.maxOf { it.first }
            val minY = local.minOf { it.second }; val maxY = local.maxOf { it.second }
            val width = (right - left).coerceAtLeast(1.0)
            val height = (bottom - top).coerceAtLeast(1.0)
            val spanX = (maxX - minX).coerceAtLeast(1.0)
            val spanY = (maxY - minY).coerceAtLeast(1.0)
            val scale = minOf(width / spanX, height / spanY)
            // Center the route inside the rectangle.
            val offsetX = left + (width - spanX * scale) / 2.0 - minX * scale
            val offsetY = top + (height - spanY * scale) / 2.0 + maxY * scale
            return CarMapProjection(originLat, originLon, scale, scale, offsetX, offsetY)
        }
    }
}
