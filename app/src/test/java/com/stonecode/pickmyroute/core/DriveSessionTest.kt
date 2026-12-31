package com.stonecode.pickmyroute.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Drives a real recorded route, one simulated GPS fix at a time. */
class DriveSessionTest {
    private val maryville = LatLon(35.7565, -83.9705)
    private val robbinsville = LatLon(35.3229, -83.8074)
    private val said = ArrayList<String>()
    private val planner = Planner(RecordedRouter())
    private val session = DriveSession(planner, CoroutineScope(Dispatchers.Unconfined)) { said.add(it) }
    private val skyway = RecordedMap("skyway").let { m ->
        val r = Roads(m.streets, m.names, 8.0).pick(LatLon(35.3480, -84.0340), 1500.0, m.view)!!
        Stretch("skyway", r.name, r.roadClass, r.points)
    }
    private val drive = Drive("d", finish = Place("Robbinsville", robbinsville)).adding(skyway, maryville)
    private val route = runBlocking { planner.plan(maryville, drive.roads, robbinsville) }
    private var clock = 0L

    private fun go(at: LatLon, bearing: Double? = null, speed: Double = 20.0) {
        clock += 1000
        session.onFix(Fix(at, 8.0, speed, bearing, clock))
    }

    /** GPS wobble of a few metres, the same every run. */
    private fun along(line: Line, from: Double, to: Double, step: Double = 20.0) {
        var at = from
        while (at <= to) {
            val p = line.pointAt(at)
            val wobble = kotlin.math.sin(at) * 0.00008
            go(LatLon(p.lat + wobble, p.lon - wobble), line.bearingAt(at))
            at += step
        }
    }

    private val now get() = session.state.value!!

    @Test fun `the whole drive runs to the finish without ever being called off the line`() {
        session.start(drive, route)
        var at = 0.0
        while (at <= route.meters) {
            go(route.line.pointAt(at), route.line.bearingAt(at))
            assertNull("at $at", now.progress.astray)
            assertEquals(at, now.progress.at, 60.0)
            at += 25.0
        }
        go(route.line.points.last())
        assertTrue(now.progress.arrived)
        assertTrue(said.any { it.startsWith("In ") })
        assertEquals("nothing said twice in a row", said.size, said.zipWithNext().count { (a, b) -> a != b } + 1)
    }

    @Test fun `leaving a picked road asks, and coming back clears it`() {
        session.start(drive, route)
        val span = route.roads.single()
        val at = span.from + 20_000
        along(route.line, at - 400, at)
        assertEquals("skyway", now.progress.current!!.road.id)
        val p = route.line.pointAt(at)
        repeat(8) { go(LatLon(p.lat + 0.0006 * (it + 1), p.lon + 0.0006 * (it + 1))) }
        val astray = now.progress.astray
        assertNotNull(astray)
        assertEquals("skyway", astray!!.road!!.id)
        assertEquals("the route is left alone until the driver chooses", route, now.route)
        assertEquals(1, said.count { it.startsWith("You're off") })
        along(route.line, at, at + 100)
        assertNull(now.progress.astray)
    }

    @Test fun `skipping a road drops only that road`() {
        session.start(drive, route)
        val left = DriveSession.remaining(now.copy(progress = now.progress.copy(at = route.roads[0].from + 5000)), keepCurrent = false)
        assertTrue(left.isEmpty())
        val kept = DriveSession.remaining(now.copy(progress = now.progress.copy(at = route.roads[0].from + 5000)), keepCurrent = true)
        assertEquals(route.roads[0].road.meters - 5000, kept.single().meters, 500.0)
    }

    @Test fun `take me back plans a way back to where we left`() {
        session.start(drive, route)
        val at = route.roads[0].from + 20_000
        along(route.line, at - 200, at)
        val p = route.line.pointAt(at)
        repeat(4) { go(LatLon(p.lat + 0.0006 * (it + 1), p.lon + 0.0006 * (it + 1)), speed = 0.0) }
        session.takeMeBack()
        assertNull(now.trouble)
        assertNull(now.progress.astray)
        assertTrue(now.route.missed.isEmpty())
        assertEquals(route.meters - at, now.route.meters, 3000.0)
    }

    @Test fun `skipping the only road of a drive with nowhere else to go ends it`() {
        val open = drive.copy(finish = null)
        session.start(open, runBlocking { planner.plan(maryville, open.roads, null) })
        along(now.route.line, now.route.roads[0].from + 5000, now.route.roads[0].from + 5200)
        session.skipRoad()
        assertNull(session.state.value)
    }

    @Test fun `with no signal, a drive begun away from its line picks up on reaching it`() {
        val noSignal = DriveSession(Planner { throw RouteFailed("no signal") }, CoroutineScope(Dispatchers.Unconfined)) { said.add(it) }
        noSignal.start(drive, route)
        fun at(p: LatLon) { clock += 5000; noSignal.onFix(Fix(p, 8.0, 15.0, null, clock)) }
        val join = route.roads[0].from + 9000
        val on = route.line.pointAt(join)
        for (i in 10 downTo 1) at(LatLon(on.lat + 0.002 * i, on.lon))
        assertNotNull(noSignal.state.value!!.trouble)
        var d = join
        while (d < join + 500) { at(route.line.pointAt(d)); d += 50 }
        val now = noSignal.state.value!!
        assertNull(now.progress.astray)
        assertNull(now.trouble)
        assertEquals("skyway", now.progress.current!!.road.id)
        assertEquals(join + 450, now.progress.at, 100.0)
    }

    @Test fun `dead zone replans back off exponentially and skip network when offline`() {
        var attempts = 0
        var isOnline = false
        val failingSession = DriveSession(
            planner = Planner {
                attempts++
                throw RouteFailed("no signal")
            },
            scope = CoroutineScope(Dispatchers.Unconfined),
            online = { isOnline },
        ) { said.add(it) }
        failingSession.start(drive, route)
        val astrayPoint = LatLon(route.line.points.first().lat + 0.02, route.line.points.first().lon)
        var t = 0L
        fun tick(stepMillis: Long) {
            t += stepMillis
            failingSession.onFix(Fix(astrayPoint, 8.0, 15.0, null, t))
        }

        // Offline: surfaces message without ever hitting the router.
        repeat(4) { tick(10_000) }
        assertEquals(0, attempts)
        assertEquals(DriveSession.NO_SIGNAL_MESSAGE, failingSession.state.value!!.trouble)

        // Signal returns: tries immediately, then backs off 30s -> 60s -> 120s.
        isOnline = true
        tick(1_000)
        assertEquals(1, attempts)
        tick(20_000)
        assertEquals("should not retry before 30 s backoff", 1, attempts)
        tick(15_000)
        assertEquals("should retry after 30 s backoff", 2, attempts)
        tick(45_000)
        assertEquals("should not retry before 60 s backoff", 2, attempts)
        tick(20_000)
        assertEquals("should retry after 60 s backoff", 3, attempts)
        assertEquals(15_000L, DriveSession.retryDelayMillis(0))
        assertEquals(30_000L, DriveSession.retryDelayMillis(1))
        assertEquals(60_000L, DriveSession.retryDelayMillis(2))
        assertEquals(120_000L, DriveSession.retryDelayMillis(3))
        assertEquals(240_000L, DriveSession.retryDelayMillis(4))
        assertEquals(300_000L, DriveSession.retryDelayMillis(5))
    }
}
