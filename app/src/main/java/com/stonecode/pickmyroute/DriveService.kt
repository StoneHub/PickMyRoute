package com.stonecode.pickmyroute

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import com.stonecode.pickmyroute.ui.turnName
import com.stonecode.pickmyroute.core.Driving
import com.stonecode.pickmyroute.core.shownDistance
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Keeps GPS and voice going while a drive is on, even behind another app or a dark screen. */
class DriveService : Service() {
    private val scope = CoroutineScope(Dispatchers.Main)
    private var following: Job? = null
    private val app get() = application as App

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notes = getSystemService(NotificationManager::class.java)
        notes.createNotificationChannel(NotificationChannel(CHANNEL, "Driving", NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTE, note(app.session.state.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        if (following != null) return START_NOT_STICKY
        following = scope.launch {
            launch(Dispatchers.Default) { app.gps.fixes(1000).collect(app.session::onFix) }
            launch { app.session.state.map(::note).distinctUntilChanged { a, b -> a.text() == b.text() }.collect { notes.notify(NOTE, it) } }
            app.session.state.map { it == null || it.progress.arrived }.distinctUntilChanged().collect { over ->
                if (over) {
                    if (app.session.state.value != null) app.voice.say("You've arrived.")
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun Notification.text() = extras.getCharSequence(Notification.EXTRA_TITLE).toString() +
        extras.getCharSequence(Notification.EXTRA_TEXT)

    private fun note(now: Driving?): Notification {
        val p = now?.progress
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_drive)
            .setContentTitle(
                when {
                    p?.astray?.road != null -> "Off your line"
                    p?.turn != null -> if (p.turn.type in 4..6) turnName(p.turn) else p.turn.text
                    else -> "Driving"
                },
            )
            .setContentText(p?.let { "${shownDistance(it.metersLeft)} to go" } ?: "")
            .setOngoing(true)
            .setContentIntent(
                PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
            )
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "drive"
        private const val NOTE = 1
        fun start(context: Context) {
            context.startForegroundService(Intent(context, DriveService::class.java))
        }
    }
}
