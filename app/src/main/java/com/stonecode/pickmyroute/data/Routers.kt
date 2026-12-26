package com.stonecode.pickmyroute.data

import android.content.Context
import android.util.Log
import com.stonecode.pickmyroute.core.RouteFailed
import com.stonecode.pickmyroute.core.Router
import com.valhalla.valhalla.Valhalla
import com.valhalla.valhalla.ValhallaException
import com.valhalla.valhalla.config.ValhallaConfigFactory
import java.io.File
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

/** Finds routes on the phone, from the road pack. Works with no signal. */
class PhoneRouter(private val context: Context, private val pack: File) : Router {
    private val lock = Mutex()
    private var engine: Valhalla? = null
    private var openedAt = 0L

    val ready get() = pack.length() > 0

    override suspend fun route(request: JsonObject): JsonObject = withContext(Dispatchers.IO) {
        lock.withLock {
            // A new pack was copied in: open that one.
            if (engine == null || openedAt != pack.lastModified()) {
                engine?.close()
                engine = Valhalla(context, ValhallaConfigFactory.usingTileExtract(pack.absolutePath))
                openedAt = pack.lastModified()
            }
            try {
                Json.parseToJsonElement(engine!!.routeRaw(request.toString())).jsonObject
            } catch (e: ValhallaException) {
                val code = (e as? ValhallaException.Internal)?.let { CODE.find(it.message.orEmpty())?.value?.toIntOrNull() }
                throw RouteFailed(e.message ?: "The phone couldn't find a route", noRoadThere = code == null || code in NO_ROAD)
            }
        }
    }

    private companion object {
        val CODE = Regex("""\b\d{3}\b""")
    }
}

/** The public OpenStreetMap server, for places the road pack doesn't cover. */
class WebRouter(private val http: OkHttpClient) : Router {
    private val oneAtATime = Mutex()

    override suspend fun route(request: JsonObject): JsonObject = withContext(Dispatchers.IO) {
        oneAtATime.withLock {
            val call = Request.Builder().url("https://valhalla1.openstreetmap.de/route")
                .header("X-Client-Id", "pickmyroute")
                .post(request.toString().toRequestBody("application/json".toMediaType())).build()
            val (status, body) = try {
                http.newCall(call).execute().use { it.code to it.body.string() }
            } catch (e: IOException) {
                throw RouteFailed("No signal, and this area isn't in the road pack")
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

/** The phone first, the web only when the phone can't. */
class PhoneThenWeb(private val phone: PhoneRouter, private val web: WebRouter) : Router {
    override suspend fun route(request: JsonObject): JsonObject {
        if (phone.ready) {
            try {
                return phone.route(request)
            } catch (e: RouteFailed) {
                // Outside the pack, most likely.
                Log.w("PickMyRoute", "The road pack couldn't answer: ${e.message}")
            }
        }
        return web.route(request)
    }
}
