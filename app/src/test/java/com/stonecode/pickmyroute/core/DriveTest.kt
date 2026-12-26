package com.stonecode.pickmyroute.core

import org.junit.Assert.assertEquals
import org.junit.Test

class DriveTest {
    private val here = LatLon(35.0, -84.0)
    private fun road(id: String, from: Double, to: Double) =
        Stretch(id, id, "primary", listOf(LatLon(35.0, from), LatLon(35.0, to)))
    private fun Drive.order() = roads.joinToString("") { it.id }

    @Test fun `a new road goes where it adds the least driving`() {
        val far = road("c", -83.2, -83.0)
        val near = road("a", -83.9, -83.8)
        val between = road("b", -83.6, -83.4)
        val drive = Drive("d", finish = Place("End", LatLon(35.0, -82.9)))
        assertEquals("abc", drive.adding(far, here).adding(near, here).adding(between, here).order())
    }

    @Test fun `roads picked backwards are turned to face the way you'll arrive`() {
        val drive = Drive("d").adding(road("a", -83.8, -83.9), here).adding(road("b", -83.4, -83.6), here)
        assertEquals(listOf(-83.9, -83.8, -83.6, -83.4), drive.roads.flatMap { it.points }.map { it.lon })
    }

    @Test fun `a loop comes home without reordering what was picked`() {
        val drive = Drive("d", roads = listOf(road("b", -83.6, -83.4), road("a", -83.9, -83.8)), loop = true).facingForward(here)
        assertEquals("ba", drive.order())
        assertEquals("a is driven back toward home", -83.9, drive.roads[1].points.last().lon, 0.0)
    }
}
