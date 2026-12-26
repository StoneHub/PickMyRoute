package com.stonecode.pickmyroute.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real answers from the router, on famous public roads. */
class PlannerTest {
    private val maryville = LatLon(35.7565, -83.9705)
    private val robbinsville = LatLon(35.3229, -83.8074)
    private val router = RecordedRouter()
    private val planner = Planner(router)

    private fun pick(map: String, tap: LatLon, detail: Double): Stretch {
        val m = RecordedMap(map)
        val r = Roads(m.streets, m.names, detail).pick(tap, 1500.0, m.view)!!
        return Stretch(map, r.name, r.roadClass, r.points)
    }

    private val skyway = pick("skyway", LatLon(35.3480, -84.0340), 8.0)
    private val dragon = pick("deals-gap", RecordedMap("deals-gap").on129(), 1.0)

    @Test fun `without a picked road the router skips the Skyway`() = runBlocking {
        val route = planner.plan(maryville, emptyList(), robbinsville)
        assertTrue(Planner.measure(route.line, listOf(skyway)).single().first.followed < 0.2)
    }

    @Test fun `a picked road is driven end to end`() = runBlocking {
        val drive = Drive("d", finish = Place("", robbinsville)).adding(skyway, maryville)
        val route = planner.plan(maryville, drive.roads, robbinsville)
        assertTrue(route.missed.isEmpty())
        assertTrue("named by the router: ${route.roads[0].road.name}", "Cherohala Skyway" in route.roads[0].road.name || "143" in route.roads[0].road.name)
    }

    @Test fun `two roads and a loop home stay in the order they were picked`() = runBlocking {
        val drive = Drive("d", loop = true, roads = listOf(dragon, skyway)).facingForward(robbinsville)
        val route = planner.plan(robbinsville, drive.roads, robbinsville)
        assertTrue(route.missed.isEmpty())
        assertTrue(route.roads[0].to <= route.roads[1].from + 100)
        assertTrue(meters(route.line.points.first(), route.line.points.last()) < 300)
    }

    @Test fun `each side of a divided highway works from the same picked line`() = runBlocking {
        val road = pick("divided", RecordedMap("divided").on129(), 2.0)
        for (r in listOf(road, road.flipped())) {
            val route = planner.plan(null, listOf(r), null)
                assertTrue(route.missed.isEmpty())
        }
    }

    @Test fun `long drives are asked for in pieces and joined without a stop in the middle`() = runBlocking {
        val drive = Drive("d", roads = listOf(dragon, skyway, dragon.copy(id = "again"))).facingForward(maryville)
        val route = planner.plan(maryville, drive.roads, maryville)
        assertTrue(router.asked > 1)
        assertTrue(route.missed.isEmpty())
        assertEquals(1, route.turns.count { it.type in 4..6 })
        assertEquals(1, route.turns.count { it.type in 1..3 })
        assertTrue(route.turns.zipWithNext().all { (a, b) -> a.at <= b.at })
    }
}
