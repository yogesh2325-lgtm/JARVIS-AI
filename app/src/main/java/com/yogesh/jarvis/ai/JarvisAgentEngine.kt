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

data class AgentStepDecision(
    val action: String,          // OPEN_APP, CLICK_NODE, TYPE_NODE, SCROLL_DOWN, SCROLL_UP, BACK, WAIT, DONE
    val nodeId: Int = -1,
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
                You are JARVIS Autonomous Phone Agent on Android. Your job is to complete the user's multi-step goal by controlling the phone UI one step at a time.
                You will be given:
                1) GOAL (user's instruction, often in Hinglish/Hindi)
                2) CURRENT_APP package name
                3) SCREEN_ELEMENTS: numbered list of currently visible clickable/editable/text elements on screen like [0] CLICK "Search" or [3] INPUT "Add a comment..."
                4) PAST_STEPS: actions already executed

                Return ONLY valid JSON in this exact format:
                {
                  "action": "OPEN_APP|CLICK_NODE|TYPE_NODE|SCROLL_DOWN|SCROLL_UP|BACK|WAIT|DONE",
                  "nodeId": -1,
                  "text": "",
                  "appName": "",
                  "pressEnter": true,
                  "status": "Short Hinglish status of this step",
                  "checklist": ["Step 1", "Step 2", "Step 3", "Step 4"],
                  "completedCount": 1
                }

                Rules:
                - Break the GOAL into 3-5 short clear English/Hinglish checklist items and keep the SAME checklist across steps, incrementing completedCount as steps finish.
                - If the target app (e.g. Instagram, YouTube, WhatsApp, Chrome) is not open yet, use action="OPEN_APP" with appName="instagram" (or exact English app name).
                - To tap a button/icon/profile/reel, pick its exact integer nodeId from SCREEN_ELEMENTS and use action="CLICK_NODE".
                - To type into a search bar or comment box, pick the INPUT nodeId and use action="TYPE_NODE" with text="..." and pressEnter=true for search bars (false if a separate Post/Send button must be clicked next).
                - On Instagram:
                  * First tap Search icon (magnifying glass / "Search and explore"), then tap/type in the Search input box, then tap the matching account row, then tap "Follow" (if not already "Following"), then tap the Reels tab or first reel/post, then tap Comment icon, then TYPE_NODE in "Add a comment...", then tap "Post" button!
                - Never repeat the exact same failed CLICK_NODE twice in a row; if stuck, try SCROLL_DOWN or a nearby nodeId.
                - When the entire goal is finished, return action="DONE" with completedCount equal to checklist size.
            """.trimIndent()

            val userContent = buildString {
                appendLine("GOAL: $goal")
                appendLine("CURRENT_APP: $currentAppPkg")
                appendLine("PAST_STEPS:")
                if (pastSteps.isEmpty()) appendLine("- None yet")
                else pastSteps.takeLast(10).forEach { appendLine("- $it") }
                appendLine("SCREEN_ELEMENTS:")
                appendLine(screenElementsMap.ifBlank { "(No elements visible yet)" })
            }

            val models = listOf(
                preferredModel.trim(),
                "gemini-2.5-flash",
                "gemini-2.0-flash"
            ).filter { it.isNotBlank() }.distinct()

            var lastErr = "Network error"
            for (model in models) {
                try {
                    val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=${apiKey.trim()}"
                    val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                        connectTimeout = 15000
                        readTimeout = 25000
                        doOutput = true
                    }

                    val body = JSONObject().apply {
                        put("systemInstruction", JSONObject().apply {
                            put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                        })
                        put("contents", JSONArray().put(JSONObject().apply {
                            put("role", "user")
                            put("parts", JSONArray().put(JSONObject().put("text", userContent)))
                        }))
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
