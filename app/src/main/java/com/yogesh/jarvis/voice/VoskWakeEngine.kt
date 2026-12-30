package com.yogesh.jarvis.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream
import kotlin.math.sqrt

class VoskWakeEngine(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val isListening = AtomicBoolean(false)
    private val isDownloading = AtomicBoolean(false)

    @Volatile
    private var cachedModel: Model? = null
    private var listenThread: Thread? = null
    private var lastTriggerTime = 0L

    companion object {
        private const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-en-in-0.4.zip"
        private const val MODEL_ROOT_DIR = "vosk_en_in_model"
        private const val SAMPLE_RATE = 16000
        private const val WAKE_GRAMMAR = """["hey jarvis", "hi jarvis", "he jarvis", "a jarvis", "hey jarvish", "hey jarves", "ok jarvis", "okay jarvis", "hello jarvis", "jarvis", "hello", "haan", "kya", "nahi", "theek", "acha", "bhai", "arey", "chalo", "sun", "[unk]"]"""
        private val STRONG_PHRASE = Regex("""\b(hey|hi|he|a|ok|okay|hello)\s+(jarvis|jarvish|jarves)\b""")
        private val EXACT_SINGLE = Regex("""^\s*(jarvis|jarvish|jarves)\s*$""")
    }

    fun isModelInstalled(): Boolean = findModelDir(File(context.filesDir, MODEL_ROOT_DIR)) != null

    private fun findModelDir(dir: File): File? {
        if (!dir.exists() || !dir.isDirectory) return null
        if (File(dir, "conf").exists() && File(dir, "am").exists()) return dir
        dir.listFiles()?.forEach { child ->
            if (child.isDirectory) {
                val found = findModelDir(child)
                if (found != null) return found
            }
        }
        return null
    }

    fun start(
        onStatus: (String) -> Unit,
        onWakeDetected: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (!com.yogesh.jarvis.features.JarvisMasterControl.isEnabled(context)) return
        if (isListening.get()) return
        com.yogesh.jarvis.features.JarvisWakeHelper.saveRestart { start(onStatus, onWakeDetected, onError) }

        val existingDir = findModelDir(File(context.filesDir, MODEL_ROOT_DIR))
        if (existingDir != null) {
            startListeningThread(existingDir, onStatus, onWakeDetected, onError)
            return
        }

        if (isDownloading.getAndSet(true)) {
            mainHandler.post { onStatus("Offline Hey Jarvis model download ho raha hai...") }
            return
        }

        Thread {
            try {
                mainHandler.post { onStatus("Offline Hey Jarvis model download ho raha hai (36 MB, bas 1 baar)...") }
                val rootDir = File(context.filesDir, MODEL_ROOT_DIR).apply {
                    if (exists()) deleteRecursively()
                    mkdirs()
                }
                val zipFile = File(context.cacheDir, "vosk_model.zip")

                val conn = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                }
                val totalBytes = conn.contentLengthLong
                var downloaded = 0L
                var lastPct = -1

                BufferedInputStream(conn.inputStream).use { input ->
                    FileOutputStream(zipFile).use { out ->
                        val buf = ByteArray(16384)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            downloaded += n
                            if (totalBytes > 0) {
                                val pct = ((downloaded * 100) / totalBytes).toInt()
                                if (pct != lastPct && pct % 10 == 0) {
                                    lastPct = pct
                                    mainHandler.post { onStatus("Downloading Offline Wake AI: $pct%") }
                                }
                            }
                        }
                    }
                }
                conn.disconnect()

                mainHandler.post { onStatus("Extracting Offline Wake AI...") }
                val canonicalRoot = rootDir.canonicalPath
                ZipInputStream(BufferedInputStream(zipFile.inputStream())).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val outFile = File(rootDir, entry.name)
                        if (!outFile.canonicalPath.startsWith(canonicalRoot)) {
                            entry = zis.nextEntry
                            continue
                        }
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
                zipFile.delete()

                val modelDir = findModelDir(rootDir)
                isDownloading.set(false)
                if (modelDir == null) {
                    mainHandler.post { onError("Model extract fail ho gaya, dobara try karo.") }
                } else {
                    startListeningThread(modelDir, onStatus, onWakeDetected, onError)
                }
            } catch (e: Exception) {
                isDownloading.set(false)
                mainHandler.post { onError("Offline Wake model download nahi ho paya: ${e.localizedMessage}") }
            }
        }.start()
    }

    private fun calcRms(buf: ShortArray, len: Int): Double {
        if (len <= 0) return 0.0
        var sum = 0.0
        for (i in 0 until len) {
            val v = buf[i].toDouble()
            sum += v * v
        }
        return sqrt(sum / len)
    }

    @SuppressLint("MissingPermission")
    private fun startListeningThread(
        modelDir: File,
        onStatus: (String) -> Unit,
        onWakeDetected: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (isListening.getAndSet(true)) return

        val thread = Thread {
            var recorder: AudioRecord? = null
            var recognizer: Recognizer? = null
            var wakeTriggered = false
            val appCtx = com.yogesh.jarvis.features.JarvisCrashGuard.appContext ?: context.applicationContext
            try {
                val model = cachedModel ?: Model(modelDir.absolutePath).also { cachedModel = it }
                recognizer = Recognizer(model, SAMPLE_RATE.toFloat(), WAKE_GRAMMAR)

                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                val bufferSize = maxOf(minBuf * 2, 8192)
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )

                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    isListening.set(false)
                    com.yogesh.jarvis.features.JarvisWakeHelper.onStopCalled()
                    mainHandler.post { onError("Hardware mic initialize nahi ho paya.") }
                    return@Thread
                }

                recorder.startRecording()
                mainHandler.post { onStatus("OFFLINE 'HEY JARVIS' ACTIVE") }

                val shortBuf = ShortArray(2048)
                var partialStreak = 0
                var recentSpeechFrames = 0

                while (isListening.get() && !Thread.currentThread().isInterrupted) {
                    if (!com.yogesh.jarvis.features.JarvisMasterControl.isEnabled(appCtx)) {
                        isListening.set(false)
                        break
                    }
                    val read = recorder.read(shortBuf, 0, shortBuf.size)
                    if (read <= 0) continue

                    val rms = calcRms(shortBuf, read)
                    if (rms > 95.0) recentSpeechFrames = 12 else if (recentSpeechFrames > 0) recentSpeechFrames--

                    val isFinal = recognizer.acceptWaveForm(shortBuf, read)
                    val heard = if (isFinal) {
                        JSONObject(recognizer.result).optString("text", "")
                    } else {
                        JSONObject(recognizer.partialResult).optString("partial", "")
                    }.lowercase().trim()

                    if (heard.isBlank() || heard == "[unk]") {
                        if (isFinal) partialStreak = 0
                        continue
                    }

                    val matched = if (isFinal) {
                        partialStreak = 0
                        recentSpeechFrames > 0 && (STRONG_PHRASE.containsMatchIn(heard) || EXACT_SINGLE.matches(heard))
                    } else {
                        if (STRONG_PHRASE.containsMatchIn(heard) && recentSpeechFrames > 0) {
                            partialStreak = if (com.yogesh.jarvis.features.JarvisWakeGuard.isMediaPlaying(appCtx)) 0 else partialStreak + 1
                            partialStreak >= 2
                        } else {
                            partialStreak = 0
                            false
                        }
                    }

                    if (matched) {
                        val now = System.currentTimeMillis()
                        if (now - lastTriggerTime > 2400L) {
                            lastTriggerTime = now
                            wakeTriggered = true
                            isListening.set(false)
                            break
                        } else {
                            partialStreak = 0
                            recognizer.reset()
                        }
                    }
                }
            } catch (e: Exception) {
                if (isListening.get()) {
                    mainHandler.post { onError("Wake engine error: ${e.localizedMessage}") }
                }
            } finally {
                isListening.set(false)
                try { recorder?.stop() } catch (_: Exception) {}
                try { recorder?.release() } catch (_: Exception) {}
                try { recognizer?.close() } catch (_: Exception) {}
            }

            if (!com.yogesh.jarvis.features.JarvisMasterControl.isEnabled(appCtx)) return@Thread

            if (!wakeTriggered) {
                com.yogesh.jarvis.features.JarvisWakeGuard.scheduleWatchdog(appCtx, { isListening.get() }, 5000L)
            } else {
                if (com.yogesh.jarvis.features.JarvisWakeGuard.shouldAllowWake(appCtx, true)) {
                    com.yogesh.jarvis.features.JarvisWakeHelper.onWakeTriggered(appCtx) { isListening.get() }
                    com.yogesh.jarvis.features.JarvisWakeGuard.scheduleWatchdog(appCtx, { isListening.get() }, 14000L)
                    mainHandler.post { onWakeDetected() }
                } else {
                    com.yogesh.jarvis.features.JarvisWakeGuard.scheduleWatchdog(appCtx, { isListening.get() }, 2500L)
                }
            }
        }
        listenThread = thread
        thread.start()
    }

    fun stop() {
        isListening.set(false)
        listenThread?.interrupt()
        listenThread = null
    }

    fun destroy() {
        stop()
        try { cachedModel?.close() } catch (_: Exception) {}
        cachedModel = null
    }
}
