package com.yogesh.jarvis.features

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager

object JarvisWakeHelper {
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var savedRestart: (() -> Unit)? = null
    @Volatile private var userStopped = false
    @Volatile private var lastWakeMs = 0L

    fun saveRestart(restartBlock: () -> Unit) {
        savedRestart = restartBlock
        JarvisWakeGuard.recordRestart(restartBlock)
        userStopped = false
    }

    fun onStopCalled() {
        // Ignore automatic stop() right after wake trigger; respect manual off
        if (System.currentTimeMillis() - lastWakeMs > 4000L) {
            userStopped = true
            mainHandler.removeCallbacksAndMessages(null)
        }
    }

    fun onWakeTriggered(context: Context?, isListeningCheck: () -> Boolean) {
        lastWakeMs = System.currentTimeMillis()
        wakeScreen(context)

        // Watchdog: Auto-restart "Hey Jarvis" after command/YouTube finishes
        mainHandler.removeCallbacksAndMessages(null)
        val delays = longArrayOf(10000L, 18000L)
        for (delay in delays) {
            mainHandler.postDelayed({
                if (!userStopped && !isListeningCheck()) {
                    try {
                        savedRestart?.invoke()
                    } catch (_: Throwable) {}
                }
            }, delay)
        }
    }

    @Suppress("DEPRECATION")
    fun wakeScreen(context: Context?) {
        if (context == null) return
        try {
            val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val wl = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "jarvis:HeyJarvisWake"
            )
            wl.acquire(8000L)
        } catch (_: Throwable) {}
    }
}
