package com.yogesh.jarvis.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yogesh.jarvis.MainActivity
import com.yogesh.jarvis.actions.PhoneController
import com.yogesh.jarvis.ai.BrainResponse
import com.yogesh.jarvis.ai.GeminiBrain
import java.util.Locale
import kotlin.math.abs

class JarvisOverlayService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var bubbleView: TextView? = null
    private var bubbleBg: GradientDrawable? = null

    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var isTtsReady = false

    private lateinit var phoneController: PhoneController
    private lateinit var geminiBrain: GeminiBrain
    private lateinit var audioManager: AudioManager
    private var focusRequest: AudioFocusRequest? = null

    private var isTakingCommand = false
    private var isListeningNow = false
    private var isDestroyed = false
    private val bgHistory = mutableListOf<Pair<String, String>>()

    companion object {
        var isRunning by mutableStateOf(false)
        var isWakeMode by mutableStateOf(false)
        const val CHANNEL_ID = "jarvis_bg_channel"
        const val ACTION_SET_WAKE = "com.yogesh.jarvis.SET_WAKE"
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        isDestroyed = false
        phoneController = PhoneController(this)
        geminiBrain = GeminiBrain()
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager

        initTts()
        startForegroundNotification()
        showFloatingBubble()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_SET_WAKE) {
            val enable = intent.getBooleanExtra("ENABLE", false)
            setWakeModeEnabled(enable)
        }
        return START_STICKY
    }

    private fun initTts() {
        tts = TextToSpeech(applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                try {
                    val res = tts?.setLanguage(Locale("hi", "IN"))
                    if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                        tts?.setLanguage(Locale("en", "IN"))
                    }
                    tts?.setSpeechRate(1.02f)
                    tts?.setPitch(0.96f)
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            mainHandler.post { updateBubbleVisual("SPEAKING") }
                        }
                        override fun onDone(utteranceId: String?) {
                            mainHandler.post {
                                if (utteranceId == "WAKE_ACK") {
                                    startCommandListening()
                                } else {
                                    abandonMediaPause()
                                    if (isWakeMode) {
                                        updateBubbleVisual("WAKE")
                                        scheduleWakeListening(700L)
                                    } else {
                                        updateBubbleVisual("IDLE")
                                    }
                                }
                            }
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            mainHandler.post {
                                abandonMediaPause()
                                updateBubbleVisual(if (isWakeMode) "WAKE" else "IDLE")
                                if (isWakeMode) scheduleWakeListening(900L)
                            }
                        }
                    })
                    isTtsReady = true
                } catch (_: Exception) {}
            }
        }
    }

    private fun speakBg(text: String, utteranceId: String = "REPLY") {
        mainHandler.post {
            if (text.isBlank()) {
                abandonMediaPause()
                updateBubbleVisual(if (isWakeMode) "WAKE" else "IDLE")
                if (isWakeMode) scheduleWakeListening(600L)
                return@post
            }
            if (isTtsReady) {
                pauseMediaForCommand()
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            } else {
                abandonMediaPause()
                updateBubbleVisual(if (isWakeMode) "WAKE" else "IDLE")
            }
        }
    }

    private fun pauseMediaForCommand() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(false)
                    .build()
                focusRequest = req
                audioManager.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(
                    null,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
                )
            }
        } catch (_: Exception) {}
    }

    private fun abandonMediaPause() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
                focusRequest = null
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(null)
            }
        } catch (_: Exception) {}
    }

    private fun setWakeModeEnabled(enable: Boolean) {
        isWakeMode = enable
        mainHandler.removeCallbacksAndMessages(null)
        if (enable) {
            updateBubbleVisual("WAKE")
            speakBg("Hands free mode on. Bas Hey Jarvis bolo.", "REPLY")
        } else {
            isTakingCommand = false
            stopRecognizer()
            abandonMediaPause()
            updateBubbleVisual("IDLE")
        }
    }

    private fun startForegroundNotification() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "JARVIS Background Assistant",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
        }

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("J.A.R.V.I.S Background Active")
            .setContentText("Tap bubble = Background Mic | Long press = Full HUD")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()

        startForeground(101, notification)
    }

    private fun showFloatingBubble() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val density = resources.displayMetrics.density
        val sizePx = (56 * density).toInt()

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#E6030D1A"))
            setStroke((3 * density).toInt(), Color.parseColor("#00E5FF"))
        }
        bubbleBg = bg

        val bubble = TextView(this).apply {
            text = "J"
            textSize = 19f
            setTextColor(Color.parseColor("#00E5FF"))
            gravity = Gravity.CENTER
            background = bg
            elevation = 16f
        }

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 360
        }

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var downTime = 0L

        bubble.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    downTime = System.currentTimeMillis()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - touchX).toInt()
                    params.y = initialY + (event.rawY - touchY).toInt()
                    windowManager?.updateViewLayout(bubble, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = abs(event.rawX - touchX)
                    val dy = abs(event.rawY - touchY)
                    val heldMs = System.currentTimeMillis() - downTime
                    if (dx < 16 && dy < 16) {
                        if (heldMs > 600) {
                            // Long press -> Open Full JARVIS HUD
                            val intent = Intent(this, MainActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                            }
                            startActivity(intent)
                        } else {
                            // Single tap -> Listen directly in background (NO UI popup!)
                            if (isTakingCommand && isListeningNow) {
                                isTakingCommand = false
                                stopRecognizer()
                                abandonMediaPause()
                                updateBubbleVisual(if (isWakeMode) "WAKE" else "IDLE")
                                if (isWakeMode) scheduleWakeListening(800L)
                            } else {
                                startCommandListening()
                            }
                        }
                    }
                    true
                }
                else -> false
            }
        }

        bubbleView = bubble
        windowManager?.addView(bubble, params)
    }

    private fun updateBubbleVisual(mode: String) {
        mainHandler.post {
            val density = resources.displayMetrics.density
            val (hex, label) = when (mode) {
                "LISTENING" -> "#00FFB2" to "●"
                "THINKING" -> "#FFB703" to "..."
                "SPEAKING" -> "#38BDF8" to "♪"
                "WAKE" -> "#A855F7" to "J"
                else -> "#00E5FF" to "J"
            }
            val color = Color.parseColor(hex)
            bubbleBg?.setStroke((3 * density).toInt(), color)
            bubbleView?.setTextColor(color)
            bubbleView?.text = label
        }
    }

    private fun scheduleWakeListening(delayMs: Long) {
        if (isDestroyed || !isWakeMode || isTakingCommand) return
        mainHandler.postDelayed({
            if (!isDestroyed && isWakeMode && !isTakingCommand) {
                startSpeechSession(commandMode = false)
            }
        }, delayMs)
    }

    private fun startCommandListening() {
        mainHandler.post {
            mainHandler.removeCallbacksAndMessages(null)
            isTakingCommand = true
            try { tts?.stop() } catch (_: Exception) {}
            // Pause Reel / YouTube audio so phone sound doesn't interfere!
            pauseMediaForCommand()
            updateBubbleVisual("LISTENING")
            mainHandler.postDelayed({
                if (!isDestroyed) startSpeechSession(commandMode = true)
            }, 220L)
        }
    }

    private fun stopRecognizer() {
        mainHandler.post {
            isListeningNow = false
            try {
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
            } catch (_: Exception) {}
            speechRecognizer = null
        }
    }

    private fun startSpeechSession(commandMode: Boolean) {
        mainHandler.post {
            if (isDestroyed) return@post
            try {
                stopRecognizer()
                if (!SpeechRecognizer.isRecognitionAvailable(this)) return@post

                isListeningNow = true
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                    setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {
                            if (commandMode) updateBubbleVisual("LISTENING")
                            else updateBubbleVisual("WAKE")
                        }
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {
                            isListeningNow = false
                        }
                        override fun onError(error: Int) {
                            isListeningNow = false
                            if (commandMode) {
                                isTakingCommand = false
                                abandonMediaPause()
                                updateBubbleVisual(if (isWakeMode) "WAKE" else "IDLE")
                                if (isWakeMode) scheduleWakeListening(900L)
                            } else if (isWakeMode) {
                                val retryDelay = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1400L else 650L
                                scheduleWakeListening(retryDelay)
                            }
                        }
                        override fun onResults(results: Bundle?) {
                            isListeningNow = false
                            val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()?.trim() ?: ""

                            if (commandMode) {
                                isTakingCommand = false
                                if (spoken.isNotBlank()) {
                                    processBackgroundCommand(spoken)
                                } else {
                                    abandonMediaPause()
                                    updateBubbleVisual(if (isWakeMode) "WAKE" else "IDLE")
                                    if (isWakeMode) scheduleWakeListening(700L)
                                }
                            } else {
                                // STRICT ANTI-REEL FILTER: Ignore EVERYTHING unless exact wake word is spoken!
                                val extractedCmd = extractCommandAfterWakeWord(spoken)
                                if (extractedCmd != null) {
                                    if (extractedCmd.length >= 2) {
                                        // User said e.g. "Hey Jarvis next reel" in one sentence!
                                        pauseMediaForCommand()
                                        processBackgroundCommand(extractedCmd)
                                    } else {
                                        // User only said "Hey Jarvis" -> Pause Reel, say "Haan bolo", then listen!
                                        speakBg("Haan Yogesh", "WAKE_ACK")
                                    }
                                } else {
                                    // Probably Reel/TV/background noise -> 100% IGNORE!
                                    if (isWakeMode) scheduleWakeListening(450L)
                                }
                            }
                        }
                        override fun onPartialResults(partialResults: Bundle?) {}
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                }

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                speechRecognizer?.startListening(intent)
            } catch (_: Exception) {
                isListeningNow = false
                if (commandMode) {
                    isTakingCommand = false
                    abandonMediaPause()
                }
                if (isWakeMode) scheduleWakeListening(1200L)
            }
        }
    }

    /**
     * Returns null if wake word is NOT found (completely ignoring Reels/video audio).
     * Returns "" if only "Hey Jarvis" was spoken.
     * Returns remaining command text if spoken in one breath (e.g. "Hey Jarvis next reel").
     */
    private fun extractCommandAfterWakeWord(rawText: String): String? {
        val lower = rawText.lowercase().trim()
        if (lower.isBlank()) return null

        val wakeTriggers = listOf(
            "hey jarvis", "ok jarvis", "hi jarvis", "jarvis", "jarvish",
            "हे जार्विस", "ओके जार्विस", "हाय जार्विस", "जार्विस", "जारविश"
        )
        for (trigger in wakeTriggers) {
            val idx = lower.indexOf(trigger)
            if (idx != -1) {
                return rawText.substring(idx + trigger.length).trim()
            }
        }
        return null
    }

    private fun processBackgroundCommand(spokenText: String) {
        val prefs = getSharedPreferences("jarvis_ultra_prefs", Context.MODE_PRIVATE)
        val apiKey = prefs.getString("gemini_api_key", "") ?: ""
        val model = prefs.getString("gemini_model", "gemini-2.5-flash") ?: "gemini-2.5-flash"

        // Fast-path instant commands (no internet delay for Reels!)
        val q = spokenText.lowercase().trim()
        when {
            q.contains("auto scroll") || q.contains("ऑटो स्क्रॉल") -> {
                if (q.contains("stop") || q.contains("band") || q.contains("बंद")) {
                    executeBackgroundAction(BrainResponse("AUTO_SCROLL_STOP", reply = "Auto scroll band kar diya."))
                    return
                } else {
                    val secs = Regex("\\d+").find(q)?.value ?: "12"
                    executeBackgroundAction(BrainResponse("AUTO_SCROLL_START", target = secs, reply = "Auto scroll chalu kar diya."))
                    return
                }
            }
            q.contains("next reel") || q.contains("agla reel") || q.contains("अगला रील") || q.contains("अगला वीडियो") || q.contains("next video") || q.contains("scroll") || q.contains("स्क्रॉल") -> {
                executeBackgroundAction(BrainResponse("SCROLL_NEXT"))
                return
            }
            q.contains("previous reel") || q.contains("pichhla reel") || q.contains("पिछला रील") || q.contains("पिछला वीडियो") -> {
                executeBackgroundAction(BrainResponse("SCROLL_PREV"))
                return
            }
            q.contains("back") || q.contains("बैक") || q.contains("वापस") -> {
                executeBackgroundAction(BrainResponse("NAV_BACK"))
                return
            }
            q.contains("home") || q.contains("होम") -> {
                executeBackgroundAction(BrainResponse("NAV_HOME"))
                return
            }
        }

        if (apiKey.isBlank()) {
            // Basic offline fallback
            when {
                q.contains("flashlight") || q.contains("torch") || q.contains("टॉर्च") || q.contains("फ्लैशलाइट") -> {
                    val off = q.contains("off") || q.contains("band") || q.contains("ऑफ") || q.contains("बंद")
                    executeBackgroundAction(BrainResponse(if (off) "FLASHLIGHT_OFF" else "FLASHLIGHT_ON"))
                }
                q.contains("battery") || q.contains("बैटरी") -> executeBackgroundAction(BrainResponse("BATTERY"))
                q.contains("open ") || q.contains("ओपन") || q.contains("kholo") || q.contains("खोलो") -> {
                    val app = q.replace("open", "").replace("ओपन", "").replace("kholo", "").replace("खोलो", "").trim()
                    executeBackgroundAction(BrainResponse("OPEN_APP", target = app))
                }
                else -> speakBg("Full smart control ke liye app mein API key daal do.")
            }
            return
        }

        updateBubbleVisual("THINKING")
        bgHistory.add("YOGESH" to spokenText)
        if (bgHistory.size > 8) bgHistory.removeAt(0)

        geminiBrain.think(apiKey, model, spokenText, bgHistory) { response ->
            if (response.reply.isNotBlank()) {
                bgHistory.add("JARVIS" to response.reply)
            }
            executeBackgroundAction(response)
        }
    }

    private fun executeBackgroundAction(res: BrainResponse) {
        val hands = JarvisHandsService.instance
        when (res.action) {
            "SCROLL_NEXT" -> {
                if (hands == null) { speakBg("Pehle Hands permission on karo."); return }
                hands.scrollNextReel()
                abandonMediaPause()
                updateBubbleVisual(if (isWakeMode) "WAKE" else "IDLE")
                if (isWakeMode) scheduleWakeListening(600L)
            }
            "SCROLL_PREV" -> {
                if (hands == null) { speakBg("Pehle Hands permission on karo."); return }
                hands.scrollPrevReel()
                abandonMediaPause()
                updateBubbleVisual(if (isWakeMode) "WAKE" else "IDLE")
                if (isWakeMode) scheduleWakeListening(600L)
            }
            "AUTO_SCROLL_START" -> {
                if (hands == null) { speakBg("Pehle Hands permission on karo."); return }
                val secs = res.target.toIntOrNull() ?: 12
                hands.startAutoScroll(secs)
                speakBg(res.reply.ifBlank { "Auto scroll chalu ho gaya." })
            }
            "AUTO_SCROLL_STOP" -> {
                hands?.stopAutoScroll()
                speakBg(res.reply.ifBlank { "Auto scroll band kar diya." })
            }
            "TAP_TEXT" -> {
                if (hands == null) { speakBg("Pehle Hands permission on karo."); return }
                val ok = hands.tapByText(res.target.trim())
                if (!ok) speakBg("${res.target} button nahi mila.")
                else {
                    abandonMediaPause()
                    updateBubbleVisual(if (isWakeMode) "WAKE" else "IDLE")
                    if (isWakeMode) scheduleWakeListening(600L)
                }
            }
            "NAV_BACK" -> {
                hands?.pressBack()
                abandonMediaPause()
                updateBubbleVisual(if (isWakeMode) "WAKE" else "IDLE")
                if (isWakeMode) scheduleWakeListening(600L)
            }
            "NAV_HOME" -> {
                hands?.pressHome()
                abandonMediaPause()
                updateBubbleVisual(if (isWakeMode) "WAKE" else "IDLE")
                if (isWakeMode) scheduleWakeListening(600L)
            }
            "NAV_NOTIFICATIONS" -> {
                hands?.openNotifications()
                abandonMediaPause()
                updateBubbleVisual(if (isWakeMode) "WAKE" else "IDLE")
                if (isWakeMode) scheduleWakeListening(600L)
            }
            "LOCK_SCREEN" -> {
                hands?.lockScreen()
                abandonMediaPause()
            }
            "FLASHLIGHT_ON" -> speakBg(phoneController.setFlashlight(true))
            "FLASHLIGHT_OFF" -> speakBg(phoneController.setFlashlight(false))
            "BATTERY" -> speakBg(phoneController.getBatteryInfo())
            "VOLUME_UP" -> speakBg(phoneController.adjustVolume("UP"))
            "VOLUME_DOWN" -> speakBg(phoneController.adjustVolume("DOWN"))
            "VOLUME_MUTE" -> speakBg(phoneController.adjustVolume("MUTE"))
            "OPEN_APP" -> speakBg(phoneController.openAppByName(res.target))
            "CAMERA" -> speakBg(phoneController.openCamera())
            "TIMER" -> speakBg(phoneController.setTimer(res.target.toIntOrNull() ?: 5))
            "ALARM" -> speakBg(phoneController.openAlarmApp())
            "SETTINGS_WIFI" -> speakBg(phoneController.openSettings("WIFI"))
            "SETTINGS_BLUETOOTH" -> speakBg(phoneController.openSettings("BLUETOOTH"))
            "SETTINGS_GENERAL" -> speakBg(phoneController.openSettings("GENERAL"))
            "WHATSAPP_TEXT" -> {
                // Safety confirmation dialog ke liye MainActivity kholna zaroori hai
                abandonMediaPause()
                val intent = Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra("BG_WHATSAPP_CONTACT", res.target)
                    putExtra("BG_WHATSAPP_MSG", res.message)
                }
                startActivity(intent)
            }
            else -> speakBg(res.reply.ifBlank { "Samajh gaya Yogesh." })
        }
    }

    override fun onDestroy() {
        isDestroyed = true
        isRunning = false
        isWakeMode = false
        mainHandler.removeCallbacksAndMessages(null)
        stopRecognizer()
        abandonMediaPause()
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {}
        bubbleView?.let {
            try { windowManager?.removeView(it) } catch (_: Exception) {}
        }
        bubbleView = null
        super.onDestroy()
    }
}
