package com.yogesh.jarvis.features

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object JarvisShizukuPro {
    @Volatile private var recordingFile: String? = null
    private val ON_RX = Regex("\\b(on|chalu|enable|start|laga|lagao|fast|boost)\\b")
    private val OFF_RX = Regex("\\b(off|band|disable|stop|hata|hatao|normal|reset)\\b")

    private fun hasAny(s: String, vararg keys: String): Boolean = keys.any { s.contains(it) }

    private fun runShizukuBg(onReply: (String) -> Unit, block: () -> String) {
        Thread {
            if (!JarvisShizukuHelper.hasPermission()) {
                onReply("Shizuku connect nahi hai, ek baar Shizuku app mein Start daba do.")
                return@Thread
            }
            val msg = try { block() } catch (_: Throwable) { "Command chalane mein dikkat aayi." }
            onReply(msg)
        }.start()
    }

    fun tryHandle(context: Context?, rawQuery: String, onReply: (String) -> Unit): Boolean {
        val q = rawQuery.lowercase(Locale.ROOT).trim()
        if (q.isEmpty()) return false

        // 1. SILENT SCREEN RECORDER (Start / Stop)
        if (hasAny(q, "screen record", "screen recording", "video record", "recording")) {
            val stop = hasAny(q, "stop", "band", "off", "save", "rok")
            runShizukuBg(onReply) {
                if (stop) {
                    JarvisShizukuHelper.exec("pkill -2 screenrecord || killall -2 screenrecord")
                    val saved = recordingFile
                    recordingFile = null
                    if (saved != null) {
                        try { Thread.sleep(800) } catch (_: Throwable) {}
                        JarvisShizukuHelper.exec("am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file://$saved")
                        "Screen recording stop karke gallery mein save kar di hai."
                    } else {
                        "Screen recording band kar di hai."
                    }
                } else {
                    val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    val path = "/sdcard/Movies/JARVIS_rec_$ts.mp4"
                    recordingFile = path
                    JarvisShizukuHelper.exec("mkdir -p /sdcard/Movies && nohup screenrecord --time-limit 180 '$path' >/dev/null 2>&1 &")
                    "Screen recording start ho gayi hai. Band karne ke liye bolo screen record band karo."
                }
            }
            return true
        }

        // 2. LIVE NOTIFICATION READER
        if (hasAny(q, "notification padh", "notifications padh", "kya notification", "notification batao", "notifications batao", "read notification")) {
            runShizukuBg(onReply) {
                val raw = JarvisShizukuHelper.exec("dumpsys notification --noredact") ?: ""
                val titles = Regex("android\\.title=String \\(([^)]{2,60})\\)").findAll(raw).map { it.groupValues[1].trim() }.toList()
                val texts = Regex("android\\.text=String \\(([^)]{2,90})\\)").findAll(raw).map { it.groupValues[1].trim() }.toList()
                val items = mutableListOf<String>()
                for (i in titles.indices) {
                    val t = titles[i]
                    if (t.contains("JARVIS", ignoreCase = true) || t.contains("Shizuku", ignoreCase = true) || t.contains("USB", ignoreCase = true)) continue
                    val body = texts.getOrNull(i) ?: ""
                    val entry = if (body.isNotEmpty() && body != t) "$t: $body" else t
                    if (entry !in items) items.add(entry)
                    if (items.size >= 4) break
                }
                if (items.isEmpty()) "Abhi koi naya notification nahi hai."
                else "Latest notifications hain: " + items.joinToString(". ")
            }
            return true
        }

        // 3. ANIMATION TURBO SPEED BOOST (0.5x / 1.0x)
        if (hasAny(q, "phone fast", "turbo mode", "animation fast", "speed boost", "animation normal", "animation reset")) {
            val reset = OFF_RX.containsMatchIn(q) && !ON_RX.containsMatchIn(q)
            val scale = if (reset) "1.0" else "0.5"
            runShizukuBg(onReply) {
                JarvisShizukuHelper.exec(
                    "settings put global window_animation_scale $scale; " +
                        "settings put global transition_animation_scale $scale; " +
                        "settings put global animator_duration_scale $scale"
                )
                if (reset) "Animations wapas normal speed par set kar diye hain."
                else "Turbo boost on! Animations 0.5x kar diye hain, ab phone double fast feel hoga."
            }
            return true
        }

        // 4. BLACK & WHITE READING MODE (Grayscale)
        if (hasAny(q, "reading mode", "grayscale", "greyscale", "black and white")) {
            val disable = OFF_RX.containsMatchIn(q) && !ON_RX.containsMatchIn(q)
            runShizukuBg(onReply) {
                if (disable) {
                    JarvisShizukuHelper.exec("settings put secure accessibility_display_daltonizer_enabled 0")
                    "Reading mode band kar diya, colors wapas aa gaye."
                } else {
                    JarvisShizukuHelper.exec(
                        "settings put secure accessibility_display_daltonizer_enabled 1; " +
                            "settings put secure accessibility_display_daltonizer 0"
                    )
                    "Black and white reading mode on kar diya hai, aankhon par stress kam padega."
                }
            }
            return true
        }

        // 5. CAFFEINE MODE (Keep Screen Awake)
        if (hasAny(q, "caffeine", "screen on rakho", "screen mat band", "screen awake", "display on rakho")) {
            val disable = OFF_RX.containsMatchIn(q) && !ON_RX.containsMatchIn(q)
            runShizukuBg(onReply) {
                if (disable) {
                    JarvisShizukuHelper.exec("settings put system screen_off_timeout 60000; svc power stayon false")
                    "Caffeine mode band kar diya, screen 1 minute mein apne aap off ho jayegi."
                } else {
                    JarvisShizukuHelper.exec("settings put system screen_off_timeout 1800000")
                    "Caffeine mode on! Ab 30 minute tak screen apne aap band nahi hogi."
                }
            }
            return true
        }

        // 6. AUTO-BRIGHTNESS TOGGLE
        if (hasAny(q, "auto brightness", "adaptive brightness")) {
            val disable = OFF_RX.containsMatchIn(q) && !ON_RX.containsMatchIn(q)
            runShizukuBg(onReply) {
                val v = if (disable) "0" else "1"
                JarvisShizukuHelper.exec("settings put system screen_brightness_mode $v")
                if (disable) "Auto brightness band kar diya hai." else "Auto brightness on kar diya hai."
            }
            return true
        }

        // 7. DEEP PHONE HEALTH (Storage + RAM + Battery)
        if (hasAny(q, "phone health", "storage batao", "ram batao", "storage aur ram", "system status")) {
            runShizukuBg(onReply) {
                val df = JarvisShizukuHelper.exec("df -h /data | tail -n 1") ?: ""
                val parts = df.trim().split(Regex("\\s+"))
                val freeStorage = if (parts.size >= 4) parts[3] else "unknown"
                val memRaw = JarvisShizukuHelper.exec("cat /proc/meminfo | head -n 3") ?: ""
                val availKb = Regex("MemAvailable:\\s+(\\d+)").find(memRaw)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val availGb = if (availKb > 0) String.format(Locale.US, "%.1f GB", availKb / 1048576.0) else "unknown"
                val bat = JarvisShizukuHelper.getBatteryReport() ?: ""
                "Phone health report: Free storage $freeStorage hai, available RAM $availGb hai. $bat".trim()
            }
            return true
        }

        // 8. QUICK NAVIGATION (Last App / Recents / Home)
        if (hasAny(q, "pichla app", "last app", "previous app", "switch app")) {
            runShizukuBg(onReply) {
                JarvisShizukuHelper.exec("input keyevent 187")
                try { Thread.sleep(180) } catch (_: Throwable) {}
                JarvisShizukuHelper.exec("input keyevent 187")
                "Pichle app par switch kar diya."
            }
            return true
        }
        if (hasAny(q, "recent apps", "recents kholo", "background apps dikhao")) {
            runShizukuBg(onReply) {
                JarvisShizukuHelper.exec("input keyevent 187")
                "Recent apps khol diye hain."
            }
            return true
        }
        if (hasAny(q, "home screen par", "home par jao", "go home")) {
            runShizukuBg(onReply) {
                JarvisShizukuHelper.exec("input keyevent 3")
                "Home screen par aa gaye."
            }
            return true
        }

        return false
    }
}
