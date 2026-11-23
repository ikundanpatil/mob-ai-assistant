package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobAccentViolet

enum class OrbVisualState {
    IDLE,
    LISTENING,
    THINKING
}

@Composable
fun MobOrb(
    orbState: OrbVisualState,
    orbSize: Dp,
    voiceRmsNormalized: Float = 0f,
    hasRealAudioLevels: Boolean = false,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "mob_orb_idle")

    val idlePulse by infiniteTransition.animateFloat(
        initialValue = 0.985f,
        targetValue = 1.015f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "idle_pulse"
    )

    val fallbackListeningPulse by infiniteTransition.animateFloat(
        initialValue = 0.99f,
        targetValue = 1.04f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "fallback_listening_pulse"
    )

    val thinkingRotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 9000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "thinking_rotation"
    )

    val rmsDrivenScale by animateFloatAsState(
        targetValue = 1f + (voiceRmsNormalized.coerceIn(0f, 1f) * 0.08f),
        animationSpec = spring(stiffness = 280f, dampingRatio = 0.68f),
        label = "rms_scale"
    )

    val effectiveScale = when (orbState) {
        OrbVisualState.IDLE -> idlePulse
        OrbVisualState.LISTENING -> if (hasRealAudioLevels) rmsDrivenScale else fallbackListeningPulse
        OrbVisualState.THINKING -> idlePulse
    }

    val containerSize = orbSize + 40.dp

    Box(
        modifier = modifier.size(containerSize),
        contentAlignment = Alignment.Center
    ) {
        // Restrained lavender/violet ambient halo strictly behind the orb on #000000
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val glowAlpha = when (orbState) {
                        OrbVisualState.IDLE -> 0.18f
                        OrbVisualState.LISTENING -> 0.24f + voiceRmsNormalized * 0.16f
                        OrbVisualState.THINKING -> 0.22f
                    }
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                MobAccentLavender.copy(alpha = glowAlpha),
                                MobAccentViolet.copy(alpha = glowAlpha * 0.65f),
                                Color.Transparent
                            )
                        )
                    )
                }
        )

        if (orbState == OrbVisualState.LISTENING) {
            ListeningIndicator(
                voiceRmsNormalized = voiceRmsNormalized,
                hasRealAudioLevels = hasRealAudioLevels,
                modifier = Modifier.size(orbSize + 28.dp)
            )
        } else if (orbState == OrbVisualState.THINKING) {
            Canvas(
                modifier = Modifier
                    .size(orbSize + 22.dp)
                    .graphicsLayer { rotationZ = thinkingRotation }
            ) {
                drawCircle(
                    brush = Brush.sweepGradient(
                        colors = listOf(
                            MobAccentLavender.copy(alpha = 0.7f),
                            MobAccentViolet.copy(alpha = 0.2f),
                            MobAccentLavender.copy(alpha = 0.55f),
                            MobAccentViolet.copy(alpha = 0.2f)
                        )
                    ),
                    style = Stroke(width = 1.5.dp.toPx())
                )
            }
        }

        Image(
            painter = painterResource(id = R.drawable.mob_orb),
            contentDescription = stringResource(R.string.cd_mob_orb),
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(orbSize)
                .graphicsLayer {
                    scaleX = effectiveScale
                    scaleY = effectiveScale
                    if (orbState == OrbVisualState.THINKING) {
                        rotationZ = thinkingRotation * 0.1f
                    }
                }
                .clip(CircleShape)
        )
    }
}
