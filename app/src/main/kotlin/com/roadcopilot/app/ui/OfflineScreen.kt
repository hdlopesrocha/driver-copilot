package com.roadcopilot.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.roadcopilot.app.AppViewModel
import com.roadcopilot.database.OfflineDownloadTaskEntity
import com.roadcopilot.database.OfflineRegionEntity
import com.roadcopilot.database.RouteEntity
import com.roadcopilot.design.SectionCard
import com.roadcopilot.design.StatusBadge
import com.roadcopilot.geo.BoundingBox
import com.roadcopilot.network.Place
import com.roadcopilot.offlinemaps.CreateRegionRequest
import com.roadcopilot.offlinemaps.OfflineRegionManager
import com.roadcopilot.offlinemaps.TileSources

@Composable
fun OfflineScreen(vm: AppViewModel, modifier: Modifier = Modifier) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val regions by vm.offlineRegions.collectAsStateWithLifecycle()
    val savedRoutes by vm.savedRoutes.collectAsStateWithLifecycle()
    val plan by vm.regionPlan.collectAsStateWithLifecycle()
    val busy by vm.regionBusy.collectAsStateWithLifecycle()
    val searchResults by vm.searchResults.collectAsStateWithLifecycle()
    val searching by vm.searching.collectAsStateWithLifecycle()
    val navUi by vm.navUi.collectAsStateWithLifecycle()

    var mode by rememberSaveable { mutableStateOf(0) }
    var name by rememberSaveable { mutableStateOf("") }
    var includeTiles by rememberSaveable { mutableStateOf(true) }
    var maxZoom by rememberSaveable { mutableFloatStateOf(14f) }
    var radiusKm by rememberSaveable { mutableFloatStateOf(5f) }
    var corridorBuffer by rememberSaveable { mutableFloatStateOf(200f) }
    var query by rememberSaveable { mutableStateOf("") }
    var selectedPlace by remember { mutableStateOf<Place?>(null) }
    val tileSource = remember(settings.tileSourceId, settings.customTileUrlTemplate, settings.customTileOfflineAllowed) { TileSources.resolve(settings) }
    val currentLocation = remember { vm.container.locationProvider.lastKnownFix()?.point }
    val nationalPack = regions.firstOrNull { it.regionType == "NATIONAL" }

    val box: BoundingBox? = when (mode) {
        0 -> currentLocation?.let { BoundingBox.around(it, radiusKm * 1000.0) }
        1 -> selectedPlace?.let { it.boundingBox ?: BoundingBox.around(it.point, 5_000.0) }
        else -> null
    }
    val plannedRoute = navUi.route ?: navUi.plannedRoutes.firstOrNull()
    val request: CreateRegionRequest? = when (mode) {
        0, 1 -> box?.let {
            CreateRegionRequest(
                name = name.ifBlank { "Região ${formatDate(System.currentTimeMillis())}" }, boundingBox = it,
                includeMapTiles = includeTiles, requestedMinZoom = 8, requestedMaxZoom = maxZoom.toInt(), tileSourceId = tileSource.id,
            )
        }
        else -> plannedRoute?.let {
            CreateRegionRequest(
                name = name.ifBlank { "Corredor para ${navUi.destinationName ?: "a rota planeada"}" }, includeMapTiles = includeTiles,
                requestedMinZoom = 8, requestedMaxZoom = maxZoom.toInt(), tileSourceId = tileSource.id,
                corridorRouteGeometry = it.geometry, corridorBufferMeters = corridorBuffer.toDouble(),
            )
        }
    }
    LaunchedEffect(request) { if (request != null) runCatching { vm.planRegion(request) } }

    ScreenColumn(modifier) {
        SectionCard(title = "Fonte de mapas") {
            InfoRow("Fonte", tileSource.displayName, emphasize = true)
            InfoRow("Descarga offline permitida", if (tileSource.offlineDownloadAllowed) "Sim" else "Não")
            InfoRow("Limites por descarga", "${tileSource.maxTilesPerDownload} tiles · ${OfflineRegionManager.formatBytes(tileSource.maxBytesPerDownload)}")
            InfoRow("Atribuição", tileSource.attribution)
            Text(
                "O servidor público de tiles da OpenStreetMap não é utilizado. A fonte predefinida (OpenFreeMap) permite descargas iniciadas pelo utilizador dentro dos limites acima; outras fontes personalizadas só permitem offline se confirmar que o fornecedor o autoriza nas Definições.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionCard(title = "Mapa de Portugal inteiro (pacote nacional)") {
            Text(
                "Pacote offline próprio gerado a partir do extrato oficial de Portugal (Geofabrik/OSM): inclui a rede rodoviária classificada (autoestradas, itinerários principais/complementares e estradas regionais), análise de curvas/perigos e um mapa base vetorial simplificado. Não usa Overpass nem os limites por descarga da OpenFreeMap. Ruas locais detalhadas continuam disponíveis nas regiões/corredores.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            InfoRow("Fonte", "Geofabrik Portugal (OSM) · ODbL 1.0")
            val nationalStatus = when (nationalPack?.downloadStatus) {
                null -> "Não descarregado"; "QUEUED" -> "Na fila"; "DOWNLOADING" -> "A descarregar"
                "COMPLETED" -> "Instalado"; "FAILED" -> "Falhou"; "CANCELLED" -> "Cancelado"; else -> nationalPack.downloadStatus
            }
            InfoRow("Estado", nationalStatus, emphasize = nationalPack?.downloadStatus == "COMPLETED")
            nationalPack?.errorMessage?.let { Text("Erro: $it", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            val nationalDownloading = nationalPack?.downloadStatus in setOf("QUEUED", "DOWNLOADING")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (nationalPack?.downloadStatus == "COMPLETED") {
                    OutlinedButton(onClick = { vm.updateRegion(nationalPack.regionId) }, enabled = !busy && !nationalDownloading) { Text("Atualizar pacote nacional") }
                } else {
                    Button(onClick = { vm.downloadNationalPack() }, enabled = !busy && !nationalDownloading) {
                        Text(if (busy || nationalDownloading) "A descarregar…" else if (nationalPack?.downloadStatus == "FAILED") "Tentar novamente" else "Descarregar Portugal inteiro")
                    }
                }
                if (nationalDownloading && nationalPack != null) {
                    OutlinedButton(onClick = { vm.cancelRegion(nationalPack.regionId) }) { Text("Cancelar") }
                }
            }
            Text(
                "Os limites de 1 500 km² e 3 000 tiles não se aplicam a este pacote. O progresso detalhado aparece em Regiões descarregadas.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionCard(title = "Descarregar região") {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = mode == 0, onClick = { mode = 0 }, label = { Text("Área à volta de mim") })
                FilterChip(selected = mode == 1, onClick = { mode = 1 }, label = { Text("Local / cidade / país") })
                FilterChip(selected = mode == 2, onClick = { mode = 2 }, label = { Text("Corredor da rota") })
            }
            OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Nome da região") }, modifier = Modifier.fillMaxWidth())
            if (mode == 0) {
                if (currentLocation == null) Text("Posição atual desconhecida. Ative a localização ou use a pesquisa/mapa de uma região.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
                Text("Raio: ${formatNumber(radiusKm.toDouble(), 0)} km${currentLocation?.let { " · centro ${formatNumber(it.latitude, 3)}, ${formatNumber(it.longitude, 3)}" } ?: ""}", style = MaterialTheme.typography.bodyLarge)
                Slider(value = radiusKm, onValueChange = { radiusKm = it }, valueRange = 1f..25f)
                if (radiusKm > 12f) Text("Áreas grandes podem exceder o limite de tiles do fornecedor; o zoom máximo será reduzido automaticamente ou a descarga será recusada.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (mode == 1) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("País, cidade ou local (pesquisa explícita)") }, modifier = Modifier.weight(1f))
                    Button(onClick = { vm.search(query) }, enabled = query.isNotBlank() && !searching) { Text(if (searching) "…" else "Procurar") }
                }
                searchResults.take(5).forEach { place ->
                    TextButton(onClick = { selectedPlace = place; if (name.isBlank()) name = place.displayName.substringBefore(",").take(32); vm.clearSearch() }) {
                        Text(place.displayName.take(80) + if (place.boundingBox != null) " (${formatNumber(place.boundingBox!!.areaSquareKm(), 0)} km²)" else "")
                    }
                }
                val place = selectedPlace
                Text(
                    if (place == null) "Pesquise e selecione um local. Para países inteiros a área é normalmente demasiado grande para dados de estrada: selecione uma cidade/região ou use o corredor da rota." else "Selecionado: ${place.displayName.take(80)}",
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            if (mode == 2) {
                if (plannedRoute == null) Text("Calcule primeiro uma rota no ecrã Navegação. O corredor inclui a rota, a rede rodoviária, análise de curvas/perigos e os tiles da área envolvente.", style = MaterialTheme.typography.bodyLarge)
                else {
                    InfoRow("Rota", "${navUi.destinationName ?: "planeada"} · ${formatDistance(plannedRoute.distanceMeters)}")
                    Text("Largura para cada lado da rota: ${formatNumber(corridorBuffer.toDouble(), 0)} m", style = MaterialTheme.typography.bodyLarge)
                    Slider(value = corridorBuffer, onValueChange = { corridorBuffer = it }, valueRange = 50f..500f)
                    Text("O corredor cobre a rota planeada e uma faixa para cada lado, permitindo pequenos desvios. Alternativas não são descarregadas automaticamente.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Switch(checked = includeTiles, onCheckedChange = { includeTiles = it })
                Text("Incluir mapas vetoriais (tiles, estilo, glifos, POIs)", style = MaterialTheme.typography.bodyLarge)
            }
            Text("Zoom máximo pretendido: ${maxZoom.toInt()}", style = MaterialTheme.typography.bodyLarge)
            Slider(value = maxZoom, onValueChange = { maxZoom = it }, valueRange = 10f..16f, steps = 5)
            Text(
                "Cada região inclui sempre a rede rodoviária real (estradas, sentidos, restrições de acesso, POIs e restrições de viragem) e o grafo de encaminhamento local, além de dados para análise de curvas e perigos. Os tiles são opcionais e dependem da política da fonte.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            val currentPlan = plan
            if (request == null) {
                Text("Defina a área para ver a estimativa de descarga.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (currentPlan != null) {
                InfoRow("Tipo", if (currentPlan.regionType == "CORRIDOR") "Corredor de rota" else "Área retangular")
                InfoRow("Tiles estimados", if (currentPlan.tilesIncluded) "${currentPlan.tileCount} (zoom até ${currentPlan.effectiveMaxZoom})" else "Não incluídos")
                InfoRow("Tamanho estimado", "≈ ${OfflineRegionManager.formatBytes(currentPlan.estimatedTotalBytes)} (tiles ${OfflineRegionManager.formatBytes(currentPlan.estimatedTileBytes)} + estradas ${OfflineRegionManager.formatBytes(currentPlan.estimatedRoadBytes)})")
                InfoRow("Armazenamento disponível", OfflineRegionManager.formatBytes(currentPlan.availableStorageBytes))
                InfoRow("Duração estimada", OfflineRegionManager.formatDurationSeconds(currentPlan.estimatedTotalBytes / 250_000.0) + " (aprox., ligação variável)")
                currentPlan.warningsPt.forEach { Text("Aviso: $it", style = MaterialTheme.typography.bodyMedium, color = Color(0xFFB300)) }
                currentPlan.errorPt?.let { Text("Não é possível descarregar: $it", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error) }
                Button(onClick = { vm.createRegion(request) }, enabled = currentPlan.errorPt == null && !busy) { Text(if (busy) "A criar…" else "Descarregar região") }
            }
        }

        SectionCard(title = "Regiões descarregadas (${regions.size})") {
            if (regions.isEmpty()) Text("Ainda não existem regiões descarregadas. Também pode guardar uma rota (abaixo) para navegar offline sem descarregar uma região inteira.", style = MaterialTheme.typography.bodyLarge)
            regions.forEach { region -> RegionCard(vm, region) }
        }

        SectionCard(title = "Rotas guardadas para navegação offline (${savedRoutes.size})") {
            if (savedRoutes.isEmpty()) Text("As rotas calculadas com sucesso ficam guardadas com o seu instantâneo (geometria, instruções, dados OSM e elevação quando disponível) para reanálise e navegação sem Internet.", style = MaterialTheme.typography.bodyLarge)
            savedRoutes.take(15).forEach { route -> SavedRouteCard(vm, route) }
        }

        SectionCard(title = "Atualizações e comportamento offline") {
            InfoRow("Atualização automática por Wi-Fi", if (settings.autoUpdateRegionsOnWifi) "Ativada" else "Desativada")
            OutlinedButton(onClick = { vm.enqueueRegionAutoUpdates() }) { Text("Procurar atualizações agora") }
            Text(
                "Dados com mais de 90 dias são assinalados como desatualizados. Sem Internet: o GPS, o guia na rota guardada ou calculada localmente, a análise de curvas e perigos com os dados descarregados, o TTS (se a voz instalada funcionar offline), o OBD, o assistente de mudanças e o registo de viagens continuam a funcionar. " +
                    "As pesquisas de locais, a elevação online e os tiles não descarregados ficam indisponíveis e são indicados como tal.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RegionCard(vm: AppViewModel, region: OfflineRegionEntity) {
    val tasks by remember(region.regionId) { vm.container.offlineRegionManager.observeTasks(region.regionId) }.collectAsStateWithLifecycle(initialValue = emptyList())
    var confirmDelete by rememberSaveable(region.regionId) { mutableStateOf(false) }
    val now = System.currentTimeMillis()
    val outdated = OfflineRegionManager.isOutdated(region, now)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(region.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            StatusBadge(
                when (region.downloadStatus) {
                    "COMPLETED" -> "Concluída"; "DOWNLOADING" -> "A descarregar"; "QUEUED" -> "Na fila"; "PAUSED" -> "Em pausa"
                    "FAILED" -> "Falhou"; "CANCELLED" -> "Cancelada"; else -> region.downloadStatus
                },
                when (region.downloadStatus) {
                    "COMPLETED" -> Color(0xFF39D98A); "FAILED" -> MaterialTheme.colorScheme.error; "PAUSED", "CANCELLED" -> Color(0xFFB300); else -> MaterialTheme.colorScheme.primary
                },
            )
        }
        Text(
            "${when (region.regionType) { "CORRIDOR" -> "Corredor"; "NATIONAL" -> "Pacote nacional"; else -> "Área" }} · ${formatNumber(region.south, 3)} a ${formatNumber(region.north, 3)}, ${formatNumber(region.west, 3)} a ${formatNumber(region.east, 3)}",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val mapLabel = if (region.regionType == "NATIONAL") {
            when (region.mapDataStatus) { "COMPLETED" -> "Mapa base offline próprio"; "DOWNLOADING" -> "A instalar"; "QUEUED" -> "Na fila"; "FAILED" -> "Falhou"; "CANCELLED" -> "Cancelado"; else -> region.mapDataStatus }
        } else {
            when (region.mapDataStatus) { "COMPLETED" -> "Descarregados"; "DOWNLOADING" -> "A descarregar"; "QUEUED" -> "Na fila"; "PAUSED" -> "Em pausa"; "NOT_REQUESTED" -> "Não incluídos"; "FAILED" -> "Falharam"; "CANCELLED" -> "Cancelados"; else -> region.mapDataStatus }
        }
        InfoRow("Mapas vetoriais", mapLabel)
        InfoRow("Dados rodoviários / grafo", when (region.routingDataStatus) { "COMPLETED" -> "Prontos"; "PENDING" -> "Pendentes"; "CORRUPTED" -> "Corrompidos"; else -> region.routingDataStatus })
        InfoRow("Análise rodoviária offline", region.roadAnalysisStatus)
        InfoRow("Integridade", region.integrityStatus)
        if (region.regionType == "NATIONAL") InfoRow("Segmentos dirigidos", "${region.roadSegmentCount} · mapa base próprio")
        else InfoRow("Tiles / segmentos", "${region.tileCount} tiles · ${region.roadSegmentCount} segmentos dirigidos")
        InfoRow("Armazenamento", OfflineRegionManager.formatBytes(region.storageSizeBytes))
        InfoRow("Versão dos dados", region.dataVersion)
        InfoRow("Descarregada / atualizada", "${region.downloadDate?.let(::formatDate) ?: "—"} / ${region.lastUpdate?.let(::formatDate) ?: "—"}")
        InfoRow("Fonte / licença", "${region.source} · ${region.license} · zoom ${region.minZoom}–${region.maxZoom}")
        if (region.graphChecksum != null) Text("SHA-256 do grafo: ${region.graphChecksum!!.take(16)}…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (outdated) Text("Dados com mais de 90 dias — podem estar desatualizados. Atualize a região quando tiver ligação.", style = MaterialTheme.typography.bodyLarge, color = Color(0xFFB300))
        region.errorMessage?.let { Text("Erro: $it", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error) }
        if (tasks.isNotEmpty()) {
            Text("Tarefas de descarga", style = MaterialTheme.typography.titleMedium)
            tasks.forEach { t -> TaskRow(t) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (region.regionType == "NATIONAL") {
                when (region.downloadStatus) {
                    "QUEUED", "DOWNLOADING" -> OutlinedButton(onClick = { vm.cancelRegion(region.regionId) }) { Text("Cancelar") }
                    "PAUSED" -> Button(onClick = { vm.resumeRegion(region.regionId) }) { Text("Retomar") }
                    "FAILED" -> {
                        Button(onClick = { vm.retryRegion(region.regionId) }) { Text("Tentar novamente") }
                        OutlinedButton(onClick = { vm.cancelRegion(region.regionId) }) { Text("Cancelar") }
                    }
                    "COMPLETED" -> OutlinedButton(onClick = { vm.updateRegion(region.regionId) }) { Text("Atualizar") }
                }
            } else {
                when (region.downloadStatus) {
                    "QUEUED", "DOWNLOADING" -> {
                        OutlinedButton(onClick = { vm.pauseRegion(region.regionId) }) { Text("Pausar") }
                        OutlinedButton(onClick = { vm.cancelRegion(region.regionId) }) { Text("Cancelar") }
                    }
                    "PAUSED" -> {
                        Button(onClick = { vm.resumeRegion(region.regionId) }) { Text("Retomar") }
                        OutlinedButton(onClick = { vm.cancelRegion(region.regionId) }) { Text("Cancelar") }
                    }
                    "FAILED" -> {
                        Button(onClick = { vm.retryRegion(region.regionId) }) { Text("Tentar novamente") }
                        OutlinedButton(onClick = { vm.cancelRegion(region.regionId) }) { Text("Cancelar") }
                    }
                    "COMPLETED" -> OutlinedButton(onClick = { vm.updateRegion(region.regionId) }) { Text("Atualizar") }
                }
            }
            OutlinedButton(onClick = { confirmDelete = true }) { Text("Eliminar") }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Eliminar região?") },
            text = { Text("Serão removidos os dados rodoviários, o grafo, os tiles offline e o histórico de descarga de \"${region.name}\". As rotas guardadas não são afetadas.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; vm.deleteRegion(region.regionId) }) { Text("Eliminar", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun TaskRow(task: OfflineDownloadTaskEntity) {
    Column {
        val taskLabel = when (task.downloadType) {
            "NATIONAL_PACK" -> "Pacote nacional (descarga e instalação)"
            "ROAD_DATA" -> "Dados rodoviários"
            "GRAPH_BUILD" -> "Construção do grafo"
            "MAP_PACK" -> "Mapas vetoriais"
            else -> task.downloadType
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(taskLabel, style = MaterialTheme.typography.bodyLarge)
            Text("${task.status.lowercase()} · ${task.progress}%", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LinearProgressIndicator(progress = { task.progress / 100f }, modifier = Modifier.fillMaxWidth())
        if (task.errorMessage != null) Text(task.errorMessage!!, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun SavedRouteCard(vm: AppViewModel, route: RouteEntity) {
    val navUi by vm.navUi.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Text(route.destinationName ?: route.name ?: "Rota", style = MaterialTheme.typography.titleMedium)
        Text("${formatDistance(route.distanceMeters)} · ${formatDuration(route.durationSeconds)} · ${route.providerId} · ${formatDate(route.createdAt)}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusBadge(if (route.isOfflineCapable) "Instantâneo offline disponível" else "Sem instantâneo offline", if (route.isOfflineCapable) Color(0xFF39D98A) else Color(0xFFB300))
            StatusBadge(if (route.avoidTolls) "Sem portagens" else "Preferências padrão", MaterialTheme.colorScheme.primary)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.startSavedRoute(route) }, enabled = !navUi.active && route.isOfflineCapable) { Text("Iniciar offline") }
            OutlinedButton(onClick = { vm.deleteSavedRoute(route) }, enabled = !navUi.active) { Text("Eliminar") }
        }
    }
}
