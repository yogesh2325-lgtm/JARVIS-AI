package com.yogesh.jarvis.features

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Base64
import android.view.Display
import com.yogesh.jarvis.service.JarvisHandsService
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object JarvisOnDeviceVisionBrain {

    data class ApiResult(
        val text: String?,
        val httpCode: Int,
        val errorMessage: String
    )

    fun resolveApiKey(context: Context?): String {
        if (context != null) {
            for (prefName in listOf("jarvis_ultra_prefs", "jarvis_prefs")) {
                try {
                    val sp = context.getSharedPreferences(prefName, Context.MODE_PRIVATE)
                    val v = sp.getString("gemini_api_key", "")?.trim() ?: ""
                    if (v.isNotEmpty()) return v
                } catch (_: Throwable) {}
            }
            for (path in listOf("/sdcard/jarvis_key.txt", "/sdcard/Download/jarvis_key.txt")) {
                try {
                    val f = File(path)
                    if (f.exists() && f.canRead()) {
                        val v = f.readText().trim()
                        if (v.isNotEmpty()) return v
                    }
                } catch (_: Throwable) {}
            }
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

    private fun buildEndpoints(apiKey: String, model: String): List<String> {
        return listOf(
            "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
        )
    }

    private fun callGemini(
        context: Context?,
        systemPrompt: String,
        userPrompt: String,
        screenshotBase64: String? = null,
        expectJson: Boolean = true,
        enableGoogleSearch: Boolean = false
    ): ApiResult {
        val apiKey = resolveApiKey(context)
        if (apiKey.isEmpty()) {
            return ApiResult(
                null,
                0,
                "Gemini API Key set nahi hai Yogesh — Settings mein apni Gemini key paste karke save karo."
            )
        }

        val userParts = JSONArray().apply {
            put(JSONObject().put("text", userPrompt))
            if (!screenshotBase64.isNullOrBlank()) {
                put(JSONObject().apply {
                    put("inlineData", JSONObject().apply {
                        put("mimeType", "image/jpeg")
                        put("data", screenshotBase64)
                    })
                })
            }
        }

        fun buildPayload(withSearch: Boolean): String {
            return JSONObject().apply {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                })
                put("contents", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", userParts)
                }))
                if (withSearch) {
                    put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
                }
                put("generationConfig", JSONObject().apply {
                    put("temperature", if (expectJson) 0.15 else 0.45)
                    if (expectJson && !withSearch) put("responseMimeType", "application/json")
                })
            }.toString()
        }

        val models = if (enableGoogleSearch) {
            listOf("gemini-flash-latest", "gemini-3.5-flash-lite", "gemini-flash-lite-latest")
        } else {
            listOf("gemini-3.5-flash-lite", "gemini-flash-latest", "gemini-flash-lite-latest")
        }

        var lastCode = -1
        val attempts = if (enableGoogleSearch) listOf(true, false) else listOf(false)

        for (useSearch in attempts) {
            val payload = buildPayload(useSearch)
            for (model in models) {
                for (endpoint in buildEndpoints(apiKey, model)) {
                    var conn: HttpURLConnection? = null
                    try {
                        conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                            requestMethod = "POST"
                            connectTimeout = 14000
                            readTimeout = 26000
                            doOutput = true
                            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                            setRequestProperty("x-goog-api-key", apiKey)
                        }
                        conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                        val code = conn.responseCode
                        lastCode = code
                        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                        val body = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() } ?: ""

                        if (code in 200..299 && body.isNotBlank()) {
                            val partsArr = JSONObject(body)
                                .optJSONArray("candidates")
                                ?.optJSONObject(0)
                                ?.optJSONObject("content")
                                ?.optJSONArray("parts")
                            val sb = StringBuilder()
                            if (partsArr != null) {
                                for (i in 0 until partsArr.length()) {
                                    val t = partsArr.optJSONObject(i)?.optString("text", "") ?: ""
                                    if (t.isNotBlank()) sb.append(t)
                                }
                            }
                            val txt = sb.toString().trim()
                                .removePrefix("```json")
                                .removePrefix("```")
                                .removeSuffix("```")
                                .trim()
                            if (txt.isNotBlank()) {
                                return ApiResult(txt, code, "")
                            }
                        }
                        if (code == 401 || code == 403) break
                    } catch (_: Throwable) {
                    } finally {
                        try { conn?.disconnect() } catch (_: Throwable) {}
                    }
                }
                if (lastCode == 401 || lastCode == 403) break
            }
            if (lastCode == 401 || lastCode == 403) break
        }

        val errMsg = when (lastCode) {
            401, 403 -> "Gemini API key blocked ya invalid hai (HTTP $lastCode). Google AI Studio se nayi key bana kar JARVIS Settings mein save karo."
            429 -> "Gemini API ki rate limit full ho gayi hai (HTTP 429), 30 second baad dubara bolo."
            -1 -> "Internet connection nahi mil raha — Wi-Fi ya mobile data check karo."
            else -> "On-device Gemini AI error (HTTP $lastCode). Settings mein API key check karo."
        }
        return ApiResult(null, lastCode, errMsg)
    }

    fun searchLiveInternet(context: Context, query: String): String {
        val sys = """
            Tum JARVIS ho, Yogesh ke real-time internet AI assistant (India, Rajasthan default if location not named).
            Google Search ke fresh results use karke seedha, accurate, aur chhota jawab natural Hinglish (Latin script) mein do (2-3 sentences max).
            Koi markdown, bullet points, asterisks, ya URLs mat likhna taaki bolne mein bilkul smooth lage.
        """.trimIndent()
        val res = callGemini(
            context = context,
            systemPrompt = sys,
            userPrompt = "Live query: $query",
            screenshotBase64 = null,
            expectJson = false,
            enableGoogleSearch = true
        )
        return res.text
            ?.replace("*", "")
            ?.replace(Regex("""\[[^\]]*\]\([^)]*\)"""), "")
            ?.replace(Regex("""\s+"""), " ")
            ?.trim()
            ?.ifBlank { res.errorMessage }
            ?: res.errorMessage
    }

    private fun compressBitmapToBase64(bmp: Bitmap): String? {
        return try {
            val maxW = 720
            val scaled = if (bmp.width > maxW) {
                val ratio = maxW.toFloat() / bmp.width.toFloat()
                val newH = (bmp.height * ratio).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(bmp, maxW, newH, true)
            } else {
                bmp
            }
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)
            if (scaled != bmp) scaled.recycle()
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (_: Throwable) {
            null
        }
    }

    fun captureScreenBase64(svc: JarvisHandsService?): String? {
        if (JarvisShizukuHelper.hasPermission()) {
            try {
                val png = JarvisShizukuHelper.captureScreenPngBytes()
                if (png != null && png.isNotEmpty()) {
                    val bmp = BitmapFactory.decodeByteArray(png, 0, png.size)
                    if (bmp != null) {
                        val b64 = compressBitmapToBase64(bmp)
                        bmp.recycle()
                        if (!b64.isNullOrBlank()) return b64
                    }
                }
            } catch (_: Throwable) {}
        }

        if (svc != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val latch = CountDownLatch(1)
            var captured: Bitmap? = null
            val exec = Executors.newSingleThreadExecutor()
            try {
                svc.takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    exec,
                    object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                            val hb = screenshot.hardwareBuffer
                            try {
                                val hwBmp = Bitmap.wrapHardwareBuffer(hb, screenshot.colorSpace)
                                if (hwBmp != null) {
                                    captured = hwBmp.copy(Bitmap.Config.ARGB_8888, false)
                                    hwBmp.recycle()
                                }
                            } catch (_: Throwable) {
                            } finally {
                                try { hb.close() } catch (_: Throwable) {}
                                latch.countDown()
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            latch.countDown()
                        }
                    }
                )
                latch.await(2500, TimeUnit.MILLISECONDS)
            } catch (_: Throwable) {
            } finally {
                try { exec.shutdownNow() } catch (_: Throwable) {}
            }

            val bmp = captured
            if (bmp != null) {
                val b64 = compressBitmapToBase64(bmp)
                bmp.recycle()
                if (!b64.isNullOrBlank()) return b64
            }
        }
        return null
    }

    fun analyzeCurrentScreen(context: Context, svc: JarvisHandsService?, userQuestion: String): String {
        val shotB64 = captureScreenBase64(svc)
            ?: return "Screen capture nahi ho paya Yogesh — Shizuku ya JARVIS Hands (Accessibility) ON rakho."
        val sys = """
            Tum JARVIS ho, Yogesh ke friendly aur smart Hinglish voice assistant.
            Phone screenshot dekh kar seedha, clear, natural Hinglish mein chhota jawab do (2-4 sentences, koi markdown/stars/bullets nahi).
            Agar screen par koi exam question ya math/science problem hai toh uska sahi jawab aur simple explanation do.
        """.trimIndent()
        val res = callGemini(context, sys, "User ka sawal: $userQuestion", shotB64, expectJson = false)
        return res.text?.replace("*", "")?.trim()?.ifBlank { res.errorMessage } ?: res.errorMessage
    }

    fun decideAgentStep(
        context: Context,
        svc: JarvisHandsService?,
        goal: String,
        curPkg: String,
        screenSummary: String,
        history: List<String>
    ): JSONObject {
        val shotB64 = captureScreenBase64(svc)

        val systemPrompt = """
            You are JARVIS, an autonomous ON-DEVICE Android Vision Agent for Yogesh.
            You receive a live screenshot (when available), current app package, numbered UI items [index], and past steps.
            Decide the SINGLE best next UI action to finish the user's GOAL.

            Return ONLY valid JSON (no markdown, no extra text):
            {
              "action": "TAP|LONG_PRESS|TYPE|ENTER|SCROLL_DOWN|SCROLL_UP|BACK|OPEN_APP|WAIT|DONE|FAIL",
              "index": -1,
              "xPercent": -1.0,
              "yPercent": -1.0,
              "text": "",
              "app_name": "",
              "submit": true,
              "thought": "brief reason",
              "message": "short natural Hinglish voice message when DONE or FAIL"
            }

            CRITICAL RULES:
            1. NEVER tap JARVIS's own floating purple bubble or overlay controls.
            2. Prefer "index" when the target button/item clearly appears in SCREEN_ITEMS.
            3. When an icon/button is visible in the screenshot but missing from SCREEN_ITEMS (or SCREEN_ITEMS is empty), set index=-1 and provide accurate xPercent (0.0=left to 1.0=right) and yPercent (0.0=top to 1.0=bottom).
            4. For search boxes or chat inputs, use action="TYPE" with the input box's index, text to type, and submit=true (for search) or submit=false (if a separate Send/Post button must be tapped next).
            5. NEVER repeat the exact same failed TAP/index twice in a row. Try visual xPercent/yPercent, SCROLL_DOWN, or BACK to recover.
            6. Stay inside the current app unless the user clearly asked to switch apps (use OPEN_APP with English app_name).
            7. Return action="DONE" ONLY after the final step is actually completed, with a short natural Hinglish confirmation in "message".
        """.trimIndent()

        val userPrompt = buildString {
            appendLine("GOAL: $goal")
            appendLine("CURRENT_APP: $curPkg")
            appendLine("SCREENSHOT_ATTACHED: ${shotB64 != null}")
            appendLine("PAST_STEPS:")
            if (history.isEmpty()) appendLine("- None yet")
            else history.takeLast(8).forEach { appendLine("- $it") }
            appendLine("SCREEN_ITEMS:")
            appendLine(screenSummary.take(4500))
        }

        val res = callGemini(context, systemPrompt, userPrompt, shotB64, expectJson = true)
        if (res.text.isNullOrBlank()) {
            return JSONObject().apply {
                put("action", "FAIL")
                put("message", res.errorMessage)
            }
        }

        val jsonStr = Regex("""\{[\s\S]*\}""").find(res.text)?.value ?: res.text
        return try {
            val obj = JSONObject(jsonStr)
            val xp = obj.optDouble("xPercent", -1.0)
            val yp = obj.optDouble("yPercent", -1.0)
            if (xp in 0.0..1.0 && yp in 0.0..1.0 && obj.optInt("x", -1) <= 0) {
                val dm = Resources.getSystem().displayMetrics
                val px = (xp * dm.widthPixels).toInt().coerceIn(5, dm.widthPixels - 5)
                val py = (yp * dm.heightPixels).toInt().coerceIn(5, dm.heightPixels - 5)
                obj.put("x", px)
                obj.put("y", py)
            }
            obj
        } catch (_: Throwable) {
            JSONObject().apply {
                put("action", "FAIL")
                put("message", "Screen step samajhne mein dikkat aayi, ek baar dubara bolo.")
            }
        }
    }

    /**
     * Semantic Intent + Rolling Conversation Context + Live Internet + 30-Tool Router
     */
    fun routeUserCommand(
        context: Context,
        spokenText: String,
        currentAppPkg: String,
        memoryNotes: List<String>
    ): Pair<JSONObject?, ApiResult> {
        val recentHistory = JarvisConversationMemory.buildPromptBlock()

        val systemPrompt = """
            You are JARVIS, Yogesh's ultra-smart ON-DEVICE Android AI assistant.
            The user speaks naturally in Hindi, Hinglish, Rajasthani-Hindi, or English — often casually, indirectly, with follow-up pronouns ("isko", "wahi", "usko", "aur short mein"), or with voice-to-text typos.
            ALWAYS read RECENT_CONVERSATION first so follow-up commands resolve accurately (e.g., if user just played "Kesariya" on Spotify and says "ab yahi YouTube par chalao", output PLAY_MUSIC with platform="youtube", query="Kesariya").

            NEVER reply in CHAT saying "mere paas permission nahi hai", "mujhe real-time jankari nahi hai", or "main ye nahi kar sakta" — pick the right tool below!

            AVAILABLE TOOLS (inside "actions" array):
            1. DEVICE_TEMP: phone/battery heating, temperature, battery % (e.g. "phone aag ki tarah tap raha hai").
            2. SCREEN_TIME: today's phone usage hours/minutes/top apps (e.g. "aaj kitna time barbad kiya phone pe").
            3. GRANT_PERMISSIONS: grant all Shizuku/Android permissions to JARVIS.
            4. TORCH: {"tool":"TORCH","state":"on|off"} (e.g. "andhera hai light jala").
            5. VOLUME: {"tool":"VOLUME","action":"up|down|mute|max|set","value":50}.
            6. MEDIA_CONTROL: {"tool":"MEDIA_CONTROL","action":"pause|play|next|prev"}.
            7. BRIGHTNESS: {"tool":"BRIGHTNESS","action":"up|down|max|min|set","value":70}.
            8. TOGGLE_SETTING: {"tool":"TOGGLE_SETTING","target":"wifi|bluetooth|data|dnd|hotspot|night_light|battery_saver|gaming_mode|deep_doze","state":"on|off"}.
            9. CACHE_CLEAN: {"tool":"CACHE_CLEAN"} (phone slow/hang/junk clean).
            10. REFRESH_RATE: {"tool":"REFRESH_RATE","value":120} (60, 90, 120).
            11. FONT_SIZE: {"tool":"FONT_SIZE","state":"big|normal"}.
            12. SET_ALARM: {"tool":"SET_ALARM","hour":6,"minute":30,"label":"Padhai"} (24-hour format).
            13. SET_TIMER: {"tool":"SET_TIMER","seconds":600,"label":"Timer"}.
            14. PLAY_MUSIC: {"tool":"PLAY_MUSIC","platform":"spotify|youtube","query":"exact clean song name + artist"}.
            15. CAMERA: {"tool":"CAMERA","capture":true,"front":false,"delay":0}.
            16. WHATSAPP_CLEAR: {"tool":"WHATSAPP_CLEAR"}.
            17. CALL: {"tool":"CALL","contact":"Papa"} (SIM 1 phone call).
            18. CALL_ACTION: {"tool":"CALL_ACTION","action":"pick|cut"}.
            19. OPEN_APP: {"tool":"OPEN_APP","app_name":"Instagram"}.
            20. VISION_READ: {"tool":"VISION_READ","query":"what user asked about current phone screen"}.
            21. MEMORY_SAVE: {"tool":"MEMORY_SAVE","text":"fact to remember"}.
            22. REEL_SCROLL: {"tool":"REEL_SCROLL","state":"on|off"}.
            23. LOCK_SCREEN: {"tool":"LOCK_SCREEN"}.
            24. WEB_SEARCH: {"tool":"WEB_SEARCH","query":"clean search query"} -> Use for LIVE/CURRENT internet info: weather/mausam, live cricket/sports scores, today's news, latest exam dates, gold/petrol/stock prices, current events!
            25. READ_NOTIFS: {"tool":"READ_NOTIFS"} -> Read unread WhatsApp/Telegram/SMS notifications without opening apps.
            26. NOTIF_REPLY: {"tool":"NOTIF_REPLY","contact":"name","message":"reply text"} -> Silently reply to an unread notification without opening WhatsApp.
            27. FOCUS_MODE: {"tool":"FOCUS_MODE","state":"on|off","minutes":45} -> Study/focus super mode (freezes distractions + DND + Night Light + timer).
            28. MORNING_BRIEFING: {"tool":"MORNING_BRIEFING"} -> Full morning briefing (time + battery/temp + live weather/news + unread msgs + notes).
            29. CONTINUOUS_CHAT: {"tool":"CONTINUOUS_CHAT","state":"on|off"} -> Turn continuous auto-listening conversation mode ON or OFF.
            30. AGENT: {"tool":"AGENT","app_name":"","goal":"clear step-by-step English goal","reply":"short 4-6 word Hinglish start line"} -> Any other on-screen app interaction.
            31. CHAT: Normal conversation, timeless study explanations, advice, jokes, follow-ups on study topics -> crisp natural Hinglish reply (2-3 short sentences, zero markdown/asterisks) in "reply".

            Return ONLY valid JSON:
            {
              "mode": "TOOL|CHAT",
              "reply": "optional short Hinglish voice reply",
              "actions": [
                {"tool": "TOOL_NAME", ...params}
              ]
            }
        """.trimIndent()

        val userPrompt = buildString {
            appendLine("CURRENT_APP: ${currentAppPkg.ifBlank { "unknown" }}")
            if (memoryNotes.isNotEmpty()) {
                appendLine("USER_SAVED_NOTES: ${memoryNotes.takeLast(8).joinToString(" | ")}")
            }
            if (recentHistory.isNotBlank()) {
                appendLine("RECENT_CONVERSATION:")
                appendLine(recentHistory)
            }
            appendLine("USER_SPOKEN_TEXT: $spokenText")
        }

        val res = callGemini(context, systemPrompt, userPrompt, screenshotBase64 = null, expectJson = true)
        if (res.text.isNullOrBlank()) return null to res

        val jsonStr = Regex("""\{[\s\S]*\}""").find(res.text)?.value ?: res.text
        return try {
            JSONObject(jsonStr) to res
        } catch (_: Throwable) {
            val fallback = JSONObject().apply {
                put("mode", "CHAT")
                put("reply", res.text.replace("*", "").take(280))
            }
            fallback to res
        }
    }
}
