package com.yogesh.jarvis

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.yogesh.jarvis.actions.PendingWhatsAppAction
import com.yogesh.jarvis.actions.PhoneController
import com.yogesh.jarvis.actions.WhatsAppController
import com.yogesh.jarvis.ui.ArcReactorVisualizer
import com.yogesh.jarvis.voice.JarvisVoiceManager

data class ChatMessage(val sender: String, val text: String)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { JarvisMainScreen() }
    }
}

@Composable
fun JarvisMainScreen() {
    val context = LocalContext.current
    val phoneController = remember { PhoneController(context) }
    val whatsAppController = remember { WhatsAppController(context) }

    var jarvisState by remember { mutableStateOf("IDLE") }
    var rmsLevel by remember { mutableFloatStateOf(0f) }
    var liveTranscript by remember { mutableStateOf("") }
    var pendingWhatsApp by remember { mutableStateOf<PendingWhatsAppAction?>(null) }
    var messages by remember {
        mutableStateOf(
            listOf(
                ChatMessage(
                    "JARVIS",
                    "Namaste Yogesh! Phase 3 online hai. Bolo: 'Flashlight on karo', 'Battery kitni hai', 'YouTube kholo', ya 'Papa ko WhatsApp message bhejo main ghar aa raha hoon'."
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
        messages = messages + ChatMessage("JARVIS", text)
        voiceManager?.speak(text)
    }

    // Media picker for WhatsApp Photo/Video sharing
    var pendingMediaMime by remember { mutableStateOf("image/*") }
    val mediaPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            val res = whatsAppController.shareMediaToWhatsApp(uri, pendingMediaMime)
            reply(res)
        } else {
            reply("Koi file select nahi ki gayi.")
        }
    }

    // Contacts permission launcher
    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) reply("Contacts permission mil gayi! Ab dobara WhatsApp command bolo.")
        else reply("Contacts permission ke bina main contact nahi dhundh sakta.")
    }

    fun handleCommand(spokenText: String) {
        val q = spokenText.lowercase().trim()

        // 1. Flashlight
        if (q.contains("flashlight") || q.contains("torch") || q.contains("टॉर्च") || q.contains("फ्लैशलाइट")) {
            val turnOn = q.contains("on") || q.contains("chalu") || q.contains("jala") || q.contains("ऑन") || q.contains("चालू") || q.contains("जला")
            val turnOff = q.contains("off") || q.contains("band") || q.contains("ऑफ") || q.contains("बंद")
            if (turnOff) { reply(phoneController.setFlashlight(false)); return }
            if (turnOn) { reply(phoneController.setFlashlight(true)); return }
        }

        // 2. Battery
        if (q.contains("battery") || q.contains("बैटरी")) {
            reply(phoneController.getBatteryInfo()); return
        }

        // 3. Volume
        if (q.contains("volume") || q.contains("वॉल्यूम") || q.contains("awaz") || q.contains("आवाज") || q.contains("mute") || q.contains("म्यूट")) {
            when {
                q.contains("mute") || q.contains("म्यूट") -> { reply(phoneController.adjustVolume("MUTE")); return }
                q.contains("up") || q.contains("badha") || q.contains("बढ़ा") || q.contains("तेज") || q.contains("full") -> { reply(phoneController.adjustVolume("UP")); return }
                q.contains("down") || q.contains("kam") || q.contains("कम") || q.contains("धीमी") -> { reply(phoneController.adjustVolume("DOWN")); return }
            }
        }

        // 4. Wi-Fi / Bluetooth / Settings
        if (q.contains("wifi") || q.contains("wi-fi") || q.contains("वाईफाई")) {
            reply(phoneController.openSettings("WIFI")); return
        }
        if (q.contains("bluetooth") || q.contains("ब्लूटूथ")) {
            reply(phoneController.openSettings("BLUETOOTH")); return
        }
        if (q.contains("settings") || q.contains("सेटिंग")) {
            reply(phoneController.openSettings("GENERAL")); return
        }

        // 5. Camera
        if (q.contains("camera") || q.contains("कैमरा")) {
            reply(phoneController.openCamera()); return
        }

        // 6. Timer / Alarm
        if (q.contains("timer") || q.contains("टाइमर")) {
            val mins = Regex("\\d+").find(q)?.value?.toIntOrNull() ?: 5
            reply(phoneController.setTimer(mins)); return
        }
        if (q.contains("alarm") || q.contains("अलार्म")) {
            reply(phoneController.openAlarmApp()); return
        }

        // 7. WhatsApp Photo / Video share
        if ((q.contains("whatsapp") || q.contains("व्हाट्सएप")) && (q.contains("photo") || q.contains("फोटो") || q.contains("video") || q.contains("वीडियो"))) {
            val isVideo = q.contains("video") || q.contains("वीडियो")
            pendingMediaMime = if (isVideo) "video/*" else "image/*"
            reply(if (isVideo) "Video select karo, main WhatsApp par attach kar dunga." else "Photo select karo, main WhatsApp par attach kar dunga.")
            mediaPicker.launch(pendingMediaMime)
            return
        }

        // 8. WhatsApp Text Message (with Mandatory Confirmation)
        if (q.contains("whatsapp") || q.contains("व्हाट्सएप") || q.contains("message bhejo") || q.contains("मैसेज भेजो")) {
            val hasContacts = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
            if (!hasContacts) {
                contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                return
            }
            // Extract contact name before "ko" or "को"
            val contactPart = q.replace("jarvis", "").replace("जार्विस", "")
                .substringBefore(" ko ", "")
                .substringBefore(" को ", "")
                .trim()
                .split(" ")
                .lastOrNull() ?: ""

            val msgPart = when {
                q.contains("ki ") -> q.substringAfter("ki ").trim()
                q.contains("कि ") -> q.substringAfter("कि ").trim()
                q.contains("bhejo ") -> q.substringAfter("bhejo ").trim()
                q.contains("भेजो ") -> q.substringAfter("भेजो ").trim()
                else -> "Namaste!"
            }

            if (contactPart.isBlank()) {
                reply("Kisko message bhejna hai? Aise bolo: 'Papa ko WhatsApp message bhejo ki main ghar aa raha hoon'.")
                return
            }

            val matches = whatsAppController.findContacts(contactPart)
            when {
                matches.isEmpty() -> reply("Contacts mein '$contactPart' naam ka koi number nahi mila.")
                matches.size == 1 -> {
                    val m = matches.first()
                    pendingWhatsApp = PendingWhatsAppAction(m.name, m.phone, msgPart)
                    reply("Kya main ${m.name} ko ye WhatsApp message bheju: '$msgPart'? Screen par Confirm dabao.")
                }
                else -> {
                    val names = matches.take(3).joinToString(", ") { it.name }
                    reply("Mujhe ek se zyada contacts mile: $names. Sahi poora naam bolo taaki galti na ho.")
                }
            }
            return
        }

        // 9. Open Apps
        if (q.contains("open ") || q.contains("kholo") || q.contains("खोलो")) {
            val appName = q.replace("jarvis", "").replace("जार्विस", "")
                .replace("open", "").replace("kholo", "").replace("खोलो", "")
                .replace("app", "").trim()
            if (appName.isNotBlank()) {
                reply(phoneController.openAppByName(appName))
                return
            }
        }

        // 10. Conversational fallback (Phase 4 will add Gemini AI Brain)
        when {
            q.contains("kaise ho") || q.contains("कैसे हो") -> reply("Main bilkul theek hoon Yogesh! Tum batao, kya kaam karun?")
            q.contains("naam") || q.contains("नाम") -> reply("Main JARVIS AI hoon, jise Yogesh ne banaya hai.")
            else -> reply("Maine suna: '$spokenText'. Phase 4 mein Gemini AI Brain judne ke baad main har sawal aur Class 10 Science ka jawab bhi dunga!")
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
                handleCommand(spokenText)
            },
            onError = { err -> liveTranscript = err }
        )
        voiceManager = manager
        onDispose { manager.destroy() }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) voiceManager?.startListening()
        else liveTranscript = "Microphone permission zaroori hai."
    }

    // Mandatory WhatsApp Confirmation Dialog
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
                        val res = whatsAppController.openWhatsAppChat(action)
                        reply(res)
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF030712), Color(0xFF071324), Color(0xFF030712))))
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("J.A.R.V.I.S", color = Color(0xFF00E5FF), fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = 6.sp)
        Text(
            text = when (jarvisState) {
                "LISTENING" -> "● LISTENING (MIC ACTIVE)"
                "SPEAKING" -> "● SPEAKING..."
                else -> "● SYSTEM ONLINE • PHASE 3"
            },
            color = if (jarvisState == "LISTENING") Color(0xFF00FFB2) else Color(0xFF7AD7F0),
            fontSize = 11.sp,
            letterSpacing = 2.sp
        )

        Spacer(modifier = Modifier.height(10.dp))
        ArcReactorVisualizer(state = jarvisState, rmsLevel = rmsLevel)

        Row(
            modifier = Modifier.height(26.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf(0.35f, 0.7f, 1.0f, 0.85f, 1.0f, 0.7f, 0.35f).forEach { w ->
                Box(
                    modifier = Modifier
                        .width(4.dp)
                        .height((6f + (rmsLevel * 20f * w)).dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (jarvisState == "LISTENING") Color(0xFF00FFB2) else Color(0xFF00E5FF).copy(alpha = 0.4f))
                )
            }
        }

        if (liveTranscript.isNotBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(text = liveTranscript, color = Color(0xFF00FFB2), fontSize = 13.sp)
        }

        Spacer(modifier = Modifier.height(8.dp))

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF0A192F).copy(alpha = 0.65f))
                .border(1.dp, Color(0xFF00E5FF).copy(alpha = 0.25f), RoundedCornerShape(16.dp))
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
                            .background(if (isUser) Color(0xFF004D40).copy(alpha = 0.75f) else Color(0xFF0D253F).copy(alpha = 0.9f))
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(text = msg.text, color = Color.White, fontSize = 14.sp)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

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
            modifier = Modifier.size(64.dp)
        ) {
            Icon(
                imageVector = if (jarvisState == "LISTENING") Icons.Rounded.Stop else Icons.Rounded.Mic,
                contentDescription = "Mic",
                modifier = Modifier.size(30.dp)
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "MADE BY YOGESH",
            color = Color(0xFF00E5FF).copy(alpha = 0.65f),
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 3.sp
        )
    }
}
