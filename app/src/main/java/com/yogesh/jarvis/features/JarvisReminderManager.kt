package com.yogesh.jarvis.features

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class JarvisReminder(
    val id: Int,
    val message: String,
    val triggerAtMillis: Long,
    val fired: Boolean = false
)

object JarvisReminderManager {
    private const val PREFS = "jarvis_ultra_prefs"
    private const val KEY = "talking_reminders_v1"
    const val ACTION_FIRE_REMINDER = "com.yogesh.jarvis.ACTION_FIRE_REMINDER"

    fun getAll(context: Context): MutableList<JarvisReminder> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]"
        val list = mutableListOf<JarvisReminder>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    JarvisReminder(
                        id = o.optInt("id"),
                        message = o.optString("message"),
                        triggerAtMillis = o.optLong("triggerAtMillis"),
                        fired = o.optBoolean("fired", false)
                    )
                )
            }
        } catch (_: Exception) {}
        return list
    }

    fun getActiveReminders(context: Context): List<JarvisReminder> {
        val now = System.currentTimeMillis()
        return getAll(context).filter { !it.fired && it.triggerAtMillis > now - 60_000L }
            .sortedBy { it.triggerAtMillis }
    }

    private fun saveAll(context: Context, list: List<JarvisReminder>) {
        val arr = JSONArray()
        for (r in list) {
            val o = JSONObject()
            o.put("id", r.id)
            o.put("message", r.message)
            o.put("triggerAtMillis", r.triggerAtMillis)
            o.put("fired", r.fired)
            arr.put(o)
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }

    fun addReminder(context: Context, message: String, triggerAtMillis: Long): JarvisReminder {
        val list = getAll(context)
        val id = ((System.currentTimeMillis() % 1000000L).toInt()).coerceAtLeast(100)
        val cleanMsg = message.trim().ifBlank { "Kaam ka time ho gaya hai" }
        val rem = JarvisReminder(id, cleanMsg, triggerAtMillis, false)
        list.add(rem)
        saveAll(context, list)
        scheduleAlarm(context, rem)
        return rem
    }

    fun deleteReminder(context: Context, id: Int) {
        val list = getAll(context).filterNot { it.id == id }
        saveAll(context, list)
        cancelAlarm(context, id)
    }

    fun clearAll(context: Context) {
        getAll(context).forEach { cancelAlarm(context, it.id) }
        saveAll(context, emptyList())
    }

    fun markFired(context: Context, id: Int) {
        val list = getAll(context).map { if (it.id == id) it.copy(fired = true) else it }
        saveAll(context, list)
    }

    fun rescheduleAll(context: Context) {
        val now = System.currentTimeMillis()
        getAll(context).filter { !it.fired && it.triggerAtMillis > now }.forEach {
            scheduleAlarm(context, it)
        }
    }

    fun formatTime(millis: Long): String {
        return SimpleDateFormat("hh:mm a, dd MMM", Locale.getDefault()).format(Date(millis))
    }

    private fun scheduleAlarm(context: Context, rem: JarvisReminder) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intent = Intent(context, JarvisReminderReceiver::class.java).apply {
            action = ACTION_FIRE_REMINDER
            putExtra("REMINDER_ID", rem.id)
            putExtra("REMINDER_MSG", rem.message)
        }
        val pi = PendingIntent.getBroadcast(
            context,
            rem.id,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, rem.triggerAtMillis, pi)
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, rem.triggerAtMillis, pi)
            }
        } catch (_: SecurityException) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, rem.triggerAtMillis, pi)
                } else {
                    am.set(AlarmManager.RTC_WAKEUP, rem.triggerAtMillis, pi)
                }
            } catch (_: Exception) {}
        } catch (_: Exception) {}
    }

    private fun cancelAlarm(context: Context, id: Int) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intent = Intent(context, JarvisReminderReceiver::class.java).apply {
            action = ACTION_FIRE_REMINDER
        }
        val pi = PendingIntent.getBroadcast(
            context,
            id,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        try { am.cancel(pi) } catch (_: Exception) {}
    }

    fun tryHandleVoice(context: Context, spokenText: String): String? {
        val raw = spokenText.trim()
        val q = raw.lowercase(Locale.getDefault())

        val isReminderQuery = listOf(
            "remind", "reminder", "yaad dila", "yaad dilao", "yaad dilana",
            "याद दिला", "रिमाइंडर", "timer lagao", "timer set"
        ).any { q.contains(it) }

        if (!isReminderQuery) return null

        // List reminders
        if (listOf("batao", "list", "dikhao", "kitne", "show", "kaun", "kya hai").any { q.contains(it) } &&
            !q.contains("baad") && !q.contains("baje") && !q.contains("minute") && !q.contains("min")
        ) {
            val active = getActiveReminders(context)
            if (active.isEmpty()) return "Abhi koi active reminder set nahi hai."
            val summary = active.take(4).joinToString("; ") { "${it.message} (${formatTime(it.triggerAtMillis)})" }
            return "Tumhare ${active.size} active reminders hain: $summary"
        }

        // Clear all reminders
        if (listOf("delete", "clear", "hatao", "cancel", "sab band").any { q.contains(it) }) {
            clearAll(context)
            return "Saare reminders delete kar diye hain."
        }

        // Normalize common spoken number words
        var norm = q
            .replace("aadha ghanta", "30 minute")
            .replace("adha ghanta", "30 minute")
            .replace(Regex("\\b(ek|one)\\b"), "1")
            .replace(Regex("\\b(do|two)\\b"), "2")
            .replace(Regex("\\b(teen|three)\\b"), "3")
            .replace(Regex("\\b(chaar|char|four)\\b"), "4")
            .replace(Regex("\\b(paanch|panch|five)\\b"), "5")
            .replace(Regex("\\b(das|ten)\\b"), "10")
            .replace(Regex("\\b(pandrah|fifteen)\\b"), "15")
            .replace(Regex("\\b(bees|twenty)\\b"), "20")
            .replace(Regex("\\b(tees|thirty)\\b"), "30")

        var triggerAt: Long? = null

        // 1. Relative time (e.g., 10 minute baad / 2 ghante baad / 30 second)
        val relMatch = Regex("(\\d+)\\s*(second|sec|sekend|सेकंड|minute|min|mint|मिनट|ghante|ghanta|hour|hr|घंटे|घंटा)").find(norm)
        if (relMatch != null) {
            val amount = relMatch.groupValues[1].toLongOrNull() ?: 5L
            val unit = relMatch.groupValues[2]
            val mult = when {
                unit.startsWith("sec") || unit.startsWith("sek") || unit.contains("सेक") -> 1000L
                unit.startsWith("ghant") || unit.startsWith("hour") || unit.startsWith("hr") || unit.contains("घंट") -> 3600_000L
                else -> 60_000L
            }
            triggerAt = System.currentTimeMillis() + (amount * mult)
        }

        // 2. Clock time (e.g., shaam 7 baje / 6:30 am / rat 10 baje)
        if (triggerAt == null) {
            val clockMatch = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm|a\\.m\\.|p\\.m\\.|baje|बजे)").find(norm)
            if (clockMatch != null) {
                var hr = clockMatch.groupValues[1].toIntOrNull() ?: 9
                val min = clockMatch.groupValues[2].toIntOrNull() ?: 0
                val tag = clockMatch.groupValues[3]
                val isPm = tag.startsWith("p") || norm.contains("shaam") || norm.contains("sham") ||
                    norm.contains("raat") || norm.contains("rat") || norm.contains("dopahar") || norm.contains("evening") || norm.contains("night")
                val isAm = tag.startsWith("a") || norm.contains("subah") || norm.contains("morning")
                if (isPm && hr in 1..11) hr += 12
                if (isAm && hr == 12) hr = 0

                val cal = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, hr.coerceIn(0, 23))
                    set(Calendar.MINUTE, min.coerceIn(0, 59))
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                if (cal.timeInMillis <= System.currentTimeMillis() + 5000L) {
                    cal.add(Calendar.DAY_OF_YEAR, 1)
                }
                triggerAt = cal.timeInMillis
            }
        }

        if (triggerAt == null) {
            // Default 5 min if user just said "reminder lagao X" without time
            triggerAt = System.currentTimeMillis() + 5 * 60_000L
        }

        val cleanedMsg = raw
            .replace(Regex("(?i)(hey|ok|hi)?\\s*(jarvis|jarvish)\\b"), "")
            .replace(Regex("(?i)\\d+\\s*(second|sec|sekend|minute|min|mint|ghante|ghanta|hour|hr)\\s*(baad|mein|me|ke baad|later)?"), "")
            .replace(Regex("(?i)(subah|shaam|sham|raat|rat|dopahar|kal|aaj)?\\s*\\d{1,2}(?::\\d{2})?\\s*(am|pm|baje|बजे)\\s*(par|pe|ko|ka|ki)?"), "")
            .replace(Regex("(?i)(mujhe|muje|mere liye|remind me|remind karo|reminder lagao|reminder set karo|yaad dilana|yaad dilao|yaad dila dena|ki|ka|to|for|timer lagao|timer set karo)"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .ifBlank { "Tumhara scheduled task" }

        val saved = addReminder(context, cleanedMsg, triggerAt)
        return "Done Yogesh! Reminder set ho gaya hai (${formatTime(saved.triggerAtMillis)}): ${saved.message}. Time par main bolkar yaad dila dunga!"
    }
}
