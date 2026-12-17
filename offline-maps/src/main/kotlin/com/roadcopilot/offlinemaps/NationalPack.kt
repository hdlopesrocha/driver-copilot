package com.roadcopilot.offlinemaps

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import com.roadcopilot.database.OfflineDownloadTaskEntity
import com.roadcopilot.database.OfflineRegionEntity
import com.roadcopilot.database.RoadCopilotDatabase
import com.roadcopilot.geo.BoundingBox
import com.roadcopilot.network.NetworkEndpoints
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Constants for the self-contained national (country-sized) offline packs. */
object NationalPacks {
    const val PORTUGAL_ID = "national-portugal"
    const val DEFAULT_URL = "https://github.com/hdlopesrocha/driver-copilot/releases/latest/download/portugal-national-pack.zip"
    fun workName(regionId: String): String = "national_pack_$regionId"
    const val TASK_TYPE = "NATIONAL_PACK"
    const val TILE_SOURCE_ID = "national-basemap"
    const val MANIFEST_FORMAT = 1
    const val MANIFEST_FILE = "manifest.json"

    fun isSafeRelativePath(path: String): Boolean {
        if (path.isBlank() || path.startsWith("/") || path.contains('\\') || path.contains(':')) return false
        return path.split('/').none { it.isEmpty() || it == "." || it == ".." }
    }
}

data class NationalBasemapLayer(val id: String, val source: String, val file: String)

data class NationalCorridorIndexCell(
    val south: Double,
    val west: Double,
    val north: Double,
    val east: Double,
    val file: String,
) {
    val bounds: BoundingBox get() = BoundingBox(south, west, north, east)
}

data class NationalCorridorIndex(val cellDegrees: Double, val cells: List<NationalCorridorIndexCell>) {
    fun cellsFor(box: BoundingBox): List<NationalCorridorIndexCell> = cells.filter { it.bounds.intersects(box) }

    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        fun parse(text: String): NationalCorridorIndex {
            val root = json.parseToJsonElement(text).jsonObject
            val cellDegrees = root["cellDegrees"]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() && it > 0.0 }
                ?: throw IllegalArgumentException("Índice de corredores inválido: cellDegrees.")
            val cells = (root["cells"] as? JsonArray)?.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val south = obj["south"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val west = obj["west"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val north = obj["north"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val east = obj["east"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val file = obj["file"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                if (!NationalPacks.isSafeRelativePath(file)) return@mapNotNull null
                if (!south.isFinite() || !west.isFinite() || !north.isFinite() || !east.isFinite()) return@mapNotNull null
                if (south > north || west > east) return@mapNotNull null
                NationalCorridorIndexCell(south, west, north, east, file)
            } ?: emptyList()
            return NationalCorridorIndex(cellDegrees, cells)
        }
    }
}

data class NationalPackManifest(
    val format: Int,
    val id: String,
    val name: String,
    val version: String,
    val source: String,
    val license: String,
    val attribution: String,
    val bounds: BoundingBox,
    val focus: BoundingBox?,
    val graphFile: String,
    val graphSha256: String,
    val graphBytes: Long,
    val graphNodes: Int,
    val graphRoadSegments: Int,
    val corridorIndex: String?,
    val corridorCells: Int,
    val basemapStyle: String,
    val basemapLayers: List<NationalBasemapLayer>,
    val includesTracks: Boolean = false,
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
        private val shaRegex = Regex("^[0-9a-f]{64}$")

        fun parse(text: String): NationalPackManifest {
            val root = json.parseToJsonElement(text).jsonObject
            val format = root["format"]?.jsonPrimitive?.intOrNull ?: 0
            if (format != NationalPacks.MANIFEST_FORMAT) throw IllegalArgumentException("Formato do pacote nacional não suportado ($format).")
            fun string(key: String): String = root[key]?.jsonPrimitive?.contentOrNull
                ?: throw IllegalArgumentException("Manifesto do pacote nacional sem campo obrigatório: $key.")
            fun obj(key: String): JsonObject = root[key] as? JsonObject
                ?: throw IllegalArgumentException("Manifesto do pacote nacional sem objeto obrigatório: $key.")
            fun parseBox(obj: JsonObject, label: String): BoundingBox {
                val south = obj["south"]?.jsonPrimitive?.doubleOrNull
                val west = obj["west"]?.jsonPrimitive?.doubleOrNull
                val north = obj["north"]?.jsonPrimitive?.doubleOrNull
                val east = obj["east"]?.jsonPrimitive?.doubleOrNull
                if (south == null || west == null || north == null || east == null) throw IllegalArgumentException("Limites inválidos em $label.")
                if (!south.isFinite() || !west.isFinite() || !north.isFinite() || !east.isFinite()) throw IllegalArgumentException("Limites não finitos em $label.")
                return BoundingBox(south, west, north, east)
            }
            val graph = obj("graph")
            val graphFile = graph["file"]?.jsonPrimitive?.contentOrNull
                ?: throw IllegalArgumentException("Manifesto do pacote nacional sem ficheiro de grafo.")
            if (!NationalPacks.isSafeRelativePath(graphFile)) throw IllegalArgumentException("Caminho de grafo inválido no manifesto.")
            val graphSha = graph["sha256"]?.jsonPrimitive?.contentOrNull
                ?: throw IllegalArgumentException("Manifesto do pacote nacional sem SHA-256 do grafo.")
            if (!shaRegex.matches(graphSha)) throw IllegalArgumentException("SHA-256 do grafo inválido no manifesto.")
            val corridorIndex = root["corridor"]?.let { el ->
                val c = el as? JsonObject ?: return@let null
                val index = c["index"]?.jsonPrimitive?.contentOrNull ?: return@let null
                if (!NationalPacks.isSafeRelativePath(index)) throw IllegalArgumentException("Caminho do índice de corredores inválido.")
                index
            }
            val basemap = obj("basemap")
            val basemapStyle = basemap["style"]?.jsonPrimitive?.contentOrNull
                ?: throw IllegalArgumentException("Manifesto do pacote nacional sem estilo de mapa base.")
            if (!NationalPacks.isSafeRelativePath(basemapStyle)) throw IllegalArgumentException("Caminho de estilo inválido no manifesto.")
            val layers = (basemap["layers"] as? JsonArray)?.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val id = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val source = o["source"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val file = o["file"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                if (!NationalPacks.isSafeRelativePath(file)) throw IllegalArgumentException("Caminho de camada de mapa inválido: $file.")
                NationalBasemapLayer(id, source, file)
            } ?: emptyList()
            val focus = root["focus"]?.let { el -> (el as? JsonObject)?.let { parseBox(it, "focus") } }
            return NationalPackManifest(
                format = format,
                id = string("id"),
                name = string("name").ifBlank { "Mapa europeu (pacote nacional)" },
                version = string("version"),
                source = root["source"]?.jsonPrimitive?.contentOrNull ?: "Geofabrik (OSM)",
                license = root["license"]?.jsonPrimitive?.contentOrNull ?: "ODbL 1.0",
                attribution = root["attribution"]?.jsonPrimitive?.contentOrNull ?: "© OpenStreetMap contributors",
                bounds = parseBox(obj("bounds"), "bounds"),
                focus = focus,
                graphFile = graphFile,
                graphSha256 = graphSha,
                graphBytes = graph["bytes"]?.jsonPrimitive?.longOrNull ?: 0L,
                graphNodes = graph["nodes"]?.jsonPrimitive?.intOrNull ?: 0,
                graphRoadSegments = graph["roadSegments"]?.jsonPrimitive?.intOrNull ?: 0,
                corridorIndex = corridorIndex,
                corridorCells = (root["corridor"] as? JsonObject)?.get("cells")?.jsonPrimitive?.intOrNull ?: 0,
                basemapStyle = basemapStyle,
                basemapLayers = layers,
                includesTracks = root["includesTracks"]?.jsonPrimitive?.booleanOrNull ?: false,
            )
        }
    }
}

enum class NationalInstallOutcome { SUCCESS, RETRY, FAILURE, CANCELLED }

/**
 * Downloads, verifies and installs a self-contained European national/country pack. Each pack is
 * built from an official Geofabrik extract (compact graph + optional corridor cells + own
 * simplified basemap) and does not contact Overpass/OpenFreeMap. Multiple countries can be
 * downloaded independently and picked automatically when routing or rendering the map.
 */
class NationalPackManager(context: Context, private val db: RoadCopilotDatabase) {
    private val appContext = context.applicationContext
    private val engine get() = OfflineEngine.get(appContext)
    private val dao get() = db.offlineDao()

    private fun targetDir(regionId: String): File = File(File(appContext.filesDir, "offline"), regionId)
    private fun workDir(regionId: String): File = File(File(appContext.filesDir, "offline"), ".$regionId.work")

    suspend fun startDownload(
        regionId: String,
        displayName: String,
        url: String,
        includesTracks: Boolean = false,
    ): Result<OfflineRegionEntity> = runCatching {
        val clean = url.trim()
        if (!clean.startsWith("https://") && !clean.startsWith("http://")) error("URL do mapa nacional inválida.")
        val existing = dao.getRegion(regionId)
        workDir(regionId).deleteRecursively()
        val sourceLabel = if (includesTracks) "Geofabrik (OSM) · Rally" else "Geofabrik (OSM)"
        val placeholder = existing?.copy(
            name = displayName.trim().ifBlank { existing.name },
            regionType = "NATIONAL",
            downloadStatus = "QUEUED",
            errorMessage = null,
            autoUpdate = false,
            tileSourceId = NationalPacks.TILE_SOURCE_ID,
            includeMapTiles = true,
            minZoom = 0,
            maxZoom = 18,
            source = sourceLabel,
        ) ?: OfflineRegionEntity(
            regionId = regionId, name = displayName.trim().ifBlank { regionId.removePrefix("national-") },
            south = 34.0, west = -32.0, north = 72.0, east = 45.0,
            regionType = "NATIONAL", dataVersion = "pending",
            downloadStatus = "QUEUED", mapDataStatus = "QUEUED", routingDataStatus = "PENDING",
            roadAnalysisStatus = "PENDING", integrityStatus = "UNVERIFIED",
            source = sourceLabel, license = "ODbL 1.0",
            tileSourceId = NationalPacks.TILE_SOURCE_ID, includeMapTiles = true,
            minZoom = 0, maxZoom = 18,
        )
        dao.upsertRegion(placeholder)
        dao.deleteTasks(regionId)
        dao.insertTask(OfflineDownloadTaskEntity(regionId = regionId, downloadType = NationalPacks.TASK_TYPE, status = "QUEUED"))
        val request = OneTimeWorkRequestBuilder<NationalPackWorker>()
            .setInputData(
                Data.Builder()
                    .putString(NationalPackWorker.KEY_REGION_ID, regionId)
                    .putString(NationalPackWorker.KEY_URL, clean)
                    .build(),
            )
            .build()
        engine.workManager.enqueueUniqueWork(NationalPacks.workName(regionId), ExistingWorkPolicy.REPLACE, request)
        placeholder
    }

    suspend fun cancel(regionId: String) {
        runCatching { engine.workManager.cancelUniqueWork(NationalPacks.workName(regionId)) }
        workDir(regionId).deleteRecursively()
        val region = dao.getRegion(regionId) ?: return
        dao.setActiveTaskStatus(regionId, "CANCELLED")
        val hasInstalled = installedManifest(targetDir(regionId)) != null
        if (hasInstalled) {
            dao.upsertRegion(region.copy(downloadStatus = "COMPLETED", mapDataStatus = "COMPLETED", routingDataStatus = "COMPLETED", roadAnalysisStatus = "READY", integrityStatus = "VERIFIED", errorMessage = null))
        } else {
            dao.upsertRegion(region.copy(downloadStatus = "CANCELLED", mapDataStatus = "CANCELLED", errorMessage = null))
        }
    }

    suspend fun delete(regionId: String) {
        runCatching { engine.workManager.cancelUniqueWork(NationalPacks.workName(regionId)) }
        workDir(regionId).deleteRecursively()
        engine.deleteLocalFiles(regionId)
    }

    private fun installedManifest(dir: File): NationalPackManifest? {
        val manifestFile = File(dir, NationalPacks.MANIFEST_FILE)
        if (!manifestFile.exists()) return null
        return runCatching { NationalPackManifest.parse(manifestFile.readText()) }.getOrNull()
    }

    /** Reads the installed manifest for a country pack (null when not installed). */
    fun installedManifest(regionId: String): NationalPackManifest? = installedManifest(targetDir(regionId))

    private suspend fun setTask(regionId: String, status: String, progress: Int, error: String? = null) {
        val task = dao.getTasks(regionId).firstOrNull { it.downloadType == NationalPacks.TASK_TYPE } ?: return
        val now = engine.clock()
        dao.updateTask(
            task.copy(
                status = status, progress = progress.coerceIn(0, 100), errorMessage = error,
                startedAt = task.startedAt ?: if (status == "RUNNING") now else task.startedAt,
                completedAt = if (status in setOf("COMPLETED", "FAILED", "CANCELLED")) now else task.completedAt,
            ),
        )
    }

    private suspend fun updateRegion(regionId: String, transform: (OfflineRegionEntity) -> OfflineRegionEntity) {
        val region = dao.getRegion(regionId) ?: return
        dao.upsertRegion(transform(region))
    }

    suspend fun install(regionId: String, url: String, isStopped: () -> Boolean, attempt: Int): NationalInstallOutcome = withContext(Dispatchers.IO) {
        val work = workDir(regionId)
        val part = File(work, "pack.zip.part")
        val extractDir = File(work, "extracted")
        try {
            work.mkdirs()
            updateRegion(regionId) { it.copy(downloadStatus = "DOWNLOADING", errorMessage = null) }
            setTask(regionId, "RUNNING", 0)
            val size = download(regionId, url, part, isStopped)
            if (size <= 0L) throw IllegalStateException("Pacote nacional vazio.")
            if (isStopped()) return@withContext NationalInstallOutcome.CANCELLED
            setTask(regionId, "RUNNING", 85)
            extractDir.deleteRecursively()
            extractDir.mkdirs()
            val manifestText = ZipFile(part).use { zf ->
                val entry = zf.getEntry(NationalPacks.MANIFEST_FILE) ?: error("Pacote nacional sem manifest.json.")
                zf.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
            }
            val manifest = NationalPackManifest.parse(manifestText)
            if (manifest.id != regionId) error("O pacote descarregado pertence a outro mapa (${manifest.id}).")
            extractZip(part, extractDir, isStopped)
            if (isStopped()) return@withContext NationalInstallOutcome.CANCELLED
            verifyExtracted(extractDir, manifest)
            setTask(regionId, "RUNNING", 96)
            val target = targetDir(regionId)
            val backup = File(work.parentFile, ".$regionId.backup")
            backup.deleteRecursively()
            if (target.exists() && !target.renameTo(backup)) {
                target.deleteRecursively()
            }
            if (!extractDir.renameTo(target)) {
                throw IllegalStateException("Não foi possível instalar os ficheiros do pacote nacional.")
            }
            backup.deleteRecursively()
            val now = engine.clock()
            val graph = File(target, manifest.graphFile)
            val corridorDir = manifest.corridorIndex?.let { File(target, it).parentFile }
            val region = OfflineRegionEntity(
                regionId = regionId,
                name = manifest.name,
                south = manifest.bounds.south, west = manifest.bounds.west,
                north = manifest.bounds.north, east = manifest.bounds.east,
                regionType = "NATIONAL",
                dataVersion = manifest.version,
                downloadDate = now, lastUpdate = now,
                storageSizeBytes = AtomicFiles.directorySize(target),
                downloadStatus = "COMPLETED",
                mapDataStatus = "COMPLETED",
                routingDataStatus = "COMPLETED",
                roadAnalysisStatus = "READY",
                integrityStatus = "VERIFIED",
                source = manifest.source,
                license = manifest.license,
                tileSourceId = NationalPacks.TILE_SOURCE_ID,
                includeMapTiles = true,
                minZoom = 0, maxZoom = 18,
                tileCount = manifest.basemapLayers.size.toLong(),
                roadSegmentCount = manifest.graphRoadSegments,
                graphVersion = 1,
                graphChecksum = manifest.graphSha256,
                roadDataPath = corridorDir?.absolutePath,
                graphPath = graph.absolutePath,
                errorMessage = null,
                autoUpdate = false,
            )
            dao.upsertRegion(region)
            setTask(regionId, "COMPLETED", 100)
            work.deleteRecursively()
            NationalInstallOutcome.SUCCESS
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isStopped()) return@withContext NationalInstallOutcome.CANCELLED
            val message = e.message ?: "Falha ao instalar o pacote nacional."
            val networkIssue = e is java.io.IOException && !(message.contains("HTTP 4"))
            setTask(regionId, "FAILED", 0, message)
            updateRegion(regionId) { it.copy(downloadStatus = "FAILED", errorMessage = message) }
            if (!networkIssue) work.deleteRecursively()
            if (networkIssue && attempt < 2) NationalInstallOutcome.RETRY else NationalInstallOutcome.FAILURE
        }
    }

    private suspend fun download(regionId: String, url: String, part: File, isStopped: () -> Boolean): Long {
        var existing = if (part.exists()) part.length() else 0L
        var connection: HttpURLConnection? = null
        try {
            val conn = (URL(url).openConnection() as? HttpURLConnection)
                ?: error("URL do pacote nacional não suportada.")
            connection = conn
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", NetworkEndpoints.USER_AGENT)
            conn.setRequestProperty("Accept", "application/octet-stream")
            if (existing > 0L) conn.setRequestProperty("Range", "bytes=$existing-")
            val code = conn.responseCode
            if (code == 416 && existing > 0L && part.exists()) {
                // The partial file may already be complete.
                val len = conn.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                if (len != null && len == existing) return existing
                part.delete()
                throw java.io.IOException("HTTP 416 ao retomar; a tentar novamente.")
            }
            if (code !in 200..299) {
                val detail = runCatching { conn.errorStream?.use { it.readBytes().toString(Charsets.UTF_8).take(180) } }.getOrNull().orEmpty()
                error("Falha ao descarregar o pacote nacional (HTTP $code)${if (detail.isNotBlank()) ": $detail" else ""}")
            }
            val append = code == 206 && existing > 0L
            if (!append) existing = 0L
            val contentLength = conn.contentLengthLong
            val total = if (contentLength > 0) existing + contentLength else -1L
            var downloaded = existing
            var lastProgress = -1
            val lastUpdateAt = longArrayOf(0L)
            conn.inputStream.use { input ->
                FileOutputStream(part, append).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        if (isStopped()) throw CancellationException("Download cancelado.")
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (total > 0) {
                            val progress = ((downloaded * 85L) / total).toInt().coerceIn(0, 85)
                            val now = System.currentTimeMillis()
                            if (progress != lastProgress && now - lastUpdateAt[0] >= 500L) {
                                lastProgress = progress; lastUpdateAt[0] = now
                                setTask(regionId, "RUNNING", progress)
                            }
                        }
                    }
                    output.flush()
                }
            }
            val length = part.length()
            if (total > 0 && length != total) error("Descarga incompleta ($length de $total bytes).")
            return length
        } finally {
            connection?.disconnect()
        }
    }

    private fun extractZip(zip: File, destination: File, isStopped: () -> Boolean) {
        ZipFile(zip).use { zf ->
            val entries = zf.entries()
            var count = 0
            var totalUncompressed = 0L
            val destRoot = destination.canonicalFile
            while (entries.hasMoreElements()) {
                if (isStopped()) throw CancellationException("Instalação cancelada.")
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                if (++count > 10_000) error("Pacote nacional com demasiados ficheiros.")
                val name = entry.name
                if (!NationalPacks.isSafeRelativePath(name)) error("Caminho inválido no pacote nacional: $name")
                val out = File(destination, name)
                if (!out.canonicalPath.startsWith(destRoot.path + File.separator)) error("Caminho inválido no pacote nacional: $name")
                out.parentFile?.mkdirs()
                zf.getInputStream(entry).use { input ->
                    FileOutputStream(out).use { output ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            if (isStopped()) throw CancellationException("Instalação cancelada.")
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            totalUncompressed += read
                            if (totalUncompressed > 2L * 1024 * 1024 * 1024) error("Pacote nacional excede o tamanho máximo permitido.")
                        }
                    }
                }
            }
        }
    }

    private fun verifyExtracted(dir: File, manifest: NationalPackManifest) {
        val graph = File(dir, manifest.graphFile)
        if (!graph.isFile) error("Grafo do pacote nacional em falta.")
        if (manifest.graphBytes > 0 && graph.length() != manifest.graphBytes) error("Tamanho do grafo não corresponde ao manifesto.")
        val sha = sha256Hex(graph)
        if (!sha.equals(manifest.graphSha256, ignoreCase = true)) error("SHA-256 do grafo não corresponde ao manifesto (pacote corrompido).")
        val style = File(dir, manifest.basemapStyle)
        if (!style.isFile) error("Estilo do mapa base em falta no pacote nacional.")
        for (layer in manifest.basemapLayers) {
            if (!File(dir, layer.file).isFile) error("Camada do mapa base em falta: ${layer.file}")
        }
        manifest.corridorIndex?.let { index ->
            val indexFile = File(dir, index)
            if (!indexFile.isFile) error("Índice de corredores em falta no pacote nacional.")
            val parsed = NationalCorridorIndex.parse(indexFile.readText())
            if (parsed.cells.isEmpty()) error("Índice de corredores vazio no pacote nacional.")
            for (cell in parsed.cells) if (!File(indexFile.parentFile, cell.file).isFile) error("Célula de corredores em falta: ${cell.file}")
        }
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

class NationalPackWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val regionId = inputData.getString(KEY_REGION_ID) ?: return Result.failure()
        val url = inputData.getString(KEY_URL) ?: return Result.failure()
        val engine = runCatching { OfflineEngine.get(applicationContext) }.getOrNull() ?: return Result.failure()
        val manager = NationalPackManager(applicationContext, engine.db)
        return when (manager.install(regionId, url, { isStopped }, runAttemptCount)) {
            NationalInstallOutcome.SUCCESS -> Result.success()
            NationalInstallOutcome.RETRY -> Result.retry()
            NationalInstallOutcome.CANCELLED -> Result.failure()
            NationalInstallOutcome.FAILURE -> Result.failure()
        }
    }

    companion object {
        const val KEY_URL = "url"
        const val KEY_REGION_ID = "regionId"
    }
}
