package com.roadcopilot.database

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface VehicleDao {
    @Query("SELECT * FROM vehicles ORDER BY isDefault DESC, name ASC")
    fun observeAll(): Flow<List<VehicleEntity>>

    @Query("SELECT * FROM vehicles WHERE id = :id")
    suspend fun getById(id: String): VehicleEntity?

    @Query("SELECT * FROM vehicles WHERE isDefault = 1 LIMIT 1")
    suspend fun getDefault(): VehicleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(vehicle: VehicleEntity)

    @Query("DELETE FROM vehicles WHERE id = :id")
    suspend fun delete(id: String)

    @Query("UPDATE vehicles SET isDefault = 0")
    suspend fun clearDefaults()

    @Query("UPDATE vehicles SET isDefault = 1 WHERE id = :id")
    suspend fun setDefault(id: String)
}

@Dao
interface VehicleProfileDao {
    @Query("SELECT * FROM vehicle_profiles WHERE vehicleId = :vehicleId ORDER BY updatedAt DESC")
    fun observeForVehicle(vehicleId: String): Flow<List<VehicleProfileEntity>>

    @Query("SELECT * FROM vehicle_profiles ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<VehicleProfileEntity>>

    @Query("SELECT * FROM vehicle_profiles WHERE vehicleId = :vehicleId ORDER BY updatedAt DESC LIMIT 1")
    suspend fun getLatestForVehicle(vehicleId: String): VehicleProfileEntity?

    @Query("SELECT * FROM vehicle_profiles WHERE profileId = :profileId")
    suspend fun getById(profileId: String): VehicleProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: VehicleProfileEntity)

    @Query("DELETE FROM vehicle_profiles WHERE profileId = :profileId")
    suspend fun delete(profileId: String)
}

@Dao
interface ObdAdapterDao {
    @Query("SELECT * FROM obd_adapters ORDER BY isDefault DESC, lastConnectedAt DESC")
    fun observeAll(): Flow<List<ObdAdapterEntity>>

    @Query("SELECT * FROM obd_adapters WHERE address = :address LIMIT 1")
    suspend fun getByAddress(address: String): ObdAdapterEntity?

    @Query("SELECT * FROM obd_adapters WHERE isDefault = 1 LIMIT 1")
    suspend fun getDefault(): ObdAdapterEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(adapter: ObdAdapterEntity): Long

    @Query("DELETE FROM obd_adapters WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface TelemetryDao {
    @Insert
    suspend fun insertAll(samples: List<TelemetrySampleEntity>)

    @Query("SELECT * FROM telemetry_samples WHERE vehicleId = :vehicleId AND parameterId = :parameterId AND timestampMillis >= :since ORDER BY timestampMillis ASC")
    suspend fun getSince(vehicleId: String, parameterId: String, since: Long): List<TelemetrySampleEntity>

    @Query("SELECT * FROM telemetry_samples WHERE tripId = :tripId ORDER BY timestampMillis ASC")
    suspend fun getForTrip(tripId: String): List<TelemetrySampleEntity>

    @Query("DELETE FROM telemetry_samples WHERE timestampMillis < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long): Int

    @Query("SELECT COUNT(*) FROM telemetry_samples")
    suspend fun count(): Long

    @Query("SELECT MIN(timestampMillis) FROM telemetry_samples")
    suspend fun oldestTimestamp(): Long?
}

@Dao
interface DiagnosticDao {
    @Insert
    suspend fun insertSession(session: DiagnosticSessionEntity): Long

    @Update
    suspend fun updateSession(session: DiagnosticSessionEntity)

    @Query("SELECT * FROM diagnostic_sessions WHERE id = :id")
    suspend fun getSession(id: Long): DiagnosticSessionEntity?

    @Query("SELECT * FROM diagnostic_sessions ORDER BY startedAt DESC LIMIT :limit")
    fun observeSessions(limit: Int = 20): Flow<List<DiagnosticSessionEntity>>

    @Insert
    suspend fun insertCodes(codes: List<DiagnosticCodeEntity>)

    @Query("SELECT * FROM diagnostic_codes WHERE vehicleId = :vehicleId ORDER BY lastSeenAt DESC")
    fun observeCodes(vehicleId: String): Flow<List<DiagnosticCodeEntity>>

    @Query("UPDATE diagnostic_codes SET status = 'CLEARED', clearedAt = :now WHERE vehicleId = :vehicleId AND status IN ('STORED','PENDING')")
    suspend fun markActiveCleared(vehicleId: String, now: Long)
}

@Dao
interface TripDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTrip(trip: TripEntity)

    @Query("SELECT * FROM trips WHERE id = :id")
    suspend fun getTrip(id: String): TripEntity?

    @Query("SELECT * FROM trips ORDER BY startedAt DESC")
    fun observeTrips(): Flow<List<TripEntity>>

    @Query("DELETE FROM trips WHERE id = :id")
    suspend fun deleteTrip(id: String)

    @Insert
    suspend fun insertEvents(events: List<TripEventEntity>)

    @Insert
    suspend fun insertCurveRecords(records: List<TripCurveRecordEntity>)

    @Query("SELECT * FROM trip_events WHERE tripId = :tripId ORDER BY timestampMillis ASC")
    fun observeEvents(tripId: String): Flow<List<TripEventEntity>>

    @Query("SELECT * FROM trip_events WHERE tripId = :tripId ORDER BY timestampMillis ASC")
    suspend fun getEvents(tripId: String): List<TripEventEntity>

    @Query("SELECT * FROM trip_curve_records WHERE tripId = :tripId ORDER BY timestampMillis ASC")
    fun observeCurveRecords(tripId: String): Flow<List<TripCurveRecordEntity>>

    @Query("SELECT * FROM trip_curve_records WHERE tripId = :tripId ORDER BY timestampMillis ASC")
    suspend fun getCurveRecords(tripId: String): List<TripCurveRecordEntity>

    @Query("DELETE FROM trip_events WHERE tripId = :tripId")
    suspend fun deleteEvents(tripId: String)

    @Query("DELETE FROM trip_curve_records WHERE tripId = :tripId")
    suspend fun deleteCurveRecords(tripId: String)

    @Query("SELECT * FROM trips ORDER BY startedAt DESC")
    suspend fun getTrips(): List<TripEntity>

    @Query("UPDATE trips SET excludedFromLearning = :excluded WHERE id = :tripId")
    suspend fun updateExcludedFromLearning(tripId: String, excluded: Boolean)

    @Query("UPDATE trips SET notes = :notes WHERE id = :tripId")
    suspend fun updateNotes(tripId: String, notes: String?)
}

@Dao
interface RouteDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRoute(route: RouteEntity)

    @Query("SELECT * FROM routes WHERE id = :id")
    suspend fun getRoute(id: String): RouteEntity?

    @Query("SELECT * FROM routes ORDER BY createdAt DESC")
    fun observeRoutes(): Flow<List<RouteEntity>>

    @Query("SELECT * FROM routes ORDER BY createdAt DESC")
    suspend fun getRoutes(): List<RouteEntity>

    @Query("DELETE FROM routes WHERE id = :id")
    suspend fun deleteRoute(id: String)

    @Insert
    suspend fun insertRoadSegments(segments: List<RoadSegmentEntity>)

    @Query("DELETE FROM road_segments WHERE routeId = :routeId")
    suspend fun deleteRoadSegments(routeId: String)

    @Query("SELECT * FROM road_segments WHERE routeId = :routeId ORDER BY startMeters ASC")
    suspend fun getRoadSegments(routeId: String): List<RoadSegmentEntity>

    @Insert
    suspend fun insertCurves(curves: List<CurveEntity>)

    @Query("DELETE FROM curve_segments WHERE routeId = :routeId")
    suspend fun deleteCurves(routeId: String)

    @Query("SELECT * FROM curve_segments WHERE routeId = :routeId ORDER BY startOffsetMeters ASC")
    suspend fun getCurves(routeId: String): List<CurveEntity>

    @Insert
    suspend fun insertHazards(hazards: List<HazardEntity>)

    @Query("DELETE FROM hazards WHERE routeId = :routeId")
    suspend fun deleteHazards(routeId: String)

    @Query("SELECT * FROM hazards WHERE routeId = :routeId ORDER BY startOffsetMeters ASC")
    suspend fun getHazards(routeId: String): List<HazardEntity>
}

@Dao
interface OfflineDao {
    @Query("SELECT * FROM offline_regions ORDER BY name ASC")
    fun observeRegions(): Flow<List<OfflineRegionEntity>>

    @Query("SELECT * FROM offline_regions ORDER BY name ASC")
    suspend fun getRegions(): List<OfflineRegionEntity>

    @Query("SELECT * FROM offline_regions WHERE regionId = :regionId")
    suspend fun getRegion(regionId: String): OfflineRegionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRegion(region: OfflineRegionEntity)

    @Query("DELETE FROM offline_regions WHERE regionId = :regionId")
    suspend fun deleteRegion(regionId: String)

    @Insert
    suspend fun insertTask(task: OfflineDownloadTaskEntity): Long

    @Update
    suspend fun updateTask(task: OfflineDownloadTaskEntity)

    @Query("SELECT * FROM offline_download_tasks WHERE regionId = :regionId ORDER BY id ASC")
    fun observeTasks(regionId: String): Flow<List<OfflineDownloadTaskEntity>>

    @Query("SELECT * FROM offline_download_tasks WHERE regionId = :regionId ORDER BY id ASC")
    suspend fun getTasks(regionId: String): List<OfflineDownloadTaskEntity>

    @Query("DELETE FROM offline_download_tasks WHERE regionId = :regionId")
    suspend fun deleteTasks(regionId: String)

    @Query("UPDATE offline_download_tasks SET status = :status WHERE regionId = :regionId AND status IN ('QUEUED','RUNNING','PAUSED')")
    suspend fun setActiveTaskStatus(regionId: String, status: String)
}

@Dao
interface ProfileDao {
    @Query("SELECT * FROM driving_profiles ORDER BY isBuiltIn DESC, name ASC")
    fun observeAll(): Flow<List<DrivingProfileEntity>>

    @Query("SELECT * FROM driving_profiles WHERE profileId = :profileId")
    suspend fun getById(profileId: String): DrivingProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: DrivingProfileEntity)

    @Query("DELETE FROM driving_profiles WHERE profileId = :profileId AND isBuiltIn = 0")
    suspend fun deleteCustom(profileId: String)
}

@Dao
interface GearDao {
    @Insert
    suspend fun insertRecommendation(recommendation: GearRecommendationEntity)

    @Query("SELECT * FROM gear_recommendations ORDER BY timestampMillis DESC LIMIT :limit")
    fun observeRecent(limit: Int = 50): Flow<List<GearRecommendationEntity>>

    @Query("SELECT * FROM gear_recommendations WHERE tripId = :tripId ORDER BY timestampMillis ASC")
    suspend fun getForTrip(tripId: String): List<GearRecommendationEntity>

    @Insert
    suspend fun insertShiftEvent(event: GearShiftEventEntity)

    @Query("SELECT * FROM gear_shift_events WHERE tripId = :tripId ORDER BY timestampMillis ASC")
    suspend fun getShiftEventsForTrip(tripId: String): List<GearShiftEventEntity>
}

@Dao
interface TripProfileDao {
    @Insert
    suspend fun insert(segment: TripProfileSegmentEntity): Long

    @Query("UPDATE trip_profile_segments SET endedAtMillis = :endedAt WHERE tripId = :tripId AND endedAtMillis IS NULL")
    suspend fun closeOpenSegments(tripId: String, endedAt: Long)

    @Query("SELECT * FROM trip_profile_segments WHERE tripId = :tripId ORDER BY startedAtMillis ASC")
    suspend fun getForTrip(tripId: String): List<TripProfileSegmentEntity>
}

@Dao
interface VoiceDao {
    @Insert
    suspend fun insert(announcement: VoiceAnnouncementEntity): Long

    @Query("UPDATE voice_announcements SET status = :status, deliveredAtMillis = :deliveredAt WHERE id = :id")
    suspend fun updateDelivery(id: Long, status: String, deliveredAt: Long?)

    @Query("SELECT * FROM voice_announcements ORDER BY createdAtMillis DESC LIMIT :limit")
    fun observeRecent(limit: Int = 50): Flow<List<VoiceAnnouncementEntity>>

    @Query("SELECT * FROM voice_announcements WHERE tripId = :tripId ORDER BY createdAtMillis ASC")
    suspend fun getForTrip(tripId: String): List<VoiceAnnouncementEntity>

    @Query("DELETE FROM voice_announcements WHERE createdAtMillis < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long)
}

@Dao
interface HealthDao {
    @Insert
    suspend fun insertAlert(alert: VehicleHealthAlertEntity): Long

    @Query("SELECT * FROM vehicle_health_alerts WHERE vehicleId = :vehicleId ORDER BY timestampMillis DESC LIMIT :limit")
    fun observeAlerts(vehicleId: String, limit: Int = 50): Flow<List<VehicleHealthAlertEntity>>

    @Query("SELECT * FROM vehicle_health_alerts WHERE vehicleId = :vehicleId ORDER BY timestampMillis DESC LIMIT :limit")
    suspend fun getRecentAlerts(vehicleId: String, limit: Int = 50): List<VehicleHealthAlertEntity>

    @Query("UPDATE vehicle_health_alerts SET acknowledgedAt = :now WHERE id = :id")
    suspend fun acknowledgeAlert(id: Long, now: Long)

    @Insert
    suspend fun insertMaintenanceNote(note: MaintenanceNoteEntity): Long

    @Query("SELECT * FROM maintenance_notes WHERE vehicleId = :vehicleId ORDER BY timestampMillis DESC")
    fun observeMaintenanceNotes(vehicleId: String): Flow<List<MaintenanceNoteEntity>>

    @Insert
    suspend fun insertConnectionEvent(event: ObdConnectionEventEntity)

    @Query("SELECT * FROM obd_connection_events ORDER BY timestampMillis DESC LIMIT :limit")
    fun observeConnectionEvents(limit: Int = 30): Flow<List<ObdConnectionEventEntity>>
}

@Dao
interface IntelligenceDao {
    // ---- Personalised driving learning (aggregates + per-trip contributions for exclusion/rebuild)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLearning(learning: DriverLearningEntity)

    @Query("SELECT * FROM driver_learning ORDER BY updatedAtMillis DESC")
    fun observeLearning(): Flow<List<DriverLearningEntity>>

    @Query("SELECT * FROM driver_learning ORDER BY updatedAtMillis DESC")
    suspend fun getLearning(): List<DriverLearningEntity>

    @Query("DELETE FROM driver_learning WHERE vehicleId = :vehicleId")
    suspend fun deleteLearningForVehicle(vehicleId: String)

    @Query("DELETE FROM driver_learning WHERE profileId = :profileId")
    suspend fun deleteLearningForProfile(profileId: String)

    @Query("DELETE FROM driver_learning")
    suspend fun deleteAllLearning()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertContribution(contribution: TripLearningContributionEntity)

    @Query("SELECT * FROM trip_learning_contributions ORDER BY createdAtMillis ASC")
    suspend fun getContributions(): List<TripLearningContributionEntity>

    @Query("SELECT * FROM trip_learning_contributions WHERE tripId = :tripId")
    suspend fun getContribution(tripId: String): TripLearningContributionEntity?

    @Query("DELETE FROM trip_learning_contributions WHERE tripId = :tripId")
    suspend fun deleteContribution(tripId: String)

    @Query("DELETE FROM trip_learning_contributions WHERE vehicleId = :vehicleId")
    suspend fun deleteContributionsForVehicle(vehicleId: String)

    @Query("DELETE FROM trip_learning_contributions WHERE profileId = :profileId")
    suspend fun deleteContributionsForProfile(profileId: String)

    @Query("DELETE FROM trip_learning_contributions")
    suspend fun deleteAllContributions()

    // ---- Vehicle learning & calibration
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCalibration(calibration: VehicleCalibrationEntity)

    @Query("SELECT * FROM vehicle_calibrations WHERE vehicleId = :vehicleId")
    suspend fun getCalibration(vehicleId: String): VehicleCalibrationEntity?

    @Query("SELECT * FROM vehicle_calibrations")
    suspend fun getCalibrations(): List<VehicleCalibrationEntity>

    @Query("SELECT * FROM vehicle_calibrations ORDER BY updatedAtMillis DESC")
    fun observeCalibrations(): Flow<List<VehicleCalibrationEntity>>

    @Query("DELETE FROM vehicle_calibrations WHERE vehicleId = :vehicleId")
    suspend fun deleteCalibration(vehicleId: String)

    @Query("DELETE FROM vehicle_calibrations")
    suspend fun deleteAllCalibrations()

    // ---- Weather cache
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWeather(cache: WeatherCacheEntity)

    @Query("SELECT * FROM weather_cache WHERE id = :id")
    suspend fun getWeather(id: String): WeatherCacheEntity?

    @Query("SELECT * FROM weather_cache ORDER BY fetchedAtMillis DESC")
    suspend fun getWeatherAll(): List<WeatherCacheEntity>

    @Query("DELETE FROM weather_cache WHERE id = :id")
    suspend fun deleteWeather(id: String)

    @Query("DELETE FROM weather_cache WHERE fetchedAtMillis < :cutoff")
    suspend fun deleteWeatherOlderThan(cutoff: Long)

    // ---- Road intelligence memory
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMemoryFeature(feature: RoadMemoryFeatureEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMemoryFeatures(features: List<RoadMemoryFeatureEntity>)

    @Query("SELECT * FROM road_memory_features ORDER BY lastSeenAtMillis DESC")
    suspend fun getMemoryFeatures(): List<RoadMemoryFeatureEntity>

    @Query("SELECT * FROM road_memory_features ORDER BY lastSeenAtMillis DESC")
    fun observeMemoryFeatures(): Flow<List<RoadMemoryFeatureEntity>>

    @Query("DELETE FROM road_memory_features WHERE id = :id")
    suspend fun deleteMemoryFeature(id: String)

    @Query("DELETE FROM road_memory_features")
    suspend fun clearMemoryFeatures()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMemorySegments(segments: List<RoadMemorySegmentEntity>)

    @Query("SELECT * FROM road_memory_segments ORDER BY lastVisitedAtMillis DESC")
    suspend fun getMemorySegments(): List<RoadMemorySegmentEntity>

    @Query("SELECT * FROM road_memory_segments ORDER BY lastVisitedAtMillis DESC")
    fun observeMemorySegments(): Flow<List<RoadMemorySegmentEntity>>

    @Query("DELETE FROM road_memory_segments")
    suspend fun clearMemorySegments()

    // ---- 3D trip replays
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReplay(replay: TripReplayEntity)

    @Insert
    suspend fun insertReplayFrames(frames: List<TripReplayFrameEntity>)

    @Query("SELECT * FROM trip_replays WHERE tripId = :tripId")
    suspend fun getReplay(tripId: String): TripReplayEntity?

    @Query("SELECT * FROM trip_replays ORDER BY startedAtMillis DESC")
    fun observeReplays(): Flow<List<TripReplayEntity>>

    @Query("SELECT * FROM trip_replays ORDER BY startedAtMillis DESC")
    suspend fun getReplays(): List<TripReplayEntity>

    @Query("SELECT * FROM trip_replay_frames WHERE tripId = :tripId ORDER BY frameIndex ASC")
    suspend fun getReplayFrames(tripId: String): List<TripReplayFrameEntity>

    @Query("DELETE FROM trip_replay_frames WHERE tripId = :tripId")
    suspend fun deleteReplayFrames(tripId: String)

    @Query("DELETE FROM trip_replays WHERE tripId = :tripId")
    suspend fun deleteReplay(tripId: String)

    // ---- Predictive risks
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRisks(risks: List<PredictiveRiskEntity>)

    @Query("SELECT * FROM predictive_risks WHERE vehicleId = :vehicleId ORDER BY detectedAtMillis DESC")
    fun observeRisks(vehicleId: String): Flow<List<PredictiveRiskEntity>>

    @Query("SELECT * FROM predictive_risks WHERE vehicleId = :vehicleId ORDER BY detectedAtMillis DESC")
    suspend fun getRisks(vehicleId: String): List<PredictiveRiskEntity>

    @Query("UPDATE predictive_risks SET acknowledgedAtMillis = :now WHERE id = :id")
    suspend fun acknowledgeRisk(id: String, now: Long)

    @Query("DELETE FROM predictive_risks WHERE vehicleId = :vehicleId")
    suspend fun deleteRisksForVehicle(vehicleId: String)

    @Query("DELETE FROM predictive_risks WHERE vehicleId = :vehicleId AND id NOT IN (:keepIds)")
    suspend fun deleteRisksNotIn(vehicleId: String, keepIds: List<String>)
}

@Database(
    entities = [
        VehicleEntity::class, VehicleProfileEntity::class, ObdAdapterEntity::class, TelemetrySampleEntity::class,
        DiagnosticCodeEntity::class, DiagnosticSessionEntity::class, TripEntity::class, TripEventEntity::class,
        TripCurveRecordEntity::class, RouteEntity::class, RoadSegmentEntity::class, CurveEntity::class, HazardEntity::class,
        OfflineRegionEntity::class, OfflineDownloadTaskEntity::class, DrivingProfileEntity::class,
        GearRecommendationEntity::class, GearShiftEventEntity::class, TripProfileSegmentEntity::class,
        VoiceAnnouncementEntity::class, VehicleHealthAlertEntity::class, MaintenanceNoteEntity::class, ObdConnectionEventEntity::class,
        DriverLearningEntity::class, TripLearningContributionEntity::class, VehicleCalibrationEntity::class, WeatherCacheEntity::class,
        RoadMemoryFeatureEntity::class, RoadMemorySegmentEntity::class, TripReplayEntity::class, TripReplayFrameEntity::class,
        PredictiveRiskEntity::class,
    ],
    version = 5,
    exportSchema = false,
)
abstract class RoadCopilotDatabase : RoomDatabase() {
    abstract fun vehicleDao(): VehicleDao
    abstract fun vehicleProfileDao(): VehicleProfileDao
    abstract fun obdAdapterDao(): ObdAdapterDao
    abstract fun telemetryDao(): TelemetryDao
    abstract fun diagnosticDao(): DiagnosticDao
    abstract fun tripDao(): TripDao
    abstract fun routeDao(): RouteDao
    abstract fun offlineDao(): OfflineDao
    abstract fun profileDao(): ProfileDao
    abstract fun gearDao(): GearDao
    abstract fun tripProfileDao(): TripProfileDao
    abstract fun voiceDao(): VoiceDao
    abstract fun healthDao(): HealthDao
    abstract fun intelligenceDao(): IntelligenceDao

    companion object {
        const val DATABASE_NAME = "road_copilot.db"

        /** Adds the free-text trip notes column introduced in schema 2. */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE trips ADD COLUMN notes TEXT")
            }
        }

        /**
         * Schema 3 introduces driving profiles, gear advisor history, profile segments, offline
         * download tasks and the extended trip/telemetry columns requested by the extended scope.
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `offline_download_tasks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `regionId` TEXT NOT NULL, `downloadType` TEXT NOT NULL, `progress` INTEGER NOT NULL, `status` TEXT NOT NULL, `retryCount` INTEGER NOT NULL, `startedAt` INTEGER, `completedAt` INTEGER, `errorMessage` TEXT)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_offline_download_tasks_regionId` ON `offline_download_tasks` (`regionId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_offline_download_tasks_status` ON `offline_download_tasks` (`status`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `driving_profiles` (`profileId` TEXT NOT NULL, `name` TEXT NOT NULL, `description` TEXT NOT NULL, `profileType` TEXT NOT NULL, `configurationJson` TEXT NOT NULL, `isBuiltIn` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`profileId`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `gear_recommendations` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `recommendationId` TEXT NOT NULL, `tripId` TEXT, `timestampMillis` INTEGER NOT NULL, `currentGear` INTEGER, `suggestedGear` INTEGER, `currentRpm` REAL, `predictedRpm` REAL, `currentSpeedKmh` REAL, `engineLoadPercent` REAL, `type` TEXT NOT NULL, `confidence` REAL NOT NULL, `reasonKey` TEXT NOT NULL, `reasonPt` TEXT NOT NULL, `reasonEn` TEXT NOT NULL, `profileId` TEXT NOT NULL, `associatedCurveId` TEXT, `voiceDelivered` INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_gear_recommendations_timestampMillis` ON `gear_recommendations` (`timestampMillis`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_gear_recommendations_tripId` ON `gear_recommendations` (`tripId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `gear_shift_events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `timestampMillis` INTEGER NOT NULL, `tripId` TEXT, `previousGear` INTEGER NOT NULL, `newGear` INTEGER NOT NULL, `previousRpm` REAL, `newRpm` REAL, `vehicleSpeedKmh` REAL, `profileId` TEXT NOT NULL, `recommendationId` TEXT)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_gear_shift_events_timestampMillis` ON `gear_shift_events` (`timestampMillis`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_gear_shift_events_tripId` ON `gear_shift_events` (`tripId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `trip_profile_segments` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `tripId` TEXT NOT NULL, `profileId` TEXT NOT NULL, `profileType` TEXT, `startedAtMillis` INTEGER NOT NULL, `endedAtMillis` INTEGER)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_trip_profile_segments_tripId_startedAtMillis` ON `trip_profile_segments` (`tripId`, `startedAtMillis`)")
                db.execSQL("ALTER TABLE trips ADD COLUMN averageRpm REAL")
                db.execSQL("ALTER TABLE trips ADD COLUMN highRpmDurationMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE trips ADD COLUMN gearChanges INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE trips ADD COLUMN recommendedGearChanges INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE trips ADD COLUMN activeProfileId TEXT")
                db.execSQL("ALTER TABLE trips ADD COLUMN curvesJson TEXT")
                db.execSQL("ALTER TABLE trips ADD COLUMN speedDistributionJson TEXT")
                db.execSQL("ALTER TABLE trips ADD COLUMN profileSegmentsJson TEXT")
                db.execSQL("ALTER TABLE telemetry_samples ADD COLUMN profileId TEXT")
                db.execSQL("ALTER TABLE trip_events ADD COLUMN profileId TEXT NOT NULL DEFAULT ''")
            }
        }

        /**
         * Schema 4 adds the advanced intelligence layer storage: personalised learning aggregates and
         * per-trip contributions, vehicle calibration, weather cache, road memory, 3D replay frames and
         * predictive risks, plus the per-trip "excluded from learning" flag.
         */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE trips ADD COLUMN excludedFromLearning INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TABLE IF NOT EXISTS `driver_learning` (`vehicleId` TEXT NOT NULL, `profileId` TEXT NOT NULL, `tripsCount` INTEGER NOT NULL, `sampleCount` INTEGER NOT NULL, `dataJson` TEXT NOT NULL, `updatedAtMillis` INTEGER NOT NULL, PRIMARY KEY(`vehicleId`, `profileId`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_driver_learning_profileId` ON `driver_learning` (`profileId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `trip_learning_contributions` (`tripId` TEXT NOT NULL, `vehicleId` TEXT NOT NULL, `profileId` TEXT NOT NULL, `contributionJson` TEXT NOT NULL, `createdAtMillis` INTEGER NOT NULL, PRIMARY KEY(`tripId`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_trip_learning_contributions_vehicleId_profileId` ON `trip_learning_contributions` (`vehicleId`, `profileId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_trip_learning_contributions_profileId` ON `trip_learning_contributions` (`profileId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `vehicle_calibrations` (`vehicleId` TEXT NOT NULL, `dataJson` TEXT NOT NULL, `updatedAtMillis` INTEGER NOT NULL, PRIMARY KEY(`vehicleId`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `weather_cache` (`id` TEXT NOT NULL, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `fetchedAtMillis` INTEGER NOT NULL, `observedAtMillis` INTEGER, `source` TEXT NOT NULL, `bundleJson` TEXT NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `road_memory_features` (`id` TEXT NOT NULL, `segmentKey` TEXT NOT NULL, `kind` TEXT NOT NULL, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `radiusMeters` REAL NOT NULL, `roadName` TEXT, `textPt` TEXT NOT NULL, `textEn` TEXT NOT NULL, `conditionsJson` TEXT NOT NULL, `firstSeenAtMillis` INTEGER NOT NULL, `lastSeenAtMillis` INTEGER NOT NULL, `observationCount` INTEGER NOT NULL, `dayKeysJson` TEXT NOT NULL, `source` TEXT NOT NULL, `confidence` REAL NOT NULL, `dismissed` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_road_memory_features_segmentKey` ON `road_memory_features` (`segmentKey`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_road_memory_features_kind` ON `road_memory_features` (`kind`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `road_memory_segments` (`segmentKey` TEXT NOT NULL, `centerLat` REAL NOT NULL, `centerLon` REAL NOT NULL, `roadName` TEXT, `visitCount` INTEGER NOT NULL, `firstVisitedAtMillis` INTEGER NOT NULL, `lastVisitedAtMillis` INTEGER NOT NULL, `distanceMeters` REAL NOT NULL, `curveCount` INTEGER NOT NULL, `hazardCount` INTEGER NOT NULL, `conditionsJson` TEXT NOT NULL, PRIMARY KEY(`segmentKey`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `trip_replays` (`tripId` TEXT NOT NULL, `routeId` TEXT, `vehicleId` TEXT NOT NULL, `profileId` TEXT NOT NULL, `startedAtMillis` INTEGER NOT NULL, `endedAtMillis` INTEGER NOT NULL, `distanceMeters` REAL NOT NULL, `originLatitude` REAL NOT NULL, `originLongitude` REAL NOT NULL, `hasElevation` INTEGER NOT NULL, `elevationSource` TEXT NOT NULL, `sampleIntervalMs` INTEGER NOT NULL, `markersJson` TEXT NOT NULL, `version` INTEGER NOT NULL, `createdAtMillis` INTEGER NOT NULL, PRIMARY KEY(`tripId`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_trip_replays_routeId` ON `trip_replays` (`routeId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_trip_replays_startedAtMillis` ON `trip_replays` (`startedAtMillis`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `trip_replay_frames` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `tripId` TEXT NOT NULL, `frameIndex` INTEGER NOT NULL, `timestampMillis` INTEGER NOT NULL, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `elevationMeters` REAL, `speedKmh` REAL, `headingDegrees` REAL NOT NULL, `rpm` REAL, `gear` INTEGER, `throttlePercent` REAL, `engineLoadPercent` REAL, `lateralAccelMps2` REAL, `longitudinalAccelMps2` REAL, `fuelRateLph` REAL, `routeProgressMeters` REAL, `roadName` TEXT, `x` REAL NOT NULL, `y` REAL NOT NULL, `z` REAL NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_trip_replay_frames_tripId` ON `trip_replay_frames` (`tripId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_trip_replay_frames_tripId_frameIndex` ON `trip_replay_frames` (`tripId`, `frameIndex`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `predictive_risks` (`id` TEXT NOT NULL, `vehicleId` TEXT NOT NULL, `system` TEXT NOT NULL, `severity` TEXT NOT NULL, `titlePt` TEXT NOT NULL, `titleEn` TEXT NOT NULL, `descriptionPt` TEXT NOT NULL, `descriptionEn` TEXT NOT NULL, `evidencePtJson` TEXT NOT NULL, `evidenceEnJson` TEXT NOT NULL, `actionsPtJson` TEXT NOT NULL, `actionsEnJson` TEXT NOT NULL, `confidence` REAL NOT NULL, `horizonPt` TEXT NOT NULL, `horizonEn` TEXT NOT NULL, `detectedAtMillis` INTEGER NOT NULL, `parameterValuesJson` TEXT NOT NULL, `relatedDtcCodesJson` TEXT NOT NULL, `advisoryOnly` INTEGER NOT NULL, `acknowledgedAtMillis` INTEGER, PRIMARY KEY(`id`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_predictive_risks_vehicleId_detectedAtMillis` ON `predictive_risks` (`vehicleId`, `detectedAtMillis`)")
            }
        }

        /**
         * Schema 5 adds vehicle category/bicycle properties and consumption/energy fields used by
         * bicycle mode, the vehicle catalog and vehicle-aware gear/route recommendations.
         */
        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE vehicle_profiles ADD COLUMN vehicleType TEXT NOT NULL DEFAULT 'CAR'")
                db.execSQL("ALTER TABLE vehicle_profiles ADD COLUMN bikeType TEXT")
                db.execSQL("ALTER TABLE vehicle_profiles ADD COLUMN chainringsJson TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE vehicle_profiles ADD COLUMN cassetteJson TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE vehicle_profiles ADD COLUMN curbWeightKg REAL")
                db.execSQL("ALTER TABLE vehicle_profiles ADD COLUMN maxLoadKg REAL")
                db.execSQL("ALTER TABLE vehicle_profiles ADD COLUMN typicalConsumptionL100 REAL")
                db.execSQL("ALTER TABLE vehicle_profiles ADD COLUMN batteryCapacityWh REAL")
                db.execSQL("ALTER TABLE vehicle_profiles ADD COLUMN typicalWhPerKm REAL")
            }
        }

        val MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)

        fun create(context: android.content.Context): RoadCopilotDatabase =
            androidx.room.Room.databaseBuilder(context.applicationContext, RoadCopilotDatabase::class.java, DATABASE_NAME)
                .addMigrations(*MIGRATIONS)
                .fallbackToDestructiveMigrationOnDowngrade()
                .build()
    }
}
