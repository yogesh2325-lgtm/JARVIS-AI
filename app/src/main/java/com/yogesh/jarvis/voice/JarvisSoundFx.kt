package com.yogesh.jarvis.voice

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper

object JarvisSoundFx {
    private const val PREF_NAME = "jarvis_ultra_prefs"
    private val handler = Handler(Looper.getMainLooper())

    fun isEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean("sound_fx_enabled", true)
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean("sound_fx_enabled", enabled).apply()
    }

    fun playWakeChirp(context: Context) {
        if (!isEnabled(context)) return
        playTone(ToneGenerator.TONE_PROP_BEEP2, 120)
    }

    fun playSuccessChime(context: Context) {
        if (!isEnabled(context)) return
        playTone(ToneGenerator.TONE_PROP_ACK, 110)
    }

    fun playConfirmBeep(context: Context) {
        if (!isEnabled(context)) return
        playTone(ToneGenerator.TONE_PROP_PROMPT, 90)
    }

    private fun playTone(tone: Int, durationMs: Int) {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 65)
            tg.startTone(tone, durationMs)
            handler.postDelayed({
                try { tg.release() } catch (_: Exception) {}
            }, (durationMs + 120).toLong())
        } catch (_: Exception) {}
    }
}
