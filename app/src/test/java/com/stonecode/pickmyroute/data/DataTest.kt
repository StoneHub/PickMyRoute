package com.stonecode.pickmyroute.data

import com.stonecode.pickmyroute.core.Drive
import com.stonecode.pickmyroute.core.LatLon
import com.stonecode.pickmyroute.core.Place
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DataTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun `saved drives come back the same`() {
        val file = File(folder.root, "drives.json")
        val saved = Saved(drives = listOf(Drive("1", "Skyway", finish = Place("Robbinsville", LatLon(35.32, -83.81)), loop = true)))
        assertEquals(Saved(), Store(file).load())
        Store(file).save(saved)
        assertEquals(saved, Store(file).load())
    }

    @Test fun `a file that can't be read is kept, not overwritten`() {
        val file = File(folder.root, "drives.json").apply { writeText("{broken") }
        assertEquals(Saved(), Store(file).load())
        Store(file).save(Saved())
        assertEquals("{broken", File(folder.root, "drives.json.unreadable").readText())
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
