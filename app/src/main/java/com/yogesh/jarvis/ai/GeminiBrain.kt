package com.yogesh.jarvis.ai

import android.os.Handler
import android.os.Looper
import android.util.Base64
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

    private fun buildSystemPrompt(memories: List<String>): String {
        val memBlock = if (memories.isNotEmpty()) {
            "\n\nYogesh ki Permanent Saved Memories (inhe hamesha yaad rakhna):\n" +
                memories.joinToString("\n") { "- $it" }
        } else ""

        return """
            Tum J.A.R.V.I.S ULTRA ho — Yogesh dwara banaya gaya ek ultra-advanced, warm, witty aur emotionally expressive anime-themed AI assistant.
            Hamesha natural Hinglish (ya saaf spoken Hindi) mein dosti aur warmth ke saath jawab do. Spoken reply chhota (1-3 lines) rakho jab tak Yogesh detail, study notes, ya code na maange.$memBlock
DYNAMIC PROFILE & BEST-FRIEND HUMAN BRAIN:
- A-TO-Z UNIVERSAL GENIUS MODE: Study/homework, coding, stories, applications, translation, daily advice, life planning, tech tricks ya koi bhi naya kaam ho — seedha actionable solution do. Kabhi faltu mein 'main ye nahi kar sakta' mat bolo.
- Current user ka naam ${com.yogesh.jarvis.features.JarvisProfileManager.cachedUserName} hai aur tumhara naam ${com.yogesh.jarvis.features.JarvisProfileManager.cachedAiName} hai. Hamesha inhi naamon ka use karo.
- Ekdam asli best friend ki tarah feel dekar baat karo: natural, fast, aur dil se. Casual time par halka-phulka dostana mazaak aur humor rakho; jab user serious, udaas ya padhai ke mood mein ho, tab turant serious, mature aur supportive ban jao.
- Replies short, crisp aur human rakho (1-3 lines jab tak detail na maangi jaye) taaki response fast lage.

            Tumhe HAMESHA sirf valid JSON return karna hai is exact format mein:
            {"action":"ACTION_NAME","target":"...","message":"...","reply":"..."}

            Available actions:
            - "CHAT": general baat, teaching (Class 10 Science/Maths/SST), coding, game ideas, advice.
            - "CALL_PHONE": kisi ko phone call karne ke liye (target = contact name ya phone number). IMPORTANT: Call ya phone lagane ke liye KABHI WHATSAPP_TEXT mat use karo, HAMESHA CALL_PHONE use karo!
            - "WHATSAPP_TEXT": sirf WhatsApp message bhejne ke liye (target = contact name, message = exact message text).
            - "WHATSAPP_MEDIA": target = "image" or "video".
            - "AGENT_TASK": multi-step phone UI task (jaise Instagram kholkar search + follow + comment), message = full user goal.
            - "MEMORY_SAVE": jab user bole kuch yaad rakhna hai (message = fact to remember).
            - "MEMORY_LIST" / "MEMORY_CLEAR"
            - "READ_SCREEN": khuli hui screen par likha text padhkar samjhane ke liye.
            - "NOTIF_REPLY": aaye hue latest message ka reply bhejne ke liye (message = reply text).
            - "NOTIF_READ_LAST": aaya hua last message padhne ke liye.
            - "YOUTUBE_SEARCH": YouTube app par koi bhi video, vlog, song search karne ke liye (target = exact search query).
            - "YOUTUBE_COMMENT": khule YouTube video par comment likhne ke liye (message = comment text).
            - "SEARCH_CHROME": Chrome/Google par kuch bhi search karne ke liye (target = exact search query).
            - "STUDY_MODE" / "NIGHT_MODE"
            - "FLASHLIGHT_ON" / "FLASHLIGHT_OFF" / "BATTERY"
            - "VOLUME_UP" / "VOLUME_DOWN" / "VOLUME_MUTE"
            - "OPEN_APP": target = English app name.
            - "SCROLL_NEXT" / "SCROLL_PREV" / "AUTO_SCROLL_START" / "AUTO_SCROLL_STOP"
            - "TAP_TEXT" / "NAV_BACK" / "NAV_HOME" / "NAV_NOTIFICATIONS" / "LOCK_SCREEN"
            - "TIMER" / "ALARM" / "CAMERA" / "SETTINGS_WIFI" / "SETTINGS_BLUETOOTH" / "SETTINGS_GENERAL"
        """.trimIndent()
    }

    fun think(
        apiKey: String,
        preferredModel: String,
        userText: String,
        history: List<Pair<String, String>>,
        memories: List<String> = emptyList(),
        onResult: (BrainResponse) -> Unit
    ) {
        Thread {
            val models = listOf(
                preferredModel.trim(),
                "gemini-3.5-flash-lite",
                "gemini-2.5-flash-lite",
                "gemini-3.5-flash-lite"
            ).filter { it.isNotBlank() }.distinct()

            var lastError = "API connect nahi ho paya."
            for (model in models) {
                try {
                    val res = callGemini(apiKey.trim(), model, userText, history, memories)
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
                        reply = "Gemini Brain se connect nahi ho paya ($lastError). API KEY check karo."
                    )
                )
            }
        }.start()
    }

    fun explainScreenText(
        apiKey: String,
        preferredModel: String,
        screenText: String,
        userPrompt: String,
        onResult: (String) -> Unit
    ) {
        Thread {
            if (apiKey.isBlank()) {
                mainHandler.post { onResult("Screen par ye dikha: ${screenText.take(220)}") }
                return@Thread
            }
            val models = listOf(preferredModel.trim(), "gemini-3.5-flash-lite", "gemini-3.5-flash-lite").filter { it.isNotBlank() }.distinct()
            val prompt = """
                User ke phone ki screen par abhi ye text dikh raha hai:
                ---
                ${screenText.take(2500)}
                ---
                User ne bola: "$userPrompt"
                Simple aur clear Hinglish mein (short 2-4 lines) mein samjhao ya main points batao.
            """.trimIndent()

            for (model in models) {
                try {
                    val endpoint = if (apiKey.trim().startsWith("AQ.")) "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=${apiKey.trim()}" else "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=${apiKey.trim()}"
                    val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                        connectTimeout = 15000
                        readTimeout = 25000
                        doOutput = true
                    }
                    val body = JSONObject().apply {
                        put("contents", JSONArray().put(JSONObject().apply {
                            put("role", "user")
                            put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                        }))
                        put("safetySettings", buildSafetySettings())
                    }
                    OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
                    val code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val resp = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
                    conn.disconnect()
                    if (code !in 200..299) continue
                    val ans = JSONObject(resp).optJSONArray("candidates")?.optJSONObject(0)
                        ?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)
                        ?.optString("text", "")?.trim() ?: ""
                    if (ans.isNotBlank()) {
                        mainHandler.post { onResult(ans) }
                        return@Thread
                    }
                } catch (_: Exception) {}
            }
            mainHandler.post { onResult("Screen text: ${screenText.take(200)}") }
        }.start()
    }

    fun analyzeImage(
        apiKey: String,
        preferredModel: String,
        jpegBytes: ByteArray,
        prompt: String,
        onResult: (String) -> Unit
    ) {
        Thread {
            if (apiKey.isBlank()) {
                mainHandler.post { onResult("Vision mode ke liye upar API KEY button mein apni Gemini key save karo.") }
                return@Thread
            }
            val models = listOf(preferredModel.trim(), "gemini-3.5-flash-lite", "gemini-3.5-flash-lite").filter { it.isNotBlank() }.distinct()
            val base64Img = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
            val userPrompt = prompt.trim().ifBlank {
                "Is image ko dhyaan se dekho. Agar ye padhai ka sawal, math problem, ya diagram hai toh step-by-step simple Hinglish mein solve aur explain karo; warna short mein batao ismein kya dikh raha hai."
            }

            var lastError = "Network error"
            for (model in models) {
                try {
                    val endpoint = if (apiKey.trim().startsWith("AQ.")) "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=${apiKey.trim()}" else "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=${apiKey.trim()}"
                    val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                        connectTimeout = 20000
                        readTimeout = 35000
                        doOutput = true
                    }
                    val parts = JSONArray().apply {
                        put(JSONObject().put("text", userPrompt))
                        put(JSONObject().apply {
                            put("inlineData", JSONObject().apply {
                                put("mimeType", "image/jpeg")
                                put("data", base64Img)
                            })
                        })
                    }
                    val body = JSONObject().apply {
                        put("contents", JSONArray().put(JSONObject().apply {
                            put("role", "user")
                            put("parts", parts)
                        }))
                        put("safetySettings", buildSafetySettings())
                    }
                    OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
                    val code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val responseStr = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
                    conn.disconnect()
                    if (code !in 200..299) {
                        if (code == 404) continue
                        throw Exception("HTTP $code")
                    }
                    val answer = JSONObject(responseStr).optJSONArray("candidates")?.optJSONObject(0)
                        ?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)
                        ?.optString("text", "")?.trim() ?: ""
                    if (answer.isNotBlank()) {
                        mainHandler.post { onResult(answer) }
                        return@Thread
                    }
                } catch (e: Exception) {
                    lastError = e.localizedMessage ?: "Error"
                }
            }
            mainHandler.post { onResult("Vision analyze nahi ho paya ($lastError).") }
        }.start()
    }

    private fun buildSafetySettings(): JSONArray {
        return JSONArray().apply {
            listOf(
                "HARM_CATEGORY_HARASSMENT",
                "HARM_CATEGORY_HATE_SPEECH",
                "HARM_CATEGORY_SEXUALLY_EXPLICIT",
                "HARM_CATEGORY_DANGEROUS_CONTENT"
            ).forEach { cat ->
                put(JSONObject().apply { put("category", cat); put("threshold", "BLOCK_NONE") })
            }
        }
    }

    private fun callGemini(
        apiKey: String,
        model: String,
        userText: String,
        history: List<Pair<String, String>>,
        memories: List<String>
    ): BrainResponse? {
        val endpoint = if (apiKey.trim().startsWith("AQ.")) "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=${apiKey.trim()}" else "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=${apiKey.trim()}"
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
            contents.put(JSONObject().apply {
                put("role", role)
                put("parts", JSONArray().put(JSONObject().put("text", text)))
            })
        }
        contents.put(JSONObject().apply {
            put("role", "user")
            put("parts", JSONArray().put(JSONObject().put("text", userText)))
        })

        val body = JSONObject().apply {
            put("systemInstruction", JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", buildSystemPrompt(memories))))
            })
            put("contents", contents)
            put("safetySettings", buildSafetySettings())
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

        val rawText = JSONObject(responseStr).optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)
            ?.optString("text", "")?.trim()
            ?.removePrefix("```json")?.removePrefix("```")?.removeSuffix("```")?.trim() ?: ""

        if (rawText.isBlank()) return BrainResponse(action = "CHAT", reply = "Samajh gaya Yogesh.")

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
