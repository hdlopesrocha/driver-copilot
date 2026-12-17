package com.roadcopilot.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.roadcopilot.app.AppViewModel
import com.roadcopilot.design.AttributionFooter
import com.roadcopilot.design.MetricTile
import com.roadcopilot.design.SectionCard
import com.roadcopilot.design.StatusBadge
import com.roadcopilot.vehicle.ParameterId
import com.roadcopilot.vehicle.TelemetrySample
import com.roadcopilot.vehicle.TelemetrySource
import com.roadcopilot.vehicle.TelemetryStatus
import com.roadcopilot.vehicle.UnitConverter

private val vehicleTabs = listOf("Condução", "Motor", "Combustível", "Desempenho", "Pneus")

@Composable
fun VehicleScreen(vm: AppViewModel, modifier: Modifier = Modifier) {
    val samples by vm.samples.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val speed by vm.speedState.collectAsStateWithLifecycle()
    val averageConsumption by vm.averageConsumption.collectAsStateWithLifecycle()
    val tripFuel by vm.tripFuelLiters.collectAsStateWithLifecycle()
    val navUi by vm.navUi.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(0) }

    fun value(id: ParameterId): Double? = samples[id]?.takeIf { it.status == TelemetryStatus.AVAILABLE }?.value
    fun estimated(id: ParameterId): Boolean = samples[id]?.estimated == true || samples[id]?.source == TelemetrySource.ESTIMATED
    fun sourceBadge(id: ParameterId): String? = samples[id]?.let { s ->
        when {
            s.status == TelemetryStatus.STALE -> "DESATUALIZADO"
            s.status == TelemetryStatus.DISCONNECTED -> "DESLIGADO"
            s.status == TelemetryStatus.UNSUPPORTED -> "NÃO SUPORTADO"
            s.status == TelemetryStatus.INVALID -> "INVÁLIDO"
            s.source == TelemetrySource.SIMULATION -> "SIMULAÇÃO"
            s.source == TelemetrySource.ESTIMATED || s.estimated -> "ESTIMADO"
            else -> null
        }
    }

    ScreenColumn(modifier) {
        Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            vehicleTabs.forEachIndexed { i, label ->
                FilterChip(selected = tab == i, onClick = { tab = i }, label = { Text(label) })
            }
        }
        val anySim = samples.values.any { it.source == TelemetrySource.SIMULATION }
        if (anySim) Text("Dados simulados (modo de programador) — não provêm de um veículo real.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)

        if (tab == 0) {
            GearAdvisorCard(vm)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricTile("Velocidade", formatNumber(speed.activeSpeedKmh), Modifier.weight(1f), unit = "km/h", badge = speed.activeSource.name)
                MetricTile("Rotação", value(ParameterId.ENGINE_RPM)?.let { formatNumber(it) } ?: "—", Modifier.weight(1f), unit = "rpm", badge = sourceBadge(ParameterId.ENGINE_RPM))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricTile("Refrigeração", formatTemperature(value(ParameterId.COOLANT_TEMPERATURE), settings.temperatureUnit), Modifier.weight(1f), badge = sourceBadge(ParameterId.COOLANT_TEMPERATURE))
                MetricTile("Óleo do motor", formatTemperature(value(ParameterId.ENGINE_OIL_TEMPERATURE), settings.temperatureUnit), Modifier.weight(1f), badge = sourceBadge(ParameterId.ENGINE_OIL_TEMPERATURE))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricTile("Carga do motor", value(ParameterId.ENGINE_LOAD)?.let { "${formatNumber(it)} %" } ?: "—", Modifier.weight(1f), badge = sourceBadge(ParameterId.ENGINE_LOAD))
                MetricTile("Borboleta", value(ParameterId.THROTTLE_POSITION)?.let { "${formatNumber(it)} %" } ?: "—", Modifier.weight(1f), badge = sourceBadge(ParameterId.THROTTLE_POSITION))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricTile("Mudança atual", value(ParameterId.CURRENT_GEAR)?.let { "${it.toInt()}." } ?: (vm.nav.manualGearOverride()?.let { "$it." } ?: "—"), Modifier.weight(1f), badge = sourceBadge(ParameterId.CURRENT_GEAR))
                MetricTile("Bateria", value(ParameterId.CONTROL_MODULE_VOLTAGE)?.let { "${formatNumber(it, 1)} V" } ?: "—", Modifier.weight(1f), badge = sourceBadge(ParameterId.CONTROL_MODULE_VOLTAGE))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricTile("Combustível", value(ParameterId.FUEL_LEVEL)?.let { "${formatNumber(it)} %" } ?: "—", Modifier.weight(1f), badge = sourceBadge(ParameterId.FUEL_LEVEL))
                MetricTile("Consumo instantâneo", formatConsumption(value(ParameterId.INSTANT_CONSUMPTION), settings.consumptionUnit), Modifier.weight(1f), badge = "ESTIMADO", badgeColor = MaterialTheme.colorScheme.primary)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricTile("Consumo médio", formatConsumption(averageConsumption, settings.consumptionUnit), Modifier.weight(1f), badge = "ESTIMADO")
                MetricTile("Autonomia estimada", value(ParameterId.ESTIMATED_RANGE)?.let { formatDistance(it * 1000.0) } ?: "—", Modifier.weight(1f), badge = "ESTIMADO")
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricTile("Distância da viagem", formatDistance(navUi.progress?.let { navUi.route?.distanceMeters?.minus(it.distanceRemainingMeters) }), Modifier.weight(1f))
                MetricTile("Tempo de viagem", formatDuration(navUi.route?.let { r -> navUi.progress?.let { p -> r.durationSeconds * (1.0 - p.distanceRemainingMeters / r.distanceMeters.coerceAtLeast(1.0)) } }), Modifier.weight(1f))
            }
        }

        if (tab == 1) {
            SectionCard(title = "Motor — desempenho e admissão") {
                listOf(
                    "Rotação" to (value(ParameterId.ENGINE_RPM)?.let { "${formatNumber(it)} rpm" } ?: "—"),
                    "Carga calculada" to (value(ParameterId.ENGINE_LOAD)?.let { "${formatNumber(it, 1)} %" } ?: "—"),
                    "Carga absoluta" to (value(ParameterId.ABSOLUTE_LOAD)?.let { "${formatNumber(it, 1)} %" } ?: "—"),
                    "Binário solicitado" to (value(ParameterId.DRIVER_DEMAND_TORQUE)?.let { "${formatNumber(it, 1)} %" } ?: "—"),
                    "Binário efetivo" to (value(ParameterId.ACTUAL_ENGINE_TORQUE)?.let { "${formatNumber(it, 1)} %" } ?: "—"),
                    "Binário de referência" to (value(ParameterId.ENGINE_REFERENCE_TORQUE)?.let { "${formatNumber(it)} Nm" } ?: "—"),
                ).forEach { (k, v) -> InfoRow(k, v) }
            }
            SectionCard(title = "Temperaturas e pressões") {
                listOf(
                    "Líquido de refrigeração" to formatTemperature(value(ParameterId.COOLANT_TEMPERATURE), settings.temperatureUnit),
                    "Óleo do motor" to formatTemperature(value(ParameterId.ENGINE_OIL_TEMPERATURE), settings.temperatureUnit),
                    "Ar admitido" to formatTemperature(value(ParameterId.INTAKE_AIR_TEMPERATURE), settings.temperatureUnit),
                    "Ar ambiente" to formatTemperature(value(ParameterId.AMBIENT_AIR_TEMPERATURE), settings.temperatureUnit),
                    "Temperatura do catalisador" to formatTemperature(value(ParameterId.CATALYST_TEMPERATURE), settings.temperatureUnit),
                    "Pressão do coletor" to (value(ParameterId.INTAKE_MANIFOLD_PRESSURE)?.let { "${formatNumber(it)} kPa" } ?: "—"),
                    "Pressão barométrica" to (value(ParameterId.BAROMETRIC_PRESSURE)?.let { "${formatNumber(it)} kPa" } ?: "—"),
                    "Pressão da rampa" to (value(ParameterId.FUEL_RAIL_PRESSURE_RELATIVE)?.let { "${formatNumber(it)} kPa" } ?: "—"),
                ).forEach { (k, v) -> InfoRow(k, v) }
            }
            SectionCard(title = "Combustível, admissão e elétrico") {
                listOf(
                    "Avanço de ignição" to (value(ParameterId.TIMING_ADVANCE)?.let { "${formatNumber(it, 1)}°" } ?: "—"),
                    "Fluxo de ar (MAF)" to (value(ParameterId.MAF)?.let { "${formatNumber(it, 1)} g/s" } ?: "—"),
                    "Ajuste curto (Banco 1)" to (value(ParameterId.STFT_BANK1)?.let { "${formatNumber(it, 1)} %" } ?: "—"),
                    "Ajuste longo (Banco 1)" to (value(ParameterId.LTFT_BANK1)?.let { "${formatNumber(it, 1)} %" } ?: "—"),
                    "Razão comandada" to (value(ParameterId.COMMANDED_EQUIVALENCE_RATIO)?.let { formatNumber(it, 3) } ?: "—"),
                    "Tensão do módulo" to (value(ParameterId.CONTROL_MODULE_VOLTAGE)?.let { "${formatNumber(it, 2)} V" } ?: "—"),
                    "Tempo de motor ligado" to (value(ParameterId.RUN_TIME)?.let { formatDuration(it) } ?: "—"),
                ).forEach { (k, v) -> InfoRow(k, v) }
                val unsupported = samples.filter { it.value.status == TelemetryStatus.UNSUPPORTED }.keys.take(8).joinToString(", ") { it.name }
                if (unsupported.isNotBlank()) Text("Não suportados pelo veículo/adaptador (não inventados): $unsupported", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        if (tab == 2) {
            val fuelType = settings.fuelType
            SectionCard(title = "Combustível e consumo") {
                InfoRow("Nível de combustível", value(ParameterId.FUEL_LEVEL)?.let { "${formatNumber(it)} %" } ?: "—", emphasize = true)
                InfoRow("Consumo instantâneo (estimado)", formatConsumption(value(ParameterId.INSTANT_CONSUMPTION), settings.consumptionUnit), emphasize = true)
                InfoRow("Consumo médio da viagem (estimado)", formatConsumption(averageConsumption, settings.consumptionUnit))
                InfoRow("Combustível consumido na viagem (estimado)", tripFuel?.let { "${formatNumber(it, 2)} L" } ?: "—")
                InfoRow("Autonomia estimada", value(ParameterId.ESTIMATED_RANGE)?.let { formatDistance(it * 1000.0) } ?: "—")
                val cost = tripFuel?.let { it * settings.fuelPricePerLiter }
                InfoRow("Custo estimado da viagem", cost?.let { "${formatNumber(it, 2)} €" } ?: "—")
                val rate = value(ParameterId.ENGINE_FUEL_RATE)
                InfoRow("Caudal de combustível (PID)", rate?.let { "${formatNumber(it, 2)} L/h" } ?: "—")
                InfoRow("Preço configurado", "${formatNumber(settings.fuelPricePerLiter, 2)} €/L")
                InfoRow("Tipo de combustível", fuelType)
                val capacity = settings.tankCapacityLiters
                if (capacity != null) InfoRow("Capacidade do depósito", "${formatNumber(capacity, 1)} L")
            }
            SectionCard(title = "Como são calculadas as estimativas") {
                Text(
                    "O consumo instantâneo usa o caudal real (PID 5E) quando disponível; caso contrário é estimado a partir do MAF com razão ar/combustível e densidade típicas (gasolina 14,7 / 745 g/L; gasóleo 14,5 / 832 g/L). " +
                        "A autonomia usa o consumo médio da viagem e a capacidade do depósito configurada. Todos estes valores são estimativas e estão assinalados como tal.",
                    style = MaterialTheme.typography.bodyLarge,
                )
                val unit = runCatching { com.roadcopilot.vehicle.ConsumptionUnit.valueOf(settings.consumptionUnit) }.getOrDefault(com.roadcopilot.vehicle.ConsumptionUnit.L_PER_100KM)
                Text("Unidade ativa: ${unit.symbol}. Configure preço, capacidade e unidades nas Definições.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        if (tab == 3) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricTile("Aceleração longitudinal", value(ParameterId.LONGITUDINAL_ACCELERATION)?.let { "${String.format(java.util.Locale.US, "%.2f", it)} m/s²" } ?: "—", Modifier.weight(1f), badge = "ESTIMADO")
                MetricTile("Aceleração lateral", value(ParameterId.LATERAL_ACCELERATION)?.let { "${String.format(java.util.Locale.US, "%.2f", it)} m/s²" } ?: "—", Modifier.weight(1f), badge = "ESTIMADO")
            }
            SectionCard(title = "Desempenho e eventos") {
                Text(
                    "As acelerações são derivadas da velocidade (GPS/OBD) e do giroscópio e estão assinaladas como estimadas. Eventos de travagem, aceleração e curva são registados na viagem e apresentados nas Estatísticas de viagem; " +
                        "curvas normais não são classificadas como perigosas apenas por aumentarem a aceleração lateral.",
                    style = MaterialTheme.typography.bodyLarge,
                )
                InfoRow("Eventos de travagem forte (viagem atual)", vm.navUi.value.snapshot.let { "ver relatório da viagem" })
                val gear = vm.gearResult.collectAsStateWithLifecycle().value?.recommendation
                InfoRow("Última recomendação de mudança", gear?.reasonKey ?: "—")
            }
            SectionCard(title = "Perfil de condução ativo") {
                val profile by vm.activeProfile.collectAsStateWithLifecycle()
                InfoRow("Perfil", profile.name, emphasize = true)
                InfoRow("Aviso antecipado (fator)", formatNumber(profile.configuration.curveAnnouncement.leadTimeFactor, 2))
                InfoRow("Detalhe dos avisos", profile.configuration.voice.verbosity.name)
                InfoRow("Sensibilidade das mudanças", formatNumber(profile.configuration.gearShift.recommendationSensitivity, 2))
            }
        }

        if (tab == 4) {
            val tires = listOf(
                "Dianteiro esquerdo" to Pair(ParameterId.TIRE_PRESSURE_FL, ParameterId.TIRE_TEMPERATURE_FL),
                "Dianteiro direito" to Pair(ParameterId.TIRE_PRESSURE_FR, ParameterId.TIRE_TEMPERATURE_FR),
                "Traseiro esquerdo" to Pair(ParameterId.TIRE_PRESSURE_RL, ParameterId.TIRE_TEMPERATURE_RL),
                "Traseiro direito" to Pair(ParameterId.TIRE_PRESSURE_RR, ParameterId.TIRE_TEMPERATURE_RR),
            )
            SectionCard(title = "Pneus e TPMS") {
                tires.forEach { (label, ids) ->
                    val pressure = samples[ids.first]?.takeIf { it.status == TelemetryStatus.AVAILABLE }?.value
                    val temp = samples[ids.second]?.takeIf { it.status == TelemetryStatus.AVAILABLE }?.value
                    InfoRow(label, if (pressure != null) formatPressure(pressure, settings.tirePressureUnit) + (temp?.let { " · ${formatTemperature(it, settings.temperatureUnit)}" } ?: "") else "Não disponível")
                }
                if (samples[ParameterId.TIRE_PRESSURE_FL]?.status != TelemetryStatus.AVAILABLE) {
                    Text(
                        "A pressão individual dos pneus não é exposta pelo OBD-II genérico neste veículo. Estes valores só aparecem se uma extensão específica do fabricante validada fornecer os dados; o Road Copilot não inventa leituras de TPMS.",
                        style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            SectionCard(title = "Segurança e extensões do fabricante") {
                listOf("Temperatura da transmissão", "Pressão do óleo", "Estado de carga da bateria", "Temperatura da bateria", "Potência/rotação do motor elétrico", "Regeneração").forEach { label ->
                    InfoRow(label, "Requer extensão específica validada")
                }
                Text("Estes parâmetros só são mostrados quando o veículo e o adaptador os expõem através de uma extensão implementada e validada.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        AttributionFooter("© OpenStreetMap contributors · Dados OBD-II fornecidos pelo veículo/adaptador")
    }
}
