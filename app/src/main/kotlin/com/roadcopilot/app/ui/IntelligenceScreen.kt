package com.roadcopilot.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.roadcopilot.app.AppViewModel
import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.design.SectionCard
import com.roadcopilot.design.StatusBadge
import com.roadcopilot.design.curveCategoryLabel
import com.roadcopilot.intelligence.ConfidenceLevel
import com.roadcopilot.intelligence.EnvironmentalHazard
import com.roadcopilot.intelligence.EnvironmentalHazardType
import com.roadcopilot.intelligence.PredictiveRisk
import com.roadcopilot.intelligence.RiskSeverity
import com.roadcopilot.intelligence.RoadMemoryEntry
import com.roadcopilot.intelligence.RoadMemoryKind
import com.roadcopilot.intelligence.RouteScoreBreakdown
import com.roadcopilot.intelligence.VehicleSystem
import com.roadcopilot.network.WeatherBundle
import com.roadcopilot.vehicle.VehicleConfig
import java.util.Locale
import kotlin.math.roundToInt

private val INTELLIGENCE_TABS = listOf(
    "road" to "Estrada",
    "environment" to "Ambiente",
    "learning" to "Aprendizagem",
    "vehicle" to "Veículo",
    "memory" to "Memória",
    "simulator" to "Simulador",
)

@Composable
private fun ConfirmDialog(
    title: String, text: String, confirmLabel: String, onConfirm: () -> Unit, onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = { onConfirm(); onDismiss() }) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

private fun confidencePt(level: ConfidenceLevel): String = when (level) {
    ConfidenceLevel.HIGH -> "alta"; ConfidenceLevel.MEDIUM -> "média"; ConfidenceLevel.LOW -> "baixa"; ConfidenceLevel.UNKNOWN -> "desconhecida"
}

private fun pct(v: Double): String = "${(v.coerceIn(0.0, 1.0) * 100).roundToInt()}%"

private fun hazardTypePt(type: EnvironmentalHazardType): String = when (type) {
    EnvironmentalHazardType.FOG -> "Nevoeiro"
    EnvironmentalHazardType.REDUCED_VISIBILITY -> "Visibilidade reduzida"
    EnvironmentalHazardType.ICE_POSSIBLE -> "Risco potencial de gelo"
    EnvironmentalHazardType.WATER_ACCUMULATION -> "Acumulação de água"
    EnvironmentalHazardType.AQUAPLANING_RISK -> "Risco de aquaplanagem"
    EnvironmentalHazardType.LATERAL_WIND -> "Vento lateral forte"
    EnvironmentalHazardType.LANDSLIDE_RISK -> "Risco de deslizamento"
    EnvironmentalHazardType.FLOOD_RISK -> "Risco de inundação"
}

private fun riskColor(severity: RiskSeverity): Color = when (severity) {
    RiskSeverity.CRITICAL, RiskSeverity.HIGH -> Color(0xFFFF5A5F)
    RiskSeverity.MODERATE -> Color(0xFFFFB300)
    RiskSeverity.LOW -> Color(0xFF6FE7FF)
}

private fun systemPt(system: VehicleSystem): String = system.labelPt

private fun kindLabel(kind: RoadMemoryKind): String = kind.labelPt

@Composable
fun IntelligenceScreen(vm: AppViewModel, modifier: Modifier = Modifier) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val profile by vm.activeProfile.collectAsStateWithLifecycle()
    val vehicleProfiles by vm.vehicleProfiles.collectAsStateWithLifecycle()
    val learningRows by vm.learningRows.collectAsStateWithLifecycle()
    val calibrationRows by vm.calibrationRows.collectAsStateWithLifecycle()
    val memoryRows by vm.memoryFeatureRows.collectAsStateWithLifecycle()
    val memorySegmentRows by vm.memorySegmentRows.collectAsStateWithLifecycle()
    val live by vm.intelligenceLive.collectAsStateWithLifecycle()
    val risks by vm.predictiveRisks.collectAsStateWithLifecycle()
    val proposal by vm.calibrationProposal.collectAsStateWithLifecycle()
    val simulatorResult by vm.simulatorResult.collectAsStateWithLifecycle()
    val simulatorBusy by vm.simulatorBusy.collectAsStateWithLifecycle()
    val exportText by vm.learningExport.collectAsStateWithLifecycle()
    val navUi by vm.navUi.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current

    var tab by rememberSaveable { mutableStateOf("road") }
    var confirmAction by rememberSaveable { mutableStateOf<String?>(null) }
    var memoryNote by rememberSaveable { mutableStateOf("") }
    var showDismissed by rememberSaveable { mutableStateOf(false) }

    val vehicle = remember(vehicleProfiles, settings.activeVehicleId) {
        vehicleProfiles.firstOrNull()?.let { vm.container.run { it.toConfig() } } ?: VehicleConfig.defaultPetrolManual()
    }
    val learning = remember(learningRows, settings.activeVehicleId, profile.profileId) {
        vm.learningData(settings.activeVehicleId, profile.profileId)
    }
    val advice = remember(learning, vehicle, profile) {
        vm.container.intelligence.driverLearning.advice(settings.activeVehicleId, profile.profileId, profile, vehicle)
    }
    val calibration = remember(calibrationRows, settings.activeVehicleId) { vm.calibrationData(settings.activeVehicleId) }
    val memoryEntries = remember(memoryRows) { vm.container.intelligence.entriesFromEntities(memoryRows) }
    val memorySegments = remember(memorySegmentRows) { vm.container.intelligence.segmentsFromEntities(memorySegmentRows) }

    confirmAction?.let { action ->
        val (title, text, label) = when (action) {
            "reset_vehicle" -> Triple("Reiniciar aprendizagem do veículo", "Elimina todas as estatísticas aprendidas e a calibração deste veículo. Esta ação não pode ser anulada.", "Eliminar")
            "reset_driver" -> Triple("Reiniciar aprendizagem do condutor", "Elimina as estatísticas aprendidas para o perfil de condução ativo em todos os veículos. Esta ação não pode ser anulada.", "Eliminar")
            "delete_all" -> Triple("Eliminar todos os dados de aprendizagem", "Remove todas as contribuições de viagens e agregados aprendidos. A memória de estrada não é afetada.", "Eliminar tudo")
            "clear_memory" -> Triple("Limpar memória de estrada", "Remove todas as memórias locais de estrada e notas do condutor.", "Limpar")
            "apply_calibration" -> Triple("Aplicar calibração ao veículo", "Aplica a banda de rotação, relações de caixa (se aplicável) e ralenti propostos à configuração do veículo. Confirme apenas se os valores forem coerentes com o seu veículo.", "Aplicar")
            "reset_calibration" -> Triple("Eliminar calibração", "Remove os dados de calibração aprendidos para este veículo.", "Eliminar")
            else -> Triple("Confirmar", "Confirmar ação?", "Confirmar")
        }
        ConfirmDialog(title, text, label, onConfirm = {
            when (action) {
                "reset_vehicle" -> vm.resetLearningForActiveVehicle()
                "reset_driver" -> vm.resetLearningForActiveDriver()
                "delete_all" -> vm.deleteAllLearning()
                "clear_memory" -> vm.clearRoadMemory()
                "apply_calibration" -> vm.applyCalibration(true)
                "reset_calibration" -> vm.resetCalibration()
            }
        }, onDismiss = { confirmAction = null })
    }

    ScreenColumn(modifier) {
        SectionCard(title = "Inteligência avançada") {
            Text(
                "Análise preditiva da estrada, ambiente, aprendizagem local e memória de estrada. Todas as recomendações são consultivas e não substituem os limites legais, a sinalização ou a atenção do condutor. Os dados de aprendizagem e memória ficam apenas neste dispositivo.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                INTELLIGENCE_TABS.forEach { (key, label) ->
                    FilterChip(selected = tab == key, onClick = { tab = key }, label = { Text(label) })
                }
            }
        }
        when (tab) {
            "road" -> RoadTab(vm, live, profile.name, settings.learningEnabled)
            "environment" -> EnvironmentTab(vm, live, settings.weatherEnabled, settings.weatherCacheMinutes)
            "learning" -> LearningTab(
                vm, learning, advice, exportText, settings.learningEnabled, profile.name,
                onExport = { vm.exportLearning() },
                onCopy = { clipboard.setText(AnnotatedString(exportText ?: "")) },
                onClearExport = { vm.clearLearningExport() },
                onConfirm = { confirmAction = it },
            )
            "vehicle" -> VehicleTab(vm, vehicle, calibration, proposal, risks, onConfirm = { confirmAction = it })
            "memory" -> MemoryTab(
                vm, memoryEntries, memorySegments, memoryNote, { memoryNote = it }, showDismissed, { showDismissed = it },
                onConfirm = { confirmAction = it },
            )
            "simulator" -> SimulatorTab(vm, simulatorResult, simulatorBusy, navUi.route != null || navUi.plannedRoutes.isNotEmpty())
        }
    }
}

// ---------------------------------------------------------------------------- Road tab

@Composable
private fun RoadTab(vm: AppViewModel, live: com.roadcopilot.app.intelligence.IntelligenceLiveState, profileName: String, learningEnabled: Boolean) {
    val lookAhead = live.lookAhead
    val confidence = live.confidence
    val context = live.context
    if (!live.active || lookAhead == null || confidence == null || context == null) {
        SectionCard(title = "Análise preditiva em direto") {
            Text("Inicie a navegação para ver a análise preditiva da estrada, confiança dos dados e contexto de condução.", style = MaterialTheme.typography.bodyLarge)
            Text("A análise usa o perfil ativo ($profileName), o veículo selecionado, telemetria disponível, dados OSM, elevação e meteorologia em cache quando existe. Sem dados suficientes, a confiança é reduzida e as sugestões opcionais são limitadas — as curvas continuam sempre a ser anunciadas.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val primary = lookAhead.primary
    SectionCard(title = "Confiança dos dados e do contexto") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusBadge("Confiança ${pct(confidence.overall)} (${confidencePt(confidence.level)})", when (confidence.level) {
                ConfidenceLevel.HIGH -> Color(0xFF39D98A); ConfidenceLevel.MEDIUM -> Color(0xFFFFB300); else -> Color(0xFFFF5A5F)
            })
            StatusBadge(if (confidence.advisorySafeToPresent) "Sugestões consultivas permitidas" else "Sugestões opcionais limitadas", if (confidence.advisorySafeToPresent) Color(0xFF6FE7FF) else Color(0xFFFFB300))
        }
        confidence.components.forEach { (key, value) ->
            val label = when (key) {
                "geometry" -> "Dados da estrada"; "position" -> "Posição GPS"; "telemetry" -> "Telemetria";
                "weather" -> "Meteorologia"; "driver_model" -> "Modelo de condução"; "vehicle_calibration" -> "Calibração do veículo"
                else -> key
            }
            InfoRow(label, pct(value))
        }
        if (confidence.limitingFactorsPt.isNotEmpty()) {
            Text("Fatores limitativos: ${confidence.limitingFactorsPt.joinToString(", ")}.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        InfoRow("Contexto", "${context.situation.name.lowercase().replace('_', ' ')} · risco ${context.riskLevel.name.lowercase()} (${pct(context.riskScore)})")
        InfoRow("Orçamento de voz", context.voiceGuidanceBudget)
        Text(context.summaryPt, style = MaterialTheme.typography.bodyLarge)
        Text("Prioridades: ${context.informationPriorities.joinToString(" · ")}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    SectionCard(title = "Cenário da estrada — horizonte ${formatDistance(lookAhead.recommendedHorizonMeters)}") {
        InfoRow("Tipo de cenário", primary.scenarioType.name.lowercase().replace('_', ' '), emphasize = true)
        InfoRow("Curvas no horizonte", "${primary.curveCount} (${primary.curveIds.size} identificadas)")
        primary.maxCategory?.let { InfoRow("Categoria máxima", curveCategoryLabel(it)) }
        primary.minRadiusMeters?.let { InfoRow("Raio mínimo estimado", "${formatNumber(it, 0)} m") }
        InfoRow("Variação total de rumo", "${formatNumber(primary.totalHeadingChangeDeg, 0)}°")
        InfoRow("Tendência de curvatura", primary.curvatureTrend.name.lowercase())
        InfoRow("Primeira curva", formatDistance(primary.firstCurveDistanceMeters))
        InfoRow("Limite legal (dados OSM)", primary.minSpeedLimitKph?.let { "${formatNumber(it, 0)} km/h" } ?: "desconhecido — não é inventado")
        InfoRow("Declive atual / mín. / máx.", "${primary.gradientPercent?.let { "${formatNumber(it, 1)}%" } ?: "—"} / ${primary.upcomingMinGradientPercent?.let { "${formatNumber(it, 1)}%" } ?: "—"} / ${primary.upcomingMaxGradientPercent?.let { "${formatNumber(it, 1)}%" } ?: "—"}")
        if (primary.surfaceFlags.isNotEmpty()) InfoRow("Piso", primary.surfaceFlags.joinToString(", ").lowercase())
        if (primary.narrow) InfoRow("Estreitamento", "Sim (largura reduzida no OSM)")
        if (lookAhead.voiceSummaryPt.isNotBlank()) {
            Text("Mensagem de voz prevista (consultiva): \"${lookAhead.voiceSummaryPt}\"", style = MaterialTheme.typography.bodyLarge)
        }
        Text("Recomendações coerentes para a sequência (consultivas):", style = MaterialTheme.typography.titleMedium)
        primary.recommendations.forEach { rec ->
            Column {
                StatusBadge(rec.category.lowercase().replace('_', ' '), if (rec.category.startsWith("LEGAL")) Color(0xFFFF5A5F) else MaterialTheme.colorScheme.primary)
                Text(rec.textPt, style = MaterialTheme.typography.bodyLarge)
            }
        }
        Text(primary.advisoryDisclaimerPt, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Horizontes analisados:", style = MaterialTheme.typography.titleMedium)
        lookAhead.horizons.forEach { h ->
            InfoRow("${formatDistance(h.horizonMeters)}", "${h.summary.scenarioType.name.lowercase()} · ${h.summary.curveCount} curvas · confiança ${pct(h.summary.confidence)}")
        }
        if (live.memorySuggestions.isNotEmpty()) {
            Text("Memória local relevante:", style = MaterialTheme.typography.titleMedium)
            live.memorySuggestions.forEach { s -> Text("• ${s.textPt} (confiança ${pct(s.confidence)})", style = MaterialTheme.typography.bodyLarge) }
        }
        live.driverAdvice?.let { adv ->
            if (adv.notesPt.isNotEmpty()) {
                Text("Adaptação pessoal" + if (!learningEnabled) " (aprendizagem desativada; dados existentes mantidos)" else "", style = MaterialTheme.typography.titleMedium)
                adv.notesPt.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

// ---------------------------------------------------------------------------- Environment tab

@Composable
private fun EnvironmentTab(vm: AppViewModel, live: com.roadcopilot.app.intelligence.IntelligenceLiveState, weatherEnabled: Boolean, cacheMinutes: Int) {
    val env = live.environmental
    val bundle = live.weatherBundle
    var history by remember { mutableStateOf<List<com.roadcopilot.network.WeatherBundle>>(emptyList()) }
    LaunchedEffect(bundle?.fetchedAtMillis, live.weatherFreshness) {
        history = runCatching { vm.container.intelligence.weatherRepository.cachedWeather() }.getOrDefault(emptyList())
    }
    SectionCard(title = "Meteorologia e ambiente") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { vm.refreshWeather(true) }) { Text("Atualizar meteorologia") }
            OutlinedButton(onClick = { vm.clearWeatherCache() }) { Text("Limpar cache") }
        }
        Text(
            "Fonte: Open-Meteo (sem chave, endpoint configurável). Cache local válida por $cacheMinutes min; dados em cache com mais de 3 h são marcados como desatualizados com confiança reduzida; acima de 12 h não são usados para prever perigos. " +
                "Sem meteorologia (ou offline), a análise geométrica e de infraestrutura continua com riscos marcados como inferidos. Estado das definições: meteorologia ${if (weatherEnabled) "ativada" else "desativada"}.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (bundle != null) {
            StatusBadge(
                when (live.weatherFreshness) {
                    com.roadcopilot.intelligence.WeatherFreshness.FRESH -> "Meteorologia atual";
                    com.roadcopilot.intelligence.WeatherFreshness.STALE -> "Meteorologia em cache/desatualizada";
                    else -> "Meteorologia demasiado antiga"
                },
                when (live.weatherFreshness) {
                    com.roadcopilot.intelligence.WeatherFreshness.FRESH -> Color(0xFF39D98A);
                    com.roadcopilot.intelligence.WeatherFreshness.STALE -> Color(0xFFFFB300);
                    else -> Color(0xFFFF5A5F)
                },
            )
            InfoRow("Fonte / obtida", "${bundle.source} · ${formatDate(bundle.fetchedAtMillis)}")
            InfoRow("Temperatura", bundle.temperatureC?.let { "${formatNumber(it, 1)} °C" } ?: "—")
            InfoRow("Humidade", bundle.humidityPercent?.let { "${formatNumber(it, 0)}%" } ?: "—")
            InfoRow("Precipitação", bundle.precipitationMm?.let { "${formatNumber(it, 1)} mm" } ?: "—")
            InfoRow("Vento / rajadas", "${bundle.windSpeedKmh?.let { "${formatNumber(it, 0)} km/h" } ?: "—"} / ${bundle.windGustKmh?.let { "${formatNumber(it, 0)} km/h" } ?: "—"}")
            InfoRow("Direção do vento", bundle.windDirectionDeg?.let { "${formatNumber(it, 0)}°" } ?: "—")
            InfoRow("Visibilidade", bundle.visibilityMeters?.let { formatDistance(it) } ?: "—")
            InfoRow("Código meteorológico", com.roadcopilot.network.WeatherCodes.descriptionPt(bundle.weatherCode))
            if (bundle.warnings.isNotEmpty()) {
                Text("Avisos meteorológicos:", style = MaterialTheme.typography.titleMedium)
                bundle.warnings.forEach { w -> Text("• ${w.title} (${w.severity}): ${w.description}", style = MaterialTheme.typography.bodyLarge) }
            }
        } else {
            Text("Sem dados meteorológicos disponíveis. A análise geométrica e de infraestrutura continua a funcionar offline.", style = MaterialTheme.typography.bodyLarge)
        }
        env?.weatherSummaryPt?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    if (history.isNotEmpty()) {
        SectionCard(title = "Histórico local em cache (${history.size})") {
            history.take(8).forEach { h ->
                InfoRow(
                    "${formatDate(h.fetchedAtMillis)} · ${h.source}",
                    "${com.roadcopilot.network.WeatherCodes.descriptionPt(h.weatherCode)}, ${h.temperatureC?.let { "${formatNumber(it, 1)} °C" } ?: "—"}, " +
                        "${h.precipitationMm?.let { "${formatNumber(it, 1)} mm" } ?: "—"}, vento ${h.windSpeedKmh?.let { "${formatNumber(it, 0)} km/h" } ?: "—"}",
                )
            }
            Text("Entradas em cache por célula geográfica (até 14 dias); cada entrada mantém a hora de obtenção para avaliar desatualização.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (env != null) {
        SectionCard(title = "Riscos ambientais previstos (${env.hazards.size})") {
            if (env.hazards.isEmpty()) Text("Não foram identificados riscos ambientais com evidência suficiente para o troço analisado.", style = MaterialTheme.typography.bodyLarge)
            env.hazards.forEach { h -> EnvironmentalHazardCard(h) }
            Text("Cada risco indica se é observado, previsto ou inferido e a evidência usada. Nunca é afirmada a presença física de gelo, nevoeiro, inundação ou vento sem evidência; riscos inferidos indicam condições atuais desconhecidas.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    } else {
        SectionCard(title = "Riscos ambientais") {
            Text("Inicie a navegação para avaliar os riscos ambientais do troço à frente.", style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun EnvironmentalHazardCard(h: EnvironmentalHazard) {
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            StatusBadge(hazardTypePt(h.type), if (h.severity == "HIGH") Color(0xFFFF5A5F) else if (h.severity == "MEDIUM") Color(0xFFFFB300) else Color(0xFF6FE7FF))
            StatusBadge(h.status.name, MaterialTheme.colorScheme.primary)
            StatusBadge("confiança ${pct(h.confidence)}", MaterialTheme.colorScheme.onSurfaceVariant)
            StatusBadge("a ${formatDistance(h.startOffsetMeters)}", MaterialTheme.colorScheme.primary)
        }
        Text(h.messagePt, style = MaterialTheme.typography.bodyLarge)
        Text("Evidência: ${h.evidencePt.joinToString("; ")}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Fonte: ${h.source} · categoria ${h.severity.lowercase()} · previsto em ${formatDate(h.predictedAtMillis)}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ---------------------------------------------------------------------------- Learning tab

@Composable
private fun LearningTab(
    vm: AppViewModel,
    data: com.roadcopilot.intelligence.DriverLearningData,
    advice: com.roadcopilot.intelligence.AdaptiveDrivingAdvice,
    exportText: String?,
    learningEnabled: Boolean,
    profileName: String,
    onExport: () -> Unit,
    onCopy: () -> Unit,
    onClearExport: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    SectionCard(title = "Aprendizagem pessoal — $profileName") {
        Text(
            if (learningEnabled) "Aprendizagem ativa: estatísticas locais por veículo e perfil (RPM, mudanças, suavidade, consumo por condição, aproximação a curvas). Nada é enviado para a nuvem."
            else "Aprendizagem desativada nas definições: não são recolhidas novas estatísticas. Os dados existentes continuam visíveis e podem ser exportados ou eliminados.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        InfoRow("Viagens aprendidas", data.tripsCount.toString())
        InfoRow("Amostras / distância", "${data.sampleCount} / ${formatNumber(data.distanceKm, 1)} km")
        InfoRow("Maturidade do modelo", pct(data.modelConfidence), emphasize = true)
        InfoRow("RPM médio / desvio", "${formatNumber(data.averageRpm, 0)} ± ${formatNumber(data.rpmStdDev, 0)} rpm")
        InfoRow("RPM mínimo / máximo", "${formatNumber(data.rpmMin, 0)} / ${formatNumber(data.rpmMax, 0)} rpm")
        InfoRow("Suavidade estimada", data.smoothnessScore?.let { pct(it) } ?: "—")
        InfoRow("Travagens fortes / 100 km", data.harshBrakingPer100Km?.let { formatNumber(it, 1) } ?: "—")
        InfoRow("Acelerações bruscas / 100 km", data.harshAccelerationPer100Km?.let { formatNumber(it, 1) } ?: "—")
        InfoRow("Consumo médio aprendido", data.overallFuelL100?.let { "${formatNumber(it, 1)} L/100 km (estimativa)" } ?: "—")
        InfoRow("Travagem antes da curva", advice.averageBrakedBeforeCurveFraction?.let { pct(it) } ?: "—")
        InfoRow("Entrada vs. avaliação consultiva", advice.averageCurveEntryRatioToAdvisory?.let { "${formatNumber(it, 2)}×" } ?: "—")
        InfoRow("Antecipação adaptada", "${formatNumber(advice.lookAheadLeadFactor, 2)}× (mín. 1,00; máx. 1,25)")
        advice.preferredShiftUpRpm?.let { InfoRow("Rotação de subida sugerida", "${formatNumber(it, 0)} rpm (limitada à banda segura)") }
    }
    if (advice.notesPt.isNotEmpty()) {
        SectionCard(title = "Sugestões adaptadas (consultivas)") {
            advice.notesPt.forEach { Text("• $it", style = MaterialTheme.typography.bodyLarge) }
            if (advice.safetyClampsAppliedPt.isNotEmpty()) {
                Text("Limites de segurança aplicados: ${advice.safetyClampsAppliedPt.joinToString("; ")}. As prioridades de segurança, limites legais e avisos obrigatórios nunca são alterados pela aprendizagem.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (data.gears.isNotEmpty()) {
        SectionCard(title = "Padrões de mudança por mudança") {
            data.gears.entries.sortedBy { it.key.toIntOrNull() ?: 99 }.forEach { (gear, stat) ->
                InfoRow(
                    "${gear}.ª mudança (${stat.samples} amostras)",
                    "subida ≈ ${stat.averageShiftUpRpm?.let { "${formatNumber(it, 0)} rpm" } ?: "—"} · descida ≈ ${stat.averageShiftDownRpm?.let { "${formatNumber(it, 0)} rpm" } ?: "—"}",
                )
            }
        }
    }
    if (data.fuelConditions.isNotEmpty()) {
        SectionCard(title = "Consumo aprendido por condição (estimativa)") {
            data.fuelConditions.filterValues { it.distanceKm >= 0.2 }.forEach { (cond, stat) ->
                val label = when (cond) {
                    "UPHILL" -> "Subida"; "STEEP_CLIMB" -> "Subida acentuada"; "DOWNHILL" -> "Descida"; "STEEP_DESCENT" -> "Descida acentuada";
                    "FLAT" -> "Plano"; "HIGHWAY" -> "Autoestrada/via rápida"; "URBAN" -> "Urbano"; "RURAL_ROAD" -> "Estrada rural"; else -> cond
                }
                InfoRow("$label (${formatNumber(stat.distanceKm, 1)} km)", stat.consumptionL100?.let { "${formatNumber(it, 1)} L/100 km" } ?: "—")
            }
            Text("Valores estimados a partir de caudal de combustível e velocidade; requerem distância suficiente e não substituem medições do veículo.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (data.curves.isNotEmpty()) {
        SectionCard(title = "Aproximação a curvas") {
            data.curves.forEach { (category, stat) ->
                val cat = runCatching { CurveCategory.valueOf(category) }.getOrNull()
                InfoRow(
                    "${cat?.let { curveCategoryLabel(it) } ?: category} (${stat.count})",
                    "entrada ${formatNumber(stat.averageEntrySpeedKmh, 0)} km/h · mín. ${formatNumber(stat.averageMinSpeedKmh, 0)} km/h · travou antes ${stat.brakedBeforeFraction?.let { pct(it) } ?: "—"} · entrada tardia ${stat.lateBrakingFraction?.let { pct(it) } ?: "—"}",
                )
            }
        }
    }
    SectionCard(title = "Exportar / eliminar dados locais") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onExport, modifier = Modifier.fillMaxWidth()) { Text("Exportar JSON") }
            OutlinedButton(onClick = { onConfirm("reset_vehicle") }, modifier = Modifier.fillMaxWidth()) { Text("Reiniciar veículo") }
            OutlinedButton(onClick = { onConfirm("reset_driver") }, modifier = Modifier.fillMaxWidth()) { Text("Reiniciar condutor") }
            OutlinedButton(onClick = { onConfirm("delete_all") }, modifier = Modifier.fillMaxWidth()) { Text("Eliminar tudo") }
        }
        if (exportText != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Exportação local (JSON, ${exportText.length} caracteres):", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(onClick = onCopy) { Text("Copiar") }
                TextButton(onClick = onClearExport) { Text("Fechar") }
            }
            SelectionContainer {
                Text(exportText.take(4000) + if (exportText.length > 4000) "\n… (exportação truncada na pré-visualização; use Copiar para obter o JSON completo)" else "", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

// ---------------------------------------------------------------------------- Vehicle tab

@Composable
private fun VehicleTab(
    vm: AppViewModel,
    vehicle: VehicleConfig,
    calibration: com.roadcopilot.intelligence.VehicleCalibrationData,
    proposal: com.roadcopilot.intelligence.CalibrationProposal?,
    risks: List<PredictiveRisk>,
    onConfirm: (String) -> Unit,
) {
    SectionCard(title = "Aprendizagem e calibração do veículo") {
        InfoRow("Amostras de telemetria", calibration.sampleCount.toString())
        InfoRow("Maturidade da calibração", pct(calibration.modelConfidence), emphasize = true)
        InfoRow("Ralenti observado", calibration.idleRpmEstimate?.let { "${formatNumber(it, 0)} rpm" } ?: "—")
        InfoRow("Rotação máxima observada", calibration.maxObservedRpm?.let { "${formatNumber(it, 0)} rpm" } ?: "—")
        InfoRow("Consumo médio observado", calibration.overallFuelL100?.let { "${formatNumber(it, 1)} L/100 km (estimativa)" } ?: "—")
        if (calibration.fuelLoadBuckets.isNotEmpty()) {
            calibration.fuelLoadBuckets.entries.sortedBy { it.key.toIntOrNull() ?: 0 }.forEach { (load, bucket) ->
                if (bucket.sampleCount >= 8) InfoRow("Carga ${load}–${(load.toIntOrNull() ?: 0) + 25}%", "caudal médio ${String.format(Locale.US, "%.2f", bucket.averageFuelRateLph ?: 0.0)} L/h (${bucket.sampleCount} amostras)")
            }
        }
        calibration.gears.entries.sortedBy { it.key.toIntOrNull() ?: 99 }.forEach { (gear, stat) ->
            InfoRow(
                "${gear}.ª mudança (${stat.sampleCount} amostras)",
                "${String.format(Locale.US, "%.1f", stat.meanRpmPerKmh ?: 0.0)} rpm/(km/h) · desvio ${String.format(Locale.US, "%.1f", stat.stdDevRpmPerKmh ?: 0.0)} · subida ≈ ${stat.averageShiftUpRpm?.let { formatNumber(it, 0) } ?: "—"} rpm",
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { vm.refreshCalibrationProposal() }, modifier = Modifier.fillMaxWidth()) { Text("Calcular proposta de calibração") }
            OutlinedButton(onClick = { onConfirm("reset_calibration") }, modifier = Modifier.fillMaxWidth()) { Text("Eliminar calibração") }
        }
        if (proposal != null) {
            val consistency = when (proposal.consistency) {
                com.roadcopilot.intelligence.GearConfigConsistency.MATCH -> "Coerente com a configuração" to Color(0xFF39D98A)
                com.roadcopilot.intelligence.GearConfigConsistency.MINOR_DIFFERENCE -> "Pequena diferença" to Color(0xFFFFB300)
                com.roadcopilot.intelligence.GearConfigConsistency.INCONSISTENT -> "Inconsistente com a configuração" to Color(0xFFFF5A5F)
                com.roadcopilot.intelligence.GearConfigConsistency.CONFIG_MISSING -> "Configuração de relações ausente" to Color(0xFFFFB300)
                else -> "Amostras insuficientes" to MaterialTheme.colorScheme.onSurfaceVariant
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusBadge(consistency.first, consistency.second)
                StatusBadge(if (proposal.ready) "Proposta pronta" else "Em aprendizagem", if (proposal.ready) Color(0xFF6FE7FF) else Color(0xFFFFB300))
            }
            proposal.suggestedRpmMin?.let { min -> proposal.suggestedRpmMax?.let { max -> InfoRow("Banda de rotação sugerida", "${formatNumber(min, 0)}–${formatNumber(max, 0)} rpm") } }
            proposal.suggestedIdleRpm?.let { InfoRow("Ralenti sugerido", "${formatNumber(it, 0)} rpm") }
            proposal.suggestedGearRatios?.let { ratios -> InfoRow("Relações propostas (manual)", ratios.joinToString(", ") { String.format(Locale.US, "%.3f", it) }) }
            proposal.notesPt.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Button(onClick = { onConfirm("apply_calibration") }, enabled = proposal.ready) { Text("Aplicar calibração…") }
            Text("A calibração nunca é aplicada automaticamente; requer confirmação explícita. Limites máximos do motor e avisos de segurança não são alterados.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    SectionCard(title = "Diagnóstico preditivo (riscos em desenvolvimento)") {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Indicadores de tendência e códigos de diagnóstico; não são diagnósticos definitivos.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = { vm.refreshPredictiveRisksNow() }) { Text("Reanalisar") }
        }
        if (risks.isEmpty()) {
            Text("Sem riscos preditivos ativos com os dados atuais. Execute também o diagnóstico DTC no ecrã Saúde do veículo para os incorporar.", style = MaterialTheme.typography.bodyLarge)
        }
        risks.forEach { r -> RiskCard(r) }
    }
}

@Composable
private fun RiskCard(r: PredictiveRisk) {
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            StatusBadge(r.severity.name, riskColor(r.severity))
            StatusBadge(systemPt(r.system), MaterialTheme.colorScheme.primary)
            StatusBadge("confiança ${pct(r.confidence)}", MaterialTheme.colorScheme.onSurfaceVariant)
            StatusBadge(r.horizonPt, MaterialTheme.colorScheme.primary)
        }
        Text(r.titlePt, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(r.descriptionPt, style = MaterialTheme.typography.bodyLarge)
        if (r.evidencePt.isNotEmpty()) Text("Evidência: ${r.evidencePt.joinToString("; ")}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (r.actionsPt.isNotEmpty()) Text("Verificações sugeridas: ${r.actionsPt.joinToString("; ")}", style = MaterialTheme.typography.bodyMedium)
        if (r.relatedDtcCodes.isNotEmpty()) Text("Códigos: ${r.relatedDtcCodes.joinToString(", ")}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ---------------------------------------------------------------------------- Memory tab

@Composable
private fun MemoryTab(
    vm: AppViewModel,
    entries: List<RoadMemoryEntry>,
    segments: List<com.roadcopilot.intelligence.RoadMemorySegment>,
    note: String,
    onNoteChange: (String) -> Unit,
    showDismissed: Boolean,
    onShowDismissedChange: (Boolean) -> Unit,
    onConfirm: (String) -> Unit,
) {
    val visible = entries.filter { showDismissed || !it.dismissed }.sortedByDescending { it.lastSeenAtMillis }
    val counts = entries.filter { !it.dismissed }.groupingBy { it.kind }.eachCount()
    SectionCard(title = "Memória de estrada local (${entries.count { !it.dismissed }} registos)") {
        Text(
            "Memória local de troços e características recorrentes (curvas exigentes, piso degradado, descidas, zonas de nevoeiro/chuva observadas, notas do condutor). A confiança aumenta com observações repetidas em dias diferentes e diminui com o tempo. Nada sai do dispositivo.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (counts.isNotEmpty()) {
            Text("Por tipo: " + counts.entries.sortedByDescending { it.value }.joinToString(" · ") { "${kindLabel(it.key)}: ${it.value}" }, style = MaterialTheme.typography.bodyLarge)
        }
        InfoRow("Segmentos visitados", "${segments.size} · ${segments.sumOf { it.visitCount }} visitas")
        OutlinedTextField(
            value = note, onValueChange = onNoteChange, label = { Text("Nova nota local na posição atual") },
            modifier = Modifier.fillMaxWidth(), minLines = 1,
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.addRoadMemoryNote(note); onNoteChange("") }, enabled = note.trim().length >= 3, modifier = Modifier.fillMaxWidth()) { Text("Adicionar nota") }
            OutlinedButton(onClick = { onShowDismissedChange(!showDismissed) }, modifier = Modifier.fillMaxWidth()) { Text(if (showDismissed) "Ocultar dispensadas" else "Mostrar dispensadas") }
            OutlinedButton(onClick = { onConfirm("clear_memory") }, modifier = Modifier.fillMaxWidth()) { Text("Limpar memória") }
        }
    }
    if (visible.isEmpty()) {
        SectionCard(title = "Registos") {
            Text("Sem memórias de estrada. As viagens concluídas com registo ativo alimentam automaticamente a memória; também pode adicionar notas locais.", style = MaterialTheme.typography.bodyLarge)
        }
    } else {
        SectionCard(title = "Registos de memória (${visible.size})") {
            visible.take(60).forEach { entry ->
                Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        StatusBadge(kindLabel(entry.kind), if (entry.dismissed) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
                        StatusBadge("${entry.observationCount}× · confiança ${pct(entry.confidence)}", if (entry.confidence >= 0.55) Color(0xFF39D98A) else Color(0xFFFFB300))
                        if (entry.source == "USER_NOTE") StatusBadge("Nota do condutor", Color(0xFF6FE7FF))
                    }
                    Text(entry.textPt + (entry.roadName?.let { " — $it" } ?: ""), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Última observação: ${formatDate(entry.lastSeenAtMillis)}" +
                            (if (entry.conditions.isNotEmpty()) " · condições: ${entry.conditions.joinToString("/")}" else "") +
                            " · fonte: ${entry.source.lowercase()}",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { vm.dismissRoadMemory(entry.id, !entry.dismissed) }) { Text(if (entry.dismissed) "Reativar" else "Dispensar") }
                        TextButton(onClick = { vm.deleteRoadMemory(entry.id) }) { Text("Eliminar") }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------- Simulator tab

@Composable
private fun SimulatorTab(vm: AppViewModel, result: com.roadcopilot.intelligence.SimulationResult?, busy: Boolean, hasRoute: Boolean) {
    SectionCard(title = "Co-driver Simulator") {
        Text(
            "Simula um veículo virtual ao longo da rota ativa ou planeada usando o motor real de anúncios (curvas, perigos, manobras), um controlador de velocidade conservador (respeita limites mapeados e abranda para curvas com a avaliação de raio) e um modelo de mudanças/rotações. " +
                "Nenhum dado simulado é apresentado como telemetria real. Para melhores resultados, calcule primeiro uma rota no ecrã Navegação.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { vm.runCoDriverSimulator() }, enabled = hasRoute && !busy) { Text(if (busy) "A simular…" else "Simular rota") }
            if (result != null) OutlinedButton(onClick = { vm.clearSimulator() }) { Text("Limpar resultado") }
        }
        if (!hasRoute) Text("Não existe rota ativa nem planeada. Planeie uma rota primeiro no ecrã Navegação.", style = MaterialTheme.typography.bodyLarge)
        if (busy) Text("Simulação em curso…", style = MaterialTheme.typography.bodyLarge)
    }
    if (result != null) {
        val stats = result.stats
        SectionCard(title = "Resultado da simulação — ${result.tripId}") {
            InfoRow("Duração simulada", formatDuration(stats.durationSeconds))
            InfoRow("Distância simulada", formatDistance(stats.distanceMeters), emphasize = true)
            InfoRow("Velocidade máxima / média", "${formatNumber(stats.topSpeedKmh, 1)} / ${formatNumber(stats.averageSpeedKmh, 1)} km/h")
            InfoRow("Aceleração lateral máx.", "${String.format(Locale.US, "%.2f", stats.maxLateralAccelMps2)} m/s²")
            InfoRow("Rotação máxima simulada", "${formatNumber(stats.maxRpm, 0)} rpm")
            InfoRow("Mudanças simuladas", stats.gearShifts.toString())
            InfoRow("Travagens simuladas fortes", stats.hardBrakingEvents.toString())
            InfoRow("Curvas / anunciadas", "${stats.curveCount} / ${stats.curveAnnouncements}")
            InfoRow("Anúncios: curvas / perigos / manobras", "${stats.curveAnnouncements} / ${stats.hazardAnnouncements} / ${stats.maneuverAnnouncements}")
            StatusBadge(if (stats.allCurvesAnnounced) "Todas as curvas anunciadas" else "Falha de cobertura de curvas", if (stats.allCurvesAnnounced) Color(0xFF39D98A) else Color(0xFFFF5A5F))
            StatusBadge("Dados simulados (não é telemetria real)", Color(0xFFFFB300))
        }
        SectionCard(title = "Pré-visualização 3D da simulação") {
            Replay3DPlayer(result.replay)
        }
        SectionCard(title = "Anúncios do copiloto simulados (${result.announcements.size})") {
            if (result.announcements.isEmpty()) Text("Nenhum anúncio gerado nesta simulação.", style = MaterialTheme.typography.bodyLarge)
            result.announcements.take(120).forEach { a ->
                Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        StatusBadge(formatClock(a.timestampMillis), MaterialTheme.colorScheme.onSurfaceVariant)
                        StatusBadge("${a.category.name} · ${a.stage.name}", MaterialTheme.colorScheme.primary)
                        if (a.mustBeSpoken) StatusBadge("Obrigatório", Color(0xFFFF5A5F))
                    }
                    Text(a.text, style = MaterialTheme.typography.bodyLarge)
                    Text("Progresso ${formatDistance(a.progressMeters)} · prioridade ${a.priority.name.lowercase()}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (result.events.isNotEmpty()) {
            SectionCard(title = "Eventos simulados (${result.events.size})") {
                result.events.take(60).forEach { e ->
                    InfoRow("${formatClock(e.timestampMillis)} · ${e.labelPt}", "progresso ${formatDistance(e.progressMeters)}")
                }
            }
        }
    }
}
