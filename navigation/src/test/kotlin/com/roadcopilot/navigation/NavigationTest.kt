package com.roadcopilot.navigation

import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.LocationFix
import com.roadcopilot.geo.Polyline
import com.roadcopilot.routing.ManeuverModifier
import com.roadcopilot.routing.ManeuverType
import com.roadcopilot.routing.RouteStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos

class NavigationTest {
    private val start = GeoPoint(38.70, -9.14)
    private val route = (0..100).map { GeoMath.destination(start, 90.0, it * 10.0) } // 1000 m straight east

    private fun fixAt(meters: Double, timestamp: Long, speed: Double = 10.0, accuracy: Double = 5.0, lateralNorth: Double = 0.0, bearing: Double? = 90.0): LocationFix {
        val p = GeoMath.destination(GeoMath.destination(start, 90.0, meters), 0.0, lateralNorth)
        return LocationFix(p.latitude, p.longitude, null, speed, bearing, accuracy, timestamp, "test")
    }

    @Test
    fun matchesFixOnRouteAndReportsSnapshot() {
        val matcher = MapMatcher(route)
        val result = matcher.onFix(fixAt(100.0, 1_000, lateralNorth = 8.0))
        assertEquals(MatchStatus.ON_ROUTE, result.status)
        assertEquals(100.0, result.progressMeters, 3.0)
        assertEquals(8.0, result.lateralMeters, 1.5)
        assertTrue(result.confidence > 0.6)
        assertTrue(result.headingDeltaDegrees!! < 2.0)
        assertEquals(1000.0, matcher.totalMeters, 1.0)
        assertEquals(0, result.offRouteStreak)
        assertFalse(result.deadReckoned)
    }

    @Test
    fun continuityWindowPreventsImplausibleJumps() {
        val matcher = MapMatcher(route)
        matcher.onFix(fixAt(200.0, 1_000, speed = 10.0))
        // Next fix jumps 400 m ahead within one second while heading the opposite way: the window
        // around the previous progress limits the candidate, so progress cannot leap.
        val bad = matcher.onFix(fixAt(600.0, 2_000, speed = 10.0, bearing = 270.0, accuracy = 5.0))
        assertTrue("progress ${bad.progressMeters}", bad.progressMeters <= 200.0 + 10.0 + 5.0 * 1.5 + 45.0 + 1.0)
        assertTrue(bad.status != MatchStatus.ON_ROUTE || bad.confidence < 0.5)
        // A normal continuation advances smoothly.
        val ok = matcher.onFix(fixAt(210.0, 3_000, speed = 10.0, bearing = 90.0))
        assertEquals(210.0, ok.progressMeters, 5.0)
        assertTrue(ok.confidence > 0.5)
    }

    @Test
    fun parallelRoadOffsetWithinToleranceStaysOnRouteThenRecovers() {
        val matcher = MapMatcher(route)
        matcher.onFix(fixAt(100.0, 1_000))
        // 14 m lateral (e.g., GPS error or parallel service lane within tolerance) stays on route.
        val near = matcher.onFix(fixAt(120.0, 2_000, lateralNorth = 14.0, accuracy = 6.0))
        assertTrue(near.status != MatchStatus.OFF_ROUTE)
        assertEquals(120.0, near.progressMeters, 5.0)
        // A single off-route outlier does not trigger OFF_ROUTE.
        matcher.onFix(fixAt(130.0, 3_000, lateralNorth = 70.0, accuracy = 6.0))
        val recovered = matcher.onFix(fixAt(140.0, 4_000, lateralNorth = 0.0, accuracy = 5.0))
        assertEquals(MatchStatus.ON_ROUTE, recovered.status)
        assertEquals(0, recovered.offRouteStreak)
        assertEquals(140.0, recovered.progressMeters, 6.0)
    }

    @Test
    fun threeConsecutiveFarFixesDeclareOffRouteAndFreezeProgress() {
        val matcher = MapMatcher(route)
        matcher.onFix(fixAt(200.0, 1_000))
        val r1 = matcher.onFix(fixAt(220.0, 2_000, lateralNorth = 80.0, accuracy = 6.0))
        assertTrue(r1.status != MatchStatus.OFF_ROUTE)
        assertEquals(1, r1.offRouteStreak)
        val r2 = matcher.onFix(fixAt(230.0, 3_000, lateralNorth = 85.0, accuracy = 6.0))
        assertEquals(2, r2.offRouteStreak)
        assertTrue(r2.status != MatchStatus.OFF_ROUTE)
        val r3 = matcher.onFix(fixAt(240.0, 4_000, lateralNorth = 90.0, accuracy = 6.0))
        assertEquals(MatchStatus.OFF_ROUTE, r3.status)
        assertEquals(3, r3.offRouteStreak)
        assertEquals(200.0, r3.progressMeters, 0.5) // route progress frozen while off-route
        assertTrue(r3.confidence <= 0.25)
        assertTrue(matcher.offRouteCount >= 3)
        // Tracker signals recalculation.
        val tracker = RouteTracker("r", route)
        tracker.onFix(fixAt(200.0, 1_000))
        repeat(3) { tracker.onFix(fixAt(220.0 + it * 10, 2_000L + it * 1000, lateralNorth = 85.0, accuracy = 6.0)) }
        assertTrue(tracker.shouldRecalculate())
        assertTrue(tracker.currentProgress()!!.offRoute)
    }

    @Test
    fun offRouteIsDetectedFromPositionMovementWhenReportedSpeedIsMissing() {
        val matcher = MapMatcher(route)
        matcher.onFix(fixAt(200.0, 1_000, speed = 10.0))
        // Leave the route perpendicularly with speed reported as 0: the observed 25 m/s movement
        // between fixes must still count as moving so the three-fix off-route hysteresis fires.
        val r1 = matcher.onFix(fixAt(200.0, 2_000, speed = 0.0, lateralNorth = 40.0, accuracy = 5.0))
        assertTrue(r1.status != MatchStatus.OFF_ROUTE)
        assertEquals(1, r1.offRouteStreak)
        val r2 = matcher.onFix(fixAt(200.0, 3_000, speed = 0.0, lateralNorth = 60.0, accuracy = 5.0))
        assertTrue(r2.status != MatchStatus.OFF_ROUTE)
        assertEquals(2, r2.offRouteStreak)
        val r3 = matcher.onFix(fixAt(200.0, 4_000, speed = 0.0, lateralNorth = 80.0, accuracy = 5.0))
        assertEquals(MatchStatus.OFF_ROUTE, r3.status)
        assertEquals(3, r3.offRouteStreak)
        assertEquals(200.0, r3.progressMeters, 0.5)
    }

    @Test
    fun gpsLossDeadReckonsWithDecayingConfidenceAndCap() {
        val matcher = MapMatcher(route)
        val initial = matcher.onFix(fixAt(100.0, 1_000, speed = 10.0))
        val predicted = matcher.onGpsLost(6_000)!!
        assertTrue(predicted.deadReckoned)
        assertEquals(MatchStatus.DEGRADED, predicted.status)
        assertEquals(150.0, predicted.progressMeters, 1.0) // 5 s at 10 m/s
        assertTrue(predicted.confidence < initial.confidence)
        // After a long outage the extrapolation is capped and uncertainty keeps growing.
        val expired = matcher.onGpsLost(31_000)!!
        assertEquals(200.0, expired.progressMeters, 1.0) // capped at 10 s extrapolation
        assertTrue(expired.confidence < predicted.confidence)
        assertNull(MapMatcher(route).onGpsLost(5_000)) // no previous fix
    }

    @Test
    fun noisyFixesAlongRouteRemainOnRouteAndMonotonic() {
        val matcher = MapMatcher(route)
        var lastProgress = -1.0
        var t = 1_000L
        var position = 0.0
        val random = java.util.Random(7)
        while (position < 950.0) {
            position += 12.0
            t += 1_000
            val lateral = (random.nextDouble() * 2 - 1) * 5.0
            val fix = fixAt(position, t, speed = 12.0, accuracy = 7.0, lateralNorth = lateral, bearing = 90.0 + (random.nextDouble() * 2 - 1) * 8.0)
            val result = matcher.onFix(fix)
            assertEquals(MatchStatus.ON_ROUTE, result.status)
            assertTrue("progress went backwards: ${result.progressMeters} after $lastProgress", result.progressMeters >= lastProgress - 0.01)
            lastProgress = result.progressMeters
        }
        assertEquals(960.0, lastProgress, 15.0)
    }

    @Test
    fun routeTrackerTracksManeuversRoadNamesAndArrival() {
        val steps = listOf(
            RouteStep(0, "Siga pela Rua A", "Rua A", null, 50.0, 5.0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, 0.0, 50.0),
            RouteStep(1, "Vire à direita na Rua B", "Rua B", null, 300.0, 30.0, ManeuverType.TURN, ManeuverModifier.RIGHT, 300.0, 600.0),
            RouteStep(2, "Continue na Rua C", "Rua C", null, 300.0, 25.0, ManeuverType.CONTINUE, ManeuverModifier.STRAIGHT, 600.0, 900.0),
            RouteStep(3, "Chegou ao destino", null, null, 100.0, 10.0, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, 900.0, 1000.0),
        )
        val tracker = RouteTracker("route-1", route, steps)
        val p1 = tracker.onFix(fixAt(100.0, 1_000, speed = 10.0))
        assertEquals("route-1", p1.routeId)
        assertEquals(100.0, p1.progressMeters, 3.0)
        assertEquals(900.0, p1.distanceRemainingMeters, 3.0)
        assertEquals(1, p1.nextManeuver!!.index)
        assertEquals(200.0, p1.distanceToNextManeuverMeters!!, 3.0)
        assertFalse(p1.arrived)
        assertTrue(p1.offRoute.not())

        val p2 = tracker.onFix(fixAt(350.0, 11_000, speed = 25.0))
        assertEquals("Rua B", p2.currentRoadName)
        assertEquals(2, p2.nextManeuver!!.index)
        assertEquals(250.0, p2.distanceToNextManeuverMeters!!, 3.0)
        val p3 = tracker.onFix(fixAt(700.0, 21_000, speed = 35.0))
        assertEquals("Rua C", p3.currentRoadName)
        assertEquals(3, p3.nextManeuver!!.index)
        assertEquals(300.0, p3.distanceToNextManeuverMeters!!, 3.0)
        val p4 = tracker.onFix(fixAt(990.0, 31_000, speed = 29.0))
        assertTrue(p4.arrived)
        assertTrue(p4.distanceRemainingMeters <= 25.0)
        assertNull(p4.nextManeuver)

        // GPS loss after a fix produces degraded progress with a flag.
        val lost = tracker.onGpsLost(36_000)
        assertTrue(lost.gpsLost)
        assertEquals(MatchStatus.DEGRADED, lost.status)
        assertTrue(lost.confidence < p4.confidence)
    }

    @Test
    fun trackerCanStartFromCurrentGpsPositionAlongRoute() {
        val tracker = RouteTracker("route-seeded", route, initialProgressMeters = 500.0)
        val progress = tracker.onFix(fixAt(505.0, 1_000, speed = 10.0))
        assertEquals(505.0, progress.progressMeters, 6.0)
        assertEquals(495.0, progress.distanceRemainingMeters, 6.0)
        assertFalse(progress.offRoute)
        assertFalse(progress.arrived)
    }

    @Test
    fun simulatorProducesRealisticFixesAlongRoute() {
        val sim = RouteSimulator(route, initialSpeedKmh = 36.0) // 10 m/s
        assertFalse(sim.finished)
        val f1 = sim.advance(1.0)!!
        assertEquals("simulation", f1.provider)
        assertEquals(10.0, f1.speedMps!!, 1e-9)
        assertEquals(10.0, Polyline.lengthMeters(listOf(route.first(), f1.point)), 0.5)
        assertEquals(90.0, f1.bearingDegrees!!, 0.5)
        assertEquals(2_000L, f1.timestampMillis)
        // Pause and GPS dropout advance time but produce no fix.
        sim.paused = true
        assertNull(sim.advance(1.0))
        assertEquals(10.0, sim.progressMeters, 1e-9)
        sim.paused = false
        sim.gpsDropout = true
        assertNull(sim.advance(1.0))
        assertEquals(20.0, sim.progressMeters, 1e-9)
        sim.gpsDropout = false
        val f3 = sim.advance(98.0)!!
        assertTrue(sim.finished)
        assertEquals(1000.0, sim.progressMeters, 1e-6)
        assertEquals(0.0, sim.remainingMeters, 1e-6)
        assertNotNull(f3)
        // Noisy simulator stays within the requested noise band.
        val noisy = RouteSimulator(route, noiseMeters = 3.0)
        repeat(10) { noisy.advance(2.0) }
        val noisyFix = noisy.advance(1.0)!!
        val lateral = GeoMath.distancePointToPolylineMeters(noisyFix.point, route)
        assertTrue("lateral $lateral", lateral <= 3.5)
        // A fix generated by the simulator at 100 m is matched back near 100 m.
        val sim2 = RouteSimulator(route, initialSpeedKmh = 50.0)
        val fix = sim2.advance(8.0)!! // 50 km/h * 8 s = 111.1 m
        val match = MapMatcher(route).onFix(fix)
        assertEquals(111.1, match.progressMeters, 1.0)
        assertTrue(match.status == MatchStatus.ON_ROUTE)
        assertTrue(abs(cos(0.0) - 1.0) < 1e-9)
    }
}
