package com.stonecode.pickmyroute.data

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Speaks turns, and turns the music down while it does. */
class Voice(context: Context) {
    var muted = false
        set(value) {
            field = value
            if (value) engine.stop()
        }
    private var ready = false
    private var waiting: String? = null
    private val sound = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(sound).build()
    private val engine: TextToSpeech = TextToSpeech(context) { status ->
        if (status == TextToSpeech.SUCCESS) onReady()
    }

    private fun onReady() {
        engine.language = Locale.US
        engine.setAudioAttributes(sound)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) = finished()
            override fun onStop(id: String?, interrupted: Boolean) = finished()

            @Deprecated("Android still calls it")
            override fun onError(id: String?) = finished()
            private fun finished() {
                if (!engine.isSpeaking) audio.abandonAudioFocusRequest(focus)
            }
        })
        ready = true
        waiting?.let(::say)
        waiting = null
    }

    fun say(text: String) {
        if (muted) return
        if (!ready) {
            waiting = text
            return
        }
        audio.requestAudioFocus(focus)
        engine.speak(text, TextToSpeech.QUEUE_ADD, null, text)
    }

    fun quiet() {
        engine.stop()
        audio.abandonAudioFocusRequest(focus)
    }
}
