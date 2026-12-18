package com.roadcopilot.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapOverlayElementsTest {
    @Test
    fun defaultKeepsMapCleanWithRequestedMetrics() {
        val enabled = MapOverlayElements.parse(MapOverlayElements.default)
        assertTrue(MapOverlayElements.DISTANCE in enabled)
        assertTrue(MapOverlayElements.SPEED_LIMIT in enabled)
        assertTrue(MapOverlayElements.SPEED in enabled)
        assertTrue(MapOverlayElements.ETA in enabled)
        assertTrue(MapOverlayElements.SEARCH in enabled)
        assertTrue(MapOverlayElements.CAMERA_CONTROLS in enabled)
        assertFalse(MapOverlayElements.MANEUVER in enabled)
        assertFalse(MapOverlayElements.INTELLIGENCE in enabled)
    }

    @Test
    fun parseDropsUnknownAndDuplicateKeysInCatalogOrder() {
        val parsed = MapOverlayElements.parse(" eta, unknown, speed ,eta,distance ")
        assertEquals(setOf("distance", "speed", "eta"), parsed)
        assertEquals("distance,eta,speed", MapOverlayElements.encode(parsed))
    }

    @Test
    fun withTogglesKeysAndNormalizesOrder() {
        val added = MapOverlayElements.with("speed,eta", MapOverlayElements.HAZARD, true)
        assertEquals("eta,speed,hazard", added)
        val removed = MapOverlayElements.with(added, MapOverlayElements.SPEED, false)
        assertEquals("eta,hazard", removed)
        // Unknown keys are ignored and do not corrupt the persisted value.
        assertEquals("eta,speed", MapOverlayElements.with("speed,eta", "not_an_option", true))
    }

    @Test
    fun catalogContainsMoreOptionsThanDefaultAndAllCanBeEncoded() {
        assertTrue(MapOverlayElements.catalog.size >= 15)
        assertTrue(MapOverlayElements.allKeys.containsAll(MapOverlayElements.defaultKeys))
        assertEquals(MapOverlayElements.catalog.size, MapOverlayElements.parse(MapOverlayElements.all).size)
        assertEquals("", MapOverlayElements.cleanup(""))
    }

    @Test
    fun settingsDefaultUsesCleanOverlaySelection() {
        assertEquals(MapOverlayElements.default, AppSettings().mapOverlayElements)
    }
}
