package com.yogesh.jarvis.features

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object JarvisMegaBrain {
    private const val MODEL = "gemini-2.5-flash"
    private const val MEM_PREFS = "jarvis_memory_vault"
    private const val KEY_NOTES = "saved_notes_json"
    private const val KEY_FROZEN = "frozen_packages_csv"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ON_RX = Regex("\\b(on|chalu|enable|start|laga|lagao|jalao|jala|kholo)\\b")
    private val OFF_RX = Regex("\\b(off|band|disable|stop|hata|hatao|bujhao|close)\\b")

    private val APP_ALIASES = mapOf(
        "whatsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
        "watsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
        "instagram" to listOf("com.instagram.android"),
        "insta" to listOf("com.instagram.android"),
        "youtube" to listOf("com.google.android.youtube"),
        "spotify" to listOf("com.spotify.music"),
        "chrome" to listOf("com.android.chrome"),
        "termux" to listOf("com.termux"),
        "shizuku" to listOf("moe.shizuku.privileged.api"),
        "telegram" to listOf("org.telegram.messenger"),
        "snapchat" to listOf("com.snapchat.android"),
        "facebook" to listOf("com.facebook.katana"),
        "gmail" to listOf("com.google.android.gm"),
        "maps" to listOf("com.google.android.apps.maps"),
        "settings" to listOf("com.android.settings"),
        "play store" to listOf("com.android.vending"),
        "calculator" to listOf("com.google.android.calculator", "com.android.calculator2", "com.miui.calculator"),
        "camera" to listOf("com.android.camera", "com.google.android.GoogleCamera", "com.sec.android.app.camera"),
        "bgmi" to listOf("com.pubg.imobile"),
        "free fire" to listOf("com.dts.freefiremax", "com.dts.freefireth")
    )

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
                onReply("Shizuku connect nahi hai, ek baar Shizuku app mein Start daba kar JARVIS ko ON karo.")
                return@Thread
            }
            val msg = try { block() } catch (_: Throwable) { "Command chalane mein dikkat aayi." }
            onReply(msg)
        }.start()
    }

    fun tryHandleFast(context: Context?, rawQuery: String, onReply: (String) -> Unit): Boolean {
        val q = rawQuery.lowercase(Locale.ROOT).trim()
        if (q.isEmpty()) return false

        // 1. MASTER ON / OFF (Mummy Mode)
        if (hasAny(q, "mummy mode off", "mom mode off", "jarvis on", "jarvis chalu", "jarvis start")) {
            if (context != null) {
                JarvisMasterControl.setEnabled(context, true)
                onReply("JARVIS wapas ON ho gaya hai.")
            }
            return true
        }
        if (hasAny(q, "mummy mode", "mom mode", "jarvis off", "jarvis band", "jarvis sleep", "normal phone mode")) {
            if (context != null) {
                onReply("Theek hai, JARVIS ko poori tarah OFF kar raha hoon. Ab phone normal chalega.")
                mainHandler.postDelayed({ JarvisMasterControl.setEnabled(context, false) }, 2200L)
            }
            return true
        }

        // 2. PERSONAL MEMORY VAULT
        if (hasAny(q, "yaad rakhna", "yaad rakh lo", "yaad rakho", "remember that", "remember my", "note kar lo", "note save karo")) {
            val note = rawQuery
                .replace(Regex("(?i).*?\\b(yaad\\s+rakhna|yaad\\s+rakh\\s+lo|yaad\\s+rakho|remember\\s+that|remember|note\\s+kar\\s+lo|note\\s+save\\s+karo)\\b\\s*(ki)?\\s*"), "")
                .trim()
            if (note.length >= 2 && context != null) {
                saveMemoryNote(context, note)
                onReply("Save kar liya: $note")
                return true
            }
        }
        if (hasAny(q, "memory clear", "notes delete", "sab bhool jao", "memory delete")) {
            if (context != null) {
                clearMemoryNotes(context)
                onReply("Saari saved memory notes clear kar di hain.")
                return true
            }
        }
        if (hasAny(q, "kya yaad", "meri memory", "mere notes", "saved notes", "memory dikhao", "memory batao", "kya note kiya")) {
            if (context != null) {
                val notes = loadMemoryNotes(context)
                if (notes.isEmpty()) {
                    onReply("Abhi koi personal note save nahi hai. Bolo 'yaad rakhna...' toh main save kar lunga.")
                } else {
                    onReply("Tumhari saved memory mein ${notes.size} baatein hain: " + notes.takeLast(5).joinToString(". "))
                }
                return true
            }
        }

        // 3. SYSTEM-WIDE AD-BLOCKER (Shizuku Private DNS)
        if (hasAny(q, "ad blocker", "adblocker", "ad block", "adblock", "private dns", "ads band", "add band")) {
            val disable = OFF_RX.containsMatchIn(q) && !ON_RX.containsMatchIn(q)
            runShizukuBg(onReply) {
                if (disable) {
                    JarvisShizukuHelper.exec("settings put global private_dns_mode opportunistic")
                    "System-wide Ad-Blocker DNS band kar diya hai."
                } else {
                    JarvisShizukuHelper.exec(
                        "settings put global private_dns_mode hostname; " +
                            "settings put global private_dns_specifier dns.adguard-dns.com"
                    )
                    "System-wide Ad-Blocker DNS on kar diya hai. Ab apps aur browser mein ads block honge."
                }
            }
            return true
        }

        // 4. DISTRACTION APP FREEZE / UNFREEZE
        if (hasAny(q, "unfreeze", "unhide", "apps wapas", "app wapas")) {
            runShizukuBg(onReply) { unfreezeApps(context, q) }
            return true
        }
        if (hasAny(q, "freeze", "app hide", "distraction band")) {
            runShizukuBg(onReply) { freezeApps(context, q) }
            return true
        }

        // 5. NATIVE FLASHLIGHT / TORCH
        if (hasAny(q, "flashlight", "flash light", "torch", "light jalao", "light jala", "light band", "light off")) {
            val enable = !(OFF_RX.containsMatchIn(q) && !ON_RX.containsMatchIn(q))
            runBg(onReply) { setTorch(context, enable) }
            return true
        }

        // 6. RELATIVE & PRECISE VOLUME / BRIGHTNESS
        if (hasAny(q, "volume", "awaz", "aawaz", "sound") &&
            hasAny(q, "badhao", "zyada", "tez", "up", "full", "kam", "low", "down", "mute", "chup", "percent", "%")
        ) {
            runBg(onReply) { adjustSmartVolume(context, q) }
            return true
        }
        if (hasAny(q, "brightness", "roshni") &&
            hasAny(q, "badhao", "zyada", "full", "tez", "kam", "low", "dim") &&
            !Regex("\\b\\d{1,3}\\b").containsMatchIn(q)
        ) {
            val target = when {
                hasAny(q, "full", "100") -> 100
                hasAny(q, "badhao", "zyada", "tez") -> 80
                hasAny(q, "dim") -> 10
                else -> 25
            }
            runShizukuBg(onReply) {
                JarvisShizukuHelper.setBrightness(target)
                "Brightness $target percent set kar di hai."
            }
            return true
        }

        // 7. CLIPBOARD READER & AI TRANSLATOR
        if (hasAny(q, "clipboard", "kya copy kiya", "copy text")) {
            val wantTranslate = hasAny(q, "translate", "hindi", "english", "matlab")
            runBg(onReply) {
                val clip = readClipboard(context)
                if (clip.isBlank()) {
                    "Clipboard abhi khaali hai."
                } else if (wantTranslate) {
                    val tr = askGeminiText(context, "Translate this cleanly into simple natural Hindi/Hinglish in 2 short sentences: $clip")
                    tr ?: "Clipboard mein likha hai: $clip"
                } else {
                    "Clipboard mein likha hai: ${clip.take(240)}"
                }
            }
            return true
        }

        // 8. PC-STYLE FILE FINDER
        if (hasAny(q, "latest pdf", "latest file", "downloads mein", "download mein", "file dhundho", "pdf kholo", "file kholo")) {
            runShizukuBg(onReply) { findOrOpenFile(q) }
            return true
        }

        // 9. UNIVERSAL APP LAUNCHER & CLOSER
        if (hasAny(q, "kholo", "khol do", "open ", "launch ") &&
            !hasAny(q, "search", "play", "chalao", "bhejo", "send", "msg", "message", "notification", "screen", "pdf", "file")
        ) {
            val appQuery = extractAppTarget(q)
            val pkg = resolveInstalledPackage(context, appQuery)
            if (pkg != null) {
                runBg(onReply) { launchPackage(context, pkg, appQuery) }
                return true
            }
        }
        if (hasAny(q, "band karo", "close karo", "force stop", "kill ") &&
            !hasAny(q, "wifi", "wi-fi", "data", "bluetooth", "gps", "location", "dnd", "dark", "light", "rotate", "torch", "flash", "alarm", "record", "scroll", "mic", "saver", "mode", "jarvis", "dns", "ad")
        ) {
            val appQuery = extractAppTarget(q)
            val pkg = resolveInstalledPackage(context, appQuery)
            if (pkg != null) {
                runShizukuBg(onReply) {
                    JarvisShizukuHelper.forceStopApp(pkg)
                    "$appQuery ko force-stop kar diya hai."
                }
                return true
            }
        }

        return false
    }

    fun tryHandleAiMultiTool(context: Context?, rawQuery: String, onReply: (String) -> Unit): Boolean {
        val q = rawQuery.lowercase(Locale.ROOT).trim()
        if (q.length < 5) return false

        val hasDeviceHint = hasAny(
            q, "wifi", "wi-fi", "mobile data", "net band", "net chalu", "bluetooth",
            "brightness", "roshni", "volume", "awaz", "dark mode", "light mode", "dnd",
            "silent", "vibrate", "gps", "location", "airplane", "flight mode",
            "battery", "ram", "garam", "heat", "hang", "slow", "torch", "flashlight",
            "rotate", "screen lock", "adblock", "private dns", "freeze", "unfreeze"
        )
        if (!hasDeviceHint) return false

        Thread {
            val reply = executeViaGeminiToolRouter(context, rawQuery)
            onReply(reply)
        }.start()
        return true
    }

    private fun executeViaGeminiToolRouter(context: Context?, rawQuery: String): String {
        val prompt = """
            You are JARVIS, an Android Shizuku automation brain for Yogesh (reply in short natural Hinglish).
            Convert the user's phone request into JSON with zero markdown:
            {"reply":"short Hinglish confirmation","actions":[{"tool":"<name>","val":"<value>"}]}
            Allowed tools:
            - wifi: "on"|"off"
            - mobile_data: "on"|"off"
            - bluetooth: "on"|"off"
            - dark_mode: "on"|"off"
            - dnd: "on"|"off"
            - auto_rotate: "on"|"off"
            - brightness: "0".."100"
            - volume: "0".."100"
            - ringer: "silent"|"vibrate"|"normal"
            - flashlight: "on"|"off"
            - battery_saver: "on"|"off"
            - clean_ram: "now"
            - adblock_dns: "on"|"off"
            - turbo_speed: "on"|"off"
            - reading_mode: "on"|"off"
            - gps: "on"|"off"
            - airplane: "on"|"off"
            - lock_screen: "now"
            If no tool applies, return {"reply":"short helpful Hinglish answer","actions":[]}.
            User: "$rawQuery"
        """.trimIndent()

        val raw = askGeminiText(context, prompt) ?: return "Samajh nahi aaya, ek baar clear bolo."
        val jsonStr = Regex("\\{[\\s\\S]*\\}").find(raw)?.value ?: return raw
        return try {
            val obj = JSONObject(jsonStr)
            val reply = obj.optString("reply", "Done.").trim()
            val actions = obj.optJSONArray("actions")
            if (actions != null && actions.length() > 0) {
                for (i in 0 until actions.length()) {
                    val a = actions.optJSONObject(i) ?: continue
                    runSingleTool(context, a.optString("tool", ""), a.optString("val", ""))
                }
            }
            reply.ifBlank { "Kaam kar diya hai." }
        } catch (_: Throwable) {
            "Command process karne mein dikkat aayi."
        }
    }

    private fun runSingleTool(context: Context?, tool: String, value: String) {
        val v = value.lowercase(Locale.ROOT).trim()
        val on = v in setOf("on", "true", "1", "enable", "yes")
        val hasShizuku = JarvisShizukuHelper.hasPermission()
        when (tool.lowercase(Locale.ROOT)) {
            "wifi" -> if (hasShizuku) JarvisShizukuHelper.setWifi(on)
            "mobile_data" -> if (hasShizuku) JarvisShizukuHelper.exec(if (on) "svc data enable" else "svc data disable")
            "bluetooth" -> if (hasShizuku) JarvisShizukuHelper.setBluetooth(on)
            "dark_mode" -> if (hasShizuku) JarvisShizukuHelper.setDarkMode(on)
            "dnd" -> if (hasShizuku) JarvisShizukuHelper.setDnd(on)
            "auto_rotate" -> if (hasShizuku) JarvisShizukuHelper.setAutoRotate(on)
            "brightness" -> if (hasShizuku) v.toIntOrNull()?.let { JarvisShizukuHelper.setBrightness(it.coerceIn(1, 100)) }
            "volume" -> v.toIntOrNull()?.let { setMediaVolumePct(context, it.coerceIn(0, 100)) }
            "ringer" -> setRinger(context, v)
            "flashlight" -> setTorch(context, on)
            "battery_saver" -> if (hasShizuku) JarvisShizukuHelper.exec("settings put global low_power ${if (on) 1 else 0}")
            "clean_ram" -> if (hasShizuku) JarvisShizukuHelper.clearBackgroundRam()
            "adblock_dns" -> if (hasShizuku) {
                if (on) JarvisShizukuHelper.exec("settings put global private_dns_mode hostname; settings put global private_dns_specifier dns.adguard-dns.com")
                else JarvisShizukuHelper.exec("settings put global private_dns_mode opportunistic")
            }
            "turbo_speed" -> if (hasShizuku) {
                val sc = if (on) "0.5" else "1.0"
                JarvisShizukuHelper.exec("settings put global window_animation_scale $sc; settings put global transition_animation_scale $sc; settings put global animator_duration_scale $sc")
            }
            "reading_mode" -> if (hasShizuku) {
                if (on) JarvisShizukuHelper.exec("settings put secure accessibility_display_daltonizer_enabled 1; settings put secure accessibility_display_daltonizer 0")
                else JarvisShizukuHelper.exec("settings put secure accessibility_display_daltonizer_enabled 0")
            }
            "gps" -> if (hasShizuku) JarvisShizukuHelper.exec("cmd location set-location-enabled $on || settings put secure location_mode ${if (on) 3 else 0}")
            "airplane" -> if (hasShizuku) JarvisShizukuHelper.exec("cmd connectivity airplane-mode ${if (on) "enable" else "disable"}")
            "lock_screen" -> if (hasShizuku) JarvisShizukuHelper.exec("input keyevent 26")
        }
    }

    private fun saveMemoryNote(context: Context, note: String) {
        val list = loadMemoryNotes(context).toMutableList()
        list.add(note)
        val arr = JSONArray()
        list.takeLast(30).forEach { arr.put(it) }
        context.getSharedPreferences(MEM_PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_NOTES, arr.toString()).apply()
    }

    private fun loadMemoryNotes(context: Context): List<String> {
        val raw = context.getSharedPreferences(MEM_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_NOTES, "[]") ?: "[]"
        val out = mutableListOf<String>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim()
                if (s.isNotEmpty()) out.add(s)
            }
        } catch (_: Throwable) {}
        return out
    }

    private fun clearMemoryNotes(context: Context) {
        context.getSharedPreferences(MEM_PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_NOTES, "[]").apply()
    }

    private fun freezeApps(context: Context?, q: String): String {
        val targets = mutableListOf<String>()
        if (hasAny(q, "distraction", "social", "games", "sabhi", "all")) {
            targets.addAll(listOf("com.instagram.android", "com.snapchat.android", "com.facebook.katana", "com.pubg.imobile", "com.dts.freefiremax"))
        } else {
            val appName = extractAppTarget(q)
            resolveInstalledPackage(context, appName)?.let { targets.add(it) }
        }
        val safeTargets = targets.filter { it != "com.yogesh.jarvis" && it != "moe.shizuku.privileged.api" && it != "com.android.settings" }
        if (safeTargets.isEmpty()) return "Kaunsa app freeze karna hai uska naam bolo, jaise 'Instagram freeze karo'."

        val frozenNow = mutableSetOf<String>()
        if (context != null) {
            val prev = context.getSharedPreferences(MEM_PREFS, Context.MODE_PRIVATE).getString(KEY_FROZEN, "") ?: ""
            prev.split(",").filter { it.isNotBlank() }.forEach { frozenNow.add(it) }
        }
        var count = 0
        for (pkg in safeTargets) {
            if (JarvisShizukuHelper.exec("pm disable-user --user 0 $pkg") != null) {
                frozenNow.add(pkg)
                count++
            }
        }
        if (context != null) {
            context.getSharedPreferences(MEM_PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_FROZEN, frozenNow.joinToString(",")).apply()
        }
        return if (count > 0) "$count app freeze kar diye hain. Wapas laane ke liye bolo 'apps unfreeze karo'."
        else "App freeze nahi ho paya."
    }

    private fun unfreezeApps(context: Context?, q: String): String {
        val saved = if (context != null) {
            (context.getSharedPreferences(MEM_PREFS, Context.MODE_PRIVATE).getString(KEY_FROZEN, "") ?: "")
                .split(",").filter { it.isNotBlank() }.toMutableSet()
        } else mutableSetOf()

        val targets = mutableListOf<String>()
        if (hasAny(q, "all", "sab", "saare", "apps")) {
            targets.addAll(saved)
            if (targets.isEmpty()) {
                targets.addAll(listOf("com.instagram.android", "com.snapchat.android", "com.facebook.katana", "com.pubg.imobile", "com.dts.freefiremax"))
            }
        } else {
            val appName = extractAppTarget(q)
            APP_ALIASES[appName]?.let { targets.addAll(it) }
            if (targets.isEmpty()) targets.addAll(saved.filter { it.contains(appName, ignoreCase = true) })
            if (targets.isEmpty()) targets.addAll(saved)
        }
        if (targets.isEmpty()) return "Koi frozen app nahi mila."

        var count = 0
        for (pkg in targets.distinct()) {
            if (JarvisShizukuHelper.exec("pm enable $pkg") != null) {
                saved.remove(pkg)
                count++
            }
        }
        if (context != null) {
            context.getSharedPreferences(MEM_PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_FROZEN, saved.joinToString(",")).apply()
        }
        return if (count > 0) "$count app wapas unfreeze kar diye hain." else "Unfreeze nahi ho paya."
    }

    private fun setTorch(context: Context?, enable: Boolean): String {
        if (context != null) {
            try {
                val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                for (id in cm.cameraIdList) {
                    val hasFlash = cm.getCameraCharacteristics(id)
                        .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                    if (hasFlash) {
                        cm.setTorchMode(id, enable)
                        return if (enable) "Flashlight jal gayi hai." else "Flashlight band kar di hai."
                    }
                }
            } catch (_: Throwable) {}
        }
        return "Flashlight control nahi ho paya."
    }

    private fun setMediaVolumePct(context: Context?, pct: Int) {
        if (context == null) return
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val target = ((pct.coerceIn(0, 100) * max) / 100.0).toInt().coerceIn(0, max)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
        } catch (_: Throwable) {}
    }

    private fun setRinger(context: Context?, mode: String) {
        if (context == null) return
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.ringerMode = when (mode) {
                "silent" -> AudioManager.RINGER_MODE_SILENT
                "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
                else -> AudioManager.RINGER_MODE_NORMAL
            }
        } catch (_: Throwable) {}
    }

    private fun adjustSmartVolume(context: Context?, q: String): String {
        if (context == null) return "Volume change nahi ho paya."
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val num = Regex("\\b(\\d{1,3})\\b").find(q)?.groupValues?.get(1)?.toIntOrNull()
            val target = when {
                num != null -> ((num.coerceIn(0, 100) * max) / 100.0).toInt()
                hasAny(q, "mute", "zero", "chup") -> 0
                hasAny(q, "full", "max") -> max
                hasAny(q, "badhao", "zyada", "tez", "up") -> (cur + (max / 5).coerceAtLeast(2)).coerceAtMost(max)
                else -> (cur - (max / 5).coerceAtLeast(2)).coerceAtLeast(0)
            }
            am.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
            val pct = (target * 100) / max
            "Volume $pct percent set kar diya hai."
        } catch (_: Throwable) {
            "Volume change nahi ho paya."
        }
    }

    private fun readClipboard(context: Context?): String {
        if (context == null) return ""
        var text = ""
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                text = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim() ?: ""
            } catch (_: Throwable) {}
            latch.countDown()
        }
        try { latch.await(1500, TimeUnit.MILLISECONDS) } catch (_: Throwable) {}
        return text
    }

    private fun findOrOpenFile(q: String): String {
        val wantPdf = q.contains("pdf")
        val cmd = if (wantPdf) {
            "ls -t /sdcard/Download/*.pdf /sdcard/Documents/*.pdf 2>/dev/null | head -n 5"
        } else {
            "ls -t /sdcard/Download/* 2>/dev/null | head -n 5"
        }
        val out = JarvisShizukuHelper.exec(cmd)?.trim() ?: ""
        val files = out.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (files.isEmpty()) return "Downloads folder mein koi matching file nahi mili."

        val latest = files.first()
        val shortName = latest.substringAfterLast('/')
        if (hasAny(q, "kholo", "open")) {
            val mime = if (latest.endsWith(".pdf", true)) "application/pdf" else "*/*"
            val res = JarvisShizukuHelper.exec("am start -a android.intent.action.VIEW -d ${shQuote("file://$latest")} -t ${shQuote(mime)}") ?: ""
            if (res.contains("Error", ignoreCase = true)) {
                JarvisShizukuHelper.exec("am start -a android.intent.action.VIEW_DOWNLOADS")
                return "Latest file $shortName mili hai, Downloads folder khol diya hai."
            }
            return "Latest file $shortName khol di hai."
        }
        val names = files.take(3).map { it.substringAfterLast('/') }
        return "Latest files hain: " + names.joinToString(", ")
    }

    private fun extractAppTarget(q: String): String {
        var s = q
        val strip = listOf(
            "\\b(hey\\s+jarvis|jarvis|please|plz|bhai|app|ko|ka|ki|ke)\\b",
            "\\b(open|launch|kholo|khol\\s+do|khol|band\\s+karo|close\\s+karo|force\\s+stop|kill|freeze\\s+karo|freeze|unfreeze\\s+karo|unfreeze|hide\\s+karo|hide|unhide)\\b"
        )
        for (p in strip) s = s.replace(Regex(p), " ")
        return s.replace(Regex("\\s+"), " ").trim()
    }

    private fun resolveInstalledPackage(context: Context?, appQuery: String): String? {
        if (context == null || appQuery.length < 2) return null
        val pm = context.packageManager
        APP_ALIASES[appQuery]?.firstOrNull { pm.getLaunchIntentForPackage(it) != null }?.let { return it }

        val target = appQuery.lowercase(Locale.ROOT)
        return try {
            val apps = pm.getInstalledApplications(0)
            var containsMatch: String? = null
            for (ai in apps) {
                if (pm.getLaunchIntentForPackage(ai.packageName) == null) continue
                val label = pm.getApplicationLabel(ai)?.toString()?.lowercase(Locale.ROOT)?.trim() ?: continue
                if (label == target) return ai.packageName
                if (containsMatch == null && (label.contains(target) || target.contains(label))) {
                    containsMatch = ai.packageName
                }
            }
            containsMatch
        } catch (_: Throwable) {
            null
        }
    }

    private fun launchPackage(context: Context?, pkg: String, label: String): String {
        if (context != null) {
            try {
                val intent = context.packageManager.getLaunchIntentForPackage(pkg)
                if (intent != null) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                    return "$label khol diya hai."
                }
            } catch (_: Throwable) {}
        }
        if (JarvisShizukuHelper.hasPermission()) {
            JarvisShizukuHelper.exec("monkey -p $pkg -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1")
            return "$label khol diya hai."
        }
        return "$label open nahi ho paya."
    }

    private fun resolveApiKey(context: Context?): String {
        if (context != null) {
            try {
                val sp = context.getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
                val v = sp.getString("gemini_api_key", "")?.trim() ?: ""
                if (v.isNotEmpty()) return v
            } catch (_: Throwable) {}
            try {
                val resId = context.resources.getIdentifier("jarvis_vision_key", "string", context.packageName)
                if (resId != 0) {
                    val v = context.getString(resId).trim()
                    if (v.isNotEmpty()) return v
                }
            } catch (_: Throwable) {}
        }
        return ""
    }

    private fun askGeminiText(context: Context?, prompt: String): String? {
        val apiKey = resolveApiKey(context)
        if (apiKey.isEmpty()) return null
        val payload = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", prompt))
                    })
                })
            })
        }.toString()

        val endpoints = if (apiKey.startsWith("AQ.")) {
            listOf(
                "https://aiplatform.googleapis.com/v1/publishers/google/models/$MODEL:generateContent?key=$apiKey",
                "https://generativelanguage.googleapis.com/v1beta/models/$MODEL:generateContent?key=$apiKey"
            )
        } else {
            listOf(
                "https://generativelanguage.googleapis.com/v1beta/models/$MODEL:generateContent?key=$apiKey",
                "https://aiplatform.googleapis.com/v1/publishers/google/models/$MODEL:generateContent?key=$apiKey"
            )
        }

        for (endpoint in endpoints) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8000
                    readTimeout = 14000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                }
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.let { BufferedReader(InputStreamReader(it)).readText() } ?: ""
                if (code in 200..299 && body.isNotEmpty()) {
                    return JSONObject(body)
                        .optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                        ?.optJSONObject(0)
                        ?.optString("text", "")
                        ?.trim()
                }
            } catch (_: Throwable) {
            } finally {
                try { conn?.disconnect() } catch (_: Throwable) {}
            }
        }
        return null
    }
}
