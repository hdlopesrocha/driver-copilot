package com.roadcopilot.intelligence

import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.toRadians
import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.hazard.HazardCategory
import com.roadcopilot.hazard.HazardType
import com.roadcopilot.network.HourlyForecastPoint
import com.roadcopilot.network.WeatherBundle
import com.roadcopilot.network.WeatherCodes
import com.roadcopilot.network.WeatherEvidence
import com.roadcopilot.network.WeatherWarning
import com.roadcopilot.profile.DrivingProfile
import com.roadcopilot.road.RouteAnalysis
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

enum class EnvironmentalHazardType {
    FOG, REDUCED_VISIBILITY, ICE_POSSIBLE, WATER_ACCUMULATION, AQUAPLANING_RISK, LATERAL_WIND, LANDSLIDE_RISK, FLOOD_RISK
}

data class EnvironmentalHazard(
    val id: String,
    val type: EnvironmentalHazardType,
    val startOffsetMeters: Double,
    val endOffsetMeters: Double,
    val location: GeoPoint,
    val severity: String, // LOW, MEDIUM, HIGH
    val confidence: Double,
    val status: WeatherEvidence,
    val evidencePt: List<String>,
    val evidenceEn: List<String>,
    val source: String,
    val predictedAtMillis: Long,
    val titlePt: String,
    val titleEn: String,
    val messagePt: String,
    val messageEn: String,
    val validUntilMillis: Long? = null,
)

enum class WeatherFreshness { FRESH, STALE, UNAVAILABLE }

data class EnvironmentalAssessment(
    val hazards: List<EnvironmentalHazard>,
    val weatherStatus: WeatherFreshness,
    val weatherFetchedAtMillis: Long?,
    val weatherObservedAtMillis: Long?,
    val weatherSource: String?,
    val weatherSummaryPt: String,
    val weatherSummaryEn: String,
    val warnings: List<WeatherWarning>,
    val generatedAtMillis: Long,
)

data class EnvironmentalConfig(
    val freshForMs: Long = 3 * 3_600_000L,
    val usableForMs: Long = 12 * 3_600_000L,
    val forecastWindowHours: Int = 6,
    val maxWindHorizonMeters: Double = 1_500.0,
    val visibilityHorizonMeters: Double = 1_500.0,
    val minConfidence: Double = 0.4,
)

/**
 * Estimates weather- and terrain-related road risks from a weather bundle (observation + forecast),
 * road orientation, elevation profile, mapped infrastructure (bridges, fords, cliffs, landslides)
 * and road surface. Every output states whether it is OBSERVED, FORECAST or INFERRED and never
 * claims that ice, fog, flooding or another hazard is physically present without evidence.
 */
class EnvironmentalHazardEngine(private val config: EnvironmentalConfig = EnvironmentalConfig()) {
    fun assess(
        analysis: RouteAnalysis, progressMeters: Double, horizonMeters: Double, speedKmh: Double,
        weather: WeatherBundle?, nowMillis: Long, profile: DrivingProfile,
    ): EnvironmentalAssessment {
        val windowEnd = (progressMeters + horizonMeters).coerceAtMost(analysis.distanceMeters)
        val hazards = ArrayList<EnvironmentalHazard>()
        if (HazardCategory.ENVIRONMENTAL !in profile.configuration.hazardAnnouncement.enabledCategories) {
            return EnvironmentalAssessment(emptyList(), weatherFreshness(weather, nowMillis), weather?.fetchedAtMillis, weather?.observedAtMillis, weather?.source, "Categoria ambiental desativada no perfil.", "Environmental category disabled in profile.", emptyList(), nowMillis)
        }
        if (weather == null) {
            val geom = geometricHazards(analysis, progressMeters, windowEnd, nowMillis, "Análise geométrica e de infraestrutura local")
                .filter { it.confidence >= config.minConfidence }
            return EnvironmentalAssessment(
                geom, WeatherFreshness.UNAVAILABLE, null, null, null,
                "Sem informação meteorológica disponível; a análise geométrica e de infraestrutura continua (riscos indicados como inferidos, condições atuais desconhecidas).",
                "No weather information available; geometric and infrastructure analysis continues (risks marked as inferred, current conditions unknown).",
                emptyList(), nowMillis,
            )
        }
        val age = nowMillis - weather.fetchedAtMillis
        val freshness = weatherFreshness(weather, nowMillis)
        val freshnessNotePt = when (freshness) {
            WeatherFreshness.FRESH -> "Informação meteorológica de ${formatTime(weather.fetchedAtMillis)} (${weather.source})."
            WeatherFreshness.STALE -> "Informação meteorológica em cache de ${formatTime(weather.fetchedAtMillis)} (desatualizada; confiança reduzida)."
            WeatherFreshness.UNAVAILABLE -> "Informação meteorológica demasiado antiga (${formatTime(weather.fetchedAtMillis)}); não é usada para prever perigos."
        }
        val freshnessNoteEn = when (freshness) {
            WeatherFreshness.FRESH -> "Weather information from ${formatTime(weather.fetchedAtMillis)} (${weather.source})."
            WeatherFreshness.STALE -> "Cached weather information from ${formatTime(weather.fetchedAtMillis)} (stale; reduced confidence)."
            WeatherFreshness.UNAVAILABLE -> "Weather information too old (${formatTime(weather.fetchedAtMillis)}); not used to predict hazards."
        }
        val summaryPt = weatherSummary(weather, freshnessNotePt, portuguese = true)
        val summaryEn = weatherSummary(weather, freshnessNoteEn, portuguese = false)
        if (freshness == WeatherFreshness.UNAVAILABLE) {
            val geom = geometricHazards(analysis, progressMeters, windowEnd, nowMillis, "Análise geométrica local (meteorologia demasiado antiga)")
                .filter { it.confidence >= config.minConfidence }
            return EnvironmentalAssessment(geom, freshness, weather.fetchedAtMillis, weather.observedAtMillis, weather.source, summaryPt + " Apenas análise geométrica e de infraestrutura.", summaryEn + " Geometric and infrastructure analysis only.", emptyList(), nowMillis)
        }
        val ageFactor = if (freshness == WeatherFreshness.STALE) 0.65 else 1.0
        val forecast: List<HourlyForecastPoint> = weather.hourly.filter { it.timestampMillis in nowMillis..(nowMillis + config.forecastWindowHours * 3_600_000L) }
        val currentPrecip = weather.precipitationMm ?: weather.rainMm
        val maxPrecip = listOfNotNull(currentPrecip, forecast.maxOfOrNull { it.precipitationMm ?: Double.NaN }?.takeIf { !it.isNaN() }).maxOrNull()
        val minTemp = listOfNotNull(weather.temperatureC, forecast.mapNotNull { it.temperatureC }.minOrNull()).minOrNull()
        val maxTemp = listOfNotNull(weather.temperatureC, forecast.mapNotNull { it.temperatureC }.maxOrNull()).maxOrNull()
        val minVisibility = listOfNotNull(weather.visibilityMeters, forecast.mapNotNull { it.visibilityMeters }.minOrNull()).minOrNull()
        val maxGust = listOfNotNull(weather.windGustKmh, forecast.mapNotNull { it.windGustKmh }.maxOrNull()).maxOrNull()
        val maxWind = listOfNotNull(weather.windSpeedKmh, forecast.mapNotNull { it.windSpeedKmh }.maxOrNull()).maxOrNull()
        val humidity = weather.humidityPercent
        val code = weather.weatherCode
        val codes = listOfNotNull(code) + forecast.mapNotNull { it.weatherCode }
        val observedVisibility = weather.visibilityMeters
        val fogNow = WeatherCodes.isFog(code) || (observedVisibility != null && observedVisibility < 1_000.0)
        val fogForecast = forecast.any { WeatherCodes.isFog(it.weatherCode) || ((it.visibilityMeters ?: Double.MAX_VALUE) < 1_000.0) }
        val coldPrecip = (minTemp != null && minTemp <= 1.0) && (codes.any { WeatherCodes.isSnow(it) || WeatherCodes.isFreezing(it) } || (maxPrecip ?: 0.0) > 0.0)
        val pointAt = { d: Double -> analysis.pointAt(d) }

        fun segmentInterval(start: Double, end: Double, maxLen: Double = 1_500.0): Pair<Double, Double> =
            start.coerceIn(0.0, analysis.distanceMeters) to end.coerceIn(start, minOf(analysis.distanceMeters, start + maxLen))

                val sourceLabel = "${weather.source} (${if (freshness == WeatherFreshness.FRESH) "atual" else "cache"}; ${formatTime(weather.fetchedAtMillis)})"
        fun terrainRelative(offset: Double): Double? {
            val profile = analysis.elevationProfile ?: return null
            val e = profile.elevationAt(offset) ?: return null
            val samples = profile.samples.filter { it.distanceMeters in (offset - 1_200.0)..(offset + 1_200.0) }
            if (samples.size < 4) return null
            return e - samples.map { it.elevationMeters }.average()
        }
        val segments = analysis.roadSegments.filter { it.endMeters >= progressMeters && it.startMeters <= windowEnd }
        val bridges = segments.filter { it.attributes?.bridge == true }
        val hasDepression = listOf(progressMeters, (progressMeters + windowEnd) / 2, windowEnd).any { d -> (terrainRelative(d) ?: 0.0) <= -12.0 }
        val hasRidge = listOf(progressMeters, (progressMeters + windowEnd) / 2, windowEnd).any { d -> (terrainRelative(d) ?: 0.0) >= 25.0 }
        val terrainAvailable = analysis.elevationProfile != null
        val hazardsInWindow = analysis.hazards.filter {
            val s = it.startOffsetMeters ?: return@filter false
            val e = it.endOffsetMeters ?: s
            e >= progressMeters - 1.0 && s <= windowEnd
        }
        val surfaceSet = segments.mapNotNull { it.surface?.lowercase(Locale.ROOT) }.toSet()
        val paved = surfaceSet.any { it in setOf("asphalt", "concrete", "paved", "paving_stones", "chipseal") } || surfaceSet.isEmpty()

        // 1) Fog / reduced visibility
        if (fogNow || fogForecast) {
            val (start, end) = segmentInterval(progressMeters, windowEnd, config.visibilityHorizonMeters)
            val vis = minVisibility
            val severity = when { vis == null -> "MEDIUM"; vis < 200.0 -> "HIGH"; vis < 500.0 -> "MEDIUM"; else -> "LOW" }
            val observed = fogNow
            val confidence = (if (observed) 0.88 else 0.66) * ageFactor
            val type = if (WeatherCodes.isFog(code) || forecast.any { WeatherCodes.isFog(it.weatherCode) }) EnvironmentalHazardType.FOG else EnvironmentalHazardType.REDUCED_VISIBILITY
            val evidencePt = buildList {
                if (vis != null) add("visibilidade prevista/observada ${vis.roundToInt()} m")
                if (WeatherCodes.isFog(code)) add("código meteorológico de nevoeiro (${code})")
                forecast.firstOrNull { WeatherCodes.isFog(it.weatherCode) || ((it.visibilityMeters ?: Double.MAX_VALUE) < 1_000.0) }?.let { add("previsão horária ${formatTime(it.timestampMillis)}: ${WeatherCodes.descriptionPt(it.weatherCode)}" + (it.visibilityMeters?.let { v -> ", visibilidade ${v.roundToInt()} m" } ?: "")) }
            }
            val evidenceEn = buildList {
                if (vis != null) add("forecast/observed visibility ${vis.roundToInt()} m")
                if (WeatherCodes.isFog(code)) add("fog weather code ($code)")
                forecast.firstOrNull { WeatherCodes.isFog(it.weatherCode) || ((it.visibilityMeters ?: Double.MAX_VALUE) < 1_000.0) }?.let { add("hourly forecast ${formatTime(it.timestampMillis)}: ${WeatherCodes.descriptionPt(it.weatherCode)}" + (it.visibilityMeters?.let { v -> ", visibility ${v.roundToInt()} m" } ?: "")) }
            }
            hazards.add(
                EnvironmentalHazard(
                    id = "env:${type.name}:${(start / 50).roundToInt() * 50}", type = type, startOffsetMeters = start, endOffsetMeters = end,
                    location = pointAt(start), severity = severity, confidence = confidence.coerceIn(0.2, 0.95),
                    status = if (observed) WeatherEvidence.OBSERVED else WeatherEvidence.FORECAST,
                    evidencePt = evidencePt.ifEmpty { listOf("condições de visibilidade reduzida nos dados meteorológicos") },
                    evidenceEn = evidenceEn.ifEmpty { listOf("reduced visibility conditions in weather data") },
                    source = sourceLabel, predictedAtMillis = nowMillis,
                    titlePt = "Visibilidade reduzida", titleEn = "Reduced visibility",
                    messagePt = if (observed) "Visibilidade reduzida reportada na zona. Ajuste a velocidade e aumente a distância de segurança."
                    else "Visibilidade reduzida pode ocorrer nos próximos ${distanceText(end - start)}. Ajuste a velocidade e aumente a distância de segurança.",
                    messageEn = if (observed) "Reduced visibility reported in the area. Slow down and increase your following distance."
                    else "Reduced visibility may occur over the next ${distanceTextEn(end - start)}. Slow down and increase your following distance.",
                    validUntilMillis = nowMillis + config.forecastWindowHours * 3_600_000L,
                ),
            )
        }

        // 2) Potential ice (never observed without direct evidence)
        val humidityHigh = (humidity ?: 0.0) >= 80.0
        val freezingRisk = (minTemp != null && minTemp <= 1.0 && (coldPrecip || (humidityHigh && (minTemp <= 0.0 || (maxTemp ?: 99.0) - minTemp >= 0.0)))) ||
            (minTemp != null && minTemp <= 0.0 && coldPrecip)
        if (freezingRisk) {
            val bridge = bridges.firstOrNull()
            val start = bridge?.let { b -> maxOf(b.startMeters, progressMeters) } ?: progressMeters
            val end = bridge?.let { b -> minOf(b.endMeters, windowEnd) } ?: minOf(windowEnd, progressMeters + 1_000.0)
            if (end > start) {
                val status = if ((codes.any { WeatherCodes.isSnow(it) || WeatherCodes.isFreezing(it) } || coldPrecip) && forecast.any { (it.temperatureC ?: 10.0) <= 1.0 }) {
                    if (WeatherCodes.isFreezing(code) || WeatherCodes.isSnow(code)) WeatherEvidence.OBSERVED else WeatherEvidence.FORECAST
                } else WeatherEvidence.INFERRED
                val evidencePt = buildList {
                    add("temperatura mínima prevista/observada ${minTemp?.let { String.format(Locale.US, "%.1f", it) }} °C")
                    if (humidity != null) add("humidade ${humidity.roundToInt()}%")
                    if ((maxPrecip ?: 0.0) > 0.0) add("precipitação prevista ${String.format(Locale.US, "%.1f", maxPrecip)} mm")
                    if (bridge != null) add("ponte no troço (arrefece mais rapidamente)")
                    if (hasDepression) add("zona topograficamente abrigada/baixa (vento e sombreamento potenciam gelo)")
                    if (!terrainAvailable) add("dados de terreno/relevo insuficientes para avaliar sombreamento")
                    if (!bridgeExists(segments, hazard = false) && !hasDepression) add("zonas abrigadas e pontes são mais suscetíveis, mesmo sem confirmação local")
                }
                val evidenceEn = buildList {
                    add("forecast/observed minimum temperature ${minTemp?.let { String.format(Locale.US, "%.1f", it) }} °C")
                    if (humidity != null) add("humidity ${humidity.roundToInt()}%")
                    if ((maxPrecip ?: 0.0) > 0.0) add("forecast precipitation ${String.format(Locale.US, "%.1f", maxPrecip)} mm")
                    if (bridge != null) add("bridge on this stretch (cools faster)")
                    if (hasDepression) add("topographically sheltered/low area (reduced wind and shading favour ice)")
                    if (!terrainAvailable) add("insufficient terrain data to assess shading")
                    if (!bridgeExists(segments, hazard = false) && !hasDepression) add("sheltered areas and bridges are more susceptible even without local confirmation")
                }
                val confidence = (when (status) { WeatherEvidence.OBSERVED -> 0.75; WeatherEvidence.FORECAST -> 0.62; else -> 0.48 }) * ageFactor
                hazards.add(
                    EnvironmentalHazard(
                        id = "env:ICE_POSSIBLE:${(start / 50).roundToInt() * 50}", type = EnvironmentalHazardType.ICE_POSSIBLE,
                        startOffsetMeters = start, endOffsetMeters = end, location = pointAt(start), severity = "HIGH", confidence = confidence.coerceIn(0.2, 0.9),
                        status = status, evidencePt = evidencePt, evidenceEn = evidenceEn, source = sourceLabel, predictedAtMillis = nowMillis,
                        titlePt = "Risco potencial de gelo", titleEn = "Potential ice risk",
                        messagePt = "Risco potencial de gelo em zonas abrigadas ou pontes nos próximos ${distanceText(end - start)}. Não há confirmação de gelo na estrada; reduza a velocidade e evite manobras bruscas.",
                        messageEn = "Potential ice risk on sheltered areas or bridges over the next ${distanceTextEn(end - start)}. Ice on the road is not confirmed; slow down and avoid sudden inputs.",
                        validUntilMillis = nowMillis + config.forecastWindowHours * 3_600_000L,
                    ),
                )
            }
        }

        // 3) Water accumulation and aquaplaning
        val heavyRain = (maxPrecip ?: 0.0)
        val fords = hazardsInWindow.filter { it.type == HazardType.FORD || it.type == HazardType.FLOOD_PRONE_CROSSING }
        if (heavyRain >= 3.0) {
            val lowSpot = hasDepression || fords.isNotEmpty()
            if (lowSpot) {
                val start = fords.firstOrNull()?.startOffsetMeters?.coerceAtLeast(progressMeters) ?: progressMeters
                val end = fords.firstOrNull()?.endOffsetMeters?.coerceAtMost(windowEnd) ?: minOf(windowEnd, progressMeters + 800.0)
                if (end > start) {
                    val observed = (currentPrecip ?: 0.0) >= 3.0
                    hazards.add(
                        EnvironmentalHazard(
                            id = "env:WATER_ACCUMULATION:${(start / 50).roundToInt() * 50}", type = EnvironmentalHazardType.WATER_ACCUMULATION,
                            startOffsetMeters = start, endOffsetMeters = end, location = pointAt(start), severity = "MEDIUM",
                            confidence = ((if (observed) 0.62 else 0.55) * ageFactor).coerceIn(0.2, 0.9),
                            status = if (observed) WeatherEvidence.OBSERVED else WeatherEvidence.FORECAST,
                            evidencePt = listOfNotNull(
                                "precipitação ${if (observed) "observada" else "prevista"} ${String.format(Locale.US, "%.1f", heavyRain)} mm",
                                if (fords.isNotEmpty()) "passagem de vau/zona de inundação mapeada no OSM" else null,
                                if (hasDepression) "zona topograficamente baixa" else null,
                            ),
                            evidenceEn = listOfNotNull(
                                "${if (observed) "observed" else "forecast"} precipitation ${String.format(Locale.US, "%.1f", heavyRain)} mm",
                                if (fords.isNotEmpty()) "OSM-mapped ford/flood-prone crossing" else null,
                                if (hasDepression) "topographically low area" else null,
                            ),
                            source = sourceLabel, predictedAtMillis = nowMillis, titlePt = "Possível acumulação de água", titleEn = "Possible water accumulation",
                            messagePt = "Risco de acumulação de água em zonas baixas da via. Reduza a velocidade e evite atravessar água de profundidade desconhecida.",
                            messageEn = "Risk of water accumulation in low road areas. Slow down and avoid crossing water of unknown depth.",
                            validUntilMillis = nowMillis + config.forecastWindowHours * 3_600_000L,
                        ),
                    )
                }
            }
            if (paved && heavyRain >= 5.0) {
                val start = progressMeters
                val end = minOf(windowEnd, progressMeters + 1_000.0)
                hazards.add(
                    EnvironmentalHazard(
                        id = "env:AQUAPLANING_RISK:${(start / 50).roundToInt() * 50}", type = EnvironmentalHazardType.AQUAPLANING_RISK,
                        startOffsetMeters = start, endOffsetMeters = end, location = pointAt(start), severity = "HIGH",
                        confidence = ((if ((currentPrecip ?: 0.0) >= 5.0) 0.66 else 0.55) * ageFactor).coerceIn(0.2, 0.9),
                        status = if ((currentPrecip ?: 0.0) >= 5.0) WeatherEvidence.OBSERVED else WeatherEvidence.FORECAST,
                        evidencePt = listOf("precipitação intensa ${String.format(Locale.US, "%.1f", heavyRain)} mm", "piso pavimentado"),
                        evidenceEn = listOf("heavy precipitation ${String.format(Locale.US, "%.1f", heavyRain)} mm", "paved surface"),
                        source = sourceLabel, predictedAtMillis = nowMillis, titlePt = "Risco de aquaplanagem", titleEn = "Aquaplaning risk",
                        messagePt = "Com chuva forte, risco de aquaplanagem; reduza a velocidade e evite travagens bruscas.",
                        messageEn = "Heavy rain brings an aquaplaning risk; reduce speed and avoid harsh braking.",
                        validUntilMillis = nowMillis + config.forecastWindowHours * 3_600_000L,
                    ),
                )
            }
        }

        // 4) Lateral wind exposure
        val windDir = weather.windDirectionDeg ?: forecast.firstOrNull { it.windDirectionDeg != null }?.windDirectionDeg
        val strongWind = (maxGust ?: 0.0) >= 50.0 || ((maxWind ?: 0.0) >= 35.0 && (maxGust ?: 0.0) >= 45.0)
        if (strongWind && windDir != null && endExceedsStart(progressMeters, windowEnd)) {
            val samples = listOf(progressMeters, (progressMeters + windowEnd) / 2, windowEnd)
            val crossFactors = samples.map { d ->
                val roadBearing = analysis.headingAt(d)
                val windVectorDir = (windDir + 180.0) % 360.0
                abs(sin(toRadians(windVectorDir - roadBearing)))
            }
            val crossFactor = crossFactors.maxOrNull() ?: 0.0
            if (crossFactor >= 0.65) {
                val (start, end) = segmentInterval(progressMeters, windowEnd, config.maxWindHorizonMeters)
                val exposedStructures = bridges.isNotEmpty() || hasRidge
                val observed = (weather.windGustKmh ?: 0.0) >= 50.0 || (weather.windSpeedKmh ?: 0.0) >= 35.0 && (weather.windGustKmh ?: 0.0) >= 45.0
                val confidence = ((if (observed) 0.78 else 0.62) * (if (exposedStructures) 1.0 else 0.85) * ageFactor).coerceIn(0.2, 0.9)
                hazards.add(
                    EnvironmentalHazard(
                        id = "env:LATERAL_WIND:${(start / 50).roundToInt() * 50}", type = EnvironmentalHazardType.LATERAL_WIND,
                        startOffsetMeters = start, endOffsetMeters = end, location = pointAt(start),
                        severity = if ((maxGust ?: 0.0) >= 70.0) "HIGH" else "MEDIUM", confidence = confidence,
                        status = if (observed) WeatherEvidence.OBSERVED else WeatherEvidence.FORECAST,
                        evidencePt = listOfNotNull(
                            "vento ${if (observed) "observado" else "previsto"}: rajadas até ${(maxGust ?: maxWind ?: 0.0).roundToInt()} km/h",
                            "direção do vento ${windDir.roundToInt()}°; exposição lateral relativa ${(crossFactor * 100).roundToInt()}% face à orientação da via",
                            if (bridges.isNotEmpty()) "ponte no troço" else null,
                            if (hasRidge) "troço em zona elevada/exposta" else null,
                            if (!exposedStructures) "exposição local detalhada indisponível" else null,
                        ),
                        evidenceEn = listOfNotNull(
                            "${if (observed) "observed" else "forecast"} wind: gusts up to ${(maxGust ?: maxWind ?: 0.0).roundToInt()} km/h",
                            "wind direction ${windDir.roundToInt()}°; lateral exposure ${(crossFactor * 100).roundToInt()}% relative to road orientation",
                            if (bridges.isNotEmpty()) "bridge on this stretch" else null,
                            if (hasRidge) "elevated/exposed stretch" else null,
                            if (!exposedStructures) "detailed local exposure unavailable" else null,
                        ),
                        source = sourceLabel, predictedAtMillis = nowMillis, titlePt = "Vento lateral forte", titleEn = "Strong lateral wind",
                        messagePt = "Vento lateral forte possível nos próximos ${distanceText(end - start)}, especialmente em pontes e zonas expostas. Mantenha as duas mãos no volante e reduza a velocidade.",
                        messageEn = "Strong lateral wind possible over the next ${distanceTextEn(end - start)}, especially on bridges and exposed areas. Hold the wheel firmly and reduce speed.",
                        validUntilMillis = nowMillis + config.forecastWindowHours * 3_600_000L,
                    ),
                )
            }
        }

        // 5) Landslide and flood risks at mapped features combined with forecast rain
        val unstable = hazardsInWindow.filter { it.type == HazardType.LANDSLIDE || it.type == HazardType.CLIFF || it.type == HazardType.FALLING_ROCKS }
        if (unstable.isNotEmpty() && heavyRain >= 8.0) {
            val h = unstable.first()
            val start = (h.startOffsetMeters ?: progressMeters).coerceAtLeast(progressMeters)
            val end = (h.endOffsetMeters ?: start).coerceAtLeast(start)
            val observed = (currentPrecip ?: 0.0) >= 8.0
            hazards.add(
                EnvironmentalHazard(
                    id = "env:LANDSLIDE_RISK:${(start / 50).roundToInt() * 50}", type = EnvironmentalHazardType.LANDSLIDE_RISK,
                    startOffsetMeters = start, endOffsetMeters = end, location = pointAt(start), severity = "HIGH",
                    confidence = ((if (observed) 0.62 else 0.55) * ageFactor).coerceIn(0.2, 0.9),
                    status = if (observed) WeatherEvidence.OBSERVED else WeatherEvidence.FORECAST,
                    evidencePt = listOf("zona de risco mapeada no OSM (${h.type.name.lowercase()})", "precipitação ${String.format(Locale.US, "%.1f", heavyRain)} mm prevista/observada"),
                    evidenceEn = listOf("OSM-mapped risk feature (${h.type.name.lowercase()})", "${String.format(Locale.US, "%.1f", heavyRain)} mm forecast/observed precipitation"),
                    source = sourceLabel, predictedAtMillis = nowMillis, titlePt = "Risco de deslizamento com chuva", titleEn = "Rain-related landslide risk",
                    messagePt = "Zona com risco de deslizamento identificada no mapa; com chuva prevista, mantenha atenção e evite parar junto à encosta.",
                    messageEn = "Landslide-prone area identified on the map; with forecast rain, stay alert and avoid stopping next to the slope.",
                    validUntilMillis = nowMillis + config.forecastWindowHours * 3_600_000L,
                ),
            )
        }
        if (fords.isNotEmpty() && heavyRain >= 4.0) {
            val h = fords.first()
            val start = (h.startOffsetMeters ?: progressMeters).coerceAtLeast(progressMeters)
            val end = (h.endOffsetMeters ?: start).coerceAtLeast(start)
            hazards.add(
                EnvironmentalHazard(
                    id = "env:FLOOD_RISK:${(start / 50).roundToInt() * 50}", type = EnvironmentalHazardType.FLOOD_RISK,
                    startOffsetMeters = start, endOffsetMeters = end, location = pointAt(start), severity = "HIGH",
                    confidence = ((if ((currentPrecip ?: 0.0) >= 4.0) 0.65 else 0.56) * ageFactor).coerceIn(0.2, 0.9),
                    status = if ((currentPrecip ?: 0.0) >= 4.0) WeatherEvidence.OBSERVED else WeatherEvidence.FORECAST,
                    evidencePt = listOf("vau/passagem sujeita a inundação mapeada no OSM", "precipitação ${String.format(Locale.US, "%.1f", heavyRain)} mm prevista/observada"),
                    evidenceEn = listOf("OSM-mapped ford/flood-prone crossing", "${String.format(Locale.US, "%.1f", heavyRain)} mm forecast/observed precipitation"),
                    source = sourceLabel, predictedAtMillis = nowMillis, titlePt = "Passagem potencialmente sujeita a inundação", titleEn = "Potentially flood-prone crossing",
                    messagePt = "Passagem potencialmente sujeita a inundação com a chuva prevista. Não atravesse água de profundidade desconhecida.",
                    messageEn = "Crossing potentially prone to flooding with forecast rain. Do not drive through water of unknown depth.",
                    validUntilMillis = nowMillis + config.forecastWindowHours * 3_600_000L,
                ),
            )
        }
        // Even with current weather, mapped exposure features whose local conditions are unknown
        // keep an inferred caution unless weather already produced a hazard of the same type nearby.
        for (gh in geometricHazards(analysis, progressMeters, windowEnd, nowMillis, "Análise geométrica local")) {
            val duplicate = hazards.any { it.type == gh.type && abs(it.startOffsetMeters - gh.startOffsetMeters) <= 150.0 }
            if (!duplicate) hazards.add(gh)
        }
        val filtered = hazards.filter { it.confidence >= config.minConfidence && it.confidence.isFinite() }.sortedWith(compareBy({ it.startOffsetMeters }, { it.type.ordinal }))
        return EnvironmentalAssessment(filtered, freshness, weather.fetchedAtMillis, weather.observedAtMillis, weather.source, summaryPt, summaryEn, weather.warnings, nowMillis)
    }

    private fun terrainRelativeAt(analysis: RouteAnalysis, offset: Double): Double? {
        val profile = analysis.elevationProfile ?: return null
        val e = profile.elevationAt(offset) ?: return null
        val samples = profile.samples.filter { it.distanceMeters in (offset - 1_200.0)..(offset + 1_200.0) }
        if (samples.size < 4) return null
        return e - samples.map { it.elevationMeters }.average()
    }

    /**
     * Geometry/infrastructure-only analysis that continues offline and without fresh weather.
     * It never claims a hazard is present: every result is INFERRED with an explicit note that
     * current local conditions are unknown.
     */
    private fun geometricHazards(analysis: RouteAnalysis, progressMeters: Double, windowEnd: Double, nowMillis: Long, source: String): List<EnvironmentalHazard> {
        if (windowEnd <= progressMeters + 1.0) return emptyList()
        val pointAt = { d: Double -> analysis.pointAt(d) }
        val hazardsInWindow = analysis.hazards.filter {
            val s = it.startOffsetMeters ?: return@filter false
            val e = it.endOffsetMeters ?: s
            e >= progressMeters - 1.0 && s <= windowEnd
        }
        val out = ArrayList<EnvironmentalHazard>()
        val seenTypes = HashSet<Pair<EnvironmentalHazardType, Int>>()
        fun add(h: EnvironmentalHazard) {
            val cell = (h.startOffsetMeters / 50.0).roundToInt()
            if (seenTypes.add(h.type to cell)) out.add(h)
        }
        for (h in hazardsInWindow) {
            val hStart = h.startOffsetMeters
            val start = (hStart ?: progressMeters).coerceIn(progressMeters, windowEnd)
            val end = (h.endOffsetMeters ?: start).coerceIn(start, windowEnd)
            if (end <= start && hStart != null && hStart < progressMeters) continue
            when (h.type) {
                HazardType.FORD, HazardType.FLOOD_PRONE_CROSSING -> add(
                    EnvironmentalHazard(
                        id = "env:FLOOD_RISK:${(start / 50.0).roundToInt() * 50}", type = EnvironmentalHazardType.FLOOD_RISK,
                        startOffsetMeters = start, endOffsetMeters = maxOf(end, start + 10.0).coerceAtMost(analysis.distanceMeters), location = pointAt(start),
                        severity = "MEDIUM", confidence = 0.45, status = WeatherEvidence.INFERRED,
                        evidencePt = listOf("vau/passagem sujeita a inundação mapeada no OpenStreetMap", "condições atuais de água desconhecidas"),
                        evidenceEn = listOf("ford/flood-prone crossing mapped in OpenStreetMap", "current water conditions unknown"),
                        source = source, predictedAtMillis = nowMillis, titlePt = "Local potencialmente sujeito a inundação", titleEn = "Potentially flood-prone location",
                        messagePt = "Local mapeado como sujeito a inundação; as condições atuais são desconhecidas. Evite atravessar água de profundidade desconhecida.",
                        messageEn = "Location mapped as flood-prone; current conditions are unknown. Avoid driving through water of unknown depth.",
                    ),
                )
                HazardType.LANDSLIDE, HazardType.CLIFF, HazardType.FALLING_ROCKS -> add(
                    EnvironmentalHazard(
                        id = "env:LANDSLIDE_RISK:${(start / 50.0).roundToInt() * 50}", type = EnvironmentalHazardType.LANDSLIDE_RISK,
                        startOffsetMeters = start, endOffsetMeters = maxOf(end, start + 50.0).coerceAtMost(analysis.distanceMeters), location = pointAt(start),
                        severity = "MEDIUM", confidence = 0.42, status = WeatherEvidence.INFERRED,
                        evidencePt = listOf("zona de encosta/risco de deslizamento ou queda de pedras mapeada no OpenStreetMap", "condições atuais do terreno desconhecidas"),
                        evidenceEn = listOf("slope/landslide or falling-rocks risk area mapped in OpenStreetMap", "current ground conditions unknown"),
                        source = source, predictedAtMillis = nowMillis, titlePt = "Zona de encosta com risco potencial", titleEn = "Slope area with potential risk",
                        messagePt = "Zona de encosta/risco mapeada; as condições atuais são desconhecidas. Mantenha atenção e evite parar junto à encosta.",
                        messageEn = "Mapped slope/risk area; current conditions are unknown. Stay alert and avoid stopping next to the slope.",
                    ),
                )
                else -> {}
            }
        }
        val segments = analysis.roadSegments.filter { it.endMeters >= progressMeters && it.startMeters <= windowEnd }
        val bridges = segments.filter { it.attributes?.bridge == true }
        val samples = listOf(progressMeters, (progressMeters + windowEnd) / 2.0, windowEnd)
        val ridge = samples.any { (terrainRelativeAt(analysis, it) ?: 0.0) >= 25.0 }
        if (bridges.isNotEmpty() || ridge) {
            val b = bridges.firstOrNull()
            val start = (b?.startMeters ?: progressMeters).coerceIn(progressMeters, windowEnd)
            val end = (b?.endMeters ?: minOf(windowEnd, progressMeters + 600.0)).coerceIn(start, windowEnd)
            if (end > start) {
                val evidencePt = buildList {
                    if (bridges.isNotEmpty()) add("ponte mapeada no troço")
                    if (ridge) add("troço em zona elevada/exposta segundo o perfil de elevação")
                    add("condições atuais de vento desconhecidas")
                }
                val evidenceEn = buildList {
                    if (bridges.isNotEmpty()) add("bridge mapped on this stretch")
                    if (ridge) add("elevated/exposed stretch according to the elevation profile")
                    add("current wind conditions unknown")
                }
                add(
                    EnvironmentalHazard(
                        id = "env:LATERAL_WIND:${(start / 50.0).roundToInt() * 50}", type = EnvironmentalHazardType.LATERAL_WIND,
                        startOffsetMeters = start, endOffsetMeters = end, location = pointAt(start), severity = "LOW", confidence = 0.4,
                        status = WeatherEvidence.INFERRED, evidencePt = evidencePt, evidenceEn = evidenceEn, source = source,
                        predictedAtMillis = nowMillis, titlePt = "Exposição potencial a vento lateral", titleEn = "Potential lateral wind exposure",
                        messagePt = "Troço potencialmente exposto a vento lateral; não há informação atual de vento. Mantenha atenção em pontes e zonas elevadas.",
                        messageEn = "Stretch potentially exposed to lateral wind; no current wind information. Stay alert on bridges and exposed high ground.",
                    ),
                )
            }
        }
        return out
    }

    private fun bridgeExists(segments: List<com.roadcopilot.road.RouteRoadSegment>, hazard: Boolean): Boolean = segments.any { it.attributes?.bridge == true }

    private fun endExceedsStart(start: Double, end: Double): Boolean = end > start + 1.0

    private fun weatherFreshness(weather: WeatherBundle?, nowMillis: Long): WeatherFreshness = when {
        weather == null -> WeatherFreshness.UNAVAILABLE
        nowMillis - weather.fetchedAtMillis <= config.freshForMs -> WeatherFreshness.FRESH
        nowMillis - weather.fetchedAtMillis <= config.usableForMs -> WeatherFreshness.STALE
        else -> WeatherFreshness.UNAVAILABLE
    }

    private fun weatherSummary(weather: WeatherBundle, note: String, portuguese: Boolean): String {
        return if (portuguese) {
            val parts = ArrayList<String>()
            parts.add(WeatherCodes.descriptionPt(weather.weatherCode))
            weather.temperatureC?.let { parts.add("${String.format(Locale.US, "%.0f", it)} °C") }
            weather.windSpeedKmh?.let { w -> parts.add("vento ${w.roundToInt()} km/h" + (weather.windGustKmh?.let { g -> ", rajadas ${g.roundToInt()} km/h" } ?: "")) }
            weather.humidityPercent?.let { parts.add("humidade ${it.roundToInt()}%") }
            weather.visibilityMeters?.let { parts.add("visibilidade ${it.roundToInt()} m") }
            parts.joinToString(" · ") + ". " + note
        } else {
            val parts = ArrayList<String>()
            parts.add(WeatherCodes.descriptionPt(weather.weatherCode))
            weather.temperatureC?.let { parts.add("${String.format(Locale.US, "%.0f", it)} °C") }
            weather.windSpeedKmh?.let { w -> parts.add("wind ${w.roundToInt()} km/h" + (weather.windGustKmh?.let { g -> ", gusts ${g.roundToInt()} km/h" } ?: "")) }
            weather.humidityPercent?.let { parts.add("humidity ${it.roundToInt()}%") }
            weather.visibilityMeters?.let { parts.add("visibility ${it.roundToInt()} m") }
            parts.joinToString(" · ") + ". " + note
        }
    }

    private fun distanceText(meters: Double): String = if (meters >= 1000.0) String.format(Locale.US, "%.1f km", meters / 1000.0) else "${(meters / 10.0).roundToInt().coerceAtLeast(1) * 10} m"
    private fun distanceTextEn(meters: Double): String = if (meters >= 1000.0) String.format(Locale.US, "%.1f km", meters / 1000.0) else "${(meters / 10.0).roundToInt().coerceAtLeast(1) * 10} m"
    private fun formatTime(ms: Long): String = java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date(ms))
}

// ------------------------------------------------------------------ Predictive Context Engine

enum class DrivingSituationType { URBAN, RURAL_ROAD, OPEN_HIGHWAY, WINDING_ROAD, MOUNTAIN_PASS, APPROACHING_DESCENT, APPROACHING_CLIMB, LOW_VISIBILITY_RISK, WET_OR_ICY_RISK, HIGH_WIND_EXPOSURE }

enum class ContextRiskLevel { LOW, MODERATE, ELEVATED, HIGH }

data class ContextInputs(
    val progressMeters: Double,
    val speedKmh: Double,
    val scenario: RoadScenarioSummary,
    val environmental: EnvironmentalAssessment,
    val vehicleRisks: List<PredictiveRisk> = emptyList(),
    val confidence: ConfidenceAssessment,
    val profile: DrivingProfile,
    val hourOfDay: Int = 12,
    val learnedSamples: Int = 0,
    val nowMillis: Long = 0L,
)

data class DrivingContextSnapshot(
    val situation: DrivingSituationType,
    val secondarySituations: List<DrivingSituationType>,
    val riskLevel: ContextRiskLevel,
    val riskScore: Double,
    val summaryPt: String,
    val summaryEn: String,
    val voiceGuidanceBudget: String, // LOW, NORMAL, ELEVATED
    val informationPriorities: List<String>,
    val generatedAtMillis: Long,
)

/**
 * Fuses the road scenario, environmental assessment, vehicle risks, confidence and the active
 * driving profile into a single driving context. It influences presentation and voice budget only
 * through policy-aware suggestions; existing safety priorities in the announcement queue remain.
 */
class PredictiveContextEngine {
    fun evaluate(inputs: ContextInputs): DrivingContextSnapshot {
        val scenario = inputs.scenario
        val env = inputs.environmental
        val secondary = LinkedHashSet<DrivingSituationType>()
        var risk = 0.0
        fun severityWeight(s: String): Double = when (s.uppercase()) { "HIGH", "CRITICAL" -> 1.0; "MEDIUM" -> 0.65; "LOW" -> 0.35; else -> 0.1 }
        // Road scenario risk
        val maxCat = scenario.maxCategory
        scenarioRisk@ run {
            if (maxCat != null) {
                risk += when (maxCat) {
                    com.roadcopilot.curve.CurveCategory.VERY_SHARP -> 0.55
                    com.roadcopilot.curve.CurveCategory.SHARP -> 0.42
                    com.roadcopilot.curve.CurveCategory.MODERATE -> 0.25
                    com.roadcopilot.curve.CurveCategory.SLIGHT -> 0.1
                    else -> 0.03
                } * when (scenario.scenarioType) {
                    RoadScenarioType.MOUNTAIN_WINDING, RoadScenarioType.TIGHTENING_SEQUENCE, RoadScenarioType.MULTIPLE_CONSECUTIVE -> 1.2
                    RoadScenarioType.HAIRPIN_AFTER_DESCENT -> 1.25
                    else -> 1.0
                }
            }
            if ((scenario.upcomingMinGradientPercent ?: 0.0) <= -6.0) risk += 0.18
            if ((scenario.upcomingMaxGradientPercent ?: 0.0) >= 6.0) risk += 0.08
            if (scenario.surfaceFlags.any { it in setOf("GRAVEL", "UNPAVED", "SAND", "MUD", "COBBLESTONE", "POOR_SURFACE") }) risk += 0.12
            if (scenario.narrow) risk += 0.08
        }
        // Environmental risk (confidence-weighted)
        for (h in env.hazards) risk += 0.22 * severityWeight(h.severity) * h.confidence
        // Vehicle risk
        for (v in inputs.vehicleRisks) risk += 0.2 * severityWeight(v.severity.name) * v.confidence
        // Speed / legal limit excess (observed)
        val limit = scenario.minSpeedLimitKph
        val tolerance = inputs.profile.configuration.analytics.overspeedToleranceKmh
        if (limit != null && inputs.speedKmh > limit + tolerance + 5.0) risk += 0.15
        // Confidence attenuates certainty of the risk estimate (not the physical risk)
        risk *= (0.7 + 0.3 * inputs.confidence.overall)
        if (inputs.profile.profileType == com.roadcopilot.profile.ProfileType.DEFENSIVE) risk *= 1.12
        if (inputs.hourOfDay in 22..23 || inputs.hourOfDay in 0..5) risk += 0.04
        risk = (risk / 1.35).coerceIn(0.0, 1.0)
        val riskLevel = when {
            risk >= 0.72 -> ContextRiskLevel.HIGH
            risk >= 0.48 -> ContextRiskLevel.ELEVATED
            risk >= 0.24 -> ContextRiskLevel.MODERATE
            else -> ContextRiskLevel.LOW
        }
        // Situation classification with priorities.
        val situation: DrivingSituationType = when {
            env.hazards.any { it.type == EnvironmentalHazardType.FOG || it.type == EnvironmentalHazardType.REDUCED_VISIBILITY } -> DrivingSituationType.LOW_VISIBILITY_RISK
            env.hazards.any { it.type == EnvironmentalHazardType.ICE_POSSIBLE } -> DrivingSituationType.WET_OR_ICY_RISK
            env.hazards.any { it.type == EnvironmentalHazardType.AQUAPLANING_RISK || it.type == EnvironmentalHazardType.WATER_ACCUMULATION || it.type == EnvironmentalHazardType.FLOOD_RISK } -> DrivingSituationType.WET_OR_ICY_RISK
            env.hazards.any { it.type == EnvironmentalHazardType.LATERAL_WIND } -> DrivingSituationType.HIGH_WIND_EXPOSURE
            (scenario.upcomingMinGradientPercent ?: scenario.gradientPercent ?: 0.0) <= -5.0 -> DrivingSituationType.APPROACHING_DESCENT
            (scenario.upcomingMaxGradientPercent ?: scenario.gradientPercent ?: 0.0) >= 5.0 && scenario.curveCount >= 2 -> DrivingSituationType.APPROACHING_CLIMB
            scenario.scenarioType == RoadScenarioType.MOUNTAIN_WINDING || scenario.scenarioType == RoadScenarioType.HAIRPIN_AFTER_DESCENT -> DrivingSituationType.MOUNTAIN_PASS
            scenario.scenarioType in setOf(RoadScenarioType.S_BEND, RoadScenarioType.REVERSE_CURVE, RoadScenarioType.CONSECUTIVE_BENDS, RoadScenarioType.MULTIPLE_CONSECUTIVE, RoadScenarioType.TIGHTENING_SEQUENCE, RoadScenarioType.OPENING_SEQUENCE, RoadScenarioType.LONG_THEN_SHARP, RoadScenarioType.SHARP_THEN_REVERSE, RoadScenarioType.HAIRPIN) -> DrivingSituationType.WINDING_ROAD
            inputs.speedKmh >= 85.0 && scenario.curveCount == 0 -> DrivingSituationType.OPEN_HIGHWAY
            inputs.speedKmh <= 45.0 && (limit ?: 50.0) <= 50.0 -> DrivingSituationType.URBAN
            else -> DrivingSituationType.RURAL_ROAD
        }
        if (situation != DrivingSituationType.WINDING_ROAD && scenario.curveCount >= 2) secondary.add(DrivingSituationType.WINDING_ROAD)
        if (situation != DrivingSituationType.MOUNTAIN_PASS && (scenario.upcomingMinGradientPercent ?: 0.0) <= -6.0) secondary.add(DrivingSituationType.APPROACHING_DESCENT)
        if (situation != DrivingSituationType.APPROACHING_CLIMB && (scenario.upcomingMaxGradientPercent ?: 0.0) >= 6.0) secondary.add(DrivingSituationType.APPROACHING_CLIMB)
        val priorities = ArrayList<String>()
        if (env.hazards.any { it.severity == "HIGH" }) priorities.add("ENVIRONMENTAL_HAZARDS")
        if (scenario.maxCategory == com.roadcopilot.curve.CurveCategory.SHARP || scenario.maxCategory == com.roadcopilot.curve.CurveCategory.VERY_SHARP) priorities.add("SHARP_CURVES")
        if (scenario.maxCategory != null && scenario.maxCategory.ordinal >= com.roadcopilot.curve.CurveCategory.MODERATE.ordinal) priorities.add("CURVE_SEQUENCE")
        if (inputs.vehicleRisks.any { it.severity == RiskSeverity.CRITICAL || it.severity == RiskSeverity.HIGH || it.severity == RiskSeverity.MODERATE }) priorities.add("VEHICLE_RISK")
        if ((scenario.upcomingMinGradientPercent ?: 0.0) <= -4.0 || (scenario.upcomingMaxGradientPercent ?: 0.0) >= 4.0) priorities.add("GRADIENT_AND_GEAR")
        priorities.add("NAVIGATION")
        val voiceBudget = when {
            riskLevel == ContextRiskLevel.HIGH -> "ELEVATED"
            riskLevel == ContextRiskLevel.LOW && inputs.profile.profileType != com.roadcopilot.profile.ProfileType.DEFENSIVE -> "LOW"
            else -> "NORMAL"
        }
        val situationPt = situationPt(situation)
        val situationEn = situationEn(situation)
        val summaryPt = "$situationPt · risco ${riskLevel.name.lowercase()} · confiança ${confidenceLabelPt(inputs.confidence.level)}" +
            if (env.weatherStatus != WeatherFreshness.FRESH) " · meteorologia ${if (env.weatherStatus == WeatherFreshness.STALE) "em cache" else "indisponível"}" else ""
        val summaryEn = "$situationEn · ${riskLevel.name.lowercase()} risk · ${confidenceLabelEn(inputs.confidence.level)} confidence" +
            if (env.weatherStatus != WeatherFreshness.FRESH) " · weather ${if (env.weatherStatus == WeatherFreshness.STALE) "cached" else "unavailable"}" else ""
        return DrivingContextSnapshot(situation, secondary.toList(), riskLevel, risk, summaryPt, summaryEn, voiceBudget, priorities.distinct(), inputs.nowMillis)
    }

    private fun situationPt(s: DrivingSituationType): String = when (s) {
        DrivingSituationType.URBAN -> "Meio urbano"; DrivingSituationType.RURAL_ROAD -> "Estrada rural"; DrivingSituationType.OPEN_HIGHWAY -> "Autoestrada / via rápida"
        DrivingSituationType.WINDING_ROAD -> "Troço sinuoso"; DrivingSituationType.MOUNTAIN_PASS -> "Estrada de montanha"; DrivingSituationType.APPROACHING_DESCENT -> "Descida a aproximar-se"
        DrivingSituationType.APPROACHING_CLIMB -> "Subida a aproximar-se"; DrivingSituationType.LOW_VISIBILITY_RISK -> "Risco de visibilidade reduzida"
        DrivingSituationType.WET_OR_ICY_RISK -> "Risco de piso molhado ou gelo"; DrivingSituationType.HIGH_WIND_EXPOSURE -> "Exposição a vento lateral forte"
    }
    private fun situationEn(s: DrivingSituationType): String = when (s) {
        DrivingSituationType.URBAN -> "Urban area"; DrivingSituationType.RURAL_ROAD -> "Rural road"; DrivingSituationType.OPEN_HIGHWAY -> "Motorway / fast road"
        DrivingSituationType.WINDING_ROAD -> "Winding road"; DrivingSituationType.MOUNTAIN_PASS -> "Mountain road"; DrivingSituationType.APPROACHING_DESCENT -> "Descent approaching"
        DrivingSituationType.APPROACHING_CLIMB -> "Climb approaching"; DrivingSituationType.LOW_VISIBILITY_RISK -> "Reduced visibility risk"
        DrivingSituationType.WET_OR_ICY_RISK -> "Wet or icy surface risk"; DrivingSituationType.HIGH_WIND_EXPOSURE -> "Strong lateral wind exposure"
    }
    private fun confidenceLabelPt(l: ConfidenceLevel): String = when (l) { ConfidenceLevel.HIGH -> "alta"; ConfidenceLevel.MEDIUM -> "média"; ConfidenceLevel.LOW -> "baixa"; ConfidenceLevel.UNKNOWN -> "desconhecida" }
    private fun confidenceLabelEn(l: ConfidenceLevel): String = when (l) { ConfidenceLevel.HIGH -> "high"; ConfidenceLevel.MEDIUM -> "medium"; ConfidenceLevel.LOW -> "low"; ConfidenceLevel.UNKNOWN -> "unknown" }
}
