package com.yogesh.jarvis.features

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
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

    @Volatile var isOverlayRunning: Boolean = false
    @Volatile var pendingAutoMic: Boolean = false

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

        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.repeatCount > 0) {
                cancelPendingVolume()
                lowerVolumeOneStep(service)
                return true
            }
            if (pendingVolDown != null) {
                cancelPendingVolume()
                vibrateShort(service)
                triggerJarvisSafely(service)
                return true
            }
            val appCtx = service.applicationContext
            val task = Runnable {
                pendingVolDown = null
                lowerVolumeOneStep(appCtx)
            }
            pendingVolDown = task
            mainHandler.postDelayed(task, 330L)
            return true
        }
        if (event.action == KeyEvent.ACTION_UP) {
            return true
        }
        return false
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

        if (hasMic && Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                val intent = Intent(context, JarvisOverlayService::class.java).apply {
                    action = JarvisOverlayService.ACTION_OPEN_MIC
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ContextCompat.startForegroundService(context, intent)
                } else {
                    context.startService(intent)
                }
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
