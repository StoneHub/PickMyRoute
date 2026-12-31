package com.stonecode.pickmyroute.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.SystemClock
import com.stonecode.pickmyroute.core.Fix
import com.stonecode.pickmyroute.core.LatLon
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow

/**
 * Shares a single OS location listener across concurrent collectors (e.g. DriveService + CarSession),
 * running at the fastest requested interval and unregistering as soon as the last collector leaves.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class FixMultiplexer(
    private val allowed: () -> Boolean,
    private val lastKnown: () -> Fix?,
    private val nowMillis: () -> Long = { SystemClock.elapsedRealtime() },
    private val register: (everyMillis: Long, onFix: (Fix) -> Unit) -> () -> Unit,
) {
    private val lock = Any()
    private val requests = LinkedHashMap<Any, Long>()
    private var currentInterval: Long? = null
    private var unregister: (() -> Unit)? = null
    private val shared = MutableSharedFlow<Fix>(
        replay = 1,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    fun fixes(everyMillis: Long): Flow<Fix> = flow {
        if (!allowed()) return@flow
        val token = Any()
        var lastEmittedMillis = Long.MIN_VALUE
        val minSpacing = (everyMillis - everyMillis / 4).coerceAtLeast(0L)
        try {
            synchronized(lock) {
                val wasEmpty = requests.isEmpty()
                requests[token] = everyMillis
                if (wasEmpty) {
                    val seed = lastKnown()
                    val latest = shared.replayCache.lastOrNull()
                    if (seed != null && (latest == null || seed.millis > latest.millis)) {
                        shared.tryEmit(seed)
                    }
                }
                reconcileLocked()
            }
            shared.collect { fix ->
                if (lastEmittedMillis == Long.MIN_VALUE && nowMillis() - fix.millis > MAX_REPLAY_AGE_MILLIS) {
                    return@collect
                }
                if (lastEmittedMillis == Long.MIN_VALUE || fix.millis - lastEmittedMillis >= minSpacing) {
                    lastEmittedMillis = fix.millis
                    emit(fix)
                }
            }
        } finally {
            synchronized(lock) {
                requests.remove(token)
                reconcileLocked()
            }
        }
    }

    private fun reconcileLocked() {
        val target = requests.values.minOrNull()
        if (target == currentInterval) return
        unregister?.invoke()
        unregister = null
        currentInterval = null
        if (target != null) {
            val handle = register(target) { fix -> shared.tryEmit(fix) }
            currentInterval = target
            unregister = handle
        } else {
            shared.resetReplayCache()
        }
    }

    private companion object {
        const val MAX_REPLAY_AGE_MILLIS = 120_000L
    }
}

/** Android's own location service. No Google Play services needed. */
class Gps(private val context: Context) {
    private val manager = context.getSystemService(LocationManager::class.java)

    val allowed get() =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Fused goes off with the phone's "Location Accuracy" setting while plain GPS stays on. */
    private val provider get() =
        if (manager.isProviderEnabled(LocationManager.FUSED_PROVIDER)) LocationManager.FUSED_PROVIDER else LocationManager.GPS_PROVIDER

    @SuppressLint("MissingPermission")
    private val mux = FixMultiplexer(
        allowed = { allowed },
        lastKnown = {
            manager.getLastKnownLocation(provider)
                ?.takeIf { System.currentTimeMillis() - it.time < 120_000 }
                ?.toFix()
        },
        register = { everyMillis, onFix ->
            val activeProvider = provider
            val request = LocationRequest.Builder(everyMillis).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build()
            val listener = LocationListener { onFix(it.toFix()) }
            manager.requestLocationUpdates(activeProvider, request, context.mainExecutor, listener)
            ({ manager.removeUpdates(listener) })
        },
    )

    fun fixes(everyMillis: Long): Flow<Fix> = mux.fixes(everyMillis)

    private fun Location.toFix() = Fix(
        at = LatLon(latitude, longitude),
        accuracy = accuracy.toDouble(),
        speed = speed.toDouble(),
        bearing = if (hasBearing()) bearing.toDouble() else null,
        millis = elapsedRealtimeNanos / 1_000_000,
    )
}
