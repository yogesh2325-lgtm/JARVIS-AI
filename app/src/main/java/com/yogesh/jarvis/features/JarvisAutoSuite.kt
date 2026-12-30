package com.yogesh.jarvis.features

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.RingtoneManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.yogesh.jarvis.service.JarvisHandsService
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

object JarvisAutoSuite {
    private const val PREFS = "jarvis_auto_suite_prefs"
    private const val KEY_LOW_BAT_ON = "low_bat_on"
    private const val KEY_LOW_BAT_PCT = "low_bat_pct"
    private const val KEY_FULL_CHG_ON = "full_chg_on"
    private const val KEY_FULL_CHG_PCT = "full_chg_pct"
    private const val KEY_NIGHT_ON = "night_on"
    private const val KEY_NIGHT_H = "night_h"
    private const val KEY_NIGHT_M = "night_m"
    private const val KEY_MORNING_ON = "morning_on"
    private const val KEY_MORNING_H = "morning_h"
    private const val KEY_MORNING_M = "morning_m"

    private val watcherRunning = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var appCtx: Context? = null

    private var lowBatFiredThisCycle = false
    private var fullChgFiredThisCycle = false
    private var lastNightDate = ""
    private var lastMorningDate = ""

    private val ON_RX = Regex("\\b(on|chalu|enable|start|laga|lagao|set)\\b")
    private val OFF_RX = Regex("\\b(off|band|disable|stop|hata|hatao)\\b")

    private val APP_ALIASES = mapOf(
        "whatsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
        "watsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
        "instagram" to listOf("com.instagram.android"),
        "insta" to listOf("com.instagram.android"),
        "youtube" to listOf("com.google.android.youtube"),
        "spotify" to listOf("com.spotify.music"),
        "chrome" to listOf("com.android.chrome"),
        "termux" to listOf("com.termux"),
        "shizuku" to listOf("moe.shizuku.privileged.api"),
        "telegram" to listOf("org.telegram.messenger"),
        "snapchat" to listOf("com.snapchat.android"),
        "facebook" to listOf("com.facebook.katana"),
        "bgmi" to listOf("com.pubg.imobile"),
        "free fire" to listOf("com.dts.freefiremax", "com.dts.freefireth")
    )

    private fun hasAny(s: String, vararg keys: String): Boolean = keys.any { s.contains(it) }
    private fun shQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    private fun runShizukuBg(onReply: (String) -> Unit, block: () -> String) {
        Thread {
            if (!JarvisShizukuHelper.hasPermission()) {
                onReply("Shizuku connect nahi hai, ek baar Shizuku app mein Start daba kar JARVIS ko ON karo.")
                return@Thread
            }
            val msg = try { block() } catch (_: Throwable) { "Command chalane mein dikkat aayi." }
            onReply(msg)
        }.start()
    }

    // =========================================================================
    // 1. LIGHTWEIGHT BACKGROUND AUTO-TRIGGER DAEMON (Respects Mummy Mode)
    // =========================================================================
    fun ensureWatcherStarted(context: Context?) {
        if (context == null) return
        appCtx = context.applicationContext
        if (watcherRunning.compareAndSet(false, true)) {
            Thread { runWatcherLoop() }.start()
        }
    }

    private fun runWatcherLoop() {
        try {
            while (true) {
                try { Thread.sleep(45_000L) } catch (_: Throwable) { break }
                val ctx = appCtx ?: continue
                if (!JarvisMasterControl.isEnabled(ctx)) continue
                try { evaluateTriggers(ctx) } catch (_: Throwable) {}
            }
        } finally {
            watcherRunning.set(false)
        }
    }

    private fun evaluateTriggers(ctx: Context) {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lowBatOn = sp.getBoolean(KEY_LOW_BAT_ON, false)
        val fullChgOn = sp.getBoolean(KEY_FULL_CHG_ON, false)
        val nightOn = sp.getBoolean(KEY_NIGHT_ON, false)
        val morningOn = sp.getBoolean(KEY_MORNING_ON, false)
        if (!lowBatOn && !fullChgOn && !nightOn && !morningOn) return

        // A. Battery Triggers
        if (lowBatOn || fullChgOn) {
            val bat = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = bat?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = bat?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            val status = bat?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL

            if (level >= 0 && scale > 0) {
                val pct = (level * 100) / scale

                if (lowBatOn) {
                    val threshold = sp.getInt(KEY_LOW_BAT_PCT, 15)
                    if (pct > threshold + 5 || isCharging) {
                        lowBatFiredThisCycle = false
                    } else if (!isCharging && pct <= threshold && !lowBatFiredThisCycle) {
                        lowBatFiredThisCycle = true
                        if (JarvisShizukuHelper.hasPermission()) {
                            JarvisShizukuHelper.exec("settings put global low_power 1")
                            JarvisShizukuHelper.setBrightness(20)
                            JarvisShizukuHelper.setBluetooth(false)
                            JarvisShizukuHelper.clearBackgroundRam()
                        }
                        showToast(ctx, "JARVIS Auto-Trigger: Battery $pct% — Power Saver ON!")
                    }
                }

                if (fullChgOn) {
                    val target = sp.getInt(KEY_FULL_CHG_PCT, 95)
                    if (!isCharging || pct < target - 5) {
                        fullChgFiredThisCycle = false
                    } else if (isCharging && pct >= target && !fullChgFiredThisCycle) {
                        fullChgFiredThisCycle = true
                        playAlertTone(ctx)
                        showToast(ctx, "JARVIS Alert: Battery $pct% charge ho gayi hai, charger nikal lo!")
                    }
                }
            }
        }

        // B. Scheduled Time Triggers (Night & Morning)
        if (nightOn || morningOn) {
            val cal = Calendar.getInstance()
            val curMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

            if (nightOn && lastNightDate != today) {
                val nh = sp.getInt(KEY_NIGHT_H, 23)
                val nm = sp.getInt(KEY_NIGHT_M, 0)
                val targetMin = nh * 60 + nm
                if (curMin in targetMin..(targetMin + 2)) {
                    lastNightDate = today
                    if (JarvisShizukuHelper.hasPermission()) {
                        JarvisShizukuHelper.setDarkMode(true)
                        JarvisShizukuHelper.setDnd(true)
                        JarvisShizukuHelper.setBrightness(15)
                        JarvisShizukuHelper.exec("settings put secure night_display_activated 1")
                    }
                    showToast(ctx, "JARVIS Auto Night Mode activated!")
                }
            }

            if (morningOn && lastMorningDate != today) {
                val mh = sp.getInt(KEY_MORNING_H, 6)
                val mm = sp.getInt(KEY_MORNING_M, 30)
                val targetMin = mh * 60 + mm
                if (curMin in targetMin..(targetMin + 2)) {
                    lastMorningDate = today
                    if (JarvisShizukuHelper.hasPermission()) {
                        JarvisShizukuHelper.setDnd(false)
                        JarvisShizukuHelper.setWifi(true)
                        JarvisShizukuHelper.setBrightness(55)
                        JarvisShizukuHelper.exec("settings put secure night_display_activated 0; settings put global low_power 0")
                    }
                    showToast(ctx, "JARVIS Good Morning Routine activated!")
                }
            }
        }
    }

    private fun showToast(ctx: Context, msg: String) {
        mainHandler.post {
            try { Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show() } catch (_: Throwable) {}
        }
    }

    private fun playAlertTone(ctx: Context) {
        mainHandler.post {
            try {
                val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                RingtoneManager.getRingtone(ctx, uri)?.play()
            } catch (_: Throwable) {}
        }
    }

    // =========================================================================
    // 2. VOICE COMMAND HANDLER
    // =========================================================================
    fun tryHandle(context: Context?, rawQuery: String, onReply: (String) -> Unit): Boolean {
        val q = rawQuery.lowercase(Locale.ROOT).trim()
        if (q.isEmpty()) return false
        if (context != null) ensureWatcherStarted(context)

        // A. ALL AUTO-TRIGGERS STATUS / ON / OFF
        if (hasAny(q, "auto trigger", "auto triggers", "automation status", "trigger status", "saare trigger")) {
            if (context == null) return false
            val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (hasAny(q, "status", "batao", "dikhao", "check", "kya")) {
                val low = if (sp.getBoolean(KEY_LOW_BAT_ON, false)) "ON (${sp.getInt(KEY_LOW_BAT_PCT, 15)}%)" else "OFF"
                val full = if (sp.getBoolean(KEY_FULL_CHG_ON, false)) "ON (${sp.getInt(KEY_FULL_CHG_PCT, 95)}%)" else "OFF"
                val night = if (sp.getBoolean(KEY_NIGHT_ON, false)) "ON (${fmtTime(sp.getInt(KEY_NIGHT_H, 23), sp.getInt(KEY_NIGHT_M, 0))})" else "OFF"
                val morn = if (sp.getBoolean(KEY_MORNING_ON, false)) "ON (${fmtTime(sp.getInt(KEY_MORNING_H, 6), sp.getInt(KEY_MORNING_M, 30))})" else "OFF"
                onReply("Auto-triggers status: Low battery saver $low, Full charge alert $full, Night mode $night, Morning mode $morn.")
                return true
            }
            if (hasAny(q, "sab", "saare", "all")) {
                val disable = OFF_RX.containsMatchIn(q) && !ON_RX.containsMatchIn(q)
                sp.edit()
                    .putBoolean(KEY_LOW_BAT_ON, !disable)
                    .putBoolean(KEY_FULL_CHG_ON, !disable)
                    .putBoolean(KEY_NIGHT_ON, !disable)
                    .putBoolean(KEY_MORNING_ON, !disable)
                    .apply()
                onReply(
                    if (disable) "Saare auto-triggers band kar diye hain."
                    else "Saare auto-triggers ON kar diye hain: 15% low battery saver, 95% full charge alert, raat 11 baje night mode aur subah 6:30 morning mode."
                )
                return true
            }
        }

        // B. LOW BATTERY AUTO-TRIGGER
        if (hasAny(q, "low battery trigger", "low battery auto", "auto battery saver", "auto saver") ||
            (q.contains("battery") && hasAny(q, "percent par", "% par", "hone par", "auto") && hasAny(q, "saver", "trigger", "mode"))
        ) {
            if (context == null) return false
            val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val disable = OFF_RX.containsMatchIn(q) && !ON_RX.containsMatchIn(q)
            if (disable) {
                sp.edit().putBoolean(KEY_LOW_BAT_ON, false).apply()
                onReply("Low battery auto-trigger band kar diya hai.")
            } else {
                val pct = Regex("\\b(\\d{1,2})\\b").find(q)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(5, 50) ?: 15
                lowBatFiredThisCycle = false
                sp.edit().putBoolean(KEY_LOW_BAT_ON, true).putInt(KEY_LOW_BAT_PCT, pct).apply()
                onReply("Low battery auto-trigger ON! Jaise hi battery $pct percent par aayegi, Power Saver, low brightness aur RAM clean apne aap chal jayega.")
            }
            return true
        }

        // C. FULL CHARGE ALERT TRIGGER
        if (hasAny(q, "full charge alert", "battery full alert", "charge alert", "full battery alert", "full charge trigger")) {
            if (context == null) return false
            val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val disable = OFF_RX.containsMatchIn(q) && !ON_RX.containsMatchIn(q)
            if (disable) {
                sp.edit().putBoolean(KEY_FULL_CHG_ON, false).apply()
                onReply("Full charge alert band kar diya hai.")
            } else {
                val pct = Regex("\\b(\\d{2,3})\\b").find(q)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(80, 100) ?: 95
                fullChgFiredThisCycle = false
                sp.edit().putBoolean(KEY_FULL_CHG_ON, true).putInt(KEY_FULL_CHG_PCT, pct).apply()
                onReply("Full charge alert ON! Battery $pct percent hote hi main alert baja dunga.")
            }
            return true
        }

        // D. AUTO NIGHT MODE TRIGGER
        if (hasAny(q, "auto night", "night trigger", "night mode trigger", "auto good night") ||
            (hasAny(q, "baje", "pm") && hasAny(q, "night mode", "good night") && hasAny(q, "auto", "har roz", "daily", "lagao", "set"))
        ) {
            if (context == null) return false
            val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val disable = OFF_RX.containsMatchIn(q) && !ON_RX.containsMatchIn(q)
            if (disable) {
                sp.edit().putBoolean(KEY_NIGHT_ON, false).apply()
                onReply("Auto Night Mode trigger band kar diya hai.")
            } else {
                val (h, m) = extractTime(q, defaultH = 23, defaultM = 0, isNight = true)
                lastNightDate = ""
                sp.edit().putBoolean(KEY_NIGHT_ON, true).putInt(KEY_NIGHT_H, h).putInt(KEY_NIGHT_M, m).apply()
                onReply("Auto Night Mode ON! Har roz ${fmtTime(h, m)} par Dark Mode, Eye Comfort, DND aur low brightness apne aap lag jayenge.")
            }
            return true
        }

        // E. AUTO MORNING MODE TRIGGER
        if (hasAny(q, "auto morning", "morning trigger", "morning mode trigger", "auto good morning") ||
            (hasAny(q, "baje", "am", "subah") && hasAny(q, "morning mode", "good morning") && hasAny(q, "auto", "har roz", "daily", "lagao", "set"))
        ) {
            if (context == null) return false
            val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val disable = OFF_RX.containsMatchIn(q) && !ON_RX.containsMatchIn(q)
            if (disable) {
                sp.edit().putBoolean(KEY_MORNING_ON, false).apply()
                onReply("Auto Morning Mode trigger band kar diya hai.")
            } else {
                val (h, m) = extractTime(q, defaultH = 6, defaultM = 30, isNight = false)
                lastMorningDate = ""
                sp.edit().putBoolean(KEY_MORNING_ON, true).putInt(KEY_MORNING_H, h).putInt(KEY_MORNING_M, m).apply()
                onReply("Auto Morning Mode ON! Har roz ${fmtTime(h, m)} par DND aur Night Light band hokar phone normal active ho jayega.")
            }
            return true
        }

        // F. INSTALLED APP APK BACKUP / EXTRACTOR
        if (hasAny(q, "apk backup list", "backup apk dikhao", "saved apk")) {
            runShizukuBg(onReply) {
                val out = JarvisShizukuHelper.exec("ls -t /sdcard/Download/JARVIS_APK_Backup/*.apk 2>/dev/null | head -n 6")?.trim() ?: ""
                val files = out.lines().map { it.trim().substringAfterLast('/') }.filter { it.isNotEmpty() }
                if (files.isEmpty()) "Abhi koi APK backup saved nahi hai."
                else "Saved APK backups hain: " + files.joinToString(", ")
            }
            return true
        }
        if (hasAny(q, "apk backup", "apk nikalo", "apk extract", "apk save", "apk banao", "app backup")) {
            runShizukuBg(onReply) { extractAppApk(context, q) }
            return true
        }

        // G. SMART HOTSPOT TOGGLE (Best-Effort Shell + Auto-Tap Fallback)
        if (hasAny(q, "hotspot", "hot spot", "tethering")) {
            val disable = OFF_RX.containsMatchIn(q) && !ON_RX.containsMatchIn(q)
            runShizukuBg(onReply) { toggleHotspotSmart(context, !disable) }
            return true
        }

        // H. CUSTOM SCREEN TIMEOUT ("screen timeout 5 minute karo")
        if (hasAny(q, "screen timeout", "display timeout", "sleep timeout")) {
            val num = Regex("\\b(\\d{1,2})\\b").find(q)?.groupValues?.get(1)?.toIntOrNull()
            if (num != null) {
                val isMin = hasAny(q, "min", "minute", "mints")
                val ms = if (isMin) (num.coerceIn(1, 30) * 60_000L) else (num.coerceIn(15, 120) * 1000L)
                val label = if (isMin) "$num minute" else "$num second"
                runShizukuBg(onReply) {
                    JarvisShizukuHelper.exec("settings put system screen_off_timeout $ms")
                    "Screen timeout $label par set kar diya hai."
                }
                return true
            }
        }

        // I. 1-TAP ALL SETTINGS NORMAL RESET
        if (hasAny(q, "sab settings normal", "sab normal karo", "all settings reset", "phone settings normal")) {
            runShizukuBg(onReply) {
                JarvisShizukuHelper.setDnd(false)
                JarvisShizukuHelper.exec(
                    "settings put system font_scale 1.0; " +
                        "wm density reset; wm size reset; " +
                        "settings put secure accessibility_display_daltonizer_enabled 0; " +
                        "settings put secure night_display_activated 0; " +
                        "settings put global low_power 0; " +
                        "settings put global window_animation_scale 1.0; " +
                        "settings put global transition_animation_scale 1.0; " +
                        "settings put global animator_duration_scale 1.0; " +
                        "settings put system screen_off_timeout 60000; " +
                        "dumpsys deviceidle unforce"
                )
                "Display, font, DPI, night light, reading mode, DND, battery saver aur animations sab wapas normal default kar diye hain."
            }
            return true
        }

        return false
    }

    // =========================================================================
    // HELPERS
    // =========================================================================
    private fun extractAppApk(context: Context?, q: String): String {
        val pkg: String
        val cleanName: String
        if (hasAny(q, "jarvis", "khud ka", "apna")) {
            pkg = context?.packageName ?: "com.yogesh.jarvis"
            cleanName = "JARVIS_AI"
        } else {
            val target = q.replace(
                Regex("\\b(hey\\s+jarvis|jarvis|ka|ki|ke|ko|app|apk|backup|nikalo|extract|save|banao|karo|kar\\s+do|please|bhai)\\b"),
                " "
            ).replace(Regex("\\s+"), " ").trim()
            val resolved = resolveInstalledPackage(context, target)
                ?: return "Kaunse app ka APK backup nikalna hai? Naam clear bolo, jaise 'WhatsApp ka APK backup karo'."
            pkg = resolved
            cleanName = target.replace(Regex("[^a-zA-Z0-9]+"), "_").trim('_').ifBlank { pkg.substringAfterLast('.') }
        }

        val pathRaw = JarvisShizukuHelper.exec("pm path $pkg") ?: ""
        val apkPaths = pathRaw.lines()
            .map { it.trim() }
            .filter { it.startsWith("package:") }
            .map { it.removePrefix("package:").trim() }
        val baseApk = apkPaths.firstOrNull { it.endsWith("base.apk") } ?: apkPaths.firstOrNull()
            ?: return "$cleanName ka APK path nahi mil paya."

        val dir = "/sdcard/Download/JARVIS_APK_Backup"
        val dest = "$dir/${cleanName}.apk"
        JarvisShizukuHelper.exec("mkdir -p '$dir' && cp ${shQuote(baseApk)} ${shQuote(dest)}")
        val exists = JarvisShizukuHelper.exec("ls -lh ${shQuote(dest)} 2>/dev/null")?.trim() ?: ""
        if (exists.isEmpty()) return "$cleanName ka APK copy nahi ho paya."

        JarvisShizukuHelper.exec("am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file://$dest")
        return "$cleanName ka APK extract karke Downloads ke JARVIS_APK_Backup folder mein ${cleanName}.apk naam se save kar diya hai."
    }

    private fun toggleHotspotSmart(context: Context?, enable: Boolean): String {
        val action = if (enable) "start-tethering" else "stop-tethering"
        val shellOut = JarvisShizukuHelper.exec("cmd connectivity tethering $action wifi 2>&1") ?: ""
        val failed = shellOut.contains("Error", ignoreCase = true) ||
            shellOut.contains("Unknown", ignoreCase = true) ||
            shellOut.contains("Exception", ignoreCase = true) ||
            shellOut.contains("not found", ignoreCase = true) ||
            shellOut.contains("denied", ignoreCase = true) ||
            shellOut.contains("No shell command", ignoreCase = true)

        if (!failed && shellOut.isNotBlank() && !shellOut.contains("usage:", ignoreCase = true)) {
            return if (enable) "Hotspot ON kar diya hai." else "Hotspot band kar diya hai."
        }

        // Universal OEM Fallback: Open Hotspot Settings screen & tap toggle cleanly
        JarvisShizukuHelper.exec(
            "am start -n com.android.settings/.TetherSettings 2>/dev/null || " +
                "am start -a android.settings.TETHER_SETTINGS 2>/dev/null || " +
                "am start -a android.settings.WIRELESS_SETTINGS"
        )
        try { Thread.sleep(1400) } catch (_: Throwable) {}

        val tappedViaTree = tryTapHotspotSwitch(enable)
        if (!tappedViaTree) {
            val stateWord = if (enable) "turn ON" else "turn OFF"
            JarvisShizukuVision.findAndTapTarget(
                context,
                "Wi-Fi hotspot or Portable hotspot toggle switch to $stateWord"
            )
        }
        return if (enable) "Hotspot ON karne ka switch dabaa diya hai." else "Hotspot band karne ka switch dabaa diya hai."
    }

    private fun tryTapHotspotSwitch(wantEnable: Boolean): Boolean {
        val root = try { JarvisHandsService.instance?.rootInActiveWindow } catch (_: Throwable) { null } ?: return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 160) {
            val n = queue.removeFirst()
            visited++
            val cls = n.className?.toString()?.lowercase(Locale.ROOT) ?: ""
            if (n.isVisibleToUser && n.isCheckable && (cls.contains("switch") || cls.contains("checkbox"))) {
                if (n.isChecked == wantEnable) return true
                if (n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                var p = n.parent
                var hops = 0
                while (p != null && hops < 4) {
                    if (p.isClickable && p.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                    p = p.parent
                    hops++
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return false
    }

    private fun extractTime(q: String, defaultH: Int, defaultM: Int, isNight: Boolean): Pair<Int, Int> {
        val m = Regex("\\b(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm|baje)?\\b").find(q) ?: return defaultH to defaultM
        var h = m.groupValues[1].toIntOrNull() ?: return defaultH to defaultM
        val min = m.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0
        val tag = m.groupValues[3].lowercase(Locale.ROOT)

        when {
            tag == "pm" && h in 1..11 -> h += 12
            tag == "am" && h == 12 -> h = 0
            tag != "am" && isNight && h in 1..11 -> h += 12
        }
        return h.coerceIn(0, 23) to min
    }

    private fun fmtTime(h: Int, m: Int): String = String.format(Locale.US, "%02d:%02d", h, m)

    private fun resolveInstalledPackage(context: Context?, appQuery: String): String? {
        if (context == null || appQuery.length < 2) return null
        val pm = context.packageManager
        APP_ALIASES[appQuery]?.firstOrNull { pm.getLaunchIntentForPackage(it) != null }?.let { return it }

        val target = appQuery.lowercase(Locale.ROOT)
        return try {
            val apps = pm.getInstalledApplications(0)
            var fallback: String? = null
            for (ai in apps) {
                val label = pm.getApplicationLabel(ai)?.toString()?.lowercase(Locale.ROOT)?.trim() ?: continue
                if (label == target) return ai.packageName
                if (fallback == null && (label.contains(target) || target.contains(label))) {
                    fallback = ai.packageName
                }
            }
            fallback
        } catch (_: Throwable) {
            null
        }
    }
}
