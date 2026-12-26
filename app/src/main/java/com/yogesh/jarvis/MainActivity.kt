package com.yogesh.jarvis

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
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
import com.yogesh.jarvis.service.JarvisHandsService
import com.yogesh.jarvis.service.JarvisOverlayService
import com.yogesh.jarvis.ui.ArcReactorVisualizer
import com.yogesh.jarvis.voice.JarvisVoiceManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ChatMessage(val sender: String, val text: String)

class MainActivity : ComponentActivity() {
    private val bgWhatsAppTrigger = mutableStateOf<Pair<String, String>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        checkIncomingIntent(intent)
        setContent {
            JarvisMainScreen(
                incomingWhatsApp = bgWhatsAppTrigger.value,
                onConsumedWhatsApp = { bgWhatsAppTrigger.value = null }
            )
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
    }
}

@Composable
fun JarvisMainScreen(
    incomingWhatsApp: Pair<String, String>?,
    onConsumedWhatsApp: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val prefs = remember { context.getSharedPreferences("jarvis_ultra_prefs", Context.MODE_PRIVATE) }
    val phoneController = remember { PhoneController(context) }
    val whatsAppController = remember { WhatsAppController(context) }
    val geminiBrain = remember { GeminiBrain() }
    val uiHandler = remember { Handler(Looper.getMainLooper()) }

    var apiKey by remember { mutableStateOf(prefs.getString("gemini_api_key", "") ?: "") }
    var preferredModel by remember { mutableStateOf(prefs.getString("gemini_model", "gemini-2.5-flash") ?: "gemini-2.5-flash") }
    var showApiDialog by remember { mutableStateOf(false) }

    var jarvisState by remember { mutableStateOf("IDLE") }
    var rmsLevel by remember { mutableFloatStateOf(0f) }
    var liveTranscript by remember { mutableStateOf("") }
    var typedInput by remember { mutableStateOf("") }
    var pendingWhatsApp by remember { mutableStateOf<PendingWhatsAppAction?>(null) }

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
                    "Namaste Yogesh! Mark V Offline Wake AI ready hai. 'HEY JARVIS' dabao (1 baar 36MB offline engine download hoga), phir bina tap kiye 'Hey Jarvis' aur 'Auto reel chalu karo' sab turant chalega!"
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
        voiceManager?.speak(text)
    }

    var pendingMediaMime by remember { mutableStateOf("image/*") }
    val mediaPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) reply(whatsAppController.shareMediaToWhatsApp(uri, pendingMediaMime))
        else reply("Koi file select nahi ki gayi.")
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) reply("Contacts permission mil gayi! Ab dobara WhatsApp command bolo.")
        else reply("Contacts permission ke bina main contact nahi dhundh sakta.")
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) reply("Mic permission mil gayi! Ab dobara tap karo.")
        else liveTranscript = "Microphone permission zaroori hai."
    }

    fun ensureOverlayAndMic(): Boolean {
        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return false
        }
        if (!Settings.canDrawOverlays(context)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            )
            context.startActivity(intent)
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(svc)
            else context.startService(svc)
            reply("Background Bubble ON! Ab 1-tap ya 2x Volume Down se command do.")
        }
    }

    fun toggleHandsFreeWake() {
        if (!ensureOverlayAndMic()) return
        val nextEnable = !JarvisOverlayService.isWakeMode
        val svc = Intent(context, JarvisOverlayService::class.java).apply {
            action = JarvisOverlayService.ACTION_SET_WAKE
            putExtra("ENABLE", nextEnable)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(svc)
        else context.startService(svc)
        if (nextEnable) {
            messages = messages + ChatMessage(
                "JARVIS",
                "Offline 'Hey Jarvis' AI start ho raha hai! Upar status mein ACTIVE likha aate hi app minimize karke 'Hey Jarvis' bolo."
            )
        } else {
            reply("Offline 'Hey Jarvis' Mode band kar diya.")
        }
    }

    fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        reply("Accessibility settings mein 'JARVIS Autonomous Hands' ko ON kar do.")
    }

    fun prepareWhatsAppMessage(contactName: String, msgText: String) {
        val hasContacts = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        if (!hasContacts) {
            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
            return
        }
        if (contactName.isBlank()) {
            reply("Kisko WhatsApp bhejna hai? Naam aur message bolo.")
            return
        }
        val matches = whatsAppController.findContacts(contactName)
        val finalMsg = msgText.ifBlank { "Namaste!" }
        when {
            matches.isEmpty() -> reply("Contacts mein '$contactName' naam ka number nahi mila.")
            matches.size == 1 -> {
                val m = matches.first()
                pendingWhatsApp = PendingWhatsAppAction(m.name, m.phone, finalMsg)
                reply("Kya main ${m.name} ko ye WhatsApp bheju: '$finalMsg'? Confirm dabao.")
            }
            else -> {
                val names = matches.take(3).joinToString(", ") { it.name }
                reply("Ek se zyada contacts mile: $names. Sahi poora naam bolo.")
            }
        }
    }

    LaunchedEffect(incomingWhatsApp) {
        if (incomingWhatsApp != null) {
            prepareWhatsAppMessage(incomingWhatsApp.first, incomingWhatsApp.second)
            onConsumedWhatsApp()
        }
    }

    fun executeBrainAction(res: BrainResponse) {
        val hands = JarvisHandsService.instance
        when (res.action) {
            "SEARCH_CHROME" -> reply(phoneController.searchInChrome(res.target))
            "FLASHLIGHT_ON" -> reply(phoneController.setFlashlight(true))
            "FLASHLIGHT_OFF" -> reply(phoneController.setFlashlight(false))
            "BATTERY" -> reply(phoneController.getBatteryInfo())
            "VOLUME_UP" -> reply(phoneController.adjustVolume("UP"))
            "VOLUME_DOWN" -> reply(phoneController.adjustVolume("DOWN"))
            "VOLUME_MUTE" -> reply(phoneController.adjustVolume("MUTE"))
            "CAMERA" -> reply(phoneController.openCamera())
            "ALARM" -> reply(phoneController.openAlarmApp())
            "SETTINGS_WIFI" -> reply(phoneController.openSettings("WIFI"))
            "SETTINGS_BLUETOOTH" -> reply(phoneController.openSettings("BLUETOOTH"))
            "SETTINGS_GENERAL" -> reply(phoneController.openSettings("GENERAL"))
            "TIMER" -> reply(phoneController.setTimer(res.target.toIntOrNull() ?: 5))
            "OPEN_APP" -> reply(phoneController.openAppByName(res.target))
            "WHATSAPP_TEXT" -> prepareWhatsAppMessage(res.target, res.message)
            "WHATSAPP_MEDIA" -> {
                val isVideo = res.target.lowercase().contains("video")
                pendingMediaMime = if (isVideo) "video/*" else "image/*"
                reply(if (isVideo) "Video select karo, main WhatsApp par attach kar dunga." else "Photo select karo, main WhatsApp par attach kar dunga.")
                mediaPicker.launch(pendingMediaMime)
            }
            "SCROLL_NEXT" -> {
                if (hands == null) { openAccessibilitySettings(); return }
                reply(res.reply.ifBlank { "Agla reel chala raha hoon." })
                activity?.moveTaskToBack(true)
                uiHandler.postDelayed({ hands.scrollNextReel() }, 600)
            }
            "SCROLL_PREV" -> {
                if (hands == null) { openAccessibilitySettings(); return }
                reply(res.reply.ifBlank { "Pichhla reel dikha raha hoon." })
                activity?.moveTaskToBack(true)
                uiHandler.postDelayed({ hands.scrollPrevReel() }, 600)
            }
            "AUTO_SCROLL_START" -> {
                if (hands == null) { openAccessibilitySettings(); return }
                val secs = res.target.toIntOrNull() ?: 10
                if (res.message.isNotBlank()) {
                    reply(res.reply.ifBlank { "${res.message} kholkar har $secs second mein auto-reel chala raha hoon." })
                    phoneController.openAppByName(res.message)
                    hands.startAutoScroll(secs, 3500L)
                } else {
                    reply(res.reply.ifBlank { "Auto-reel chalu! Har $secs second mein swipe hoga." })
                    hands.startAutoScroll(secs, 2200L)
                    activity?.moveTaskToBack(true)
                }
            }
            "AUTO_SCROLL_STOP" -> {
                hands?.stopAutoScroll()
                reply(res.reply.ifBlank { "Auto-reel scroll band kar diya hai." })
            }
            "TAP_TEXT" -> {
                if (hands == null) { openAccessibilitySettings(); return }
                val target = res.target.trim()
                activity?.moveTaskToBack(true)
                uiHandler.postDelayed({
                    val ok = hands.tapByText(target)
                    if (!ok) voiceManager?.speak("Screen par '$target' button nahi mila.")
                }, 600)
            }
            "NAV_BACK" -> {
                if (hands == null) { openAccessibilitySettings(); return }
                activity?.moveTaskToBack(true)
                uiHandler.postDelayed({ hands.pressBack() }, 350)
            }
            "NAV_HOME" -> {
                if (hands == null) { openAccessibilitySettings(); return }
                hands.pressHome()
            }
            "NAV_NOTIFICATIONS" -> {
                if (hands == null) { openAccessibilitySettings(); return }
                hands.openNotifications()
            }
            "LOCK_SCREEN" -> {
                if (hands == null) { openAccessibilitySettings(); return }
                hands.lockScreen()
            }
            else -> reply(res.reply.ifBlank { "Samajh gaya Yogesh!" })
        }
    }

    fun processCommand(spokenText: String) {
        val clean = spokenText.trim()
        if (clean.isBlank()) return

        // Fast-path runs FIRST before GeminiBrain so auto-reel/scroll/chrome work 100% instantly!
        val fast = CommandRouter.tryFastPath(clean)
        if (fast != null) {
            executeBrainAction(fast)
            return
        }

        if (apiKey.isBlank()) {
            val q = clean.lowercase()
            if (q.contains("open ") || q.contains("ओपन") || q.contains("kholo") || q.contains("खोलो")) {
                val app = q.replace("jarvis", "").replace("जार्विस", "")
                    .replace("open", "").replace("ओपन", "")
                    .replace("kholo", "").replace("खोलो", "").replace("app", "").trim()
                executeBrainAction(BrainResponse("OPEN_APP", target = app))
            } else {
                reply("Full AI Brain ke liye upar 'API KEY' par tap karke apni key paste karo!")
            }
            return
        }

        jarvisState = "THINKING"
        val historyPairs = messages.map { it.sender to it.text }
        geminiBrain.think(apiKey, preferredModel, clean, historyPairs) { response ->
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

    if (showApiDialog) {
        var tempKey by remember { mutableStateOf(apiKey) }
        var tempModel by remember { mutableStateOf(preferredModel) }
        AlertDialog(
            onDismissRequest = { showApiDialog = false },
            containerColor = Color(0xFF0A192F),
            titleContentColor = Color(0xFF00E5FF),
            textContentColor = Color.White,
            title = { Text("Gemini AI Brain Setup", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Apni Google AI Studio API Key yahan paste karo:", fontSize = 12.sp, color = Color(0xFF7AD7F0))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF030D1A))
                            .border(1.dp, Color(0xFF00E5FF).copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                            .padding(10.dp)
                    ) {
                        BasicTextField(
                            value = tempKey,
                            onValueChange = { tempKey = it },
                            textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
                            cursorBrush = SolidColor(Color(0xFF00E5FF)),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Text("Model Name (default: gemini-2.5-flash):", fontSize = 11.sp, color = Color(0xFF7AD7F0))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF030D1A))
                            .border(1.dp, Color(0xFF00E5FF).copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                            .padding(10.dp)
                    ) {
                        BasicTextField(
                            value = tempModel,
                            onValueChange = { tempModel = it },
                            textStyle = TextStyle(color = Color(0xFF00FFB2), fontSize = 13.sp),
                            cursorBrush = SolidColor(Color(0xFF00E5FF)),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        apiKey = tempKey.trim()
                        preferredModel = tempModel.trim().ifBlank { "gemini-2.5-flash" }
                        prefs.edit()
                            .putString("gemini_api_key", apiKey)
                            .putString("gemini_model", preferredModel)
                            .apply()
                        showApiDialog = false
                        reply("Gemini AI Brain activate ho gaya hai Yogesh!")
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E5FF), contentColor = Color(0xFF030712))
                ) { Text("Save Key") }
            },
            dismissButton = {
                TextButton(onClick = { showApiDialog = false }) { Text("Cancel", color = Color(0xFFFF6B6B)) }
            }
        )
    }

    pendingWhatsApp?.let { action ->
        AlertDialog(
            onDismissRequest = { pendingWhatsApp = null },
            containerColor = Color(0xFF0A192F),
            titleContentColor = Color(0xFF00E5FF),
            textContentColor = Color.White,
            title = { Text("Confirm WhatsApp Message", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text("Contact: ${action.contactName}", color = Color(0xFF00FFB2))
                    Text("Number: +${action.phoneNumber}", fontSize = 12.sp, color = Color(0xFF7AD7F0))
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Message: \"${action.message}\"")
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingWhatsApp = null
                        reply(whatsAppController.openWhatsAppChat(action))
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E5FF), contentColor = Color(0xFF030712))
                ) { Text("Confirm & Open") }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingWhatsApp = null
                    reply("WhatsApp message cancel kar diya hai.")
                }) { Text("Cancel", color = Color(0xFFFF6B6B)) }
            }
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF020611), Color(0xFF061529), Color(0xFF020611))))
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(10.dp)) {
            val c = Color(0xFF00E5FF).copy(alpha = 0.42f)
            val len = 36f
            val stroke = 3f
            drawLine(c, Offset(0f, 0f), Offset(len, 0f), stroke)
            drawLine(c, Offset(0f, 0f), Offset(0f, len), stroke)
            drawLine(c, Offset(size.width, 0f), Offset(size.width - len, 0f), stroke)
            drawLine(c, Offset(size.width, 0f), Offset(size.width, len), stroke)
            drawLine(c, Offset(0f, size.height), Offset(len, size.height), stroke)
            drawLine(c, Offset(0f, size.height), Offset(0f, size.height - len), stroke)
            drawLine(c, Offset(size.width, size.height), Offset(size.width - len, size.height), stroke)
            drawLine(c, Offset(size.width, size.height), Offset(size.width, size.height - len), stroke)
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("BAT $batteryPct%", color = Color(0xFF00FFB2), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text("J.A.R.V.I.S", color = Color(0xFF00E5FF), fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = 5.sp)
                Text(timeNow, color = Color(0xFF7AD7F0), fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }

            Text(
                text = when {
                    jarvisState == "LISTENING" -> "● LISTENING (MIC ACTIVE)"
                    jarvisState == "THINKING" -> "● GEMINI BRAIN THINKING..."
                    jarvisState == "SPEAKING" -> "● SPEAKING..."
                    wakeStatus.isNotBlank() -> "● $wakeStatus"
                    wakeModeOn -> "● OFFLINE 'HEY JARVIS' ACTIVE"
                    apiKey.isNotBlank() -> "● ULTRA MARK V • AI ONLINE"
                    else -> "● MARK V • ADD API KEY"
                },
                color = when {
                    jarvisState == "LISTENING" -> Color(0xFF00FFB2)
                    jarvisState == "THINKING" || wakeStatus.contains("%") -> Color(0xFFFFB703)
                    wakeModeOn -> Color(0xFFA855F7)
                    else -> Color(0xFF7AD7F0)
                },
                fontSize = 10.sp,
                letterSpacing = 1.5.sp
            )

            Spacer(modifier = Modifier.height(4.dp))
            ArcReactorVisualizer(state = jarvisState, rmsLevel = rmsLevel)

            Row(
                modifier = Modifier.height(18.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                listOf(0.35f, 0.7f, 1.0f, 0.85f, 1.0f, 0.7f, 0.35f).forEach { w ->
                    Box(
                        modifier = Modifier
                            .width(4.dp)
                            .height((4f + (rmsLevel * 15f * w)).dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (jarvisState == "LISTENING") Color(0xFF00FFB2) else Color(0xFF00E5FF).copy(alpha = 0.45f))
                    )
                }
            }

            if (liveTranscript.isNotBlank()) {
                Text(text = liveTranscript, color = Color(0xFF00FFB2), fontSize = 12.sp)
            }

            Spacer(modifier = Modifier.height(6.dp))

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                item {
                    HudChip(
                        label = if (wakeModeOn) "HEY JARVIS: ON" else "HEY JARVIS: OFF",
                        active = wakeModeOn,
                        onClick = { toggleHandsFreeWake() }
                    )
                }
                item {
                    HudChip(
                        label = if (apiKey.isNotBlank()) "BRAIN: ON" else "API KEY",
                        active = apiKey.isNotBlank(),
                        onClick = { showApiDialog = true }
                    )
                }
                item {
                    HudChip(
                        label = if (handsReady) "HANDS: ON" else "HANDS: OFF",
                        active = handsReady,
                        onClick = { openAccessibilitySettings() }
                    )
                }
                item {
                    HudChip(
                        label = if (bgBubbleOn) "BUBBLE: ON" else "BUBBLE: OFF",
                        active = bgBubbleOn,
                        onClick = { toggleBackgroundBubble() }
                    )
                }
                item {
                    HudChip(
                        label = if (autoScrolling) "STOP REELS" else "AUTO REELS",
                        active = autoScrolling,
                        onClick = {
                            if (autoScrolling) executeBrainAction(BrainResponse("AUTO_SCROLL_STOP"))
                            else executeBrainAction(BrainResponse("AUTO_SCROLL_START", target = "10"))
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF08172B).copy(alpha = 0.72f))
                    .border(1.dp, Color(0xFF00E5FF).copy(alpha = 0.3f), RoundedCornerShape(16.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(messages) { msg ->
                    val isUser = msg.sender == "YOGESH"
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
                    ) {
                        Text(
                            text = msg.sender,
                            color = if (isUser) Color(0xFF00FFB2) else Color(0xFF00E5FF),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.5.sp
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isUser) Color(0xFF004D40).copy(alpha = 0.8f) else Color(0xFF0D253F).copy(alpha = 0.92f))
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(text = msg.text, color = Color.White, fontSize = 14.sp)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Type-to-JARVIS Input + Mic Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color(0xFF08172B))
                        .border(1.dp, Color(0xFF00E5FF).copy(alpha = 0.45f), RoundedCornerShape(24.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    if (typedInput.isEmpty()) {
                        Text("Command ya sawal likho...", color = Color(0xFF7AD7F0).copy(alpha = 0.5f), fontSize = 13.sp)
                    }
                    BasicTextField(
                        value = typedInput,
                        onValueChange = { typedInput = it },
                        textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                        cursorBrush = SolidColor(Color(0xFF00E5FF)),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (typedInput.isNotBlank()) {
                    FloatingActionButton(
                        onClick = {
                            val cmd = typedInput.trim()
                            typedInput = ""
                            messages = messages + ChatMessage("YOGESH", cmd)
                            processCommand(cmd)
                        },
                        shape = CircleShape,
                        containerColor = Color(0xFF00FFB2),
                        contentColor = Color(0xFF030712),
                        modifier = Modifier.size(52.dp)
                    ) {
                        Icon(Icons.Rounded.Send, contentDescription = "Send", modifier = Modifier.size(22.dp))
                    }
                } else {
                    FloatingActionButton(
                        onClick = {
                            if (jarvisState == "LISTENING") {
                                voiceManager?.stopListening()
                            } else {
                                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                if (granted) voiceManager?.startListening()
                                else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        shape = CircleShape,
                        containerColor = if (jarvisState == "LISTENING") Color(0xFF00FFB2) else Color(0xFF00E5FF),
                        contentColor = Color(0xFF030712),
                        modifier = Modifier.size(54.dp)
                    ) {
                        Icon(
                            imageVector = if (jarvisState == "LISTENING") Icons.Rounded.Stop else Icons.Rounded.Mic,
                            contentDescription = "Mic",
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "MADE BY YOGESH",
                color = Color(0xFF00E5FF).copy(alpha = 0.65f),
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 3.sp
            )
        }
    }
}

@Composable
fun HudChip(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(if (active) Color(0xFF00FFB2).copy(alpha = 0.22f) else Color(0xFF0A1F38))
            .border(1.dp, if (active) Color(0xFF00FFB2) else Color(0xFF00E5FF).copy(alpha = 0.45f), RoundedCornerShape(20.dp))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            color = if (active) Color(0xFF00FFB2) else Color(0xFF00E5FF),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp
        )
    }
}
