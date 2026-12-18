package com.roadcopilot.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "vehicles")
data class VehicleEntity(
    @PrimaryKey val id: String,
    val name: String,
    val make: String? = null,
    val model: String? = null,
    val year: Int? = null,
    val vin: String? = null,
    val isDefault: Boolean = false,
    val createdAt: Long,
)

@Entity(tableName = "vehicle_profiles", indices = [Index("vehicleId")])
data class VehicleProfileEntity(
    @PrimaryKey val profileId: String,
    val vehicleId: String,
    val name: String,
    val engineType: String,
    val fuelType: String,
    val transmissionType: String,
    val displacementCc: Int? = null,
    val maxRpm: Double,
    val idleRpm: Double,
    val recommendedRpmMin: Double? = null,
    val recommendedRpmMax: Double? = null,
    val torqueCurveJson: String = "[]",
    val gearCount: Int? = null,
    val gearRatiosJson: String = "[]",
    val finalDriveRatio: Double? = null,
    val wheelRadiusMeters: Double = 0.31,
    val tankCapacityLiters: Double? = null,
    val fuelPricePerLiter: Double? = null,
    val userValidated: Boolean = false,
    val thresholdsJson: String = "{}",
    val updatedAt: Long,
    val vehicleType: String = "CAR",
    val bikeType: String? = null,
    val chainringsJson: String = "[]",
    val cassetteJson: String = "[]",
    val curbWeightKg: Double? = null,
    val maxLoadKg: Double? = null,
    val typicalConsumptionL100: Double? = null,
    val batteryCapacityWh: Double? = null,
    val typicalWhPerKm: Double? = null,
)

@Entity(tableName = "obd_adapters", indices = [Index(value = ["address"], unique = true)])
data class ObdAdapterEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val address: String,
    val transportType: String,
    val isDefault: Boolean = false,
    val lastConnectedAt: Long? = null,
    val lastAdapterInfo: String? = null,
    val lastProtocol: String? = null,
)

@Entity(
    tableName = "telemetry_samples",
    indices = [Index("vehicleId", "timestampMillis"), Index("tripId", "parameterId", "timestampMillis")],
)
data class TelemetrySampleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val vehicleId: String,
    val tripId: String? = null,
    val parameterId: String,
    val value: Double?,
    val unit: String,
    val source: String,
    val status: String,
    val estimated: Boolean,
    val confidence: Double? = null,
    val profileId: String? = null,
    val timestampMillis: Long,
)

@Entity(tableName = "diagnostic_codes", indices = [Index("vehicleId", "code"), Index("sessionId")])
data class DiagnosticCodeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val vehicleId: String,
    val sessionId: Long? = null,
    val code: String,
    val kind: String,
    val status: String,
    val firstSeenAt: Long,
    val lastSeenAt: Long,
    val clearedAt: Long? = null,
    val descriptionPt: String? = null,
    val severity: String? = null,
)

@Entity(tableName = "diagnostic_sessions", indices = [Index("vehicleId", "startedAt")])
data class DiagnosticSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val vehicleId: String,
    val adapterName: String? = null,
    val adapterIdentifier: String? = null,
    val protocol: String? = null,
    val startedAt: Long,
    val endedAt: Long? = null,
    val milOn: Boolean? = null,
    val storedCount: Int = 0,
    val pendingCount: Int = 0,
    val permanentCount: Int = 0,
    val readinessJson: String? = null,
    val notes: String? = null,
)

@Entity(tableName = "trips", indices = [Index("startedAt"), Index("vehicleId", "startedAt")])
data class TripEntity(
    @PrimaryKey val id: String,
    val vehicleId: String,
    val routeId: String? = null,
    val startedAt: Long,
    val endedAt: Long,
    val totalDurationMs: Long,
    val movingDurationMs: Long,
    val distanceMeters: Double,
    val averageSpeedKmh: Double? = null,
    val maxSpeedKmh: Double? = null,
    val fuelConsumedLiters: Double? = null,
    val averageConsumptionL100: Double? = null,
    val fuelCost: Double? = null,
    val elevationGainMeters: Double? = null,
    val elevationLossMeters: Double? = null,
    val curveCount: Int,
    val sharpCurveCount: Int,
    val hazardCount: Int,
    val brakingEvents: Int,
    val accelerationEvents: Int,
    val averageRpm: Double? = null,
    @ColumnInfo(defaultValue = "0") val highRpmDurationMs: Long = 0,
    @ColumnInfo(defaultValue = "0") val gearChanges: Int = 0,
    @ColumnInfo(defaultValue = "0") val recommendedGearChanges: Int = 0,
    val activeProfileId: String? = null,
    val notes: String? = null,
    val curvesJson: String? = null,
    val speedDistributionJson: String? = null,
    val profileSegmentsJson: String? = null,
    val trackJson: String? = null,
    @ColumnInfo(defaultValue = "0") val excludedFromLearning: Boolean = false,
)

@Entity(tableName = "trip_events", indices = [Index("tripId", "timestampMillis")])
data class TripEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tripId: String,
    val type: String,
    val timestampMillis: Long,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val severity: String,
    val value: Double,
    val unit: String,
    @ColumnInfo(defaultValue = "") val profileId: String,
    val detailsJson: String? = null,
)

@Entity(tableName = "trip_curve_records", indices = [Index("tripId"), Index("curveId")])
data class TripCurveRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tripId: String,
    val curveId: String,
    val category: String,
    val direction: String,
    val entrySpeedKmh: Double? = null,
    val exitSpeedKmh: Double? = null,
    val minSpeedKmh: Double? = null,
    val maxLateralAccelMps2: Double? = null,
    val brakedBeforeEntry: Boolean,
    val acceleratedAfterExit: Boolean,
    val durationSeconds: Double? = null,
    val warnedInAdvance: Boolean,
    val announcementDistanceMeters: Double? = null,
    val profileId: String,
    val timestampMillis: Long,
)

@Entity(tableName = "routes", indices = [Index("createdAt")])
data class RouteEntity(
    @PrimaryKey val id: String,
    val name: String? = null,
    val originName: String? = null,
    val destinationName: String? = null,
    val originLat: Double,
    val originLon: Double,
    val destLat: Double,
    val destLon: Double,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val profile: String,
    val providerId: String,
    val geometryJson: String,
    val stepsJson: String,
    val avoidTolls: Boolean = false,
    val avoidHighways: Boolean = false,
    val avoidUnpaved: Boolean = false,
    val isOfflineCapable: Boolean = false,
    val snapshotPath: String? = null,
    val createdAt: Long,
)

@Entity(tableName = "road_segments", indices = [Index("routeId")])
data class RoadSegmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val routeId: String,
    val wayId: Long? = null,
    val name: String? = null,
    val roadClass: String? = null,
    val maxspeedKph: Double? = null,
    val surface: String? = null,
    val widthMeters: Double? = null,
    val startMeters: Double,
    val endMeters: Double,
    val matchConfidence: Double,
)

@Entity(tableName = "curve_segments", indices = [Index("routeId"), Index("category")])
data class CurveEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val routeId: String,
    val curveId: String,
    val roadId: String,
    val category: String,
    val direction: String,
    val shape: String,
    val lengthMeters: Double,
    val minRadiusMeters: Double,
    val avgRadiusMeters: Double,
    val maxCurvature: Double,
    val totalHeadingChangeDeg: Double,
    val confidence: Double,
    val startOffsetMeters: Double,
    val endOffsetMeters: Double,
    val startLat: Double,
    val startLon: Double,
    val endLat: Double,
    val endLon: Double,
    val roadName: String? = null,
    val wayId: String? = null,
    val sequenceId: String? = null,
    val relatedHazardIdsJson: String = "[]",
    val analysisVersion: Int = 1,
)

@Entity(tableName = "hazards", indices = [Index("routeId"), Index("type")])
data class HazardEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val routeId: String,
    val hazardId: String,
    val type: String,
    val category: String,
    val severity: String,
    val mapping: String,
    val source: String,
    val confidence: Double,
    val startOffsetMeters: Double? = null,
    val endOffsetMeters: Double? = null,
    val lat: Double,
    val lon: Double,
    val roadId: String? = null,
    val relatedCurveId: String? = null,
    val attributesJson: String = "{}",
)

@Entity(tableName = "offline_regions", indices = [Index("regionType"), Index("downloadStatus")])
data class OfflineRegionEntity(
    @PrimaryKey val regionId: String,
    val name: String,
    val south: Double,
    val west: Double,
    val north: Double,
    val east: Double,
    val regionType: String, // RECTANGLE or CORRIDOR
    val dataVersion: String,
    val downloadDate: Long? = null,
    val lastUpdate: Long? = null,
    val storageSizeBytes: Long = 0,
    val downloadStatus: String = "QUEUED",
    val mapDataStatus: String = "NOT_REQUESTED",
    val routingDataStatus: String = "PENDING",
    val roadAnalysisStatus: String = "PENDING",
    val integrityStatus: String = "UNVERIFIED",
    val source: String = "OpenStreetMap (Overpass)",
    val license: String = "ODbL 1.0",
    val tileSourceId: String = "openfreemap",
    val includeMapTiles: Boolean = true,
    val minZoom: Int = 8,
    val maxZoom: Int = 14,
    val tileCount: Long = 0,
    val roadSegmentCount: Int = 0,
    val graphVersion: Int = 1,
    val graphChecksum: String? = null,
    val roadDataPath: String? = null,
    val graphPath: String? = null,
    val routeGeometryJson: String? = null, // set for corridor packages (buffered route polyline)
    val bufferMeters: Double = 0.0,
    val errorMessage: String? = null,
    val autoUpdate: Boolean = false,
)

@Entity(tableName = "offline_download_tasks", indices = [Index("regionId"), Index("status")])
data class OfflineDownloadTaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val regionId: String,
    val downloadType: String, // MAP_TILES, ROAD_DATA, GRAPH_BUILD, ELEVATION, ROUTE_SNAPSHOT, MAP_PACK
    val progress: Int = 0,
    val status: String = "QUEUED",
    val retryCount: Int = 0,
    val startedAt: Long? = null,
    val completedAt: Long? = null,
    val errorMessage: String? = null,
)

@Entity(tableName = "driving_profiles")
data class DrivingProfileEntity(
    @PrimaryKey val profileId: String,
    val name: String,
    val description: String,
    val profileType: String,
    val configurationJson: String,
    val isBuiltIn: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(tableName = "gear_recommendations", indices = [Index("timestampMillis"), Index("tripId")])
data class GearRecommendationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val recommendationId: String,
    val tripId: String? = null,
    val timestampMillis: Long,
    val currentGear: Int? = null,
    val suggestedGear: Int? = null,
    val currentRpm: Double? = null,
    val predictedRpm: Double? = null,
    val currentSpeedKmh: Double? = null,
    val engineLoadPercent: Double? = null,
    val type: String,
    val confidence: Double,
    val reasonKey: String,
    val reasonPt: String,
    val reasonEn: String,
    val profileId: String,
    val associatedCurveId: String? = null,
    val voiceDelivered: Boolean = false,
)

@Entity(tableName = "gear_shift_events", indices = [Index("timestampMillis"), Index("tripId")])
data class GearShiftEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMillis: Long,
    val tripId: String? = null,
    val previousGear: Int,
    val newGear: Int,
    val previousRpm: Double? = null,
    val newRpm: Double? = null,
    val vehicleSpeedKmh: Double? = null,
    val profileId: String,
    val recommendationId: String? = null,
)

@Entity(tableName = "trip_profile_segments", indices = [Index("tripId", "startedAtMillis")])
data class TripProfileSegmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tripId: String,
    val profileId: String,
    val profileType: String? = null,
    val startedAtMillis: Long,
    val endedAtMillis: Long? = null,
)

@Entity(tableName = "voice_announcements", indices = [Index("tripId"), Index("createdAtMillis"), Index("targetId")])
data class VoiceAnnouncementEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tripId: String? = null,
    val routeGeneration: Long,
    val targetType: String,
    val targetId: String? = null,
    val stage: String,
    val category: String,
    val priority: String,
    val language: String,
    val text: String,
    val createdAtMillis: Long,
    val progressMeters: Double? = null,
    val scheduledDistanceMeters: Double? = null,
    val deliveredAtMillis: Long? = null,
    val status: String = "SCHEDULED",
)

@Entity(tableName = "vehicle_health_alerts", indices = [Index("vehicleId", "timestampMillis")])
data class VehicleHealthAlertEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val vehicleId: String,
    val type: String,
    val severity: String,
    val parameterId: String? = null,
    val dtcCode: String? = null,
    val titlePt: String,
    val titleEn: String,
    val messagePt: String,
    val messageEn: String,
    val value: Double? = null,
    val unit: String? = null,
    val timestampMillis: Long,
    val acknowledgedAt: Long? = null,
)

@Entity(tableName = "maintenance_notes", indices = [Index("vehicleId", "timestampMillis")])
data class MaintenanceNoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val vehicleId: String,
    val timestampMillis: Long,
    val note: String,
)

@Entity(tableName = "obd_connection_events", indices = [Index("timestampMillis")])
data class ObdConnectionEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val vehicleId: String? = null,
    val adapterAddress: String? = null,
    val adapterName: String? = null,
    val timestampMillis: Long,
    val state: String,
    val detail: String? = null,
)

// ------------------------------------------------------------------ Advanced intelligence (schema v4)

@Entity(tableName = "driver_learning", primaryKeys = ["vehicleId", "profileId"], indices = [Index("profileId")])
data class DriverLearningEntity(
    val vehicleId: String,
    val profileId: String,
    val tripsCount: Int,
    val sampleCount: Long,
    val dataJson: String,
    val updatedAtMillis: Long,
)

@Entity(tableName = "trip_learning_contributions", indices = [Index("vehicleId", "profileId"), Index("profileId")])
data class TripLearningContributionEntity(
    @PrimaryKey val tripId: String,
    val vehicleId: String,
    val profileId: String,
    val contributionJson: String,
    val createdAtMillis: Long,
)

@Entity(tableName = "vehicle_calibrations")
data class VehicleCalibrationEntity(
    @PrimaryKey val vehicleId: String,
    val dataJson: String,
    val updatedAtMillis: Long,
)

@Entity(tableName = "weather_cache")
data class WeatherCacheEntity(
    @PrimaryKey val id: String,
    val latitude: Double,
    val longitude: Double,
    val fetchedAtMillis: Long,
    val observedAtMillis: Long? = null,
    val source: String,
    val bundleJson: String,
)

@Entity(tableName = "road_memory_features", indices = [Index("segmentKey"), Index("kind")])
data class RoadMemoryFeatureEntity(
    @PrimaryKey val id: String,
    val segmentKey: String,
    val kind: String,
    val latitude: Double,
    val longitude: Double,
    val radiusMeters: Double,
    val roadName: String? = null,
    val textPt: String,
    val textEn: String,
    val conditionsJson: String = "[]",
    val firstSeenAtMillis: Long,
    val lastSeenAtMillis: Long,
    val observationCount: Int,
    val dayKeysJson: String = "[]",
    val source: String,
    val confidence: Double,
    val dismissed: Boolean = false,
)

@Entity(tableName = "road_memory_segments")
data class RoadMemorySegmentEntity(
    @PrimaryKey val segmentKey: String,
    val centerLat: Double,
    val centerLon: Double,
    val roadName: String? = null,
    val visitCount: Int = 0,
    val firstVisitedAtMillis: Long = 0,
    val lastVisitedAtMillis: Long = 0,
    val distanceMeters: Double = 0.0,
    val curveCount: Int = 0,
    val hazardCount: Int = 0,
    val conditionsJson: String = "[]",
)

@Entity(tableName = "trip_replays", indices = [Index("routeId"), Index("startedAtMillis")])
data class TripReplayEntity(
    @PrimaryKey val tripId: String,
    val routeId: String? = null,
    val vehicleId: String,
    val profileId: String,
    val startedAtMillis: Long,
    val endedAtMillis: Long,
    val distanceMeters: Double,
    val originLatitude: Double,
    val originLongitude: Double,
    val hasElevation: Boolean,
    val elevationSource: String,
    val sampleIntervalMs: Long,
    val markersJson: String,
    val version: Int,
    val createdAtMillis: Long,
)

@Entity(tableName = "trip_replay_frames", indices = [Index("tripId"), Index(value = ["tripId", "frameIndex"], unique = true)])
data class TripReplayFrameEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tripId: String,
    val frameIndex: Int,
    val timestampMillis: Long,
    val latitude: Double,
    val longitude: Double,
    val elevationMeters: Double? = null,
    val speedKmh: Double? = null,
    val headingDegrees: Double,
    val rpm: Double? = null,
    val gear: Int? = null,
    val throttlePercent: Double? = null,
    val engineLoadPercent: Double? = null,
    val lateralAccelMps2: Double? = null,
    val longitudinalAccelMps2: Double? = null,
    val fuelRateLph: Double? = null,
    val routeProgressMeters: Double? = null,
    val roadName: String? = null,
    val x: Double,
    val y: Double,
    val z: Double,
)

@Entity(tableName = "predictive_risks", indices = [Index("vehicleId", "detectedAtMillis")])
data class PredictiveRiskEntity(
    @PrimaryKey val id: String,
    val vehicleId: String,
    val system: String,
    val severity: String,
    val titlePt: String,
    val titleEn: String,
    val descriptionPt: String,
    val descriptionEn: String,
    val evidencePtJson: String,
    val evidenceEnJson: String,
    val actionsPtJson: String,
    val actionsEnJson: String,
    val confidence: Double,
    val horizonPt: String,
    val horizonEn: String,
    val detectedAtMillis: Long,
    val parameterValuesJson: String = "{}",
    val relatedDtcCodesJson: String = "[]",
    val advisoryOnly: Boolean = true,
    val acknowledgedAtMillis: Long? = null,
)
