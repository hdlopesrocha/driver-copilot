package com.roadcopilot.offlinemaps

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.roadcopilot.database.OfflineDownloadTaskEntity
import com.roadcopilot.database.OfflineRegionEntity
import com.roadcopilot.database.RoadCopilotDatabase
import com.roadcopilot.geo.BoundingBox
import com.roadcopilot.network.JsonHttpClient
import com.roadcopilot.network.OkHttpJsonClient
import com.roadcopilot.network.OverpassCorridorProvider
import com.roadcopilot.offline.GraphCodec
import com.roadcopilot.offline.OfflineGraphBuilder
import com.roadcopilot.settings.SettingsRepository
import com.roadcopilot.settings.endpoints
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.min

class OfflineLimitException(message: String) : IOException(message)

enum class WorkOutcome { SUCCESS, RETRY, FAILURE }

/**
 * Downloads vector map packs (style, glyphs, sprites and tiles) through MapLibre's offline region
 * mechanism, enforcing the tile source's byte budget and reporting progress. Pack metadata stores
 * the Road Copilot region id so packs can be resumed, updated and deleted with their region.
 */
class MapLibrePackManager(private val context: Context) {
    private val manager: OfflineManager by lazy { OfflineManager.getInstance(context.applicationContext) }

    private suspend fun listRegions(): List<OfflineRegion> = suspendCancellableCoroutine { cont ->
        manager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(regions: Array<OfflineRegion>?) {
                if (cont.isActive) cont.resume(regions?.toList() ?: emptyList())
            }
            override fun onError(error: String) {
                if (cont.isActive) cont.resume(emptyList())
            }
        })
    }

    private suspend fun findPack(regionId: String): OfflineRegion? =
        listRegions().firstOrNull { pack -> runCatching { String(pack.metadata ?: ByteArray(0), Charsets.UTF_8) }.getOrNull() == regionId }

    private suspend fun createPack(region: OfflineRegionEntity, source: TileSource): Result<OfflineRegion> {
        val styleUrl = source.styleUrl ?: return Result.failure(IOException("A fonte de mapas não possui estilo vetorial."))
        val bounds = LatLngBounds.from(region.north, region.east, region.south, region.west)
        val density = context.resources.displayMetrics.density
        val definition = OfflineTilePyramidRegionDefinition(styleUrl, bounds, region.minZoom.toDouble(), region.maxZoom.toDouble().coerceAtLeast(region.minZoom.toDouble()), density)
        val metadata = region.regionId.toByteArray(Charsets.UTF_8)
        return suspendCancellableCoroutine { cont ->
            manager.createOfflineRegion(definition, metadata, object : OfflineManager.CreateOfflineRegionCallback {
                override fun onCreate(offlineRegion: OfflineRegion) { if (cont.isActive) cont.resume(Result.success(offlineRegion)) }
                override fun onError(error: String) { if (cont.isActive) cont.resume(Result.failure(IOException("Falha ao criar pacote de mapa: $error"))) }
            })
        }
    }

    /** Downloads or resumes the map pack; [onProgress] receives (percent, completedResources, completedBytes). */
    suspend fun downloadPack(
        region: OfflineRegionEntity, source: TileSource,
        onProgress: (Int, Long, Long) -> Unit,
    ): Result<Long> {
        if (!source.offlineDownloadAllowed) return Result.failure(IOException("A fonte de mapas selecionada não permite descarga offline."))
        val pack = findPack(region.regionId) ?: createPack(region, source).getOrElse { return Result.failure(it) }
        return try {
            val bytes = suspendCancellableCoroutine<Long> { cont ->
                val finished = AtomicBoolean(false)
                var lastPercent = -1
                pack.setObserver(object : OfflineRegion.OfflineRegionObserver {
                    override fun onStatusChanged(status: OfflineRegionStatus) {
                        if (finished.get()) return
                        val required = status.requiredResourceCount.coerceAtLeast(1L)
                        val percent = if (status.isComplete) 100 else ((status.completedResourceCount.toDouble() / required) * 99.0).toInt().coerceIn(0, 99)
                        if (percent != lastPercent) {
                            lastPercent = percent
                            onProgress(percent, status.completedResourceCount, status.completedResourceSize)
                        }
                        if (status.completedResourceSize > source.maxBytesPerDownload) {
                            runCatching { pack.setDownloadState(OfflineRegion.STATE_INACTIVE) }
                            if (finished.compareAndSet(false, true)) {
                                cont.resumeWithException(OfflineLimitException("O limite de ${source.maxBytesPerDownload / (1024 * 1024)} MB por descarga foi excedido; a descarga foi interrompida."))
                            }
                            return
                        }
                        if (status.isComplete && finished.compareAndSet(false, true)) cont.resume(status.completedResourceSize)
                    }
                    override fun onError(error: OfflineRegionError) {
                        val reason = runCatching { error.reason }.getOrNull().orEmpty()
                        if (reason != OfflineRegionError.REASON_SUCCESS && finished.compareAndSet(false, true)) {
                            val message = runCatching { error.message }.getOrNull() ?: reason
                            cont.resumeWithException(IOException("Erro ao descarregar mapas: $message"))
                        }
                    }
                    override fun mapboxTileCountLimitExceeded(limit: Long) {
                        if (finished.compareAndSet(false, true)) cont.resumeWithException(OfflineLimitException("Limite de tiles do motor de mapas excedido ($limit)."))
                    }
                })
                pack.setDownloadState(OfflineRegion.STATE_ACTIVE)
                // Query current status in case the pack was already complete or needs resuming.
                pack.getStatus(object : OfflineRegion.OfflineRegionStatusCallback {
                    override fun onStatus(status: OfflineRegionStatus?) {
                        if (status?.isComplete == true && finished.compareAndSet(false, true)) cont.resume(status.completedResourceSize)
                    }
                    override fun onError(error: String?) {}
                })
                cont.invokeOnCancellation { runCatching { pack.setDownloadState(OfflineRegion.STATE_INACTIVE) } }
            }
            Result.success(bytes)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun pausePack(regionId: String) {
        findPack(regionId)?.let { runCatching { it.setDownloadState(OfflineRegion.STATE_INACTIVE) } }
    }

    suspend fun resumePack(regionId: String) {
        findPack(regionId)?.let { runCatching { it.setDownloadState(OfflineRegion.STATE_ACTIVE) } }
    }

    suspend fun deletePack(regionId: String) {
        val pack = findPack(regionId) ?: return
        suspendCancellableCoroutine<Unit> { cont ->
            runCatching { pack.setDownloadState(OfflineRegion.STATE_INACTIVE) }
            pack.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                override fun onDelete() { if (cont.isActive) cont.resume(Unit) }
                override fun onError(error: String) { if (cont.isActive) cont.resume(Unit) }
            })
        }
    }
}

/**
 * Process-wide offline engine used by the UI repositories and by [OfflineRegionWorker]. Initialized
 * once from Application.onCreate with the Room database and settings repository.
 */
class OfflineEngine private constructor(
    appContext: Context,
    val db: RoadCopilotDatabase,
    val settingsRepository: SettingsRepository,
    val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val appContext = appContext.applicationContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val packManager = MapLibrePackManager(this.appContext)
    val workManager: WorkManager get() = WorkManager.getInstance(this.appContext)

    fun regionDir(regionId: String): File = File(appContext.filesDir, "offline/$regionId")
    fun roadFile(regionId: String): File = File(regionDir(regionId), "road.json.gz")
    fun graphFile(regionId: String): File = File(regionDir(regionId), "graph.rcgraph")

    fun enqueue(regionId: String, replace: Boolean = false) {
        val request = OneTimeWorkRequestBuilder<OfflineRegionWorker>()
            .setInputData(Data.Builder().putString(OfflineRegionWorker.KEY_REGION_ID, regionId).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .addTag(TAG_REGION_WORK)
            .build()
        workManager.enqueueUniqueWork(
            "offline_region_$regionId",
            if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request,
        )
    }

    suspend fun deleteLocalFiles(regionId: String) {
        runCatching { workManager.cancelUniqueWork("offline_region_$regionId") }
        runCatching { packManager.deletePack(regionId) }
        runCatching { regionDir(regionId).deleteRecursively() }
    }

    private suspend fun setTask(regionId: String, type: String, status: String, progress: Int = 0, error: String? = null) {
        val dao = db.offlineDao()
        val task = dao.getTasks(regionId).firstOrNull { it.downloadType == type } ?: return
        val now = clock()
        dao.updateTask(
            task.copy(
                status = status, progress = progress.coerceIn(0, 100), errorMessage = error,
                startedAt = task.startedAt ?: if (status == "RUNNING") now else task.startedAt,
                completedAt = if (status in setOf("COMPLETED", "FAILED", "CANCELLED")) now else task.completedAt,
                retryCount = if (status == "FAILED") task.retryCount + 1 else task.retryCount,
            ),
        )
    }

    private suspend fun failRegion(regionId: String, taskType: String?, message: String, retryable: Boolean, attempt: Int): WorkOutcome {
        val dao = db.offlineDao()
        if (taskType != null) runCatching { setTask(regionId, taskType, "FAILED", error = message) }
        val region = dao.getRegion(regionId) ?: return WorkOutcome.FAILURE
        val outcome = if (retryable && attempt < 2) WorkOutcome.RETRY else WorkOutcome.FAILURE
        dao.upsertRegion(region.copy(downloadStatus = if (outcome == WorkOutcome.FAILURE) "FAILED" else region.downloadStatus, errorMessage = message))
        return outcome
    }

    /**
     * Executes the download pipeline for [regionId]: road data (Overpass, gzip JSON, SHA-256),
     * graph build (binary codec + checksum verification) and vector map pack (MapLibre, budget-limited).
     */
    suspend fun processRegion(regionId: String, isStopped: () -> Boolean, attempt: Int): WorkOutcome {
        val dao = db.offlineDao()
        var region = dao.getRegion(regionId) ?: return WorkOutcome.FAILURE
        if (region.downloadStatus == "CANCELLED") return WorkOutcome.SUCCESS
        if (region.downloadStatus == "COMPLETED") return WorkOutcome.SUCCESS
        if (region.downloadStatus == "PAUSED") return WorkOutcome.RETRY

        suspend fun interruption(): WorkOutcome? {
            if (isStopped()) return WorkOutcome.RETRY
            val current = dao.getRegion(regionId) ?: return WorkOutcome.FAILURE
            return when (current.downloadStatus) {
                "CANCELLED" -> WorkOutcome.SUCCESS
                "PAUSED" -> WorkOutcome.RETRY
                else -> null
            }
        }

        dao.upsertRegion(region.copy(downloadStatus = "DOWNLOADING", errorMessage = null, downloadDate = region.downloadDate ?: clock()))

        // 1) Road data (OSM ways, nodes, POIs and turn restrictions for the bounding box).
        val roadTask = dao.getTasks(regionId).firstOrNull { it.downloadType == "ROAD_DATA" }
        if (roadTask != null && roadTask.status != "COMPLETED") {
            interruption()?.let { return it }
            setTask(regionId, "ROAD_DATA", "RUNNING", 5)
            val settings = settingsRepository.current()
            val provider = OverpassCorridorProvider(OkHttpJsonClient(), settings.endpoints)
            val box = BoundingBox(region.south, region.west, region.north, region.east)
            val corridorResult = if (region.regionType == "CORRIDOR") {
                val geometry = GeometryJson.decode(region.routeGeometryJson)
                if (geometry.size >= 2) provider.corridor(geometry, radiusMeters = region.bufferMeters.coerceIn(25.0, 500.0).toInt())
                else provider.bboxCorridor(box)
            } else provider.bboxCorridor(box)
            val corridor = corridorResult.getOrElse { e ->
                return failRegion(regionId, "ROAD_DATA", "Falha ao descarregar a rede rodoviária: ${e.message ?: "erro de rede"}", retryable = true, attempt = attempt)
            }
            interruption()?.let { return it }
            setTask(regionId, "ROAD_DATA", "RUNNING", 60)
            if (corridor.ways.isEmpty()) {
                return failRegion(regionId, "ROAD_DATA", "Não foram encontradas estradas nesta área.", retryable = false, attempt = attempt)
            }
            val bytes = CorridorFileCodec.encode(corridor)
            runCatching { AtomicFiles.write(roadFile(regionId), bytes) }.getOrElse { e ->
                return failRegion(regionId, "ROAD_DATA", "Falha ao gravar os dados rodoviários: ${e.message}", retryable = true, attempt = attempt)
            }
            val current = dao.getRegion(regionId) ?: return WorkOutcome.FAILURE
            dao.upsertRegion(current.copy(roadDataPath = roadFile(regionId).absolutePath))
            setTask(regionId, "ROAD_DATA", "COMPLETED", 100)
        }

        // 2) Graph build + integrity verification.
        val graphTask = dao.getTasks(regionId).firstOrNull { it.downloadType == "GRAPH_BUILD" }
        if (graphTask != null && graphTask.status != "COMPLETED") {
            interruption()?.let { return it }
            setTask(regionId, "GRAPH_BUILD", "RUNNING", 10)
            val corridor = runCatching { CorridorFileCodec.decode(roadFile(regionId).readBytes()) }.getOrElse { e ->
                return failRegion(regionId, "GRAPH_BUILD", "Dados rodoviários em falta ou corrompidos: ${e.message}", retryable = false, attempt = attempt)
            }
            val regionName = dao.getRegion(regionId)?.name ?: "region"
            val graph = OfflineGraphBuilder.build(corridor, regionName, clock(), "overpass")
            if (graph.edges.isEmpty()) {
                return failRegion(regionId, "GRAPH_BUILD", "Nenhuma estrada utilizável por automóveis foi encontrada nesta região.", retryable = false, attempt = attempt)
            }
            val encoded = GraphCodec.encode(graph)
            val verified = runCatching { GraphCodec.decode(encoded) }.getOrElse { e ->
                return failRegion(regionId, "GRAPH_BUILD", "Falha na verificação de integridade do grafo: ${e.message}", retryable = false, attempt = attempt)
            }
            setTask(regionId, "GRAPH_BUILD", "RUNNING", 70)
            runCatching { AtomicFiles.write(graphFile(regionId), encoded) }.getOrElse { e ->
                return failRegion(regionId, "GRAPH_BUILD", "Falha ao gravar o grafo: ${e.message}", retryable = true, attempt = attempt)
            }
            val current = dao.getRegion(regionId) ?: return WorkOutcome.FAILURE
            val now = clock()
            dao.upsertRegion(
                current.copy(
                    graphPath = graphFile(regionId).absolutePath, graphChecksum = GraphCodec.sha256Hex(encoded),
                    graphVersion = verified.version, roadSegmentCount = verified.edgeCount,
                    routingDataStatus = "COMPLETED", roadAnalysisStatus = "READY", integrityStatus = "VERIFIED",
                    dataVersion = "osm-" + (now / 86_400_000L), downloadDate = current.downloadDate ?: now, lastUpdate = now,
                    storageSizeBytes = AtomicFiles.directorySize(regionDir(regionId)),
                ),
            )
            setTask(regionId, "GRAPH_BUILD", "COMPLETED", 100)
        }

        // 3) Optional vector map pack.
        region = dao.getRegion(regionId) ?: return WorkOutcome.FAILURE
        val mapTask = dao.getTasks(regionId).firstOrNull { it.downloadType == "MAP_PACK" }
        var packBytes = 0L
        if (region.includeMapTiles && mapTask != null && mapTask.status != "COMPLETED") {
            interruption()?.let { return it }
            val settings = settingsRepository.current().let { it.copy(tileSourceId = region.tileSourceId) }
            val source = TileSources.resolve(settings)
            if (!source.offlineDownloadAllowed) {
                return failRegion(regionId, "MAP_PACK", "A fonte de mapas selecionada não permite descarregar mapas offline.", retryable = false, attempt = attempt)
            }
            setTask(regionId, "MAP_PACK", "RUNNING", 1)
            dao.upsertRegion(region.copy(mapDataStatus = "DOWNLOADING"))
            var lastPersist = 0L
            val packResult = packManager.downloadPack(region, source) { percent, resources, bytes ->
                packBytes = bytes
                val now = clock()
                if (now - lastPersist >= 700L || percent >= 100) {
                    lastPersist = now
                    scope.launch { runCatching { setTask(regionId, "MAP_PACK", "RUNNING", percent) } }
                }
            }
            val completedBytes = packResult.getOrElse { e ->
                val cancelled = dao.getRegion(regionId)?.downloadStatus == "CANCELLED"
                if (cancelled) return WorkOutcome.SUCCESS
                return failRegion(regionId, "MAP_PACK", e.message ?: "Falha ao descarregar os mapas.", retryable = e !is OfflineLimitException, attempt = attempt)
            }
            interruption()?.let { return it }
            val current = dao.getRegion(regionId) ?: return WorkOutcome.FAILURE
            dao.upsertRegion(current.copy(mapDataStatus = "COMPLETED", storageSizeBytes = AtomicFiles.directorySize(regionDir(regionId)) + completedBytes + packBytes))
            setTask(regionId, "MAP_PACK", "COMPLETED", 100)
        }

        // 4) Finalize.
        val finalRegion = dao.getRegion(regionId) ?: return WorkOutcome.FAILURE
        val tasks = dao.getTasks(regionId)
        val allDone = tasks.filter { it.downloadType != "MAP_PACK" || finalRegion.includeMapTiles }.all { it.status == "COMPLETED" }
        val now = clock()
        val directoryBytes = AtomicFiles.directorySize(regionDir(regionId))
        val finalPackBytes = if (finalRegion.includeMapTiles) maxOf(packBytes, finalRegion.storageSizeBytes - directoryBytes, 0L) else 0L
        dao.upsertRegion(
            finalRegion.copy(
                downloadStatus = if (allDone) "COMPLETED" else "DOWNLOADING",
                mapDataStatus = when {
                    !finalRegion.includeMapTiles -> "NOT_REQUESTED"
                    else -> finalRegion.mapDataStatus
                },
                lastUpdate = now, downloadDate = finalRegion.downloadDate ?: now,
                storageSizeBytes = directoryBytes + finalPackBytes, errorMessage = null,
                integrityStatus = if (allDone) "VERIFIED" else finalRegion.integrityStatus,
            ),
        )
        return if (allDone) WorkOutcome.SUCCESS else WorkOutcome.RETRY
    }

    companion object {
        const val TAG_REGION_WORK = "offline_region"
        @Volatile private var instance: OfflineEngine? = null

        fun initialize(context: Context, db: RoadCopilotDatabase, settingsRepository: SettingsRepository) {
            if (instance == null) instance = OfflineEngine(context.applicationContext, db, settingsRepository)
        }

        fun get(context: Context): OfflineEngine =
            instance ?: error("OfflineEngine não foi inicializado pela aplicação.")
    }
}

class OfflineRegionWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val regionId = inputData.getString(KEY_REGION_ID) ?: return Result.failure()
        val engine = runCatching { OfflineEngine.get(applicationContext) }.getOrNull() ?: return Result.failure()
        return when (engine.processRegion(regionId, { isStopped }, runAttemptCount)) {
            WorkOutcome.SUCCESS -> Result.success()
            WorkOutcome.RETRY -> Result.retry()
            WorkOutcome.FAILURE -> Result.failure()
        }
    }

    companion object {
        const val KEY_REGION_ID = "regionId"
    }
}
