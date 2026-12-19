package com.roadcopilot.copilot

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.curve.CurveDirection
import com.roadcopilot.curve.CurveProvenance
import com.roadcopilot.curve.CurveSegment
import com.roadcopilot.curve.CurveShape
import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.navigation.NavigationState
import com.roadcopilot.profile.BuiltInProfiles
import com.roadcopilot.profile.DrivingProfileEngine
import com.roadcopilot.road.DataQuality
import com.roadcopilot.road.RouteAnalysis
import com.roadcopilot.road.RouteCurve
import com.roadcopilot.road.RouteManeuver
import com.roadcopilot.routing.ManeuverModifier
import com.roadcopilot.routing.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnnouncementSchedulerTest {
    private val origin = GeoPoint(38.70, -9.14)
    private fun pointAt(m: Double) = GeoMath.destination(origin, 90.0, m)

    private fun analysis(
        curves: List<RouteCurve> = emptyList(),
        maneuvers: List<RouteManeuver> = emptyList(),
    ) = RouteAnalysis(
        routeId = "route", analysisVersion = 1, geometry = listOf(pointAt(0.0), pointAt(500.0), pointAt(1000.0)),
        distanceMeters = 1000.0, curves = curves, sequences = emptyList(), hazards = emptyList(), maneuvers = maneuvers,
        roadSegments = emptyList(), elevationProfile = null, elevationAnalysis = null,
        dataQuality = DataQuality(false, 0.0, 0.0, false),
    )

    private fun curve(id: String, start: Double, end: Double) = RouteCurve(
        CurveSegment(
            id = id, roadId = "r", start = pointAt(start), end = pointAt(end), entry = pointAt(start), exit = pointAt(end),
            direction = CurveDirection.RIGHT, category = CurveCategory.SHARP, baseCategory = CurveCategory.SHARP,
            shape = CurveShape.CONSTANT_RADIUS, lengthMeters = end - start, minRadiusMeters = 60.0, avgRadiusMeters = 60.0,
            maxCurvature = 1.0 / 60.0, totalHeadingChangeDeg = 60.0, confidence = 0.9,
            provenance = CurveProvenance.OSM_ROUTE_GEOMETRY, startOffsetMeters = start, endOffsetMeters = end,
        ),
    )

    private fun request(
        id: Long, category: AnnouncementCategory, priority: AnnouncementPriority, stage: AnnouncementStage,
        target: Double?, generation: Long = 1L, session: String = "s1", expires: Long = Long.MAX_VALUE,
        requiredConfidence: Double = 0.0, routeBound: Boolean = category != AnnouncementCategory.VEHICLE_WARNING,
        text: String = "msg $id",
    ) = SpeechRequest(
        id = id, routeGeneration = generation, category = category, priority = priority, stage = stage,
        targetType = when (category) {
            AnnouncementCategory.NAVIGATION -> SpeechTargetType.MANEUVER
            AnnouncementCategory.CURVE -> SpeechTargetType.CURVE
            AnnouncementCategory.HAZARD, AnnouncementCategory.ELEVATION -> SpeechTargetType.HAZARD
            else -> SpeechTargetType.INFO
        },
        targetId = id.toString(), text = text, language = "pt-PT", speechRate = 1f, voiceName = null,
        createdAtMillis = 1_000L, targetStartOffsetMeters = target, sessionId = session,
        expiresAtMillis = expires, requiredConfidence = requiredConfidence, routeBound = routeBound,
    )

    private fun context(
        progress: Double = 100.0,
        speed: Double = 16.667,
        state: NavigationState = NavigationState.NAVIGATING,
        now: Long = 2_000L,
        routeConfidence: Double = 0.9,
        gpsConfidence: Double = 0.9,
        generation: Long = 1L,
        session: String = "s1",
    ) = SpeechValidationContext(
        nowMillis = now, progressMeters = progress, speedMps = speed,
        sessionId = session, routeGeneration = generation, navigationState = state,
        routeMatchConfidence = routeConfidence, gpsConfidence = gpsConfidence,
    )

    @Test
    fun validatorChecksIdentityExpirationProgressConfidenceAndState() {
        val base = request(1, AnnouncementCategory.NAVIGATION, AnnouncementPriority.NAVIGATION_MANEUVER, AnnouncementStage.MANEUVER_ADVANCE, 300.0)
        assertTrue(SpeechRequestValidator.validate(base, context()).valid)
        assertEquals("SESSION_MISMATCH", SpeechRequestValidator.validate(base, context(session = "s2")).reason)
        assertEquals("ROUTE_GENERATION_MISMATCH", SpeechRequestValidator.validate(base, context(generation = 2)).reason)
        assertEquals("EXPIRED", SpeechRequestValidator.validate(base.copy(expiresAtMillis = 1_500L), context(now = 2_000L)).reason)
        assertEquals("TARGET_ALREADY_PASSED", SpeechRequestValidator.validate(base, context(progress = 330.0)).reason)
        assertEquals("NAVIGATION_STATE_INVALID", SpeechRequestValidator.validate(base, context(state = NavigationState.OFF_ROUTE)).reason)
        assertEquals("NAVIGATION_STATE_INVALID", SpeechRequestValidator.validate(base, context(state = NavigationState.REROUTING)).reason)
        assertEquals(
            "LOW_CONFIDENCE",
            SpeechRequestValidator.validate(
                base,
                context(state = NavigationState.GPS_DEGRADED, routeConfidence = 0.25, gpsConfidence = 0.2),
            ).reason,
        )
        // Point hazards behind the vehicle are stale; interval hazards remain valid inside the section.
        val pointHazard = request(2, AnnouncementCategory.HAZARD, AnnouncementPriority.IMMEDIATE_ROAD_HAZARD, AnnouncementStage.HAZARD, 200.0)
        assertFalse(SpeechRequestValidator.validate(pointHazard, context(progress = 210.0)).valid)
        val interval = pointHazard.copy(targetEndOffsetMeters = 320.0)
        assertTrue(SpeechRequestValidator.validate(interval, context(progress = 250.0)).valid)
        assertFalse(SpeechRequestValidator.validate(interval, context(progress = 340.0)).valid)
        // Critical vehicle safety is not route-bound and survives off-route/generation checks.
        val critical = request(
            3, AnnouncementCategory.VEHICLE_WARNING, AnnouncementPriority.CRITICAL_VEHICLE_SAFETY,
            AnnouncementStage.INFO, null, routeBound = false,
        )
        assertTrue(SpeechRequestValidator.validate(critical, context(state = NavigationState.OFF_ROUTE, generation = 5)).valid)
    }

    @Test
    fun schedulerSelectsImminentMandatoryManeuverBeforeHigherCategoryCurveAndCriticalFirst() {
        val queue = AnnouncementQueue()
        val ctx = context(progress = 100.0, speed = 16.667)
        val sharpCurve = request(1, AnnouncementCategory.CURVE, AnnouncementPriority.UPCOMING_SHARP_CURVE, AnnouncementStage.EARLY, 350.0)
        val maneuverNow = request(2, AnnouncementCategory.NAVIGATION, AnnouncementPriority.NAVIGATION_MANEUVER, AnnouncementStage.MANEUVER_NOW, 125.0)
        val critical = request(3, AnnouncementCategory.VEHICLE_WARNING, AnnouncementPriority.CRITICAL_VEHICLE_SAFETY, AnnouncementStage.INFO, null, routeBound = false)
        assertTrue(queue.enqueue(sharpCurve))
        assertTrue(queue.enqueue(maneuverNow))
        val scheduler = AnnouncementScheduler()
        // Without critical: mandatory imminent maneuver wins over the nominally higher-priority curve.
        val selected = scheduler.selectNext(queue, ctx)
        assertEquals(2L, selected.request!!.id)
        assertEquals("SELECTED_MANDATORY_IMMINENT_MANEUVER", selected.reason)
        assertEquals(1, queue.size())
        // Critical safety always first.
        assertTrue(queue.enqueue(critical))
        val criticalSelection = scheduler.selectNext(queue, ctx)
        assertEquals(3L, criticalSelection.request!!.id)
        assertEquals("SELECTED_CRITICAL_SAFETY", criticalSelection.reason)
        // Remaining curve selected after.
        assertEquals(1L, scheduler.selectNext(queue, ctx).request!!.id)
        assertNull(scheduler.selectNext(queue, ctx).request)
    }

    @Test
    fun schedulerPrunesInvalidEntriesAndInvalidatesObsoleteGuidance() {
        val queue = AnnouncementQueue()
        val scheduler = AnnouncementScheduler()
        val valid = request(1, AnnouncementCategory.CURVE, AnnouncementPriority.UPCOMING_SHARP_CURVE, AnnouncementStage.APPROACH, 400.0)
        val expired = request(2, AnnouncementCategory.CURVE, AnnouncementPriority.UPCOMING_SHARP_CURVE, AnnouncementStage.APPROACH, 400.0, expires = 1_500L)
        val oldGen = request(3, AnnouncementCategory.NAVIGATION, AnnouncementPriority.NAVIGATION_MANEUVER, AnnouncementStage.MANEUVER_ADVANCE, 400.0, generation = 0L)
        val passed = request(4, AnnouncementCategory.NAVIGATION, AnnouncementPriority.NAVIGATION_MANEUVER, AnnouncementStage.MANEUVER_ADVANCE, 60.0)
        listOf(valid, expired, oldGen, passed).forEach { assertTrue(queue.enqueue(it)) }
        val selection = scheduler.selectNext(queue, context(progress = 100.0, now = 2_000L))
        assertEquals(1L, selection.request!!.id)
        assertEquals(setOf(2L, 3L, 4L), selection.pruned.map { it.id }.toSet())
        assertEquals(0, queue.size())
    }

    @Test
    fun controlledInterruptionOnlyLetsGenuinelyUrgentMessagesPreemptOptionalSpeech() {
        val scheduler = AnnouncementScheduler()
        val ctx = context(progress = 100.0, speed = 16.667)
        val activeCurve = request(1, AnnouncementCategory.CURVE, AnnouncementPriority.UPCOMING_SHARP_CURVE, AnnouncementStage.EARLY, 350.0)
        val activeManeuver = request(2, AnnouncementCategory.NAVIGATION, AnnouncementPriority.NAVIGATION_MANEUVER, AnnouncementStage.MANEUVER_ADVANCE, 250.0)
        val imminentManeuver = request(3, AnnouncementCategory.NAVIGATION, AnnouncementPriority.NAVIGATION_MANEUVER, AnnouncementStage.MANEUVER_NOW, 120.0)
        val optionalCurve = request(4, AnnouncementCategory.CURVE, AnnouncementPriority.MODERATE_CURVE, AnnouncementStage.APPROACH, 450.0)
        val critical = request(5, AnnouncementCategory.VEHICLE_WARNING, AnnouncementPriority.CRITICAL_VEHICLE_SAFETY, AnnouncementStage.INFO, null, routeBound = false)
        assertTrue(scheduler.shouldInterrupt(activeCurve, imminentManeuver, ctx).interrupt)
        assertTrue(scheduler.shouldInterrupt(activeManeuver, optionalCurve, ctx).interrupt.not())
        assertEquals("OPTIONAL_CANNOT_INTERRUPT", scheduler.shouldInterrupt(activeManeuver, optionalCurve, ctx).reason)
        assertTrue(scheduler.shouldInterrupt(activeCurve, optionalCurve, ctx).interrupt.not())
        assertTrue(scheduler.shouldInterrupt(activeCurve, critical, ctx).interrupt)
        assertTrue(scheduler.shouldInterrupt(activeManeuver, critical, ctx).interrupt)
        assertTrue(scheduler.shouldInterrupt(critical, imminentManeuver, ctx).interrupt.not())
    }

    @Test
    fun engineUsesAuthoritativeNextManeuverAndRejectsPassedOrStaleState() {
        val maneuvers = listOf(
            RouteManeuver(0, "Siga", ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Rua A", 100.0, 0.0, 100.0),
            RouteManeuver(1, "Vire à direita", ManeuverType.TURN, ManeuverModifier.RIGHT, "Rua B", 200.0, 300.0, 500.0),
            RouteManeuver(2, "Vire à esquerda", ManeuverType.TURN, ManeuverModifier.LEFT, "Rua C", 200.0, 600.0, 800.0),
            RouteManeuver(3, "Chegou", ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, null, 0.0, 1000.0, 1000.0),
        )
        val engine = CopilotEngine(DrivingProfileEngine(BuiltInProfiles.normal()).resolveCopilotPolicy())
        engine.onRoute(analysis(maneuvers = maneuvers), newGeneration = 1L, newSessionId = "session-A")
        // First maneuver step 1 is already passed: only authoritative step 2 can be announced.
        val state = CopilotVehicleState(
            timestampMillis = 1_000L, progressMeters = 560.0, speedMps = 15.0, isMoving = true,
            sessionId = "session-A", routeGeneration = 1L, navigationState = NavigationState.NAVIGATING,
            routeMatchConfidence = 0.9, gpsConfidence = 0.9,
            nextManeuverStepIndex = 2, nextManeuverDistanceMeters = 20.0,
            nextManeuverLifecycle = com.roadcopilot.navigation.ManeuverLifecycle.IMMINENT,
        )
        val scheduled = engine.onVehicleState(state)
        assertEquals(1, scheduled.size)
        assertEquals("2", scheduled[0].targetId)
        assertEquals(AnnouncementStage.MANEUVER_NOW, scheduled[0].stage)
        assertEquals(20.0, scheduled[0].scheduledDistanceMeters!!, 1e-9)
        // Stale session and stale generation states are ignored completely.
        assertTrue(engine.onVehicleState(state.copy(sessionId = "old-session", timestampMillis = 2_000L)).isEmpty())
        assertTrue(engine.onVehicleState(state.copy(routeGeneration = 0L, timestampMillis = 2_000L)).isEmpty())
        // A newer generation replaces old guidance; an older generation result is rejected.
        val cancelled = engine.onRoute(analysis(maneuvers = maneuvers), newGeneration = 2L, newSessionId = "session-A")
        assertTrue(cancelled.isEmpty() || cancelled.all { it.routeGeneration == 1L })
        assertTrue(engine.onRoute(analysis(maneuvers = maneuvers), newGeneration = 1L, newSessionId = "session-A").isEmpty())
    }

    @Test
    fun engineInvalidatesQueuedGuidanceOffRouteAndDeduplicatesExternalAnnouncements() {
        val c = curve("c1", 300.0, 360.0)
        val engine = CopilotEngine(DrivingProfileEngine(BuiltInProfiles.normal()).resolveCopilotPolicy())
        engine.onRoute(analysis(curves = listOf(c)), 1L, "session-B")
        val base = CopilotVehicleState(
            timestampMillis = 1_000L, progressMeters = 50.0, speedMps = 16.667, isMoving = true,
            sessionId = "session-B", routeGeneration = 1L, navigationState = NavigationState.NAVIGATING,
        )
        val awaiting = engine.onVehicleState(base)
        assertTrue(awaiting.isNotEmpty())
        val cancelled = engine.onNavigationStateChanged("session-B", 1L, NavigationState.REROUTING, 1_500L, 50.0)
        assertTrue(cancelled.isNotEmpty())
        assertEquals(0, engine.queue.size())
        // Off-route/invalid state is silent.
        assertTrue(
            engine.onVehicleState(
                base.copy(timestampMillis = 2_000L, navigationState = NavigationState.OFF_ROUTE, routeValid = false),
            ).isEmpty(),
        )
        // External duplicates are rejected even after the first request was consumed from the queue.
        engine.onVehicleState(base.copy(timestampMillis = 2_500L))
        val ext = engine.enqueueExternal(
            AnnouncementCategory.VEHICLE_WARNING, AnnouncementPriority.CRITICAL_VEHICLE_SAFETY,
            "Temperatura elevada.", "Engine hot.", "health:coolant", 3_000L,
        )
        assertNotNull(ext)
        engine.queue.next()
        assertNull(
            engine.enqueueExternal(
                AnnouncementCategory.VEHICLE_WARNING, AnnouncementPriority.CRITICAL_VEHICLE_SAFETY,
                "Temperatura elevada.", "Engine hot.", "health:coolant", 3_500L,
            ),
        )
        // A meaningful text/severity change is allowed.
        assertNotNull(
            engine.enqueueExternal(
                AnnouncementCategory.VEHICLE_WARNING, AnnouncementPriority.CRITICAL_VEHICLE_SAFETY,
                "Temperatura do motor muito elevada.", "Engine temperature very high.", "health:coolant", 4_000L,
            ),
        )
    }

    @Test
    fun navigationRestartWithOldSessionInvalidatesOldPendingJobsAndState() {
        val engine = CopilotEngine(DrivingProfileEngine(BuiltInProfiles.normal()).resolveCopilotPolicy())
        engine.onRoute(analysis(curves = listOf(curve("c1", 300.0, 360.0))), 1L, "session-old")
        val oldState = CopilotVehicleState(
            timestampMillis = 1_000L, progressMeters = 50.0, speedMps = 16.667, isMoving = true,
            sessionId = "session-old", routeGeneration = 1L, navigationState = NavigationState.NAVIGATING,
        )
        assertTrue(engine.onVehicleState(oldState).isNotEmpty())
        // Restart creates a new session; old queued guidance is cancelled and old callbacks ignored.
        val cancelled = engine.onRoute(analysis(curves = listOf(curve("c2", 400.0, 460.0))), 3L, "session-new")
        assertTrue(cancelled.isNotEmpty())
        assertTrue(engine.queue.pendingForTest().none { it.sessionId == "session-old" })
        assertTrue(engine.onVehicleState(oldState.copy(timestampMillis = 2_000L)).isEmpty())
        assertTrue(
            engine.onVehicleState(oldState.copy(sessionId = "session-new", routeGeneration = 2L, timestampMillis = 2_000L)).isEmpty(),
        )
        val fresh = engine.onVehicleState(
            oldState.copy(sessionId = "session-new", routeGeneration = 3L, timestampMillis = 2_000L, progressMeters = 250.0),
        )
        assertTrue(fresh.isNotEmpty())
        assertTrue(fresh.all { it.sessionId == "session-new" && it.routeGeneration == 3L })
    }

    @Test
    fun interruptedMessageIsReconsideredNotBlindlyRetried() {
        val engine = CopilotEngine(DrivingProfileEngine(BuiltInProfiles.normal()).resolveCopilotPolicy())
        engine.onRoute(analysis(curves = listOf(curve("c1", 300.0, 360.0))), 1L, "s1")
        val curveReq = request(1, AnnouncementCategory.CURVE, AnnouncementPriority.UPCOMING_SHARP_CURVE, AnnouncementStage.APPROACH, 300.0)
        // Already passed/expired -> dropped.
        assertFalse(engine.reconsiderInterrupted(curveReq, context(progress = 340.0)))
        // Still ahead and valid -> requeued once; duplicate requeue rejected.
        assertTrue(engine.reconsiderInterrupted(curveReq, context(progress = 100.0, now = 1_500L)))
        assertFalse(engine.reconsiderInterrupted(curveReq, context(progress = 100.0, now = 1_500L)))
        assertEquals(1, engine.queue.size())
    }
}
