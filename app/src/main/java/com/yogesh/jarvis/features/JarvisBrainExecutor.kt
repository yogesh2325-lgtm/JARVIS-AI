package com.yogesh.jarvis.features

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import com.yogesh.jarvis.service.JarvisHandsService
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

object JarvisBrainExecutor {
    private const val BRIDGE_URL = "https://jarvis-cloud-bridge-9hu8.onrender.com/jarvis"
    private const val BRIDGE_TOKEN = "yogesh123"

    fun handleWithBrain(
        context: Context,
        rawCommand: String,
        onReply: (String) -> Unit,
        onOfflineFallback: () -> Boolean
    ) {
        val appCtx = context.applicationContext
        thread(start = true) {
            val activeApp = try { JarvisHandsService.instance?.getCurrentAppPackage() ?: "" } catch (_: Throwable) { "" }
            val appsHint = getInstalledAppsSummary(appCtx)
            val brainResp = askCloudBrain(rawCommand, activeApp, appsHint)

            if (brainResp == null) {
                val handledOffline = try { onOfflineFallback() } catch (_: Throwable) { false }
                if (!handledOffline) {
                    onReply("Cloud AI Brain abhi connect nahi hua (net slow ya server sleep se wake ho raha hai). 10 second baad dobara bolo Yogesh!")
                }
                return@thread
            }

            val reply = brainResp.optString("reply", "").trim()
            val steps = brainResp.optJSONArray("steps") ?: JSONArray()

            if (reply.isNotBlank()) {
                onReply(reply)
            }

            for (i in 0 until steps.length()) {
                val step = steps.optJSONObject(i) ?: continue
                try {
                    executeStep(appCtx, step, onReply)
                } catch (e: Throwable) {
                    onReply("Step ${i + 1} chalate waqt dikkat aayi (${e.javaClass.simpleName}).")
                }
            }
        }
    }

    private fun executeStep(context: Context, step: JSONObject, onReply: (String) -> Unit) {
        val tool = step.optString("tool", "").uppercase(Locale.ROOT)
        when (tool) {
            "WAIT" -> {
                val sec = step.optInt("seconds", 2).coerceIn(1, 30)
                Thread.sleep(sec * 1000L)
            }
            "CAMERA_PHOTO" -> {
                val front = step.optBoolean("front", false)
                val delay = step.optInt("delay_sec", 3).coerceIn(0, 30)
                JarvisCameraHelper.capturePhotoBlocking(context, front, delay, onReply)
            }
            "OPEN_CAMERA" -> {
                val front = step.optBoolean("front", false)
                JarvisCameraHelper.openCameraApp(context, front)
            }
            "VIDEO_CAMERA" -> {
                safeStart(context, Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            "CALL_SIM1" -> {
                val target = step.optString("target", "").trim()
                if (target.isBlank()) return
                val digits = target.filter { it.isDigit() }
                val numToCall = if (digits.length >= 7) {
                    digits
                } else {
                    val found = JarvisCallAssistant.findContactByName(context, target)
                    if (found != null) found.second else ""
                }
                if (numToCall.isNotBlank()) {
                    val ok = JarvisCallAssistant.placeSim1Call(context, numToCall)
                    if (!ok) onReply("Phone call permission allow nahi hai, isliye dial pad khula hai.")
                } else {
                    onReply("Contacts mein '$target' nahi mila Yogesh.")
                }
            }
            "OPEN_APP" -> {
                val appName = step.optString("app_name", "").trim()
                if (appName.isNotBlank()) {
                    val found = JarvisUniversalAgent.findMentionedApp(context, appName.lowercase(Locale.ROOT))
                    if (found != null) {
                        val li = context.packageManager.getLaunchIntentForPackage(found.first)
                        if (li != null) {
                            li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            safeStart(context, li)
                            Thread.sleep(1200)
                        }
                    } else {
                        onReply("Phone mein '$appName' app nahi mila Yogesh.")
                    }
                }
            }
            "SCREEN_AGENT" -> {
                val appName = step.optString("app_name", "").trim()
                val goal = step.optString("goal", "").trim()
                if (goal.isNotBlank()) {
                    JarvisUniversalAgent.runGoalBlocking(context, appName, goal, onReply)
                }
            }
            "INCOGNITO_SEARCH" -> {
                val query = step.optString("query", "").trim()
                JarvisIncognitoBrowser.tryHandle(context, "chrome incognito $query", onReply)
            }
            "YOUTUBE_COMMENT" -> {
                val target = step.optString("target", "").trim()
                val comment = step.optString("comment", "").trim()
                if (comment.isNotBlank()) {
                    val cmd = if (target.isNotBlank()) "$target video par comment karo $comment" else "is video par comment karo $comment"
                    JarvisYouTubeCommenter.tryHandle(context, cmd, onReply)
                }
            }
            "FLASHLIGHT" -> {
                val on = step.optBoolean("on", true)
                if (!setTorch(context, on)) onReply("Flashlight toggle nahi ho payi.")
            }
            "VOLUME" -> {
                val act = step.optString("action", "up").lowercase(Locale.ROOT)
                handleVolume(context, act)
            }
            "ALARM" -> {
                val hr = step.optInt("hour", 7).coerceIn(0, 23)
                val min = step.optInt("minute", 0).coerceIn(0, 59)
                val i = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, hr)
                    putExtra(AlarmClock.EXTRA_MINUTES, min)
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                safeStart(context, i)
                JarvisQuickFixHelper.scheduleAlarmSaveTap()
            }
            "TIMER" -> {
                val secs = step.optInt("seconds", 60).coerceIn(1, 86400)
                val i = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                    putExtra(AlarmClock.EXTRA_LENGTH, secs)
                    putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                safeStart(context, i)
            }
            "SETTINGS" -> {
                val panel = step.optString("panel", "main").lowercase(Locale.ROOT)
                val intent = when (panel) {
                    "wifi", "internet", "network" ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                        else Intent(Settings.ACTION_WIFI_SETTINGS)
                    "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                    "display", "brightness" -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
                    "location", "gps" -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                    "airplane", "flight" -> Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)
                    "battery" -> {
                        onReply(JarvisCallAssistant.requestIgnoreBatteryOptimizations(context))
                        return
                    }
                    else -> Intent(Settings.ACTION_SETTINGS)
                }
                safeStart(context, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            "MAPS" -> {
                val dest = step.optString("destination", "").trim()
                if (dest.isNotBlank()) {
                    val uri = Uri.parse("geo:0,0?q=" + URLEncoder.encode(dest, "UTF-8"))
                    safeStart(context, Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            "PHONE_STATS" -> {
                val stat = step.optString("stat", "battery").lowercase(Locale.ROOT)
                onReply(readPhoneStat(context, stat))
            }
            "BUSY_MODE" -> {
                val on = step.optBoolean("on", true)
                JarvisCallAssistant.setBusyMode(context, on)
            }
            "OPEN_URL" -> {
                val url = step.optString("url", "").trim()
                if (url.startsWith("http")) {
                    safeStart(context, Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            "SYSTEM_ACTION" -> {
                val svc = JarvisHandsService.instance
                if (svc == null) {
                    onReply("Is system action ke liye JARVIS Hands (Accessibility) ON hona zaroori hai.")
                    return
                }
                when (step.optString("action", "").lowercase(Locale.ROOT)) {
                    "home" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                    "back" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                    "recents" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
                    "notifications" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                    "lock" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
                    }
                    "screenshot" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
                    }
                }
            }
        }
    }

    private fun askCloudBrain(command: String, activeApp: String, installedApps: String): JSONObject? {
        for (attempt in 1..2) {
            try {
                val conn = (URL(BRIDGE_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 35000
                    readTimeout = 50000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("X-Jarvis-Token", BRIDGE_TOKEN)
                }
                val payload = JSONObject()
                    .put("token", BRIDGE_TOKEN)
                    .put("mode", "brain_plan")
                    .put("command", command)
                    .put("active_app", activeApp)
                    .put("installed_apps", installedApps)
                    .toString()
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = if (stream != null) BufferedReader(InputStreamReader(stream)).use { it.readText() } else ""

                if (code in 200..299 && body.trim().startsWith("{")) {
                    return JSONObject(body)
                }
            } catch (_: Throwable) {}
            if (attempt == 1) try { Thread.sleep(2500) } catch (_: Throwable) {}
        }
        return null
    }

    private fun getInstalledAppsSummary(context: Context): String {
        return try {
            val pm = context.packageManager
            val i = Intent(Intent.ACTION_MAIN, null).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
            pm.queryIntentActivities(i, 0)
                .mapNotNull { it.loadLabel(pm)?.toString()?.trim() }
                .filter { it.isNotBlank() && it.length <= 24 }
                .distinct()
                .take(45)
                .joinToString(", ")
        } catch (_: Throwable) { "" }
    }

    private fun readPhoneStat(context: Context, stat: String): String {
        return when (stat) {
            "battery" -> {
                val bm = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val lvl = bm?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = bm?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
                val status = bm?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
                val pct = if (lvl >= 0 && scale > 0) (lvl * 100) / scale else -1
                val chg = if (status == BatteryManager.BATTERY_STATUS_CHARGING) " aur phone charge ho raha hai" else ""
                if (pct >= 0) "Battery abhi $pct percent hai$chg." else "Battery check nahi ho payi."
            }
            "storage" -> {
                val st = StatFs(Environment.getDataDirectory().path)
                val freeGb = st.availableBytes / (1024.0 * 1024.0 * 1024.0)
                val totalGb = st.totalBytes / (1024.0 * 1024.0 * 1024.0)
                String.format(Locale.US, "Phone mein %.1f GB storage khali hai (total %.1f GB mein se).", freeGb, totalGb)
            }
            "time" -> "Abhi ${SimpleDateFormat("hh:mm a", Locale.US).format(Date())} baj rahe hain."
            "date" -> "Aaj ${SimpleDateFormat("EEEE, dd MMMM yyyy", Locale.US).format(Date())} hai."
            else -> ""
        }
    }

    private fun handleVolume(context: Context, act: String) {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        try {
            when (act) {
                "max", "full" -> audio.setStreamVolume(AudioManager.STREAM_MUSIC, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), AudioManager.FLAG_SHOW_UI)
                "up" -> {
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                }
                "down" -> {
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                }
                "silent", "mute" -> audio.ringerMode = AudioManager.RINGER_MODE_SILENT
                "vibrate" -> audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                "normal", "ring" -> audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
            }
        } catch (_: Throwable) {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Intent(Settings.Panel.ACTION_VOLUME) else Intent(Settings.ACTION_SOUND_SETTINGS)
            safeStart(context, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun setTorch(context: Context, enable: Boolean): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val mgr = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                val camId = mgr.cameraIdList.firstOrNull { id ->
                    mgr.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                } ?: return false
                mgr.setTorchMode(camId, enable)
                true
            } else false
        } catch (_: Throwable) { false }
    }

    private fun safeStart(context: Context, intent: Intent) {
        try { context.startActivity(intent) } catch (_: Throwable) {}
    }
}
