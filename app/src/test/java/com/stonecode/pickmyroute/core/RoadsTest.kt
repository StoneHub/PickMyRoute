package com.stonecode.pickmyroute.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadsTest {
    private val far = RecordedMap("skyway")
    private val close = RecordedMap("deals-gap")
    private val divided = RecordedMap("divided")
    private val tellico = LatLon(35.3626, -84.2955)
    private val robbinsville = LatLon(35.3229, -83.8074)
    // Rounding at each recorded zoom: a tile is 4096 steps wide.
    private val farRoads = Roads(far.streets, far.names, detail = 8.0)
    private val closeRoads = Roads(close.streets, close.names, detail = 1.0)
    private val dividedRoads = Roads(divided.streets, divided.names, detail = 2.0)

    private val onDragon = close.on129()

    private fun PickedRoad.miles() = Line(points).length / METERS_PER_MILE

    @Test fun `one tap picks the whole Cherohala Skyway, zoomed out where the map has no name for it`() {
        val road = farRoads.pick(LatLon(35.3480, -84.0340), 1500.0, far.view)!!
        assertTrue("${road.miles()} mi", road.miles() in 38.0..60.0)
        val line = Line(road.points)
        assertTrue(line.nearest(tellico).off < 4000)
        assertTrue(line.nearest(robbinsville).off < 4000)
    }

    @Test fun `a numbered road is followed through its changes of name`() {
        val road = closeRoads.pick(onDragon, 300.0, null)!!
        assertEquals("primary", road.roadClass)
        assertTrue("${road.miles()}", road.miles() > 4)
    }

    @Test fun `a divided highway is walked one way, not up one side and down the other`() {
        val road = dividedRoads.pick(divided.on129(), 100.0, divided.view)!!
        val crow = meters(road.points.first(), road.points.last())
        assertEquals("US 129", road.name)
        assertTrue(road.miles() > 1.5)
        assertTrue(Line(road.points).length < crow * 1.5)
    }

    @Test fun `a tap in the woods picks nothing`() = assertNull(farRoads.pick(LatLon(35.42, -84.02), 300.0, far.view))

    @Test fun `a wobbly finger stroke snaps to the road under it`() {
        val road = Line(farRoads.pick(LatLon(35.3480, -84.0340), 1500.0, far.view)!!.points)
        val from = road.length * 0.3
        val stroke = (0..60).map { i ->
            val p = road.pointAt(from + i * 400.0)
            LatLon(p.lat + 0.004 * kotlin.math.sin(i * 0.9), p.lon + 0.004 * kotlin.math.cos(i * 1.3))
        }
        val drawn = farRoads.trace(stroke, tolerance = 900.0)
        assertNotNull(drawn)
        val line = Line(drawn!!.points)
        assertTrue("${line.length}", line.length in 60 * 400 * 0.85..60 * 400 * 1.15)
        assertTrue(drawn.points.all { road.nearest(it).off < 60 })
    }

    @Test fun `drawing out and back keeps both directions`() {
        val road = Line(closeRoads.pick(onDragon, 300.0, null)!!.points)
        val out = (0..20).map { road.pointAt(500 + it * 60.0) }
        val drawn = closeRoads.trace(out + out.reversed(), tolerance = 80.0)!!
        assertTrue("${Line(drawn.points).length}", Line(drawn.points).length > 2000)
    }

    /** Drawn on a real map that also handed over rough shapes, with a finger that brushed past a side road. */
    @Test fun `a loosely drawn loop follows the real roads without side trips`() {
        val map = RecordedMap("robbinsville")
        val drawn = Roads(map.streets, map.names, 1.95).trace(map.stroke, tolerance = 400.0)!!
        val line = Line(drawn.points)
        assertEquals("16.7 km of road, no spurs", 16_700.0, line.length, 400.0)
        val bend = LatLon(35.33207, -83.81305) // The rough shapes cut this bend of US 129.
        assertTrue("${line.nearest(bend).off}", line.nearest(bend).off < 15)
    }

    @Test fun `dragging an end shortens the road and drags it back out again`() {
        val road = farRoads.pick(LatLon(35.3480, -84.0340), 1500.0, far.view)!!
        val line = Line(road.points)
        val short = farRoads.moveEnd(road, first = false, finger = line.pointAt(line.length / 2))
        assertEquals(line.length / 2, Line(short.points).length, 600.0)
        assertTrue(meters(short.points.first(), road.points.first()) < 50)
        val long = farRoads.moveEnd(short, first = false, finger = road.points.last())
        assertEquals(line.length, Line(long.points).length, 1500.0)
    }
}
