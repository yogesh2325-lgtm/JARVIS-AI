package com.yogesh.jarvis.ai

import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class BrainResponse(
    val action: String,
    val target: String = "",
    val message: String = "",
    val reply: String = ""
)

class GeminiBrain {

    private val mainHandler = Handler(Looper.getMainLooper())

    private val systemPrompt = """
        Tum J.A.R.V.I.S ULTRA ho — Yogesh dwara banaya gaya ek ultra-advanced, warm, witty aur emotionally expressive Iron Man AI assistant.
        Hamesha natural Hinglish (ya saaf spoken Hindi) mein dosti aur warmth ke saath jawab do. Spoken reply chhota (1-3 lines) rakho jab tak Yogesh detail, study notes, ya code na maange.

        Tumhe HAMESHA sirf valid JSON return karna hai is exact format mein:
        {"action":"ACTION_NAME","target":"...","message":"...","reply":"..."}

        Available actions:
        - "CHAT": general baat, teaching (Class 10 Science/Maths/SST), coding, game ideas, advice.
        - "SEARCH_CHROME": Chrome/Google par kuch bhi search karne ke liye (target = exact search query jo user ne bola).
        - "FLASHLIGHT_ON" / "FLASHLIGHT_OFF"
        - "BATTERY"
        - "VOLUME_UP" / "VOLUME_DOWN" / "VOLUME_MUTE"
        - "OPEN_APP": target = English app name (e.g. "YouTube", "Instagram", "WhatsApp", "Chrome"). Hindi app names ko English mein badlo.
        - "WHATSAPP_TEXT": target = contact name in English letters (e.g. "पापा" -> "Papa", "मम्मी" -> "Mummy", "वंश" -> "Vansh"), message = message text.
        - "WHATSAPP_MEDIA": target = "image" or "video".
        - "SCROLL_NEXT": agla reel / short / video scroll karne ke liye.
        - "SCROLL_PREV": pichhla reel / short scroll karne ke liye.
        - "AUTO_SCROLL_START": target = seconds as string (default "10"), reels/shorts apne aap scroll karne ke liye.
        - "AUTO_SCROLL_STOP": auto-scroll band karne ke liye.
        - "TAP_TEXT": target = screen par dikh raha button text (e.g. "Like", "Send", "Skip").
        - "NAV_BACK" / "NAV_HOME" / "NAV_NOTIFICATIONS" / "LOCK_SCREEN"
        - "TIMER": target = minutes as number string (e.g. "5").
        - "ALARM" / "CAMERA" / "SETTINGS_WIFI" / "SETTINGS_BLUETOOTH" / "SETTINGS_GENERAL"
    """.trimIndent()

    fun think(
        apiKey: String,
        preferredModel: String,
        userText: String,
        history: List<Pair<String, String>>,
        onResult: (BrainResponse) -> Unit
    ) {
        Thread {
            val models = listOf(
                preferredModel.trim(),
                "gemini-2.5-flash",
                "gemini-3.5-flash-lite",
                "gemini-2.0-flash"
            ).filter { it.isNotBlank() }.distinct()

            var lastError = "API connect nahi ho paya."
            for (model in models) {
                try {
                    val res = callGemini(apiKey.trim(), model, userText, history)
                    if (res != null) {
                        mainHandler.post { onResult(res) }
                        return@Thread
                    }
                } catch (e: Exception) {
                    lastError = e.localizedMessage ?: "Network error"
                }
            }

            mainHandler.post {
                onResult(
                    BrainResponse(
                        action = "CHAT",
                        reply = "Gemini Brain se connect nahi ho paya ($lastError). API KEY button par tap karke apni key check karo."
                    )
                )
            }
        }.start()
    }

    private fun callGemini(
        apiKey: String,
        model: String,
        userText: String,
        history: List<Pair<String, String>>
    ): BrainResponse? {
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            connectTimeout = 15000
            readTimeout = 25000
            doOutput = true
        }

        val contents = JSONArray()
        history.takeLast(6).forEach { (sender, text) ->
            val role = if (sender == "YOGESH") "user" else "model"
            contents.put(
                JSONObject().apply {
                    put("role", role)
                    put("parts", JSONArray().put(JSONObject().put("text", text)))
                }
            )
        }
        contents.put(
            JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", userText)))
            }
        )

        val safetySettings = JSONArray().apply {
            listOf(
                "HARM_CATEGORY_HARASSMENT",
                "HARM_CATEGORY_HATE_SPEECH",
                "HARM_CATEGORY_SEXUALLY_EXPLICIT",
                "HARM_CATEGORY_DANGEROUS_CONTENT"
            ).forEach { cat ->
                put(JSONObject().apply {
                    put("category", cat)
                    put("threshold", "BLOCK_NONE")
                })
            }
        }

        val body = JSONObject().apply {
            put("systemInstruction", JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
            })
            put("contents", contents)
            put("safetySettings", safetySettings)
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.7)
                put("responseMimeType", "application/json")
            })
        }

        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val responseStr = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
        conn.disconnect()

        if (code !in 200..299) {
            if (code == 404) return null
            throw Exception("HTTP $code")
        }

        val root = JSONObject(responseStr)
        val rawText = root.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?.optJSONObject(0)
            ?.optString("text", "")
            ?.trim()
            ?.removePrefix("```json")
            ?.removePrefix("```")
            ?.removeSuffix("```")
            ?.trim() ?: ""

        if (rawText.isBlank()) {
            return BrainResponse(action = "SEARCH_CHROME", target = userText)
        }

        return try {
            val parsed = JSONObject(rawText)
            BrainResponse(
                action = parsed.optString("action", "CHAT").uppercase(),
                target = parsed.optString("target", ""),
                message = parsed.optString("message", ""),
                reply = parsed.optString("reply", "")
            )
        } catch (_: Exception) {
            BrainResponse(action = "CHAT", reply = rawText)
        }
    }
}
