package com.yogesh.jarvis.features

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Resources
import android.os.Handler
import android.os.Looper
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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

    private fun startProcess(cmdArgs: Array<String>): Process? {
        if (!hasPermission()) return null
        return try {
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )
            method.isAccessible = true
            method.invoke(null, cmdArgs, null, null) as Process
        } catch (_: Throwable) {
            null
        }
    }

    fun exec(cmd: String): String? {
        val process = startProcess(arrayOf("sh", "-c", cmd)) ?: return null
        return try {
            val out = BufferedReader(InputStreamReader(process.inputStream)).readText()
            process.waitFor()
            out.trim()
        } catch (_: Throwable) {
            null
        }
    }

    fun execBytes(cmdArgs: Array<String>): ByteArray? {
        val process = startProcess(cmdArgs) ?: return null
        return try {
            val buf = ByteArrayOutputStream()
            val tmp = ByteArray(16384)
            val ins = process.inputStream
            while (true) {
                val n = ins.read(tmp)
                if (n <= 0) break
                buf.write(tmp, 0, n)
            }
            process.waitFor()
            val bytes = buf.toByteArray()
            if (bytes.isEmpty()) null else bytes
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
    fun enterKey(): Boolean = keyEvent(66)
    fun deleteKey(): Boolean = keyEvent(67)
    fun pasteKey(): Boolean = keyEvent(279)
    fun mediaPlayPause(): Boolean = keyEvent(85)
    fun mediaNext(): Boolean = keyEvent(87)
    fun mediaPrev(): Boolean = keyEvent(88)

    // Stealth Fast Typing (Works for Hindi, Hinglish & Emojis via Clipboard + keyevent 279)
    fun typeTextFast(context: Context?, text: String, pressEnter: Boolean = false): Boolean {
        if (!hasPermission() || context == null || text.isEmpty()) return false
        val latch = CountDownLatch(1)
        var copied = false
        Handler(Looper.getMainLooper()).post {
            try {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("jarvis_input", text))
                copied = true
            } catch (_: Throwable) {}
            latch.countDown()
        }
        try { latch.await(1500, TimeUnit.MILLISECONDS) } catch (_: Throwable) {}
        if (!copied) return false
        try { Thread.sleep(150) } catch (_: Throwable) {}
        val pasted = pasteKey()
        if (pasted && pressEnter) {
            try { Thread.sleep(200) } catch (_: Throwable) {}
            enterKey()
        }
        return pasted
    }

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

    fun setScreenTimeoutSeconds(seconds: Int): Boolean {
        val ms = seconds.coerceIn(15, 1800) * 1000
        return exec("settings put system screen_off_timeout $ms") != null
    }

    // Status Bar
    fun expandNotifications(): Boolean = exec("cmd statusbar expand-notifications") != null
    fun expandQuickSettings(): Boolean = exec("cmd statusbar expand-settings") != null
    fun collapseStatusBar(): Boolean = exec("cmd statusbar collapse") != null

    // Apps, RAM & Screenshot
    fun forceStopApp(pkg: String): Boolean = exec("am force-stop $pkg") != null
    fun launchApp(pkg: String): Boolean = exec("monkey -p $pkg -c android.intent.category.LAUNCHER 1") != null
    fun clearBackgroundRam(): Boolean = exec("am kill-all") != null

    fun captureScreenPngBytes(): ByteArray? = execBytes(arrayOf("screencap", "-p"))

    fun saveScreenshotToGallery(): String? {
        val dir = "/sdcard/Pictures/Screenshots"
        val file = "$dir/JARVIS_${System.currentTimeMillis()}.png"
        val ok = exec("mkdir -p \"$dir\" && screencap -p \"$file\"") != null
        return if (ok) file else null
    }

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
