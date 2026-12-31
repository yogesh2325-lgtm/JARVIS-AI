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
import java.util.Locale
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
            // 1. Highest priority: User-saved key in JARVIS Settings
            try {
                val sp = context.getSharedPreferences("jarvis_prefs", Context.MODE_PRIVATE)
                val v = sp.getString("gemini_api_key", "")?.trim() ?: ""
                if (v.isNotEmpty()) return v
            } catch (_: Throwable) {}
            // 2. Local file override (optional)
            for (path in listOf("/sdcard/jarvis_key.txt", "/sdcard/Download/jarvis_key.txt")) {
                try {
                    val f = File(path)
                    if (f.exists() && f.canRead()) {
                        val v = f.readText().trim()
                        if (v.isNotEmpty()) return v
                    }
                } catch (_: Throwable) {}
            }
            // 3. Build-time injected key fallback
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
        return if (apiKey.startsWith("AQ.")) {
            listOf(
                "https://aiplatform.googleapis.com/v1/publishers/google/models/$model:generateContent?key=$apiKey",
                "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
            )
        } else {
            listOf(
                "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey",
                "https://aiplatform.googleapis.com/v1/publishers/google/models/$model:generateContent?key=$apiKey"
            )
        }
    }

    private fun callGemini(
        context: Context?,
        systemPrompt: String,
        userPrompt: String,
        screenshotBase64: String? = null,
        expectJson: Boolean = true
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

        val payload = JSONObject().apply {
            put("systemInstruction", JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
            })
            put("contents", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("parts", userParts)
            }))
            put("generationConfig", JSONObject().apply {
                put("temperature", if (expectJson) 0.15 else 0.5)
                if (expectJson) put("responseMimeType", "application/json")
            })
        }.toString()

        val models = listOf("gemini-2.5-flash", "gemini-2.5-flash-lite")
        var lastCode = -1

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
                    }
                    conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    lastCode = code
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val body = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() } ?: ""

                    if (code in 200..299 && body.isNotBlank()) {
                        val txt = JSONObject(body)
                            .optJSONArray("candidates")
                            ?.optJSONObject(0)
                            ?.optJSONObject("content")
                            ?.optJSONArray("parts")
                            ?.optJSONObject(0)
                            ?.optString("text", "")
                            ?.trim()
                            ?.removePrefix("```json")
                            ?.removePrefix("```")
                            ?.removeSuffix("```")
                            ?.trim()
                        if (!txt.isNullOrBlank()) {
                            return ApiResult(txt, code, "")
                        }
                    }
                    if (code == 401 || code == 403) {
                        // Try secondary endpoint once, otherwise fail fast with clear key message
                        continue
                    }
                } catch (_: Throwable) {
                } finally {
                    try { conn?.disconnect() } catch (_: Throwable) {}
                }
            }
            if (lastCode == 401 || lastCode == 403) break
        }

        val errMsg = when (lastCode) {
            401, 403 -> "Gemini API key blocked ya invalid hai (HTTP $lastCode). Chrome mein [aistudio.google.com/apikey](https://aistudio.google.com/apikey) se free AIzaSy key bana kar JARVIS Settings mein save karo."
            429 -> "Gemini API ki rate limit full ho gayi hai (HTTP 429), 30 second baad dubara bolo."
            -1 -> "Internet connection nahi mil raha — Wi-Fi ya mobile data check karo."
            else -> "On-device Gemini AI error (HTTP $lastCode). Settings mein API key check karo."
        }
        return ApiResult(null, lastCode, errMsg)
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
        // 1. Primary: Shizuku screencap (fastest & reliable across all apps)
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

        // 2. Fallback: Android 11+ Accessibility takeScreenshot (works even without Shizuku)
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

    /**
     * On-Device Vision Agent Step Decider (replaces Render cloud askCloudAgent).
     * Returns JSONObject matching JarvisUniversalAgent's exact contract.
     */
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

        val jsonStr = Regex("\\{[\\s\\S]*\\}").find(res.text)?.value ?: res.text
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
     * On-Device Brain Intent Router (replaces Render cloud brain orchestrator).
     */
    fun routeUserCommand(
        context: Context,
        spokenText: String,
        currentAppPkg: String,
        memoryNotes: List<String>
    ): Pair<JSONObject?, ApiResult> {
        val systemPrompt = """
            You are JARVIS, Yogesh's fast, natural Hinglish Android AI assistant (on-device).
            Decide whether the user's request is:
            - "CHAT": normal conversation, Q&A, study help, advice, jokes, translation, writing. Put a crisp, natural Hinglish voice reply (2-3 short sentences, zero markdown/asterisks) in "reply".
            - "AGENT": ANY action inside apps or on the phone screen (e.g. searching/commenting/liking on Instagram/YouTube/Chrome, sending a message inside an open app, changing a setting inside an app, scrolling/tapping/deleting/subscribing, posting, booking, clicking something on screen). Put the target English app name (or "" if current screen) in "app_name", exact clear step goal in "goal", and a short 4-6 word Hinglish start message in "reply".
            - "OPEN_APP": user ONLY wants to open an app. Put app name in "app_name" and confirmation in "reply".
            - "CALL": user wants to phone call a contact via SIM 1 (not WhatsApp). Put contact name in "contact" and confirmation in "reply".
            - "CAMERA": user wants to open camera or click a photo/selfie.

            Return ONLY valid JSON:
            {
              "mode": "CHAT|AGENT|OPEN_APP|CALL|CAMERA",
              "reply": "short natural Hinglish response",
              "app_name": "",
              "goal": "",
              "contact": ""
            }
        """.trimIndent()

        val userPrompt = buildString {
            appendLine("CURRENT_APP: ${currentAppPkg.ifBlank { "unknown" }}")
            if (memoryNotes.isNotEmpty()) {
                appendLine("USER_SAVED_NOTES: ${memoryNotes.takeLast(6).joinToString(" | ")}")
            }
            appendLine("USER_COMMAND: $spokenText")
        }

        val res = callGemini(context, systemPrompt, userPrompt, screenshotBase64 = null, expectJson = true)
        if (res.text.isNullOrBlank()) return null to res

        val jsonStr = Regex("\\{[\\s\\S]*\\}").find(res.text)?.value ?: res.text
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
