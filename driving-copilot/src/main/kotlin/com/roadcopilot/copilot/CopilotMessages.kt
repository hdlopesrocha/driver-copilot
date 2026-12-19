package com.roadcopilot.copilot

import com.roadcopilot.curve.CurveCategory
import com.roadcopilot.curve.CurveDirection
import com.roadcopilot.hazard.Hazard
import com.roadcopilot.hazard.HazardType
import com.roadcopilot.hazard.MappingStatus
import com.roadcopilot.profile.CopilotPolicy
import com.roadcopilot.profile.CopilotVerbosity
import com.roadcopilot.profile.ProfileType
import com.roadcopilot.routing.ManeuverType
import java.util.Locale
import kotlin.math.roundToInt

data class CurveStageSpec(val stage: AnnouncementStage, val leadSeconds: Double, val minMeters: Double, val maxMeters: Double)

/** All localized utterance generation. Messages are generated dynamically from road data. */
object CopilotMessages {
    fun isPortuguese(language: String): Boolean = language.lowercase(Locale.ROOT).startsWith("pt")

    /** Rounded distance spoken at trigger time: nearest 50 m above 200 m, 25 m from 100 m, else 10 m. */
    fun roundDistance(meters: Double): Int {
        val m = meters.coerceAtLeast(0.0)
        return when {
            m < 35.0 -> 0
            m >= 200.0 -> (m / 50.0).roundToInt() * 50
            m >= 100.0 -> (m / 25.0).roundToInt() * 25
            else -> ((m / 10.0).roundToInt() * 10).coerceAtLeast(10)
        }
    }

    /** Required announcement stages per curve. Every verbosity level contains at least one stage. */
    fun stageSpecs(category: CurveCategory, policy: CopilotPolicy): List<CurveStageSpec> {
        val v = policy.verbosity
        val early = policy.curveEarlyWarningEnabled
        val appVerySlight = CurveStageSpec(AnnouncementStage.APPROACH, 8.0, 120.0, 350.0)
        val appSlight = CurveStageSpec(AnnouncementStage.APPROACH, 9.0, 150.0, 400.0)
        val earlySlight = CurveStageSpec(AnnouncementStage.EARLY, 16.0, 220.0, 650.0)
        val appModerate = CurveStageSpec(AnnouncementStage.APPROACH, 9.0, 180.0, 450.0)
        val earlyModerate = CurveStageSpec(AnnouncementStage.EARLY, 15.0, 280.0, 700.0)
        val appSharp = CurveStageSpec(AnnouncementStage.APPROACH, 11.0, 220.0, 550.0)
        val earlySharp = CurveStageSpec(AnnouncementStage.EARLY, 14.0, 300.0, 700.0)
        val interSharp = CurveStageSpec(AnnouncementStage.INTERMEDIATE, 7.0, 130.0, 280.0)
        val immSharp = CurveStageSpec(AnnouncementStage.IMMEDIATE, 4.0, 70.0, 170.0)
        val appVerySharp = CurveStageSpec(AnnouncementStage.APPROACH, 13.0, 280.0, 650.0)
        val earlyVerySharp = CurveStageSpec(AnnouncementStage.EARLY, 15.0, 350.0, 800.0)
        val interVerySharp = CurveStageSpec(AnnouncementStage.INTERMEDIATE, 7.5, 160.0, 320.0)
        val immVerySharp = CurveStageSpec(AnnouncementStage.IMMEDIATE, 4.5, 90.0, 200.0)
        val complete = CurveStageSpec(AnnouncementStage.COMPLETION, 0.0, 0.0, 0.0)
        return when (category) {
            CurveCategory.VERY_SLIGHT -> if (v == CopilotVerbosity.DETAILED) {
                listOf(CurveStageSpec(AnnouncementStage.EARLY, 14.0, 220.0, 550.0), appVerySlight)
            } else listOf(appVerySlight)
            CurveCategory.SLIGHT -> if (v == CopilotVerbosity.DETAILED) listOf(earlySlight, appSlight) else listOf(appSlight)
            CurveCategory.MODERATE -> when (v) {
                CopilotVerbosity.MINIMAL -> listOf(appModerate)
                CopilotVerbosity.NORMAL -> if (early) listOf(earlyModerate, appModerate) else listOf(appModerate)
                CopilotVerbosity.DETAILED -> if (early) listOf(earlyModerate, appModerate, complete) else listOf(appModerate, complete)
            }
            CurveCategory.SHARP -> when (v) {
                CopilotVerbosity.MINIMAL -> listOf(appSharp)
                CopilotVerbosity.NORMAL -> if (early) listOf(earlySharp, immSharp) else listOf(immSharp)
                CopilotVerbosity.DETAILED -> if (early) listOf(earlySharp, interSharp, immSharp, complete) else listOf(interSharp, immSharp, complete)
            }
            CurveCategory.VERY_SHARP -> when (v) {
                CopilotVerbosity.MINIMAL -> listOf(appVerySharp)
                CopilotVerbosity.NORMAL -> if (early) listOf(earlyVerySharp, immVerySharp) else listOf(immVerySharp)
                CopilotVerbosity.DETAILED -> if (early) listOf(earlyVerySharp, interVerySharp, immVerySharp, complete) else listOf(interVerySharp, immVerySharp, complete)
            }
        }
    }

    fun leadScale(policy: CopilotPolicy): Double =
        (policy.curveLeadTimeFactor * (0.5 + 0.5 * policy.earlyWarningSensitivity)).coerceIn(0.85, 1.9)

    /** Dynamic lead distance: D = clamp(v * t * scale, min * scale, min(max * scale, 800)). */
    fun curveLeadDistance(spec: CurveStageSpec, speedMps: Double, policy: CopilotPolicy): Double {
        if (spec.stage == AnnouncementStage.COMPLETION) return 0.0
        val scale = leadScale(policy)
        val v = speedMps.coerceIn(0.0, 70.0)
        val min = (spec.minMeters * scale).coerceAtMost(450.0)
        val max = (spec.maxMeters * scale).coerceAtMost(800.0).coerceAtLeast(min * 1.25)
        return (v * spec.leadSeconds * scale).coerceIn(min, max)
    }

    fun hazardLeadDistance(severityRank: Int, speedMps: Double, policy: CopilotPolicy): Double {
        val (seconds, minM, maxM) = when (severityRank) {
            0, 1 -> Triple(12.0, 250.0, 600.0) // CRITICAL, HIGH
            2 -> Triple(8.0, 150.0, 400.0)     // MEDIUM
            else -> Triple(6.0, 100.0, 250.0)  // LOW
        }
        val f = policy.hazardDistanceFactor.coerceIn(0.9, 1.6)
        val v = speedMps.coerceIn(0.0, 70.0)
        val min = minM * f
        val max = (maxM * f).coerceAtMost(900.0).coerceAtLeast(min * 1.25)
        return (v * seconds * f).coerceIn(min, max)
    }

    fun maneuverAdvanceLead(speedMps: Double): Double = (speedMps.coerceIn(0.0, 70.0) * 10.0).coerceIn(160.0, 700.0)

    /** Rough speech duration estimate used to schedule instructions before their target and to
     * compare candidate urgency. Deterministic and independent of the platform TTS engine. */
    fun estimateSpeechDurationMillis(text: String, speechRate: Float = 1.0f): Long {
        val chars = text.length.coerceAtLeast(1)
        val words = text.split(Regex("\\s+")).count { it.isNotBlank() }
        val rate = speechRate.coerceIn(0.5f, 2.0f)
        val millis = (450.0 + chars * 58.0 + words * 90.0) / rate
        return millis.coerceIn(800.0, 20_000.0).toLong()
    }

    // ------------------------------------------------------------------ curve phrases

    fun categoryWord(category: CurveCategory, pt: Boolean): String = if (pt) when (category) {
        CurveCategory.VERY_SLIGHT -> "muito ligeira"
        CurveCategory.SLIGHT -> "ligeira"
        CurveCategory.MODERATE -> "moderada"
        CurveCategory.SHARP -> "apertada"
        CurveCategory.VERY_SHARP -> "muito apertada"
    } else when (category) {
        CurveCategory.VERY_SLIGHT -> "very slight"
        CurveCategory.SLIGHT -> "slight"
        CurveCategory.MODERATE -> "moderate"
        CurveCategory.SHARP -> "sharp"
        CurveCategory.VERY_SHARP -> "very sharp"
    }

    fun directionWord(direction: CurveDirection, pt: Boolean): String = if (pt) {
        if (direction == CurveDirection.RIGHT) "direita" else "esquerda"
    } else if (direction == CurveDirection.RIGHT) "right" else "left"

    fun curvePhrase(category: CurveCategory, direction: CurveDirection, pt: Boolean): String {
        val cat = categoryWord(category, pt)
        val dir = directionWord(direction, pt)
        return if (pt) "curva $cat à $dir" else "$cat $dir curve"
    }

    private fun capitalise(text: String): String = if (text.isEmpty()) text else text.replaceFirstChar { it.titlecase(Locale.ROOT) }

    /**
     * Builds the spoken announcement for a curve stage.
     * @param followingCurve true when the previous curve ended just before this one.
     * @param nextCurve close following curve to mention in the first announcement of this curve.
     */
    fun curveText(
        category: CurveCategory,
        direction: CurveDirection,
        stage: AnnouncementStage,
        distanceMeters: Double,
        policy: CopilotPolicy,
        followingCurve: Boolean = false,
        nextCurve: Pair<CurveCategory, CurveDirection>? = null,
        nextGapMeters: Double? = null,
    ): String {
        val pt = isPortuguese(policy.language)
        val n = roundDistance(distanceMeters)
        val catWord = categoryWord(category, pt)
        val dirWord = directionWord(direction, pt)
        val phrase = curvePhrase(category, direction, pt)
        val sequenceSuffix = if (nextCurve != null && nextGapMeters != null) {
            val nextPhrase = curvePhrase(nextCurve.first, nextCurve.second, pt)
            if (pt) (if (nextGapMeters <= 30.0) ", imediatamente seguida de outra $nextPhrase" else ", seguida de outra $nextPhrase")
            else (if (nextGapMeters <= 30.0) ", immediately followed by another $nextPhrase" else ", followed by another $nextPhrase")
        } else ""
        val main = when (stage) {
            AnnouncementStage.EARLY, AnnouncementStage.APPROACH -> when {
                n == 0 && followingCurve -> if (pt) "${capitalise(phrase)}, agora." else "${capitalise(phrase)} now."
                n == 0 -> if (pt) "${capitalise(phrase)} à frente." else "${capitalise(phrase)} ahead."
                followingCurve -> if (n <= 60) {
                    if (pt) "Segue-se outra $phrase$sequenceSuffix." else "Another $phrase follows$sequenceSuffix."
                } else {
                    if (pt) "Em $n metros, segue-se outra $phrase$sequenceSuffix." else "In $n meters, another $phrase follows$sequenceSuffix."
                }
                else -> {
                    val prefix = if (pt) (if (policy.profileType == ProfileType.SMOOTH) "Daqui a $n metros" else "Em $n metros") else "In $n meters"
                    "$prefix, $phrase$sequenceSuffix."
                }
            }
            AnnouncementStage.INTERMEDIATE -> when {
                n == 0 -> if (pt) "${capitalise(phrase)}, agora." else "${capitalise(phrase)} now."
                else -> if (pt) "Em $n metros, $phrase$sequenceSuffix." else "In $n meters, $phrase$sequenceSuffix."
            }
            AnnouncementStage.IMMEDIATE, AnnouncementStage.CATCH_UP -> when {
                followingCurve && n <= 60 -> if (pt) "Segue-se outra $phrase$sequenceSuffix." else "Another $phrase follows$sequenceSuffix."
                n == 0 -> if (pt) "${capitalise(phrase)}, agora." else "${capitalise(phrase)} now."
                else -> if (pt) "Curva $catWord à $dirWord dentro de $n metros$sequenceSuffix." else "${capitalise("$catWord $dirWord curve")} in $n meters$sequenceSuffix."
            }
            else -> phrase
        }
        val slow = when {
            category == CurveCategory.VERY_SHARP -> true
            category == CurveCategory.SHARP -> stage == AnnouncementStage.IMMEDIATE || stage == AnnouncementStage.CATCH_UP ||
                (stage == AnnouncementStage.APPROACH && policy.verbosity == CopilotVerbosity.MINIMAL)
            else -> false
        }
        val suffix = StringBuilder()
        if (slow) suffix.append(if (pt) " Reduza progressivamente a velocidade." else " Reduce speed gradually.")
        if (policy.profileType == ProfileType.SMOOTH && (stage == AnnouncementStage.EARLY || stage == AnnouncementStage.APPROACH || stage == AnnouncementStage.CATCH_UP) && !followingCurve) {
            suffix.append(if (pt) " Mantenha uma condução suave." else " Keep a smooth driving style.")
        }
        return main + suffix.toString()
    }

    fun sequenceSummaryText(count: Int, spanMeters: Double, policy: CopilotPolicy): String {
        val pt = isPortuguese(policy.language)
        val span = roundDistance(spanMeters.coerceAtLeast(50.0)).coerceAtLeast(50)
        return if (pt) "Sequência de ${numberWordPt(count)} curvas consecutivas nos próximos $span metros."
        else "Sequence of $count consecutive curves over the next $span meters."
    }

    fun curveCompletionText(policy: CopilotPolicy, sequenceEnd: Boolean): String {
        val pt = isPortuguese(policy.language)
        return if (sequenceEnd) {
            if (pt) "Fim da sequência de curvas. Estrada mais aberta à frente." else "End of the curve sequence. The road opens up ahead."
        } else {
            if (pt) "Fim da curva." else "End of curve."
        }
    }

    private fun numberWordPt(n: Int): String = when (n) {
        2 -> "duas"; 3 -> "três"; 4 -> "quatro"; 5 -> "cinco"; 6 -> "seis"; 7 -> "sete"; 8 -> "oito"; 9 -> "nove"; 10 -> "dez"; else -> n.toString()
    }

    // ------------------------------------------------------------------ hazards

    /** Phrase for a hazard. Explicitly mapped hazards use factual "identified zone" wording. */
    fun hazardPhrase(hazard: Hazard, pt: Boolean): String {
        val explicit = hazard.mapping == MappingStatus.EXPLICITLY_MAPPED
        return when (hazard.type) {
            HazardType.SHARP_BEND -> if (explicit) (if (pt) "curva perigosa sinalizada" else "mapped sharp bend") else (if (pt) "curva apertada" else "sharp bend")
            HazardType.HAIRPIN -> if (explicit) (if (pt) "curva em gancho sinalizada" else "mapped hairpin") else (if (pt) "curva em gancho" else "hairpin")
            HazardType.CONSECUTIVE_BENDS -> if (pt) "curvas consecutivas" else "consecutive bends"
            HazardType.BLIND_BEND -> if (pt) "curva sem visibilidade sinalizada" else "mapped blind bend"
            HazardType.SUDDEN_CURVATURE_CHANGE -> if (pt) "mudança súbita de curvatura" else "sudden change in curvature"
            HazardType.WINDING_ROAD -> if (pt) "troço sinuoso" else "winding road"
            HazardType.STEEP_DESCENT -> if (pt) "descida acentuada" else "steep descent"
            HazardType.STEEP_CLIMB -> if (pt) "subida acentuada" else "steep climb"
            HazardType.ABRUPT_GRADIENT_CHANGE -> if (pt) "alteração abrupta de inclinação" else "abrupt change of gradient"
            HazardType.MOUNTAIN_ROAD -> if (pt) "estrada de montanha" else "mountain road"
            HazardType.DESCENT_BEFORE_SHARP_CURVE -> if (pt) "descida acentuada antes de uma curva apertada" else "steep descent before a sharp curve"
            HazardType.NARROW_BRIDGE -> if (pt) "ponte estreita" else "narrow bridge"
            HazardType.NARROW_ROAD -> if (pt) "estrada estreita" else "narrow road"
            HazardType.SINGLE_LANE_ROAD -> if (pt) "estrada de faixa única" else "single-lane road"
            HazardType.TUNNEL -> if (pt) "túnel" else "tunnel"
            HazardType.RAILWAY_CROSSING -> if (pt) "passagem de nível" else "railway crossing"
            HazardType.FORD -> if (pt) "vau" else "ford"
            HazardType.ROADWORKS -> if (pt) "zona de obras" else "roadworks"
            HazardType.SPEED_BUMP -> if (pt) "lombada" else "speed bump"
            HazardType.TRAFFIC_CALMING -> if (pt) "dispositivo de acalmia de tráfego" else "traffic calming measure"
            HazardType.PEDESTRIAN_CROSSING -> if (pt) "passagem de peões" else "pedestrian crossing"
            HazardType.JUNCTION -> if (pt) "cruzamento" else "junction"
            HazardType.ROUNDABOUT -> if (pt) "rotunda" else "roundabout"
            HazardType.INTERSECTION -> if (pt) "intersecção" else "intersection"
            HazardType.FALLING_ROCKS -> if (pt) "zona com risco de queda de pedras" else "falling rocks zone"
            HazardType.LANDSLIDE -> if (pt) "zona com risco de deslizamento de terras" else "landslide risk zone"
            HazardType.CLIFF -> if (pt) "zona de falésia" else "cliff area"
            HazardType.FLOOD_PRONE_CROSSING -> if (pt) "passagem potencialmente sujeita a inundação" else "flood-prone crossing"
            HazardType.ANIMAL_CROSSING -> if (explicit) (if (pt) "zona com passagem de animais identificada" else "identified animal crossing zone") else (if (pt) "zona com possível passagem de animais" else "possible animal crossing zone")
            HazardType.DANGEROUS_SECTION -> if (pt) "troço identificado como perigoso" else "section identified as dangerous"
            HazardType.GRAVEL_ROAD -> if (pt) "piso de gravilha" else "gravel road"
            HazardType.UNPAVED_ROAD -> if (pt) "piso não pavimentado" else "unpaved road"
            HazardType.COBBLESTONE_ROAD -> if (pt) "piso de calçada" else "cobblestone road"
            HazardType.SAND_ROAD -> if (pt) "piso de areia" else "sand road"
            HazardType.MUD_ROAD -> if (pt) "piso de lama" else "mud on the road"
            HazardType.POOR_SURFACE -> if (pt) "piso em mau estado" else "poor road surface"
            HazardType.OTHER -> {
                val raw = hazard.attributes["hazard"]?.replace('_', ' ')?.takeIf { it.isNotBlank() } ?: hazard.attributes["value"]?.replace('_', ' ')
                if (pt) (if (raw != null) "perigo assinalado no mapa: $raw" else "perigo assinalado no mapa") else (if (raw != null) "hazard mapped on the map: $raw" else "hazard marked on the map")
            }
        }
    }

    private val intervalStyleTypes = setOf(
        HazardType.STEEP_DESCENT, HazardType.STEEP_CLIMB, HazardType.MOUNTAIN_ROAD, HazardType.NARROW_ROAD,
        HazardType.UNPAVED_ROAD, HazardType.GRAVEL_ROAD, HazardType.POOR_SURFACE, HazardType.COBBLESTONE_ROAD,
        HazardType.SAND_ROAD, HazardType.MUD_ROAD, HazardType.WINDING_ROAD,
    )

    /** True when the hazard should be phrased as a zone lasting for a distance rather than a point. */
    fun isIntervalHazard(hazard: Hazard, remainingMeters: Double?): Boolean =
        remainingMeters != null && remainingMeters >= 60.0 && hazard.type in intervalStyleTypes

    fun hazardText(
        hazard: Hazard,
        distanceMeters: Double,
        remainingIntervalMeters: Double?,
        policy: CopilotPolicy,
        repeat: Boolean = false,
    ): String {
        val pt = isPortuguese(policy.language)
        val phrase = hazardPhrase(hazard, pt)
        val n = roundDistance(distanceMeters)
        val interval = remainingIntervalMeters?.takeIf { it >= 60.0 && hazard.type in intervalStyleTypes }
        val body = if (interval != null) {
            val dur = roundDistance(interval).coerceAtLeast(50)
            if (hazard.type == HazardType.STEEP_DESCENT || hazard.type == HazardType.STEEP_CLIMB || hazard.type == HazardType.MOUNTAIN_ROAD) {
                if (pt) "${capitalise(phrase)} durante os próximos $dur metros." else "${capitalise(phrase)} for the next $dur meters."
            } else {
                if (pt) "Durante os próximos $dur metros, $phrase." else "For the next $dur meters, $phrase."
            }
        } else {
            when {
                n == 0 -> if (pt) "${capitalise(phrase)} à frente." else "${capitalise(phrase)} ahead."
                pt -> "Daqui a $n metros, $phrase."
                else -> "In $n meters, $phrase."
            }
        }
        return if (repeat) (if (pt) "Atenção: $body" else "Caution: $body") else body
    }

    fun maneuverText(instruction: String, type: ManeuverType, stage: AnnouncementStage, distanceMeters: Double, policy: CopilotPolicy): String {
        val pt = isPortuguese(policy.language)
        val n = roundDistance(distanceMeters)
        if (type == ManeuverType.ARRIVE) {
            return when {
                stage == AnnouncementStage.MANEUVER_NOW || n == 0 -> if (pt) "Chegou ao destino." else "You have arrived at your destination."
                else -> if (pt) "Em $n metros, chegará ao destino." else "In $n meters, you will arrive at your destination."
            }
        }
        if (type == ManeuverType.DEPART) return instruction.trimEnd('.') + "."
        val lower = instruction.replaceFirstChar { it.lowercase(Locale.ROOT) }
        return when {
            stage == AnnouncementStage.MANEUVER_NOW -> if (pt) "Agora: $instruction." else "Now: $instruction."
            n == 0 -> if (pt) "Agora: $instruction." else "Now: $instruction."
            pt -> "Em $n metros, $lower."
            else -> "In $n meters, $lower."
        }
    }

    fun gearAdviceText(voiceTextPt: String?, voiceTextEn: String?, policy: CopilotPolicy): String? {
        val pt = isPortuguese(policy.language)
        return if (pt) voiceTextPt ?: voiceTextEn else voiceTextEn ?: voiceTextPt
    }
}
