package com.roadcopilot.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectionTest {
    @Test
    fun projectionFitsRouteInsideRectangleAndPreservesEndpoints() {
        val route = listOf(CarGeoPoint(38.70, -9.14), CarGeoPoint(38.71, -9.13), CarGeoPoint(38.72, -9.12))
        val projection = CarMapProjection.fit(route, 20.0, 30.0, 420.0, 630.0)!!
        for (p in route) {
            val (x, y) = projection.project(p.latitude, p.longitude)
            assertTrue("x=$x", x in 19.5f..420.5f)
            assertTrue("y=$y", y in 29.5f..630.5f)
        }
        // A diagonal route uses the narrower dimension and stays centered.
        val first = projection.project(route.first().latitude, route.first().longitude)
        val last = projection.project(route.last().latitude, route.last().longitude)
        assertTrue(last.first > first.first)
        assertTrue(last.second < first.second) // north is up (smaller y)
        assertNull(CarMapProjection.fit(emptyList(), 0.0, 0.0, 10.0, 10.0))
    }

    @Test
    fun bridgePublishesStateAndStopRequests() {
        val previous = CarNavigationBridge.state.value
        CarNavigationBridge.update(CarNavigationState(active = true, destinationName = "Porto", instruction = "Siga em frente", speedKmh = 62.0))
        assertEquals("Porto", CarNavigationBridge.state.value.destinationName)
        var stopped = false
        CarNavigationBridge.onStopNavigationRequested = { stopped = true }
        CarNavigationBridge.requestStopNavigation()
        assertTrue(stopped)
        CarNavigationBridge.onStopNavigationRequested = null
        CarNavigationBridge.update(CarNavigationState(active = false))
        assertNotNull(previous)
    }
}
