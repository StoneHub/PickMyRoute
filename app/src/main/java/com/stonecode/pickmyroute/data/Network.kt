package com.stonecode.pickmyroute.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** Checks whether the phone currently has an active internet-capable network. */
class Network(context: Context) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)

    val online: Boolean
        get() {
            val active = manager?.activeNetwork ?: return false
            val caps = manager.getNetworkCapabilities(active) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
}
