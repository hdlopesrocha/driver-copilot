package com.roadcopilot.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import androidx.core.content.ContextCompat
import com.roadcopilot.geo.LocationFix
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** Real GPS/network location source backed by Android LocationManager (no Play Services dependency). */
class AndroidLocationProvider(context: Context) {
    private val appContext = context.applicationContext
    private val locationManager = appContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun isLocationEnabled(): Boolean {
        return runCatching {
            locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun lastKnownFix(maxAgeMillis: Long? = null, nowMillis: Long = System.currentTimeMillis()): LocationFix? {
        if (!hasPermission()) return null
        val candidates = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
        val locations = candidates.mapNotNull { provider ->
            runCatching { locationManager.getLastKnownLocation(provider) }.getOrNull()
        }.filter { loc ->
            maxAgeMillis == null || (loc.time > 0L && nowMillis - loc.time <= maxAgeMillis)
        }
        // Prefer the newest usable fix, breaking near-ties by accuracy.
        val newest = locations.maxByOrNull { it.time } ?: return null
        val nearNewest = locations.filter { newest.time - it.time <= 2_000L }
        val best = nearNewest.minByOrNull { loc -> if (loc.hasAccuracy()) loc.accuracy.toDouble() else Double.MAX_VALUE } ?: newest
        return best.toFix()
    }

    /**
     * Emits real location fixes. If permission is missing the flow throws SecurityException so the
     * caller can present the permission rationale instead of silently producing no location.
     */
    @SuppressLint("MissingPermission")
    fun locationUpdates(minTimeMs: Long = 1_000L, minDistanceMeters: Float = 0f): Flow<LocationFix> = callbackFlow {
        if (!hasPermission()) throw SecurityException("Location permission not granted")
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { provider -> runCatching { locationManager.isProviderEnabled(provider) }.getOrDefault(false) }
        if (providers.isEmpty()) {
            close(IllegalStateException("Location services are disabled"))
            return@callbackFlow
        }
        val listener = LocationListener { location -> trySend(location.toFix()) }
        for (provider in providers) {
            try {
                locationManager.requestLocationUpdates(provider, minTimeMs, minDistanceMeters, listener, Looper.getMainLooper())
            } catch (e: SecurityException) {
                close(e); return@callbackFlow
            } catch (e: IllegalArgumentException) {
                // Provider disappeared between the check and registration; ignore that provider.
            }
        }
        awaitClose {
            runCatching { locationManager.removeUpdates(listener) }
        }
    }

    private class LocationListener(val onLocation: (Location) -> Unit) : android.location.LocationListener {
        override fun onLocationChanged(location: Location) = onLocation(location)
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private fun Location.toFix(): LocationFix = LocationFix(
        latitude = latitude, longitude = longitude, altitudeMeters = if (hasAltitude()) altitude else null,
        speedMps = if (hasSpeed()) speed.toDouble() else null, bearingDegrees = if (hasBearing()) bearing.toDouble() else null,
        accuracyMeters = if (hasAccuracy()) accuracy.toDouble() else null, timestampMillis = time, provider = provider ?: "unknown",
    )
}
