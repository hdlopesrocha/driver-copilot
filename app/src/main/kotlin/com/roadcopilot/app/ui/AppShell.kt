package com.roadcopilot.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.DirectionsWalk
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Navigation
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.roadcopilot.app.AppViewModel
import com.roadcopilot.design.LocalAppLocalizer
import com.roadcopilot.design.RoadCopilotTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AppSection(val label: String, val icon: ImageVector) {
    MAP("Mapa", Icons.Outlined.Map),
    DRIVE("Conduzir", Icons.Outlined.DirectionsCar),
    PEDESTRIAN("Pedestre", Icons.Outlined.DirectionsWalk),
    HUD("HUD", Icons.Outlined.Fullscreen),
    ROUTE_OVERVIEW("Rota completa", Icons.Outlined.Navigation),
    ROUTES("Rotas e GPX", Icons.Outlined.Route),
    GARAGE("Garagem", Icons.Outlined.DirectionsCar),
    DASHBOARD("Painel de condução", Icons.Outlined.Speed),
    COPILOT("Road Copilot", Icons.Outlined.RecordVoiceOver),
    INTELLIGENCE("Inteligência", Icons.Outlined.AutoAwesome),
    VEHICLE("Veículo", Icons.Outlined.DirectionsCar),
    TRIPS("Estatísticas de viagem", Icons.Outlined.BarChart),
    HEALTH("Saúde do veículo", Icons.Outlined.Build),
    OFFLINE("Mapas offline", Icons.Outlined.CloudDownload),
    SETTINGS("Definições", Icons.Outlined.Settings),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoadCopilotRoot(vm: AppViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var localizationVersion by remember { mutableStateOf(0) }
    LaunchedEffect(settings.appLanguage) {
        withContext(Dispatchers.IO) { UiTranslator.activate(context, settings.appLanguage) }
        localizationVersion++
    }
    val localizer = remember(localizationVersion) { { text: String -> UiTranslator.translate(text) } }
    CompositionLocalProvider(LocalAppLocalizer provides localizer) {
    RoadCopilotTheme(themeMode = settings.themeMode, nightHighContrast = settings.nightHighContrast) {
        var section by rememberSaveable { mutableStateOf(AppSection.MAP) }
        // Camera preferences survive section changes (Mapa <-> Rota completa) during the session.
        var mapIs3D by rememberSaveable { mutableStateOf(false) }
        var mapCompassOrientation by rememberSaveable { mutableStateOf(false) }
        var mapFollowMovement by rememberSaveable { mutableStateOf(true) }
        // Live map camera mode shared by Conduzir and HUD (GPS heading-up, GPS north-up or free).
        var liveMapMode by rememberSaveable { mutableStateOf(LiveMapMode.GPS_HEADING_UP) }
        // Never capture the initial default AppSettings value in saveable state: the DataStore flow
        // emits asynchronously, so an accepted notice could otherwise reappear on cold start.
        var safetyNoticeDismissed by rememberSaveable { mutableStateOf(false) }
        val showSafetyNotice = !safetyNoticeDismissed && !settings.safetyNoticeAccepted
        val drawerState = rememberDrawerState(DrawerValue.Closed)
        val scope = rememberCoroutineScope()
        val snackbar = remember { SnackbarHostState() }
        val message by vm.message.collectAsStateWithLifecycle()
        val intelligenceMessage by vm.intelligenceMessage.collectAsStateWithLifecycle()
        val navUi by vm.navUi.collectAsStateWithLifecycle()
        LaunchedEffect(message, localizationVersion) {
            message?.let { snackbar.showSnackbar(UiTranslator.translate(it)); vm.consumeMessage() }
        }
        LaunchedEffect(intelligenceMessage, localizationVersion) {
            intelligenceMessage?.let { snackbar.showSnackbar(UiTranslator.translate(it)); vm.consumeIntelligenceMessage() }
        }
        if (showSafetyNotice) {
            AlertDialog(
                onDismissRequest = { },
                title = { Text("Antes de conduzir") },
                text = {
                    Text(
                        "O Road Copilot é um assistente informativo. As análises de curvas, perigos e mudanças são estimativas baseadas em mapas e sensores e podem estar incompletas ou erradas. " +
                            "Não substitui a atenção do condutor, os sinais de trânsito nem os limites legais. O veículo nunca é controlado pela aplicação e nenhuma velocidade sugerida garante passagem segura. " +
                            "Não manuseie o telemóvel durante a condução.",
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        safetyNoticeDismissed = true
                        vm.updateSettings { it.copy(safetyNoticeAccepted = true) }
                    }) { Text("Compreendo") }
                },
            )
        }
        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                ModalDrawerSheet {
                    Column(modifier = Modifier.padding(18.dp).verticalScroll(rememberScrollState())) {
                        Text("Road Copilot", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        Text(
                            if (settings.simulationEnabled && settings.developerMode) "Modo de simulação ativo" else "Assistente inteligente de condução",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(14.dp))
                        AppSection.entries.forEach { item ->
                            NavigationDrawerItem(
                                label = { Text(item.label, style = MaterialTheme.typography.titleMedium) },
                                icon = { Icon(item.icon, contentDescription = null) },
                                selected = section == item,
                                onClick = {
                                    section = item
                                    scope.launch { drawerState.close() }
                                },
                                modifier = Modifier.padding(vertical = 2.dp),
                            )
                        }
                        Spacer(Modifier.height(16.dp))
                        Text("© OpenStreetMap contributors · ODbL 1.0", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
        ) {
            val fullBleedMap = section == AppSection.MAP || section == AppSection.DRIVE || section == AppSection.PEDESTRIAN || section == AppSection.HUD
            Scaffold(
                topBar = {
                    if (!fullBleedMap) {
                        TopAppBar(
                            title = {
                                Column {
                                    Text(section.label, style = MaterialTheme.typography.titleLarge)
                                    if (navUi.active) {
                                        Text(
                                            "● Navegação ativa — ${navUi.destinationName ?: ""}" + if (navUi.simulation) " (simulação)" else "",
                                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            },
                            navigationIcon = {
                                IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                    Icon(Icons.Default.Menu, contentDescription = "Menu")
                                }
                            },
                        )
                    }
                },
                contentWindowInsets = if (fullBleedMap) WindowInsets(0, 0, 0, 0) else ScaffoldDefaults.contentWindowInsets,
                snackbarHost = { SnackbarHost(snackbar) },
            ) { padding ->
                val modifier = if (fullBleedMap) Modifier.fillMaxSize() else Modifier.padding(padding).fillMaxWidth()
                when (section) {
                    AppSection.MAP -> MapScreen(
                        vm = vm,
                        modifier = modifier,
                        cameraPreferences = MapCameraPreferences(mapIs3D, mapCompassOrientation, mapFollowMovement),
                        onCameraPreferencesChange = { prefs ->
                            mapIs3D = prefs.is3D
                            mapCompassOrientation = prefs.compassOrientation
                            mapFollowMovement = prefs.followMovement
                        },
                        onOpenMenu = { scope.launch { drawerState.open() } },
                        onOpenRouteOverview = { section = AppSection.ROUTE_OVERVIEW },
                    )
                    AppSection.DRIVE -> DriveScreen(
                        vm = vm,
                        modifier = modifier,
                        liveMapMode = liveMapMode,
                        onLiveMapModeChange = { liveMapMode = it },
                        onOpenMenu = { scope.launch { drawerState.open() } },
                        onOpenRouteOverview = { section = AppSection.ROUTE_OVERVIEW },
                        onStartNavigation = { vm.startNavigation() },
                    )
                    AppSection.PEDESTRIAN -> PedestrianScreen(
                        vm = vm,
                        modifier = modifier,
                        onOpenMenu = { scope.launch { drawerState.open() } },
                        onOpenRouteOverview = { section = AppSection.ROUTE_OVERVIEW },
                        onStartNavigation = { vm.startNavigation() },
                    )
                    AppSection.HUD -> HudScreen(
                        vm = vm,
                        modifier = modifier,
                        liveMapMode = liveMapMode,
                        onLiveMapModeChange = { liveMapMode = it },
                        onOpenMenu = { scope.launch { drawerState.open() } },
                        onOpenRouteOverview = { section = AppSection.ROUTE_OVERVIEW },
                        onStartNavigation = { vm.startNavigation() },
                    )
                    AppSection.ROUTE_OVERVIEW -> RouteOverviewScreen(vm, modifier, onOpenMap = { section = AppSection.MAP })
                    AppSection.ROUTES -> RoutesScreen(
                        vm = vm, modifier = modifier,
                        onOpenRouteOverview = { section = AppSection.ROUTE_OVERVIEW },
                        onOpenMap = { section = AppSection.MAP },
                    )
                    AppSection.GARAGE -> GarageScreen(vm, modifier)
                    AppSection.DASHBOARD -> DashboardScreen(vm, modifier) { section = it }
                    AppSection.COPILOT -> CopilotScreen(vm, modifier)
                    AppSection.INTELLIGENCE -> IntelligenceScreen(vm, modifier)
                    AppSection.VEHICLE -> VehicleScreen(vm, modifier)
                    AppSection.TRIPS -> TripsScreen(vm, modifier)
                    AppSection.HEALTH -> HealthScreen(vm, modifier)
                    AppSection.OFFLINE -> OfflineScreen(vm, modifier)
                    AppSection.SETTINGS -> SettingsScreen(vm, modifier)
                }
            }
        }
    }
    }
}
