package com.roadcopilot.vehicle

/** All standard OBD-II parameters and derived/extension parameters known to the application. */
enum class ParameterId(val unit: ParameterUnit, val labelPt: String, val labelEn: String, val derived: Boolean = false) {
    ENGINE_LOAD(ParameterUnit.PERCENT, "Carga do motor", "Engine load"),
    COOLANT_TEMPERATURE(ParameterUnit.CELSIUS, "Temperatura do líquido de refrigeração", "Coolant temperature"),
    STFT_BANK1(ParameterUnit.PERCENT, "Ajuste de combustível curto (Banco 1)", "Short-term fuel trim (Bank 1)"),
    LTFT_BANK1(ParameterUnit.PERCENT, "Ajuste de combustível longo (Banco 1)", "Long-term fuel trim (Bank 1)"),
    INTAKE_MANIFOLD_PRESSURE(ParameterUnit.KPA, "Pressão do coletor de admissão", "Intake manifold pressure"),
    ENGINE_RPM(ParameterUnit.RPM, "Rotação do motor", "Engine RPM"),
    VEHICLE_SPEED(ParameterUnit.KMH, "Velocidade do veículo", "Vehicle speed"),
    TIMING_ADVANCE(ParameterUnit.DEGREES, "Avanço de ignição", "Timing advance"),
    INTAKE_AIR_TEMPERATURE(ParameterUnit.CELSIUS, "Temperatura do ar admitido", "Intake air temperature"),
    MAF(ParameterUnit.GRAMS_PER_SECOND, "Fluxo de ar (MAF)", "Mass air flow"),
    THROTTLE_POSITION(ParameterUnit.PERCENT, "Abertura da borboleta", "Throttle position"),
    RUN_TIME(ParameterUnit.SECONDS, "Tempo de funcionamento do motor", "Engine run time"),
    DISTANCE_WITH_MIL(ParameterUnit.KILOMETERS, "Distância com luz de avaria acesa", "Distance with MIL on"),
    FUEL_LEVEL(ParameterUnit.PERCENT, "Nível de combustível", "Fuel level"),
    BAROMETRIC_PRESSURE(ParameterUnit.KPA, "Pressão barométrica", "Barometric pressure"),
    AMBIENT_AIR_TEMPERATURE(ParameterUnit.CELSIUS, "Temperatura ambiente", "Ambient air temperature"),
    ENGINE_OIL_TEMPERATURE(ParameterUnit.CELSIUS, "Temperatura do óleo do motor", "Engine oil temperature"),
    ENGINE_FUEL_RATE(ParameterUnit.LITERS_PER_HOUR, "Consumo instantâneo (caudal)", "Engine fuel rate"),
    CONTROL_MODULE_VOLTAGE(ParameterUnit.VOLTS, "Tensão do módulo de controlo", "Control module voltage"),
    ABSOLUTE_LOAD(ParameterUnit.PERCENT, "Carga absoluta", "Absolute load"),
    COMMANDED_EQUIVALENCE_RATIO(ParameterUnit.EQUIVALENCE_RATIO, "Razão ar/combustível comandada", "Commanded equivalence ratio"),
    RELATIVE_THROTTLE_POSITION(ParameterUnit.PERCENT, "Posição relativa da borboleta", "Relative throttle position"),
    ACCELERATOR_PEDAL_D(ParameterUnit.PERCENT, "Posição do acelerador (D)", "Accelerator pedal position D"),
    ACCELERATOR_PEDAL_E(ParameterUnit.PERCENT, "Posição do acelerador (E)", "Accelerator pedal position E"),
    ACCELERATOR_PEDAL_F(ParameterUnit.PERCENT, "Posição do acelerador (F)", "Accelerator pedal position F"),
    FUEL_RAIL_PRESSURE_RELATIVE(ParameterUnit.KPA, "Pressão relativa da rampa de injeção", "Fuel rail pressure (relative)"),
    FUEL_RAIL_PRESSURE_GAUGE(ParameterUnit.KPA, "Pressão da rampa de injeção", "Fuel rail pressure (gauge)"),
    CATALYST_TEMPERATURE(ParameterUnit.CELSIUS, "Temperatura do catalisador", "Catalyst temperature"),
    DRIVER_DEMAND_TORQUE(ParameterUnit.PERCENT, "Binário solicitado pelo condutor", "Driver demand torque"),
    ACTUAL_ENGINE_TORQUE(ParameterUnit.PERCENT, "Binário efetivo do motor", "Actual engine torque"),
    ENGINE_REFERENCE_TORQUE(ParameterUnit.NEWTON_METERS, "Binário de referência do motor", "Engine reference torque"),
    FUEL_RAIL_ABSOLUTE_PRESSURE(ParameterUnit.KPA, "Pressão absoluta da rampa", "Fuel rail absolute pressure"),
    HYBRID_BATTERY_LIFE(ParameterUnit.PERCENT, "Vida restante da bateria híbrida", "Hybrid battery remaining life"),

    // Derived / computed parameters (always marked estimated=true in samples).
    INSTANT_CONSUMPTION(ParameterUnit.LITERS_PER_100KM, "Consumo instantâneo", "Instant consumption", derived = true),
    AVERAGE_CONSUMPTION(ParameterUnit.LITERS_PER_100KM, "Consumo médio", "Average consumption", derived = true),
    ESTIMATED_RANGE(ParameterUnit.KILOMETERS, "Autonomia estimada", "Estimated range", derived = true),
    LONGITUDINAL_ACCELERATION(ParameterUnit.METERS_PER_SECOND_SQUARED, "Aceleração longitudinal", "Longitudinal acceleration", derived = true),
    LATERAL_ACCELERATION(ParameterUnit.METERS_PER_SECOND_SQUARED, "Aceleração lateral", "Lateral acceleration", derived = true),

    // Extension parameters. Only present when exposed by a validated vehicle-specific source.
    CURRENT_GEAR(ParameterUnit.GEAR, "Mudança atual", "Current gear"),
    TRANSMISSION_TEMPERATURE(ParameterUnit.CELSIUS, "Temperatura da caixa de velocidades", "Transmission temperature"),
    OIL_PRESSURE(ParameterUnit.KPA, "Pressão do óleo", "Oil pressure"),
    TIRE_PRESSURE_FL(ParameterUnit.KPA, "Pressão do pneu dianteiro esquerdo", "Front-left tire pressure"),
    TIRE_PRESSURE_FR(ParameterUnit.KPA, "Pressão do pneu dianteiro direito", "Front-right tire pressure"),
    TIRE_PRESSURE_RL(ParameterUnit.KPA, "Pressão do pneu traseiro esquerdo", "Rear-left tire pressure"),
    TIRE_PRESSURE_RR(ParameterUnit.KPA, "Pressão do pneu traseiro direito", "Rear-right tire pressure"),
    TIRE_TEMPERATURE_FL(ParameterUnit.CELSIUS, "Temperatura do pneu dianteiro esquerdo", "Front-left tire temperature"),
    TIRE_TEMPERATURE_FR(ParameterUnit.CELSIUS, "Temperatura do pneu dianteiro direito", "Front-right tire temperature"),
    TIRE_TEMPERATURE_RL(ParameterUnit.CELSIUS, "Temperatura do pneu traseiro esquerdo", "Rear-left tire temperature"),
    TIRE_TEMPERATURE_RR(ParameterUnit.CELSIUS, "Temperatura do pneu traseiro direito", "Rear-right tire temperature"),
    BATTERY_STATE_OF_CHARGE(ParameterUnit.PERCENT, "Estado de carga da bateria", "Battery state of charge"),
    BATTERY_TEMPERATURE(ParameterUnit.CELSIUS, "Temperatura da bateria", "Battery temperature"),
    MOTOR_POWER(ParameterUnit.KILOWATTS, "Potência do motor elétrico", "Electric motor power"),
    MOTOR_SPEED(ParameterUnit.RPM, "Rotação do motor elétrico", "Electric motor speed"),
    REGENERATIVE_POWER(ParameterUnit.KILOWATTS, "Potência de regeneração", "Regenerative power"),
    ;

    val isTireParameter: Boolean get() = name.startsWith("TIRE_")
}

enum class ParameterUnit(val symbol: String) {
    PERCENT("%"), RPM("rpm"), KMH("km/h"), CELSIUS("°C"), KPA("kPa"), GRAMS_PER_SECOND("g/s"), VOLTS("V"),
    LITERS("L"), LITERS_PER_HOUR("L/h"), LITERS_PER_100KM("L/100km"), KILOMETERS("km"), SECONDS("s"),
    DEGREES("°"), EQUIVALENCE_RATIO("λ"), NEWTON_METERS("Nm"), GEAR(""), METERS_PER_SECOND_SQUARED("m/s²"), KILOWATTS("kW"),
}

enum class TelemetrySource { OBD_II, GPS, IMU, ESTIMATED, SIMULATION, VEHICLE_PROFILE }

enum class TelemetryStatus { AVAILABLE, UNSUPPORTED, DISCONNECTED, STALE, INVALID }

/** One telemetry measurement. [estimated] distinguishes real measurements from derived estimates. */
data class TelemetrySample(
    val parameter: ParameterId,
    val value: Double?,
    val unit: ParameterUnit,
    val source: TelemetrySource,
    val timestampMillis: Long,
    val status: TelemetryStatus,
    val estimated: Boolean = false,
    val confidence: Double? = null,
    val refreshIntervalMs: Long? = null,
    val raw: String? = null,
) {
    val isRealMeasurement: Boolean get() = !estimated && source != TelemetrySource.ESTIMATED && source != TelemetrySource.SIMULATION
    val isFiniteValue: Boolean get() = value != null && value.isFinite()
}

// ------------------------------------------------------------------ vehicle configuration

enum class FuelType(val labelPt: String, val labelEn: String) {
    PETROL("Gasolina", "Petrol"), DIESEL("Gasóleo", "Diesel"), LPG("GPL", "LPG"), CNG("Gás natural", "CNG"),
    ELECTRIC("Eletricidade", "Electric"), OTHER("Outro", "Other"),
}

enum class EngineType(val labelPt: String, val labelEn: String) {
    PETROL("Gasolina", "Petrol"), DIESEL("Gasóleo", "Diesel"), HYBRID_PETROL("Híbrido gasolina", "Petrol hybrid"),
    HYBRID_DIESEL("Híbrido gasóleo", "Diesel hybrid"), PLUG_IN_HYBRID("Híbrido plug-in", "Plug-in hybrid"),
    ELECTRIC("Elétrico", "Electric"), OTHER("Outro", "Other"),
}

enum class TransmissionType(val labelPt: String, val labelEn: String) {
    MANUAL("Manual", "Manual"), AUTOMATIC("Automática", "Automatic"), DUAL_CLUTCH("Dupla embreagem", "Dual-clutch"),
    CVT("CVT", "CVT"), HYBRID("Híbrida", "Hybrid"), ELECTRIC("Elétrica (veículo elétrico)", "Electric (EV)"),
}

enum class VehicleType(val labelPt: String, val labelEn: String) {
    CAR("Automóvel", "Car"),
    VAN("Furgão", "Van"),
    TRUCK("Camião", "Truck"),
    MOTORCYCLE("Motociclo", "Motorcycle"),
    BICYCLE("Bicicleta", "Bicycle"),
    E_BIKE("Bicicleta elétrica", "E-bike"),
    E_SCOOTER("Trotinete elétrica", "E-scooter");

    val isCycleLike: Boolean get() = this == BICYCLE || this == E_BIKE || this == E_SCOOTER
    val isBicycleLike: Boolean get() = this == BICYCLE || this == E_BIKE
    val isMotorized: Boolean get() = this != BICYCLE
}

enum class BikeType(val labelPt: String, val labelEn: String) {
    ROAD("Estrada", "Road"),
    MOUNTAIN("Montanha", "Mountain"),
    HYBRID("Híbrida / cidade", "Hybrid / city"),
}

data class TorquePoint(val rpm: Double, val torqueNm: Double)

/** Vehicle-specific characteristics. Unknown data stays null/empty and lowers advisor confidence. */
data class VehicleConfig(
    val id: String = "default",
    val name: String = "O meu veículo",
    val make: String? = null,
    val model: String? = null,
    val year: Int? = null,
    val vin: String? = null,
    val engineType: EngineType = EngineType.PETROL,
    val fuelType: FuelType = FuelType.PETROL,
    val transmissionType: TransmissionType = TransmissionType.MANUAL,
    val displacementCc: Int? = null,
    val maxRpm: Double = 6500.0,
    val idleRpm: Double = 800.0,
    val recommendedRpmMin: Double? = null,
    val recommendedRpmMax: Double? = null,
    val torqueCurve: List<TorquePoint> = emptyList(),
    val gearCount: Int? = 6,
    /** Gear ratios ordered from first gear to top gear. Empty when unknown. */
    val gearRatios: List<Double> = emptyList(),
    val finalDriveRatio: Double? = null,
    /** Effective wheel rolling radius used only to validate gear/RPM plausibility (metres). */
    val wheelRadiusMeters: Double = 0.31,
    val tankCapacityLiters: Double? = null,
    val fuelPricePerLiter: Double? = null,
    val userValidated: Boolean = false,
    // Vehicle category and physical properties used by bicycle mode, route options and gear advice.
    val vehicleType: VehicleType = VehicleType.CAR,
    val bikeType: BikeType? = null,
    /** Front chainring teeth (pedaleira), e.g. [50, 34]. */
    val chainringsTeeth: List<Int> = emptyList(),
    /** Rear cassette sprocket teeth, e.g. [11, 13, 15, ...]. */
    val cassetteTeeth: List<Int> = emptyList(),
    /** Curb/vehicle mass (kg), excluding cargo. */
    val curbWeightKg: Double? = null,
    /** Maximum permitted cargo/payload (kg), when known. */
    val maxLoadKg: Double? = null,
    /** Typical/indicative consumption for ICE route estimates (L/100 km). */
    val typicalConsumptionL100: Double? = null,
    /** Battery capacity for electric bikes/scooters/EVs (Wh). */
    val batteryCapacityWh: Double? = null,
    /** Typical energy consumption for electric bikes/scooters (Wh/km). */
    val typicalWhPerKm: Double? = null,
) {
    val isElectric: Boolean
        get() = engineType == EngineType.ELECTRIC || fuelType == FuelType.ELECTRIC || transmissionType == TransmissionType.ELECTRIC
    val isManual: Boolean get() = transmissionType == TransmissionType.MANUAL
    val isCycleLike: Boolean get() = vehicleType.isCycleLike
    val isBicycleLike: Boolean get() = vehicleType.isBicycleLike
    val usesBicycleTransmission: Boolean get() = vehicleType.isBicycleLike && chainringsTeeth.isNotEmpty() && cassetteTeeth.isNotEmpty()
    val isHybrid: Boolean
        get() = engineType == EngineType.HYBRID_PETROL || engineType == EngineType.HYBRID_DIESEL ||
            engineType == EngineType.PLUG_IN_HYBRID || transmissionType == TransmissionType.HYBRID
    val hasGearRatios: Boolean get() = gearRatios.size >= 2 && finalDriveRatio != null && finalDriveRatio > 0.0

    /** Default engine RPM limits by engine type when the user has not provided them. */
    fun safeMaxRpm(): Double = maxRpm.coerceIn(2_500.0, 12_000.0)
    fun idleRpmSafe(): Double = idleRpm.coerceIn(400.0, 1_500.0).coerceAtMost(safeMaxRpm() * 0.5)

    /** Manufacturer-validated range or a conservative engine-type default. */
    fun operatingRange(): ClosedFloatingPointRange<Double> {
        val max = safeMaxRpm()
        val idle = idleRpmSafe()
        val defaultLow = when (engineType) {
            EngineType.DIESEL, EngineType.HYBRID_DIESEL -> 1_400.0
            EngineType.ELECTRIC -> 0.0
            else -> 1_500.0
        }
        val defaultHigh = when (engineType) {
            EngineType.DIESEL, EngineType.HYBRID_DIESEL -> max * 0.62
            else -> max * 0.55
        }
        val userLow = recommendedRpmMin
        val userHigh = recommendedRpmMax
        val low = (userLow ?: defaultLow).coerceIn(idle * 0.8, max * 0.75)
        val high = (userHigh ?: defaultHigh).coerceIn(low + 500.0, max * 0.85)
        return low..high
    }

    /** Interpolated engine torque (Nm) at [rpm] from the torque curve, or null when unknown. */
    fun torqueAt(rpm: Double): Double? {
        if (torqueCurve.size < 2) return null
        val sorted = torqueCurve.sortedBy { it.rpm }
        if (rpm <= sorted.first().rpm) return sorted.first().torqueNm
        if (rpm >= sorted.last().rpm) return sorted.last().torqueNm
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]
            val b = sorted[i + 1]
            if (rpm in a.rpm..b.rpm && b.rpm > a.rpm) {
                val f = (rpm - a.rpm) / (b.rpm - a.rpm)
                return a.torqueNm + (b.torqueNm - a.torqueNm) * f
            }
        }
        return null
    }

    /** Total drive ratio (gear ratio * final drive) for a 1-based gear, or null when unknown. */
    fun totalRatioFor(gear: Int): Double? {
        if (gearRatios.isEmpty() || finalDriveRatio == null || finalDriveRatio <= 0.0) return null
        if (gear !in 1..gearRatios.size) return null
        return gearRatios[gear - 1] * finalDriveRatio
    }

    /** Expected engine RPM for a speed and gear when ratios are known (used for plausibility only). */
    fun expectedRpmFor(speedKmh: Double, gear: Int): Double? {
        val ratio = totalRatioFor(gear) ?: return null
        val wheelRadius = wheelRadiusMeters.coerceIn(0.2, 0.6)
        val wheelRps = (speedKmh / 3.6) / (2.0 * Math.PI * wheelRadius)
        return wheelRps * ratio * 60.0
    }

    /** Engine RPM expected after changing from [currentGear] to [targetGear] at the same speed. */
    fun predictedRpmAfterShift(currentRpm: Double, currentGear: Int, targetGear: Int): Double? {
        val current = totalRatioFor(currentGear) ?: return null
        val target = totalRatioFor(targetGear) ?: return null
        if (current <= 0.0) return null
        return currentRpm * (target / current)
    }

    fun gearLabel(gear: Int?): String = when (gear) {
        null -> "—"
        0 -> "N"
        -1 -> "R"
        else -> gear.toString()
    }

    /** Bicycle development (metres travelled per crank revolution) for a chainring/rear sprocket tooth pair. */
    fun bicycleDevelopmentMeters(chainringTeeth: Int, sprocketTeeth: Int): Double? {
        if (chainringTeeth <= 0 || sprocketTeeth <= 0) return null
        val radius = wheelRadiusMeters.coerceIn(0.15, 0.6)
        return 2.0 * Math.PI * radius * (chainringTeeth.toDouble() / sprocketTeeth.toDouble())
    }

    /** Estimated pedalling cadence (rpm) at [speedKmh] for a chainring/rear sprocket combination. */
    fun bicycleCadenceRpm(speedKmh: Double, chainringTeeth: Int, sprocketTeeth: Int): Double? {
        val dev = bicycleDevelopmentMeters(chainringTeeth, sprocketTeeth) ?: return null
        if (dev <= 1e-6) return null
        return (speedKmh / 3.6) / dev * 60.0
    }

    /** Consistency issues; empty list means the configuration is usable. */
    fun validate(): List<String> {
        val issues = ArrayList<String>()
        if (vehicleType.isCycleLike) {
            if (chainringsTeeth.any { it !in 20..60 }) issues.add("chainrings_invalid")
            if (cassetteTeeth.any { it !in 9..60 }) issues.add("cassette_invalid")
            if (curbWeightKg != null && curbWeightKg !in 1.0..400.0) issues.add("curbWeight_invalid")
            if (maxLoadKg != null && maxLoadKg <= 0.0) issues.add("maxLoad_invalid")
            if (typicalConsumptionL100 != null && typicalConsumptionL100 <= 0.0) issues.add("consumption_invalid")
            if (batteryCapacityWh != null && batteryCapacityWh <= 0.0) issues.add("battery_invalid")
            if (typicalWhPerKm != null && typicalWhPerKm <= 0.0) issues.add("energy_invalid")
            return issues
        }
        if (maxRpm !in 2_500.0..12_000.0) issues.add("maxRpm_out_of_range")
        if (idleRpm < 400.0 || idleRpm >= maxRpm) issues.add("idleRpm_invalid")
        if (gearCount != null && gearCount !in 1..12) issues.add("gearCount_invalid")
        if (gearCount != null && gearRatios.isNotEmpty() && gearRatios.size != gearCount) issues.add("gearRatios_count_mismatch")
        if (gearRatios.any { it <= 0.0 || it > 10.0 }) issues.add("gearRatios_invalid")
        if (finalDriveRatio != null && finalDriveRatio !in 1.0..10.0) issues.add("finalDriveRatio_invalid")
        if (recommendedRpmMin != null && recommendedRpmMax != null && recommendedRpmMin >= recommendedRpmMax) issues.add("rpm_range_invalid")
        if (transmissionType != TransmissionType.MANUAL && transmissionType != TransmissionType.AUTOMATIC &&
            transmissionType != TransmissionType.DUAL_CLUTCH && transmissionType != TransmissionType.CVT &&
            transmissionType != TransmissionType.HYBRID && transmissionType != TransmissionType.ELECTRIC
        ) issues.add("transmission_invalid")
        return issues
    }

    companion object {
        fun defaultPetrolManual() = VehicleConfig()
        fun defaultDieselManual() = VehicleConfig(
            name = "Veículo diesel", engineType = EngineType.DIESEL, fuelType = FuelType.DIESEL, maxRpm = 4_500.0, idleRpm = 800.0, gearCount = 6,
        )
        fun defaultAutomaticPetrol() = VehicleConfig(
            name = "Veículo automático", transmissionType = TransmissionType.AUTOMATIC, gearCount = 6,
        )
        fun defaultElectric() = VehicleConfig(
            name = "Veículo elétrico", engineType = EngineType.ELECTRIC, fuelType = FuelType.ELECTRIC,
            transmissionType = TransmissionType.ELECTRIC, maxRpm = 12_000.0, idleRpm = 0.0, gearCount = 1, gearRatios = listOf(1.0), finalDriveRatio = 9.0,
        )
    }
}

// ------------------------------------------------------------------ OBD / diagnostic models

enum class DtcKind(val mode: Int, val labelPt: String, val labelEn: String) {
    STORED(3, "Memorizados", "Stored"), PENDING(7, "Pendentes", "Pending"), PERMANENT(10, "Permanentes", "Permanent"),
}

data class DtcRecord(val code: String, val kind: DtcKind) {
    override fun toString(): String = "$code(${kind.name})"
}

enum class DtcSeverity { INFO, LOW, MEDIUM, HIGH }

data class ReadinessMonitor(val key: String, val namePt: String, val nameEn: String, val supported: Boolean, val complete: Boolean)

data class MonitorStatus(
    val milOn: Boolean,
    val dtcCount: Int,
    val compressionIgnition: Boolean,
    val monitors: List<ReadinessMonitor>,
    val rawBytes: List<Int> = emptyList(),
) {
    val incompleteMonitors: List<ReadinessMonitor> get() = monitors.filter { it.supported && !it.complete }
}

data class AdapterInfo(
    val identifier: String,
    val firmware: String? = null,
    val voltage: Double? = null,
    val protocolCode: String? = null,
    val protocolName: String? = null,
    val isCan: Boolean = true,
    val supportedPids: Set<Int> = emptySet(),
    val isSimulated: Boolean = false,
)

sealed interface ObdConnectionStatus {
    data object Disconnected : ObdConnectionStatus
    data object Connecting : ObdConnectionStatus
    data object Initializing : ObdConnectionStatus
    data class Connected(val adapter: AdapterInfo, val connectedAtMillis: Long) : ObdConnectionStatus
    data class Reconnecting(val attempt: Int, val reason: String) : ObdConnectionStatus
    data class Failed(val reason: String) : ObdConnectionStatus
}

enum class ObdErrorKind { NO_DATA, UNABLE_TO_CONNECT, BUS_INIT_ERROR, CAN_ERROR, STOPPED, UNKNOWN_COMMAND, TIMEOUT, ADAPTER_ERROR, MALFORMED, NOT_CONNECTED }

sealed interface ObdReadResult {
    data class Value(val value: Double, val raw: String) : ObdReadResult
    data class NoData(val raw: String) : ObdReadResult
    data class Error(val kind: ObdErrorKind, val raw: String) : ObdReadResult
}

/** Parameter exposed by a vehicle-specific extension. */
data class ExtensionParameter(
    val parameter: ParameterId,
    val command: String,
    val decode: (List<Int>) -> Double?,
    val refreshIntervalMs: Long = 2_000,
    val validated: Boolean = false,
    val note: String = "",
)
