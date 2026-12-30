package com.yogesh.jarvis.features

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import java.util.Locale

object JarvisShizukuCommands {
    private val ON_REGEX = Regex("\\b(on|chalu|enable|jala|jalao|khol|kholo|start|laga|lagao|bada|badha|badhao|full|max|tez)\\b")
    private val OFF_REGEX = Regex("\\b(off|band|disable|bujha|bujhao|hata|hatao|hatado|stop|kam|low|min|mute)\\b")

    private fun hasAny(s: String, vararg keys: String): Boolean = keys.any { s.contains(it) }
    private fun wantsOn(s: String): Boolean = ON_REGEX.containsMatchIn(s)
    private fun wantsOff(s: String): Boolean = OFF_REGEX.containsMatchIn(s)

    private fun runShizuku(onReply: (String) -> Unit, block: () -> String) {
        Thread {
            if (!JarvisShizukuHelper.hasPermission()) {
                onReply("Shizuku abhi connect nahi hai, ek baar Shizuku app mein Start daba do.")
                return@Thread
            }
            val msg = try { block() } catch (_: Throwable) { "Command chalane mein thodi dikkat aayi." }
            onReply(msg)
        }.start()
    }

    fun tryHandle(context: Context?, rawQuery: String, onReply: (String) -> Unit): Boolean {
        val q = rawQuery.lowercase(Locale.ROOT).trim()
        if (q.isEmpty()) return false

        // Final Auto-Triggers + APK Backup + Smart Hotspot Suite (v11.0)
        if (JarvisAutoSuite.tryHandle(context, rawQuery, onReply)) return true

        // Shizuku Ultra Complete Suite (v10.0)
        if (JarvisShizukuUltra.tryHandle(context, rawQuery, onReply)) return true

        if (JarvisReelController.tryHandle(context, rawQuery, onReply)) return true
        if (JarvisShizukuPro.tryHandle(context, rawQuery, onReply)) return true

        if (JarvisPowerSuite.tryHandle(context, rawQuery, onReply)) return true
        if (JarvisMegaBrain.tryHandleFast(context, rawQuery, onReply)) return true

        // 0. Smart Music & Lyrics Player (Spotify + YouTube)
        if (JarvisMusicPlayer.tryHandle(context, rawQuery, onReply)) return true

        // 1. Vision-Tap (dekh kar kisi bhi button/icon par tap)
        if (hasAny(q, "vision tap", "vision se", "dekh kar", "dekhkar") &&
            hasAny(q, "tap", "click", "dabao", "daba", "press")
        ) {
            val target = rawQuery
                .replace(Regex("(?i)(hey jarvis|jarvis|vision tap|vision se|dekh kar|dekhkar|par click karo|pe click karo|click karo|tap karo|dabao|daba do|press karo)"), "")
                .trim()
            if (target.isNotEmpty()) {
                runShizuku(onReply) { JarvisShizukuVision.findAndTapTarget(context, target) }
                return true
            }
        }

        // 2. Gemini Vision Eye (Screen padho / dekho / sawal solve karo)
        if (hasAny(
                q,
                "screen par kya", "screen pe kya", "screen mein kya", "screen dekho",
                "screen padho", "screen read", "what is on my screen", "what's on my screen",
                "ye sawal", "is sawal", "question solve", "ye solve karo",
                "is photo mein", "is image mein", "photo padho", "ye padh kar batao"
            )
        ) {
            runShizuku(onReply) { JarvisShizukuVision.analyzeScreen(context, rawQuery) }
            return true
        }

        // 3. Screenshot Save to Gallery
        if (hasAny(q, "screenshot lo", "screenshot le", "take screenshot", "capture screen", "screen shot lo")) {
            runShizuku(onReply) {
                val saved = JarvisShizukuHelper.saveScreenshotToGallery()
                if (saved != null) "Screenshot save kar diya hai." else "Screenshot nahi liya ja saka."
            }
            return true
        }

        // 4. Stealth Fast Type (Hindi/English/Emoji via Clipboard + Shizuku Paste)
        if (hasAny(q, "yahan type karo", "yaha type karo", "fast type", "shizuku type")) {
            val toType = rawQuery
                .replace(Regex("(?i)^.*?(yahan type karo|yaha type karo|fast type|shizuku type)\\s*"), "")
                .trim()
            if (toType.isNotEmpty()) {
                runShizuku(onReply) {
                    val ok = JarvisShizukuHelper.typeTextFast(context, toType, pressEnter = false)
                    if (ok) "Type kar diya hai." else "Text box select nahi hai ya paste fail hua."
                }
                return true
            }
        }

        // 5. Flashlight / Torch
        if (hasAny(q, "flashlight", "flash light", "torch", "light jala", "light bujha")) {
            val enable = if (wantsOff(q) && !wantsOn(q)) false else true
            val ok = toggleFlashlight(context, enable)
            onReply(
                if (ok) (if (enable) "Flashlight on kar di hai." else "Flashlight band kar di hai.")
                else "Flashlight control nahi ho paya."
            )
            return true
        }

        // 6. Shizuku Status & Auto-Heal
        if (hasAny(q, "shizuku status", "shizuku check", "accessibility heal", "accessibility fix", "jarvis hands fix")) {
            runShizuku(onReply) {
                JarvisShizukuHelper.ensureAccessibilityEnabled()
                JarvisShizukuHelper.grantSelfPowers()
                "Shizuku active hai! JARVIS Hands accessibility aur battery whitelist dono heal kar diye hain."
            }
            return true
        }

        // 7. Wi-Fi
        if (hasAny(q, "wifi", "wi-fi", "wai fai") && (wantsOn(q) || wantsOff(q))) {
            val enable = wantsOn(q) && !wantsOff(q)
            runShizuku(onReply) {
                JarvisShizukuHelper.setWifi(enable)
                if (enable) "Wi-Fi on kar diya hai." else "Wi-Fi band kar diya hai."
            }
            return true
        }

        // 8. Mobile Data
        if (hasAny(q, "mobile data", "internet data", "net on", "net off", "net band", "net chalu", "data on", "data off", "data band", "data chalu")) {
            val enable = wantsOn(q) && !wantsOff(q)
            runShizuku(onReply) {
                JarvisShizukuHelper.setMobileData(enable)
                if (enable) "Mobile data on kar diya hai." else "Mobile data band kar diya hai."
            }
            return true
        }

        // 9. Bluetooth
        if (hasAny(q, "bluetooth", "blutooth") && (wantsOn(q) || wantsOff(q))) {
            val enable = wantsOn(q) && !wantsOff(q)
            runShizuku(onReply) {
                JarvisShizukuHelper.setBluetooth(enable)
                if (enable) "Bluetooth on kar diya hai." else "Bluetooth band kar diya hai."
            }
            return true
        }

        // 10. Dark Mode / Light Mode
        if (hasAny(q, "dark mode", "night mode", "light mode")) {
            val enableDark = when {
                q.contains("light mode") -> false
                wantsOff(q) -> false
                else -> true
            }
            runShizuku(onReply) {
                JarvisShizukuHelper.setDarkMode(enableDark)
                if (enableDark) "Dark mode on kar diya hai." else "Light mode laga diya hai."
            }
            return true
        }

        // 11. Auto-Rotate
        if (hasAny(q, "auto rotate", "autorotate", "screen rotation", "rotate on", "rotate off", "rotate band", "rotate chalu")) {
            val enable = wantsOn(q) && !wantsOff(q)
            runShizuku(onReply) {
                JarvisShizukuHelper.setAutoRotate(enable)
                if (enable) "Auto-rotate on kar diya hai." else "Auto-rotate band kar diya hai."
            }
            return true
        }

        // 12. Do Not Disturb (DND)
        if (hasAny(q, "do not disturb", "dnd")) {
            val enable = !(wantsOff(q) && !wantsOn(q))
            runShizuku(onReply) {
                JarvisShizukuHelper.setDnd(enable)
                if (enable) "Do Not Disturb on kar diya hai." else "Do Not Disturb band kar diya hai."
            }
            return true
        }

        // 13. Screen Timeout
        if (hasAny(q, "screen timeout", "display timeout")) {
            val num = Regex("\\d+").find(q)?.value?.toIntOrNull()
            if (num != null) {
                val secs = if (hasAny(q, "minute", "min", "mint")) num * 60 else num
                runShizuku(onReply) {
                    JarvisShizukuHelper.setScreenTimeoutSeconds(secs)
                    "Screen timeout set kar diya hai."
                }
                return true
            }
        }

        // 14. Brightness
        if (hasAny(q, "brightness", "roshni", "screen light")) {
            val num = Regex("\\d+").find(q)?.value?.toIntOrNull()
            runShizuku(onReply) {
                when {
                    q.contains("auto") -> {
                        JarvisShizukuHelper.setAutoBrightness(true)
                        "Auto-brightness on kar di hai."
                    }
                    num != null -> {
                        val p = num.coerceIn(1, 100)
                        JarvisShizukuHelper.setBrightness(p)
                        "Brightness $p percent set kar di hai."
                    }
                    hasAny(q, "full", "max", "zyada", "jyada", "badha", "tez") -> {
                        JarvisShizukuHelper.setBrightness(95)
                        "Brightness full kar di hai."
                    }
                    hasAny(q, "low", "min", "kam", "dhimi") -> {
                        JarvisShizukuHelper.setBrightness(15)
                        "Brightness kam kar di hai."
                    }
                    else -> {
                        JarvisShizukuHelper.setBrightness(50)
                        "Brightness 50 percent kar di hai."
                    }
                }
            }
            return true
        }

        // 15. Media Volume
        if (hasAny(q, "volume", "awaaz", "awaz", "sound") && !hasAny(q, "voice", "ladki")) {
            val num = Regex("\\d+").find(q)?.value?.toIntOrNull()
            val ok = when {
                num != null -> setMediaVolumePercent(context, num)
                hasAny(q, "full", "max") -> setMediaVolumePercent(context, 100)
                hasAny(q, "mute", "zero", "band") -> setMediaVolumePercent(context, 0)
                hasAny(q, "badha", "up", "tez", "zyada", "jyada") -> stepMediaVolume(context, +1)
                hasAny(q, "kam", "down", "low", "dhimi") -> stepMediaVolume(context, -1)
                else -> false
            }
            if (ok) {
                onReply(if (num != null) "Volume ${num.coerceIn(0, 100)} percent kar diya hai." else "Volume adjust kar diya hai.")
                return true
            }
        }

        // 16. Media Play / Pause / Next / Previous
        if (hasAny(q, "gaana pause", "music pause", "video pause", "song pause", "gaana play", "music play", "video play", "resume music")) {
            runShizuku(onReply) {
                JarvisShizukuHelper.mediaPlayPause()
                "Done."
            }
            return true
        }
        if (hasAny(q, "next song", "agla gaana", "next track", "next video")) {
            runShizuku(onReply) {
                JarvisShizukuHelper.mediaNext()
                "Agla track laga diya."
            }
            return true
        }
        if (hasAny(q, "previous song", "pichla gaana", "previous track")) {
            runShizuku(onReply) {
                JarvisShizukuHelper.mediaPrev()
                "Pichla track laga diya."
            }
            return true
        }

        // 17. Notification Panel / Quick Settings
        if (hasAny(q, "notification panel", "notifications kholo", "notification kholo", "status bar")) {
            val close = wantsOff(q) || hasAny(q, "upar karo", "close")
            runShizuku(onReply) {
                if (close) {
                    JarvisShizukuHelper.collapseStatusBar()
                    "Notification panel band kar diya."
                } else {
                    JarvisShizukuHelper.expandNotifications()
                    "Notification panel khol diya."
                }
            }
            return true
        }
        if (hasAny(q, "quick settings", "control center")) {
            runShizuku(onReply) {
                JarvisShizukuHelper.expandQuickSettings()
                "Quick settings khol di hain."
            }
            return true
        }

        // 18. Navigation & Screen Lock
        if (hasAny(q, "screen lock karo", "phone lock karo", "lock the screen", "lock phone", "screen band karo")) {
            runShizuku(onReply) {
                JarvisShizukuHelper.lockScreen()
                "Screen lock kar di hai."
            }
            return true
        }
        if (hasAny(q, "recent apps", "recents kholo", "background apps dikhao")) {
            runShizuku(onReply) {
                JarvisShizukuHelper.recents()
                "Recent apps khol diye."
            }
            return true
        }
        if (hasAny(q, "home screen par jao", "home par jao", "go home", "go to home")) {
            runShizuku(onReply) {
                JarvisShizukuHelper.home()
                "Home screen par aa gaye."
            }
            return true
        }

        // 19. Battery & Phone Temperature
        if (hasAny(q, "battery kitni", "battery status", "battery report", "phone ka temp", "phone temperature", "battery temperature", "phone kitna garam")) {
            runShizuku(onReply) {
                JarvisShizukuHelper.getBatteryReport() ?: "Battery info nahi mil payi."
            }
            return true
        }

        // 20. Clean RAM / Kill Background Apps
        if (hasAny(q, "ram clean", "clean ram", "ram clear", "clear ram", "phone boost", "background apps band", "sab apps band")) {
            runShizuku(onReply) {
                JarvisShizukuHelper.clearBackgroundRam()
                "Background apps clean kar di hain, RAM free ho gayi."
            }
            return true
        }

        // 21. Force-Stop Specific App
        if (hasAny(q, "force stop", "forcestop", "kill app", "ko band kar", "band kar do")) {
            val match = findInstalledPackage(context, q)
            if (match != null) {
                val (label, pkg) = match
                runShizuku(onReply) {
                    JarvisShizukuHelper.forceStopApp(pkg)
                    "$label ko force stop kar diya hai."
                }
                return true
            }
        }

        if (JarvisMegaBrain.tryHandleAiMultiTool(context, rawQuery, onReply)) return true
        return false
    }

    private fun toggleFlashlight(context: Context?, enable: Boolean): Boolean {
        if (context == null) return false
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val camId = cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return false
            cm.setTorchMode(camId, enable)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun setMediaVolumePercent(context: Context?, percent: Int): Boolean {
        if (context == null) return false
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val target = ((percent.coerceIn(0, 100) * max) / 100.0).toInt().coerceIn(0, max)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun stepMediaVolume(context: Context?, dir: Int): Boolean {
        if (context == null) return false
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val flag = if (dir > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, flag, 0)
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, flag, 0)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun findInstalledPackage(context: Context?, q: String): Pair<String, String>? {
        if (context == null) return null
        val protectedPkgs = setOf("com.yogesh.jarvis", "moe.shizuku.privileged.api", "com.termux")
        return try {
            val pm = context.packageManager
            val apps = pm.getInstalledApplications(0)
            var best: Pair<String, String>? = null
            var bestLen = 0
            for (app in apps) {
                val pkg = app.packageName ?: continue
                if (pkg in protectedPkgs) continue
                val label = pm.getApplicationLabel(app)?.toString()?.trim() ?: continue
                val lowLabel = label.lowercase(Locale.ROOT)
                if (lowLabel.length >= 3 && q.contains(lowLabel) && lowLabel.length > bestLen) {
                    best = label to pkg
                    bestLen = lowLabel.length
                }
            }
            best
        } catch (_: Throwable) {
            null
        }
    }
}
