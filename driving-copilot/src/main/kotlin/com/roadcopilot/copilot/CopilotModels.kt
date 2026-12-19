package com.roadcopilot.copilot

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.curve.CurveDirection
import com.roadcopilot.hazard.HazardType
import com.roadcopilot.navigation.ManeuverLifecycle
import com.roadcopilot.navigation.NavigationState

enum class AnnouncementCategory { NAVIGATION, CURVE, HAZARD, ELEVATION, VEHICLE_WARNING, FUEL_WARNING, DIAGNOSTIC, TRIP_INFO, GEAR_ADVICE }

/** Seven priority levels; lower rank speaks first. Informational telemetry never pre-empts road warnings. */
enum class AnnouncementPriority(val rank: Int) {
    CRITICAL_VEHICLE_SAFETY(0),
    IMMEDIATE_ROAD_HAZARD(1),
    UPCOMING_SHARP_CURVE(2),
    NAVIGATION_MANEUVER(3),
    MODERATE_CURVE(4),
    SLIGHT_CURVE(5),
    INFO_VEHICLE_UPDATE(6),
}

enum class AnnouncementStage {
    EARLY, INTERMEDIATE, IMMEDIATE, APPROACH, COMPLETION, SEQUENCE_SUMMARY, CATCH_UP,
    HAZARD, HAZARD_REPEAT, MANEUVER_ADVANCE, MANEUVER_NOW, GEAR, INFO,
}

enum class SpeechTargetType { CURVE, HAZARD, MANEUVER, SEQUENCE, GEAR, INFO }

/** One utterance produced by the scheduler. `mustBeSpoken` requests are never dropped from the queue. */
data class SpeechRequest(
    val id: Long,
    val routeGeneration: Long,
    val category: AnnouncementCategory,
    val priority: AnnouncementPriority,
    val stage: AnnouncementStage,
    val targetType: SpeechTargetType,
    val targetId: String?,
    val text: String,
    val language: String,
    val speechRate: Float,
    val voiceName: String?,
    val createdAtMillis: Long,
    val targetStartOffsetMeters: Double? = null,
    val scheduledDistanceMeters: Double? = null,
    val mustBeSpoken: Boolean = false,
    val curveId: String? = null,
    val hazardId: String? = null,
    /** Navigation session identity; empty only for legacy/unit-test requests. */
    val sessionId: String = "",
    /** Absolute expiration (epoch/simulation millis). Validated again immediately before playback. */
    val expiresAtMillis: Long = Long.MAX_VALUE,
    /** Minimum authoritative route matching confidence required to speak this request. */
    val requiredConfidence: Double = 0.0,
    /** Optional end of the target section (interval hazards). */
    val targetEndOffsetMeters: Double? = null,
    /** Optional matched route segment near the target (for validation/diagnostics). */
    val targetSegmentIndex: Int? = null,
    /** True when the message depends on the active route and must be invalidated off-route. */
    val routeBound: Boolean = true,
) {
    val dedupeKey: String
        get() = "${if (sessionId.isNotEmpty()) "$sessionId:" else ""}$routeGeneration:$targetType:${targetId ?: "-"}:$stage"

    /** True when the vehicle has already passed this target far enough that speaking it is stale. */
    fun isStaleAt(progressMeters: Double): Boolean {
        val target = targetStartOffsetMeters ?: return false
        return when (category) {
            AnnouncementCategory.CURVE, AnnouncementCategory.NAVIGATION -> progressMeters > target + 25.0
            AnnouncementCategory.HAZARD, AnnouncementCategory.ELEVATION -> {
                val end = targetEndOffsetMeters ?: target
                // Point hazards are stale once behind; interval hazards remain valid inside their section.
                progressMeters > if (targetEndOffsetMeters != null) end + 5.0 else target + 5.0
            }
            else -> false
        }
    }

    /** True when this request has expired in wall/simulation time. */
    fun isExpiredAt(nowMillis: Long): Boolean = expiresAtMillis != Long.MAX_VALUE && nowMillis > expiresAtMillis
}

/** Priority queue with de-duplication, obsolete-item pruning and route-generation cancellation. */
class AnnouncementQueue {
    private val items = ArrayList<SpeechRequest>()
    private val keys = HashSet<String>()

    private val comparator: Comparator<SpeechRequest> = compareBy<SpeechRequest>(
        { it.priority.rank },
        { it.targetStartOffsetMeters ?: Double.MAX_VALUE },
        { it.id },
    )

    @Synchronized
    fun enqueue(request: SpeechRequest): Boolean {
        if (!keys.add(request.dedupeKey)) return false
        items.add(request)
        return true
    }

    @Synchronized
    fun next(): SpeechRequest? {
        if (items.isEmpty()) return null
        val best = items.minWithOrNull(comparator) ?: return null
        items.remove(best)
        keys.remove(best.dedupeKey)
        return best
    }

    @Synchronized
    fun peek(): SpeechRequest? = items.minWithOrNull(comparator)

    @Synchronized
    fun remove(id: Long): Boolean {
        val found = items.firstOrNull { it.id == id } ?: return false
        items.remove(found)
        keys.remove(found.dedupeKey)
        return true
    }

    /** Removes every pending item that does not belong to [generation] (obsolete after recalculation). */
    @Synchronized
    fun removeOtherGenerations(generation: Long): List<SpeechRequest> {
        val removed = items.filter { it.routeGeneration != generation }
        if (removed.isNotEmpty()) {
            items.removeAll(removed.toSet())
            removed.forEach { keys.remove(it.dedupeKey) }
        }
        return removed
    }

    /**
     * Drops queued announcements whose target is already behind the vehicle. Non-essential items
     * expire 20 m after their target; curve announcements are kept a little longer (25 m past the
     * curve entry) so a curve that is just starting can still be spoken, but are dropped once the
     * vehicle has clearly passed it instead of replaying stale TTS later.
     */
    @Synchronized
    fun dropObsolete(progressMeters: Double): List<SpeechRequest> {
        val removed = items.filter { req ->
            val target = req.targetStartOffsetMeters ?: return@filter false
            if (req.mustBeSpoken && req.category == AnnouncementCategory.CURVE) {
                target < progressMeters - 25.0
            } else {
                !req.mustBeSpoken && target < progressMeters - 20.0
            }
        }
        if (removed.isNotEmpty()) {
            items.removeAll(removed.toSet())
            removed.forEach { keys.remove(it.dedupeKey) }
        }
        return removed
    }

    @Synchronized
    fun clear() {
        items.clear(); keys.clear()
    }

    @Synchronized
    fun size(): Int = items.size

    @Synchronized
    fun hasKey(key: String): Boolean = key in keys

    @Synchronized
    fun pendingForTest(): List<SpeechRequest> = items.sortedWith(comparator)

    /** Removes entries matching [predicate], returning them so callers can log the cancellation. */
    @Synchronized
    fun removeIf(predicate: (SpeechRequest) -> Boolean): List<SpeechRequest> {
        val removed = items.filter(predicate)
        if (removed.isNotEmpty()) {
            items.removeAll(removed.toSet())
            removed.forEach { keys.remove(it.dedupeKey) }
        }
        return removed
    }
}

/** Speed at which spoken guidance is allowed to start (about 3 km/h). */
const val COPILOT_MOVING_SPEED_MPS = 3.0 / 3.6

/** Speed below which the vehicle is considered stopped for guidance gating (about 1 km/h). */
const val COPILOT_STOPPED_SPEED_MPS = 1.0 / 3.6

data class CopilotVehicleState(
    val timestampMillis: Long,
    val progressMeters: Double,
    /** Vehicle speed in m/s used for lead-distance calculation. */
    val speedMps: Double,
    val speedSourceLabel: String? = null,
    val gpsAccuracyMeters: Double? = null,
    val insideCurveId: String? = null,
    /** Whether the vehicle is actually in motion; route guidance is never scheduled while stopped. */
    val isMoving: Boolean = speedMps.isFinite() && speedMps >= COPILOT_MOVING_SPEED_MPS,
    /** Authoritative navigation snapshot context; null fields preserve legacy/test behavior. */
    val sessionId: String? = null,
    val routeGeneration: Long? = null,
    val navigationState: NavigationState? = null,
    val gpsConfidence: Double = 1.0,
    val routeMatchConfidence: Double = 1.0,
    val snapshotVersion: Long = 0L,
    /** Authoritative next maneuver; when provided the engine does not rescan the route analysis. */
    val nextManeuverStepIndex: Int? = null,
    val nextManeuverDistanceMeters: Double? = null,
    val nextManeuverLifecycle: ManeuverLifecycle? = null,
    /** False when the active route must not produce guidance (e.g. off-route/rerouting). */
    val routeValid: Boolean = true,
)

/**
 * True for spoken content tied to the active route (maneuvers, curves, road hazards/elevation) and
 * for critical vehicle-safety alerts. Gear advice, informational, fuel and diagnostic chatter is
 * deliberately excluded so the voice stays focused on the trajectory.
 */
fun SpeechRequest.isRouteGuidanceSpeech(): Boolean = when (category) {
    AnnouncementCategory.NAVIGATION, AnnouncementCategory.CURVE,
    AnnouncementCategory.HAZARD, AnnouncementCategory.ELEVATION -> true
    AnnouncementCategory.VEHICLE_WARNING -> priority == AnnouncementPriority.CRITICAL_VEHICLE_SAFETY
    else -> false
}

data class NextCurveUi(
    val curveId: String,
    val category: CurveCategory,
    val direction: CurveDirection,
    val distanceToEntryMeters: Double,
    val minRadiusMeters: Double,
    val insideCurve: Boolean,
)

data class NextHazardUi(
    val hazardId: String,
    val type: HazardType,
    val distanceMeters: Double,
    val severity: String,
    val explicitlyMapped: Boolean,
)

data class NextManeuverUi(
    val stepIndex: Int,
    val instruction: String,
    val distanceMeters: Double,
)

data class CopilotSnapshot(
    val timestampMillis: Long,
    val routeGeneration: Long,
    val progressMeters: Double,
    val nextCurve: NextCurveUi? = null,
    val nextHazard: NextHazardUi? = null,
    val nextManeuver: NextManeuverUi? = null,
    val lastAnnouncementText: String? = null,
    val pendingCount: Int = 0,
    val spokenCurveIds: Set<String> = emptySet(),
    val curvesAheadCount: Int = 0,
    val hasActiveRoute: Boolean = false,
    val sessionId: String = "",
    val navigationState: NavigationState? = null,
    val snapshotVersion: Long = 0L,
    val gpsConfidence: Double = 1.0,
    val routeMatchConfidence: Double = 1.0,
    val nextManeuverLifecycle: ManeuverLifecycle? = null,
    val lastDecisionReason: String? = null,
)

data class AnnouncementRecord(
    val request: SpeechRequest,
    val progressMetersAtScheduling: Double,
    val delivered: Boolean = false,
)

/** Event-level decision record used by deterministic simulation and diagnostics. */
data class DecisionRecord(
    val timestampMillis: Long,
    val sessionId: String,
    val routeGeneration: Long,
    val progressMeters: Double,
    val navigationState: NavigationState?,
    val action: String,
    val reason: String,
    val requestId: Long? = null,
    val category: AnnouncementCategory? = null,
    val targetId: String? = null,
)
