package com.yogesh.jarvis.features

import android.content.pm.PackageManager
import android.content.res.Resources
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

    fun keyEvent(code: Int): Boolean = exec("input keyevent $code") != null
    fun wakeScreen(): Boolean = keyEvent(224)
    fun back(): Boolean = keyEvent(4)
    fun home(): Boolean = keyEvent(3)
}
