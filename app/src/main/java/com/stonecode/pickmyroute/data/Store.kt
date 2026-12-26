package com.stonecode.pickmyroute.data

import com.stonecode.pickmyroute.core.Drive
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Everything the app remembers. [draft] is whatever is on the map right now. */
@Serializable
data class Saved(val draft: Drive? = null, val drives: List<Drive> = emptyList())

class Store(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): Saved = if (!file.exists()) Saved() else runCatching { json.decodeFromString<Saved>(file.readText()) }
        .getOrElse {
            // Don't overwrite drives we couldn't read.
            file.copyTo(File(file.path + ".unreadable"), overwrite = true)
            Saved()
        }

    fun save(saved: Saved) {
        val next = File(file.path + ".new")
        next.writeText(json.encodeToString(Saved.serializer(), saved))
        check(next.renameTo(file)) { "Couldn't save drives" }
    }
}
