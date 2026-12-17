package com.roadcopilot.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.roadcopilot.app.AppViewModel
import com.roadcopilot.database.ObdConnectionEventEntity
import com.roadcopilot.database.TripCurveRecordEntity
import com.roadcopilot.database.TripEntity
import com.roadcopilot.database.TripEventEntity
import com.roadcopilot.design.SectionCard
import com.roadcopilot.design.StatusBadge
import com.roadcopilot.trip.ProfileComparisonEngine
import com.roadcopilot.profile.ProfileType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.contentOrNull
import java.util.Locale

private data class TrackPoint(val lat: Double, val lon: Double, val speed: Double?)

private fun parseTrack(jsonText: String?): List<TrackPoint> {
    if (jsonText.isNullOrBlank()) return emptyList()
    return runCatching {
        (Json.parseToJsonElement(jsonText) as JsonArray).mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val lat = o["lat"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val lon = o["lon"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            TrackPoint(lat, lon, o["speedKmh"]?.jsonPrimitive?.doubleOrNull)
        }
    }.getOrDefault(emptyList())
}

private fun parseDistribution(jsonText: String?): List<Pair<String, Long>> {
    if (jsonText.isNullOrBlank()) return emptyList()
    return runCatching {
        (Json.parseToJsonElement(jsonText) as JsonArray).mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val label = o["label"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val ms = o["durationMs"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            label to ms
        }
    }.getOrDefault(emptyList())
}

@Composable
fun TripsScreen(vm: AppViewModel, modifier: Modifier = Modifier) {
    val trips by vm.trips.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = trips.firstOrNull { it.id == selectedId }

    ScreenColumn(modifier) {
        SectionCard(title = "Viagens registadas (${trips.size})") {
            if (trips.isEmpty()) Text("Ainda não existem viagens registadas. Ative o registo de viagens nas Definições e inicie a navegação.", style = MaterialTheme.typography.bodyLarge)
            trips.take(30).forEach { trip ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { selectedId = if (selectedId == trip.id) null else trip.id },
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text(formatDate(trip.startedAt), style = MaterialTheme.typography.titleMedium)
                        Text("${formatDistance(trip.distanceMeters)} · ${formatDuration(trip.totalDurationMs / 1000.0)} · ${trip.curveCount} curvas · ${trip.hazardCount} perigos", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(formatConsumption(trip.averageConsumptionL100, settings.consumptionUnit), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        if (selected != null) {
            TripDetail(vm, selected, trips, settings.consumptionUnit, settings.temperatureUnit)
        }
        SectionCard(title = "Comparação entre perfis de condução") {
            val comparison = remember(trips) {
                val typeByProfile = HashMap<String, ProfileType>()
                val reports = trips.map { t ->
                    val segments = ArrayList<com.roadcopilot.trip.ProfileSegment>()
                    t.profileSegmentsJson?.let { raw ->
                        runCatching {
                            (Json.parseToJsonElement(raw) as JsonArray).mapNotNull { it as? JsonObject }.forEach { o ->
                                val id = o["profileId"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                                val type = o["profileType"]?.jsonPrimitive?.contentOrNull?.let { runCatching { ProfileType.valueOf(it) }.getOrNull() }
                                val startAt = o["startedAtMillis"]?.jsonPrimitive?.longOrNull ?: 0L
                                val endAt = o["endedAtMillis"]?.jsonPrimitive?.longOrNull
                                segments.add(com.roadcopilot.trip.ProfileSegment(id, type, startAt, endAt))
                                if (type != null) typeByProfile[id] = type
                            }
                        }
                    }
                    val dominant = segments.maxByOrNull { (it.endedAtMillis ?: Long.MAX_VALUE) - it.startedAtMillis }
                    val activeId = dominant?.profileId ?: t.activeProfileId ?: ""
                    com.roadcopilot.trip.TripReport(
                        tripId = t.id, vehicleId = t.vehicleId, routeId = t.routeId, startedAtMillis = t.startedAt, endedAtMillis = t.endedAt,
                        totalDurationMs = t.totalDurationMs, movingDurationMs = t.movingDurationMs, distanceMeters = t.distanceMeters,
                        averageSpeedKmh = t.averageSpeedKmh, maxSpeedKmh = t.maxSpeedKmh, fuelConsumedLiters = t.fuelConsumedLiters,
                        averageConsumptionL100 = t.averageConsumptionL100, fuelCost = t.fuelCost, fuelPricePerLiter = null,
                        elevationGainMeters = t.elevationGainMeters, elevationLossMeters = t.elevationLossMeters, curveCount = t.curveCount,
                        curvesByCategory = emptyMap(), curveRecords = emptyList(), hazardCount = t.hazardCount, events = emptyList(),
                        averageRpm = t.averageRpm, highRpmDurationMs = t.highRpmDurationMs, gearChanges = t.gearChanges,
                        recommendedGearChanges = t.recommendedGearChanges, activeProfileId = activeId,
                        profileSegments = segments, speedDistribution = emptyList(),
                        smoothness = com.roadcopilot.trip.DrivingSmoothness(null, t.brakingEvents, t.accelerationEvents, 0, 0.0, t.distanceMeters >= 5000.0),
                        track = emptyList(),
                    )
                }
                ProfileComparisonEngine.compare(reports, typeByProfile)
            }
            if (comparison.stats.isEmpty()) {
                Text("Sem dados suficientes por perfil. Registe viagens com diferentes perfis para comparar.", style = MaterialTheme.typography.bodyLarge)
            } else {
                comparison.stats.forEach { s ->
                    Column {
                        Text("${s.profileType.name} — ${s.tripCount} viagens · ${formatNumber(s.totalDistanceKm, 1)} km", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Consumo médio: ${formatConsumption(s.averageConsumptionL100, settings.consumptionUnit)} · RPM médio: ${formatNumber(s.averageRpm)} · " +
                                "Velocidade média: ${formatNumber(s.averageSpeedKmh, 1)} km/h · Travagens fortes: ${s.hardBrakingEvents} · Acelerações bruscas: ${s.harshAccelerationEvents}",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                comparison.notesPt.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

@Composable
private fun TripDetail(vm: AppViewModel, trip: TripEntity, trips: List<TripEntity>, consumptionUnit: String, temperatureUnit: String) {
    val dao = vm.container.db.tripDao()
    val events by remember(trip.id) { dao.observeEvents(trip.id) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val curveRecords by remember(trip.id) { dao.observeCurveRecords(trip.id) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val track = remember(trip.id) { parseTrack(trip.trackJson) }
    val distribution = remember(trip.id) { parseDistribution(trip.speedDistributionJson) }
    val previous = trips.filter { it.startedAt < trip.startedAt }.maxByOrNull { it.startedAt }
    val replays by vm.replays.collectAsStateWithLifecycle()
    val selectedReplay by vm.selectedReplay.collectAsStateWithLifecycle()
    val replayMeta = replays.firstOrNull { it.tripId == trip.id }
    LaunchedEffect(trip.id) { vm.clearSelectedReplay() }

    SectionCard(title = "Relatório da viagem — ${formatDate(trip.startedAt)}") {
        InfoRow("Distância total", formatDistance(trip.distanceMeters), emphasize = true)
        InfoRow("Duração total / em movimento", "${formatDuration(trip.totalDurationMs / 1000.0)} / ${formatDuration(trip.movingDurationMs / 1000.0)}")
        InfoRow("Velocidade média / máxima", "${formatNumber(trip.averageSpeedKmh, 1)} / ${formatNumber(trip.maxSpeedKmh, 1)} km/h")
        InfoRow("Combustível consumido (estimado)", trip.fuelConsumedLiters?.let { "${formatNumber(it, 2)} L" } ?: "—")
        InfoRow("Consumo médio (estimado)", formatConsumption(trip.averageConsumptionL100, consumptionUnit))
        InfoRow("Custo estimado", trip.fuelCost?.let { "${formatNumber(it, 2)} €" } ?: "—")
        InfoRow("Desnível ganho / perdido", "${trip.elevationGainMeters?.let { "${formatNumber(it, 0)} m" } ?: "—"} / ${trip.elevationLossMeters?.let { "${formatNumber(it, 0)} m" } ?: "—"}")
        InfoRow("Curvas (total / apertadas)", "${trip.curveCount} / ${trip.sharpCurveCount}")
        InfoRow("Perigos encontrados", trip.hazardCount.toString())
        InfoRow("Travagens fortes / acelerações bruscas", "${trip.brakingEvents} / ${trip.accelerationEvents}")
        InfoRow("RPM médio · tempo em rotação alta", "${formatNumber(trip.averageRpm)} rpm · ${formatDuration(trip.highRpmDurationMs / 1000.0)}")
        InfoRow("Mudanças reais / recomendadas", "${trip.gearChanges} / ${trip.recommendedGearChanges}")
        trip.notes?.let { InfoRow("Notas", it) }
        StatusBadge("Dados de consumo/autonomia são estimativas quando assinalados", MaterialTheme.colorScheme.primary)
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Incluir esta viagem na aprendizagem", style = MaterialTheme.typography.bodyLarge)
                Text("Ao excluir, as contribuições desta viagem deixam de alimentar o modelo de condução (veículo/perfil) e a memória de estrada não é atualizada com ela.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = !trip.excludedFromLearning, onCheckedChange = { include -> vm.setTripExcludedFromLearning(trip.id, !include) })
        }
    }

    SectionCard(title = "Reprodução 3D da viagem") {
        if (replayMeta == null) {
            Text("Esta viagem não tem reprodução 3D gravada (o registo de viagens ou a gravação de fotogramas estava desativado, ou a viagem é anterior a esta funcionalidade).", style = MaterialTheme.typography.bodyLarge)
        } else {
            Text("${replayMeta.framesLabel()} · elevação: ${replayMeta.elevationSource.lowercase()}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.loadTripReplay(trip.id) }) { Text(if (selectedReplay?.tripId == trip.id) "Recarregar reprodução 3D" else "Carregar reprodução 3D") }
                OutlinedButton(onClick = { vm.deleteTripReplay(trip.id) }) { Text("Eliminar reprodução 3D") }
            }
            if (selectedReplay?.tripId == trip.id) {
                selectedReplay?.let { replay -> Replay3DPlayer(replay) }
            }
        }
    }

    if (track.size >= 2) {
        SectionCard(title = "Mapa da viagem (traçado gravado)") {
            Canvas(modifier = Modifier.fillMaxWidth().height(220.dp)) {
                val minLat = track.minOf { it.lat }; val maxLat = track.maxOf { it.lat }
                val minLon = track.minOf { it.lon }; val maxLon = track.maxOf { it.lon }
                val spanLat = (maxLat - minLat).coerceAtLeast(1e-5); val spanLon = (maxLon - minLon).coerceAtLeast(1e-5)
                val scale = minOf(size.width / spanLon.toFloat(), size.height / spanLat.toFloat()) * 0.9f
                fun project(p: TrackPoint): Offset = Offset(
                    (size.width - spanLon.toFloat() * scale) / 2f + ((p.lon - minLon).toFloat() * scale),
                    (size.height - spanLat.toFloat() * scale) / 2f + ((maxLat - p.lat).toFloat() * scale),
                )
                drawRect(Color(0xFF10161D))
                for (i in 0 until track.size - 1) {
                    val a = project(track[i]); val b = project(track[i + 1])
                    val speed = track[i].speed ?: 0.0
                    val color = when { speed > 110.0 -> Color(0xFFFF5A5F); speed > 80.0 -> Color(0xFFFFB300); else -> Color(0xFF6FE7FF) }
                    drawLine(color, a, b, strokeWidth = 6f, cap = StrokeCap.Round)
                }
                // Curve records are drawn at the start of the track for context.
                if (curveRecords.isNotEmpty()) {
                    val first = project(track.first())
                    drawCircle(Color(0xFFFFB300), radius = 7f, center = first + Offset(0f, -14f))
                }
            }
            Text("Traçado simplificado gravado durante a viagem (cor por velocidade). © OpenStreetMap contributors.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    if (distribution.any { it.second > 0 }) {
        SectionCard(title = "Distribuição de velocidade") {
            val maxMs = distribution.maxOf { it.second }.coerceAtLeast(1L)
            val barColor = MaterialTheme.colorScheme.primary
            distribution.forEach { (label, ms) ->
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("$label km/h", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(80.dp))
                    Box(modifier = Modifier.weight(1f).height(12.dp)) {
                        Canvas(Modifier.fillMaxWidth().height(12.dp)) {
                            drawRoundRect(Color(0xFF24303C))
                            drawRoundRect(barColor, size = size.copy(width = size.width * (ms.toFloat() / maxMs)), cornerRadius = androidx.compose.ui.geometry.CornerRadius(6f, 6f))
                        }
                    }
                    Text(formatDuration(ms / 1000.0), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }

    if (curveRecords.isNotEmpty()) {
        SectionCard(title = "Análise das curvas (${curveRecords.size})") {
            curveRecords.forEach { c: TripCurveRecordEntity ->
                Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusBadge(com.roadcopilot.design.curveCategoryLabel(runCatching { com.roadcopilot.curve.CurveCategory.valueOf(c.category) }.getOrDefault(com.roadcopilot.curve.CurveCategory.MODERATE)), com.roadcopilot.design.curveCategoryColor(runCatching { com.roadcopilot.curve.CurveCategory.valueOf(c.category) }.getOrDefault(com.roadcopilot.curve.CurveCategory.MODERATE)))
                        StatusBadge(if (c.warnedInAdvance) "Avisada antes da entrada" else "Sem aviso prévio registado", if (c.warnedInAdvance) Color(0xFF39D98A) else Color(0xFFFFB300))
                    }
                    Text(
                        "${if (c.direction == "RIGHT") "Direita" else "Esquerda"} · entrada ${formatNumber(c.entrySpeedKmh, 1)} km/h · saída ${formatNumber(c.exitSpeedKmh, 1)} km/h · mínima ${formatNumber(c.minSpeedKmh, 1)} km/h · " +
                            "a_lat máx ${formatNumber(c.maxLateralAccelMps2, 2)} m/s² · travagem antes ${if (c.brakedBeforeEntry) "sim" else "não"} · aceleração após ${if (c.acceleratedAfterExit) "sim" else "não"} · ${formatNumber(c.durationSeconds, 1)} s",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    if (events.isNotEmpty()) {
        SectionCard(title = "Eventos de condução (${events.size})") {
            val grouped = events.groupingBy { it.type }.eachCount()
            Text("Resumo: ${grouped.entries.joinToString(" · ") { "${it.key.lowercase().replace('_', ' ')}: ${it.value}" }}", style = MaterialTheme.typography.bodyLarge)
            events.take(25).forEach { e: TripEventEntity ->
                InfoRow("${formatClock(e.timestampMillis)} · ${e.type.lowercase().replace('_', ' ')}", "${formatNumber(e.value, 1)} ${e.unit} · ${e.severity.lowercase()}")
            }
            Text("Curvas não são classificadas como perigosas apenas por aumento da aceleração lateral. As acelerações derivadas de sensores são estimativas.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    if (previous != null) {
        SectionCard(title = "Comparação com a viagem anterior") {
            InfoRow("Viagem anterior", formatDate(previous.startedAt))
            InfoRow("Δ distância", "${formatNumber((trip.distanceMeters - previous.distanceMeters) / 1000.0, 1)} km")
            InfoRow("Δ velocidade média", "${formatNumber((trip.averageSpeedKmh ?: 0.0) - (previous.averageSpeedKmh ?: 0.0), 1)} km/h")
            InfoRow("Δ consumo médio", if (trip.averageConsumptionL100 != null && previous.averageConsumptionL100 != null) "${formatNumber(trip.averageConsumptionL100!! - previous.averageConsumptionL100!!, 1)} L/100 km" else "—")
            InfoRow("Δ travagens fortes", "${trip.brakingEvents - previous.brakingEvents}")
        }
    }
}

private fun com.roadcopilot.database.TripReplayEntity.framesLabel(): String {
    val km = String.format(Locale.US, "%.2f km", distanceMeters / 1000.0)
    val minutes = ((endedAtMillis - startedAtMillis) / 60000.0)
    return "$km · ${String.format(Locale.US, "%.1f", minutes)} min · ${(endedAtMillis - startedAtMillis) / sampleIntervalMs.coerceAtLeast(1)} fotogramas (aprox.)"
}
