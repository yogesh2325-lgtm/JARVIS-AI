package com.yogesh.jarvis.features

import android.content.pm.PackageManager
import android.content.res.Resources
import android.os.Handler
import android.os.Looper
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale

object JarvisShizukuHelper {
    private const val REQ_CODE = 7001
    @Volatile private var listenerAdded = false

    private val binderListener = Shizuku.OnBinderReceivedListener {
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                if (isAvailable()) {
                    if (!hasPermission()) {
                        Shizuku.requestPermission(REQ_CODE)
                    } else {
                        Thread {
                            ensureAccessibilityEnabled()
                            grantSelfPowers()
                        }.start()
                    }
                }
            } catch (_: Throwable) {}
        }, 600L)
    }

    fun isAvailable(): Boolean = try { Shizuku.pingBinder() } catch (_: Throwable) { false }

    fun hasPermission(): Boolean {
        if (!isAvailable()) return false
        return try {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    fun requestPermissionIfNeeded() {
        try {
            if (!listenerAdded) {
                listenerAdded = true
                Shizuku.addBinderReceivedListenerSticky(binderListener)
            } else {
                Handler(Looper.getMainLooper()).postDelayed({
                    try {
                        if (isAvailable() && !hasPermission()) {
                            Shizuku.requestPermission(REQ_CODE)
                        } else if (hasPermission()) {
                            Thread {
                                ensureAccessibilityEnabled()
                                grantSelfPowers()
                            }.start()
                        }
                    } catch (_: Throwable) {}
                }, 600L)
            }
        } catch (_: Throwable) {}
    }

    fun exec(cmd: String): String? {
        if (!hasPermission()) return null
        return try {
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )
            method.isAccessible = true
            val process = method.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
            val out = BufferedReader(InputStreamReader(process.inputStream)).readText()
            process.waitFor()
            out.trim()
        } catch (_: Throwable) {
            null
        }
    }

    // Touch & Gestures
    fun tap(x: Int, y: Int): Boolean = exec("input tap $x $y") != null

    fun longPress(x: Int, y: Int, durationMs: Int = 1200): Boolean =
        exec("input swipe $x $y $x $y $durationMs") != null

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int = 350): Boolean =
        exec("input swipe $x1 $y1 $x2 $y2 $durationMs") != null

    fun scrollDown(): Boolean {
        val dm = Resources.getSystem().displayMetrics
        val x = (dm.widthPixels * 0.5f).toInt()
        val y1 = (dm.heightPixels * 0.78f).toInt()
        val y2 = (dm.heightPixels * 0.25f).toInt()
        return swipe(x, y1, x, y2, 300)
    }

    fun scrollUp(): Boolean {
        val dm = Resources.getSystem().displayMetrics
        val x = (dm.widthPixels * 0.5f).toInt()
        val y1 = (dm.heightPixels * 0.25f).toInt()
        val y2 = (dm.heightPixels * 0.78f).toInt()
        return swipe(x, y1, x, y2, 300)
    }

    // Hardware & Navigation Keys
    fun keyEvent(code: Int): Boolean = exec("input keyevent $code") != null
    fun wakeScreen(): Boolean = keyEvent(224)
    fun lockScreen(): Boolean = keyEvent(223)
    fun back(): Boolean = keyEvent(4)
    fun home(): Boolean = keyEvent(3)
    fun recents(): Boolean = keyEvent(187)
    fun pasteKey(): Boolean = keyEvent(279)
    fun mediaPlayPause(): Boolean = keyEvent(85)
    fun mediaNext(): Boolean = keyEvent(87)
    fun mediaPrev(): Boolean = keyEvent(88)

    // System Toggles
    fun setWifi(enable: Boolean): Boolean =
        exec("svc wifi ${if (enable) "enable" else "disable"}") != null

    fun setMobileData(enable: Boolean): Boolean =
        exec("svc data ${if (enable) "enable" else "disable"}") != null

    fun setBluetooth(enable: Boolean): Boolean {
        val arg = if (enable) "enable" else "disable"
        return exec("svc bluetooth $arg || cmd bluetooth_manager $arg") != null
    }

    fun setDarkMode(enable: Boolean): Boolean =
        exec("cmd uimode night ${if (enable) "yes" else "no"}") != null

    fun setAutoRotate(enable: Boolean): Boolean =
        exec("settings put system accelerometer_rotation ${if (enable) 1 else 0}") != null

    fun setDnd(enable: Boolean): Boolean =
        exec("cmd notification set_dnd ${if (enable) "priority" else "off"}") != null

    fun setAutoBrightness(enable: Boolean): Boolean =
        exec("settings put system screen_brightness_mode ${if (enable) 1 else 0}") != null

    fun setBrightness(percent: Int): Boolean {
        val p = percent.coerceIn(1, 100)
        val raw = ((p * 255) / 100).coerceIn(5, 255)
        return exec("settings put system screen_brightness_mode 0 && settings put system screen_brightness $raw") != null
    }

    // Status Bar
    fun expandNotifications(): Boolean = exec("cmd statusbar expand-notifications") != null
    fun expandQuickSettings(): Boolean = exec("cmd statusbar expand-settings") != null
    fun collapseStatusBar(): Boolean = exec("cmd statusbar collapse") != null

    // Apps, RAM & Vision Prep
    fun forceStopApp(pkg: String): Boolean = exec("am force-stop $pkg") != null
    fun launchApp(pkg: String): Boolean = exec("monkey -p $pkg -c android.intent.category.LAUNCHER 1") != null
    fun clearBackgroundRam(): Boolean = exec("am kill-all") != null
    fun takeScreenshot(path: String): Boolean = exec("screencap -p \"$path\"") != null

    fun getBatteryReport(): String? {
        val raw = exec("dumpsys battery") ?: return null
        var level = -1
        var tempTenths = -1
        var status = -1
        raw.lineSequence().forEach { line ->
            val t = line.trim()
            when {
                t.startsWith("level:") -> level = t.substringAfter(":").trim().toIntOrNull() ?: -1
                t.startsWith("temperature:") -> tempTenths = t.substringAfter(":").trim().toIntOrNull() ?: -1
                t.startsWith("status:") -> status = t.substringAfter(":").trim().toIntOrNull() ?: -1
            }
        }
        if (level < 0) return null
        val tempStr = if (tempTenths > 0) String.format(Locale.US, "%.1f degree", tempTenths / 10.0) else "pata nahi"
        val statusStr = when (status) {
            2 -> "charging par hai"
            5 -> "full charge hai"
            else -> "charging par nahi hai"
        }
        return "Battery $level percent hai, phone ka temperature $tempStr hai, aur abhi $statusStr."
    }

    // Auto-Heal Accessibility & Doze Whitelist
    fun ensureAccessibilityEnabled(
        pkg: String = "com.yogesh.jarvis",
        serviceClass: String = "com.yogesh.jarvis.service.JarvisHandsService"
    ): Boolean {
        if (!hasPermission()) return false
        val target = "$pkg/$serviceClass"
        val current = exec("settings get secure enabled_accessibility_services") ?: ""
        val cleaned = if (current == "null" || current.isBlank()) "" else current.trim()
        val updated = when {
            cleaned.contains(target) -> cleaned
            cleaned.isEmpty() -> target
            else -> "$cleaned:$target"
        }
        exec("settings put secure enabled_accessibility_services \"$updated\"")
        return exec("settings put secure accessibility_enabled 1") != null
    }

    fun grantSelfPowers(pkg: String = "com.yogesh.jarvis") {
        if (!hasPermission()) return
        exec("dumpsys deviceidle whitelist +$pkg")
        exec("pm grant $pkg android.permission.WRITE_SECURE_SETTINGS")
    }
}
