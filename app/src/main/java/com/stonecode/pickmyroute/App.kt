package com.stonecode.pickmyroute

import android.app.Application
import com.stonecode.pickmyroute.core.Drive
import com.stonecode.pickmyroute.core.DriveSession
import com.stonecode.pickmyroute.core.LatLon
import com.stonecode.pickmyroute.core.Planner
import com.stonecode.pickmyroute.core.Route
import com.stonecode.pickmyroute.core.meters
import com.stonecode.pickmyroute.data.Gps
import com.stonecode.pickmyroute.data.Network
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
import kotlinx.coroutines.withTimeoutOrNull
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

    /** Shorter timeouts for interactive routing so dead zones fail fast instead of hanging. */
    private val routeHttp by lazy {
        http.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    val network by lazy { Network(this) }
    val planner by lazy { Planner(WebRouter(routeHttp) { network.online }) }
    val places by lazy { PlaceSearch(http) }
    val store by lazy { Store(File(filesDir, "drives.json"), File(filesDir, "routes")) }
    val gps by lazy { Gps(this) }
    val offlineMap by lazy { OfflineMap(this, online = { network.online }) }
    val voice by lazy { Voice(this) }
    val session by lazy {
        DriveSession(planner, CoroutineScope(SupervisorJob() + Dispatchers.Default), online = { network.online }) { voice.say(it) }
    }

    /** The kept route on disk for [drive], if it still matches. */
    suspend fun keptRoute(drive: Drive): Route? = withContext(Dispatchers.IO) { store.keptRoute(drive) }

    /**
     * A route for [drive]. Saved drives open offline-first from disk when [preferKept] is true so
     * dead zones never stall; callers can refresh from Valhalla asynchronously when online.
     */
    suspend fun routeFor(drive: Drive, here: LatLon?, preferKept: Boolean = true): Route = withContext(Dispatchers.Default) {
        val kept = if (preferKept) withContext(Dispatchers.IO) { store.keptRoute(drive) } else null
        if (kept != null) return@withContext kept
        val from = drive.start?.at ?: here
        try {
            planner.plan(from, drive.roads, if (drive.loop) from else drive.finish?.at)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            withContext(Dispatchers.IO) { store.keptRoute(drive) } ?: throw e
        }
    }

    /** Best-effort online route refresh that returns null instead of stalling when offline. */
    suspend fun freshRoute(drive: Drive, here: LatLon?): Route? = withContext(Dispatchers.Default) {
        if (!network.online) return@withContext null
        val from = drive.start?.at ?: here
        try {
            withTimeoutOrNull(JOIN_TIMEOUT_MILLIS) {
                planner.plan(from, drive.roads, if (drive.loop) from else drive.finish?.at)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /** Starts driving, from wherever the car is. False if there's no route to the line from here, so the driver has to find it. */
    suspend fun drive(drive: Drive, route: Route, here: LatLon): Boolean {
        val fresh = withContext(Dispatchers.Default) {
            val alreadyAligned = if (drive.start == null) {
                route.line.points.firstOrNull()?.let { meters(it, here) < 80 } == true
            } else {
                route.line.nearest(here).off < 80
            }
            if (alreadyAligned) return@withContext route
            if (!network.online) return@withContext null
            try {
                withTimeoutOrNull(JOIN_TIMEOUT_MILLIS) {
                    planner.plan(here, drive.roads, if (drive.loop) drive.start?.at ?: here else drive.finish?.at)
                }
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

    companion object {
        private const val JOIN_TIMEOUT_MILLIS = 8_000L
    }
}
