package com.stonecode.pickmyroute.data

import com.stonecode.pickmyroute.core.Drive
import com.stonecode.pickmyroute.core.LatLon
import com.stonecode.pickmyroute.core.Line
import com.stonecode.pickmyroute.core.RoadSpan
import com.stonecode.pickmyroute.core.Route
import com.stonecode.pickmyroute.core.Turn
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Everything the app remembers. [draft] is whatever is on the map right now. */
@Serializable
data class Saved(val draft: Drive? = null, val drives: List<Drive> = emptyList())

/** A saved drive's finished route, so it can be driven with no signal. */
@Serializable
private data class KeptRoute(val drive: Drive, val points: List<LatLon>, val turns: List<Turn>, val roads: List<RoadSpan>)

class Store(private val file: File, private val routes: File) {
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): Saved = if (!file.exists()) Saved() else runCatching { json.decodeFromString<Saved>(file.readText()) }
        .getOrElse {
            // Don't overwrite drives we couldn't read.
            file.copyTo(File(file.path + ".unreadable"), overwrite = true)
            Saved()
        }

    fun save(saved: Saved) = write(file, json.encodeToString(Saved.serializer(), saved))

    fun keepRoute(drive: Drive, route: Route) {
        routes.mkdirs()
        write(routeFile(drive), json.encodeToString(KeptRoute.serializer(), KeptRoute(drive, route.line.points, route.turns, route.roads)))
    }

    /** The route kept for [drive], unless the drive has changed since. */
    fun keptRoute(drive: Drive): Route? = runCatching { json.decodeFromString(KeptRoute.serializer(), routeFile(drive).readText()) }.getOrNull()
        ?.takeIf { it.drive.goesLike(drive) }?.let { Route(Line(it.points), it.turns, it.roads) }

    fun dropRoute(drive: Drive) {
        routeFile(drive).delete()
    }

    private fun routeFile(drive: Drive) = File(routes, drive.id + ".json")

    private fun write(to: File, text: String) {
        val next = File(to.path + ".new")
        next.writeText(text)
        check(next.renameTo(to)) { "Couldn't save drives" }
    }
}
