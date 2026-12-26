package com.stonecode.pickmyroute.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.location.LocationRequest
import com.stonecode.pickmyroute.core.Fix
import com.stonecode.pickmyroute.core.LatLon
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** Android's own location service. No Google Play services needed. */
class Gps(private val context: Context) {
    private val manager = context.getSystemService(LocationManager::class.java)

    val allowed get() =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Fused goes off with the phone's "Location Accuracy" setting while plain GPS stays on. */
    private val provider get() =
        if (manager.isProviderEnabled(LocationManager.FUSED_PROVIDER)) LocationManager.FUSED_PROVIDER else LocationManager.GPS_PROVIDER

    @SuppressLint("MissingPermission")
    fun fixes(everyMillis: Long): Flow<Fix> = callbackFlow {
        if (!allowed) {
            close()
            return@callbackFlow
        }
        val provider = provider
        manager.getLastKnownLocation(provider)?.takeIf { System.currentTimeMillis() - it.time < 120_000 }?.let { trySend(it.toFix()) }
        val request = LocationRequest.Builder(everyMillis).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build()
        val listener = android.location.LocationListener { trySend(it.toFix()) }
        manager.requestLocationUpdates(provider, request, context.mainExecutor, listener)
        awaitClose { manager.removeUpdates(listener) }
    }

    private fun Location.toFix() = Fix(
        at = LatLon(latitude, longitude),
        accuracy = accuracy.toDouble(),
        speed = speed.toDouble(),
        bearing = if (hasBearing()) bearing.toDouble() else null,
        millis = elapsedRealtimeNanos / 1_000_000,
    )
}
