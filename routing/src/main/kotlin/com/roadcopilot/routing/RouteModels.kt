package com.roadcopilot.routing

import com.roadcopilot.geo.GeoPoint
import java.util.Locale

enum class RoutingProfile(val osrmProfile: String, val valhallaCosting: String) {
    CAR("driving", "auto"), BICYCLE("bike", "bicycle"), FOOT("foot", "pedestrian");

    companion object {
        fun fromKey(key: String?): RoutingProfile = entries.firstOrNull { it.name.equals(key, ignoreCase = true) || it.osrmProfile.equals(key, true) } ?: CAR
    }
}

enum class ManeuverType {
    DEPART, ARRIVE, TURN, CONTINUE, NEW_NAME, MERGE, ON_RAMP, OFF_RAMP, FORK, END_OF_ROAD,
    ROUNDABOUT, EXIT_ROUNDABOUT, U_TURN, NOTIFICATION,
}

enum class ManeuverModifier { LEFT, SLIGHT_LEFT, SHARP_LEFT, STRAIGHT, RIGHT, SLIGHT_RIGHT, SHARP_RIGHT, U_TURN, UNKNOWN }

data class RouteStep(
    val index: Int,
    val instruction: String,
    val roadName: String? = null,
    val ref: String? = null,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val maneuverType: ManeuverType,
    val modifier: ManeuverModifier = ManeuverModifier.UNKNOWN,
    val startOffsetMeters: Double,
    val endOffsetMeters: Double,
    val geometry: List<GeoPoint> = emptyList(),
    val exitNumber: Int? = null,
)

data class Route(
    val providerId: String,
    val profile: RoutingProfile,
    val geometry: List<GeoPoint>,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val steps: List<RouteStep>,
    val attribution: String = "© OpenStreetMap contributors (ODbL)",
    val avoidTolls: Boolean = false,
    val avoidHighways: Boolean = false,
    val avoidUnpaved: Boolean = false,
    val rallyMode: Boolean = false,
    val isOffline: Boolean = false,
    val dataSource: String = providerId,
)

data class RouteResponse(val primary: Route, val alternatives: List<Route> = emptyList(), val providerId: String)

data class RouteRequest(
    val origin: GeoPoint,
    val destination: GeoPoint,
    val waypoints: List<GeoPoint> = emptyList(),
    val profile: RoutingProfile = RoutingProfile.CAR,
    val avoidTolls: Boolean = false,
    val avoidHighways: Boolean = false,
    val avoidUnpaved: Boolean = false,
    val rallyMode: Boolean = false,
    val alternatives: Boolean = true,
    val language: String = "pt-PT",
)

interface RoutingProvider {
    val id: String
    suspend fun route(request: RouteRequest): Result<RouteResponse>
}

/** Generates localized turn-by-turn instructions from maneuver semantics. */
object ManeuverTextGenerator {
    private fun pt(language: String): Boolean = language.lowercase(Locale.ROOT).startsWith("pt")

    fun ordinal(exit: Int, language: String): String = if (pt(language)) "$exit.ª" else {
        when (exit % 100) {
            11, 12, 13 -> "${exit}th"
            else -> when (exit % 10) {
                1 -> "${exit}st"; 2 -> "${exit}nd"; 3 -> "${exit}rd"; else -> "${exit}th"
            }
        }
    }

    fun generate(
        type: ManeuverType,
        modifier: ManeuverModifier,
        roadName: String?,
        ref: String? = null,
        exitNumber: Int? = null,
        language: String = "pt-PT",
    ): String {
        val portuguese = pt(language)
        val name = roadName?.trim()?.takeIf { it.isNotEmpty() } ?: ref?.trim()?.takeIf { it.isNotEmpty() }
        val onRoadPt = if (name != null) " na $name" else ""
        val onRoadEn = if (name != null) " onto $name" else ""
        val towardPt = if (name != null) " em direção a $name" else ""
        val towardEn = if (name != null) " toward $name" else ""
        fun turn(dirPt: String, dirEn: String): String =
            if (portuguese) "Vire $dirPt$onRoadPt" else "Turn $dirEn$onRoadEn"
        fun keep(dirPt: String, dirEn: String): String =
            if (portuguese) "Mantenha-se $dirPt$onRoadPt" else "Keep $dirEn$onRoadEn"

        return when (type) {
            ManeuverType.DEPART -> if (portuguese) {
                if (name != null) "Siga pela $name" else "Siga em frente"
            } else if (name != null) "Head out on $name" else "Head out"
            ManeuverType.ARRIVE -> if (portuguese) "Chegou ao destino" else "You have arrived at your destination"
            ManeuverType.TURN -> when (modifier) {
                ManeuverModifier.LEFT, ManeuverModifier.SLIGHT_LEFT, ManeuverModifier.SHARP_LEFT -> when (modifier) {
                    ManeuverModifier.SLIGHT_LEFT -> turn("ligeiramente à esquerda", "slightly left")
                    ManeuverModifier.SHARP_LEFT -> turn("acentuadamente à esquerda", "sharp left")
                    else -> turn("à esquerda", "left")
                }
                ManeuverModifier.RIGHT, ManeuverModifier.SLIGHT_RIGHT, ManeuverModifier.SHARP_RIGHT -> when (modifier) {
                    ManeuverModifier.SLIGHT_RIGHT -> turn("ligeiramente à direita", "slightly right")
                    ManeuverModifier.SHARP_RIGHT -> turn("acentuadamente à direita", "sharp right")
                    else -> turn("à direita", "right")
                }
                ManeuverModifier.U_TURN -> if (portuguese) "Faça inversão de marcha" else "Make a U-turn"
                else -> if (portuguese) "Continue$onRoadPt" else "Continue$onRoadEn"
            }
            ManeuverType.CONTINUE -> when (modifier) {
                ManeuverModifier.SLIGHT_LEFT -> keep("ligeiramente à esquerda", "slightly left")
                ManeuverModifier.SLIGHT_RIGHT -> keep("ligeiramente à direita", "slightly right")
                ManeuverModifier.LEFT -> keep("à esquerda", "left")
                ManeuverModifier.RIGHT -> keep("à direita", "right")
                ManeuverModifier.U_TURN -> if (portuguese) "Faça inversão de marcha" else "Make a U-turn"
                else -> if (portuguese) "Continue em frente$onRoadPt" else "Continue straight$onRoadEn"
            }
            ManeuverType.NEW_NAME -> if (portuguese) "Continue$onRoadPt" else "Continue$onRoadEn"
            ManeuverType.MERGE -> if (modifier == ManeuverModifier.LEFT) {
                if (portuguese) "Junte-se à via pela esquerda$onRoadPt" else "Merge left$onRoadEn"
            } else {
                if (portuguese) "Junte-se à via$onRoadPt" else "Merge$onRoadEn"
            }
            ManeuverType.ON_RAMP -> if (portuguese) "Entre na rampa$onRoadPt" else "Take the ramp$onRoadEn"
            ManeuverType.OFF_RAMP -> if (portuguese) "Saia pela rampa$onRoadPt" else "Take the exit$onRoadEn"
            ManeuverType.FORK -> when (modifier) {
                ManeuverModifier.LEFT, ManeuverModifier.SLIGHT_LEFT, ManeuverModifier.SHARP_LEFT -> keep("pela esquerda", "left")
                else -> keep("pela direita", "right")
            }
            ManeuverType.END_OF_ROAD -> when (modifier) {
                ManeuverModifier.LEFT -> if (portuguese) "No fim da via, vire à esquerda$onRoadPt" else "At the end of the road, turn left$onRoadEn"
                else -> if (portuguese) "No fim da via, vire à direita$onRoadPt" else "At the end of the road, turn right$onRoadEn"
            }
            ManeuverType.ROUNDABOUT -> {
                val exit = exitNumber?.takeIf { it > 0 }
                if (portuguese) {
                    if (exit != null) "Na rotunda, saia na ${ordinal(exit, language)} saída$onRoadPt" else "Entre na rotunda"
                } else {
                    if (exit != null) "At the roundabout, take the ${ordinal(exit, language)} exit$onRoadEn" else "Enter the roundabout"
                }
            }
            ManeuverType.EXIT_ROUNDABOUT -> if (portuguese) "Saia da rotunda$onRoadPt" else "Exit the roundabout$onRoadEn"
            ManeuverType.U_TURN -> if (portuguese) "Faça inversão de marcha" else "Make a U-turn"
            ManeuverType.NOTIFICATION -> if (portuguese) "Continue$towardPt" else "Continue$towardEn"
        }
    }
}

/** Google/Valhalla encoded polyline decoder (precision 5 or 6). */
object PolylineCodec {
    fun decode(encoded: String, precision: Int = 5): List<GeoPoint> {
        val factor = Math.pow(10.0, precision.toDouble())
        val points = ArrayList<GeoPoint>()
        var index = 0
        var lat = 0
        var lon = 0
        while (index < encoded.length) {
            var result = 0
            var shift = 0
            var b: Int
            do {
                if (index >= encoded.length) break
                b = encoded[index++].code - 63
                result = result or ((b and 0x1F) shl shift)
                shift += 5
            } while (b >= 0x20)
            lat += if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)
            if (index >= encoded.length) break
            result = 0; shift = 0
            do {
                if (index >= encoded.length) break
                b = encoded[index++].code - 63
                result = result or ((b and 0x1F) shl shift)
                shift += 5
            } while (b >= 0x20)
            lon += if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)
            points.add(GeoPoint(lat / factor, lon / factor))
        }
        return points
    }
}
