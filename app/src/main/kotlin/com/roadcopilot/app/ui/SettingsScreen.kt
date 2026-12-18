package com.roadcopilot.app.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.roadcopilot.app.AppViewModel
import com.roadcopilot.design.SectionCard
import com.roadcopilot.obd.ObdDevice
import com.roadcopilot.profile.BuiltInProfiles
import com.roadcopilot.profile.BuiltInProfiles.BUILT_IN_IDS
import com.roadcopilot.profile.BuiltInProfiles.DEFENSIVE_ID
import com.roadcopilot.profile.BuiltInProfiles.DYNAMIC_ID
import com.roadcopilot.profile.BuiltInProfiles.NORMAL_ID
import com.roadcopilot.profile.BuiltInProfiles.SMOOTH_ID
import com.roadcopilot.profile.CopilotVerbosity
import com.roadcopilot.profile.ProfileBounds
import com.roadcopilot.profile.ProfileType
import com.roadcopilot.settings.AppSettings
import com.roadcopilot.settings.LanguageCatalog
import com.roadcopilot.settings.MapOverlayElements
import com.roadcopilot.routing.RouteStrategy
import com.roadcopilot.tts.TtsState
import com.roadcopilot.vehicle.ConsumptionUnit
import com.roadcopilot.vehicle.FuelType
import com.roadcopilot.vehicle.ObdConnectionStatus
import com.roadcopilot.vehicle.TemperatureUnit
import com.roadcopilot.vehicle.TirePressureUnit
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit, supporting: String? = null) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (supporting != null) Text(supporting, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ChipRow(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (key, label) ->
            FilterChip(selected = selected == key, onClick = { onSelect(key) }, label = { Text(label) })
        }
    }
}

@Composable
private fun SliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit, display: String = formatNumber(value.toDouble(), 2)) {
    Column {
        Text("$label: $display", style = MaterialTheme.typography.bodyLarge)
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    // Keep a local draft while editing: settings are persisted asynchronously to DataStore, and a
    // fully controlled field would drop/reorder fast keystrokes while waiting for flow round-trips.
    var focused by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(value) }
    LaunchedEffect(value) { if (!focused) draft = value }
    OutlinedTextField(
        value = draft,
        onValueChange = { draft = it; onChange(it) },
        label = { Text(label) },
        modifier = modifier.onFocusChanged { focused = it.isFocused },
        singleLine = true,
    )
}

@Composable
fun SettingsScreen(vm: AppViewModel, modifier: Modifier = Modifier) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val profile by vm.activeProfile.collectAsStateWithLifecycle()
    val profiles by vm.profiles.collectAsStateWithLifecycle()
    val ttsState by vm.ttsState.collectAsStateWithLifecycle()
    val obdStatus by vm.obdStatus.collectAsStateWithLifecycle()
    val vehicles by vm.vehicles.collectAsStateWithLifecycle()
    val trips by vm.trips.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val devices = remember { mutableStateListOf<ObdDevice>() }
    var showDuplicate by rememberSaveable { mutableStateOf(false) }
    var duplicateName by rememberSaveable { mutableStateOf("") }
    var widgetOrderDraft by rememberSaveable(settings.widgetOrder) { mutableStateOf(settings.widgetOrder) }
    var showLanguageDialog by rememberSaveable { mutableStateOf(false) }
    var exportPath by rememberSaveable { mutableStateOf<String?>(null) }
    var profileNameDraft by rememberSaveable(profile.profileId, profile.name) { mutableStateOf(profile.name) }
    val btPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        devices.clear(); devices.addAll(vm.container.obdDiscovery.bondedDevices())
    }
    fun update(transform: (AppSettings) -> AppSettings) = vm.updateSettings(transform)

    ScreenColumn(modifier) {
        SectionCard(title = "Idioma da aplicação") {
            val currentLanguage = LanguageCatalog.byTag(settings.appLanguage)
            InfoRow("Idioma atual", "${currentLanguage?.nativeName ?: settings.appLanguage} (${settings.appLanguage})", emphasize = true)
            Text(
                "Escolha entre todas as línguas europeias. O idioma selecionado aplica-se à interface, à voz, às instruções de rota e à pesquisa. Traduções em falta usam o inglês como alternativa.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = { showLanguageDialog = true }) { Text("Alterar idioma") }
        }
        SectionCard(title = "Perfil de condução ativo") {
            ChipRow(
                profiles.map { it.profileId to (it.name + if (it.profileId in BUILT_IN_IDS) "" else " ✎") },
                profile.profileId,
            ) { id -> vm.switchProfile(id) }
            InfoRow("Perfil", profile.name, emphasize = true)
            InfoRow("Tipo", profile.profileType.name)
            Text(
                when (profile.profileType) {
                    ProfileType.SMOOTH -> "Condução suave: antecipação mais cedo, avisos concisos, sugestões de mudança orientadas para a economia."
                    ProfileType.DEFENSIVE -> "Condução defensiva: maior antecipação, avisos detalhados, preparação de travão motor e de mudanças antes de descidas e curvas."
                    ProfileType.DYNAMIC -> "Dinâmico: informação responsiva e concisa; nunca reduz a cobertura de curvas nem os limites de segurança, e nunca recomenda excesso de velocidade."
                    else -> "Equilibrado para o dia a dia."
                },
                style = MaterialTheme.typography.bodyLarge,
            )
            Field("Nome do perfil", profileNameDraft, { profileNameDraft = it }, Modifier.fillMaxWidth())
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    vm.updateActiveProfileConfiguration { it }
                    scope.launch { vm.container.saveCustomProfile(profile.copy(name = profileNameDraft.ifBlank { profile.name })) }
                }) { Text("Guardar nome") }
                OutlinedButton(onClick = { duplicateName = "${profile.name} (cópia)"; showDuplicate = true }) { Text("Duplicar para perfil personalizado") }
                OutlinedButton(onClick = { vm.resetProfile(profile.profileId) }) { Text("Repor predefinições") }
                if (!profile.isBuiltIn) OutlinedButton(onClick = { vm.deleteProfile(profile.profileId) }) { Text("Eliminar perfil") }
            }
            Text("Os perfis integrados não podem ser eliminados; personalizações guardadas podem ser repostas. Alterações são limitadas a intervalos seguros.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val c = profile.configuration
            SectionTitle("Avisos e voz")
            SliderRow("Aviso antecipado (fator de tempo/distância de curvas)", c.curveAnnouncement.leadTimeFactor.toFloat(), ProfileBounds.LEAD_TIME_FACTOR_MIN.toFloat()..ProfileBounds.LEAD_TIME_FACTOR_MAX.toFloat(), { v -> vm.updateActiveProfileConfiguration { it.copy(curveAnnouncement = it.curveAnnouncement.copy(leadTimeFactor = v.toDouble())) } })
            SliderRow("Sensibilidade de aviso antecipado", c.voice.earlyWarningSensitivity.toFloat(), ProfileBounds.EARLY_SENSITIVITY_MIN.toFloat()..ProfileBounds.EARLY_SENSITIVITY_MAX.toFloat(), { v -> vm.updateActiveProfileConfiguration { it.copy(voice = it.voice.copy(earlyWarningSensitivity = v.toDouble())) } })
            SliderRow("Distância dos perigos (fator)", c.hazardAnnouncement.distanceFactor.toFloat(), ProfileBounds.HAZARD_DISTANCE_FACTOR_MIN.toFloat()..ProfileBounds.HAZARD_DISTANCE_FACTOR_MAX.toFloat(), { v -> vm.updateActiveProfileConfiguration { it.copy(hazardAnnouncement = it.hazardAnnouncement.copy(distanceFactor = v.toDouble())) } })
            SliderRow("Velocidade da fala", c.voice.speechRate, ProfileBounds.SPEECH_RATE_MIN.toFloat()..ProfileBounds.SPEECH_RATE_MAX.toFloat(), { v -> vm.updateActiveProfileConfiguration { it.copy(voice = it.voice.copy(speechRate = v)) } })
            Text("Verbividade", style = MaterialTheme.typography.bodyLarge)
            ChipRow(CopilotVerbosity.entries.map { it.name to it.name.lowercase() }, c.voice.verbosity.name) { v -> vm.updateActiveProfileConfiguration { it.copy(voice = it.voice.copy(verbosity = CopilotVerbosity.valueOf(v))) } }
            Text("Idioma da voz", style = MaterialTheme.typography.bodyLarge)
            ChipRow(LanguageCatalog.languages.map { it.tag to "${it.nativeName} (${it.tag})" }, LanguageCatalog.normalize(c.voice.language)) { v -> vm.updateActiveProfileConfiguration { it.copy(voice = it.voice.copy(language = v, voiceName = null)) } }
            SwitchRow("Aviso antecipado adicional (EARLY)", c.curveAnnouncement.earlyWarningEnabled, { v -> vm.updateActiveProfileConfiguration { it.copy(curveAnnouncement = it.curveAnnouncement.copy(earlyWarningEnabled = v)) } })
            SwitchRow("Resumo de sequências de curvas", c.curveAnnouncement.sequenceSummaryEnabled, { v -> vm.updateActiveProfileConfiguration { it.copy(curveAnnouncement = it.curveAnnouncement.copy(sequenceSummaryEnabled = v)) } })
            SwitchRow("Aviso de fim de curva", c.curveAnnouncement.completionEnabled, { v -> vm.updateActiveProfileConfiguration { it.copy(curveAnnouncement = it.curveAnnouncement.copy(completionEnabled = v)) } })
            SwitchRow("Repetir perigos graves na aproximação final", c.voice.highSeverityHazardRepeat, { v -> vm.updateActiveProfileConfiguration { it.copy(voice = it.voice.copy(highSeverityHazardRepeat = v)) } })
            SwitchRow("Avisos de descidas acentuadas", c.hazardAnnouncement.steepDescentWarning, { v -> vm.updateActiveProfileConfiguration { it.copy(hazardAnnouncement = it.hazardAnnouncement.copy(steepDescentWarning = v)) } })
            SwitchRow("Ênfase em piso degradado", c.hazardAnnouncement.surfaceHazardEmphasis, { v -> vm.updateActiveProfileConfiguration { it.copy(hazardAnnouncement = it.hazardAnnouncement.copy(surfaceHazardEmphasis = v)) } })
            InfoRow("Categorias de perigo ativas", c.hazardAnnouncement.enabledCategories.joinToString(", ") { it.name.lowercase() })
            Text("As categorias essenciais (geometria da estrada e elevação) não podem ser desativadas; a verbividade nunca desliga curvas.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

            SectionTitle("Assistente de mudanças")
            SwitchRow("Ativar assistente de mudanças", c.gearShift.advisorEnabled, { v -> vm.updateActiveProfileConfiguration { it.copy(gearShift = it.gearShift.copy(advisorEnabled = v)) } })
            SwitchRow("Avisos de mudança por voz", c.gearShift.voiceEnabled, { v -> vm.updateActiveProfileConfiguration { it.copy(gearShift = it.gearShift.copy(voiceEnabled = v)) } })
            SwitchRow("Sugestões de travão motor", c.gearShift.engineBrakingAdvice, { v -> vm.updateActiveProfileConfiguration { it.copy(gearShift = it.gearShift.copy(engineBrakingAdvice = v)) } })
            SliderRow("Sensibilidade das recomendações", c.gearShift.recommendationSensitivity.toFloat(), ProfileBounds.GEAR_SENSITIVITY_MIN.toFloat()..ProfileBounds.GEAR_SENSITIVITY_MAX.toFloat(), { v -> vm.updateActiveProfileConfiguration { it.copy(gearShift = it.gearShift.copy(recommendationSensitivity = v.toDouble())) } })
            SliderRow("Antecipação de subidas de mudança (economia)", c.engineOperating.upshiftEagerness.toFloat(), ProfileBounds.UPSHIFT_EAGERNESS_MIN.toFloat()..ProfileBounds.UPSHIFT_EAGERNESS_MAX.toFloat(), { v -> vm.updateActiveProfileConfiguration { it.copy(engineOperating = it.engineOperating.copy(upshiftEagerness = v.toDouble())) } })
            SliderRow("Disposição para reduzir (resposta/travão motor)", c.engineOperating.downshiftEagerness.toFloat(), ProfileBounds.DOWNSHIFT_EAGERNESS_MIN.toFloat()..ProfileBounds.DOWNSHIFT_EAGERNESS_MAX.toFloat(), { v -> vm.updateActiveProfileConfiguration { it.copy(engineOperating = it.engineOperating.copy(downshiftEagerness = v.toDouble())) } })
            SliderRow("Deslocamento da faixa de rotação", c.engineOperating.rpmTargetOffsetFraction.toFloat(), ProfileBounds.RPM_TARGET_OFFSET_MIN.toFloat()..ProfileBounds.RPM_TARGET_OFFSET_MAX.toFloat(), { v -> vm.updateActiveProfileConfiguration { it.copy(engineOperating = it.engineOperating.copy(rpmTargetOffsetFraction = v.toDouble())) } })
            SliderRow("Sensibilidade a travagens fortes", c.analytics.harshBrakingThresholdMps2.toFloat(), ProfileBounds.BRAKING_THRESHOLD_MIN.toFloat()..ProfileBounds.BRAKING_THRESHOLD_MAX.toFloat(), { v -> vm.updateActiveProfileConfiguration { it.copy(analytics = it.analytics.copy(harshBrakingThresholdMps2 = v.toDouble())) } }, display = "${formatNumber(c.analytics.harshBrakingThresholdMps2, 1)} m/s²")
            SliderRow("Sensibilidade a acelerações bruscas", c.analytics.harshAccelerationThresholdMps2.toFloat(), ProfileBounds.ACCEL_THRESHOLD_MIN.toFloat()..ProfileBounds.ACCEL_THRESHOLD_MAX.toFloat(), { v -> vm.updateActiveProfileConfiguration { it.copy(analytics = it.analytics.copy(harshAccelerationThresholdMps2 = v.toDouble())) } }, display = "${formatNumber(c.analytics.harshAccelerationThresholdMps2, 1)} m/s²")
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = c.routes.avoidTolls, onClick = { vm.updateActiveProfileConfiguration { it.copy(routes = it.routes.copy(avoidTolls = !c.routes.avoidTolls)) } }, label = { Text("Evitar portagens (perfil)") })
                FilterChip(selected = c.routes.avoidHighways, onClick = { vm.updateActiveProfileConfiguration { it.copy(routes = it.routes.copy(avoidHighways = !c.routes.avoidHighways)) } }, label = { Text("Evitar autoestradas (perfil)") })
                FilterChip(selected = c.routes.avoidUnpaved, onClick = { vm.updateActiveProfileConfiguration { it.copy(routes = it.routes.copy(avoidUnpaved = !c.routes.avoidUnpaved)) } }, label = { Text("Evitar não pavimentadas (perfil)") })
            }
        }

        SectionCard(title = "Voz") {
            SwitchRow("Saída de voz ativada", settings.voiceOutputEnabled, { v -> update { it.copy(voiceOutputEnabled = v) } }, "Quando desativada, os anúncios continuam a ser gerados e registados (todas as curvas continuam cobertas), mas não são reproduzidos.")
            val currentTts = ttsState
            InfoRow("Estado do motor TTS", when (currentTts) { is TtsState.Ready -> "Pronto"; is TtsState.Error -> "Erro (${currentTts.message})"; is TtsState.LanguageUnavailable -> "Idioma indisponível (${currentTts.language})"; TtsState.Initializing -> "A inicializar"; TtsState.Uninitialized -> "Não iniciado" })
            InfoRow("Idioma / velocidade (perfil)", "${profile.configuration.voice.language} · ${formatNumber(profile.configuration.voice.speechRate.toDouble(), 2)}")
            Text("A voz é escolhida automaticamente entre as vozes disponíveis no motor TTS do dispositivo para o idioma do perfil; pode testar em Road Copilot.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SectionCard(title = "Navegação e encaminhamento") {
            ChipRow(listOf("osrm" to "OSRM", "valhalla" to "Valhalla"), settings.routingProvider) { v -> update { it.copy(routingProvider = v) } }
            Text("Perfil de encaminhamento", style = MaterialTheme.typography.bodyLarge)
            ChipRow(listOf("CAR" to "Automóvel", "BICYCLE" to "Bicicleta (modo bicicleta)", "FOOT" to "A pé"), settings.routingProfile) { v -> update { it.copy(routingProfile = v) } }
            Text("O veículo ativo selecionado na Garagem adapta automaticamente o perfil: bicicletas, bicicletas elétricas e trotinetes elétricas usam sempre o modo bicicleta (sem autoestradas). Para adicionar veículos, pesquise no catálogo completo na Garagem.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Tipo de rota preferido", style = MaterialTheme.typography.bodyLarge)
            ChipRow(RouteStrategy.entries.map { it.name to it.labelPt }, settings.routeStrategy) { v -> update { it.copy(routeStrategy = v) } }
            Text("O tipo de rota pode ser alterado ao planear em Rota completa e é ajustado ao veículo (por exemplo, bicicleta de estrada evita caminhos não pavimentados; bicicleta de montanha permite-os; sem portagens fica indisponível em bicicleta).", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Field(
                "Carga do veículo (kg)", if (settings.vehicleCargoKg > 0.0) formatNumber(settings.vehicleCargoKg, 0) else "",
                { v -> v.replace(',', '.').toDoubleOrNull()?.takeIf { it in 0.0..2000.0 }?.let { kg -> update { it.copy(vehicleCargoKg = kg) } } },
                Modifier.fillMaxWidth(),
            )
            SwitchRow("Evitar portagens", settings.avoidTolls, { v -> update { it.copy(avoidTolls = v) } })
            SwitchRow("Evitar autoestradas", settings.avoidHighways, { v -> update { it.copy(avoidHighways = v) } })
            SwitchRow("Evitar estradas não pavimentadas", settings.avoidUnpaved, { v -> update { it.copy(avoidUnpaved = v) } }, "Aplicado no encaminhamento local offline; ignorado no Rally mode (que prefere caminhos de terra). Em OSRM depende do perfil do servidor.")
            SwitchRow("Rally mode — preferir caminhos de terra", settings.rallyMode, { v -> update { it.copy(rallyMode = v) } }, "Modo offline: penaliza estradas pavimentadas (autoestradas/trânsito rápido) e escolhe preferencialmente trilhos/caminhos de terra disponíveis no mapa descarregado. Descarregue mapas da Europa em modo Rally (ou regiões/corredores, que já incluem trilhos OSM) para ter trilhos; com mapas apenas standard ainda prefere troços classificados não pavimentados. Quando há mapas offline, o cálculo usa-os mesmo que o fornecedor online esteja disponível.")
            SwitchRow("Preferir mapas offline quando disponíveis", settings.offlineFirst, { v -> update { it.copy(offlineFirst = v) } })
            SwitchRow("Descarregar automaticamente a região atual (com Internet)", settings.autoDownloadCurrentRegion, { v -> update { it.copy(autoDownloadCurrentRegion = v) } }, "Cria uma região OSM à volta da posição atual (dados rodoviários e mapa vetorial quando a fonte permitir) apenas com Internet disponível; não duplica regiões existentes. Configure o raio em Mapas offline.")
            SwitchRow("Serviços online (rotas, pesquisa, Overpass, elevação)", settings.onlineServicesEnabled, { v -> update { it.copy(onlineServicesEnabled = v) } })
            SwitchRow("Análise de elevação / inclinação", settings.elevationEnabled, { v -> update { it.copy(elevationEnabled = v) } })
            Text("O perfil offline suporta apenas automóvel (incluindo Rally mode); OSRM/Valhalla públicos são serviços de demonstração com limites de utilização — configure servidores próprios para produção.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SectionCard(title = "Mapa — elementos sobrepostos") {
            val enabledOverlays = MapOverlayElements.parse(settings.mapOverlayElements)
            Text(
                "Escolha o que aparece sobre o mapa. Por predefinição o mapa fica limpo e mostra apenas distância restante, limite de velocidade, velocidade atual e hora de chegada, além da pesquisa (sem rota) e dos controlos compactos da câmara durante a navegação. A atribuição OpenStreetMap permanece sempre visível.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MapOverlayElements.catalog.forEach { option ->
                SwitchRow(
                    label = option.label,
                    checked = option.key in enabledOverlays,
                    onChange = { checked -> update { it.copy(mapOverlayElements = MapOverlayElements.with(it.mapOverlayElements, option.key, checked)) } },
                    supporting = option.description,
                )
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { update { it.copy(mapOverlayElements = MapOverlayElements.default) } }) { Text("Predefinição (limpo)") }
                OutlinedButton(onClick = { update { it.copy(mapOverlayElements = MapOverlayElements.all) } }) { Text("Mostrar tudo") }
                OutlinedButton(onClick = { update { it.copy(mapOverlayElements = "") } }) { Text("Limpar") }
            }
            Text("Elementos ativos: ${enabledOverlays.size} de ${MapOverlayElements.catalog.size}.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }

        SectionCard(title = "Inteligência avançada") {
            SwitchRow("Aprendizagem pessoal local (veículo/perfil)", settings.learningEnabled, { v -> update { it.copy(learningEnabled = v) } }, "Aprende localmente RPM, mudanças, suavidade, consumo por condição e aproximação a curvas. Nada é enviado para a nuvem. Desativar impede novos dados; os existentes mantêm-se até serem eliminados no ecrã Inteligência.")
            SwitchRow("Previsão meteorológica e riscos ambientais", settings.weatherEnabled, { v -> update { it.copy(weatherEnabled = v) } }, "Consulta a Open-Meteo com as coordenadas atuais (dados enviados ao fornecedor configurado) e guarda em cache local. Sem meteorologia, a análise geométrica e de infraestrutura continua offline.")
            Field("Validade da cache meteorológica (minutos, 5–720)", settings.weatherCacheMinutes.toString(), { v -> v.toIntOrNull()?.takeIf { it in 5..720 }?.let { n -> update { it.copy(weatherCacheMinutes = n) } } }, Modifier.fillMaxWidth())
            Text("A calibração do veículo, a memória de estrada, a reprodução 3D e os riscos preditivos são guardados apenas na base de dados local. Pode exportar, reiniciar ou eliminar dados de aprendizagem no ecrã Inteligência.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SectionCard(title = "Endpoints e fontes (avançado)") {
            Field("OSRM base URL", settings.osrmBaseUrl, { v -> update { it.copy(osrmBaseUrl = v) } }, Modifier.fillMaxWidth())
            Field("Valhalla base URL", settings.valhallaBaseUrl, { v -> update { it.copy(valhallaBaseUrl = v) } }, Modifier.fillMaxWidth())
            Field("Nominatim base URL", settings.nominatimBaseUrl, { v -> update { it.copy(nominatimBaseUrl = v) } }, Modifier.fillMaxWidth())
            Field("Overpass API URL", settings.overpassBaseUrl, { v -> update { it.copy(overpassBaseUrl = v) } }, Modifier.fillMaxWidth())
            Field("OpenTopoData base URL", settings.elevationBaseUrl, { v -> update { it.copy(elevationBaseUrl = v) } }, Modifier.fillMaxWidth())
            Field("Conjunto de elevação", settings.elevationDataset, { v -> update { it.copy(elevationDataset = v) } }, Modifier.fillMaxWidth())
            Field("Estilo MapLibre (URL)", settings.mapStyleUrl, { v -> update { it.copy(mapStyleUrl = v) } }, Modifier.fillMaxWidth())
            Field("URL do pacote nacional (Portugal)", settings.nationalPackUrl, { v -> update { it.copy(nationalPackUrl = v) } }, Modifier.fillMaxWidth())
            Field("URL base dos pacotes europeus", settings.europePackBaseUrl, { v -> update { it.copy(europePackBaseUrl = v) } }, Modifier.fillMaxWidth())
            Field("Open-Meteo base URL", settings.weatherBaseUrl, { v -> update { it.copy(weatherBaseUrl = v) } }, Modifier.fillMaxWidth())
            Text("Fonte de tiles para offline", style = MaterialTheme.typography.bodyLarge)
            ChipRow(listOf("openfreemap" to "OpenFreeMap (vetorial)", "custom_raster" to "Raster personalizada"), settings.tileSourceId) { v -> update { it.copy(tileSourceId = v) } }
            Field("URL de tiles personalizada ({z}/{x}/{y})", settings.customTileUrlTemplate, { v -> update { it.copy(customTileUrlTemplate = v) } }, Modifier.fillMaxWidth())
            Field("Atribuição da fonte personalizada", settings.customTileAttribution, { v -> update { it.copy(customTileAttribution = v) } }, Modifier.fillMaxWidth())
            SwitchRow("A fonte personalizada permite descarga offline", settings.customTileOfflineAllowed, { v -> update { it.copy(customTileOfflineAllowed = v) } }, "Ative apenas se o fornecedor autorizar descarregar e guardar os tiles offline.")
            Text("Pedidos usam User-Agent identificativo \"RoadCopilot/1.0\". Nenhuma chave API é incluída no código; todos os fornecedores são substituíveis.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SectionCard(title = "Veículo e OBD-II") {
            Text("Veículo ativo", style = MaterialTheme.typography.bodyLarge)
            ChipRow(vehicles.map { it.id to it.name }, settings.activeVehicleId) { v -> vm.selectVehicle(v) }
            val statusText = when (val s = obdStatus) {
                is ObdConnectionStatus.Connected -> "Ligado (${s.adapter.identifier})"
                is ObdConnectionStatus.Reconnecting -> "A religar (${s.attempt})"
                is ObdConnectionStatus.Failed -> "Falhou: ${s.reason}"
                ObdConnectionStatus.Disconnected -> "Desligado"
                else -> "A ligar/inicializar…"
            }
            InfoRow("Estado OBD-II", statusText, emphasize = true)
            InfoRow("Adaptador selecionado", settings.obdAdapterName?.let { "$it (${settings.obdAdapterAddress})" } ?: "Nenhum")
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    btPermissionLauncher.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN))
                }) { Text("Listar Bluetooth emparelhado") }
                OutlinedButton(onClick = {
                    scope.launch {
                        val found = vm.container.obdDiscovery.bleDevices(5_000)
                        devices.removeAll { it.transport == com.roadcopilot.obd.ObdTransportType.BLE }
                        devices.addAll(found)
                    }
                }) { Text("Procurar BLE (5 s)") }
                Button(onClick = { vm.connectObd() }) { Text("Ligar") }
                OutlinedButton(onClick = { vm.disconnectObd() }) { Text("Desligar") }
            }
            devices.forEach { d ->
                TextButton(onClick = { update { it.copy(obdAdapterAddress = d.address, obdAdapterName = d.name, obdTransport = d.transport.name) } }) {
                    Text("${d.name} · ${d.address} · ${d.transport.name}${if (settings.obdAdapterAddress == d.address) " ✓" else ""}")
                }
            }
            Text("Transporte", style = MaterialTheme.typography.bodyLarge)
            ChipRow(listOf("CLASSIC" to "Bluetooth Classic (SPP)", "BLE" to "Bluetooth LE (GATT)"), settings.obdTransport) { v -> update { it.copy(obdTransport = v) } }
            SwitchRow("Ligar automaticamente ao iniciar navegação", settings.obdAutoConnect, { v -> update { it.copy(obdAutoConnect = v) } })
            Text("Fonte de velocidade preferida", style = MaterialTheme.typography.bodyLarge)
            ChipRow(listOf("PREFER_OBD" to "OBD (com fallback GPS)", "PREFER_GPS" to "GPS (com fallback OBD)"), settings.preferredSpeedSource) { v -> update { it.copy(preferredSpeedSource = v) } }
            Text("Unidades e combustível", style = MaterialTheme.typography.titleMedium)
            ChipRow(ConsumptionUnit.entries.map { it.name to it.symbol }, settings.consumptionUnit) { v -> update { it.copy(consumptionUnit = v) } }
            ChipRow(TemperatureUnit.entries.map { it.name to it.symbol }, settings.temperatureUnit) { v -> update { it.copy(temperatureUnit = v) } }
            ChipRow(TirePressureUnit.entries.map { it.name to it.symbol }, settings.tirePressureUnit) { v -> update { it.copy(tirePressureUnit = v) } }
            ChipRow(FuelType.entries.map { it.name to it.labelPt }, settings.fuelType) { v -> update { it.copy(fuelType = v) } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field("Preço combustível (€/L)", settings.fuelPricePerLiter.toString(), { v -> v.toDoubleOrNull()?.takeIf { it >= 0 && it < 100 }?.let { p -> update { it.copy(fuelPricePerLiter = p) } } }, Modifier.weight(1f))
                Field("Depósito (L)", settings.tankCapacityLiters?.toString() ?: "", { v -> update { it.copy(tankCapacityLiters = v.toDoubleOrNull()?.takeIf { c -> c > 0 && c < 500 }) } }, Modifier.weight(1f))
            }
        }

        SectionCard(title = "Painel e tema") {
            ChipRow(listOf("SYSTEM" to "Sistema", "LIGHT" to "Claro", "DARK" to "Escuro"), settings.themeMode) { v -> update { it.copy(themeMode = v) } }
            SwitchRow("Tema noturno de alto contraste", settings.nightHighContrast, { v -> update { it.copy(nightHighContrast = v) } })
            Field("Ordem dos widgets do painel (separados por vírgula)", widgetOrderDraft, { widgetOrderDraft = it }, Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { update { it.copy(widgetOrder = widgetOrderDraft) } }) { Text("Guardar ordem") }
                OutlinedButton(onClick = {
                    val def = "speed,limit,navigation,next_curve,next_hazard,gear,obd,gps_accuracy,trip_distance,eta"
                    widgetOrderDraft = def; update { it.copy(widgetOrder = def) }
                }) { Text("Predefinida") }
            }
            Text("Chaves: speed, limit, navigation, next_curve, next_hazard, gear, obd, gps_accuracy, trip_distance, eta.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SectionCard(title = "Análise, retenção e privacidade") {
            SwitchRow("Gravar viagens e análises", settings.tripRecordingEnabled, { v -> update { it.copy(tripRecordingEnabled = v) } })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field("Retenção de viagens (dias)", settings.tripRetentionDays.toString(), { v -> v.toIntOrNull()?.takeIf { it in 1..3650 }?.let { n -> update { it.copy(tripRetentionDays = n) } } }, Modifier.weight(1f))
                Field("Retenção de telemetria (dias)", settings.telemetryRetentionDays.toString(), { v -> v.toIntOrNull()?.takeIf { it in 1..3650 }?.let { n -> update { it.copy(telemetryRetentionDays = n) } } }, Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { scope.launch { vm.container.telemetry.cleanupRetention(settings.telemetryRetentionDays) } }) { Text("Limpar telemetria antiga") }
                OutlinedButton(onClick = {
                    scope.launch {
                        val json = buildJsonObject {
                            put("exportedAtMillis", System.currentTimeMillis())
                            put("application", "Road Copilot")
                            put("privacy", "Exportação local; nenhum dado foi transmitido.")
                            put("trips", buildJsonArray {
                                trips.forEach { t ->
                                    add(buildJsonObject {
                                        put("id", t.id); put("vehicleId", t.vehicleId); put("startedAt", t.startedAt); put("endedAt", t.endedAt)
                                        put("distanceMeters", t.distanceMeters); put("totalDurationMs", t.totalDurationMs); put("movingDurationMs", t.movingDurationMs)
                                        put("maxSpeedKmh", t.maxSpeedKmh ?: 0.0); put("averageSpeedKmh", t.averageSpeedKmh ?: 0.0)
                                        put("fuelConsumedLiters", t.fuelConsumedLiters ?: 0.0); put("averageConsumptionL100", t.averageConsumptionL100 ?: 0.0)
                                        put("curveCount", t.curveCount); put("hazardCount", t.hazardCount); put("activeProfileId", t.activeProfileId ?: "")
                                    })
                                }
                            })
                        }.toString()
                        val file = File(context.getExternalFilesDir(null) ?: context.filesDir, "roadcopilot_trips_export.json")
                        runCatching { file.writeText(json) }.onSuccess { exportPath = file.absolutePath }.onFailure { exportPath = "Falha ao exportar: ${it.message}" }
                    }
                }) { Text("Exportar viagens (JSON)") }
            }
            exportPath?.let { Text("Exportado para: $it", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
            Text("Todos os dados (localização, telemetria, viagens, diagnósticos) ficam apenas neste dispositivo. Não existe envio de telemetria nem análises para servidores. Pedidos externos limitam-se às funções que invoca (rotas, pesquisa explícita, corredor Overpass, elevação, tiles). Pode eliminar viagens ou regiões em baixo.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Retenção de viagens configurada: ${settings.tripRetentionDays} dias (a limpeza automática de viagens antigas está prevista na base de dados e deve ser executada periodicamente).", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SectionCard(title = "Modo de programador e simulação") {
            SwitchRow("Ativar modo de programador", settings.developerMode, { v ->
                update { if (!v) it.copy(developerMode = false, simulationEnabled = false, mockObdEnabled = false, simulationGpsDropout = false) else it.copy(developerMode = true) }
            })
            if (settings.developerMode) {
                SwitchRow("Navegação com GPS simulado", settings.simulationEnabled, { v -> update { it.copy(simulationEnabled = v) } }, "O simulador percorre a rota planeada à velocidade escolhida; cada posição é marcada como simulação.")
                SwitchRow("Simular perda de sinal GPS durante a simulação", settings.simulationGpsDropout, { v -> update { it.copy(simulationGpsDropout = v) } })
                SwitchRow("Adaptador OBD simulado", settings.mockObdEnabled, { v -> update { it.copy(mockObdEnabled = v) } }, "Substitui o adaptador real por um veículo simulado. Todos os valores aparecem com origem SIMULAÇÃO.")
                SliderRow("Velocidade simulada", settings.simulatedSpeedKmh.toFloat(), 0f..150f, { v -> update { it.copy(simulatedSpeedKmh = v.toDouble()) }; vm.updateSimulatedSpeed(v.toDouble()) }, display = "${formatNumber(settings.simulatedSpeedKmh, 0)} km/h")
                SwitchRow("Mostrar curvas/perigos no mapa (depuração)", settings.showCurveDebugOverlay, { v -> update { it.copy(showCurveDebugOverlay = v) } })
                Text("O modo de programador permite validar o assistente sem conduzir. Dados simulados nunca são apresentados como medições reais.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    if (showLanguageDialog) {
        AlertDialog(
            onDismissRequest = { showLanguageDialog = false },
            title = { Text("Idioma da aplicação") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "Selecione o idioma da interface, voz, instruções e pesquisa.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    LanguageCatalog.languages.forEach { language ->
                        val selected = LanguageCatalog.normalize(settings.appLanguage) == language.tag
                        TextButton(
                            onClick = { vm.setAppLanguage(language.tag); showLanguageDialog = false },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                "${if (selected) "✓ " else ""}${language.nativeName} — ${language.englishName} (${language.tag})",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showLanguageDialog = false }) { Text("Fechar") } },
        )
    }
    if (showDuplicate) {
        AlertDialog(
            onDismissRequest = { showDuplicate = false },
            title = { Text("Duplicar perfil") },
            text = { Field("Nome do novo perfil", duplicateName, { duplicateName = it }, Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(onClick = { showDuplicate = false; vm.duplicateProfile(profile.profileId, duplicateName) }) { Text("Criar e ativar") } },
            dismissButton = { TextButton(onClick = { showDuplicate = false }) { Text("Cancelar") } },
        )
    }
}
