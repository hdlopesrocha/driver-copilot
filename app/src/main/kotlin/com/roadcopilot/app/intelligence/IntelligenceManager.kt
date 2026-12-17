package com.roadcopilot.app.intelligence

import android.util.Log
import com.roadcopilot.copilot.AnnouncementCategory
import com.roadcopilot.copilot.AnnouncementPriority
import com.roadcopilot.database.DriverLearningEntity
import com.roadcopilot.database.PredictiveRiskEntity
import com.roadcopilot.database.RoadCopilotDatabase
import com.roadcopilot.database.RoadMemoryFeatureEntity
import com.roadcopilot.database.RoadMemorySegmentEntity
import com.roadcopilot.database.TripLearningContributionEntity
import com.roadcopilot.database.TripReplayEntity
import com.roadcopilot.database.TripReplayFrameEntity
import com.roadcopilot.database.VehicleCalibrationEntity
import com.roadcopilot.gear.ConservativeSpeedAdvisory
import com.roadcopilot.intelligence.AdaptiveDrivingAdvice
import com.roadcopilot.intelligence.CoDriverSimulatorConfig
import com.roadcopilot.intelligence.CoDriverSimulatorEngine
import com.roadcopilot.intelligence.ConfidenceAssessment
import com.roadcopilot.intelligence.ConfidenceEngine
import com.roadcopilot.intelligence.ContextInputs
import com.roadcopilot.intelligence.DrivingContextSnapshot
import com.roadcopilot.intelligence.EnvironmentalAssessment
import com.roadcopilot.intelligence.EnvironmentalHazardEngine
import com.roadcopilot.intelligence.EnvironmentalHazardType
import com.roadcopilot.intelligence.EnvironmentalConfig
import com.roadcopilot.intelligence.CurveApproachSample
import com.roadcopilot.intelligence.DriverBehaviourLearning
import com.roadcopilot.intelligence.DriverLearningData
import com.roadcopilot.intelligence.DriverTick
import com.roadcopilot.intelligence.IntelligentRoutePlanner
import com.roadcopilot.intelligence.LookAheadAnalysis
import com.roadcopilot.intelligence.PredictiveContextEngine
import com.roadcopilot.intelligence.PredictiveDiagnosticsEngine
import com.roadcopilot.intelligence.PredictiveRisk
import com.roadcopilot.intelligence.PredictiveRoadIntelligence
import com.roadcopilot.intelligence.ReplayCodec
import com.roadcopilot.intelligence.ReplayFrame
import com.roadcopilot.intelligence.ReplayMarker
import com.roadcopilot.intelligence.RiskSeverity
import com.roadcopilot.intelligence.RoadIntelligenceMemory
import com.roadcopilot.intelligence.RoadMemoryEntry
import com.roadcopilot.intelligence.RoadMemoryKind
import com.roadcopilot.intelligence.RoadMemorySuggestion
import com.roadcopilot.intelligence.RoadMemorySegment
import com.roadcopilot.intelligence.SimulationResult
import com.roadcopilot.intelligence.TripReplay
import com.roadcopilot.intelligence.VehicleCalibrationData
import com.roadcopilot.intelligence.VehicleLearning
import com.roadcopilot.intelligence.CalibrationProposal
import com.roadcopilot.intelligence.WeatherFreshness
import com.roadcopilot.network.WeatherBundle
import com.roadcopilot.profile.DrivingProfile
import com.roadcopilot.settings.AppSettings
import com.roadcopilot.trip.TripReport
import com.roadcopilot.vehicle.DtcKind
import com.roadcopilot.vehicle.DtcRecord
import com.roadcopilot.vehicle.ParameterId
import com.roadcopilot.vehicle.VehicleConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Calendar

data class IntelligenceLiveState(
    val active: Boolean = false,
    val progressMeters: Double = 0.0,
    val speedKmh: Double? = null,
    val confidence: ConfidenceAssessment? = null,
    val lookAhead: LookAheadAnalysis? = null,
    val environmental: EnvironmentalAssessment? = null,
    val context: DrivingContextSnapshot? = null,
    val memorySuggestions: List<RoadMemorySuggestion> = emptyList(),
    val driverAdvice: AdaptiveDrivingAdvice? = null,
    val weatherBundle: WeatherBundle? = null,
    val weatherFreshness: WeatherFreshness = WeatherFreshness.UNAVAILABLE,
    val vehicleRisks: List<PredictiveRisk> = emptyList(),
    val updatedAtMillis: Long = 0L,
)

/**
 * Application-level coordinator for the advanced intelligence layer. Owns the pure engines, wires
 * local persistence (Room) and optional weather, and keeps UI state flows. All learning/memory data
 * stays on-device; nothing is uploaded.
 */
class IntelligenceManager(
    private val db: RoadCopilotDatabase,
    val weatherRepository: WeatherRepository,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val enqueueAnnouncement: (AnnouncementCategory, AnnouncementPriority, String?, String?, String, Long) -> Unit = { _, _, _, _, _, _ -> },
) {
    val confidenceEngine = ConfidenceEngine
    val roadEngine = PredictiveRoadIntelligence()
    val environmentalEngine = EnvironmentalHazardEngine(EnvironmentalConfig())
    val driverLearning = DriverBehaviourLearning()
    val vehicleLearning = VehicleLearning()
    val diagnostics = PredictiveDiagnosticsEngine()
    val routePlanner = IntelligentRoutePlanner()
    val roadMemory = RoadIntelligenceMemory()
    val contextEngine = PredictiveContextEngine()
    val simulator = CoDriverSimulatorEngine()

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _live = MutableStateFlow(IntelligenceLiveState())
    val live: StateFlow<IntelligenceLiveState> = _live.asStateFlow()

    private val _currentRisks = MutableStateFlow<List<PredictiveRisk>>(emptyList())
    val currentRisks: StateFlow<List<PredictiveRisk>> = _currentRisks.asStateFlow()

    private val _calibrationProposal = MutableStateFlow<CalibrationProposal?>(null)
    val calibrationProposal: StateFlow<CalibrationProposal?> = _calibrationProposal.asStateFlow()

    private val _simulatorResult = MutableStateFlow<SimulationResult?>(null)
    val simulatorResult: StateFlow<SimulationResult?> = _simulatorResult.asStateFlow()
    private val _simulatorBusy = MutableStateFlow(false)
    val simulatorBusy: StateFlow<Boolean> = _simulatorBusy.asStateFlow()

    private val _learningExport = MutableStateFlow<String?>(null)
    val learningExport: StateFlow<String?> = _learningExport.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    @Volatile var latestWeatherBundle: WeatherBundle? = null
        private set
    @Volatile var weatherConditions: Set<String> = emptySet()
        private set

    private var dtcCache: Map<String, List<DtcRecord>> = emptyMap()
    private var lastRiskEvalAt: Long = 0L
    private val lastCalibrationPersist = HashMap<String, Long>()
    private val announcedRiskIds = HashSet<String>()

    fun consumeMessage() { _message.value = null }
    private fun post(text: String) { _message.value = text }

    // ------------------------------------------------------------------ startup / persistence

    suspend fun initialize() {
        runCatching {
            val trips = db.tripDao().getTrips().associateBy { it.id }
            val contributions = db.intelligenceDao().getContributions().mapNotNull { row ->
                if (trips[row.tripId]?.excludedFromLearning == true) null else decodeContribution(row.contributionJson)
            }
            driverLearning.rebuildFromContributions(contributions)
            refreshAggregatesFromBase()
            db.intelligenceDao().getCalibrations().forEach { row -> vehicleLearning.loadJson(row.vehicleId, row.dataJson) }
            val memoryDao = db.intelligenceDao()
            roadMemory.loadEntries(memoryDao.getMemoryFeatures().map { toMemoryModel(it) })
            roadMemory.loadSegments(memoryDao.getMemorySegments().map { toSegmentModel(it) })
        }
        val fallbackWeather = runCatching { weatherRepository.latestCached() }.getOrNull()
        if (fallbackWeather != null) {
            latestWeatherBundle = fallbackWeather
            weatherConditions = WeatherRepository.conditionsFromWeather(fallbackWeather, clock())
            _live.update { it.copy(weatherBundle = fallbackWeather, weatherFreshness = freshnessOf(fallbackWeather, clock())) }
        }
    }

    private fun decodeContribution(raw: String): DriverLearningData? =
        runCatching { json.decodeFromString(DriverLearningData.serializer(), raw) }.getOrNull()

    private suspend fun refreshAggregatesFromBase() {
        val rows = driverLearning.baseData()
        val dao = db.intelligenceDao()
        dao.deleteAllLearning()
        for (row in rows) {
            if (row.vehicleId.isEmpty() || row.profileId.isEmpty() || row.sampleCount == 0L) continue
            dao.upsertLearning(
                DriverLearningEntity(
                    vehicleId = row.vehicleId, profileId = row.profileId, tripsCount = row.tripsCount,
                    sampleCount = row.sampleCount, dataJson = json.encodeToString(DriverLearningData.serializer(), row),
                    updatedAtMillis = row.lastUpdatedAtMillis,
                ),
            )
        }
    }

    /** Rebuilds learned statistics from all non-excluded trip contributions and persisted aggregates. */
    suspend fun rebuildLearning() {
        runCatching {
            val trips = db.tripDao().getTrips().associateBy { it.id }
            val contributions = db.intelligenceDao().getContributions().mapNotNull { row ->
                if (trips[row.tripId]?.excludedFromLearning == true) null else decodeContribution(row.contributionJson)
            }
            driverLearning.rebuildFromContributions(contributions)
            refreshAggregatesFromBase()
        }
    }

    fun wantsLearning(settings: AppSettings, tripId: String?): Boolean = settings.learningEnabled && tripId != null

    fun beginLearningTrip(tripId: String, vehicleId: String, profileId: String) {
        driverLearning.beginTrip(tripId, vehicleId, profileId)
    }

    fun observeLearningTick(tripId: String, tick: DriverTick, profile: DrivingProfile): DriverLearningData? =
        driverLearning.observeTick(tripId, tick, profile.configuration.analytics)

    fun driverAdvice(vehicleId: String, profileId: String, profile: DrivingProfile, vehicle: VehicleConfig, conditions: List<String> = emptyList()): AdaptiveDrivingAdvice =
        driverLearning.advice(vehicleId, profileId, profile, vehicle, conditions)

    /**
     * Finalizes the live learning trip, persists its per-trip contribution (so later exclusion can
     * rebuild without it) and updates aggregate rows. Curve approaches come from the trip report and
     * the active route analysis (conservative advisory used only as an internal comparison value).
     */
    suspend fun finishLearningTrip(tripId: String, report: TripReport, analysis: com.roadcopilot.road.RouteAnalysis?, nowMillis: Long): Boolean {
        if (!driverLearning.hasActiveTrip(tripId)) return false
        if (analysis != null) {
            for (record in report.curveRecords) {
                val rc = analysis.curves.firstOrNull { it.id == record.curveId }
                val category = runCatching { com.roadcopilot.curve.CurveCategory.valueOf(record.category.name) }.getOrDefault(record.category)
                val paved = rc?.surface?.lowercase()?.let { s -> s in setOf("asphalt", "concrete", "paved", "paving_stones", "chipseal", "concrete:lanes", "concrete:plates", "tarmac", "bitmac") }
                val advisory = rc?.let { ConservativeSpeedAdvisory.upperBoundKmh(it.curve.minRadiusMeters, paved, it.curve.confidence) }
                driverLearning.recordCurveApproach(
                    tripId,
                    CurveApproachSample(
                        curveId = record.curveId, category = category, entrySpeedKmh = record.entrySpeedKmh,
                        minSpeedKmh = record.minSpeedKmh, exitSpeedKmh = record.exitSpeedKmh,
                        maxLateralAccelMps2 = record.maxLateralAccelMps2, brakedBeforeEntry = record.brakedBeforeEntry,
                        advisoryUpperBoundKmh = advisory, timestampMillis = record.timestampMillis,
                    ),
                )
            }
        }
        val contribution = driverLearning.finishTrip(tripId, nowMillis) ?: return false
        runCatching {
            db.intelligenceDao().upsertContribution(
                TripLearningContributionEntity(
                    tripId = tripId, vehicleId = contribution.vehicleId, profileId = contribution.profileId,
                    contributionJson = json.encodeToString(DriverLearningData.serializer(), contribution), createdAtMillis = nowMillis,
                ),
            )
            refreshAggregatesFromBase()
        }.onFailure { Log.e("RoadCopilotIntel", "finishLearningTrip failed", it) }
        return true
    }

    fun discardLearningTrip(tripId: String) { driverLearning.discardTrip(tripId) }

    suspend fun resetLearningForVehicle(vehicleId: String) {
        runCatching {
            driverLearning.resetVehicle(vehicleId)
            db.intelligenceDao().deleteContributionsForVehicle(vehicleId)
            db.intelligenceDao().deleteLearningForVehicle(vehicleId)
            db.intelligenceDao().deleteCalibration(vehicleId)
            vehicleLearning.reset(vehicleId)
            db.intelligenceDao().deleteRisksForVehicle(vehicleId)
        }
        _calibrationProposal.value = null
        _live.update { it.copy(vehicleRisks = emptyList()) }
        post("Dados de aprendizagem e calibração deste veículo eliminados.")
    }

    suspend fun resetLearningForDriver(profileId: String) {
        runCatching {
            driverLearning.resetDriver(profileId)
            db.intelligenceDao().deleteContributionsForProfile(profileId)
            db.intelligenceDao().deleteLearningForProfile(profileId)
        }
        post("Dados de aprendizagem deste perfil de condução eliminados.")
    }

    suspend fun deleteAllLearning() {
        runCatching {
            driverLearning.resetAll()
            db.intelligenceDao().deleteAllLearning()
            db.intelligenceDao().deleteAllContributions()
        }
        post("Todos os dados de aprendizagem foram eliminados.")
    }

    fun exportLearningJson(vehicleId: String? = null): String {
        val text = driverLearning.exportJson(vehicleId = vehicleId)
        _learningExport.value = text
        return text
    }

    fun clearLearningExport() { _learningExport.value = null }

    // ------------------------------------------------------------------ telemetry learning / calibration / diagnostics

    fun onTelemetryTick(
        vehicleId: String, vehicle: VehicleConfig, timestampMillis: Long, rpm: Double?, speedKmh: Double?, gear: Int?,
        engineLoadPercent: Double?, fuelRateLph: Double?, values: Map<ParameterId, Double>,
    ) {
        vehicleLearning.observe(vehicleId, timestampMillis, rpm, speedKmh, gear, engineLoadPercent, fuelRateLph)
        diagnostics.observe(vehicleId, timestampMillis, values)
        val now = timestampMillis
        val lastPersist = lastCalibrationPersist[vehicleId] ?: 0L
        if (now - lastPersist >= 15_000L) {
            lastCalibrationPersist[vehicleId] = now
            persistCalibrationAsync(vehicleId)
        }
        if (now - lastRiskEvalAt >= 5_000L) {
            lastRiskEvalAt = now
            val risks = diagnostics.evaluate(vehicleId, vehicle, dtcCache[vehicleId].orEmpty(), now)
            publishRisks(vehicleId, risks, now)
        }
    }

    private fun persistCalibrationAsync(vehicleId: String) {
        val dataJson = vehicleLearning.toJson(vehicleId)
        val updatedAt = vehicleLearning.snapshot(vehicleId).updatedAtMillis
        scope.launch { runCatching { db.intelligenceDao().upsertCalibration(VehicleCalibrationEntity(vehicleId, dataJson, updatedAt)) } }
    }

    suspend fun flushCalibration(vehicleId: String) {
        runCatching {
            val snapshot = vehicleLearning.snapshot(vehicleId)
            if (snapshot.sampleCount > 0) {
                db.intelligenceDao().upsertCalibration(VehicleCalibrationEntity(vehicleId, vehicleLearning.toJson(vehicleId), snapshot.updatedAtMillis))
            }
        }
    }

    suspend fun refreshPredictiveRisks(vehicleId: String, vehicle: VehicleConfig, nowMillis: Long = clock()) {
        runCatching {
            val codes = db.diagnosticDao().observeCodes(vehicleId).first().filter { it.status != "CLEARED" }
            dtcCache = dtcCache + (vehicleId to codes.map { row ->
                DtcRecord(row.code, runCatching { DtcKind.valueOf(row.kind) }.getOrDefault(DtcKind.STORED))
            })
        }
        val risks = diagnostics.evaluate(vehicleId, vehicle, dtcCache[vehicleId].orEmpty(), nowMillis)
        publishRisks(vehicleId, risks, nowMillis)
    }

    private fun publishRisks(vehicleId: String, risks: List<PredictiveRisk>, nowMillis: Long) {
        _currentRisks.value = risks
        _live.update { it.copy(vehicleRisks = risks, updatedAtMillis = nowMillis) }
        val newSevere = risks.filter { (it.severity == RiskSeverity.HIGH || it.severity == RiskSeverity.CRITICAL) && announcedRiskIds.add("$vehicleId:${it.id}") }
        for (r in newSevere) {
            enqueueAnnouncement(
                AnnouncementCategory.DIAGNOSTIC,
                if (r.severity == RiskSeverity.CRITICAL) AnnouncementPriority.CRITICAL_VEHICLE_SAFETY else AnnouncementPriority.NAVIGATION_MANEUVER,
                "${r.titlePt}. ${r.descriptionPt.take(180)}", "${r.titleEn}. ${r.descriptionEn.take(180)}",
                "risk:$vehicleId:${r.id}", nowMillis,
            )
        }
        scope.launch {
            runCatching {
                val dao = db.intelligenceDao()
                val entities = risks.map { toRiskEntity(it) }
                if (entities.isNotEmpty()) dao.upsertRisks(entities)
                if (entities.isEmpty()) dao.deleteRisksForVehicle(vehicleId)
                else dao.deleteRisksNotIn(vehicleId, entities.map { it.id })
            }
        }
    }

    suspend fun acknowledgeRisk(id: String) {
        runCatching { db.intelligenceDao().acknowledgeRisk(id, clock()) }
        _currentRisks.update { list -> list.map { if (it.id == id) it else it } }
    }

    fun resetCurrentRisks() { _currentRisks.value = emptyList() }

    private fun toRiskEntity(r: PredictiveRisk): PredictiveRiskEntity = PredictiveRiskEntity(
        id = r.id, vehicleId = r.vehicleId, system = r.system.name, severity = r.severity.name,
        titlePt = r.titlePt, titleEn = r.titleEn, descriptionPt = r.descriptionPt, descriptionEn = r.descriptionEn,
        evidencePtJson = json.encodeToString(ListSerializer(String.serializer()), r.evidencePt),
        evidenceEnJson = json.encodeToString(ListSerializer(String.serializer()), r.evidenceEn),
        actionsPtJson = json.encodeToString(ListSerializer(String.serializer()), r.actionsPt),
        actionsEnJson = json.encodeToString(ListSerializer(String.serializer()), r.actionsEn),
        confidence = r.confidence, horizonPt = r.horizonPt, horizonEn = r.horizonEn, detectedAtMillis = r.detectedAtMillis,
        parameterValuesJson = json.encodeToString(kotlinx.serialization.builtins.MapSerializer(String.serializer(), Double.serializer()), r.parameterValues),
        relatedDtcCodesJson = json.encodeToString(ListSerializer(String.serializer()), r.relatedDtcCodes),
        advisoryOnly = r.advisoryOnly,
    )

    fun riskFromEntity(e: PredictiveRiskEntity): PredictiveRisk? = runCatching {
        fun strings(raw: String): List<String> = runCatching { json.decodeFromString(ListSerializer(String.serializer()), raw) }.getOrDefault(emptyList())
        val params: Map<String, Double> = runCatching {
            json.decodeFromString(kotlinx.serialization.builtins.MapSerializer(String.serializer(), Double.serializer()), e.parameterValuesJson)
        }.getOrDefault(emptyMap())
        PredictiveRisk(
            id = e.id, vehicleId = e.vehicleId, system = com.roadcopilot.intelligence.VehicleSystem.valueOf(e.system),
            severity = RiskSeverity.valueOf(e.severity), titlePt = e.titlePt, titleEn = e.titleEn, descriptionPt = e.descriptionPt,
            descriptionEn = e.descriptionEn, evidencePt = strings(e.evidencePtJson), evidenceEn = strings(e.evidenceEnJson),
            actionsPt = strings(e.actionsPtJson), actionsEn = strings(e.actionsEnJson), confidence = e.confidence,
            horizonPt = e.horizonPt, horizonEn = e.horizonEn, detectedAtMillis = e.detectedAtMillis,
            parameterValues = params, relatedDtcCodes = strings(e.relatedDtcCodesJson), advisoryOnly = e.advisoryOnly,
        )
    }.getOrNull()

    fun calibrationProposal(vehicleId: String, vehicle: VehicleConfig): CalibrationProposal {
        val proposal = vehicleLearning.proposal(vehicleId, vehicle)
        _calibrationProposal.value = proposal
        return proposal
    }

    fun applyCalibration(vehicle: VehicleConfig, proposal: CalibrationProposal, confirmed: Boolean): VehicleConfig =
        vehicleLearning.applyToVehicle(vehicle, proposal, confirmed)

    suspend fun resetCalibration(vehicleId: String) {
        vehicleLearning.reset(vehicleId)
        runCatching { db.intelligenceDao().deleteCalibration(vehicleId) }
        _calibrationProposal.value = null
        post("Calibração do veículo eliminada.")
    }

    // ------------------------------------------------------------------ weather

    private fun freshnessOf(bundle: WeatherBundle?, nowMillis: Long): WeatherFreshness = when {
        bundle == null -> WeatherFreshness.UNAVAILABLE
        nowMillis - bundle.fetchedAtMillis <= 3 * 3_600_000L -> WeatherFreshness.FRESH
        nowMillis - bundle.fetchedAtMillis <= WeatherRepository.USABLE_MS -> WeatherFreshness.STALE
        else -> WeatherFreshness.UNAVAILABLE
    }

    suspend fun refreshWeather(settings: AppSettings, latitude: Double, longitude: Double, forceRefresh: Boolean = false): WeatherBundle? {
        val bundle = weatherRepository.getWeather(settings, latitude, longitude, forceRefresh)
        val now = clock()
        if (bundle != null) {
            latestWeatherBundle = bundle
            weatherConditions = WeatherRepository.conditionsFromWeather(bundle, now)
        }
        _live.update {
            it.copy(weatherBundle = bundle ?: latestWeatherBundle, weatherFreshness = freshnessOf(bundle ?: latestWeatherBundle, now))
        }
        return bundle
    }

    suspend fun clearWeatherCache() {
        weatherRepository.clearCache()
        latestWeatherBundle = null
        weatherConditions = emptySet()
        _live.update { it.copy(weatherBundle = null, weatherFreshness = WeatherFreshness.UNAVAILABLE) }
        post("Cache meteorológica limpa.")
    }

    fun weatherFreshnessNow(): WeatherFreshness = freshnessOf(latestWeatherBundle, clock())

    // ------------------------------------------------------------------ road memory

    private fun persistMemoryAsync() {
        val entryRows = roadMemory.allEntries(includeDismissed = true).map { toMemoryEntity(it) }
        val segmentRows = roadMemory.allSegments().map { toSegmentEntity(it) }
        scope.launch {
            runCatching {
                val dao = db.intelligenceDao()
                dao.clearMemoryFeatures()
                if (entryRows.isNotEmpty()) dao.upsertMemoryFeatures(entryRows)
                dao.clearMemorySegments()
                if (segmentRows.isNotEmpty()) dao.upsertMemorySegments(segmentRows)
            }
        }
    }

    suspend fun recordTripMemory(analysis: com.roadcopilot.road.RouteAnalysis, conditions: Set<String>, nowMillis: Long, excluded: Boolean) {
        if (excluded) return
        runCatching {
            val added = roadMemory.recordFromTrip(analysis, conditions, nowMillis)
            val dao = db.intelligenceDao()
            val entryRows = roadMemory.allEntries(includeDismissed = true).map { toMemoryEntity(it) }
            val segmentRows = roadMemory.allSegments().map { toSegmentEntity(it) }
            dao.clearMemoryFeatures()
            if (entryRows.isNotEmpty()) dao.upsertMemoryFeatures(entryRows)
            dao.clearMemorySegments()
            if (segmentRows.isNotEmpty()) dao.upsertMemorySegments(segmentRows)
        }.onFailure { Log.e("RoadCopilotIntel", "recordTripMemory failed", it) }
    }

    suspend fun addUserNote(latitude: Double, longitude: Double, text: String, roadName: String? = null, nowMillis: Long = clock()): Boolean {
        val entry = roadMemory.addUserNote(latitude, longitude, text, roadName, nowMillis) ?: return false
        runCatching { db.intelligenceDao().upsertMemoryFeature(toMemoryEntity(entry)) }
        return true
    }

    suspend fun dismissMemoryEntry(id: String, dismissed: Boolean) {
        if (roadMemory.dismissEntry(id, dismissed)) {
            roadMemory.entry(id)?.let { runCatching { db.intelligenceDao().upsertMemoryFeature(toMemoryEntity(it)) } }
        }
    }

    suspend fun deleteMemoryEntry(id: String) {
        roadMemory.deleteEntry(id)
        runCatching { db.intelligenceDao().deleteMemoryFeature(id) }
    }

    suspend fun clearRoadMemory() {
        roadMemory.clearAll()
        runCatching {
            db.intelligenceDao().clearMemoryFeatures()
            db.intelligenceDao().clearMemorySegments()
        }
        post("Memória de estrada limpa.")
    }

    private fun encodeStringSet(set: Set<String>): String = json.encodeToString(ListSerializer(String.serializer()), set.toList())
    private fun decodeStringSet(raw: String): Set<String> = runCatching { json.decodeFromString(ListSerializer(String.serializer()), raw).toSet() }.getOrDefault(emptySet())

    private fun toMemoryEntity(e: RoadMemoryEntry): RoadMemoryFeatureEntity = RoadMemoryFeatureEntity(
        id = e.id, segmentKey = e.segmentKey, kind = e.kind.name, latitude = e.latitude, longitude = e.longitude,
        radiusMeters = e.radiusMeters, roadName = e.roadName, textPt = e.textPt, textEn = e.textEn,
        conditionsJson = encodeStringSet(e.conditions), firstSeenAtMillis = e.firstSeenAtMillis, lastSeenAtMillis = e.lastSeenAtMillis,
        observationCount = e.observationCount, dayKeysJson = encodeStringSet(e.dayKeys), source = e.source, confidence = e.confidence, dismissed = e.dismissed,
    )

    private fun toMemoryModel(e: RoadMemoryFeatureEntity): RoadMemoryEntry = RoadMemoryEntry(
        id = e.id, segmentKey = e.segmentKey, kind = runCatching { RoadMemoryKind.valueOf(e.kind) }.getOrDefault(RoadMemoryKind.USER_NOTE),
        latitude = e.latitude, longitude = e.longitude, radiusMeters = e.radiusMeters, roadName = e.roadName,
        textPt = e.textPt, textEn = e.textEn, conditions = decodeStringSet(e.conditionsJson),
        firstSeenAtMillis = e.firstSeenAtMillis, lastSeenAtMillis = e.lastSeenAtMillis, observationCount = e.observationCount,
        dayKeys = decodeStringSet(e.dayKeysJson), source = e.source, confidence = e.confidence, dismissed = e.dismissed,
    )

    private fun toSegmentEntity(s: RoadMemorySegment): RoadMemorySegmentEntity = RoadMemorySegmentEntity(
        segmentKey = s.segmentKey, centerLat = s.centerLat, centerLon = s.centerLon, roadName = s.roadName,
        visitCount = s.visitCount, firstVisitedAtMillis = s.firstVisitedAtMillis, lastVisitedAtMillis = s.lastVisitedAtMillis,
        distanceMeters = s.distanceMeters, curveCount = s.curveCount, hazardCount = s.hazardCount, conditionsJson = encodeStringSet(s.conditionsSeen),
    )

    private fun toSegmentModel(s: RoadMemorySegmentEntity): RoadMemorySegment = RoadMemorySegment(
        segmentKey = s.segmentKey, centerLat = s.centerLat, centerLon = s.centerLon, roadName = s.roadName,
        visitCount = s.visitCount, firstVisitedAtMillis = s.firstVisitedAtMillis, lastVisitedAtMillis = s.lastVisitedAtMillis,
        distanceMeters = s.distanceMeters, curveCount = s.curveCount, hazardCount = s.hazardCount, conditionsSeen = decodeStringSet(s.conditionsJson),
    )

    fun entriesFromEntities(rows: List<RoadMemoryFeatureEntity>): List<RoadMemoryEntry> = rows.map { toMemoryModel(it) }
    fun segmentsFromEntities(rows: List<RoadMemorySegmentEntity>): List<RoadMemorySegment> = rows.map { toSegmentModel(it) }

    // ------------------------------------------------------------------ replay

    suspend fun persistReplay(replay: TripReplay) {
        runCatching {
            val dao = db.intelligenceDao()
            dao.deleteReplayFrames(replay.tripId)
            dao.deleteReplay(replay.tripId)
            dao.upsertReplay(
                TripReplayEntity(
                    tripId = replay.tripId, routeId = replay.routeId, vehicleId = replay.vehicleId, profileId = replay.profileId,
                    startedAtMillis = replay.startedAtMillis, endedAtMillis = replay.endedAtMillis, distanceMeters = replay.distanceMeters,
                    originLatitude = replay.originLatitude, originLongitude = replay.originLongitude, hasElevation = replay.hasElevation,
                    elevationSource = replay.elevationSource, sampleIntervalMs = replay.sampleIntervalMs,
                    markersJson = ReplayCodec.encodeMarkers(replay.markers), version = replay.version, createdAtMillis = clock(),
                ),
            )
            if (replay.frames.isNotEmpty()) {
                dao.insertReplayFrames(replay.frames.map { f ->
                    TripReplayFrameEntity(
                        tripId = replay.tripId, frameIndex = f.index, timestampMillis = f.timestampMillis, latitude = f.latitude, longitude = f.longitude,
                        elevationMeters = f.elevationMeters, speedKmh = f.speedKmh, headingDegrees = f.headingDegrees, rpm = f.rpm, gear = f.gear,
                        throttlePercent = f.throttlePercent, engineLoadPercent = f.engineLoadPercent, lateralAccelMps2 = f.lateralAccelMps2,
                        longitudinalAccelMps2 = f.longitudinalAccelMps2, fuelRateLph = f.fuelRateLph, routeProgressMeters = f.routeProgressMeters,
                        roadName = f.roadName, x = f.x, y = f.y, z = f.z,
                    )
                })
            }
        }.onFailure { Log.e("RoadCopilotIntel", "persistReplay failed", it) }
    }

    suspend fun loadReplay(tripId: String): TripReplay? = runCatching {
        val dao = db.intelligenceDao()
        val meta = dao.getReplay(tripId) ?: return@runCatching null
        val frames = dao.getReplayFrames(tripId).map { f ->
            ReplayFrame(
                index = f.frameIndex, timestampMillis = f.timestampMillis, latitude = f.latitude, longitude = f.longitude,
                elevationMeters = f.elevationMeters, speedKmh = f.speedKmh, headingDegrees = f.headingDegrees, rpm = f.rpm, gear = f.gear,
                throttlePercent = f.throttlePercent, engineLoadPercent = f.engineLoadPercent, lateralAccelMps2 = f.lateralAccelMps2,
                longitudinalAccelMps2 = f.longitudinalAccelMps2, fuelRateLph = f.fuelRateLph, routeProgressMeters = f.routeProgressMeters,
                roadName = f.roadName, x = f.x, y = f.y, z = f.z,
            )
        }.sortedBy { it.index }
        val markers = ReplayCodec.decodeMarkers(meta.markersJson)
        TripReplay(
            tripId = meta.tripId, routeId = meta.routeId, vehicleId = meta.vehicleId, profileId = meta.profileId,
            startedAtMillis = meta.startedAtMillis, endedAtMillis = meta.endedAtMillis, distanceMeters = meta.distanceMeters,
            frames = frames, markers = markers, originLatitude = meta.originLatitude, originLongitude = meta.originLongitude,
            hasElevation = meta.hasElevation, elevationSource = meta.elevationSource, sampleIntervalMs = meta.sampleIntervalMs, version = meta.version,
        )
    }.getOrNull()

    suspend fun deleteReplay(tripId: String) {
        runCatching {
            db.intelligenceDao().deleteReplayFrames(tripId)
            db.intelligenceDao().deleteReplay(tripId)
        }
    }

    // ------------------------------------------------------------------ co-driver simulator

    fun runSimulation(analysis: com.roadcopilot.road.RouteAnalysis, vehicle: VehicleConfig, profile: DrivingProfile, config: CoDriverSimulatorConfig, tripId: String) {
        if (_simulatorBusy.value) return
        _simulatorBusy.value = true
        scope.launch {
            runCatching {
                withContext(Dispatchers.Default) { simulator.simulate(analysis, vehicle, profile, config, tripId) }
            }.onSuccess { _simulatorResult.value = it }
                .onFailure { post("Falha no simulador: ${it.message ?: "erro desconhecido"}") }
            _simulatorBusy.value = false
        }
    }

    fun clearSimulation() { _simulatorResult.value = null }

    // ------------------------------------------------------------------ live state helpers

    fun updateLive(transform: (IntelligenceLiveState) -> IntelligenceLiveState) { _live.update(transform) }

    fun resetLive() {
        _live.value = IntelligenceLiveState(
            weatherBundle = latestWeatherBundle, weatherFreshness = weatherFreshnessNow(),
        )
    }

    fun currentHourOfDay(): Int = Calendar.getInstance().apply { timeInMillis = clock() }.get(Calendar.HOUR_OF_DAY)
}
