package com.yogesh.jarvis

import android.Manifest
import android.content.pm.PackageManager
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
    var jarvisState by remember { mutableStateOf("IDLE") }
    var rmsLevel by remember { mutableFloatStateOf(0f) }
    var liveTranscript by remember { mutableStateOf("") }
    var messages by remember {
        mutableStateOf(
            listOf(ChatMessage("JARVIS", "Namaste Yogesh! Main JARVIS hoon. Mic button dabao aur kuch bhi bolo."))
        )
    }

    var voiceManager by remember { mutableStateOf<JarvisVoiceManager?>(null) }

    DisposableEffect(Unit) {
        val manager = JarvisVoiceManager(
            context = context,
            onListeningStateChanged = { listening ->
                jarvisState = if (listening) "LISTENING" else "IDLE"
            },
            onSpeakingStateChanged = { speaking ->
                jarvisState = if (speaking) "SPEAKING" else "IDLE"
            },
            onRmsChanged = { rms -> rmsLevel = rms },
            onPartialResult = { partial -> liveTranscript = partial },
            onFinalResult = { spokenText ->
                liveTranscript = ""
                messages = messages + ChatMessage("YOGESH", spokenText)
                val reply = buildPhase2Reply(spokenText)
                messages = messages + ChatMessage("JARVIS", reply)
                voiceManager?.speak(reply)
            },
            onError = { err ->
                liveTranscript = err
            }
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF030712), Color(0xFF071324), Color(0xFF030712))
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Top Header
        Text(
            text = "J.A.R.V.I.S",
            color = Color(0xFF00E5FF),
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 6.sp
        )
        Text(
            text = when (jarvisState) {
                "LISTENING" -> "● LISTENING (MIC ACTIVE)"
                "SPEAKING" -> "● SPEAKING..."
                else -> "● SYSTEM ONLINE • PHASE 2"
            },
            color = if (jarvisState == "LISTENING") Color(0xFF00FFB2) else Color(0xFF7AD7F0),
            fontSize = 11.sp,
            letterSpacing = 2.sp
        )

        Spacer(modifier = Modifier.height(14.dp))

        // Glowing Arc Reactor
        ArcReactorVisualizer(state = jarvisState, rmsLevel = rmsLevel)

        // Live Waveform Bar
        Row(
            modifier = Modifier.height(28.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val weights = listOf(0.35f, 0.7f, 1.0f, 0.85f, 1.0f, 0.7f, 0.35f)
            weights.forEach { w ->
                val barHeight = (6f + (rmsLevel * 22f * w)).dp
                Box(
                    modifier = Modifier
                        .width(4.dp)
                        .height(barHeight)
                        .clip(RoundedCornerShape(4.dp))
                        .background(
                            if (jarvisState == "LISTENING") Color(0xFF00FFB2) else Color(0xFF00E5FF).copy(alpha = 0.4f)
                        )
                )
            }
        }

        if (liveTranscript.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = liveTranscript,
                color = Color(0xFF00FFB2),
                fontSize = 13.sp
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Conversation History
        LazyColumn(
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
                            .background(
                                if (isUser) Color(0xFF004D40).copy(alpha = 0.75f)
                                else Color(0xFF0D253F).copy(alpha = 0.9f)
                            )
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = msg.text,
                            color = Color.White,
                            fontSize = 14.sp
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Manual Mic Button
        FloatingActionButton(
            onClick = {
                if (jarvisState == "LISTENING") {
                    voiceManager?.stopListening()
                } else {
                    val granted = ContextCompat.checkSelfPermission(
                        context, Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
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

        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "MADE BY YOGESH",
            color = Color(0xFF00E5FF).copy(alpha = 0.65f),
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 3.sp
        )
    }
}

private fun buildPhase2Reply(input: String): String {
    val q = input.lowercase()
    return when {
        q.contains("hello") || q.contains("namaste") || q.contains("jarvis") ->
            "Namaste Yogesh! Main sun raha hoon. Batao kya madad karun?"
        q.contains("naam") || q.contains("kaun ho") ->
            "Main JARVIS AI hoon, jise Yogesh ne banaya hai."
        else ->
            "Maine suna: $input. Phase 3 mein main is par real phone aur WhatsApp action bhi kar paunga!"
    }
}
