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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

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
            animation = tween(
                durationMillis = when (state) {
                    "THINKING" -> 1400
                    "LISTENING" -> 2600
                    else -> 8000
                },
                easing = LinearEasing
            )
        ),
        label = "outer"
    )
    val innerAngle by infiniteTransition.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (state == "SPEAKING" || state == "THINKING") 2000 else 5500,
                easing = LinearEasing
            )
        ),
        label = "inner"
    )
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0.90f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(
            animation = tween(1050, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )

    val coreColor = when (state) {
        "LISTENING" -> Color(0xFF00FFB2)
        "THINKING" -> Color(0xFFFFB703)
        "SPEAKING" -> Color(0xFF38BDF8)
        else -> Color(0xFF00E5FF)
    }

    Canvas(modifier = modifier.size(185.dp)) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val baseRadius = size.minDimension / 2f
        val dynamicBoost = 1f + (rmsLevel * 0.16f)

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(coreColor.copy(alpha = 0.34f), Color.Transparent),
                center = center,
                radius = baseRadius * pulse * dynamicBoost
            ),
            radius = baseRadius * pulse * dynamicBoost,
            center = center
        )

        val tickOuter = baseRadius * 0.96f
        val tickInner = baseRadius * 0.89f
        for (deg in 0 until 360 step 15) {
            val rad = (deg + outerAngle * 0.25f) * PI / 180.0
            val start = Offset(center.x + (tickInner * cos(rad)).toFloat(), center.y + (tickInner * sin(rad)).toFloat())
            val end = Offset(center.x + (tickOuter * cos(rad)).toFloat(), center.y + (tickOuter * sin(rad)).toFloat())
            drawLine(color = coreColor.copy(alpha = 0.45f), start = start, end = end, strokeWidth = 2.5f)
        }

        val outerR = baseRadius * 0.82f
        for (i in 0 until 4) {
            drawArc(
                color = coreColor.copy(alpha = 0.85f),
                startAngle = outerAngle + (i * 90f),
                sweepAngle = 58f,
                useCenter = false,
                topLeft = Offset(center.x - outerR, center.y - outerR),
                size = Size(outerR * 2, outerR * 2),
                style = Stroke(width = 5f, cap = StrokeCap.Round)
            )
        }

        val midR = baseRadius * 0.62f
        for (i in 0 until 3) {
            drawArc(
                color = coreColor.copy(alpha = 0.65f),
                startAngle = innerAngle + (i * 120f),
                sweepAngle = 80f,
                useCenter = false,
                topLeft = Offset(center.x - midR, center.y - midR),
                size = Size(midR * 2, midR * 2),
                style = Stroke(width = 8f, cap = StrokeCap.Round)
            )
        }

        drawCircle(
            color = coreColor,
            radius = baseRadius * 0.38f * dynamicBoost,
            center = center,
            style = Stroke(width = 6f)
        )

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color.White, coreColor, coreColor.copy(alpha = 0.2f)),
                center = center,
                radius = baseRadius * 0.30f * dynamicBoost
            ),
            radius = baseRadius * 0.30f * dynamicBoost,
            center = center
        )
    }
}
