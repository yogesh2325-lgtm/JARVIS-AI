package com.yogesh.jarvis.features

import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

object JarvisShizukuVision {
    private const val MODEL = "gemini-2.5-flash"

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
        return JarvisShizukuHelper.exec(
            "cat /sdcard/jarvis_key.txt 2>/dev/null || cat /sdcard/Download/jarvis_key.txt 2>/dev/null"
        )?.trim() ?: ""
    }

    private fun captureCompressedJpegBase64(): String? {
        val pngBytes = JarvisShizukuHelper.captureScreenPngBytes() ?: return null
        val original = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size) ?: return null
        val maxW = 768
        val scaled = if (original.width > maxW) {
            val ratio = maxW.toFloat() / original.width.toFloat()
            val newH = (original.height * ratio).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(original, maxW, newH, true).also {
                if (it != original) original.recycle()
            }
        } else {
            original
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 75, out)
        scaled.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun callGeminiVision(apiKey: String, prompt: String, jpegBase64: String): String? {
        val payload = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", prompt))
                        put(JSONObject().put("inlineData", JSONObject().apply {
                            put("mimeType", "image/jpeg")
                            put("data", jpegBase64)
                        }))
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
                    connectTimeout = 15000
                    readTimeout = 25000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                }
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.let { BufferedReader(InputStreamReader(it)).readText() } ?: ""
                if (code in 200..299 && body.isNotEmpty()) {
                    val root = JSONObject(body)
                    val text = root.optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                        ?.optJSONObject(0)
                        ?.optString("text", "")
                        ?.trim()
                    if (!text.isNullOrEmpty()) return text
                }
            } catch (_: Throwable) {
            } finally {
                try { conn?.disconnect() } catch (_: Throwable) {}
            }
        }
        return null
    }

    fun analyzeScreen(context: Context?, userQuestion: String): String {
        if (!JarvisShizukuHelper.hasPermission()) {
            return "Shizuku connect nahi hai, pehle Shizuku app mein Start daba do."
        }
        val apiKey = resolveApiKey(context)
        if (apiKey.isEmpty()) {
            return "Gemini Vision key set nahi hai, GitHub Secrets mein GEMINI_API_KEY add karke rebuild karo."
        }
        val b64 = captureCompressedJpegBase64()
            ?: return "Screen capture nahi ho paya, ek baar dubara try karo."
        val prompt = """
            Tum JARVIS ho, ek smart aur natural Hinglish voice assistant.
            Is Android phone ke screenshot ko dhyan se dekho aur user ke sawal ka seedha, clear, aur chhota jawab natural Hinglish (Latin script) mein do jo bolne mein achha lage (koi markdown, stars ya bullet points mat lagana).
            Agar screen par koi exam question ya math/science problem hai toh uska sahi jawab aur short explanation do.
            User ka sawal: $userQuestion
        """.trimIndent()
        return callGeminiVision(apiKey, prompt, b64)
            ?: "Vision server se abhi jawab nahi aaya, ek baar internet check karke try karo."
    }

    fun findAndTapTarget(context: Context?, targetDesc: String): String {
        if (!JarvisShizukuHelper.hasPermission()) {
            return "Shizuku connect nahi hai, pehle Shizuku app mein Start daba do."
        }
        val apiKey = resolveApiKey(context)
        if (apiKey.isEmpty()) {
            return "Gemini Vision key set nahi hai, GitHub Secrets mein GEMINI_API_KEY add karke rebuild karo."
        }
        val b64 = captureCompressedJpegBase64()
            ?: return "Screen capture nahi ho paya."
        val prompt = """
            Locate the UI element matching: "$targetDesc" on this Android screenshot.
            Return ONLY valid JSON with no extra text:
            {"found": true, "x": 500, "y": 300, "label": "short name"}
            Where x is 0..1000 from left to right, and y is 0..1000 from top to bottom (center of the target).
            If the element is not visible on screen, return: {"found": false, "x": 0, "y": 0, "label": ""}
        """.trimIndent()

        val raw = callGeminiVision(apiKey, prompt, b64)
            ?: return "Screen samajhne mein dikkat aayi."
        val match = Regex("\\{[\\s\\S]*?\\}").find(raw)?.value
            ?: return "Target button ka location nahi mila."
        return try {
            val obj = JSONObject(match)
            if (!obj.optBoolean("found", false)) {
                "Screen par '$targetDesc' nazar nahi aa raha."
            } else {
                val nx = obj.optInt("x", -1)
                val ny = obj.optInt("y", -1)
                if (nx < 0 || ny < 0) {
                    "Exact coordinates nahi mile."
                } else {
                    val dm = Resources.getSystem().displayMetrics
                    val px = ((nx.coerceIn(0, 1000) / 1000.0) * dm.widthPixels).toInt()
                    val py = ((ny.coerceIn(0, 1000) / 1000.0) * dm.heightPixels).toInt()
                    val ok = JarvisShizukuHelper.tap(px, py)
                    val lbl = obj.optString("label", targetDesc).ifBlank { targetDesc }
                    if (ok) "$lbl par tap kar diya hai." else "Tap nahi ho paya."
                }
            }
        } catch (_: Throwable) {
            "Coordinates parse nahi ho paye."
        }
    }
}
