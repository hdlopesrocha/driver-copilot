package com.roadcopilot.health

import com.roadcopilot.database.DiagnosticCodeEntity
import com.roadcopilot.database.DiagnosticSessionEntity
import com.roadcopilot.database.MaintenanceNoteEntity
import com.roadcopilot.database.RoadCopilotDatabase
import com.roadcopilot.database.VehicleHealthAlertEntity
import com.roadcopilot.obd.ObdGateway
import com.roadcopilot.telemetry.TelemetryRepository
import com.roadcopilot.vehicle.DtcExplanation
import com.roadcopilot.vehicle.DtcKind
import com.roadcopilot.vehicle.DtcKnowledge
import com.roadcopilot.vehicle.DtcRecord
import com.roadcopilot.vehicle.DtcSeverity
import com.roadcopilot.vehicle.MonitorStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

data class DtcWithExplanation(val record: DtcRecord, val explanation: DtcExplanation)

data class DiagnosticReport(
    val sessionId: Long,
    val vehicleId: String,
    val stored: List<DtcWithExplanation>,
    val pending: List<DtcWithExplanation>,
    val permanent: List<DtcWithExplanation>,
    val monitorStatus: MonitorStatus?,
    val notes: List<String>,
    val timestampMillis: Long,
) {
    val allCodes: List<DtcWithExplanation> get() = (stored + pending + permanent).distinctBy { it.record }
}

/**
 * Coordinates diagnostics sessions and continuous health monitoring. DTC clearing always requires
 * explicit confirmation; explanations never claim a definitive failed component. Detected alerts are
 * persisted and emitted to [urgentAlerts] so the copilot can speak them with vehicle-safety priority.
 */
class VehicleHealthManager(
    private val gateway: ObdGateway,
    private val telemetry: TelemetryRepository,
    private val db: RoadCopilotDatabase,
    private val scope: CoroutineScope,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val monitor: HealthMonitor = HealthMonitor(),
) {
    private val _urgentAlerts = MutableSharedFlow<HealthAlertDraft>(extraBufferCapacity = 16)
    val urgentAlerts: SharedFlow<HealthAlertDraft> = _urgentAlerts.asSharedFlow()
    private var monitoringJob: Job? = null

    fun startMonitoring(vehicleIdProvider: () -> String) {
        if (monitoringJob?.isActive == true) return
        monitoringJob = scope.launch(Dispatchers.Default) {
            telemetry.samples.collect { samples ->
                if (samples.isEmpty()) return@collect
                val vehicleId = vehicleIdProvider()
                val now = clock()
                val drafts = monitor.evaluate(samples, vehicleId, now)
                for (draft in drafts) {
                    runCatching {
                        db.healthDao().insertAlert(
                            VehicleHealthAlertEntity(
                                vehicleId = draft.vehicleId, type = draft.type, severity = draft.severity.name,
                                parameterId = draft.parameterId?.name, titlePt = draft.titlePt, titleEn = draft.titleEn,
                                messagePt = draft.messagePt, messageEn = draft.messageEn, value = draft.value,
                                unit = draft.unit, timestampMillis = draft.timestampMillis,
                            ),
                        )
                        _urgentAlerts.emit(draft)
                    }
                }
            }
        }
    }

    fun stopMonitoring() {
        monitoringJob?.cancel(); monitoringJob = null
    }

    suspend fun runDiagnostics(vehicleId: String, language: String = "pt-PT"): DiagnosticReport {
        val now = clock()
        val notes = ArrayList<String>()
        fun explain(records: List<DtcRecord>): List<DtcWithExplanation> = records.map { DtcWithExplanation(it, DtcKnowledge.explain(it.code, language)) }
        val storedResult = gateway.readDtcs(DtcKind.STORED)
        val pendingResult = gateway.readDtcs(DtcKind.PENDING)
        val permanentResult = gateway.readDtcs(DtcKind.PERMANENT)
        val stored: List<DtcRecord> = storedResult.getOrElse { e -> notes.add("Não foi possível ler códigos memorizados: ${e.message}"); emptyList() }
        val pending: List<DtcRecord> = pendingResult.getOrElse { e -> notes.add("Códigos pendentes indisponíveis: ${e.message}"); emptyList() }
        val permanent: List<DtcRecord> = permanentResult.getOrElse { e -> notes.add("Códigos permanentes indisponíveis ou não suportados: ${e.message}"); emptyList() }
        val monitorStatus = gateway.readMonitorStatus().getOrElse {
            notes.add("Estado de prontidão indisponível: ${it.message}"); null
        }
        val info = gateway.adapterInfo.value
        val session = DiagnosticSessionEntity(
            vehicleId = vehicleId, adapterName = info?.identifier, adapterIdentifier = info?.firmware, protocol = info?.protocolName,
            startedAt = now, endedAt = clock(), milOn = monitorStatus?.milOn, storedCount = stored.size,
            pendingCount = pending.size, permanentCount = permanent.size,
            readinessJson = monitorStatus?.monitors?.joinToString(";") { "${it.key}:${it.supported}:${it.complete}" },
        )
        val sessionId = runCatching { db.diagnosticDao().insertSession(session) }.getOrDefault(0L)
        val all: List<DtcWithExplanation> = (explain(stored) + explain(pending) + explain(permanent)).distinctBy { it.record }
        if (all.isNotEmpty()) {
            runCatching {
                db.diagnosticDao().insertCodes(all.map { item ->
                    DiagnosticCodeEntity(
                        vehicleId = vehicleId, sessionId = sessionId, code = item.record.code, kind = item.record.kind.name,
                        status = item.record.kind.name, firstSeenAt = now, lastSeenAt = now,
                        descriptionPt = DtcKnowledge.explain(item.record.code, "pt-PT").titlePt, severity = item.explanation.severity.name,
                    )
                })
            }
        }
        // Persist alerts for new significant DTCs (deduplicated within the last 24 h for the same code).
        runCatching {
            val recent = db.healthDao().getRecentAlerts(vehicleId, 100)
            for (item in all) {
                val severe = item.explanation.severity == DtcSeverity.HIGH || item.explanation.severity == DtcSeverity.MEDIUM
                if (!severe) continue
                val duplicate = recent.any { it.dtcCode == item.record.code && it.type == "DTC" && now - it.timestampMillis < 86_400_000L }
                if (duplicate) continue
                db.healthDao().insertAlert(
                    VehicleHealthAlertEntity(
                        vehicleId = vehicleId, type = "DTC", severity = if (item.explanation.severity == DtcSeverity.HIGH) "WARNING" else "INFO",
                        dtcCode = item.record.code, titlePt = "Código de diagnóstico ${item.record.code}",
                        titleEn = "Diagnostic code ${item.record.code}",
                        messagePt = item.explanation.titlePt + ". " + item.explanation.descriptionPt,
                        messageEn = item.explanation.titleEn + ". " + item.explanation.descriptionEn,
                        timestampMillis = now,
                    ),
                )
            }
        }
        return DiagnosticReport(sessionId, vehicleId, explain(stored), explain(pending), explain(permanent), monitorStatus, notes, now)
    }

    /** Clears emission-related DTCs only when [confirmed] is true (explicit user confirmation). */
    suspend fun clearDiagnosticCodes(vehicleId: String, confirmed: Boolean): Boolean {
        require(confirmed) { "É necessária confirmação explícita para limpar os códigos de diagnóstico." }
        val ok = gateway.clearDtcs()
        if (ok) runCatching { db.diagnosticDao().markActiveCleared(vehicleId, clock()) }
        return ok
    }

    suspend fun addMaintenanceNote(vehicleId: String, note: String) {
        val text = note.trim()
        if (text.isEmpty()) return
        runCatching { db.healthDao().insertMaintenanceNote(MaintenanceNoteEntity(vehicleId = vehicleId, timestampMillis = clock(), note = text.take(2000))) }
    }

    fun observeAlerts(vehicleId: String): Flow<List<VehicleHealthAlertEntity>> = db.healthDao().observeAlerts(vehicleId, 100)
    fun observeMaintenanceNotes(vehicleId: String): Flow<List<MaintenanceNoteEntity>> = db.healthDao().observeMaintenanceNotes(vehicleId)
    fun observeSessions(): Flow<List<DiagnosticSessionEntity>> = db.diagnosticDao().observeSessions(30)
    fun observeCodes(vehicleId: String): Flow<List<DiagnosticCodeEntity>> = db.diagnosticDao().observeCodes(vehicleId)
    fun observeConnectionEvents(): Flow<List<com.roadcopilot.database.ObdConnectionEventEntity>> = db.healthDao().observeConnectionEvents(40)
}
