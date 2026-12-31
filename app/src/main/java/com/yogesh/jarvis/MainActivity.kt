package com.yogesh.jarvis

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.yogesh.jarvis.actions.PendingWhatsAppAction
import com.yogesh.jarvis.actions.PhoneController
import com.yogesh.jarvis.actions.WhatsAppController
import com.yogesh.jarvis.ai.BrainResponse
import com.yogesh.jarvis.ai.CommandRouter
import com.yogesh.jarvis.ai.GeminiBrain
import com.yogesh.jarvis.ai.JarvisMemoryManager
import com.yogesh.jarvis.service.JarvisHandsService
import com.yogesh.jarvis.service.JarvisNotificationService
import com.yogesh.jarvis.service.JarvisOverlayService
import com.yogesh.jarvis.ui.ArcReactorVisualizer
import com.yogesh.jarvis.ui.JarvisThemeManager
import com.yogesh.jarvis.voice.JarvisSoundFx
import com.yogesh.jarvis.voice.JarvisVoiceManager
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ChatMessage(val sender: String, val text: String)

class MainActivity : ComponentActivity() {
    private val bgWhatsAppTrigger = mutableStateOf<Pair<String, String>?>(null)
    private val bgCallTrigger = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try { com.yogesh.jarvis.features.JarvisShizukuHelper.requestPermissionIfNeeded() } catch (_: Throwable) {}
        com.yogesh.jarvis.features.JarvisCrashGuard.install(this)
        try { com.yogesh.jarvis.features.JarvisCallAssistant.ensureCallPermissions(this) } catch (_: Throwable) {}
        checkIncomingIntent(intent)
        setContent {
            com.yogesh.jarvis.features.JarvisReelOverlayHost {
            JarvisMainScreen(
                incomingWhatsApp = bgWhatsAppTrigger.value,
                onConsumedWhatsApp = { bgWhatsAppTrigger.value = null },
                incomingCallTarget = bgCallTrigger.value,
                onConsumedCall = { bgCallTrigger.value = null }
            )
        
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        checkIncomingIntent(intent)
    }

    private fun checkIncomingIntent(intent: Intent?) {
        val contact = intent?.getStringExtra("BG_WHATSAPP_CONTACT")
        val msg = intent?.getStringExtra("BG_WHATSAPP_MSG")
        if (!contact.isNullOrBlank()) {
            bgWhatsAppTrigger.value = contact to (msg ?: "Hello")
        }
        val callTarget = intent?.getStringExtra("BG_CALL_TARGET")
        if (!callTarget.isNullOrBlank()) {
            bgCallTrigger.value = callTarget
        }
    }
}

private fun bitmapToCompressedJpeg(src: Bitmap): ByteArray {
    val maxSide = 1024
    val scale = minOf(maxSide.toFloat() / src.width, maxSide.toFloat() / src.height, 1f)
    val resized = if (scale < 1f) Bitmap.createScaledBitmap(src, (src.width * scale).toInt(), (src.height * scale).toInt(), true) else src
    val out = ByteArrayOutputStream()
    resized.compress(Bitmap.CompressFormat.JPEG, 82, out)
    return out.toByteArray()
}

@Composable
fun JarvisMainScreen(
    incomingWhatsApp: Pair<String, String>?,
    onConsumedWhatsApp: () -> Unit,
    incomingCallTarget: String?,
    onConsumedCall: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val clipboard = LocalClipboardManager.current
    val prefs = remember { context.getSharedPreferences("jarvis_ultra_prefs", Context.MODE_PRIVATE) }
    val phoneController = remember { PhoneController(context) }
    val whatsAppController = remember { WhatsAppController(context) }
    val geminiBrain = remember { GeminiBrain() }
    val uiHandler = remember { Handler(Looper.getMainLooper()) }

    var apiKey by remember { mutableStateOf(prefs.getString("gemini_api_key", "") ?: "") }
    var preferredModel by remember { mutableStateOf(prefs.getString("gemini_model", "gemini-3.5-flash-lite") ?: "gemini-3.5-flash-lite") }
    var activeTheme by remember { mutableStateOf(JarvisThemeManager.getSelectedTheme(context)) }
    var activeIconAlias by remember { mutableStateOf(JarvisThemeManager.getSelectedIconAlias(context)) }
    var customAvatar by remember { mutableStateOf(JarvisThemeManager.loadCustomAvatar(context)) }
    var contactsGranted by remember { mutableStateOf(whatsAppController.hasContactsPermission()) }

    var autoSendWa by remember { mutableStateOf(prefs.getBoolean("auto_send_wa", true)) }
    var visionAgentOn by remember { mutableStateOf(prefs.getBoolean("vision_agent_enabled", true)) }
    var notifReaderOn by remember { mutableStateOf(JarvisNotificationService.isReaderOn(context)) }
    var soundFxOn by remember { mutableStateOf(JarvisSoundFx.isEnabled(context)) }
    var voiceRate by remember { mutableFloatStateOf(prefs.getFloat("voice_rate", 1.03f)) }
    var voicePitch by remember { mutableFloatStateOf(prefs.getFloat("voice_pitch", 0.96f)) }
    var memoriesList by remember { mutableStateOf(JarvisMemoryManager.getMemories(context)) }

    var showApiDialog by remember { mutableStateOf(false) }
    var showThemeDialog by remember { mutableStateOf(false) }
    var showVisionDialog by remember { mutableStateOf(false) }
    var showMemoryDialog by remember { mutableStateOf(false) }
    var showStudioDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showRoutinesDialog by remember { mutableStateOf(false) }
    var showRemindersDialog by remember { mutableStateOf(false) }
    var showProfileDialog by remember { mutableStateOf(false) }
    var showVoiceStudioDialog by remember { mutableStateOf(false) }
    var showConnectorsDialog by remember { mutableStateOf(false) }
    var connUrlInput by remember { mutableStateOf(com.yogesh.jarvis.features.JarvisConnectorManager.getWebhookUrl(context)) }
    var connTokenInput by remember { mutableStateOf(com.yogesh.jarvis.features.JarvisConnectorManager.getAuthToken(context)) }
    var connEnabled by remember { mutableStateOf(com.yogesh.jarvis.features.JarvisConnectorManager.isEnabled(context)) }
    var connStatus by remember { mutableStateOf(if (com.yogesh.jarvis.features.JarvisConnectorManager.isReady(context)) "Cloud Connector Active hai!" else "n8n / Render / Auto-Video Webhook URL jodo.") }
    var customUserName by remember { mutableStateOf(com.yogesh.jarvis.features.JarvisProfileManager.getUserName(context)) }
    var customAiName by remember { mutableStateOf(com.yogesh.jarvis.features.JarvisProfileManager.getAiName(context)) }
    var customFooter by remember { mutableStateOf(com.yogesh.jarvis.features.JarvisProfileManager.getFooterCredit(context)) }
    var bestFriendIdleOn by remember { mutableStateOf(com.yogesh.jarvis.features.JarvisProfileManager.isBestFriendIdleEnabled(context)) }
    var proactiveNudgeCount by remember { mutableStateOf(0) }
    var lastProactiveAt by remember { mutableStateOf(0L) }
    var routinesList by remember { mutableStateOf(com.yogesh.jarvis.features.JarvisRoutineManager.getRoutines(context)) }
    var remindersList by remember { mutableStateOf(com.yogesh.jarvis.features.JarvisReminderManager.getActiveReminders(context)) }
    var newRoutineName by remember { mutableStateOf("") }
    var newRoutineActions by remember { mutableStateOf("MUTE, TIMER_30") }
    var newReminderText by remember { mutableStateOf("") }
    var newReminderMins by remember { mutableStateOf("10") }
    var isRecordingVoice by remember { mutableStateOf(false) }
    var voiceSpeedVal by remember { mutableStateOf(com.yogesh.jarvis.features.JarvisProfileManager.getVoiceSpeed(context)) }
    var voicePitchVal by remember { mutableStateOf(com.yogesh.jarvis.features.JarvisProfileManager.getVoicePitch(context)) }
    var elevenKeyInput by remember { mutableStateOf(com.yogesh.jarvis.features.JarvisVoiceCloneManager.getElevenApiKey(context)) }
    var elevenVoiceIdInput by remember { mutableStateOf(com.yogesh.jarvis.features.JarvisVoiceCloneManager.getElevenVoiceId(context)) }
    var clonedVoiceOn by remember { mutableStateOf(com.yogesh.jarvis.features.JarvisVoiceCloneManager.isClonedVoiceEnabled(context)) }
    var realGreetingOn by remember { mutableStateOf(com.yogesh.jarvis.features.JarvisVoiceCloneManager.isCustomGreetingEnabled(context)) }
    var voiceStudioStatus by remember { mutableStateOf(if (com.yogesh.jarvis.features.JarvisVoiceCloneManager.hasSample(context)) "Real voice sample saved hai!" else "15-20 sec ki real voice record ya select karo.") }
    val voiceFilePicker = rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val ok = com.yogesh.jarvis.features.JarvisVoiceCloneManager.importAudioUri(context, uri)
            voiceStudioStatus = if (ok) "Voice file load ho gayi! Ab Test ya Clone karo." else "Audio file load nahi ho paayi."
        }
    }
    var volTriggerOn by remember { mutableStateOf(context.getSharedPreferences("jarvis_ultra_prefs", Context.MODE_PRIVATE).getBoolean("vol_double_click_enabled", true)) }
    var visionPrompt by remember { mutableStateOf("") }

    var jarvisState by remember { mutableStateOf("IDLE") }
    var rmsLevel by remember { mutableFloatStateOf(0f) }
    var liveTranscript by remember { mutableStateOf("") }
    var typedInput by remember { mutableStateOf("") }
    var pendingWhatsApp by remember { mutableStateOf<PendingWhatsAppAction?>(null) }
    var pendingAfterContactsPerm by remember { mutableStateOf<Pair<String, String>?>(null) }
    var pendingCallTarget by remember { mutableStateOf<String?>(null) }
    var pendingCallNumberLabel by remember { mutableStateOf<Pair<String, String>?>(null) }

    val handsReady = JarvisHandsService.isConnected
    val autoScrolling = JarvisHandsService.isAutoScrolling
    val bgBubbleOn = JarvisOverlayService.isRunning
    val wakeModeOn = JarvisOverlayService.isWakeMode
    val wakeStatus = JarvisOverlayService.wakeStatus
    val batteryPct = remember { phoneController.getBatteryLevel() }
    val timeNow = remember { SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date()) }

    var messages by remember {
        mutableStateOf(
            listOf(
                ChatMessage(
                    "JARVIS",
                    "Namaste Yogesh! Mark XII ready hai — Direct Phone Call (no WhatsApp mix-up!), Vision-Powered Agent (screen dekh kar tap!), aur Permanent Signed Build support sab ready hai!"
                )
            )
        )
    }

    val listState = rememberLazyListState()
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }

    var voiceManager by remember { mutableStateOf<JarvisVoiceManager?>(null) }

    fun reply(text: String) {
        if (text.isBlank()) return
        messages = messages + ChatMessage("JARVIS", text)
        com.yogesh.jarvis.features.JarvisSwaraVoice.speak(com.yogesh.jarvis.features.JarvisCrashGuard.appContext, text) { voiceManager?.speak(text) }
    }

    fun notifyBubbleThemeRefresh() {
        if (JarvisOverlayService.isRunning) {
        context.getSharedPreferences("jarvis_ultra_prefs", Context.MODE_PRIVATE).edit().putBoolean("show_floating_bubble", false).apply()
            val svc = Intent(context, JarvisOverlayService::class.java).apply {
                action = JarvisOverlayService.ACTION_REFRESH_THEME
            }
            try { context.startService(svc) } catch (_: Exception) {}
        }
    }

    fun runVisionAnalysis(bitmap: Bitmap) {
        val prompt = visionPrompt.trim()
        visionPrompt = ""
        messages = messages + ChatMessage("YOGESH", if (prompt.isNotBlank()) "[Photo] $prompt" else "[Photo bheji hai — Analyze karo]")
        jarvisState = "THINKING"
        geminiBrain.analyzeImage(apiKey, preferredModel, bitmapToCompressedJpeg(bitmap), prompt) { answer ->
            jarvisState = "IDLE"
            reply(answer)
        }
    }

    val visionCameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bmp ->
        if (bmp != null) runVisionAnalysis(bmp) else reply("Camera se photo cancel ho gayi.")
    }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) visionCameraLauncher.launch(null) else reply("Camera permission zaroori hai.")
    }
    val visionGalleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            try {
                val bmp = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                if (bmp != null) runVisionAnalysis(bmp) else reply("Photo read nahi ho payi.")
            } catch (_: Exception) { reply("Photo load error.") }
        }
    }
    val avatarGalleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            try {
                val bmp = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                if (bmp != null) {
                    customAvatar = JarvisThemeManager.saveCustomAvatar(context, bmp)
                    notifyBubbleThemeRefresh()
                    reply("Naya Anime Character Avatar set ho gaya hai!")
                }
            } catch (_: Exception) { reply("Avatar photo set nahi ho payi.") }
        }
    }

    var pendingMediaMime by remember { mutableStateOf("image/*") }
    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) reply(whatsAppController.shareMediaToWhatsApp(uri, pendingMediaMime))
        else reply("Koi file select nahi ki gayi.")
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) reply("Mic permission mil gayi! Ab dobara tap karo.") else liveTranscript = "Microphone permission zaroori hai."
    }

    val callPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        val pending = pendingCallNumberLabel
        pendingCallNumberLabel = null
        if (pending != null) {
            reply(phoneController.callPhoneNumber(pending.first, pending.second))
        }
    }

    fun startPhoneCallResolved(number: String, label: String) {
        if (!phoneController.hasCallPermission()) {
            pendingCallNumberLabel = number to label
            callPermissionLauncher.launch(Manifest.permission.CALL_PHONE)
        } else {
        context.getSharedPreferences("jarvis_ultra_prefs", Context.MODE_PRIVATE).edit().putBoolean("show_floating_bubble", true).apply()
            reply(phoneController.callPhoneNumber(number, label))
        }
    }

    fun sendWhatsAppDirectly(action: PendingWhatsAppAction) {
        whatsAppController.openWhatsAppChat(action)
        val hands = JarvisHandsService.instance
        if (autoSendWa && hands != null) {
            reply("${action.contactName} ko message bhej raha hoon.")
            hands.scheduleAutoClickWhatsAppSend(1650L) { sent ->
                if (sent) {
                    JarvisSoundFx.playSuccessChime(context)
                    voiceManager?.speak("${action.contactName} ko message send ho gaya.")
                }
            }
        } else {
            reply("${action.contactName} ki WhatsApp chat khol di hai, Send dabao.")
        }
    }

    fun prepareWhatsAppMessageAfterPerm(contactName: String, msgText: String) {
        if (contactName.isBlank()) { reply("Kisko WhatsApp bhejna hai? Naam aur message bolo."); return }
        val matches = whatsAppController.findContacts(contactName)
        val finalMsg = msgText.ifBlank { "Hello" }
        if (matches.isEmpty()) {
            val hands = JarvisHandsService.instance
            if (hands != null) {
                reply("Contacts mein '$contactName' nahi mila, WhatsApp kholkar search kar raha hoon.")
                phoneController.openAppByName("whatsapp")
                uiHandler.postDelayed({
                    hands.openChatAndTypeOnScreen(contactName, finalMsg, autoSendWa) { ok, status ->
                        if (ok) voiceManager?.speak(status) else voiceManager?.speak("WhatsApp par bhi $contactName nahi mila.")
                    }
                }, 1500L)
            } else {
                reply("Contacts mein '$contactName' nahi mila. HANDS permission ON karo.")
            }
            return
        }

        val best = matches.first()
        val action = PendingWhatsAppAction(best.name, best.phone, finalMsg)
        if (autoSendWa) sendWhatsAppDirectly(action)
        else {
            pendingWhatsApp = action
            reply("Kya main ${best.name} ko ye WhatsApp bheju: '$finalMsg'? Confirm dabao.")
        }
    }

    fun resolveAndCallAfterContactsPerm(target: String) {
        val cleanTarget = target.trim()
        val onlyDigits = cleanTarget.replace(Regex("[^0-9+]"), "")
        if (onlyDigits.length >= 7) {
            startPhoneCallResolved(onlyDigits, cleanTarget)
            return
        }
        val matches = whatsAppController.findContacts(cleanTarget)
        val best = matches.firstOrNull()
        if (best != null) startPhoneCallResolved(best.phone, best.name)
        else reply("Contacts mein '$cleanTarget' ka number nahi mila.")
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        contactsGranted = granted
        if (granted) {
            val waPending = pendingAfterContactsPerm
            pendingAfterContactsPerm = null
            val callPending = pendingCallTarget
            pendingCallTarget = null
            when {
                callPending != null -> resolveAndCallAfterContactsPerm(callPending)
                waPending != null -> prepareWhatsAppMessageAfterPerm(waPending.first, waPending.second)
                else -> reply("Contacts permission ON ho gayi!")
            }
        } else {
            pendingAfterContactsPerm = null
            pendingCallTarget = null
            reply("Contacts permission ke bina saved number nahi dhundh sakta.")
        }
    }

    fun prepareWhatsAppMessage(contactName: String, msgText: String) {
        if (!whatsAppController.hasContactsPermission()) {
            pendingAfterContactsPerm = contactName to msgText
            reply("Pehle Contacts permission Allow dabao.")
            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
            return
        }
        prepareWhatsAppMessageAfterPerm(contactName, msgText)
    }

    fun preparePhoneCall(target: String) {
        val clean = target.trim()
        if (clean.isBlank()) { reply("Kisko call karna hai? Naam ya number bolo."); return }
        val onlyDigits = clean.replace(Regex("[^0-9+]"), "")
        if (onlyDigits.length >= 7) {
            startPhoneCallResolved(onlyDigits, clean)
            return
        }
        if (!whatsAppController.hasContactsPermission()) {
            pendingCallTarget = clean
            reply("Call karne ke liye pehle Contacts permission Allow dabao.")
            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
            return
        }
        resolveAndCallAfterContactsPerm(clean)
    }

    fun ensureOverlayAndMic(): Boolean {
        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO); return false }
        if (!Settings.canDrawOverlays(context)) {
            context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
            reply("Pehle 'Display over other apps' allow karo, phir dobara tap karo.")
            return false
        }
        return true
    }

    fun toggleBackgroundBubble() {
        if (JarvisOverlayService.isRunning) {
            context.stopService(Intent(context, JarvisOverlayService::class.java))
            reply("Background Bubble band kar diya hai.")
        } else {
            if (!ensureOverlayAndMic()) return
            val svc = Intent(context, JarvisOverlayService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(svc) else context.startService(svc)
            reply("Background Bubble ON!")
        }
    }

    fun toggleHandsFreeWake() {
        if (!ensureOverlayAndMic()) return
        val nextEnable = !JarvisOverlayService.isWakeMode
        val svc = Intent(context, JarvisOverlayService::class.java).apply {
            action = JarvisOverlayService.ACTION_SET_WAKE
            putExtra("ENABLE", nextEnable)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(svc) else context.startService(svc)
        if (nextEnable) messages = messages + ChatMessage("JARVIS", "Offline 'Hey Jarvis' AI start ho raha hai!")
        else reply("Offline 'Hey Jarvis' Mode band kar diya.")
    }

    fun toggleNotificationReader() {
        if (!JarvisNotificationService.isPermissionGranted(context)) {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
            reply("Notification Access mein 'JARVIS Notification Reader' ko ON kar do, phir wapas aakar tap karo.")
            return
        }
        val next = !notifReaderOn
        JarvisNotificationService.setReaderOn(context, next)
        notifReaderOn = next
        reply(if (next) "Notification Reader ON!" else "Notification Reader band kar diya.")
    }

    fun openAccessibilitySettings() {
        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        reply("Accessibility settings mein 'JARVIS Autonomous Hands' ko ON kar do.")
    }

    LaunchedEffect(incomingWhatsApp) {
        if (incomingWhatsApp != null) {
            prepareWhatsAppMessage(incomingWhatsApp.first, incomingWhatsApp.second)
            onConsumedWhatsApp()
        }
    }

    LaunchedEffect(incomingCallTarget) {
        if (incomingCallTarget != null) {
            preparePhoneCall(incomingCallTarget)
            onConsumedCall()
        }
    }

    fun executeBrainAction(res: BrainResponse) {
        val hands = JarvisHandsService.instance
        when (res.action) {
            "CALL_PHONE" -> preparePhoneCall(res.target)
            "AGENT_TASK" -> {
                if (hands == null) { openAccessibilitySettings(); return }
                if (!ensureOverlayAndMic()) return
                reply("Vision Agent shuru kar raha hoon, screen par live steps dekho!")
                val svc = Intent(context, JarvisOverlayService::class.java).apply {
                    action = JarvisOverlayService.ACTION_START_AGENT
                    putExtra("AGENT_GOAL", res.message)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(svc)
                else context.startService(svc)
                activity?.moveTaskToBack(true)
            }
            "MEMORY_SAVE" -> {
                JarvisMemoryManager.addMemory(context, res.message)
                memoriesList = JarvisMemoryManager.getMemories(context)
                JarvisSoundFx.playSuccessChime(context)
                reply("Yaad rakh liya Yogesh: ${res.message}")
            }
            "MEMORY_LIST" -> {
                memoriesList = JarvisMemoryManager.getMemories(context)
                if (memoriesList.isEmpty()) reply("Abhi permanent memory khali hai.")
                else reply("Saved memories:\n" + memoriesList.mapIndexed { i, m -> "${i + 1}. $m" }.joinToString("\n"))
            }
            "MEMORY_CLEAR" -> {
                JarvisMemoryManager.clearMemories(context)
                memoriesList = emptyList()
                reply("Saari saved memories clear kar di hain.")
            }
            "READ_SCREEN" -> {
                if (hands == null) { openAccessibilitySettings(); return }
                reply("Screen padh raha hoon...")
                activity?.moveTaskToBack(true)
                uiHandler.postDelayed({
                    val txt = hands.captureScreenText()
                    if (txt.isBlank()) voiceManager?.speak("Screen par koi text nahi mila.")
                    else geminiBrain.explainScreenText(apiKey, preferredModel, txt, res.message) { ans -> voiceManager?.speak(ans) }
                }, 700L)
            }
            "NOTIF_READ_LAST" -> {
                if (JarvisNotificationService.lastSender.isBlank()) reply("Abhi koi naya WhatsApp/SMS message record nahi hua hai.")
                else reply("${JarvisNotificationService.lastSender} (${JarvisNotificationService.lastAppLabel}): ${JarvisNotificationService.lastText}")
            }
            "NOTIF_REPLY" -> {
                val (_, msg) = JarvisNotificationService.replyToLast(context, res.message)
                JarvisSoundFx.playSuccessChime(context)
                reply(msg)
            }
            "PLAY_SPOTIFY" -> reply(com.yogesh.jarvis.features.JarvisQuickFixHelper.playSpotify(context, res.target))
            "PLAY_YOUTUBE" -> reply(com.yogesh.jarvis.features.JarvisQuickFixHelper.playYouTube(context, res.target))
            "YOUTUBE_SEARCH" -> reply(com.yogesh.jarvis.features.JarvisQuickFixHelper.playYouTube(context, res.target))
            "YOUTUBE_COMMENT" -> {
                if (hands == null) { openAccessibilitySettings(); return }
                reply("YouTube video par comment type kar raha hoon.")
                activity?.moveTaskToBack(true)
                uiHandler.postDelayed({ hands.postYouTubeComment(res.message) { _, s -> voiceManager?.speak(s) } }, 700)
            }
            "SEARCH_CHROME" -> reply(phoneController.searchInChrome(res.target))
            "STUDY_MODE" -> reply(phoneController.startStudyMode(res.target.toIntOrNull() ?: 25))
            "NIGHT_MODE" -> reply(phoneController.startNightMode())
            "FLASHLIGHT_ON" -> reply(phoneController.setFlashlight(true))
            "FLASHLIGHT_OFF" -> reply(phoneController.setFlashlight(false))
            "BATTERY" -> reply(phoneController.getBatteryInfo())
            "VOLUME_UP" -> reply(phoneController.adjustVolume("UP"))
            "VOLUME_DOWN" -> reply(phoneController.adjustVolume("DOWN"))
            "VOLUME_MUTE" -> reply(phoneController.adjustVolume("MUTE"))
            "CAMERA" -> reply(phoneController.openCamera())
            "SET_ALARM" -> reply(com.yogesh.jarvis.features.JarvisQuickFixHelper.setAlarm(context, res.target, res.message))
            "ALARM" -> reply(if (res.target.contains(":")) com.yogesh.jarvis.features.JarvisQuickFixHelper.setAlarm(context, res.target, res.message) else phoneController.openAlarmApp())
            "SETTINGS_WIFI" -> reply(phoneController.openSettings("WIFI"))
            "SETTINGS_BLUETOOTH" -> reply(phoneController.openSettings("BLUETOOTH"))
            "SETTINGS_GENERAL" -> reply(phoneController.openSettings("GENERAL"))
            "TIMER" -> reply(phoneController.setTimer(res.target.toIntOrNull() ?: 5))
            "OPEN_APP" -> reply(phoneController.openAppByName(res.target))
            "WHATSAPP_TEXT" -> prepareWhatsAppMessage(res.target, res.message)
            "WHATSAPP_MEDIA" -> {
                val isVideo = res.target.lowercase().contains("video")
                pendingMediaMime = if (isVideo) "video/*" else "image/*"
                reply(if (isVideo) "Video select karo." else "Photo select karo.")
                mediaPicker.launch(pendingMediaMime)
            }
            "SCROLL_NEXT" -> {
                if (hands == null) { openAccessibilitySettings(); return }
                activity?.moveTaskToBack(true)
                uiHandler.postDelayed({ hands.scrollNextReel() }, 600)
            }
            "SCROLL_PREV" -> {
                if (hands == null) { openAccessibilitySettings(); return }
                activity?.moveTaskToBack(true)
                uiHandler.postDelayed({ hands.scrollPrevReel() }, 600)
            }
            "AUTO_SCROLL_START" -> {
                if (hands == null) { openAccessibilitySettings(); return }
                val secs = res.target.toIntOrNull() ?: 15
                if (res.message.isNotBlank()) {
                    reply("${res.message} kholkar Smart Auto-Reel chala raha hoon.")
                    phoneController.openAppByName(res.message)
                    hands.startAutoScroll(secs, 3500L)
                } else {
                    reply("Smart Auto-Reel ON! Reel ya Short puri hote hi khud scroll hoga.")
                    hands.startAutoScroll(secs, 2200L)
                    activity?.moveTaskToBack(true)
                }
            }
            "AUTO_SCROLL_STOP" -> { hands?.stopAutoScroll(); reply("Auto-reel scroll band kar diya hai.") }
            "TAP_TEXT" -> {
                if (hands == null) { openAccessibilitySettings(); return }
                val target = res.target.trim()
                activity?.moveTaskToBack(true)
                uiHandler.postDelayed({
                    if (!hands.tapByText(target)) voiceManager?.speak("Screen par '$target' nahi mila.")
                }, 600)
            }
            "NAV_BACK" -> { if (hands == null) openAccessibilitySettings() else { activity?.moveTaskToBack(true); uiHandler.postDelayed({ hands.pressBack() }, 350) } }
            "NAV_HOME" -> { if (hands == null) openAccessibilitySettings() else hands.pressHome() }
            "NAV_NOTIFICATIONS" -> { if (hands == null) openAccessibilitySettings() else hands.openNotifications() }
            "LOCK_SCREEN" -> { if (hands == null) openAccessibilitySettings() else hands.lockScreen() }
            else -> reply(res.reply.ifBlank { "Samajh gaya Yogesh!" })
        }
    }

    fun processCommand(spokenText: String) {
        val jarvisCtx = com.yogesh.jarvis.features.JarvisCrashGuard.appContext
        com.yogesh.jarvis.features.JarvisContinuousChat.onUserSpoke(spokenText)
        if (jarvisCtx != null && com.yogesh.jarvis.features.JarvisMasterRouter.tryHandle(jarvisCtx, spokenText) { rMsg ->
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                reply(rMsg)
                com.yogesh.jarvis.features.JarvisContinuousChat.scheduleAfterReply(context, rMsg, uiHandler) {
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        voiceManager?.startListening()
                    }
                }
            }
        }) return
        val clean = spokenText.trim()
        if (clean.isBlank()) return
        com.yogesh.jarvis.features.JarvisProfileManager.refreshCache(context)
        proactiveNudgeCount = 0
        val remAns = com.yogesh.jarvis.features.JarvisReminderManager.tryHandleVoice(context, clean)
        if (remAns != null) { remindersList = com.yogesh.jarvis.features.JarvisReminderManager.getActiveReminders(context); reply(remAns); return }
        val rouAns = com.yogesh.jarvis.features.JarvisRoutineManager.tryHandleVoice(context, clean)
        if (rouAns != null) { remindersList = com.yogesh.jarvis.features.JarvisReminderManager.getActiveReminders(context); reply(rouAns); return }
        val notifReplyAns = com.yogesh.jarvis.features.JarvisNotificationReplyManager.tryHandleReplyVoice(context, clean)
        if (notifReplyAns != null) { reply(notifReplyAns); return }
        if (com.yogesh.jarvis.features.JarvisUniversalToolbox.tryHandle(context, clean) { ans -> reply(ans) }) return
        if (com.yogesh.jarvis.features.JarvisConnectorManager.tryHandleConnectorVoice(context, clean) { ans -> reply(ans) }) {
            reply("Direct Connector par kaam bhej diya hai...")
            return
        }
        val fast = CommandRouter.tryFastPath(clean, "")
        if (fast != null) { executeBrainAction(fast); return }

        if (apiKey.isBlank()) {
            val q = clean.lowercase()
            if (q.contains("open ") || q.contains("ओपन") || q.contains("kholo") || q.contains("खोलो")) {
                val app = q.replace("jarvis", "").replace("जार्विस", "").replace("open", "").replace("ओपन", "").replace("kholo", "").replace("खोलो", "").replace("app", "").trim()
                executeBrainAction(BrainResponse("OPEN_APP", target = app))
            } else reply("Full AI Brain ke liye upar 'API KEY' par tap karke apni key paste karo!")
            return
        }

        jarvisState = "THINKING"
        val historyPairs = messages.map { it.sender to it.text }
        val mems = JarvisMemoryManager.getMemories(context)
        geminiBrain.think(apiKey, preferredModel, clean, historyPairs, mems) { response ->
            jarvisState = "IDLE"
            executeBrainAction(response)
        }
    }

    DisposableEffect(Unit) {
        val manager = JarvisVoiceManager(
            context = context,
            onListeningStateChanged = { listening -> jarvisState = if (listening) "LISTENING" else "IDLE" },
            onSpeakingStateChanged = { speaking -> jarvisState = if (speaking) "SPEAKING" else "IDLE" },
            onRmsChanged = { rms -> rmsLevel = rms },
            onPartialResult = { partial -> liveTranscript = partial },
            onFinalResult = { spokenText ->
                liveTranscript = ""
                messages = messages + ChatMessage("YOGESH", spokenText)
                processCommand(spokenText)
            },
            onError = { err -> liveTranscript = err }
        )
        voiceManager = manager
        onDispose { manager.destroy() }
    }

    val pColor = activeTheme.primaryColor
    val aColor = activeTheme.accentColor

    if (showMemoryDialog) {
        var newMemText by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showMemoryDialog = false },
            containerColor = activeTheme.bgMidColor,
            titleContentColor = pColor,
            textContentColor = Color.White,
            title = { Text("Permanent Memory Vault", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(activeTheme.bgTopColor)
                                .border(1.dp, pColor.copy(alpha = 0.5f), RoundedCornerShape(10.dp)).padding(9.dp)
                        ) {
                            if (newMemText.isEmpty()) Text("Naya note likho...", color = Color.Gray, fontSize = 12.sp)
                            BasicTextField(value = newMemText, onValueChange = { newMemText = it }, textStyle = TextStyle(color = Color.White, fontSize = 13.sp), cursorBrush = SolidColor(pColor), modifier = Modifier.fillMaxWidth())
                        }
                        Button(
                            onClick = {
                                if (newMemText.isNotBlank()) {
                                    JarvisMemoryManager.addMemory(context, newMemText)
                                    memoriesList = JarvisMemoryManager.getMemories(context)
                                    newMemText = ""
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = pColor, contentColor = Color.Black)
                        ) { Text("Add", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                    }
                    if (memoriesList.isEmpty()) {
                        Text("Abhi koi memory saved nahi hai. Bolo 'Yaad rakhna...' ya upar add karo.", fontSize = 12.sp, color = Color.LightGray)
                    } else {
                        memoriesList.forEachIndexed { idx, item ->
                            Row(
                                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(activeTheme.bgTopColor).padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("• $item", color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                Text("DEL", color = Color(0xFFFF6B6B), fontSize = 10.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.clickable {
                                        JarvisMemoryManager.removeMemory(context, idx)
                                        memoriesList = JarvisMemoryManager.getMemories(context)
                                    }.padding(start = 8.dp))
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showMemoryDialog = false }) { Text("Done", color = pColor) } }
        )
    }

    LaunchedEffect(Unit) {
        com.yogesh.jarvis.features.JarvisProfileManager.refreshCache(context)
        com.yogesh.jarvis.features.JarvisVoiceCloneManager.playStartupGreetingIfEnabled(context)
    }
    LaunchedEffect(messages.size, bestFriendIdleOn) {
        if (!bestFriendIdleOn || !com.yogesh.jarvis.features.JarvisMasterControl.isEnabled(context)) return@LaunchedEffect
        kotlinx.coroutines.delay(28_000L)
        val nowMs = System.currentTimeMillis()
        if (bestFriendIdleOn && proactiveNudgeCount < 2 && (nowMs - lastProactiveAt > 55_000L) &&
            !showSettingsDialog && !showRoutinesDialog && !showRemindersDialog && !showProfileDialog && !showVoiceStudioDialog
        ) {
            proactiveNudgeCount++
            lastProactiveAt = nowMs
            val u = com.yogesh.jarvis.features.JarvisProfileManager.getUserName(context)
            val lines = listOf(
                "Arre " + u + ", ekdam chup-chaap kyun baithe ho? Sab theek hai na?",
                "Oye " + u + "! Kahan kho gaye? Koi kaam ya baat karni hai toh bolo!",
                "Itni shaanti kyun hai " + u + "? Bore ho rahe ho toh chalo kuch mazedaar karein!",
                "Hey " + u + ", sab badhiya? Padhai, masti ya phone ka koi kaam karwana hai?"
            )
            reply(lines.random())
            // PROACTIVE_AUTO_LISTEN_V14: Wait for ElevenLabs/TTS voice to finish, then auto-open mic
            Thread {
                try {
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
                    Thread.sleep(2600L)
                    var waited = 0
                    while (am?.isMusicActive == true && waited < 5400) {
                        Thread.sleep(300L)
                        waited += 300
                    }
                    Thread.sleep(350L)
                    if (com.yogesh.jarvis.features.JarvisMasterControl.isEnabled(context) &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                    ) {
                        uiHandler.post { voiceManager?.startListening() }
                    }
                } catch (_: Throwable) {}
            }.start()
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            if (com.yogesh.jarvis.features.JarvisVolTriggerHelper.pendingAutoMic) {
                com.yogesh.jarvis.features.JarvisVolTriggerHelper.pendingAutoMic = false
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ voiceManager?.startListening() }, 4800L)
            }
            kotlinx.coroutines.delay(400L)
        }
    }
    LaunchedEffect(volTriggerOn) { if (volTriggerOn) com.yogesh.jarvis.features.JarvisVolTriggerHelper.ensureServiceStarted(context) }
    if (showSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            title = { Text("⚙ " + customAiName + " Settings", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Button(onClick = { showSettingsDialog = false; showProfileDialog = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("👤 Profile & Name (" + customUserName + ")")
                    }
                    Button(onClick = { showSettingsDialog = false; showVoiceStudioDialog = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (clonedVoiceOn) "🎤 Voice Studio (Clone ON)" else "🎤 Voice Studio & Clone")
                    }
                    Button(onClick = { showSettingsDialog = false; showConnectorsDialog = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (connEnabled) "🔗 Direct Connectors: ON" else "🔗 Direct Connectors (Auto-Video / Cloud)")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = { routinesList = com.yogesh.jarvis.features.JarvisRoutineManager.getRoutines(context); showSettingsDialog = false; showRoutinesDialog = true }, modifier = Modifier.weight(1f)) { Text("⚡ P13: Routines") }
                        Button(onClick = { remindersList = com.yogesh.jarvis.features.JarvisReminderManager.getActiveReminders(context); showSettingsDialog = false; showRemindersDialog = true }, modifier = Modifier.weight(1f)) { Text("⏰ P14: Reminders") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = { showSettingsDialog = false; showApiDialog = true }, modifier = Modifier.weight(1f)) { Text(if (apiKey.isNotBlank()) "🔑 API: ON" else "🔑 API Key") }
                        Button(onClick = { showSettingsDialog = false; showThemeDialog = true }, modifier = Modifier.weight(1f)) { Text("🎨 Theme") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = { showSettingsDialog = false; openAccessibilitySettings() }, modifier = Modifier.weight(1f)) { Text(if (handsReady) "🖐 Hands: ON" else "🖐 Hands: OFF") }
                        Button(onClick = { toggleNotificationReader() }, modifier = Modifier.weight(1f)) { Text(if (notifReaderOn) "🔔 Reply: ON" else "🔔 Reply: OFF") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = {
                            volTriggerOn = !volTriggerOn
                            context.getSharedPreferences("jarvis_ultra_prefs", Context.MODE_PRIVATE).edit().putBoolean("vol_double_click_enabled", volTriggerOn).apply()
                        }, modifier = Modifier.weight(1f)) { Text(if (volTriggerOn) "🔊 Vol-Dn: ON" else "🔊 Vol-Dn: OFF") }
                        Button(onClick = { toggleHandsFreeWake() }, modifier = Modifier.weight(1f)) { Text(if (wakeModeOn) "🎙 Wake: ON" else "🎙 Wake: OFF") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = {
                            bestFriendIdleOn = !bestFriendIdleOn
                            com.yogesh.jarvis.features.JarvisProfileManager.setBestFriendIdleEnabled(context, bestFriendIdleOn)
                        }, modifier = Modifier.weight(1f)) { Text(if (bestFriendIdleOn) "💬 Friend: ON" else "💬 Friend: OFF") }
                        Button(onClick = { showSettingsDialog = false; showStudioDialog = true }, modifier = Modifier.weight(1f)) { Text("🤖 Vision IQ") }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSettingsDialog = false }) { Text("CLOSE") } }
        )
    }
    if (showConnectorsDialog) {
        AlertDialog(
            onDismissRequest = { showConnectorsDialog = false },
            title = { Text("🔗 Direct Connectors Hub", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(connStatus)
                    Text("Apna Render / n8n / Make Webhook jodo taaki 1 voice command se Auto-Video, Gmail ya YouTube pipelines chal sakein:")
                    OutlinedTextField(value = connUrlInput, onValueChange = { connUrlInput = it }, label = { Text("Webhook URL (https://...)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = connTokenInput, onValueChange = { connTokenInput = it }, label = { Text("Secret Token (Optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = {
                            connStatus = "Testing connection..."
                            com.yogesh.jarvis.features.JarvisConnectorManager.testConnection(context, connUrlInput, connTokenInput) { _, msg -> connStatus = msg }
                        }, modifier = Modifier.weight(1f)) { Text("⚡ TEST") }
                        Button(onClick = {
                            connEnabled = !connEnabled
                            com.yogesh.jarvis.features.JarvisConnectorManager.saveConfig(context, connUrlInput, connTokenInput, connEnabled)
                            connStatus = if (connEnabled) "Connector ON & Saved!" else "Connector OFF."
                        }, modifier = Modifier.weight(1f)) { Text(if (connEnabled) "✅ ON" else "OFF") }
                    }
                    Button(onClick = {
                        connEnabled = connUrlInput.trim().startsWith("http")
                        com.yogesh.jarvis.features.JarvisConnectorManager.saveConfig(context, connUrlInput, connTokenInput, connEnabled)
                        showConnectorsDialog = false
                        reply(if (connEnabled) "Direct Connector save ho gaya!" else "Connector URL save kiya (valid https URL daalne par ON hoga).")
                    }, modifier = Modifier.fillMaxWidth()) { Text("SAVE CONNECTOR") }
                }
            },
            confirmButton = { TextButton(onClick = { showConnectorsDialog = false }) { Text("CLOSE") } }
        )
    }
    if (showProfileDialog) {
        AlertDialog(
            onDismissRequest = { showProfileDialog = false },
            title = { Text("👤 Profile & Custom Name", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text("Koi bhi dost yahan apna naam aur AI ka naam badal sakta hai:")
                    OutlinedTextField(value = customUserName, onValueChange = { customUserName = it }, label = { Text("Your Name (e.g. Yogesh / Rahul)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = customAiName, onValueChange = { customAiName = it }, label = { Text("AI Assistant Name (e.g. J.A.R.V.I.S)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = customFooter, onValueChange = { customFooter = it }, label = { Text("Bottom Credit (e.g. MADE BY YOGESH)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(onClick = {
                        com.yogesh.jarvis.features.JarvisProfileManager.saveProfile(context, customUserName, customAiName, customFooter)
                        customUserName = com.yogesh.jarvis.features.JarvisProfileManager.getUserName(context)
                        customAiName = com.yogesh.jarvis.features.JarvisProfileManager.getAiName(context)
                        customFooter = com.yogesh.jarvis.features.JarvisProfileManager.getFooterCredit(context)
                        showProfileDialog = false
                        reply("Profile save ho gayi! Hello " + customUserName + ", main tumhara " + customAiName + " hoon!")
                    }, modifier = Modifier.fillMaxWidth()) { Text("SAVE PROFILE") }
                }
            },
            confirmButton = { TextButton(onClick = { showProfileDialog = false }) { Text("CLOSE") } }
        )
    }
    if (showVoiceStudioDialog) {
        AlertDialog(
            onDismissRequest = { if (isRecordingVoice) { com.yogesh.jarvis.features.JarvisVoiceCloneManager.stopRecording(); isRecordingVoice = false }; showVoiceStudioDialog = false },
            title = { Text("🎤 Real Voice Clone & Studio", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(voiceStudioStatus)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = {
                            if (!isRecordingVoice) {
                                val perm = androidx.core.content.ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
                                if (!perm) { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO); voiceStudioStatus = "Pehle Mic permission allow karo." }
                                else if (com.yogesh.jarvis.features.JarvisVoiceCloneManager.startRecording(context)) { isRecordingVoice = true; voiceStudioStatus = "Recording... 15-20 sec saaf bolo, phir STOP dabao." }
                                else { voiceStudioStatus = "Recording start nahi hui." }
                            } else {
                                com.yogesh.jarvis.features.JarvisVoiceCloneManager.stopRecording()
                                isRecordingVoice = false
                                voiceStudioStatus = "Real voice sample save ho gaya! Ab Test ya Clone karo."
                            }
                        }, modifier = Modifier.weight(1f)) { Text(if (isRecordingVoice) "⏹ STOP" else "🔴 RECORD") }
                        Button(onClick = { voiceFilePicker.launch("audio/*") }, modifier = Modifier.weight(1f)) { Text("📁 UPLOAD") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = {
                            if (!com.yogesh.jarvis.features.JarvisVoiceCloneManager.playSample(context)) voiceStudioStatus = "Pehle voice record ya upload karo."
                        }, modifier = Modifier.weight(1f)) { Text("▶ TEST SAMPLE") }
                        Button(onClick = {
                            realGreetingOn = !realGreetingOn
                            com.yogesh.jarvis.features.JarvisVoiceCloneManager.setCustomGreetingEnabled(context, realGreetingOn)
                        }, modifier = Modifier.weight(1f)) { Text(if (realGreetingOn) "👋 Intro: ON" else "👋 Intro: OFF") }
                    }
                    Text("Offline Voice Speed (" + String.format("%.2f", voiceSpeedVal) + "x) & Pitch (" + String.format("%.2f", voicePitchVal) + ")", fontWeight = FontWeight.Bold)
                    Slider(value = voiceSpeedVal, onValueChange = { voiceSpeedVal = it }, valueRange = 0.7f..1.5f)
                    Slider(value = voicePitchVal, onValueChange = { voicePitchVal = it }, valueRange = 0.65f..1.45f)
                    Button(onClick = {
                        com.yogesh.jarvis.features.JarvisProfileManager.saveVoiceTuning(context, voiceSpeedVal, voicePitchVal)
                        voiceStudioStatus = "Speed & Pitch save ho gaye!"
                        voiceManager?.speak("Hello " + customUserName + ", meri nayi aawaz kaisi lag rahi hai?")
                    }, modifier = Modifier.fillMaxWidth()) { Text("SAVE OFFLINE TUNING") }
                    Text("Full AI Real Voice Clone (ElevenLabs API):", fontWeight = FontWeight.Bold)
                    OutlinedTextField(value = elevenKeyInput, onValueChange = { elevenKeyInput = it }, label = { Text("ElevenLabs API Key (elevenlabs.io)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = elevenVoiceIdInput, onValueChange = { elevenVoiceIdInput = it }, label = { Text("Cloned Voice ID (Auto-fills on Clone)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(onClick = {
                        voiceStudioStatus = "Real voice clone ho rahi hai (10 sec)..."
                        com.yogesh.jarvis.features.JarvisVoiceCloneManager.cloneVoiceWithElevenLabs(context, elevenKeyInput, customUserName + "Voice") { ok, msg ->
                            voiceStudioStatus = msg
                            if (ok) {
                                elevenVoiceIdInput = com.yogesh.jarvis.features.JarvisVoiceCloneManager.getElevenVoiceId(context)
                                clonedVoiceOn = true
                            }
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("✨ CLONE MY REAL VOICE") }
                    Button(onClick = {
                        clonedVoiceOn = !clonedVoiceOn
                        com.yogesh.jarvis.features.JarvisVoiceCloneManager.saveElevenConfig(context, elevenKeyInput, elevenVoiceIdInput, clonedVoiceOn)
                        voiceStudioStatus = if (clonedVoiceOn) "Real Cloned Voice ON!" else "Standard Fast Voice ON!"
                    }, modifier = Modifier.fillMaxWidth()) { Text(if (clonedVoiceOn) "✅ Use Cloned Voice: ON" else "Use Cloned Voice: OFF") }
                }
            },
            confirmButton = { TextButton(onClick = { if (isRecordingVoice) { com.yogesh.jarvis.features.JarvisVoiceCloneManager.stopRecording(); isRecordingVoice = false }; showVoiceStudioDialog = false }) { Text("DONE") } }
        )
    }
    if (showRoutinesDialog) {
        AlertDialog(
            onDismissRequest = { showRoutinesDialog = false },
            title = { Text("⚡ Voice Routines", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                    routinesList.forEach { r ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            Button(onClick = {
                                val out = com.yogesh.jarvis.features.JarvisRoutineManager.executeRoutine(context, r)
                                remindersList = com.yogesh.jarvis.features.JarvisReminderManager.getActiveReminders(context)
                                showRoutinesDialog = false
                                reply(out)
                            }, modifier = Modifier.weight(1f)) { Text("▶ " + r.name) }
                            if (!r.isDefault) {
                                TextButton(onClick = {
                                    com.yogesh.jarvis.features.JarvisRoutineManager.deleteRoutine(context, r.id)
                                    routinesList = com.yogesh.jarvis.features.JarvisRoutineManager.getRoutines(context)
                                }) { Text("✕") }
                            }
                        }
                    }
                    Text("Add Custom Routine:", fontWeight = FontWeight.Bold)
                    OutlinedTextField(value = newRoutineName, onValueChange = { newRoutineName = it }, label = { Text("Voice Name (e.g. Exam Mode)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = newRoutineActions, onValueChange = { newRoutineActions = it }, label = { Text("Actions: MUTE, MAX_VOL, TORCH_ON, OPEN_YOUTUBE, TIMER_30, SAY:Hi") }, modifier = Modifier.fillMaxWidth())
                    Button(onClick = {
                        if (newRoutineName.isNotBlank()) {
                            com.yogesh.jarvis.features.JarvisRoutineManager.addRoutine(context, newRoutineName, newRoutineActions)
                            routinesList = com.yogesh.jarvis.features.JarvisRoutineManager.getRoutines(context)
                            newRoutineName = ""
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("+ SAVE ROUTINE") }
                }
            },
            confirmButton = { TextButton(onClick = { showRoutinesDialog = false }) { Text("DONE") } }
        )
    }
    if (showRemindersDialog) {
        AlertDialog(
            onDismissRequest = { showRemindersDialog = false },
            title = { Text("⏰ Talking Reminders", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                    if (remindersList.isEmpty()) {
                        Text("Koi active reminder nahi hai. Bolo: '10 minute baad yaad dilana paani peena hai'")
                    } else {
                        remindersList.forEach { rem ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(rem.message, fontWeight = FontWeight.Bold)
                                    Text(com.yogesh.jarvis.features.JarvisReminderManager.formatTime(rem.triggerAtMillis))
                                }
                                TextButton(onClick = {
                                    com.yogesh.jarvis.features.JarvisReminderManager.deleteReminder(context, rem.id)
                                    remindersList = com.yogesh.jarvis.features.JarvisReminderManager.getActiveReminders(context)
                                }) { Text("✕") }
                            }
                        }
                    }
                    Button(onClick = {
                        com.yogesh.jarvis.features.JarvisReminderManager.addReminder(context, "Phase 14 Talking Reminder 100% chal raha hai!", System.currentTimeMillis() + 60_000L)
                        remindersList = com.yogesh.jarvis.features.JarvisReminderManager.getActiveReminders(context)
                        reply("1 minute ka test talking reminder set kar diya hai!")
                    }, modifier = Modifier.fillMaxWidth()) { Text("⏱ TEST TALKING REMINDER (1 MIN)") }
                    Text("Quick Add Reminder:", fontWeight = FontWeight.Bold)
                    OutlinedTextField(value = newReminderText, onValueChange = { newReminderText = it }, label = { Text("Kya yaad dilana hai?") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = newReminderMins, onValueChange = { newReminderMins = it }, label = { Text("Kitne minute baad?") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(onClick = {
                        val m = newReminderMins.trim().toLongOrNull() ?: 10L
                        if (newReminderText.isNotBlank()) {
                            com.yogesh.jarvis.features.JarvisReminderManager.addReminder(context, newReminderText, System.currentTimeMillis() + m * 60_000L)
                            remindersList = com.yogesh.jarvis.features.JarvisReminderManager.getActiveReminders(context)
                            newReminderText = ""
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("+ SET TALKING REMINDER") }
                }
            },
            confirmButton = { TextButton(onClick = { showRemindersDialog = false }) { Text("DONE") } }
        )
    }
    if (showStudioDialog) {
        AlertDialog(
            onDismissRequest = { showStudioDialog = false },
            containerColor = activeTheme.bgMidColor,
            titleContentColor = pColor,
            textContentColor = Color.White,
            title = { Text("Voice & Automation Studio", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Vision Agent (Phase 12)", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text("Screen dekh kar unlabeled icons tap karega", fontSize = 10.sp, color = aColor)
                        }
                        Switch(checked = visionAgentOn, onCheckedChange = {
                            visionAgentOn = it
                            prefs.edit().putBoolean("vision_agent_enabled", it).apply()
                        })
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("WhatsApp Auto-Send", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text("No confirm popup + auto tap Send", fontSize = 10.sp, color = aColor)
                        }
                        Switch(checked = autoSendWa, onCheckedChange = {
                            autoSendWa = it
                            prefs.edit().putBoolean("auto_send_wa", it).apply()
                        })
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Sci-Fi Sound FX", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text("Wake chirp & action chimes", fontSize = 10.sp, color = aColor)
                        }
                        Switch(checked = soundFxOn, onCheckedChange = {
                            soundFxOn = it
                            JarvisSoundFx.setEnabled(context, it)
                            if (it) JarvisSoundFx.playConfirmBeep(context)
                        })
                    }

                    Text("Voice Speed: ${String.format(Locale.US, "%.2fx", voiceRate)}", fontSize = 12.sp, color = aColor)
                    Slider(value = voiceRate, onValueChange = { voiceRate = it; prefs.edit().putFloat("voice_rate", it).apply() }, valueRange = 0.7f..1.4f)

                    Text("Voice Pitch: ${String.format(Locale.US, "%.2f", voicePitch)}", fontSize = 12.sp, color = aColor)
                    Slider(value = voicePitch, onValueChange = { voicePitch = it; prefs.edit().putFloat("voice_pitch", it).apply() }, valueRange = 0.7f..1.35f)

                    Button(
                        onClick = { voiceManager?.speak("Namaste Yogesh! Ye meri nayi voice setting hai.") },
                        colors = ButtonDefaults.buttonColors(containerColor = pColor, contentColor = Color.Black),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Test Voice", fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                }
            },
            confirmButton = { TextButton(onClick = { showStudioDialog = false }) { Text("Done", color = pColor) } }
        )
    }

    if (showVisionDialog) {
        AlertDialog(
            onDismissRequest = { showVisionDialog = false },
            containerColor = activeTheme.bgMidColor,
            titleContentColor = pColor,
            textContentColor = Color.White,
            title = { Text("JARVIS Vision Eye", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Koi bhi notebook question, diagram ya photo dikhao (optional sawal likho):", fontSize = 12.sp, color = aColor)
                    Box(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(activeTheme.bgTopColor)
                            .border(1.dp, pColor.copy(alpha = 0.6f), RoundedCornerShape(10.dp)).padding(10.dp)
                    ) {
                        if (visionPrompt.isEmpty()) Text("e.g. Is question ko solve karo...", color = Color.Gray, fontSize = 12.sp)
                        BasicTextField(value = visionPrompt, onValueChange = { visionPrompt = it }, textStyle = TextStyle(color = Color.White, fontSize = 13.sp), cursorBrush = SolidColor(pColor), modifier = Modifier.fillMaxWidth())
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                showVisionDialog = false
                                val hasCam = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                                if (hasCam) visionCameraLauncher.launch(null) else cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = pColor, contentColor = Color.Black),
                            modifier = Modifier.weight(1f)
                        ) { Text("Camera", fontSize = 12.sp, fontWeight = FontWeight.Bold) }

                        Button(
                            onClick = { showVisionDialog = false; visionGalleryLauncher.launch("image/*") },
                            colors = ButtonDefaults.buttonColors(containerColor = aColor, contentColor = Color.Black),
                            modifier = Modifier.weight(1f)
                        ) { Text("Gallery", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { showVisionDialog = false }) { Text("Close", color = Color(0xFFFF6B6B)) } }
        )
    }

    if (showThemeDialog) {
        AlertDialog(
            onDismissRequest = { showThemeDialog = false },
            containerColor = activeTheme.bgMidColor,
            titleContentColor = pColor,
            textContentColor = Color.White,
            title = { Text("Anime Theme & Home Icon", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text("Home Screen App Icon (3 sec mein badlega):", fontSize = 11.sp, color = aColor, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        JarvisThemeManager.homeIcons.forEach { iconOpt ->
                            val isSel = iconOpt.aliasName == activeIconAlias
                            val col = Color(android.graphics.Color.parseColor(iconOpt.accentHex))
                            Box(
                                modifier = Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                                    .background(if (isSel) col.copy(alpha = 0.28f) else activeTheme.bgTopColor)
                                    .border(1.dp, col, RoundedCornerShape(10.dp))
                                    .clickable {
                                        activeIconAlias = iconOpt.aliasName
                                        JarvisThemeManager.setHomeScreenIcon(context, iconOpt.aliasName)
                                        Toast.makeText(context, "Home Icon changed to ${iconOpt.label}!", Toast.LENGTH_SHORT).show()
                                    }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) { Text(iconOpt.label, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold) }
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    Text("HUD Anime Aura:", fontSize = 11.sp, color = aColor, fontWeight = FontWeight.Bold)
                    JarvisThemeManager.themes.forEach { t ->
                        val selected = t.id == activeTheme.id
                        Row(
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .background(if (selected) t.primaryColor.copy(alpha = 0.25f) else activeTheme.bgTopColor)
                                .border(1.dp, t.primaryColor, RoundedCornerShape(12.dp))
                                .clickable {
                                    JarvisThemeManager.saveThemeId(context, t.id)
                                    activeTheme = t
                                    notifyBubbleThemeRefresh()
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text("${t.bubbleSymbol}  ${t.name}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                Text(t.subtitle, color = t.accentColor, fontSize = 10.sp)
                            }
                            if (selected) Text("ACTIVE", color = t.primaryColor, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Button(
                        onClick = { showThemeDialog = false; avatarGalleryLauncher.launch("image/*") },
                        colors = ButtonDefaults.buttonColors(containerColor = pColor, contentColor = Color.Black),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Gallery se Anime Photo Lagao", fontWeight = FontWeight.Bold, fontSize = 12.sp) }

                    if (customAvatar != null) {
                        TextButton(
                            onClick = { JarvisThemeManager.clearCustomAvatar(context); customAvatar = null; notifyBubbleThemeRefresh() },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Custom Photo Hatao", color = Color(0xFFFF6B6B), fontSize = 12.sp) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showThemeDialog = false }) { Text("Done", color = pColor) } }
        )
    }

    if (showApiDialog) {
        var tempKey by remember { mutableStateOf(apiKey) }
        var tempModel by remember { mutableStateOf(preferredModel) }
        AlertDialog(
            onDismissRequest = { showApiDialog = false },
            containerColor = activeTheme.bgMidColor,
            titleContentColor = pColor,
            textContentColor = Color.White,
            title = { Text("Gemini AI Brain Setup", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Apni Google AI Studio API Key yahan paste karo:", fontSize = 12.sp, color = aColor)
                    Box(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(activeTheme.bgTopColor)
                            .border(1.dp, pColor.copy(alpha = 0.6f), RoundedCornerShape(10.dp)).padding(10.dp)
                    ) {
                        BasicTextField(value = tempKey, onValueChange = { tempKey = it }, textStyle = TextStyle(color = Color.White, fontSize = 13.sp), cursorBrush = SolidColor(pColor), modifier = Modifier.fillMaxWidth())
                    }
                    Text("Model Name (default: gemini-2.5-flash):", fontSize = 11.sp, color = aColor)
                    Box(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(activeTheme.bgTopColor)
                            .border(1.dp, pColor.copy(alpha = 0.4f), RoundedCornerShape(10.dp)).padding(10.dp)
                    ) {
                        BasicTextField(value = tempModel, onValueChange = { tempModel = it }, textStyle = TextStyle(color = aColor, fontSize = 13.sp), cursorBrush = SolidColor(pColor), modifier = Modifier.fillMaxWidth())
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        apiKey = tempKey.trim()
                        preferredModel = tempModel.trim().ifBlank { "gemini-3.5-flash-lite" }
                        prefs.edit().putString("gemini_api_key", apiKey).putString("gemini_model", preferredModel).apply()
                        showApiDialog = false
                        reply("Gemini AI Brain activate ho gaya hai Yogesh!")
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = pColor, contentColor = Color.Black)
                ) { Text("Save Key") }
            },
            dismissButton = { TextButton(onClick = { showApiDialog = false }) { Text("Cancel", color = Color(0xFFFF6B6B)) } }
        )
    }

    pendingWhatsApp?.let { action ->
        AlertDialog(
            onDismissRequest = { pendingWhatsApp = null },
            containerColor = activeTheme.bgMidColor,
            titleContentColor = pColor,
            textContentColor = Color.White,
            title = { Text("Confirm WhatsApp Message", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text("Contact: ${action.contactName}", color = aColor)
                    Text("Number: +${action.phoneNumber}", fontSize = 12.sp, color = pColor)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Message: \"${action.message}\"")
                }
            },
            confirmButton = {
                Button(
                    onClick = { pendingWhatsApp = null; sendWhatsAppDirectly(action) },
                    colors = ButtonDefaults.buttonColors(containerColor = pColor, contentColor = Color.Black)
                ) { Text("Confirm & Open") }
            },
            dismissButton = {
                TextButton(onClick = { pendingWhatsApp = null; reply("Cancel kar diya.") }) { Text("Cancel", color = Color(0xFFFF6B6B)) }
            }
        )
    }

    Box(
        modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(activeTheme.bgTopColor, activeTheme.bgMidColor, activeTheme.bgTopColor)))
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(10.dp)) {
            val c = pColor.copy(alpha = 0.45f)
            val len = 36f; val stroke = 3f
            drawLine(c, Offset(0f, 0f), Offset(len, 0f), stroke); drawLine(c, Offset(0f, 0f), Offset(0f, len), stroke)
            drawLine(c, Offset(size.width, 0f), Offset(size.width - len, 0f), stroke); drawLine(c, Offset(size.width, 0f), Offset(size.width, len), stroke)
            drawLine(c, Offset(0f, size.height), Offset(len, size.height), stroke); drawLine(c, Offset(0f, size.height), Offset(0f, size.height - len), stroke)
            drawLine(c, Offset(size.width, size.height), Offset(size.width - len, size.height), stroke); drawLine(c, Offset(size.width, size.height), Offset(size.width, size.height - len), stroke)
        }

        Column(
            modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("BAT $batteryPct%", color = aColor, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text(customAiName, color = pColor, fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = 5.sp)
                Text(timeNow, color = aColor, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }

            Text(
                text = when {
                    jarvisState == "LISTENING" -> "● LISTENING (MIC ACTIVE)"
                    jarvisState == "THINKING" -> "● GEMINI BRAIN THINKING..."
                    jarvisState == "SPEAKING" -> "● SPEAKING..."
                    wakeStatus.isNotBlank() -> "● $wakeStatus"
                    wakeModeOn -> "● OFFLINE 'HEY JARVIS' ACTIVE"
                    else -> "● ${activeTheme.subtitle}"
                },
                color = when {
                    jarvisState == "LISTENING" -> aColor
                    jarvisState == "THINKING" || wakeStatus.contains("%") -> Color(0xFFFFB703)
                    else -> pColor.copy(alpha = 0.85f)
                },
                fontSize = 10.sp,
                letterSpacing = 1.5.sp
            )

            Spacer(modifier = Modifier.height(4.dp))
            Box(modifier = Modifier.clickable { showThemeDialog = true }) {
                ArcReactorVisualizer(state = jarvisState, rmsLevel = rmsLevel, primaryColor = pColor, accentColor = aColor, avatarBitmap = customAvatar)
            }

            Row(modifier = Modifier.height(16.dp), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf(0.35f, 0.7f, 1.0f, 0.85f, 1.0f, 0.7f, 0.35f).forEach { w ->
                    Box(
                        modifier = Modifier.width(4.dp).height((4f + (rmsLevel * 14f * w)).dp)
                            .clip(RoundedCornerShape(4.dp)).background(if (jarvisState == "LISTENING") aColor else pColor.copy(alpha = 0.45f))
                    )
                }
            }

            if (liveTranscript.isNotBlank()) Text(text = liveTranscript, color = aColor, fontSize = 12.sp)

            Spacer(modifier = Modifier.height(6.dp))

            Row(horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
                HudChip("⚙ SETTINGS", true, pColor, aColor) { showSettingsDialog = true }
            }

            Spacer(modifier = Modifier.height(8.dp))

            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(activeTheme.bgTopColor.copy(alpha = 0.72f))
                    .border(1.dp, pColor.copy(alpha = 0.35f), RoundedCornerShape(16.dp)).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(messages) { msg ->
                    val isUser = msg.sender == "YOGESH"
                    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = if (isUser) Alignment.End else Alignment.Start) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(msg.sender, color = if (isUser) aColor else pColor, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                            if (!isUser) {
                                Text(
                                    "COPY", color = aColor.copy(alpha = 0.75f), fontSize = 9.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.clickable {
                                        clipboard.setText(AnnotatedString(msg.text))
                                        Toast.makeText(context, "Copied!", Toast.LENGTH_SHORT).show()
                                    }
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Box(
                            modifier = Modifier.clip(RoundedCornerShape(12.dp))
                                .background(if (isUser) aColor.copy(alpha = 0.22f) else activeTheme.bgMidColor.copy(alpha = 0.92f))
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) { Text(text = msg.text, color = Color.White, fontSize = 14.sp) }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier.weight(1f).clip(RoundedCornerShape(24.dp)).background(activeTheme.bgTopColor)
                        .border(1.dp, pColor.copy(alpha = 0.5f), RoundedCornerShape(24.dp)).padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    if (typedInput.isEmpty()) Text("Command ya sawal likho...", color = aColor.copy(alpha = 0.55f), fontSize = 13.sp)
                    BasicTextField(
                        value = typedInput, onValueChange = { typedInput = it },
                        textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                        cursorBrush = SolidColor(pColor), singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                }

                if (typedInput.isNotBlank()) {
                    FloatingActionButton(
                        onClick = {
                            val cmd = typedInput.trim(); typedInput = ""
                            messages = messages + ChatMessage("YOGESH", cmd)
                            processCommand(cmd)
                        },
                        shape = CircleShape, containerColor = aColor, contentColor = Color.Black, modifier = Modifier.size(52.dp)
                    ) { Icon(Icons.Rounded.Send, contentDescription = "Send", modifier = Modifier.size(22.dp)) }
                } else {
                    FloatingActionButton(
                        onClick = {
                            if (jarvisState == "LISTENING") voiceManager?.stopListening()
                            else {
                                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                if (granted) voiceManager?.startListening() else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        shape = CircleShape,
                        containerColor = if (jarvisState == "LISTENING") aColor else pColor,
                        contentColor = Color.Black,
                        modifier = Modifier.size(54.dp)
                    ) {
                        Icon(if (jarvisState == "LISTENING") Icons.Rounded.Stop else Icons.Rounded.Mic, contentDescription = "Mic", modifier = Modifier.size(26.dp))
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(customFooter, color = pColor.copy(alpha = 0.7f), fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 3.sp)
        }
    }
}

@Composable
fun HudChip(label: String, active: Boolean, primaryColor: Color, accentColor: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(if (active) accentColor.copy(alpha = 0.2f) else Color(0xFF0A1224))
            .border(1.dp, if (active) accentColor else primaryColor.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(text = label, color = if (active) accentColor else primaryColor, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
    }
}
