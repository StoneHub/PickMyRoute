package com.stonecode.pickmyroute.data

import com.stonecode.pickmyroute.core.Drive
import com.stonecode.pickmyroute.core.LatLon
import com.stonecode.pickmyroute.core.Line
import com.stonecode.pickmyroute.core.RoadSpan
import com.stonecode.pickmyroute.core.Route
import com.stonecode.pickmyroute.core.Turn
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Everything the app remembers. [draft] is whatever is on the map right now. */
@Serializable
data class Saved(val draft: Drive? = null, val drives: List<Drive> = emptyList())

data class LoadResult(val saved: Saved, val unreadableBackup: File? = null)

/** A saved drive's finished route, so it can be driven with no signal. */
@Serializable
private data class KeptRoute(val drive: Drive, val points: List<LatLon>, val turns: List<Turn>, val roads: List<RoadSpan>)

class Store(private val file: File, private val routes: File) {
    private val json = Json { ignoreUnknownKeys = true }
    private val writeLock = Any()

    fun loadResult(): LoadResult = if (!file.exists()) LoadResult(Saved()) else runCatching {
        LoadResult(json.decodeFromString<Saved>(file.readText()))
    }.getOrElse {
        // Don't overwrite drives we couldn't read; keep a backup and tell the UI.
        val defaultBackup = File(file.path + ".unreadable")
        val backup = if (!defaultBackup.exists() || defaultBackup.readText() == file.readText()) {
            defaultBackup
        } else {
            File(file.path + ".unreadable." + System.currentTimeMillis())
        }
        file.copyTo(backup, overwrite = true)
        LoadResult(Saved(), unreadableBackup = backup)
    }

    fun load(): Saved = loadResult().saved

    fun save(saved: Saved) = write(file, json.encodeToString(Saved.serializer(), saved))

    fun keepRoute(drive: Drive, route: Route) {
        routes.mkdirs()
        write(routeFile(drive), json.encodeToString(KeptRoute.serializer(), KeptRoute(drive, route.line.points, route.turns, route.roads)))
    }

    /** The route kept for [drive], unless the drive has changed since. */
    fun keptRoute(drive: Drive): Route? = runCatching { json.decodeFromString(KeptRoute.serializer(), routeFile(drive).readText()) }.getOrNull()
        ?.takeIf { it.drive.goesLike(drive) }?.let { Route(Line(it.points), it.turns, it.roads) }

    fun dropRoute(drive: Drive) {
        synchronized(writeLock) { routeFile(drive).delete() }
    }

    private fun routeFile(drive: Drive) = File(routes, drive.id + ".json")

    private fun write(to: File, text: String) = synchronized(writeLock) {
        to.parentFile?.mkdirs()
        val next = File(to.parentFile, ".${to.name}.${UUID.randomUUID()}.new")
        try {
            FileOutputStream(next).use { stream ->
                stream.write(text.toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            check(next.renameTo(to)) { "Couldn't save drives" }
        } finally {
            if (next.exists()) next.delete()
        }
    }
}
