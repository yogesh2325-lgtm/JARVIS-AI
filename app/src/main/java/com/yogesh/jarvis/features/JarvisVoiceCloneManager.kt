package com.yogesh.jarvis.features

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

object JarvisVoiceCloneManager {
    private const val PREFS = "jarvis_ultra_prefs"
    private var recorder: MediaRecorder? = null
    private var player: MediaPlayer? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    fun getSampleFile(context: Context): File = File(context.filesDir, "user_real_voice.m4a")

    fun hasSample(context: Context): Boolean {
        val f = getSampleFile(context)
        return f.exists() && f.length() > 1500L
    }

    fun getElevenApiKey(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("eleven_api_key", "") ?: ""

    fun getElevenVoiceId(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("eleven_voice_id", "") ?: ""

    fun isClonedVoiceEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("eleven_clone_enabled", false)

    fun isCustomGreetingEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("real_voice_greeting_on", false)

    fun setCustomGreetingEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("real_voice_greeting_on", enabled).apply()
    }

    fun saveElevenConfig(context: Context, apiKey: String, voiceId: String, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("eleven_api_key", apiKey.trim())
            .putString("eleven_voice_id", voiceId.trim())
            .putBoolean("eleven_clone_enabled", enabled)
            .apply()
    }

    fun isClonedVoiceReady(context: Context): Boolean {
        return isClonedVoiceEnabled(context) &&
            getElevenApiKey(context).isNotBlank() &&
            getElevenVoiceId(context).isNotBlank()
    }

    fun startRecording(context: Context): Boolean {
        stopRecording()
        return try {
            val out = getSampleFile(context)
            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioEncodingBitRate(96000)
            rec.setAudioSamplingRate(44100)
            rec.setOutputFile(out.absolutePath)
            rec.prepare()
            rec.start()
            recorder = rec
            true
        } catch (_: Exception) {
            stopRecording()
            false
        }
    }

    fun stopRecording(): Boolean {
        return try {
            recorder?.stop()
            recorder?.release()
            recorder = null
            true
        } catch (_: Exception) {
            try { recorder?.release() } catch (_: Exception) {}
            recorder = null
            false
        }
    }

    fun importAudioUri(context: Context, uri: Uri): Boolean {
        return try {
            val out = getSampleFile(context)
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(out).use { output ->
                    input.copyTo(output)
                }
            }
            out.exists() && out.length() > 1500L
        } catch (_: Exception) {
            false
        }
    }

    fun playSample(context: Context): Boolean {
        val f = getSampleFile(context)
        if (!f.exists() || f.length() < 1000L) return false
        return playAudioFile(f)
    }

    fun playStartupGreetingIfEnabled(context: Context): Boolean {
        if (!isCustomGreetingEnabled(context) || !hasSample(context)) return false
        return playSample(context)
    }

    private fun playAudioFile(file: File): Boolean {
        return try {
            try { player?.stop(); player?.release() } catch (_: Exception) {}
            player = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener {
                    try { it.release() } catch (_: Exception) {}
                    if (player == it) player = null
                }
                prepare()
                start()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun cloneVoiceWithElevenLabs(
        context: Context,
        apiKey: String,
        voiceName: String,
        onDone: (Boolean, String) -> Unit
    ) {
        val key = apiKey.trim()
        val sample = getSampleFile(context)
        if (key.isBlank()) {
            mainHandler.post { onDone(false, "Pehle apni ElevenLabs API key daalo.") }
            return
        }
        if (!sample.exists() || sample.length() < 1500L) {
            mainHandler.post { onDone(false, "Pehle 15-20 sec ki real voice record ya select karo.") }
            return
        }
        Thread {
            try {
                val boundary = "----JarvisVoice${System.currentTimeMillis()}"
                val url = URL("https://api.elevenlabs.io/v1/voices/add")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 15000
                    readTimeout = 30000
                    setRequestProperty("xi-api-key", key)
                    setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                }
                DataOutputStream(conn.outputStream).use { dos ->
                    dos.writeBytes("--$boundary\r\n")
                    dos.writeBytes("Content-Disposition: form-data; name=\"name\"\r\n\r\n")
                    dos.write(voiceName.trim().ifBlank { "MyJarvisVoice" }.toByteArray(Charsets.UTF_8))
                    dos.writeBytes("\r\n")

                    dos.writeBytes("--$boundary\r\n")
                    dos.writeBytes("Content-Disposition: form-data; name=\"files\"; filename=\"voice_sample.m4a\"\r\n")
                    dos.writeBytes("Content-Type: audio/mp4\r\n\r\n")
                    FileInputStream(sample).use { fis -> fis.copyTo(dos) }
                    dos.writeBytes("\r\n--$boundary--\r\n")
                    dos.flush()
                }
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.readText().orEmpty()
                if (code in 200..299) {
                    val voiceId = JSONObject(body).optString("voice_id", "")
                    if (voiceId.isNotBlank()) {
                        saveElevenConfig(context, key, voiceId, true)
                        mainHandler.post { onDone(true, "Real Voice Clone READY! Voice ID: $voiceId") }
                    } else {
                        mainHandler.post { onDone(false, "Voice ID nahi mila: $body") }
                    }
                } else {
                    val msg = try { JSONObject(body).optJSONObject("detail")?.optString("message") ?: body } catch (_: Exception) { body }
                    mainHandler.post { onDone(false, "Clone error ($code): ${msg.take(90)}") }
                }
            } catch (e: Exception) {
                mainHandler.post { onDone(false, "Network error: ${e.message}") }
            }
        }.start()
    }

    fun speakWithClonedVoice(context: Context, text: String, onFallback: () -> Unit) {
        val key = getElevenApiKey(context)
        val voiceId = getElevenVoiceId(context).let { if (it.isBlank() || it == "Kdkz0RPvRYjuZ1OqDPeY") "EXAVITQu4vr4xnSDxMaL" else it }
        if (key.isBlank() || voiceId.isBlank()) {
            onFallback()
            return
        }
        Thread {
            try {
                val url = URL("https://api.elevenlabs.io/v1/text-to-speech/$voiceId")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 9000
                    readTimeout = 15000
                    setRequestProperty("xi-api-key", key)
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "audio/mpeg")
                }
                val payload = JSONObject()
                    .put("text", text.take(450))
                    .put("model_id", "eleven_multilingual_v2")
                    .toString()
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode in 200..299) {
                    val out = File(context.cacheDir, "jarvis_cloned_reply.mp3")
                    conn.inputStream.use { input ->
                        FileOutputStream(out).use { output -> input.copyTo(output) }
                    }
                    mainHandler.post {
                        if (!playAudioFile(out)) onFallback()
                    }
                } else {
                    onFallback()
                }
            } catch (_: Exception) {
                onFallback()
            }
        }.start()
    }
}
