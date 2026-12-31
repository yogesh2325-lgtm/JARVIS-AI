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
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yogesh.jarvis.JarvisMiniListenActivity
import com.yogesh.jarvis.MainActivity
import com.yogesh.jarvis.actions.PendingWhatsAppAction
import com.yogesh.jarvis.actions.PhoneController
import com.yogesh.jarvis.actions.WhatsAppController
import com.yogesh.jarvis.ai.AgentStepDecision
import com.yogesh.jarvis.ai.BrainResponse
import com.yogesh.jarvis.ai.CommandRouter
import com.yogesh.jarvis.ai.GeminiBrain
import com.yogesh.jarvis.ai.JarvisAgentEngine
import com.yogesh.jarvis.ai.JarvisMemoryManager
import com.yogesh.jarvis.ui.JarvisThemeManager
import com.yogesh.jarvis.voice.JarvisSoundFx
import com.yogesh.jarvis.voice.JarvisVoiceManager
import com.yogesh.jarvis.voice.VoskWakeEngine
import kotlin.math.abs

class JarvisOverlayService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var bubbleContainer: FrameLayout? = null
    private var bubbleAvatarView: ImageView? = null
    private var bubbleTextView: TextView? = null
    private var bubbleBg: GradientDrawable? = null
    private var hasCustomAvatar = false

    private var tts: TextToSpeech? = null
    private var isTtsReady = false

    private lateinit var phoneController: PhoneController
    private lateinit var whatsAppController: WhatsAppController
    private lateinit var geminiBrain: GeminiBrain
    private lateinit var agentEngine: JarvisAgentEngine
    private lateinit var voskWakeEngine: VoskWakeEngine
    private lateinit var audioManager: AudioManager
    private var focusRequest: AudioFocusRequest? = null

    private var agentOverlayView: LinearLayout? = null
    private var agentTitleText: TextView? = null
    private var agentChecklistText: TextView? = null
    private var isAgentRunning = false
    private var agentStepIndex = 0
    private var consecutiveMisses = 0
    private var agentGoal = ""
    private val agentPastSteps = mutableListOf<String>()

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
        const val ACTION_REFRESH_THEME = "com.yogesh.jarvis.REFRESH_THEME"
        const val ACTION_SPEAK_NOTIF = "com.yogesh.jarvis.SPEAK_NOTIF"
        const val ACTION_START_AGENT = "com.yogesh.jarvis.START_AGENT"
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        com.yogesh.jarvis.features.JarvisVolTriggerHelper.registerVolumeObserver(this)
        com.yogesh.jarvis.features.JarvisVolTriggerHelper.isOverlayRunning = true
        isRunning = true
        isDestroyed = false
        phoneController = PhoneController(this)
        whatsAppController = WhatsAppController(this)
        geminiBrain = GeminiBrain()
        agentEngine = JarvisAgentEngine()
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
        if (!com.yogesh.jarvis.features.JarvisMasterControl.isEnabled(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_SET_WAKE -> setWakeModeEnabled(intent.getBooleanExtra("ENABLE", false))
            ACTION_OPEN_MIC -> { vibrateQuick(); JarvisSoundFx.playWakeChirp(this); launchTransparentMiniMic() }
            ACTION_REFRESH_THEME -> refreshBubbleAvatarAndTheme()
            ACTION_START_AGENT -> {
                val goal = intent.getStringExtra("AGENT_GOAL")?.trim() ?: ""
                if (goal.isNotBlank()) startAutonomousAgent(goal)
            }
            ACTION_SPEAK_NOTIF -> {
                val notifText = intent.getStringExtra("NOTIF_TEXT")?.trim() ?: ""
                if (notifText.isNotBlank() && !isTakingCommand && !isAgentRunning) speakBg(notifText)
            }
            ACTION_BG_COMMAND -> {
                isTakingCommand = false
                val spoken = intent.getStringExtra("SPOKEN_TEXT")?.trim() ?: ""
                if (spoken.isNotBlank()) processBackgroundCommand(spoken)
                else resetToStandby()
            }
            ACTION_RESUME_WAKE -> { isTakingCommand = false; resetToStandby() }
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
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) v.vibrate(VibrationEffect.createOneShot(55, VibrationEffect.DEFAULT_AMPLITUDE))
                else @Suppress("DEPRECATION") v.vibrate(55)
            }
        } catch (_: Exception) {}
    }

    private fun resetToStandby() {
        abandonMediaDuck()
        if (JarvisHandsService.isAutoScrolling) updateBubbleVisual("AUTO")
        else updateBubbleVisual(if (isWakeMode) "WAKE" else "IDLE")
        if (isWakeMode && !isTakingCommand && !isAgentRunning && !isDestroyed) {
            mainHandler.postDelayed({ startOfflineWakeListener() }, 350L)
        }
    }

    private fun initTts() {
        tts = TextToSpeech(applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                try {
                    JarvisVoiceManager.configureBestHindiVoice(tts)
                    JarvisVoiceManager.applyUserVoiceSettings(this, tts)
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) { mainHandler.post { updateBubbleVisual("SPEAKING") } }
                        override fun onDone(utteranceId: String?) { mainHandler.post { resetToStandby() } }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) { mainHandler.post { resetToStandby() } }
                    })
                    isTtsReady = true
                } catch (_: Exception) {}
            }
        }
    }

    private fun speakBg(text: String) {
        voskWakeEngine.stop()
        if (text.isNotBlank() && com.yogesh.jarvis.features.JarvisVoiceCloneManager.isClonedVoiceReady(this)) {
            com.yogesh.jarvis.features.JarvisVoiceCloneManager.speakWithClonedVoice(this, text) {
                mainHandler.post {
                    com.yogesh.jarvis.features.JarvisProfileManager.applyCustomSpeedPitch(this, tts)
                    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis_bg_fb")
                }
            }
            return
        }
        com.yogesh.jarvis.features.JarvisProfileManager.applyCustomSpeedPitch(this, tts)
        mainHandler.post {
            if (text.isBlank()) { resetToStandby(); return@post }
            voskWakeEngine.stop()
            if (isTtsReady) {
                JarvisVoiceManager.applyUserVoiceSettings(this, tts)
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
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attrs).setAcceptsDelayedFocusGain(false).build()
                focusRequest = req
                audioManager.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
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
        if (isDestroyed || !isWakeMode || isTakingCommand || isAgentRunning || !com.yogesh.jarvis.features.JarvisMasterControl.isEnabled(this) || com.yogesh.jarvis.features.JarvisReelController.liveMicEnabled) return
        voskWakeEngine.start(
            onStatus = { status ->
                wakeStatus = status
                if (status.contains("%")) updateBubbleVisual("DOWNLOAD")
                else if (status.contains("ACTIVE")) updateBubbleVisual(if (JarvisHandsService.isAutoScrolling) "AUTO" else "WAKE")
            },
            onWakeDetected = {
                if (!isDestroyed && isWakeMode && !isTakingCommand && !isAgentRunning) {
                    vibrateQuick()
                    JarvisSoundFx.playWakeChirp(this)
                    launchTransparentMiniMic()
                }
            },
            onError = { err ->
                wakeStatus = err
                Toast.makeText(applicationContext, err, Toast.LENGTH_LONG).show()
                if (com.yogesh.jarvis.features.JarvisReelController.liveMicEnabled) {
                        com.yogesh.jarvis.features.JarvisMasterControl.runWhenReelMicFree(this@JarvisOverlayService) {
                            if (!isDestroyed && isWakeMode && !isTakingCommand && !isAgentRunning) startOfflineWakeListener()
                        }
                    } else if (com.yogesh.jarvis.features.JarvisMasterControl.shouldRetryWake(this@JarvisOverlayService, err.toString())) {
                        mainHandler.post { wakeStatus = "Reconnecting..." }
                        mainHandler.postDelayed({
                            if (!isDestroyed && isWakeMode && !isTakingCommand && !isAgentRunning &&
                                !com.yogesh.jarvis.features.JarvisReelController.liveMicEnabled &&
                                com.yogesh.jarvis.features.JarvisMasterControl.isEnabled(this@JarvisOverlayService)
                            ) startOfflineWakeListener()
                        }, 2500L)
                    } else {
                        isWakeMode = false
                    }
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
            if (voskWakeEngine.isModelInstalled()) speakBg("Offline Hey Jarvis active hai!")
            else {
                wakeStatus = "Downloading Offline Wake AI..."
                Toast.makeText(applicationContext, "Offline 'Hey Jarvis' AI download ho raha hai (36 MB, bas 1 baar)...", Toast.LENGTH_LONG).show()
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
        try {
            val chId = "jarvis_overlay_channel"
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                val nm = getSystemService(android.app.NotificationManager::class.java)
                val ch = android.app.NotificationChannel(chId, "JARVIS Background AI", android.app.NotificationManager.IMPORTANCE_LOW)
                nm?.createNotificationChannel(ch)
            }
            val builder = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                android.app.Notification.Builder(this, chId)
            } else {
                @Suppress("DEPRECATION")
                android.app.Notification.Builder(this)
            }
            val notification = builder
                .setContentTitle(com.yogesh.jarvis.features.JarvisProfileManager.getAiName(this) + " Active")
                .setContentText("Volume Down 2x dabao ya Hey Jarvis bolo")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .build()
            val hasMic = androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R && hasMic) {
                try {
                    startForeground(101, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                } catch (_: Exception) {
                    try { startForeground(101, notification) } catch (_: Exception) {}
                }
            } else {
                try { startForeground(101, notification) } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    private fun launchTransparentMiniMic() {
        mainHandler.post {
            isTakingCommand = true
            voskWakeEngine.stop()
            try { tts?.stop() } catch (_: Exception) {}
            updateBubbleVisual("LISTENING")

            mainHandler.postDelayed({
                if (isDestroyed) return@postDelayed
                try {
                    val intent = Intent(this, JarvisMiniListenActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION
                    }
                    startActivity(intent)
                } catch (_: Exception) {
                    isTakingCommand = false
                    resetToStandby()
                }
            }, 120L)
        }
    }

    private fun refreshBubbleAvatarAndTheme() {
        mainHandler.post {
            val bmp = JarvisThemeManager.loadCustomAvatar(this)
            hasCustomAvatar = bmp != null
            if (bmp != null) {
                bubbleAvatarView?.setImageBitmap(bmp)
                bubbleAvatarView?.visibility = View.VISIBLE
            } else {
                bubbleAvatarView?.setImageDrawable(null)
                bubbleAvatarView?.visibility = View.GONE
            }
            updateBubbleVisual(when {
                JarvisHandsService.isAutoScrolling -> "AUTO"
                isWakeMode -> "WAKE"
                else -> "IDLE"
            })
        }
    }

    private fun showFloatingBubble() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val density = resources.displayMetrics.density
        val sizePx = (58 * density).toInt()
        val padPx = (3 * density).toInt()
        val theme = JarvisThemeManager.getSelectedTheme(this)

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#E6060914"))
            setStroke((3 * density).toInt(), Color.parseColor(theme.primaryHex))
        }
        bubbleBg = bg

        val container = FrameLayout(this).apply {
            background = bg; elevation = 16f; setPadding(padPx, padPx, padPx, padPx)
        }
        val avatarImg = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            visibility = View.GONE
        }
        val labelView = TextView(this).apply {
            text = theme.bubbleSymbol; textSize = 19f
            setTextColor(Color.parseColor(theme.primaryHex)); gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        container.addView(avatarImg)
        container.addView(labelView)

        val params = WindowManager.LayoutParams(
            sizePx, sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 24; y = 360 }

        var initialX = 0; var initialY = 0; var touchX = 0f; var touchY = 0f; var downTime = 0L
        container.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { initialX = params.x; initialY = params.y; touchX = event.rawX; touchY = event.rawY; downTime = System.currentTimeMillis(); true }
                MotionEvent.ACTION_MOVE -> { params.x = initialX + (event.rawX - touchX).toInt(); params.y = initialY + (event.rawY - touchY).toInt(); windowManager?.updateViewLayout(container, params); true }
                MotionEvent.ACTION_UP -> {
                    val dx = abs(event.rawX - touchX); val dy = abs(event.rawY - touchY)
                    val heldMs = System.currentTimeMillis() - downTime
                    if (dx < 16 && dy < 16) {
                        if (heldMs > 600) {
                            startActivity(Intent(this, MainActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                            })
                        } else {
                            val now = System.currentTimeMillis()
                            if (JarvisHandsService.isAutoScrolling && (now - lastBubbleTapTime < 450L)) {
                                lastBubbleTapTime = 0L
                                JarvisHandsService.instance?.stopAutoScroll()
                                Toast.makeText(this, "Auto-Reel Stopped", Toast.LENGTH_SHORT).show()
                            } else {
                                lastBubbleTapTime = now
                                vibrateQuick()
                                JarvisSoundFx.playWakeChirp(this)
                                launchTransparentMiniMic()
                            }
                        }
                    }
                    true
                }
                else -> false
            }
        }

        bubbleContainer = container; bubbleAvatarView = avatarImg; bubbleTextView = labelView
        if (!getSharedPreferences("jarvis_ultra_prefs", Context.MODE_PRIVATE).getBoolean("show_floating_bubble", false)) { container.visibility = View.GONE }
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.M || android.provider.Settings.canDrawOverlays(this)) {
            try { windowManager?.addView(container, params) } catch (_: Exception) {}
        }
        refreshBubbleAvatarAndTheme()
    }

    private fun updateBubbleVisual(mode: String) {
        mainHandler.post {
            val density = resources.displayMetrics.density
            val theme = JarvisThemeManager.getSelectedTheme(this)
            val (hex, label, sizeSp) = when (mode) {
                "LISTENING" -> Triple(theme.accentHex, "●", 20f)
                "THINKING" -> Triple("#FFB703", "...", 18f)
                "SPEAKING" -> Triple("#38BDF8", "♪", 19f)
                "AUTO" -> Triple("#22C55E", "AUTO", 11f)
                "DOWNLOAD" -> Triple("#FFB703", "DL", 13f)
                else -> Triple(theme.primaryHex, theme.bubbleSymbol, 19f)
            }
            val color = Color.parseColor(hex)
            bubbleBg?.setStroke((3 * density).toInt(), color)
            bubbleTextView?.setTextColor(color); bubbleTextView?.textSize = sizeSp; bubbleTextView?.text = label
            val isStandby = (mode == "IDLE" || mode == "WAKE")
            if (hasCustomAvatar && isStandby) {
                bubbleTextView?.visibility = View.GONE; bubbleAvatarView?.alpha = 1.0f
            } else {
                bubbleTextView?.visibility = View.VISIBLE; bubbleAvatarView?.alpha = if (hasCustomAvatar) 0.35f else 1.0f
            }
        }
    }

    private fun processBackgroundCommand(spokenText: String) {
        val activePkg = JarvisHandsService.instance?.getCurrentAppPackage() ?: ""
        com.yogesh.jarvis.features.JarvisProfileManager.refreshCache(this)
        val remAns = com.yogesh.jarvis.features.JarvisReminderManager.tryHandleVoice(this, spokenText)
        if (remAns != null) { speakBg(remAns); return }
        val rouAns = com.yogesh.jarvis.features.JarvisRoutineManager.tryHandleVoice(this, spokenText)
        if (rouAns != null) { speakBg(rouAns); return }
        val notifReplyAns = com.yogesh.jarvis.features.JarvisNotificationReplyManager.tryHandleReplyVoice(this, spokenText)
        if (notifReplyAns != null) { speakBg(notifReplyAns); return }
        if (com.yogesh.jarvis.features.JarvisUniversalToolbox.tryHandle(this, spokenText) { ans -> speakBg(ans) }) return
        if (com.yogesh.jarvis.features.JarvisConnectorManager.tryHandleConnectorVoice(this, spokenText) { ans -> speakBg(ans) }) {
            speakBg("Direct Connector par kaam bhej diya hai...")
            return
        }
        val livePkg = JarvisHandsService.instance?.rootInActiveWindow?.packageName?.toString() ?: ""
        val curApp = if (livePkg.isNotBlank() && !livePkg.contains("yogesh.jarvis") && !livePkg.contains("systemui")) livePkg else (activePkg ?: "")
        val lowSpoken = spokenText.lowercase(java.util.Locale.getDefault())
        val wantsScreenLook = (lowSpoken.contains("screen") || lowSpoken.contains("स्क्रीन")) &&
            (lowSpoken.contains("kya") || lowSpoken.contains("क्या") || lowSpoken.contains("dekho") || lowSpoken.contains("देखो") || lowSpoken.contains("batao") || lowSpoken.contains("बताओ") || lowSpoken.contains("samjhao") || lowSpoken.contains("समझाओ") || lowSpoken.contains("chal raha") || lowSpoken.contains("चल रहा") || lowSpoken.contains("explain"))
        if (wantsScreenLook) {
            val handsNow = JarvisHandsService.instance
            if (handsNow == null) { speakBg("Screen dekhne ke liye Settings se Autonomous Hands ON karo."); return }
            val keyNow = getSharedPreferences("jarvis_ultra_prefs", android.content.Context.MODE_PRIVATE).getString("gemini_api_key", "") ?: ""
            val uiTxt = com.yogesh.jarvis.features.JarvisScreenLooker.extractNodeText(handsNow.rootInActiveWindow)
            speakBg("Dekh raha hoon screen par kya chal raha hai...")
            val runLook: (ByteArray?) -> Unit = { jpg ->
                com.yogesh.jarvis.features.JarvisScreenLooker.describeScreen(this, keyNow, curApp, uiTxt, jpg, spokenText) { ans ->
                    mainHandler.post { speakBg(ans) }
                }
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                ScreenCaptureHelper.captureJpeg(handsNow) { jpg -> runLook(jpg) }
            } else { runLook(null) }
            return
        }
        val fast = CommandRouter.tryFastPath(spokenText, activePkg)
        val inOtherChatApp = curApp.contains("instagram") || curApp.contains("telegram") || curApp.contains("snapchat") || curApp.contains("facebook.orca") || curApp.contains("messaging") || curApp.contains("mms") || curApp.contains("twitter") || curApp.contains("discord")
        val wantsWhatsApp = lowSpoken.contains("whatsapp") || lowSpoken.contains("व्हाट्सएप") || lowSpoken.contains("वाट्सएप")
        val wantsCall = lowSpoken.contains("call") || lowSpoken.contains("कॉल") || lowSpoken.contains("phone lagao")
        val wantsChatAction = lowSpoken.contains("msg") || lowSpoken.contains("message") || lowSpoken.contains("मैसेज") || lowSpoken.contains("reply") || lowSpoken.contains("रिप्लाई") || lowSpoken.contains("bhejo") || lowSpoken.contains("भेजो") || lowSpoken.contains("likho") || lowSpoken.contains("send") || lowSpoken.contains("dm") || lowSpoken.contains("chat")
        if (inOtherChatApp && !wantsWhatsApp && !wantsCall && (fast?.action == "WHATSAPP_TEXT" || wantsChatAction)) {
            startAutonomousAgent("User is ALREADY inside app (" + curApp + "). Do NOT open WhatsApp. Stay inside " + curApp + " and complete this directly: " + spokenText)
            return
        }
        if (fast == null) {
            val wantsUniversalAgent = listOf(
                "order karo", "book karo", "add to cart", "story lagao", "status lagao",
                "follow karo", "unfollow karo", "bio change", "profile edit", "dark mode",
                "delete karo", "download karo", "share karo", "post karo", "khol kar", "kholkar",
                "खोलकर", "ऑर्डर करो", "डाउनलोड करो", "स्टोरी लगाओ", "डिलीट करो"
            ).any { lowSpoken.contains(it) }
            if (wantsUniversalAgent) {
                startAutonomousAgent("Complete this phone task smartly step-by-step (current app: " + curApp + "): " + spokenText)
                return
            }
        }
        if (fast?.action == "YOUTUBE_COMMENT" && curApp.contains("youtube")) {
            startAutonomousAgent("User is on YouTube. If on Search Results or Home Feed, tap the video title first to open the Watch Page, then open Comments, type the comment, and tap Send. Request: " + spokenText)
            return
        }
        if (fast != null) { executeBackgroundAction(fast); return }

        val prefs = getSharedPreferences("jarvis_ultra_prefs", Context.MODE_PRIVATE)
        val apiKey = prefs.getString("gemini_api_key", "") ?: ""
        val model = prefs.getString("gemini_model", "gemini-3.5-flash-lite") ?: "gemini-3.5-flash-lite"

        val q = spokenText.lowercase().trim()
        if (apiKey.isBlank()) {
            if (q.contains("open ") || q.contains("ओपन") || q.contains("kholo") || q.contains("खोलो")) {
                val app = q.replace("open", "").replace("ओपन", "").replace("kholo", "").replace("खोलो", "").trim()
                executeBackgroundAction(BrainResponse("OPEN_APP", target = app))
            } else speakBg("Smart AI ke liye app mein API key daal do.")
            return
        }

        updateBubbleVisual("THINKING")
        bgHistory.add("YOGESH" to spokenText)
        if (bgHistory.size > 8) bgHistory.removeAt(0)
        val memories = JarvisMemoryManager.getMemories(this)

        geminiBrain.think(apiKey, model, spokenText, bgHistory, memories) { response ->
            if (response.reply.isNotBlank()) bgHistory.add("JARVIS" to response.reply)
            executeBackgroundAction(response)
        }
    }

    private fun handleCallBackground(rawTarget: String) {
        val target = rawTarget.trim()
        val onlyDigits = target.replace(Regex("[^0-9+]"), "")
        if (onlyDigits.length >= 7) {
            speakBg(phoneController.callPhoneNumber(onlyDigits, target))
            return
        }
        if (!whatsAppController.hasContactsPermission()) {
            resetToStandby()
            startActivity(Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra("BG_CALL_TARGET", target)
            })
            return
        }
        val matches = whatsAppController.findContacts(target)
        val best = matches.firstOrNull()
        if (best != null) {
            speakBg(phoneController.callPhoneNumber(best.phone, best.name))
        } else {
            speakBg("Contacts mein $target ka number nahi mila.")
        }
    }

    private fun executeBackgroundAction(res: BrainResponse) {
        val hands = JarvisHandsService.instance
        val prefs = getSharedPreferences("jarvis_ultra_prefs", Context.MODE_PRIVATE)
        val apiKey = prefs.getString("gemini_api_key", "") ?: ""
        val model = prefs.getString("gemini_model", "gemini-3.5-flash-lite") ?: "gemini-3.5-flash-lite"
        val autoSendWa = prefs.getBoolean("auto_send_wa", true)

        when (res.action) {
            "CALL_PHONE" -> handleCallBackground(res.target)
            "AGENT_TASK" -> startAutonomousAgent(res.message)
            "MEMORY_SAVE" -> {
                JarvisMemoryManager.addMemory(this, res.message)
                JarvisSoundFx.playSuccessChime(this)
                speakBg("Theek hai Yogesh, maine yaad rakh liya: ${res.message}")
            }
            "MEMORY_LIST" -> {
                val list = JarvisMemoryManager.getMemories(this)
                if (list.isEmpty()) speakBg("Abhi memory khali hai.")
                else speakBg("Maine ye yaad rakha hai: " + list.take(5).joinToString(". "))
            }
            "MEMORY_CLEAR" -> {
                JarvisMemoryManager.clearMemories(this)
                speakBg("Saari saved memory clear kar di hai.")
            }
            "READ_SCREEN" -> {
                if (hands == null) { speakBg("Screen padhne ke liye HANDS permission ON karo."); return }
                mainHandler.postDelayed({
                    val txt = hands.captureScreenText()
                    if (txt.isBlank()) speakBg("Screen par koi padhne layak text nahi mila.")
                    else {
                        updateBubbleVisual("THINKING")
                        geminiBrain.explainScreenText(apiKey, model, txt, res.message) { ans -> speakBg(ans) }
                    }
                }, 400L)
            }
            "NOTIF_READ_LAST" -> {
                if (JarvisNotificationService.lastSender.isBlank()) speakBg("Abhi koi naya message nahi aaya hai.")
                else speakBg("${JarvisNotificationService.lastSender} ka ${JarvisNotificationService.lastAppLabel} message tha: ${JarvisNotificationService.lastText}")
            }
            "NOTIF_REPLY" -> {
                val (_, msg) = JarvisNotificationService.replyToLast(this, res.message)
                JarvisSoundFx.playSuccessChime(this)
                speakBg(msg)
            }
            "PLAY_SPOTIFY" -> speakBg(com.yogesh.jarvis.features.JarvisQuickFixHelper.playSpotify(this, res.target))
            "PLAY_YOUTUBE" -> speakBg(com.yogesh.jarvis.features.JarvisQuickFixHelper.playYouTube(this, res.target))
            "YOUTUBE_SEARCH" -> speakBg(com.yogesh.jarvis.features.JarvisQuickFixHelper.playYouTube(this, res.target))
            "YOUTUBE_COMMENT" -> {
                if (hands == null) { speakBg("Pehle Hands permission on karo."); return }
                mainHandler.postDelayed({ hands.postYouTubeComment(res.message) { _, s -> speakBg(s) } }, 350L)
            }
            "SEARCH_CHROME" -> speakBg(phoneController.searchInChrome(res.target))
            "STUDY_MODE" -> speakBg(phoneController.startStudyMode(res.target.toIntOrNull() ?: 25))
            "NIGHT_MODE" -> speakBg(phoneController.startNightMode())
            "SCROLL_NEXT" -> { if (hands == null) speakBg("Hands permission ON karo.") else { hands.scrollNextReel(); resetToStandby() } }
            "SCROLL_PREV" -> { if (hands == null) speakBg("Hands permission ON karo.") else { hands.scrollPrevReel(); resetToStandby() } }
            "AUTO_SCROLL_START" -> {
                if (hands == null) { speakBg("Hands permission ON karo."); return }
                val secs = res.target.toIntOrNull() ?: 15
                val delay = if (res.message.isNotBlank()) { phoneController.openAppByName(res.message); 3500L } else 1800L
                hands.startAutoScroll(secs, delay)
                speakBg(res.reply.ifBlank { "Smart Auto-Reel chalu ho gaya." })
            }
            "AUTO_SCROLL_STOP" -> { hands?.stopAutoScroll(); speakBg(res.reply.ifBlank { "Auto reel band kar diya." }) }
            "TAP_TEXT" -> {
                if (hands == null) speakBg("Hands permission ON karo.")
                else if (!hands.tapByText(res.target.trim())) speakBg("${res.target} button nahi mila.")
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
            "SET_ALARM" -> speakBg(com.yogesh.jarvis.features.JarvisQuickFixHelper.setAlarm(this, res.target, res.message))
            "ALARM" -> speakBg(if (res.target.contains(":")) com.yogesh.jarvis.features.JarvisQuickFixHelper.setAlarm(this, res.target, res.message) else phoneController.openAlarmApp())
            "SETTINGS_WIFI" -> speakBg(phoneController.openSettings("WIFI"))
            "SETTINGS_BLUETOOTH" -> speakBg(phoneController.openSettings("BLUETOOTH"))
            "SETTINGS_GENERAL" -> speakBg(phoneController.openSettings("GENERAL"))
            "WHATSAPP_TEXT" -> {
                val targetName = res.target.trim()
                val msgText = res.message.ifBlank { "Hello" }
                if (targetName.isBlank()) { speakBg("Kisko WhatsApp bhejna hai? Naam aur message bolo."); return }
                handleWhatsAppBackground(hands, targetName, msgText, autoSendWa)
            }
            else -> speakBg(res.reply.ifBlank { "Samajh gaya Yogesh." })
        }
    }

    private fun handleWhatsAppBackground(hands: JarvisHandsService?, targetName: String, msgText: String, autoSendWa: Boolean) {
        if (hands != null && hands.isWhatsAppOpen()) {
            mainHandler.postDelayed({
                hands.openChatAndTypeOnScreen(targetName, msgText, autoSendWa) { handledOnScreen, statusMsg ->
                    if (handledOnScreen) {
                        JarvisSoundFx.playSuccessChime(this)
                        speakBg(statusMsg)
                    } else {
                        fallbackToContactsOrWhatsAppSearch(hands, targetName, msgText, autoSendWa, alreadyTriedOpenApp = true)
                    }
                }
            }, 450L)
            return
        }
        fallbackToContactsOrWhatsAppSearch(hands, targetName, msgText, autoSendWa, alreadyTriedOpenApp = false)
    }

    private fun fallbackToContactsOrWhatsAppSearch(
        hands: JarvisHandsService?,
        targetName: String,
        msgText: String,
        autoSendWa: Boolean,
        alreadyTriedOpenApp: Boolean
    ) {
        if (!whatsAppController.hasContactsPermission()) {
            resetToStandby()
            startActivity(Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra("BG_WHATSAPP_CONTACT", targetName)
                putExtra("BG_WHATSAPP_MSG", msgText)
            })
            return
        }

        val matches = whatsAppController.findContacts(targetName)
        if (matches.isNotEmpty()) {
            val best = matches.first()
            if (autoSendWa) {
                val action = PendingWhatsAppAction(best.name, best.phone, msgText)
                whatsAppController.openWhatsAppChat(action)
                if (hands != null) {
                    hands.scheduleAutoClickWhatsAppSend(1650L) { sent ->
                        if (sent) {
                            JarvisSoundFx.playSuccessChime(this)
                            speakBg("${best.name} ko WhatsApp message bhej diya hai.")
                        } else {
                            speakBg("${best.name} ki chat khol di hai, Send dabao.")
                        }
                    }
                } else {
                    speakBg("${best.name} ki chat khol di hai, Send dabao.")
                }
            } else {
                resetToStandby()
                startActivity(Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra("BG_WHATSAPP_CONTACT", targetName)
                    putExtra("BG_WHATSAPP_MSG", msgText)
                })
            }
            return
        }

        if (hands != null && !alreadyTriedOpenApp) {
            phoneController.openAppByName("whatsapp")
            mainHandler.postDelayed({
                hands.openChatAndTypeOnScreen(targetName, msgText, autoSendWa) { handled, statusMsg ->
                    if (handled) {
                        JarvisSoundFx.playSuccessChime(this)
                        speakBg(statusMsg)
                    } else speakBg("Phone Contacts aur WhatsApp dono mein $targetName nahi mila.")
                }
            }, 1500L)
        } else {
            speakBg("Phone Contacts aur WhatsApp dono mein $targetName nahi mila.")
        }
    }

    // ==================== PHASE 12: VISION-POWERED AUTONOMOUS AGENT ====================
    private fun showOrUpdateAgentChecklist(status: String, checklist: List<String>, completedCount: Int) {
        mainHandler.post {
            val density = resources.displayMetrics.density
            if (agentOverlayView == null) {
                val bg = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 18 * density
                    setColor(Color.parseColor("#EB090B12"))
                    setStroke((1.5f * density).toInt(), Color.parseColor("#A855F7"))
                }
                val box = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = bg
                    setPadding((14 * density).toInt(), (10 * density).toInt(), (14 * density).toInt(), (10 * density).toInt())
                    elevation = 20f
                }

                val headerRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val title = TextView(this).apply {
                    text = "⚡ J.A.R.V.I.S VISION AGENT..."
                    textSize = 11f
                    setTextColor(Color.parseColor("#38BDF8"))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val stopBtn = TextView(this).apply {
                    text = " STOP "
                    textSize = 11f
                    setTextColor(Color.WHITE)
                    setBackgroundColor(Color.parseColor("#DC2626"))
                    setPadding((8 * density).toInt(), (3 * density).toInt(), (8 * density).toInt(), (3 * density).toInt())
                    setOnClickListener { stopAutonomousAgent("Agent ruk gaya.") }
                }
                headerRow.addView(title)
                headerRow.addView(stopBtn)

                val body = TextView(this).apply {
                    text = "☐ Planning steps..."
                    textSize = 12.5f
                    setTextColor(Color.WHITE)
                    setPadding(0, (6 * density).toInt(), 0, 0)
                }

                box.addView(headerRow)
                box.addView(body)

                val params = WindowManager.LayoutParams(
                    (resources.displayMetrics.widthPixels * 0.88f).toInt(),
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    y = (56 * density).toInt()
                }

                agentOverlayView = box
                agentTitleText = title
                agentChecklistText = body
                try { windowManager?.addView(box, params) } catch (_: Exception) {}
            }

            agentTitleText?.text = "⚡ $status"
            if (checklist.isNotEmpty()) {
                val formatted = checklist.mapIndexed { idx, item ->
                    val mark = if (idx < completedCount) "☑" else "☐"
                    "$mark $item"
                }.joinToString("\n")
                agentChecklistText?.text = formatted
            }
        }
    }

    private fun hideAgentChecklist() {
        mainHandler.post {
            agentOverlayView?.let { try { windowManager?.removeView(it) } catch (_: Exception) {} }
            agentOverlayView = null; agentTitleText = null; agentChecklistText = null
        }
    }

    private fun stopAutonomousAgent(speakMsg: String = "") {
        isAgentRunning = false
        hideAgentChecklist()
        if (speakMsg.isNotBlank()) speakBg(speakMsg) else resetToStandby()
    }

    private fun startAutonomousAgent(goal: String) {
        val hands = JarvisHandsService.instance
        if (hands == null) {
            speakBg("Autonomous Agent ke liye pehle HANDS permission ON karo.")
            return
        }
        voskWakeEngine.stop()
        isAgentRunning = true
        agentGoal = goal
        agentStepIndex = 0
        consecutiveMisses = 0
        agentPastSteps.clear()
        updateBubbleVisual("THINKING")
        showOrUpdateAgentChecklist("Starting Vision Agent...", listOf("Analyzing: ${goal.take(45)}"), 0)
        mainHandler.postDelayed({ runNextAgentStep() }, 650L)
    }

    private fun runNextAgentStep() {
        if (!isAgentRunning || isDestroyed) return
        val hands = JarvisHandsService.instance
        if (hands == null) { stopAutonomousAgent("Hands service disconnect ho gayi."); return }
        if (agentStepIndex >= 24) { stopAutonomousAgent("Task steps complete ho gaye Yogesh!"); return }
        agentStepIndex++

        val prefs = getSharedPreferences("jarvis_ultra_prefs", Context.MODE_PRIVATE)
        val apiKey = prefs.getString("gemini_api_key", "") ?: ""
        val model = prefs.getString("gemini_model", "gemini-3.5-flash-lite") ?: "gemini-3.5-flash-lite"
        val visionEnabled = prefs.getBoolean("vision_agent_enabled", true)

        val curPkg = hands.getCurrentAppPackage()
        val (uiMap, uiNodes) = AgentScreenHelper.captureUiMap(hands)

        fun askBrain(screenshotJpeg: ByteArray?) {
            if (!isAgentRunning || isDestroyed) return
            agentEngine.decideNextStep(apiKey, model, agentGoal, curPkg, uiMap, agentPastSteps, screenshotJpeg) { decision ->
                handleAgentDecision(hands, uiNodes, decision)
            }
        }

        if (visionEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ScreenCaptureHelper.captureJpeg(hands) { jpeg ->
                askBrain(jpeg)
            }
        } else {
            askBrain(null)
        }
    }

    private fun handleAgentDecision(
        hands: JarvisHandsService,
        uiNodes: List<AgentUiNode>,
        decision: AgentStepDecision
    ) {
        if (!isAgentRunning || isDestroyed) return
        showOrUpdateAgentChecklist(decision.status, decision.checklist, decision.completedCount)

        when (decision.action) {
            "OPEN_APP" -> {
                consecutiveMisses = 0
                agentPastSteps.add("OPEN_APP(${decision.appName})")
                phoneController.openAppByName(decision.appName)
                mainHandler.postDelayed({ runNextAgentStep() }, 2400L)
            }
            "CLICK_NODE" -> {
                val target = uiNodes.firstOrNull { it.id == decision.nodeId }
                if (target != null) {
                    consecutiveMisses = 0
                    agentPastSteps.add("CLICK [${target.id}] ${target.label}")
                    AgentScreenHelper.tapBounds(hands, target.bounds)
                } else {
                    consecutiveMisses++
                    agentPastSteps.add("CLICK_MISS(${decision.nodeId})")
                    if (consecutiveMisses >= 3) {
                        hands.scrollNextReel()
                        consecutiveMisses = 0
                    }
                }
                mainHandler.postDelayed({ runNextAgentStep() }, 1800L)
            }
            "CLICK_XY" -> {
                if (decision.xPercent in 0.01f..0.99f && decision.yPercent in 0.01f..0.99f) {
                    consecutiveMisses = 0
                    agentPastSteps.add("CLICK_XY(${"%.2f".format(decision.xPercent)},${"%.2f".format(decision.yPercent)})")
                    AgentScreenHelper.tapPercent(hands, decision.xPercent, decision.yPercent)
                } else {
                    consecutiveMisses++
                    agentPastSteps.add("CLICK_XY_INVALID")
                }
                mainHandler.postDelayed({ runNextAgentStep() }, 1800L)
            }
            "TYPE_NODE" -> {
                val target = uiNodes.firstOrNull { it.id == decision.nodeId }
                if (target != null) {
                    consecutiveMisses = 0
                    agentPastSteps.add("TYPE [${target.id}] ${decision.text}")
                    val ok = AgentScreenHelper.typeIntoBounds(hands, target.bounds, decision.text, decision.pressEnter)
                    if (!ok) {
                        AgentScreenHelper.tapBounds(hands, target.bounds)
                        mainHandler.postDelayed({
                            AgentScreenHelper.typeIntoBounds(hands, target.bounds, decision.text, decision.pressEnter)
                            mainHandler.postDelayed({ runNextAgentStep() }, 1800L)
                        }, 550L)
                        return
                    }
                } else {
                    consecutiveMisses++
                    agentPastSteps.add("TYPE_MISS(${decision.nodeId})")
                }
                mainHandler.postDelayed({ runNextAgentStep() }, 1900L)
            }
            "SCROLL_DOWN" -> {
                consecutiveMisses = 0
                agentPastSteps.add("SCROLL_DOWN")
                hands.scrollNextReel()
                mainHandler.postDelayed({ runNextAgentStep() }, 1400L)
            }
            "SCROLL_UP" -> {
                consecutiveMisses = 0
                agentPastSteps.add("SCROLL_UP")
                hands.scrollPrevReel()
                mainHandler.postDelayed({ runNextAgentStep() }, 1400L)
            }
            "BACK" -> {
                consecutiveMisses = 0
                agentPastSteps.add("BACK")
                hands.pressBack()
                mainHandler.postDelayed({ runNextAgentStep() }, 1300L)
            }
            "WAIT" -> {
                agentPastSteps.add("WAIT")
                mainHandler.postDelayed({ runNextAgentStep() }, 2000L)
            }
            else -> {
                JarvisSoundFx.playSuccessChime(this)
                mainHandler.postDelayed({
                    stopAutonomousAgent(decision.status.ifBlank { "Kaam poora ho gaya Yogesh!" })
                }, 1200L)
            }
        }
    }

    override fun onDestroy() {
        isAgentRunning = false
        hideAgentChecklist()
        isDestroyed = true; isRunning = false; isWakeMode = false; wakeStatus = ""
        JarvisHandsService.onAutoScrollChanged = null
        mainHandler.removeCallbacksAndMessages(null)
        voskWakeEngine.destroy(); abandonMediaDuck()
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
        bubbleContainer?.let { try { windowManager?.removeView(it) } catch (_: Exception) {} }
        bubbleContainer = null
        com.yogesh.jarvis.features.JarvisVolTriggerHelper.unregisterVolumeObserver(this)
        super.onDestroy()
        com.yogesh.jarvis.features.JarvisVolTriggerHelper.isOverlayRunning = false
    }
}
