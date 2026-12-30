package com.yogesh.jarvis.features

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.provider.AlarmClock
import android.provider.ContactsContract
import java.net.URLEncoder
import java.util.Locale

object JarvisPowerSuite {
    private val ON_REGEX = Regex("\\b(on|chalu|enable|start|laga|lagao)\\b")
    private val OFF_REGEX = Regex("\\b(off|band|disable|stop|hata|hatao)\\b")

    private fun hasAny(s: String, vararg keys: String): Boolean = keys.any { s.contains(it) }
    private fun shQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    private fun runBg(onReply: (String) -> Unit, block: () -> String) {
        Thread {
            val msg = try { block() } catch (_: Throwable) { "Command chalane mein dikkat aayi." }
            onReply(msg)
        }.start()
    }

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

        // 1. 1-COMMAND SMART ROUTINES
        if (hasAny(q, "good night mode", "sleep mode", "sone ja raha", "sone ka mode", "night routine")) {
            runShizukuBg(onReply) {
                JarvisShizukuHelper.setDnd(true)
                JarvisShizukuHelper.setDarkMode(true)
                JarvisShizukuHelper.setBrightness(5)
                JarvisShizukuHelper.setAutoRotate(false)
                setMediaVolume(context, 0)
                "Good night! DND on, dark mode on, brightness 5 percent aur media mute kar diya hai."
            }
            return true
        }

        if (hasAny(q, "good morning mode", "morning mode", "subah ka mode", "morning routine")) {
            runShizukuBg(onReply) {
                JarvisShizukuHelper.setDnd(false)
                JarvisShizukuHelper.setBrightness(65)
                JarvisShizukuHelper.setWifi(true)
                setMediaVolume(context, 55)
                val bat = JarvisShizukuHelper.getBatteryReport() ?: ""
                "Good morning! DND hata diya, brightness 65 percent aur Wi-Fi on kar diya hai. $bat".trim()
            }
            return true
        }

        if (hasAny(q, "study mode", "padhai mode", "padhne baith", "focus mode")) {
            val enable = !(OFF_REGEX.containsMatchIn(q) && !ON_REGEX.containsMatchIn(q))
            runShizukuBg(onReply) {
                if (enable) {
                    JarvisShizukuHelper.setDnd(true)
                    JarvisShizukuHelper.setBrightness(60)
                    JarvisShizukuHelper.setAutoRotate(false)
                    val distractors = listOf(
                        "com.instagram.android",
                        "com.snapchat.android",
                        "com.facebook.katana",
                        "com.pubg.imobile",
                        "com.dts.freefiremax"
                    )
                    distractors.forEach { JarvisShizukuHelper.forceStopApp(it) }
                    "Study mode on! DND laga diya, brightness 60 percent kar di aur distraction apps band kar diye. Ab dhyaan se padho!"
                } else {
                    JarvisShizukuHelper.setDnd(false)
                    "Study mode band kar diya, DND off ho gaya hai."
                }
            }
            return true
        }

        if (hasAny(q, "gaming mode", "game mode", "performance mode")) {
            runShizukuBg(onReply) {
                JarvisShizukuHelper.exec("settings put global low_power 0")
                JarvisShizukuHelper.clearBackgroundRam()
                JarvisShizukuHelper.setDnd(true)
                JarvisShizukuHelper.setBrightness(85)
                "Gaming mode on! RAM clean kar di, battery saver off, DND on aur brightness 85 percent set hai."
            }
            return true
        }

        // 2. BATTERY SAVER / POWER SAVER
        if (hasAny(q, "battery saver", "power saver", "power saving")) {
            val enable = !(OFF_REGEX.containsMatchIn(q) && !ON_REGEX.containsMatchIn(q))
            runShizukuBg(onReply) {
                if (enable) {
                    JarvisShizukuHelper.exec("settings put global low_power 1")
                    JarvisShizukuHelper.setBrightness(15)
                    JarvisShizukuHelper.setBluetooth(false)
                    JarvisShizukuHelper.setAutoRotate(false)
                    JarvisShizukuHelper.clearBackgroundRam()
                    "Battery saver on! Brightness 15 percent, Bluetooth off aur background RAM clean kar di."
                } else {
                    JarvisShizukuHelper.exec("settings put global low_power 0")
                    "Battery saver band kar diya hai."
                }
            }
            return true
        }

        // 3. DIRECT TIMER (Silent SKIP_UI)
        if (hasAny(q, "timer")) {
            val secs = parseTimerSeconds(q)
            if (secs != null && secs > 0) {
                runBg(onReply) { setDirectTimer(context, secs) }
                return true
            }
        }

        // 4. DIRECT ALARM (Silent SKIP_UI, understands subah/shaam/saade/sava/paune)
        if (hasAny(q, "alarm", "alaarm", "elarm")) {
            val parsed = parseAlarmTime(q)
            if (parsed != null) {
                val (hour, minute) = parsed
                runBg(onReply) { setDirectAlarm(context, hour, minute) }
                return true
            }
        }

        // 5. LOCATION / GPS TOGGLE
        if (hasAny(q, "location", "gps") && (ON_REGEX.containsMatchIn(q) || OFF_REGEX.containsMatchIn(q))) {
            val enable = ON_REGEX.containsMatchIn(q) && !OFF_REGEX.containsMatchIn(q)
            runShizukuBg(onReply) {
                val flag = if (enable) "true" else "false"
                val mode = if (enable) "3" else "0"
                JarvisShizukuHelper.exec("cmd location set-location-enabled $flag || settings put secure location_mode $mode")
                if (enable) "Location GPS on kar diya hai." else "Location GPS band kar diya hai."
            }
            return true
        }

        // 6. AIRPLANE / FLIGHT MODE
        if (hasAny(q, "airplane mode", "aeroplane mode", "flight mode")) {
            val enable = !(OFF_REGEX.containsMatchIn(q) && !ON_REGEX.containsMatchIn(q))
            runShizukuBg(onReply) {
                val arg = if (enable) "enable" else "disable"
                JarvisShizukuHelper.exec("cmd connectivity airplane-mode $arg")
                if (enable) "Airplane mode on kar diya hai." else "Airplane mode band kar diya hai."
            }
            return true
        }

        // 7. RINGER MODE (SILENT / VIBRATE / RING)
        if (hasAny(q, "phone silent", "silent mode", "silent par", "silent karo", "vibrate mode", "vibrate par", "vibrate karo", "ring mode", "ringing mode", "normal mode", "silent hatao")) {
            val mode = when {
                hasAny(q, "vibrate") -> AudioManager.RINGER_MODE_VIBRATE
                hasAny(q, "ring", "normal", "silent hatao", "silent off", "silent band") -> AudioManager.RINGER_MODE_NORMAL
                else -> AudioManager.RINGER_MODE_SILENT
            }
            runBg(onReply) { setRingerMode(context, mode) }
            return true
        }

        // 8. QUICK REELS / SHORTS / SCREEN SWIPE
        if (hasAny(q, "next reel", "agla reel", "next short", "agla short", "neeche scroll", "niche scroll", "scroll down")) {
            runShizukuBg(onReply) {
                JarvisShizukuHelper.scrollDown()
                "Done."
            }
            return true
        }
        if (hasAny(q, "previous reel", "pichla reel", "previous short", "pichla short", "upar scroll", "scroll up")) {
            runShizukuBg(onReply) {
                JarvisShizukuHelper.scrollUp()
                "Done."
            }
            return true
        }

        // 9. DIRECT WHATSAPP MESSAGE SEND (Contact Lookup + Direct Chat + Vision Send)
        if (hasAny(q, "whatsapp", "watsapp", "whatsap") && hasAny(q, "bhejo", "bhej do", "send", "message", "msg")) {
            val waParsed = parseWhatsAppCommand(rawQuery)
            if (waParsed != null) {
                val (recipient, messageText) = waParsed
                val contact = findContactNumber(context, recipient)
                if (contact != null) {
                    val (matchedName, rawNum) = contact
                    runShizukuBg(onReply) {
                        sendDirectWhatsApp(context, matchedName, rawNum, messageText)
                    }
                    return true
                }
            }
        }

        // 10. DIRECT SHIZUKU CALL (Contact or Phone Number)
        if (hasAny(q, "call karo", "call kar do", "call lagao", "call laga do", "call milao", "phone lagao", "phone milao", "dial ") ||
            q.startsWith("call ") || q.contains("jarvis call ")
        ) {
            val target = extractCallTarget(rawQuery)
            if (target.length >= 2 && !hasAny(target.lowercase(Locale.ROOT), "video", "whatsapp")) {
                val digitsOnly = target.replace(Regex("[^0-9+]"), "")
                val isDirectNum = digitsOnly.replace("+", "").length >= 10
                if (isDirectNum) {
                    runShizukuBg(onReply) { placeDirectCall(digitsOnly, digitsOnly) }
                    return true
                } else {
                    val contact = findContactNumber(context, target)
                    if (contact != null) {
                        val (matchedName, rawNum) = contact
                        runShizukuBg(onReply) { placeDirectCall(matchedName, rawNum) }
                        return true
                    }
                }
            }
        }

        return false
    }

    private fun setMediaVolume(context: Context?, percent: Int) {
        if (context == null) return
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val target = ((percent.coerceIn(0, 100) * max) / 100.0).toInt().coerceIn(0, max)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        } catch (_: Throwable) {}
    }

    private fun setRingerMode(context: Context?, mode: Int): String {
        val label = when (mode) {
            AudioManager.RINGER_MODE_SILENT -> "Phone silent mode par kar diya hai."
            AudioManager.RINGER_MODE_VIBRATE -> "Phone vibrate mode par kar diya hai."
            else -> "Phone normal ring mode par kar diya hai."
        }
        var ok = false
        if (context != null) {
            try {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.ringerMode = mode
                ok = true
            } catch (_: Throwable) {}
        }
        if (!ok && JarvisShizukuHelper.hasPermission()) {
            val shMode = when (mode) {
                AudioManager.RINGER_MODE_SILENT -> "0"
                AudioManager.RINGER_MODE_VIBRATE -> "1"
                else -> "2"
            }
            ok = JarvisShizukuHelper.exec("settings put global mode_ringer $shMode") != null
        }
        return if (ok) label else "Ringer mode change nahi ho paya."
    }

    private fun parseTimerSeconds(q: String): Int? {
        var total = 0
        Regex("(\\d+)\\s*(?:ghanta|ghante|hour|hours|hr|hrs)").findAll(q).forEach {
            total += (it.groupValues[1].toIntOrNull() ?: 0) * 3600
        }
        Regex("(\\d+)\\s*(?:minute|minutes|min|mint|minat)").findAll(q).forEach {
            total += (it.groupValues[1].toIntOrNull() ?: 0) * 60
        }
        Regex("(\\d+)\\s*(?:second|seconds|sec|sekand)").findAll(q).forEach {
            total += (it.groupValues[1].toIntOrNull() ?: 0)
        }
        if (total == 0) {
            val bare = Regex("\\b(\\d+)\\b").find(q)?.groupValues?.get(1)?.toIntOrNull()
            if (bare != null) total = bare * 60
        }
        return if (total > 0) total else null
    }

    private fun setDirectTimer(context: Context?, seconds: Int): String {
        val mins = seconds / 60
        val rem = seconds % 60
        val pretty = when {
            mins > 0 && rem > 0 -> "$mins minute $rem second"
            mins > 0 -> "$mins minute"
            else -> "$seconds second"
        }

        if (JarvisShizukuHelper.hasPermission()) {
            val cmd = "am start -a android.intent.action.SET_TIMER " +
                "--ei android.intent.extra.alarm.LENGTH $seconds " +
                "--ez android.intent.extra.alarm.SKIP_UI true " +
                "--es android.intent.extra.alarm.MESSAGE 'JARVIS Timer'"
            if (JarvisShizukuHelper.exec(cmd) != null) {
                return "$pretty ka timer start kar diya hai."
            }
        }
        if (context != null) {
            try {
                val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                    putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    putExtra(AlarmClock.EXTRA_MESSAGE, "JARVIS Timer")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                return "$pretty ka timer laga diya hai."
            } catch (_: Throwable) {}
        }
        return "Timer set nahi ho paya."
    }

    private fun parseAlarmTime(q: String): Pair<Int, Int>? {
        var hour = -1
        var minute = 0

        val hmMatch = Regex("\\b(\\d{1,2})\\s*[:.]\\s*(\\d{2})\\b").find(q)
        if (hmMatch != null) {
            hour = hmMatch.groupValues[1].toIntOrNull() ?: -1
            minute = hmMatch.groupValues[2].toIntOrNull() ?: 0
        } else {
            val hMatch = Regex("\\b(\\d{1,2})\\b").find(q)
            if (hMatch != null) {
                hour = hMatch.groupValues[1].toIntOrNull() ?: -1
                minute = when {
                    hasAny(q, "saade", "sade", "sadhe") -> 30
                    hasAny(q, "sava", "sawa") -> 15
                    hasAny(q, "paune", "pone") -> {
                        hour = if (hour > 1) hour - 1 else 12
                        45
                    }
                    else -> 0
                }
            }
        }

        if (hour !in 0..23 || minute !in 0..59) return null

        val isPm = hasAny(q, "pm", "p.m", "shaam", "sham", "evening", "raat", "rat", "night", "dopahar", "afternoon")
        val isAm = hasAny(q, "am", "a.m", "subah", "subha", "savere", "morning")

        if (isPm && hour in 1..11) {
            hour += 12
        } else if (isAm && hour == 12) {
            hour = 0
        }
        return hour to minute
    }

    private fun setDirectAlarm(context: Context?, hour: Int, minute: Int): String {
        val amPm = if (hour >= 12) "PM" else "AM"
        val h12 = when {
            hour == 0 -> 12
            hour > 12 -> hour - 12
            else -> hour
        }
        val minStr = String.format(Locale.US, "%02d", minute)

        if (JarvisShizukuHelper.hasPermission()) {
            val cmd = "am start -a android.intent.action.SET_ALARM " +
                "--ei android.intent.extra.alarm.HOUR $hour " +
                "--ei android.intent.extra.alarm.MINUTES $minute " +
                "--ez android.intent.extra.alarm.SKIP_UI true " +
                "--es android.intent.extra.alarm.MESSAGE 'JARVIS Alarm'"
            if (JarvisShizukuHelper.exec(cmd) != null) {
                return "$h12:$minStr $amPm ka alarm set kar diya hai."
            }
        }
        if (context != null) {
            try {
                val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, hour)
                    putExtra(AlarmClock.EXTRA_MINUTES, minute)
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    putExtra(AlarmClock.EXTRA_MESSAGE, "JARVIS Alarm")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                return "$h12:$minStr $amPm ka alarm laga diya hai."
            } catch (_: Throwable) {}
        }
        return "Alarm set nahi ho paya."
    }

    private fun extractCallTarget(raw: String): String {
        var s = raw
            .replace(Regex("(?i)\\b(hey\\s+jarvis|jarvis|please|plz|bhai|ek|baar)\\b"), " ")
            .trim()
        val m1 = Regex("(?i)^(.+?)\\s+(?:ko\\s+)?(?:call|phone)\\s+(?:karo|kar\\s+do|lagao|laga\\s+do|milao|mila\\s+do).*").find(s)
        if (m1 != null) return m1.groupValues[1].trim()
        val m2 = Regex("(?i)^(?:call|dial|phone\\s+karo|call\\s+karo)\\s+(.+)$").find(s)
        if (m2 != null) return m2.groupValues[1].replace(Regex("(?i)\\bko\\b"), "").trim()
        return ""
    }

    private fun parseWhatsAppCommand(raw: String): Pair<String, String>? {
        val cleaned = raw
            .replace(Regex("(?i)\\b(hey\\s+jarvis|jarvis)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        // Pattern 1: "WhatsApp par <name> ko <msg> bhejo/send karo"
        val p1 = Regex(
            "(?i)(?:whatsapp|watsapp|whatsap)\\s+(?:par|pe|mein|me|on)?\\s*(.+?)\\s+ko\\s+(?:message\\s+karo|msg\\s+karo|likho|bol\\s+do|bhejo|send\\s+karo)?\\s*(.+?)(?:\\s+(?:message\\s+bhejo|msg\\s+bhejo|bhejo|bhej\\s+do|send\\s+karo|send|likho))?$"
        ).find(cleaned)
        if (p1 != null) {
            val name = p1.groupValues[1].trim()
            val msg = p1.groupValues[2].trim()
            if (name.length >= 2 && msg.isNotEmpty()) return name to msg
        }

        // Pattern 2: "<name> ko WhatsApp par <msg> bhejo"
        val p2 = Regex(
            "(?i)^(.+?)\\s+ko\\s+(?:whatsapp|watsapp|whatsap)\\s+(?:par|pe|mein|me)?\\s*(.+?)(?:\\s+(?:bhejo|bhej\\s+do|send\\s+karo|send|message\\s+karo|msg\\s+karo))?$"
        ).find(cleaned)
        if (p2 != null) {
            val name = p2.groupValues[1].trim()
            val msg = p2.groupValues[2].trim()
            if (name.length >= 2 && msg.isNotEmpty()) return name to msg
        }
        return null
    }

    private fun findContactNumber(context: Context?, queryName: String): Pair<String, String>? {
        val target = queryName.lowercase(Locale.ROOT).trim()
        if (target.length < 2) return null

        val contacts = mutableListOf<Pair<String, String>>()

        // 1. Shizuku content query (works even without READ_CONTACTS runtime permission)
        if (JarvisShizukuHelper.hasPermission()) {
            val raw = JarvisShizukuHelper.exec(
                "content query --uri content://com.android.contacts/data/phones --projection display_name:data1"
            )
            if (!raw.isNullOrBlank()) {
                raw.lineSequence().forEach { line ->
                    val dnIdx = line.indexOf("display_name=")
                    val d1Idx = line.indexOf(", data1=")
                    if (dnIdx >= 0 && d1Idx > dnIdx) {
                        val name = line.substring(dnIdx + 13, d1Idx).trim()
                        val num = line.substring(d1Idx + 8).trim()
                        if (name.isNotEmpty() && num.isNotEmpty()) {
                            contacts.add(name to num)
                        }
                    }
                }
            }
        }

        // 2. Standard ContentResolver fallback
        if (contacts.isEmpty() && context != null) {
            try {
                context.contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER
                    ),
                    null, null, null
                )?.use { cur ->
                    while (cur.moveToNext()) {
                        val name = cur.getString(0)?.trim() ?: continue
                        val num = cur.getString(1)?.trim() ?: continue
                        if (name.isNotEmpty() && num.isNotEmpty()) contacts.add(name to num)
                    }
                }
            } catch (_: Throwable) {}
        }

        // Match exact -> startsWith -> contains
        val exact = contacts.firstOrNull { it.first.lowercase(Locale.ROOT) == target }
        if (exact != null) return exact
        val starts = contacts.firstOrNull { it.first.lowercase(Locale.ROOT).startsWith(target) }
        if (starts != null) return starts
        return contacts.firstOrNull { it.first.lowercase(Locale.ROOT).contains(target) }
    }

    private fun placeDirectCall(label: String, rawNumber: String): String {
        val clean = rawNumber.replace(Regex("[^0-9+]"), "")
        if (clean.length < 3) return "$label ka valid number nahi mila."
        val ok = JarvisShizukuHelper.exec("am start -a android.intent.action.CALL -d tel:$clean") != null
        return if (ok) "$label ko call laga raha hoon." else "$label ko call nahi lag paya."
    }

    private fun normalizeWhatsAppNumber(raw: String): String {
        val digits = raw.replace(Regex("[^0-9]"), "")
        return when {
            digits.length == 10 -> "91$digits"
            digits.length == 11 && digits.startsWith("0") -> "91${digits.substring(1)}"
            else -> digits
        }
    }

    private fun sendDirectWhatsApp(context: Context?, name: String, rawNum: String, msg: String): String {
        val waNum = normalizeWhatsAppNumber(rawNum)
        if (waNum.length < 10) return "$name ka valid WhatsApp number nahi mila."
        val encoded = URLEncoder.encode(msg, "UTF-8")
        val url = "https://api.whatsapp.com/send?phone=$waNum&text=$encoded"

        val waPkg = when {
            isPkgInstalled(context, "com.whatsapp") -> "-p com.whatsapp"
            isPkgInstalled(context, "com.whatsapp.w4b") -> "-p com.whatsapp.w4b"
            else -> ""
        }
        val launched = JarvisShizukuHelper.exec(
            "am start -a android.intent.action.VIEW -d ${shQuote(url)} $waPkg".trim()
        ) != null
        if (!launched) return "WhatsApp open nahi ho paya."

        try { Thread.sleep(2800) } catch (_: Throwable) {}
        JarvisShizukuVision.findAndTapTarget(
            context,
            "green circular Send paper airplane button at the bottom right of WhatsApp"
        )
        return "WhatsApp par $name ko message bhej diya hai."
    }

    private fun isPkgInstalled(context: Context?, pkg: String): Boolean {
        if (context == null) return false
        return try {
            context.packageManager.getLaunchIntentForPackage(pkg) != null
        } catch (_: Throwable) {
            false
        }
    }
}
