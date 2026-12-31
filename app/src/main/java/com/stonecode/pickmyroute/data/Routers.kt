package com.stonecode.pickmyroute.data

import com.stonecode.pickmyroute.core.RouteFailed
import com.stonecode.pickmyroute.core.Router
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Valhalla's codes for "there is no road I know at that point" and "no way between them". */
private val NO_ROAD = setOf(170, 171, 442)

/** The public OpenStreetMap server. */
class WebRouter(
    private val http: OkHttpClient,
    private val online: () -> Boolean = { true },
) : Router {
    private val oneAtATime = Mutex()

    override suspend fun route(request: JsonObject): JsonObject = withContext(Dispatchers.IO) {
        if (!online()) throw RouteFailed("Finding a new route needs a signal")
        oneAtATime.withLock {
            if (!online()) throw RouteFailed("Finding a new route needs a signal")
            val call = Request.Builder().url("https://valhalla1.openstreetmap.de/route")
                .header("X-Client-Id", "pickmyroute")
                .post(request.toString().toRequestBody("application/json".toMediaType())).build()
            val (status, body) = try {
                http.newCall(call).execute().use { it.code to it.body.string() }
            } catch (e: IOException) {
                throw RouteFailed("Finding a new route needs a signal")
            }
            val json = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
            if (status == 200 && json != null && "trip" in json) return@withLock json
            if (status == 429) throw RouteFailed("The route server is busy. Try again in a minute.")
            val code = json?.get("error_code")?.jsonPrimitive?.intOrNull
            throw RouteFailed(
                if (code in NO_ROAD) "No way to drive between those points" else "The route server had a problem ($status)",
                noRoadThere = code in NO_ROAD,
            )
        }
    }
}
