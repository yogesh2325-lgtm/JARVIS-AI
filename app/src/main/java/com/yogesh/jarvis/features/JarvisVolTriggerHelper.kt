package com.yogesh.jarvis.features

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.yogesh.jarvis.MainActivity
import com.yogesh.jarvis.service.JarvisOverlayService

object JarvisVolTriggerHelper {
    private const val PREFS = "jarvis_ultra_prefs"
    private var volReceiver: BroadcastReceiver? = null

    @Volatile var isOverlayRunning: Boolean = false
    @Volatile var pendingAutoMic: Boolean = false
    @Volatile private var lastA11yKeyMs: Long = 0L
    @Volatile private var lastFirstDownMs: Long = 0L
    @Volatile private var consumeNextVolUp: Boolean = false
    @Volatile private var lastBroadcastDownMs: Long = 0L
    @Volatile private var lastTriggerMs: Long = 0L

    fun ensureKeyFilterFlag(service: AccessibilityService) {
        try {
            val info = service.serviceInfo ?: return
            if ((info.flags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS) == 0) {
                info.flags = info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
                service.serviceInfo = info
            }
        } catch (_: Exception) {}
    }

    fun ensureServiceStarted(context: Context) {
        if (isOverlayRunning) return
        val enabled = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("vol_double_click_enabled", true)
        if (!enabled) return
        val hasMic = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) return
        try {
            val intent = Intent(context, JarvisOverlayService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                context.startService(intent)
            }
        } catch (_: Exception) {}
    }

    // Engine 1: 1 Tap = Native Android Volume Down (Instant), 2 Tap = JARVIS ON
    fun handleKeyEvent(service: AccessibilityService, event: KeyEvent?): Boolean {
        if (event == null || event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        val enabled = service.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("vol_double_click_enabled", true)
        if (!enabled) return false

        val now = SystemClock.elapsedRealtime()
        lastA11yKeyMs = now

        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.repeatCount > 0) {
                lastFirstDownMs = 0L
                return false
            }
            val gap = now - lastFirstDownMs
            if (lastFirstDownMs > 0L && gap in 40L..420L) {
                lastFirstDownMs = 0L
                consumeNextVolUp = true
                restoreVolume(service, 1)
                fireTrigger(service)
                return true
            }
            lastFirstDownMs = now
            return false
        }

        if (event.action == KeyEvent.ACTION_UP && consumeNextVolUp) {
            consumeNextVolUp = false
            return true
        }
        return false
    }

    // Engine 2: OEM-Proof Double-Tap Fallback (Agar Accessibility key filter block ho)
    fun registerVolumeObserver(context: Context) {
        if (volReceiver != null) return
        val recv = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent?) {
                if (intent?.action != "android.media.VOLUME_CHANGED_ACTION") return
                val enabled = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean("vol_double_click_enabled", true)
                if (!enabled) return

                val now = SystemClock.elapsedRealtime()
                if (now - lastA11yKeyMs < 900L) return
                if (now - lastTriggerMs < 1400L) return

                val newVol = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1)
                val oldVol = intent.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1)
                if (newVol < 0 || oldVol < 0) return

                if (newVol < oldVol) {
                    val gap = now - lastBroadcastDownMs
                    if (gap in 70L..650L) {
                        lastBroadcastDownMs = 0L
                        restoreVolume(ctx, 2)
                        fireTrigger(ctx)
                    } else {
                        lastBroadcastDownMs = now
                    }
                }
            }
        }
        try {
            val filter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
            ContextCompat.registerReceiver(context, recv, filter, ContextCompat.RECEIVER_EXPORTED)
            volReceiver = recv
        } catch (_: Exception) {}
    }

    fun unregisterVolumeObserver(context: Context) {
        val r = volReceiver ?: return
        volReceiver = null
        try { context.unregisterReceiver(r) } catch (_: Exception) {}
    }

    private fun fireTrigger(context: Context) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastTriggerMs < 900L) return
        lastTriggerMs = now
        vibrateShort(context)
        triggerJarvisSafely(context)
    }

    private fun restoreVolume(context: Context, steps: Int) {
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val stream = if (am.isMusicActive) AudioManager.STREAM_MUSIC else AudioManager.USE_DEFAULT_STREAM_TYPE
            repeat(steps) {
                am.adjustSuggestedStreamVolume(AudioManager.ADJUST_RAISE, stream, 0)
            }
        } catch (_: Exception) {}
    }

    private fun vibrateShort(context: Context) {
        try {
            @Suppress("DEPRECATION")
            val vib = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createOneShot(50L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(50L)
            }
        } catch (_: Exception) {}
    }

    private fun triggerJarvisSafely(context: Context) {
        val hasMic = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (isOverlayRunning && hasMic) {
            try {
                val intent = Intent(context, JarvisOverlayService::class.java).apply {
                    action = JarvisOverlayService.ACTION_OPEN_MIC
                }
                context.startService(intent)
                return
            } catch (_: Exception) {}
        }
        try {
            pendingAutoMic = true
            val openApp = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            context.startActivity(openApp)
        } catch (_: Exception) {}
    }
}
