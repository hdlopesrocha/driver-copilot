package com.roadcopilot.app

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import com.roadcopilot.audio.AudioFocusManager
import com.roadcopilot.copilot.AnnouncementCategory
import com.roadcopilot.copilot.AnnouncementPriority
import com.roadcopilot.copilot.AnnouncementStage
import com.roadcopilot.copilot.CopilotEngine
import com.roadcopilot.copilot.SpeechRequest
import com.roadcopilot.copilot.isRouteGuidanceSpeech
import com.roadcopilot.database.ObdConnectionEventEntity
import com.roadcopilot.database.RoadCopilotDatabase
import com.roadcopilot.database.TelemetrySampleEntity
import com.roadcopilot.database.TripEntity
import com.roadcopilot.database.TripEventEntity
import com.roadcopilot.database.TripCurveRecordEntity
import com.roadcopilot.database.TripProfileSegmentEntity
import com.roadcopilot.database.VehicleEntity
import com.roadcopilot.database.VehicleProfileEntity
import com.roadcopilot.database.VoiceAnnouncementEntity
import com.roadcopilot.gear.GearAdvisorResult
import com.roadcopilot.gear.GearShiftAdvisor
import com.roadcopilot.health.AlertSeverity
import com.roadcopilot.health.VehicleHealthManager
import com.roadcopilot.app.intelligence.IntelligenceManager
import com.roadcopilot.app.intelligence.WeatherRepository
import com.roadcopilot.location.AndroidLocationProvider
import com.roadcopilot.network.JsonHttpClient
import com.roadcopilot.network.OkHttpJsonClient
import com.roadcopilot.obd.MockObdGateway
import com.roadcopilot.obd.ObdDeviceDiscovery
import com.roadcopilot.obd.ObdGateway
import com.roadcopilot.obd.ObdTransportType
import com.roadcopilot.obd.RealObdGateway
import com.roadcopilot.offlinemaps.OfflineCorridorRepository
import com.roadcopilot.offlinemaps.OfflineRegionManager
import com.roadcopilot.offlinemaps.OfflineRoutingProvider
import com.roadcopilot.profile.BuiltInProfiles
import com.roadcopilot.profile.CopilotPolicy
import com.roadcopilot.profile.DrivingProfile
import com.roadcopilot.profile.DrivingProfileEngine
import com.roadcopilot.profile.DrivingProfiles
import com.roadcopilot.profile.ProfileChangeSource
import com.roadcopilot.profile.ProfileSanitizer
import com.roadcopilot.profile.ProfileType
import com.roadcopilot.road.CachedRouteAnalyzer
import com.roadcopilot.settings.AppSettings
import com.roadcopilot.settings.SettingsRepository
import com.roadcopilot.telemetry.TelemetryRepository
import com.roadcopilot.trip.TripCurveRecord
import com.roadcopilot.trip.TripEventDraft
import com.roadcopilot.trip.TripReport
import com.roadcopilot.tts.AndroidTtsSpeaker
import com.roadcopilot.tts.SpeakResult
import com.roadcopilot.tts.SpeechSynthesizer
import com.roadcopilot.vehicle.AdapterInfo
import com.roadcopilot.vehicle.DtcRecord
import com.roadcopilot.vehicle.FuelType
import com.roadcopilot.vehicle.ObdConnectionStatus
import com.roadcopilot.vehicle.SpeedSourcePreference
import com.roadcopilot.vehicle.ParameterId
import com.roadcopilot.vehicle.TelemetrySample
import com.roadcopilot.vehicle.TelemetrySource
import com.roadcopilot.vehicle.TorquePoint
import com.roadcopilot.vehicle.TransmissionType
import com.roadcopilot.vehicle.VehicleConfig
import com.roadcopilot.vehicle.VehicleType
import com.roadcopilot.vehicle.BikeType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max

/**
 * Application-wide service container. Created once by Hilt; wires pure domain engines to Android
 * infrastructure. Keeps simulated and real sources separate and only enables simulation in
 * developer mode.
 */
@Singleton
class AppContainer @Inject constructor(
    @ApplicationContext val context: Context,
    val db: RoadCopilotDatabase,
    val settingsRepository: SettingsRepository,
    val dispatchers: com.roadcopilot.core.AppDispatchers,
    val time: com.roadcopilot.core.TimeProvider,
) {
    val scope = CoroutineScope(SupervisorJob() + dispatchers.default)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    val httpClient: JsonHttpClient = OkHttpJsonClient()
    val audioFocusManager = AudioFocusManager(context)
    val speechSynthesizer: SpeechSynthesizer = AndroidTtsSpeaker(context, audioFocusManager)
    val locationProvider = AndroidLocationProvider(context)
    val obdDiscovery = ObdDeviceDiscovery(context)
    val offlineRegionManager = OfflineRegionManager(context, db) { time.nowMillis() }
    val autoRegionDownloader = CurrentRegionAutoDownloader(context, offlineRegionManager, settingsRepository, locationProvider, scope) { time.nowMillis() }
    val offlineRoutingProvider = OfflineRoutingProvider(context, db)
    val offlineCorridorRepository = OfflineCorridorRepository(context, db)
    val cachedRouteAnalyzer = CachedRouteAnalyzer()
    val snapshotStore = RouteSnapshotStore(context)

    val profileEngine = DrivingProfileEngine(BuiltInProfiles.normal())
    private val _customProfiles = MutableStateFlow<List<DrivingProfile>>(emptyList())
    val customProfiles: StateFlow<List<DrivingProfile>> = _customProfiles.asStateFlow()
    private val _profileEvents = MutableSharedFlow<DrivingProfile>(extraBufferCapacity = 8)
    val profileEvents: SharedFlow<DrivingProfile> = _profileEvents.asSharedFlow()

    private val _gearResult = MutableStateFlow<GearAdvisorResult?>(null)
    val gearResult: StateFlow<GearAdvisorResult?> = _gearResult.asStateFlow()

    val copilotEngine = CopilotEngine(profileEngine.resolveCopilotPolicy())
    val weatherRepository = WeatherRepository(db, httpClient) { time.nowMillis() }
    val intelligence = IntelligenceManager(db, weatherRepository, scope, { time.nowMillis() }) { category, priority, textPt, textEn, key, ts ->
        copilotEngine.enqueueExternal(category, priority, textPt, textEn, key, ts)
    }
    @Volatile var currentSettings: AppSettings = AppSettings()
    @Volatile private var activeVehicleCache: VehicleConfig = VehicleConfig.defaultPetrolManual()
    @Volatile private var learnedGearHintCachedAt: Long = 0L
    @Volatile private var learnedGearHintCached: com.roadcopilot.gear.LearnedGearHint? = null
    val gearAdvisor = GearShiftAdvisor(learnedHintProvider = {
        val now = time.nowMillis()
        if (now - learnedGearHintCachedAt > 5_000L) {
            learnedGearHintCachedAt = now
            learnedGearHintCached = runCatching {
                val profile = profileEngine.active.value
                val advice = intelligence.driverAdvice(activeVehicleId, profile.profileId, profile, activeVehicleCache)
                if (advice.ready && advice.modelConfidence >= 0.12 && advice.preferredShiftUpRpm != null) {
                    com.roadcopilot.gear.LearnedGearHint(advice.preferredShiftUpRpm, advice.modelConfidence)
                } else null
            }.getOrNull()
        }
        learnedGearHintCached
    })

    // Relay flows that always mirror the currently active telemetry backend (real or simulation).
    private val _telemetrySamples = MutableStateFlow<Map<ParameterId, TelemetrySample>>(emptyMap())
    val telemetrySamples: StateFlow<Map<ParameterId, TelemetrySample>> = _telemetrySamples.asStateFlow()
    private val _speedState = MutableStateFlow(com.roadcopilot.vehicle.SpeedState(null, com.roadcopilot.vehicle.SpeedSource.NONE, null, null, null, false, null, 0L))
    val speedStateFlow: StateFlow<com.roadcopilot.vehicle.SpeedState> = _speedState.asStateFlow()
    private val _obdStatus = MutableStateFlow<ObdConnectionStatus>(ObdConnectionStatus.Disconnected)
    val obdStatusFlow: StateFlow<ObdConnectionStatus> = _obdStatus.asStateFlow()
    private val _adapterInfo = MutableStateFlow<AdapterInfo?>(null)
    val adapterInfoFlow: StateFlow<AdapterInfo?> = _adapterInfo.asStateFlow()
    private val _tripFuelLiters = MutableStateFlow<Double?>(null)
    val tripFuelLitersFlow: StateFlow<Double?> = _tripFuelLiters.asStateFlow()
    private val _averageConsumption = MutableStateFlow<Double?>(null)
    val averageConsumptionFlow: StateFlow<Double?> = _averageConsumption.asStateFlow()

    private fun relayTelemetry(repository: TelemetryRepository) {
        scope.launch { repository.samples.collect { _telemetrySamples.value = it } }
        scope.launch { repository.speedState.collect { _speedState.value = it } }
        scope.launch { repository.connectionStatus.collect { _obdStatus.value = it } }
        scope.launch { repository.adapterInfo.collect { _adapterInfo.value = it } }
        scope.launch { repository.tripFuelLiters.collect { _tripFuelLiters.value = it } }
        scope.launch { repository.averageConsumptionL100.collect { _averageConsumption.value = it } }
    }

    // Live state shared with the navigation manager (avoiding circular construction).
    @Volatile var activeVehicleId: String = "default"
    @Volatile var currentTripId: String? = null
    @Volatile var currentProgressMeters: Double = 0.0
    /** True while a navigation session is running; TTS never speaks outside an active route. */
    @Volatile var navigationActive: Boolean = false
    /** True only while the vehicle is actually moving; TTS pauses automatically when stopped. */
    @Volatile var vehicleMoving: Boolean = false
    @Volatile var onAnnouncementSpoken: ((SpeechRequest) -> Unit)? = null
    @Volatile var lastVoiceNotice: String? = null
    @Volatile var simulatorSpeedKmh: Double = 50.0
    @Volatile var simulatorDropout: Boolean = false

    private val _simulationActive = MutableStateFlow(false)
    val simulationActive: StateFlow<Boolean> = _simulationActive.asStateFlow()

    private val realGateway = RealObdGateway(
        context = context, scope = scope, clock = { time.nowMillis() },
        onConnectionEvent = { status, name, address ->
            scope.launch(Dispatchers.IO) {
                runCatching {
                    db.healthDao().insertConnectionEvent(
                        ObdConnectionEventEntity(
                            vehicleId = activeVehicleId, adapterAddress = address, adapterName = name, timestampMillis = time.nowMillis(),
                            state = when (status) { is ObdConnectionStatus.Connected -> "CONNECTED"; is ObdConnectionStatus.Disconnected -> "DISCONNECTED"; is ObdConnectionStatus.Reconnecting -> "RECONNECTING"; is ObdConnectionStatus.Failed -> "FAILED"; else -> "CONNECTING" },
                            detail = (status as? ObdConnectionStatus.Reconnecting)?.reason ?: (status as? ObdConnectionStatus.Failed)?.reason,
                        ),
                    )
                }
            }
        },
    )
    private val mockGateway = MockObdGateway(scope) { time.nowMillis() }
    @Volatile var telemetry: TelemetryRepository = TelemetryRepository(realGateway, db, scope) { time.nowMillis() }
        private set
    @Volatile var healthManager: VehicleHealthManager = VehicleHealthManager(telemetry.gateway, telemetry, db, scope, clock = { time.nowMillis() })
        private set
    @Volatile private var telemetryStarted = false
    private var speakerJob: Job? = null
    private var bootstrapJob: Job? = null

    val activeGateway: ObdGateway get() = telemetry.gateway
    val activePolicy: CopilotPolicy get() = profileEngine.resolveCopilotPolicy()

    fun initialize() {
        if (bootstrapJob != null) return
        bootstrapJob = scope.launch {
            runCatching { ensureVehicleData() }
            runCatching { initializeProfiles() }
            runCatching { intelligence.initialize() }
            runCatching { startTelemetryBackend(forceMock = null) }
            startSpeakerLoop()
            launch {
                settingsRepository.settings.collect { settings ->
                    currentSettings = settings
                    activeVehicleId = settings.activeVehicleId
                    simulatorSpeedKmh = settings.simulatedSpeedKmh
                    simulatorDropout = settings.developerMode && settings.simulationGpsDropout
                    runCatching { applySettingsSideEffects(settings) }
                    runCatching { autoRegionDownloader.onSettingsChanged(settings) }
                }
            }
            launch {
                profileEngine.active.collect { profile ->
                    copilotEngine.updatePolicy(profileEngine.resolveCopilotPolicy())
                }
            }
            launch {
                healthManager.urgentAlerts.collect { alert ->
                    val priority = if (alert.severity == AlertSeverity.CRITICAL) AnnouncementPriority.CRITICAL_VEHICLE_SAFETY else AnnouncementPriority.NAVIGATION_MANEUVER
                    copilotEngine.enqueueExternal(
                        category = AnnouncementCategory.VEHICLE_WARNING, priority = priority,
                        textPt = alert.titlePt + ". " + alert.messagePt, textEn = alert.titleEn + ". " + alert.messageEn,
                        dedupeKey = "health:${alert.type}", timestampMillis = alert.timestampMillis,
                    )
                }
            }
        }
    }

    private suspend fun applySettingsSideEffects(settings: AppSettings) {
        val fuelType = runCatching { FuelType.valueOf(settings.fuelType) }.getOrDefault(FuelType.PETROL)
        telemetry.updateVehicleConfiguration(fuelType, settings.tankCapacityLiters)
        val pref = runCatching { SpeedSourcePreference.valueOf(settings.preferredSpeedSource) }.getOrDefault(SpeedSourcePreference.PREFER_OBD)
        telemetry.updateSpeedPreference(pref)
        val profileId = settings.activeProfileId
        if (profileEngine.active.value.profileId != profileId) {
            val profile = findProfile(profileId)
            if (profile != null) switchProfile(profile, ProfileChangeSource.RESTORED, persistSetting = false)
        }
        // Ensure simulated/real backend matches developer settings.
        startTelemetryBackend(forceMock = when {
            !settings.developerMode -> false
            settings.mockObdEnabled -> true
            else -> false
        })
    }

    // ------------------------------------------------------------------ telemetry backend & OBD

    private suspend fun startTelemetryBackend(forceMock: Boolean?) {
        val settings = settingsRepository.current()
        val wantMock = (settings.developerMode && settings.mockObdEnabled) && (forceMock ?: true)
        val desiredIsMock = forceMock ?: wantMock
        if (telemetryStarted && telemetry.gateway.isMock == desiredIsMock) {
            // Reflect live simulation speed / dropout in the mock gateway.
            if (desiredIsMock) mockGateway.simulatedSpeedKmh = settings.simulatedSpeedKmh
            return
        }
        if (telemetryStarted) {
            healthManager.stopMonitoring()
            telemetry.stop()
            runCatching { activeGateway.disconnect() }
        }
        val gateway: ObdGateway = if (desiredIsMock) mockGateway else realGateway
        _simulationActive.value = gateway.isMock
        telemetry = TelemetryRepository(gateway, db, scope) { time.nowMillis() }
        healthManager = VehicleHealthManager(telemetry.gateway, telemetry, db, scope, clock = { time.nowMillis() })
        relayTelemetry(telemetry)
        telemetryStarted = true
        telemetry.start(
            vehicleIdProvider = { activeVehicleId }, tripIdProvider = { currentTripId }, profileIdProvider = { profileEngine.active.value.profileId },
        )
        telemetry.updateVehicleConfiguration(
            runCatching { FuelType.valueOf(settings.fuelType) }.getOrDefault(FuelType.PETROL), settings.tankCapacityLiters,
        )
        telemetry.updateSpeedPreference(
            runCatching { SpeedSourcePreference.valueOf(settings.preferredSpeedSource) }.getOrDefault(SpeedSourcePreference.PREFER_OBD),
        )
        mockGateway.simulatedSpeedKmh = settings.simulatedSpeedKmh
        healthManager.startMonitoring { activeVehicleId }
        // Re-subscribe urgent alerts for the new health manager.
        scope.launch {
            healthManager.urgentAlerts.collect { alert ->
                val priority = if (alert.severity == AlertSeverity.CRITICAL) AnnouncementPriority.CRITICAL_VEHICLE_SAFETY else AnnouncementPriority.NAVIGATION_MANEUVER
                copilotEngine.enqueueExternal(
                    ApplicationCategoryWarningHolder.category, priority, alert.titlePt + ". " + alert.messagePt,
                    alert.titleEn + ". " + alert.messageEn, "health:${alert.type}", alert.timestampMillis,
                )
            }
        }
    }

    private object ApplicationCategoryWarningHolder { val category = AnnouncementCategory.VEHICLE_WARNING }

    /** Connects the configured OBD adapter (real) or the clearly-labelled mock in developer mode. */
    suspend fun connectObd(): Result<String> = runCatching {
        val settings = settingsRepository.current()
        if (settings.developerMode && settings.mockObdEnabled) {
            startTelemetryBackend(forceMock = true)
            mockGateway.connect("mock", ObdTransportType.CLASSIC, "Adaptador simulado")
            return@runCatching "Adaptador simulado ligado (modo de desenvolvimento)."
        }
        startTelemetryBackend(forceMock = false)
        val address = settings.obdAdapterAddress ?: error("Nenhum adaptador OBD-II configurado. Ligue um adaptador e selecione-o nas definições.")
        val type = runCatching { ObdTransportType.valueOf(settings.obdTransport) }.getOrDefault(ObdTransportType.CLASSIC)
        runCatching { db.obdAdapterDao().getByAddress(address)?.let { db.obdAdapterDao().upsert(it.copy(lastConnectedAt = time.nowMillis(), name = settings.obdAdapterName ?: it.name)) } }
        realGateway.connect(address, type, settings.obdAdapterName)
        "A ligar ao adaptador OBD-II…"
    }

    suspend fun disconnectObd() {
        runCatching { activeGateway.disconnect() }
    }

    fun setGearResult(result: GearAdvisorResult?) { _gearResult.value = result }

    // ------------------------------------------------------------------ profiles

    private fun builtInProfile(type: ProfileType, now: Long): DrivingProfile = DrivingProfiles.builtInFor(type, now)

    fun allProfiles(): List<DrivingProfile> {
        val builtIns = DrivingProfiles.builtIns().map { factory -> _customProfiles.value.firstOrNull { it.profileId == factory.profileId } ?: factory }
        return builtIns + _customProfiles.value.filter { it.profileId !in BuiltInProfiles.BUILT_IN_IDS }
    }

    private fun findProfile(profileId: String): DrivingProfile? = allProfiles().firstOrNull { it.profileId == profileId }

    private suspend fun initializeProfiles() {
        val rows = runCatching { db.profileDao().observeAll().first() }.getOrDefault(emptyList())
        val loaded = rows.mapNotNull { row ->
            runCatching {
                val config = json.decodeFromString(com.roadcopilot.profile.ProfileConfiguration.serializer(), row.configurationJson)
                ProfileSanitizer.sanitize(
                    DrivingProfile(row.profileId, row.name, row.description, ProfileType.valueOf(row.profileType), config, row.isBuiltIn, row.createdAt, row.updatedAt),
                )
            }.getOrNull()
        }
        _customProfiles.value = loaded
        val settings = settingsRepository.current()
        val active = findProfile(settings.activeProfileId) ?: builtInProfile(ProfileType.NORMAL, 0L)
        profileEngine.switchTo(active, time.nowMillis(), ProfileChangeSource.RESTORED)
        copilotEngine.updatePolicy(profileEngine.resolveCopilotPolicy())
    }

    suspend fun switchProfile(profile: DrivingProfile, source: ProfileChangeSource = ProfileChangeSource.USER, persistSetting: Boolean = true): Boolean {
        val changed = profileEngine.switchTo(profile, time.nowMillis(), source)
        if (changed) {
            if (persistSetting) settingsRepository.update { it.copy(activeProfileId = profile.profileId) }
            _profileEvents.emit(profileEngine.active.value)
            copilotEngine.updatePolicy(profileEngine.resolveCopilotPolicy())
        }
        return changed
    }

    suspend fun switchProfileById(profileId: String, source: ProfileChangeSource = ProfileChangeSource.USER): Boolean {
        val profile = findProfile(profileId) ?: return false
        return switchProfile(profile, source)
    }

    private suspend fun persistProfile(profile: DrivingProfile) {
        runCatching {
            db.profileDao().upsert(
                com.roadcopilot.database.DrivingProfileEntity(
                    profileId = profile.profileId, name = profile.name, description = profile.description,
                    profileType = profile.profileType.name, configurationJson = json.encodeToString(com.roadcopilot.profile.ProfileConfiguration.serializer(), profile.configuration),
                    isBuiltIn = profile.isBuiltIn, createdAt = profile.createdAt, updatedAt = profile.updatedAt,
                ),
            )
        }
    }

    private suspend fun reloadProfileState() {
        initializeProfiles()
    }

    /** Saves a custom profile (created via duplicate) or updates an existing one; enforces sanitizer bounds. */
    suspend fun saveCustomProfile(profile: DrivingProfile) {
        val sanitized = ProfileSanitizer.sanitize(profile.copy(isBuiltIn = profile.profileId in BuiltInProfiles.BUILT_IN_IDS, updatedAt = time.nowMillis()))
        persistProfile(sanitized)
        _customProfiles.value = _customProfiles.value.filter { it.profileId != sanitized.profileId } + sanitized
        if (profileEngine.active.value.profileId == sanitized.profileId) {
            profileEngine.switchTo(sanitized, time.nowMillis(), ProfileChangeSource.USER)
            _profileEvents.emit(sanitized)
        }
    }

    suspend fun duplicateProfile(source: DrivingProfile, name: String): DrivingProfile {
        val id = "custom-" + java.util.UUID.randomUUID().toString().take(8)
        val copy = DrivingProfiles.duplicate(source, id, name.ifBlank { "${source.name} (cópia)" }, time.nowMillis())
        persistProfile(copy)
        _customProfiles.value = _customProfiles.value + copy
        return copy
    }

    suspend fun deleteCustomProfile(profileId: String): Boolean {
        if (profileId in BuiltInProfiles.BUILT_IN_IDS) return false
        runCatching { db.profileDao().deleteCustom(profileId) }
        _customProfiles.value = _customProfiles.value.filter { it.profileId != profileId }
        if (profileEngine.active.value.profileId == profileId) switchProfileById(BuiltInProfiles.NORMAL_ID, ProfileChangeSource.RESTORED)
        return true
    }

    suspend fun resetProfile(profileId: String): DrivingProfile? {
        val current = findProfile(profileId) ?: return null
        val reset = DrivingProfiles.reset(current, time.nowMillis())
        if (reset.isBuiltIn) {
            // Reset removes the persisted user override so the factory preset is restored.
            runCatching { db.profileDao().deleteCustom(profileId) }
            _customProfiles.value = _customProfiles.value.filter { it.profileId != profileId }
            val factory = builtInProfile(reset.profileType, time.nowMillis())
            if (profileEngine.active.value.profileId == profileId) {
                profileEngine.switchTo(factory, time.nowMillis(), ProfileChangeSource.USER)
                _profileEvents.emit(factory)
            }
            return factory
        }
        persistProfile(reset)
        _customProfiles.value = _customProfiles.value.map { if (it.profileId == profileId) reset else it }
        if (profileEngine.active.value.profileId == profileId) {
            profileEngine.switchTo(reset, time.nowMillis(), ProfileChangeSource.USER)
            _profileEvents.emit(reset)
        }
        return reset
    }

    /** Applies sanitized edits to the active profile (configuration, voice, gear, analytics preferences) and persists them. */
    suspend fun updateActiveProfileConfiguration(transform: (com.roadcopilot.profile.ProfileConfiguration) -> com.roadcopilot.profile.ProfileConfiguration): DrivingProfile {
        val updated = profileEngine.updateActiveConfiguration(transform(profileEngine.configuration), time.nowMillis())
        val sanitized = ProfileSanitizer.sanitize(updated)
        persistProfile(sanitized)
        if (profileEngine.active.value != sanitized) profileEngine.switchTo(sanitized, time.nowMillis(), ProfileChangeSource.USER)
        _customProfiles.value = _customProfiles.value.filter { it.profileId != sanitized.profileId } + sanitized
        _profileEvents.emit(sanitized)
        return sanitized
    }

    // ------------------------------------------------------------------ vehicles

    suspend fun ensureVehicleData() {
        if (db.vehicleDao().getById("default") == null) {
            db.vehicleDao().upsert(VehicleEntity(id = "default", name = "O meu veículo", isDefault = true, createdAt = time.nowMillis()))
            val config = VehicleConfig.defaultPetrolManual().copy(id = "default-profile")
            db.vehicleProfileDao().upsert(config.toEntity("default", "Perfil principal"))
        }
    }

    suspend fun activeVehicleConfig(): VehicleConfig {
        val vehicleId = activeVehicleId
        val entity = runCatching { db.vehicleProfileDao().getLatestForVehicle(vehicleId) }.getOrNull()
        val config = if (entity != null) entity.toConfig() else VehicleConfig.defaultPetrolManual()
        activeVehicleCache = config
        return config
    }

    suspend fun saveVehicle(vehicle: VehicleEntity, config: VehicleConfig?, profileName: String? = null) {
        db.vehicleDao().upsert(vehicle)
        if (config != null) {
            val existing = db.vehicleProfileDao().getLatestForVehicle(vehicle.id)
            db.vehicleProfileDao().upsert(config.copy(id = existing?.profileId ?: "profile-${vehicle.id}").toEntity(vehicle.id, profileName ?: existing?.name ?: "Perfil principal"))
            if (vehicle.id == activeVehicleId) activeVehicleCache = config
        }
        if (vehicle.isDefault) {
            db.vehicleDao().clearDefaults(); db.vehicleDao().setDefault(vehicle.id)
            settingsRepository.update { it.copy(activeVehicleId = vehicle.id) }
            activeVehicleId = vehicle.id
        }
    }

    suspend fun deleteVehicle(vehicleId: String): Boolean {
        if (vehicleId == "default" || vehicleId == activeVehicleId) return false
        db.vehicleDao().delete(vehicleId)
        db.vehicleProfileDao().getLatestForVehicle(vehicleId)?.let { db.vehicleProfileDao().delete(it.profileId) }
        return true
    }

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    fun VehicleConfig.toEntity(vehicleId: String, name: String): VehicleProfileEntity {
        val ratios = buildJsonArray { gearRatios.forEach { add(JsonPrimitive(it)) } }.toString()
        val torque = buildJsonArray {
            torqueCurve.forEach { p -> addJsonObject { put("rpm", p.rpm); put("torqueNm", p.torqueNm) } }
        }.toString()
        val chainrings = buildJsonArray { chainringsTeeth.forEach { add(JsonPrimitive(it)) } }.toString()
        val cassette = buildJsonArray { cassetteTeeth.forEach { add(JsonPrimitive(it)) } }.toString()
        return VehicleProfileEntity(
            profileId = id, vehicleId = vehicleId, name = name, engineType = engineType.name, fuelType = fuelType.name,
            transmissionType = transmissionType.name, displacementCc = displacementCc, maxRpm = maxRpm, idleRpm = idleRpm,
            recommendedRpmMin = recommendedRpmMin, recommendedRpmMax = recommendedRpmMax, torqueCurveJson = torque,
            gearCount = gearCount, gearRatiosJson = ratios, finalDriveRatio = finalDriveRatio, wheelRadiusMeters = wheelRadiusMeters,
            tankCapacityLiters = tankCapacityLiters, fuelPricePerLiter = fuelPricePerLiter, userValidated = userValidated, updatedAt = time.nowMillis(),
            vehicleType = vehicleType.name, bikeType = bikeType?.name, chainringsJson = chainrings, cassetteJson = cassette,
            curbWeightKg = curbWeightKg, maxLoadKg = maxLoadKg, typicalConsumptionL100 = typicalConsumptionL100,
            batteryCapacityWh = batteryCapacityWh, typicalWhPerKm = typicalWhPerKm,
        )
    }

    fun VehicleProfileEntity.toConfig(): VehicleConfig = VehicleConfig(
        id = profileId, name = name, engineType = runCatching { com.roadcopilot.vehicle.EngineType.valueOf(engineType) }.getOrDefault(com.roadcopilot.vehicle.EngineType.PETROL),
        fuelType = runCatching { FuelType.valueOf(fuelType) }.getOrDefault(FuelType.PETROL),
        transmissionType = runCatching { TransmissionType.valueOf(transmissionType) }.getOrDefault(TransmissionType.MANUAL),
        displacementCc = displacementCc, maxRpm = maxRpm, idleRpm = idleRpm, recommendedRpmMin = recommendedRpmMin, recommendedRpmMax = recommendedRpmMax,
        torqueCurve = runCatching {
            (json.parseToJsonElement(torqueCurveJson) as JsonArray).mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val rpm = o["rpm"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val torqueNm = o["torqueNm"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                TorquePoint(rpm, torqueNm)
            }
        }.getOrDefault(emptyList()),
        gearCount = gearCount,
        gearRatios = runCatching { (json.parseToJsonElement(gearRatiosJson) as JsonArray).mapNotNull { it.jsonPrimitive.doubleOrNull } }.getOrDefault(emptyList()),
        finalDriveRatio = finalDriveRatio, wheelRadiusMeters = wheelRadiusMeters, tankCapacityLiters = tankCapacityLiters,
        fuelPricePerLiter = fuelPricePerLiter, userValidated = userValidated,
        vehicleType = runCatching { VehicleType.valueOf(vehicleType) }.getOrDefault(VehicleType.CAR),
        bikeType = runCatching { bikeType?.let { BikeType.valueOf(it) } }.getOrNull(),
        chainringsTeeth = runCatching { (json.parseToJsonElement(chainringsJson) as JsonArray).mapNotNull { it.jsonPrimitive.intOrNull } }.getOrDefault(emptyList()),
        cassetteTeeth = runCatching { (json.parseToJsonElement(cassetteJson) as JsonArray).mapNotNull { it.jsonPrimitive.intOrNull } }.getOrDefault(emptyList()),
        curbWeightKg = curbWeightKg, maxLoadKg = maxLoadKg, typicalConsumptionL100 = typicalConsumptionL100,
        batteryCapacityWh = batteryCapacityWh, typicalWhPerKm = typicalWhPerKm,
    )

    // ------------------------------------------------------------------ speech output loop

    private fun startSpeakerLoop() {
        if (speakerJob?.isActive == true) return
        speakerJob = scope.launch(Dispatchers.Default) {
            while (isActive) {
                // Voice guidance only runs during active navigation and only while the vehicle is
                // actually moving. At standstill nothing is dequeued, so no stale backlog builds up.
                if (!navigationActive || !vehicleMoving) {
                    delay(120)
                    continue
                }
                val request = copilotEngine.queue.next()
                if (request == null) {
                    delay(70)
                    continue
                }
                // Only route guidance (maneuvers, curves, hazards/elevation) and critical safety
                // alerts are spoken; gear, diagnostic and generic info chatter stays silent.
                if (!request.isRouteGuidanceSpeech()) continue
                // Re-check right after dequeue in case the vehicle stopped in between.
                if (!navigationActive || !vehicleMoving) {
                    if (!request.isStaleAt(currentProgressMeters)) copilotEngine.queue.enqueue(request)
                    continue
                }
                // Never speak stale guidance after the vehicle has already passed its target.
                if (request.isStaleAt(currentProgressMeters)) {
                    runCatching { db.voiceDao().insert(voiceEntity(request, "SKIPPED_STALE", null)) }
                    continue
                }
                val settings = runCatching { settingsRepository.current() }.getOrDefault(AppSettings())
                var status: String
                var deliveredAt: Long? = null
                var interruptedByStop = false
                if (!settings.voiceOutputEnabled) {
                    status = "SUPPRESSED_VOICE_DISABLED"
                } else {
                    copilotEngine.onSpeechStarted()
                    // Cut the utterance immediately if the vehicle stops or navigation ends.
                    val stopWatcher = launch {
                        while (isActive) {
                            delay(200)
                            if (!navigationActive || !vehicleMoving) {
                                speechSynthesizer.stop()
                                break
                            }
                        }
                    }
                    try {
                        var result = speechSynthesizer.speak(request)
                        // One short retry for transient audio focus or timeout issues, while still moving.
                        if (result is SpeakResult.Failed && (result.reason == "audio_focus_unavailable" || result.reason == "tts_timeout") &&
                            navigationActive && vehicleMoving
                        ) {
                            delay(500)
                            result = speechSynthesizer.speak(request)
                        }
                        if (result is SpeakResult.Interrupted && navigationActive && !vehicleMoving) {
                            interruptedByStop = true
                        }
                        status = when (result) {
                            is SpeakResult.Completed -> { deliveredAt = time.nowMillis(); "SPOKEN" }
                            is SpeakResult.Interrupted -> "INTERRUPTED"
                            is SpeakResult.Failed -> {
                                lastVoiceNotice = when {
                                    result.reason.startsWith("language_unavailable") -> "Voz indisponível para ${request.language} no motor TTS do dispositivo."
                                    result.reason == "audio_focus_unavailable" -> "Foco de áudio indisponível; aviso não reproduzido."
                                    else -> "Falha do motor TTS (${result.reason})."
                                }
                                "FAILED:${result.reason}"
                            }
                        }
                    } finally {
                        stopWatcher.cancel()
                        copilotEngine.onSpeechFinished()
                    }
                }
                // If the vehicle stopped mid-sentence, retry this route guidance when it moves again.
                if (interruptedByStop && !request.isStaleAt(currentProgressMeters)) {
                    copilotEngine.queue.enqueue(request)
                }
                runCatching { db.voiceDao().insert(voiceEntity(request, status, deliveredAt)) }
                runCatching { onAnnouncementSpoken?.invoke(request) }
                // Give real navigation guidance breathing room between utterances instead of
                // draining the queue back-to-back.
                delay(if (status == "SPOKEN" || status.startsWith("INTERRUPTED")) 800L else 120L)
            }
        }
    }

    private fun voiceEntity(request: SpeechRequest, status: String, deliveredAt: Long?): VoiceAnnouncementEntity {
        val progressAtLog = currentProgressMeters
        return VoiceAnnouncementEntity(
            tripId = currentTripId, routeGeneration = request.routeGeneration, targetType = request.targetType.name,
            targetId = request.targetId, stage = request.stage.name, category = request.category.name,
            priority = request.priority.name, language = request.language, text = request.text,
            createdAtMillis = request.createdAtMillis, progressMeters = progressAtLog,
            scheduledDistanceMeters = request.scheduledDistanceMeters, deliveredAtMillis = deliveredAt, status = status,
        )
    }

    // ------------------------------------------------------------------ persistence helpers for trips

    suspend fun persistTripReport(report: TripReport, notes: String? = null) {
        val sharp = report.curveRecords.count { it.category == com.roadcopilot.curve.CurveCategory.SHARP || it.category == com.roadcopilot.curve.CurveCategory.VERY_SHARP }
        runCatching {
            val curvesJson = buildJsonArray {
                report.curveRecords.forEach { c ->
                    addJsonObject {
                        put("curveId", c.curveId); put("category", c.category.name); put("direction", c.direction.name)
                        c.entrySpeedKmh?.let { put("entrySpeedKmh", it) }; c.exitSpeedKmh?.let { put("exitSpeedKmh", it) }
                        c.minSpeedKmh?.let { put("minSpeedKmh", it) }; c.maxLateralAccelMps2?.let { put("maxLateralAccelMps2", it) }
                        put("brakedBeforeEntry", c.brakedBeforeEntry); put("acceleratedAfterExit", c.acceleratedAfterExit)
                        c.durationSeconds?.let { put("durationSeconds", it) }; put("warnedInAdvance", c.warnedInAdvance)
                        c.announcementDistanceMeters?.let { put("announcementDistanceMeters", it) }
                    }
                }
            }.toString()
            val speedJson = buildJsonArray {
                report.speedDistribution.forEach { b -> addJsonObject { put("label", b.label); put("durationMs", b.durationMs) } }
            }.toString()
            val profilesJson = buildJsonArray {
                report.profileSegments.forEach { p ->
                    addJsonObject { put("profileId", p.profileId); put("profileType", p.profileType?.name); put("startedAtMillis", p.startedAtMillis); p.endedAtMillis?.let { put("endedAtMillis", it) } }
                }
            }.toString()
            val trackJson = buildJsonArray {
                report.track.forEach { t -> addJsonObject { put("lat", t.latitude); put("lon", t.longitude); t.speedKmh?.let { put("speedKmh", it) }; put("timestampMillis", t.timestampMillis) } }
            }.toString()
            db.tripDao().upsertTrip(
                TripEntity(
                    id = report.tripId, vehicleId = report.vehicleId, routeId = report.routeId, startedAt = report.startedAtMillis,
                    endedAt = report.endedAtMillis, totalDurationMs = report.totalDurationMs, movingDurationMs = report.movingDurationMs,
                    distanceMeters = report.distanceMeters, averageSpeedKmh = report.averageSpeedKmh, maxSpeedKmh = report.maxSpeedKmh,
                    fuelConsumedLiters = report.fuelConsumedLiters, averageConsumptionL100 = report.averageConsumptionL100,
                    fuelCost = report.fuelCost, elevationGainMeters = report.elevationGainMeters, elevationLossMeters = report.elevationLossMeters,
                    curveCount = report.curveCount, sharpCurveCount = sharp, hazardCount = report.hazardCount,
                    brakingEvents = report.smoothness.hardBrakeCount, accelerationEvents = report.smoothness.harshAccelCount,
                    averageRpm = report.averageRpm, highRpmDurationMs = report.highRpmDurationMs, gearChanges = report.gearChanges,
                    recommendedGearChanges = report.recommendedGearChanges, activeProfileId = report.activeProfileId, notes = notes,
                    curvesJson = curvesJson, speedDistributionJson = speedJson, profileSegmentsJson = profilesJson, trackJson = trackJson,
                    excludedFromLearning = runCatching { db.tripDao().getTrip(report.tripId)?.excludedFromLearning }.getOrNull() ?: false,
                ),
            )
            if (report.events.isNotEmpty()) {
                db.tripDao().insertEvents(report.events.map { e ->
                    TripEventEntity(
                        tripId = report.tripId, type = e.type.name, timestampMillis = e.timestampMillis, latitude = e.latitude, longitude = e.longitude,
                        severity = e.severity.name, value = e.value, unit = e.unit, profileId = e.profileId,
                        detailsJson = if (e.details.isEmpty()) null else buildJsonObject { e.details.forEach { (k, v) -> put(k, v) } }.toString(),
                    )
                })
            }
            if (report.curveRecords.isNotEmpty()) {
                db.tripDao().insertCurveRecords(report.curveRecords.map { c ->
                    TripCurveRecordEntity(
                        tripId = report.tripId, curveId = c.curveId, category = c.category.name, direction = c.direction.name,
                        entrySpeedKmh = c.entrySpeedKmh, exitSpeedKmh = c.exitSpeedKmh, minSpeedKmh = c.minSpeedKmh,
                        maxLateralAccelMps2 = c.maxLateralAccelMps2, brakedBeforeEntry = c.brakedBeforeEntry,
                        acceleratedAfterExit = c.acceleratedAfterExit, durationSeconds = c.durationSeconds,
                        warnedInAdvance = c.warnedInAdvance, announcementDistanceMeters = c.announcementDistanceMeters,
                        profileId = c.profileId, timestampMillis = c.timestampMillis,
                    )
                })
            }
            val segments = db.tripProfileDao().getForTrip(report.tripId)
            if (segments.isEmpty() && report.profileSegments.isNotEmpty()) {
                report.profileSegments.forEach { s ->
                    db.tripProfileDao().insert(TripProfileSegmentEntity(tripId = report.tripId, profileId = s.profileId, profileType = s.profileType?.name, startedAtMillis = s.startedAtMillis, endedAtMillis = s.endedAtMillis))
                }
            } else {
                db.tripProfileDao().closeOpenSegments(report.tripId, report.endedAtMillis)
            }
        }
    }

    suspend fun persistGearRecommendation(rec: com.roadcopilot.gear.GearRecommendation, tripId: String?, voiceDelivered: Boolean) {
        runCatching {
            db.gearDao().insertRecommendation(
                com.roadcopilot.database.GearRecommendationEntity(
                    recommendationId = rec.recommendationId, tripId = tripId, timestampMillis = rec.timestampMillis,
                    currentGear = rec.currentGear, suggestedGear = rec.suggestedGear, currentRpm = rec.currentRpm,
                    predictedRpm = rec.predictedRpm, currentSpeedKmh = rec.currentSpeedKmh, engineLoadPercent = rec.engineLoadPercent,
                    type = rec.type.name, confidence = rec.confidence, reasonKey = rec.reasonKey, reasonPt = rec.reasonPt,
                    reasonEn = rec.reasonEn, profileId = rec.profileId, associatedCurveId = rec.associatedCurveId, voiceDelivered = voiceDelivered,
                ),
            )
        }
    }

    suspend fun persistGearShiftEvent(event: com.roadcopilot.database.GearShiftEventEntity) { runCatching { db.gearDao().insertShiftEvent(event) } }
}
