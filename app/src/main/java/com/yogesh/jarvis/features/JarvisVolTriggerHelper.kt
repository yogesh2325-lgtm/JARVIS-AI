package com.yogesh.jarvis.features

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.yogesh.jarvis.service.JarvisOverlayService

object JarvisVolTriggerHelper {
    private const val PREFS = "jarvis_ultra_prefs"
    @Volatile private var lastVolDownMs: Long = 0L

    fun ensureKeyFilterFlag(service: AccessibilityService) {
        try {
            val info = service.serviceInfo ?: return
            if ((info.flags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS) == 0) {
                info.flags = info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
                service.serviceInfo = info
            }
        } catch (_: Exception) {}
    }

    fun handleKeyEvent(service: AccessibilityService, event: KeyEvent?): Boolean {
        if (event == null || event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        val enabled = service.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("vol_double_click_enabled", true)
        if (!enabled) return false

        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val now = SystemClock.elapsedRealtime()
            val gap = now - lastVolDownMs
            if (gap in 60L..750L) {
                lastVolDownMs = 0L
                vibrateShort(service)
                triggerMic(service)
                return true
            }
            lastVolDownMs = now
        }
        return false
    }

    private fun vibrateShort(context: Context) {
        try {
            @Suppress("DEPRECATION")
            val vib = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(45L)
            }
        } catch (_: Exception) {}
    }

    private fun triggerMic(context: Context) {
        try {
            val intent = Intent(context, JarvisOverlayService::class.java).apply {
                action = JarvisOverlayService.ACTION_OPEN_MIC
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                context.startService(intent)
            }
        } catch (_: Exception) {
            try {
                val intent = Intent(context, JarvisOverlayService::class.java).apply {
                    action = JarvisOverlayService.ACTION_OPEN_MIC
                }
                context.startService(intent)
            } catch (_: Exception) {}
        }
    }
}
