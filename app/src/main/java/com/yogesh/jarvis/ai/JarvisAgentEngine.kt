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

data class AgentStepDecision(
    val action: String,          // OPEN_APP, CLICK_NODE, CLICK_XY, TYPE_NODE, SCROLL_DOWN, SCROLL_UP, BACK, WAIT, DONE
    val nodeId: Int = -1,
    val xPercent: Float = -1f,
    val yPercent: Float = -1f,
    val text: String = "",
    val appName: String = "",
    val pressEnter: Boolean = true,
    val status: String = "",
    val checklist: List<String> = emptyList(),
    val completedCount: Int = 0
)

class JarvisAgentEngine {

    private val mainHandler = Handler(Looper.getMainLooper())

    fun decideNextStep(
        apiKey: String,
        preferredModel: String,
        goal: String,
        currentAppPkg: String,
        screenElementsMap: String,
        pastSteps: List<String>,
        screenshotJpeg: ByteArray? = null,
        onResult: (AgentStepDecision) -> Unit
    ) {
        Thread {
            if (apiKey.isBlank()) {
                mainHandler.post {
                    onResult(AgentStepDecision("DONE", status = "Agent Mode ke liye API Key save karo."))
                }
                return@Thread
            }

            val systemPrompt = """
                You are JARVIS Vision-Powered Autonomous Phone Agent on Android.
                You receive:
                1) GOAL (user instruction in Hinglish/Hindi/English)
                2) CURRENT_APP package name
                3) SCREEN_ELEMENTS: numbered list of visible UI nodes [id] KIND "label" @(x,y)
                4) Live SCREENSHOT image (when available) so you can SEE unlabeled icons, reel thumbnails, heart/comment/share buttons!
                5) PAST_STEPS already executed

                Return ONLY valid JSON:
                {
                  "action": "OPEN_APP|CLICK_NODE|CLICK_XY|TYPE_NODE|SCROLL_DOWN|SCROLL_UP|BACK|WAIT|DONE",
                  "nodeId": -1,
                  "xPercent": 0.5,
                  "yPercent": 0.5,
                  "text": "",
                  "appName": "",
                  "pressEnter": true,
                  "status": "Short Hinglish status of this step",
                  "checklist": ["Step 1", "Step 2", "Step 3", "Step 4"],
                  "completedCount": 1
                }

                Rules:
                - IGNORE the dark floating JARVIS checklist overlay box at the bottom and the small floating JARVIS bubble on the side — NEVER tap them!
                - Keep 3-5 short checklist items consistent across steps and increment completedCount as steps finish.
                - If target app is not open yet, use action="OPEN_APP" with appName="instagram" (or exact English app name).
                - Prefer CLICK_NODE when the exact button/profile/item appears in SCREEN_ELEMENTS.
                - Use CLICK_XY (xPercent from 0.0=left to 1.0=right, yPercent from 0.0=top to 1.0=bottom) when tapping visual icons, reel thumbnails, or buttons visible in the screenshot that do NOT have a clear node in SCREEN_ELEMENTS.
                - For search/comment inputs, use TYPE_NODE with nodeId, text, and pressEnter=true for search bars (false when a separate Post/Send button must be clicked next).
                - Never repeat the exact same failed action twice in a row; if stuck, try CLICK_XY on the visual icon or SCROLL_DOWN.
                - Return action="DONE" once the goal is completed.

=== A1 HUMAN-IQ NAVIGATION & SELF-RECOVERY RULES ===
1. NEVER GIVE UP EARLY: Never return FAIL just because Comment box, Send button, or Message box is not on the current screen. Think like a human: what intermediate tap or scroll opens that screen?
2. STAY IN THE CURRENT APP: Inspect currentAppPkg and screenshot first. If user is already inside Instagram, Telegram, Snapchat, WhatsApp, or Messages and asks to message without naming another app, stay inside that app. Never jump to WhatsApp from Instagram.
3. YOUTUBE WATCH-PAGE FLOW: On YouTube Search Results or Feed, an autoplaying muted preview is NOT the Watch Page and has NO comment box. First tap the video title or thumbnail to open the full Watch Page, then scroll down slightly if needed, tap Comments card, tap Add a comment, TYPE_NODE the text, and tap Send/Post.
4. INSTAGRAM & CHAT FLOW: If already inside the target chat, tap Message box, type, and tap Send. If on DM list, tap their name or tap Search, type their name, open chat, type and send. If on Home/Reels, tap DM icon top-right first.
5. ANTI-STUCK & SPEED: Check pastSteps and never repeat the exact same failed tap twice. Use exact visual CLICK_XY coordinates from the screenshot when a node click misses. Dismiss ads/popups automatically. Return DONE only after the final action executes.
            """.trimIndent()

            val userContent = buildString {
                appendLine("GOAL: $goal")
                appendLine("CURRENT_APP: $currentAppPkg")
                appendLine("VISION_SCREENSHOT: ${if (screenshotJpeg != null) "ATTACHED" else "NOT_ATTACHED"}")
                appendLine("PAST_STEPS:")
                if (pastSteps.isEmpty()) appendLine("- None yet")
                else pastSteps.takeLast(10).forEach { appendLine("- $it") }
                appendLine("SCREEN_ELEMENTS:")
                appendLine(screenElementsMap.ifBlank { "(No elements visible yet)" })
            }

            val models = listOf(
                preferredModel.trim(),
                "gemini-3.5-flash-lite",
                "gemini-3.5-flash-lite"
            ).filter { it.isNotBlank() }.distinct()

            val base64Shot = screenshotJpeg?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
            val safetySettings = JSONArray().apply {
                listOf(
                    "HARM_CATEGORY_HARASSMENT",
                    "HARM_CATEGORY_HATE_SPEECH",
                    "HARM_CATEGORY_SEXUALLY_EXPLICIT",
                    "HARM_CATEGORY_DANGEROUS_CONTENT"
                ).forEach { cat ->
                    put(JSONObject().apply { put("category", cat); put("threshold", "BLOCK_NONE") })
                }
            }

            var lastErr = "Network error"
            for (model in models) {
                try {
                    val endpoint = if (apiKey.trim().startsWith("AQ.")) "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=${apiKey.trim()}" else "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=${apiKey.trim()}"
                    val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                        connectTimeout = 18000
                        readTimeout = 30000
                        doOutput = true
                    }

                    val userParts = JSONArray().apply {
                        put(JSONObject().put("text", userContent))
                        if (base64Shot != null) {
                            put(JSONObject().apply {
                                put("inlineData", JSONObject().apply {
                                    put("mimeType", "image/jpeg")
                                    put("data", base64Shot)
                                })
                            })
                        }
                    }

                    val body = JSONObject().apply {
                        put("systemInstruction", JSONObject().apply {
                            put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                        })
                        put("contents", JSONArray().put(JSONObject().apply {
                            put("role", "user")
                            put("parts", userParts)
                        }))
                        put("safetySettings", safetySettings)
                        put("generationConfig", JSONObject().apply {
                            put("temperature", 0.2)
                            put("responseMimeType", "application/json")
                        })
                    }

                    OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
                    val code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val respStr = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
                    conn.disconnect()

                    if (code !in 200..299) {
                        if (code == 404) continue
                        throw Exception("HTTP $code")
                    }

                    val raw = JSONObject(respStr)
                        .optJSONArray("candidates")?.optJSONObject(0)
                        ?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)
                        ?.optString("text", "")?.trim()
                        ?.removePrefix("```json")?.removePrefix("```")?.removeSuffix("```")?.trim() ?: ""

                    if (raw.isNotBlank()) {
                        val parsed = JSONObject(raw)
                        val arr = parsed.optJSONArray("checklist")
                        val checklist = mutableListOf<String>()
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val s = arr.optString(i, "").trim()
                                if (s.isNotBlank()) checklist.add(s)
                            }
                        }
                        val decision = AgentStepDecision(
                            action = parsed.optString("action", "DONE").uppercase(),
                            nodeId = parsed.optInt("nodeId", -1),
                            xPercent = parsed.optDouble("xPercent", -1.0).toFloat(),
                            yPercent = parsed.optDouble("yPercent", -1.0).toFloat(),
                            text = parsed.optString("text", ""),
                            appName = parsed.optString("appName", ""),
                            pressEnter = parsed.optBoolean("pressEnter", true),
                            status = parsed.optString("status", "Working..."),
                            checklist = checklist,
                            completedCount = parsed.optInt("completedCount", 0)
                        )
                        mainHandler.post { onResult(decision) }
                        return@Thread
                    }
                } catch (e: Exception) {
                    lastErr = e.localizedMessage ?: "Error"
                }
            }

            mainHandler.post {
                onResult(AgentStepDecision("DONE", status = "Agent error: $lastErr"))
            }
        }.start()
    }
}
