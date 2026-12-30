package com.yogesh.jarvis.features

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader

object JarvisShizukuHelper {
    private const val REQ_CODE = 7001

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
        if (!isAvailable() || hasPermission()) return
        try { Shizuku.requestPermission(REQ_CODE) } catch (_: Throwable) {}
    }

    fun exec(cmd: String): String? {
        if (!hasPermission()) return null
        return try {
            val p = Shizuku.newProcess(arrayOf("sh", "-c", cmd), null, null)
            val out = BufferedReader(InputStreamReader(p.inputStream)).readText()
            p.waitFor()
            out.trim()
        } catch (_: Throwable) {
            null
        }
    }

    fun tap(x: Int, y: Int): Boolean = exec("input tap $x $y") != null
    fun longPress(x: Int, y: Int, durationMs: Int = 1200): Boolean =
        exec("input swipe $x $y $x $y $durationMs") != null
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int = 350): Boolean =
        exec("input swipe $x1 $y1 $x2 $y2 $durationMs") != null
    fun scrollDown(): Boolean = swipe(540, 1750, 540, 450, 300)
    fun scrollUp(): Boolean = swipe(540, 450, 540, 1750, 300)
    fun keyEvent(code: Int): Boolean = exec("input keyevent $code") != null
    fun wakeScreen(): Boolean = keyEvent(224)
    fun back(): Boolean = keyEvent(4)
    fun home(): Boolean = keyEvent(3)
}
