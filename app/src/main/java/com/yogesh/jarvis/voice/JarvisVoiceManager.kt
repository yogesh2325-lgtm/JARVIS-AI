package com.yogesh.jarvis.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale

class JarvisVoiceManager(
    private val context: Context,
    private val onListeningStateChanged: (Boolean) -> Unit,
    private val onSpeakingStateChanged: (Boolean) -> Unit,
    private val onRmsChanged: (Float) -> Unit,
    private val onPartialResult: (String) -> Unit,
    private val onFinalResult: (String) -> Unit,
    private val onError: (String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var isTtsReady = false

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                try {
                    configureBestHindiVoice(tts)
                    applyUserVoiceSettings(context, tts)
                com.yogesh.jarvis.features.JarvisProfileManager.applyCustomSpeedPitch(context, tts)
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) { mainHandler.post { onSpeakingStateChanged(true) } }
                        override fun onDone(utteranceId: String?) { mainHandler.post { onSpeakingStateChanged(false) } }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) { mainHandler.post { onSpeakingStateChanged(false) } }
                    })
                    isTtsReady = true
                } catch (_: Exception) {}
            }
        }
    }

    companion object {
        fun applyUserVoiceSettings(context: Context, engine: TextToSpeech?) {
            if (engine == null) return
            val prefs = context.getSharedPreferences("jarvis_ultra_prefs", Context.MODE_PRIVATE)
            val rate = prefs.getFloat("voice_rate", 1.03f).coerceIn(0.6f, 1.5f)
            val pitch = prefs.getFloat("voice_pitch", 0.96f).coerceIn(0.6f, 1.5f)
            engine.setSpeechRate(rate)
            engine.setPitch(pitch)
        }

        fun configureBestHindiVoice(engine: TextToSpeech?) {
            if (engine == null) return
            val hiLocale = Locale("hi", "IN")
            val res = engine.setLanguage(hiLocale)
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.setLanguage(Locale("en", "IN"))
            }
            try {
                val voices = engine.voices ?: return
                val bestHindi: Voice? = voices
                    .filter { it.locale.language.equals("hi", true) && !it.isNetworkConnectionRequired }
                    .maxByOrNull { it.quality }
                    ?: voices.filter { it.locale.language.equals("hi", true) }.maxByOrNull { it.quality }
                if (bestHindi != null) engine.voice = bestHindi
            } catch (_: Exception) {}
        }
    }

    fun startListening() {
        mainHandler.post {
            try { tts?.stop() } catch (_: Exception) {}
            onSpeakingStateChanged(false)
            JarvisSoundFx.playWakeChirp(context)

            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                onError("Google Speech Recognition phone mein active nahi hai.")
                return@post
            }

            try {
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
            } catch (_: Exception) {}

            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) { onListeningStateChanged(true); onError("") }
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) { onRmsChanged(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)) }
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() { onListeningStateChanged(false); onRmsChanged(0f) }
                    override fun onError(error: Int) {
                        onListeningStateChanged(false)
                        onRmsChanged(0f)
                        val msg = when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH -> "Samajh nahi aaya, dobara bolo."
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Aawaz nahi aayi, dobara try karo."
                            SpeechRecognizer.ERROR_NETWORK -> "Internet connection check karo."
                            else -> "Mic error ($error), dobara tap karo."
                        }
                        onError(msg)
                    }
                    override fun onResults(results: Bundle?) {
                        onListeningStateChanged(false)
                        onRmsChanged(0f)
                        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                        if (!text.isNullOrBlank()) onFinalResult(text)
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
                        if (!partial.isNullOrBlank()) onPartialResult(partial)
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            speechRecognizer?.startListening(intent)
        }
    }

    fun stopListening() {
        mainHandler.post {
            try { speechRecognizer?.stopListening() } catch (_: Exception) {}
            onListeningStateChanged(false)
            onRmsChanged(0f)
        }
    }

    fun speak(text: String) {
        if (text.isNotBlank() && com.yogesh.jarvis.features.JarvisVoiceCloneManager.isClonedVoiceReady(context)) {
            com.yogesh.jarvis.features.JarvisVoiceCloneManager.speakWithClonedVoice(context, text) {
                mainHandler.post {
                    if (isTtsReady) {
                        applyUserVoiceSettings(context, tts)
                        com.yogesh.jarvis.features.JarvisProfileManager.applyCustomSpeedPitch(context, tts)
                        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis_fb")
                    }
                }
            }
            return
        }
        mainHandler.post {
            if (isTtsReady && text.isNotBlank()) {
                applyUserVoiceSettings(context, tts)
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "JARVIS_TTS")
            }
        }
    }

    fun destroy() {
        mainHandler.post {
            try { speechRecognizer?.cancel(); speechRecognizer?.destroy() } catch (_: Exception) {}
            try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
        }
    }
}
