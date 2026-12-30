package com.yogesh.jarvis.features

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import com.yogesh.jarvis.service.JarvisOverlayService
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

object JarvisMasterControl {
    private const val PREFS = "jarvis_master_prefs"
    private const val KEY_ENABLED = "master_enabled"
    private const val DOUBLE_PRESS_WINDOW_MS = 420L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile private var cachedEnabled: Boolean? = null
    @Volatile private var pendingSinglePress: Runnable? = null
    @Volatile private var consumedCurrentDown = false
    @Volatile private var wakeRetryCount = 0
    @Volatile private var lastWakeRetryAt = 0L

    fun addListener(l: () -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    fun isEnabled(context: Context?): Boolean {
        cachedEnabled?.let { return it }
        if (context == null) return true
        val v = try {
            context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, true)
        } catch (_: Throwable) {
            true
        }
        cachedEnabled = v
        return v
    }

    fun setEnabled(context: Context, enable: Boolean) {
        val appCtx = context.applicationContext
        cachedEnabled = enable
        try {
            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ENABLED, enable)
                .apply()
        } catch (_: Throwable) {}

        if (enable) {
            resetWakeRetry()
        } else {
            cancelPendingVolumeTimer()
            try { JarvisReelController.stopLiveMic() } catch (_: Throwable) {}
            try { JarvisReelController.setAutoScroll(appCtx, false) } catch (_: Throwable) {}
            try { appCtx.stopService(Intent(appCtx, JarvisOverlayService::class.java)) } catch (_: Throwable) {}
        }

        mainHandler.post {
            listeners.forEach { try { it() } catch (_: Throwable) {} }
        }
    }

    fun toggle(context: Context): Boolean {
        val next = !isEnabled(context)
        setEnabled(context, next)
        return next
    }

    fun resetWakeRetry() {
        wakeRetryCount = 0
        lastWakeRetryAt = 0L
    }

    fun shouldRetryWake(context: Context?, err: String?): Boolean {
        if (!isEnabled(context)) return false
        val e = err?.lowercase(Locale.ROOT) ?: ""
        if (e.contains("permission") || e.contains("denied") || e.contains("model")) {
            return false
        }
        val now = System.currentTimeMillis()
        if (now - lastWakeRetryAt > 60_000L) wakeRetryCount = 0
        lastWakeRetryAt = now
        wakeRetryCount++
        return wakeRetryCount <= 8
    }

    fun runWhenReelMicFree(context: Context?, action: () -> Unit) {
        if (!isEnabled(context)) return
        if (JarvisReelController.liveMicEnabled) {
            mainHandler.postDelayed({ runWhenReelMicFree(context, action) }, 3000L)
        } else {
            action()
        }
    }

    private fun cancelPendingVolumeTimer() {
        pendingSinglePress?.let { mainHandler.removeCallbacks(it) }
        pendingSinglePress = null
    }

    private fun stepVolumeDown(context: Context) {
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.adjustVolume(AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
        } catch (_: Throwable) {}
    }

    fun handleVolumeKeyZeroDrop(
        context: Context,
        event: KeyEvent?,
        forwardToTrigger: (KeyEvent) -> Boolean
    ): Boolean {
        if (!isEnabled(context)) return false
        if (event == null || event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return false

        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (am.mode == AudioManager.MODE_RINGTONE ||
                am.mode == AudioManager.MODE_IN_CALL ||
                am.mode == AudioManager.MODE_IN_COMMUNICATION
            ) {
                return false
            }
        } catch (_: Throwable) {}

        val appCtx = context.applicationContext

        if (event.action == KeyEvent.ACTION_UP) {
            return if (consumedCurrentDown) {
                consumedCurrentDown = false
                true
            } else {
                false
            }
        }

        if (event.action != KeyEvent.ACTION_DOWN) return false

        if (event.repeatCount > 0) {
            cancelPendingVolumeTimer()
            consumedCurrentDown = true
            stepVolumeDown(appCtx)
            return true
        }

        consumedCurrentDown = true

        if (pendingSinglePress != null) {
            cancelPendingVolumeTimer()
            try { forwardToTrigger(event) } catch (_: Throwable) {}
            return true
        }

        val triggeredImmediately = try { forwardToTrigger(event) } catch (_: Throwable) { false }
        if (!triggeredImmediately) {
            val r = Runnable {
                pendingSinglePress = null
                stepVolumeDown(appCtx)
            }
            pendingSinglePress = r
            mainHandler.postDelayed(r, DOUBLE_PRESS_WINDOW_MS)
        }
        return true
    }
}
