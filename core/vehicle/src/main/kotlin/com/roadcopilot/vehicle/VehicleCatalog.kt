package com.roadcopilot.vehicle

import java.text.Normalizer
import java.util.Locale

/** One searchable vehicle in the built-in catalog. Values are indicative and editable after adding. */
data class VehicleCatalogEntry(
    val id: String,
    val make: String,
    val model: String,
    val yearFrom: Int? = null,
    val yearTo: Int? = null,
    val vehicleType: VehicleType = VehicleType.CAR,
    val bikeType: BikeType? = null,
    val engineType: EngineType = EngineType.PETROL,
    val fuelType: FuelType = FuelType.PETROL,
    val transmissionType: TransmissionType = TransmissionType.MANUAL,
    val displacementCc: Int? = null,
    val maxRpm: Double = 6500.0,
    val idleRpm: Double = 800.0,
    val recommendedRpmMin: Double? = null,
    val recommendedRpmMax: Double? = null,
    val torqueCurve: List<TorquePoint> = emptyList(),
    val gearCount: Int? = null,
    val gearRatios: List<Double> = emptyList(),
    val finalDriveRatio: Double? = null,
    val wheelRadiusMeters: Double = 0.31,
    val curbWeightKg: Double? = null,
    val maxLoadKg: Double? = null,
    val tankCapacityLiters: Double? = null,
    val typicalConsumptionL100: Double? = null,
    val chainringsTeeth: List<Int> = emptyList(),
    val cassetteTeeth: List<Int> = emptyList(),
    val batteryCapacityWh: Double? = null,
    val typicalWhPerKm: Double? = null,
    val keywords: List<String> = emptyList(),
) {
    val displayName: String get() = "$make $model"
    val yearLabel: String? get() = when {
        yearFrom != null && yearTo != null -> "$yearFrom–$yearTo"
        yearFrom != null -> "$yearFrom+"
        else -> null
    }

    fun summaryPt(): String = buildString {
        append(vehicleType.labelPt)
        if (bikeType != null) append(" · ").append(bikeType.labelPt)
        when {
            vehicleType.isBicycleLike && chainringsTeeth.isNotEmpty() && cassetteTeeth.isNotEmpty() -> {
                append(" · prato ").append(chainringsTeeth.joinToString("/")).append("T")
                append(" · cassete ").append(cassetteTeeth.first()).append("-").append(cassetteTeeth.last()).append("T")
            }
            vehicleType == VehicleType.E_SCOOTER -> append(if (batteryCapacityWh != null) " · ${batteryCapacityWh.toInt()} Wh" else " · sem mudanças")
            else -> {
                if (displacementCc != null) append(" · ${displacementCc} cc")
                if (engineType == EngineType.ELECTRIC) batteryCapacityWh?.let { append(" · ${it.toInt()} Wh") }
                gearCount?.let { append(" · ${it} mudanças") }
                transmissionType.takeIf { it != TransmissionType.MANUAL }?.let { append(" · ${it.labelPt}") }
            }
        }
        curbWeightKg?.let { append(" · ${String.format(Locale.US, "%.0f", it)} kg") }
    }

    fun toConfig(profileId: String, customName: String? = null): VehicleConfig = VehicleConfig(
        id = profileId,
        name = customName ?: displayName,
        make = make,
        model = model,
        engineType = engineType,
        fuelType = fuelType,
        transmissionType = transmissionType,
        displacementCc = displacementCc,
        maxRpm = maxRpm,
        idleRpm = idleRpm,
        recommendedRpmMin = recommendedRpmMin,
        recommendedRpmMax = recommendedRpmMax,
        torqueCurve = torqueCurve,
        gearCount = gearCount,
        gearRatios = gearRatios,
        finalDriveRatio = finalDriveRatio,
        wheelRadiusMeters = wheelRadiusMeters,
        tankCapacityLiters = tankCapacityLiters,
        fuelPricePerLiter = null,
        userValidated = false,
        vehicleType = vehicleType,
        bikeType = bikeType,
        chainringsTeeth = chainringsTeeth,
        cassetteTeeth = cassetteTeeth,
        curbWeightKg = curbWeightKg,
        maxLoadKg = maxLoadKg,
        typicalConsumptionL100 = typicalConsumptionL100,
        batteryCapacityWh = batteryCapacityWh,
        typicalWhPerKm = typicalWhPerKm,
    )
}

/**
 * Complete built-in vehicle catalog: cars, vans, motorcycles, road/mountain/hybrid bicycles, e-bikes
 * and e-scooters, including gear ratios, torque curves, masses, consumption/energy data and bicycle
 * chainring/cassette tooth counts. Lookup is accent-insensitive and searches make/model/type/keywords.
 */
object VehicleCatalog {
    private fun tc(vararg points: Pair<Double, Double>): List<TorquePoint> = points.map { TorquePoint(it.first, it.second) }

    private fun car(
        id: String, make: String, model: String, from: Int, to: Int?,
        cc: Int, maxRpm: Double = 6500.0, idle: Double = 800.0, torque: List<TorquePoint>,
        gears: Int, ratios: List<Double>, finalDrive: Double, wheelRadius: Double = 0.31,
        weight: Double, maxLoad: Double, tank: Double, consumption: Double,
        engine: EngineType = EngineType.PETROL, fuel: FuelType = FuelType.PETROL,
        transmission: TransmissionType = TransmissionType.MANUAL, keywords: List<String> = emptyList(),
    ): VehicleCatalogEntry = VehicleCatalogEntry(
        id = id, make = make, model = model, yearFrom = from, yearTo = to, vehicleType = VehicleType.CAR,
        engineType = engine, fuelType = fuel, transmissionType = transmission, displacementCc = cc,
        maxRpm = maxRpm, idleRpm = idle, torqueCurve = torque, gearCount = gears, gearRatios = ratios,
        finalDriveRatio = finalDrive, wheelRadiusMeters = wheelRadius, curbWeightKg = weight, maxLoadKg = maxLoad,
        tankCapacityLiters = tank, typicalConsumptionL100 = consumption, keywords = keywords,
    )

    private fun ev(
        id: String, make: String, model: String, from: Int?, to: Int?, weight: Double, maxLoad: Double,
        batteryWh: Double, whKm: Double, wheelRadius: Double = 0.32, type: VehicleType = VehicleType.CAR,
        keywords: List<String> = emptyList(),
    ): VehicleCatalogEntry = VehicleCatalogEntry(
        id = id, make = make, model = model, yearFrom = from, yearTo = to, vehicleType = type,
        engineType = EngineType.ELECTRIC, fuelType = FuelType.ELECTRIC, transmissionType = TransmissionType.ELECTRIC,
        maxRpm = 0.0, idleRpm = 0.0, gearCount = null, gearRatios = emptyList(), finalDriveRatio = null,
        wheelRadiusMeters = wheelRadius, curbWeightKg = weight, maxLoadKg = maxLoad,
        batteryCapacityWh = batteryWh, typicalWhPerKm = whKm, keywords = keywords,
    )

    private fun van(
        id: String, make: String, model: String, from: Int, to: Int?, cc: Int, maxRpm: Double,
        torque: List<TorquePoint>, gears: Int, ratios: List<Double>, finalDrive: Double,
        wheelRadius: Double, weight: Double, maxLoad: Double, tank: Double, consumption: Double,
        transmission: TransmissionType = TransmissionType.MANUAL,
    ): VehicleCatalogEntry = VehicleCatalogEntry(
        id = id, make = make, model = model, yearFrom = from, yearTo = to, vehicleType = VehicleType.VAN,
        engineType = EngineType.DIESEL, fuelType = FuelType.DIESEL, transmissionType = transmission,
        displacementCc = cc, maxRpm = maxRpm, idleRpm = 800.0, torqueCurve = torque, gearCount = gears,
        gearRatios = ratios, finalDriveRatio = finalDrive, wheelRadiusMeters = wheelRadius,
        curbWeightKg = weight, maxLoadKg = maxLoad, tankCapacityLiters = tank, typicalConsumptionL100 = consumption,
    )

    private fun motorcycle(
        id: String, make: String, model: String, from: Int, to: Int?, cc: Int, maxRpm: Double,
        torque: List<TorquePoint>, gears: Int, ratios: List<Double>, finalDrive: Double,
        wheelRadius: Double, weight: Double, maxLoad: Double, tank: Double, consumption: Double,
        transmission: TransmissionType = TransmissionType.MANUAL,
    ): VehicleCatalogEntry = VehicleCatalogEntry(
        id = id, make = make, model = model, yearFrom = from, yearTo = to, vehicleType = VehicleType.MOTORCYCLE,
        engineType = EngineType.PETROL, fuelType = FuelType.PETROL, transmissionType = transmission,
        displacementCc = cc, maxRpm = maxRpm, idleRpm = 1200.0, torqueCurve = torque, gearCount = gears,
        gearRatios = ratios, finalDriveRatio = finalDrive, wheelRadiusMeters = wheelRadius,
        curbWeightKg = weight, maxLoadKg = maxLoad, tankCapacityLiters = tank, typicalConsumptionL100 = consumption,
    )

    private fun bicycle(
        id: String, make: String, model: String, bikeType: BikeType, chainrings: List<Int>, cassette: List<Int>,
        wheelRadius: Double, weight: Double, maxLoad: Double = 110.0,
        keywords: List<String> = emptyList(),
    ): VehicleCatalogEntry = VehicleCatalogEntry(
        id = id, make = make, model = model, vehicleType = VehicleType.BICYCLE, bikeType = bikeType,
        engineType = EngineType.OTHER, fuelType = FuelType.OTHER, transmissionType = TransmissionType.MANUAL,
        maxRpm = 0.0, idleRpm = 0.0, gearCount = null, gearRatios = emptyList(), finalDriveRatio = null,
        wheelRadiusMeters = wheelRadius, curbWeightKg = weight, maxLoadKg = maxLoad,
        chainringsTeeth = chainrings, cassetteTeeth = cassette, keywords = keywords,
    )

    private fun ebike(
        id: String, make: String, model: String, bikeType: BikeType, chainrings: List<Int>, cassette: List<Int>,
        wheelRadius: Double, weight: Double, maxLoad: Double, batteryWh: Double, whKm: Double,
        keywords: List<String> = emptyList(),
    ): VehicleCatalogEntry = VehicleCatalogEntry(
        id = id, make = make, model = model, vehicleType = VehicleType.E_BIKE, bikeType = bikeType,
        engineType = EngineType.ELECTRIC, fuelType = FuelType.ELECTRIC, transmissionType = TransmissionType.MANUAL,
        maxRpm = 0.0, idleRpm = 0.0, gearCount = null, gearRatios = emptyList(), finalDriveRatio = null,
        wheelRadiusMeters = wheelRadius, curbWeightKg = weight, maxLoadKg = maxLoad,
        chainringsTeeth = chainrings, cassetteTeeth = cassette, batteryCapacityWh = batteryWh,
        typicalWhPerKm = whKm, keywords = keywords,
    )

    private fun escooter(
        id: String, make: String, model: String, wheelRadius: Double, weight: Double,
        maxLoad: Double, batteryWh: Double, whKm: Double, keywords: List<String> = emptyList(),
    ): VehicleCatalogEntry = ev(
        id = id, make = make, model = model, from = null, to = null, weight = weight, maxLoad = maxLoad,
        batteryWh = batteryWh, whKm = whKm, wheelRadius = wheelRadius, type = VehicleType.E_SCOOTER, keywords = keywords,
    )

    val entries: List<VehicleCatalogEntry> = listOf(
        // -------------------------------------------------------------- Cars (petrol/diesel/hybrid/EV)
        car("vw-golf-14-tsi", "Volkswagen", "Golf 1.4 TSI", 2013, 2020, 1395, 6500.0, 800.0,
            tc(1500.0 to 200.0, 3000.0 to 250.0, 5000.0 to 230.0, 6200.0 to 180.0), 6,
            listOf(3.62, 2.12, 1.40, 1.02, 0.80, 0.66), 3.94, 0.316, 1250.0, 500.0, 50.0, 5.9,
            keywords = listOf("gasolina", "tsi", "hatchback")),
        car("vw-golf-20-tdi", "Volkswagen", "Golf 2.0 TDI", 2012, 2020, 1968, 5000.0, 800.0,
            tc(1400.0 to 320.0, 2500.0 to 380.0, 3800.0 to 340.0, 4600.0 to 280.0), 6,
            listOf(3.77, 2.09, 1.32, 0.92, 0.74, 0.62), 3.45, 0.316, 1380.0, 520.0, 50.0, 5.0,
            engine = EngineType.DIESEL, fuel = FuelType.DIESEL, keywords = listOf("diesel", "tdi")),
        car("renault-clio-15-dci", "Renault", "Clio 1.5 dCi", 2012, 2019, 1461, 5000.0, 800.0,
            tc(1750.0 to 220.0, 2500.0 to 260.0, 4000.0 to 220.0), 5,
            listOf(3.73, 2.05, 1.32, 0.97, 0.80), 3.56, 0.298, 1180.0, 450.0, 45.0, 4.5,
            engine = EngineType.DIESEL, fuel = FuelType.DIESEL, keywords = listOf("diesel", "hatchback")),
        car("peugeot-208-12-puretech", "Peugeot", "208 1.2 PureTech", 2019, 2024, 1199, 6500.0, 800.0,
            tc(1750.0 to 205.0, 3500.0 to 230.0, 5500.0 to 200.0), 6,
            listOf(3.54, 1.91, 1.25, 0.94, 0.76, 0.63), 4.12, 0.305, 1160.0, 450.0, 44.0, 5.2,
            keywords = listOf("puretech", "gasolina", "hatchback")),
        car("toyota-yaris-hybrid", "Toyota", "Yaris 1.5 Hybrid", 2020, 2024, 1490, 5500.0, 900.0,
            tc(3000.0 to 120.0, 4400.0 to 141.0, 5200.0 to 120.0), 1,
            listOf(1.0), 6.5, 0.302, 1085.0, 450.0, 36.0, 4.0,
            engine = EngineType.HYBRID_PETROL, transmission = TransmissionType.HYBRID,
            keywords = listOf("híbrido", "hybrid", "e-cvt")),
        car("toyota-corolla-hybrid", "Toyota", "Corolla 1.8 Hybrid", 2019, 2024, 1798, 5500.0, 900.0,
            tc(3000.0 to 142.0, 4400.0 to 190.0, 5200.0 to 160.0), 1,
            listOf(1.0), 5.8, 0.31, 1320.0, 480.0, 43.0, 4.5,
            engine = EngineType.HYBRID_PETROL, transmission = TransmissionType.HYBRID,
            keywords = listOf("híbrido", "hybrid", "sedan")),
        car("ford-fiesta-10-ecoboost", "Ford", "Fiesta 1.0 EcoBoost", 2017, 2023, 998, 6500.0, 800.0,
            tc(1500.0 to 170.0, 3500.0 to 200.0, 5500.0 to 170.0), 6,
            listOf(3.62, 2.04, 1.32, 0.95, 0.76, 0.62), 4.05, 0.295, 1165.0, 430.0, 42.0, 5.0,
            keywords = listOf("ecoboost", "gasolina")),
        car("ford-focus-15-tdci", "Ford", "Focus 1.5 TDCi", 2015, 2021, 1499, 5000.0, 800.0,
            tc(1750.0 to 270.0, 2500.0 to 300.0, 4000.0 to 250.0), 6,
            listOf(3.60, 1.93, 1.24, 0.89, 0.71, 0.59), 3.61, 0.31, 1350.0, 500.0, 53.0, 4.4,
            engine = EngineType.DIESEL, fuel = FuelType.DIESEL),
        car("opel-corsa-12", "Opel", "Corsa 1.2", 2019, 2024, 1199, 6500.0, 800.0,
            tc(1500.0 to 118.0, 3500.0 to 130.0, 5500.0 to 110.0), 6,
            listOf(3.55, 1.94, 1.26, 0.94, 0.75, 0.62), 4.05, 0.302, 1170.0, 450.0, 44.0, 5.1),
        car("seat-ibiza-10-tsi", "SEAT", "Ibiza 1.0 TSI", 2017, 2023, 999, 6500.0, 800.0,
            tc(2000.0 to 175.0, 3500.0 to 200.0, 5500.0 to 170.0), 6,
            listOf(3.62, 2.05, 1.32, 0.96, 0.76, 0.63), 4.05, 0.298, 1110.0, 430.0, 40.0, 5.0),
        car("seat-leon-20-tdi", "SEAT", "Leon 2.0 TDI", 2013, 2020, 1968, 5000.0, 800.0,
            tc(1500.0 to 320.0, 2750.0 to 350.0, 4000.0 to 300.0), 6,
            listOf(3.77, 2.09, 1.32, 0.92, 0.74, 0.62), 3.45, 0.316, 1320.0, 500.0, 50.0, 4.5,
            engine = EngineType.DIESEL, fuel = FuelType.DIESEL),
        car("skoda-octavia-20-tdi", "Škoda", "Octavia 2.0 TDI", 2013, 2020, 1968, 5000.0, 800.0,
            tc(1500.0 to 320.0, 2750.0 to 340.0, 4000.0 to 290.0), 6,
            listOf(3.77, 2.09, 1.32, 0.92, 0.74, 0.62), 3.65, 0.318, 1420.0, 550.0, 55.0, 4.8,
            engine = EngineType.DIESEL, fuel = FuelType.DIESEL),
        car("bmw-320d", "BMW", "320d", 2014, 2020, 1995, 4800.0, 800.0,
            tc(1500.0 to 400.0, 2500.0 to 430.0, 3800.0 to 380.0), 6,
            listOf(3.68, 2.14, 1.38, 1.00, 0.79, 0.65), 3.15, 0.33, 1520.0, 520.0, 57.0, 4.8,
            engine = EngineType.DIESEL, fuel = FuelType.DIESEL, keywords = listOf("sedan", "diesel")),
        car("mercedes-c220d", "Mercedes-Benz", "C 220 d", 2014, 2021, 2143, 4600.0, 800.0,
            tc(1400.0 to 400.0, 2600.0 to 500.0, 3800.0 to 420.0), 7,
            listOf(3.86, 2.19, 1.42, 1.00, 0.79, 0.65, 0.54), 2.85, 0.335, 1585.0, 530.0, 66.0, 5.1,
            engine = EngineType.DIESEL, fuel = FuelType.DIESEL),
        car("audi-a4-20-tfsi", "Audi", "A4 2.0 TFSI", 2015, 2022, 1984, 6500.0, 800.0,
            tc(1450.0 to 320.0, 4200.0 to 370.0, 5800.0 to 330.0), 6,
            listOf(3.67, 2.11, 1.36, 0.97, 0.74, 0.60), 3.75, 0.328, 1465.0, 520.0, 58.0, 6.2),
        car("dacia-sandero-10-tce", "Dacia", "Sandero 1.0 TCe", 2021, 2024, 999, 6500.0, 800.0,
            tc(2000.0 to 160.0, 3500.0 to 170.0, 5500.0 to 150.0), 6,
            listOf(3.62, 1.96, 1.27, 0.96, 0.76, 0.63), 4.30, 0.298, 1080.0, 450.0, 50.0, 5.6),
        car("dacia-duster-15-dci", "Dacia", "Duster 1.5 dCi", 2014, 2021, 1461, 5000.0, 800.0,
            tc(1750.0 to 240.0, 2500.0 to 260.0, 4000.0 to 220.0), 6,
            listOf(3.73, 2.05, 1.32, 0.97, 0.80, 0.66), 4.00, 0.335, 1395.0, 550.0, 50.0, 5.5,
            engine = EngineType.DIESEL, fuel = FuelType.DIESEL, keywords = listOf("suv")),
        car("renault-megane-15-dci", "Renault", "Mégane 1.5 dCi", 2015, 2021, 1461, 5000.0, 800.0,
            tc(1750.0 to 260.0, 2500.0 to 280.0, 4000.0 to 240.0), 6,
            listOf(3.73, 2.05, 1.32, 0.97, 0.80, 0.66), 3.56, 0.31, 1320.0, 490.0, 47.0, 4.5,
            engine = EngineType.DIESEL, fuel = FuelType.DIESEL),
        car("nissan-qashqai-15-dci", "Nissan", "Qashqai 1.5 dCi", 2014, 2021, 1461, 5000.0, 800.0,
            tc(1750.0 to 260.0, 2500.0 to 280.0, 4000.0 to 240.0), 6,
            listOf(3.73, 2.05, 1.32, 0.97, 0.80, 0.66), 3.87, 0.33, 1420.0, 500.0, 55.0, 5.3,
            engine = EngineType.DIESEL, fuel = FuelType.DIESEL, keywords = listOf("suv")),
        car("honda-civic-15-vtec", "Honda", "Civic 1.5 VTEC", 2017, 2022, 1498, 6500.0, 800.0,
            tc(1700.0 to 220.0, 3500.0 to 240.0, 5500.0 to 200.0), 6,
            listOf(3.64, 2.08, 1.36, 1.00, 0.78, 0.64), 4.11, 0.316, 1300.0, 480.0, 46.0, 5.8),
        car("hyundai-i30-16-crdi", "Hyundai", "i30 1.6 CRDi", 2017, 2022, 1582, 4800.0, 800.0,
            tc(1500.0 to 280.0, 2500.0 to 320.0, 3800.0 to 280.0), 6,
            listOf(3.62, 1.96, 1.29, 0.95, 0.75, 0.62), 3.68, 0.31, 1320.0, 500.0, 53.0, 4.6,
            engine = EngineType.DIESEL, fuel = FuelType.DIESEL),
        car("kia-ceed-16-crdi", "Kia", "Ceed 1.6 CRDi", 2018, 2023, 1598, 4800.0, 800.0,
            tc(1500.0 to 280.0, 2500.0 to 320.0, 3800.0 to 280.0), 6,
            listOf(3.62, 1.96, 1.29, 0.95, 0.75, 0.62), 3.68, 0.31, 1330.0, 500.0, 53.0, 4.6,
            engine = EngineType.DIESEL, fuel = FuelType.DIESEL),
        ev("tesla-model-3-rwd", "Tesla", "Model 3 RWD", 2019, 2024, 1760.0, 450.0, 60000.0, 145.0, 0.33,
            keywords = listOf("elétrico", "ev", "sedan")),
        ev("nissan-leaf-40", "Nissan", "Leaf 40 kWh", 2018, 2023, 1580.0, 420.0, 40000.0, 165.0, 0.32,
            keywords = listOf("elétrico", "ev")),
        ev("renault-zoe-r135", "Renault", "Zoe R135", 2019, 2024, 1500.0, 400.0, 52000.0, 150.0, 0.31,
            keywords = listOf("elétrico", "ev")),

        // -------------------------------------------------------------- Vans
        van("renault-trafic-20-dci", "Renault", "Trafic 2.0 dCi", 2014, 2021, 1997, 4500.0,
            tc(1500.0 to 340.0, 2500.0 to 380.0, 3500.0 to 320.0), 6,
            listOf(4.25, 2.32, 1.44, 1.00, 0.78, 0.64), 3.73, 0.335, 1840.0, 1100.0, 80.0, 7.8),
        van("ford-transit-custom-20", "Ford", "Transit Custom 2.0 TDCi", 2016, 2021, 1995, 4500.0,
            tc(1500.0 to 360.0, 2500.0 to 400.0, 3500.0 to 340.0), 6,
            listOf(4.36, 2.36, 1.46, 1.00, 0.79, 0.64), 3.55, 0.34, 1970.0, 1200.0, 80.0, 8.0),
        van("vw-transporter-20-tdi", "Volkswagen", "Transporter 2.0 TDI", 2015, 2021, 1968, 4500.0,
            tc(1500.0 to 340.0, 2500.0 to 400.0, 3500.0 to 340.0), 6,
            listOf(4.33, 2.31, 1.44, 1.00, 0.78, 0.64), 3.64, 0.34, 1900.0, 1200.0, 80.0, 7.8),
        van("mercedes-sprinter-20-cdi", "Mercedes-Benz", "Sprinter 2.0 CDI", 2018, 2024, 1950, 4500.0,
            tc(1500.0 to 360.0, 2500.0 to 450.0, 3500.0 to 380.0), 6,
            listOf(4.50, 2.40, 1.48, 1.00, 0.78, 0.64), 3.62, 0.355, 2050.0, 1400.0, 71.0, 8.8,
            transmission = TransmissionType.MANUAL),
        van("iveco-daily-23", "Iveco", "Daily 2.3", 2016, 2023, 2287, 4500.0,
            tc(1500.0 to 380.0, 2500.0 to 420.0, 3500.0 to 360.0), 6,
            listOf(4.60, 2.50, 1.50, 1.00, 0.78, 0.64), 3.70, 0.36, 2100.0, 1500.0, 70.0, 9.5),

        // -------------------------------------------------------------- Motorcycles
        motorcycle("honda-cb500x", "Honda", "CB500X", 2019, 2024, 471, 8500.0,
            tc(3000.0 to 35.0, 6500.0 to 43.0, 8000.0 to 38.0), 6,
            listOf(3.29, 2.11, 1.56, 1.24, 1.04, 0.89), 2.88, 0.31, 197.0, 190.0, 17.7, 3.5),
        motorcycle("yamaha-mt07", "Yamaha", "MT-07", 2018, 2024, 689, 10000.0,
            tc(4000.0 to 55.0, 6500.0 to 73.0, 8800.0 to 62.0), 6,
            listOf(2.85, 1.95, 1.50, 1.20, 1.03, 0.88), 2.69, 0.31, 184.0, 170.0, 14.0, 4.3),
        motorcycle("bmw-r1250gs", "BMW", "R 1250 GS", 2019, 2024, 1254, 8500.0,
            tc(3000.0 to 110.0, 6250.0 to 143.0, 8000.0 to 132.0), 6,
            listOf(3.05, 2.13, 1.58, 1.24, 1.04, 0.88), 2.82, 0.33, 249.0, 240.0, 20.0, 4.8),
        motorcycle("honda-pcx125", "Honda", "PCX 125", 2021, 2024, 125, 8500.0,
            tc(3000.0 to 9.0, 6500.0 to 12.0, 8000.0 to 10.5), 1,
            listOf(1.0), 10.0, 0.27, 132.0, 170.0, 8.1, 2.2, transmission = TransmissionType.CVT),
        motorcycle("vespa-primavera-125", "Vespa", "Primavera 125", 2018, 2024, 125, 8500.0,
            tc(3000.0 to 8.5, 6500.0 to 11.0, 8000.0 to 9.5), 1,
            listOf(1.0), 9.5, 0.27, 114.0, 160.0, 7.0, 2.1, transmission = TransmissionType.CVT),

        // -------------------------------------------------------------- Bicycles — road
        bicycle("trek-domane-al2", "Trek", "Domane AL 2", BikeType.ROAD, listOf(50, 34), listOf(11, 12, 14, 16, 18, 20, 22, 25, 28, 32),
            0.35, 10.2, keywords = listOf("estrada", "road", "ciclismo")),
        bicycle("specialized-allez-sport", "Specialized", "Allez Sport", BikeType.ROAD, listOf(50, 34), listOf(11, 12, 13, 15, 17, 19, 21, 24, 28, 32),
            0.34, 9.4, keywords = listOf("estrada", "road")),
        bicycle("canyon-endurace-7", "Canyon", "Endurace 7", BikeType.ROAD, listOf(50, 34), listOf(11, 12, 13, 15, 17, 19, 21, 24, 28, 34),
            0.35, 9.6, keywords = listOf("estrada", "road")),
        bicycle("decathlon-triban-rc500", "Decathlon", "Triban RC500", BikeType.ROAD, listOf(50, 34), listOf(11, 13, 15, 17, 19, 21, 23, 25, 28, 32),
            0.34, 10.6, keywords = listOf("estrada", "road", "triban")),
        bicycle("giant-contend-3", "Giant", "Contend 3", BikeType.ROAD, listOf(50, 34), listOf(11, 13, 15, 17, 19, 21, 23, 25, 28, 32),
            0.34, 10.0, keywords = listOf("estrada", "road")),

        // -------------------------------------------------------------- Bicycles — mountain
        bicycle("trek-marlin-6", "Trek", "Marlin 6", BikeType.MOUNTAIN, listOf(32), listOf(11, 13, 15, 18, 21, 24, 28, 32, 36, 42, 46, 50),
            0.35, 13.3, keywords = listOf("montanha", "mountain", "mtb", "trilhos")),
        bicycle("specialized-rockhopper", "Specialized", "Rockhopper", BikeType.MOUNTAIN, listOf(32), listOf(11, 13, 15, 18, 21, 24, 28, 32, 36, 42, 46, 50),
            0.35, 13.6, keywords = listOf("montanha", "mountain", "mtb")),
        bicycle("canyon-grand-canyon-5", "Canyon", "Grand Canyon 5", BikeType.MOUNTAIN, listOf(32), listOf(10, 12, 14, 16, 18, 21, 24, 28, 32, 36, 42, 51),
            0.36, 13.8, keywords = listOf("montanha", "mountain", "mtb")),
        bicycle("decathlon-rockrider-st540", "Decathlon", "Rockrider ST 540", BikeType.MOUNTAIN, listOf(32), listOf(11, 13, 15, 18, 21, 24, 28, 32, 36, 42, 46, 50),
            0.35, 14.2, keywords = listOf("montanha", "mountain", "mtb", "rockrider")),
        bicycle("scott-scale-940", "Scott", "Scale 940", BikeType.MOUNTAIN, listOf(32), listOf(10, 12, 14, 16, 18, 21, 24, 28, 32, 36, 42, 52),
            0.36, 11.8, keywords = listOf("montanha", "mountain", "mtb")),

        // -------------------------------------------------------------- Bicycles — hybrid/city
        bicycle("cube-hyde", "Cube", "Hyde", BikeType.HYBRID, listOf(44, 32, 22), listOf(11, 13, 15, 17, 20, 23, 26, 30, 34),
            0.34, 11.8, keywords = listOf("cidade", "híbrida", "hybrid", "trekking")),
        bicycle("orbea-carpe-20", "Orbea", "Carpe 20", BikeType.HYBRID, listOf(42, 34), listOf(11, 13, 15, 17, 19, 21, 24, 28, 32),
            0.34, 11.5, keywords = listOf("cidade", "híbrida", "hybrid")),

        // -------------------------------------------------------------- E-bikes
        ebike("trek-allant-7", "Trek", "Allant+ 7", BikeType.HYBRID, listOf(42), listOf(11, 13, 15, 18, 21, 24, 28, 32, 36, 42),
            0.35, 24.0, 130.0, 625.0, 9.5, keywords = listOf("elétrica", "ebike", "bosch", "cidade")),
        ebike("specialized-turbo-vado-40", "Specialized", "Turbo Vado 4.0", BikeType.HYBRID, listOf(42), listOf(11, 13, 15, 18, 21, 24, 28, 34, 40, 46),
            0.35, 22.7, 130.0, 710.0, 10.0, keywords = listOf("elétrica", "ebike", "cidade")),
        ebike("decathlon-riverside-520e", "Decathlon", "Riverside 520 E", BikeType.MOUNTAIN, listOf(38), listOf(11, 13, 15, 18, 21, 24, 28, 32, 36, 42),
            0.36, 23.5, 130.0, 500.0, 9.0, keywords = listOf("elétrica", "ebike", "montanha", "mtb")),
        ebike("cube-touring-hybrid-one", "Cube", "Touring Hybrid One", BikeType.HYBRID, listOf(38), listOf(11, 13, 15, 17, 20, 23, 26, 30, 34, 38),
            0.35, 24.8, 130.0, 500.0, 9.5, keywords = listOf("elétrica", "ebike", "bosch", "trekking")),
        ebike("gazelle-ultimate-c380", "Gazelle", "Ultimate C380", BikeType.HYBRID, listOf(38), listOf(11, 13, 15, 18, 21, 24, 28, 32, 36, 42),
            0.35, 26.5, 130.0, 500.0, 9.0, keywords = listOf("elétrica", "ebike", "bosch", "cidade")),

        // -------------------------------------------------------------- E-scooters
        escooter("xiaomi-mi-pro-2", "Xiaomi", "Mi Electric Scooter Pro 2", 0.11, 14.2, 100.0, 446.0, 14.0,
            keywords = listOf("trotinete", "scooter", "elétrica")),
        escooter("segway-ninebot-max-g30", "Segway-Ninebot", "Ninebot Max G30", 0.12, 19.1, 100.0, 551.0, 16.0,
            keywords = listOf("trotinete", "scooter", "elétrica")),
        escooter("segway-ninebot-f25", "Segway-Ninebot", "Ninebot F25", 0.11, 15.0, 100.0, 275.0, 13.0,
            keywords = listOf("trotinete", "scooter", "elétrica")),
        escooter("xiaomi-4-ultra", "Xiaomi", "Electric Scooter 4 Ultra", 0.12, 24.0, 100.0, 899.0, 15.0,
            keywords = listOf("trotinete", "scooter", "elétrica")),
    )

    private val byId: Map<String, VehicleCatalogEntry> = entries.associateBy { it.id }

    fun byId(id: String): VehicleCatalogEntry? = byId[id]

    private fun normalize(text: String): String =
        Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace("\\p{M}+".toRegex(), "")
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()

    /** Searches the catalog, optionally restricted to a vehicle type. Results keep catalog order. */
    fun search(query: String, type: VehicleType? = null, limit: Int = 40): List<VehicleCatalogEntry> {
        val tokens = normalize(query).split(' ').filter { it.isNotBlank() }
        return entries.asSequence()
            .filter { type == null || it.vehicleType == type }
            .filter { entry ->
                if (tokens.isEmpty()) return@filter true
                val haystack = normalize(
                    listOf(
                        entry.make, entry.model, entry.displayName, entry.vehicleType.labelPt, entry.vehicleType.labelEn,
                        entry.bikeType?.labelPt.orEmpty(), entry.keywords.joinToString(" "),
                    ).joinToString(" "),
                )
                tokens.all { it in haystack }
            }
            .take(limit)
            .toList()
    }

    /** Catalog entries matching [make]/[model] closely (used to detect already added catalog vehicles). */
    fun findByCatalogId(id: String): VehicleCatalogEntry? = byId[id]
}
