package com.yogesh.jarvis.features

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

object JarvisSwaraVoice {
    private const val TTS_URL = "https://jarvis-cloud-bridge-9hu8.onrender.com/tts"
    private const val BRIDGE_TOKEN = "yogesh123"
    private const val VOICE_NAME = "hi-IN-SwaraNeural"
    private const val VOICE_RATE = "+2%"
    private const val VOICE_PITCH = "+4Hz"
    private const val FALLBACK_VOICE = "en-IN-NeerjaNeural"

    private val genCounter = AtomicInteger(0)
    private val playerLock = Any()
    private var mediaPlayer: MediaPlayer? = null
    private var activeFile: File? = null

    fun stop() {
        genCounter.incrementAndGet()
        releasePlayer()
    }

    fun speak(context: Context?, rawText: String, onFallback: () -> Unit) {
        val clean = rawText
            .replace(Regex("https?://\\S+"), "")
            .replace(Regex("[*#`_~<>]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(650)

        if (clean.isEmpty()) return
        if (context == null) {
            runOnMain(onFallback)
            return
        }

        val appCtx = context.applicationContext
        val myGen = genCounter.incrementAndGet()
        releasePlayer()

        thread(start = true) {
            var tempFile: File? = null
            try {
                val conn = (URL(TTS_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15000
                    readTimeout = 22000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("X-Jarvis-Token", BRIDGE_TOKEN)
                }

                val payload = JSONObject()
                    .put("token", BRIDGE_TOKEN)
                    .put("text", clean)
                    .put("voice", VOICE_NAME)
                    .put("rate", VOICE_RATE)
                    .put("pitch", VOICE_PITCH)
                    .toString()

                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

                val code = conn.responseCode
                if (code !in 200..299) {
                    if (myGen == genCounter.get()) runOnMain(onFallback)
                    return@thread
                }

                val outFile = File(appCtx.cacheDir, "jarvis_swara_$myGen.mp3")
                tempFile = outFile
                conn.inputStream.use { input ->
                    FileOutputStream(outFile).use { output ->
                        input.copyTo(output)
                    }
                }

                if (myGen != genCounter.get()) {
                    try { outFile.delete() } catch (_: Throwable) {}
                    return@thread
                }

                if (!outFile.exists() || outFile.length() < 400L) {
                    try { outFile.delete() } catch (_: Throwable) {}
                    runOnMain(onFallback)
                    return@thread
                }

                playAudioFile(outFile, myGen, onFallback)
            } catch (_: Throwable) {
                try { tempFile?.delete() } catch (_: Throwable) {}
                if (myGen == genCounter.get()) runOnMain(onFallback)
            }
        }
    }

    private fun playAudioFile(file: File, myGen: Int, onFallback: () -> Unit) {
        synchronized(playerLock) {
            if (myGen != genCounter.get()) {
                try { file.delete() } catch (_: Throwable) {}
                return
            }
            releasePlayerLocked()
            try {
                val mp = MediaPlayer()
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                mp.setDataSource(file.absolutePath)
                mp.setOnCompletionListener { releasePlayer() }
                mp.setOnErrorListener { _, _, _ ->
                    releasePlayer()
                    if (myGen == genCounter.get()) runOnMain(onFallback)
                    true
                }
                mp.prepare()
                mediaPlayer = mp
                activeFile = file
                mp.start()
            } catch (_: Throwable) {
                try { file.delete() } catch (_: Throwable) {}
                if (myGen == genCounter.get()) runOnMain(onFallback)
            }
        }
    }

    private fun releasePlayer() {
        synchronized(playerLock) { releasePlayerLocked() }
    }

    private fun releasePlayerLocked() {
        try {
            mediaPlayer?.let { mp ->
                if (mp.isPlaying) mp.stop()
                mp.reset()
                mp.release()
            }
        } catch (_: Throwable) {}
        mediaPlayer = null
        try { activeFile?.delete() } catch (_: Throwable) {}
        activeFile = null
    }

    private fun runOnMain(block: () -> Unit) {
        Handler(Looper.getMainLooper()).post {
            try { block() } catch (_: Throwable) {}
        }
    }
}
