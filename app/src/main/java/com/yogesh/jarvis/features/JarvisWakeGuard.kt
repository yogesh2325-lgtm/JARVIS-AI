package com.yogesh.jarvis.features

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

object JarvisWakeGuard {
    private const val WAKE_COOLDOWN_MS = 5000L
    private val handler = Handler(Looper.getMainLooper())

    @Volatile private var savedRestart: (() -> Unit)? = null
    @Volatile private var lastAllowedWakeMs: Long = 0L
    private var watchdogRunnable: Runnable? = null

    fun recordRestart(block: () -> Unit) {
        savedRestart = block
    }

    fun isInCall(context: Context?): Boolean {
        if (context == null) return false
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
            am.mode == AudioManager.MODE_IN_CALL ||
                am.mode == AudioManager.MODE_IN_COMMUNICATION ||
                am.mode == AudioManager.MODE_RINGTONE
        } catch (_: Throwable) {
            false
        }
    }

    fun isMediaPlaying(context: Context?): Boolean {
        if (context == null) return false
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
            am.isMusicActive
        } catch (_: Throwable) {
            false
        }
    }

    fun shouldAllowWake(context: Context?, isFinalResult: Boolean = true): Boolean {
        if (context == null) return false
        if (isInCall(context)) return false
        val now = System.currentTimeMillis()
        if (now - lastAllowedWakeMs < WAKE_COOLDOWN_MS) return false
        if (!isFinalResult && isMediaPlaying(context)) return false
        lastAllowedWakeMs = now
        return true
    }

    fun scheduleWatchdog(
        context: Context,
        isListeningNow: () -> Boolean,
        initialDelayMs: Long = 14000L
    ) {
        val appCtx = context.applicationContext
        handler.post {
            watchdogRunnable?.let { handler.removeCallbacks(it) }
            var attempts = 0
            val task = object : Runnable {
                override fun run() {
                    val wakeOn = try {
                        com.yogesh.jarvis.service.JarvisOverlayService.isWakeMode
                    } catch (_: Throwable) {
                        true
                    }
                    if (!wakeOn) {
                        watchdogRunnable = null
                        return
                    }
                    if (!isListeningNow() && !isInCall(appCtx)) {
                        attempts++
                        try {
                            savedRestart?.invoke()
                        } catch (_: Throwable) {
                        }
                        val nextDelay = if (attempts < 4) 8000L else 15000L
                        handler.postDelayed(this, nextDelay)
                    } else if (isListeningNow()) {
                        attempts = 0
                        handler.postDelayed(this, 20000L)
                    } else {
                        handler.postDelayed(this, 15000L)
                    }
                }
            }
            watchdogRunnable = task
            handler.postDelayed(task, initialDelayMs)
        }
    }
}
