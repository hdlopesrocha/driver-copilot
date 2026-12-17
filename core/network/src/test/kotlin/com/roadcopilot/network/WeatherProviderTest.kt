package com.roadcopilot.network

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class WeatherProviderTest {
    private val now = Instant.parse("2026-01-15T12:00:00Z").toEpochMilli()

    private val fullBody = """
        {
          "current": {
            "time": "2026-01-15T12:00", "temperature_2m": -1.5, "relative_humidity_2m": 92,
            "precipitation": 1.2, "rain": 0.4, "weather_code": 45, "cloud_cover": 100,
            "wind_speed_10m": 38.0, "wind_direction_10m": 270, "wind_gusts_10m": 62.0, "pressure_msl": 1005
          },
          "hourly": {
            "time": ["2026-01-15T12:00", "2026-01-15T13:00", "2026-01-15T16:00", "2026-01-16T02:00"],
            "temperature_2m": [-1.5, -2.0, -3.0, 5.0],
            "precipitation": [1.2, 2.5, 4.0, 0.0],
            "weather_code": [45, 71, 95, 3],
            "visibility": [600, 400, 200, 5000],
            "wind_speed_10m": [38, 42, 35, 10],
            "wind_gusts_10m": [62, 75, 55, 15],
            "wind_direction_10m": [270, 280, 260, 90]
          }
        }
    """.trimIndent()

    @Test
    fun openMeteoParsesCurrentHourlyAndWarnings() = runTest {
        val client = FakeHttpClient { _, _, _ -> HttpResult(200, fullBody) }
        val endpoints = NetworkEndpoints(weatherBaseUrl = "https://weather.example/")
        val provider = OpenMeteoWeatherProvider(client, endpoints, RateLimiter(0)) { now }
        val bundle = provider.fetch(38.7223, -9.1393, "pt").getOrThrow()
        assertEquals("Open-Meteo", bundle.source)
        assertEquals(now, bundle.fetchedAtMillis)
        assertEquals(now, bundle.observedAtMillis)
        assertEquals(-1.5, bundle.temperatureC!!, 1e-9)
        assertEquals(92.0, bundle.humidityPercent!!, 1e-9)
        assertEquals(1.2, bundle.precipitationMm!!, 1e-9)
        assertEquals(38.0, bundle.windSpeedKmh!!, 1e-9)
        assertEquals(62.0, bundle.windGustKmh!!, 1e-9)
        assertEquals(270.0, bundle.windDirectionDeg!!, 1e-9)
        assertEquals(45, bundle.weatherCode)
        assertEquals(600.0, bundle.visibilityMeters!!, 1e-9)
        assertEquals(4, bundle.hourly.size)
        val h1 = bundle.hourly[1]
        assertEquals(now + 3_600_000L, h1.timestampMillis)
        assertEquals(-2.0, h1.temperatureC!!, 1e-9)
        assertEquals(71, h1.weatherCode)
        assertEquals(400.0, h1.visibilityMeters!!, 1e-9)
        assertEquals(75.0, h1.windGustKmh!!, 1e-9)
        assertTrue(bundle.warnings.any { it.title.contains("Visibilidade") })
        assertTrue(bundle.warnings.any { it.title.contains("adversas") })
        assertTrue(bundle.warnings.any { it.title.contains("gelo") })
        val request = client.requests.single()
        assertEquals("GET", request.first)
        assertTrue(request.second.startsWith("https://weather.example/v1/forecast?latitude=38.7223&longitude=-9.1393"))
        assertTrue(request.second.contains("wind_speed_unit=kmh"))
        assertTrue(request.second.contains("timezone=UTC"))
        assertTrue(request.second.contains("visibility"))
    }

    @Test
    fun missingFieldsStayNullAndNeverInventObservations() = runTest {
        val body = """{"current":{"time":"2026-01-15T12:00"},"hourly":{"time":["2026-01-15T12:00"],"temperature_2m":[null],"visibility":[null]}}"""
        val client = FakeHttpClient { _, _, _ -> HttpResult(200, body) }
        val provider = OpenMeteoWeatherProvider(client, NetworkEndpoints(), RateLimiter(0)) { now }
        val bundle = provider.fetch(38.7, -9.1).getOrThrow()
        assertNull(bundle.temperatureC)
        assertNull(bundle.humidityPercent)
        assertNull(bundle.precipitationMm)
        assertNull(bundle.windSpeedKmh)
        assertNull(bundle.visibilityMeters)
        assertNull(bundle.weatherCode)
        assertEquals(1, bundle.hourly.size)
        assertNull(bundle.hourly[0].temperatureC)
        assertTrue(bundle.warnings.isEmpty())
    }

    @Test
    fun httpErrorsAndMalformedJsonFail() = runTest {
        val failing = OpenMeteoWeatherProvider(FakeHttpClient { _, _, _ -> HttpResult(503, "busy") }, NetworkEndpoints(), RateLimiter(0)) { now }
        assertTrue(failing.fetch(38.7, -9.1).isFailure)
        val malformed = OpenMeteoWeatherProvider(FakeHttpClient { _, _, _ -> HttpResult(200, "<html>not json</html>") }, NetworkEndpoints(), RateLimiter(0)) { now }
        assertTrue(malformed.fetch(38.7, -9.1).isFailure)
    }

    @Test
    fun weatherCodeClassification() {
        assertTrue(WeatherCodes.isFog(45)); assertTrue(WeatherCodes.isFog(48))
        assertFalse(WeatherCodes.isFog(3))
        assertTrue(WeatherCodes.isRain(63)); assertTrue(WeatherCodes.isRain(81))
        assertTrue(WeatherCodes.isSnow(71)); assertTrue(WeatherCodes.isSnow(86))
        assertTrue(WeatherCodes.isFreezing(56)); assertTrue(WeatherCodes.isFreezing(66))
        assertTrue(WeatherCodes.isThunder(95)); assertTrue(WeatherCodes.isThunder(99))
        assertEquals("Nevoeiro", WeatherCodes.descriptionPt(45))
        assertNotNull(WeatherCodes.descriptionPt(123))
    }
}
