package com.yogesh.jarvis.ui

import android.graphics.Bitmap
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp

@Composable
fun ArcReactorVisualizer(
    state: String,
    rmsLevel: Float,
    primaryColor: Color = Color(0xFF00E5FF),
    accentColor: Color = Color(0xFF00FFB2),
    avatarBitmap: Bitmap? = null
) {
    val transition = rememberInfiniteTransition(label = "aura")
    val outerAngle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (state == "THINKING") 1800 else 6500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "outer"
    )
    val innerAngle by transition.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "inner"
    )
    val pulse by transition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )

    val activeColor = when (state) {
        "LISTENING" -> accentColor
        "THINKING" -> Color(0xFFFFB703)
        "SPEAKING" -> Color(0xFF38BDF8)
        else -> primaryColor
    }

    val imageBitmap = remember(avatarBitmap) { avatarBitmap?.asImageBitmap() }

    Box(
        modifier = Modifier.size(144.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(144.dp)) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val baseRadius = (size.minDimension / 2f) - 10f
            val boost = (rmsLevel * 12f)

            // Outer energy aura
            drawCircle(
                color = activeColor.copy(alpha = 0.14f),
                radius = (baseRadius * pulse) + boost,
                center = center
            )

            // Rotating outer arcs
            rotate(outerAngle, pivot = center) {
                val r = baseRadius
                for (i in 0 until 4) {
                    drawArc(
                        color = activeColor,
                        startAngle = i * 90f,
                        sweepAngle = 56f,
                        useCenter = false,
                        topLeft = Offset(center.x - r, center.y - r),
                        size = Size(r * 2, r * 2),
                        style = Stroke(width = 6f, cap = StrokeCap.Round)
                    )
                }
            }

            // Counter-rotating inner ring
            rotate(innerAngle, pivot = center) {
                val r = baseRadius * 0.78f
                for (i in 0 until 6) {
                    drawArc(
                        color = accentColor.copy(alpha = 0.8f),
                        startAngle = i * 60f,
                        sweepAngle = 30f,
                        useCenter = false,
                        topLeft = Offset(center.x - r, center.y - r),
                        size = Size(r * 2, r * 2),
                        style = Stroke(width = 4f, cap = StrokeCap.Round)
                    )
                }
            }

            // Core glow if no custom avatar photo is set
            if (imageBitmap == null) {
                drawCircle(
                    color = activeColor.copy(alpha = 0.28f),
                    radius = baseRadius * 0.50f * pulse,
                    center = center
                )
                drawCircle(
                    color = activeColor,
                    radius = baseRadius * 0.30f,
                    center = center
                )
            }
        }

        if (imageBitmap != null) {
            Image(
                bitmap = imageBitmap,
                contentDescription = "Character Avatar",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(86.dp)
                    .clip(CircleShape)
                    .border(2.5.dp, activeColor, CircleShape)
            )
        }
    }
}
