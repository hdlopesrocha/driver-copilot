package com.roadcopilot.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.roadcopilot.app.AppViewModel
import com.roadcopilot.database.VehicleEntity
import com.roadcopilot.design.SectionCard
import com.roadcopilot.design.StatusBadge
import com.roadcopilot.vehicle.DtcKind
import com.roadcopilot.vehicle.EngineType
import com.roadcopilot.vehicle.FuelType
import com.roadcopilot.vehicle.ObdConnectionStatus
import com.roadcopilot.vehicle.TransmissionType
import com.roadcopilot.vehicle.VehicleConfig

@Composable
fun HealthScreen(vm: AppViewModel, modifier: Modifier = Modifier) {
    val obdStatus by vm.obdStatus.collectAsStateWithLifecycle()
    val adapterInfo by vm.adapterInfo.collectAsStateWithLifecycle()
    val report by vm.diagnosticReport.collectAsStateWithLifecycle()
    val busy by vm.diagnosticBusy.collectAsStateWithLifecycle()
    val alerts by vm.alerts.collectAsStateWithLifecycle()
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val codes by vm.codes.collectAsStateWithLifecycle()
    val events by vm.connectionEvents.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val vehicles by vm.vehicles.collectAsStateWithLifecycle()
    val profiles by vm.vehicleProfiles.collectAsStateWithLifecycle()
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var noteText by rememberSaveable { mutableStateOf("") }
    var showVehicleEditor by rememberSaveable { mutableStateOf(false) }

    ScreenColumn(modifier) {
        SectionCard(title = "Diagnóstico de ligação OBD-II") {
            InfoRow("Estado", when (val s = obdStatus) {
                is ObdConnectionStatus.Connected -> "Ligado — ${s.adapter.identifier}"
                is ObdConnectionStatus.Connecting -> "A ligar…"
                is ObdConnectionStatus.Initializing -> "A inicializar…"
                is ObdConnectionStatus.Reconnecting -> "A religar (${s.attempt}): ${s.reason}"
                is ObdConnectionStatus.Failed -> "Falhou: ${s.reason}"
                ObdConnectionStatus.Disconnected -> "Desligado"
            }, emphasize = true)
            adapterInfo?.let {
                InfoRow("Identificação", it.identifier)
                InfoRow("Protocolo", it.protocolName ?: "—")
                InfoRow("Tensão do adaptador", it.voltage?.let { v -> "${formatNumber(v, 1)} V" } ?: "—")
                if (it.isSimulated) StatusBadge("ADAPTADOR SIMULADO", Color(0xFFB300))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.connectObd() }) { Text(if (settings.developerMode && settings.mockObdEnabled) "Ligar adaptador simulado" else "Ligar OBD-II") }
                OutlinedButton(onClick = { vm.disconnectObd() }) { Text("Desligar") }
            }
            if (events.isNotEmpty()) {
                Text("Histórico de ligações", style = MaterialTheme.typography.titleMedium)
                events.take(8).forEach { e -> Text("${formatDate(e.timestampMillis)} · ${e.state.lowercase()}${e.detail?.let { " · $it" } ?: ""} · ${e.adapterName ?: e.adapterAddress ?: "—"}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }

        SectionCard(title = "Códigos de diagnóstico (DTC)") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.runDiagnostics() }, enabled = !busy) { Text(if (busy) "A ler…" else "Ler códigos e prontidão") }
                OutlinedButton(onClick = { confirmClear = true }, enabled = !busy && obdStatus is ObdConnectionStatus.Connected) { Text("Limpar códigos…") }
            }
            val current = report
            if (current == null) Text("Ligue o adaptador e leia os códigos. Nada é inventado: códigos não suportados ou indisponíveis são assinalados nas notas.", style = MaterialTheme.typography.bodyLarge)
            else {
                if (current.notes.isNotEmpty()) current.notes.forEach { Text("Nota: $it", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
                val groups = listOf(DtcKind.STORED to current.stored, DtcKind.PENDING to current.pending, DtcKind.PERMANENT to current.permanent)
                groups.forEach { (kind, list) ->
                    Text("${kind.labelPt} (${list.size})", style = MaterialTheme.typography.titleMedium)
                    if (list.isEmpty()) Text("Nenhum código ${kind.labelPt.lowercase()}.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    list.forEach { item -> DtcCard(item) }
                }
                current.monitorStatus?.let { status ->
                    Text("Prontidão dos monitores — MIL ${if (status.milOn) "acesa" else "apagada"}, ${status.dtcCount} códigos confirmados", style = MaterialTheme.typography.titleMedium)
                    status.monitors.forEach { m ->
                        InfoRow(if (settings.activeProfileId.isNotBlank()) m.namePt else m.namePt, if (!m.supported) "Não suportado" else if (m.complete) "Completo" else "Incompleto")
                    }
                }
            }
            Text("Um código de diagnóstico indica um circuito/subsistema fora do esperado; não identifica por si só uma peça avariada. Confirme sempre com diagnóstico técnico antes de substituir componentes.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        if (alerts.isNotEmpty()) {
            SectionCard(title = "Alertas de saúde (${alerts.size})") {
                alerts.take(15).forEach { a ->
                    Column {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatusBadge(a.severity, when (a.severity) { "CRITICAL" -> MaterialTheme.colorScheme.error; "WARNING" -> Color(0xFFB300); else -> MaterialTheme.colorScheme.primary })
                            Text(a.titlePt, style = MaterialTheme.typography.titleMedium)
                        }
                        Text("${a.messagePt} (${formatDate(a.timestampMillis)})", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        if (sessions.isNotEmpty()) {
            SectionCard(title = "Sessões de diagnóstico") {
                sessions.take(8).forEach { s ->
                    InfoRow(formatDate(s.startedAt), "${s.storedCount} memorizados · ${s.pendingCount} pendentes · ${s.permanentCount} permanentes")
                }
            }
        }
        if (codes.isNotEmpty()) {
            SectionCard(title = "Histórico de códigos") {
                codes.take(12).forEach { c ->
                    InfoRow("${c.code} · ${c.kind.lowercase()} · ${c.status.lowercase()}", "${formatDate(c.lastSeenAt)}${c.descriptionPt?.let { " · $it" } ?: ""}")
                }
            }
        }

        SectionCard(title = "Notas de manutenção") {
            OutlinedTextField(value = noteText, onValueChange = { noteText = it }, label = { Text("Nova nota (ex.: mudança de óleo, revisão)") }, modifier = Modifier.fillMaxWidth())
            Button(onClick = { vm.addMaintenanceNote(noteText); noteText = "" }, enabled = noteText.isNotBlank()) { Text("Guardar nota") }
            Text("As notas ficam guardadas localmente neste veículo.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SectionCard(title = "Veículos e perfis do veículo") {
            vehicles.forEach { v ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = v.id == settings.activeVehicleId, onClick = { vm.selectVehicle(v.id) }, label = { Text(v.name) })
                }
            }
            val activeVehicle = vehicles.firstOrNull { it.id == settings.activeVehicleId }
            val profile = profiles.firstOrNull()
            if (profile != null) {
                val cfg = remember(profile) { vm.container.let { c -> with(c) { profile.toConfig() } } }
                InfoRow("Motor", "${cfg.engineType.labelPt} · ${cfg.displacementCc?.let { "$it cc" } ?: "cilindrada desconhecida"}")
                InfoRow("Transmissão", cfg.transmissionType.labelPt)
                InfoRow("Limite de rotação", "${formatNumber(cfg.maxRpm)} rpm")
                InfoRow("Mudanças / relações", "${cfg.gearCount ?: "—"} · ${if (cfg.hasGearRatios) "relações conhecidas" else "relações desconhecidas"}")
                InfoRow("Combustível / depósito", "${cfg.fuelType.labelPt} · ${cfg.tankCapacityLiters?.let { "${formatNumber(it, 1)} L" } ?: "capacidade desconhecida"}")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { showVehicleEditor = true }) { Text("Editar / adicionar veículo") }
            }
            if (settings.developerMode && settings.mockObdEnabled) Text("Modo de programador: o adaptador OBD simulado fornece dados de um veículo simulado.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Limpar códigos de diagnóstico?") },
            text = { Text("Esta ação apaga os códigos de emissões memorizados e pendentes e os monitores de prontidão do módulo do motor. Não corrige a causa e pode ser recusada pelo veículo. Confirme apenas se tem a certeza.") },
            confirmButton = {
                TextButton(onClick = { confirmClear = false; vm.clearDiagnosticCodes(true) }) { Text("Limpar códigos", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancelar") } },
        )
    }
    if (showVehicleEditor) {
        VehicleEditorDialog(vm, vehicles.firstOrNull { it.id == settings.activeVehicleId }, profiles.firstOrNull(), onDismiss = { showVehicleEditor = false })
    }
}

@Composable
private fun DtcCard(item: com.roadcopilot.health.DtcWithExplanation) {
    val e = item.explanation
    var expanded by rememberSaveable(item.record.code) { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth().clickableNoRipple { expanded = !expanded }) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusBadge(item.record.code, when (e.severity.name) { "HIGH" -> MaterialTheme.colorScheme.error; "MEDIUM" -> Color(0xFFB300); else -> MaterialTheme.colorScheme.primary })
            Text(e.titlePt, style = MaterialTheme.typography.titleMedium)
        }
        if (expanded) {
            Text("Sistema: ${e.systemPt}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(e.descriptionPt, style = MaterialTheme.typography.bodyLarge)
            if (e.causesPt.isNotEmpty()) Text("Causas possíveis: ${e.causesPt.joinToString("; ")}", style = MaterialTheme.typography.bodyLarge)
            Text("Próximos passos: ${e.nextStepsPt.joinToString("; ")}", style = MaterialTheme.typography.bodyLarge)
            Text("Severidade: ${e.severity.name.lowercase()}. Um código não confirma uma peça avariada.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Text("Toque para ver significado, causas possíveis e próximos passos.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier = this.clickable(onClick = onClick)

@Composable
private fun VehicleEditorDialog(vm: AppViewModel, vehicle: VehicleEntity?, profile: com.roadcopilot.database.VehicleProfileEntity?, onDismiss: () -> Unit) {
    val initialConfig = remember { profile?.let { vm.container.let { c -> with(c) { it.toConfig() } } } ?: VehicleConfig.defaultPetrolManual() }
    var name by rememberSaveable { mutableStateOf(vehicle?.name ?: "O meu veículo") }
    var make by rememberSaveable { mutableStateOf(vehicle?.make ?: "") }
    var model by rememberSaveable { mutableStateOf(vehicle?.model ?: "") }
    var year by rememberSaveable { mutableStateOf(vehicle?.year?.toString() ?: "") }
    var engineType by rememberSaveable { mutableStateOf(initialConfig.engineType.name) }
    var fuelType by rememberSaveable { mutableStateOf(initialConfig.fuelType.name) }
    var transmission by rememberSaveable { mutableStateOf(initialConfig.transmissionType.name) }
    var maxRpm by rememberSaveable { mutableStateOf(initialConfig.maxRpm.toInt().toString()) }
    var idleRpm by rememberSaveable { mutableStateOf(initialConfig.idleRpm.toInt().toString()) }
    var recMin by rememberSaveable { mutableStateOf(initialConfig.recommendedRpmMin?.toInt()?.toString() ?: "") }
    var recMax by rememberSaveable { mutableStateOf(initialConfig.recommendedRpmMax?.toInt()?.toString() ?: "") }
    var gearCount by rememberSaveable { mutableStateOf(initialConfig.gearCount?.toString() ?: "") }
    var ratiosText by rememberSaveable { mutableStateOf(initialConfig.gearRatios.joinToString(", ") { it.toString() }) }
    var finalDrive by rememberSaveable { mutableStateOf(initialConfig.finalDriveRatio?.toString() ?: "") }
    var tank by rememberSaveable { mutableStateOf(initialConfig.tankCapacityLiters?.toString() ?: "") }
    var price by rememberSaveable { mutableStateOf(initialConfig.fuelPricePerLiter?.toString() ?: "") }

    fun buildConfig(): VehicleConfig = initialConfig.copy(
        name = name, engineType = runCatching { EngineType.valueOf(engineType) }.getOrDefault(EngineType.PETROL),
        fuelType = runCatching { FuelType.valueOf(fuelType) }.getOrDefault(FuelType.PETROL),
        transmissionType = runCatching { TransmissionType.valueOf(transmission) }.getOrDefault(TransmissionType.MANUAL),
        maxRpm = maxRpm.toDoubleOrNull() ?: 6500.0, idleRpm = idleRpm.toDoubleOrNull() ?: 800.0,
        recommendedRpmMin = recMin.toDoubleOrNull(), recommendedRpmMax = recMax.toDoubleOrNull(),
        gearCount = gearCount.toIntOrNull(), gearRatios = ratiosText.split(",", ";").mapNotNull { it.trim().toDoubleOrNull() },
        finalDriveRatio = finalDrive.toDoubleOrNull(), tankCapacityLiters = tank.toDoubleOrNull(), fuelPricePerLiter = price.toDoubleOrNull(),
    )

    val config = buildConfig()
    val issues = config.validate()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Veículo e características do motor") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Nome do veículo") }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(make, { make = it }, label = { Text("Marca") }, modifier = Modifier.weight(1f))
                    OutlinedTextField(model, { model = it }, label = { Text("Modelo") }, modifier = Modifier.weight(1f))
                }
                OutlinedTextField(year, { year = it.filter(Char::isDigit) }, label = { Text("Ano") }, modifier = Modifier.fillMaxWidth())
                Text("Motor", style = MaterialTheme.typography.titleMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    EngineType.entries.forEach { t -> FilterChip(selected = engineType == t.name, onClick = { engineType = t.name; if (t == EngineType.ELECTRIC) transmission = TransmissionType.ELECTRIC.name }, label = { Text(t.labelPt) }) }
                }
                Text("Combustível", style = MaterialTheme.typography.titleMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FuelType.entries.forEach { t -> FilterChip(selected = fuelType == t.name, onClick = { fuelType = t.name }, label = { Text(t.labelPt) }) }
                }
                Text("Transmissão", style = MaterialTheme.typography.titleMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TransmissionType.entries.forEach { t -> FilterChip(selected = transmission == t.name, onClick = { transmission = t.name }, label = { Text(t.labelPt) }) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(maxRpm, { maxRpm = it.filter(Char::isDigit) }, label = { Text("RPM máx.") }, modifier = Modifier.weight(1f))
                    OutlinedTextField(idleRpm, { idleRpm = it.filter(Char::isDigit) }, label = { Text("Ralenti RPM") }, modifier = Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(recMin, { recMin = it.filter(Char::isDigit) }, label = { Text("RPM mín. recomendado") }, modifier = Modifier.weight(1f))
                    OutlinedTextField(recMax, { recMax = it.filter(Char::isDigit) }, label = { Text("RPM máx. recomendado") }, modifier = Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(gearCount, { gearCount = it.filter(Char::isDigit) }, label = { Text("N.º de mudanças") }, modifier = Modifier.weight(1f))
                    OutlinedTextField(finalDrive, { finalDrive = it }, label = { Text("Relação final") }, modifier = Modifier.weight(1f))
                }
                OutlinedTextField(ratiosText, { ratiosText = it }, label = { Text("Relações de caixa (1.ª → última, separadas por vírgulas)") }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(tank, { tank = it }, label = { Text("Depósito (L)") }, modifier = Modifier.weight(1f))
                    OutlinedTextField(price, { price = it }, label = { Text("Preço (€/L)") }, modifier = Modifier.weight(1f))
                }
                if (issues.isNotEmpty()) Text("Corrija: ${issues.joinToString(", ")}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                Text("Dados desconhecidos devem ficar vazios: o assistente de mudanças usa um modelo conservador com menor confiança e nunca excede o limite de rotação.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val id = vehicle?.id ?: ("vehicle-" + System.currentTimeMillis())
                // Gear count changes must keep ratios consistent; validated config is saved as provided.
                vm.saveVehicle(
                    VehicleEntity(id = id, name = name.trim().ifBlank { "Veículo" }, make = make.trim().ifBlank { null }, model = model.trim().ifBlank { null }, year = year.toIntOrNull(), vin = vehicle?.vin, isDefault = true, createdAt = vehicle?.createdAt ?: System.currentTimeMillis()),
                    config,
                )
                onDismiss()
            }, enabled = issues.isEmpty() && name.isNotBlank()) { Text("Guardar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
