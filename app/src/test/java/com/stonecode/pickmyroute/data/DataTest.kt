package com.stonecode.pickmyroute.data

import com.stonecode.pickmyroute.core.Drive
import com.stonecode.pickmyroute.core.LatLon
import com.stonecode.pickmyroute.core.Place
import com.stonecode.pickmyroute.core.Planner
import com.stonecode.pickmyroute.core.RecordedMap
import com.stonecode.pickmyroute.core.RecordedRouter
import com.stonecode.pickmyroute.core.Roads
import com.stonecode.pickmyroute.core.Stretch
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataTest {
    @get:Rule val folder = TemporaryFolder()
    private fun store(file: File) = Store(file, File(folder.root, "routes"))

    @Test fun `saved drives come back the same`() {
        val file = File(folder.root, "drives.json")
        val saved = Saved(drives = listOf(Drive("1", "Skyway", finish = Place("Robbinsville", LatLon(35.32, -83.81)), loop = true)))
        assertEquals(Saved(), store(file).load())
        store(file).save(saved)
        assertEquals(saved, store(file).load())
    }

    @Test fun `a file that can't be read is kept, not overwritten`() {
        val file = File(folder.root, "drives.json").apply { writeText("{broken") }
        assertEquals(Saved(), store(file).load())
        store(file).save(Saved())
        assertEquals("{broken", File(folder.root, "drives.json.unreadable").readText())
    }

    @Test fun `a saved drive keeps its route until the drive changes`() {
        val map = RecordedMap("skyway")
        val road = Roads(map.streets, map.names, 8.0).pick(LatLon(35.3480, -84.0340), 1500.0, map.view)!!
        val maryville = LatLon(35.7565, -83.9705)
        val drive = Drive("d", finish = Place("Robbinsville", LatLon(35.3229, -83.8074)))
            .adding(Stretch("skyway", road.name, road.roadClass, road.points), maryville)
        val route = runBlocking { Planner(RecordedRouter()).plan(maryville, drive.roads, drive.finish!!.at) }
        val store = store(File(folder.root, "drives.json"))
        assertNull(store.keptRoute(drive))
        store.keepRoute(drive, route)
        val kept = store.keptRoute(drive.copy(name = "Sunday"))!!
        assertEquals(route.line.points, kept.line.points)
        assertEquals(route.turns, kept.turns)
        assertEquals(route.roads, kept.roads)
        assertNull(store.keptRoute(drive.copy(loop = true, finish = null)))
        assertNull(store.keptRoute(drive.copy(roads = drive.roads.map { it.flipped() })))
        store.dropRoute(drive)
        assertNull(store.keptRoute(drive))
    }

    @Test fun `search results read as places and roads`() {
        fun one(props: String) = """{"properties":{$props},"geometry":{"coordinates":[-83.9,35.3]}}"""
        val body = """{"features":[
            ${one(""""name":"Cherohala Skyway","osm_key":"highway","type":"street","county":"Graham County","state":"North Carolina"""")},
            ${one(""""name":"Cherohala Skyway","osm_key":"highway","type":"street","county":"Graham County","state":"North Carolina"""")},
            ${one(""""housenumber":"1","street":"Main Street","city":"Robbinsville","osm_key":"building","type":"house"""")},
            ${one(""""osm_key":"building"""")}]}"""
        val found = PlaceSearch.parse(body)
        assertEquals(listOf("Cherohala Skyway", "1 Main Street"), found.map { it.name })
        assertEquals("Graham County, North Carolina", found[0].detail)
        assertEquals(listOf(true, false), found.map { it.isRoad })
        assertEquals(LatLon(35.3, -83.9), found[0].at)
    }
}
