package com.yogesh.jarvis.features

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.BatteryManager
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class JarvisRoutine(
    val id: String,
    val name: String,
    val actions: String,
    val isDefault: Boolean = false
)

object JarvisRoutineManager {
    private const val PREFS = "jarvis_ultra_prefs"
    private const val KEY = "custom_routines_v1"

    private fun defaultRoutines(): List<JarvisRoutine> = listOf(
        JarvisRoutine("study", "Study Mode", "MUTE, TIMER_45, SAY:Study Mode ON! Distractions muted aur 45 minute ka focus timer laga diya hai. Best of luck!", true),
        JarvisRoutine("night", "Night Mode", "LOW_VOL, TORCH_OFF, SAY:Good Night! Volume low kar diya hai, aaram se so jao.", true),
        JarvisRoutine("morning", "Morning Mode", "MID_VOL, MORNING_BRIEF", true),
        JarvisRoutine("silent", "Silent Mode", "MUTE, TORCH_OFF, SAY:Silent Mode ON! Phone mute kar diya hai.", true),
        JarvisRoutine("chill", "Chill Mode", "MAX_VOL, OPEN_YOUTUBE, SAY:Chill Mode ON! YouTube khol diya hai, enjoy karo!", true)
    )

    fun getRoutines(context: Context): List<JarvisRoutine> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY, null)
        if (raw == null) {
            val defs = defaultRoutines()
            saveRoutines(context, defs)
            return defs
        }
        val list = mutableListOf<JarvisRoutine>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    JarvisRoutine(
                        id = o.optString("id"),
                        name = o.optString("name"),
                        actions = o.optString("actions"),
                        isDefault = o.optBoolean("isDefault", false)
                    )
                )
            }
        } catch (_: Exception) {}
        return if (list.isEmpty()) defaultRoutines() else list
    }

    private fun saveRoutines(context: Context, list: List<JarvisRoutine>) {
        val arr = JSONArray()
        for (r in list) {
            val o = JSONObject()
            o.put("id", r.id)
            o.put("name", r.name)
            o.put("actions", r.actions)
            o.put("isDefault", r.isDefault)
            arr.put(o)
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }

    fun addRoutine(context: Context, name: String, actions: String): JarvisRoutine {
        val list = getRoutines(context).toMutableList()
        val r = JarvisRoutine(
            id = "custom_${System.currentTimeMillis()}",
            name = name.trim(),
            actions = actions.trim().ifBlank { "MID_VOL, SAY:${name.trim()} ON ho gaya hai!" },
            isDefault = false
        )
        list.add(r)
        saveRoutines(context, list)
        return r
    }

    fun deleteRoutine(context: Context, id: String) {
        val list = getRoutines(context).filterNot { it.id == id }
        saveRoutines(context, list)
    }

    fun executeRoutine(context: Context, routine: JarvisRoutine): String {
        val uName = JarvisProfileManager.getUserName(context)
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        var customSpeech: String? = null
        val doneSteps = mutableListOf<String>()

        routine.actions.split(",").map { it.trim() }.filter { it.isNotBlank() }.forEach { step ->
            val upper = step.uppercase(Locale.getDefault())
            when {
                upper == "MUTE" -> {
                    try {
                        am?.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
                        am?.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 0, 0)
                        doneSteps.add("Muted")
                    } catch (_: Exception) {}
                }
                upper == "LOW_VOL" -> {
                    try {
                        val max = am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15
                        am?.setStreamVolume(AudioManager.STREAM_MUSIC, (max * 0.2f).toInt().coerceAtLeast(1), 0)
                        doneSteps.add("Volume low")
                    } catch (_: Exception) {}
                }
                upper == "MID_VOL" -> {
                    try {
                        val max = am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15
                        am?.setStreamVolume(AudioManager.STREAM_MUSIC, (max * 0.65f).toInt(), 0)
                        doneSteps.add("Volume 65%")
                    } catch (_: Exception) {}
                }
                upper == "MAX_VOL" -> {
                    try {
                        val max = am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15
                        am?.setStreamVolume(AudioManager.STREAM_MUSIC, (max * 0.85f).toInt(), 0)
                        doneSteps.add("Volume high")
                    } catch (_: Exception) {}
                }
                upper == "TORCH_ON" || upper == "TORCH_OFF" -> {
                    try {
                        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                        val camId = cm?.cameraIdList?.firstOrNull()
                        if (camId != null) cm.setTorchMode(camId, upper == "TORCH_ON")
                        doneSteps.add(if (upper == "TORCH_ON") "Torch ON" else "Torch OFF")
                    } catch (_: Exception) {}
                }
                upper == "OPEN_YOUTUBE" -> {
                    launchApp(context, "com.google.android.youtube")
                    doneSteps.add("YouTube opened")
                }
                upper == "OPEN_WHATSAPP" -> {
                    launchApp(context, "com.whatsapp")
                    doneSteps.add("WhatsApp opened")
                }
                upper == "OPEN_CHROME" -> {
                    launchApp(context, "com.android.chrome")
                    doneSteps.add("Chrome opened")
                }
                upper.startsWith("TIMER_") -> {
                    val mins = upper.removePrefix("TIMER_").toLongOrNull() ?: 30L
                    JarvisReminderManager.addReminder(
                        context,
                        "${routine.name} ka $mins minute timer poora ho gaya hai!",
                        System.currentTimeMillis() + mins * 60_000L
                    )
                    doneSteps.add("${mins}m timer set")
                }
                upper == "MORNING_BRIEF" -> {
                    val timeStr = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
                    val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                    val bat = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                    val remCount = JarvisReminderManager.getActiveReminders(context).size
                    val batText = if (bat > 0) "Battery $bat percent hai." else ""
                    customSpeech = "Good Morning $uName! Abhi $timeStr baj rahe hain. $batText Aaj ke $remCount active reminders hain. Chalo din solid banate hain!"
                }
                upper.startsWith("SAY:") -> {
                    customSpeech = step.substringAfter(":").trim()
                }
            }
        }
        return customSpeech ?: "${routine.name} ON kar diya hai, $uName (${doneSteps.joinToString(", ")})."
    }

    private fun launchApp(context: Context, pkg: String) {
        try {
            val launch = context.packageManager.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
            }
        } catch (_: Exception) {}
    }

    fun tryHandleVoice(context: Context, spokenText: String): String? {
        val q = spokenText.trim().lowercase(Locale.getDefault())
        val routines = getRoutines(context)
        val direct = routines.firstOrNull { q.contains(it.name.lowercase(Locale.getDefault())) }
        if (direct != null) return executeRoutine(context, direct)

        val aliasId = when {
            q.contains("padhai mode") || q.contains("study time") || q.contains("पढ़ाई मोड") || q.contains("स्टडी मोड") -> "study"
            q.contains("good night") || q.contains("sleep mode") || q.contains("so jao") || q.contains("नाइट मोड") || q.contains("गुड नाइट") -> "night"
            q.contains("good morning") || q.contains("subah mode") || q.contains("मॉर्निंग मोड") || q.contains("गुड मॉर्निंग") -> "morning"
            q.contains("relax mode") || q.contains("entertainment mode") || q.contains("चिल मोड") -> "chill"
            q.contains("silent mode") || q.contains("mute mode") || q.contains("साइलेंट मोड") -> "silent"
            else -> null
        }
        if (aliasId != null) {
            val target = routines.firstOrNull { it.id == aliasId }
            if (target != null) return executeRoutine(context, target)
        }
        return null
    }
}
