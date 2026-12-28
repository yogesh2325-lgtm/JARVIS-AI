package com.yogesh.jarvis

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.yogesh.jarvis.service.JarvisOverlayService

class JarvisMiniListenActivity : ComponentActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private val statusText = mutableStateOf("● J.A.R.V.I.S SUN RAHA HAI...")
    private val liveText = mutableStateOf("Command bolo (tap bahar = cancel)")
    private var finishedAlready = false
    private var micRetried = false

    private val watchdog = Runnable {
        if (!finishedAlready) {
            notifyService(JarvisOverlayService.ACTION_RESUME_WAKE, null)
            closeSilently()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
                setShowWhenLocked(true)
                setTurnScreenOn(true)
            }
            @Suppress("DEPRECATION")
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } catch (_: Throwable) {}
        try { com.yogesh.jarvis.features.JarvisCrashGuard.install(this) } catch (_: Throwable) {}

        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!hasMic || !SpeechRecognizer.isRecognitionAvailable(this)) {
            notifyService(JarvisOverlayService.ACTION_RESUME_WAKE, null)
            closeSilently()
            return
        }

        setContent {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable {
                        notifyService(JarvisOverlayService.ACTION_RESUME_WAKE, null)
                        closeSilently()
                    },
                contentAlignment = Alignment.TopCenter
            ) {
                Column(
                    modifier = Modifier
                        .statusBarsPadding()
                        .padding(top = 14.dp, start = 20.dp, end = 20.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xEB030D1A))
                        .border(1.5.dp, Color(0xFF00FFB2), RoundedCornerShape(22.dp))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = statusText.value,
                        color = Color(0xFF00FFB2),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.5.sp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = liveText.value,
                        color = Color.White,
                        fontSize = 14.sp
                    )
                }
            }
        }

        handler.postDelayed(watchdog, 15000L)
        handler.postDelayed({ startMic() }, 550L)
    }

    private fun startMic() {
        if (finishedAlready) return
        try {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        statusText.value = "● MIC ACTIVE — BOLO..."
                    }
                    override fun onBeginningOfSpeech() {
                        handler.removeCallbacks(watchdog)
                        handler.postDelayed(watchdog, 15000L)
                    }
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        statusText.value = "● PROCESSING..."
                    }
                    override fun onError(error: Int) {
            if (!finishedAlready && !micRetried && (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_AUDIO || error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_NO_MATCH)) {
                micRetried = true
                try { speechRecognizer?.cancel(); speechRecognizer?.destroy() } catch (_: Exception) {}
                speechRecognizer = null
                handler.postDelayed({ startMic() }, 450L)
                return
            }
                        if (finishedAlready) return
                        statusText.value = "● AAWAZ NAHI AAYI"
                        liveText.value = "Dobara bubble tap karke bolo"
                        notifyService(JarvisOverlayService.ACTION_RESUME_WAKE, null)
                        handler.postDelayed({ closeSilently() }, 650L)
                    }
                    override fun onResults(results: Bundle?) {
                        if (finishedAlready) return
                        val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()?.trim() ?: ""
                        if (spoken.isNotBlank()) {
                            liveText.value = spoken
                            notifyService(JarvisOverlayService.ACTION_BG_COMMAND, spoken)
                            handler.postDelayed({ closeSilently() }, 250L)
                        } else {
                            notifyService(JarvisOverlayService.ACTION_RESUME_WAKE, null)
                            closeSilently()
                        }
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        val p = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()?.trim()
                        if (!p.isNullOrBlank()) liveText.value = p
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            speechRecognizer?.startListening(intent)
        } catch (e: Exception) {
            notifyService(JarvisOverlayService.ACTION_RESUME_WAKE, null)
            closeSilently()
        }
    }

    private fun notifyService(actionName: String, spokenText: String?) {
        val svc = Intent(this, JarvisOverlayService::class.java).apply {
            action = actionName
            if (spokenText != null) putExtra("SPOKEN_TEXT", spokenText)
        }
        try {
            startService(svc)
        } catch (_: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc)
        }
    }

    private fun closeSilently() {
        if (finishedAlready) return
        finishedAlready = true
        handler.removeCallbacksAndMessages(null)
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {}
        speechRecognizer = null
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {}
        speechRecognizer = null
        super.onDestroy()
    }
}
