package com.roadcopilot.routing

import com.roadcopilot.vehicle.BikeType
import com.roadcopilot.vehicle.VehicleCatalog
import com.roadcopilot.vehicle.VehicleConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteFeaturesTest {
    @Test
    fun routePolicyAdaptsProfileAndAvoidFlagsToVehicle() {
        val car = VehicleConfig()
        val golf = VehicleConfig(vehicleType = com.roadcopilot.vehicle.VehicleType.CAR)
        val roadBike = VehicleCatalog.byId("trek-domane-al2")!!.toConfig("p-road")
        val mtb = VehicleCatalog.byId("trek-marlin-6")!!.toConfig("p-mtb")
        val scooter = VehicleCatalog.byId("xiaomi-mi-pro-2")!!.toConfig("p-scooter")
        val requested = RoutePlanOptions(profile = RoutingProfile.CAR, strategy = RouteStrategy.BALANCED, rallyMode = true)

        val carOptions = RoutePlanPolicy.normalize(requested, car)
        assertEquals(RoutingProfile.CAR, carOptions.profile)
        assertTrue(carOptions.rallyMode)
        assertFalse(carOptions.avoidHighways)

        val bikeOptions = RoutePlanPolicy.normalize(requested, roadBike)
        assertEquals(RoutingProfile.BICYCLE, bikeOptions.profile)
        assertTrue(bikeOptions.avoidHighways)
        assertTrue(bikeOptions.avoidUnpaved)
        assertFalse(bikeOptions.rallyMode)

        val mtbOptions = RoutePlanPolicy.normalize(requested, mtb)
        assertEquals(RoutingProfile.BICYCLE, mtbOptions.profile)
        assertTrue(mtbOptions.avoidHighways)
        assertFalse(mtbOptions.avoidUnpaved)

        val mtbRoad = RoutePlanPolicy.normalize(requested.copy(strategy = RouteStrategy.ROAD), mtb)
        assertTrue(mtbRoad.avoidUnpaved)

        val scooterOptions = RoutePlanPolicy.normalize(requested, scooter)
        assertEquals(RoutingProfile.BICYCLE, scooterOptions.profile)
        assertTrue(scooterOptions.avoidUnpaved)

        val noTolls = RoutePlanPolicy.normalize(requested.copy(strategy = RouteStrategy.NO_TOLLS), golf)
        assertTrue(noTolls.avoidTolls)
        assertTrue(RouteStrategy.NO_TOLLS !in RoutePlanPolicy.supportedStrategies(RoutingProfile.CAR, roadBike))
        assertTrue(RouteStrategy.NO_TOLLS in RoutePlanPolicy.supportedStrategies(RoutingProfile.CAR, golf))

        // "Caminhos de terra" selects rally/dirt preference and overrides avoid-unpaved.
        val dirt = RoutePlanPolicy.normalize(
            RoutePlanOptions(profile = RoutingProfile.CAR, strategy = RouteStrategy.DIRT, avoidUnpaved = true, avoidHighways = true),
            golf,
        )
        assertTrue(dirt.rallyMode)
        assertFalse(dirt.avoidUnpaved)
        assertTrue(dirt.avoidHighways)
        assertTrue(RouteStrategy.DIRT in RoutePlanPolicy.supportedStrategies(RoutingProfile.CAR, golf))
        assertFalse(RouteStrategy.DIRT in RoutePlanPolicy.supportedStrategies(RoutingProfile.CAR, roadBike))
        assertFalse(RouteStrategy.DIRT in RoutePlanPolicy.supportedStrategies(RoutingProfile.FOOT, null))
    }

    @Test
    fun footRoutingProfileIsRespectedForAllVehiclesAndHasWalkingSpeed() {
        val roadBike = VehicleCatalog.byId("trek-domane-al2")!!.toConfig("p-road")
        val options = RoutePlanPolicy.normalize(
            RoutePlanOptions(profile = RoutingProfile.FOOT, strategy = RouteStrategy.BALANCED, rallyMode = true),
            roadBike,
        )
        assertEquals(RoutingProfile.FOOT, options.profile)
        assertFalse(options.rallyMode)
        assertEquals(5.0, RoutePlanPolicy.averageSpeedKmh(RoutingProfile.FOOT, roadBike), 1e-9)
    }

    @Test
    fun maneuverInstructionsAreLocalizedForRequestedEuropeanLanguages() {
        assertEquals("Tournez à droite sur Rue A", ManeuverTextGenerator.generate(ManeuverType.TURN, ManeuverModifier.RIGHT, "Rue A", language = "fr-FR"))
        assertEquals("Gire a la izquierda en Calle A", ManeuverTextGenerator.generate(ManeuverType.TURN, ManeuverModifier.LEFT, "Calle A", language = "es-ES"))
        assertEquals("Svolta a destra su Via A", ManeuverTextGenerator.generate(ManeuverType.TURN, ManeuverModifier.RIGHT, "Via A", language = "it-IT"))
        assertEquals("Biegen Sie links ab auf Straße A", ManeuverTextGenerator.generate(ManeuverType.TURN, ManeuverModifier.LEFT, "Straße A", language = "de-DE"))
        assertEquals("Skręć w prawo w Ulica A", ManeuverTextGenerator.generate(ManeuverType.TURN, ManeuverModifier.RIGHT, "Ulica A", language = "pl-PL"))
        assertEquals("Vous êtes arrivé à destination", ManeuverTextGenerator.generate(ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, null, language = "fr-FR"))
        assertEquals("Hai raggiunto la destinazione", ManeuverTextGenerator.generate(ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, null, language = "it-IT"))
        assertEquals("Dotarłeś do celu", ManeuverTextGenerator.generate(ManeuverType.ARRIVE, ManeuverModifier.STRAIGHT, null, language = "pl-PL"))
        assertTrue(ManeuverTextGenerator.generate(ManeuverType.ROUNDABOUT, ManeuverModifier.UNKNOWN, null, exitNumber = 2, language = "de-DE").contains("2."))
        assertTrue(ManeuverTextGenerator.generate(ManeuverType.ROUNDABOUT, ManeuverModifier.UNKNOWN, null, exitNumber = 2, language = "fr-FR").contains("2e"))
    }

    @Test
    fun gpxDepartInstructionIsLocalized() {
        val track = GpxTrack("Parque", listOf(GpxTrackPoint(38.72, -9.14), GpxTrackPoint(38.73, -9.13)))
        val fr = GpxCodec.toRoute(track, RoutingProfile.BICYCLE, speedKmh = 18.0, language = "fr-FR")
        assertEquals("Suivez l'itinéraire Parque", fr.steps.first().instruction)
        val de = GpxCodec.toRoute(track, RoutingProfile.CAR, speedKmh = 50.0, language = "de-DE")
        assertEquals("Folgen Sie der Route Parque", de.steps.first().instruction)
    }

    @Test
    fun gpxParseTrackAndRoutePointsWithElevation() {
        val xml = """
            <?xml version="1.0"?>
            <gpx version="1.1" creator="test">
              <metadata><name>Volta ao parque</name></metadata>
              <trk><trkseg>
                <trkpt lat="38.7000" lon="-9.1400"><ele>50</ele></trkpt>
                <trkpt lat="38.7010" lon="-9.1400"><ele>55</ele></trkpt>
                <trkpt lat="38.7020" lon="-9.1410"><ele>62</ele></trkpt>
              </trkseg></trk>
            </gpx>
        """.trimIndent()
        val track = GpxCodec.parse(xml)
        assertEquals("Volta ao parque", track.name)
        assertEquals(3, track.points.size)
        assertEquals(62.0, track.points[2].elevationMeters!!, 1e-9)
        val route = GpxCodec.toRoute(track, RoutingProfile.BICYCLE, speedKmh = 18.0)
        assertEquals(RoutingProfile.BICYCLE, route.profile)
        assertEquals(2, route.steps.size)
        assertEquals(ManeuverType.DEPART, route.steps[0].maneuverType)
        assertEquals(ManeuverType.ARRIVE, route.steps[1].maneuverType)
        assertTrue(route.distanceMeters > 200.0)
        assertTrue(route.durationSeconds > 30.0)
        val samples = GpxCodec.elevationSamples(track)
        assertNotNull(samples)
        assertEquals(3, samples!!.size)
        assertEquals(50.0, samples.first().second, 1e-9)
    }

    @Test
    fun gpxParseRteptAndRejectInvalid() {
        val xml = """<gpx><rte><name>Rota</name><rtept lat="40.0" lon="-8.0"/><rtept lat="40.1" lon="-8.1"/></rte></gpx>"""
        val track = GpxCodec.parse(xml)
        assertEquals(2, track.points.size)
        assertNull(GpxCodec.elevationSamples(track))
        assertTrue(runCatching { GpxCodec.parse("<gpx></gpx>") }.isFailure)
        assertTrue(runCatching { GpxCodec.parse("not xml") }.isFailure)
        assertTrue(runCatching { GpxCodec.parse("<html></html>") }.isFailure)
    }

    @Test
    fun gpxJoinFindsNearestPointAndCombinesConnectorWithRemainingTrail() {
        val start = com.roadcopilot.geo.GeoPoint(38.70, -9.14)
        val trailGeometry = (0..10).map { i ->
            com.roadcopilot.geo.GeoMath.destination(start, 90.0, i * 100.0)
        }
        val trail = GpxCodec.toRoute(
            GpxTrack("Trilho", trailGeometry.map { GpxTrackPoint(it.latitude, it.longitude) }),
            RoutingProfile.CAR, speedKmh = 40.0,
        )
        val nearPoint = com.roadcopilot.geo.GeoMath.destination(
            com.roadcopilot.geo.GeoMath.destination(start, 90.0, 500.0), 0.0, 10.0,
        )
        val onTrail = GpxJoinPlanner.findJoin(trailGeometry, nearPoint)
        assertTrue(onTrail.onTrail)
        assertEquals(500.0, onTrail.alongMeters, 5.0)
        assertEquals(10.0, onTrail.distanceToTrailMeters, 2.0)
        assertNotNull(GpxJoinPlanner.onRoute(trailGeometry, nearPoint))
        val trimmed = GpxJoinPlanner.trimRouteToStart(trail, onTrail.alongMeters)
        assertEquals(500.0, trimmed.distanceMeters, 10.0)
        assertEquals(ManeuverType.DEPART, trimmed.steps.first().maneuverType)
        assertEquals(ManeuverType.ARRIVE, trimmed.steps.last().maneuverType)
        assertEquals(trail.geometry.last(), trimmed.geometry.last())

        val offPoint = com.roadcopilot.geo.GeoMath.destination(
            com.roadcopilot.geo.GeoMath.destination(start, 90.0, 500.0), 0.0, 300.0,
        )
        val off = GpxJoinPlanner.findJoin(trailGeometry, offPoint)
        assertFalse(off.onTrail)
        assertNull(GpxJoinPlanner.onRoute(trailGeometry, offPoint))
        val connector = GpxCodec.toRoute(
            GpxTrack("Ligação", listOf(
                GpxTrackPoint(offPoint.latitude, offPoint.longitude),
                GpxTrackPoint(off.projection.snappedPoint.latitude, off.projection.snappedPoint.longitude),
            )),
            RoutingProfile.CAR, speedKmh = 30.0,
        )
        val joined = GpxJoinPlanner.joinWithConnector(trail, connector, off.alongMeters)
        assertEquals("gpx", joined.providerId)
        assertEquals(offPoint.latitude, joined.geometry.first().latitude, 1e-5)
        assertEquals(trail.geometry.last().latitude, joined.geometry.last().latitude, 1e-6)
        assertTrue(joined.distanceMeters > connector.distanceMeters + 400.0)
        assertEquals(ManeuverType.ARRIVE, joined.steps.last().maneuverType)
        assertTrue(joined.steps.any { it.maneuverType == ManeuverType.CONTINUE && it.instruction.contains("trilho") })
    }

    @Test
    fun gpxEncodeRoundTripsGeometryAndName() {
        val geometry = listOf(
            com.roadcopilot.geo.GeoPoint(38.72, -9.14),
            com.roadcopilot.geo.GeoPoint(38.73, -9.13),
            com.roadcopilot.geo.GeoPoint(38.74, -9.12),
        )
        val xml = GpxCodec.encode("Rota & teste", geometry, listOf(0.0 to 10.0, 1500.0 to 20.0, 3000.0 to 30.0))
        val parsed = GpxCodec.parse(xml)
        assertEquals("Rota & teste", parsed.name)
        assertEquals(3, parsed.points.size)
        assertEquals(38.73, parsed.points[1].latitude, 1e-6)
        assertNotNull(parsed.points[1].elevationMeters)
    }
}
