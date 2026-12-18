package com.roadcopilot.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import com.roadcopilot.app.AppViewModel
import com.roadcopilot.database.VehicleEntity
import com.roadcopilot.database.VehicleProfileEntity
import com.roadcopilot.vehicle.BikeType
import com.roadcopilot.vehicle.EngineType
import com.roadcopilot.vehicle.FuelType
import com.roadcopilot.vehicle.TransmissionType
import com.roadcopilot.vehicle.VehicleConfig
import com.roadcopilot.vehicle.VehicleType

@Composable
fun VehicleEditorDialog(
    vm: AppViewModel,
    vehicle: VehicleEntity?,
    profile: VehicleProfileEntity?,
    onDismiss: () -> Unit,
) {
    val initialConfig = remember { profile?.let { p -> vm.container.run { p.toConfig() } } ?: VehicleConfig.defaultPetrolManual() }
    var name by rememberSaveable { mutableStateOf(vehicle?.name ?: initialConfig.name.ifBlank { "O meu veículo" }) }
    var make by rememberSaveable { mutableStateOf(vehicle?.make ?: initialConfig.make ?: "") }
    var model by rememberSaveable { mutableStateOf(vehicle?.model ?: initialConfig.model ?: "") }
    var year by rememberSaveable { mutableStateOf((vehicle?.year ?: initialConfig.year)?.toString() ?: "") }
    var vehicleType by rememberSaveable { mutableStateOf(initialConfig.vehicleType.name) }
    var bikeType by rememberSaveable { mutableStateOf(initialConfig.bikeType?.name ?: "") }
    var engineType by rememberSaveable { mutableStateOf(initialConfig.engineType.name) }
    var fuelType by rememberSaveable { mutableStateOf(initialConfig.fuelType.name) }
    var transmission by rememberSaveable { mutableStateOf(initialConfig.transmissionType.name) }
    var displacementCc by rememberSaveable { mutableStateOf(initialConfig.displacementCc?.toString() ?: "") }
    var maxRpm by rememberSaveable { mutableStateOf(initialConfig.maxRpm.toInt().toString()) }
    var idleRpm by rememberSaveable { mutableStateOf(initialConfig.idleRpm.toInt().toString()) }
    var recMin by rememberSaveable { mutableStateOf(initialConfig.recommendedRpmMin?.toInt()?.toString() ?: "") }
    var recMax by rememberSaveable { mutableStateOf(initialConfig.recommendedRpmMax?.toInt()?.toString() ?: "") }
    var gearCount by rememberSaveable { mutableStateOf(initialConfig.gearCount?.toString() ?: "") }
    var ratiosText by rememberSaveable { mutableStateOf(initialConfig.gearRatios.joinToString(", ") { it.toString() }) }
    var finalDrive by rememberSaveable { mutableStateOf(initialConfig.finalDriveRatio?.toString() ?: "") }
    var wheelRadius by rememberSaveable { mutableStateOf(initialConfig.wheelRadiusMeters.toString()) }
    var tank by rememberSaveable { mutableStateOf(initialConfig.tankCapacityLiters?.toString() ?: "") }
    var price by rememberSaveable { mutableStateOf(initialConfig.fuelPricePerLiter?.toString() ?: "") }
    var torqueText by rememberSaveable { mutableStateOf(initialConfig.torqueCurve.joinToString(", ") { "${it.rpm.toInt()}:${it.torqueNm.toInt()}" }) }
    var curbWeight by rememberSaveable { mutableStateOf(initialConfig.curbWeightKg?.toString() ?: "") }
    var maxLoad by rememberSaveable { mutableStateOf(initialConfig.maxLoadKg?.toString() ?: "") }
    var consumption by rememberSaveable { mutableStateOf(initialConfig.typicalConsumptionL100?.toString() ?: "") }
    var chainringsText by rememberSaveable { mutableStateOf(initialConfig.chainringsTeeth.joinToString("/")) }
    var cassetteText by rememberSaveable { mutableStateOf(initialConfig.cassetteTeeth.joinToString(", ")) }
    var batteryWh by rememberSaveable { mutableStateOf(initialConfig.batteryCapacityWh?.toString() ?: "") }
    var whPerKm by rememberSaveable { mutableStateOf(initialConfig.typicalWhPerKm?.toString() ?: "") }

    fun parseTeeth(text: String): List<Int> = text.split('/', ',', ';', ' ')
        .mapNotNull { it.trim().toIntOrNull()?.takeIf { n -> n in 5..100 } }

    fun parseTorque(text: String): List<com.roadcopilot.vehicle.TorquePoint> = text.split(',', ';')
        .mapNotNull { piece ->
            val parts = piece.split(':', '=', '@')
            if (parts.size < 2) return@mapNotNull null
            val rpm = parts[0].trim().toDoubleOrNull() ?: return@mapNotNull null
            val nm = parts[1].trim().toDoubleOrNull() ?: return@mapNotNull null
            if (rpm in 500.0..15_000.0 && nm in 1.0..2_000.0) com.roadcopilot.vehicle.TorquePoint(rpm, nm) else null
        }

    fun buildConfig(): VehicleConfig {
        val type = runCatching { VehicleType.valueOf(vehicleType) }.getOrDefault(VehicleType.CAR)
        val effectiveEngine = if (type.isCycleLike) {
            if (type == VehicleType.E_BIKE || type == VehicleType.E_SCOOTER) EngineType.ELECTRIC else EngineType.OTHER
        } else runCatching { EngineType.valueOf(engineType) }.getOrDefault(EngineType.PETROL)
        val effectiveFuel = if (type.isCycleLike) {
            if (type == VehicleType.E_BIKE || type == VehicleType.E_SCOOTER) FuelType.ELECTRIC else FuelType.OTHER
        } else runCatching { FuelType.valueOf(fuelType) }.getOrDefault(FuelType.PETROL)
        val effectiveTransmission = if (type.isCycleLike) {
            if (type == VehicleType.E_SCOOTER) TransmissionType.ELECTRIC else TransmissionType.MANUAL
        } else runCatching { TransmissionType.valueOf(transmission) }.getOrDefault(TransmissionType.MANUAL)
        val chosenBikeType = bikeType.takeIf { it.isNotBlank() }?.let { runCatching { BikeType.valueOf(it) }.getOrNull() }
        return initialConfig.copy(
            name = name.trim().ifBlank { "Veículo" },
            make = make.trim().ifBlank { null },
            model = model.trim().ifBlank { null },
            year = year.toIntOrNull(),
            vehicleType = type,
            bikeType = chosenBikeType,
            engineType = effectiveEngine,
            fuelType = effectiveFuel,
            transmissionType = effectiveTransmission,
            displacementCc = displacementCc.toIntOrNull(),
            maxRpm = if (type.isCycleLike) 0.0 else (maxRpm.toDoubleOrNull() ?: 6500.0),
            idleRpm = if (type.isCycleLike) 0.0 else (idleRpm.toDoubleOrNull() ?: 800.0),
            recommendedRpmMin = if (type.isCycleLike) null else recMin.toDoubleOrNull(),
            recommendedRpmMax = if (type.isCycleLike) null else recMax.toDoubleOrNull(),
            torqueCurve = if (type.isCycleLike) emptyList() else parseTorque(torqueText),
            gearCount = if (type.isCycleLike) null else gearCount.toIntOrNull(),
            gearRatios = if (type.isCycleLike) emptyList() else ratiosText.split(",", ";").mapNotNull { it.trim().toDoubleOrNull() },
            finalDriveRatio = if (type.isCycleLike) null else finalDrive.toDoubleOrNull(),
            wheelRadiusMeters = wheelRadius.toDoubleOrNull() ?: if (type.isCycleLike) 0.35 else 0.31,
            tankCapacityLiters = if (type.isCycleLike) null else tank.toDoubleOrNull(),
            fuelPricePerLiter = if (type.isCycleLike) null else price.toDoubleOrNull(),
            curbWeightKg = curbWeight.toDoubleOrNull(),
            maxLoadKg = maxLoad.toDoubleOrNull(),
            typicalConsumptionL100 = if (type.isCycleLike) null else consumption.toDoubleOrNull(),
            chainringsTeeth = if (type.isBicycleLike) parseTeeth(chainringsText) else emptyList(),
            cassetteTeeth = if (type.isBicycleLike) parseTeeth(cassetteText) else emptyList(),
            batteryCapacityWh = if (type == VehicleType.E_BIKE || type == VehicleType.E_SCOOTER || effectiveEngine == EngineType.ELECTRIC) batteryWh.toDoubleOrNull() else null,
            typicalWhPerKm = if (type == VehicleType.E_BIKE || type == VehicleType.E_SCOOTER || effectiveEngine == EngineType.ELECTRIC) whPerKm.toDoubleOrNull() else null,
        )
    }

    val typeEnum = runCatching { VehicleType.valueOf(vehicleType) }.getOrDefault(VehicleType.CAR)
    val config = buildConfig()
    val issues = config.validate()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Veículo e propriedades") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Nome do veículo") }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(make, { make = it }, label = { Text("Marca") }, modifier = Modifier.weight(1f))
                    OutlinedTextField(model, { model = it }, label = { Text("Modelo") }, modifier = Modifier.weight(1f))
                }
                OutlinedTextField(year, { year = it.filter(Char::isDigit).take(4) }, label = { Text("Ano") }, modifier = Modifier.fillMaxWidth())
                Text("Tipo de veículo", style = MaterialTheme.typography.titleMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    VehicleType.entries.forEach { t ->
                        FilterChip(selected = vehicleType == t.name, onClick = {
                            vehicleType = t.name
                            if (t == VehicleType.E_BIKE || t == VehicleType.E_SCOOTER) {
                                engineType = EngineType.ELECTRIC.name; fuelType = FuelType.ELECTRIC.name
                            }
                        }, label = { Text(t.labelPt) })
                    }
                }
                if (typeEnum.isCycleLike) {
                    if (typeEnum.isBicycleLike) {
                        Text("Tipo de bicicleta", style = MaterialTheme.typography.titleMedium)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            BikeType.entries.forEach { t ->
                                FilterChip(selected = bikeType == t.name, onClick = { bikeType = if (bikeType == t.name) "" else t.name }, label = { Text(t.labelPt) })
                            }
                        }
                        OutlinedTextField(chainringsText, { chainringsText = it }, label = { Text("Dentes do prato / pedaleira (ex.: 50/34)") }, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(cassetteText, { cassetteText = it }, label = { Text("Dentes dos carretos / cassete (ex.: 11, 13, 15, 18, 21, 24, 28, 32)") }, modifier = Modifier.fillMaxWidth())
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(curbWeight, { curbWeight = it }, label = { Text("Peso (kg)") }, modifier = Modifier.weight(1f))
                        OutlinedTextField(maxLoad, { maxLoad = it }, label = { Text("Carga máx. (kg)") }, modifier = Modifier.weight(1f))
                    }
                    OutlinedTextField(wheelRadius, { wheelRadius = it }, label = { Text("Raio da roda (m)") }, modifier = Modifier.fillMaxWidth())
                    if (typeEnum == VehicleType.E_BIKE || typeEnum == VehicleType.E_SCOOTER) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(batteryWh, { batteryWh = it }, label = { Text("Bateria (Wh)") }, modifier = Modifier.weight(1f))
                            OutlinedTextField(whPerKm, { whPerKm = it }, label = { Text("Consumo (Wh/km)") }, modifier = Modifier.weight(1f))
                        }
                    }
                    Text(
                        "A recomendação de mudanças para bicicleta usa os dentes do prato e dos carretos, o tipo de bicicleta (estrada/montanha/híbrida), a velocidade e a inclinação. Sem OBD, o modelo do veículo usa o peso, a carga e as relações.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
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
                        OutlinedTextField(displacementCc, { displacementCc = it.filter(Char::isDigit) }, label = { Text("Cilindrada (cc)") }, modifier = Modifier.weight(1f))
                        OutlinedTextField(gearCount, { gearCount = it.filter(Char::isDigit) }, label = { Text("N.º de mudanças") }, modifier = Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(maxRpm, { maxRpm = it.filter(Char::isDigit) }, label = { Text("RPM máx.") }, modifier = Modifier.weight(1f))
                        OutlinedTextField(idleRpm, { idleRpm = it.filter(Char::isDigit) }, label = { Text("Ralenti RPM") }, modifier = Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(recMin, { recMin = it.filter(Char::isDigit) }, label = { Text("RPM mín. recomendado") }, modifier = Modifier.weight(1f))
                        OutlinedTextField(recMax, { recMax = it.filter(Char::isDigit) }, label = { Text("RPM máx. recomendado") }, modifier = Modifier.weight(1f))
                    }
                    OutlinedTextField(ratiosText, { ratiosText = it }, label = { Text("Relações de caixa (1.ª → última, separadas por vírgulas)") }, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(finalDrive, { finalDrive = it }, label = { Text("Relação final") }, modifier = Modifier.weight(1f))
                        OutlinedTextField(wheelRadius, { wheelRadius = it }, label = { Text("Raio da roda (m)") }, modifier = Modifier.weight(1f))
                    }
                    OutlinedTextField(torqueText, { torqueText = it }, label = { Text("Curva de binário (rpm:Nm, ex.: 1500:200, 3000:250)") }, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(curbWeight, { curbWeight = it }, label = { Text("Peso (kg)") }, modifier = Modifier.weight(1f))
                        OutlinedTextField(maxLoad, { maxLoad = it }, label = { Text("Carga máx. (kg)") }, modifier = Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(consumption, { consumption = it }, label = { Text("Consumo médio (L/100 km)") }, modifier = Modifier.weight(1f))
                        OutlinedTextField(tank, { tank = it }, label = { Text("Depósito (L)") }, modifier = Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(price, { price = it }, label = { Text("Preço (€/L)") }, modifier = Modifier.weight(1f))
                        OutlinedTextField(batteryWh, { batteryWh = it }, label = { Text("Bateria (Wh)") }, modifier = Modifier.weight(1f))
                    }
                    OutlinedTextField(whPerKm, { whPerKm = it }, label = { Text("Consumo elétrico (Wh/km)") }, modifier = Modifier.fillMaxWidth())
                }
                if (issues.isNotEmpty()) Text("Corrija: ${issues.joinToString(", ")}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                Text("Pode ajustar os valores indicativos do catálogo (consumo, peso, relações, curva de binário, dentes). Dados em falta reduzem a confiança das recomendações.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val id = vehicle?.id ?: ("vehicle-" + System.currentTimeMillis())
                vm.saveVehicle(
                    VehicleEntity(
                        id = id, name = name.trim().ifBlank { "Veículo" }, make = make.trim().ifBlank { null },
                        model = model.trim().ifBlank { null }, year = year.toIntOrNull(), vin = vehicle?.vin,
                        isDefault = vehicle?.isDefault ?: true, createdAt = vehicle?.createdAt ?: System.currentTimeMillis(),
                    ),
                    config,
                )
                onDismiss()
            }, enabled = issues.isEmpty() && name.isNotBlank()) { Text("Guardar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
