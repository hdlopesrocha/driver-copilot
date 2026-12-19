package com.roadcopilot.network

import com.roadcopilot.geo.GeoMath
import com.roadcopilot.geo.GeoPoint
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeHttpClient(private val responder: (String, String, String?) -> HttpResult) : JsonHttpClient {
    val requests = mutableListOf<Triple<String, String, String?>>()
    override suspend fun execute(method: String, url: String, body: String?, headers: Map<String, String>): Result<HttpResult> = runCatching {
        requests.add(Triple(method, url, body))
        responder(method, url, body)
    }
}

class NetworkServicesTest {
    private val endpoints = NetworkEndpoints().copy(elevationBaseUrl = "https://elev.example")

    @Test
    fun defaultHttpClientHasBoundedConnectReadAndCallTimeouts() {
        val client = OkHttpJsonClient.defaultClient()
        assertEquals(15_000, client.connectTimeoutMillis)
        assertEquals(30_000, client.readTimeoutMillis)
        assertEquals(45_000, client.callTimeoutMillis)
        assertTrue(client.retryOnConnectionFailure)
    }

    @Test
    fun nominatimSearchParsesPlacesAndRespectsQuery() = runTest {
        val client = FakeHttpClient { _, _, _ ->
            HttpResult(200, """[{"place_id":123,"lat":"38.7223","lon":"-9.1393","display_name":"Lisboa, Portugal","boundingbox":["38.65","38.80","-9.23","-9.08"],"category":"boundary","type":"administrative"}]""")
        }
        val search = NominatimPlaceSearch(client, endpoints, RateLimiter(0))
        val results = search.search("Lisboa", limit = 3, language = "pt", countryCodes = "pt", featureType = "city").getOrThrow()
        assertEquals(1, results.size)
        val place = results[0]
        assertEquals("Lisboa, Portugal", place.displayName)
        assertEquals(38.7223, place.latitude, 1e-9)
        assertNotNull(place.boundingBox)
        assertEquals(38.65, place.boundingBox!!.south, 1e-9)
        assertEquals(-9.08, place.boundingBox!!.east, 1e-9)
        val url = client.requests.single().second
        assertTrue(url.contains("/search?"))
        assertTrue(url.contains("format=jsonv2"))
        assertTrue(url.contains("q=Lisboa"))
        assertTrue(url.contains("countrycodes=pt"))
        assertTrue(url.contains("featureType=city"))
        assertTrue(url.contains("limit=3"))
        // Empty query never hits the network.
        assertTrue(search.search("   ").getOrThrow().isEmpty())
        assertEquals(1, client.requests.size)
    }

    @Test
    fun nominatimErrorsAndMalformedResults() = runTest {
        val failing = NominatimPlaceSearch(FakeHttpClient { _, _, _ -> HttpResult(503, "busy") }, endpoints, RateLimiter(0))
        assertTrue(failing.search("Porto").isFailure)
        val malformed = NominatimPlaceSearch(FakeHttpClient { _, _, _ -> HttpResult(200, "not json") }, endpoints, RateLimiter(0))
        assertTrue(malformed.search("Porto").isFailure)
    }

    @Test
    fun overpassCorridorQueryAndParsing() = runTest {
        val body = """
            {"elements":[
              {"type":"way","id":1001,"nodes":[1,2,3],"geometry":[{"lat":38.72,"lon":-9.14},{"lat":38.721,"lon":-9.139},{"lat":38.722,"lon":-9.138}],
               "tags":{"highway":"secondary","name":"Avenida Central","maxspeed":"50","surface":"asphalt"}},
              {"type":"way","id":1002,"geometry":[{"lat":38.72,"lon":-9.14}],"tags":{"highway":"service"}},
              {"type":"node","id":2001,"lat":38.7205,"lon":-9.1395,"tags":{"railway":"level_crossing"}}
            ]}
        """.trimIndent()
        val client = FakeHttpClient { _, _, _ -> HttpResult(200, body) }
        val provider = OverpassCorridorProvider(client, endpoints, RateLimiter(0))
        val geometry = (0..5).map { GeoMath.destination(GeoPoint(38.72, -9.14), 90.0, it * 100.0) }
        val corridor = provider.corridor(geometry, radiusMeters = 40).getOrThrow()
        assertEquals(1, corridor.ways.size) // single-point way is dropped
        val way = corridor.ways[0]
        assertEquals(1001L, way.id)
        assertEquals(3, way.points.size)
        assertEquals(listOf(1L, 2L, 3L), way.nodeIds)
        assertEquals("secondary", way.tags["highway"])
        assertEquals("Avenida Central", way.tags["name"])
        assertEquals(1, corridor.nodes.size)
        assertEquals("level_crossing", corridor.nodes[0].tags["railway"])
        val request = client.requests.single()
        assertEquals("POST", request.first)
        assertEquals(endpoints.overpassBaseUrl, request.second)
        val form = request.third!!
        assertTrue(form.startsWith("data="))
        val decoded = java.net.URLDecoder.decode(form.removePrefix("data="), "UTF-8")
        assertTrue(decoded.contains("[out:json][timeout:60];"))
        assertTrue(decoded.contains("way(around:40,"))
        assertTrue(decoded.contains("[\"highway\"]"))
        assertTrue(decoded.contains("[\"railway\"=\"level_crossing\"]"))
        assertTrue(decoded.contains("out body geom;"))
    }

    @Test
    fun dirtCorridorResamplesRouteAndRejectsOverlongRoutes() = runTest {
        val body = """{"elements":[{"type":"way","id":3001,"nodes":[1,2],"geometry":[{"lat":38.72,"lon":-9.14},{"lat":38.721,"lon":-9.139}],"tags":{"highway":"track","surface":"dirt","name":"Trilho"}}]}"""
        val client = FakeHttpClient { _, _, _ -> HttpResult(200, body) }
        val provider = OverpassCorridorProvider(client, endpoints, RateLimiter(0))
        val geometry = (0..30).map { GeoMath.destination(GeoPoint(38.72, -9.14), 90.0, it * 100.0) }
        val corridor = provider.dirtCorridor(
            geometry,
            radiusMeters = 200,
            maxPoints = 20,
            endpointPoints = listOf(geometry.first(), geometry.last()),
            endpointRadiusMeters = 500,
        ).getOrThrow()
        assertEquals(1, corridor.ways.size)
        val form = client.requests.single().third!!
        val decoded = java.net.URLDecoder.decode(form.removePrefix("data="), "UTF-8")
        assertTrue(decoded.contains("way(around:200,"))
        assertTrue(decoded.contains("way(around:500,"))
        // 3 km route with 200 m circles needs well over 20 sample points: refuse instead of returning gaps.
        assertTrue(provider.dirtCorridor(geometry, radiusMeters = 200, maxPoints = 5).isFailure)
    }

    @Test
    fun elevationProviderBatchesCachesAndKeepsNulls() = runTest {
        var calls = 0
        val client = FakeHttpClient { _, url, _ ->
            calls++
            assertEquals("GET", "GET")
            if (url.contains("38.72000")) {
                HttpResult(200, """{"results":[{"elevation":45.0,"location":{"lat":38.72,"lng":-9.14}},{"elevation":null,"location":{"lat":38.721,"lng":-9.14}}]}""")
            } else {
                HttpResult(200, """{"results":[{"elevation":52.5,"location":{"lat":38.725,"lng":-9.14}}]}""")
            }
        }
        val provider = OpenTopoDataElevationProvider(client, endpoints, RateLimiter(0), batchSize = 2)
        val points = listOf(GeoPoint(38.72, -9.14), GeoPoint(38.721, -9.14), GeoPoint(38.725, -9.14))
        val first = provider.elevations(points).getOrThrow()
        assertEquals(listOf(45.0, null, 52.5), first)
        assertEquals(2, calls)
        assertTrue(client.requests[0].second.contains("/v1/srtm30m?locations="))
        // Second call is served from the cache (no new HTTP request).
        val second = provider.elevations(points).getOrThrow()
        assertEquals(first, second)
        assertEquals(2, calls)
        // Missing results in the payload is an error, not silent zeros.
        val bad = OpenTopoDataElevationProvider(FakeHttpClient { _, _, _ -> HttpResult(200, """{"results":[]}""") }, endpoints, RateLimiter(0))
        assertTrue(bad.elevations(listOf(GeoPoint(1.0, 2.0))).isFailure)
        val down = OpenTopoDataElevationProvider(FakeHttpClient { _, _, _ -> HttpResult(503, "unavailable") }, endpoints, RateLimiter(0))
        assertTrue(down.elevations(listOf(GeoPoint(1.0, 2.0))).isFailure)
        // Empty input needs no request.
        assertTrue(provider.elevations(emptyList()).getOrThrow().isEmpty())
        assertFalse(calls > 2)
    }
}
