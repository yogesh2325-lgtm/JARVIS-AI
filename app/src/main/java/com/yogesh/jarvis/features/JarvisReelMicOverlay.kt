package com.yogesh.jarvis.features

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun JarvisReelOverlayHost(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    var micOn by remember { mutableStateOf(JarvisReelController.liveMicEnabled) }
    var autoOn by remember { mutableStateOf(JarvisReelController.autoScrollEnabled) }

    DisposableEffect(Unit) {
        val listener: () -> Unit = {
            micOn = JarvisReelController.liveMicEnabled
            autoOn = JarvisReelController.autoScrollEnabled
        }
        JarvisReelController.addStateListener(listener)
        onDispose { JarvisReelController.removeStateListener(listener) }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        content()

        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 50.dp, end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val micBg = if (micOn) Color(0xCCFF1744) else Color(0xAA1E1233)
            val micBorder = if (micOn) Color(0xFFFF8A80) else Color(0xFF9C4DFF)
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(micBg)
                    .border(1.dp, micBorder, RoundedCornerShape(16.dp))
                    .clickable { JarvisReelController.toggleLiveMic(ctx) }
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                BasicText(
                    text = if (micOn) "● REEL MIC ON" else "🎙 REEL MIC",
                    style = TextStyle(
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                )
            }

            val autoBg = if (autoOn) Color(0xCC00C853) else Color(0xAA1E1233)
            val autoBorder = if (autoOn) Color(0xFF69F0AE) else Color(0xFF00E5FF)
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(autoBg)
                    .border(1.dp, autoBorder, RoundedCornerShape(16.dp))
                    .clickable { JarvisReelController.toggleAutoScroll(ctx) }
                    .padding(horizontal = 9.dp, vertical = 5.dp)
            ) {
                BasicText(
                    text = if (autoOn) "AUTO ON" else "AUTO",
                    style = TextStyle(
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                )
            }
        }
    }
}
