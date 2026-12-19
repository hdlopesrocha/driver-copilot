package com.roadcopilot.navigation

import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.LocationFix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.random.Random

class GpsPipelineTest {
    private val origin = GeoPoint(38.70, -9.14)
    private fun point(east: Double, north: Double = 0.0): GeoPoint =
        GeoMath.destination(GeoMath.destination(origin, 90.0, east), 0.0, north)
    private fun fix(
        east: Double, north: Double = 0.0, timestamp: Long = 1_000L, speed: Double? = 10.0,
        accuracy: Double? = 4.0, bearing: Double? = 90.0, provider: String = "gps",
    ): LocationFix {
        val p = point(east, north)
        return LocationFix(p.latitude, p.longitude, null, speed, bearing, accuracy, timestamp, provider)
    }

    @Test
    fun rejectsInvalidObsoleteDuplicateStaleAndPoorFixes() {
        val filter = GpsPositionFilter()
        val valid = filter.onFix(fix(0.0, timestamp = 1_000L))
        assertTrue(valid.accepted)
        assertEquals(GpsRejectionReason.INVALID_COORDINATES, filter.onFix(fix(10.0).copy(latitude = Double.NaN, timestampMillis = 2_000L)).rejectionReason)
        assertEquals(GpsRejectionReason.INVALID_TIMESTAMP, filter.onFix(fix(10.0, timestamp = 0L)).rejectionReason)
        assertEquals(GpsRejectionReason.OUT_OF_ORDER_OR_DUPLICATE, filter.onFix(fix(10.0, timestamp = 1_000L)).rejectionReason)
        assertEquals(GpsRejectionReason.OUT_OF_ORDER_OR_DUPLICATE, filter.onFix(fix(10.0, timestamp = 500L)).rejectionReason)
        assertEquals(GpsRejectionReason.STALE_FIX, filter.onFix(fix(10.0, timestamp = 2_000L), referenceNowMillis = 30_000L).rejectionReason)
        assertEquals(GpsRejectionReason.POOR_ACCURACY, filter.onFix(fix(10.0, timestamp = 2_000L, accuracy = 500.0)).rejectionReason)
        // None of the rejected fixes moved the filter state.
        val accepted = filter.onFix(fix(20.0, timestamp = 3_000L))
        assertTrue(accepted.accepted)
        assertEquals(3_000L, accepted.timestampMillis)
    }

    @Test
    fun rejectsImplausiblePositionJumpWithoutUpdatingState() {
        val filter = GpsPositionFilter()
        filter.onFix(fix(0.0, timestamp = 1_000L))
        val jump = filter.onFix(fix(500.0, timestamp = 2_000L, speed = 10.0))
        assertTrue(!jump.accepted)
        assertEquals(GpsRejectionReason.IMPLAUSIBLE_JUMP, jump.rejectionReason)
        // Next plausible fix is still measured from the last accepted position.
        val next = filter.onFix(fix(11.0, timestamp = 2_000L, speed = 10.0))
        assertTrue(next.accepted)
        assertEquals(11.0, GeoMath.haversineMeters(point(0.0), next.filteredPoint!!), 4.0)
    }

    @Test
    fun missingReportedSpeedStillEstimatesMovementAndConfidence() {
        val filter = GpsPositionFilter()
        var last: FilteredLocation? = null
        var t = 1_000L
        for (i in 0..9) {
            last = filter.onFix(fix(i * 20.0, timestamp = t, speed = null))
            assertTrue(last.accepted)
            t += 1_000L
        }
        assertNotNull(last)
        assertTrue("estimated speed ${last!!.speedMps}", last.speedMps > 15.0)
        assertTrue(last.speedConfidence > 0.35)
        assertTrue(last.gpsConfidence > 0.35)
    }

    @Test
    fun reportedZeroDoesNotFreezeProgressWhenVehicleMoves() {
        val filter = GpsPositionFilter()
        var last: FilteredLocation? = null
        var t = 1_000L
        for (i in 0..6) {
            last = filter.onFix(fix(i * 12.0, timestamp = t, speed = 0.0))
            t += 1_000L
        }
        assertNotNull(last)
        assertTrue("zero speed must not freeze motion: ${last!!.speedMps}", last.speedMps > 8.0)
        assertTrue(last.speedConfidence > 0.3)
    }

    @Test
    fun stationaryGpsJitterDoesNotCreateArtificialMovement() {
        val filter = GpsPositionFilter()
        val random = Random(11)
        var firstFiltered: GeoPoint? = null
        var t = 1_000L
        var maxSpeed = 0.0
        for (i in 0..29) {
            val east = (random.nextDouble() * 2 - 1) * 3.0
            val north = (random.nextDouble() * 2 - 1) * 3.0
            val result = filter.onFix(fix(east, north, timestamp = t, speed = 0.0, accuracy = 6.0, bearing = random.nextDouble() * 360.0))
            if (firstFiltered == null) firstFiltered = result.filteredPoint
            maxSpeed = maxOf(maxSpeed, result.speedMps)
            t += 1_000L
        }
        assertTrue("stationary jitter produced speed $maxSpeed", maxSpeed < 0.5)
        val drift = GeoMath.haversineMeters(firstFiltered!!, filter.lastFiltered!!.filteredPoint!!)
        assertTrue("stationary filtered drift $drift", drift < 1.5)
        assertTrue(filter.lastFiltered!!.speedConfidence > 0.4)
    }

    @Test
    fun incorrectHighReportedSpeedWhileStationaryIsCorrected() {
        val filter = GpsPositionFilter()
        val random = Random(5)
        var last: FilteredLocation? = null
        var t = 1_000L
        for (i in 0..15) {
            val east = (random.nextDouble() * 2 - 1) * 2.0
            val north = (random.nextDouble() * 2 - 1) * 2.0
            last = filter.onFix(fix(east, north, timestamp = t, speed = 15.0, accuracy = 5.0))
            t += 1_000L
        }
        assertTrue("wrong reported speed should be corrected: ${last!!.speedMps}", last.speedMps < 2.5)
    }

    @Test
    fun implausibleAccelerationSpeedSpikeIsClampedAndConfidenceReduced() {
        val filter = GpsPositionFilter()
        filter.onFix(fix(0.0, timestamp = 1_000L, speed = 10.0))
        val spike = filter.onFix(fix(40.0, timestamp = 2_000L, speed = 60.0))
        assertTrue(spike.accepted)
        assertTrue("speed spike clamped to ${spike.speedMps}", spike.speedMps < 30.0)
        assertTrue(spike.speedConfidence <= 0.5)
    }

    @Test
    fun headingIsIgnoredAtLowSpeedAndSmoothedAtSpeed() {
        val filter = GpsPositionFilter()
        var t = 1_000L
        val still = filter.onFix(fix(0.0, timestamp = t, speed = 0.0, bearing = 350.0))
        assertEquals(0.0, still.speedMps, 0.01)
        assertTrue((still.filteredHeadingDegrees == null) || still.headingConfidence < 0.4)
        val prevHeading = still.filteredHeadingDegrees
        t += 1_000L
        val jitter = filter.onFix(fix(0.0, north = 1.0, timestamp = t, speed = 0.0, bearing = 180.0))
        assertEquals(prevHeading, jitter.filteredHeadingDegrees)
        var last: FilteredLocation? = null
        var east = 1.0
        val headings = listOf(90.0, 110.0, 80.0, 95.0, 100.0, 85.0)
        for (i in 0..5) {
            east += 10.0
            t += 1_000L
            last = filter.onFix(fix(east, timestamp = t, speed = 10.0, bearing = headings[i]))
        }
        assertNotNull(last)
        assertTrue(last!!.headingConfidence > 0.4)
        val heading = last.filteredHeadingDegrees!!
        assertTrue("filtered heading $heading", abs(GeoMath.headingDeltaDegrees(90.0, heading)) < 25.0)
    }

    @Test
    fun gpsConfidenceDegradesAndRecoversProgressively() {
        val filter = GpsPositionFilter()
        var t = 1_000L
        var last: FilteredLocation? = null
        for (i in 0..5) {
            last = filter.onFix(fix(i * 10.0, timestamp = t, accuracy = 4.0))
            t += 1_000L
        }
        val settled = last!!.gpsConfidence
        // Repeated rejected (stale) fixes degrade confidence.
        repeat(3) {
            filter.onFix(fix(60.0, timestamp = t, accuracy = 4.0), referenceNowMillis = t + 30_000L)
        }
        val rejected = filter.onFix(fix(60.0, timestamp = t, accuracy = 4.0)) // first good after rejects
        var good = rejected
        for (i in 1..6) {
            t += 1_000L
            good = filter.onFix(fix(60.0 + i * 10.0, timestamp = t, accuracy = 4.0))
        }
        assertTrue("rejected confidence ${good.gpsConfidence} should be below settled $settled", good.gpsConfidence <= settled + 1e-6)
        assertTrue(good.gpsConfidence > rejected.gpsConfidence)
    }

    @Test
    fun adaptiveFilterSmoothsNoiseWithLowLag() {
        val filter = GpsPositionFilter()
        val random = Random(3)
        var t = 1_000L
        var rawErrorSum = 0.0
        var filteredErrorSum = 0.0
        for (i in 0..40) {
            val trueEast = i * 20.0
            val noise = (random.nextDouble() * 2 - 1) * 3.0
            val p = point(trueEast + noise, north = noise * 0.5)
            val result = filter.onFix(
                LocationFix(p.latitude, p.longitude, null, 20.0, 90.0, 4.0, t, "gps"),
            )
            if (i >= 10) {
                rawErrorSum += GeoMath.haversineMeters(p, point(trueEast))
                filteredErrorSum += GeoMath.haversineMeters(result.filteredPoint!!, point(trueEast))
            }
            t += 1_000L
        }
        assertTrue("filtered error $filteredErrorSum should be lower than raw $rawErrorSum", filteredErrorSum < rawErrorSum)
        // Filtered position stays within a few metres of the true position (no excessive lag).
        val finalFiltered = filter.lastFiltered!!.filteredPoint!!
        val finalExpected = point(40 * 20.0)
        assertTrue(GeoMath.haversineMeters(finalFiltered, finalExpected) < 8.0)
    }
}
