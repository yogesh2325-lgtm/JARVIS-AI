package com.yogesh.jarvis.features

import android.accessibilityservice.AccessibilityService
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import com.yogesh.jarvis.service.JarvisHandsService
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

object JarvisUniversalToolbox {
    private const val PREFS = "jarvis_ultra_prefs"
    private const val NOTES_KEY = "quick_voice_notes_v1"
    private val mainHandler = Handler(Looper.getMainLooper())

    fun tryHandle(context: Context, spokenText: String, onReply: (String) -> Unit): Boolean {
        val raw = spokenText.trim()
        if (raw.isBlank()) return false
        val q = raw.lowercase(Locale.getDefault())
        val uName = JarvisProfileManager.getUserName(context)

        // 1. Self-Capabilities Overview
        if (listOf("kya kya kar sakte", "kya kar sakte ho", "your features", "tumhare features", "क्या क्या कर सकते").any { q.contains(it) }) {
            onReply("Main tumhara A-to-Z assistant hoon $uName! Koi bhi app kholna, calls/messages/background reply, screen dekhna, screenshot/torch/volume/alarm/Wi-Fi control, live weather, Maps rasta, YouTube/Instagram actions, quick notes, math calculation, routines, talking reminders aur cloud connectors — sab kar sakta hoon!")
            return true
        }

        // 2. Global Accessibility Controls (Screenshot, Back, Home, Recents, Lock, Notifications)
        if (q.contains("screenshot") || q.contains("स्क्रीनशॉट")) {
            val h = JarvisHandsService.instance
            if (h != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                h.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
                onReply("Screenshot le liya hai!")
            } else {
                onReply("Screenshot ke liye Settings mein Autonomous Hands ON karo.")
            }
            return true
        }
        if (q == "back" || q == "back jao" || q == "peeche jao" || q == "वापस जाओ" || q == "बैक जाओ") {
            val ok = JarvisHandsService.instance?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) == true
            onReply(if (ok) "Back kar diya." else "Iske liye Autonomous Hands ON karo.")
            return true
        }
        if (q == "home" || q == "home screen" || q == "home par jao" || q == "होम स्क्रीन") {
            val ok = JarvisHandsService.instance?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) == true
            onReply(if (ok) "Home screen par aa gaye." else "Iske liye Autonomous Hands ON karo.")
            return true
        }
        if (q.contains("recent app") || q.contains("recents") || q.contains("रीसेंट ऐप")) {
            val ok = JarvisHandsService.instance?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS) == true
            onReply(if (ok) "Recent apps khol diye." else "Iske liye Autonomous Hands ON karo.")
            return true
        }
        if (q.contains("notification panel") || q.contains("notifications kholo") || q.contains("नोटिफिकेशन पैनल")) {
            val ok = JarvisHandsService.instance?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS) == true
            onReply(if (ok) "Notification panel khol diya." else "Iske liye Autonomous Hands ON karo.")
            return true
        }
        if (q.contains("screen lock") || q.contains("lock screen") || q.contains("phone lock") || q.contains("स्क्रीन लॉक")) {
            val h = JarvisHandsService.instance
            if (h != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                onReply("Screen lock kar raha hoon.")
                mainHandler.postDelayed({ h.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN) }, 600L)
            } else {
                onReply("Screen lock ke liye Autonomous Hands ON karo.")
            }
            return true
        }

        // 3. Torch / Flashlight ON-OFF
        if (listOf("torch", "flashlight", "flash light", "टॉर्च", "फ्लैशलाइट").any { q.contains(it) }) {
            val turnOn = !listOf("off", "band", "बंद", "bujha").any { q.contains(it) }
            val ok = setTorch(context, turnOn)
            onReply(if (ok) (if (turnOn) "Torch ON kar diya hai!" else "Torch OFF kar diya hai!") else "Torch control available nahi hai.")
            return true
        }

        // 4. Battery & Phone Status
        if (listOf("battery", "बैटरी", "charging", "phone status").any { q.contains(it) } &&
            !q.contains("saver") && !q.contains("setting")
        ) {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            val charging = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) bm?.isCharging == true else false
            val chargeTxt = if (charging) "aur phone charge ho raha hai" else "aur charger disconnected hai"
            val timeStr = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
            onReply(if (pct >= 0) "Battery $pct percent hai $chargeTxt. Abhi $timeStr baj rahe hain." else "Battery info read nahi ho paayi.")
            return true
        }

        // 5. Live Date & Time
        if (listOf("time kya", "kitna baja", "kitne baje", "what time", "टाइम क्या", "कितने बजे").any { q.contains(it) } &&
            !q.contains("alarm") && !q.contains("remind")
        ) {
            val t = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
            onReply("Abhi $t baj rahe hain, $uName.")
            return true
        }
        if (listOf("aaj kya tarikh", "aaj ki date", "what is the date", "today date", "aaj kaun sa din", "आज क्या तारीख", "आज की तारीख").any { q.contains(it) }) {
            val d = SimpleDateFormat("EEEE, dd MMMM yyyy", Locale.getDefault()).format(Date())
            onReply("Aaj $d hai.")
            return true
        }

        // 6. Volume & Sound Controls
        if (listOf("volume", "aawaz", "awaz", "आवाज", "वॉल्यूम", "mute karo", "silent karo", "unmute").any { q.contains(it) } &&
            !q.contains("button") && !q.contains("voice clone")
        ) {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (am != null) {
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                when {
                    listOf("mute", "silent", "zero", "band", "बंद", "म्यूट").any { q.contains(it) } -> {
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, AudioManager.FLAG_SHOW_UI)
                        onReply("Media volume mute kar diya hai.")
                        return true
                    }
                    listOf("full", "max", "100", "फुल").any { q.contains(it) } -> {
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, max, AudioManager.FLAG_SHOW_UI)
                        onReply("Volume full kar diya hai!")
                        return true
                    }
                    listOf("badhao", "up", "tez", "increase", "high", "बढ़ाओ", "तेज").any { q.contains(it) } -> {
                        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, (cur + 3).coerceAtMost(max), AudioManager.FLAG_SHOW_UI)
                        onReply("Volume badha diya hai.")
                        return true
                    }
                    listOf("kam", "down", "low", "decrease", "धीमी", "कम").any { q.contains(it) } -> {
                        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, (cur - 3).coerceAtLeast(0), AudioManager.FLAG_SHOW_UI)
                        onReply("Volume kam kar diya hai.")
                        return true
                    }
                }
            }
        }

        // 7. Quick System Settings Panels (Wi-Fi, Bluetooth, Hotspot, Display, Location)
        if (listOf("wifi", "wi-fi", "वाईफाई", "internet setting").any { q.contains(it) }) {
            val act = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_WIFI_SETTINGS
            launchSafe(context, Intent(act))
            onReply("Wi-Fi aur Internet panel khol diya hai.")
            return true
        }
        if (listOf("bluetooth", "ब्लूटूथ").any { q.contains(it) }) {
            launchSafe(context, Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            onReply("Bluetooth settings khol di hain.")
            return true
        }
        if (listOf("brightness", "display setting", "dark mode setting", "ब्राइटनेस").any { q.contains(it) }) {
            launchSafe(context, Intent(Settings.ACTION_DISPLAY_SETTINGS))
            onReply("Display aur Brightness settings khol di hain.")
            return true
        }
        if (listOf("location setting", "gps setting", "लोकेशन ऑन").any { q.contains(it) }) {
            launchSafe(context, Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            onReply("Location / GPS settings khol di hain.")
            return true
        }
        if (listOf("airplane mode", "flight mode", "एरोप्लेन मोड").any { q.contains(it) }) {
            launchSafe(context, Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS))
            onReply("Airplane mode settings khol di hain.")
            return true
        }

        // 8. Alarm Setter (Native Android Alarm Clock)
        if (listOf("alarm", "अलार्म").any { q.contains(it) } &&
            listOf("lagao", "set", "laga do", "बजे", "am", "pm", "लगाओ").any { q.contains(it) }
        ) {
            val m = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm|baje|बजे)?").find(q)
            if (m != null) {
                var hr = m.groupValues[1].toIntOrNull() ?: 7
                val min = m.groupValues[2].toIntOrNull() ?: 0
                val tag = m.groupValues[3]
                val isPm = tag == "pm" || q.contains("shaam") || q.contains("sham") || q.contains("raat") || q.contains("evening") || q.contains("night")
                val isAm = tag == "am" || q.contains("subah") || q.contains("morning")
                if (isPm && hr in 1..11) hr += 12
                if (isAm && hr == 12) hr = 0
                val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, hr.coerceIn(0, 23))
                    putExtra(AlarmClock.EXTRA_MINUTES, min.coerceIn(0, 59))
                    putExtra(AlarmClock.EXTRA_MESSAGE, "${JarvisProfileManager.getAiName(context)} Alarm")
                    putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                }
                if (launchSafe(context, intent)) {
                    onReply("Alarm set kar diya hai (${String.format("%02d:%02d", hr.coerceIn(0, 23), min.coerceIn(0, 59))})!")
                    return true
                }
            }
        }

        // 9. Camera / Selfie / Video Recorder
        if (listOf("camera kholo", "open camera", "photo khincho", "selfie", "कैमरा खोलो", "सेल्फी").any { q.contains(it) }) {
            launchSafe(context, Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
            onReply("Camera khol diya hai!")
            return true
        }
        if (listOf("video record", "video camera", "वीडियो रिकॉर्ड").any { q.contains(it) }) {
            launchSafe(context, Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA))
            onReply("Video camera khol diya hai!")
            return true
        }

        // 10. Clipboard Reader
        if (listOf("clipboard", "kya copy hai", "copied text", "क्लिपबोर्ड").any { q.contains(it) }) {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val txt = try { cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty() } catch (_: Exception) { "" }
            onReply(if (txt.isNotBlank()) "Clipboard mein ye copy hai: ${txt.take(180)}" else "Clipboard abhi khaali hai.")
            return true
        }

        // 11. Quick Voice Notes (Save / Show / Clear)
        if (listOf("note save", "note likho", "save note", "नोट सेव", "नोट लिखो").any { q.contains(it) }) {
            val note = raw.replace(Regex("(?i).*?(note\\s*save\\s*karo|note\\s*save|note\\s*likho|save\\s*note|नोट\\s*सेव\\s*करो|नोट\\s*लिखो)\\s*(?:ki|:)?\\s*"), "").trim()
            if (note.isNotBlank()) {
                addNote(context, note)
                onReply("Note save kar liya hai: $note")
                return true
            }
        }
        if (listOf("mere notes", "notes dikhao", "show notes", "notes padho", "मेरे नोट्स").any { q.contains(it) }) {
            val notes = getNotes(context)
            onReply(if (notes.isEmpty()) "Abhi koi saved note nahi hai." else "Tumhare ${notes.size} notes hain: ${notes.takeLast(4).joinToString(" | ")}")
            return true
        }
        if (listOf("notes delete", "notes clear", "clear notes").any { q.contains(it) }) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(NOTES_KEY).apply()
            onReply("Saare quick notes clear kar diye hain.")
            return true
        }

        // 12. Live Weather (Free Real-Time wttr.in — No API Key Needed)
        if (listOf("weather", "mausam", "temperature", "मौसम", "तापमान").any { q.contains(it) }) {
            val city = extractPlace(raw, listOf("weather", "mausam", "temperature", "मौसम", "तापमान", "kaisa", "hai", "batao", "aaj", "ka", "ki", "ke", "in", "of", "today", "कैसा", "है", "बताओ", "आज", "का"))
            onReply("Live mausam check kar raha hoon...")
            fetchWeather(city) { ans -> mainHandler.post { onReply(ans) } }
            return true
        }

        // 13. Google Maps Navigation & Nearby Places
        if (listOf("navigate to", "rasta dikhao", "raasta dikhao", "directions to", "nearby", "paas mein", "नजदीकी", "रास्ता दिखाओ").any { q.contains(it) }) {
            val place = extractPlace(raw, listOf("navigate", "to", "rasta", "raasta", "dikhao", "directions", "google", "maps", "map", "par", "ka", "ki", "ke", "mein", "me", "रास्ता", "दिखाओ"))
            if (place.isNotBlank()) {
                val uri = if (q.contains("nearby") || q.contains("paas") || q.contains("नजदीकी")) {
                    Uri.parse("geo:0,0?q=${URLEncoder.encode(place, "UTF-8")}")
                } else {
                    Uri.parse("google.navigation:q=${URLEncoder.encode(place, "UTF-8")}")
                }
                val mapIntent = Intent(Intent.ACTION_VIEW, uri).apply { setPackage("com.google.android.apps.maps") }
                if (!launchSafe(context, mapIntent)) {
                    launchSafe(context, Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/search/?api=1&query=${URLEncoder.encode(place, "UTF-8")}")))
                }
                onReply("$place ke liye Google Maps khol diya hai!")
                return true
            }
        }

        // 14. Shopping / Web Quick Search (Amazon, Flipkart, Google)
        if ((q.contains("amazon") || q.contains("flipkart")) && listOf("search", "dikhao", "dhoondho", "find", "खोजो", "दिखाओ").any { q.contains(it) }) {
            val isFlipkart = q.contains("flipkart")
            val item = extractPlace(raw, listOf("amazon", "flipkart", "par", "pe", "mein", "me", "on", "search", "karo", "dikhao", "dhoondho", "find", "खोजो", "दिखाओ"))
            if (item.isNotBlank()) {
                val url = if (isFlipkart) "https://www.flipkart.com/search?q=${URLEncoder.encode(item, "UTF-8")}"
                else "https://www.amazon.in/s?k=${URLEncoder.encode(item, "UTF-8")}"
                launchSafe(context, Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                onReply("${if (isFlipkart) "Flipkart" else "Amazon"} par '$item' search kar diya hai!")
                return true
            }
        }

        // 15. Instant Fun & Emergency Helpers (Coin Toss, Dice, India Helplines)
        if (listOf("coin toss", "flip a coin", "sikka uchhalo", "टॉस करो", "सिक्का").any { q.contains(it) }) {
            onReply("Sikka uchhala... ${if (Math.random() < 0.5) "HEADS aaya!" else "TAILS aaya!"}")
            return true
        }
        if (listOf("dice roll", "roll a dice", "pasa phenko", "डाइस").any { q.contains(it) }) {
            val n = (1..6).random()
            onReply("Dice roll kiya — number $n aaya!")
            return true
        }
        if (listOf("emergency number", "helpline number", "police number", "ambulance number").any { q.contains(it) }) {
            onReply("India Emergency Helplines: All-in-One 112, Police 100, Ambulance 108, Fire 101, Cyber Crime 1930, Child Helpline 1098.")
            return true
        }

        // 16. Instant Math & Percentage Calculator
        val mathAns = tryEvalMath(q)
        if (mathAns != null) {
            onReply(mathAns)
            return true
        }

        // 17. Universal Installed App Launcher ("<Any App> kholo / open <Any App>")
        val wantsOpen = listOf("open ", "kholo", "khol do", "chalu karo", "launch ", "खोलो", "चालू करो").any { q.contains(it) }
        val isComplexMultiStep = listOf("comment", "message", "msg", "bhejo", "send", "like", "subscribe", "khol kar", "kholkar", "खोलकर", "search", "latest").any { q.contains(it) }
        if (wantsOpen && !isComplexMultiStep) {
            val targetName = raw
                .replace(Regex("(?i)^(?:hey|ok|hi)?\\s*(?:jarvis|jarvish)?\\s*"), "")
                .replace(Regex("(?i)\\b(open|launch|start|app|kholo|khol do|chalu karo|karo|please|mera|meri)\\b"), "")
                .replace("खोलो", "").replace("चालू करो", "").replace("ऐप", "")
                .replace(Regex("\\s+"), " ").trim()
            if (targetName.length >= 2) {
                val launched = tryLaunchInstalledApp(context, targetName)
                if (launched != null) {
                    onReply("$launched khol diya hai!")
                    return true
                }
            }
        }

        return false
    }

    private fun tryLaunchInstalledApp(context: Context, query: String): String? {
        val pm = context.packageManager
        val q = query.lowercase(Locale.getDefault()).trim()
        val aliases = mapOf(
            "insta" to "instagram", "yt" to "youtube", "wa" to "whatsapp",
            "fb" to "facebook", "calc" to "calculator", "gal" to "gallery",
            "playstore" to "play store", "bgmi" to "battlegrounds", "ff" to "free fire"
        )
        val normQ = aliases[q] ?: q
        val apps = try {
            pm.getInstalledApplications(PackageManager.GET_META_DATA)
        } catch (_: Exception) {
            return null
        }

        var bestLabel: String? = null
        var bestPkg: String? = null
        var bestScore = 0

        for (app in apps) {
            if (app.packageName == context.packageName) continue
            if (pm.getLaunchIntentForPackage(app.packageName) == null) continue
            val label = pm.getApplicationLabel(app)?.toString()?.trim().orEmpty()
            val lLow = label.lowercase(Locale.getDefault())
            val pLow = app.packageName.lowercase(Locale.getDefault())
            val score = when {
                lLow == normQ -> 100
                lLow.startsWith(normQ) -> 85
                lLow.contains(normQ) -> 70
                pLow.contains(normQ.replace(" ", "")) && normQ.length >= 4 -> 55
                else -> 0
            }
            if (score > bestScore) {
                bestScore = score
                bestLabel = label
                bestPkg = app.packageName
            }
        }
        if (bestPkg != null && bestScore >= 55) {
            val intent = pm.getLaunchIntentForPackage(bestPkg) ?: return null
            if (launchSafe(context, intent)) return bestLabel ?: query
        }
        return null
    }

    private fun tryEvalMath(q: String): String? {
        // Percentage: "2500 ka 18 percent" or "18% of 2500"
        val pctHi = Regex("(\\d+(?:\\.\\d+)?)\\s*(?:ka|ke|ki|का)\\s*(\\d+(?:\\.\\d+)?)\\s*(?:%|percent|प्रतिशत)").find(q)
        if (pctHi != null) {
            val total = pctHi.groupValues[1].toDoubleOrNull() ?: return null
            val pct = pctHi.groupValues[2].toDoubleOrNull() ?: return null
            val res = (total * pct) / 100.0
            return "${fmtNum(total)} ka ${fmtNum(pct)}% = ${fmtNum(res)} hota hai."
        }
        val pctEn = Regex("(\\d+(?:\\.\\d+)?)\\s*(?:%|percent)\\s*(?:of)\\s*(\\d+(?:\\.\\d+)?)").find(q)
        if (pctEn != null) {
            val pct = pctEn.groupValues[1].toDoubleOrNull() ?: return null
            val total = pctEn.groupValues[2].toDoubleOrNull() ?: return null
            val res = (total * pct) / 100.0
            return "${fmtNum(pct)}% of ${fmtNum(total)} = ${fmtNum(res)}."
        }
        // Square root
        val sq = Regex("(?:square root|vargmool|वर्गमूल)\\s*(?:of|ka)?\\s*(\\d+(?:\\.\\d+)?)").find(q)
        if (sq != null) {
            val n = sq.groupValues[1].toDoubleOrNull() ?: return null
            return "${fmtNum(n)} ka square root ${fmtNum(sqrt(n))} hota hai."
        }
        // Binary arithmetic: "45 * 12", "45 guna 12", "100 plus 250"
        val norm = q
            .replace("plus", "+").replace("jodo", "+").replace("जोड़", "+")
            .replace("minus", "-").replace("ghatao", "-").replace("घटा", "-")
            .replace("multiplied by", "*").replace("multiply", "*").replace("guna", "*").replace("गुना", "*").replace("×", "*").replace(" into ", " * ").replace(" x ", " * ")
            .replace("divided by", "/").replace("divide", "/").replace("bhaag", "/").replace("भाग", "/").replace("÷", "/")
        val m = Regex("(\\d+(?:\\.\\d+)?)\\s*([+\\-*/])\\s*(\\d+(?:\\.\\d+)?)").find(norm) ?: return null
        val a = m.groupValues[1].toDoubleOrNull() ?: return null
        val op = m.groupValues[2]
        val b = m.groupValues[3].toDoubleOrNull() ?: return null
        val res = when (op) {
            "+" -> a + b
            "-" -> a - b
            "*" -> a * b
            "/" -> if (abs(b) < 1e-9) return "Zero se divide nahi ho sakta." else a / b
            else -> return null
        }
        return "${fmtNum(a)} $op ${fmtNum(b)} = ${fmtNum(res)}."
    }

    private fun fmtNum(v: Double): String {
        return if (abs(v - v.toLong().toDouble()) < 1e-6) v.toLong().toString()
        else String.format(Locale.US, "%.2f", v)
    }

    private fun fetchWeather(city: String, onDone: (String) -> Unit) {
        Thread {
            try {
                val path = if (city.isBlank()) "" else URLEncoder.encode(city, "UTF-8")
                val url = URL("https://wttr.in/$path?format=%l:+%C,+Temp+%t,+Humidity+%h")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8000
                    readTimeout = 10000
                    setRequestProperty("User-Agent", "curl/7.81.0")
                }
                if (conn.responseCode in 200..299) {
                    val txt = conn.inputStream.bufferedReader().readText().trim()
                    onDone(if (txt.isNotBlank()) "Live Weather: $txt" else "Mausam ki jaankari nahi mil paayi.")
                } else {
                    onDone("Abhi live weather server busy hai, thodi der baad try karo.")
                }
            } catch (_: Exception) {
                onDone("Internet slow hone ki wajah se live weather nahi aa paaya.")
            }
        }.start()
    }

    private fun extractPlace(raw: String, stopWords: List<String>): String {
        var s = raw.replace(Regex("(?i)^(?:hey|ok|hi)?\\s*(?:jarvis|jarvish)?\\s*"), "")
        for (w in stopWords) {
            s = s.replace(Regex("(?i)\\b${Regex.escape(w)}\\b"), " ")
        }
        return s.replace(Regex("[?.,!]"), " ").replace(Regex("\\s+"), " ").trim()
    }

    private fun setTorch(context: Context, on: Boolean): Boolean {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return false
            val id = cm.cameraIdList.firstOrNull() ?: return false
            cm.setTorchMode(id, on)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun launchSafe(context: Context, intent: Intent): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun getNotes(context: Context): MutableList<String> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(NOTES_KEY, "[]") ?: "[]"
        val list = mutableListOf<String>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) list.add(arr.getString(i))
        } catch (_: Exception) {}
        return list
    }

    private fun addNote(context: Context, text: String) {
        val list = getNotes(context)
        list.add(text)
        val arr = JSONArray()
        list.takeLast(25).forEach { arr.put(it) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(NOTES_KEY, arr.toString()).apply()
    }
}
