package com.roadcopilot.vehicle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleCatalogTest {
    @Test
    fun catalogCoversAllVehicleTypesAndHasCompleteProperties() {
        val types = VehicleCatalog.entries.map { it.vehicleType }.toSet()
        assertTrue(VehicleType.entries.all { it in types })
        val car = VehicleCatalog.byId("vw-golf-20-tdi")!!
        assertTrue(car.gearRatios.size == 6 && car.finalDriveRatio != null && car.torqueCurve.size >= 3)
        assertTrue((car.curbWeightKg ?: 0.0) > 1000.0 && (car.typicalConsumptionL100 ?: 0.0) > 0.0)
        val road = VehicleCatalog.byId("trek-domane-al2")!!
        assertEquals(BikeType.ROAD, road.bikeType)
        assertTrue(road.chainringsTeeth.isNotEmpty() && road.cassetteTeeth.size >= 8)
        val mtb = VehicleCatalog.byId("trek-marlin-6")!!
        assertEquals(BikeType.MOUNTAIN, mtb.bikeType)
        val ebike = VehicleCatalog.byId("trek-allant-7")!!
        assertEquals(VehicleType.E_BIKE, ebike.vehicleType)
        assertTrue((ebike.typicalWhPerKm ?: 0.0) > 0.0)
        val scooter = VehicleCatalog.byId("xiaomi-mi-pro-2")!!
        assertEquals(VehicleType.E_SCOOTER, scooter.vehicleType)
        assertTrue(scooter.maxLoadKg!! >= 100.0)
    }

    @Test
    fun expandedCatalogCoversModernModelsForCarsVansTrucksAndMotorcycles() {
        val ids = VehicleCatalog.entries.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        val counts = VehicleCatalog.entries.groupingBy { it.vehicleType }.eachCount()
        assertTrue("Cars: ${counts[VehicleType.CAR]}", (counts[VehicleType.CAR] ?: 0) >= 75)
        assertTrue("Vans: ${counts[VehicleType.VAN]}", (counts[VehicleType.VAN] ?: 0) >= 20)
        assertTrue("Trucks: ${counts[VehicleType.TRUCK]}", (counts[VehicleType.TRUCK] ?: 0) >= 15)
        assertTrue("Motorcycles: ${counts[VehicleType.MOTORCYCLE]}", (counts[VehicleType.MOTORCYCLE] ?: 0) >= 25)
        val roadTypes = setOf(VehicleType.CAR, VehicleType.VAN, VehicleType.TRUCK, VehicleType.MOTORCYCLE)
        assertTrue(VehicleCatalog.entries.filter { it.vehicleType in roadTypes }.all { (it.yearFrom ?: 0) >= 2000 })
        assertTrue(VehicleCatalog.search("camião", type = VehicleType.TRUCK).any { it.id == "volvo-fh-460" })
        assertTrue(VehicleCatalog.search("truck").any { it.vehicleType == VehicleType.TRUCK })
        assertTrue(VehicleCatalog.search("carrinha", type = VehicleType.VAN).isNotEmpty())
        assertTrue(VehicleCatalog.search("moto", type = VehicleType.MOTORCYCLE).isNotEmpty())
        val truck = VehicleCatalog.byId("volvo-fh-460")!!
        assertEquals(VehicleType.TRUCK, truck.vehicleType)
        assertTrue(truck.gearCount == 12 && truck.gearRatios.size == 12 && truck.finalDriveRatio != null)
        val invalid = VehicleCatalog.entries
            .map { it to it.toConfig("test-${it.id}") }
            .filter { (_, cfg) -> !cfg.isElectric }
            .filter { (_, cfg) -> cfg.validate().isNotEmpty() }
            .map { (entry, cfg) -> entry.id + ":" + cfg.validate() }
        assertTrue("Invalid catalog entries: $invalid", invalid.isEmpty())
    }

    @Test
    fun searchIsAccentInsensitiveAndTypeFilterable() {
        assertTrue(VehicleCatalog.search("toyota hibrido").any { it.id == "toyota-yaris-hybrid" })
        assertTrue(VehicleCatalog.search("bicicleta montanha").any { it.vehicleType == VehicleType.BICYCLE && it.bikeType == BikeType.MOUNTAIN })
        assertTrue(VehicleCatalog.search("trotinete").all { it.vehicleType == VehicleType.E_SCOOTER })
        assertTrue(VehicleCatalog.search("golf", type = VehicleType.CAR).size >= 2)
        assertFalse(VehicleCatalog.search("golf", type = VehicleType.BICYCLE).isNotEmpty())
        assertTrue(VehicleCatalog.search("", type = VehicleType.E_BIKE).isNotEmpty())
    }

    @Test
    fun catalogEntryConvertsToValidBicycleConfigWithDevelopmentAndCadence() {
        val entry = VehicleCatalog.byId("trek-domane-al2")!!
        val config = entry.toConfig("profile-1")
        assertTrue(config.validate().isEmpty())
        assertEquals(VehicleType.BICYCLE, config.vehicleType)
        assertTrue(config.usesBicycleTransmission)
        val dev = config.bicycleDevelopmentMeters(50, 25)!!
        assertTrue(dev in 4.0..5.0)
        val cadence = config.bicycleCadenceRpm(30.0, 50, 25)!!
        assertTrue(cadence in 95.0..125.0)
        assertNotNull(config.bicycleDevelopmentMeters(34, 32))
    }

    @Test
    fun validateRejectsInvalidBicycleTeeth() {
        val invalid = VehicleConfig(vehicleType = VehicleType.BICYCLE, chainringsTeeth = listOf(100), cassetteTeeth = listOf(5))
        assertTrue(invalid.validate().containsAll(listOf("chainrings_invalid", "cassette_invalid")))
    }
}
