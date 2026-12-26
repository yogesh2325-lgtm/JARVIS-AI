package com.yogesh.jarvis.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

@Composable
fun ArcReactorVisualizer(
    state: String,
    rmsLevel: Float,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "arc")
    val outerAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (state == "LISTENING") 3000 else 9000, easing = LinearEasing)
        ),
        label = "outer"
    )
    val innerAngle by infiniteTransition.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (state == "SPEAKING") 2500 else 6000, easing = LinearEasing)
        ),
        label = "inner"
    )
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0.88f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )

    val coreColor = when (state) {
        "LISTENING" -> Color(0xFF00FFB2)
        "SPEAKING" -> Color(0xFF38BDF8)
        else -> Color(0xFF00E5FF)
    }

    Canvas(modifier = modifier.size(210.dp)) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val baseRadius = size.minDimension / 2f
        val dynamicBoost = 1f + (rmsLevel * 0.16f)

        // Outer holographic glow
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(coreColor.copy(alpha = 0.35f), Color.Transparent),
                center = center,
                radius = baseRadius * pulse * dynamicBoost
            ),
            radius = baseRadius * pulse * dynamicBoost,
            center = center
        )

        // Rotating outer segmented arcs
        val outerR = baseRadius * 0.86f
        for (i in 0 until 4) {
            drawArc(
                color = coreColor.copy(alpha = 0.75f),
                startAngle = outerAngle + (i * 90f),
                sweepAngle = 55f,
                useCenter = false,
                topLeft = Offset(center.x - outerR, center.y - outerR),
                size = Size(outerR * 2, outerR * 2),
                style = Stroke(width = 5f, cap = StrokeCap.Round)
            )
        }

        // Counter-rotating inner ring
        val midR = baseRadius * 0.66f
        for (i in 0 until 3) {
            drawArc(
                color = coreColor.copy(alpha = 0.55f),
                startAngle = innerAngle + (i * 120f),
                sweepAngle = 75f,
                useCenter = false,
                topLeft = Offset(center.x - midR, center.y - midR),
                size = Size(midR * 2, midR * 2),
                style = Stroke(width = 8f, cap = StrokeCap.Round)
            )
        }

        // Solid core ring
        drawCircle(
            color = coreColor,
            radius = baseRadius * 0.40f * dynamicBoost,
            center = center,
            style = Stroke(width = 6f)
        )

        // Bright center core
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color.White, coreColor, coreColor.copy(alpha = 0.2f)),
                center = center,
                radius = baseRadius * 0.32f * dynamicBoost
            ),
            radius = baseRadius * 0.32f * dynamicBoost,
            center = center
        )
    }
}
