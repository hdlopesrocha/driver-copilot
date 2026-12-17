package com.roadcopilot.network

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

enum class WeatherEvidence { OBSERVED, FORECAST, INFERRED, UNKNOWN }

@Serializable
data class HourlyForecastPoint(
    val timestampMillis: Long,
    val temperatureC: Double? = null,
    val precipitationMm: Double? = null,
    val weatherCode: Int? = null,
    val visibilityMeters: Double? = null,
    val windSpeedKmh: Double? = null,
    val windGustKmh: Double? = null,
    val windDirectionDeg: Double? = null,
)

@Serializable
data class WeatherWarning(val title: String, val description: String, val severity: String)

/** Normalized weather bundle. Missing values remain null; a forecast is never presented as an observation. */
@Serializable
data class WeatherBundle(
    val latitude: Double,
    val longitude: Double,
    val observedAtMillis: Long?,
    val fetchedAtMillis: Long,
    val source: String,
    val temperatureC: Double? = null,
    val apparentTemperatureC: Double? = null,
    val humidityPercent: Double? = null,
    val precipitationMm: Double? = null,
    val rainMm: Double? = null,
    val windSpeedKmh: Double? = null,
    val windGustKmh: Double? = null,
    val windDirectionDeg: Double? = null,
    val visibilityMeters: Double? = null,
    val weatherCode: Int? = null,
    val cloudCoverPercent: Double? = null,
    val pressureHpa: Double? = null,
    val hourly: List<HourlyForecastPoint> = emptyList(),
    val warnings: List<WeatherWarning> = emptyList(),
) {
    fun observedAtTimestamp(nowMillis: Long): Long = observedAtMillis ?: fetchedAtMillis.coerceAtMost(nowMillis)
}

interface WeatherProvider {
    suspend fun fetch(latitude: Double, longitude: Double, language: String = "pt"): Result<WeatherBundle>
}

object WeatherCodes {
    fun isFog(code: Int?): Boolean = code == 45 || code == 48
    fun isRain(code: Int?): Boolean = code != null && (code in 51..67 || code in 80..82)
    fun isSnow(code: Int?): Boolean = code != null && (code in 71..77 || code == 85 || code == 86)
    fun isThunder(code: Int?): Boolean = code != null && code >= 95
    fun isFreezing(code: Int?): Boolean = code != null && (code in 56..57 || code == 66 || code == 77 || code == 85 || code == 86)
    fun descriptionPt(code: Int?): String = when (code) {
        null -> "Desconhecido"
        0 -> "Céu limpo"; 1, 2 -> "Parcialmente nublado"; 3 -> "Nublado"
        45, 48 -> "Nevoeiro"; 51, 53, 55 -> "Chuvisco"; 56, 57 -> "Chuvisco gelado"
        61, 63, 65 -> "Chuva"; 66, 67 -> "Chuva gelada"; 71, 73, 75 -> "Neve"; 77 -> "Grãos de neve"
        80, 81, 82 -> "Aguaceiros"; 85, 86 -> "Aguaceiros de neve"; 95, 96, 99 -> "Trovoada"
        else -> "Código $code"
    }
}

/**
 * Open-Meteo-compatible forecast client (keyless; configurable endpoint). Requests current conditions
 * and hourly forecast for the current UTC day. The response is parsed defensively; missing fields
 * remain null and no observation is invented.
 */
class OpenMeteoWeatherProvider(
    private val client: JsonHttpClient,
    private val endpoints: NetworkEndpoints = NetworkEndpoints(),
    private val rateLimiter: RateLimiter = RateLimiter(1_100),
    private val clock: () -> Long = { System.currentTimeMillis() },
) : WeatherProvider {
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; isLenient = true }

    override suspend fun fetch(latitude: Double, longitude: Double, language: String): Result<WeatherBundle> = runCatching {
        rateLimiter.acquire()
        val url = endpoints.weatherBaseUrl.trimEnd('/') + "/v1/forecast?latitude=" + String.format(Locale.US, "%.4f", latitude) +
            "&longitude=" + String.format(Locale.US, "%.4f", longitude) +
            "&current=temperature_2m,relative_humidity_2m,precipitation,rain,weather_code,cloud_cover,wind_speed_10m,wind_direction_10m,wind_gusts_10m,pressure_msl" +
            "&hourly=temperature_2m,precipitation,weather_code,visibility,wind_speed_10m,wind_gusts_10m,wind_direction_10m&forecast_days=1&timezone=UTC&wind_speed_unit=kmh"
        val response = client.execute("GET", url).getOrThrow()
        if (!response.isSuccessful) error("Serviço meteorológico HTTP ${response.code}")
        parse(response.body, latitude, longitude)
    }

    internal fun parse(body: String, latitude: Double, longitude: Double): WeatherBundle {
        val root = json.parseToJsonElement(body).jsonObject
        fun obj(name: String) = root[name] as? kotlinx.serialization.json.JsonObject
        fun num(o: kotlinx.serialization.json.JsonObject?, key: String): Double? = (o?.get(key) as? kotlinx.serialization.json.JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
        fun int(o: kotlinx.serialization.json.JsonObject?, key: String): Int? = num(o, key)?.roundToInt()
        val now = clock()
        val current = obj("current")
        val currentTime = (current?.get("time") as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
        val hourly = obj("hourly")
        val times = (hourly?.get("time") as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull }.orEmpty()
        fun series(key: String): List<Double?> = (hourly?.get(key) as? kotlinx.serialization.json.JsonArray)?.map { (it as? kotlinx.serialization.json.JsonPrimitive)?.doubleOrNull } ?: emptyList()
        val temps = series("temperature_2m"); val precip = series("precipitation"); val codes = (hourly?.get("weather_code") as? kotlinx.serialization.json.JsonArray)?.map { (it as? kotlinx.serialization.json.JsonPrimitive)?.doubleOrNull?.roundToInt() } ?: emptyList()
        val vis = series("visibility"); val wind = series("wind_speed_10m"); val gust = series("wind_gusts_10m"); val windDir = series("wind_direction_10m")
        val points = times.mapIndexed { i, t ->
            HourlyForecastPoint(
                timestampMillis = parseIsoTime(t, now), temperatureC = temps.getOrNull(i), precipitationMm = precip.getOrNull(i), weatherCode = codes.getOrNull(i),
                visibilityMeters = vis.getOrNull(i), windSpeedKmh = wind.getOrNull(i), windGustKmh = gust.getOrNull(i), windDirectionDeg = windDir.getOrNull(i),
            )
        }
        // Use the hourly visibility for the current hour as an estimate when current visibility is not provided by the API.
        val currentHour = points.minByOrNull { kotlin.math.abs(it.timestampMillis - (currentTime?.let { parseIsoTime(it, now) } ?: now)) }
        val warnings = ArrayList<WeatherWarning>()
        val forecastWindow = points.filter { it.timestampMillis in now..(now + 8 * 3_600_000L) }
        if (forecastWindow.any { (it.visibilityMeters ?: 10_000.0) < 1_000.0 || WeatherCodes.isFog(it.weatherCode) }) {
            warnings.add(WeatherWarning("Visibilidade reduzida prevista", "São esperadas condições de nevoeiro ou visibilidade reduzida nas próximas horas.", "MEDIUM"))
        }
        if (forecastWindow.any { WeatherCodes.isThunder(it.weatherCode) || (it.windGustKmh ?: 0.0) >= 70.0 }) {
            warnings.add(WeatherWarning("Condições adversas previstas", "Trovoada ou rajadas fortes previstas nas próximas horas.", "HIGH"))
        }
        if (forecastWindow.any { (it.temperatureC ?: 10.0) <= 1.0 && ((it.precipitationMm ?: 0.0) > 0.0 || WeatherCodes.isFreezing(it.weatherCode) || WeatherCodes.isSnow(it.weatherCode)) }) {
            warnings.add(WeatherWarning("Risco de gelo ou neve previsto", "Temperaturas próximas ou abaixo de zero com precipitação prevista.", "HIGH"))
        }
        return WeatherBundle(
            latitude = latitude, longitude = longitude, observedAtMillis = currentTime?.let { parseIsoTime(it, now) }, fetchedAtMillis = now,
            source = "Open-Meteo", temperatureC = num(current, "temperature_2m"), humidityPercent = num(current, "relative_humidity_2m"),
            precipitationMm = num(current, "precipitation"), rainMm = num(current, "rain"), windSpeedKmh = num(current, "wind_speed_10m"),
            windGustKmh = num(current, "wind_gusts_10m"), windDirectionDeg = num(current, "wind_direction_10m"),
            visibilityMeters = currentHour?.visibilityMeters, weatherCode = int(current, "weather_code"), cloudCoverPercent = num(current, "cloud_cover"),
            pressureHpa = num(current, "pressure_msl"), hourly = points, warnings = warnings,
        )
    }

    private fun parseIsoTime(text: String, fallbackNow: Long): Long {
        return runCatching {
            if (text.length <= 10) LocalDate.parse(text).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            else LocalDateTime.parse(text, DateTimeFormatter.ISO_LOCAL_DATE_TIME).toInstant(ZoneOffset.UTC).toEpochMilli()
        }.getOrElse { fallbackNow }
    }
}
