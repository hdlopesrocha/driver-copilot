package com.roadcopilot.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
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
import com.roadcopilot.database.VehicleProfileEntity
import com.roadcopilot.design.SectionCard
import com.roadcopilot.design.StatusBadge
import com.roadcopilot.vehicle.BikeType
import com.roadcopilot.vehicle.VehicleCatalog
import com.roadcopilot.vehicle.VehicleCatalogEntry
import com.roadcopilot.vehicle.VehicleConfig
import com.roadcopilot.vehicle.VehicleType

private fun configSummary(cfg: VehicleConfig): String = buildString {
    append(cfg.vehicleType.labelPt)
    cfg.bikeType?.let { append(" · ${it.labelPt}") }
    when {
        cfg.tyreIsBicycle() -> {
            if (cfg.chainringsTeeth.isNotEmpty()) append(" · prato ${cfg.chainringsTeeth.joinToString("/")}T")
            if (cfg.cassetteTeeth.isNotEmpty()) append(" · cassete ${cfg.cassetteTeeth.first()}-${cfg.cassetteTeeth.last()}T (${cfg.cassetteTeeth.size} carretos)")
            if (cfg.usesBicycleTransmission) {
                val gear = cfg.cassetteTeeth.firstOrNull()?.let { sprocket ->
                    cfg.chainringsTeeth.lastOrNull()?.let { ring -> "$ring/$sprocket" }
                }
                if (gear != null) {
                    cfg.bicycleCadenceRpm(20.0, cfg.chainringsTeeth.last(), cfg.cassetteTeeth.first())?.let { cadence ->
                        append(" · exemplo 20 km/h em $gear: ~${formatNumber(cadence, 0)} rpm")
                    }
                }
            }
            cfg.batteryCapacityWh?.let { append(" · ${formatNumber(it, 0)} Wh") }
            cfg.typicalWhPerKm?.let { append(" · ${formatNumber(it, 1)} Wh/km") }
        }
        else -> {
            if (cfg.displacementCc != null) append(" · ${cfg.displacementCc} cc")
            if (cfg.engineType == com.roadcopilot.vehicle.EngineType.ELECTRIC) {
                cfg.batteryCapacityWh?.let { append(" · ${formatNumber(it, 0)} Wh") }
                cfg.typicalWhPerKm?.let { append(" · ${formatNumber(it, 0)} Wh/km") }
            } else {
                cfg.gearCount?.let { append(" · ${it} mudanças") }
                cfg.transmissionType.labelPt.let { append(" · $it") }
                cfg.typicalConsumptionL100?.let { append(" · ${formatNumber(it, 1)} L/100 km") }
            }
        }
    }
    cfg.curbWeightKg?.let { append(" · ${formatNumber(it, 0)} kg") }
    cfg.maxLoadKg?.let { append(" · carga máx. ${formatNumber(it, 0)} kg") }
}

private fun VehicleConfig.tyreIsBicycle(): Boolean = isCycleLike

@Composable
fun GarageScreen(vm: AppViewModel, modifier: Modifier = Modifier) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val vehicles by vm.vehicles.collectAsStateWithLifecycle()
    val allProfiles by vm.allVehicleProfiles.collectAsStateWithLifecycle()
    val navUi by vm.navUi.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var typeFilter by rememberSaveable { mutableStateOf("") }
    var editorOpen by rememberSaveable { mutableStateOf(false) }
    var editingVehicle by remember { mutableStateOf<VehicleEntity?>(null) }
    var editingProfile by remember { mutableStateOf<VehicleProfileEntity?>(null) }

    val profilesByVehicle = remember(allProfiles) { allProfiles.groupBy { it.vehicleId }.mapValues { it.value.first() } }
    fun configFor(vehicleId: String): VehicleConfig? =
        profilesByVehicle[vehicleId]?.let { profile -> vm.container.run { profile.toConfig() } }
    val activeVehicle = vehicles.firstOrNull { it.id == settings.activeVehicleId } ?: vehicles.firstOrNull()
    val activeConfig = activeVehicle?.let { configFor(it.id) } ?: VehicleConfig.defaultPetrolManual()

    ScreenColumn(modifier) {
        SectionCard(title = "Veículo ativo") {
            if (activeVehicle != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    StatusBadge(activeConfig.vehicleType.labelPt, MaterialTheme.colorScheme.primary)
                    if (activeConfig.bikeType != null) StatusBadge(activeConfig.bikeType!!.labelPt, MaterialTheme.colorScheme.primary)
                    if (navUi.active) StatusBadge("EM NAVEGAÇÃO", Color(0xFF39D98A))
                    if (navUi.plannedRoutes.isNotEmpty() && !navUi.active) StatusBadge("ROTA PLANEADA", MaterialTheme.colorScheme.primary)
                }
                Text(activeVehicle.name, style = MaterialTheme.typography.titleLarge)
                activeVehicle.make?.let { make ->
                    Text(listOfNotNull(make, activeVehicle.model, activeVehicle.year?.toString()).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(configSummary(activeConfig), style = MaterialTheme.typography.bodyLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        editingVehicle = activeVehicle
                        editingProfile = profilesByVehicle[activeVehicle.id]
                        editorOpen = true
                    }) { Text("Editar propriedades") }
                }
                Text(
                    "O veículo ativo define o perfil de encaminhamento (bicicleta para bicicletas, bicicletas elétricas e trotinetes), as opções de rota ajustadas, o modelo de recomendação de mudanças sem OBD e os dados usados quando o OBD está ativo.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        SectionCard(title = "Adicionar veículo ao catálogo") {
            Text(
                "Catálogo completo com automóveis, furgões, motociclos, bicicletas de estrada/montanha/híbridas, bicicletas elétricas e trotinetes elétricas, com relações de caixa, curvas de binário, pesos, consumos e dentes de prato/cassete indicativos. Pode editar qualquer propriedade depois de adicionar.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                label = { Text("Pesquisar no catálogo (marca, modelo, tipo…)") },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
            )
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = typeFilter.isBlank(), onClick = { typeFilter = "" }, label = { Text("Todos") })
                VehicleType.entries.forEach { type ->
                    FilterChip(selected = typeFilter == type.name, onClick = { typeFilter = if (typeFilter == type.name) "" else type.name }, label = { Text(type.labelPt) })
                }
            }
            val filterType = runCatching { VehicleType.valueOf(typeFilter) }.getOrNull()
            val results = remember(query, typeFilter) { VehicleCatalog.search(query, filterType, limit = 25) }
            if (results.isEmpty()) {
                Text("Nenhum veículo do catálogo corresponde à pesquisa.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                results.forEach { entry ->
                    CatalogResultRow(vm, entry, vehicles)
                }
            }
            OutlinedButton(onClick = {
                editingVehicle = null
                editingProfile = null
                editorOpen = true
            }) { Text("Criar veículo personalizado") }
        }

        SectionCard(title = "Os meus veículos (${vehicles.size})") {
            if (vehicles.isEmpty()) {
                Text("Sem veículos guardados.", style = MaterialTheme.typography.bodyLarge)
            }
            vehicles.forEach { vehicle ->
                val cfg = configFor(vehicle.id)
                val isActive = vehicle.id == settings.activeVehicleId
                Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(vehicle.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        if (isActive) StatusBadge("ATIVO", Color(0xFF39D98A))
                        if (vehicle.id == "default") StatusBadge("PREDEFINIDO", MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val details = listOfNotNull(vehicle.make, vehicle.model, vehicle.year?.toString()).joinToString(" · ")
                    if (details.isNotBlank()) {
                        Text(details, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (cfg != null) Text(configSummary(cfg), style = MaterialTheme.typography.bodyMedium)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!isActive) {
                            Button(onClick = { vm.selectVehicle(vehicle.id) }, enabled = !navUi.active) { Text("Selecionar") }
                        }
                        OutlinedButton(onClick = {
                            editingVehicle = vehicle
                            editingProfile = profilesByVehicle[vehicle.id]
                            editorOpen = true
                        }) { Text("Editar") }
                        if (vehicle.id != "default" && !isActive && !vehicle.isDefault) {
                            OutlinedButton(onClick = { vm.deleteVehicle(vehicle) }, enabled = !navUi.active) { Text("Eliminar") }
                        }
                    }
                }
            }
            Text(
                "Ao planear uma rota em Rota completa pode escolher o veículo e o tipo de rota; as opções são ajustadas ao veículo selecionado (por exemplo, bicicletas evitam autoestradas e uma bicicleta de estrada evita caminhos não pavimentados, enquanto uma de montanha os permite).",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (editorOpen) {
        VehicleEditorDialog(
            vm = vm,
            vehicle = editingVehicle,
            profile = editingProfile,
            onDismiss = { editorOpen = false; editingVehicle = null; editingProfile = null },
        )
    }
}

@Composable
private fun CatalogResultRow(vm: AppViewModel, entry: VehicleCatalogEntry, vehicles: List<VehicleEntity>) {
    val catalogId = "catalog-" + entry.id
    val existing = vehicles.firstOrNull { it.id == catalogId }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(entry.displayName, style = MaterialTheme.typography.titleMedium)
                Text(entry.summaryPt() + (entry.yearLabel?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (existing != null) {
                OutlinedButton(onClick = { vm.selectVehicle(catalogId) }, enabled = !vm.navUi.value.active) { Text("Selecionar") }
            } else {
                Button(onClick = { vm.addVehicleFromCatalog(entry) }) { Text("Adicionar") }
            }
        }
    }
}
