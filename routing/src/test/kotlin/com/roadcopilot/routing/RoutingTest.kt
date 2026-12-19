package com.roadcopilot.routing

import com.roadcopilot.geo.GeoPoint
import com.roadcopilot.network.HttpResult
import com.roadcopilot.network.JsonHttpClient
import com.roadcopilot.network.NetworkEndpoints
import com.roadcopilot.network.RateLimiter
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class RoutingFakeClient(private val handler: (String, String, String?) -> HttpResult) : JsonHttpClient {
    val calls = mutableListOf<Triple<String, String, String?>>()
    override suspend fun execute(method: String, url: String, body: String?, headers: Map<String, String>): Result<HttpResult> = runCatching {
        calls.add(Triple(method, url, body))
        handler(method, url, body)
    }
}

class RoutingTest {
    private val origin = GeoPoint(38.72, -9.14)
    private val destination = GeoPoint(38.73, -9.13)
    private val request = RouteRequest(origin, destination, language = "pt-PT")

    private val osrmFixture = """
        {"code":"Ok","routes":[
          {"distance":1234.5,"duration":95.0,
           "geometry":{"coordinates":[[-9.14,38.72],[-9.135,38.725],[-9.13,38.73]]},
           "legs":[{"steps":[
             {"distance":200.0,"duration":15.0,"name":"Rua A","geometry":{"coordinates":[[-9.14,38.72],[-9.139,38.721]]},
              "maneuver":{"type":"depart","modifier":"right"}},
             {"distance":834.5,"duration":60.0,"name":"Rua B","geometry":{"coordinates":[[-9.139,38.721],[-9.135,38.725]]},
              "maneuver":{"type":"turn","modifier":"left"}},
             {"distance":200.0,"duration":20.0,"name":"","geometry":{"coordinates":[[-9.135,38.725],[-9.13,38.73]]},
              "maneuver":{"type":"roundabout","modifier":"right","exit":2}},
             {"distance":0.0,"duration":0.0,"name":"","geometry":{"coordinates":[[-9.13,38.73]]},
              "maneuver":{"type":"arrive","modifier":"left"}}
           ]}]},
          {"distance":1500.0,"duration":110.0,
           "geometry":{"coordinates":[[-9.14,38.72],[-9.12,38.725],[-9.13,38.73]]},
           "legs":[{"steps":[{"distance":1500.0,"duration":110.0,"name":"Rua C","geometry":{"coordinates":[[-9.14,38.72],[-9.13,38.73]]},
              "maneuver":{"type":"depart","modifier":"straight"}}]}]}
        ]}
    """.trimIndent()

    @Test
    fun osrmResponseParsingProducesStepsAlternativesAndInstructions() {
        val provider = OsrmRoutingProvider(RoutingFakeClient { _, _, _ -> HttpResult(200, osrmFixture) }, NetworkEndpoints(), RateLimiter(0))
        val response = provider.parseResponse(osrmFixture, request, avoidTolls = false, avoidHighways = false)
        assertEquals("osrm", response.providerId)
        assertEquals(1, response.alternatives.size)
        val route = response.primary
        assertEquals(1234.5, route.distanceMeters, 1e-9)
        assertEquals(95.0, route.durationSeconds, 1e-9)
        assertEquals(3, route.geometry.size)
        assertEquals(GeoPoint(38.72, -9.14), route.geometry.first())
        assertEquals(4, route.steps.size)
        val s0 = route.steps[0]
        assertEquals(ManeuverType.DEPART, s0.maneuverType)
        assertEquals("Siga pela Rua A", s0.instruction)
        assertEquals(0.0, s0.startOffsetMeters, 1e-9)
        assertEquals(200.0, s0.endOffsetMeters, 1e-9)
        val s1 = route.steps[1]
        assertEquals(ManeuverType.TURN, s1.maneuverType)
        assertEquals(ManeuverModifier.LEFT, s1.modifier)
        assertEquals("Vire à esquerda na Rua B", s1.instruction)
        assertEquals(200.0, s1.startOffsetMeters, 1e-9)
        assertEquals(1034.5, s1.endOffsetMeters, 1e-9)
        val s2 = route.steps[2]
        assertEquals(ManeuverType.ROUNDABOUT, s2.maneuverType)
        assertEquals(2, s2.exitNumber)
        assertEquals("Na rotunda, saia na 2.ª saída", s2.instruction)
        assertNull(s2.roadName)
        val s3 = route.steps[3]
        assertEquals(ManeuverType.ARRIVE, s3.maneuverType)
        assertEquals("Chegou ao destino", s3.instruction)
        assertEquals("Rua C", response.alternatives[0].steps[0].roadName)
        // English requests produce English instructions.
        val english = provider.parseResponse(osrmFixture, request.copy(language = "en"), false, false)
        assertEquals("Turn left onto Rua B", english.primary.steps[1].instruction)
        assertEquals("At the roundabout, take the 2nd exit", english.primary.steps[2].instruction)
    }

    @Test
    fun osrmErrorsAreReported() {
        val provider = OsrmRoutingProvider(RoutingFakeClient { _, _, _ -> HttpResult(200, "") }, NetworkEndpoints(), RateLimiter(0))
        val error = runCatching { provider.parseResponse("""{"code":"NoRoute","message":"Impossible route"}""", request, false, false) }.exceptionOrNull()
        assertTrue(error != null && error.message!!.contains("Impossible route"))
        assertTrue(runCatching { provider.parseResponse("""{"code":"Ok","routes":[]}""", request, false, false) }.isFailure)
    }

    @Test
    fun osrmRequestUrlAndExcludeFallback() = runTest {
        val endpoints = NetworkEndpoints(osrmBaseUrl = "https://osrm.example")
        val client = RoutingFakeClient { _, url, _ ->
            if (url.contains("exclude=")) HttpResult(400, """{"code":"InvalidQuery","message":"exclude not implemented"}""") else HttpResult(200, osrmFixture)
        }
        val provider = OsrmRoutingProvider(client, endpoints, RateLimiter(0))
        val response = provider.route(request.copy(avoidTolls = true, avoidHighways = true, alternatives = false)).getOrThrow()
        assertEquals(2, client.calls.size)
        val firstUrl = client.calls[0].second
        assertTrue(firstUrl.startsWith("https://osrm.example/route/v1/driving/-9.140000,38.720000;-9.130000,38.730000?"))
        assertTrue(firstUrl.contains("overview=full"))
        assertTrue(firstUrl.contains("geometries=geojson"))
        assertTrue(firstUrl.contains("steps=true"))
        assertTrue(firstUrl.contains("alternatives=false"))
        assertTrue(firstUrl.contains("exclude=motorway,toll"))
        val secondUrl = client.calls[1].second
        assertFalse(secondUrl.contains("exclude="))
        // Preferences could not be applied by this server, which is reported honestly on the route.
        assertFalse(response.primary.avoidTolls)
        assertFalse(response.primary.avoidHighways)
    }

    private val valhallaFixture = """
        {"trip":{"status":0,"units":"kilometers","summary":{"length":1.234,"time":95.0},
          "legs":[{"shape":"__hzhA~pzlPowHowHowHowH","maneuvers":[
            {"type":1,"instruction":"Siga para leste.","length":0.2,"time":15.0,"begin_shape_index":0,"end_shape_index":1,"street_names":["Rua A"]},
            {"type":15,"length":1.034,"time":80.0,"begin_shape_index":1,"end_shape_index":2,"street_names":["Rua B"]}
          ]}]}}
    """.trimIndent()

    @Test
    fun valhallaResponseParsingAndPolylineDecoding() {
        val provider = ValhallaRoutingProvider(RoutingFakeClient { _, _, _ -> HttpResult(200, valhallaFixture) }, NetworkEndpoints(), RateLimiter(0))
        val response = provider.parseResponse(valhallaFixture, request)
        val route = response.primary
        assertEquals("valhalla", route.providerId)
        assertEquals(1234.0, route.distanceMeters, 1.0)
        assertEquals(95.0, route.durationSeconds, 1e-9)
        assertEquals(3, route.geometry.size)
        assertEquals(38.72, route.geometry[0].latitude, 1e-5)
        assertEquals(-9.14, route.geometry[0].longitude, 1e-5)
        assertEquals(38.725, route.geometry[1].latitude, 1e-5)
        assertEquals(-9.13, route.geometry[2].longitude, 1e-5)
        assertEquals(2, route.steps.size)
        assertEquals(ManeuverType.DEPART, route.steps[0].maneuverType)
        assertEquals("Siga para leste.", route.steps[0].instruction)
        assertEquals(200.0, route.steps[0].distanceMeters, 1e-6)
        assertEquals(2, route.steps[0].geometry.size)
        assertEquals(ManeuverType.TURN, route.steps[1].maneuverType)
        assertEquals(ManeuverModifier.LEFT, route.steps[1].modifier)
        assertEquals(200.0, route.steps[1].startOffsetMeters, 1e-6)
        assertEquals(1234.0, route.steps[1].endOffsetMeters, 1e-6)
        // Missing instruction falls back to localized generation.
        assertEquals("Vire à esquerda na Rua B", route.steps[1].instruction)
        // Error status is surfaced.
        assertTrue(runCatching { provider.parseResponse("""{"trip":{"status":1,"error":"No path"},"error":"No path"}""", request) }.isFailure)
    }

    @Test
    fun valhallaRequestUsesCostingOptionsAndLocalizedDirections() = runTest {
        val endpoints = NetworkEndpoints(valhallaBaseUrl = "https://valhalla.example")
        val client = RoutingFakeClient { _, _, _ -> HttpResult(200, valhallaFixture) }
        val provider = ValhallaRoutingProvider(client, endpoints, RateLimiter(0))
        provider.route(request.copy(avoidTolls = true, avoidHighways = true, avoidUnpaved = true)).getOrThrow()
        val call = client.calls.single()
        assertEquals("POST", call.first)
        assertEquals("https://valhalla.example/route", call.second)
        val body = call.third!!
        assertTrue(body.contains("\"costing\":\"auto\""))
        assertTrue(body.contains("\"use_tolls\":0"))
        assertTrue(body.contains("\"use_highways\":0"))
        assertTrue(body.contains("\"use_tracks\":0"))
        assertTrue(body.contains("\"language\":\"pt-PT\""))
        assertTrue(body.contains("\"lat\":38.720000"))
        // English request body.
        provider.route(request.copy(language = "en-GB")).getOrThrow()
        assertTrue(client.calls[1].third!!.contains("\"language\":\"en-US\""))
    }

    @Test
    fun incompleteGeometryAndMalformedProviderResponsesFailExplicitly() {
        val provider = OsrmRoutingProvider(RoutingFakeClient { _, _, _ -> HttpResult(200, "") }, NetworkEndpoints(), RateLimiter(0))
        // OSRM route without geometry or with a single point is rejected instead of producing an unusable route.
        assertTrue(runCatching {
            provider.parseResponse("""{"code":"Ok","routes":[{"distance":100,"duration":10,"geometry":{"coordinates":[]},"legs":[]}]}""", request, false, false)
        }.isFailure)
        assertTrue(runCatching {
            provider.parseResponse("""{"code":"Ok","routes":[{"distance":100,"duration":10,"geometry":{"coordinates":[[-9.14,38.72]]},"legs":[]}]}""", request, false, false)
        }.isFailure)
        assertTrue(runCatching {
            provider.parseResponse("""{"code":"Ok","routes":[]}""", request, false, false)
        }.isFailure)
        assertTrue(runCatching { provider.parseResponse("not json", request, false, false) }.isFailure)

        val valhalla = ValhallaRoutingProvider(RoutingFakeClient { _, _, _ -> HttpResult(200, "") }, NetworkEndpoints(), RateLimiter(0))
        // Valhalla route with no usable geometry is rejected explicitly.
        assertTrue(runCatching {
            valhalla.parseResponse(
                """{"trip":{"status":0,"summary":{"length":0.1,"time":10},"legs":[{"shape":"","maneuvers":[]}]}}""",
                request,
            )
        }.isFailure)
        assertTrue(runCatching {
            valhalla.parseResponse("""{"trip":{"status":0,"summary":{"length":0.1,"time":10},"legs":[]}}""", request)
        }.isFailure)
        assertTrue(runCatching { valhalla.parseResponse("not json", request) }.isFailure)
        val httpFailure = OsrmRoutingProvider(RoutingFakeClient { _, _, _ -> HttpResult(503, "busy") }, NetworkEndpoints(), RateLimiter(0))
        runTest { assertTrue(httpFailure.route(request).isFailure) }
        val valhallaFailure = ValhallaRoutingProvider(RoutingFakeClient { _, _, _ -> HttpResult(500, "busy") }, NetworkEndpoints(), RateLimiter(0))
        runTest { assertTrue(valhallaFailure.route(request).isFailure) }
    }

    @Test
    fun maneuverInstructionGeneration() {
        assertEquals("Vire à direita na Estrada Nacional", ManeuverTextGenerator.generate(ManeuverType.TURN, ManeuverModifier.RIGHT, "Estrada Nacional", language = "pt-PT"))
        assertEquals("Turn right onto Estrada Nacional", ManeuverTextGenerator.generate(ManeuverType.TURN, ManeuverModifier.RIGHT, "Estrada Nacional", language = "en"))
        assertEquals("Mantenha-se ligeiramente à esquerda", ManeuverTextGenerator.generate(ManeuverType.CONTINUE, ManeuverModifier.SLIGHT_LEFT, null, language = "pt-PT"))
        assertEquals("Keep slightly right", ManeuverTextGenerator.generate(ManeuverType.CONTINUE, ManeuverModifier.SLIGHT_RIGHT, null, language = "en"))
        assertEquals("Na rotunda, saia na 3.ª saída", ManeuverTextGenerator.generate(ManeuverType.ROUNDABOUT, ManeuverModifier.UNKNOWN, null, exitNumber = 3, language = "pt-PT"))
        assertEquals("At the roundabout, take the 3rd exit", ManeuverTextGenerator.generate(ManeuverType.ROUNDABOUT, ManeuverModifier.UNKNOWN, null, exitNumber = 3, language = "en"))
        assertEquals("At the roundabout, take the 11th exit", ManeuverTextGenerator.generate(ManeuverType.ROUNDABOUT, ManeuverModifier.UNKNOWN, null, exitNumber = 11, language = "en"))
        assertEquals("Take the ramp onto A1", ManeuverTextGenerator.generate(ManeuverType.ON_RAMP, ManeuverModifier.STRAIGHT, "A1", language = "en"))
        assertEquals("Chegou ao destino", ManeuverTextGenerator.generate(ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, null, language = "pt"))
        assertEquals("You have arrived at your destination", ManeuverTextGenerator.generate(ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, null, language = "en"))
        // Valhalla type mapping
        assertEquals(ManeuverType.TURN to ManeuverModifier.LEFT, ValhallaRoutingProvider.mapValhallaManeuver(15))
        assertEquals(ManeuverType.ROUNDABOUT to ManeuverModifier.UNKNOWN, ValhallaRoutingProvider.mapValhallaManeuver(26))
        assertEquals(ManeuverType.ARRIVE to ManeuverModifier.STRAIGHT, ValhallaRoutingProvider.mapValhallaManeuver(4))
        // OSRM mapping
        assertEquals(ManeuverType.ROUNDABOUT to ManeuverModifier.RIGHT, OsrmRoutingProvider.mapOsrmManeuver("roundabout", "right"))
        assertEquals(ManeuverType.U_TURN to ManeuverModifier.U_TURN, OsrmRoutingProvider.mapOsrmManeuver("continue", "uturn"))
        assertEquals(ManeuverType.TURN to ManeuverModifier.SHARP_LEFT, OsrmRoutingProvider.mapOsrmManeuver("turn", "sharp left"))
    }

    @Test
    fun polylineDecoding() {
        val decoded = PolylineCodec.decode("__hzhA~pzlPowHowHowHowH", 6)
        assertEquals(3, decoded.size)
        assertEquals(38.72, decoded[0].latitude, 1e-5)
        assertEquals(-9.14, decoded[0].longitude, 1e-5)
        assertEquals(38.73, decoded[2].latitude, 1e-5)
        assertTrue(PolylineCodec.decode("", 6).isEmpty())
    }
}
