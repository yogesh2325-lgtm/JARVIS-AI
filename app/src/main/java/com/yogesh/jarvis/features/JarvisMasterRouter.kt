package com.yogesh.jarvis.features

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

object JarvisMasterRouter {
    private const val BRIDGE_URL = "https://jarvis-cloud-bridge-9hu8.onrender.com/jarvis"
    private const val STUDIO_URL = "https://jarvis-cloud-bridge-9hu8.onrender.com"
    private const val BRIDGE_TOKEN = "yogesh123"
    private const val SCIENCEVERSE_URL = "https://scienceverse-10.onrender.com/"

    fun tryHandle(context: Context, spokenText: String, onReply: (String) -> Unit): Boolean {
        return try {
            tryHandleInternal(context, spokenText, onReply)
        } catch (e: Throwable) {
            onReply("Command chalate waqt chhota error aaya (${e.javaClass.simpleName}). Dobara bolo Yogesh!")
            true
        }
    }

    private fun tryHandleInternal(context: Context, spokenText: String, onReply: (String) -> Unit): Boolean {
        val raw = spokenText.trim()
        if (raw.isEmpty()) return false
        val q = raw.lowercase(Locale.ROOT)

        // Stop Universal Screen Agent if running
        if (JarvisUniversalAgent.handleStopIfRunning(q, onReply)) return true

        // A. Active Missed Call Voice Follow-Up (SIM 1 Direct)
        if (JarvisCallAssistant.hasActiveFollowup(context)) {
            val (cName, cNum) = JarvisCallAssistant.getActiveFollowup(context)
            if (hasAny(q, "haan", "ha ", "han", "yes", "call karo", "kar do", "kardo", "laga do", "wapas call", "हाँ", "कॉल करो")) {
                JarvisCallAssistant.clearActiveFollowup(context)
                val ok = JarvisCallAssistant.placeSim1Call(context, cNum)
                onReply(
                    if (ok) "Theek hai Yogesh, SIM 1 se $cName ko direct call laga raha hoon!"
                    else "Phone call permission allow nahi hai, isliye dial pad khula hai — Settings mein Phone permission allow karo."
                )
                return true
            }
            if (hasAny(q, "rehne do", "rahne do", "nahi", "nhi", "mat karo", "no", "cancel", "chhodo", "रहने दो", "नहीं")) {
                JarvisCallAssistant.clearActiveFollowup(context)
                onReply("Theek hai Yogesh, $cName ko call nahi kar raha hoon.")
                return true
            }
            if (hasAny(q, "busy", "kaam kar", "message bhej", "baat karo", "samjha do")) {
                onReply(JarvisCallAssistant.sendBusyIntroToActive(context))
                return true
            }
        }

        // B. Busy Mode, Call Summary & Background Battery Permission
        if (hasAny(q, "busy mode on", "busy mode chalu", "main kaam kar raha", "me kaam kar rha", "call assistant on", "busy hoon")) {
            JarvisCallAssistant.setBusyMode(context, true)
            onReply("Busy Mode ON kar diya hai Yogesh! Ab missed call par caller ko auto-SMS jayega aur poori summary isi chat mein save hogi.")
            return true
        }
        if (hasAny(q, "busy mode off", "busy mode band", "main free ho", "me free ho", "call assistant off")) {
            JarvisCallAssistant.setBusyMode(context, false)
            onReply("Busy Mode OFF kar diya hai Yogesh! Ab normal Missed Call Unlock Alert chalega.")
            return true
        }
        if (hasAny(q, "call summary", "missed call", "kiska call aaya", "kisne call kiya", "summary dikhao", "call report")) {
            onReply(JarvisCallAssistant.getSummariesFormatted(context))
            return true
        }
        if (hasAny(q, "background permission", "battery optimization", "hands off", "permission fix")) {
            onReply(JarvisCallAssistant.requestIgnoreBatteryOptimizations(context))
            return true
        }

        // C. Chrome Incognito Mode + Auto Search
        if (JarvisIncognitoBrowser.tryHandle(context, raw, onReply)) return true

        // D. YouTube Auto-Commenter
        if (JarvisYouTubeCommenter.tryHandle(context, raw, onReply)) return true

        // E. Smart Camera + Countdown Timer Auto-Photo
        if (JarvisCameraHelper.tryHandle(context, raw, onReply)) return true

        // F. Direct SIM 1 Phone Call
        if (handleDirectSim1Call(context, raw, q, onReply)) return true

        // 0. Crash Report Diagnostic
        if (q.contains("crash report") || q.contains("last crash")) {
            val log = JarvisCrashGuard.getLastCrash(context)
            onReply(if (log.isBlank()) "Koi naya crash record nahi hua hai Yogesh!" else "Last crash log:\n$log")
            return true
        }

        // 1. Video Studio Open & Pro Reel Creation (NEVER YouTube!)
        if ((q.contains("video studio") || q.contains("render studio")) && hasAny(q, "khol", "open", "chalu")) {
            openUrl(context, STUDIO_URL)
            onReply("JARVIS Pro Video Studio khol raha hoon Yogesh!")
            return true
        }
        val hasVidWord = hasAny(q, "video", "reel", "reels", "short", "shorts", "वीडियो", "रील")
        val hasCreateWord = hasAny(q, "bana", "bna", "create", "creat", "make", "generate", "edit", "banake", "बना", "तैयार")
        val hasStatusWord = hasAny(q, "bani kya", "ready hui", "ready hua", "reel status", "video status", "check reel")
        if ((hasVidWord && hasCreateWord) || hasStatusWord) {
            callCloudBridge(raw, "video", onReply)
            return true
        }

        // 2. ScienceVerse + Class 10 NCERT/RBSE Master Tutor
        val wantsScienceVerse = hasAny(q, "scienceverse", "science verse", "meri web", "meri website", "free web")
        val isStudyTopic = hasAny(q, "ncert", "rbse", "class 10", "10th", "dasvi", "कक्षा 10") ||
            (hasAny(q, "science", "vigyan", "विज्ञान", "chapter", "path", "paath", "पाठ") &&
                hasAny(q, "samjha", "samjhao", "explain", "padha", "notes", "important", "समझा", "पढ़ा"))

        if (wantsScienceVerse && !isStudyTopic) {
            openUrl(context, SCIENCEVERSE_URL)
            onReply("ScienceVerse khol raha hoon Yogesh! Password yk2325yk hai.")
            return true
        }
        if (isStudyTopic) {
            if (wantsScienceVerse || hasAny(q, "3d", "model", "website", "web", "khol", "open")) {
                openUrl(context, SCIENCEVERSE_URL)
            }
            callCloudBridge(raw, "tutor", onReply)
            return true
        }

        // 3. Full Phone Hardware & System Controls
        if (handleHardwareAndSystem(context, raw, q, onReply)) return true

        // 4. Dynamic App Launcher
        if (handleAnyAppLaunch(context, q, onReply)) return true

        // 4.5 Universal Human-Like Screen Agent (Spotify, Insta, Flipkart, ANY App)
        if (JarvisUniversalAgent.tryHandle(context, raw, onReply)) return true

        // 5. PC-Level Live Web Research & Latest Info
        val isPhoneAction = hasAny(q, "call", "phone karo", "whatsapp", "msg", "message", "youtube", "screen", "tap", "alarm", "timer", "reminder", "routine")
        val wantsLiveWeb = hasAny(
            q, "news", "khabar", "taza", "latest", "weather", "mausam", "live score", "match score",
            "web se", "internet se", "online search", "research", "detail mein", "puri jankari",
            "kitne ka", "price kya", "aaj ka"
        )
        if (wantsLiveWeb && !isPhoneAction) {
            callCloudBridge(raw, "web_ai", onReply)
            return true
        }

        return false
    }

    private fun handleDirectSim1Call(context: Context, raw: String, q: String, onReply: (String) -> Unit): Boolean {
        val isCallIntent = hasAny(
            q, "call karo", "call lagao", "call laga", "phone karo", "phone lagao",
            "call kar do", "call kardo", "कॉल करो", "कॉल लगाओ", "फोन करो", "फोन लगाओ"
        ) || q.startsWith("call ")
        if (!isCallIntent) return false
        if (hasAny(q, "whatsapp", "video call", "summary", "missed", "assistant", "report", "rec", "record")) return false

        val digitsOnly = raw.filter { it.isDigit() }
        if (digitsOnly.length >= 7) {
            val ok = JarvisCallAssistant.placeSim1Call(context, digitsOnly)
            onReply(
                if (ok) "SIM 1 se $digitsOnly par direct call laga raha hoon Yogesh!"
                else "Phone call permission allow nahi hai, isliye dial pad khula hai — Phone permission Allow kar do."
            )
            return true
        }

        val contactQuery = raw
            .replace(Regex("(?i)\\b(jarvis|please|pls|sim\\s*1|sim1|se|ko|par|pe|call|karo|kar\\s*do|kardo|lagao|laga\\s*do|laga|phone|direct|ek|ak|कॉल|करो|लगाओ|को|फोन|से)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (contactQuery.length < 2) return false

        val found = JarvisCallAssistant.findContactByName(context, contactQuery)
        if (found != null) {
            val (name, num) = found
            val ok = JarvisCallAssistant.placeSim1Call(context, num)
            onReply(
                if (ok) "SIM 1 se $name ko direct call laga raha hoon Yogesh!"
                else "Phone call permission allow nahi hai, isliye $name ka dial pad khula hai — Phone permission Allow karo."
            )
            return true
        }
        return false
    }

    private fun handleHardwareAndSystem(context: Context, raw: String, q: String, onReply: (String) -> Unit): Boolean {
        if (hasAny(q, "torch", "flashlight", "flash light", "टॉर्च", "फ्लैश")) {
            val turnOff = hasAny(q, "off", "band", "बंद", "ऑफ")
            val ok = setTorch(context, !turnOff)
            onReply(if (ok) (if (turnOff) "Flashlight band kar di hai." else "Flashlight on kar di hai.") else "Flashlight control nahi ho payi.")
            return true
        }

        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (audio != null) {
            if (hasAny(q, "full volume", "volume full", "awaz full", "volume 100")) {
                try {
                    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, max, AudioManager.FLAG_SHOW_UI)
                    onReply("Volume full kar diya hai.")
                } catch (_: Throwable) {
                    openSoundPanel(context); onReply("Volume panel khol diya hai.")
                }
                return true
            }
            if (hasAny(q, "volume up", "volume badha", "awaz badha", "sound badha")) {
                try {
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    onReply("Volume badha diya hai.")
                } catch (_: Throwable) {}
                return true
            }
            if (hasAny(q, "volume down", "volume kam", "awaz kam", "sound kam")) {
                try {
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    onReply("Volume kam kar diya hai.")
                } catch (_: Throwable) {}
                return true
            }
            if (hasAny(q, "silent mode", "phone silent", "mute karo", "साइलेंट")) {
                try {
                    audio.ringerMode = AudioManager.RINGER_MODE_SILENT
                    onReply("Phone silent mode par kar diya hai.")
                } catch (_: Throwable) {
                    openSoundPanel(context); onReply("Sound panel khol diya hai, yahan se silent kar lo.")
                }
                return true
            }
            if (hasAny(q, "vibrate mode", "vibrate karo")) {
                try {
                    audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE
                    onReply("Phone vibrate mode par kar diya hai.")
                } catch (_: Throwable) {
                    openSoundPanel(context); onReply("Sound settings khol di hain.")
                }
                return true
            }
            if (hasAny(q, "ring mode", "normal mode", "unmute")) {
                try {
                    audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
                    onReply("Phone normal ring mode par kar diya hai.")
                } catch (_: Throwable) {
                    openSoundPanel(context); onReply("Sound settings khol di hain.")
                }
                return true
            }
        }

        if (hasAny(q, "battery kitni", "battery status", "battery check", "बैटरी")) {
            val bm = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val lvl = bm?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = bm?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            val status = bm?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val pct = if (lvl >= 0 && scale > 0) (lvl * 100) / scale else -1
            val chg = if (status == BatteryManager.BATTERY_STATUS_CHARGING) " aur phone charge ho raha hai" else ""
            onReply(if (pct >= 0) "Phone ki battery abhi $pct percent hai$chg." else "Battery level check nahi ho paya.")
            return true
        }
        if (hasAny(q, "storage kitna", "storage check", "memory kitni", "space kitna")) {
            val stat = StatFs(Environment.getDataDirectory().path)
            val freeGb = stat.availableBytes / (1024.0 * 1024.0 * 1024.0)
            val totalGb = stat.totalBytes / (1024.0 * 1024.0 * 1024.0)
            onReply(String.format(Locale.US, "Phone mein %.1f GB storage khali hai (total %.1f GB mein se).", freeGb, totalGb))
            return true
        }
        if (hasAny(q, "time kya", "samay kya", "kitne baje", "what time", "टाइम क्या")) {
            val t = SimpleDateFormat("hh:mm a", Locale.US).format(Date())
            onReply("Abhi $t baj rahe hain.")
            return true
        }
        if (hasAny(q, "aaj ki tarikh", "date kya", "aaj kya din", "today date", "तारीख")) {
            val d = SimpleDateFormat("EEEE, dd MMMM yyyy", Locale.US).format(Date())
            onReply("Aaj $d hai.")
            return true
        }

        if (q.contains("alarm") || q.contains("अलार्म")) {
            val m = Regex("(\\d{1,2})(?::(\\d{2}))?").find(q)
            if (m != null) {
                var hr = m.groupValues[1].toIntOrNull() ?: 7
                val min = m.groupValues[2].toIntOrNull() ?: 0
                if (hasAny(q, "pm", "shaam", "raat", "dopahar") && hr in 1..11) hr += 12
                if (hasAny(q, "am", "subah") && hr == 12) hr = 0
                val i = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, hr.coerceIn(0, 23))
                    putExtra(AlarmClock.EXTRA_MINUTES, min.coerceIn(0, 59))
                    putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                safeStart(context, i)
                onReply(String.format(Locale.US, "%02d:%02d ka alarm set kar raha hoon.", hr.coerceIn(0, 23), min.coerceIn(0, 59)))
                return true
            }
        }
        if (q.contains("timer") || q.contains("टाइमर")) {
            val m = Regex("(\\d+)").find(q)
            if (m != null) {
                val num = m.groupValues[1].toIntOrNull() ?: 1
                val secs = if (hasAny(q, "sec", "second", "सेकंड")) num else num * 60
                val i = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                    putExtra(AlarmClock.EXTRA_LENGTH, secs)
                    putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                safeStart(context, i)
                onReply("$num ${if (hasAny(q, "sec", "second")) "second" else "minute"} ka timer shuru kar raha hoon.")
                return true
            }
        }

        if (hasAny(q, "video record", "recording shuru", "video shoot")) {
            safeStart(context, Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            onReply("Video camera khol raha hoon.")
            return true
        }

        if (hasAny(q, "rasta dikhao", "navigate to", "directions to", "maps par", "nearest ")) {
            val dest = raw.replace(Regex("(?i)(rasta dikhao|navigate to|directions to|maps par|ka rasta|dikhao|jarvis)"), "").trim()
            if (dest.isNotEmpty()) {
                val uri = Uri.parse("geo:0,0?q=" + URLEncoder.encode(dest, "UTF-8"))
                safeStart(context, Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                onReply("Google Maps par $dest ka rasta khol raha hoon.")
                return true
            }
        }

        val settingsIntent: Pair<String, Intent>? = when {
            hasAny(q, "wifi", "wi-fi", "वाईफाई") && hasAny(q, "on", "off", "khol", "open", "band", "chalu", "setting") ->
                "Wi-Fi panel" to (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY) else Intent(Settings.ACTION_WIFI_SETTINGS))
            hasAny(q, "bluetooth", "ब्लूटूथ") && hasAny(q, "on", "off", "khol", "open", "band", "chalu", "setting") ->
                "Bluetooth settings" to Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            hasAny(q, "hotspot", "mobile data", "internet setting") ->
                "Network settings" to (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY) else Intent(Settings.ACTION_WIRELESS_SETTINGS))
            hasAny(q, "brightness", "display setting", "रोशनी") ->
                "Display settings" to Intent(Settings.ACTION_DISPLAY_SETTINGS)
            hasAny(q, "location", "gps") && hasAny(q, "on", "off", "khol", "open", "setting") ->
                "Location settings" to Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            hasAny(q, "airplane", "flight mode") ->
                "Airplane mode settings" to Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)
            hasAny(q, "phone setting", "settings kholo", "setting kholo", "open settings") ->
                "Phone Settings" to Intent(Settings.ACTION_SETTINGS)
            else -> null
        }
        if (settingsIntent != null) {
            safeStart(context, settingsIntent.second.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            onReply("${settingsIntent.first} khol raha hoon.")
            return true
        }

        return false
    }

    private fun handleAnyAppLaunch(context: Context, q: String, onReply: (String) -> Unit): Boolean {
        if (!hasAny(q, "kholo", "khol do", "open ", "launch ", "chalu karo", "खोलो")) return false
        if (hasAny(q, "search", "chalao", "play", "message", "msg", "bhejo", "call", "par ", "pe ", "comment", "incognito", "photo", "selfie", "karke", "baad")) return false

        val target = q
            .replace(Regex("(?i)\\b(jarvis|please|pls|app|application|kholo|khol do|khol|open|launch|chalu karo|karo|खोलो)\\b"), " ")
            .replace(Regex("\\s+"), " ").trim()
        if (target.length < 2) return false

        val aliases = mapOf(
            "ff" to "free fire", "insta" to "instagram", "yt" to "youtube",
            "wp" to "whatsapp", "calc" to "calculator", "gallery" to "album",
            "playstore" to "play store", "browser" to "chrome", "mail" to "gmail"
        )
        val searchName = aliases[target] ?: target

        try {
            val pm = context.packageManager
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
            val apps = pm.queryIntentActivities(mainIntent, 0)
            var bestPkg: String? = null
            var bestLabel: String? = null

            for (ri in apps) {
                val label = ri.loadLabel(pm).toString()
                val lowLabel = label.lowercase(Locale.ROOT)
                val pkg = ri.activityInfo.packageName
                if (lowLabel == searchName || lowLabel == target) {
                    bestPkg = pkg; bestLabel = label; break
                }
                if (bestPkg == null && (lowLabel.contains(searchName) || lowLabel.contains(target) || pkg.lowercase(Locale.ROOT).contains(searchName.replace(" ", "")))) {
                    bestPkg = pkg; bestLabel = label
                }
            }
            if (bestPkg != null) {
                val launch = pm.getLaunchIntentForPackage(bestPkg)
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    safeStart(context, launch)
                    onReply("$bestLabel khol raha hoon.")
                    return true
                }
            }
        } catch (_: Throwable) {}
        return false
    }

    private fun callCloudBridge(command: String, mode: String, onReply: (String) -> Unit) {
        thread(start = true) {
            var lastErr = ""
            for (attempt in 1..2) {
                try {
                    val conn = (URL(BRIDGE_URL).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 40000
                        readTimeout = 55000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json")
                        setRequestProperty("X-Jarvis-Token", BRIDGE_TOKEN)
                    }
                    val payload = JSONObject()
                        .put("token", BRIDGE_TOKEN)
                        .put("command", command)
                        .put("mode", mode)
                        .toString()
                    conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

                    val code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val body = if (stream != null) BufferedReader(InputStreamReader(stream)).use { it.readText() } else ""

                    if (code in 200..299 && body.trim().startsWith("{")) {
                        val replyText = JSONObject(body).optString("reply", "").trim()
                        if (replyText.isNotBlank()) {
                            onReply(replyText)
                            return@thread
                        }
                    }
                    lastErr = "HTTP $code"
                } catch (e: Throwable) {
                    lastErr = e.message?.take(45) ?: "Network error"
                }
                if (attempt == 1) {
                    try { Thread.sleep(3000) } catch (_: Throwable) {}
                }
            }
            onReply("Cloud server abhi sleep se wake ho raha hai ($lastErr). 10 second baad dobara bolo!")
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

    private fun openSoundPanel(context: Context) {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_VOLUME)
        } else {
            Intent(Settings.ACTION_SOUND_SETTINGS)
        }
        safeStart(context, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun openUrl(context: Context, url: String) {
        safeStart(context, Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun safeStart(context: Context, intent: Intent) {
        try { context.startActivity(intent) } catch (_: Throwable) {}
    }

    private fun hasAny(text: String, vararg keys: String): Boolean = keys.any { text.contains(it) }
}
