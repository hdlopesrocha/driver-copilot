package com.roadcopilot.app.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.roadcopilot.app.AppViewModel
import com.roadcopilot.design.AttributionFooter
import com.roadcopilot.design.MetricTile
import com.roadcopilot.design.SectionCard
import com.roadcopilot.design.SpeedGauge
import com.roadcopilot.design.StatusBadge
import com.roadcopilot.design.curveCategoryLabel
import com.roadcopilot.gear.RecommendationType
import com.roadcopilot.vehicle.ConsumptionUnit
import com.roadcopilot.vehicle.ObdConnectionStatus
import com.roadcopilot.vehicle.ParameterId
import com.roadcopilot.vehicle.SpeedSource
import com.roadcopilot.vehicle.TelemetryStatus
import com.roadcopilot.vehicle.UnitConverter

@Composable
fun GearAdvisorCard(vm: AppViewModel, modifier: Modifier = Modifier) {
    val gearResult by vm.gearResult.collectAsStateWithLifecycle()
    val samples by vm.samples.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val navUi by vm.navUi.collectAsStateWithLifecycle()
    val rec = gearResult?.recommendation
    val fresh = navUi.active
    val currentGear = rec?.currentGear ?: samples[ParameterId.CURRENT_GEAR]?.takeIf { it.status == TelemetryStatus.AVAILABLE }?.value?.toInt()
    val rpm = rec?.currentRpm ?: samples[ParameterId.ENGINE_RPM]?.takeIf { it.status == TelemetryStatus.AVAILABLE }?.value
    val isSim = samples[ParameterId.ENGINE_RPM]?.source == com.roadcopilot.vehicle.TelemetrySource.SIMULATION || settings.developerMode && settings.mockObdEnabled
    SectionCard(title = "Assistente de mudanças", modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text("Mudança atual", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                when { currentGear == null -> "—"; currentGear == 0 -> "N"; currentGear < 0 -> "R"; else -> currentGear.toString() },
                style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
            )
        }
        InfoRow("Rotação atual", rpm?.let { "${formatNumber(it)} rpm" } ?: "—")
        if (!fresh) {
            Text("Inicie a navegação para receber recomendações de mudança em tempo real.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (rec == null || rec.type == RecommendationType.NO_RECOMMENDATION) {
            Text(
                rec?.reasonPt ?: "Sem recomendação disponível (dados do motor insuficientes).",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            val isBicycleRecommendation = rec.suggestedChainringTooth != null && rec.suggestedSprocketTooth != null
            val (label, color) = when (rec.type) {
                RecommendationType.SHIFT_UP -> "Subir de mudança" to Color(0xFF39D98A)
                RecommendationType.SHIFT_DOWN -> "Reduzir de mudança" to Color(0xFFFFB300)
                RecommendationType.MAINTAIN -> "Manter mudança" to MaterialTheme.colorScheme.primary
                RecommendationType.AUTOMATIC_ADVICE -> "Indicação para caixa automática" to Color(0xFF6FE7F2)
                RecommendationType.EV_ADVICE -> "Condução eficiente (elétrico)" to Color(0xFF39D98A)
                RecommendationType.GEAR_SUGGESTION -> "Mudança sugerida (modelo do veículo)" to Color(0xFFFFB300)
                RecommendationType.BICYCLE_GEAR -> "Relação recomendada (bicicleta)" to Color(0xFF39D98A)
                else -> "Sem recomendação" to MaterialTheme.colorScheme.onSurfaceVariant
            }
            StatusBadge(label, color)
            if (rec.modelBased) StatusBadge("MODELO DO VEÍCULO", Color(0xFF6FE7F2))
            if (isBicycleRecommendation) {
                InfoRow("Relação sugerida", "Prato ${rec.suggestedChainringTooth}T / carreto ${rec.suggestedSprocketTooth}T", emphasize = true)
                rec.cadenceRpm?.let { InfoRow("Cadência estimada", "${formatNumber(it, 0)} rpm") }
                rec.developmentMeters?.let { InfoRow("Desenvolvimento", "${formatNumber(it, 2)} m por pedalada") }
            } else {
                InfoRow("Mudança sugerida", rec.suggestedGear?.let { "$it.ª" } ?: "—", emphasize = true)
            }
            if (rec.predictedRpm != null) InfoRow("Rotação prevista após mudança", "${formatNumber(rec.predictedRpm)} rpm")
            InfoRow("Confiança", "${(rec.confidence * 100).toInt()} %")
            InfoRow(if (isBicycleRecommendation) "Carga / esforço" else "Carga do motor", rec.engineLoadPercent?.let { "${formatNumber(it)} %" } ?: "—")
            Text("Motivo: ${rec.reasonPt}", style = MaterialTheme.typography.bodyLarge)
            if (rec.associatedCurveId != null) {
                Text("Associada à aproximação de curva.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
        Text(
            "Recomendações apenas informativas; nunca são enviados comandos à transmissão. Em curva apertada, prepare a mudança antes da entrada.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (isSim) StatusBadge("SIMULAÇÃO", Color(0xFFFFB300))
        // Manual gear selection for vehicles without an observable gear signal (not applicable to bicycles).
        val bicycleMode = rec?.suggestedChainringTooth != null
        if (bicycleMode) {
            Text(
                "Recomendação de bicicleta baseada nos dentes do prato/cassete configurados na Garagem, no tipo de bicicleta, na velocidade e na inclinação do terreno.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            val override = vm.nav.manualGearOverride()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.setManualGear(((override ?: currentGear ?: 3) - 1).coerceIn(1, 10)) }) { Text("− Mudança") }
                OutlinedButton(onClick = { vm.setManualGear(((override ?: currentGear ?: 3) + 1).coerceIn(1, 10)) }) { Text("+ Mudança") }
                OutlinedButton(onClick = { vm.setManualGear(null) }) { Text("Auto (OBD)") }
            }
            Text(
                if (override != null) "Mudança indicada manualmente: $override.ª (usada para sugestões)." else "Mudança obtida do veículo (OBD/extensão) quando disponível. Sem OBD, o modelo do veículo recomenda com base na velocidade, inclinação e carga.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun DashboardScreen(vm: AppViewModel, modifier: Modifier = Modifier, onNavigate: (AppSection) -> Unit = {}) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val navUi by vm.navUi.collectAsStateWithLifecycle()
    val speedState by vm.speedState.collectAsStateWithLifecycle()
    val samples by vm.samples.collectAsStateWithLifecycle()
    val obdStatus by vm.obdStatus.collectAsStateWithLifecycle()
    val adapterInfo by vm.adapterInfo.collectAsStateWithLifecycle()
    val simulation by vm.simulationActive.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }
    val hasLocation = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    ScreenColumn(modifier) {
        val sourceLabel = when {
            simulation -> "SIMULAÇÃO"
            speedState.activeSource == SpeedSource.OBD -> "OBD"
            speedState.activeSource == SpeedSource.GPS -> "GPS"
            else -> "sem velocidade"
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            SpeedGauge(
                speedKmh = speedState.activeSpeedKmh, sourceLabel = sourceLabel, maxSpeedKmh = 180.0,
                sublabel = when {
                    speedState.fallbackReason == "OBD_NOT_CONNECTED_FALLBACK_GPS" -> "OBD ausente — a usar GPS"
                    speedState.fallbackReason == "OBD_SPEED_UNAVAILABLE_FALLBACK_GPS" -> "OBD indisponível — a usar GPS"
                    speedState.fallbackReason == "GPS_SPEED_UNAVAILABLE_FALLBACK_OBD" -> "GPS indisponível — a usar OBD"
                    speedState.discrepancy -> "Discrepância OBD/GPS: ${formatNumber(speedState.discrepancyKmh, 1)} km/h"
                    else -> null
                },
            )
        }
        if (speedState.discrepancy) {
            SectionCard(title = null) {
                Text(
                    "Os valores de velocidade OBD e GPS diferem (${formatNumber(speedState.obdSpeedKmh, 1)} vs ${formatNumber(speedState.gpsSpeedKmh, 1)} km/h). Fonte ativa: ${speedState.activeSource.name}.",
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error,
                )
            }
        }
        if (!hasLocation) {
            SectionCard(title = null) {
                Text("A localização é necessária para navegar, analisar a estrada e gravar viagens. Nada é enviado para servidores.", style = MaterialTheme.typography.bodyLarge)
                Button(onClick = {
                    permissionLauncher.launch(
                        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.POST_NOTIFICATIONS),
                    )
                }) { Text("Conceder permissões") }
            }
        }
        val order = settings.widgetOrder.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val profile = navUi.profileName
        for (widget in order) {
            when (widget) {
                "speed" -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val limit = navUi.analysis?.let { a -> navUi.progress?.let { p -> a.speedLimitAt(p.progressMeters) } }
                    MetricTile("Velocidade", speedState.activeSpeedKmh?.let { formatNumber(it) } ?: "—", Modifier.weight(1f), unit = "km/h", badge = sourceLabel)
                    MetricTile("Limite da via", limit?.let { formatNumber(it) } ?: "—", Modifier.weight(1f), unit = if (limit != null) "km/h" else null, supporting = if (limit == null) "Desconhecido no mapa" else null)
                }
                "limit" -> { /* merged with speed widget when ordered */ }
                "navigation" -> SectionCard(title = "Navegação") {
                    val progress = navUi.progress
                    val snapshot = navUi.snapshot
                    InfoRow("Instrução", progress?.nextManeuver?.instruction ?: if (navUi.active) "Siga em frente" else "Sem navegação ativa", emphasize = true)
                    InfoRow("Distância à próxima manobra", formatDistance(progress?.distanceToNextManeuverMeters))
                    InfoRow("Perfil de condução", profile.ifBlank { "—" })
                    InfoRow("Estado", if (navUi.active) (if (navUi.offlineMode) "Ativo (offline)" else "Ativo") else "Inativo")
                    InfoRow("Distância restante", formatDistance(progress?.distanceRemainingMeters ?: navUi.route?.distanceMeters))
                    val remaining = progress?.distanceRemainingMeters ?: navUi.route?.distanceMeters
                    val eta = if (navUi.active && navUi.route != null && remaining != null) {
                        val frac = (remaining / navUi.route!!.distanceMeters.coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
                        container(vm, navUi.route!!.durationSeconds * frac)
                    } else null
                    InfoRow("Chegada estimada", eta?.let { formatClock(System.currentTimeMillis() + (it * 1000).toLong()) } ?: "—")
                    if (snapshot.lastAnnouncementText != null) Text("Último aviso: ${snapshot.lastAnnouncementText}", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
                }
                "next_curve" -> {
                    val next = navUi.snapshot.nextCurve
                    SectionCard(title = "Próxima curva") {
                        if (next == null) Text(if (navUi.active) "Sem curvas próximas na rota." else "Inicie a navegação para ver a próxima curva.", style = MaterialTheme.typography.bodyLarge)
                        else {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                StatusBadge(curveCategoryLabel(next.category), MaterialTheme.colorScheme.primary)
                                Text(if (next.direction == com.roadcopilot.curve.CurveDirection.RIGHT) "à direita" else "à esquerda", style = MaterialTheme.typography.titleLarge)
                            }
                            InfoRow("Distância à entrada", if (next.insideCurve) "Dentro da curva" else formatDistance(next.distanceToEntryMeters), emphasize = true)
                            InfoRow("Raio mínimo estimado", "${formatNumber(next.minRadiusMeters, 0)} m")
                        }
                    }
                }
                "next_hazard" -> {
                    val hazard = navUi.snapshot.nextHazard
                    SectionCard(title = "Próximo perigo") {
                        if (hazard == null) Text(if (navUi.active) "Sem perigos identificados à frente." else "Inicie a navegação para ver perigos próximos.", style = MaterialTheme.typography.bodyLarge)
                        else {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                StatusBadge(if (hazard.explicitlyMapped) "Mapeado no OSM" else "Inferido", if (hazard.explicitlyMapped) MaterialTheme.colorScheme.primary else Color(0xFFFFB300))
                                Text(hazard.type.name.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleMedium)
                            }
                            InfoRow("Distância", formatDistance(hazard.distanceMeters), emphasize = true)
                            InfoRow("Severidade", hazard.severity)
                        }
                    }
                }
                "gear" -> GearAdvisorCard(vm)
                "obd" -> SectionCard(title = "Ligação OBD-II") {
                    val statusText = when (val s = obdStatus) {
                        is ObdConnectionStatus.Connected -> "Ligado — ${s.adapter.identifier}"
                        is ObdConnectionStatus.Connecting -> "A ligar…"
                        is ObdConnectionStatus.Initializing -> "A inicializar adaptador…"
                        is ObdConnectionStatus.Reconnecting -> "A religar (tentativa ${s.attempt}): ${s.reason}"
                        is ObdConnectionStatus.Failed -> "Falhou: ${s.reason}"
                        ObdConnectionStatus.Disconnected -> "Desligado"
                    }
                    InfoRow("Estado", statusText, emphasize = true)
                    adapterInfo?.let { InfoRow("Protocolo", it.protocolName ?: "—") }
                    InfoRow("Parâmetros suportados", "${vm.samples.value.count { it.value.status == TelemetryStatus.AVAILABLE && !it.value.estimated }}")
                    if (simulation) Text("Adaptador simulado (modo de programador). Os valores não provêm de um veículo real.", style = MaterialTheme.typography.bodyMedium, color = Color(0xFFFFB300))
                    if (samples[ParameterId.ENGINE_RPM]?.status == TelemetryStatus.STALE) Text("Amostras OBD desatualizadas (STALE).", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                }
                "gps_accuracy" -> SectionCard(title = "Precisão e contexto") {
                    InfoRow("Precisão GPS", navUi.progress?.let { "—" } ?: "—")
                    InfoRow("Fonte de velocidade", speedState.activeSource.name)
                    InfoRow("Confiança do map matching", navUi.progress?.let { "${(it.confidence * 100).toInt()} % (${it.status.name})" } ?: "—")
                    InfoRow("Sinal GPS", if (navUi.progress?.gpsLost == true) "Perdido — posição estimada" else if (navUi.active) "OK" else "—")
                    InfoRow("Curvas à frente", navUi.snapshot.curvesAheadCount.toString())
                }
                "trip_distance" -> SectionCard(title = "Viagem atual") {
                    InfoRow("Distância percorrida", formatDistance(navUi.progress?.let { navUi.route?.distanceMeters?.minus(it.distanceRemainingMeters) }))
                    InfoRow("Consumo médio (estimado)", formatConsumption(vm.averageConsumption.collectAsStateWithLifecycle().value, settings.consumptionUnit))
                    InfoRow("Combustível usado (estimado)", vm.tripFuelLiters.collectAsStateWithLifecycle().value?.let { "${formatNumber(it, 2)} L" } ?: "—")
                    navUi.tripId?.let { InfoRow("Viagem", it) }
                }
                "eta" -> { /* included in navigation card */ }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            Button(onClick = { onNavigate(AppSection.MAP) }, modifier = Modifier.weight(1f)) { Text("Ir para o mapa") }
            OutlinedButton(onClick = { onNavigate(AppSection.VEHICLE) }, modifier = Modifier.weight(1f)) { Text("Dashboard do veículo") }
        }
        Spacer(Modifier.height(4.dp))
        AttributionFooter("Mapas e dados © OpenStreetMap contributors · ODbL 1.0")
    }
}

private fun container(vm: AppViewModel, seconds: Double): Double = seconds.coerceAtLeast(0.0)
