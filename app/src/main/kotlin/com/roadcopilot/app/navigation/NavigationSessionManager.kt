package com.roadcopilot.app.navigation

import android.content.Context
import android.util.Log
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.roadcopilot.app.AppContainer
import com.roadcopilot.app.intelligence.WeatherRepository
import com.roadcopilot.intelligence.AdaptiveDrivingAdvice
import com.roadcopilot.intelligence.ConfidenceEngine
import com.roadcopilot.intelligence.ConfidenceInputs
import com.roadcopilot.intelligence.ContextInputs
import com.roadcopilot.intelligence.DriverTick
import com.roadcopilot.intelligence.EnvironmentalAssessment
import com.roadcopilot.intelligence.EnvironmentalHazardType
import com.roadcopilot.intelligence.LookAheadAnalysis
import com.roadcopilot.intelligence.PredictiveRisk
import com.roadcopilot.intelligence.ReplayFrameInput
import com.roadcopilot.intelligence.ReplayRecorder
import com.roadcopilot.intelligence.RiskSeverity
import com.roadcopilot.intelligence.RoadMemorySuggestion
import com.roadcopilot.intelligence.RouteCandidate
import com.roadcopilot.intelligence.RouteRanking
import com.roadcopilot.intelligence.WeatherFreshness
import com.roadcopilot.auto.CarGeoPoint
import com.roadcopilot.auto.CarNavigationBridge
import com.roadcopilot.auto.CarNavigationState
import com.roadcopilot.copilot.AnnouncementCategory
import com.roadcopilot.copilot.AnnouncementPriority
import com.roadcopilot.copilot.AnnouncementStage
import com.roadcopilot.copilot.CopilotSnapshot
import com.roadcopilot.copilot.SpeechRequest
import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.curve.CurveProvenance
import com.roadcopilot.database.CurveEntity
import com.roadcopilot.database.GearShiftEventEntity
import com.roadcopilot.database.HazardEntity
import com.roadcopilot.database.RoadSegmentEntity
import com.roadcopilot.database.RouteEntity
import com.roadcopilot.database.TripProfileSegmentEntity
import com.roadcopilot.database.VoiceAnnouncementEntity
import com.roadcopilot.gear.DrivingSituation
import com.roadcopilot.gear.GearSource
import com.roadcopilot.gear.RoadContext
import com.roadcopilot.gear.UpcomingCurveInfo
import com.roadcopilot.gear.VehicleOperatingState
import com.roadcopilot.geo.BoundingBox
import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.LocationFix
import com.roadcopilot.geo.Polyline
import com.roadcopilot.hazard.ElevationSample
import com.roadcopilot.hazard.HazardSource
import com.roadcopilot.hazard.HazardType
import com.roadcopilot.hazard.MappingStatus
import com.roadcopilot.hazard.OsmCorridor
import com.roadcopilot.navigation.ManeuverLifecycle
import com.roadcopilot.navigation.MatchStatus
import com.roadcopilot.navigation.NavigationPipeline
import com.roadcopilot.navigation.NavigationRoadEvent
import com.roadcopilot.navigation.NavigationSnapshot
import com.roadcopilot.navigation.NavigationState
import com.roadcopilot.navigation.RoadAlternative
import com.roadcopilot.navigation.RouteProgress
import com.roadcopilot.navigation.RouteSimulator
import com.roadcopilot.navigation.RouteTracker
import com.roadcopilot.navigation.SessionRouteAuthority
import com.roadcopilot.network.NominatimPlaceSearch
import com.roadcopilot.network.OpenTopoDataElevationProvider
import com.roadcopilot.network.WeatherBundle
import com.roadcopilot.network.OverpassCorridorProvider
import com.roadcopilot.network.Place
import com.roadcopilot.network.RateLimiter
import com.roadcopilot.offline.OfflineGraphBuilder
import com.roadcopilot.offline.OfflineRoadGraph
import com.roadcopilot.offline.OfflineRouter
import com.roadcopilot.offlinemaps.GeometryJson
import com.roadcopilot.profile.DrivingProfile
import com.roadcopilot.profile.DrivingProfileEngine
import com.roadcopilot.routing.GpxCodec
import com.roadcopilot.routing.GpxJoinPlanner
import com.roadcopilot.routing.OsrmRoutingProvider
import com.roadcopilot.routing.Route
import com.roadcopilot.routing.RouteGeometryReconciler
import com.roadcopilot.routing.RoutePlanOptions
import com.roadcopilot.routing.RoutePlanPolicy
import com.roadcopilot.routing.RouteRequest
import com.roadcopilot.routing.RouteResponse
import com.roadcopilot.routing.RouteStrategy
import com.roadcopilot.routing.RoutingProfile
import com.roadcopilot.routing.RoutingProvider
import com.roadcopilot.routing.ValhallaRoutingProvider
import com.roadcopilot.road.RouteAnalysisRequest
import com.roadcopilot.road.RouteAnalysis
import com.roadcopilot.settings.AppSettings
import com.roadcopilot.settings.endpoints
import com.roadcopilot.telemetry.TelemetryRepository
import com.roadcopilot.trip.CurveRef
import com.roadcopilot.trip.TripRecorder
import com.roadcopilot.trip.TripReport
import com.roadcopilot.trip.TripTick
import com.roadcopilot.vehicle.ParameterId
import com.roadcopilot.vehicle.SpeedSource
import com.roadcopilot.vehicle.TelemetrySource
import com.roadcopilot.vehicle.TelemetryStatus
import com.roadcopilot.vehicle.TransmissionType
import com.roadcopilot.vehicle.VehicleConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

private const val ROUTE_ON_ROUTE_TOLERANCE_METERS = 40.0

private data class PreparedRouteStart(
    val route: Route,
    val gpxTrail: Route? = null,
    val initialProgressMeters: Double = 0.0,
    val offlineRouteUsed: Boolean = false,
    val notice: String? = null,
    val origin: GeoPoint? = null,
    val originName: String? = null,
    val destination: GeoPoint,
    val destinationName: String,
)

private val DIAGNOSTIC_PARAMETERS = listOf(
    ParameterId.CONTROL_MODULE_VOLTAGE, ParameterId.COOLANT_TEMPERATURE, ParameterId.ENGINE_OIL_TEMPERATURE,
    ParameterId.STFT_BANK1, ParameterId.LTFT_BANK1, ParameterId.ENGINE_LOAD, ParameterId.INTAKE_MANIFOLD_PRESSURE,
    ParameterId.MAF, ParameterId.THROTTLE_POSITION, ParameterId.ENGINE_RPM, ParameterId.ENGINE_FUEL_RATE,
    ParameterId.OIL_PRESSURE, ParameterId.TIRE_PRESSURE_FL, ParameterId.TIRE_PRESSURE_FR, ParameterId.TIRE_PRESSURE_RL,
    ParameterId.TIRE_PRESSURE_RR, ParameterId.FUEL_LEVEL, ParameterId.BATTERY_STATE_OF_CHARGE, ParameterId.INTAKE_AIR_TEMPERATURE,
)

data class NearbyRoad(val points: List<GeoPoint>, val roadClass: String? = null)

data class NavigationUiState(
    val active: Boolean = false,
    val planning: Boolean = false,
    val analyzing: Boolean = false,
    val destinationName: String? = null,
    val originName: String? = null,
    val plannedSavedRouteId: String? = null,
    val origin: GeoPoint? = null,
    val destination: GeoPoint? = null,
    val plannedRoutes: List<Route> = emptyList(),
    val selectedRouteIndex: Int = 0,
    val route: Route? = null,
    val analysis: RouteAnalysis? = null,
    val progress: RouteProgress? = null,
    val snapshot: CopilotSnapshot = CopilotSnapshot(0L, 0L, 0.0),
    val routeGeneration: Long = 0L,
    val offlineMode: Boolean = false,
    val offlineRouteUsed: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    val vehicleBearingDegrees: Double? = null,
    val gpsPosition: GeoPoint? = null,
    val gpsBearingDegrees: Double? = null,
    val gpsSpeedKmh: Double? = null,
    val tripId: String? = null,
    val simulation: Boolean = false,
    val profileName: String = "",
    val profileType: String = "NORMAL",
    val currentRouteId: String? = null,
    val routeRanking: RouteRanking? = null,
    /** Road polylines from the captured OSM corridor around the active/loaded route for the HUD map. */
    val nearbyRoads: List<NearbyRoad> = emptyList(),
)

/**
 * Orchestrates route planning, road analysis, GPS/simulated tracking, map matching, the predictive
 * copilot, gear advice, trip recording, Android Auto bridging and the foreground navigation service.
 */
@Singleton
class NavigationSessionManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val container: AppContainer,
) {
    private val db get() = container.db
    private val scope = CoroutineScope(SupervisorJob() + container.dispatchers.default)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val _ui = MutableStateFlow(NavigationUiState(profileName = container.profileEngine.active.value.name))
    val ui: StateFlow<NavigationUiState> = _ui.asStateFlow()

    private var navigationPipeline: NavigationPipeline? = null
    private val sessionMutex = Mutex()
    private val routeAuthority = SessionRouteAuthority()
    private var sessionId: String = ""
    private var activeRoute: Route? = null
    private var activeAnalysis: RouteAnalysis? = null
    private var activeRouteId: String? = null
    /** OSM corridor captured with the active route snapshot, used as an offline fallback for recalculation. */
    private var activeCorridor: OsmCorridor? = null
    private var activeCorridorGraph: OfflineRoadGraph? = null
    /** Original GPX trail for the active GPX navigation session (used to rejoin on deviation). */
    private var activeGpxTrail: Route? = null
    /** Original GPX trail for a route loaded/planned in Rota completa before navigation starts. */
    private var plannedGpxTrail: Route? = null
    private var destinationName: String? = null
    private var destinationPoint: GeoPoint? = null
    private var generation = 0L
    private var tripRecorder: TripRecorder? = null
    private var tripId: String? = null
    private var simJob: Job? = null
    private var locationJob: Job? = null
    private var gpsLostJob: Job? = null
    private var finishingJob: Job? = null
    private var recalcJob: Job? = null
    private var rerouteToken: SessionRouteAuthority.ResultToken? = null
    private var ending = false
    private var arrivalHandled = false
    private var recalculating = false
    private var lastRecalcAttemptAt = 0L
    private var lastFix: LocationFix? = null
    private var lastFixTimestamp = 0L
    @Volatile private var lastFixReceivedAtMillis = 0L
    private var vehicleMoving = false
    private var movingSinceMillis: Long? = null
    private var stationarySinceMillis: Long? = null
    private var lastMovementProgress = 0.0
    private var lastMovementProgressAt = 0L
    private var manualGearOverride: Int? = null
    private var previousObservedGear: Int? = null
    private var previousObservedRpm: Double? = null
    private var lastAlertHazardId: String? = null
    private var lastNewsletterServiceUpdate = 0L
    private var replayRecorder: ReplayRecorder? = null
    private val announcedIntelligenceKeys = HashSet<String>()
    private val announcedEnvironmentalKeys = HashSet<String>()
    private val lastEnvAnnounceAtByType = HashMap<EnvironmentalHazardType, Long>()
    private var lastWeatherFetchAttemptAt = 0L
    private var lastWeatherFetchProgress = -1.0
    private var weatherJob: Job? = null

    init {
        container.onAnnouncementSpoken = { request -> onSpoken(request) }
        CarNavigationBridge.onStopNavigationRequested = { stopNavigation() }
        scope.launch {
            container.copilotEngine.snapshot.collect { snapshot ->
                _ui.update { it.copy(snapshot = snapshot) }
            }
        }
        scope.launch {
            container.profileEvents.collect { profile -> onProfileChanged(profile) }
        }
        scope.launch {
            container.profileEngine.active.collect { profile ->
                _ui.update { it.copy(profileName = profile.name, profileType = profile.profileType.name) }
            }
        }
    }

    // ------------------------------------------------------------------ planning

    private fun isNetworkAvailable(): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)

    private fun currentOrigin(): GeoPoint? =
        lastFix?.point ?: container.locationProvider.lastKnownFix(maxAgeMillis = 30_000L, nowMillis = container.time.nowMillis())?.point

    suspend fun search(query: String): Result<List<Place>> = runCatching {
        val settings = container.settingsRepository.current()
        if (!settings.onlineServicesEnabled) error("Pesquisa online desativada nas definições.")
        val languageTag = settings.appLanguage.ifBlank { container.activePolicy.language }
        val language = java.util.Locale.forLanguageTag(languageTag).language.ifBlank { "en" }
        val search = NominatimPlaceSearch(container.httpClient, settings.endpoints, RateLimiter(1_100))
        search.search(query, limit = 6, language = language).getOrThrow()
    }

    private fun onlineProvider(settings: AppSettings): RoutingProvider = when (settings.routingProvider.lowercase(Locale.ROOT)) {
        "valhalla" -> ValhallaRoutingProvider(container.httpClient, settings.endpoints, RateLimiter(1_100))
        else -> OsrmRoutingProvider(container.httpClient, settings.endpoints, RateLimiter(1_100))
    }

    private fun routeOptions(
        settings: AppSettings, vehicle: VehicleConfig, profileOverride: RoutingProfile? = null,
    ): RoutePlanOptions {
        val requestedProfile = profileOverride ?: RoutingProfile.fromKey(settings.routingProfile)
        return RoutePlanPolicy.normalize(
            RoutePlanOptions(
                strategy = RouteStrategy.fromKey(settings.routeStrategy).let { raw ->
                    if (raw in RoutePlanPolicy.supportedStrategies(requestedProfile, vehicle)) raw else RouteStrategy.BALANCED
                },
                profile = requestedProfile,
                avoidTolls = settings.avoidTolls,
                avoidHighways = settings.avoidHighways,
                avoidUnpaved = settings.avoidUnpaved,
                rallyMode = settings.rallyMode,
                cargoLoadKg = settings.vehicleCargoKg,
            ),
            vehicle,
        )
    }

    private fun routeRequest(
        origin: GeoPoint, destination: GeoPoint, settings: AppSettings, language: String, vehicle: VehicleConfig,
        profileOverride: RoutingProfile? = null,
    ): RouteRequest {
        val options = routeOptions(settings, vehicle, profileOverride)
        return RouteRequest(
            origin = origin, destination = destination, profile = options.profile,
            avoidTolls = options.avoidTolls, avoidHighways = options.avoidHighways,
            avoidUnpaved = options.avoidUnpaved, rallyMode = options.rallyMode,
            alternatives = true, language = language,
        )
    }

    private fun requestStrategy(
        settings: AppSettings, vehicle: VehicleConfig, profileOverride: RoutingProfile? = null,
    ): RouteStrategy {
        val strategy = RouteStrategy.fromKey(settings.routeStrategy)
        val supported = RoutePlanPolicy.supportedStrategies(profileOverride ?: RoutingProfile.fromKey(settings.routingProfile), vehicle)
        return if (strategy in supported) strategy else RouteStrategy.BALANCED
    }

    /**
     * Online dirt-road routing: fetches a wide OSM corridor around the paved baseline using
     * Overpass, builds a local graph including tracks/unpaved roads (and paths explicitly open to
     * motor vehicles) and reruns A* in rally mode so the route actually uses dirt roads/trails.
     */
    private suspend fun routeDirtViaOverpassCorridor(
        request: RouteRequest,
        baseline: Route,
        settings: AppSettings,
    ): Result<RouteResponse> = withContext(container.dispatchers.default) {
        runCatching {
            if (!settings.onlineServicesEnabled || !isNetworkAvailable()) error("sem ligação à Internet")
            val provider = OverpassCorridorProvider(container.httpClient, settings.endpoints, RateLimiter(1_100))
            val corridor = withTimeoutOrNull(25_000L) {
                runCatching {
                    provider.dirtCorridor(
                        baseline.geometry,
                        radiusMeters = 200,
                        maxPoints = 80,
                        endpointPoints = listOf(request.origin, request.destination),
                        endpointRadiusMeters = 500,
                    ).getOrThrow()
                }.getOrNull()
            } ?: error("tempo limite ou falha ao consultar caminhos de terra no OpenStreetMap")
            val graph = OfflineGraphBuilder.build(corridor, "Caminhos de terra OSM", container.time.nowMillis(), "overpass-dirt")
            val hasDirt = graph.edges.any { it.roadClass == "track" || it.roadClass == "path" || it.paved == false || it.roadClass == "unclassified" }
            if (!hasDirt) error("não há caminhos de terra mapeados perto desta rota")
            val dirtRequest = request.copy(profile = RoutingProfile.CAR, rallyMode = true, avoidUnpaved = false)
            val result = OfflineRouter(graph).route(dirtRequest).getOrThrow()
            val source = "OpenStreetMap (Overpass) · caminhos de terra"
            val primary = result.route.copy(
                providerId = "osm-dirt", dataSource = source, rallyMode = true, avoidUnpaved = false, isOffline = false,
            )
            val dirtAlternatives = result.alternatives.map {
                it.copy(providerId = "osm-dirt", dataSource = source, rallyMode = true, avoidUnpaved = false, isOffline = false)
            }
            // Keep the paved baseline as an explicit alternative so the user can still choose roads.
            val alternatives = (dirtAlternatives + baseline).distinctBy { it.geometry }.take(2)
            RouteResponse(primary = primary, alternatives = alternatives, providerId = "osm-dirt")
        }
    }

    /** Builds a local routing graph from a captured OSM corridor as an offline fallback. */
    private suspend fun routeViaActiveCorridor(request: RouteRequest, corridor: OsmCorridor): Result<RouteResponse> =
        withContext(container.dispatchers.default) {
            runCatching {
                val graph = if (corridor === activeCorridor) {
                    activeCorridorGraph ?: OfflineGraphBuilder.build(
                        corridor, "Rota guardada", container.time.nowMillis(), "route_snapshot",
                    ).also { activeCorridorGraph = it }
                } else {
                    OfflineGraphBuilder.build(
                        corridor, "Rota guardada", container.time.nowMillis(), "route_snapshot",
                    )
                }
                if (graph.edges.isEmpty()) error("os dados rodoviários da rota guardada não contêm estradas utilizáveis")
                val result = OfflineRouter(graph).route(request).getOrThrow()
                RouteResponse(primary = result.route, alternatives = result.alternatives, providerId = container.offlineRoutingProvider.id)
            }
        }

    /**
     * Calculates routes using the configured online provider and/or offline downloaded graphs.
     * When [allowSnapshotCorridor] is true (deviation recalculation) the active route's captured OSM
     * corridor (or [corridorOverride], e.g. from a loaded saved route) is also used as a local
     * fallback graph, so a saved/active route can still reroute offline even without a separately
     * downloaded map region.
     */
    private suspend fun calculateRoutes(
        origin: GeoPoint, destination: GeoPoint, settings: AppSettings, allowSnapshotCorridor: Boolean = false,
        vehicleOverride: VehicleConfig? = null, corridorOverride: OsmCorridor? = null,
        profileOverride: RoutingProfile? = null,
    ): Triple<RouteResponse, Boolean, String?> {
        val online = settings.onlineServicesEnabled && isNetworkAvailable()
        val language = container.activePolicy.language
        val vehicle = vehicleOverride ?: runCatching { container.activeVehicleConfig() }.getOrDefault(VehicleConfig.defaultPetrolManual())
        val request = routeRequest(origin, destination, settings, language, vehicle, profileOverride)
        val providerGraphAvailable = runCatching { container.offlineRoutingProvider.hasOfflineGraph() }.getOrDefault(false)
        val corridorFallbackAvailable = allowSnapshotCorridor && (activeCorridor != null || corridorOverride != null)
        val offlineGraphAvailable = providerGraphAvailable || corridorFallbackAvailable
        val bicycleNotice = when {
            request.profile != RoutingProfile.BICYCLE -> ""
            vehicle.vehicleType.name == "E_BIKE" -> " Modo bicicleta elétrica: perfil de bicicleta, sem autoestradas."
            vehicle.vehicleType.name == "E_SCOOTER" -> " Modo trotinete elétrica: perfil de bicicleta, sem autoestradas e sem caminhos não pavimentados."
            else -> " Modo bicicleta: perfil de bicicleta, sem autoestradas."
        }
        val offlineDirtCapable = if (request.rallyMode) {
            runCatching { container.offlineRoutingProvider.hasDirtCapableGraph() }.getOrDefault(false)
        } else false
        val dirtOfflineGap = request.rallyMode && offlineGraphAvailable && !offlineDirtCapable
        val rallyNotice = if (request.rallyMode) " Caminhos de terra/trilhos (Rally)." else ""
        val dirtOfflineGapNotice = if (dirtOfflineGap) {
            " O mapa offline instalado é standard (sem trilhos): descarregue um pacote rally em Mapas offline para caminhos de terra sem Internet."
        } else ""
        val strategyNotice = when (requestStrategy(settings, vehicle, profileOverride)) {
            RouteStrategy.SHORTEST_DISTANCE -> " Tipo de rota: mais curta."
            RouteStrategy.LOWEST_ELEVATION -> " Tipo de rota: menor acumulado de elevação."
            RouteStrategy.ROAD -> " Tipo de rota: estrada (preferir pavimentado)."
            RouteStrategy.DIRT -> " Tipo de rota: caminhos de terra/trilhos (Rally)."
            RouteStrategy.EASIEST -> " Tipo de rota: caminho mais fácil."
            RouteStrategy.LOWEST_CONSUMPTION -> " Tipo de rota: menor consumo para o veículo ativo."
            RouteStrategy.NO_TOLLS -> " Tipo de rota: sem portagens."
            RouteStrategy.NO_HIGHWAYS -> " Tipo de rota: sem autoestradas."
            RouteStrategy.BALANCED -> ""
        }
        val modeNotice = bicycleNotice + strategyNotice
        val recalc = allowSnapshotCorridor
        suspend fun routeOffline(): Result<RouteResponse> {
            val downloaded = container.offlineRoutingProvider.route(request)
            if (downloaded.isSuccess || !allowSnapshotCorridor) return downloaded
            val corridor = corridorOverride ?: activeCorridor ?: return downloaded
            val snapshot = routeViaActiveCorridor(request, corridor)
            if (snapshot.isSuccess) return snapshot
            val providerError = downloaded.exceptionOrNull()
            val snapshotError = snapshot.exceptionOrNull()
            return Result.failure(
                IllegalStateException(
                    "não foi possível recalcular offline com os mapas descarregados nem com os dados da rota guardada" +
                        (snapshotError?.message?.let { " ($it)" } ?: ""),
                    snapshotError ?: providerError,
                ),
            )
        }
        var notice: String? = null
        if (!online) {
            val response = routeOffline().getOrElse { e ->
                error("Sem ligação à Internet e não foi possível ${if (recalc) "recalcular" else "calcular"} a rota com os mapas offline: ${e.message}")
            }
            return Triple(response, true, (if (recalc) "Rota recalculada offline com os dados disponíveis." else "Rota calculada offline com os dados descarregados.") + modeNotice + rallyNotice + dirtOfflineGapNotice)
        }
        // In dirt/rally mode prefer offline data only when that graph actually contains tracks;
        // a standard country pack would silently produce a paved-only route otherwise.
        val preferOffline = (settings.offlineFirst || request.rallyMode) && offlineGraphAvailable &&
            (!request.rallyMode || offlineDirtCapable)
        if (preferOffline) {
            val offlineResult = routeOffline()
            if (offlineResult.isSuccess) {
                return Triple(
                    offlineResult.getOrThrow(), true,
                    (if (recalc) "Rota recalculada localmente com os dados offline." else "Rota calculada localmente com os mapas offline.") + modeNotice + rallyNotice,
                )
            }
        }
        val provider = onlineProvider(settings)
        val onlineResult = provider.route(request)
        if (onlineResult.isSuccess) {
            val baselineResponse = onlineResult.getOrThrow()
            var finalResponse = baselineResponse
            if (request.rallyMode) {
                val dirtResult = routeDirtViaOverpassCorridor(request, baselineResponse.primary, settings)
                if (dirtResult.isSuccess) {
                    finalResponse = dirtResult.getOrThrow()
                    notice = listOfNotNull(notice, "Rota por caminhos de terra/trilhos OSM.").joinToString(" ")
                } else {
                    val reason = dirtResult.exceptionOrNull()?.message ?: "sem dados de trilhos"
                    notice = listOfNotNull(
                        notice,
                        "Caminhos de terra: não foi possível usar trilhos OSM ($reason); rota calculada com estradas.",
                    ).joinToString(" ")
                }
            }
            if (provider.id == "osrm" && (request.avoidTolls || request.avoidHighways)) {
                // OSRM servers that ignored `exclude` report it on the route flags; warn honestly.
                val primary = finalResponse.primary
                if ((request.avoidTolls && !primary.avoidTolls) || (request.avoidHighways && !primary.avoidHighways)) {
                    notice = listOfNotNull(notice, "O servidor de rotas não aplicou algumas preferências de exclusão (portagens/autoestradas).").joinToString(" ")
                }
            }
            notice = listOfNotNull(modeNotice.trim().takeIf { it.isNotEmpty() }, notice).joinToString(" ")
            return Triple(finalResponse, false, notice)
        }
        val onlineError = onlineResult.exceptionOrNull()
        if (offlineGraphAvailable) {
            val offlineResult = routeOffline()
            if (offlineResult.isSuccess) {
                return Triple(
                    offlineResult.getOrThrow(), true,
                    (if (recalc) "O serviço online falhou; rota recalculada offline." else "O serviço online falhou; rota calculada offline.") + modeNotice + rallyNotice + dirtOfflineGapNotice,
                )
            }
        }
        throw IllegalStateException("Não foi possível ${if (recalc) "recalcular" else "calcular"} a rota: ${onlineError?.message ?: "erro desconhecido"}")
    }

    private suspend fun plannedRouteAnalysis(route: Route, routeId: String = "plan-0"): RouteAnalysis? =
        withContext(container.dispatchers.default) {
            runCatching {
                container.cachedRouteAnalyzer.analyze(
                    RouteAnalysisRequest(
                        routeId = routeId, geometry = route.geometry, steps = route.steps,
                        nowMillis = container.time.nowMillis(),
                    ),
                )
            }.getOrNull()
        }

    private fun nearbyRoadsFrom(corridor: OsmCorridor?): List<NearbyRoad> =
        corridor?.ways?.mapNotNull { way ->
            val roadClass = way.tags["highway"]?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            if (way.points.size < 2) return@mapNotNull null
            NearbyRoad(way.points, roadClass)
        }?.take(800) ?: emptyList()

    private fun formatMetersShort(meters: Double): String =
        if (meters >= 1000.0) String.format(Locale.US, "%.1f km", meters / 1000.0)
        else "${meters.roundToInt()} m"

    private fun shortestRoute(response: RouteResponse): Route =
        (listOf(response.primary) + response.alternatives).minByOrNull { it.distanceMeters } ?: response.primary

    /** Validates and reconciles provider step metadata with the decoded route geometry. */
    private fun normalizeRoute(route: Route): Route = RouteGeometryReconciler.reconcile(route)

    /**
     * Non-route OSM ways around the active route used for parallel-road discrimination. Ways that
     * supplied the active route geometry are excluded; a bounded number of nearby ways is passed to
     * the matcher, where a spatial grid keeps per-fix checks local.
     */
    private fun buildRoadAlternatives(corridor: OsmCorridor?, analysis: RouteAnalysis): List<RoadAlternative> {
        if (corridor == null) return emptyList()
        val routeWayIds = analysis.roadSegments.mapNotNull { it.wayId }.toSet()
        return corridor.ways.asSequence()
            .filter { it.id !in routeWayIds && it.points.size >= 2 }
            .map { way -> RoadAlternative("way:${way.id}", way.points) }
            .take(250)
            .toList()
    }

    private fun mapRouteEvents(analysis: RouteAnalysis): List<NavigationRoadEvent> {
        val events = ArrayList<NavigationRoadEvent>(analysis.curves.size + analysis.hazards.size)
        for (rc in analysis.curves) {
            events.add(
                NavigationRoadEvent(
                    id = rc.id, category = "CURVE", startOffsetMeters = rc.entryOffsetMeters,
                    endOffsetMeters = rc.exitOffsetMeters,
                    severityRank = when (rc.curve.category) {
                        CurveCategory.VERY_SHARP -> 4; CurveCategory.SHARP -> 3; CurveCategory.MODERATE -> 2
                        CurveCategory.SLIGHT -> 1; CurveCategory.VERY_SLIGHT -> 0
                    },
                    confidence = rc.curve.confidence, label = rc.roadName,
                ),
            )
        }
        for (h in analysis.hazards) {
            val start = h.startOffsetMeters ?: continue
            events.add(
                NavigationRoadEvent(
                    id = h.id,
                    category = if (h.category == com.roadcopilot.hazard.HazardCategory.ELEVATION) "ELEVATION" else "HAZARD",
                    startOffsetMeters = start, endOffsetMeters = h.endOffsetMeters,
                    severityRank = 4 - h.severity.ordinal, confidence = h.confidence,
                    label = h.type.name,
                ),
            )
        }
        return events.sortedBy { it.startOffsetMeters }
    }

    /**
     * Starts a GPX trail from [origin]: when already on the trail it trims the trail to that point;
     * otherwise it calculates the shortest connector route to the nearest trail point and appends
     * the remaining trail.
     */
    private suspend fun buildGpxJoinRoute(
        trailRoute: Route,
        origin: GeoPoint,
        settings: AppSettings,
        allowSnapshotCorridor: Boolean,
        corridorOverride: OsmCorridor?,
        language: String,
        profileOverride: RoutingProfile? = null,
    ): Triple<Route, Boolean, String?> {
        val total = Polyline.lengthMeters(trailRoute.geometry)
        if (total < 1.0) error("O trilho GPX é demasiado curto.")
        val join = GpxJoinPlanner.findJoin(trailRoute.geometry, origin, ROUTE_ON_ROUTE_TOLERANCE_METERS)
        if (join.onTrail) {
            val trimmed = GpxJoinPlanner.trimRouteToStart(trailRoute, join.alongMeters, language)
            val notice = if (trimmed === trailRoute) null else "Início no trilho GPX na posição atual."
            return Triple(trimmed, true, notice)
        }
        val snapPoint = join.projection.snappedPoint
        if (GeoMath.haversineMeters(origin, snapPoint) < 0.5) {
            val trimmed = GpxJoinPlanner.trimRouteToStart(trailRoute, join.alongMeters, language)
            return Triple(trimmed, true, "Início no trilho GPX na posição atual.")
        }
        val effectiveProfileOverride = profileOverride ?: trailRoute.profile.takeIf { it == RoutingProfile.FOOT }
        val (response, offlineUsed, rawNotice) = calculateRoutes(
            origin, snapPoint, settings, allowSnapshotCorridor = allowSnapshotCorridor,
            corridorOverride = corridorOverride, profileOverride = effectiveProfileOverride,
        )
        val connector = shortestRoute(response)
        val joined = GpxJoinPlanner.joinWithConnector(trailRoute, connector, join.alongMeters, language)
        val connectorNotice = "Caminho mais curto até ao trilho GPX calculado (${formatMetersShort(connector.distanceMeters)})."
        val notice = listOfNotNull(connectorNotice, rawNotice?.takeIf { it.isNotBlank() }).joinToString(" ")
        return Triple(joined, offlineUsed, notice)
    }

    /**
     * Prepares a route for navigation from the current GPS position. Normal routes start at the
     * nearest point when the GPS is on the route, or are recalculated from the GPS position to the
     * destination when off route. GPX routes join the trail via the shortest connector path.
     */
    private suspend fun prepareStartRoute(
        route: Route,
        destination: GeoPoint,
        destinationName: String,
        gpxTrailCandidate: Route?,
        savedCorridor: OsmCorridor?,
    ): PreparedRouteStart {
        val settings = container.settingsRepository.current()
        val language = container.activePolicy.language
        val trail = gpxTrailCandidate ?: if (route.providerId == "gpx") route else null
        val gps = if (settings.developerMode && settings.simulationEnabled) null else currentOrigin()
        if (gps != null) {
            if (trail != null) {
                val trailDestination = trail.geometry.lastOrNull() ?: destination
                val (joined, offlineUsed, notice) = buildGpxJoinRoute(
                    trail, gps, settings, allowSnapshotCorridor = savedCorridor != null,
                    corridorOverride = savedCorridor, language = language,
                )
                return PreparedRouteStart(
                    route = joined, gpxTrail = trail, initialProgressMeters = 0.0,
                    offlineRouteUsed = offlineUsed, notice = notice, origin = gps, originName = "Posição atual",
                    destination = trailDestination, destinationName = destinationName,
                )
            }
            val projection = GpxJoinPlanner.onRoute(route.geometry, gps, ROUTE_ON_ROUTE_TOLERANCE_METERS)
            if (projection != null) {
                return PreparedRouteStart(
                    route = route, gpxTrail = null, initialProgressMeters = projection.alongMeters,
                    offlineRouteUsed = _ui.value.offlineRouteUsed, notice = "Início na posição atual do GPS.",
                    origin = gps, originName = "Posição atual",
                    destination = destination, destinationName = destinationName,
                )
            }
            val (response, offlineUsed, rawNotice) = calculateRoutes(
                gps, destination, settings, allowSnapshotCorridor = savedCorridor != null,
                corridorOverride = savedCorridor, profileOverride = route.profile.takeIf { it == RoutingProfile.FOOT },
            )
            val notice = listOfNotNull("Rota recalculada a partir da posição atual do GPS.", rawNotice?.takeIf { it.isNotBlank() })
                .joinToString(" ")
            return PreparedRouteStart(
                route = response.primary, gpxTrail = null, initialProgressMeters = 0.0,
                offlineRouteUsed = offlineUsed, notice = notice, origin = gps, originName = "Posição atual",
                destination = destination, destinationName = destinationName,
            )
        }
        return PreparedRouteStart(
            route = route, gpxTrail = trail, initialProgressMeters = 0.0,
            offlineRouteUsed = _ui.value.offlineRouteUsed, notice = null,
            origin = _ui.value.origin ?: route.geometry.firstOrNull(),
            originName = _ui.value.originName ?: "Posição atual",
            destination = destination, destinationName = destinationName,
        )
    }

    /** Plans a GPX route from [origin], joining the trail by the shortest connector when needed. */
    private suspend fun planGpxRouteFromTrail(
        trailRoute: Route,
        origin: GeoPoint,
        originName: String,
        destinationName: String,
        profileOverride: RoutingProfile? = null,
    ) {
        if (_ui.value.active || _ui.value.planning) return
        val trailEnd = trailRoute.geometry.lastOrNull() ?: return
        val language = container.activePolicy.language
        _ui.update {
            it.copy(
                planning = true, error = null, notice = null, origin = origin, originName = originName,
                destination = trailEnd, destinationName = destinationName, plannedSavedRouteId = null,
                plannedRoutes = emptyList(), route = null, analysis = null, routeRanking = null,
                nearbyRoads = emptyList(),
            )
        }
        runCatching {
            val settings = container.settingsRepository.current()
            buildGpxJoinRoute(
                trailRoute, origin, settings, allowSnapshotCorridor = false,
                corridorOverride = null, language = language, profileOverride = profileOverride,
            )
        }.onSuccess { (rawRoute, offlineUsed, notice) ->
            val route = runCatching { normalizeRoute(rawRoute) }.getOrElse { e ->
                _ui.update { it.copy(planning = false, error = e.message ?: "Geometria de rota GPX inválida.") }
                return@onSuccess
            }
            plannedGpxTrail = trailRoute
            _ui.update {
                it.copy(
                    planning = false, plannedRoutes = listOf(route), selectedRouteIndex = 0, route = route,
                    origin = origin, originName = originName, destination = trailEnd, destinationName = destinationName,
                    offlineRouteUsed = offlineUsed, offlineMode = !isNetworkAvailable(), notice = notice, error = null,
                    routeRanking = null, plannedSavedRouteId = null,
                )
            }
        }.onFailure { e ->
            _ui.update { it.copy(planning = false, error = e.message ?: "Falha ao juntar ao trilho GPX.") }
        }
    }

    suspend fun planRoute(
        destination: GeoPoint,
        name: String,
        originOverride: GeoPoint? = null,
        originNameOverride: String? = null,
        profileOverride: RoutingProfile? = null,
    ) {
        if (_ui.value.active) return
        val origin = originOverride ?: currentOrigin() ?: run {
            _ui.update { it.copy(error = "Posição atual desconhecida. Ative a localização e aguarde um sinal GPS.", planning = false) }
            return
        }
        val originName = originNameOverride?.takeIf { it.isNotBlank() } ?: if (originOverride == null) "Posição atual" else "Origem selecionada"
        plannedGpxTrail = null
        _ui.update {
            it.copy(
                planning = true, error = null, notice = null, origin = origin, destination = destination,
                destinationName = name, originName = originName, plannedSavedRouteId = null,
                plannedRoutes = emptyList(), route = null, analysis = null, routeRanking = null,
                nearbyRoads = emptyList(),
            )
        }
        var rallyModeActive = false
        runCatching {
            val settings = container.settingsRepository.current()
            val vehicle = runCatching { container.activeVehicleConfig() }.getOrDefault(VehicleConfig.defaultPetrolManual())
            rallyModeActive = routeOptions(settings, vehicle, profileOverride).rallyMode
            val result = calculateRoutes(
                origin, destination, settings, vehicleOverride = vehicle, profileOverride = profileOverride,
            )
            Triple(result, settings, vehicle)
        }.onSuccess { (triple, settings, vehicle) ->
            val (response, offlineUsed, notice) = triple
            val routes = runCatching {
                (listOf(response.primary) + response.alternatives).map { normalizeRoute(it) }
            }.getOrElse { e ->
                _ui.update { it.copy(planning = false, error = e.message ?: "Geometria de rota inválida.") }
                return@onSuccess
            }
            val ranking = if (rallyModeActive) null else computeRouteRanking(routes, settings, vehicle, profileOverride)
            val recommendedIndex = ranking?.recommendedRouteId?.removePrefix("plan-")?.toIntOrNull()?.takeIf { it in routes.indices } ?: 0
            val selectedRoute = routes[recommendedIndex]
            val plannedAnalysis = plannedRouteAnalysis(selectedRoute, "plan-$recommendedIndex")
            _ui.update {
                it.copy(
                    planning = false, plannedRoutes = routes, selectedRouteIndex = recommendedIndex, route = selectedRoute,
                    analysis = plannedAnalysis,
                    offlineRouteUsed = offlineUsed, offlineMode = !isNetworkAvailable(), notice = notice, error = null, routeRanking = ranking,
                    origin = origin, originName = originName, destination = destination, destinationName = name,
                )
            }
        }.onFailure { e ->
            _ui.update { it.copy(planning = false, error = e.message ?: "Falha ao calcular a rota.") }
        }
    }

    /** Replans the current planned route after changing route strategy or the selected vehicle. */
    fun replanCurrentRoute() {
        val ui = _ui.value
        if (ui.active || ui.planning) return
        val currentRoute = ui.route ?: ui.plannedRoutes.getOrNull(ui.selectedRouteIndex)
        val dest = ui.destination ?: currentRoute?.geometry?.lastOrNull() ?: return
        val name = ui.destinationName ?: "Destino"
        val origin = ui.origin ?: currentRoute?.geometry?.firstOrNull()
        val trail = plannedGpxTrail ?: if (currentRoute?.providerId == "gpx") currentRoute else null
        val footOverride = currentRoute?.profile?.takeIf { it == RoutingProfile.FOOT }
        if (trail != null && origin != null && GeoMath.haversineMeters(dest, trail.geometry.last()) <= 1.0) {
            scope.launch { planGpxRouteFromTrail(trail, origin, ui.originName ?: "Posição atual", name, footOverride) }
        } else {
            scope.launch {
                planRoute(dest, name, originOverride = origin, originNameOverride = ui.originName, profileOverride = footOverride)
            }
        }
    }

    /** Changes the origin and/or destination of the currently planned route and recalculates it. */
    fun updateRouteEndpoints(
        origin: GeoPoint? = null, originName: String? = null,
        destination: GeoPoint? = null, destinationName: String? = null,
    ) {
        val ui = _ui.value
        if (ui.active) {
            _ui.update { it.copy(error = "Termine a navegação para alterar os pontos da rota.") }
            return
        }
        if (ui.planning) return
        val currentRoute = ui.route ?: ui.plannedRoutes.getOrNull(ui.selectedRouteIndex)
        val currentDest = ui.destination ?: currentRoute?.geometry?.lastOrNull() ?: return
        val currentOrigin = ui.origin ?: currentRoute?.geometry?.firstOrNull() ?: return
        val newOrigin = origin ?: currentOrigin
        val newOriginName = originName?.takeIf { it.isNotBlank() } ?: if (origin != null) "Origem selecionada" else (ui.originName ?: "Posição atual")
        val newDest = destination ?: currentDest
        val newDestName = destinationName?.takeIf { it.isNotBlank() } ?: (ui.destinationName ?: "Destino")
        val destChanged = GeoMath.haversineMeters(newDest, currentDest) > 1.0
        val trail = plannedGpxTrail ?: if (currentRoute?.providerId == "gpx") currentRoute else null
        val footOverride = currentRoute?.profile?.takeIf { it == RoutingProfile.FOOT }
        if (trail != null && !destChanged) {
            scope.launch { planGpxRouteFromTrail(trail, newOrigin, newOriginName, newDestName, footOverride) }
        } else {
            scope.launch {
                planRoute(newDest, newDestName, originOverride = newOrigin, originNameOverride = newOriginName, profileOverride = footOverride)
            }
        }
    }

    /** Recalculates the current planned route with its origin at the current GPS position. */
    fun updateRouteOriginToCurrentGps() {
        val gps = currentOrigin()
        if (gps == null) {
            _ui.update { it.copy(error = "Posição atual desconhecida. Ative a localização e aguarde um sinal GPS.") }
            return
        }
        updateRouteEndpoints(origin = gps, originName = "Posição atual")
    }

    /** Scores route alternatives locally (geometry, curve/hazard analysis, weather, memory, learned fuel). */
    private suspend fun computeRouteRanking(
        routes: List<Route>, settings: AppSettings? = null, vehicleOverride: VehicleConfig? = null,
        profileOverride: RoutingProfile? = null,
    ): RouteRanking? {
        if (routes.isEmpty()) return null
        return runCatching {
            val profile = container.profileEngine.active.value
            val settingsNow = settings ?: container.settingsRepository.current()
            val vehicle = vehicleOverride ?: runCatching { container.activeVehicleConfig() }.getOrDefault(VehicleConfig.defaultPetrolManual())
            val strategy = requestStrategy(settingsNow, vehicle, profileOverride)
            val now = container.time.nowMillis()
            val weather = container.intelligence.latestWeatherBundle
            val advice = container.intelligence.driverAdvice(container.activeVehicleId, profile.profileId, profile, vehicle)
            val fallback = container.averageConsumptionFlow.value
            // For "least elevation gain", fetch elevation for the alternatives when online (respecting provider limits).
            val elevationByIndex: Map<Int, List<ElevationSample?>?> = if (strategy == RouteStrategy.LOWEST_ELEVATION &&
                settingsNow.elevationEnabled && settingsNow.onlineServicesEnabled && isNetworkAvailable()
            ) {
                routes.indices.associateWith { idx -> fetchElevationSamples(routes[idx], settingsNow) }
            } else emptyMap()
            withContext(Dispatchers.Default) {
                val candidates = routes.mapIndexed { index, route ->
                    val id = "plan-$index"
                    val analysis = container.cachedRouteAnalyzer.analyze(
                        RouteAnalysisRequest(
                            routeId = id, geometry = route.geometry, steps = route.steps, corridor = null,
                            elevationSamples = elevationByIndex[index], nowMillis = now,
                        ),
                    )
                    val horizon = minOf(analysis.distanceMeters, 2_000.0)
                    val env = if (horizon > 1.0) container.intelligence.environmentalEngine.assess(analysis, 0.0, horizon, 60.0, weather, now, profile) else null
                    val conditions = WeatherRepository.conditionsFromWeather(weather, now)
                    val memory = container.intelligence.roadMemory.suggestionsFor(analysis, 0.0, horizon, conditions, now)
                    RouteCandidate(
                        route = route, analysis = analysis, label = "Rota ${index + 1}",
                        environmentalHazards = env?.hazards.orEmpty(), weatherFreshness = env?.weatherStatus ?: WeatherFreshness.UNAVAILABLE,
                        memoryNotes = memory,
                    )
                }
                container.intelligence.routePlanner.rank(
                    candidates, profile, vehicle, advice, fallback,
                    strategy = strategy, cargoLoadKg = settingsNow.vehicleCargoKg,
                )
            }
        }.getOrNull()
    }

    fun selectPlannedRoute(index: Int) {
        val routes = _ui.value.plannedRoutes
        if (index !in routes.indices) return
        val route = routes[index]
        _ui.update { it.copy(selectedRouteIndex = index, route = route) }
        scope.launch {
            val analysis = plannedRouteAnalysis(route, "plan-$index")
            if (_ui.value.selectedRouteIndex == index && _ui.value.route === route) {
                _ui.update { it.copy(analysis = analysis) }
            }
        }
    }

    fun clearError() { _ui.update { it.copy(error = null) } }
    fun clearNotice() { _ui.update { it.copy(notice = null) } }

    suspend fun startNavigation() {
        if (_ui.value.active || _ui.value.planning) return
        val ui = _ui.value
        val route = ui.plannedRoutes.getOrNull(ui.selectedRouteIndex) ?: ui.route ?: return
        val dest = ui.destination ?: route.geometry.lastOrNull() ?: return
        val destName = ui.destinationName ?: "Destino"
        val trail = plannedGpxTrail ?: if (route.providerId == "gpx") route else null
        val prepared = runCatching {
            val p = prepareStartRoute(route, dest, destName, trail, savedCorridor = null)
            p.copy(route = normalizeRoute(p.route))
        }.getOrElse { e ->
            _ui.update { it.copy(error = e.message ?: "Não foi possível preparar a rota a partir da posição atual.") }
            return
        }
        _ui.update {
            it.copy(
                plannedRoutes = listOf(prepared.route), selectedRouteIndex = 0, route = prepared.route,
                origin = prepared.origin, originName = prepared.originName,
                destination = prepared.destination, destinationName = prepared.destinationName,
            )
        }
        beginSession(
            prepared.route, destName, prepared.destination, precomputedAnalysis = null,
            offlineRouteUsed = prepared.offlineRouteUsed, initialNotice = prepared.notice ?: ui.notice,
            existingRouteId = null, initialProgressMeters = prepared.initialProgressMeters,
            gpxTrailRoute = prepared.gpxTrail, origin = prepared.origin, originName = prepared.originName,
        )
    }

    /** Starts navigation from a saved route snapshot; joins the current GPS position or the GPX trail when needed. */
    suspend fun startSavedRoute(entity: RouteEntity) {
        if (_ui.value.active) return
        val destName = entity.destinationName ?: entity.name ?: "Destino"
        _ui.update { it.copy(analyzing = true, error = null, notice = null, destinationName = destName) }
        val preparedResult = runCatching {
            val rawLoaded = container.snapshotStore.load(entity) ?: error("O instantâneo offline desta rota não está disponível.")
            val normalizedRoute = normalizeRoute(rawLoaded.route)
            val normalizedRequest = rawLoaded.request.copy(
                routeId = entity.id, geometry = normalizedRoute.geometry, steps = normalizedRoute.steps,
            )
            val loaded = rawLoaded.copy(route = normalizedRoute, request = normalizedRequest)
            val dest = GeoPoint(entity.destLat, entity.destLon)
            val isGpx = entity.providerId == "gpx" || loaded.route.providerId == "gpx"
            val trail = if (isGpx) loaded.route else null
            val prepared = prepareStartRoute(loaded.route, dest, destName, trail, loaded.request.corridor)
            val normalizedPrepared = if (prepared.route === loaded.route) prepared else prepared.copy(route = normalizeRoute(prepared.route))
            loaded to normalizedPrepared
        }
        preparedResult.onSuccess { (loaded, prepared) ->
            val reuseSavedAnalysis = prepared.route === loaded.route
            _ui.update {
                it.copy(
                    analyzing = false, destination = prepared.destination, origin = prepared.origin,
                    originName = prepared.originName, destinationName = destName,
                )
            }
            if (reuseSavedAnalysis) {
                val analysis = withContext(container.dispatchers.default) {
                    com.roadcopilot.road.RouteAnalyzer().analyze(loaded.request)
                }
                beginSession(
                    prepared.route, destName, prepared.destination, precomputedAnalysis = analysis,
                    offlineRouteUsed = true, initialNotice = prepared.notice ?: "Rota guardada carregada offline.",
                    existingRouteId = entity.id, initialProgressMeters = prepared.initialProgressMeters,
                    gpxTrailRoute = prepared.gpxTrail, origin = prepared.origin, originName = prepared.originName,
                )
            } else {
                beginSession(
                    prepared.route, destName, prepared.destination, precomputedAnalysis = null,
                    offlineRouteUsed = prepared.offlineRouteUsed, initialNotice = prepared.notice,
                    existingRouteId = null, initialProgressMeters = prepared.initialProgressMeters,
                    gpxTrailRoute = prepared.gpxTrail, origin = prepared.origin, originName = prepared.originName,
                )
            }
        }.onFailure { e ->
            _ui.update { it.copy(analyzing = false, error = e.message ?: "Não foi possível carregar a rota guardada.") }
        }
    }

    // ------------------------------------------------------------------ analysis

    private suspend fun fetchElevationSamples(route: Route, settings: AppSettings): List<ElevationSample?>? {
        if (!settings.elevationEnabled || !settings.onlineServicesEnabled || !isNetworkAvailable()) return null
        val total = route.distanceMeters.coerceAtLeast(Polyline.lengthMeters(route.geometry))
        if (total < 20.0) return null
        val count = (total / 25.0).toInt().coerceIn(3, 101)
        val step = if (count > 1) total / (count - 1) else total
        val points = (0 until count).map { Polyline.pointAt(route.geometry, (it * step).coerceIn(0.0, total)) }
        val provider = OpenTopoDataElevationProvider(container.httpClient, settings.endpoints, RateLimiter(1_100))
        val elevations = withTimeoutOrNull(15_000L) { runCatching { provider.elevations(points).getOrThrow() }.getOrNull() } ?: return null
        if (elevations.none { it != null }) return null
        return elevations.mapIndexed { i, elevation ->
            val value: Double? = elevation
            if (value == null) null else ElevationSample((i * step).coerceIn(0.0, total), value)
        }
    }

    private suspend fun analyzeRoute(route: Route, routeId: String, fallbackCorridor: OsmCorridor? = null): Pair<RouteAnalysis, RouteAnalysisRequest> {
        val settings = container.settingsRepository.current()
        val total = route.distanceMeters.coerceAtLeast(Polyline.lengthMeters(route.geometry))
        val now = container.time.nowMillis()
        // 1) Road attributes/hazards: prefer downloaded offline region data (local), else Overpass;
        // if online enrichment is unavailable, reuse the active/saved route corridor when present.
        val routeBox = BoundingBox.of(route.geometry).expand(500.0)
        var corridor: OsmCorridor? = runCatching { container.offlineCorridorRepository.corridorForRoute(route.geometry, routeBox) }.getOrNull()
        if (corridor == null && !_ui.value.offlineRouteUsed && settings.onlineServicesEnabled && isNetworkAvailable()) {
            val provider = OverpassCorridorProvider(container.httpClient, settings.endpoints, RateLimiter(1_100))
            corridor = withTimeoutOrNull(20_000L) { runCatching { provider.corridor(route.geometry, 35).getOrThrow() }.getOrNull() }
        }
        if (corridor == null && fallbackCorridor != null) corridor = fallbackCorridor
        // 2) Elevation: at most 101 samples to respect public provider limits (100 locations/request, 1 req/s).
        val elevationSamples: List<ElevationSample?>? = fetchElevationSamples(route, settings)
        val request = RouteAnalysisRequest(
            routeId = routeId, geometry = route.geometry, steps = route.steps, corridor = corridor,
            elevationSamples = elevationSamples, corridorRadiusMeters = 35, curveProvenance = CurveProvenance.OSM_ROUTE_GEOMETRY,
            nowMillis = now,
        )
        val analysis = withContext(container.dispatchers.default) { container.cachedRouteAnalyzer.analyze(request) }
        return analysis to request
    }

    private fun stepsJson(route: Route): String = buildString {
        append("[")
        route.steps.forEachIndexed { i, s ->
            if (i > 0) append(",")
            append("{\"index\":${s.index},\"instruction\":${jsonString(s.instruction)},\"roadName\":${s.roadName?.let(::jsonString) ?: "null"},")
            append("\"distanceMeters\":${s.distanceMeters},\"durationSeconds\":${s.durationSeconds},\"type\":\"${s.maneuverType.name}\",\"modifier\":\"${s.modifier.name}\",")
            append("\"start\":${s.startOffsetMeters},\"end\":${s.endOffsetMeters}}")
        }
        append("]")
    }

    /** Loads a saved route/snapshot into the planning state (Rota completa) without starting navigation. */
    suspend fun loadSavedRouteForPlanning(entity: RouteEntity) {
        if (_ui.value.active) return
        val loaded = runCatching { container.snapshotStore.load(entity) }.getOrNull()
        if (loaded == null) {
            _ui.update { it.copy(error = "O instantâneo offline desta rota não está disponível.") }
            return
        }
        val route = loaded.route
        val dest = GeoPoint(entity.destLat, entity.destLon)
        val origin = runCatching { GeoPoint(entity.originLat, entity.originLon) }.getOrNull() ?: route.geometry.firstOrNull()
        val isGpx = entity.providerId == "gpx" || route.providerId == "gpx"
        plannedGpxTrail = if (isGpx) route else null
        val loadedAnalysis = withContext(container.dispatchers.default) {
            runCatching { com.roadcopilot.road.RouteAnalyzer().analyze(loaded.request) }.getOrNull()
        }
        _ui.update {
            it.copy(
                planning = false, analyzing = false, error = null,
                origin = origin, destination = dest,
                destinationName = entity.destinationName ?: entity.name ?: "Destino",
                originName = entity.originName, plannedSavedRouteId = entity.id,
                plannedRoutes = listOf(route), selectedRouteIndex = 0, route = route,
                analysis = loadedAnalysis,
                nearbyRoads = nearbyRoadsFrom(loaded.request.corridor),
                offlineRouteUsed = true, offlineMode = !isNetworkAvailable(), routeRanking = null,
                notice = "Rota carregada do gestor de rotas. Toque em Iniciar navegação para navegar.",
            )
        }
    }

    /** Saves the current planned/active route into the route manager (with an offline snapshot). */
    suspend fun saveCurrentRoute(name: String?): Result<RouteEntity> = runCatching {
        val ui = _ui.value
        val route = (if (ui.active) activeRoute else null) ?: ui.route ?: ui.plannedRoutes.getOrNull(ui.selectedRouteIndex)
            ?: error("Não existe uma rota planeada ou ativa para guardar.")
        val now = container.time.nowMillis()
        val requestedName = name?.trim()?.takeIf { it.isNotBlank() }
        if (ui.active && ui.currentRouteId != null) {
            val existing = db.routeDao().getRoute(ui.currentRouteId)
            if (existing != null) {
                if (requestedName != null && requestedName != existing.name) {
                    val updated = existing.copy(name = requestedName)
                    db.routeDao().upsertRoute(updated)
                    return@runCatching updated
                }
                return@runCatching existing
            }
        }
        val id = "route-" + now
        val request = RouteAnalysisRequest(routeId = id, geometry = route.geometry, steps = route.steps, nowMillis = now)
        val snapshotPath = runCatching { container.snapshotStore.save(id, request, now, rallyMode = route.rallyMode) }.getOrNull()
        val dest = destinationPoint ?: ui.destination ?: route.geometry.last()
        val destName = ui.destinationName ?: requestedName ?: "Rota guardada"
        val entity = RouteEntity(
            id = id, name = requestedName ?: destName, originName = ui.originName ?: "Posição atual", destinationName = destName,
            originLat = route.geometry.first().latitude, originLon = route.geometry.first().longitude,
            destLat = dest.latitude, destLon = dest.longitude,
            distanceMeters = route.distanceMeters, durationSeconds = route.durationSeconds, profile = route.profile.name,
            providerId = route.providerId, geometryJson = GeometryJson.encode(route.geometry), stepsJson = stepsJson(route),
            avoidTolls = route.avoidTolls, avoidHighways = route.avoidHighways, avoidUnpaved = route.avoidUnpaved,
            isOfflineCapable = snapshotPath != null, snapshotPath = snapshotPath, createdAt = now,
        )
        db.routeDao().upsertRoute(entity)
        _ui.update { it.copy(notice = "Rota guardada no gestor de rotas: ${entity.name ?: destName}.") }
        entity
    }

    /** Imports a GPX track/route as a navigable saved route (with snapshot and optional elevation). */
    suspend fun importGpxRoute(xml: String, fallbackName: String?): Result<RouteEntity> = runCatching {
        val track = GpxCodec.parse(xml)
        val name = track.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: fallbackName?.trim()?.substringBeforeLast('.')?.takeIf { it.isNotEmpty() } ?: "Rota GPX"
        val settings = container.settingsRepository.current()
        val vehicle = runCatching { container.activeVehicleConfig() }.getOrDefault(VehicleConfig.defaultPetrolManual())
        val profile = RoutePlanPolicy.effectiveProfile(vehicle, RoutingProfile.fromKey(settings.routingProfile))
        val speed = RoutePlanPolicy.averageSpeedKmh(profile, vehicle)
        val language = container.activePolicy.language
        val route = GpxCodec.toRoute(track, profile, speed, language)
        val elevation = GpxCodec.elevationSamples(track)?.map { ElevationSample(it.first, it.second) }
        val now = container.time.nowMillis()
        val id = "gpx-" + now
        val request = RouteAnalysisRequest(
            routeId = id, geometry = route.geometry, steps = route.steps,
            elevationSamples = elevation, nowMillis = now,
        )
        val snapshotPath = container.snapshotStore.save(id, request, now, rallyMode = false)
        val entity = RouteEntity(
            id = id, name = name, originName = "GPX", destinationName = name,
            originLat = route.geometry.first().latitude, originLon = route.geometry.first().longitude,
            destLat = route.geometry.last().latitude, destLon = route.geometry.last().longitude,
            distanceMeters = route.distanceMeters, durationSeconds = route.durationSeconds, profile = profile.name,
            providerId = "gpx", geometryJson = GeometryJson.encode(route.geometry), stepsJson = stepsJson(route),
            avoidTolls = false, avoidHighways = profile == RoutingProfile.BICYCLE, avoidUnpaved = false,
            isOfflineCapable = true, snapshotPath = snapshotPath, createdAt = now,
        )
        db.routeDao().upsertRoute(entity)
        entity
    }

    /** Exports a saved/active route as GPX XML (including elevation when captured in the snapshot). */
    suspend fun exportSavedRouteGpx(entity: RouteEntity): Result<String> = runCatching {
        val loaded = container.snapshotStore.load(entity)
        val route = loaded?.route ?: error("O instantâneo offline desta rota não está disponível para exportação.")
        val elevation = loaded.request.elevationSamples?.filterNotNull()?.map { it.distanceMeters to it.elevationMeters }.orEmpty()
        GpxCodec.encode(entity.name ?: entity.destinationName ?: "Rota Road Copilot", route.geometry, elevation)
    }

    private suspend fun persistRouteAndAnalysis(route: Route, routeId: String, destinationName: String, request: RouteAnalysisRequest?, analysis: RouteAnalysis) {
        runCatching {
            val now = container.time.nowMillis()
            var snapshotPath: String? = null
            if (request != null) snapshotPath = runCatching { container.snapshotStore.save(routeId, request, now, rallyMode = route.rallyMode) }.getOrNull()
            val geometryJson = GeometryJson.encode(route.geometry)
            val stepsJson = stepsJson(route)
            val dest = destinationPoint ?: route.geometry.last()
            val originPoint = route.geometry.first()
            val dao = db.routeDao()
            val existing = dao.getRoute(routeId)
            dao.upsertRoute(
                RouteEntity(
                    id = routeId, name = destinationName, originName = existing?.originName ?: _ui.value.originName ?: "Posição atual", destinationName = destinationName,
                    originLat = originPoint.latitude, originLon = originPoint.longitude, destLat = dest.latitude, destLon = dest.longitude,
                    distanceMeters = route.distanceMeters, durationSeconds = route.durationSeconds, profile = route.profile.name,
                    providerId = route.providerId, geometryJson = geometryJson, stepsJson = stepsJson, avoidTolls = route.avoidTolls,
                    avoidHighways = route.avoidHighways, avoidUnpaved = route.avoidUnpaved, isOfflineCapable = snapshotPath != null,
                    snapshotPath = snapshotPath ?: existing?.snapshotPath, createdAt = existing?.createdAt ?: now,
                ),
            )
            dao.deleteRoadSegments(routeId); dao.deleteCurves(routeId); dao.deleteHazards(routeId)
            if (analysis.roadSegments.isNotEmpty()) {
                dao.insertRoadSegments(analysis.roadSegments.map { s ->
                    RoadSegmentEntity(
                        routeId = routeId, wayId = s.wayId, name = s.name, roadClass = s.roadClass, maxspeedKph = s.maxspeedKph,
                        surface = s.surface, widthMeters = s.widthMeters, startMeters = s.startMeters, endMeters = s.endMeters, matchConfidence = s.matchConfidence,
                    )
                })
            }
            if (analysis.curves.isNotEmpty()) {
                dao.insertCurves(analysis.curves.map { rc ->
                    val c = rc.curve
                    CurveEntity(
                        routeId = routeId, curveId = c.id, roadId = c.roadId, category = c.category.name, direction = c.direction.name,
                        shape = c.shape.name, lengthMeters = c.lengthMeters, minRadiusMeters = c.minRadiusMeters, avgRadiusMeters = c.avgRadiusMeters,
                        maxCurvature = c.maxCurvature, totalHeadingChangeDeg = c.totalHeadingChangeDeg, confidence = c.confidence,
                        startOffsetMeters = c.startOffsetMeters, endOffsetMeters = c.endOffsetMeters, startLat = c.start.latitude, startLon = c.start.longitude,
                        endLat = c.end.latitude, endLon = c.end.longitude, roadName = rc.roadName, wayId = rc.wayId, sequenceId = c.sequenceId,
                        relatedHazardIdsJson = rc.relatedHazardIds.joinToString(",", "[", "]") { jsonString(it) }, analysisVersion = analysis.analysisVersion,
                    )
                })
            }
            if (analysis.hazards.isNotEmpty()) {
                dao.insertHazards(analysis.hazards.map { h ->
                    HazardEntity(
                        routeId = routeId, hazardId = h.id, type = h.type.name, category = h.category.name, severity = h.severity.name,
                        mapping = h.mapping.name, source = h.source.name, confidence = h.confidence, startOffsetMeters = h.startOffsetMeters,
                        endOffsetMeters = h.endOffsetMeters, lat = h.location.latitude, lon = h.location.longitude, roadId = h.roadId,
                        relatedCurveId = h.relatedCurveId, attributesJson = h.attributes.entries.joinToString(",", "{", "}") { (k, v) -> "${jsonString(k)}:${jsonString(v)}" },
                    )
                })
            }
        }
    }

    private fun jsonString(value: String): String = buildString {
        append('"')
        for (c in value) when (c) {
            '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
            else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
        }
        append('"')
    }

    // ------------------------------------------------------------------ session lifecycle

    private suspend fun beginSession(
        route: Route, destinationName: String, destination: GeoPoint, precomputedAnalysis: RouteAnalysis?,
        offlineRouteUsed: Boolean, initialNotice: String?, existingRouteId: String? = null,
        initialProgressMeters: Double = 0.0, gpxTrailRoute: Route? = null,
        origin: GeoPoint? = null, originName: String? = null,
    ) {
        if (_ui.value.active || ending) return
        ending = false
        _ui.update { it.copy(analyzing = true, error = null) }
        try {
            val routeId = existingRouteId ?: ("route-" + container.time.nowMillis())
            var request: RouteAnalysisRequest? = null
            val analysis: RouteAnalysis
            if (precomputedAnalysis != null) {
                analysis = precomputedAnalysis
                // Rebuild the request from the snapshot so a fresh snapshot can be stored if needed.
                container.snapshotStore.load(db.routeDao().getRoute(routeId) ?: RouteEntity(
                    id = routeId, originLat = route.geometry.first().latitude, originLon = route.geometry.first().longitude,
                    destLat = destination.latitude, destLon = destination.longitude, distanceMeters = route.distanceMeters,
                    durationSeconds = route.durationSeconds, profile = route.profile.name, providerId = route.providerId,
                    geometryJson = "[]", stepsJson = "[]", createdAt = container.time.nowMillis(),
                ))?.let { request = it.request }
            } else {
                val result = analyzeRoute(route, routeId)
                analysis = result.first
                request = result.second
            }
            this.destinationName = destinationName
            this.destinationPoint = destination
            activeCorridor = request?.corridor
            activeCorridorGraph = null
            activeGpxTrail = gpxTrailRoute
            plannedGpxTrail = null
            persistRouteAndAnalysis(route, routeId, destinationName, request, analysis)
            container.snapshotStore.snapshotFile(routeId).let { if (request != null && !it.exists()) runCatching { container.snapshotStore.save(routeId, request!!, container.time.nowMillis(), rallyMode = route.rallyMode) } }

            val newSessionId = UUID.randomUUID().toString()
            sessionId = newSessionId
            generation = routeAuthority.beginSession(newSessionId, routeId)
            activeRoute = route; activeAnalysis = analysis; activeRouteId = routeId
            val pipeline = NavigationPipeline(
                sessionId = newSessionId, routeGeneration = generation, routeId = routeId,
                geometry = route.geometry, steps = route.steps, events = mapRouteEvents(analysis),
                initialProgressMeters = initialProgressMeters, initialState = NavigationState.INITIALIZING,
                roadAlternatives = buildRoadAlternatives(request?.corridor, analysis),
            )
            navigationPipeline = pipeline
            rerouteToken = null
            recalcJob?.cancel(); recalcJob = null
            container.copilotEngine.onRoute(analysis, generation, newSessionId)
            container.gearAdvisor.reset(); container.setGearResult(null)
            lastAlertHazardId = null; arrivalHandled = false; recalculating = false; lastRecalcAttemptAt = 0L; manualGearOverride = null
            previousObservedGear = null; previousObservedRpm = null; lastFix = null; lastFixTimestamp = 0L; lastFixReceivedAtMillis = 0L
            lastNewsletterServiceUpdate = 0L
            container.latestNavigationSnapshot = pipeline.currentSnapshot
            container.navigationClockMillis = 0L

            val settings = container.settingsRepository.current()
            val profile = container.profileEngine.active.value
            val now = container.time.nowMillis()
            if (settings.tripRecordingEnabled) {
                val newTripId = "trip-" + now
                tripId = newTripId; container.currentTripId = newTripId
                val vehicle = runCatching { container.activeVehicleConfig() }.getOrDefault(VehicleConfig.defaultPetrolManual())
                tripRecorder = TripRecorder(
                    tripId = newTripId, vehicleId = container.activeVehicleId, initialProfileId = profile.profileId,
                    initialProfileType = profile.profileType, initialSettings = profile.configuration.analytics, startedAtMillis = now,
                    curves = analysis.curves.map { rc -> CurveRef(rc.id, rc.curve.category, rc.curve.direction, rc.entryOffsetMeters, rc.exitOffsetMeters) },
                    hazardOffsetsMeters = analysis.hazards.mapNotNull { it.startOffsetMeters }, routeId = routeId,
                    fuelPricePerLiter = settings.fuelPricePerLiter.takeIf { it > 0.0 }, maxRpm = vehicle.maxRpm, trackSampleIntervalMs = 5_000L,
                )
                runCatching { db.tripProfileDao().insert(TripProfileSegmentEntity(tripId = newTripId, profileId = profile.profileId, profileType = profile.profileType.name, startedAtMillis = now)) }
                container.telemetry.resetTripFuel()
            } else {
                tripId = null; container.currentTripId = null; tripRecorder = null
            }
            announcedIntelligenceKeys.clear(); announcedEnvironmentalKeys.clear(); lastEnvAnnounceAtByType.clear()
            lastWeatherFetchAttemptAt = now; lastWeatherFetchProgress = 0.0
            replayRecorder = if (tripRecorder != null && tripId != null) {
                ReplayRecorder(
                    tripId = tripId!!, routeId = routeId, vehicleId = container.activeVehicleId, profileId = profile.profileId,
                    analysis = analysis, minIntervalMs = 1_000L,
                )
            } else null
            if (tripId != null && settings.learningEnabled) {
                runCatching { container.intelligence.beginLearningTrip(tripId!!, container.activeVehicleId, profile.profileId) }
            }
            container.intelligence.resetLive()
            weatherJob?.cancel()
            val startPoint = analysis.pointAt(0.0)
            weatherJob = scope.launch {
                runCatching { container.intelligence.refreshWeather(settings, startPoint.latitude, startPoint.longitude, false) }
            }

            val useSimulation = settings.developerMode && settings.simulationEnabled
            container.simulatorSpeedKmh = settings.simulatedSpeedKmh
            container.simulatorDropout = settings.developerMode && settings.simulationGpsDropout
            vehicleMoving = false
            movingSinceMillis = null
            stationarySinceMillis = null
            lastMovementProgress = initialProgressMeters
            lastMovementProgressAt = 0L
            container.navigationActive = true
            container.vehicleMoving = false
            _ui.update {
                it.copy(
                    active = true, analyzing = false, route = route, analysis = analysis, progress = null, routeGeneration = generation,
                    tripId = tripId, simulation = useSimulation, offlineRouteUsed = offlineRouteUsed, offlineMode = !isNetworkAvailable(),
                    origin = origin ?: route.geometry.firstOrNull(), originName = originName ?: it.originName ?: "Posição atual",
                    destination = destination, destinationName = destinationName, notice = initialNotice, error = null,
                    gpsPosition = null, gpsBearingDegrees = null, gpsSpeedKmh = null,
                    currentRouteId = routeId, profileName = profile.name, profileType = profile.profileType.name,
                    snapshot = container.copilotEngine.snapshot.value, plannedRoutes = listOf(route), routeRanking = null, plannedSavedRouteId = null,
                    nearbyRoads = nearbyRoadsFrom(request?.corridor),
                )
            }
            NavigationService.start(
                context, "Road Copilot — $destinationName",
                "A preparar orientações… ${if (useSimulation) "(simulação)" else ""}".trim(),
            )
            // OBD connection: mock in developer mode, real only when auto-connect or mock is configured.
            if (settings.developerMode && settings.mockObdEnabled) {
                runCatching { container.connectObd() }
            } else if (settings.obdAutoConnect && settings.obdAdapterAddress != null) {
                runCatching { container.connectObd() }
            }
            updateCarBridge(pipeline.currentSnapshot, null, container.copilotEngine.snapshot.value)
            val waitingSnapshot = pipeline.markWaitingForGps(now)
            container.latestNavigationSnapshot = waitingSnapshot
            _ui.update { it.copy(snapshot = container.copilotEngine.snapshot.value) }
            if (useSimulation) startSimulation(route, initialProgressMeters) else startRealLocation()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ending = false
            activeRoute = null; activeAnalysis = null; activeRouteId = null; navigationPipeline = null
            routeAuthority.endSession()
            vehicleMoving = false
            movingSinceMillis = null
            stationarySinceMillis = null
            lastMovementProgressAt = 0L
            container.navigationActive = false
            container.vehicleMoving = false
            container.latestNavigationSnapshot = null
            _ui.update { it.copy(active = false, analyzing = false, error = e.message ?: "Falha ao iniciar a navegação.") }
        }
    }

    private fun startRealLocation() {
        simJob?.cancel(); simJob = null
        locationJob?.cancel()
        if (!container.locationProvider.hasPermission()) {
            _ui.update { it.copy(notice = "Permissão de localização em falta: conceda-a para navegar com GPS real ou ative a simulação no modo de programador.") }
            return
        }
        locationJob = scope.launch {
            try {
                container.locationProvider.locationUpdates(1_000L, 0f).collect { fix -> onLocationFix(fix, simulated = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(notice = "Localização indisponível: ${e.message}. Verifique o GPS e as permissões.") }
            }
        }
        gpsLostJob?.cancel()
        gpsLostJob = scope.launch {
            while (isActive) {
                delay(1_000)
                if (!_ui.value.active || arrivalHandled) continue
                val now = container.time.nowMillis()
                val lastReceipt = lastFixReceivedAtMillis
                if (lastReceipt > 0L && now - lastReceipt > 3_000L) onGpsLostTick(now)
            }
        }
    }

    private fun startSimulation(route: Route, startOffsetMeters: Double = 0.0) {
        locationJob?.cancel(); locationJob = null; gpsLostJob?.cancel(); gpsLostJob = null
        simJob?.cancel()
        val simulator = RouteSimulator(route.geometry, startOffsetMeters = startOffsetMeters, initialSpeedKmh = container.simulatorSpeedKmh)
        simJob = scope.launch {
            while (isActive) {
                delay(1_000)
                if (!_ui.value.active) break
                simulator.speedKmh = container.simulatorSpeedKmh.coerceIn(0.0, 200.0)
                simulator.gpsDropout = container.simulatorDropout
                val fix = simulator.advance(1.0)
                if (fix != null) onLocationFix(fix, simulated = true) else onGpsLostTick(simulator.timestampMillis)
            }
        }
    }

    private suspend fun onLocationFix(fix: LocationFix, simulated: Boolean) = sessionMutex.withLock {
        if (!_ui.value.active || ending || arrivalHandled) return@withLock
        val pipeline = navigationPipeline ?: return@withLock
        val now = container.time.nowMillis()
        val referenceNow = if (simulated) fix.timestampMillis else now
        val snapshot = pipeline.onFix(fix, referenceNow)
        container.latestNavigationSnapshot = snapshot
        if (snapshot.gpsRejectionReason != null) {
            // Invalid/stale/out-of-order/jump fixes never enter the authoritative state. Only a
            // degraded authoritative transition is propagated to the copilot/UI.
            if (snapshot.state == NavigationState.GPS_DEGRADED) {
                val progress = pipeline.lastProgress
                if (progress != null) processSnapshot(snapshot, null, simulated)
            }
            return@withLock
        }
        lastFix = fix
        lastFixTimestamp = snapshot.gpsTimestampMillis
        if (!simulated) lastFixReceivedAtMillis = now
        container.telemetry.onGpsSpeed(snapshot.speedMps, snapshot.gpsTimestampMillis)
        processSnapshot(snapshot, fix, simulated)
    }

    private suspend fun onGpsLostTick(timestampMillis: Long) = sessionMutex.withLock {
        if (!_ui.value.active || ending || arrivalHandled) return@withLock
        val pipeline = navigationPipeline ?: return@withLock
        val snapshot = pipeline.onGpsLost(timestampMillis)
        container.latestNavigationSnapshot = snapshot
        processSnapshot(snapshot, pipeline.lastAcceptedFix, _ui.value.simulation)
    }

    /** Returns the effective speed (km/h) used for movement gating and guidance pacing. */
    private fun updateMovementState(now: Long, speedKmh: Double?, snapshot: NavigationSnapshot): Double {
        val measuredSpeed = speedKmh?.takeIf { it.isFinite() && it >= 0.0 }
        var speed = measuredSpeed ?: 0.0
        // Fallback when no usable OBD/GPS speed reading exists: derive it from authoritative
        // route-progress change and from the filtered GPS speed estimate.
        if (speed < 0.5) {
            val dt = (now - lastMovementProgressAt) / 1000.0
            if (lastMovementProgressAt > 0L && dt in 0.2..10.0) {
                val delta = snapshot.distanceAlongRouteMeters - lastMovementProgress
                if (delta > 1.5) {
                    val progressSpeedKmh = delta / dt * 3.6
                    if (progressSpeedKmh.isFinite() && progressSpeedKmh >= 0.0) speed = progressSpeedKmh
                }
            }
            val gpsKmh = snapshot.speedMps * 3.6
            if (gpsKmh >= 3.0 && snapshot.speedConfidence >= 0.35 && speed < 3.0) speed = gpsKmh
        }
        lastMovementProgress = snapshot.distanceAlongRouteMeters
        lastMovementProgressAt = now
        if (speed >= 3.0) {
            if (movingSinceMillis == null) movingSinceMillis = now
            stationarySinceMillis = null
            if (now - (movingSinceMillis ?: now) >= 800L) vehicleMoving = true
        } else if (speed <= 1.0) {
            movingSinceMillis = null
            if (stationarySinceMillis == null) stationarySinceMillis = now
            if (now - (stationarySinceMillis ?: now) >= 1_200L) vehicleMoving = false
        } else {
            // Between 1 and 3 km/h keep the previous state (hysteresis against GPS jitter).
            stationarySinceMillis = null
        }
        container.vehicleMoving = vehicleMoving
        return speed
    }

    private suspend fun processSnapshot(snapshotInput: NavigationSnapshot, fix: LocationFix?, simulated: Boolean) {
        val pipeline = navigationPipeline ?: return
        val analysis = activeAnalysis ?: return
        val route = activeRoute ?: return
        val progress = pipeline.lastProgress ?: return
        val now = container.time.nowMillis()
        var snapshot = snapshotInput

        // Returned to the old route while a recalculation is in flight: cancel the transaction and
        // recover instead of letting a stale asynchronous route replace the current route.
        if (snapshot.state == NavigationState.REROUTING && progress.status == MatchStatus.ON_ROUTE && snapshot.routeMatchConfidence >= 0.45) {
            recalcJob?.cancel(); recalcJob = null
            rerouteToken = null
            recalculating = false
            snapshot = pipeline.recoverToRoute(if (simulated && snapshot.gpsTimestampMillis > 0L) snapshot.gpsTimestampMillis else now)
            container.copilotEngine.onNavigationStateChanged(
                snapshot.sessionId, snapshot.routeGeneration, snapshot.state, now, snapshot.distanceAlongRouteMeters,
            )
        }

        // Off-route confirmation: invalidate old guidance, begin a controlled rerouting transaction.
        if (snapshot.state == NavigationState.OFF_ROUTE && pipeline.shouldRecalculate && !recalculating && now - lastRecalcAttemptAt >= 8_000L) {
            val token = routeAuthority.beginReroute()
            if (token != null) {
                lastRecalcAttemptAt = now
                recalculating = true
                rerouteToken = token
                snapshot = pipeline.beginRerouting(now)
                val cancelled = container.copilotEngine.onNavigationStateChanged(
                    snapshot.sessionId, snapshot.routeGeneration, snapshot.state, now, snapshot.distanceAlongRouteMeters,
                )
                if (cancelled.isNotEmpty() || container.copilotEngine.isSpeaking) {
                    container.speechSynthesizer.stop()
                }
                recalcJob?.cancel()
                recalcJob = scope.launch { recalculateRoute(progress, token, snapshot) }
            }
        }

        val speedState = container.telemetry.speedState.value
        val obdSpeed = speedState.activeSpeedKmh?.takeIf {
            it.isFinite() && it >= 0.0 && speedState.activeSource != SpeedSource.NONE && speedState.activeSource != SpeedSource.GPS
        }
        val gpsSpeedKmh = snapshot.speedMps * 3.6
        val chosenSpeedKmh = when {
            obdSpeed != null && (obdSpeed >= 0.5 || snapshot.speedConfidence < 0.35) -> obdSpeed
            snapshot.speedMps > 0.0 -> gpsSpeedKmh
            else -> obdSpeed ?: gpsSpeedKmh
        }
        val effectiveSpeedKmh = updateMovementState(now, chosenSpeedKmh, snapshot)
        val speedMps = effectiveSpeedKmh / 3.6
        val routeValid = snapshot.state in setOf(NavigationState.NAVIGATING, NavigationState.RECOVERING, NavigationState.GPS_DEGRADED) &&
            !snapshot.deadReckoned && !snapshot.arrived
        val copilotTimestamp = if (simulated && snapshot.gpsTimestampMillis > 0L) snapshot.gpsTimestampMillis else now
        container.navigationClockMillis = copilotTimestamp
        val newRequests = container.copilotEngine.onVehicleState(
            com.roadcopilot.copilot.CopilotVehicleState(
                timestampMillis = copilotTimestamp,
                progressMeters = snapshot.distanceAlongRouteMeters,
                speedMps = speedMps,
                speedSourceLabel = speedState.activeSource.name,
                gpsAccuracyMeters = snapshot.gpsAccuracyMeters,
                isMoving = vehicleMoving,
                sessionId = snapshot.sessionId,
                routeGeneration = snapshot.routeGeneration,
                navigationState = snapshot.state,
                gpsConfidence = snapshot.gpsConfidence,
                routeMatchConfidence = snapshot.routeMatchConfidence,
                snapshotVersion = snapshot.version,
                nextManeuverStepIndex = snapshot.nextManeuver?.stepIndex,
                nextManeuverDistanceMeters = snapshot.distanceToNextManeuverMeters,
                nextManeuverLifecycle = snapshot.nextManeuver?.lifecycle,
                routeValid = routeValid,
            ),
        )
        val recorder = tripRecorder
        val replayMarkerRecorder = replayRecorder
        for (request in newRequests) {
            if (request.stage != AnnouncementStage.COMPLETION && recorder != null) {
                request.curveId?.let { curveId -> recorder.onCurveAnnouncement(curveId, request.scheduledDistanceMeters ?: 0.0) }
            }
            if (replayMarkerRecorder != null) addReplayMarkerForRequest(request, analysis, replayMarkerRecorder)
        }

        evaluateGearAndTrip(progress, fix, now)
        evaluateIntelligence(progress, fix, now, simulated)

        val copilotSnapshot = container.copilotEngine.snapshot.value
        container.latestNavigationSnapshot = snapshot
        container.currentProgressMeters = snapshot.distanceAlongRouteMeters
        val vehicleBearing = snapshot.filteredHeadingDegrees ?: snapshot.headingDegrees
            ?: runCatching { Polyline.headingAt(route.geometry, snapshot.distanceAlongRouteMeters) }.getOrNull()
        val guidanceSuppressed = snapshot.state in setOf(
            NavigationState.OFF_ROUTE, NavigationState.REROUTING, NavigationState.STOPPED,
            NavigationState.IDLE, NavigationState.WAITING_FOR_GPS,
        ) || snapshot.deadReckoned || snapshot.routeMatchConfidence < 0.35
        _ui.update {
            it.copy(
                progress = progress.copy(
                    progressMeters = snapshot.distanceAlongRouteMeters,
                    distanceRemainingMeters = snapshot.remainingRouteDistanceMeters,
                    status = if (snapshot.state == NavigationState.OFF_ROUTE) MatchStatus.OFF_ROUTE else progress.status,
                    confidence = snapshot.routeMatchConfidence,
                    lateralMeters = snapshot.lateralDistanceMeters ?: 0.0,
                    matchedPoint = snapshot.matchedPosition,
                    matchedSegmentIndex = snapshot.matchedSegmentIndex,
                    gpsConfidence = snapshot.gpsConfidence,
                    speedMps = snapshot.speedMps,
                    headingDegrees = snapshot.headingDegrees,
                    nextManeuver = if (guidanceSuppressed) null else progress.nextManeuver,
                    distanceToNextManeuverMeters = if (guidanceSuppressed) null else progress.distanceToNextManeuverMeters,
                ),
                snapshot = copilotSnapshot,
                routeGeneration = snapshot.routeGeneration,
                vehicleBearingDegrees = vehicleBearing,
                gpsPosition = snapshot.rawPosition ?: it.gpsPosition,
                gpsBearingDegrees = snapshot.filteredHeadingDegrees ?: snapshot.headingDegrees ?: it.gpsBearingDegrees,
                gpsSpeedKmh = if (snapshot.gpsTimestampMillis > 0L) snapshot.speedMps * 3.6 else it.gpsSpeedKmh,
            )
        }

        // Arrival handling: allow the final utterance to finish (queued or already speaking), then stop.
        if ((snapshot.arrived || progress.arrived) && !arrivalHandled) {
            arrivalHandled = true
            _ui.update { it.copy(notice = "Chegou ao destino.") }
            finishingJob?.cancel()
            finishingJob = scope.launch {
                val deadline = container.time.nowMillis() + 8_000L
                while ((container.copilotEngine.queue.size() > 0 || container.copilotEngine.isSpeaking) &&
                    container.time.nowMillis() < deadline
                ) {
                    delay(150)
                }
                stopNavigationInternal(arrived = true)
            }
        }
        updateCarBridge(snapshot, progress, copilotSnapshot)
        updateServiceNotification(snapshot)
    }

    private suspend fun onProfileChanged(profile: DrivingProfile) {
        val now = container.time.nowMillis()
        if (_ui.value.active && tripRecorder != null) {
            tripRecorder?.onProfileChanged(profile.profileId, profile.profileType, profile.configuration.analytics, now)
            runCatching {
                db.tripProfileDao().closeOpenSegments(container.currentTripId ?: return@runCatching, now)
                db.tripProfileDao().insert(TripProfileSegmentEntity(tripId = container.currentTripId ?: "", profileId = profile.profileId, profileType = profile.profileType.name, startedAtMillis = now))
            }
        }
        _ui.update { it.copy(profileName = profile.name, profileType = profile.profileType.name, snapshot = container.copilotEngine.snapshot.value) }
    }

    private fun sampleValue(samples: Map<ParameterId, com.roadcopilot.vehicle.TelemetrySample>, id: ParameterId): Double? {
        val s = samples[id] ?: return null
        if (s.status != TelemetryStatus.AVAILABLE || s.estimated) return null
        return s.value?.takeIf { it.isFinite() }
    }

    private fun derivedValue(samples: Map<ParameterId, com.roadcopilot.vehicle.TelemetrySample>, id: ParameterId): Double? {
        val s = samples[id] ?: return null
        if (s.status != TelemetryStatus.AVAILABLE) return null
        return s.value?.takeIf { it.isFinite() }
    }

    private suspend fun evaluateGearAndTrip(progress: RouteProgress, fix: LocationFix?, now: Long) {
        val samples = container.telemetry.samples.value
        val speedState = container.telemetry.speedState.value
        val profile = container.profileEngine.active.value
        val vehicle = runCatching { container.activeVehicleConfig() }.getOrDefault(VehicleConfig.defaultPetrolManual())
        val analysis = activeAnalysis
        val rpm = sampleValue(samples, ParameterId.ENGINE_RPM)
        val speed = speedState.activeSpeedKmh
        val obdGear = sampleValue(samples, ParameterId.CURRENT_GEAR)?.roundToInt()?.takeIf { it in -1..12 }
        val gear = manualGearOverride ?: obdGear
        val gearSource = when {
            manualGearOverride != null -> GearSource.DRIVER_SELECTED
            obdGear != null && container.activeGateway.isMock -> GearSource.SIMULATION
            obdGear != null -> GearSource.OBD_EXTENSION
            else -> GearSource.UNKNOWN
        }
        val load = sampleValue(samples, ParameterId.ENGINE_LOAD)
        val throttle = sampleValue(samples, ParameterId.THROTTLE_POSITION) ?: sampleValue(samples, ParameterId.ACCELERATOR_PEDAL_D)
        val rpmSample = samples[ParameterId.ENGINE_RPM]
        val speedValid = speedState.activeSource != SpeedSource.NONE && speed != null
        val operating = VehicleOperatingState(
            rpm = rpm, speedKmh = speed, currentGear = gear, gearSource = gearSource, throttlePercent = throttle,
            acceleratorPercent = throttle, engineLoadPercent = load, coolantTempC = sampleValue(samples, ParameterId.COOLANT_TEMPERATURE),
            longitudinalAccelerationMps2 = derivedValue(samples, ParameterId.LONGITUDINAL_ACCELERATION),
            rpmFromObd = rpmSample != null && rpmSample.status == TelemetryStatus.AVAILABLE,
            speedSourceValid = speedValid,
            telemetryFresh = rpm != null && rpmSample?.status == TelemetryStatus.AVAILABLE && speedValid,
            fuelRateLph = sampleValue(samples, ParameterId.ENGINE_FUEL_RATE),
            batterySocPercent = sampleValue(samples, ParameterId.BATTERY_STATE_OF_CHARGE),
            motorPowerKw = sampleValue(samples, ParameterId.MOTOR_POWER),
            motorSpeedRpm = sampleValue(samples, ParameterId.MOTOR_SPEED),
            timestampMillis = now,
            cargoLoadKg = container.currentSettings.vehicleCargoKg,
        )
        val gradient = analysis?.elevationProfile?.gradientAt(progress.progressMeters)
        val nextCurve = analysis?.curves?.firstOrNull { it.entryOffsetMeters >= progress.progressMeters - 2.0 && it.entryOffsetMeters - progress.progressMeters <= 400.0 }?.let { rc ->
            val segment = analysis.roadSegmentAt(rc.entryOffsetMeters)
            UpcomingCurveInfo(
                curveId = rc.id, category = rc.curve.category, direction = rc.curve.direction,
                distanceToEntryMeters = (rc.entryOffsetMeters - progress.progressMeters).coerceAtLeast(0.0),
                minRadiusMeters = rc.curve.minRadiusMeters, surfacePaved = segment?.attributes?.isPaved,
                insideCurve = progress.progressMeters >= rc.entryOffsetMeters && progress.progressMeters <= rc.exitOffsetMeters,
                confidence = rc.curve.confidence,
            )
        }
        val steepDescentAhead = analysis?.hazards?.any { h ->
            (h.type == HazardType.STEEP_DESCENT || h.type == HazardType.DESCENT_BEFORE_SHARP_CURVE) &&
                (h.endOffsetMeters ?: h.startOffsetMeters ?: 0.0) >= progress.progressMeters &&
                ((h.startOffsetMeters ?: 0.0) - progress.progressMeters) <= 350.0
        } ?: false
        val road = RoadContext(gradientPercent = gradient, upcomingCurve = nextCurve, upcomingSteepDescent = steepDescentAhead)
        val gearResult = container.gearAdvisor.evaluate(operating, road, vehicle, profile)
        container.setGearResult(gearResult)
        val recommendation = gearResult.recommendation
        if (gearResult.newRecommendation && recommendation != null) {
            // Gear advice stays visual only: spoken output is reserved for route guidance.
            container.persistGearRecommendation(recommendation, tripId, voiceDelivered = false)
        }
        // Actual gear changes (observable gear signal or driver-selected gear) for the gear history.
        val observedGear = gear?.takeIf { it in 1..12 }
        val previous = previousObservedGear
        if (observedGear != null) {
            if (previous != null && previous != observedGear) {
                val matchingRecommendation = recommendation?.takeIf { it.suggestedGear == observedGear }?.recommendationId
                container.persistGearShiftEvent(
                    GearShiftEventEntity(
                        timestampMillis = now, tripId = tripId, previousGear = previous, newGear = observedGear,
                        previousRpm = previousObservedRpm, newRpm = rpm, vehicleSpeedKmh = speed, profileId = profile.profileId,
                        recommendationId = matchingRecommendation,
                    ),
                )
            }
            previousObservedGear = observedGear
            previousObservedRpm = rpm
        }

        // Trip recording.
        val recorder = tripRecorder ?: return
        val roadElevation = analysis?.elevationProfile?.elevationAt(progress.progressMeters)
        val tick = TripTick(
            timestampMillis = now, latitude = fix?.latitude, longitude = fix?.longitude,
            speedKmh = speed, speedValid = speedValid,
            longitudinalAccelMps2 = derivedValue(samples, ParameterId.LONGITUDINAL_ACCELERATION),
            lateralAccelMps2 = derivedValue(samples, ParameterId.LATERAL_ACCELERATION),
            rpm = rpm, engineLoadPercent = load, fuelRateLph = sampleValue(samples, ParameterId.ENGINE_FUEL_RATE),
            fuelLevelPercent = sampleValue(samples, ParameterId.FUEL_LEVEL), coolantTempC = sampleValue(samples, ParameterId.COOLANT_TEMPERATURE),
            speedLimitKmh = analysis?.speedLimitAt(progress.progressMeters), roadElevationMeters = roadElevation,
            currentGear = observedGear, profileId = profile.profileId,
        )
        runCatching { recorder.onTick(tick, progressMeters = if (progress.gpsLost) null else progress.progressMeters) }
    }

    // ------------------------------------------------------------------ advanced intelligence (per-tick)

    private fun addReplayMarkerForRequest(request: SpeechRequest, analysis: RouteAnalysis, recorder: ReplayRecorder) {
        val category = request.category
        val offset: Double = (when (category) {
            AnnouncementCategory.CURVE -> request.curveId?.let { id -> analysis.curves.firstOrNull { it.id == id }?.entryOffsetMeters }
            AnnouncementCategory.HAZARD, AnnouncementCategory.ELEVATION -> {
                val h = request.hazardId?.let { hid -> analysis.hazards.firstOrNull { it.id == hid } }
                h?.startOffsetMeters
            }
            AnnouncementCategory.NAVIGATION -> request.targetId?.toIntOrNull()?.let { idx -> analysis.maneuvers.firstOrNull { it.stepIndex == idx }?.startOffsetMeters }
            else -> null
        }) ?: return
        val severity = when (request.priority) {
            com.roadcopilot.copilot.AnnouncementPriority.CRITICAL_VEHICLE_SAFETY, com.roadcopilot.copilot.AnnouncementPriority.IMMEDIATE_ROAD_HAZARD -> "HIGH"
            com.roadcopilot.copilot.AnnouncementPriority.UPCOMING_SHARP_CURVE -> "MEDIUM"
            else -> "INFO"
        }
        recorder.addRouteMarker(
            request.createdAtMillis, category.name, request.text.take(120), request.text.take(120), severity, offset,
            mapOf("stage" to request.stage.name, "targetId" to (request.targetId ?: "")),
        )
    }

    /**
     * Per-tick integration of the predictive road, environmental, confidence, context, memory,
     * learning, calibration, diagnostic and replay systems. Advisory intelligence stays visual and
     * in replay markers; spoken output is reserved for CopilotEngine route guidance (maneuvers,
     * curves, hazards/elevation) so the voice never drifts into unrelated chatter.
     */
    private suspend fun evaluateIntelligence(progress: RouteProgress, fix: LocationFix?, now: Long, simulated: Boolean) {
        val analysis = activeAnalysis ?: return
        val profile = container.profileEngine.active.value
        val vehicle = runCatching { container.activeVehicleConfig() }.getOrDefault(VehicleConfig.defaultPetrolManual())
        val manager = container.intelligence
        val settings = container.currentSettings
        val samples = container.telemetry.samples.value
        val speedState = container.telemetry.speedState.value
        val speed = speedState.activeSpeedKmh ?: fix?.speedMps?.times(3.6)
        val rpm = sampleValue(samples, ParameterId.ENGINE_RPM)
        val obdGear = sampleValue(samples, ParameterId.CURRENT_GEAR)?.roundToInt()?.takeIf { it in -1..12 }
        val gear = manualGearOverride ?: obdGear
        val load = sampleValue(samples, ParameterId.ENGINE_LOAD)
        val throttle = sampleValue(samples, ParameterId.THROTTLE_POSITION) ?: sampleValue(samples, ParameterId.ACCELERATOR_PEDAL_D)
        val fuelRate = sampleValue(samples, ParameterId.ENGINE_FUEL_RATE)
        val aLong = derivedValue(samples, ParameterId.LONGITUDINAL_ACCELERATION)
        val aLat = derivedValue(samples, ParameterId.LATERAL_ACCELERATION)
        val progressM = progress.progressMeters
        val speedValue = speed ?: 0.0
        val telemetryFresh = speed != null || rpm != null || load != null

        // Telemetry learning, calibration and predictive diagnostics.
        val diagValues = HashMap<ParameterId, Double>()
        for (param in DIAGNOSTIC_PARAMETERS) sampleValue(samples, param)?.let { diagValues[param] = it }
        manager.onTelemetryTick(container.activeVehicleId, vehicle, now, rpm, speed, gear, load, fuelRate, diagValues)

        val activeTrip = tripId
        if (activeTrip != null && settings.learningEnabled && manager.driverLearning.hasActiveTrip(activeTrip)) {
            manager.observeLearningTick(
                activeTrip,
                DriverTick(
                    timestampMillis = now, speedKmh = speedValue, rpm = rpm, gear = gear?.takeIf { it in 0..12 },
                    engineLoadPercent = load, throttlePercent = throttle, longitudinalAccelMps2 = aLong, lateralAccelMps2 = aLat,
                    fuelRateLph = fuelRate, gradientPercent = analysis.elevationProfile?.gradientAt(progressM),
                    roadClass = analysis.roadSegmentAt(progressM)?.roadClass, speedLimitKmh = analysis.speedLimitAt(progressM),
                ),
                profile,
            )
        }

        // 3D replay frame.
        replayRecorder?.let { recorder ->
            val point = fix?.point ?: analysis.pointAt(progressM)
            recorder.record(
                ReplayFrameInput(
                    timestampMillis = now, latitude = point.latitude, longitude = point.longitude,
                    altitudeMeters = fix?.altitudeMeters, speedKmh = speed,
                    headingDegrees = fix?.bearingDegrees ?: analysis.headingAt(progressM), rpm = rpm,
                    gear = gear?.takeIf { it in 0..12 }, throttlePercent = throttle, engineLoadPercent = load,
                    lateralAccelMps2 = aLat, longitudinalAccelMps2 = aLong, fuelRateLph = fuelRate,
                    routeProgressMeters = if (progress.gpsLost) null else progressM,
                    roadName = analysis.roadSegmentAt(progressM)?.name,
                ),
            )
        }

        // Scheduled weather refresh (cached/stale handling is inside the repository).
        val weather = manager.latestWeatherBundle
        val cacheWindowMs = settings.weatherCacheMinutes.coerceIn(5, 720) * 60_000L
        val weatherOld = weather == null || now - weather.fetchedAtMillis > maxOf(cacheWindowMs, 10 * 60_000L)
        if (lastWeatherFetchProgress < 0 || kotlin.math.abs(progressM - lastWeatherFetchProgress) > 15_000.0 ||
            (weatherOld && settings.weatherEnabled && now - lastWeatherFetchAttemptAt > 10 * 60_000L)
        ) {
            if (now - lastWeatherFetchAttemptAt > 60_000L && weatherJob?.isActive != true) {
                lastWeatherFetchAttemptAt = now
                lastWeatherFetchProgress = progressM
                val point = analysis.pointAt(progressM)
                weatherJob = scope.launch { runCatching { manager.refreshWeather(settings, point.latitude, point.longitude, false) } }
            }
        }
        val effectiveWeather = if (settings.weatherEnabled) weather else null

        // Unified confidence.
        val learnedData = manager.driverLearning.statsFor(container.activeVehicleId, profile.profileId)
        val calibrationSamples = manager.vehicleLearning.snapshot(container.activeVehicleId).sampleCount.toInt()
        val geometryConfidence = ((if (analysis.dataQuality.corridorAvailable) 0.9 else 0.55) + 0.1 * analysis.dataQuality.matchedWayFraction.coerceIn(0.0, 1.0)).coerceAtMost(1.0)
        val confidence = ConfidenceEngine.assess(
            ConfidenceInputs(
                geometryConfidence = geometryConfidence, gpsAccuracyMeters = fix?.accuracyMeters, gpsLost = progress.gpsLost,
                matchStatus = progress.status.name, telemetryFresh = telemetryFresh, telemetrySimulated = simulated || container.activeGateway.isMock,
                weatherAgeSeconds = effectiveWeather?.let { ((now - it.fetchedAtMillis) / 1000.0).coerceAtLeast(0.0) },
                weatherAvailable = effectiveWeather != null,
                learnedSamples = learnedData.sampleCount.toInt().coerceAtMost(Int.MAX_VALUE),
                calibrationSamples = calibrationSamples, corridorAvailable = analysis.dataQuality.corridorAvailable,
                elevationAvailable = analysis.dataQuality.elevationAvailable,
            ),
        )
        val advice = manager.driverAdvice(container.activeVehicleId, profile.profileId, profile, vehicle)
        val road = manager.roadEngine.analyze(
            analysis, progressM, speedValue, profile, vehicle, rpm, gear, load, throttle, confidence, now, advice.lookAheadLeadFactor,
        )
        val environmental = manager.environmentalEngine.assess(analysis, progressM, road.recommendedHorizonMeters, speedValue, effectiveWeather, now, profile)
        val conditions = WeatherRepository.conditionsFromWeather(effectiveWeather, now)
        val memory = manager.roadMemory.suggestionsFor(analysis, progressM, road.recommendedHorizonMeters, conditions, now, max = 3)
        val risks = manager.currentRisks.value
        val context = manager.contextEngine.evaluate(
            ContextInputs(
                progressMeters = progressM, speedKmh = speedValue, scenario = road.primary, environmental = environmental,
                vehicleRisks = risks, confidence = confidence, profile = profile, hourOfDay = manager.currentHourOfDay(),
                learnedSamples = learnedData.sampleCount.toInt(), nowMillis = now,
            ),
        )
        manager.updateLive { state ->
            state.copy(
                active = true, progressMeters = progressM, speedKmh = speed, confidence = confidence, lookAhead = road,
                environmental = environmental, context = context, memorySuggestions = memory, driverAdvice = advice,
                weatherBundle = effectiveWeather, weatherFreshness = environmental.weatherStatus, vehicleRisks = risks, updatedAtMillis = now,
            )
        }

        // Advisory sequencing message once per scenario (individual curves remain announced by CopilotEngine).
        if (confidence.advisorySafeToPresent) {
            val primary = road.primary
            val firstId = primary.curveIds.firstOrNull()
            if (primary.curveCount >= 2 && firstId != null) {
                val firstDistance = primary.firstCurveDistanceMeters
                val contextLeadFactor = if (context.voiceGuidanceBudget == "ELEVATED") 1.25 else 1.0
                val lead = maxOf(220.0, speedValue / 3.6 * 9.0) * contextLeadFactor
                if (firstDistance != null && firstDistance <= lead) {
                    val key = "road:${generation}:${primary.scenarioType}:$firstId"
                    if (announcedIntelligenceKeys.add(key)) {
                        val textPt = road.voiceSummaryPt.ifBlank { primary.recommendations.firstOrNull()?.textPt ?: "" }
                        val textEn = road.voiceSummaryEn.ifBlank { primary.recommendations.firstOrNull()?.textEn ?: textPt }
                        val firstCurve = analysis.curves.firstOrNull { it.id == firstId }
                        // Spoken route guidance comes from CopilotEngine (curves/hazards/maneuvers);
                        // duplicated intelligence summaries stay visual/replay-only to avoid chatter.
                        replayRecorder?.let { rec ->
                            firstCurve?.let { fc -> rec.addRouteMarker(now, "INTELLIGENCE", textPt.take(120), textEn.take(120), "INFO", fc.entryOffsetMeters) }
                        }
                    }
                }
            }
        }

        // Environmental hazard announcements: severity/confidence/relevance aware, non-repetitive.
        var announcedHazardThisTick = false
        val hazardPolicy = profile.configuration.hazardAnnouncement
        if (com.roadcopilot.hazard.HazardCategory.ENVIRONMENTAL in hazardPolicy.enabledCategories) {
            val contextLeadFactor = if (context.voiceGuidanceBudget == "ELEVATED") 1.25 else 1.0
            val leadBase = maxOf(180.0, speedValue / 3.6 * 10.0) * hazardPolicy.distanceFactor.coerceIn(0.9, 1.6) * contextLeadFactor
            val candidates = environmental.hazards.filter { h ->
                val distance = h.startOffsetMeters - progressM
                val minConfidence = when (h.severity) { "HIGH" -> 0.5; "MEDIUM" -> 0.55; else -> 0.66 }
                distance <= leadBase && h.endOffsetMeters >= progressM - 5.0 && h.confidence >= minConfidence &&
                    (profile.profileType != com.roadcopilot.profile.ProfileType.SMOOTH || h.severity != "LOW")
            }.sortedWith(
                compareByDescending<com.roadcopilot.intelligence.EnvironmentalHazard> { when (it.severity) { "HIGH" -> 2; "MEDIUM" -> 1; else -> 0 } }
                    .thenBy { it.confidence },
            )
            for (h in candidates) {
                val recent = lastEnvAnnounceAtByType[h.type]
                if (recent != null && now - recent < 10 * 60_000L) continue
                val bucket = (h.startOffsetMeters / 250.0).roundToInt()
                val key = "env:${generation}:${h.type}:$bucket"
                if (!announcedEnvironmentalKeys.add(key)) continue
                lastEnvAnnounceAtByType[h.type] = now
                // Environmental advisory text is shown in the live intelligence panel; TTS remains
                // focused on the actual route geometry, hazards and turn-by-turn instructions.
                replayRecorder?.let { rec ->
                    rec.addRouteMarker(
                        now, "ENVIRONMENTAL", "${h.titlePt}: ${h.messagePt.take(100)}", "${h.titleEn}: ${h.messageEn.take(100)}",
                        if (h.severity == "HIGH") "HIGH" else "MEDIUM", h.startOffsetMeters,
                        mapOf("type" to h.type.name, "status" to h.status.name, "confidence" to String.format(Locale.US, "%.2f", h.confidence)),
                    )
                }
                announcedHazardThisTick = true
                break
            }
        }

        // Local road-memory suggestion (one at a time, low priority, labelled as local memory).
        val memoryBudgetAllows = context.voiceGuidanceBudget != "LOW" || memory.any { it.confidence >= 0.65 }
        if (!announcedHazardThisTick && confidence.overall >= 0.4 && memoryBudgetAllows) {
            val suggestion = memory.firstOrNull { s -> s.confidence >= 0.45 && "memory:${generation}:${s.entryId}" !in announcedIntelligenceKeys }
            if (suggestion != null) {
                announcedIntelligenceKeys.add("memory:${generation}:${suggestion.entryId}")
                // Local memory suggestions remain visible in the intelligence panel; they are not
                // mixed into spoken route guidance.
            }
        }
    }

    private data class RerouteOutcome(val route: Route, val offlineUsed: Boolean, val notice: String?)

    private fun validateRouteForRecalculation(route: Route, origin: GeoPoint, destination: GeoPoint) {
        require(route.geometry.size >= 2) { "Geometria de rota vazia." }
        val length = Polyline.lengthMeters(route.geometry)
        require(length.isFinite() && length > 0.5) { "Rota sem distância utilizável." }
        require(route.durationSeconds.isFinite() && route.durationSeconds >= 0.0) { "Duração de rota inválida." }
        val startDistance = GeoMath.haversineMeters(route.geometry.first(), origin)
        require(startDistance <= 800.0) { "A rota recalculada não começa junto à posição atual." }
        val endDistance = GeoMath.haversineMeters(route.geometry.last(), destination)
        require(endDistance <= 800.0) { "A rota recalculada não termina no destino." }
    }

    private suspend fun recalculateRoute(
        previous: RouteProgress,
        token: SessionRouteAuthority.ResultToken,
        snapshot: NavigationSnapshot,
    ) {
        var trail: Route? = null
        try {
            if (!_ui.value.active || ending || !routeAuthority.isCurrent(token)) return
            val settings = container.settingsRepository.current()
            val origin = snapshot.rawPosition ?: snapshot.filteredPosition ?: lastFix?.point
                ?: Polyline.pointAt(activeRoute?.geometry ?: return, previous.progressMeters)
            val dest = destinationPoint ?: return
            trail = activeGpxTrail
            val fallbackCorridor = activeCorridor
            val trailRoute = trail
            val chosen = withTimeoutOrNull(25_000L) {
                if (trailRoute != null) {
                    val joined = buildGpxJoinRoute(
                        trailRoute, origin, settings, allowSnapshotCorridor = true, corridorOverride = fallbackCorridor,
                        language = container.activePolicy.language,
                    )
                    RerouteOutcome(joined.first, joined.second, joined.third)
                } else {
                    val (response, usedOffline, rawNotice) = calculateRoutes(
                        origin, dest, settings, allowSnapshotCorridor = true, corridorOverride = fallbackCorridor,
                        profileOverride = activeRoute?.profile?.takeIf { it == RoutingProfile.FOOT },
                    )
                    RerouteOutcome(response.primary, usedOffline, rawNotice)
                }
            } ?: throw IllegalStateException("Tempo limite ao recalcular a rota.")
            val newRoute = normalizeRoute(chosen.route)
            validateRouteForRecalculation(newRoute, origin, dest)
            val newRouteId = "route-" + container.time.nowMillis()
            val analyzed = withTimeoutOrNull(35_000L) {
                analyzeRoute(newRoute, newRouteId, fallbackCorridor = fallbackCorridor)
            } ?: throw IllegalStateException("Tempo limite ao analisar a nova rota.")
            val (analysis, request) = analyzed
            sessionMutex.withLock {
                if (!_ui.value.active || ending) return@withLock
                if (!routeAuthority.isCurrent(token)) {
                    Log.w("RoadCopilot", "Discarding obsolete reroute result for ${token.sessionId}/${token.routeGeneration}")
                    return@withLock
                }
                val currentPipeline = navigationPipeline
                if (currentPipeline == null || currentPipeline.state != NavigationState.REROUTING) return@withLock
                val newGeneration = routeAuthority.installRoute(newRouteId)
                generation = newGeneration
                destinationPoint = dest
                persistRouteAndAnalysis(newRoute, newRouteId, destinationName ?: "Destino", request, analysis)
                if (request.corridor != null && request.corridor !== fallbackCorridor) {
                    activeCorridor = request.corridor
                    activeCorridorGraph = null
                }
                activeRoute = newRoute; activeAnalysis = analysis; activeRouteId = newRouteId
                val latest = currentPipeline.currentSnapshot
                val currentPoint = latest?.filteredPosition ?: latest?.rawPosition ?: origin
                val initialProgress = GpxJoinPlanner.onRoute(newRoute.geometry, currentPoint, 120.0)?.alongMeters ?: 0.0
                val newPipeline = NavigationPipeline(
                    sessionId = sessionId, routeGeneration = newGeneration, routeId = newRouteId,
                    geometry = newRoute.geometry, steps = newRoute.steps, events = mapRouteEvents(analysis),
                    initialProgressMeters = initialProgress, initialState = NavigationState.RECOVERING,
                    roadAlternatives = buildRoadAlternatives(request.corridor ?: fallbackCorridor, analysis),
                )
                navigationPipeline = newPipeline
                rerouteToken = null
                recalculating = false
                if (container.copilotEngine.isSpeaking) container.speechSynthesizer.stop()
                container.copilotEngine.onRoute(analysis, newGeneration, sessionId)
                container.gearAdvisor.reset()
                arrivalHandled = false
                lastAlertHazardId = null
                previousObservedGear = null
                announcedIntelligenceKeys.clear(); announcedEnvironmentalKeys.clear(); lastEnvAnnounceAtByType.clear()
                val defaultNotice = if (trail != null) "Rota recalculada até ao trilho GPX." else "Rota recalculada."
                container.latestNavigationSnapshot = newPipeline.currentSnapshot
                _ui.update {
                    it.copy(
                        route = newRoute, analysis = analysis, routeGeneration = newGeneration, currentRouteId = newRouteId,
                        plannedRoutes = listOf(newRoute), progress = null, notice = chosen.notice ?: defaultNotice,
                        snapshot = container.copilotEngine.snapshot.value,
                        offlineRouteUsed = chosen.offlineUsed, routeRanking = null,
                        origin = origin, originName = "Posição atual", destination = dest,
                        nearbyRoads = nearbyRoadsFrom(request.corridor),
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            sessionMutex.withLock {
                if (routeAuthority.isCurrent(token)) {
                    val current = navigationPipeline
                    if (current?.state == NavigationState.REROUTING) {
                        val failed = current.failRerouting(container.time.nowMillis())
                        container.latestNavigationSnapshot = failed
                    }
                    _ui.update { it.copy(notice = "Não foi possível recalcular a rota: ${e.message ?: "erro de rede"}") }
                }
            }
        } finally {
            sessionMutex.withLock {
                if (rerouteToken === token) {
                    rerouteToken = null
                    recalculating = false
                }
            }
        }
    }

    fun stopNavigation() {
        if (!_ui.value.active && !ending) return
        scope.launch { stopNavigationInternal(arrived = false) }
    }

    private suspend fun stopNavigationInternal(arrived: Boolean) = sessionMutex.withLock {
        if (ending && !_ui.value.active) return@withLock
        ending = true
        vehicleMoving = false
        movingSinceMillis = null
        stationarySinceMillis = null
        lastMovementProgressAt = 0L
        lastFixReceivedAtMillis = 0L
        container.navigationActive = false
        container.vehicleMoving = false
        routeAuthority.endSession()
        rerouteToken = null
        navigationPipeline?.stop(container.time.nowMillis())
        // When called from the arrival finishing coroutine itself, do not cancel our own job:
        // cancellation would abort the suspend persistence of the trip, replay and learning data.
        if (!arrived) finishingJob?.cancel()
        finishingJob = null
        simJob?.cancel(); simJob = null
        locationJob?.cancel(); locationJob = null
        gpsLostJob?.cancel(); gpsLostJob = null
        recalcJob?.cancel(); recalcJob = null
        recalculating = false
        lastRecalcAttemptAt = 0L
        weatherJob?.cancel(); weatherJob = null
        val recorder = tripRecorder
        val currentTrip = tripId
        val analysisForFinish = activeAnalysis
        val finishNow = container.time.nowMillis()
        var finishedReport: TripReport? = null
        if (recorder != null) {
            val report = runCatching { recorder.finish(finishNow) }.getOrNull()
            if (report != null) {
                finishedReport = report
                container.persistTripReport(report, notes = if (arrived) "Chegada ao destino" else "Navegação terminada pelo utilizador")
                runCatching { db.tripProfileDao().closeOpenSegments(currentTrip ?: report.tripId, report.endedAtMillis) }
            }
        }
        val report = finishedReport
        val finishedTripId = currentTrip ?: report?.tripId
        runCatching {
            if (report != null && finishedTripId != null) {
                val replayRec = replayRecorder
                if (replayRec != null) {
                    for (e in report.events) {
                        val lat = e.latitude; val lon = e.longitude
                        if (lat != null && lon != null) replayRec.addMarker(e.timestampMillis, "EVENT", e.type.name.lowercase(), e.type.name.lowercase(), e.severity.name, lat, lon)
                    }
                    val replay = runCatching { replayRec.build(report.endedAtMillis, report.distanceMeters) }.getOrNull()
                    if (replay != null && replay.frames.isNotEmpty()) container.intelligence.persistReplay(replay)
                }
                container.intelligence.finishLearningTrip(finishedTripId, report, analysisForFinish, finishNow)
                val excluded = runCatching { db.tripDao().getTrip(finishedTripId)?.excludedFromLearning }.getOrNull() ?: false
                if (analysisForFinish != null) {
                    val conditions = container.intelligence.weatherConditions +
                        WeatherRepository.conditionsFromWeather(container.intelligence.latestWeatherBundle, finishNow)
                    container.intelligence.recordTripMemory(analysisForFinish, conditions, finishNow, excluded)
                }
            } else if (currentTrip != null) {
                container.intelligence.discardLearningTrip(currentTrip)
            }
            val vehicle = runCatching { container.activeVehicleConfig() }.getOrDefault(VehicleConfig.defaultPetrolManual())
            container.intelligence.flushCalibration(container.activeVehicleId)
            container.intelligence.refreshPredictiveRisks(container.activeVehicleId, vehicle, finishNow)
        }.onFailure { Log.e("RoadCopilot", "stopNavigationInternal finalisation failed", it) }
        replayRecorder = null
        announcedIntelligenceKeys.clear(); announcedEnvironmentalKeys.clear(); lastEnvAnnounceAtByType.clear()
        container.intelligence.resetLive()
        tripRecorder = null; tripId = null; container.currentTripId = null
        // Terminate speech and the copilot queue deterministically in every termination path.
        container.copilotEngine.queue.clear()
        container.copilotEngine.invalidateRouteGuidance("navigation_stopped", container.time.nowMillis(), 0.0, NavigationState.STOPPED)
        container.speechSynthesizer.stop()
        container.copilotEngine.reset()
        container.gearAdvisor.reset(); container.setGearResult(null)
        navigationPipeline = null
        sessionId = ""
        activeRoute = null; activeAnalysis = null; activeRouteId = null
        activeCorridor = null; activeCorridorGraph = null
        activeGpxTrail = null; plannedGpxTrail = null
        destinationName = null; destinationPoint = null
        lastFix = null; lastFixTimestamp = 0L
        container.latestNavigationSnapshot = null
        container.currentProgressMeters = 0.0
        container.navigationClockMillis = 0L
        NavigationService.stop(context)
        CarNavigationBridge.update(CarNavigationState(active = false))
        _ui.value = NavigationUiState(profileName = container.profileEngine.active.value.name, profileType = container.profileEngine.active.value.profileType.name)
        ending = false
    }

    // ------------------------------------------------------------------ voice / gear / android auto helpers

    private fun onSpoken(request: SpeechRequest) {
        if (request.category == com.roadcopilot.copilot.AnnouncementCategory.CURVE && request.targetType == com.roadcopilot.copilot.SpeechTargetType.CURVE) {
            // The announcement was delivered (or logged as suppressed/failed); nothing else to mutate here.
        }
    }

    fun setManualGear(gear: Int?) {
        manualGearOverride = gear?.takeIf { it in 1..12 }
        // Treat a driver-selected gear as a fresh observation baseline to avoid a spurious shift event.
        previousObservedGear = manualGearOverride
    }

    fun manualGearOverride(): Int? = manualGearOverride

    /** Best current position for local memory notes/weather refresh (GPS fix, route progress, or active route start). */
    fun currentPoint(): GeoPoint? =
        lastFix?.point ?: activeAnalysis?.let { analysis -> runCatching { analysis.pointAt(_ui.value.progress?.progressMeters ?: 0.0) }.getOrNull() }
            ?: activeRoute?.geometry?.firstOrNull()
            ?: runCatching {
                container.locationProvider.lastKnownFix(maxAgeMillis = 30_000L, nowMillis = container.time.nowMillis())?.point
            }.getOrNull()

    fun updateSimulatedSpeed(kmh: Double) {
        val clamped = kmh.coerceIn(0.0, 200.0)
        container.simulatorSpeedKmh = clamped
        scope.launch { runCatching { container.settingsRepository.update { it.copy(simulatedSpeedKmh = clamped) } } }
    }

    suspend fun updateSimulationOptions(enabled: Boolean, dropout: Boolean) {
        container.settingsRepository.update { it.copy(simulationEnabled = enabled, simulationGpsDropout = dropout) }
        container.simulatorDropout = dropout
    }

    private fun updateCarBridge(
        snapshot: NavigationSnapshot?,
        progress: RouteProgress?,
        copilotSnapshot: com.roadcopilot.copilot.CopilotSnapshot? = null,
    ) {
        val route = activeRoute
        val analysis = activeAnalysis
        if (route == null || analysis == null || snapshot == null) {
            CarNavigationBridge.update(CarNavigationState(active = false))
            return
        }
        val state = _ui.value
        val speedState = container.telemetry.speedState.value
        val mapping = CarNavigationStateMapper.map(
            AutoNavigationInputs(
                snapshot = snapshot, progress = progress, analysis = analysis, route = route,
                copilotSnapshot = copilotSnapshot, destinationName = state.destinationName,
                profileName = state.profileName, active = state.active,
                speedKmh = speedState.activeSpeedKmh?.takeIf { it.isFinite() } ?: (snapshot.speedMps * 3.6),
                speedSourceLabel = when (speedState.activeSource) {
                    SpeedSource.OBD -> "OBD"; SpeedSource.GPS -> "GPS"; else -> "sem velocidade"
                },
                nowMillis = container.time.nowMillis(), previousAlertHazardId = lastAlertHazardId,
            ),
        )
        lastAlertHazardId = mapping.alertHazardId
        CarNavigationBridge.update(mapping.state)
    }

    private fun updateServiceNotification(snapshot: NavigationSnapshot) {
        val now = container.time.nowMillis()
        if (now - lastNewsletterServiceUpdate < 2_000L) return
        lastNewsletterServiceUpdate = now
        val maneuver = snapshot.nextManeuver
        val text = when {
            snapshot.state == NavigationState.OFF_ROUTE || snapshot.state == NavigationState.REROUTING ->
                "Fora da rota — a recalcular"
            maneuver != null -> {
                val d = snapshot.distanceToNextManeuverMeters ?: 0.0
                val dist = if (d >= 1000) String.format(Locale.US, "%.1f km", d / 1000) else "${d.roundToInt()} m"
                "Em $dist: ${maneuver.instruction}"
            }
            else -> "A navegar para ${destinationName ?: "destino"}"
        }
        NavigationService.update(context, "Road Copilot — ${destinationName ?: "Navegação"}", text)
    }
}
