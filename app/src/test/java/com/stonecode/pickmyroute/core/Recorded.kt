package com.stonecode.pickmyroute.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private val dir = File("src/test/resources")
private fun File.unzipped() = GZIPInputStream(ByteArrayInputStream(readBytes())).reader().readText()

/**
 * Replays real answers from the public Valhalla server, saved in src/test/resources/routes.
 * To record new ones: RECORD=1 ./gradlew testDebugUnitTest
 */
class RecordedRouter : Router {
    var asked = 0
    override suspend fun route(request: JsonObject): JsonObject {
        asked++
        val body = request.toString()
        val file = File(dir, "routes/%08x.json.gz".format(CRC32().apply { update(body.toByteArray()) }.value))
        if (!file.exists()) {
            check(System.getenv("RECORD") == "1") { "No recorded answer for $body" }
            Thread.sleep(1500)
            val answer = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI("https://valhalla1.openstreetmap.de/route"))
                    .header("User-Agent", "PickMyRoute/2.0 (tests)").header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString(),
            ).body()
            file.parentFile?.mkdirs()
            file.writeBytes(ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(answer.toByteArray()) } }.toByteArray())
        }
        val answer = Json.parseToJsonElement(file.unzipped()).jsonObject
        if ("trip" !in answer) throw RouteFailed(answer.toString(), noRoadThere = true)
        return answer
    }
}

/** The road pieces the map really had on screen, saved from OpenFreeMap. */
class RecordedMap(name: String) {
    private val json = Json.parseToJsonElement(File(dir, "map-$name.json.gz").unzipped()).jsonObject
    val view = json.getValue("bounds").jsonArray.map { it.jsonPrimitive.double }.let { (s, w, n, e) -> Box(s, w, n, e) }
    val streets = lines("streets")
    val names = lines("names")

    /** A finger's path across the map, where one was saved. */
    val stroke get() = json.getValue("stroke").jsonArray.map { it.jsonPrimitive.double }.chunked(2) { (lat, lon) -> LatLon(lat, lon) }

    /** The middle of the longest piece of US 129 on screen. */
    fun on129() = names.filter { it.ref == "129" }.map { Line(it.points) }.sortedByDescending { it.length }
        .map { it.pointAt(it.length / 2) }.first { it in view }

    private fun lines(key: String) = json.getValue(key).jsonArray.map { it.jsonObject }.map { o ->
        fun text(k: String) = o[k]?.jsonPrimitive?.content
        RoadLine(
            o.getValue("points").jsonArray.map { it.jsonPrimitive.double }.chunked(2) { (lat, lon) -> LatLon(lat, lon) },
            text("class")!!, text("name"), text("ref"), text("network"), o["bridge"]?.jsonPrimitive?.boolean ?: false,
        )
    }
}
