package com.roadcopilot.app.intelligence

import com.roadcopilot.database.RoadCopilotDatabase
import com.roadcopilot.database.WeatherCacheEntity
import com.roadcopilot.network.JsonHttpClient
import com.roadcopilot.network.NetworkEndpoints
import com.roadcopilot.network.OpenMeteoWeatherProvider
import com.roadcopilot.network.RateLimiter
import com.roadcopilot.network.WeatherBundle
import com.roadcopilot.settings.AppSettings
import com.roadcopilot.settings.endpoints
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Local weather cache + optional Open-Meteo fetch. Fresh cached data is reused according to
 * `weatherCacheMinutes`; stale cache (up to 12 h) is returned with its original timestamp when
 * the network fetch fails or online services are disabled, so the hazard engine can label it as
 * stale. Fetches are throttled per location to avoid repeated failed network attempts.
 */
class WeatherRepository(
    private val db: RoadCopilotDatabase,
    private val httpClient: JsonHttpClient,
    private val clock: () -> Long,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()
    private val lastAttemptByCell = HashMap<String, Long>()
    private val lastProvider by lazy { OpenMeteoWeatherProvider(httpClient, NetworkEndpoints(), RateLimiter(1_100), clock) }

    private fun cellKey(latitude: Double, longitude: Double): String =
        String.format(Locale.US, "%.1f,%.1f", latitude, longitude)

    private fun cacheId(latitude: Double, longitude: Double): String = "weather:${cellKey(latitude, longitude)}"

    private fun decode(entity: WeatherCacheEntity): WeatherBundle? =
        runCatching { json.decodeFromString(WeatherBundle.serializer(), entity.bundleJson) }.getOrNull()?.let {
            it.copy(fetchedAtMillis = entity.fetchedAtMillis, source = entity.source, observedAtMillis = entity.observedAtMillis ?: it.observedAtMillis)
        }

    suspend fun getWeather(settings: AppSettings, latitude: Double, longitude: Double, forceRefresh: Boolean = false): WeatherBundle? {
        val now = clock()
        val id = cacheId(latitude, longitude)
        val cachedEntity = runCatching { db.intelligenceDao().getWeather(id) }.getOrNull()
        val cached = cachedEntity?.let { decode(it) }
        val maxAgeMs = settings.weatherCacheMinutes.coerceIn(5, 720) * 60_000L
        val cachedFresh = cached != null && now - cached.fetchedAtMillis in 0 until maxAgeMs
        if (cachedFresh && !forceRefresh) return cached
        // Weather disabled: still allow showing recently cached data with its timestamp/staleness.
        if (!settings.weatherEnabled) return cached?.takeIf { now - it.fetchedAtMillis <= USABLE_MS }
        if (!settings.onlineServicesEnabled) return cached?.takeIf { now - it.fetchedAtMillis <= USABLE_MS }
        return mutex.withLock {
            val cell = cacheId(latitude, longitude)
            val lastAttempt = lastAttemptByCell[cell]
            if (!forceRefresh && lastAttempt != null && now - lastAttempt < RETRY_BACKOFF_MS) {
                return@withLock cached?.takeIf { now - it.fetchedAtMillis <= USABLE_MS }
            }
            if (!forceRefresh && lastAttempt != null && now - lastAttempt < 30_000L) {
                return@withLock cached?.takeIf { now - it.fetchedAtMillis <= USABLE_MS }
            }
            lastAttemptByCell[cell] = now
            val endpoints = settings.endpoints
            val provider = OpenMeteoWeatherProvider(
                httpClient, endpoints.copy(weatherBaseUrl = settings.weatherBaseUrl.ifBlank { NetworkEndpoints().weatherBaseUrl }),
                RateLimiter(1_100), clock,
            )
            val result = provider.fetch(latitude, longitude).getOrNull()
            if (result != null) {
                runCatching {
                    db.intelligenceDao().upsertWeather(
                        WeatherCacheEntity(
                            id = id, latitude = latitude, longitude = longitude, fetchedAtMillis = result.fetchedAtMillis,
                            observedAtMillis = result.observedAtMillis, source = result.source, bundleJson = json.encodeToString(WeatherBundle.serializer(), result),
                        ),
                    )
                    // Keep cache bounded: remove entries older than 14 days.
                    db.intelligenceDao().deleteWeatherOlderThan(now - 14 * 86_400_000L)
                }
                result
            } else {
                cached?.takeIf { now - it.fetchedAtMillis <= USABLE_MS }
            }
        }
    }

    suspend fun latestCached(): WeatherBundle? {
        val rows = runCatching { db.intelligenceDao().getWeatherAll() }.getOrDefault(emptyList())
        return rows.firstOrNull()?.let { decode(it) }
    }

    suspend fun cachedWeather(): List<WeatherBundle> =
        runCatching { db.intelligenceDao().getWeatherAll() }.getOrDefault(emptyList()).mapNotNull { decode(it) }

    suspend fun clearCache() {
        runCatching {
            val dao = db.intelligenceDao()
            dao.getWeatherAll().forEach { dao.deleteWeather(it.id) }
        }
        lastAttemptByCell.clear()
    }

    companion object {
        const val USABLE_MS = 12 * 3_600_000L
        const val RETRY_BACKOFF_MS = 5 * 60_000L

        /** Observed/forecast conditions derived from a weather bundle, used to query road memory. */
        fun conditionsFromWeather(bundle: WeatherBundle?, nowMillis: Long): Set<String> {
            val out = LinkedHashSet<String>()
            val cal = Calendar.getInstance().apply { timeInMillis = nowMillis }
            val hour = cal.get(Calendar.HOUR_OF_DAY)
            if (hour >= 21 || hour < 6) out.add("NIGHT")
            val b = bundle ?: return out
            val code = b.weatherCode
            val currentPrecip = b.precipitationMm ?: b.rainMm ?: 0.0
            if (currentPrecip > 0.2 || com.roadcopilot.network.WeatherCodes.isRain(code)) out.add("RAIN")
            val visibility = b.visibilityMeters
            val temperature = b.temperatureC
            if (com.roadcopilot.network.WeatherCodes.isFog(code) || (visibility != null && visibility < 1_000.0)) out.add("FOG")
            if (com.roadcopilot.network.WeatherCodes.isSnow(code)) out.add("SNOW")
            if ((temperature != null && temperature <= 1.5) || com.roadcopilot.network.WeatherCodes.isFreezing(code)) out.add("COLD")
            if ((b.windGustKmh ?: 0.0) >= 50.0) out.add("WIND")
            return out
        }
    }
}
