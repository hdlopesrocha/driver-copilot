package com.roadcopilot.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class HttpResult(val code: Int, val body: String, val headers: Map<String, String> = emptyMap()) {
    val isSuccessful: Boolean get() = code in 200..299
}

/** Minimal HTTP abstraction so every network client is testable without a real server. */
interface JsonHttpClient {
    suspend fun execute(
        method: String,
        url: String,
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): Result<HttpResult>
}

/**
 * Network endpoints. Defaults point to public, rate-limited community/demo services and are
 * configurable in settings. Production deployments should use self-hosted or commercial endpoints.
 */
data class NetworkEndpoints(
    val osrmBaseUrl: String = "https://router.project-osrm.org",
    val valhallaBaseUrl: String = "https://valhalla1.openstreetmap.de",
    val nominatimBaseUrl: String = "https://nominatim.openstreetmap.org",
    val overpassBaseUrl: String = "https://overpass-api.de/api/interpreter",
    val elevationBaseUrl: String = "https://api.opentopodata.org",
    val elevationDataset: String = "srtm30m",
    val mapStyleUrl: String = "https://tiles.openfreemap.org/styles/liberty",
    val weatherBaseUrl: String = "https://api.open-meteo.com",
) {
    companion object {
        /** Unique User-Agent naming the app; required by OSM services. No browser impersonation. */
        const val USER_AGENT = "RoadCopilot/1.0 (Android; com.roadcopilot.app)"
    }
}

/** Ensures a minimum interval between calls to community services (Nominatim, Overpass, OSRM...). */
class RateLimiter(
    private val minIntervalMillis: Long,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val mutex = Mutex()
    private var lastCallAt: Long? = null

    suspend fun acquire() {
        mutex.withLock {
            val now = clock()
            val last = lastCallAt
            if (last != null) {
                val wait = minIntervalMillis - (now - last)
                if (wait > 0) delay(wait)
            }
            lastCallAt = clock()
        }
    }
}

class OkHttpJsonClient(
    private val client: OkHttpClient = defaultClient(),
    private val userAgent: String = NetworkEndpoints.USER_AGENT,
) : JsonHttpClient {
    override suspend fun execute(method: String, url: String, body: String?, headers: Map<String, String>): Result<HttpResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val builder = Request.Builder().url(url).header("User-Agent", userAgent).header("Accept", "application/json")
                headers.forEach { (k, v) -> builder.header(k, v) }
                when (method.uppercase()) {
                    "GET" -> builder.get()
                    "POST" -> builder.post((body ?: "").toRequestBody("application/json; charset=utf-8".toMediaType()))
                    else -> error("Unsupported HTTP method $method")
                }
                client.newCall(builder.build()).execute().use { response ->
                    val text = response.body?.string() ?: ""
                    val map = response.headers.names().associateWith { response.header(it) ?: "" }
                    HttpResult(response.code, text, map)
                }
            }
        }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
