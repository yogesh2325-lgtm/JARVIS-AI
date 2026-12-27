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
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.yogesh.jarvis.MainActivity
import com.yogesh.jarvis.service.JarvisOverlayService

object JarvisVolTriggerHelper {
    private const val PREFS = "jarvis_ultra_prefs"
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingVolDown: Runnable? = null
    private var volReceiver: BroadcastReceiver? = null

    @Volatile var isOverlayRunning: Boolean = false
    @Volatile var pendingAutoMic: Boolean = false
    @Volatile private var lastA11yKeyMs: Long = 0L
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

    // Engine 1: Accessibility Key Filter
    fun handleKeyEvent(service: AccessibilityService, event: KeyEvent?): Boolean {
        if (event == null || event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        val enabled = service.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("vol_double_click_enabled", true)
        if (!enabled) return false

        lastA11yKeyMs = SystemClock.elapsedRealtime()
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.repeatCount > 0) {
                cancelPendingVolume()
                lowerVolumeOneStep(service)
                return true
            }
            if (pendingVolDown != null) {
                cancelPendingVolume()
                fireTrigger(service)
                return true
            }
            val appCtx = service.applicationContext
            val task = Runnable {
                pendingVolDown = null
                lowerVolumeOneStep(appCtx)
            }
            pendingVolDown = task
            mainHandler.postDelayed(task, 350L)
            return true
        }
        return event.action == KeyEvent.ACTION_UP
    }

    // Engine 2: OEM-Proof System Volume Broadcast Fallback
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
                    if (gap in 70L..700L) {
                        lastBroadcastDownMs = 0L
                        restoreVolumeTwoSteps(ctx)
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
        if (now - lastTriggerMs < 1000L) return
        lastTriggerMs = now
        vibrateShort(context)
        triggerJarvisSafely(context)
    }

    private fun cancelPendingVolume() {
        pendingVolDown?.let { mainHandler.removeCallbacks(it) }
        pendingVolDown = null
    }

    private fun lowerVolumeOneStep(context: Context) {
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            am.adjustSuggestedStreamVolume(
                AudioManager.ADJUST_LOWER,
                AudioManager.USE_DEFAULT_STREAM_TYPE,
                AudioManager.FLAG_SHOW_UI or AudioManager.FLAG_PLAY_SOUND
            )
        } catch (_: Exception) {}
    }

    private fun restoreVolumeTwoSteps(context: Context) {
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            am.adjustSuggestedStreamVolume(AudioManager.ADJUST_RAISE, AudioManager.USE_DEFAULT_STREAM_TYPE, 0)
            am.adjustSuggestedStreamVolume(AudioManager.ADJUST_RAISE, AudioManager.USE_DEFAULT_STREAM_TYPE, 0)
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
