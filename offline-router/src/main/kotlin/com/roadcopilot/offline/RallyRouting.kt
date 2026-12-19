package com.roadcopilot.offline

/**
 * Rally-mode edge cost weighting. Unpaved/track edges keep their normal travel time (multiplier 1),
 * while paved roads are penalised so the A* search prefers dirt/track roads whenever a reasonable
 * unpaved alternative exists. Multipliers are always >= 1 so the time-based heuristic remains admissible.
 */
object RallyRouting {
    fun multiplier(paved: Boolean?, roadClass: String): Double {
        val cls = roadClass.lowercase()
        val isDirt = paved == false || cls == "track" || cls == "path" || cls == "bridleway"
        if (isDirt) return 1.0
        return when {
            cls == "motorway" || cls == "motorway_link" || cls == "trunk" || cls == "trunk_link" -> 8.0
            cls.endsWith("_link") || cls == "primary" || cls == "secondary" -> 5.0
            cls == "tertiary" -> 3.5
            cls in setOf("unclassified", "residential", "living_street", "service", "road") ->
                if (paved == true) 2.5 else 1.5
            else -> if (paved == true) 2.5 else 1.0
        }
    }
}
