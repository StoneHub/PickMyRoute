package com.stonecode.pickmyroute

import android.app.Application
import com.stonecode.pickmyroute.core.DriveSession
import com.stonecode.pickmyroute.core.Planner
import com.stonecode.pickmyroute.data.Gps
import com.stonecode.pickmyroute.data.OfflineMap
import com.stonecode.pickmyroute.data.PhoneRouter
import com.stonecode.pickmyroute.data.PhoneThenWeb
import com.stonecode.pickmyroute.data.PlaceSearch
import com.stonecode.pickmyroute.data.Store
import com.stonecode.pickmyroute.data.Voice
import com.stonecode.pickmyroute.data.WebRouter
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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

    val phoneRouter by lazy { PhoneRouter(this, File(getExternalFilesDir(null), "roads.tar")) }
    val planner by lazy { Planner(PhoneThenWeb(phoneRouter, WebRouter(http))) }
    val places by lazy { PlaceSearch(http) }
    val store by lazy { Store(File(filesDir, "drives.json")) }
    val gps by lazy { Gps(this) }
    val offlineMap by lazy { OfflineMap(this) }
    val voice by lazy { Voice(this) }
    val session by lazy {
        DriveSession(planner, CoroutineScope(SupervisorJob() + Dispatchers.Default)) { voice.say(it) }
    }

    override fun onCreate() {
        super.onCreate()
        MapLibre.getInstance(this)
        HttpRequestUtil.setOkHttpClient(http)
    }
}
