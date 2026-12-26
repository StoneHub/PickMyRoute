package com.stonecode.pickmyroute.data

import com.stonecode.pickmyroute.core.LatLon
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

data class Found(val name: String, val detail: String, val at: LatLon, val isRoad: Boolean)

/** Photon: free place search on OpenStreetMap data. */
class PlaceSearch(private val http: OkHttpClient) {
    /** [near] is rounded to about 10 km first, so the search service never sees where you are. */
    suspend fun find(text: String, near: LatLon?): List<Found> = withContext(Dispatchers.IO) {
        val url = "https://photon.komoot.io/api/".toHttpUrl().newBuilder()
            .addQueryParameter("q", text).addQueryParameter("limit", "12").addQueryParameter("lang", "en")
        near?.let {
            url.addQueryParameter("lat", "%.1f".format(Locale.ROOT, it.lat))
            url.addQueryParameter("lon", "%.1f".format(Locale.ROOT, it.lon))
        }
        http.newCall(Request.Builder().url(url.build()).build()).execute().use { answer ->
            if (!answer.isSuccessful) error("Search isn't answering (${answer.code})")
            parse(answer.body.string())
        }
    }

    companion object {
        fun parse(body: String): List<Found> =
            Json.parseToJsonElement(body).jsonObject.getValue("features").jsonArray.mapNotNull { f ->
                val p = f.jsonObject.getValue("properties").jsonObject
                fun text(key: String) = p[key]?.jsonPrimitive?.contentOrNull
                val (lon, lat) = f.jsonObject.getValue("geometry").jsonObject.getValue("coordinates").jsonArray
                    .map { it.jsonPrimitive.double }
                val street = listOfNotNull(text("housenumber"), text("street")).joinToString(" ").ifEmpty { null }
                val name = text("name") ?: street ?: return@mapNotNull null
                Found(
                    name = name,
                    detail = listOfNotNull(street, text("city") ?: text("county"), text("state"))
                        .filter { it != name }.distinct().joinToString(", "),
                    at = LatLon(lat, lon),
                    isRoad = text("osm_key") == "highway" && text("type") == "street",
                )
            }.distinctBy { it.name to it.detail }
    }
}
