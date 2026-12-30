package com.yogesh.jarvis.features

import android.content.Context
import java.util.Locale

object JarvisShizukuUltra {
    private const val PREFS = "jarvis_shizuku_ultra_prefs"
    private const val KEY_REMOVED_BLOAT = "removed_bloat_csv"

    private val ON_RX = Regex("\\b(on|chalu|enable|start|laga|lagao|allow|unblock|max|high)\\b")
    private val OFF_RX = Regex("\\b(off|band|disable|stop|hata|hatao|block|rok|low|normal|reset)\\b")

    private val PROTECTED_PKGS = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.phone",
        "com.android.providers.settings",
        "com.android.providers.telephony",
        "com.android.vending",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.yogesh.jarvis",
        "moe.shizuku.privileged.api",
        "com.termux"
    )

    private val APP_ALIASES = mapOf(
        "whatsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
        "watsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
        "instagram" to listOf("com.instagram.android"),
        "insta" to listOf("com.instagram.android"),
        "youtube" to listOf("com.google.android.youtube"),
        "spotify" to listOf("com.spotify.music"),
        "chrome" to listOf("com.android.chrome"),
        "telegram" to listOf("org.telegram.messenger"),
        "snapchat" to listOf("com.snapchat.android"),
        "facebook" to listOf("com.facebook.katana"),
        "gmail" to listOf("com.google.android.gm"),
        "maps" to listOf("com.google.android.apps.maps"),
        "calculator" to listOf("com.google.android.calculator", "com.android.calculator2", "com.miui.calculator"),
        "notes" to listOf("com.google.android.keep", "com.miui.notes", "com.samsung.android.app.notes"),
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

    fun tryHandle(context: Context?, rawQuery: String, onReply: (String) -> Unit): Boolean {
        val q = rawQuery.lowercase(Locale.ROOT).trim()
        if (q.isEmpty()) return false

        // 1. HANDS-FREE CALL PICK-UP & CUT
        if (hasAny(q, "call uthao", "call utha lo", "phone uthao", "phone utha lo", "call receive", "call accept", "call pick")) {
            runShizukuBg(onReply) {
                JarvisShizukuHelper.exec("input keyevent 5; sleep 0.2; input keyevent 79")
                "Call receive kar liya hai."
            }
            return true
        }
        if (hasAny(q, "call kaat", "call kat", "call cut", "phone kaat", "phone kat", "call reject", "call disconnect", "call end")) {
            runShizukuBg(onReply) {
                JarvisShizukuHelper.exec("input keyevent 6")
                "Call kaat diya hai."
            }
            return true
        }

        // 2. EXACT SCREEN-TIME REPORT (dumpsys usagestats)
        if (hasAny(q, "screen time", "screentime", "kitni der chalaya", "kitna chalaya", "usage stats", "app usage")) {
            runShizukuBg(onReply) { buildScreenTimeReport(context, q) }
            return true
        }

        // 3. DEEP CACHE CLEANER (pm trim-caches + kill-all)
        if (hasAny(q, "cache saaf", "cache clean", "trim cache", "junk clean", "junk saaf", "deep clean")) {
            runShizukuBg(onReply) {
                val before = getFreeStorageStr()
                JarvisShizukuHelper.exec("pm trim-caches 999999999999; am kill-all")
                try { Thread.sleep(900) } catch (_: Throwable) {}
                val after = getFreeStorageStr()
                if (before.isNotEmpty() && after.isNotEmpty()) {
                    "Saare apps ka junk cache saaf kar diya hai. Free storage ab $after hai (pehle $before tha)."
                } else {
                    "Saare apps ka junk cache aur background RAM saaf kar diya hai."
                }
            }
            return true
        }

        // 4. REFRESH RATE SWITCH (60Hz / 90Hz / 120Hz)
        if (hasAny(q, "refresh rate", "60 hz", "60hz", "90 hz", "90hz", "120 hz", "120hz")) {
            val hz = when {
                hasAny(q, "120", "max", "high", "fast") -> 120
                hasAny(q, "90") -> 90
                else -> 60
            }
            runShizukuBg(onReply) {
                val minHz = if (hz == 60) 60 else hz
                JarvisShizukuHelper.exec(
                    "settings put system peak_refresh_rate $hz.0; " +
                        "settings put system min_refresh_rate $minHz.0; " +
                        "settings put system user_refresh_rate $hz"
                )
                "Display refresh rate ${hz}Hz par set kar diya hai."
            }
            return true
        }

        // 5. NIGHT LIGHT / EYE COMFORT FILTER
        if (hasAny(q, "night light", "eye comfort", "blue light", "eye care", "yellow screen")) {
            val disable = OFF_RX.containsMatchIn(q) && !ON_RX.containsMatchIn(q)
            runShizukuBg(onReply) {
                val v = if (disable) "0" else "1"
                JarvisShizukuHelper.exec("settings put secure night_display_activated $v")
                if (disable) "Night light eye comfort band kar diya hai."
                else "Night light eye comfort on kar diya hai, raat mein padhai ke liye aankhon ko aaram milega."
            }
            return true
        }

        // 6. DPI / DISPLAY SIZE & MUMMY BIG FONT MODE
        if (hasAny(q, "display reset", "dpi reset", "font normal", "font reset", "text normal", "tablet mode off", "tablet mode band", "mummy font off", "mummy font band")) {
            runShizukuBg(onReply) {
                JarvisShizukuHelper.exec("settings put system font_scale 1.0; wm density reset; wm size reset")
                "Display size aur font wapas normal default par reset kar diye hain."
            }
            return true
        }
        if (hasAny(q, "font bada", "bada font", "bada text", "text bada", "mummy font", "big font")) {
            runShizukuBg(onReply) {
                JarvisShizukuHelper.exec("settings put system font_scale 1.3")
                "Font size bada kar diya hai, ab sab clear dikhega. Normal karne ke liye bolo 'font normal karo'."
            }
            return true
        }
        if (hasAny(q, "tablet mode", "font chhota", "chhota display", "dpi kam", "dpi badhao", "dpi ")) {
            runShizukuBg(onReply) { adjustDisplayDpi(q) }
            return true
        }

        // 7. INSTANT DEEP-DOZE BATTERY MODE
        if (hasAny(q, "deep doze", "deep sleep", "force idle", "doze mode")) {
            val disable = OFF_RX.containsMatchIn(q) && !ON_RX.containsMatchIn(q)
            runShizukuBg(onReply) {
                if (disable) {
                    JarvisShizukuHelper.exec("dumpsys deviceidle unforce")
                    "Deep Doze mode hata diya hai, phone normal active mode mein hai."
                } else {
                    JarvisShizukuHelper.exec("dumpsys deviceidle force-idle")
                    "Instant Deep-Doze mode on kar diya hai. Ab raat bhar battery drain bilkul kam hoga."
                }
            }
            return true
        }

        // 8. TRUE BACKGROUND KILLER (AppOps + Standby Bucket)
        if (hasAny(q, "background band", "background restrict", "background rok", "background kill", "background chalu", "background allow", "background normal")) {
            val allow = hasAny(q, "chalu", "allow", "normal", "on", "unblock")
            runShizukuBg(onReply) { controlAppBackground(context, q, allow) }
            return true
        }

        // 9. PRIVACY SPY BLOCKER (Block/Allow App Camera, Mic, Location, Clipboard)
        if (hasAny(
                q,
                "camera block", "mic block", "microphone block", "location block", "clipboard block",
                "camera allow", "mic allow", "microphone allow", "location allow", "clipboard allow",
                "camera unblock", "mic unblock", "location unblock", "clipboard unblock", "privacy block"
            )
        ) {
            val allow = hasAny(q, "allow", "unblock", "chalu")
            runShizukuBg(onReply) { controlAppPrivacyOp(context, q, allow) }
            return true
        }

        // 10. SILENT PERMISSION AUTO-GRANT FOR JARVIS
        if (hasAny(q, "saari permission", "sari permission", "all permission", "permission grant", "auto grant", "permissions de do", "permission de do", "permission do", "permissions do", "permission allow")) {
            runShizukuBg(onReply) { grantJarvisSilentPermissions(context) }
            return true
        }

        // 11. FREEFORM FLOATING WINDOW
        if (hasAny(q, "floating window", "freeform", "popup window", "pop up window", "mini window")) {
            runShizukuBg(onReply) { launchInFloatingWindow(context, q) }
            return true
        }

        // 12. SILENT APK INSTALL (Latest APK in Downloads)
        if (hasAny(q, "latest apk install", "apk install karo", "silent install", "auto install apk")) {
            runShizukuBg(onReply) { installLatestDownloadApk() }
            return true
        }

        // 13. SAFE BLOATWARE REMOVE & RESTORE
        if (hasAny(q, "removed apps wapas", "uninstalled apps wapas", "bloatware wapas", "app restore karo", "apps restore karo")) {
            runShizukuBg(onReply) { restoreRemovedBloatware(context, q) }
            return true
        }
        if (hasAny(q, "bloatware", "system uninstall", "uninstall karo")) {
            runShizukuBg(onReply) { removeBloatwareSafely(context, q) }
            return true
        }

        // 14. ANDROID/DATA FOLDER INSPECTOR
        if (hasAny(q, "android data", "android/data", "obb folder")) {
            runShizukuBg(onReply) {
                val path = if (q.contains("obb")) "/sdcard/Android/obb" else "/sdcard/Android/data"
                val out = JarvisShizukuHelper.exec("ls -1 '$path' 2>/dev/null | head -n 12")?.trim() ?: ""
                val dirs = out.lines().map { it.trim() }.filter { it.isNotEmpty() }
                if (dirs.isEmpty()) "$path folder khaali hai ya accessible nahi hai."
                else "$path mein ${dirs.size} folders mile: " + dirs.take(6).joinToString(", ")
            }
            return true
        }

        // 15. LIVE CRASH AUTO-DEBUGGER (logcat)
        if (hasAny(q, "crash report", "crash log", "error log", "kyun crash", "logcat")) {
            runShizukuBg(onReply) { readCrashReport() }
            return true
        }

        return false
    }

    private fun getFreeStorageStr(): String {
        val df = JarvisShizukuHelper.exec("df -h /data | tail -n 1")?.trim() ?: return ""
        val parts = df.split(Regex("\\s+"))
        return if (parts.size >= 4) parts[3] else ""
    }

    private fun buildScreenTimeReport(context: Context?, q: String): String {
        val raw = JarvisShizukuHelper.exec("dumpsys usagestats") ?: ""
        if (raw.isBlank()) return "Screen time data nahi mil paya."

        // Focus on the first (daily) usage bucket
        val daily = raw.substringAfter("In-memory daily stats", raw)
            .substringBefore("In-memory weekly stats")

        val pkgTotals = mutableMapOf<String, Long>()
        val lineRx = Regex("package=([a-zA-Z0-9._]+).*?(?:totalTimeUsed|totalTime|timeUsed)=\"?([0-9:hms\\s]+)\"?")
        for (line in daily.lineSequence()) {
            val m = lineRx.find(line) ?: continue
            val pkg = m.groupValues[1]
            if (pkg in PROTECTED_PKGS || pkg.contains("launcher") || pkg.contains("inputmethod")) continue
            val ms = parseUsageDurationMs(m.groupValues[2].trim())
            if (ms >= 60_000L) {
                val prev = pkgTotals[pkg] ?: 0L
                if (ms > prev) pkgTotals[pkg] = ms
            }
        }

        if (pkgTotals.isEmpty()) {
            return "Aaj ka detailed screen time data abhi available nahi hai."
        }

        // Check if user asked for a specific app (e.g. "Instagram kitna chalaya")
        for ((alias, pkgs) in APP_ALIASES) {
            if (q.contains(alias)) {
                val ms = pkgs.mapNotNull { pkgTotals[it] }.maxOrNull() ?: 0L
                return if (ms > 0) "Aaj tumne $alias lagbhag ${formatDuration(ms)} chalaya hai."
                else "Aaj $alias ka 1 minute se kam usage record hua hai."
            }
        }

        val top = pkgTotals.entries.sortedByDescending { it.value }.take(4)
        val totalMs = pkgTotals.values.sum()
        val parts = top.map { (pkg, ms) -> "${friendlyName(context, pkg)} ${formatDuration(ms)}" }
        return "Aaj ka total screen time lagbhag ${formatDuration(totalMs)} hai. Top apps: ${parts.joinToString(", ")}."
    }

    private fun parseUsageDurationMs(raw: String): Long {
        Regex("^(\\d+):(\\d{2}):(\\d{2})$").find(raw)?.let { m ->
            val h = m.groupValues[1].toLongOrNull() ?: 0L
            val min = m.groupValues[2].toLongOrNull() ?: 0L
            val s = m.groupValues[3].toLongOrNull() ?: 0L
            return (h * 3600L + min * 60L + s) * 1000L
        }
        Regex("^(\\d+):(\\d{2})$").find(raw)?.let { m ->
            val min = m.groupValues[1].toLongOrNull() ?: 0L
            val s = m.groupValues[2].toLongOrNull() ?: 0L
            return (min * 60L + s) * 1000L
        }
        if (raw.contains("h") || raw.contains("m") || raw.contains("s")) {
            val h = Regex("(\\d+)h").find(raw)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val min = Regex("(\\d+)m").find(raw)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val s = Regex("(\\d+)s").find(raw)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            return (h * 3600L + min * 60L + s) * 1000L
        }
        return raw.toLongOrNull() ?: 0L
    }

    private fun formatDuration(ms: Long): String {
        val totalMin = (ms / 60_000L).coerceAtLeast(1L)
        val h = totalMin / 60L
        val m = totalMin % 60L
        return when {
            h > 0 && m > 0 -> "$h ghante $m minute"
            h > 0 -> "$h ghante"
            else -> "$m minute"
        }
    }

    private fun adjustDisplayDpi(q: String): String {
        val curRaw = JarvisShizukuHelper.exec("wm density") ?: ""
        val phys = Regex("Physical density:\\s*(\\d+)").find(curRaw)?.groupValues?.get(1)?.toIntOrNull() ?: 420
        val explicit = Regex("\\bdpi\\s+(\\d{3})\\b").find(q)?.groupValues?.get(1)?.toIntOrNull()
        val target = when {
            explicit != null -> explicit.coerceIn(280, 560)
            hasAny(q, "tablet", "chhota", "kam") -> (phys - 60).coerceIn(280, 560)
            else -> (phys + 50).coerceIn(280, 560)
        }
        JarvisShizukuHelper.exec("wm density $target")
        return "Display DPI $target set kar diya hai (default $phys hai). Wapas normal karne ke liye bolo 'display reset karo'."
    }

    private fun controlAppBackground(context: Context?, q: String, allow: Boolean): String {
        val appQuery = extractTargetName(q)
        val pkg = resolveInstalledPackage(context, appQuery)
            ?: return "Kaunse app ka background control karna hai? Naam clear bolo, jaise 'Instagram ka background band karo'."
        if (pkg in PROTECTED_PKGS) return "$appQuery ek zaroori system app hai, iska background restrict nahi kar sakte."

        val mode = if (allow) "allow" else "ignore"
        val bucket = if (allow) "active" else "restricted"
        JarvisShizukuHelper.exec(
            "cmd appops set $pkg RUN_IN_BACKGROUND $mode; " +
                "cmd appops set $pkg RUN_ANY_IN_BACKGROUND $mode; " +
                "am set-standby-bucket $pkg $bucket"
        )
        return if (allow) "$appQuery ka background normal allow kar diya hai."
        else "$appQuery ka background permanently restrict kar diya hai, ab ye battery aur data nahi khayega."
    }

    private fun controlAppPrivacyOp(context: Context?, q: String, allow: Boolean): String {
        val appQuery = extractTargetName(q)
        val pkg = resolveInstalledPackage(context, appQuery)
            ?: return "Kaunse app ki privacy permission control karni hai? Jaise 'Instagram ka camera block karo'."
        if (pkg in PROTECTED_PKGS) return "$appQuery system app par privacy block nahi laga sakte."

        val ops = mutableListOf<Pair<String, String>>()
        if (q.contains("camera")) ops.add("CAMERA" to "Camera")
        if (q.contains("mic")) ops.add("RECORD_AUDIO" to "Microphone")
        if (q.contains("location") || q.contains("gps")) {
            ops.add("FINE_LOCATION" to "Location")
            ops.add("COARSE_LOCATION" to "Location")
        }
        if (q.contains("clipboard")) ops.add("READ_CLIPBOARD" to "Clipboard")
        if (ops.isEmpty()) {
            ops.add("CAMERA" to "Camera")
            ops.add("RECORD_AUDIO" to "Microphone")
            ops.add("FINE_LOCATION" to "Location")
        }

        val mode = if (allow) "allow" else "ignore"
        val cmd = ops.joinToString("; ") { (op, _) -> "cmd appops set $pkg $op $mode" }
        JarvisShizukuHelper.exec(cmd)
        val names = ops.map { it.second }.distinct().joinToString(", ")
        return if (allow) "$appQuery ke liye $names access wapas allow kar diya hai."
        else "$appQuery ka $names access chup-chaap block kar diya hai."
    }

    private fun grantJarvisSilentPermissions(context: Context?): String {
        val pkg = context?.packageName ?: "com.yogesh.jarvis"
        val perms = listOf(
            "android.permission.WRITE_SECURE_SETTINGS",
            "android.permission.DUMP",
            "android.permission.READ_LOGS",
            "android.permission.PACKAGE_USAGE_STATS",
            "android.permission.RECORD_AUDIO",
            "android.permission.READ_CONTACTS",
            "android.permission.CALL_PHONE",
            "android.permission.POST_NOTIFICATIONS"
        )
        val grants = perms.joinToString("; ") { "pm grant $pkg $it 2>/dev/null || true" }
        JarvisShizukuHelper.exec(
            "$grants; cmd appops set $pkg SYSTEM_ALERT_WINDOW allow; cmd appops set $pkg GET_USAGE_STATS allow; dumpsys deviceidle whitelist +$pkg"
        )
        return "JARVIS ko saari system permissions aur battery whitelist background mein grant kar di hain."
    }

    private fun launchInFloatingWindow(context: Context?, q: String): String {
        val appQuery = extractTargetName(q)
        val pkg = resolveInstalledPackage(context, appQuery)
            ?: return "Kaunsa app floating window mein kholna hai? Naam bolo, jaise 'YouTube ko floating window mein kholo'."

        JarvisShizukuHelper.exec(
            "settings put global enable_freeform_support 1; settings put global force_resizable_activities 1"
        )
        val comp = try {
            context?.packageManager?.getLaunchIntentForPackage(pkg)?.component?.flattenToShortString()
        } catch (_: Throwable) {
            null
        }
        if (comp != null) {
            JarvisShizukuHelper.exec("am start --windowingMode 5 -n $comp")
        } else {
            JarvisShizukuHelper.exec("monkey -p $pkg -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1")
        }
        return "$appQuery ko floating window mode mein launch kar diya hai."
    }

    private fun installLatestDownloadApk(): String {
        val latest = JarvisShizukuHelper.exec(
            "ls -t /sdcard/Download/*.apk 2>/dev/null | head -n 1"
        )?.trim() ?: ""
        if (latest.isEmpty()) return "Downloads folder mein koi APK file nahi mili."
        val name = latest.substringAfterLast('/')
        val res = JarvisShizukuHelper.exec("pm install -r -d ${shQuote(latest)}") ?: ""
        return if (res.contains("Success", ignoreCase = true)) {
            "$name silently install ho gaya hai!"
        } else {
            "$name install nahi ho paya: ${res.lines().lastOrNull()?.take(80) ?: "unknown error"}"
        }
    }

    private fun removeBloatwareSafely(context: Context?, q: String): String {
        val appQuery = extractTargetName(q)
        val pkg = resolveInstalledPackage(context, appQuery)
            ?: return "Kaunsa app hatana hai uska exact naam bolo, jaise 'Facebook bloatware hatao'."
        if (pkg in PROTECTED_PKGS || pkg.contains("launcher") || pkg.contains("inputmethod") || pkg.contains("keyboard")) {
            return "Safety guard: $appQuery critical system app hai, isko remove nahi kar sakte."
        }
        val res = JarvisShizukuHelper.exec("pm uninstall -k --user 0 $pkg") ?: ""
        if (res.contains("Success", ignoreCase = true)) {
            if (context != null) {
                val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val set = (sp.getString(KEY_REMOVED_BLOAT, "") ?: "")
                    .split(",").filter { it.isNotBlank() }.toMutableSet()
                set.add(pkg)
                sp.edit().putString(KEY_REMOVED_BLOAT, set.joinToString(",")).apply()
            }
            return "$appQuery safely remove kar diya hai. Kabhi wapas chahiye ho toh bolo 'removed apps wapas lao'."
        }
        return "$appQuery remove nahi ho paya."
    }

    private fun restoreRemovedBloatware(context: Context?, q: String): String {
        val saved = if (context != null) {
            (context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_REMOVED_BLOAT, "") ?: "")
                .split(",").filter { it.isNotBlank() }.toMutableSet()
        } else mutableSetOf()

        if (saved.isEmpty()) return "JARVIS ke through koi removed bloatware record mein nahi hai."
        var restored = 0
        for (pkg in saved.toList()) {
            val out = JarvisShizukuHelper.exec("cmd package install-existing $pkg") ?: ""
            if (out.contains("installed", ignoreCase = true)) {
                saved.remove(pkg)
                restored++
            }
        }
        if (context != null) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_REMOVED_BLOAT, saved.joinToString(",")).apply()
        }
        return if (restored > 0) "$restored removed apps wapas restore kar diye hain."
        else "Apps restore nahi ho paye."
    }

    private fun readCrashReport(): String {
        val log = JarvisShizukuHelper.exec("logcat -d -t 90 *:E") ?: ""
        if (log.isBlank()) return "Koi recent crash error log nahi mila."
        val lines = log.lines()
        val important = lines.filter {
            it.contains("FATAL EXCEPTION", ignoreCase = true) ||
                it.contains("AndroidRuntime", ignoreCase = true) ||
                it.contains("com.yogesh.jarvis", ignoreCase = true) ||
                it.contains("Exception:", ignoreCase = true)
        }.takeLast(4)
        if (important.isEmpty()) return "Abhi koi major crash ya JARVIS error log mein nahi dikh raha."
        val summary = important.joinToString(" | ") { it.substringAfter("E ").trim().take(90) }
        return "Latest crash log mila hai: $summary"
    }

    private fun extractTargetName(q: String): String {
        var s = q
        val patterns = listOf(
            "\\b(hey\\s+jarvis|jarvis|please|plz|bhai|app|apps|ko|ka|ki|ke|mein|me|se)\\b",
            "\\b(floating\\s+window|freeform|popup\\s+window|pop\\s+up\\s+window|mini\\s+window|kholo|khol\\s+do|open|launch)\\b",
            "\\b(background|restrict|band\\s+karo|band|chalu\\s+karo|chalu|allow|normal|kill|rok|block\\s+karo|block|unblock)\\b",
            "\\b(camera|mic|microphone|location|gps|clipboard|privacy|bloatware|system|uninstall\\s+karo|uninstall|hatao|restore\\s+karo|restore)\\b"
        )
        for (p in patterns) s = s.replace(Regex(p), " ")
        return s.replace(Regex("\\s+"), " ").trim()
    }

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

    private fun friendlyName(context: Context?, pkg: String): String {
        if (context != null) {
            try {
                val ai = context.packageManager.getApplicationInfo(pkg, 0)
                val label = context.packageManager.getApplicationLabel(ai)?.toString()?.trim()
                if (!label.isNullOrEmpty()) return label
            } catch (_: Throwable) {}
        }
        return pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
    }
}
