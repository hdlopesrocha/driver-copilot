package com.roadcopilot.navigation

import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.LocalPoint
import com.roadcopilot.geo.LocalTangentPlane
import com.roadcopilot.geo.LocationFix
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class GpsRejectionReason {
    INVALID_COORDINATES,
    INVALID_TIMESTAMP,
    STALE_FIX,
    OUT_OF_ORDER_OR_DUPLICATE,
    POOR_ACCURACY,
    IMPLAUSIBLE_JUMP,
}

data class GpsFilterConfig(
    val maxAccuracyMeters: Double = 150.0,
    val maxSpeedMps: Double = 70.0,
    val maxAccelerationMps2: Double = 15.0,
    val staleAfterMillis: Long = 15_000L,
    val maxJumpAllowanceMeters: Double = 10.0,
    val recoveryFixes: Int = 5,
)

data class FilteredLocation(
    val rawFix: LocationFix?,
    val accepted: Boolean,
    val rejectionReason: GpsRejectionReason? = null,
    val filteredPoint: GeoPoint?,
    val speedMps: Double,
    val speedConfidence: Double,
    val rawHeadingDegrees: Double?,
    val filteredHeadingDegrees: Double?,
    val headingConfidence: Double,
    val gpsConfidence: Double,
    val accuracyMeters: Double,
    val timestampMillis: Long,
)

/**
 * Validates and filters raw GPS/network fixes before they enter the authoritative navigation state.
 *
 * Responsibilities:
 *  - rejects invalid coordinates, missing/old/out-of-order fixes, duplicates, very poor accuracy and
 *    physically implausible position jumps;
 *  - estimates speed from reported speed and consecutive valid positions (a reported zero speed is
 *    never blindly trusted and missing speed never freezes motion);
 *  - suppresses stationary GPS jitter using a noise-aware anchor;
 *  - uses an adaptive constant-velocity (alpha-beta) position filter with low lag at speed and more
 *    smoothing under poor accuracy;
 *  - keeps heading estimation separate from route direction, ignores GPS course at low speed and
 *    smooths heading changes;
 *  - exports an explicit GPS confidence that decays on degradation and recovers progressively.
 */
class GpsPositionFilter(private val config: GpsFilterConfig = GpsFilterConfig()) {
    private var lastAcceptedTimestamp: Long? = null
    private var lastAcceptedRaw: GeoPoint? = null
    private var lastAcceptedFix: LocationFix? = null
    private var filteredPoint: GeoPoint? = null
    private var anchorPoint: GeoPoint? = null
    private var velocity = LocalPoint(0.0, 0.0)
    private var speedMps = 0.0
    private var speedConfidence = 0.0
    private var filteredHeading: Double? = null
    private var headingConfidence = 0.0
    private var gpsConfidence = 0.0
    private var stationaryCount = 0
    private var recoveryFactor = 0.55
    private var lastResult: FilteredLocation? = null
    private var lastRawMoveHeading: Double? = null
    private var consistentMoveCount = 0
    private var trustedSpeedMps = 0.0

    val lastFiltered: FilteredLocation? get() = lastResult

    fun reset() {
        lastAcceptedTimestamp = null
        lastAcceptedRaw = null
        lastAcceptedFix = null
        filteredPoint = null
        anchorPoint = null
        velocity = LocalPoint(0.0, 0.0)
        speedMps = 0.0
        speedConfidence = 0.0
        filteredHeading = null
        headingConfidence = 0.0
        gpsConfidence = 0.0
        stationaryCount = 0
        recoveryFactor = 0.55
        lastResult = null
        lastRawMoveHeading = null
        consistentMoveCount = 0
        trustedSpeedMps = 0.0
    }

    fun onFix(fix: LocationFix, referenceNowMillis: Long? = null): FilteredLocation {
        if (!fix.latitude.isFinite() || !fix.longitude.isFinite() || fix.latitude !in -90.0..90.0 || fix.longitude !in -180.0..180.0) {
            return reject(fix, GpsRejectionReason.INVALID_COORDINATES)
        }
        if (fix.timestampMillis <= 0L) return reject(fix, GpsRejectionReason.INVALID_TIMESTAMP)
        val previousTs = lastAcceptedTimestamp
        if (previousTs != null && fix.timestampMillis <= previousTs) {
            return reject(fix, GpsRejectionReason.OUT_OF_ORDER_OR_DUPLICATE)
        }
        if (referenceNowMillis != null && referenceNowMillis - fix.timestampMillis > config.staleAfterMillis) {
            return reject(fix, GpsRejectionReason.STALE_FIX)
        }
        val rawAccuracy = fix.accuracyMeters?.takeIf { it.isFinite() && it > 0.0 } ?: 25.0
        if (rawAccuracy > config.maxAccuracyMeters) return reject(fix, GpsRejectionReason.POOR_ACCURACY)
        val accuracy = rawAccuracy.coerceIn(2.0, config.maxAccuracyMeters)
        val point = GeoPoint(fix.latitude, fix.longitude)

        val previousRaw = lastAcceptedRaw
        val dtSeconds = previousTs?.let { ((fix.timestampMillis - it) / 1000.0).coerceAtLeast(0.0) } ?: 0.0
        if (previousRaw != null && dtSeconds > 0.0) {
            val displacement = GeoMath.haversineMeters(previousRaw, point)
            val jumpLimit = config.maxSpeedMps * dtSeconds + accuracy * 3.0 + config.maxJumpAllowanceMeters
            if (displacement > jumpLimit) return reject(fix, GpsRejectionReason.IMPLAUSIBLE_JUMP)
        }

        val rawReported = fix.speedMps?.takeIf { it.isFinite() && it >= 0.0 && it <= config.maxSpeedMps }
        val reportedSpeed = rawReported
        val reportedInvalid = fix.speedMps != null && rawReported == null
        val rawBearing = fix.bearingDegrees?.takeIf { it.isFinite() }?.let { ((it % 360.0) + 360.0) % 360.0 }

        val prevFiltered = filteredPoint
        val rawDisplacement = if (previousRaw != null) GeoMath.haversineMeters(previousRaw, point) else 0.0
        val positionSpeed = if (previousRaw != null && dtSeconds > 0.0) (rawDisplacement / dtSeconds).coerceIn(0.0, config.maxSpeedMps) else null
        val noiseRadius = max(2.5, accuracy * 1.0)
        val anchor = anchorPoint ?: point
        val distanceFromAnchor = GeoMath.haversineMeters(anchor, point)

        var newPoint: GeoPoint
        var newSpeed: Double
        var newSpeedConfidence: Double
        var consistency = 1.0

        if (prevFiltered == null) {
            newPoint = point
            newSpeed = reportedSpeed ?: positionSpeed ?: 0.0
            newSpeedConfidence = when {
                reportedSpeed != null && reportedSpeed > 0.3 -> 0.75
                positionSpeed != null && positionSpeed > 0.3 -> 0.55
                else -> 0.6
            }
            trustedSpeedMps = newSpeed
            anchorPoint = point
            velocity = headingVector(newSpeed, rawBearing)
            stationaryCount = if (newSpeed < 0.5) 1 else 0
        } else {
            val noiseSpeed = noiseRadius / max(dtSeconds, 0.2)
            // Detect sustained movement along a consistent direction even when reported speed is
            // missing or zero; random GPS jitter does not maintain a consistent heading.
            val deltaHeading = if (previousRaw != null && dtSeconds > 0.0 && rawDisplacement > max(1.5, accuracy * 0.3)) {
                GeoMath.initialBearingDegrees(previousRaw, point)
            } else null
            if (deltaHeading != null) {
                val consistent = lastRawMoveHeading?.let {
                    abs(GeoMath.headingDeltaDegrees(it, deltaHeading)) <= 40.0
                } ?: false
                consistentMoveCount = if (consistent) consistentMoveCount + 1 else 0
                lastRawMoveHeading = deltaHeading
            } else {
                lastRawMoveHeading = null
                consistentMoveCount = 0
            }
            val sustainedMotion = consistentMoveCount >= 1 && rawDisplacement > max(1.5, accuracy * 0.3)
            val stationaryEnvelope = max(12.0, accuracy * 2.5)
            val appearsStationary = !sustainedMotion && dtSeconds > 0.0 && distanceFromAnchor <= stationaryEnvelope &&
                (positionSpeed == null || positionSpeed <= max(2.0, noiseSpeed * 2.0)) &&
                (reportedSpeed == null || reportedSpeed < 1.5 || stationaryCount >= 1 || distanceFromAnchor <= noiseRadius * 1.2)
            if (appearsStationary) {
                stationaryCount++
                newPoint = anchor
                newSpeed = 0.0
                newSpeedConfidence = 0.85
                trustedSpeedMps = 0.0
                velocity = LocalPoint(0.0, 0.0)
                anchorPoint = anchor
                if (reportedSpeed != null && reportedSpeed > 2.0) consistency = 0.45
            } else {
                stationaryCount = 0
                // Speed estimation: combine reported speed with movement derived from positions.
                val posSpeed = positionSpeed ?: 0.0
                when {
                    reportedSpeed != null && reportedSpeed > 0.3 && posSpeed > 0.5 -> {
                        val disagreement = abs(reportedSpeed - posSpeed)
                        val tolerance = max(4.0, (noiseRadius * 2.0) / max(dtSeconds, 0.2))
                        if (disagreement <= tolerance) {
                            newSpeed = (0.6 * reportedSpeed + 0.4 * posSpeed).coerceIn(0.0, config.maxSpeedMps)
                            newSpeedConfidence = 0.9
                        } else {
                            // Reported and observed motion disagree strongly: trust observed movement.
                            newSpeed = posSpeed
                            newSpeedConfidence = 0.5
                            consistency = 0.6
                        }
                    }
                    reportedSpeed != null && reportedSpeed > 0.3 -> {
                        newSpeed = reportedSpeed
                        newSpeedConfidence = 0.65
                    }
                    posSpeed > 0.25 -> {
                        newSpeed = posSpeed
                        newSpeedConfidence = 0.55
                    }
                    else -> {
                        newSpeed = 0.0
                        newSpeedConfidence = 0.4
                    }
                }
                if (reportedInvalid) consistency *= 0.8
                // Plausible acceleration envelope: reject implausible speed spikes while allowing
                // the speed to ramp toward genuine sustained movement over subsequent fixes.
                if (dtSeconds > 0.0) {
                    val maxDelta = config.maxAccelerationMps2 * dtSeconds
                    val speedDelta = newSpeed - trustedSpeedMps
                    if (abs(speedDelta) > maxDelta + 1.0) {
                        newSpeed = (trustedSpeedMps + if (speedDelta > 0) maxDelta else -maxDelta)
                            .coerceIn(0.0, config.maxSpeedMps)
                        newSpeedConfidence = min(newSpeedConfidence, 0.4)
                        consistency *= 0.75
                    }
                }
                trustedSpeedMps = newSpeed

                // Adaptive constant-velocity alpha-beta filter in a local tangent plane.
                val relativeTo = prevFiltered
                val plane = LocalTangentPlane(relativeTo)
                val rawLocal = plane.toLocal(point)
                val predicted = velocity * dtSeconds
                val residual = rawLocal - predicted
                val quality = (1.0 - ((accuracy - 2.0) / 60.0).coerceIn(0.0, 0.75))
                val baseAlpha = 0.45 + 0.45 * quality + 0.10 * min(dtSeconds, 1.0)
                val alpha = (if (newSpeed >= 10.0) max(baseAlpha, 0.88) else baseAlpha).coerceIn(0.35, 0.95)
                val beta = (alpha * alpha / (2.0 - alpha)).coerceIn(0.05, 0.5)
                val updatedLocal = predicted + residual * alpha
                var newVelocity = velocity + residual * (beta / max(dtSeconds, 1e-3))
                val velMagnitude = newVelocity.length()
                if (velMagnitude > config.maxSpeedMps) {
                    newVelocity = newVelocity * (config.maxSpeedMps / velMagnitude)
                }
                velocity = newVelocity
                newPoint = plane.toGeo(updatedLocal)
                anchorPoint = newPoint
            }
        }

        // Heading estimation, separate from route direction and never trusted at low speed.
        val derivedHeading = if (previousRaw != null && dtSeconds > 0.0 && rawDisplacement > noiseRadius) {
            GeoMath.initialBearingDegrees(previousRaw, point)
        } else null
        val targetHeading: Double? = when {
            newSpeed < 1.0 -> null
            newSpeed >= 2.0 && rawBearing != null && derivedHeading != null -> {
                if (abs(GeoMath.headingDeltaDegrees(rawBearing, derivedHeading)) <= 60.0) rawBearing else derivedHeading
            }
            newSpeed >= 2.0 && rawBearing != null -> rawBearing
            derivedHeading != null -> derivedHeading
            else -> null
        }
        val previousHeading = filteredHeading
        filteredHeading = when {
            targetHeading == null -> previousHeading
            previousHeading == null -> targetHeading
            else -> {
                val delta = GeoMath.headingDeltaDegrees(previousHeading, targetHeading)
                val hAlpha = when {
                    newSpeed < 2.0 -> 0.20
                    abs(delta) > 45.0 -> 0.75
                    else -> 0.45 + 0.25 * (1.0 - (accuracy - 2.0) / 60.0).coerceIn(0.0, 1.0)
                }
                GeoMath.normalizeBearing(previousHeading + delta * hAlpha)
            }
        }
        headingConfidence = when {
            newSpeed >= 4.0 && targetHeading != null -> if (rawBearing != null) 0.9 else 0.7
            newSpeed >= 2.0 && targetHeading != null -> 0.65
            filteredHeading != null -> 0.25
            else -> 0.0
        }.let { it * (1.0 - ((accuracy - 5.0) / 100.0).coerceIn(0.0, 0.4)) }

        // GPS confidence: accuracy, continuity, agreement and progressive recovery.
        val gapSeconds = previousTs?.let { (fix.timestampMillis - it) / 1000.0 } ?: dtSeconds
        val accuracyScore = (1.0 - ((accuracy - 2.0) / 75.0).coerceIn(0.0, 0.95)).coerceIn(0.05, 1.0)
        val temporalScore = if (previousTs == null) 0.9 else (1.0 - (gapSeconds / 12.0).coerceIn(0.0, 0.5))
        recoveryFactor = if (previousTs != null && gapSeconds > 5.0) {
            max(0.35, recoveryFactor * 0.75)
        } else {
            min(1.0, recoveryFactor + 1.0 / config.recoveryFixes)
        }
        val movementConsistency = if (newSpeed < 0.3 && reportedSpeed != null && reportedSpeed > 2.0) 0.6 else 1.0
        gpsConfidence = (accuracyScore * 0.55 + temporalScore * 0.25 + newSpeedConfidence.coerceIn(0.0, 1.0) * 0.20) *
            consistency * movementConsistency * recoveryFactor
        gpsConfidence = gpsConfidence.coerceIn(0.02, 1.0)

        speedMps = newSpeed
        speedConfidence = newSpeedConfidence.coerceIn(0.0, 1.0)
        filteredPoint = newPoint
        lastAcceptedTimestamp = fix.timestampMillis
        lastAcceptedRaw = point
        lastAcceptedFix = fix

        val result = FilteredLocation(
            rawFix = fix,
            accepted = true,
            filteredPoint = newPoint,
            speedMps = newSpeed,
            speedConfidence = speedConfidence,
            rawHeadingDegrees = rawBearing,
            filteredHeadingDegrees = filteredHeading,
            headingConfidence = headingConfidence,
            gpsConfidence = gpsConfidence,
            accuracyMeters = accuracy,
            timestampMillis = fix.timestampMillis,
        )
        lastResult = result
        return result
    }

    private fun reject(fix: LocationFix, reason: GpsRejectionReason): FilteredLocation {
        recoveryFactor = max(0.25, recoveryFactor * 0.8)
        val result = FilteredLocation(
            rawFix = fix,
            accepted = false,
            rejectionReason = reason,
            filteredPoint = filteredPoint ?: lastResult?.filteredPoint,
            speedMps = speedMps,
            speedConfidence = 0.0,
            rawHeadingDegrees = lastAcceptedFix?.bearingDegrees,
            filteredHeadingDegrees = filteredHeading,
            headingConfidence = headingConfidence * 0.5,
            gpsConfidence = (gpsConfidence * 0.5).coerceIn(0.0, 1.0),
            accuracyMeters = fix.accuracyMeters?.takeIf { it.isFinite() && it > 0.0 } ?: 25.0,
            timestampMillis = fix.timestampMillis,
        )
        lastResult = result
        return result
    }

    private fun headingVector(speed: Double, bearingDegrees: Double?): LocalPoint {
        if (speed <= 0.0 || bearingDegrees == null) return LocalPoint(0.0, 0.0)
        val rad = Math.toRadians(bearingDegrees)
        return LocalPoint(sin(rad) * speed, cos(rad) * speed)
    }
}
