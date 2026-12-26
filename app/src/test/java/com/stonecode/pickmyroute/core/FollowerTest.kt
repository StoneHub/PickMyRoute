package com.stonecode.pickmyroute.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FollowerTest {
    private val flat = Flat(LatLon(35.0, -84.0))
    private val road = Stretch("r", "Skyway", "primary", listOf(flat.back(4000.0, 0.0), flat.back(6000.0, 0.0)))

    /** Over a winding pass (6 km longer than it looks), out to 10 km, round, and home beside the same road. */
    private val route = Route(
        Line(listOf(flat.back(0.0, 0.0), flat.back(0.0, 3000.0), flat.back(500.0, 3000.0), flat.back(500.0, 0.0), flat.back(10_000.0, 0.0), flat.back(10_000.0, 25.0), flat.back(0.0, 25.0))),
        emptyList(), listOf(RoadSpan(road, 10_000.0, 12_000.0, 1.0)),
    )

    private fun Follower.at(x: Double, y: Double, millis: Long) = update(Fix(flat.back(x, y), 5.0, 20.0, null, millis))

    @Test fun `after a gap in GPS the way home can't swallow a road that's still to come`() {
        val follower = Follower(route)
        follower.at(0.0, 0.0, 0)
        // 3 km on, and this fix happens to sit nearer the homeward side.
        follower.at(3000.0, 20.0, 150_000)
        assertNull(follower.progress.astray)
        assertEquals(9000.0, follower.progress.at, 1.0)
        assertEquals("r", follower.progress.next?.road?.id)
    }

    @Test fun `once the road is driven the way home counts`() {
        val follower = Follower(route)
        follower.at(500.0, 3000.0, 0)
        for (x in 500..5900 step 100) follower.at(x.toDouble(), 0.0, x * 50L)
        assertEquals("r", follower.progress.current?.road?.id)
        for (x in 6000..10_000 step 100) follower.at(x.toDouble(), 0.0, x * 50L)
        follower.at(5000.0, 25.0, 900_000)
        assertEquals(21_025.0, follower.progress.at, 1.0)
        assertNull(follower.progress.next)
    }
}
