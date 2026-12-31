package com.yogesh.jarvis.features

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Build
import android.provider.AlarmClock
import android.view.KeyEvent
import com.yogesh.jarvis.service.JarvisHandsService
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

object JarvisBrainExecutor {

    private fun loadSavedMemoryNotes(context: Context): List<String> {
        return try {
            val raw = context.getSharedPreferences("jarvis_memory_vault", Context.MODE_PRIVATE)
                .getString("saved_notes_json", "[]") ?: "[]"
            val arr = JSONArray(raw)
            val list = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val item = arr.optString(i, "").trim()
                if (item.isNotEmpty()) list.add(item)
            }
            list
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun saveMemoryNote(context: Context, note: String): Boolean {
        if (note.isBlank()) return false
        return try {
            val sp = context.getSharedPreferences("jarvis_memory_vault", Context.MODE_PRIVATE)
            val arr = JSONArray(sp.getString("saved_notes_json", "[]") ?: "[]")
            arr.put(note.trim())
            sp.edit().putString("saved_notes_json", arr.toString()).apply()
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun handleWithBrain(
        context: Context,
        spokenText: String,
        onReply: (String) -> Unit,
        onOfflineFallback: () -> Boolean
    ) {
        val appCtx = context.applicationContext
        Thread {
            try {
                val curPkg = try { JarvisHandsService.instance?.getCurrentAppPackage() ?: "" } catch (_: Throwable) { "" }
                val notes = loadSavedMemoryNotes(appCtx)

                val (decision, apiRes) = JarvisOnDeviceVisionBrain.routeUserCommand(
                    appCtx,
                    spokenText,
                    curPkg,
                    notes
                )

                if (decision == null) {
                    val handledOffline = try { onOfflineFallback() } catch (_: Throwable) { false }
                    if (!handledOffline) {
                        onReply(apiRes.errorMessage)
                    }
                    return@Thread
                }

                val mode = decision.optString("mode", "CHAT").uppercase(Locale.ROOT).trim()
                val topReply = decision.optString("reply", "").trim()
                val actions = decision.optJSONArray("actions")

                // Backward-compatible direct mode handling if model omitted "actions"
                if (mode != "CHAT" && (actions == null || actions.length() == 0)) {
                    val synthetic = JSONObject(decision.toString()).apply {
                        if (!has("tool")) put("tool", mode)
                    }
                    executeToolAction(appCtx, spokenText, synthetic, topReply, onReply, onOfflineFallback)
                    return@Thread
                }

                if (mode == "CHAT" || actions == null || actions.length() == 0) {
                    onReply(topReply.ifBlank { "Samajh gaya Yogesh, ek baar thoda aur clear bolo." })
                    return@Thread
                }

                val count = minOf(actions.length(), 4)
                for (i in 0 until count) {
                    val act = actions.optJSONObject(i) ?: continue
                    val fallbackReply = if (i == 0) topReply else ""
                    executeToolAction(appCtx, spokenText, act, fallbackReply, onReply, onOfflineFallback)
                    if (i < count - 1) {
                        try { Thread.sleep(650L) } catch (_: Throwable) {}
                    }
                }
            } catch (e: Throwable) {
                val handledOffline = try { onOfflineFallback() } catch (_: Throwable) { false }
                if (!handledOffline) {
                    onReply("On-device AI chalane mein dikkat aayi (${e.javaClass.simpleName}).")
                }
            }
        }.start()
    }

    private fun executeToolAction(
        appCtx: Context,
        spokenText: String,
        act: JSONObject,
        topReply: String,
        onReply: (String) -> Unit,
        onOfflineFallback: () -> Boolean
    ) {
        val tool = act.optString("tool", "").uppercase(Locale.ROOT).trim()
        val reply = act.optString("reply", topReply).trim()

        when (tool) {
            "DEVICE_TEMP" -> {
                onReply(JarvisDeviceStatsHelper.getMobileTemperatureReport(appCtx))
            }

            "SCREEN_TIME" -> {
                onReply(JarvisDeviceStatsHelper.getTodayScreenTimeReport(appCtx))
            }

            "GRANT_PERMISSIONS" -> {
                onReply(JarvisDeviceStatsHelper.grantAllPermissionsViaShizuku(appCtx))
            }

            "TORCH" -> {
                val turnOff = act.optString("state", "on").equals("off", ignoreCase = true)
                val ok = toggleTorch(appCtx, !turnOff)
                onReply(
                    if (ok) (if (turnOff) "Flashlight band kar di hai Yogesh." else "Flashlight on kar di hai Yogesh.")
                    else "Flashlight toggle nahi ho payi."
                )
            }

            "VOLUME" -> {
                val action = act.optString("action", "up").lowercase(Locale.ROOT)
                val value = act.optInt("value", -1)
                onReply(handleVolume(appCtx, action, value))
            }

            "MEDIA_CONTROL" -> {
                val action = act.optString("action", "pause").lowercase(Locale.ROOT)
                onReply(handleMediaControl(appCtx, action))
            }

            "BRIGHTNESS" -> {
                val action = act.optString("action", "up").lowercase(Locale.ROOT)
                val value = act.optInt("value", -1)
                onReply(handleBrightness(action, value))
            }

            "TOGGLE_SETTING" -> {
                val target = act.optString("target", "").lowercase(Locale.ROOT).trim()
                val enable = !act.optString("state", "on").equals("off", ignoreCase = true)
                handleSystemToggle(appCtx, target, enable, onReply)
            }

            "CACHE_CLEAN" -> {
                if (!JarvisShizukuCommands.tryHandle(appCtx, "cache saaf karo", onReply)) {
                    onReply("Cache clean ke liye Shizuku ON hona chahiye Yogesh.")
                }
            }

            "REFRESH_RATE" -> {
                val hz = act.optInt("value", 120).let { if (it in listOf(60, 90, 120)) it else 120 }
                if (!JarvisShizukuCommands.tryHandle(appCtx, "refresh rate ${hz}hz", onReply)) {
                    onReply("Refresh rate badalne ke liye Shizuku ON rakho.")
                }
            }

            "FONT_SIZE" -> {
                val big = act.optString("state", "big").equals("big", ignoreCase = true)
                val cmd = if (big) "font bada karo" else "font normal karo"
                if (!JarvisShizukuCommands.tryHandle(appCtx, cmd, onReply)) {
                    onReply("Font size badalne ke liye Shizuku ON rakho.")
                }
            }

            "SET_ALARM" -> {
                val hour = act.optInt("hour", 6).coerceIn(0, 23)
                val minute = act.optInt("minute", 30).coerceIn(0, 59)
                val label = act.optString("label", "JARVIS Alarm").ifBlank { "JARVIS Alarm" }
                onReply(setAlarm(appCtx, hour, minute, label))
            }

            "SET_TIMER" -> {
                val secs = act.optInt("seconds", 300).coerceIn(5, 86400)
                val label = act.optString("label", "JARVIS Timer").ifBlank { "JARVIS Timer" }
                onReply(setTimer(appCtx, secs, label))
            }

            "PLAY_MUSIC" -> {
                val platform = act.optString("platform", "spotify").lowercase(Locale.ROOT)
                val query = act.optString("query", spokenText).trim().ifBlank { spokenText }
                val canonical = if (platform == "youtube") "youtube par $query play karo" else "spotify par $query play karo"
                if (!JarvisMusicPlayer.tryHandle(appCtx, canonical, onReply)) {
                    onReply("Music player start nahi ho paya, ek baar dubara bolo.")
                }
            }

            "CAMERA" -> {
                val capture = act.optBoolean("capture", true)
                val front = act.optBoolean("front", false)
                val delay = act.optInt("delay", 0).coerceIn(0, 30)
                if (capture) {
                    if (delay > 0) onReply("Camera khol raha hoon Yogesh, $delay second baad photo click kar dunga!")
                    else onReply(if (front) "Selfie click kar raha hoon Yogesh!" else "Photo click kar raha hoon Yogesh!")
                    JarvisCameraHelper.capturePhotoBlocking(appCtx, front, delay, onReply)
                } else {
                    JarvisCameraHelper.openCameraApp(appCtx, front)
                    onReply(if (front) "Front camera khol diya hai Yogesh." else "Camera khol diya hai Yogesh.")
                }
            }

            "WHATSAPP_CLEAR" -> {
                if (!JarvisWhatsAppLocalActions.tryHandle(appCtx, "clear chat", onReply)) {
                    onReply("WhatsApp chat clear karne ke liye JARVIS Hands ya Shizuku ON rakho.")
                }
            }

            "CALL" -> {
                val target = act.optString("contact", "").trim().ifBlank {
                    spokenText.replace(
                        Regex("""(?i)\b(jarvis|sim\s*1|se|ko|call|karo|lagao|phone)\b"""),
                        " "
                    ).trim()
                }
                val found = JarvisCallAssistant.findContactByName(appCtx, target)
                if (found != null) {
                    val ok = JarvisCallAssistant.placeSim1Call(appCtx, found.second)
                    onReply(
                        if (ok) reply.ifBlank { "SIM 1 se ${found.first} ko call laga raha hoon." }
                        else "Phone call permission allow karo taaki direct call lag sake."
                    )
                } else {
                    onReply("'$target' naam ka contact phone mein nahi mila Yogesh.")
                }
            }

            "CALL_ACTION" -> {
                val pick = act.optString("action", "pick").equals("pick", ignoreCase = true)
                val cmd = if (pick) "call uthao" else "call kaat"
                if (!JarvisShizukuCommands.tryHandle(appCtx, cmd, onReply)) {
                    onReply("Hands-free call control ke liye Shizuku ON rakho.")
                }
            }

            "OPEN_APP" -> {
                val lookup = act.optString("app_name", spokenText).trim().lowercase(Locale.ROOT)
                val found = JarvisUniversalAgent.findMentionedApp(appCtx, lookup)
                if (found != null) {
                    val li = appCtx.packageManager.getLaunchIntentForPackage(found.first)
                    if (li != null) {
                        li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        try { appCtx.startActivity(li) } catch (_: Throwable) {}
                        onReply(reply.ifBlank { "${found.second} khol raha hoon Yogesh." })
                        return
                    }
                }
                if (!onOfflineFallback()) {
                    onReply("Ye app phone mein nahi mila Yogesh.")
                }
            }

            "VISION_READ" -> {
                val q = act.optString("query", spokenText).ifBlank { spokenText }
                val ans = JarvisOnDeviceVisionBrain.analyzeCurrentScreen(appCtx, JarvisHandsService.instance, q)
                onReply(ans)
            }

            "MEMORY_SAVE" -> {
                val note = act.optString("text", spokenText).trim()
                val ok = saveMemoryNote(appCtx, note)
                onReply(
                    if (ok) reply.ifBlank { "Yaad rakh liya hai Yogesh: $note" }
                    else "Note save nahi ho paya."
                )
            }

            "REEL_SCROLL" -> {
                val on = !act.optString("state", "on").equals("off", ignoreCase = true)
                val cmd = if (on) "auto reel scroll on" else "auto reel scroll off"
                if (!JarvisShizukuCommands.tryHandle(appCtx, cmd, onReply)) {
                    onReply(if (on) "Auto reel scroll start nahi ho paya." else "Auto reel scroll band kar diya.")
                }
            }

            "LOCK_SCREEN" -> {
                if (JarvisShizukuHelper.hasPermission()) {
                    JarvisShizukuHelper.exec("input keyevent 26")
                    onReply("Screen lock kar di hai.")
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && JarvisHandsService.instance != null) {
                    JarvisHandsService.instance?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
                    onReply("Screen lock kar di hai.")
                } else {
                    onReply("Screen lock karne ke liye JARVIS Hands ya Shizuku ON rakho.")
                }
            }

            "WEB_SEARCH" -> {
                val q = act.optString("query", spokenText).trim().ifBlank { spokenText }
                onReply(JarvisOnDeviceVisionBrain.searchLiveInternet(appCtx, q))
            }

            "READ_NOTIFS" -> {
                onReply(JarvisNextLevelSuite.readUnreadNotifications(appCtx))
            }

            "NOTIF_REPLY" -> {
                val c = act.optString("contact", "").trim()
                val m = act.optString("message", "").trim()
                onReply(JarvisNextLevelSuite.sendSilentNotificationReply(appCtx, c, m, spokenText))
            }

            "FOCUS_MODE" -> {
                val turnOff = act.optString("state", "on").equals("off", ignoreCase = true)
                val mins = act.optInt("minutes", 45).coerceIn(5, 180)
                val msg = if (turnOff) JarvisNextLevelSuite.disableFocusMode(appCtx)
                else JarvisNextLevelSuite.enableFocusMode(appCtx, mins)
                onReply(msg)
            }

            "MORNING_BRIEFING" -> {
                onReply(JarvisNextLevelSuite.buildMorningBriefing(appCtx))
            }

            "CONTINUOUS_CHAT" -> {
                val enable = !act.optString("state", "on").equals("off", ignoreCase = true)
                JarvisContinuousChat.setEnabled(appCtx, enable)
                onReply(
                    if (enable) "Continuous mode on kar diya hai Yogesh!"
                    else "Continuous mode band kar diya hai Yogesh."
                )
            }

            "AGENT" -> {
                val appName = act.optString("app_name", "").trim()
                val goal = act.optString("goal", spokenText).trim().ifBlank { spokenText }
                if (reply.isNotBlank()) onReply(reply)
                JarvisUniversalAgent.runGoalBlocking(appCtx, appName, goal, onReply)
            }

            else -> {
                onReply(reply.ifBlank { "Samajh gaya Yogesh, ek baar thoda aur clear bolo." })
            }
        }
    }

    private fun toggleTorch(context: Context, on: Boolean): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val mgr = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                val camId = mgr.cameraIdList.firstOrNull { id ->
                    mgr.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                }
                if (camId != null) {
                    mgr.setTorchMode(camId, on)
                    return true
                }
            }
            false
        } catch (_: Throwable) {
            false
        }
    }

    private fun handleVolume(context: Context, action: String, value: Int): String {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            when (action) {
                "mute" -> {
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
                    "Media volume mute kar diya hai Yogesh."
                }
                "max" -> {
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, max, 0)
                    "Volume full kar diya hai Yogesh."
                }
                "set" -> {
                    val pct = value.coerceIn(0, 100)
                    val target = ((pct / 100.0) * max).toInt().coerceIn(0, max)
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                    "Volume $pct percent par set kar diya hai."
                }
                "down" -> {
                    val step = (max / 5).coerceAtLeast(2)
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, (cur - step).coerceAtLeast(0), 0)
                    "Volume kam kar diya hai Yogesh."
                }
                else -> {
                    val step = (max / 5).coerceAtLeast(2)
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, (cur + step).coerceAtMost(max), 0)
                    "Volume badha diya hai Yogesh."
                }
            }
        } catch (_: Throwable) {
            "Volume change nahi ho paya."
        }
    }

    private fun handleMediaControl(context: Context, action: String): String {
        val (keyCode, msg) = when (action) {
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT to "Agla gaana laga diya hai."
            "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS to "Pichhla gaana laga diya hai."
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY to "Play kar diya hai."
            else -> KeyEvent.KEYCODE_MEDIA_PAUSE to "Pause kar diya hai."
        }
        if (JarvisShizukuHelper.hasPermission()) {
            JarvisShizukuHelper.exec("input keyevent $keyCode")
            return msg
        }
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            msg
        } catch (_: Throwable) {
            "Media control kaam nahi kar paya."
        }
    }

    private fun handleBrightness(action: String, value: Int): String {
        if (!JarvisShizukuHelper.hasPermission()) {
            return "Brightness control ke liye Shizuku ON hona chahiye Yogesh."
        }
        val level = when (action) {
            "max" -> 255
            "min" -> 25
            "set" -> ((value.coerceIn(5, 100) / 100.0) * 255.0).toInt().coerceIn(15, 255)
            "down" -> {
                val cur = JarvisShizukuHelper.exec("settings get system screen_brightness")?.trim()?.toIntOrNull() ?: 120
                (cur - 55).coerceAtLeast(15)
            }
            else -> {
                val cur = JarvisShizukuHelper.exec("settings get system screen_brightness")?.trim()?.toIntOrNull() ?: 120
                (cur + 55).coerceAtMost(255)
            }
        }
        JarvisShizukuHelper.exec("settings put system screen_brightness_mode 0; settings put system screen_brightness $level")
        val pct = ((level * 100) / 255).coerceIn(5, 100)
        return "Screen brightness $pct percent kar di hai Yogesh."
    }

    private fun handleSystemToggle(context: Context, target: String, enable: Boolean, onReply: (String) -> Unit) {
        val stateWord = if (enable) "on" else "off"
        when (target) {
            "night_light" -> { JarvisShizukuCommands.tryHandle(context, "night light $stateWord", onReply); return }
            "battery_saver" -> { JarvisShizukuCommands.tryHandle(context, "battery saver $stateWord", onReply); return }
            "gaming_mode" -> { JarvisShizukuCommands.tryHandle(context, "gaming mode $stateWord", onReply); return }
            "deep_doze" -> { JarvisShizukuCommands.tryHandle(context, "deep doze $stateWord", onReply); return }
            "hotspot" -> { JarvisShizukuCommands.tryHandle(context, "hotspot $stateWord karo", onReply); return }
        }
        if (!JarvisShizukuHelper.hasPermission()) {
            onReply("$target $stateWord karne ke liye Shizuku ON hona chahiye Yogesh.")
            return
        }
        when (target) {
            "wifi" -> {
                JarvisShizukuHelper.exec(if (enable) "svc wifi enable" else "svc wifi disable")
                onReply(if (enable) "Wi-Fi on kar diya hai." else "Wi-Fi band kar diya hai.")
            }
            "bluetooth" -> {
                JarvisShizukuHelper.exec(if (enable) "svc bluetooth enable" else "svc bluetooth disable")
                onReply(if (enable) "Bluetooth on kar diya hai." else "Bluetooth band kar diya hai.")
            }
            "data" -> {
                JarvisShizukuHelper.exec(if (enable) "svc data enable" else "svc data disable")
                onReply(if (enable) "Mobile data on kar diya hai." else "Mobile data band kar diya hai.")
            }
            "dnd" -> {
                JarvisShizukuHelper.exec(if (enable) "cmd notification set_dnd on" else "cmd notification set_dnd off")
                onReply(if (enable) "Do Not Disturb on kar diya hai, ab koi disturb nahi karega." else "Do Not Disturb band kar diya hai.")
            }
            else -> onReply("Ye setting abhi support nahi hui hai.")
        }
    }

    private fun setAlarm(context: Context, hour: Int, minute: Int, label: String): String {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            val amPm = if (hour >= 12) "PM" else "AM"
            val h12 = when {
                hour == 0 -> 12
                hour > 12 -> hour - 12
                else -> hour
            }
            val minStr = String.format(Locale.US, "%02d", minute)
            "Alarm set kar diya hai Yogesh: $h12:$minStr $amPm ($label)."
        } catch (_: Throwable) {
            "Alarm set nahi ho paya, Clock app check karo."
        }
    }

    private fun setTimer(context: Context, seconds: Int, label: String): String {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            val mins = seconds / 60
            val rem = seconds % 60
            val dur = when {
                mins > 0 && rem > 0 -> "$mins minute $rem second"
                mins > 0 -> "$mins minute"
                else -> "$rem second"
            }
            "$dur ka timer chalu kar diya hai Yogesh."
        } catch (_: Throwable) {
            "Timer start nahi ho paya."
        }
    }
}
