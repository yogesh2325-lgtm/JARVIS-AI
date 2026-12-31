package com.yogesh.jarvis.features

import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.provider.Settings
import java.util.Calendar
import java.util.Locale

object JarvisDeviceStatsHelper {

    private fun hasAny(s: String, vararg keys: String): Boolean = keys.any { s.contains(it) }

    fun tryHandle(context: Context, rawQuery: String, onReply: (String) -> Unit): Boolean {
        val q = rawQuery.lowercase(Locale.ROOT).trim()
        if (q.isEmpty()) return false

        // 1. SILENT ALL-PERMISSIONS AUTO-GRANT (Hindi Devanagari + Hinglish)
        if (hasAny(
                q,
                "saari permission", "sari permission", "saari permissions", "sari permissions",
                "sabhi permission", "sab permission", "all permission", "full permission",
                "permission grant", "auto grant", "grant permission",
                "permissions de do", "permission de do", "permission do", "permissions do",
                "permission allow", "permissions allow",
                "सारी परमिशन", "सभी परमिशन", "सब परमिशन", "परमिशन दो", "परमिशन दे दो", "परमिशन अलाउ"
            )
        ) {
            Thread { onReply(grantAllPermissionsViaShizuku(context.applicationContext)) }.start()
            return true
        }

        // 2. MOBILE / BATTERY TEMPERATURE & HEALTH (Works even WITHOUT Shizuku!)
        val isWeatherQuery = hasAny(q, "weather", "mausam", "मौसम", "bahar", "outside", "barish", "rain", "city", "jaipur", "rajasthan")
        val mentionsDevice = hasAny(q, "mobile", "mobail", "phone", "battery", "device", "cpu", "मोबाइल", "फोन", "बैटरी")
        val mentionsTemp = hasAny(q, "temperature", "temp", "taapman", "tapman", "garam", "heat", "heating", "टेंपरेचर", "तापमान", "गरम", "गर्म")
        val directBatteryCheck = hasAny(
            q,
            "battery kitni", "battery status", "battery report", "battery health",
            "phone kitna garam", "mobile kitna garam", "kitna garam hai",
            "बैटरी कितनी", "फोन कितना गरम", "मोबाइल कितना गरम"
        )
        if (!isWeatherQuery && ((mentionsDevice && mentionsTemp) || directBatteryCheck || (mentionsTemp && hasAny(q, "kitna", "check", "batao", "कितना", "बताओ")))) {
            Thread { onReply(getMobileTemperatureReport(context.applicationContext)) }.start()
            return true
        }

        // 3. TODAY'S SCREEN TIME & APP USAGE (Hindi + Hinglish + Auto-Grant GET_USAGE_STATS)
        val directScreenTime = hasAny(
            q,
            "screen time", "screentime", "screen-time", "usage stats", "app usage",
            "phone usage", "mobile usage", "स्क्रीन टाइम"
        )
        val askedDuration = hasAny(
            q,
            "kitne ghante", "kitna ghanta", "kitni der", "kitna time", "kitna chalaya", "kitna use",
            "कितने घंटे", "कितना घंटा", "कितनी देर", "कितना चलाया"
        )
        val askedPhoneUse = hasAny(
            q,
            "phone", "mobile", "mobail", "screen", "chalaya", "chalaye", "use kiya",
            "फोन", "मोबाइल", "चलाया"
        )
        if (directScreenTime || (askedDuration && askedPhoneUse)) {
            Thread { onReply(getTodayScreenTimeReport(context.applicationContext)) }.start()
            return true
        }

        return false
    }

    private fun getMobileTemperatureReport(context: Context): String {
        try {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (intent != null) {
                val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).let { if (it > 0) it else 100 }
                val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
                val pct = if (level >= 0) (level * 100) / scale else -1

                if (tempTenths > 0) {
                    val tempC = tempTenths / 10.0
                    val tempStr = String.format(Locale.US, "%.1f", tempC)
                    val feel = when {
                        tempC >= 43.0 -> "kaafi zyada garam hai, thodi der phone rakh kar thanda hone do"
                        tempC >= 39.0 -> "thoda garam ho raha hai"
                        else -> "bilkul normal hai"
                    }
                    val batPart = if (pct >= 0) {
                        if (isCharging) " Battery $pct percent hai aur abhi charge ho raha hai."
                        else " Battery $pct percent hai."
                    } else ""
                    return "Abhi tumhare mobile ka temperature $tempStr degree Celsius hai, jo $feel.$batPart"
                }
            }
        } catch (_: Throwable) {}

        if (JarvisShizukuHelper.hasPermission()) {
            val shizukuRep = JarvisShizukuHelper.getBatteryReport()
            if (!shizukuRep.isNullOrBlank()) return shizukuRep
        }
        return "Mobile ka temperature sensor abhi read nahi ho paya, ek baar dubara try karo."
    }

    private fun getTodayScreenTimeReport(context: Context): String {
        val pkg = context.packageName
        val hasShizuku = JarvisShizukuHelper.hasPermission()

        // Silently ensure Usage Access permission via Shizuku before querying
        if (hasShizuku) {
            JarvisShizukuHelper.exec("appops set $pkg GET_USAGE_STATS allow")
            try { Thread.sleep(150) } catch (_: Throwable) {}
        }

        // Layer 1: Native Android UsageStatsManager (accurate across all OEMs)
        try {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            if (usm != null) {
                val cal = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                val startMs = cal.timeInMillis
                val endMs = System.currentTimeMillis()
                val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, startMs, endMs)

                if (!stats.isNullOrEmpty()) {
                    val pm = context.packageManager
                    val perPkg = LinkedHashMap<String, Long>()
                    for (u in stats) {
                        val ms = u.totalTimeInForeground
                        if (ms <= 10_000L) continue
                        val p = u.packageName ?: continue
                        if (p == "android" || p == "com.android.systemui" || p.contains("launcher")) continue
                        perPkg[p] = (perPkg[p] ?: 0L) + ms
                    }

                    val totalMs = perPkg.values.sum()
                    if (totalMs >= 60_000L) {
                        val topApps = perPkg.entries
                            .sortedByDescending { it.value }
                            .take(3)
                            .map { (p, ms) ->
                                val label = try {
                                    pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString()
                                } catch (_: Throwable) {
                                    p.substringAfterLast('.')
                                }
                                "$label ${formatDuration(ms)}"
                            }
                        val totalStr = formatDuration(totalMs)
                        val topStr = if (topApps.isNotEmpty()) " Sabse zyada ${topApps.joinToString(", ")} use kiya hai." else ""
                        return "Aaj tumne total $totalStr phone chalaya hai.$topStr"
                    }
                }
            }
        } catch (_: Throwable) {}

        // Layer 2: Fallback via Shizuku dumpsys usagestats
        if (hasShizuku) {
            val dump = JarvisShizukuHelper.exec("dumpsys usagestats --daily 2>/dev/null | grep -E 'package=|totalTimeUsed=|totalTime=' | head -n 60") ?: ""
            if (dump.isNotBlank()) {
                val appTimes = mutableListOf<Pair<String, Long>>()
                val rx = Regex("""package=([a-zA-Z0-9._]+).*?totalTime(?:Used)?="?(\d+):(\d+)(?::(\d+))?""")
                for (line in dump.lines()) {
                    val m = rx.find(line) ?: continue
                    val p = m.groupValues[1]
                    if (p == "android" || p == "com.android.systemui" || p.contains("launcher")) continue
                    val a = m.groupValues[2].toLongOrNull() ?: 0L
                    val b = m.groupValues[3].toLongOrNull() ?: 0L
                    val c = m.groupValues[4].toLongOrNull()
                    val ms = if (c != null) ((a * 3600L) + (b * 60L) + c) * 1000L else ((a * 60L) + b) * 1000L
                    if (ms >= 60_000L) appTimes.add(p.substringAfterLast('.') to ms)
                }
                if (appTimes.isNotEmpty()) {
                    val sorted = appTimes.sortedByDescending { it.second }
                    val total = sorted.sumOf { it.second }
                    val top = sorted.take(3).joinToString(", ") { "${it.first} ${formatDuration(it.second)}" }
                    return "Aaj tumne total ${formatDuration(total)} phone chalaya hai. Top apps: $top."
                }
            }
            return "Aaj ka screen time abhi bahut kam record hua hai, ya Usage Access Settings mein ek baar JARVIS ko ON kar do."
        }

        // Layer 3: Shizuku OFF and Usage Access not granted -> open exact Settings page directly
        try {
            val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Throwable) {}
        return "Screen time padhne ke liye Usage Access band hai aur Shizuku abhi connect nahi hai. Maine Usage Access settings khol di hai — isme JARVIS ko ON kar do, ya Shizuku Start kar do."
    }

    private fun grantAllPermissionsViaShizuku(context: Context): String {
        if (!JarvisShizukuHelper.hasPermission()) {
            try {
                val li = context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                if (li != null) {
                    li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(li)
                }
            } catch (_: Throwable) {}
            return "Shizuku abhi band ya disconnect hai Yogesh! Maine Shizuku app khol diya hai — isme pehle Start dabao aur Authorized apps mein JARVIS AI ko ON karo, phir dubara bolo."
        }

        val pkg = context.packageName
        val perms = listOf(
            "android.permission.RECORD_AUDIO",
            "android.permission.CAMERA",
            "android.permission.READ_CONTACTS",
            "android.permission.WRITE_CONTACTS",
            "android.permission.CALL_PHONE",
            "android.permission.READ_PHONE_STATE",
            "android.permission.READ_CALL_LOG",
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.ACCESS_COARSE_LOCATION",
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.WRITE_EXTERNAL_STORAGE",
            "android.permission.READ_MEDIA_IMAGES",
            "android.permission.READ_MEDIA_VIDEO",
            "android.permission.READ_MEDIA_AUDIO",
            "android.permission.BLUETOOTH_CONNECT",
            "android.permission.SEND_SMS",
            "android.permission.READ_SMS"
        )
        val appOps = listOf(
            "GET_USAGE_STATS",
            "SYSTEM_ALERT_WINDOW",
            "WRITE_SETTINGS",
            "MANAGE_EXTERNAL_STORAGE",
            "RUN_IN_BACKGROUND",
            "RUN_ANY_IN_BACKGROUND",
            "WAKE_LOCK"
        )

        val sb = StringBuilder()
        for (p in perms) sb.append("pm grant $pkg $p 2>/dev/null; ")
        for (op in appOps) sb.append("appops set $pkg $op allow 2>/dev/null; ")
        sb.append("dumpsys deviceidle whitelist +$pkg 2>/dev/null; ")
        sb.append("settings put secure accessibility_enabled 1 2>/dev/null; ")

        JarvisShizukuHelper.exec(sb.toString())

        // Also ensure JARVIS Hands Accessibility service stays registered
        try {
            val curA11y = JarvisShizukuHelper.exec("settings get secure enabled_accessibility_services")?.trim() ?: ""
            val svcName = "$pkg/com.yogesh.jarvis.service.JarvisHandsService"
            if (!curA11y.contains(svcName)) {
                val updated = if (curA11y.isBlank() || curA11y == "null") svcName else "$curA11y:$svcName"
                JarvisShizukuHelper.exec("settings put secure enabled_accessibility_services '$updated'; settings put secure accessibility_enabled 1")
            }
        } catch (_: Throwable) {}

        return "Done Yogesh! Shizuku se JARVIS ko saari runtime permissions, Screen Time Usage Access, Overlay, Battery Whitelist aur Accessibility sab allow kar diya hai."
    }

    private fun formatDuration(ms: Long): String {
        val totalMin = (ms / 60_000L).coerceAtLeast(1L)
        val hrs = totalMin / 60L
        val mins = totalMin % 60L
        return when {
            hrs > 0 && mins > 0 -> "$hrs ghante $mins minute"
            hrs > 0 -> "$hrs ghante"
            else -> "$mins minute"
        }
    }
}
