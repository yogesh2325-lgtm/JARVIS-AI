package com.yogesh.jarvis.features

import android.content.Context
import android.util.Base64
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object JarvisScreenLooker {
    fun extractNodeText(root: AccessibilityNodeInfo?): String {
        if (root == null) return ""
        val lines = mutableListOf<String>()
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 14 || lines.size >= 65) return
            val t = node.text?.toString()?.trim().orEmpty()
            val d = node.contentDescription?.toString()?.trim().orEmpty()
            if (t.isNotBlank() && t.length <= 140) lines.add(t)
            else if (d.isNotBlank() && d.length <= 140) lines.add(d)
            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1)
            }
        }
        walk(root, 0)
        return lines.distinct().joinToString(" | ").take(2400)
    }

    fun describeScreen(
        context: Context,
        apiKey: String,
        appPkg: String,
        uiText: String,
        jpegBytes: ByteArray?,
        userPrompt: String,
        onResult: (String) -> Unit
    ) {
        if (apiKey.isBlank()) {
            onResult("Screen samjhane ke liye Settings mein Gemini API key set karo.")
            return
        }
        val uName = JarvisProfileManager.getUserName(context)
        Thread {
            try {
                val prompt = "Tum $uName ke best friend AI assistant ho. Abhi phone par app '$appPkg' khula hai. " +
                    "User ne pucha: '$userPrompt'. " +
                    "Screen ka visible text: '$uiText'. " +
                    "Screenshot aur text dekh kar 2-3 chhoti, natural Hinglish lines mein batao ki screen par exactly kya chal raha hai (friendly human tone, koi markdown/stars nahi)."

                val parts = JSONArray()
                parts.put(JSONObject().put("text", prompt))
                if (jpegBytes != null && jpegBytes.isNotEmpty()) {
                    val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
                    parts.put(
                        JSONObject().put(
                            "inline_data",
                            JSONObject().put("mime_type", "image/jpeg").put("data", b64)
                        )
                    )
                }

                val body = JSONObject().put(
                    "contents",
                    JSONArray().put(JSONObject().put("role", "user").put("parts", parts))
                )

                val url = URL(if (apiKey.trim().startsWith("AQ.")) "https://aiplatform.googleapis.com/v1/publishers/google/models/gemini-2.5-flash:generateContent?key=${apiKey.trim()}" else "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=${apiKey.trim()}")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 10000
                    readTimeout = 16000
                    setRequestProperty("Content-Type", "application/json")
                }
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val resp = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.readText().orEmpty()
                if (code in 200..299) {
                    val root = JSONObject(resp)
                    val ans = root.optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                        ?.optJSONObject(0)
                        ?.optString("text", "")
                        ?.replace("*", "")
                        ?.trim()
                        .orEmpty()
                    onResult(ans.ifBlank { "Screen par '$appPkg' khula hai, par clear detail read nahi ho paayi." })
                } else {
                    onResult("Screen abhi read nahi ho paayi (API $code), dobara try karo.")
                }
            } catch (_: Exception) {
                onResult("Internet slow hone ki wajah se screen analyze nahi ho paayi.")
            }
        }.start()
    }
}
