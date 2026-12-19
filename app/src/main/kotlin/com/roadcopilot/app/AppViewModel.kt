package com.roadcopilot.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.roadcopilot.copilot.AnnouncementCategory
import com.roadcopilot.copilot.AnnouncementPriority
import com.roadcopilot.copilot.AnnouncementStage
import com.roadcopilot.copilot.SpeechRequest
import com.roadcopilot.copilot.SpeechTargetType
import com.roadcopilot.app.intelligence.IntelligenceLiveState
import com.roadcopilot.app.ui.formatDistance
import com.roadcopilot.database.DiagnosticCodeEntity
import com.roadcopilot.database.DriverLearningEntity
import com.roadcopilot.database.RoadMemoryFeatureEntity
import com.roadcopilot.database.RoadMemorySegmentEntity
import com.roadcopilot.database.TripReplayEntity
import com.roadcopilot.database.VehicleCalibrationEntity
import com.roadcopilot.intelligence.CalibrationProposal
import com.roadcopilot.intelligence.CoDriverSimulatorConfig
import com.roadcopilot.intelligence.DriverLearningData
import com.roadcopilot.intelligence.SimulationResult
import com.roadcopilot.intelligence.TripReplay
import com.roadcopilot.intelligence.VehicleCalibrationData
import com.roadcopilot.road.RouteAnalysisRequest
import com.roadcopilot.road.RouteAnalyzer
import com.roadcopilot.database.DiagnosticSessionEntity
import com.roadcopilot.database.ObdConnectionEventEntity
import com.roadcopilot.database.RouteEntity
import com.roadcopilot.database.TripEntity
import com.roadcopilot.database.VehicleEntity
import com.roadcopilot.database.VehicleHealthAlertEntity
import com.roadcopilot.database.VehicleProfileEntity
import com.roadcopilot.database.VoiceAnnouncementEntity
import com.roadcopilot.gear.GearAdvisorResult
import com.roadcopilot.health.DiagnosticReport
import com.roadcopilot.network.Place
import com.roadcopilot.offlinemaps.CreateRegionRequest
import com.roadcopilot.offlinemaps.EuropePackCatalog
import com.roadcopilot.offlinemaps.RegionPlan
import com.roadcopilot.profile.ProfileConfiguration
import com.roadcopilot.profile.ProfileType
import com.roadcopilot.profile.DrivingProfile
import com.roadcopilot.routing.RoutingProfile
import com.roadcopilot.profile.DrivingProfiles
import com.roadcopilot.profile.BuiltInProfiles
import com.roadcopilot.settings.AppSettings
import com.roadcopilot.settings.LanguageCatalog
import com.roadcopilot.tts.TtsState
import com.roadcopilot.vehicle.AdapterInfo
import com.roadcopilot.vehicle.ObdConnectionStatus
import com.roadcopilot.vehicle.ParameterId
import com.roadcopilot.vehicle.SpeedState
import com.roadcopilot.vehicle.TelemetrySample
import com.roadcopilot.vehicle.VehicleConfig
import com.roadcopilot.vehicle.VehicleCatalogEntry
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AppViewModel @Inject constructor(
    application: Application,
    val container: AppContainer,
    val nav: com.roadcopilot.app.navigation.NavigationSessionManager,
) : AndroidViewModel(application) {
    private val db = container.db
    val settings: StateFlow<AppSettings> = container.settingsRepository.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val navUi = nav.ui
    val samples: StateFlow<Map<ParameterId, TelemetrySample>> = container.telemetrySamples
    val speedState: StateFlow<SpeedState> = container.speedStateFlow
    val obdStatus: StateFlow<ObdConnectionStatus> = container.obdStatusFlow
    val adapterInfo: StateFlow<AdapterInfo?> = container.adapterInfoFlow
    val tripFuelLiters: StateFlow<Double?> = container.tripFuelLitersFlow
    val averageConsumption: StateFlow<Double?> = container.averageConsumptionFlow
    val activeProfile: StateFlow<DrivingProfile> = container.profileEngine.active
    val customProfiles: StateFlow<List<DrivingProfile>> = container.customProfiles
    val gearResult: StateFlow<GearAdvisorResult?> = container.gearResult
    val ttsState: StateFlow<TtsState> = container.speechSynthesizer.state
    val simulationActive: StateFlow<Boolean> = container.simulationActive

    val activeVehicleId: StateFlow<String> = settings.map { it.activeVehicleId }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.Eagerly, "default")
    val trips: StateFlow<List<TripEntity>> = db.tripDao().observeTrips().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val savedRoutes: StateFlow<List<RouteEntity>> = db.routeDao().observeRoutes().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val offlineRegions = container.offlineRegionManager.observeRegions().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val autoRegionStatus: StateFlow<String?> = container.autoRegionDownloader.status
    val voiceLog: StateFlow<List<VoiceAnnouncementEntity>> = db.voiceDao().observeRecent(60).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val vehicles: StateFlow<List<VehicleEntity>> = db.vehicleDao().observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val alerts: StateFlow<List<VehicleHealthAlertEntity>> = activeVehicleId.flatMapLatest { id -> db.healthDao().observeAlerts(id, 100) }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val sessions: StateFlow<List<DiagnosticSessionEntity>> = db.diagnosticDao().observeSessions(20).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val codes: StateFlow<List<DiagnosticCodeEntity>> = activeVehicleId.flatMapLatest { id -> db.diagnosticDao().observeCodes(id) }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val connectionEvents: StateFlow<List<ObdConnectionEventEntity>> = db.healthDao().observeConnectionEvents(40).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val vehicleProfiles: StateFlow<List<VehicleProfileEntity>> = activeVehicleId.flatMapLatest { id -> db.vehicleProfileDao().observeForVehicle(id) }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val allVehicleProfiles: StateFlow<List<VehicleProfileEntity>> = db.vehicleProfileDao().observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val profiles: StateFlow<List<DrivingProfile>> = combine(activeProfile, customProfiles) { _, custom -> mergedProfiles(custom) }.stateIn(
        viewModelScope, SharingStarted.Eagerly, DrivingProfiles.builtIns(),
    )
    val voiceAnnouncementsForUi: StateFlow<List<VoiceAnnouncementEntity>> = voiceLog

    // Advanced intelligence state flows
    val intelligenceLive: StateFlow<IntelligenceLiveState> = container.intelligence.live
    val predictiveRisks: StateFlow<List<com.roadcopilot.intelligence.PredictiveRisk>> = container.intelligence.currentRisks
    val calibrationProposal: StateFlow<CalibrationProposal?> = container.intelligence.calibrationProposal
    val simulatorResult: StateFlow<SimulationResult?> = container.intelligence.simulatorResult
    val simulatorBusy: StateFlow<Boolean> = container.intelligence.simulatorBusy
    val learningExport: StateFlow<String?> = container.intelligence.learningExport
    val intelligenceMessage: StateFlow<String?> = container.intelligence.message
    val learningRows: StateFlow<List<DriverLearningEntity>> = db.intelligenceDao().observeLearning().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val calibrationRows: StateFlow<List<VehicleCalibrationEntity>> = db.intelligenceDao().observeCalibrations().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val memoryFeatureRows: StateFlow<List<RoadMemoryFeatureEntity>> = db.intelligenceDao().observeMemoryFeatures().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val memorySegmentRows: StateFlow<List<RoadMemorySegmentEntity>> = db.intelligenceDao().observeMemorySegments().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val replays: StateFlow<List<TripReplayEntity>> = db.intelligenceDao().observeReplays().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val _selectedReplay = MutableStateFlow<TripReplay?>(null)
    val selectedReplay: StateFlow<TripReplay?> = _selectedReplay.asStateFlow()

    private fun mergedProfiles(custom: List<DrivingProfile>): List<DrivingProfile> {
        val builtIns = DrivingProfiles.builtIns().map { factory -> custom.firstOrNull { it.profileId == factory.profileId } ?: factory }
        return builtIns + custom.filter { it.profileId !in BuiltInProfiles.BUILT_IN_IDS }
    }

    private val _searchResults = MutableStateFlow<List<Place>>(emptyList())
    val searchResults: StateFlow<List<Place>> = _searchResults.asStateFlow()
    private val _searching = MutableStateFlow(false)
    val searching: StateFlow<Boolean> = _searching.asStateFlow()
    private val _plannerOriginResults = MutableStateFlow<List<Place>>(emptyList())
    val plannerOriginResults: StateFlow<List<Place>> = _plannerOriginResults.asStateFlow()
    private val _plannerDestinationResults = MutableStateFlow<List<Place>>(emptyList())
    val plannerDestinationResults: StateFlow<List<Place>> = _plannerDestinationResults.asStateFlow()
    private val _plannerSearching = MutableStateFlow(false)
    val plannerSearching: StateFlow<Boolean> = _plannerSearching.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()
    private val _diagnosticReport = MutableStateFlow<DiagnosticReport?>(null)
    val diagnosticReport: StateFlow<DiagnosticReport?> = _diagnosticReport.asStateFlow()
    private val _diagnosticBusy = MutableStateFlow(false)
    val diagnosticBusy: StateFlow<Boolean> = _diagnosticBusy.asStateFlow()
    private val _ttsLanguageAvailable = MutableStateFlow<Boolean?>(null)
    val ttsLanguageAvailable: StateFlow<Boolean?> = _ttsLanguageAvailable.asStateFlow()
    private val _regionPlan = MutableStateFlow<RegionPlan?>(null)
    val regionPlan: StateFlow<RegionPlan?> = _regionPlan.asStateFlow()
    private val _regionBusy = MutableStateFlow(false)
    val regionBusy: StateFlow<Boolean> = _regionBusy.asStateFlow()

    fun consumeMessage() { _message.value = null }

    private fun toast(text: String) { _message.value = text }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch {
            container.settingsRepository.update(transform)
            if (transform(settings.value).developerMode) {
                // Developer settings changes may switch telemetry backend; container reacts via settings flow.
            }
        }
    }

    /** Changes the app UI/routing/search language and aligns the active voice profile language. */
    fun setAppLanguage(tag: String) {
        val normalized = LanguageCatalog.normalize(tag)
        viewModelScope.launch {
            container.settingsRepository.update { it.copy(appLanguage = normalized) }
            runCatching {
                container.updateActiveProfileConfiguration { cfg ->
                    cfg.copy(voice = cfg.voice.copy(language = normalized, voiceName = null))
                }
            }
            checkVoiceLanguage()
        }
    }

    fun search(query: String) {
        viewModelScope.launch {
            _searching.value = true
            nav.search(query)
                .onSuccess { _searchResults.value = it; if (it.isEmpty()) toast("Nenhum local encontrado.") }
                .onFailure { _searchResults.value = emptyList(); toast(it.message ?: "Falha na pesquisa.") }
            _searching.value = false
        }
    }

    fun clearSearch() { _searchResults.value = emptyList(); _searching.value = false }

    fun planRoute(place: Place) {
        viewModelScope.launch {
            _searchResults.value = emptyList()
            nav.planRoute(place.point, place.displayName.substringBefore(",").ifBlank { place.displayName })
        }
    }

    fun planRouteToCurrentMapCenter(point: com.roadcopilot.geo.GeoPoint, name: String = "Destino selecionado") {
        viewModelScope.launch { nav.planRoute(point, name) }
    }

    fun planPedestrianRoute(place: Place) {
        viewModelScope.launch {
            _searchResults.value = emptyList()
            nav.planRoute(
                place.point,
                place.displayName.substringBefore(",").ifBlank { place.displayName },
                profileOverride = RoutingProfile.FOOT,
            )
        }
    }

    fun planPedestrianRouteToPoint(point: com.roadcopilot.geo.GeoPoint, name: String = "Destino selecionado") {
        viewModelScope.launch { nav.planRoute(point, name, profileOverride = RoutingProfile.FOOT) }
    }

    fun planRouteFromTo(
        origin: com.roadcopilot.geo.GeoPoint, originName: String,
        destination: com.roadcopilot.geo.GeoPoint, destinationName: String,
    ) {
        viewModelScope.launch { nav.planRoute(destination, destinationName, originOverride = origin, originNameOverride = originName) }
    }

    fun replanCurrentRoute() = nav.replanCurrentRoute()

    fun updateRouteEndpoints(
        origin: com.roadcopilot.geo.GeoPoint? = null, originName: String? = null,
        destination: com.roadcopilot.geo.GeoPoint? = null, destinationName: String? = null,
    ) {
        nav.updateRouteEndpoints(origin, originName, destination, destinationName)
    }

    fun setRouteOriginToCurrentGps() = nav.updateRouteOriginToCurrentGps()

    fun searchPlannerOrigin(query: String) {
        viewModelScope.launch {
            _plannerSearching.value = true
            _plannerDestinationResults.value = emptyList()
            nav.search(query)
                .onSuccess { _plannerOriginResults.value = it; if (it.isEmpty()) toast("Nenhum local encontrado.") }
                .onFailure { _plannerOriginResults.value = emptyList(); toast(it.message ?: "Falha na pesquisa.") }
            _plannerSearching.value = false
        }
    }

    fun searchPlannerDestination(query: String) {
        viewModelScope.launch {
            _plannerSearching.value = true
            _plannerOriginResults.value = emptyList()
            nav.search(query)
                .onSuccess { _plannerDestinationResults.value = it; if (it.isEmpty()) toast("Nenhum local encontrado.") }
                .onFailure { _plannerDestinationResults.value = emptyList(); toast(it.message ?: "Falha na pesquisa.") }
            _plannerSearching.value = false
        }
    }

    fun clearPlannerSearch() {
        _plannerOriginResults.value = emptyList()
        _plannerDestinationResults.value = emptyList()
        _plannerSearching.value = false
    }

    fun startNavigation() {
        viewModelScope.launch {
            val savedId = navUi.value.plannedSavedRouteId
            val entity = savedId?.let { runCatching { db.routeDao().getRoute(it) }.getOrNull() }
            if (entity != null) nav.startSavedRoute(entity) else nav.startNavigation()
        }
    }
    fun stopNavigation() { nav.stopNavigation() }
    fun selectRoute(index: Int) = nav.selectPlannedRoute(index)

    fun switchProfile(profileId: String) { viewModelScope.launch { container.switchProfileById(profileId) } }

    fun duplicateProfile(sourceId: String, name: String) {
        viewModelScope.launch {
            val source = profiles.value.firstOrNull { it.profileId == sourceId } ?: return@launch
            val copy = container.duplicateProfile(source, name)
            container.switchProfile(copy)
            toast("Perfil duplicado: ${copy.name}")
        }
    }

    fun deleteProfile(profileId: String) {
        viewModelScope.launch {
            if (container.deleteCustomProfile(profileId)) toast("Perfil eliminado.") else toast("Os perfis integrados não podem ser eliminados.")
        }
    }

    fun resetProfile(profileId: String) {
        viewModelScope.launch {
            val reset = container.resetProfile(profileId)
            toast(if (reset != null) "Perfil reposto: ${reset.name}" else "Perfil não encontrado.")
        }
    }

    fun updateActiveProfileConfiguration(transform: (ProfileConfiguration) -> ProfileConfiguration) {
        viewModelScope.launch { container.updateActiveProfileConfiguration(transform) }
    }

    fun connectObd() { viewModelScope.launch { container.connectObd().onSuccess { toast(it) }.onFailure { toast(it.message ?: "Falha na ligação OBD-II.") } } }
    fun disconnectObd() { viewModelScope.launch { container.disconnectObd(); toast("Adaptador OBD-II desligado.") } }

    fun runDiagnostics() {
        viewModelScope.launch {
            _diagnosticBusy.value = true
            runCatching { container.healthManager.runDiagnostics(container.activeVehicleId) }
                .onSuccess {
                    _diagnosticReport.value = it
                    if (it.notes.isNotEmpty()) toast(it.notes.joinToString(" "))
                    runCatching {
                        val vehicle = container.activeVehicleConfig()
                        container.intelligence.refreshPredictiveRisks(container.activeVehicleId, vehicle)
                    }
                }
                .onFailure { toast(it.message ?: "Falha no diagnóstico.") }
            _diagnosticBusy.value = false
        }
    }

    fun clearDiagnosticCodes(confirmed: Boolean) {
        viewModelScope.launch {
            runCatching { container.healthManager.clearDiagnosticCodes(container.activeVehicleId, confirmed) }
                .onSuccess { ok -> toast(if (ok) "Códigos de diagnóstico limpos." else "Não foi possível limpar os códigos."); if (ok) runDiagnostics() }
                .onFailure { toast(it.message ?: "Limpeza não realizada.") }
        }
    }

    fun addMaintenanceNote(note: String) {
        viewModelScope.launch { container.healthManager.addMaintenanceNote(container.activeVehicleId, note); toast("Nota registada.") }
    }

    fun saveVehicle(vehicle: VehicleEntity, config: VehicleConfig?) {
        viewModelScope.launch {
            container.saveVehicle(vehicle, config)
            toast("Veículo guardado.")
        }
    }

    fun selectVehicle(vehicleId: String, replanIfPlanned: Boolean = false) {
        viewModelScope.launch {
            container.db.vehicleDao().clearDefaults(); container.db.vehicleDao().setDefault(vehicleId)
            container.settingsRepository.update { it.copy(activeVehicleId = vehicleId) }
            container.activeVehicleId = vehicleId
            runCatching { container.activeVehicleConfig() }
            if (replanIfPlanned) nav.replanCurrentRoute()
        }
    }

    fun setRouteStrategy(strategy: com.roadcopilot.routing.RouteStrategy, replanIfPlanned: Boolean = false) {
        viewModelScope.launch {
            container.settingsRepository.update { it.copy(routeStrategy = strategy.name) }
            if (replanIfPlanned) nav.replanCurrentRoute()
        }
    }

    /**
     * Explicit diagnostic voice preview from the settings screen, never an automatic announcement.
     * It is blocked during active navigation so it cannot contend with scheduled guidance.
     */
    fun testVoice(text: String) {
        if (container.navigationActive) {
            toast("Termine a navegação antes de testar a voz.")
            return
        }
        viewModelScope.launch {
            val policy = container.activePolicy
            val request = SpeechRequest(
                id = 0L, routeGeneration = 0L, category = AnnouncementCategory.TRIP_INFO, priority = AnnouncementPriority.INFO_VEHICLE_UPDATE,
                stage = AnnouncementStage.INFO, targetType = SpeechTargetType.INFO, targetId = "voice-test", text = text,
                language = policy.language, speechRate = policy.speechRate, voiceName = policy.voiceName,
                createdAtMillis = container.time.nowMillis(),
            )
            if (!settings.value.voiceOutputEnabled) { toast("A saída de voz está desativada nas definições."); return@launch }
            val result = container.speechSynthesizer.speak(request)
            _ttsLanguageAvailable.value = runCatching { container.speechSynthesizer.isLanguageAvailable(policy.language) }.getOrDefault(false)
            toast(
                when (result) {
                    is com.roadcopilot.tts.SpeakResult.Completed -> "Voz reproduzida (${policy.language})."
                    is com.roadcopilot.tts.SpeakResult.Interrupted -> "Reprodução interrompida."
                    is com.roadcopilot.tts.SpeakResult.Failed -> "Falha de voz: ${result.reason}"
                },
            )
        }
    }

    fun checkVoiceLanguage() {
        viewModelScope.launch {
            val language = container.activePolicy.language
            _ttsLanguageAvailable.value = runCatching { container.speechSynthesizer.isLanguageAvailable(language) }.getOrDefault(false)
        }
    }

    fun startSavedRoute(entity: RouteEntity) { viewModelScope.launch { nav.startSavedRoute(entity) } }
    fun loadSavedRoute(entity: RouteEntity) { viewModelScope.launch { nav.loadSavedRouteForPlanning(entity) } }

    fun saveCurrentRoute(name: String?) {
        viewModelScope.launch {
            nav.saveCurrentRoute(name)
                .onSuccess { toast("Rota guardada: ${it.name ?: it.destinationName ?: "rota"}.") }
                .onFailure { toast(it.message ?: "Não foi possível guardar a rota.") }
        }
    }

    fun importGpx(uri: android.net.Uri) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    container.context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: error("Não foi possível abrir o ficheiro GPX.")
                }
            }.mapCatching { xml -> nav.importGpxRoute(xml, uri.lastPathSegment).getOrThrow() }
                .onSuccess { toast("Rota GPX importada: ${it.name ?: "rota"} (${formatDistance(it.distanceMeters)}).") }
                .onFailure { toast("Falha ao importar GPX: ${it.message ?: "ficheiro inválido"}") }
        }
    }

    fun exportRouteGpx(entity: RouteEntity, uri: android.net.Uri) {
        viewModelScope.launch {
            runCatching {
                val xml = nav.exportSavedRouteGpx(entity).getOrThrow()
                withContext(Dispatchers.IO) {
                    container.context.contentResolver.openOutputStream(uri)?.use { out -> out.write(xml.toByteArray(Charsets.UTF_8)) }
                        ?: error("Não foi possível criar o ficheiro GPX.")
                }
            }.onSuccess { toast("Rota exportada em GPX.") }
                .onFailure { toast("Falha ao exportar GPX: ${it.message}") }
        }
    }

    fun addVehicleFromCatalog(entry: VehicleCatalogEntry) {
        viewModelScope.launch {
            val id = "catalog-" + entry.id
            val existing = db.vehicleDao().getById(id)
            if (existing != null) {
                selectVehicle(id)
                toast("Veículo já existente selecionado: ${existing.name}.")
                return@launch
            }
            val now = container.time.nowMillis()
            val vehicle = VehicleEntity(
                id = id, name = entry.displayName, make = entry.make, model = entry.model,
                year = entry.yearFrom, isDefault = true, createdAt = now,
            )
            val profileId = "profile-$id"
            val config = entry.toConfig(profileId, entry.displayName)
            container.saveVehicle(vehicle, config, "Perfil de catálogo")
            runCatching { container.activeVehicleConfig() }
            toast("Veículo adicionado: ${entry.displayName}.")
        }
    }

    fun deleteVehicle(vehicle: VehicleEntity) {
        viewModelScope.launch {
            val ok = runCatching { container.deleteVehicle(vehicle.id) }.getOrDefault(false)
            toast(if (ok) "Veículo eliminado." else "Não é possível eliminar o veículo ativo ou predefinido.")
        }
    }

    fun deleteSavedRoute(entity: RouteEntity) {
        viewModelScope.launch {
            runCatching {
                db.routeDao().deleteRoadSegments(entity.id); db.routeDao().deleteCurves(entity.id); db.routeDao().deleteHazards(entity.id)
                db.routeDao().deleteRoute(entity.id)
                container.snapshotStore.snapshotFile(entity.id).delete()
                container.snapshotStore.corridorFile(entity.id).delete()
            }
            toast("Rota guardada eliminada.")
        }
    }

    fun updateSimulatedSpeed(kmh: Double) = nav.updateSimulatedSpeed(kmh)
    fun setManualGear(gear: Int?) = nav.setManualGear(gear)

    // ------------------------------------------------------------------ offline regions

    fun planRegion(request: CreateRegionRequest): RegionPlan {
        val plan = container.offlineRegionManager.plan(request, settings.value)
        _regionPlan.value = plan
        return plan
    }

    fun createRegion(request: CreateRegionRequest) {
        viewModelScope.launch {
            _regionBusy.value = true
            container.offlineRegionManager.createRegion(request, settings.value)
                .onSuccess { toast("Descarga iniciada: ${it.name}. Pode acompanhar o progresso em Mapas offline.") }
                .onFailure { toast(it.message ?: "Não foi possível criar a região.") }
            _regionBusy.value = false
        }
    }

    fun createCorridorForPlannedRoute(name: String, bufferMeters: Double, includeMapTiles: Boolean) {
        val route = navUi.value.route ?: navUi.value.plannedRoutes.firstOrNull()
        if (route == null) { toast("Calcule primeiro uma rota no ecrã Navegação."); return }
        createRegion(
            CreateRegionRequest(
                name = name.ifBlank { "Corredor para ${navUi.value.destinationName ?: "destino"}" },
                includeMapTiles = includeMapTiles, requestedMinZoom = 8, requestedMaxZoom = 14,
                tileSourceId = settings.value.tileSourceId, corridorRouteGeometry = route.geometry, corridorBufferMeters = bufferMeters,
            ),
        )
    }

    fun pauseRegion(regionId: String) { viewModelScope.launch { container.offlineRegionManager.pauseRegion(regionId) } }
    fun resumeRegion(regionId: String) { viewModelScope.launch { container.offlineRegionManager.resumeRegion(regionId) } }
    fun cancelRegion(regionId: String) { viewModelScope.launch { container.offlineRegionManager.cancelRegion(regionId) } }
    fun retryRegion(regionId: String) { viewModelScope.launch { runCatching { container.offlineRegionManager.retryRegion(regionId) }.onFailure { toast(it.message ?: "Não foi possível reiniciar a descarga.") } } }
    fun updateRegion(regionId: String) { viewModelScope.launch { runCatching { container.offlineRegionManager.updateRegion(regionId) }.onSuccess { toast("Atualização iniciada.") }.onFailure { toast(it.message ?: "Não foi possível atualizar a região.") } } }
    fun deleteRegion(regionId: String) { viewModelScope.launch { container.offlineRegionManager.deleteRegion(regionId); toast("Região eliminada.") } }
    fun downloadNationalPack(regionId: String, rally: Boolean = false) {
        viewModelScope.launch {
            val spec = EuropePackCatalog.forRegionId(regionId) ?: run { toast("Mapa europeu desconhecido."); return@launch }
            _regionBusy.value = true
            val url = EuropePackCatalog.packUrl(spec, settings.value, rally)
            val label = if (rally) "${spec.name} (rally)" else spec.name
            container.offlineRegionManager.nationalPackManager.startDownload(regionId, label, url, includesTracks = rally)
                .onSuccess { toast("Descarga do mapa $label iniciada.") }
                .onFailure { toast(it.message ?: "Não foi possível iniciar a descarga do mapa ${spec.name}.") }
            _regionBusy.value = false
        }
    }
    fun enqueueRegionAutoUpdates() { viewModelScope.launch { val n = container.offlineRegionManager.enqueueAutoUpdates(); toast(if (n > 0) "$n região(ões) em atualização." else "Nenhuma região desatualizada com atualização automática.") } }
    fun checkAutoRegionNow() { container.autoRegionDownloader.triggerNow() }

    // ------------------------------------------------------------------ advanced intelligence actions

    fun consumeIntelligenceMessage() { container.intelligence.consumeMessage() }

    fun learningData(vehicleId: String, profileId: String): DriverLearningData =
        container.intelligence.driverLearning.statsFor(vehicleId, profileId)

    fun calibrationData(vehicleId: String): VehicleCalibrationData =
        container.intelligence.vehicleLearning.snapshot(vehicleId)

    fun resetLearningForActiveVehicle() {
        viewModelScope.launch { container.intelligence.resetLearningForVehicle(activeVehicleId.value) }
    }

    fun resetLearningForActiveDriver() {
        viewModelScope.launch { container.intelligence.resetLearningForDriver(activeProfile.value.profileId) }
    }

    fun deleteAllLearning() {
        viewModelScope.launch { container.intelligence.deleteAllLearning() }
    }

    fun exportLearning() {
        viewModelScope.launch {
            val text = container.intelligence.exportLearningJson(activeVehicleId.value)
            toast(if (text.length > 2) "Dados de aprendizagem exportados (${text.length} caracteres)." else "Ainda não existem dados de aprendizagem para exportar.")
        }
    }

    fun clearLearningExport() { container.intelligence.clearLearningExport() }

    fun setTripExcludedFromLearning(tripId: String, excluded: Boolean) {
        viewModelScope.launch {
            runCatching {
                db.tripDao().updateExcludedFromLearning(tripId, excluded)
                container.intelligence.rebuildLearning()
            }.onSuccess { toast(if (excluded) "Viagem excluída da aprendizagem." else "Viagem incluída na aprendizagem.") }
                .onFailure { toast("Não foi possível atualizar a viagem: ${it.message}") }
        }
    }

    fun refreshCalibrationProposal() {
        viewModelScope.launch {
            runCatching {
                val vehicle = container.activeVehicleConfig()
                container.intelligence.calibrationProposal(activeVehicleId.value, vehicle)
            }.onFailure { toast("Não foi possível calcular a proposta de calibração.") }
        }
    }

    fun applyCalibration(confirmed: Boolean) {
        viewModelScope.launch {
            if (!confirmed) return@launch
            runCatching {
                val vehicle = container.activeVehicleConfig()
                val proposal = calibrationProposal.value ?: container.intelligence.calibrationProposal(activeVehicleId.value, vehicle)
                val updated = container.intelligence.applyCalibration(vehicle, proposal, confirmed = true)
                if (updated == vehicle) {
                    toast(if (!proposal.ready) "Calibração ainda em aprendizagem." else "Sem alterações para aplicar.")
                    return@launch
                }
                val entity = db.vehicleDao().getById(activeVehicleId.value) ?: run {
                    toast("Veículo ativo não encontrado."); return@launch
                }
                val existingProfile = db.vehicleProfileDao().getLatestForVehicle(activeVehicleId.value)
                container.saveVehicle(entity, updated.copy(id = existingProfile?.profileId ?: updated.id), existingProfile?.name)
                container.intelligence.calibrationProposal(activeVehicleId.value, updated)
                toast("Calibração aplicada ao veículo (confirmada pelo utilizador).")
            }.onFailure { toast("Falha ao aplicar calibração: ${it.message}") }
        }
    }

    fun resetCalibration() {
        viewModelScope.launch { container.intelligence.resetCalibration(activeVehicleId.value) }
    }

    fun refreshPredictiveRisksNow() {
        viewModelScope.launch {
            runCatching {
                val vehicle = container.activeVehicleConfig()
                container.intelligence.refreshPredictiveRisks(activeVehicleId.value, vehicle)
            }.onFailure { toast("Não foi possível atualizar os riscos preditivos.") }
        }
    }

    fun acknowledgeRisk(id: String) {
        viewModelScope.launch {
            container.intelligence.acknowledgeRisk(id)
            val vehicle = runCatching { container.activeVehicleConfig() }.getOrNull()
            if (vehicle != null) container.intelligence.refreshPredictiveRisks(activeVehicleId.value, vehicle)
        }
    }

    fun addRoadMemoryNote(text: String) {
        viewModelScope.launch {
            val point = nav.currentPoint()
            if (point == null) { toast("Sem posição atual para registar a nota."); return@launch }
            val ok = container.intelligence.addUserNote(point.latitude, point.longitude, text, null, container.time.nowMillis())
            toast(if (ok) "Nota registada na memória local." else "A nota é demasiado curta.")
        }
    }

    fun dismissRoadMemory(id: String, dismissed: Boolean) {
        viewModelScope.launch { container.intelligence.dismissMemoryEntry(id, dismissed) }
    }

    fun deleteRoadMemory(id: String) {
        viewModelScope.launch { container.intelligence.deleteMemoryEntry(id) }
    }

    fun clearRoadMemory() {
        viewModelScope.launch { container.intelligence.clearRoadMemory() }
    }

    fun refreshWeather(force: Boolean = true) {
        viewModelScope.launch {
            val point = nav.currentPoint()
            if (point == null) { toast("Sem posição atual para obter meteorologia."); return@launch }
            val bundle = container.intelligence.refreshWeather(settings.value, point.latitude, point.longitude, force)
            toast(if (bundle != null) "Meteorologia disponível: ${bundle.source}." else "Meteorologia indisponível; a análise geométrica continua.")
        }
    }

    fun clearWeatherCache() {
        viewModelScope.launch { container.intelligence.clearWeatherCache() }
    }

    fun loadTripReplay(tripId: String) {
        viewModelScope.launch {
            val replay = container.intelligence.loadReplay(tripId)
            _selectedReplay.value = replay
            if (replay == null) toast("Esta viagem não tem reprodução 3D gravada.")
        }
    }

    fun clearSelectedReplay() { _selectedReplay.value = null }

    fun deleteTripReplay(tripId: String) {
        viewModelScope.launch {
            container.intelligence.deleteReplay(tripId)
            if (_selectedReplay.value?.tripId == tripId) _selectedReplay.value = null
            toast("Reprodução 3D eliminada.")
        }
    }

    fun runCoDriverSimulator() {
        viewModelScope.launch {
            if (simulatorBusy.value) return@launch
            val ui = navUi.value
            val route = ui.route ?: ui.plannedRoutes.getOrNull(ui.selectedRouteIndex) ?: ui.plannedRoutes.firstOrNull()
            if (route == null) { toast("Calcule primeiro uma rota no ecrã Navegação para simular."); return@launch }
            runCatching {
                val now = container.time.nowMillis()
                val analysis = ui.analysis ?: withContext(Dispatchers.Default) {
                    RouteAnalyzer().analyze(
                        RouteAnalysisRequest(
                            routeId = "sim-route-$now", geometry = route.geometry, steps = route.steps,
                            corridor = null, elevationSamples = null, nowMillis = now,
                        ),
                    )
                }
                val vehicle = container.activeVehicleConfig()
                val config = CoDriverSimulatorConfig(
                    startOffsetMeters = 0.0, initialSpeedKmh = 40.0, cruiseSpeedKmh = 70.0, dtSeconds = 1.0, maxDurationSeconds = 3_600.0,
                )
                container.intelligence.runSimulation(analysis, vehicle, activeProfile.value, config, tripId = "sim-$now")
            }.onFailure { toast("Não foi possível iniciar a simulação: ${it.message}") }
        }
    }

    fun clearSimulator() { container.intelligence.clearSimulation() }
}
