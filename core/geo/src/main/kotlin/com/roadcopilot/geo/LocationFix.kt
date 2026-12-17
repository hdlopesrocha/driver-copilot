package com.roadcopilot.geo

/** A single location observation (real GPS/network fix or simulated fix). Nulls mean "not provided". */
data class LocationFix(
    val latitude: Double,
    val longitude: Double,
    val altitudeMeters: Double? = null,
    val speedMps: Double? = null,
    val bearingDegrees: Double? = null,
    val accuracyMeters: Double? = null,
    val timestampMillis: Long,
    val provider: String = "unknown",
) {
    val point: GeoPoint get() = GeoPoint(latitude, longitude)
}
