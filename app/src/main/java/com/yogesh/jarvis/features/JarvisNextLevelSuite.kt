package com.yogesh.jarvis.features

import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object JarvisNextLevelSuite {
    private const val PREFS = "jarvis_next_level_prefs"
    private const val KEY_FROZEN_PKGS = "focus_frozen_pkgs_csv"

    private val DISTRACTION_PKGS = listOf(
        "com.instagram.android",
        "com.google.android.youtube",
        "com.snapchat.android",
        "com.facebook.katana",
        "com.pubg.imobile",
        "com.dts.freefiremax",
        "com.dts.freefireth"
    )

    private val MSG_APPS = mapOf(
        "com.whatsapp" to "WhatsApp",
        "com.whatsapp.w4b" to "WhatsApp Business",
        "org.telegram.messenger" to "Telegram",
        "com.instagram.android" to "Instagram",
        "com.google.android.apps.messaging" to "Messages",
        "com.android.mms" to "SMS"
    )

    private fun hasAny(s: String, vararg keys: String): Boolean = keys.any { s.contains(it) }

    fun tryHandleFast(context: Context, rawQuery: String, onReply: (String) -> Unit): Boolean {
        val q = rawQuery.lowercase(Locale.ROOT).trim()
        if (q.isEmpty()) return false

        // 1. Instant Stop Phrase for Continuous Conversation Mode
        if (JarvisContinuousChat.isStopPhrase(q)) {
            JarvisContinuousChat.pauseCurrentSession()
            onReply("Theek hai Yogesh, jab zaroorat ho bas Hey Jarvis bol dena.")
            return true
        }

        // 2. Toggle Continuous Conversation Mode ON / OFF
        if (hasAny(q, "continuous mode", "continuous chat", "lagatar baat", "auto listen", "iron man mode")) {
            val turnOff = hasAny(q, "off", "band", "disable", "stop", "rok")
            JarvisContinuousChat.setEnabled(context, !turnOff)
            onReply(
                if (turnOff) "Continuous mode band kar diya hai Yogesh. Ab har baar mic dabane ya Hey Jarvis bolne par sununga."
                else "Continuous mode on hai Yogesh! Ab jawab khatam hote hi main bina ruke aage ki baat sununga."
            )
            return true
        }

        // 3. Direct Silent Notification Reply via existing JarvisNotificationReplyManager
        val notifReplyAns = try {
            JarvisNotificationReplyManager.tryHandleReplyVoice(context, rawQuery)
        } catch (_: Throwable) {
            null
        }
        if (!notifReplyAns.isNullOrBlank()) {
            onReply(notifReplyAns)
            return true
        }

        // 4. Focus Mode ON / OFF
        if (hasAny(q, "focus mode", "study mode", "padhai mode", "फोकस मोड", "पढ़ाई मोड")) {
            val turnOff = hasAny(q, "off", "band", "disable", "stop", "khatam", "hatao", "बंद")
            val minMatch = Regex("""(\d+)\s*(?:min|minute|minutes|मिनट)""").find(q)
            val mins = (minMatch?.groupValues?.get(1)?.toIntOrNull() ?: 45).coerceIn(5, 180)
            Thread {
                val msg = if (turnOff) disableFocusMode(context.applicationContext)
                else enableFocusMode(context.applicationContext, mins)
                onReply(msg)
            }.start()
            return true
        }

        // 5. Morning Briefing
        if (hasAny(q, "good morning jarvis", "morning briefing", "subah ka update", "aaj ki briefing", "suprabhat jarvis", "गुड मॉर्निंग जार्विस")) {
            onReply("Good morning Yogesh! Tumhari morning briefing tayar kar raha hoon...")
            Thread { onReply(buildMorningBriefing(context.applicationContext)) }.start()
            return true
        }

        // 6. Read Unread Notifications / Messages
        if (hasAny(
                q,
                "kiska message aaya", "kiska msg aaya", "koi message aaya", "unread message",
                "notifications padho", "notification padho", "kiska notification",
                "किसका मैसेज आया", "नोटिफिकेशन पढ़ो"
            )
        ) {
            Thread { onReply(readUnreadNotifications(context.applicationContext)) }.start()
            return true
        }

        return false
    }

    fun enableFocusMode(context: Context, studyMinutes: Int): String {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val frozenNow = mutableListOf<String>()
        val hasShizuku = JarvisShizukuHelper.hasPermission()

        if (hasShizuku) {
            val pm = context.packageManager
            for (pkg in DISTRACTION_PKGS) {
                val installed = try { pm.getApplicationInfo(pkg, 0); true } catch (_: Throwable) { false }
                if (installed) {
                    JarvisShizukuHelper.exec("pm disable-user --user 0 $pkg 2>/dev/null")
                    frozenNow.add(pkg)
                }
            }
            if (frozenNow.isNotEmpty()) {
                val existing = sp.getString(KEY_FROZEN_PKGS, "")?.split(",")?.filter { it.isNotBlank() } ?: emptyList()
                val merged = (existing + frozenNow).distinct().joinToString(",")
                sp.edit().putString(KEY_FROZEN_PKGS, merged).apply()
            }
            JarvisShizukuHelper.exec(
                "cmd notification set_dnd on 2>/dev/null; " +
                    "settings put secure night_display_activated 1 2>/dev/null"
            )
        }

        // Start study timer via Android Clock
        try {
            val timerIntent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, studyMinutes * 60)
                putExtra(AlarmClock.EXTRA_MESSAGE, "Focus Study Session")
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(timerIntent)
        } catch (_: Throwable) {}

        return if (hasShizuku) {
            "Focus Mode ON! DND aur Night Light chalu hai, ${frozenNow.size} distraction apps freeze kar diye hain aur$studyMinutes minute ka study timer laga diya hai. Khatam hone par 'focus mode off' bol dena."
        } else {
            "$studyMinutes minute ka Focus study timer chalu kar diya hai. Distraction apps freeze aur DND ke liye Shizuku Start rakho."
        }
    }

    fun disableFocusMode(context: Context): String {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = sp.getString(KEY_FROZEN_PKGS, "")?.split(",")?.filter { it.isNotBlank() } ?: emptyList()
        val toRestore = if (saved.isNotEmpty()) saved else DISTRACTION_PKGS

        if (JarvisShizukuHelper.hasPermission()) {
            val sb = StringBuilder()
            for (pkg in toRestore) {
                sb.append("pm enable $pkg 2>/dev/null; ")
            }
            sb.append("cmd notification set_dnd off 2>/dev/null; ")
            sb.append("settings put secure night_display_activated 0 2>/dev/null; ")
            JarvisShizukuHelper.exec(sb.toString())
            sp.edit().remove(KEY_FROZEN_PKGS).apply()
            return "Focus Mode OFF! Saare apps unfreeze kar diye hain, DND aur Night Light band hai. Badhiya padhai rahi Yogesh!"
        }
        return "Apps unfreeze karne ke liye ek baar Shizuku Start karke dubara 'focus mode off' bolo."
    }

    fun readUnreadNotifications(context: Context): String {
        if (!JarvisShizukuHelper.hasPermission()) {
            return "Unread messages padhne ke liye Shizuku ON hona chahiye Yogesh."
        }
        val items = fetchActiveMessagesViaShizuku()
        if (items.isEmpty()) {
            return "Abhi koi naya unread WhatsApp ya SMS message nahi hai Yogesh."
        }
        val summary = items.take(4).joinToString(". ")
        return "Tumhare ${items.size} unread messages hain:$summary. Kisi ko bina app khole reply karna ho toh naam aur message bol do."
    }

    fun sendSilentNotificationReply(context: Context, contact: String, message: String, rawQuery: String): String {
        val direct = try {
            JarvisNotificationReplyManager.tryHandleReplyVoice(context, rawQuery)
        } catch (_: Throwable) {
            null
        }
        if (!direct.isNullOrBlank()) return direct

        if (contact.isNotBlank() && message.isNotBlank()) {
            val synthetic = "$contact ko reply karo$message"
            val retry = try {
                JarvisNotificationReplyManager.tryHandleReplyVoice(context, synthetic)
            } catch (_: Throwable) {
                null
            }
            if (!retry.isNullOrBlank()) return retry
        }
        return "Direct silent reply ke liye us contact ka active unread notification hona chahiye aur Notification Access ON hona chahiye Yogesh."
    }

    fun buildMorningBriefing(context: Context): String {
        val parts = mutableListOf<String>()
        val timeStr = SimpleDateFormat("EEEE, hh:mm a", Locale.US).format(Date())
        parts.add("Aaj $timeStr hai.")

        // 1. Battery & Temp
        val tempRep = JarvisDeviceStatsHelper.getMobileTemperatureReport(context)
        if (tempRep.isNotBlank()) parts.add(tempRep)

        // 2. Live Weather & 1 India News Headline via Google Search Grounding
        val liveUpdate = JarvisOnDeviceVisionBrain.searchLiveInternet(
            context,
            "Current weather in Rajasthan India today and 1 most important India news headline today in 2 very short Hinglish sentences"
        )
        if (liveUpdate.isNotBlank() && !liveUpdate.contains("HTTP", ignoreCase = true) && !liveUpdate.contains("Internet connection nahi")) {
            parts.add(liveUpdate)
        }

        // 3. Unread Notifications
        if (JarvisShizukuHelper.hasPermission()) {
            val msgs = fetchActiveMessagesViaShizuku()
            if (msgs.isNotEmpty()) {
                parts.add("Unread messages: ${msgs.take(2).joinToString(", ")}.")
            } else {
                parts.add("Abhi koi unread message nahi hai.")
            }
        }

        // 4. Saved Memory Notes
        try {
            val raw = context.getSharedPreferences("jarvis_memory_vault", Context.MODE_PRIVATE)
                .getString("saved_notes_json", "[]") ?: "[]"
            val arr = JSONArray(raw)
            if (arr.length() > 0) {
                val lastNote = arr.optString(arr.length() - 1, "").trim()
                if (lastNote.isNotEmpty()) {
                    parts.add("Tumhara latest saved note hai: $lastNote.")
                }
            }
        } catch (_: Throwable) {}

        return parts.joinToString(" ")
    }

    private fun fetchActiveMessagesViaShizuku(): List<String> {
        val dump = JarvisShizukuHelper.exec(
            "dumpsys notification --noredact 2>/dev/null | grep -E 'pkg=|android[.]title=|android[.]text=' | head -n 140"
        ) ?: return emptyList()

        val results = mutableListOf<String>()
        var curPkg = ""
        var curTitle = ""
        val seen = HashSet<String>()

        for (rawLine in dump.lines()) {
            val line = rawLine.trim()
            if (line.contains("pkg=")) {
                curPkg = Regex("""pkg=([a-zA-Z0-9._]+)""").find(line)?.groupValues?.getOrNull(1) ?: ""
                curTitle = ""
                continue
            }
            val appLabel = MSG_APPS[curPkg] ?: continue

            if (line.contains("android.title=")) {
                curTitle = line.substringAfter("android.title=").substringAfter("String (").removeSuffix(")").trim()
            } else if (line.contains("android.text=")) {
                val text = line.substringAfter("android.text=").substringAfter("String (").removeSuffix(")").trim()
                val low = text.lowercase(Locale.ROOT)
                val skip = text.isBlank() || curTitle.isBlank() ||
                    low.contains("new messages") || low.contains("checking for") ||
                    low.contains("messages from") || low.contains("whatsapp web") ||
                    curTitle.equals("WhatsApp", ignoreCase = true)
                if (!skip) {
                    val entry = "$appLabel par $curTitle ne likha:${text.take(70)}"
                    if (seen.add("$curPkg|$curTitle\vert{}$text")) {
                        results.add(entry)
                    }
                }
            }
        }
        return results
    }
}
