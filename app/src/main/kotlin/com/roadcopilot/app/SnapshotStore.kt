package com.roadcopilot.app

import android.content.Context
import com.roadcopilot.curve.CurveAnalysisConfig
import com.roadcopilot.database.RouteEntity
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.hazard.ElevationSample
import com.roadcopilot.hazard.OsmCorridor
import com.roadcopilot.offlinemaps.AtomicFiles
import com.roadcopilot.offlinemaps.CorridorFileCodec
import com.roadcopilot.road.RouteAnalysisRequest
import com.roadcopilot.routing.ManeuverModifier
import com.roadcopilot.routing.ManeuverType
import com.roadcopilot.routing.Route
import com.roadcopilot.routing.RouteStep
import com.roadcopilot.routing.RoutingProfile
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable data class GeoDto(val lat: Double, val lon: Double)
@Serializable data class StepDto(
    val index: Int, val instruction: String, val roadName: String? = null, val ref: String? = null,
    val distanceMeters: Double, val durationSeconds: Double, val maneuverType: String, val modifier: String,
    val startOffsetMeters: Double, val endOffsetMeters: Double, val exitNumber: Int? = null, val geometry: List<GeoDto> = emptyList(),
)
@Serializable data class ElevDto(val distanceMeters: Double, val elevationMeters: Double)
@Serializable data class SnapshotDto(
    val version: Int = 1, val routeId: String, val geometry: List<GeoDto>, val steps: List<StepDto>,
    val elevationStepMeters: Double = 100.0, val elevationSamples: List<ElevDto?> = emptyList(),
    val elevationRequested: Boolean = false, val elevationAvailable: Boolean = false,
    val corridorRadiusMeters: Int = 35, val corridorIncluded: Boolean = false, val corridorSource: String? = null,
    val savedAtMillis: Long = 0L, val curveConfigVersion: Int = 1, val attribution: String = "© OpenStreetMap contributors (ODbL)",
    val rallyMode: Boolean = false,
)

data class LoadedSnapshot(val route: Route, val request: RouteAnalysisRequest)

/**
 * Persists everything needed to re-analyse and navigate a route offline: geometry, steps, the OSM
 * corridor (gzip JSON) and elevation samples. Analysis is deterministic and is recomputed locally
 * from this snapshot, so saved routes work without any network connection.
 */
class RouteSnapshotStore(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "route_snapshots")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun snapshotFile(routeId: String): File = File(dir, "$routeId.json")
    fun corridorFile(routeId: String): File = File(dir, "$routeId.corridor.gz")

    fun save(routeId: String, request: RouteAnalysisRequest, savedAtMillis: Long, rallyMode: Boolean = false): String {
        val dto = SnapshotDto(
            routeId = routeId, geometry = request.geometry.map { GeoDto(it.latitude, it.longitude) },
            steps = request.steps.map { s ->
                StepDto(s.index, s.instruction, s.roadName, s.ref, s.distanceMeters, s.durationSeconds, s.maneuverType.name, s.modifier.name, s.startOffsetMeters, s.endOffsetMeters, s.exitNumber, s.geometry.map { GeoDto(it.latitude, it.longitude) })
            },
            elevationStepMeters = computeElevationStep(request),
            elevationSamples = request.elevationSamples?.map { it?.let { e -> ElevDto(e.distanceMeters, e.elevationMeters) } } ?: emptyList(),
            elevationRequested = request.elevationSamples != null,
            elevationAvailable = request.elevationSamples?.any { it != null } == true,
            corridorRadiusMeters = request.corridorRadiusMeters, corridorIncluded = request.corridor != null,
            corridorSource = request.corridor?.source, savedAtMillis = savedAtMillis,
            curveConfigVersion = request.curveConfig.version, rallyMode = rallyMode,
        )
        val file = snapshotFile(routeId)
        AtomicFiles.write(file, json.encodeToString(SnapshotDto.serializer(), dto).toByteArray(Charsets.UTF_8))
        request.corridor?.let { corridor -> AtomicFiles.write(corridorFile(routeId), CorridorFileCodec.encode(corridor)) }
        if (request.corridor == null) corridorFile(routeId).delete()
        return file.absolutePath
    }

    private fun computeElevationStep(request: RouteAnalysisRequest): Double {
        val samples = request.elevationSamples?.filterNotNull().orEmpty()
        if (samples.size < 2) return 0.0
        return (samples.last().distanceMeters - samples.first().distanceMeters) / (samples.size - 1)
    }

    fun load(entity: RouteEntity, curveConfig: CurveAnalysisConfig = CurveAnalysisConfig()): LoadedSnapshot? {
        val file = entity.snapshotPath?.let(::File) ?: snapshotFile(entity.id)
        if (!file.exists()) return null
        val dto = runCatching { json.decodeFromString(SnapshotDto.serializer(), file.readText(Charsets.UTF_8)) }.getOrNull() ?: return null
        if (dto.version != 1) return null
        val geometry = dto.geometry.map { GeoPoint(it.lat.coerceIn(-90.0, 90.0), it.lon.coerceIn(-180.0, 180.0)) }
        if (geometry.size < 2) return null
        val steps = dto.steps.mapNotNull { s ->
            val type = runCatching { ManeuverType.valueOf(s.maneuverType) }.getOrNull() ?: return@mapNotNull null
            val modifier = runCatching { ManeuverModifier.valueOf(s.modifier) }.getOrDefault(ManeuverModifier.UNKNOWN)
            RouteStep(s.index, s.instruction, s.roadName, s.ref, s.distanceMeters, s.durationSeconds, type, modifier, s.startOffsetMeters, s.endOffsetMeters, s.geometry.map { GeoPoint(it.lat, it.lon) }, s.exitNumber)
        }
        val corridor: OsmCorridor? = if (dto.corridorIncluded) runCatching { CorridorFileCodec.decode(corridorFile(entity.id).readBytes()) }.getOrNull() else null
        val elevationSamples: List<ElevationSample?>? = if (dto.elevationRequested) dto.elevationSamples.map { it?.let { e -> ElevationSample(e.distanceMeters, e.elevationMeters) } } else null
        val request = RouteAnalysisRequest(
            routeId = entity.id, geometry = geometry, steps = steps, corridor = corridor, elevationSamples = elevationSamples,
            curveConfig = curveConfig, corridorRadiusMeters = dto.corridorRadiusMeters, nowMillis = System.currentTimeMillis(),
        )
        val route = Route(
            providerId = entity.providerId, profile = RoutingProfile.fromKey(entity.profile), geometry = geometry,
            distanceMeters = entity.distanceMeters, durationSeconds = entity.durationSeconds, steps = steps,
            attribution = dto.attribution, avoidTolls = entity.avoidTolls, avoidHighways = entity.avoidHighways,
            avoidUnpaved = entity.avoidUnpaved, rallyMode = dto.rallyMode, isOffline = true, dataSource = entity.providerId,
        )
        return LoadedSnapshot(route, request)
    }
}
