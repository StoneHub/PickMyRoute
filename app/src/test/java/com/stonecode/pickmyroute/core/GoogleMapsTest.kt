package com.stonecode.pickmyroute.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleMapsTest {
    private fun road(id: Int) = Stretch("$id", "Road $id", "primary", listOf(LatLon(35.0 + id, -84.0), LatLon(35.0 + id, -83.5)))
    private fun stops(link: String) = link.substringAfter("waypoints=", "").split("%7C").count { it.isNotEmpty() }

    @Test fun `never sends Google more than its nine points, and always finishes at the finish`() {
        for (roads in 1..12) for (finish in listOf(null, LatLon(30.0, -80.0))) {
            val link = googleMapsLink((1..roads).map(::road), finish)
            assertTrue("$roads roads, ${stops(link)} stops", stops(link) in 1..9)
            if (finish != null) assertTrue("destination=30.00000,-80.00000" in link)
        }
        assertEquals(9, stops(googleMapsLink(listOf(road(1)), LatLon(30.0, -80.0))))
    }
}
