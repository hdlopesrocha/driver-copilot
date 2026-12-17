package com.roadcopilot.telemetry

import com.roadcopilot.database.RoadCopilotDatabase
import com.roadcopilot.database.TelemetrySampleEntity
import com.roadcopilot.obd.ObdGateway
import com.roadcopilot.vehicle.AdapterInfo
import com.roadcopilot.vehicle.FuelEconomyCalculator
import com.roadcopilot.vehicle.FuelType
import com.roadcopilot.vehicle.ObdConnectionStatus
import com.roadcopilot.vehicle.ParameterId
import com.roadcopilot.vehicle.ParameterUnit
import com.roadcopilot.vehicle.SpeedReading
import com.roadcopilot.vehicle.SpeedSource
import com.roadcopilot.vehicle.SpeedSourceManager
import com.roadcopilot.vehicle.SpeedSourcePreference
import com.roadcopilot.vehicle.SpeedState
import com.roadcopilot.vehicle.TelemetrySample
import com.roadcopilot.vehicle.TelemetrySource
import com.roadcopilot.vehicle.TelemetryStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Central telemetry state: merges OBD/simulation samples and GPS speed, marks stale or disconnected
 * data, computes clearly-labelled estimates (consumption, range, accelerations) and batches real
 * measurements to the Room database. Real and simulated sources are never mixed silently.
 */
class TelemetryRepository(
    val gateway: ObdGateway,
    private val db: RoadCopilotDatabase,
    private val scope: CoroutineScope,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val _samples = MutableStateFlow<Map<ParameterId, TelemetrySample>>(emptyMap())
    val samples: StateFlow<Map<ParameterId, TelemetrySample>> = _samples.asStateFlow()
    val connectionStatus: StateFlow<ObdConnectionStatus> get() = gateway.connectionStatus
    val adapterInfo: StateFlow<AdapterInfo?> get() = gateway.adapterInfo
    val supportedParameters: StateFlow<Set<ParameterId>> get() = gateway.supportedParameters
    val isSimulated: Boolean get() = gateway.isMock

    private var speedManager = SpeedSourceManager(SpeedSourcePreference.PREFER_OBD, staleAfterMs = 3_000)
    private var currentSpeedPreference = SpeedSourcePreference.PREFER_OBD
    private val _speedState = MutableStateFlow(SpeedState(null, SpeedSource.NONE, null, null, null, false, null, 0L))
    val speedState: StateFlow<SpeedState> = _speedState.asStateFlow()

    private var fuelCalculator = FuelEconomyCalculator(FuelType.PETROL)
    private val fuelAccumulator = FuelEconomyCalculator.TripAccumulator()
    private var tankCapacityLiters: Double? = null
    private val _fuelLitresTrip = MutableStateFlow<Double?>(null)
    val tripFuelLiters: StateFlow<Double?> = _fuelLitresTrip.asStateFlow()
    private val _averageConsumptionL100 = MutableStateFlow<Double?>(null)
    val averageConsumptionL100: StateFlow<Double?> = _averageConsumptionL100.asStateFlow()

    private var lastActiveSpeedKmh: Double? = null
    private var lastSpeedTimestamp: Long? = null
    private var longitudinalAccel: Double? = null
    private var smoothedLongitudinal: Double? = null
    private var yawRateRadPerSec: Double? = null
    private var lastDerivedAt = 0L

    private var started = false
    private var vehicleIdProvider: () -> String = { "default" }
    private var tripIdProvider: () -> String? = { null }
    private var profileIdProvider: () -> String? = { null }

    private val persistenceQueue = ArrayList<TelemetrySampleEntity>()
    private val lastPersistedAt = HashMap<ParameterId, Long>()
    private val queueLock = Any()
    private val jobs = ArrayList<Job>()

    fun start(vehicleIdProvider: () -> String, tripIdProvider: () -> String?, profileIdProvider: () -> String?) {
        if (started) return
        started = true
        this.vehicleIdProvider = vehicleIdProvider
        this.tripIdProvider = tripIdProvider
        this.profileIdProvider = profileIdProvider
        jobs += scope.launch(Dispatchers.Default) { collectGatewaySamples() }
        jobs += scope.launch(Dispatchers.Default) { collectConnectionStatus() }
        jobs += scope.launch(Dispatchers.Default) { stalenessAndDerivedLoop() }
        jobs += scope.launch(Dispatchers.IO) { persistenceLoop() }
    }

    fun stop() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        started = false
    }

    private suspend fun collectGatewaySamples() {
        gateway.latestSamples.collect { incoming ->
            val now = clock()
            if (incoming.isEmpty()) return@collect
            val updated = HashMap(_samples.value)
            for ((parameter, sample) in incoming) {
                val existing = updated[parameter]
                if (existing == null || existing.timestampMillis <= sample.timestampMillis) {
                    updated[parameter] = sample
                    if (parameter == ParameterId.VEHICLE_SPEED && sample.value != null) {
                        speedManager.onObd(SpeedReading(sample.value, sample.timestampMillis))
                        _speedState.value = speedManager.state
                    }
                    enqueueForPersistence(sample, now)
                }
            }
            _samples.value = updated
            recomputeDerived(now)
        }
    }

    private suspend fun collectConnectionStatus() {
        gateway.connectionStatus.collect { status ->
            if (status !is ObdConnectionStatus.Connected) {
                val now = clock()
                speedManager.onObdDisconnected(now)
                _speedState.value = speedManager.state
                // Keep last values visible but explicitly marked DISCONNECTED.
                _samples.value = _samples.value.mapValues { (_, s) ->
                    if (s.source == TelemetrySource.OBD_II || s.source == TelemetrySource.SIMULATION) {
                        s.copy(status = TelemetryStatus.DISCONNECTED)
                    } else s
                }
            }
        }
    }

    private suspend fun stalenessAndDerivedLoop() {
        while (scope.isActive) {
            delay(500)
            val now = clock()
            tickStaleness(now)
            speedManager.tick(now)
            _speedState.value = speedManager.state
            updateSpeedDerived(now)
        }
    }

    private fun tickStaleness(now: Long) {
        val current = _samples.value
        var changed = false
        val updated = HashMap<ParameterId, TelemetrySample>()
        for ((parameter, sample) in current) {
            if (sample.status == TelemetryStatus.AVAILABLE && (sample.source == TelemetrySource.OBD_II || sample.source == TelemetrySource.SIMULATION)) {
                val interval = (sample.refreshIntervalMs ?: 2_000L).coerceAtLeast(500L)
                if (now - sample.timestampMillis > interval * 3) {
                    updated[parameter] = sample.copy(status = TelemetryStatus.STALE)
                    changed = true
                    continue
                }
            }
            updated[parameter] = sample
        }
        if (changed) _samples.value = updated
    }

    private fun updateSpeedDerived(now: Long) {
        val active = speedManager.state.activeSpeedKmh
        val previous = lastActiveSpeedKmh
        val prevTs = lastSpeedTimestamp
        if (prevTs != null && now - prevTs >= 100L) {
            val dt = (now - prevTs) / 1000.0
            if (active != null && previous != null && dt in 0.05..2.0) {
                val raw = ((active - previous) / 3.6) / dt
                if (raw.isFinite() && abs(raw) <= 10.0) {
                    longitudinalAccel = raw
                    smoothedLongitudinal = smoothedLongitudinal?.let { it + 0.35 * (raw - it) } ?: raw
                }
            } else if (active == null) {
                smoothedLongitudinal = smoothedLongitudinal?.let { it * 0.6 }
                longitudinalAccel = smoothedLongitudinal
            }
            lastSpeedTimestamp = now
            lastActiveSpeedKmh = active
        } else if (prevTs == null) {
            lastSpeedTimestamp = now
            lastActiveSpeedKmh = active
        }
        recomputeDerived(now)
    }

    private fun recomputeDerived(now: Long) {
        val base = _samples.value
        val derived = HashMap(base)
        val sim = gateway.isMock
        fun derivedSample(parameter: ParameterId, value: Double?, estimated: Boolean = true, status: TelemetryStatus = if (value != null) TelemetryStatus.AVAILABLE else TelemetryStatus.UNSUPPORTED): TelemetrySample =
            TelemetrySample(
                parameter = parameter, value = value, unit = parameter.unit,
                source = if (sim) TelemetrySource.SIMULATION else TelemetrySource.ESTIMATED,
                timestampMillis = now, status = status, estimated = estimated, confidence = if (estimated) 0.6 else null,
                refreshIntervalMs = 500L,
            )

        // Instantaneous consumption: prefer real fuel-rate PID, otherwise MAF estimation when supported by the fuel type.
        val speed = speedManager.state.activeSpeedKmh
        val fuelRateLph = when {
            base[ParameterId.ENGINE_FUEL_RATE]?.status == TelemetryStatus.AVAILABLE -> base[ParameterId.ENGINE_FUEL_RATE]?.value
            base[ParameterId.MAF]?.status == TelemetryStatus.AVAILABLE -> base[ParameterId.MAF]?.value?.let { fuelCalculator.fuelRateLphFromMaf(it) }
            else -> null
        }
        val instant = fuelCalculator.consumptionL100(fuelRateLph, speed)
        // Update trip accumulator roughly once per second using the latest values.
        if (now - lastDerivedAt >= 900L) {
            val dt = if (lastDerivedAt == 0L) 0.0 else (now - lastDerivedAt) / 1000.0
            if (dt > 0.05 && fuelRateLph != null && speed != null && speed >= 0.0) {
                fuelAccumulator.add(fuelRateLph, speed, dt)
                _averageConsumptionL100.value = fuelAccumulator.averageL100()
                _fuelLitresTrip.value = fuelAccumulator.fuelLiters()
            }
            lastDerivedAt = now
        }
        if (instant != null) derived[ParameterId.INSTANT_CONSUMPTION] = derivedSample(ParameterId.INSTANT_CONSUMPTION, instant) else derived.remove(ParameterId.INSTANT_CONSUMPTION)
        _averageConsumptionL100.value?.let { derived[ParameterId.AVERAGE_CONSUMPTION] = derivedSample(ParameterId.AVERAGE_CONSUMPTION, it) } ?: derived.remove(ParameterId.AVERAGE_CONSUMPTION)
        val fuelLevel = base[ParameterId.FUEL_LEVEL]?.takeIf { it.status == TelemetryStatus.AVAILABLE }?.value
        val range = fuelCalculator.rangeKm(fuelLevel, tankCapacityLiters, _averageConsumptionL100.value)
        if (range != null) derived[ParameterId.ESTIMATED_RANGE] = derivedSample(ParameterId.ESTIMATED_RANGE, range) else derived.remove(ParameterId.ESTIMATED_RANGE)

        // Accelerations: derived from speed derivative / gyroscope yaw rate; marked estimated.
        val longAccel = smoothedLongitudinal?.takeIf { speedManager.state.activeSpeedKmh != null }
        if (longAccel != null) derived[ParameterId.LONGITUDINAL_ACCELERATION] = derivedSample(ParameterId.LONGITUDINAL_ACCELERATION, longAccel)
        val v = speed?.div(3.6)
        val latAccel = if (v != null && yawRateRadPerSec != null) abs(v * yawRateRadPerSec!!) else null
        if (latAccel != null) derived[ParameterId.LATERAL_ACCELERATION] = derivedSample(ParameterId.LATERAL_ACCELERATION, latAccel)
        _samples.value = derived
    }

    fun onGpsSpeed(speedMps: Double?, timestampMillis: Long) {
        val kmh = speedMps?.takeIf { it.isFinite() && it >= 0.0 }?.times(3.6)
        speedManager.onGps(SpeedReading(kmh, timestampMillis))
        _speedState.value = speedManager.state
    }

    fun onGyroYawRate(radPerSec: Double, timestampMillis: Long) {
        if (radPerSec.isFinite() && abs(radPerSec) < 5.0) yawRateRadPerSec = radPerSec
    }

    fun updateSpeedPreference(preference: SpeedSourcePreference) {
        if (preference == currentSpeedPreference) return
        currentSpeedPreference = preference
        // Readings are not transferred to the new manager; the next GPS/OBD sample arrives within a second
        // and the state explicitly reports NO_SPEED_SOURCE / fallback in the meantime instead of guessing.
        speedManager = SpeedSourceManager(preference, staleAfterMs = 3_000)
        _speedState.value = speedManager.state
    }

    fun updateVehicleConfiguration(fuelType: FuelType, tankCapacityLiters: Double?) {
        fuelCalculator = FuelEconomyCalculator(fuelType)
        this.tankCapacityLiters = tankCapacityLiters
    }

    /** Call when a new trip starts so average consumption/fuel counters start from zero. */
    fun resetTripFuel() {
        fuelAccumulator.reset()
        _averageConsumptionL100.value = null
        _fuelLitresTrip.value = null
    }

    private fun enqueueForPersistence(sample: TelemetrySample, now: Long) {
        if (sample.value == null) return
        if (sample.estimated || sample.source == TelemetrySource.ESTIMATED) return
        // Throttle history to at most one stored row per parameter per second.
        val last = lastPersistedAt[sample.parameter]
        if (last != null && now - last < 1_000L) return
        lastPersistedAt[sample.parameter] = now
        val entity = TelemetrySampleEntity(
            vehicleId = vehicleIdProvider(), tripId = tripIdProvider(), parameterId = sample.parameter.name,
            value = sample.value, unit = sample.unit.name, source = sample.source.name, status = sample.status.name,
            estimated = false, confidence = sample.confidence, profileId = profileIdProvider(), timestampMillis = sample.timestampMillis,
        )
        synchronized(queueLock) {
            if (persistenceQueue.size < 2_000) persistenceQueue.add(entity)
        }
    }

    private suspend fun persistenceLoop() {
        while (scope.isActive) {
            delay(4_000)
            flushPersistence()
        }
    }

    suspend fun flushPersistence() {
        val batch = synchronized(queueLock) {
            if (persistenceQueue.isEmpty()) return
            val copy = persistenceQueue.toList()
            persistenceQueue.clear()
            copy
        }
        runCatching { db.telemetryDao().insertAll(batch) }
    }

    /** Applies the configured retention to stored high-frequency telemetry. */
    suspend fun cleanupRetention(retentionDays: Int) {
        val cutoff = clock() - retentionDays.coerceAtLeast(1) * 86_400_000L
        runCatching { db.telemetryDao().deleteOlderThan(cutoff) }
    }
}
