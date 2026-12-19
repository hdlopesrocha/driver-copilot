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

class NavigationPipelineTest {
    private val origin = GeoPoint(38.70, -9.14)
    private val eastRoute = (0..200).map { GeoMath.destination(origin, 90.0, it * 5.0) }
    private fun pointAt(east: Double, north: Double = 0.0): GeoPoint =
        GeoMath.destination(GeoMath.destination(origin, 90.0, east), 0.0, north)
    private fun fix(
        east: Double, north: Double = 0.0, timestamp: Long = 1_000L, speed: Double? = 10.0,
        bearing: Double = 90.0, accuracy: Double = 4.0,
    ): LocationFix {
        val p = pointAt(east, north)
        return LocationFix(p.latitude, p.longitude, null, speed, bearing, accuracy, timestamp, "test")
    }

    private fun steps() = listOf(
        RouteStep(0, "Siga", "Rua A", null, 100.0, 10.0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, 0.0, 100.0),
        RouteStep(1, "Vire à direita na Rua B", "Rua B", null, 200.0, 20.0, ManeuverType.TURN, ManeuverModifier.RIGHT, 300.0, 500.0),
        RouteStep(2, "Na rotunda, saia na 2.ª saída", "Rua C", null, 100.0, 10.0, ManeuverType.ROUNDABOUT, ManeuverModifier.UNKNOWN, 500.0, 600.0, exitNumber = 2),
        RouteStep(3, "Vire à esquerda na Rua D", "Rua D", null, 150.0, 15.0, ManeuverType.TURN, ManeuverModifier.LEFT, 600.0, 750.0),
        RouteStep(4, "Faça inversão de marcha", "Rua E", null, 50.0, 10.0, ManeuverType.U_TURN, ManeuverModifier.U_TURN, 750.0, 800.0),
        RouteStep(5, "Chegou ao destino", null, null, 0.0, 0.0, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, 1_000.0, 1_000.0),
    )

    @Test
    fun stateMachineAllowsOnlyExplicitTransitionsAndRejectsStaleEvents() {
        val machine = NavigationStateMachine("session-1", 1L, NavigationState.IDLE)
        assertFalse(machine.tryTransition(NavigationState.NAVIGATING, 1_000L, "skip"))
        assertTrue(machine.tryTransition(NavigationState.INITIALIZING, 1_000L, "start"))
        assertTrue(machine.tryTransition(NavigationState.WAITING_FOR_GPS, 1_100L, "wait"))
        assertTrue(machine.tryTransition(NavigationState.NAVIGATING, 1_200L, "fix"))
        assertTrue(machine.tryTransition(NavigationState.OFF_ROUTE, 2_000L, "deviation"))
        assertFalse(machine.tryTransition(NavigationState.ARRIVED, 2_100L, "skip_reroute"))
        assertTrue(machine.tryTransition(NavigationState.REROUTING, 2_200L, "rerouting"))
        // Delayed callback from an older timestamp cannot move the state.
        assertFalse(machine.tryTransition(NavigationState.OFF_ROUTE, 2_100L, "late"))
        // Stale session/generation results cannot move the state.
        assertFalse(machine.tryTransition(NavigationState.RECOVERING, 2_300L, "old-session", sessionId = "other"))
        assertFalse(machine.tryTransition(NavigationState.RECOVERING, 2_300L, "old-gen", routeGeneration = 0L))
        assertTrue(machine.tryTransition(NavigationState.RECOVERING, 2_300L, "new-route"))
        assertTrue(machine.tryTransition(NavigationState.NAVIGATING, 2_400L, "resume"))
        assertTrue(machine.tryTransition(NavigationState.ARRIVED, 3_000L, "arrived"))
        assertFalse(machine.tryTransition(NavigationState.NAVIGATING, 3_100L, "after-arrival"))
        assertTrue(machine.tryTransition(NavigationState.STOPPED, 3_200L, "stop"))
        assertFalse(machine.tryTransition(NavigationState.INITIALIZING, 3_300L, "from-stopped"))
    }

    @Test
    fun sessionRouteAuthorityRejectsObsoleteAndDuplicateRerouteResults() {
        val authority = SessionRouteAuthority()
        val gen1 = authority.beginSession("s1", "route-1")
        assertEquals(1L, gen1)
        val first = authority.beginReroute()!!
        val second = authority.beginReroute()!!
        assertFalse(authority.isCurrent(first))
        assertTrue(authority.isCurrent(second))
        val gen2 = authority.installRoute("route-2")
        assertEquals(2L, gen2)
        assertFalse(authority.isCurrent(second))
        val third = authority.beginReroute()!!
        assertTrue(authority.isCurrent(third))
        authority.endSession()
        assertFalse(authority.isCurrent(third))
        val genNew = authority.beginSession("s2", "route-3")
        assertEquals(3L, genNew)
        assertFalse(authority.isCurrent(third))
        assertEquals("s2", authority.beginReroute()!!.sessionId)
    }

    @Test
    fun maneuverSelectorHandlesTurnsRoundaboutsUturnsAndArrival() {
        val total = 1_000.0
        val s = steps()
        val atStart = ManeuverSelector.select(s, total, 0.0, 16.667, 1L)!!
        assertEquals(1, atStart.stepIndex)
        assertEquals(300.0, atStart.distanceMeters, 1e-9)
        assertEquals(ManeuverLifecycle.UPCOMING, atStart.lifecycle)

        // A maneuver remains selected just before its offset (never skipped one metre early).
        val justBefore = ManeuverSelector.select(s, total, 299.5, 10.0, 1L)!!
        assertEquals(1, justBefore.stepIndex)
        assertEquals(0.5, justBefore.distanceMeters, 1e-9)
        assertEquals(ManeuverLifecycle.EXECUTING, justBefore.lifecycle)
        assertTrue(justBefore.maneuverId.contains("step1"))

        val atTurn = ManeuverSelector.select(s, total, 300.0, 10.0, 1L)!!
        assertEquals(2, atTurn.stepIndex)
        assertEquals(ManeuverType.ROUNDABOUT, atTurn.type)
        assertEquals(2, atTurn.exitNumber)
        assertEquals(200.0, atTurn.distanceMeters, 1e-9)

        val consecutive = ManeuverSelector.select(s, total, 550.0, 10.0, 1L)!!
        assertEquals(3, consecutive.stepIndex)
        assertEquals(50.0, consecutive.distanceMeters, 1e-9)
        val uturn = ManeuverSelector.select(s, total, 650.0, 10.0, 1L)!!
        assertEquals(4, uturn.stepIndex)
        assertEquals(ManeuverType.U_TURN, uturn.type)
        val arrive = ManeuverSelector.select(s, total, 900.0, 10.0, 1L)!!
        assertEquals(5, arrive.stepIndex)
        assertEquals(100.0, arrive.distanceMeters, 1e-9)
        assertEquals(ManeuverLifecycle.APPROACHING, arrive.lifecycle)
        assertNull(ManeuverSelector.select(s, total, 1_000.0, 0.0, 1L))
        // Passed maneuvers are never selected again.
        assertNull(ManeuverSelector.select(s, total, 1_005.0, 0.0, 1L)?.takeIf { it.stepIndex <= 4 })
    }

    @Test
    fun pipelineProducesMonotonicVersionedSnapshotsAndRejectsOldFixes() {
        val events = listOf(
            NavigationRoadEvent("curve-1", "CURVE", 200.0, 250.0, confidence = 0.9),
            NavigationRoadEvent("hazard-1", "HAZARD", 700.0, confidence = 0.8),
        )
        val pipeline = NavigationPipeline("session-1", 1L, "route-1", eastRoute, steps(), events)
        assertEquals(NavigationState.INITIALIZING, pipeline.state)
        var lastVersion = 0L
        var progress = -1.0
        var t = 1_000L
        for (i in 0..10) {
            val snapshot = pipeline.onFix(fix(i * 10.0, timestamp = t, speed = 10.0))
            assertEquals("session-1", snapshot.sessionId)
            assertEquals(1L, snapshot.routeGeneration)
            assertEquals("route-1", snapshot.routeId)
            assertTrue(snapshot.version > lastVersion)
            lastVersion = snapshot.version
            if (i > 0) assertTrue("progress moved backwards", snapshot.distanceAlongRouteMeters >= progress - 0.01)
            progress = snapshot.distanceAlongRouteMeters
            assertNotNull(snapshot.rawPosition)
            assertNotNull(snapshot.filteredPosition)
            assertNotNull(snapshot.matchedPosition)
            assertTrue(snapshot.routeMatchConfidence > 0.4)
            assertTrue(snapshot.gpsConfidence > 0.3)
            assertEquals(snapshot.distanceAlongRouteMeters + snapshot.remainingRouteDistanceMeters, snapshot.routeDistanceMeters, 1e-6)
            assertTrue(snapshot.upcomingEvents.none { it.distanceAheadMeters < 0.0 })
            t += 1_000L
        }
        assertEquals(NavigationState.NAVIGATING, pipeline.state)
        val before = pipeline.currentSnapshot!!
        // Old out-of-order fix is rejected and does not modify progress or versioned state.
        val rejected = pipeline.onFix(fix(500.0, timestamp = t - 5_000L, speed = 10.0))
        assertEquals(GpsRejectionReason.OUT_OF_ORDER_OR_DUPLICATE, rejected.gpsRejectionReason)
        assertEquals(before.distanceAlongRouteMeters, rejected.distanceAlongRouteMeters, 1e-9)
        // Events behind the current progress are no longer exposed.
        val advanced = pipeline.onFix(fix(220.0, timestamp = t + 5_000L, speed = 10.0))
        assertTrue(advanced.distanceAlongRouteMeters > 150.0)
        assertTrue(advanced.upcomingEvents.none { it.id == "curve-1" && it.distanceAheadMeters < 0.0 })
        // A normal continuation still works after the rejected fix.
        val next = pipeline.onFix(fix(230.0, timestamp = t + 6_000L, speed = 10.0))
        assertNull(next.gpsRejectionReason)
        assertEquals(230.0, next.distanceAlongRouteMeters, 8.0)
    }

    private fun forceOffRoutePipeline(originPoint: GeoPoint): NavigationPipeline {
        val geometry = (0..100).map { GeoMath.destination(originPoint, 90.0, it * 5.0) }
        val pipeline = NavigationPipeline("force", 1L, "force-route", geometry, emptyList())
        var t = 1_000L
        pipeline.onFix(LocationFix(originPoint.latitude, originPoint.longitude, null, 10.0, 90.0, 4.0, t, "x"))
        t += 1_000L
        for (i in 0..4) {
            val p = GeoMath.destination(originPoint, 0.0, 40.0 + i * 5.0)
            pipeline.onFix(LocationFix(p.latitude, p.longitude, null, 10.0, 0.0, 4.0, t, "x"))
            t += 1_000L
        }
        pipeline.beginRerouting(t)
        return pipeline
    }

    @Test
    fun parallelRoadOffsetStaysOnRouteButWrongCarriagewayIsDetected() {
        val pipeline = NavigationPipeline("s", 1L, "r", eastRoute, steps())
        var t = 1_000L
        for (i in 0..5) {
            val snap = pipeline.onFix(fix(100.0 + i * 10.0, north = 12.0, timestamp = t, speed = 10.0, bearing = 90.0))
            assertEquals(MatchStatus.ON_ROUTE, pipeline.lastProgress!!.status)
            assertEquals(100.0 + i * 10.0, snap.distanceAlongRouteMeters, 8.0)
            t += 1_000L
        }
        // Wrong carriageway: parallel road driving in the opposite direction to the active route.
        val wrong = NavigationPipeline("s2", 1L, "r2", eastRoute, steps())
        var tw = 1_000L
        var last: NavigationSnapshot? = null
        for (i in 0..4) {
            last = wrong.onFix(fix(150.0 - i * 10.0, north = 12.0, timestamp = tw, speed = 10.0, bearing = 270.0))
            tw += 1_000L
        }
        assertEquals(NavigationState.OFF_ROUTE, last!!.state)
        assertTrue(last!!.distanceAlongRouteMeters <= 155.0)
        assertTrue(last!!.offRouteStreak >= 3)
    }

    @Test
    fun loopAndRepeatedRoadPositionsDoNotJumpProgressBack() {
        // Out-and-back loop: east 300 m, north 40 m, west 300 m, south 40 m (ends near start).
        val points = ArrayList<GeoPoint>()
        points.add(origin)
        var p = origin
        fun addLine(heading: Double, length: Double) {
            var remaining = length
            while (remaining > 0) {
                val d = minOf(10.0, remaining)
                p = GeoMath.destination(p, heading, d)
                points.add(p)
                remaining -= d
            }
        }
        addLine(90.0, 300.0)
        addLine(0.0, 40.0)
        addLine(270.0, 300.0)
        addLine(180.0, 40.0)
        val total = Polyline.lengthMeters(points)
        val s = listOf(
            RouteStep(0, "Siga", null, null, total, 30.0, ManeuverType.DEPART, ManeuverModifier.STRAIGHT, 0.0, total),
            RouteStep(1, "Chegou", null, null, 0.0, 0.0, ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, total, total),
        )
        val pipeline = NavigationPipeline("loop", 1L, "loop-route", points, s)
        var t = 1_000L
        var lastProgress = 0.0
        // Drive the whole loop; where the route passes near earlier coordinates the window must keep progress.
        for (i in 0..70) {
            val along = i * 10.0
            val c = Polyline.pointAt(points, along)
            val heading = Polyline.headingAt(points, along)
            val snapshot = pipeline.onFix(LocationFix(c.latitude, c.longitude, null, 10.0, heading, 4.0, t, "test"))
            assertTrue("progress jumped from $lastProgress to ${snapshot.distanceAlongRouteMeters} at $along",
                snapshot.distanceAlongRouteMeters >= lastProgress - 5.0)
            assertTrue(kotlin.math.abs(snapshot.distanceAlongRouteMeters - along) < 35.0)
            lastProgress = snapshot.distanceAlongRouteMeters
            t += 1_000L
            if (along >= total) break
        }
    }

    @Test
    fun nearbyParallelRoadGeometryPreventsWrongProgressAndConfirmsOffRoute() {
        // Route is the straight east road; alternative is a parallel road 18 m north. Without the
        // alternative geometry an 18 m offset is within the normal on-route tolerance.
        val parallel = (0..100).map { GeoMath.destination(pointAt(it * 5.0), 0.0, 18.0) }
        val alternatives = listOf(RoadAlternative("parallel", parallel))

        // Driving on the active route remains on route even with the parallel geometry present.
        val onRoute = NavigationPipeline("s1", 1L, "r1", eastRoute, steps(), roadAlternatives = alternatives)
        var t = 1_000L
        var onRouteSnap = onRoute.onFix(fix(0.0, timestamp = t))
        t += 1_000L
        repeat(5) { i ->
            onRouteSnap = onRoute.onFix(fix(20.0 + i * 10.0, timestamp = t))
            t += 1_000L
        }
        assertEquals(NavigationState.NAVIGATING, onRouteSnap.state)
        assertEquals(MatchStatus.ON_ROUTE, onRoute.lastProgress!!.status)
        assertNull(onRouteSnap.competingRoadId)
        assertTrue(onRouteSnap.distanceAlongRouteMeters > 50.0)

        // Driving on the parallel road is progressively detected and progress is not advanced.
        val off = NavigationPipeline("s2", 1L, "r2", eastRoute, steps(), roadAlternatives = alternatives)
        var to = 1_000L
        val startSnap = off.onFix(fix(0.0, north = 18.0, timestamp = to))
        assertEquals(MatchStatus.DEGRADED, off.lastProgress!!.status)
        assertEquals("parallel", startSnap.competingRoadId)
        val frozen = startSnap.distanceAlongRouteMeters
        to += 1_000L
        var snap = startSnap
        for (i in 1..3) {
            snap = off.onFix(fix(i * 10.0, north = 18.0, timestamp = to))
            to += 1_000L
        }
        assertEquals(NavigationState.OFF_ROUTE, snap.state)
        assertEquals(frozen, snap.distanceAlongRouteMeters, 0.5)
        assertEquals("parallel", snap.competingRoadId)
    }

    @Test
    fun legitimateReverseMovementCanReduceProgress() {
        val pipeline = NavigationPipeline("rev", 1L, "r", eastRoute, steps())
        var t = 1_000L
        pipeline.onFix(fix(200.0, timestamp = t, speed = 10.0, bearing = 90.0))
        t += 1_000L
        val s1 = pipeline.onFix(fix(190.0, timestamp = t, speed = 10.0, bearing = 270.0))
        t += 1_000L
        val s2 = pipeline.onFix(fix(180.0, timestamp = t, speed = 10.0, bearing = 270.0))
        assertTrue(s2.distanceAlongRouteMeters < 200.0)
        assertTrue(s1.distanceAlongRouteMeters <= 200.0)
        assertEquals(190.0, s1.distanceAlongRouteMeters, 12.0)
        assertEquals(180.0, s2.distanceAlongRouteMeters, 12.0)
    }

    @Test
    fun offRouteReroutingStateCannotRegressAndRecoversControlled() {
        val pipeline = NavigationPipeline("s", 1L, "r", eastRoute, steps())
        var t = 1_000L
        pipeline.onFix(fix(200.0, timestamp = t, speed = 10.0))
        t += 1_000L
        var off: NavigationSnapshot? = null
        for (i in 0..2) {
            off = pipeline.onFix(fix(210.0 + i * 10.0, north = 90.0, timestamp = t, speed = 10.0))
            t += 1_000L
        }
        assertEquals(NavigationState.OFF_ROUTE, off!!.state)
        assertEquals(210.0, off!!.distanceAlongRouteMeters, 25.0)
        val frozen = off!!.distanceAlongRouteMeters
        val rerouting = pipeline.beginRerouting(t)
        assertEquals(NavigationState.REROUTING, rerouting.state)
        t += 1_000L
        // Periodic fixes while rerouting must not revert the transaction to OFF_ROUTE.
        val stillOff = pipeline.onFix(fix(260.0, north = 90.0, timestamp = t, speed = 10.0))
        assertEquals(NavigationState.REROUTING, stillOff.state)
        assertEquals(frozen, stillOff.distanceAlongRouteMeters, 0.01)
        val recovering = pipeline.recoverToRoute(t + 500L)
        assertEquals(NavigationState.RECOVERING, recovering.state)
        t += 2_000L
        // Return to the route.
        var snap = recovering
        for (i in 0..4) {
            snap = pipeline.onFix(fix(frozen + i * 10.0, timestamp = t, speed = 10.0))
            t += 1_000L
        }
        assertEquals(NavigationState.NAVIGATING, snap.state)
        val force = forceOffRoutePipeline(origin)
        assertEquals(NavigationState.REROUTING, force.state)
        val failed = force.failRerouting(t + 10_000L)
        assertEquals(NavigationState.OFF_ROUTE, failed.state)
    }

    @Test
    fun maneuverLifecycleTrackerCoversCompletedPassedSupersededAndCancelled() {
        val s = steps()
        val total = 1_000.0
        val tracker = ManeuverLifecycleTracker(s, total, routeGeneration = 1L)
        val initial = tracker.update(0.0, 30.0)
        val initialById = initial.associateBy { it.stepIndex }
        assertEquals(ManeuverLifecycle.APPROACHING, initialById.getValue(1).lifecycle)
        assertEquals(ManeuverLifecycle.UPCOMING, initialById.getValue(2).lifecycle)

        val approaching = tracker.update(295.0, 10.0).associateBy { it.stepIndex }
        assertEquals(ManeuverLifecycle.IMMINENT, approaching.getValue(1).lifecycle)
        val passed = tracker.update(320.0, 10.0).associateBy { it.stepIndex }
        assertEquals(ManeuverLifecycle.COMPLETED, passed.getValue(1).lifecycle)
        assertEquals(ManeuverLifecycle.APPROACHING, passed.getValue(2).lifecycle)

        // Skipping ahead past multiple maneuvers marks never-selected ones PASSED.
        val skipped = tracker.update(900.0, 10.0).associateBy { it.stepIndex }
        assertEquals(ManeuverLifecycle.PASSED, skipped.getValue(3).lifecycle)
        assertEquals(ManeuverLifecycle.PASSED, skipped.getValue(4).lifecycle)
        assertEquals(ManeuverLifecycle.APPROACHING, skipped.getValue(5).lifecycle)

        val supersededTracker = ManeuverLifecycleTracker(s, total, routeGeneration = 1L)
        supersededTracker.update(100.0, 10.0)
        val superseded = supersededTracker.invalidate(ManeuverInvalidation.ROUTE_REPLACED).associateBy { it.stepIndex }
        assertEquals(ManeuverLifecycle.SUPERSEDED, superseded.getValue(1).lifecycle)
        val cancelledTracker = ManeuverLifecycleTracker(s, total, routeGeneration = 1L)
        cancelledTracker.update(100.0, 10.0)
        val cancelled = cancelledTracker.invalidate(ManeuverInvalidation.NAVIGATION_CANCELLED).associateBy { it.stepIndex }
        assertEquals(ManeuverLifecycle.CANCELLED, cancelled.getValue(1).lifecycle)
    }

    @Test
    fun gpsLossDegradesAndRecoversProgressively() {
        val pipeline = NavigationPipeline("s", 1L, "r", eastRoute, steps())
        var t = 1_000L
        var snap = pipeline.onFix(fix(100.0, timestamp = t, speed = 10.0))
        t += 1_000L
        snap = pipeline.onFix(fix(110.0, timestamp = t, speed = 10.0))
        val beforeConfidence = snap.gpsConfidence
        val lost = pipeline.onGpsLost(t + 5_000L)
        assertEquals(NavigationState.GPS_DEGRADED, lost.state)
        assertTrue(lost.deadReckoned)
        assertTrue(lost.distanceAlongRouteMeters > 110.0)
        assertTrue(lost.gpsConfidence < beforeConfidence)
        t += 6_000L
        var recovered = lost
        for (i in 0..8) {
            recovered = pipeline.onFix(fix(160.0 + i * 10.0, timestamp = t, speed = 10.0))
            t += 1_000L
        }
        assertEquals(NavigationState.NAVIGATING, recovered.state)
        assertTrue(recovered.gpsConfidence > lost.gpsConfidence)
    }
}
