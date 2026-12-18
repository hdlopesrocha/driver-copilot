package com.roadcopilot.intelligence

import com.roadcopilot.vehicle.BikeType
import com.roadcopilot.vehicle.VehicleConfig
import com.roadcopilot.vehicle.VehicleType

data class VehicleEnergyEstimate(
    /** Comparable metric across alternatives: litres for combustion, Wh for electric/human power. */
    val metric: Double,
    val unitLabel: String,
    val consumptionL100: Double? = null,
    val liters: Double? = null,
    val energyWh: Double? = null,
)

/** Vehicle-property-aware route energy/consumption estimate used for the "lowest consumption" strategy. */
object VehicleEnergyEstimator {
    private const val RIDER_KG = 75.0
    private const val FUEL_ENERGY_J_PER_L = 32_000_000.0
    private const val ENGINE_EFFICIENCY = 0.28

    fun estimate(
        vehicle: VehicleConfig?,
        distanceMeters: Double,
        totalAscentMeters: Double?,
        unpavedFraction: Double,
        cargoLoadKg: Double,
        fallbackConsumptionL100: Double? = null,
    ): VehicleEnergyEstimate? {
        val v = vehicle ?: return fallbackConsumptionL100?.takeIf { it > 0.0 }?.let { base ->
            val ref = VehicleConfig()
            val liters = base / 100.0 * (distanceMeters / 1000.0)
            VehicleEnergyEstimate(liters, "L", consumptionL100 = base, liters = liters)
        }
        val km = (distanceMeters / 1000.0).coerceAtLeast(0.001)
        val ascent = (totalAscentMeters ?: 0.0).coerceAtLeast(0.0)
        val cargo = cargoLoadKg.coerceAtLeast(0.0)
        return when {
            v.vehicleType == VehicleType.E_SCOOTER || v.isElectric || v.vehicleType == VehicleType.E_BIKE -> {
                val mass = (v.curbWeightKg ?: 18.0) + cargo + RIDER_KG
                val baseWhKm = v.typicalWhPerKm?.takeIf { it > 0.0 } ?: when (v.vehicleType) {
                    VehicleType.E_SCOOTER -> 15.0
                    VehicleType.E_BIKE -> 9.0
                    else -> 150.0
                }
                val rollingWh = mass * 9.81 * 0.012 * distanceMeters / 3600.0
                val gravityWh = mass * 9.81 * ascent / 3600.0 / 0.75
                val aeroWh = 0.5 * 1.225 * 0.55 * (22.0 / 3.6) * (22.0 / 3.6) * distanceMeters / 3600.0 / 0.75
                val baseWh = baseWhKm * km
                val penalty = 1.0 + unpavedFraction * 0.18 + (cargo / 100.0).coerceAtMost(0.15)
                val wh = (baseWh + rollingWh + gravityWh + aeroWh) * penalty
                VehicleEnergyEstimate(wh, "Wh", energyWh = wh)
            }
            v.vehicleType.isBicycleLike -> {
                val mass = (v.curbWeightKg ?: 12.0) + cargo + RIDER_KG
                val speed = if (v.bikeType == BikeType.MOUNTAIN) 15.0 else 20.0
                val speedMps = speed / 3.6
                val rollingJ = mass * 9.81 * 0.010 * distanceMeters
                val gravityJ = mass * 9.81 * ascent
                // Human gross metabolic efficiency is much lower than a motor; compare relative effort in Wh-equivalent.
                val aeroJ = 0.5 * 1.225 * 0.45 * speedMps * speedMps * distanceMeters
                val effortWh = (rollingJ + gravityJ + aeroJ) / 0.24 / 3600.0
                val penalty = 1.0 + unpavedFraction * (if (v.bikeType == BikeType.MOUNTAIN) 0.06 else 0.20)
                val wh = effortWh * penalty
                VehicleEnergyEstimate(wh, "Wh (esforço)", energyWh = wh)
            }
            else -> {
                val base = v.typicalConsumptionL100?.takeIf { it > 0.0 } ?: fallbackConsumptionL100?.takeIf { it > 0.0 } ?: 6.5
                val curb = v.curbWeightKg ?: 1400.0
                val loadFactor = 1.0 + (cargo / curb).coerceIn(0.0, 1.0) * 0.06
                val fuel = if (v.fuelType == com.roadcopilot.vehicle.FuelType.DIESEL) 35_800_000.0 else FUEL_ENERGY_J_PER_L
                val gravityLiters = (curb + cargo + RIDER_KG) * 9.81 * ascent / (fuel * ENGINE_EFFICIENCY)
                val asL100 = gravityLiters / km * 100.0
                val surfacePenalty = 1.0 + unpavedFraction * 0.15
                val consumption = ((base + asL100) * loadFactor * surfacePenalty).coerceIn(1.0, 80.0)
                val liters = consumption / 100.0 * km
                VehicleEnergyEstimate(liters, "L", consumptionL100 = consumption, liters = liters)
            }
        }
    }
}
