package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobAccentViolet
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun ListeningIndicator(
    voiceRmsNormalized: Float,
    hasRealAudioLevels: Boolean,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "listening_ring")
    val wavePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "listening_wave_phase"
    )

    val animatedRms by animateFloatAsState(
        targetValue = voiceRmsNormalized.coerceIn(0f, 1f),
        animationSpec = spring(stiffness = 320f, dampingRatio = 0.7f),
        label = "listening_rms"
    )

    Canvas(modifier = modifier) {
        val tickCount = 72
        val centerX = size.width / 2f
        val centerY = size.height / 2f
        val baseRadius = (size.minDimension / 2f) - 7.dp.toPx()
        val baseTickLength = 4.dp.toPx()
        val strokeWidth = 2.dp.toPx()

        for (i in 0 until tickCount) {
            val angleDeg = (i * 360f / tickCount) - 90f
            val angleRad = (angleDeg * PI / 180.0).toFloat()

            val verticalFactor = ((sin(angleRad) + 1f) / 2f).coerceIn(0f, 1f)
            val tickColor = lerp(MobAccentLavender, MobAccentViolet, verticalFactor)

            val harmonic = ((sin(wavePhase + i * 0.35f) + 1f) / 2f)
            val extraLength = if (hasRealAudioLevels) {
                (animatedRms * 7.5.dp.toPx()) * (0.45f + 0.55f * harmonic)
            } else {
                harmonic * 3.5.dp.toPx()
            }

            val innerR = baseRadius - (extraLength * 0.25f)
            val outerR = baseRadius + baseTickLength + extraLength

            val start = Offset(
                x = centerX + innerR * cos(angleRad),
                y = centerY + innerR * sin(angleRad)
            )
            val end = Offset(
                x = centerX + outerR * cos(angleRad),
                y = centerY + outerR * sin(angleRad)
            )

            drawLine(
                color = tickColor.copy(alpha = 0.6f + 0.4f * (1f - verticalFactor)),
                start = start,
                end = end,
                strokeWidth = strokeWidth,
                cap = StrokeCap.Round
            )
        }
    }
}
