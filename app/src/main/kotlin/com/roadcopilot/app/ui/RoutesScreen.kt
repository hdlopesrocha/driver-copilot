package com.roadcopilot.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import com.roadcopilot.database.RouteEntity
import com.roadcopilot.design.SectionCard
import com.roadcopilot.design.StatusBadge

@Composable
fun RoutesScreen(
    vm: AppViewModel,
    modifier: Modifier = Modifier,
    onOpenRouteOverview: () -> Unit = {},
    onOpenMap: () -> Unit = {},
) {
    val navUi by vm.navUi.collectAsStateWithLifecycle()
    val savedRoutes by vm.savedRoutes.collectAsStateWithLifecycle()
    var routeName by rememberSaveable { mutableStateOf("") }
    var exportTarget by remember { mutableStateOf<RouteEntity?>(null) }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importGpx(uri)
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri ->
        val target = exportTarget
        if (uri != null && target != null) vm.exportRouteGpx(target, uri)
        exportTarget = null
    }

    ScreenColumn(modifier) {
        SectionCard(title = "Importar GPX e guardar a rota atual") {
            Text(
                "Importe um ficheiro GPX (trilho ou rota) para o gestor de rotas ou guarde a rota planeada/ativa atual com um instantâneo offline. As rotas importadas podem ser carregadas no mapa, ter os pontos inicial/final alterados em Rota completa, iniciadas e exportadas novamente em GPX. Em modo GPX, ao iniciar fora do trilho é calculado o caminho mais curto para se juntar ao trilho.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { importLauncher.launch(arrayOf("application/gpx+xml", "application/xml", "text/xml", "*/*")) }) {
                    Text("Importar GPX")
                }
                val currentRoute = navUi.route ?: navUi.plannedRoutes.getOrNull(navUi.selectedRouteIndex)
                if (currentRoute != null) {
                    Text(
                        "Rota atual: ${navUi.destinationName ?: "rota"} · ${formatDistance(currentRoute.distanceMeters)}",
                        style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f),
                    )
                }
            }
            if (navUi.active || navUi.route != null || navUi.plannedRoutes.isNotEmpty()) {
                OutlinedTextField(
                    value = routeName, onValueChange = { routeName = it },
                    label = { Text("Nome para guardar a rota atual (opcional)") },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.saveCurrentRoute(routeName.ifBlank { null }); routeName = "" }) {
                        Text("Guardar rota atual")
                    }
                    if (navUi.route != null || navUi.plannedRoutes.isNotEmpty()) {
                        OutlinedButton(onClick = onOpenRouteOverview) { Text("Abrir rota completa") }
                    }
                }
            } else {
                Text(
                    "Não existe uma rota ativa ou planeada. Planeie um destino no mapa ou importe um GPX.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        SectionCard(title = "Rotas guardadas (${savedRoutes.size})") {
            if (savedRoutes.isEmpty()) {
                Text(
                    "Ainda não existem rotas guardadas. As rotas navegadas são guardadas automaticamente; também pode guardar a rota atual ou importar um GPX.",
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            savedRoutes.forEach { route ->
                Column(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(route.name ?: route.destinationName ?: "Rota", style = MaterialTheme.typography.titleMedium)
                    val profileLabel = when (route.profile.uppercase()) {
                        "BICYCLE" -> "Bicicleta"
                        "FOOT" -> "A pé"
                        else -> "Automóvel"
                    }
                    Text(
                        "${formatDistance(route.distanceMeters)} · ${formatDuration(route.durationSeconds)} · $profileLabel · ${route.providerId} · ${formatDate(route.createdAt)}",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        StatusBadge(
                            if (route.isOfflineCapable) "Instantâneo offline disponível" else "Sem instantâneo offline",
                            if (route.isOfflineCapable) Color(0xFF39D98A) else Color(0xFFB300),
                        )
                        if (route.providerId == "gpx") StatusBadge("GPX", MaterialTheme.colorScheme.primary)
                        if (route.avoidTolls) StatusBadge("Sem portagens", MaterialTheme.colorScheme.primary)
                        if (route.avoidHighways) StatusBadge("Sem autoestradas", MaterialTheme.colorScheme.primary)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(onClick = { vm.loadSavedRoute(route); onOpenRouteOverview() }, enabled = !navUi.active && route.isOfflineCapable) {
                            Text("Carregar / editar pontos")
                        }
                        OutlinedButton(onClick = { vm.startSavedRoute(route); onOpenMap() }, enabled = !navUi.active && route.isOfflineCapable) {
                            Text("Navegar")
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = {
                            exportTarget = route
                            val base = (route.name ?: route.destinationName ?: "rota").replace(Regex("[^A-Za-z0-9_-]+"), "_").ifBlank { "rota" }
                            exportLauncher.launch("$base.gpx")
                        }, enabled = route.isOfflineCapable) { Text("Exportar GPX") }
                        OutlinedButton(onClick = { vm.deleteSavedRoute(route) }, enabled = !navUi.active) { Text("Eliminar") }
                    }
                }
            }
        }
    }
}
