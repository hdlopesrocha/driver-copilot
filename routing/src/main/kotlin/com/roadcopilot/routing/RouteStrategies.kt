package com.roadcopilot.routing

import com.roadcopilot.vehicle.BikeType
import com.roadcopilot.vehicle.VehicleConfig

/** Route preference selected while planning a route. */
enum class RouteStrategy(val labelPt: String, val labelEn: String, val descriptionPt: String) {
    BALANCED("Recomendada", "Recommended", "Equilíbrio entre segurança, conforto, tempo e consumo para o veículo ativo."),
    SHORTEST_DISTANCE("Mais curta", "Shortest", "Minimiza a distância total percorrida."),
    LOWEST_ELEVATION("Menos subida", "Least climb", "Minimiza o acumulado de elevação positiva."),
    ROAD("Estrada", "Road", "Prefere estradas pavimentadas e evita caminhos/trilhos não pavimentados."),
    DIRT("Caminhos de terra", "Dirt roads", "Prefere trilhos, pistas e estradas não pavimentadas; pode usar caminhos de terra e estradas de acesso."),
    EASIEST("Mais fácil", "Easiest", "Prefere o percurso com menos curvas, perigos e dificuldade de condução."),
    LOWEST_CONSUMPTION("Menor consumo", "Lowest consumption", "Minimiza o consumo/energia estimado para as propriedades do veículo."),
    NO_TOLLS("Sem portagens", "No tolls", "Evita vias com portagem."),
    NO_HIGHWAYS("Sem autoestradas", "No highways", "Evita autoestradas e vias rápidas."),
    ;

    companion object {
        fun fromKey(key: String?): RouteStrategy = entries.firstOrNull { it.name.equals(key, ignoreCase = true) } ?: BALANCED
    }
}

/** User-selectable planning options after vehicle-aware sanitization. */
data class RoutePlanOptions(
    val strategy: RouteStrategy = RouteStrategy.BALANCED,
    val profile: RoutingProfile = RoutingProfile.CAR,
    val avoidTolls: Boolean = false,
    val avoidHighways: Boolean = false,
    val avoidUnpaved: Boolean = false,
    val rallyMode: Boolean = false,
    val cargoLoadKg: Double = 0.0,
)

/**
 * Adapts routing profile and avoid/strategy preferences to the active vehicle:
 * bicycles/e-bikes/e-scooters always use the bicycle profile and never motorways; road bikes and
 * e-scooters avoid unpaved paths, mountain bikes allow trails unless "Estrada" is selected, and
 * rally mode only applies to motor vehicles.
 */
object RoutePlanPolicy {
    fun effectiveProfile(vehicle: VehicleConfig?, requestedProfile: RoutingProfile): RoutingProfile {
        if (requestedProfile == RoutingProfile.FOOT) return RoutingProfile.FOOT
        if (vehicle?.isCycleLike == true) return RoutingProfile.BICYCLE
        return requestedProfile
    }

    fun normalize(options: RoutePlanOptions, vehicle: VehicleConfig?): RoutePlanOptions {
        val profile = effectiveProfile(vehicle, options.profile)
        val bicycle = profile == RoutingProfile.BICYCLE
        val strategy = options.strategy
        var avoidTolls = options.avoidTolls || strategy == RouteStrategy.NO_TOLLS
        var avoidHighways = options.avoidHighways || strategy == RouteStrategy.NO_HIGHWAYS || bicycle
        var avoidUnpaved = options.avoidUnpaved || strategy == RouteStrategy.ROAD
        if (strategy == RouteStrategy.DIRT) avoidUnpaved = false
        val bikeType = vehicle?.bikeType
        if (bicycle) {
            when {
                vehicle?.vehicleType?.name == "E_SCOOTER" -> avoidUnpaved = true
                bikeType == BikeType.ROAD -> avoidUnpaved = true
                bikeType == BikeType.MOUNTAIN -> if (strategy != RouteStrategy.ROAD) avoidUnpaved = false
            }
            avoidHighways = true
        }
        val dirtStrategy = strategy == RouteStrategy.DIRT && !bicycle && profile != RoutingProfile.FOOT
        val rally = if (bicycle || profile == RoutingProfile.FOOT) false else options.rallyMode || dirtStrategy
        if (rally) avoidUnpaved = false
        return RoutePlanOptions(
            strategy = strategy,
            profile = profile,
            avoidTolls = avoidTolls,
            avoidHighways = avoidHighways,
            avoidUnpaved = avoidUnpaved,
            rallyMode = rally,
            cargoLoadKg = options.cargoLoadKg.coerceIn(0.0, 2000.0),
        )
    }

    /** Strategies applicable to each vehicle/profile; bicycle/foot hide motor-vehicle-only options. */
    fun supportedStrategies(profile: RoutingProfile, vehicle: VehicleConfig? = null): List<RouteStrategy> {
        val effective = effectiveProfile(vehicle, profile)
        return when (effective) {
            RoutingProfile.BICYCLE -> RouteStrategy.entries.filter { it != RouteStrategy.NO_TOLLS && it != RouteStrategy.DIRT }
            RoutingProfile.FOOT -> RouteStrategy.entries.filter { it != RouteStrategy.DIRT }
            RoutingProfile.CAR -> RouteStrategy.entries
        }
    }

    /** Average cruising speed used for imported tracks/profiles when no provider duration exists. */
    fun averageSpeedKmh(profile: RoutingProfile, vehicle: VehicleConfig?): Double = when (effectiveProfile(vehicle, profile)) {
        RoutingProfile.FOOT -> 5.0
        RoutingProfile.BICYCLE -> when (vehicle?.vehicleType?.name) {
            "E_SCOOTER" -> 20.0
            "E_BIKE" -> 21.0
            else -> if (vehicle?.bikeType == BikeType.MOUNTAIN) 15.0 else 18.0
        }
        RoutingProfile.CAR -> when (vehicle?.vehicleType?.name) {
            "MOTORCYCLE" -> 65.0
            "TRUCK" -> 45.0
            else -> 55.0
        }
    }
}
