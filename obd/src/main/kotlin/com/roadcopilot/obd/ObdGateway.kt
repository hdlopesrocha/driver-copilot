package com.roadcopilot.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.os.Build
import com.roadcopilot.vehicle.AdapterInfo
import com.roadcopilot.vehicle.DtcKind
import com.roadcopilot.vehicle.DtcRecord
import com.roadcopilot.vehicle.Elm327Client
import com.roadcopilot.vehicle.Elm327Transport
import com.roadcopilot.vehicle.ElmParseResult
import com.roadcopilot.vehicle.Elm327Parser
import com.roadcopilot.vehicle.MonitorStatus
import com.roadcopilot.vehicle.ObdConnectionStatus
import com.roadcopilot.vehicle.ObdErrorKind
import com.roadcopilot.vehicle.ObdReadResult
import com.roadcopilot.vehicle.ParameterId
import com.roadcopilot.vehicle.ParameterUnit
import com.roadcopilot.vehicle.PidDefinition
import com.roadcopilot.vehicle.PidRegistry
import com.roadcopilot.vehicle.PollingScheduler
import com.roadcopilot.vehicle.TelemetrySample
import com.roadcopilot.vehicle.TelemetrySource
import com.roadcopilot.vehicle.TelemetryStatus
import com.roadcopilot.vehicle.VehicleConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class ObdTransportType { CLASSIC, BLE }

data class ObdDevice(val name: String, val address: String, val transport: ObdTransportType, val bonded: Boolean = true)

/** Common interface implemented by the real Bluetooth adapter gateway and the development mock. */
interface ObdGateway {
    val isMock: Boolean
    val connectionStatus: StateFlow<ObdConnectionStatus>
    val adapterInfo: StateFlow<AdapterInfo?>
    val supportedParameters: StateFlow<Set<ParameterId>>
    val latestSamples: StateFlow<Map<ParameterId, TelemetrySample>>

    /** For simulation gateways this is the simulated vehicle speed target in km/h. */
    var simulatedSpeedKmh: Double

    suspend fun connect(address: String, transport: ObdTransportType = ObdTransportType.CLASSIC, name: String? = null)
    suspend fun disconnect()
    suspend fun readDtcs(kind: DtcKind): Result<List<DtcRecord>>
    suspend fun clearDtcs(): Boolean
    suspend fun readMonitorStatus(): Result<MonitorStatus>
}

// ------------------------------------------------------------------ Bluetooth transports

/** Bluetooth Classic RFCOMM (SPP) transport for ELM327 adapters. */
class BluetoothSppTransport(private val address: String) : Elm327Transport {
    private var socket: BluetoothSocket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    @Volatile private var open = false
    override val isOpen: Boolean get() = open

    @SuppressLint("MissingPermission")
    override suspend fun open() = withContext(Dispatchers.IO) {
        try {
            val adapter = BluetoothAdapter.getDefaultAdapter() ?: throw IOException("Bluetooth não disponível neste dispositivo.")
            val device: BluetoothDevice = adapter.getRemoteDevice(address)
            val uuid = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
            val s = device.createRfcommSocketToServiceRecord(uuid)
            runCatching { adapter.cancelDiscovery() }
            s.connect()
            socket = s
            input = s.inputStream
            output = s.outputStream
            open = true
        } catch (e: SecurityException) {
            throw IOException("Permissão de Bluetooth em falta.", e)
        } catch (e: IOException) {
            runCatching { socket?.close() }
            throw IOException("Não foi possível ligar ao adaptador Bluetooth (${e.message ?: "erro"}).", e)
        }
    }

    override suspend fun write(data: ByteArray) = withContext(Dispatchers.IO) {
        val out = output ?: throw IOException("Ligação Bluetooth fechada.")
        try {
            out.write(data); out.flush()
        } catch (e: IOException) {
            open = false; throw e
        }
    }

    override suspend fun read(timeoutMs: Long): ByteArray? = withContext(Dispatchers.IO) {
        val inp = input ?: return@withContext null
        try {
            val available = inp.available()
            if (available > 0) {
                val buf = ByteArray(available)
                val read = inp.read(buf)
                return@withContext if (read > 0) buf.copyOf(read) else null
            }
            // Blocking fallback: wait briefly for the first byte. ELM327 answers within milliseconds.
            val first = inp.read()
            if (first < 0) return@withContext null
            val buf = ByteArray(1024)
            buf[0] = first.toByte()
            var count = 1
            Thread.sleep(25)
            while (inp.available() > 0 && count < buf.size) {
                val r = inp.read(buf, count, buf.size - count)
                if (r <= 0) break
                count += r
            }
            buf.copyOf(count)
        } catch (e: IOException) {
            open = false
            null
        }
    }

    override suspend fun close() = withContext(Dispatchers.IO) {
        open = false
        runCatching { output?.close() }; runCatching { input?.close() }; runCatching { socket?.close() }
        output = null; input = null; socket = null
    }
}

/**
 * Bluetooth Low Energy GATT transport for BLE ELM327 adapters. Discovers a writable characteristic
 * and a notify/indicate characteristic on the first available service (preferring known ELM327 /
 * Nordic UART UUIDs) and forwards notifications through a channel.
 */
class BluetoothLeTransport(private val context: Context, private val address: String) : Elm327Transport {
    private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    private val writeLock = Mutex()
    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var writeChar: BluetoothGattCharacteristic? = null
    @Volatile private var notifyChar: BluetoothGattCharacteristic? = null
    @Volatile private var open = false
    override val isOpen: Boolean get() = open

    private val knownWrite = listOf(
        UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb"),
        UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e"),
        UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb"),
    )
    private val knownNotify = listOf(
        UUID.fromString("0000ffe2-0000-1000-8000-00805f9b34fb"),
        UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e"),
        UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb"),
        UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb"),
    )

    @SuppressLint("MissingPermission")
    override suspend fun open() {
        try {
            val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: throw IOException("Bluetooth LE não disponível.")
            val adapter = manager.adapter ?: throw IOException("Bluetooth desligado.")
            val device = adapter.getRemoteDevice(address)
            val ready = withTimeoutOrNull(15_000L) { suspendCancellableCoroutine<Boolean> { cont -> connectGatt(device, cont) } } ?: false
            if (!ready || writeChar == null) {
                close()
                throw IOException("Não foi possível estabelecer a ligação GATT ao adaptador.")
            }
            open = true
        } catch (e: SecurityException) {
            throw IOException("Permissão de Bluetooth em falta.", e)
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectGatt(device: BluetoothDevice, cont: kotlinx.coroutines.CancellableContinuation<Boolean>) {
        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    g.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    open = false
                    if (cont.isActive) cont.resume(false)
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) { if (cont.isActive) cont.resume(false); return }
                val all = g.services.flatMap { it.characteristics }
                val w = all.firstOrNull { it.uuid in knownWrite && (it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0 }
                    ?: all.firstOrNull { (it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0 }
                val n = all.firstOrNull { it.uuid in knownNotify && (it.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0 }
                    ?: all.firstOrNull { (it.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0 && it.uuid != w?.uuid }
                writeChar = w
                notifyChar = n
                if (n != null) {
                    g.setCharacteristicNotification(n, true)
                    val descriptor = n.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"))
                    if (descriptor != null) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            g.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                        } else {
                            @Suppress("DEPRECATION")
                            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                            @Suppress("DEPRECATION")
                            g.writeDescriptor(descriptor)
                        }
                    }
                }
                if (cont.isActive) cont.resume(w != null)
            }

            override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {}

            @Deprecated("Deprecated in Java")
            override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
                @Suppress("DEPRECATION")
                (characteristic.value)?.let { incoming.trySend(it.copyOf()) }
            }

            override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
                incoming.trySend(value.copyOf())
            }
        }
        gatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE) else device.connectGatt(context, false, callback)
    }

    @SuppressLint("MissingPermission")
    override suspend fun write(data: ByteArray) = writeLock.withLock {
        val g = gatt ?: throw IOException("Ligação BLE fechada.")
        val ch = writeChar ?: throw IOException("Característica de escrita GATT não encontrada.")
        withContext(Dispatchers.IO) {
            // BLE writes are chunked to 20 bytes for broad adapter compatibility.
            var offset = 0
            while (offset < data.size) {
                val chunk = data.copyOfRange(offset, min(offset + 20, data.size))
                val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeCharacteristic(ch, chunk, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothGatt.GATT_SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    @Suppress("DEPRECATION")
                    ch.value = chunk
                    @Suppress("DEPRECATION")
                    g.writeCharacteristic(ch)
                }
                if (!ok) throw IOException("Falha ao escrever no adaptador BLE.")
                offset += chunk.size
                delay(15)
            }
        }
    }

    override suspend fun read(timeoutMs: Long): ByteArray? {
        val first = withTimeoutOrNull(timeoutMs) { incoming.receive() } ?: return null
        val out = ArrayList<Byte>()
        first.forEach { out.add(it) }
        while (true) {
            val more = incoming.tryReceive().getOrNull() ?: break
            more.forEach { out.add(it) }
        }
        return out.toByteArray()
    }

    @SuppressLint("MissingPermission")
    override suspend fun close() {
        open = false
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null; writeChar = null; notifyChar = null
    }
}

class ObdDeviceDiscovery(private val context: Context) {
    @SuppressLint("MissingPermission")
    fun bondedDevices(): List<ObdDevice> = runCatching {
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()
        adapter.bondedDevices.orEmpty().map { d ->
            ObdDevice(d.name ?: "Dispositivo Bluetooth", d.address, ObdTransportType.CLASSIC, true)
        }.sortedBy { it.name }
    }.getOrDefault(emptyList())

    @SuppressLint("MissingPermission")
    suspend fun bleDevices(timeoutMs: Long = 6_000L): List<ObdDevice> {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return emptyList()
        val adapter = manager.adapter ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()
        val scanner = adapter.bluetoothLeScanner ?: return emptyList()
        val found = LinkedHashMap<String, ObdDevice>()
        val callback = object : ScanCallback() {
            @SuppressLint("MissingPermission")
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = result.device
                val name = runCatching { device.name }.getOrNull() ?: return
                found[device.address] = ObdDevice(name, device.address, ObdTransportType.BLE, false)
            }
            override fun onScanFailed(errorCode: Int) {}
        }
        return try {
            scanner.startScan(callback)
            delay(timeoutMs)
            scanner.stopScan(callback)
            found.values.sortedBy { it.name }
        } catch (e: SecurityException) {
            emptyList()
        } catch (e: IllegalStateException) {
            emptyList()
        }
    }
}

fun createBluetoothTransport(context: Context, type: ObdTransportType, address: String): Elm327Transport = when (type) {
    ObdTransportType.CLASSIC -> BluetoothSppTransport(address)
    ObdTransportType.BLE -> BluetoothLeTransport(context, address)
}

// ------------------------------------------------------------------ real gateway

/**
 * Real OBD-II gateway: connects over Bluetooth Classic or BLE, identifies the ELM327 adapter,
 * discovers supported PIDs, polls them with a latency-aware scheduler, marks unsupported PIDs and
 * automatically reconnects with exponential backoff when the adapter disappears.
 */
class RealObdGateway(
    private val context: Context,
    private val scope: CoroutineScope,
    private val transportFactory: (ObdTransportType, String) -> Elm327Transport = { type, address -> createBluetoothTransport(context, type, address) },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val onConnectionEvent: (state: ObdConnectionStatus, adapterName: String?, address: String?) -> Unit = { _, _, _ -> },
) : ObdGateway {
    override val isMock: Boolean = false
    override var simulatedSpeedKmh: Double = 50.0

    private val _connectionStatus = MutableStateFlow<ObdConnectionStatus>(ObdConnectionStatus.Disconnected)
    override val connectionStatus: StateFlow<ObdConnectionStatus> = _connectionStatus.asStateFlow()
    private val _adapterInfo = MutableStateFlow<AdapterInfo?>(null)
    override val adapterInfo: StateFlow<AdapterInfo?> = _adapterInfo.asStateFlow()
    private val _supportedParameters = MutableStateFlow<Set<ParameterId>>(emptySet())
    override val supportedParameters: StateFlow<Set<ParameterId>> = _supportedParameters.asStateFlow()
    private val _latestSamples = MutableStateFlow<Map<ParameterId, TelemetrySample>>(emptyMap())
    override val latestSamples: StateFlow<Map<ParameterId, TelemetrySample>> = _latestSamples.asStateFlow()

    private var job: Job? = null
    @Volatile private var client: Elm327Client? = null
    @Volatile private var currentTransport: Elm327Transport? = null
    private var adapterName: String? = null
    private var adapterAddress: String? = null
    private val mutex = Mutex()

    override suspend fun connect(address: String, transport: ObdTransportType, name: String?) {
        mutex.withLock {
            job?.cancel()
            closeConnection()
            adapterName = name; adapterAddress = address
            job = scope.launch(Dispatchers.IO) { connectionLoop(address, transport) }
        }
    }

    private suspend fun connectionLoop(address: String, transportType: ObdTransportType) {
        var attempt = 0
        while (coroutineContextIsActive()) {
            val transport = transportFactory(transportType, address)
            currentTransport = transport
            try {
                _connectionStatus.value = if (attempt == 0) ObdConnectionStatus.Connecting else ObdConnectionStatus.Reconnecting(attempt, "Ligação perdida")
                onConnectionEvent(_connectionStatus.value, adapterName, adapterAddress)
                transport.open()
                _connectionStatus.value = ObdConnectionStatus.Initializing
                val elm = Elm327Client(transport, now = clock)
                val info = elm.initialize()
                client = elm
                _adapterInfo.value = info
                val supportedParams = info.supportedPids.mapNotNull { pid -> PidRegistry.byPid[pid]?.parameter }.toSet()
                _supportedParameters.value = supportedParams
                val scheduler = PollingScheduler(PidRegistry.definitions)
                scheduler.configure(supportedParams, clock())
                _connectionStatus.value = ObdConnectionStatus.Connected(info, clock())
                onConnectionEvent(_connectionStatus.value, adapterName, adapterAddress)
                attempt = 0
                pollLoop(elm, scheduler)
                // pollLoop returns only on cancellation or connection loss; treat as connection loss otherwise.
                throw IOException("Ligação OBD terminada inesperadamente.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val reason = e.message ?: e.javaClass.simpleName
                closeConnection()
                if (!coroutineContextIsActive()) break
                attempt++
                _connectionStatus.value = ObdConnectionStatus.Reconnecting(attempt, reason)
                onConnectionEvent(_connectionStatus.value, adapterName, adapterAddress)
                delay(min(15_000L, 1_000L * (1L shl min(attempt - 1, 4))))
            }
        }
    }

    private fun coroutineContextIsActive(): Boolean = scope.coroutineContext[Job]?.isActive ?: true

    private suspend fun pollLoop(elm: Elm327Client, scheduler: PollingScheduler) {
        var consecutiveErrors = 0
        val noDataCounts = HashMap<ParameterId, Int>()
        while (currentCoroutineIsActive()) {
            val due = scheduler.nextDue(clock())
            if (due == null) {
                val next = scheduler.nextDueTimeMillis()
                val waitMs = if (next == null) 250L else (next - clock()).coerceIn(10L, 250L)
                delay(waitMs)
                continue
            }
            val started = clock()
            val result = elm.queryPid(due)
            val finished = clock()
            scheduler.onBusLatency((finished - started).toDouble())
            when (result) {
                is ObdReadResult.Value -> {
                    consecutiveErrors = 0
                    noDataCounts.remove(due.parameter)
                    scheduler.markPolled(due.parameter, finished)
                    val sample = TelemetrySample(
                        parameter = due.parameter, value = result.value, unit = due.unit, source = TelemetrySource.OBD_II,
                        timestampMillis = finished, status = TelemetryStatus.AVAILABLE, estimated = false,
                        refreshIntervalMs = due.refreshIntervalMs, raw = result.raw.trim(),
                    )
                    _latestSamples.value = _latestSamples.value + (due.parameter to sample)
                }
                is ObdReadResult.NoData -> {
                    scheduler.markPolled(due.parameter, finished)
                    val count = (noDataCounts[due.parameter] ?: 0) + 1
                    noDataCounts[due.parameter] = count
                    if (count >= 2) {
                        // The ECU answered before but not now (or PID 0100 advertised a PID it does not serve):
                        // stop polling it and mark it UNSUPPORTED instead of inventing values.
                        scheduler.markUnsupported(due.parameter)
                        _supportedParameters.value = _supportedParameters.value - due.parameter
                        _latestSamples.value = _latestSamples.value + (
                            due.parameter to TelemetrySample(
                                parameter = due.parameter, value = null, unit = due.unit, source = TelemetrySource.OBD_II,
                                timestampMillis = finished, status = TelemetryStatus.UNSUPPORTED, estimated = false,
                                refreshIntervalMs = null, raw = result.raw.trim().take(120),
                            ))
                    }
                }
                is ObdReadResult.Error -> {
                    when (result.kind) {
                        ObdErrorKind.MALFORMED -> {
                            scheduler.markPolled(due.parameter, finished)
                            _latestSamples.value = _latestSamples.value + (
                                due.parameter to TelemetrySample(
                                    parameter = due.parameter, value = null, unit = due.unit, source = TelemetrySource.OBD_II,
                                    timestampMillis = finished, status = TelemetryStatus.INVALID, estimated = false,
                                    refreshIntervalMs = due.refreshIntervalMs, raw = result.raw.trim().take(120),
                                ))
                        }
                        else -> {
                            consecutiveErrors++
                            if (consecutiveErrors >= 4) throw IOException("Adaptador não responde (${result.kind.name}).")
                            delay(120)
                        }
                    }
                }
            }
        }
    }

    private suspend fun currentCoroutineIsActive(): Boolean = kotlinx.coroutines.currentCoroutineContext()[Job]?.isActive ?: true

    private suspend fun closeConnection() {
        val c = client; client = null
        runCatching { c?.close() }
        val t = currentTransport; currentTransport = null
        runCatching { t?.close() }
    }

    override suspend fun disconnect() {
        mutex.withLock {
            job?.cancel(); job = null
            closeConnection()
            _connectionStatus.value = ObdConnectionStatus.Disconnected
            onConnectionEvent(ObdConnectionStatus.Disconnected, adapterName, adapterAddress)
        }
    }

    private fun requireClient(): Elm327Client = client ?: throw IllegalStateException("Adaptador OBD-II não ligado.")

    override suspend fun readDtcs(kind: DtcKind): Result<List<DtcRecord>> = runCatching {
        if (_connectionStatus.value !is ObdConnectionStatus.Connected) error("Adaptador OBD-II não ligado.")
        requireClient().readDtcs(kind).getOrThrow()
    }

    override suspend fun clearDtcs(): Boolean {
        if (_connectionStatus.value !is ObdConnectionStatus.Connected) return false
        return runCatching { requireClient().clearDtcs() }.getOrDefault(false)
    }

    override suspend fun readMonitorStatus(): Result<MonitorStatus> = runCatching {
        if (_connectionStatus.value !is ObdConnectionStatus.Connected) error("Adaptador OBD-II não ligado.")
        requireClient().readMonitorStatus().getOrThrow()
    }
}

// ------------------------------------------------------------------ development mock

/**
 * Deterministic simulated vehicle and OBD adapter for development/testing only. Every sample is
 * tagged TelemetrySource.SIMULATION and AdapterInfo.isSimulated = true; the UI shows a simulation badge.
 */
class MockObdGateway(
    private val scope: CoroutineScope,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : ObdGateway {
    override val isMock: Boolean = true
    override var simulatedSpeedKmh: Double = 50.0

    private val _connectionStatus = MutableStateFlow<ObdConnectionStatus>(ObdConnectionStatus.Disconnected)
    override val connectionStatus: StateFlow<ObdConnectionStatus> = _connectionStatus.asStateFlow()
    private val _adapterInfo = MutableStateFlow<AdapterInfo?>(null)
    override val adapterInfo: StateFlow<AdapterInfo?> = _adapterInfo.asStateFlow()
    private val _supportedParameters = MutableStateFlow<Set<ParameterId>>(emptySet())
    override val supportedParameters: StateFlow<Set<ParameterId>> = _supportedParameters.asStateFlow()
    private val _latestSamples = MutableStateFlow<Map<ParameterId, TelemetrySample>>(emptyMap())
    override val latestSamples: StateFlow<Map<ParameterId, TelemetrySample>> = _latestSamples.asStateFlow()

    private var job: Job? = null
    private var mockDtcs: List<DtcRecord> = listOf(DtcRecord("P0133", DtcKind.STORED), DtcRecord("P0420", DtcKind.STORED))
    private var mockPending: List<DtcRecord> = listOf(DtcRecord("P0300", DtcKind.PENDING))

    private val simulatedParams = setOf(
        ParameterId.ENGINE_RPM, ParameterId.VEHICLE_SPEED, ParameterId.COOLANT_TEMPERATURE, ParameterId.ENGINE_LOAD,
        ParameterId.THROTTLE_POSITION, ParameterId.ACCELERATOR_PEDAL_D, ParameterId.INTAKE_MANIFOLD_PRESSURE,
        ParameterId.MAF, ParameterId.INTAKE_AIR_TEMPERATURE, ParameterId.FUEL_LEVEL, ParameterId.ENGINE_FUEL_RATE,
        ParameterId.CONTROL_MODULE_VOLTAGE, ParameterId.ENGINE_OIL_TEMPERATURE, ParameterId.AMBIENT_AIR_TEMPERATURE,
        ParameterId.CURRENT_GEAR, ParameterId.STFT_BANK1, ParameterId.LTFT_BANK1, ParameterId.TIMING_ADVANCE,
        ParameterId.DRIVER_DEMAND_TORQUE, ParameterId.ACTUAL_ENGINE_TORQUE, ParameterId.ENGINE_REFERENCE_TORQUE,
    )

    override suspend fun connect(address: String, transport: ObdTransportType, name: String?) {
        job?.cancel()
        _connectionStatus.value = ObdConnectionStatus.Connecting
        delay(350)
        val info = AdapterInfo(
            identifier = "Mock ELM327 v1.5 (simulação)", firmware = "1.5-sim", voltage = 13.8, protocolCode = "6",
            protocolName = "ISO 15765-4 CAN (simulado)", isCan = true, supportedPids = emptySet(), isSimulated = true,
        )
        _adapterInfo.value = info
        _supportedParameters.value = simulatedParams
        _connectionStatus.value = ObdConnectionStatus.Connected(info, clock())
        job = scope.launch(Dispatchers.Default) { simulateLoop() }
    }

    private suspend fun simulateLoop() {
        val vehicle = VehicleConfig.defaultPetrolManual().copy(
            gearCount = 6, gearRatios = listOf(3.5, 2.1, 1.4, 1.0, 0.8, 0.65), finalDriveRatio = 4.0, maxRpm = 6500.0, idleRpm = 800.0,
        )
        var speed = 0.0
        var gear = 2
        var coolant = 70.0
        var fuelLevel = 64.0
        var last = clock()
        var tick = 0
        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
            delay(200)
            val now = clock()
            val dt = ((now - last).coerceIn(50L, 1_000L)) / 1000.0
            last = now
            tick++
            val target = simulatedSpeedKmh.coerceIn(0.0, 200.0)
            val diff = target - speed
            val accelKmhPerSec = (diff.coerceIn(-14.0, 10.0)) // km/h per second target smoothing
            val newSpeed = (speed + accelKmhPerSec * dt * 2.2).coerceIn(0.0, 200.0)
            val accelMps2 = ((newSpeed - speed) / 3.6) / dt.coerceAtLeast(0.05)
            speed = newSpeed
            // Automatic gear selection for the simulated manual gearbox based on road speed.
            val gearForSpeed = when {
                speed < 12 -> 1
                speed < 28 -> 2
                speed < 46 -> 3
                speed < 68 -> 4
                speed < 95 -> 5
                else -> 6
            }.coerceIn(1, 6)
            gear = gearForSpeed
            val rpm = (vehicle.expectedRpmFor(speed, gear) ?: 800.0).coerceIn(vehicle.idleRpmSafe(), vehicle.maxRpm * 0.97)
            val load = (22.0 + accelKmhPerSec.coerceAtLeast(0.0) * 9.0 + (if (speed > 5) 8.0 else 0.0)).coerceIn(8.0, 95.0)
            val throttle = (12.0 + accelKmhPerSec.coerceAtLeast(0.0) * 11.0 + if (speed < 2) 4.0 else 0.0).coerceIn(5.0, 95.0)
            coolant = (coolant + (min(92.0, 40.0 + tick * 0.6) - coolant) * 0.05 * dt * 10).coerceIn(60.0, 110.0)
            val fuelRate = (0.6 + load / 100.0 * 4.8 + (if (rpm > 3500) 2.2 else 0.0)).coerceAtLeast(0.4)
            fuelLevel = (fuelLevel - fuelRate * dt / 3600.0 / 0.5 * 100.0 * 0.001).coerceIn(5.0, 100.0)
            val maf = fuelRate * if (accelMps2 > 0) 14.7 * 0.745 / 3.6 else 14.7 * 0.745 / 3.6
            val map = (35.0 + load * 0.85).coerceIn(25.0, 100.0)
            val intake = 28.0 + load * 0.1
            val oil = (coolant + 8.0).coerceIn(60.0, 130.0)
            val voltage = 13.7 + (rpm / 6500.0) * 0.4
            val stft = (accelKmhPerSec * 1.8).coerceIn(-12.0, 12.0)
            val ltft = 3.2
            val timing = (8.0 + rpm / 6500.0 * 22.0 + load * 0.05).coerceIn(0.0, 45.0)
            val torquePct = (load * 0.85).coerceIn(-20.0, 100.0)
            val referenceTorque = 220.0

            fun sample(id: ParameterId, value: Double): TelemetrySample = TelemetrySample(
                parameter = id, value = value, unit = id.unit, source = TelemetrySource.SIMULATION, timestampMillis = now,
                status = TelemetryStatus.AVAILABLE, estimated = false, refreshIntervalMs = 200L,
            )
            val samples = linkedMapOf(
                ParameterId.ENGINE_RPM to sample(ParameterId.ENGINE_RPM, rpm),
                ParameterId.VEHICLE_SPEED to sample(ParameterId.VEHICLE_SPEED, speed),
                ParameterId.COOLANT_TEMPERATURE to sample(ParameterId.COOLANT_TEMPERATURE, coolant),
                ParameterId.ENGINE_LOAD to sample(ParameterId.ENGINE_LOAD, load),
                ParameterId.THROTTLE_POSITION to sample(ParameterId.THROTTLE_POSITION, throttle),
                ParameterId.ACCELERATOR_PEDAL_D to sample(ParameterId.ACCELERATOR_PEDAL_D, throttle),
                ParameterId.INTAKE_MANIFOLD_PRESSURE to sample(ParameterId.INTAKE_MANIFOLD_PRESSURE, map),
                ParameterId.MAF to sample(ParameterId.MAF, maf),
                ParameterId.INTAKE_AIR_TEMPERATURE to sample(ParameterId.INTAKE_AIR_TEMPERATURE, intake),
                ParameterId.FUEL_LEVEL to sample(ParameterId.FUEL_LEVEL, fuelLevel),
                ParameterId.ENGINE_FUEL_RATE to sample(ParameterId.ENGINE_FUEL_RATE, fuelRate),
                ParameterId.CONTROL_MODULE_VOLTAGE to sample(ParameterId.CONTROL_MODULE_VOLTAGE, voltage),
                ParameterId.ENGINE_OIL_TEMPERATURE to sample(ParameterId.ENGINE_OIL_TEMPERATURE, oil),
                ParameterId.AMBIENT_AIR_TEMPERATURE to sample(ParameterId.AMBIENT_AIR_TEMPERATURE, 22.0),
                ParameterId.CURRENT_GEAR to sample(ParameterId.CURRENT_GEAR, gear.toDouble()),
                ParameterId.STFT_BANK1 to sample(ParameterId.STFT_BANK1, stft),
                ParameterId.LTFT_BANK1 to sample(ParameterId.LTFT_BANK1, ltft),
                ParameterId.TIMING_ADVANCE to sample(ParameterId.TIMING_ADVANCE, timing),
                ParameterId.DRIVER_DEMAND_TORQUE to sample(ParameterId.DRIVER_DEMAND_TORQUE, torquePct),
                ParameterId.ACTUAL_ENGINE_TORQUE to sample(ParameterId.ACTUAL_ENGINE_TORQUE, torquePct * 0.9),
                ParameterId.ENGINE_REFERENCE_TORQUE to sample(ParameterId.ENGINE_REFERENCE_TORQUE, referenceTorque),
            )
            _latestSamples.value = samples
        }
    }

    override suspend fun disconnect() {
        job?.cancel(); job = null
        _connectionStatus.value = ObdConnectionStatus.Disconnected
        _supportedParameters.value = emptySet()
    }

    override suspend fun readDtcs(kind: DtcKind): Result<List<DtcRecord>> = runCatching {
        if (_connectionStatus.value !is ObdConnectionStatus.Connected) error("Adaptador simulado não ligado.")
        when (kind) {
            DtcKind.STORED -> mockDtcs
            DtcKind.PENDING -> mockPending
            DtcKind.PERMANENT -> emptyList()
        }
    }

    override suspend fun clearDtcs(): Boolean {
        if (_connectionStatus.value !is ObdConnectionStatus.Connected) return false
        mockDtcs = emptyList(); mockPending = emptyList()
        return true
    }

    override suspend fun readMonitorStatus(): Result<MonitorStatus> = runCatching {
        if (_connectionStatus.value !is ObdConnectionStatus.Connected) error("Adaptador simulado não ligado.")
        MonitorStatus(
            milOn = mockDtcs.isNotEmpty(), dtcCount = mockDtcs.size, compressionIgnition = false,
            monitors = listOf(
                com.roadcopilot.vehicle.ReadinessMonitor("misfire", "Falhas de combustão", "Misfire", true, true),
                com.roadcopilot.vehicle.ReadinessMonitor("fuel_system", "Sistema de combustível", "Fuel system", true, true),
                com.roadcopilot.vehicle.ReadinessMonitor("components", "Componentes abrangentes", "Comprehensive components", true, true),
                com.roadcopilot.vehicle.ReadinessMonitor("catalyst", "Catalisador", "Catalyst", true, false),
                com.roadcopilot.vehicle.ReadinessMonitor("evap", "Sistema evaporativo", "Evaporative system", true, true),
            ),
        )
    }
}
