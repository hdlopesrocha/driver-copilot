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
    /** Optional provider/maneuver anchor point used to reconcile offsets with the route geometry. */
    val maneuverPoint: GeoPoint? = null,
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

    fun ordinal(exit: Int, language: String): String = when (normalizedLanguage(language)) {
        "pt" -> "$exit.ª"
        "fr" -> if (exit == 1) "1re" else "${exit}e"
        "es", "it" -> "$exit.ª"
        "de" -> "$exit."
        "pl" -> "$exit."
        else -> when (exit % 100) {
            11, 12, 13 -> "${exit}th"
            else -> when (exit % 10) {
                1 -> "${exit}st"; 2 -> "${exit}nd"; 3 -> "${exit}rd"; else -> "${exit}th"
            }
        }
    }

    private fun normalizedLanguage(language: String): String = language.lowercase(Locale.ROOT).substringBefore('-')

    private fun localizedGenerate(
        lang: String,
        type: ManeuverType,
        modifier: ManeuverModifier,
        roadName: String?,
        ref: String?,
        exitNumber: Int?,
    ): String? {
        val name = roadName?.trim()?.takeIf { it.isNotEmpty() } ?: ref?.trim()?.takeIf { it.isNotEmpty() }
        val isLeft = modifier == ManeuverModifier.LEFT || modifier == ManeuverModifier.SLIGHT_LEFT || modifier == ManeuverModifier.SHARP_LEFT
        val isRight = modifier == ManeuverModifier.RIGHT || modifier == ManeuverModifier.SLIGHT_RIGHT || modifier == ManeuverModifier.SHARP_RIGHT
        val left = isLeft || (!isRight && modifier != ManeuverModifier.U_TURN)
        fun turnPhrase(): String? = when (lang) {
            "fr" -> {
                val dir = when (modifier) {
                    ManeuverModifier.SLIGHT_LEFT -> "légèrement à gauche"; ManeuverModifier.SHARP_LEFT -> "fortement à gauche"
                    ManeuverModifier.LEFT -> "à gauche"; ManeuverModifier.SLIGHT_RIGHT -> "légèrement à droite"
                    ManeuverModifier.SHARP_RIGHT -> "fortement à droite"; ManeuverModifier.RIGHT -> "à droite"
                    else -> "tout droit"
                }
                "Tournez $dir" + (name?.let { " sur $it" } ?: "")
            }
            "es" -> {
                val dir = when (modifier) {
                    ManeuverModifier.SLIGHT_LEFT -> "ligeramente a la izquierda"; ManeuverModifier.SHARP_LEFT -> "bruscamente a la izquierda"
                    ManeuverModifier.LEFT -> "a la izquierda"; ManeuverModifier.SLIGHT_RIGHT -> "ligeramente a la derecha"
                    ManeuverModifier.SHARP_RIGHT -> "bruscamente a la derecha"; ManeuverModifier.RIGHT -> "a la derecha"
                    else -> "recto"
                }
                "Gire $dir" + (name?.let { " en $it" } ?: "")
            }
            "it" -> {
                val dir = when (modifier) {
                    ManeuverModifier.SLIGHT_LEFT -> "leggermente a sinistra"; ManeuverModifier.SHARP_LEFT -> "bruscamente a sinistra"
                    ManeuverModifier.LEFT -> "a sinistra"; ManeuverModifier.SLIGHT_RIGHT -> "leggermente a destra"
                    ManeuverModifier.SHARP_RIGHT -> "bruscamente a destra"; ManeuverModifier.RIGHT -> "a destra"
                    else -> "dritto"
                }
                "Svolta $dir" + (name?.let { " su $it" } ?: "")
            }
            "de" -> {
                val dir = when (modifier) {
                    ManeuverModifier.SLIGHT_LEFT -> "leicht links"; ManeuverModifier.SHARP_LEFT -> "scharf links"
                    ManeuverModifier.LEFT -> "links"; ManeuverModifier.SLIGHT_RIGHT -> "leicht rechts"
                    ManeuverModifier.SHARP_RIGHT -> "scharf rechts"; ManeuverModifier.RIGHT -> "rechts"
                    else -> "geradeaus"
                }
                "Biegen Sie $dir ab" + (name?.let { " auf $it" } ?: "")
            }
            "pl" -> {
                val dir = when (modifier) {
                    ManeuverModifier.SLIGHT_LEFT -> "lekko w lewo"; ManeuverModifier.SHARP_LEFT -> "ostro w lewo"
                    ManeuverModifier.LEFT -> "w lewo"; ManeuverModifier.SLIGHT_RIGHT -> "lekko w prawo"
                    ManeuverModifier.SHARP_RIGHT -> "ostro w prawo"; ManeuverModifier.RIGHT -> "w prawo"
                    else -> "prosto"
                }
                "Skręć $dir" + (name?.let { " w $it" } ?: "")
            }
            else -> null
        }
        fun keepPhrase(): String? = when (lang) {
            "fr" -> "Gardez " + (if (isLeft) "la gauche" else "la droite") + (name?.let { " sur $it" } ?: "")
            "es" -> "Manténgase a la " + (if (isLeft) "izquierda" else "derecha") + (name?.let { " en $it" } ?: "")
            "it" -> "Mantieni la " + (if (isLeft) "sinistra" else "destra") + (name?.let { " su $it" } ?: "")
            "de" -> "Halten Sie sich " + (if (isLeft) "links" else "rechts") + (name?.let { " auf $it" } ?: "")
            "pl" -> "Trzymaj się " + (if (isLeft) "lewej" else "prawej") + (name?.let { " na $it" } ?: "")
            else -> null
        }
        val exitText = exitNumber?.takeIf { it > 0 }?.toString()
        return when (type) {
            ManeuverType.DEPART -> when (lang) {
                "fr" -> if (name != null) "Prenez la route $name" else "Allez tout droit"
                "es" -> if (name != null) "Salga por la $name" else "Siga recto"
                "it" -> if (name != null) "Segui su $name" else "Procedi dritto"
                "de" -> if (name != null) "Fahren Sie auf die $name" else "Fahren Sie los"
                "pl" -> if (name != null) "Jedź drogą $name" else "Ruszaj prosto"
                else -> return null
            }
            ManeuverType.ARRIVE -> when (lang) {
                "fr" -> "Vous êtes arrivé à destination"
                "es" -> "Ha llegado a su destino"
                "it" -> "Hai raggiunto la destinazione"
                "de" -> "Sie haben Ihr Ziel erreicht"
                "pl" -> "Dotarłeś do celu"
                else -> return null
            }
            ManeuverType.TURN -> when (modifier) {
                ManeuverModifier.U_TURN -> when (lang) {
                    "fr" -> "Faites demi-tour"; "es" -> "Haga un cambio de sentido"; "it" -> "Fai inversione a U"
                    "de" -> "Machen Sie eine Kehrtwende"; "pl" -> "Zawróć"; else -> return null
                }
                ManeuverModifier.STRAIGHT, ManeuverModifier.UNKNOWN -> when (lang) {
                    "fr" -> "Continuez tout droit" + (name?.let { " sur $it" } ?: "")
                    "es" -> "Continúe recto" + (name?.let { " por $it" } ?: "")
                    "it" -> "Continua dritto" + (name?.let { " su $it" } ?: "")
                    "de" -> "Fahren Sie geradeaus weiter" + (name?.let { " auf $it" } ?: "")
                    "pl" -> "Jedź prosto" + (name?.let { " drogą $it" } ?: "")
                    else -> return null
                }
                else -> turnPhrase() ?: return null
            }
            ManeuverType.CONTINUE -> when (modifier) {
                ManeuverModifier.U_TURN -> when (lang) {
                    "fr" -> "Faites demi-tour"; "es" -> "Haga un cambio de sentido"; "it" -> "Fai inversione a U"
                    "de" -> "Machen Sie eine Kehrtwende"; "pl" -> "Zawróć"; else -> return null
                }
                else -> keepPhrase() ?: return null
            }
            ManeuverType.NEW_NAME -> when (lang) {
                "fr" -> "Continuez" + (name?.let { " sur $it" } ?: "")
                "es" -> "Continúe" + (name?.let { " por $it" } ?: "")
                "it" -> "Continua" + (name?.let { " su $it" } ?: "")
                "de" -> "Fahren Sie weiter" + (name?.let { " auf $it" } ?: "")
                "pl" -> "Jedź dalej" + (name?.let { " drogą $it" } ?: "")
                else -> return null
            }
            ManeuverType.MERGE -> when (lang) {
                "fr" -> if (isLeft) "Insérez-vous par la gauche" + (name?.let { " sur $it" } ?: "") else "Insérez-vous" + (name?.let { " sur $it" } ?: "")
                "es" -> if (isLeft) "Incorpórese por la izquierda" + (name?.let { " a $it" } ?: "") else "Incorpórese" + (name?.let { " a $it" } ?: "")
                "it" -> if (isLeft) "Immetiti da sinistra" + (name?.let { " su $it" } ?: "") else "Immetiti" + (name?.let { " su $it" } ?: "")
                "de" -> if (isLeft) "Fahren Sie links ein" + (name?.let { " auf $it" } ?: "") else "Fahren Sie ein" + (name?.let { " auf $it" } ?: "")
                "pl" -> if (isLeft) "Włącz się z lewej" + (name?.let { " na $it" } ?: "") else "Włącz się do ruchu" + (name?.let { " na $it" } ?: "")
                else -> return null
            }
            ManeuverType.ON_RAMP -> when (lang) {
                "fr" -> "Prenez la bretelle" + (name?.let { " vers $it" } ?: "")
                "es" -> "Tome la rampa" + (name?.let { " hacia $it" } ?: "")
                "it" -> "Prendi la rampa" + (name?.let { " verso $it" } ?: "")
                "de" -> "Nehmen Sie die Auffahrt" + (name?.let { " auf $it" } ?: "")
                "pl" -> "Wjedź na rampę" + (name?.let { " na $it" } ?: "")
                else -> return null
            }
            ManeuverType.OFF_RAMP -> when (lang) {
                "fr" -> "Prenez la sortie" + (name?.let { " vers $it" } ?: "")
                "es" -> "Tome la salida" + (name?.let { " hacia $it" } ?: "")
                "it" -> "Prendi l'uscita" + (name?.let { " verso $it" } ?: "")
                "de" -> "Nehmen Sie die Ausfahrt" + (name?.let { " auf $it" } ?: "")
                "pl" -> "Zjedź zjazdem" + (name?.let { " na $it" } ?: "")
                else -> return null
            }
            ManeuverType.FORK -> keepPhrase() ?: return null
            ManeuverType.END_OF_ROAD -> when (lang) {
                "fr" -> "Au bout de la route, tournez " + (if (left) "à gauche" else "à droite") + (name?.let { " sur $it" } ?: "")
                "es" -> "Al final de la vía, gire " + (if (left) "a la izquierda" else "a la derecha") + (name?.let { " en $it" } ?: "")
                "it" -> "Alla fine della strada, svolta " + (if (left) "a sinistra" else "a destra") + (name?.let { " su $it" } ?: "")
                "de" -> "Am Ende der Straße biegen Sie " + (if (left) "links" else "rechts") + " ab" + (name?.let { " auf $it" } ?: "")
                "pl" -> "Na końcu drogi skręć " + (if (left) "w lewo" else "w prawo") + (name?.let { " w $it" } ?: "")
                else -> return null
            }
            ManeuverType.ROUNDABOUT -> when (lang) {
                "fr" -> if (exitText != null) "Au rond-point, prenez la ${ordinal(exitNumber!!, "fr")} sortie" + (name?.let { " sur $it" } ?: "") else "Entrez dans le rond-point"
                "es" -> if (exitText != null) "En la rotonda, tome la ${ordinal(exitNumber!!, "es")} salida" + (name?.let { " hacia $it" } ?: "") else "Entre en la rotonda"
                "it" -> if (exitText != null) "Alla rotonda, prendi la ${ordinal(exitNumber!!, "it")} uscita" + (name?.let { " verso $it" } ?: "") else "Entra nella rotonda"
                "de" -> if (exitText != null) "Im Kreisverkehr nehmen Sie die ${ordinal(exitNumber!!, "de")} Ausfahrt" + (name?.let { " auf $it" } ?: "") else "Fahren Sie in den Kreisverkehr"
                "pl" -> if (exitText != null) "Na rondzie zjedź ${exitNumber}. zjazdem" + (name?.let { " na $it" } ?: "") else "Wjedź na rondo"
                else -> return null
            }
            ManeuverType.EXIT_ROUNDABOUT -> when (lang) {
                "fr" -> "Sortez du rond-point" + (name?.let { " sur $it" } ?: "")
                "es" -> "Salga de la rotonda" + (name?.let { " a $it" } ?: "")
                "it" -> "Esci dalla rotonda" + (name?.let { " su $it" } ?: "")
                "de" -> "Verlassen Sie den Kreisverkehr" + (name?.let { " auf $it" } ?: "")
                "pl" -> "Zjedź z ronda" + (name?.let { " na $it" } ?: "")
                else -> return null
            }
            ManeuverType.U_TURN -> when (lang) {
                "fr" -> "Faites demi-tour"; "es" -> "Haga un cambio de sentido"; "it" -> "Fai inversione a U"
                "de" -> "Machen Sie eine Kehrtwende"; "pl" -> "Zawróć"; else -> return null
            }
            ManeuverType.NOTIFICATION -> when (lang) {
                "fr" -> "Continuez" + (name?.let { " vers $it" } ?: "")
                "es" -> "Continúe" + (name?.let { " hacia $it" } ?: "")
                "it" -> "Continua" + (name?.let { " verso $it" } ?: "")
                "de" -> "Fahren Sie weiter" + (name?.let { " in Richtung $it" } ?: "")
                "pl" -> "Kontynuuj" + (name?.let { " w kierunku $it" } ?: "")
                else -> return null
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
        val lang = normalizedLanguage(language)
        if (lang in setOf("fr", "es", "it", "de", "pl")) {
            localizedGenerate(lang, type, modifier, roadName, ref, exitNumber)?.let { return it }
        }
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
