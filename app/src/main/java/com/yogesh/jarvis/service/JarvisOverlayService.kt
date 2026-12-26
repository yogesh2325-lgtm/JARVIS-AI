package com.yogesh.jarvis.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yogesh.jarvis.JarvisMiniListenActivity
import com.yogesh.jarvis.MainActivity
import com.yogesh.jarvis.actions.PhoneController
import com.yogesh.jarvis.actions.WhatsAppController
import com.yogesh.jarvis.ai.BrainResponse
import com.yogesh.jarvis.ai.CommandRouter
import com.yogesh.jarvis.ai.GeminiBrain
import com.yogesh.jarvis.voice.JarvisVoiceManager
import com.yogesh.jarvis.voice.VoskWakeEngine
import kotlin.math.abs

class JarvisOverlayService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var bubbleView: TextView? = null
    private var bubbleBg: GradientDrawable? = null

    private var tts: TextToSpeech? = null
    private var isTtsReady = false

    private lateinit var phoneController: PhoneController
    private lateinit var whatsAppController: WhatsAppController
    private lateinit var geminiBrain: GeminiBrain
    private lateinit var voskWakeEngine: VoskWakeEngine
    private lateinit var audioManager: AudioManager
    private var focusRequest: AudioFocusRequest? = null

    private var isTakingCommand = false
    private var isDestroyed = false
    private var lastBubbleTapTime = 0L
    private val bgHistory = mutableListOf<Pair<String, String>>()

    companion object {
        var isRunning by mutableStateOf(false)
        var isWakeMode by mutableStateOf(false)
        var wakeStatus by mutableStateOf("")
        const val CHANNEL_ID = "jarvis_bg_channel"
        const val ACTION_SET_WAKE = "com.yogesh.jarvis.SET_WAKE"
        const val ACTION_BG_COMMAND = "com.yogesh.jarvis.BG_COMMAND"
        const val ACTION_RESUME_WAKE = "com.yogesh.jarvis.RESUME_WAKE"
        const val ACTION_OPEN_MIC = "com.yogesh.jarvis.OPEN_MIC"
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        isDestroyed = false
        phoneController = PhoneController(this)
        whatsAppController = WhatsAppController(this)
        geminiBrain = GeminiBrain()
        voskWakeEngine = VoskWakeEngine(this)
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager

        JarvisHandsService.onAutoScrollChanged = { active ->
            mainHandler.post {
                if (active) updateBubbleVisual("AUTO")
                else updateBubbleVisual(if (isWakeMode) "WAKE" else "IDLE")
            }
        }

        initTts()
        startForegroundNotification()
        showFloatingBubble()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SET_WAKE -> {
                val enable = intent.getBooleanExtra("ENABLE", false)
                setWakeModeEnabled(enable)
            }
            ACTION_OPEN_MIC -> {
                vibrateQuick()
                launchTransparentMiniMic()
            }
            ACTION_BG_COMMAND -> {
                isTakingCommand = false
                val spoken = intent.getStringExtra("SPOKEN_TEXT")?.trim() ?: ""
                if (spoken.isNotBlank()) {
                    processBackgroundCommand(spoken)
                } else {
                    resetToStandby()
                }
            }
            ACTION_RESUME_WAKE -> {
                isTakingCommand = false
                resetToStandby()
            }
        }
        return START_STICKY
    }

    private fun vibrateQuick() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(VibrationEffect.createOneShot(55, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    v.vibrate(VibrationEffect.createOneShot(55, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    v.vibrate(55)
                }
            }
        } catch (_: Exception) {}
    }

    private fun resetToStandby() {
        abandonMediaDuck()
        if (JarvisHandsService.isAutoScrolling) {
            updateBubbleVisual("AUTO")
        } else {
            updateBubbleVisual(if (isWakeMode) "WAKE" else "IDLE")
        }
        if (isWakeMode && !isTakingCommand && !isDestroyed) {
            mainHandler.postDelayed({ startOfflineWakeListener() }, 350L)
        }
    }

    private fun initTts() {
        tts = TextToSpeech(applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                try {
                    JarvisVoiceManager.configureBestHindiVoice(tts)
                    tts?.setSpeechRate(1.03f)
                    tts?.setPitch(0.95f)
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            mainHandler.post { updateBubbleVisual("SPEAKING") }
                        }
                        override fun onDone(utteranceId: String?) {
                            mainHandler.post { resetToStandby() }
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            mainHandler.post { resetToStandby() }
                        }
                    })
                    isTtsReady = true
                } catch (_: Exception) {}
            }
        }
    }

    private fun speakBg(text: String) {
        mainHandler.post {
            if (text.isBlank()) {
                resetToStandby()
                return@post
            }
            voskWakeEngine.stop()
            if (isTtsReady) {
                duckMediaForTts()
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "REPLY")
            } else {
                Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
                resetToStandby()
            }
        }
    }

    private fun duckMediaForTts() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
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
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
        } catch (_: Exception) {}
    }

    private fun abandonMediaDuck() {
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

    private fun startOfflineWakeListener() {
        if (isDestroyed || !isWakeMode || isTakingCommand) return
        voskWakeEngine.start(
            onStatus = { status ->
                wakeStatus = status
                if (status.contains("%")) {
                    updateBubbleVisual("DOWNLOAD")
                } else if (status.contains("ACTIVE")) {
                    updateBubbleVisual(if (JarvisHandsService.isAutoScrolling) "AUTO" else "WAKE")
                }
            },
            onWakeDetected = {
                if (!isDestroyed && isWakeMode && !isTakingCommand) {
                    vibrateQuick()
                    launchTransparentMiniMic()
                }
            },
            onError = { err ->
                wakeStatus = err
                Toast.makeText(applicationContext, err, Toast.LENGTH_LONG).show()
                isWakeMode = false
                updateBubbleVisual("IDLE")
            }
        )
    }

    private fun setWakeModeEnabled(enable: Boolean) {
        isWakeMode = enable
        mainHandler.removeCallbacksAndMessages(null)
        if (enable) {
            isTakingCommand = false
            updateBubbleVisual("WAKE")
            if (voskWakeEngine.isModelInstalled()) {
                speakBg("Offline Hey Jarvis active hai!")
            } else {
                wakeStatus = "Downloading Offline Wake AI..."
                Toast.makeText(
                    applicationContext,
                    "Offline 'Hey Jarvis' AI download ho raha hai (36 MB, bas 1 baar)...",
                    Toast.LENGTH_LONG
                ).show()
                startOfflineWakeListener()
            }
        } else {
            isTakingCommand = false
            wakeStatus = ""
            voskWakeEngine.stop()
            abandonMediaDuck()
            updateBubbleVisual(if (JarvisHandsService.isAutoScrolling) "AUTO" else "IDLE")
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
            .setContentTitle("J.A.R.V.I.S ULTRA Active")
            .setContentText("Bolo 'Hey Jarvis', Tap Bubble, ya 2x Volume Down")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    101,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    101,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(101, notification)
            }
        } catch (_: Exception) {
            startForeground(101, notification)
        }
    }

    private fun launchTransparentMiniMic() {
        mainHandler.post {
            isTakingCommand = true
            voskWakeEngine.stop()
            try { tts?.stop() } catch (_: Exception) {}
            updateBubbleVisual("LISTENING")

            // Give 120ms for hardware AudioRecord release before opening SpeechRecognizer
            mainHandler.postDelayed({
                if (isDestroyed) return@postDelayed
                try {
                    val intent = Intent(this, JarvisMiniListenActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION
                    }
                    startActivity(intent)
                } catch (e: Exception) {
                    isTakingCommand = false
                    resetToStandby()
                    Toast.makeText(this, "Mini mic open nahi ho paya", Toast.LENGTH_SHORT).show()
                }
            }, 120L)
        }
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
            textSize = 18f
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
                            val intent = Intent(this, MainActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                            }
                            startActivity(intent)
                        } else {
                            val now = System.currentTimeMillis()
                            if (JarvisHandsService.isAutoScrolling && (now - lastBubbleTapTime < 450L)) {
                                lastBubbleTapTime = 0L
                                JarvisHandsService.instance?.stopAutoScroll()
                                Toast.makeText(this, "Auto-Reel Stopped", Toast.LENGTH_SHORT).show()
                            } else {
                                lastBubbleTapTime = now
                                vibrateQuick()
                                launchTransparentMiniMic()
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
            val (hex, label, sizeSp) = when (mode) {
                "LISTENING" -> Triple("#00FFB2", "●", 20f)
                "THINKING" -> Triple("#FFB703", "...", 18f)
                "SPEAKING" -> Triple("#38BDF8", "♪", 19f)
                "AUTO" -> Triple("#22C55E", "AUTO", 11f)
                "DOWNLOAD" -> Triple("#FFB703", "DL", 13f)
                "WAKE" -> Triple("#A855F7", "J", 19f)
                else -> Triple("#00E5FF", "J", 19f)
            }
            val color = Color.parseColor(hex)
            bubbleBg?.setStroke((3 * density).toInt(), color)
            bubbleView?.setTextColor(color)
            bubbleView?.textSize = sizeSp
            bubbleView?.text = label
        }
    }

    private fun processBackgroundCommand(spokenText: String) {
        val fast = CommandRouter.tryFastPath(spokenText)
        if (fast != null) {
            executeBackgroundAction(fast)
            return
        }

        val prefs = getSharedPreferences("jarvis_ultra_prefs", Context.MODE_PRIVATE)
        val apiKey = prefs.getString("gemini_api_key", "") ?: ""
        val model = prefs.getString("gemini_model", "gemini-2.5-flash") ?: "gemini-2.5-flash"

        val q = spokenText.lowercase().trim()
        if (apiKey.isBlank()) {
            when {
                q.contains("open ") || q.contains("ओपन") || q.contains("kholo") || q.contains("खोलो") -> {
                    val app = q.replace("open", "").replace("ओपन", "").replace("kholo", "").replace("खोलो", "").trim()
                    executeBackgroundAction(BrainResponse("OPEN_APP", target = app))
                }
                q.contains("msg") || q.contains("message") || q.contains("मैसेज") || q.contains("whatsapp") || q.contains("व्हाट्सएप") -> {
                    val contact = when {
                        q.contains(" ko ") -> q.substringBefore(" ko ").trim().split(" ").lastOrNull() ?: ""
                        q.contains(" को ") -> q.substringBefore(" को ").trim().split(" ").lastOrNull() ?: ""
                        else -> ""
                    }
                    val msg = when {
                        q.contains("karo ") -> q.substringAfter("karo ").trim()
                        q.contains("करो ") -> q.substringAfter("करो ").trim()
                        q.contains("bhejo ") -> q.substringAfter("bhejo ").trim()
                        q.contains("भेजो ") -> q.substringAfter("भेजो ").trim()
                        else -> "Hello"
                    }
                    executeBackgroundAction(BrainResponse("WHATSAPP_TEXT", target = contact, message = msg))
                }
                else -> speakBg("Smart AI ke liye app mein API key daal do.")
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
            "SEARCH_CHROME" -> speakBg(phoneController.searchInChrome(res.target))
            "SCROLL_NEXT" -> {
                if (hands == null) { speakBg("Pehle app mein Hands permission on karo."); return }
                hands.scrollNextReel()
                resetToStandby()
            }
            "SCROLL_PREV" -> {
                if (hands == null) { speakBg("Pehle app mein Hands permission on karo."); return }
                hands.scrollPrevReel()
                resetToStandby()
            }
            "AUTO_SCROLL_START" -> {
                if (hands == null) { speakBg("Pehle app mein Hands permission on karo."); return }
                val secs = res.target.toIntOrNull() ?: 10
                val delay = if (res.message.isNotBlank()) {
                    phoneController.openAppByName(res.message)
                    3500L
                } else 1800L
                hands.startAutoScroll(secs, delay)
                speakBg(res.reply.ifBlank { "Auto reel chalu ho gaya." })
            }
            "AUTO_SCROLL_STOP" -> {
                hands?.stopAutoScroll()
                speakBg(res.reply.ifBlank { "Auto reel band kar diya." })
            }
            "TAP_TEXT" -> {
                if (hands == null) { speakBg("Pehle app mein Hands permission on karo."); return }
                val ok = hands.tapByText(res.target.trim())
                if (!ok) speakBg("${res.target} button nahi mila.")
                else resetToStandby()
            }
            "NAV_BACK" -> { hands?.pressBack(); resetToStandby() }
            "NAV_HOME" -> { hands?.pressHome(); resetToStandby() }
            "NAV_NOTIFICATIONS" -> { hands?.openNotifications(); resetToStandby() }
            "LOCK_SCREEN" -> { hands?.lockScreen(); resetToStandby() }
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
                val targetName = res.target.trim()
                val msgText = res.message.ifBlank { "Hello" }
                if (hands != null && targetName.isNotBlank()) {
                    mainHandler.postDelayed({
                        hands.openChatAndTypeOnScreen(targetName, msgText) { handledOnScreen, statusMsg ->
                            if (handledOnScreen) speakBg(statusMsg)
                            else fallbackToContactsWhatsApp(targetName, msgText)
                        }
                    }, 350L)
                } else {
                    fallbackToContactsWhatsApp(targetName, msgText)
                }
            }
            else -> speakBg(res.reply.ifBlank { "Samajh gaya Yogesh." })
        }
    }

    private fun fallbackToContactsWhatsApp(targetName: String, msgText: String) {
        val matches = try { whatsAppController.findContacts(targetName) } catch (_: Exception) { emptyList() }
        if (matches.isEmpty()) {
            speakBg("Khuli screen par aur Contacts dono mein $targetName nahi mila.")
            return
        }
        resetToStandby()
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("BG_WHATSAPP_CONTACT", targetName)
            putExtra("BG_WHATSAPP_MSG", msgText)
        }
        startActivity(intent)
    }

    override fun onDestroy() {
        isDestroyed = true
        isRunning = false
        isWakeMode = false
        wakeStatus = ""
        JarvisHandsService.onAutoScrollChanged = null
        mainHandler.removeCallbacksAndMessages(null)
        voskWakeEngine.destroy()
        abandonMediaDuck()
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
