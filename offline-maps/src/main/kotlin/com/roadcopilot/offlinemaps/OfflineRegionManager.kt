package com.roadcopilot.offlinemaps

import android.content.Context
import android.os.StatFs
import com.roadcopilot.database.OfflineDownloadTaskEntity
import com.roadcopilot.database.OfflineRegionEntity
import com.roadcopilot.database.RoadCopilotDatabase
import com.roadcopilot.geo.BoundingBox
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.geo.Polyline
import com.roadcopilot.geo.RouteCorridor
import com.roadcopilot.geo.TileMath
import com.roadcopilot.hazard.OsmCorridor
import com.roadcopilot.hazard.OsmNode
import com.roadcopilot.hazard.OsmRestriction
import com.roadcopilot.hazard.OsmWay
import com.roadcopilot.offline.CompactNationalGraph
import com.roadcopilot.offline.CompactNationalRouter
import com.roadcopilot.offline.GraphCodec
import com.roadcopilot.offline.GraphIntegrityException
import com.roadcopilot.offline.OfflineGraphBuilder
import com.roadcopilot.offline.OfflineRoadGraph
import com.roadcopilot.offline.OfflineRouter
import com.roadcopilot.routing.RouteRequest
import com.roadcopilot.routing.RouteResponse
import com.roadcopilot.routing.RoutingProvider
import com.roadcopilot.settings.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class CreateRegionRequest(
    val name: String,
    /** Rectangular area. Ignored for corridor requests where the box is derived from the route and buffer. */
    val boundingBox: BoundingBox? = null,
    val includeMapTiles: Boolean = true,
    val requestedMinZoom: Int = 8,
    val requestedMaxZoom: Int = 14,
    val tileSourceId: String = TileSources.OPENFREEMAP_ID,
    val autoUpdate: Boolean = false,
    /** When set, the region is a route corridor package: everything needed for an upcoming journey. */
    val corridorRouteGeometry: List<GeoPoint>? = null,
    val corridorBufferMeters: Double = 200.0,
)

data class RegionPlan(
    val tileSource: TileSource,
    val tileSourceAllowedOffline: Boolean,
    val tileCount: Long,
    val effectiveMaxZoom: Int,
    val zoomReduced: Boolean,
    val tilesIncluded: Boolean,
    val regionType: String,
    val areaSquareKm: Double,
    val estimatedTileBytes: Long,
    val estimatedRoadBytes: Long,
    val estimatedTotalBytes: Long,
    val availableStorageBytes: Long,
    val warningsPt: List<String>,
    val errorPt: String?,
)

/**
 * High-level offline region management: planning with storage/tile budgets, creation of regions and
 * download tasks, pause/resume/cancel/retry/update/delete, freshness checks and duplicate prevention.
 * All long-running work is delegated to WorkManager through [OfflineEngine].
 */
class OfflineRegionManager(
    context: Context,
    private val db: RoadCopilotDatabase,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val appContext = context.applicationContext
    val nationalPackManager = NationalPackManager(appContext, db)

    fun observeRegions(): Flow<List<OfflineRegionEntity>> = db.offlineDao().observeRegions()
    fun observeTasks(regionId: String): Flow<List<OfflineDownloadTaskEntity>> = db.offlineDao().observeTasks(regionId)
    suspend fun getRegion(regionId: String): OfflineRegionEntity? = db.offlineDao().getRegion(regionId)
    suspend fun getTasks(regionId: String): List<OfflineDownloadTaskEntity> = db.offlineDao().getTasks(regionId)
    suspend fun coveringRegion(location: GeoPoint): OfflineRegionEntity? =
        AutoRegionPolicy.coveringRegion(db.offlineDao().getRegions(), location)

    fun availableStorageBytes(): Long = runCatching { StatFs(appContext.filesDir.absolutePath).availableBytes }.getOrDefault(0L)

    fun plan(request: CreateRegionRequest, settings: AppSettings): RegionPlan {
        val source = TileSources.resolve(settings.copy(tileSourceId = request.tileSourceId))
        val warnings = ArrayList<String>()
        var error: String? = null
        val corridorGeometry = request.corridorRouteGeometry
        val box: BoundingBox?
        val regionType: String
        var areaKm2: Double
        if (corridorGeometry != null) {
            regionType = "CORRIDOR"
            box = if (corridorGeometry.size >= 2) RouteCorridor.bufferedBoundingBox(corridorGeometry, request.corridorBufferMeters) else null
            val lengthKm = Polyline.lengthMeters(corridorGeometry) / 1000.0
            val widthKm = request.corridorBufferMeters * 2.0 / 1000.0
            areaKm2 = (lengthKm * widthKm).coerceAtLeast(0.0)
            if (corridorGeometry.size < 2) error = "O traçado da rota para a descarga do corredor é inválido."
            if (request.corridorBufferMeters !in 50.0..500.0) error = "A largura do corredor deve estar entre 50 e 500 metros."
            warnings.add("Pacote de corredor: inclui a rota planeada e uma faixa de ${request.corridorBufferMeters.toInt()} m para cada lado; desvios muito grandes podem sair da área descarregada.")
        } else {
            regionType = "RECTANGLE"
            box = request.boundingBox
            areaKm2 = box?.areaSquareKm() ?: 0.0
            if (box == null) error = "Selecione uma área no mapa."
            else if (areaKm2 > MAX_AREA_SQUARE_KM) {
                error = "Área demasiado grande para descarregar dados de estrada (${areaKm2.toInt()} km²; máximo ${MAX_AREA_SQUARE_KM.toInt()} km²). Selecione uma área menor ou use um corredor de rota."
            } else if (areaKm2 > 400.0) {
                warnings.add("Área extensa (${areaKm2.toInt()} km²): a descarga de dados rodoviários pode demorar vários minutos e ocupar bastante espaço.")
            }
        }
        if (request.name.isBlank()) error = error ?: "Indique um nome para a região."
        val tilesAllowed = source.offlineDownloadAllowed && source.styleUrl != null
        var effectiveMaxZoom = request.requestedMaxZoom
        var tileCount = 0L
        var zoomReduced = false
        if (box != null) {
            val minZoom = request.requestedMinZoom.coerceIn(0, 16)
            val maxZoom = request.requestedMaxZoom.coerceIn(minZoom, 18)
            if (request.includeMapTiles) {
                if (!tilesAllowed) {
                    error = error ?: "A fonte de mapas selecionada não permite descarga offline. Escolha outra fonte ou desative os mapas offline (apenas dados rodoviários)."
                } else {
                    val budgetZoom = TileMath.maxZoomForBudget(box, minZoom, source.maxTilesPerDownload, maxZoom)
                    if (budgetZoom == null) {
                        tileCount = TileMath.countTiles(box, minZoom, minZoom)
                        error = error ?: "A área selecionada excede o limite de ${source.maxTilesPerDownload} tiles por descarga mesmo no zoom mínimo ($minZoom). Reduza a área."
                    } else {
                        if (budgetZoom < maxZoom) {
                            zoomReduced = true
                            warnings.add("O zoom máximo foi reduzido de $maxZoom para $budgetZoom para respeitar o limite de ${source.maxTilesPerDownload} tiles por descarga do fornecedor.")
                        }
                        effectiveMaxZoom = budgetZoom
                        tileCount = TileMath.countTiles(box, minZoom, budgetZoom)
                    }
                }
            } else {
                effectiveMaxZoom = maxZoom
            }
        }
        val tileBytes = if (request.includeMapTiles) tileCount * TILE_BYTES_ESTIMATE else 0L
        val roadBytes = if (box != null) maxOf(250_000L, (areaKm2 * ROAD_BYTES_PER_KM2).toLong()) else 0L
        val total = tileBytes + roadBytes
        val available = availableStorageBytes()
        if (error == null && available < total * 1.15) {
            error = "Espaço de armazenamento insuficiente: são estimados ${formatBytes(total)} e estão disponíveis ${formatBytes(available)}."
        }
        return RegionPlan(
            tileSource = source, tileSourceAllowedOffline = tilesAllowed, tileCount = tileCount,
            effectiveMaxZoom = effectiveMaxZoom, zoomReduced = zoomReduced, tilesIncluded = request.includeMapTiles && tilesAllowed,
            regionType = regionType, areaSquareKm = areaKm2, estimatedTileBytes = tileBytes, estimatedRoadBytes = roadBytes,
            estimatedTotalBytes = total, availableStorageBytes = available, warningsPt = warnings, errorPt = error,
        )
    }

    suspend fun createRegion(request: CreateRegionRequest, settings: AppSettings): Result<OfflineRegionEntity> = runCatching {
        val plan = plan(request, settings)
        plan.errorPt?.let { error(it) }
        val corridorGeometry = request.corridorRouteGeometry
        val box = if (corridorGeometry != null) RouteCorridor.bufferedBoundingBox(corridorGeometry, request.corridorBufferMeters) else request.boundingBox!!
        val tileSourceId = if (request.tileSourceId == TileSources.CUSTOM_RASTER_ID) TileSources.CUSTOM_RASTER_ID else TileSources.OPENFREEMAP_ID
        // Duplicate prevention: same area + type + tile source already exists (or is being downloaded).
        val existing = db.offlineDao().getRegions()
        val duplicate = existing.firstOrNull { r ->
            r.downloadStatus !in setOf("FAILED", "CANCELLED") && r.regionType == plan.regionType && r.tileSourceId == tileSourceId &&
                kotlin.math.abs(r.south - box.south) < 0.002 && kotlin.math.abs(r.west - box.west) < 0.002 &&
                kotlin.math.abs(r.north - box.north) < 0.002 && kotlin.math.abs(r.east - box.east) < 0.002
        }
        if (duplicate != null) error("Já existe uma região descarregada para esta área (${duplicate.name}). Atualize-a em vez de a descarregar novamente.")
        val now = clock()
        val regionId = "reg-" + UUID.randomUUID().toString().take(8)
        val minZoom = request.requestedMinZoom.coerceIn(0, 16)
        val includeMapTiles = plan.tilesIncluded
        val region = OfflineRegionEntity(
            regionId = regionId, name = request.name.trim().take(64), south = box.south, west = box.west, north = box.north, east = box.east,
            regionType = plan.regionType, dataVersion = "pending", downloadDate = null, lastUpdate = null,
            downloadStatus = "QUEUED", mapDataStatus = if (includeMapTiles) "QUEUED" else "NOT_REQUESTED",
            routingDataStatus = "PENDING", roadAnalysisStatus = "PENDING", integrityStatus = "UNVERIFIED",
            source = "OpenStreetMap via Overpass", license = "ODbL 1.0", tileSourceId = tileSourceId, includeMapTiles = includeMapTiles,
            minZoom = minZoom, maxZoom = plan.effectiveMaxZoom, tileCount = plan.tileCount, roadSegmentCount = 0,
            routeGeometryJson = corridorGeometry?.let { GeometryJson.encode(it) }, bufferMeters = request.corridorBufferMeters,
            autoUpdate = request.autoUpdate,
        )
        db.offlineDao().upsertRegion(region)
        db.offlineDao().insertTask(OfflineDownloadTaskEntity(regionId = regionId, downloadType = "ROAD_DATA", status = "QUEUED"))
        db.offlineDao().insertTask(OfflineDownloadTaskEntity(regionId = regionId, downloadType = "GRAPH_BUILD", status = "QUEUED"))
        if (includeMapTiles) db.offlineDao().insertTask(OfflineDownloadTaskEntity(regionId = regionId, downloadType = "MAP_PACK", status = "QUEUED"))
        OfflineEngine.get(appContext).enqueue(regionId)
        region
    }

    private fun engine(): OfflineEngine = OfflineEngine.get(appContext)

    /** Pauses an active download; the partial map pack and files are preserved for resumption. */
    suspend fun pauseRegion(regionId: String) {
        val dao = db.offlineDao()
        val region = dao.getRegion(regionId) ?: return
        if (region.regionType == "NATIONAL") return
        if (region.downloadStatus !in setOf("QUEUED", "DOWNLOADING")) return
        dao.upsertRegion(region.copy(downloadStatus = "PAUSED"))
        dao.setActiveTaskStatus(regionId, "PAUSED")
        engine().scope.launch { runCatching { engine().packManager.pausePack(regionId) } }
    }

    suspend fun resumeRegion(regionId: String) {
        val dao = db.offlineDao()
        val region = dao.getRegion(regionId) ?: return
        if (region.regionType == "NATIONAL") return
        if (region.downloadStatus != "PAUSED" && region.downloadStatus != "FAILED") return
        dao.upsertRegion(region.copy(downloadStatus = "QUEUED", errorMessage = null))
        val tasks = dao.getTasks(regionId)
        for (task in tasks) {
            if (task.status == "PAUSED" || task.status == "FAILED" || task.status == "CANCELLED") dao.updateTask(task.copy(status = "QUEUED", errorMessage = null))
        }
        engine().enqueue(regionId, replace = false)
        engine().scope.launch { runCatching { engine().packManager.resumePack(regionId) } }
    }

    suspend fun cancelRegion(regionId: String) {
        val dao = db.offlineDao()
        val region = dao.getRegion(regionId) ?: return
        if (region.regionType == "NATIONAL") { nationalPackManager.cancel(regionId); return }
        dao.upsertRegion(region.copy(downloadStatus = "CANCELLED", mapDataStatus = if (region.includeMapTiles) "CANCELLED" else "NOT_REQUESTED"))
        dao.setActiveTaskStatus(regionId, "CANCELLED")
        engine().deleteLocalFiles(regionId)
    }

    suspend fun retryRegion(regionId: String) {
        val dao = db.offlineDao()
        val region = dao.getRegion(regionId) ?: return
        if (region.regionType == "NATIONAL") {
            startNationalRedownload(region)
            return
        }
        if (region.downloadStatus !in setOf("FAILED", "PAUSED")) return
        dao.upsertRegion(region.copy(downloadStatus = "QUEUED", errorMessage = null, integrityStatus = "UNVERIFIED"))
        for (task in dao.getTasks(regionId)) if (task.status in setOf("FAILED", "PAUSED", "CANCELLED")) dao.updateTask(task.copy(status = "QUEUED", errorMessage = null, progress = 0))
        engine().enqueue(regionId, replace = true)
    }

    /** Re-downloads a completed or failed region with fresh OSM data and a new data version. */
    suspend fun updateRegion(regionId: String) {
        val dao = db.offlineDao()
        val region = dao.getRegion(regionId) ?: return
        if (region.regionType == "NATIONAL") {
            startNationalRedownload(region)
            return
        }
        dao.upsertRegion(region.copy(downloadStatus = "QUEUED", errorMessage = null, integrityStatus = "UNVERIFIED", dataVersion = region.dataVersion + "+updating"))
        for (task in dao.getTasks(regionId)) dao.updateTask(task.copy(status = "QUEUED", progress = 0, errorMessage = null, startedAt = null, completedAt = null))
        engine().enqueue(regionId, replace = true)
    }

    private suspend fun startNationalRedownload(region: OfflineRegionEntity) {
        val settings = engine().settingsRepository.current()
        val manifest = nationalPackManager.installedManifest(region.regionId)
        val rally = manifest?.includesTracks == true ||
            (manifest == null && region.source.contains("Rally", ignoreCase = true))
        val url = EuropePackCatalog.urlForRegion(region.regionId, settings, rally)
            ?: error("Mapa europeu sem URL configurado no catálogo.")
        val name = EuropePackCatalog.forRegionId(region.regionId)?.name ?: region.name
        nationalPackManager.startDownload(region.regionId, name, url, includesTracks = rally).getOrThrow()
    }

    /** Deletes a region, its database rows, local files and offline map pack. */
    suspend fun deleteRegion(regionId: String) {
        val dao = db.offlineDao()
        val region = dao.getRegion(regionId)
        if (region?.regionType == "NATIONAL") nationalPackManager.delete(regionId) else engine().deleteLocalFiles(regionId)
        dao.deleteTasks(regionId)
        dao.deleteRegion(regionId)
    }

    /** Enqueues updates for outdated auto-update regions (call when Wi-Fi is available). */
    suspend fun enqueueAutoUpdates(): Int {
        val now = clock()
        var count = 0
        for (region in db.offlineDao().getRegions()) {
            if (region.regionType == "NATIONAL") continue
            if (region.autoUpdate && region.downloadStatus == "COMPLETED" && isOutdated(region, now)) {
                updateRegion(region.regionId); count++
            }
        }
        return count
    }

    fun storageUsedByRegion(regionId: String): Long = AtomicFiles.directorySize(engine().regionDir(regionId))

    companion object {
        const val MAX_AREA_SQUARE_KM = 1_500.0
        const val TILE_BYTES_ESTIMATE = 16_000L
        const val ROAD_BYTES_PER_KM2 = 22_000L
        const val OUTDATED_AFTER_MS = 90L * 86_400_000L

        fun isOutdated(region: OfflineRegionEntity, nowMillis: Long): Boolean =
            region.downloadStatus == "COMPLETED" && (region.lastUpdate ?: region.downloadDate ?: 0L).let { it > 0 && nowMillis - it > OUTDATED_AFTER_MS }

        fun formatBytes(bytes: Long): String = when {
            bytes >= 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
            bytes >= 1024L * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
            bytes >= 1024L -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
            else -> "$bytes B"
        }

        fun formatDurationSeconds(seconds: Double): String {
            if (!seconds.isFinite() || seconds <= 0.0) return "—"
            val s = seconds.toInt()
            return if (s < 60) "$s s" else "${s / 60} min ${s % 60} s"
        }
    }
}

/**
 * Offline-first routing provider: routes on downloaded road graphs (merged from all completed
 * regions) using [OfflineRouter]. Graph files are verified by checksum on every load; corrupted
 * regions are skipped and marked CORRUPTED.
 */
class OfflineRoutingProvider(
    context: Context,
    private val db: RoadCopilotDatabase,
) : RoutingProvider {
    override val id: String = "offline"
    private val appContext = context.applicationContext
    @Volatile private var cachedKey: String? = null
    @Volatile private var cachedGraph: OfflineRoadGraph? = null
    @Volatile private var cachedCompactKey: String? = null
    @Volatile private var cachedCompactGraph: CompactNationalGraph? = null

    private suspend fun nationalRegions(): List<OfflineRegionEntity> = db.offlineDao().getRegions().filter {
        it.regionType == "NATIONAL" && it.routingDataStatus == "COMPLETED" && it.graphPath != null && File(it.graphPath).exists()
    }

    private suspend fun loadNationalGraph(region: OfflineRegionEntity): CompactNationalGraph? = withContext(Dispatchers.Default) {
        val key = "${region.regionId}:${region.graphChecksum}"
        cachedCompactGraph?.let { if (cachedCompactKey == key) return@withContext it }
        try {
            val graph = CompactNationalGraph.load(File(region.graphPath!!))
            cachedCompactKey = key; cachedCompactGraph = graph
            graph
        } catch (e: Exception) {
            runCatching { db.offlineDao().upsertRegion(region.copy(integrityStatus = "CORRUPTED", routingDataStatus = "CORRUPTED", errorMessage = "Dados offline corrompidos: ${e.message}")) }
            null
        }
    }

    suspend fun loadMergedGraph(): OfflineRoadGraph? = withContext(Dispatchers.Default) {
        val dao = db.offlineDao()
        val regions = dao.getRegions().filter {
            it.regionType != "NATIONAL" && it.routingDataStatus == "COMPLETED" && it.graphPath != null && File(it.graphPath).exists()
        }
        if (regions.isEmpty()) return@withContext null
        val key = regions.joinToString("|") { "${it.regionId}:${it.graphChecksum}" }
        cachedGraph?.let { if (cachedKey == key) return@withContext it }
        val graphs = ArrayList<OfflineRoadGraph>()
        for (region in regions) {
            val bytes = runCatching { File(region.graphPath!!).readBytes() }.getOrNull()
            if (bytes == null) {
                runCatching { dao.upsertRegion(region.copy(integrityStatus = "CORRUPTED", routingDataStatus = "CORRUPTED")) }
                continue
            }
            try {
                val graph = GraphCodec.decode(bytes)
                val expected = region.graphChecksum
                if (expected != null && expected != GraphCodec.sha256Hex(bytes)) {
                    throw GraphIntegrityException("Checksum mismatch for ${region.regionId}")
                }
                graphs.add(graph)
            } catch (e: GraphIntegrityException) {
                runCatching { dao.upsertRegion(region.copy(integrityStatus = "CORRUPTED", errorMessage = "Dados offline corrompidos: ${e.message}")) }
            }
        }
        if (graphs.isEmpty()) return@withContext null
        val merged = if (graphs.size == 1) graphs[0] else OfflineGraphBuilder.merge(graphs, "offline")
        cachedKey = key; cachedGraph = merged
        merged
    }

    suspend fun hasOfflineGraph(): Boolean {
        if (nationalRegions().isNotEmpty()) return true
        return loadMergedGraph() != null
    }

    /**
     * True when at least one usable offline graph actually contains local/track/unpaved roads
     * (rally national pack with `includesTracks`, or Overpass-based regions/corridors that include
     * all highway classes). Used to decide whether a dirt/rally request should prefer offline data
     * or fall back to online OSM corridor routing.
     */
    suspend fun hasDirtCapableGraph(): Boolean = withContext(Dispatchers.IO) {
        val usable = db.offlineDao().getRegions().filter {
            (it.regionType == "NATIONAL" || it.regionType == "RECTANGLE" || it.regionType == "CORRIDOR") &&
                it.routingDataStatus == "COMPLETED" && it.graphPath != null && File(it.graphPath!!).exists()
        }
        if (usable.isEmpty()) return@withContext false
        val manager = NationalPackManager(appContext, db)
        usable.any { region ->
            if (region.regionType == "NATIONAL") {
                val manifest = runCatching { manager.installedManifest(region.regionId) }.getOrNull()
                manifest?.includesTracks == true || region.source.contains("rally", ignoreCase = true)
            } else {
                // Local rectangles/corridors are built from Overpass ways and include track edges.
                true
            }
        }
    }

    override suspend fun route(request: RouteRequest): Result<RouteResponse> = withContext(Dispatchers.Default) {
        runCatching {
            val nationals = nationalRegions()
            if (nationals.isNotEmpty()) {
                fun score(region: OfflineRegionEntity): Int {
                    val box = BoundingBox(region.south, region.west, region.north, region.east)
                    val hasOrigin = box.contains(request.origin)
                    val hasDestination = box.contains(request.destination)
                    return when {
                        hasOrigin && hasDestination -> 0
                        hasOrigin || hasDestination -> 1
                        else -> 2
                    }
                }
                val ordered = nationals.map { it to score(it) }.sortedBy { it.second }
                var lastError: Throwable? = null
                if (ordered.first().second <= 1) {
                    for ((region, regionScore) in ordered) {
                        if (regionScore > 1) continue
                        val graph = loadNationalGraph(region) ?: continue
                        val result = CompactNationalRouter(graph).route(request)
                        if (result.isSuccess) {
                            val r = result.getOrThrow()
                            return@runCatching RouteResponse(primary = r.route, alternatives = r.alternatives, providerId = id)
                        }
                        lastError = result.exceptionOrNull() ?: lastError
                    }
                }
                if (lastError != null && loadMergedGraph() == null) throw lastError
            }
            val graph = loadMergedGraph() ?: error("Sem dados de navegação offline. Descarregue uma região ou mapa europeu em Mapas offline.")
            val result = OfflineRouter(graph).route(request).getOrThrow()
            RouteResponse(primary = result.route, alternatives = result.alternatives, providerId = id)
        }
    }
}

/** Loads stored OSM corridor data from downloaded regions covering a route bounding box. */
class OfflineCorridorRepository(context: Context, private val db: RoadCopilotDatabase) {
    private val appContext = context.applicationContext
    private val engine get() = OfflineEngine.get(appContext)

    suspend fun corridorForBoundingBox(box: BoundingBox): OsmCorridor? = corridorForRoute(emptyList(), box)

    /**
     * Loads OSM corridor data covering a route. For national packs, only cells intersected by the
     * route geometry are opened and ways/nodes far from the route are discarded so country-sized
     * packs stay memory-bounded.
     */
    suspend fun corridorForRoute(routeGeometry: List<GeoPoint>, box: BoundingBox): OsmCorridor? = withContext(Dispatchers.IO) {
        val expanded = box.expand(500.0)
        val regions = db.offlineDao().getRegions().filter {
            it.routingDataStatus == "COMPLETED" && it.roadDataPath != null && File(it.roadDataPath).exists() &&
                BoundingBox(it.south, it.west, it.north, it.east).intersects(expanded)
        }
        if (regions.isEmpty()) return@withContext null
        val ways = LinkedHashMap<Long, OsmWay>()
        val nodes = LinkedHashMap<Long, OsmNode>()
        val restrictions = LinkedHashMap<Long, OsmRestriction>()
        val coarseDeg = 0.5
        val fineDeg = 0.005
        fun cellKey(r: Int, c: Int): Long = (r.toLong() shl 32) xor (c.toLong() and 0xFFFFFFFFL)
        val routeCoarse = HashSet<Long>()
        val routeFine = HashSet<Long>()
        for (p in routeGeometry) {
            val cr = kotlin.math.floor(p.latitude / coarseDeg).toInt()
            val cc = kotlin.math.floor(p.longitude / coarseDeg).toInt()
            for (dr in -1..1) for (dc in -1..1) routeCoarse.add(cellKey(cr + dr, cc + dc))
            val fr = kotlin.math.floor(p.latitude / fineDeg).toInt()
            val fc = kotlin.math.floor(p.longitude / fineDeg).toInt()
            for (dr in -1..1) for (dc in -1..1) routeFine.add(cellKey(fr + dr, fc + dc))
        }
        fun nearRoute(p: GeoPoint): Boolean =
            cellKey(kotlin.math.floor(p.latitude / fineDeg).toInt(), kotlin.math.floor(p.longitude / fineDeg).toInt()) in routeFine
        fun merge(corridor: OsmCorridor, filtered: Boolean) {
            val keptWayIds = HashSet<Long>()
            corridor.ways.forEach {
                if (filtered && it.points.none(::nearRoute)) return@forEach
                if (it.id !in ways) ways[it.id] = it
                keptWayIds.add(it.id)
            }
            corridor.nodes.forEach {
                if (filtered && !nearRoute(it.point)) return@forEach
                if (it.id !in nodes) nodes[it.id] = it
            }
            corridor.restrictions.forEach {
                if (filtered && (it.fromWayId !in keptWayIds || it.toWayId !in keptWayIds)) return@forEach
                if (it.id !in restrictions) restrictions[it.id] = it
            }
        }
        for (region in regions) {
            val path = File(region.roadDataPath!!)
            if (region.regionType == "NATIONAL" && path.isDirectory) {
                val indexFile = File(path, "index.json")
                val index = runCatching { NationalCorridorIndex.parse(indexFile.readText()) }.getOrNull() ?: continue
                val rootPath = path.canonicalPath + File.separator
                val grid = index.cellDegrees
                val selected = if (routeGeometry.isNotEmpty()) {
                    index.cells.filter { cell ->
                        val r = kotlin.math.round(cell.south / grid).toInt()
                        val c = kotlin.math.round(cell.west / grid).toInt()
                        cellKey(r, c) in routeCoarse
                    }
                } else index.cellsFor(expanded)
                for (cell in selected) {
                    val cellFile = File(path, cell.file)
                    if (!cellFile.canonicalPath.startsWith(rootPath)) continue
                    val corridor = runCatching { CorridorFileCodec.decode(cellFile.readBytes()) }.getOrNull() ?: continue
                    merge(corridor, filtered = routeGeometry.isNotEmpty())
                }
            } else {
                val corridor = runCatching { CorridorFileCodec.decode(path.readBytes()) }.getOrNull() ?: continue
                merge(corridor, filtered = false)
            }
        }
        if (ways.isEmpty()) return@withContext null
        OsmCorridor(ways.values.toList(), nodes.values.toList(), "offline_regions", restrictions.values.toList())
    }
}
