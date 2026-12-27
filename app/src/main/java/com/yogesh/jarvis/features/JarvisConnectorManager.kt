package com.yogesh.jarvis.features

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

object JarvisConnectorManager {
    private const val PREFS = "jarvis_ultra_prefs"
    private val mainHandler = Handler(Looper.getMainLooper())

    fun getWebhookUrl(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("connector_webhook_url", "") ?: ""

    fun getAuthToken(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("connector_auth_token", "") ?: ""

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("connector_enabled", false)

    fun saveConfig(context: Context, url: String, token: String, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("connector_webhook_url", url.trim())
            .putString("connector_auth_token", token.trim())
            .putBoolean("connector_enabled", enabled)
            .apply()
    }

    fun isReady(context: Context): Boolean = isEnabled(context) && getWebhookUrl(context).startsWith("http")

    fun testConnection(context: Context, urlStr: String, token: String, onResult: (Boolean, String) -> Unit) {
        val cleanUrl = urlStr.trim()
        if (!cleanUrl.startsWith("http")) {
            mainHandler.post { onResult(false, "Valid https:// webhook URL daalo.") }
            return
        }
        sendPayload(context, cleanUrl, token.trim(), "PING_TEST") { ok, msg ->
            mainHandler.post { onResult(ok, msg) }
        }
    }

    fun tryHandleConnectorVoice(context: Context, spokenText: String, onReply: (String) -> Unit): Boolean {
        if (!isReady(context)) return false
        val q = spokenText.lowercase(Locale.getDefault())
        val triggers = listOf(
            "video banao", "video bana do", "shorts banao", "reel banao", "auto video",
            "वीडियो बनाओ", "वीडियो बना दो", "workflow", "connector", "cloud task",
            "gmail", "email bhejo", "mail bhejo", "mail padho", "google drive", "youtube upload"
        )
        if (triggers.none { q.contains(it) }) return false

        val url = getWebhookUrl(context)
        val token = getAuthToken(context)
        sendPayload(context, url, token, spokenText) { _, msg ->
            mainHandler.post { onReply(msg) }
        }
        return true
    }

    private fun sendPayload(
        context: Context,
        urlStr: String,
        token: String,
        command: String,
        onDone: (Boolean, String) -> Unit
    ) {
        val uName = JarvisProfileManager.getUserName(context)
        val aiName = JarvisProfileManager.getAiName(context)
        Thread {
            try {
                val url = URL(urlStr)
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 12000
                    readTimeout = 25000
                    setRequestProperty("Content-Type", "application/json")
                    if (token.isNotBlank()) {
                        setRequestProperty("Authorization", "Bearer $token")
                    }
                }
                val body = JSONObject()
                    .put("command", command)
                    .put("user", uName)
                    .put("assistant", aiName)
                    .put("source", "jarvis_android_v6")
                    .put("timestamp", System.currentTimeMillis())
                    .toString()
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }

                val code = conn.responseCode
                val resp = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.readText().orEmpty().trim()
                if (code in 200..299) {
                    val reply = try {
                        val j = JSONObject(resp)
                        j.optString("reply").ifBlank {
                            j.optString("message").ifBlank { j.optString("status", "Connector task complete!") }
                        }
                    } catch (_: Exception) {
                        resp.take(220).ifBlank { "Cloud Connector connected! Task complete." }
                    }
                    onDone(true, reply)
                } else {
                    onDone(false, "Connector error ($code): ${resp.take(90)}")
                }
            } catch (e: Exception) {
                onDone(false, "Connector server reachable nahi hai: ${e.message}")
            }
        }.start()
    }
}
