package com.roadcopilot.offline

import java.util.Locale

/** Bicycle travel speed and preference weighting over OSM road classes. */
object BicycleRouting {
    const val MAX_SPEED_KMH = 24.0
    const val MAX_SPEED_MPS = MAX_SPEED_KMH / 3.6

    private val forbiddenClasses = setOf(
        "motorway", "motorway_link", "trunk", "trunk_link", "steps", "corridor", "construction",
        "proposed", "raceway", "bus_guideway", "escape", "platform", "bus_stop", "elevator", "via_ferrata",
        "abandoned", "disused",
    )

    fun isAllowedClass(roadClass: String, avoidUnpaved: Boolean, paved: Boolean?): Boolean {
        val cls = roadClass.lowercase(Locale.ROOT)
        if (cls in forbiddenClasses) return false
        if (avoidUnpaved && paved == false) return false
        if (cls in setOf("footway", "pedestrian") && paved == false) return false
        return true
    }

    fun speedKmh(roadClass: String, paved: Boolean?): Double {
        val cls = roadClass.lowercase(Locale.ROOT)
        val base = when (cls) {
            "cycleway" -> 20.0
            "residential", "living_street" -> 19.0
            "tertiary", "tertiary_link" -> 17.0
            "secondary", "secondary_link" -> 16.0
            "primary", "primary_link" -> 15.0
            "unclassified", "road" -> 16.0
            "service" -> 14.0
            "track" -> if (paved == false) 11.0 else 14.0
            "path", "bridleway" -> 11.0
            "footway", "pedestrian" -> 8.0
            else -> 14.0
        }
        return if (paved == false) minOf(base, 12.0) else base
    }

    /** Multiplier applied to the A* cost (not to the reported duration): quieter, cycle-friendly roads win. */
    fun costMultiplier(roadClass: String): Double = when (roadClass.lowercase(Locale.ROOT)) {
        "cycleway" -> 0.90
        "residential", "living_street" -> 0.95
        "tertiary", "tertiary_link" -> 1.05
        "secondary", "secondary_link" -> 1.20
        "primary", "primary_link" -> 1.45
        "track", "path", "bridleway" -> 1.10
        "footway", "pedestrian" -> 1.35
        else -> 1.0
    }
}
