package com.stonecode.pickmyroute

import android.app.Application
import com.stonecode.pickmyroute.core.Drive
import com.stonecode.pickmyroute.core.DriveSession
import com.stonecode.pickmyroute.core.LatLon
import com.stonecode.pickmyroute.core.Planner
import com.stonecode.pickmyroute.core.Route
import com.stonecode.pickmyroute.data.Gps
import com.stonecode.pickmyroute.data.OfflineMap
import com.stonecode.pickmyroute.data.PlaceSearch
import com.stonecode.pickmyroute.data.Store
import com.stonecode.pickmyroute.data.Voice
import com.stonecode.pickmyroute.data.WebRouter
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.maplibre.android.MapLibre
import org.maplibre.android.module.http.HttpRequestUtil

class App : Application() {
    /** Every server we use is free and asks apps to say who they are. */
    private val http by lazy {
        OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).addInterceptor { chain ->
            chain.proceed(
                chain.request().newBuilder().header("User-Agent", "PickMyRoute/${BuildConfig.VERSION_NAME} (Android)").build(),
            )
        }.build()
    }

    val planner by lazy { Planner(WebRouter(http)) }
    val places by lazy { PlaceSearch(http) }
    val store by lazy { Store(File(filesDir, "drives.json"), File(filesDir, "routes")) }
    val gps by lazy { Gps(this) }
    val offlineMap by lazy { OfflineMap(this) }
    val voice by lazy { Voice(this) }
    val session by lazy {
        DriveSession(planner, CoroutineScope(SupervisorJob() + Dispatchers.Default)) { voice.say(it) }
    }

    /** A fresh route for [drive], or the one kept with it when there's no signal. */
    suspend fun routeFor(drive: Drive, here: LatLon?): Route = withContext(Dispatchers.Default) {
        val from = drive.start?.at ?: here
        try {
            planner.plan(from, drive.roads, if (drive.loop) from else drive.finish?.at)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            store.keptRoute(drive) ?: throw e
        }
    }

    /** Starts driving, from wherever the car is. False if there's no route to the line from here, so the driver has to find it. */
    suspend fun drive(drive: Drive, route: Route, here: LatLon): Boolean {
        val fresh = withContext(Dispatchers.Default) {
            if (route.line.nearest(here).off < 80) return@withContext route
            try {
                planner.plan(here, drive.roads, if (drive.loop) drive.start?.at ?: here else drive.finish?.at)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
        session.start(drive, fresh ?: route)
        DriveService.start(this)
        return fresh != null
    }

    fun stopDriving() {
        voice.quiet()
        session.stop()
    }

    override fun onCreate() {
        super.onCreate()
        MapLibre.getInstance(this)
        HttpRequestUtil.setOkHttpClient(http)
    }
}
