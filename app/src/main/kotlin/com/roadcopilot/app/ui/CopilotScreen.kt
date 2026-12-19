package com.roadcopilot.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.roadcopilot.app.AppViewModel
import com.roadcopilot.design.MetricTile
import com.roadcopilot.design.SectionCard
import com.roadcopilot.design.StatusBadge
import com.roadcopilot.design.curveCategoryColor
import com.roadcopilot.design.curveCategoryLabel
import com.roadcopilot.hazard.MappingStatus
import com.roadcopilot.tts.TtsState
import java.util.Locale

@Composable
fun CopilotScreen(vm: AppViewModel, modifier: Modifier = Modifier) {
    val navUi by vm.navUi.collectAsStateWithLifecycle()
    val profile by vm.activeProfile.collectAsStateWithLifecycle()
    val ttsState by vm.ttsState.collectAsStateWithLifecycle()
    val languageAvailable by vm.ttsLanguageAvailable.collectAsStateWithLifecycle()
    val voiceLog by vm.voiceLog.collectAsStateWithLifecycle()
    val analysis = navUi.analysis
    val progressMeters = navUi.progress?.progressMeters ?: 0.0
    val policy = profile.configuration
    LaunchedEffect(profile.profileId) { vm.checkVoiceLanguage() }

    ScreenColumn(modifier) {
        SectionCard(title = "Copiloto preditivo") {
            InfoRow("Perfil ativo", profile.name, emphasize = true)
            InfoRow("Idioma da voz", policy.voice.language)
            InfoRow("Verbividade", policy.voice.verbosity.name)
            InfoRow("Antecipação (fator)", String.format(Locale.US, "%.2f", policy.curveAnnouncement.leadTimeFactor))
            InfoRow("Sensibilidade de aviso antecipado", String.format(Locale.US, "%.2f", policy.voice.earlyWarningSensitivity))
            InfoRow("Avisos de perigo (fator de distância)", String.format(Locale.US, "%.2f", policy.hazardAnnouncement.distanceFactor))
            InfoRow("Velocidade da fala", String.format(Locale.US, "%.2f", policy.voice.speechRate))
            InfoRow("Voz selecionada", policy.voice.voiceName ?: "Automática (melhor voz local)")
            InfoRow("Quando fala", "Só com navegação ativa e veículo em movimento — manobras, curvas e perigos do trajecto")
            Text(
                "Todas as curvas detetadas são anunciadas, incluindo curvas muito ligeiras. A verbividade altera o detalhe e o número de fases, nunca dispensa curvas. Os avisos essenciais de perigo não podem ser desativados.",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusBadge(
                    when (ttsState) {
                        is TtsState.Ready -> "TTS pronto"
                        is TtsState.Error -> "Erro TTS"
                        is TtsState.LanguageUnavailable -> "Idioma indisponível"
                        TtsState.Initializing -> "A inicializar TTS"
                        TtsState.Uninitialized -> "TTS não iniciado"
                    },
                    when (ttsState) { is TtsState.Ready -> Color(0xFF39D98A); is TtsState.Error, is TtsState.LanguageUnavailable -> MaterialTheme.colorScheme.error; else -> MaterialTheme.colorScheme.primary },
                )
                if (languageAvailable == false) StatusBadge("Sem voz ${policy.voice.language} instalada", MaterialTheme.colorScheme.error)
                if (languageAvailable == true) StatusBadge("Voz ${policy.voice.language} disponível", Color(0xFF39D98A))
            }
            if (languageAvailable == false) {
                Text("O motor TTS do dispositivo não tem voz para ${policy.voice.language}. Instale dados de voz (Definições do Android > Acessibilidade > Text-to-speech) ou escolha inglês. O texto dos avisos continua a ser gerado e registado.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
            }
        }
        SectionCard(title = "Testar voz") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.testVoice("Em 300 metros, curva moderada à esquerda. Reduza progressivamente a velocidade.") }) { Text("Testar em português") }
                OutlinedButton(onClick = { vm.testVoice("In 300 meters, moderate left curve. Reduce speed gradually.") }) { Text("Testar em inglês") }
            }
            Text("A voz de teste usa o idioma, a voz e a velocidade do perfil ativo. Para testar inglês, altere o idioma do perfil nas Definições.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SectionCard(title = "Estado da navegação") {
            InfoRow("Navegação", if (navUi.active) "Ativa" else "Inativa")
            InfoRow("Curvas anunciadas", "${navUi.snapshot.spokenCurveIds.size}")
            InfoRow("Curvas à frente", "${navUi.snapshot.curvesAheadCount}")
            InfoRow("Próxima curva", navUi.snapshot.nextCurve?.let { "${curveCategoryLabel(it.category)} em ${formatDistance(it.distanceToEntryMeters)}" } ?: "—")
            InfoRow("Próximo perigo", navUi.snapshot.nextHazard?.let { h -> "${h.type.name.replace('_', ' ').lowercase()} em ${formatDistance(h.distanceMeters)}${if (h.explicitlyMapped) " (mapeado)" else " (inferido)"}" } ?: "—")
            InfoRow("Mensagens pendentes na fila", "${navUi.snapshot.pendingCount}")
            navUi.snapshot.lastAnnouncementText?.let { Text("Último anúncio: $it", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary) }
        }
        if (analysis != null) {
            SectionCard(title = "Curvas à frente (análise matemática da geometria)") {
                val upcoming = analysis.curves.filter { it.exitOffsetMeters >= progressMeters - 1.0 }.take(12)
                if (upcoming.isEmpty()) Text("Sem curvas restantes na rota.", style = MaterialTheme.typography.bodyLarge)
                upcoming.forEach { rc ->
                    val c = rc.curve
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatusBadge(curveCategoryLabel(c.category), curveCategoryColor(c.category))
                            Text(
                                "${if (c.direction == com.roadcopilot.curve.CurveDirection.RIGHT) "Direita" else "Esquerda"} · ${formatDistance(c.startOffsetMeters - progressMeters)}" +
                                    (if (progressMeters in c.startOffsetMeters..c.endOffsetMeters) " (agora)" else ""),
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }
                        Text(
                            "Raio mín. ${formatNumber(c.minRadiusMeters)} m · médio ${formatNumber(c.avgRadiusMeters)} m · ${formatNumber(c.totalHeadingChangeDeg)}° · ${c.shape.name.lowercase().replace('_', ' ')} · confiança ${(c.confidence * 100).toInt()}%",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (rc.roadName != null) Text("${rc.roadName}${rc.maxspeedKph?.let { " · limite ${formatNumber(it)} km/h" } ?: " · limite desconhecido"}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            SectionCard(title = "Perigos à frente") {
                val upcoming = analysis.hazards.filter { (it.endOffsetMeters ?: it.startOffsetMeters ?: 0.0) >= progressMeters - 1.0 }.take(12)
                if (upcoming.isEmpty()) Text("Sem perigos identificados nos dados disponíveis.", style = MaterialTheme.typography.bodyLarge)
                upcoming.forEach { h ->
                    val mapped = h.mapping == MappingStatus.EXPLICITLY_MAPPED
                    InfoRow(
                        "${h.type.name.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }}${if (mapped) " (mapeado)" else " (inferido)"}",
                        formatDistance((h.startOffsetMeters ?: 0.0) - progressMeters) + " · ${h.severity.name}",
                    )
                }
                if (analysis.dataQuality.warnings.isNotEmpty()) {
                    Text("Dados em falta: ${analysis.dataQuality.warnings.joinToString(", ")}. Atributos desconhecidos não são assumidos.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            SectionCard(title = "Análise da estrada") {
                Text("Inicie uma rota no ecrã Navegação para calcular a curvatura, classificar cada curva e identificar perigos. A análise é feita localmente a partir da geometria da rota e de dados OpenStreetMap.", style = MaterialTheme.typography.bodyLarge)
            }
        }
        SectionCard(title = "Registo de anúncios") {
            if (voiceLog.isEmpty()) Text("Ainda não existem anúncios registados.", style = MaterialTheme.typography.bodyLarge)
            voiceLog.take(25).forEach { entry ->
                Column {
                    Text(entry.text, style = MaterialTheme.typography.bodyLarge)
                    Text("${formatClock(entry.createdAtMillis)} · ${entry.category.lowercase()} · ${entry.priority.lowercase().replace('_', ' ')} · ${entry.status.lowercase().replace('_', ' ')}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
