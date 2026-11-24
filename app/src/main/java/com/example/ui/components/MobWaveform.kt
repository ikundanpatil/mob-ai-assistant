package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.theme.MobAccentCyan
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobAccentPeriwinkle
import kotlin.math.PI
import kotlin.math.sin

/**
 * 8-bar capsule waveform featured on the MOB Home voice hero card,
 * transitioning smoothly from periwinkle/lavender on the left to cyan-mint on the right.
 */
@Composable
fun MobBrandWaveform(
    modifier: Modifier = Modifier,
    barWidth: Dp = 9.dp,
    maxBarHeight: Dp = 66.dp,
    barSpacing: Dp = 8.dp,
    animate: Boolean = true
) {
    val baseRatios = listOf(0.28f, 0.50f, 0.78f, 1.0f, 0.85f, 0.65f, 0.42f, 0.24f)
    val transition = rememberInfiniteTransition(label = "mob_brand_wave")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "brand_wave_phase"
    )

    Row(
        modifier = modifier.height(maxBarHeight),
        horizontalArrangement = Arrangement.spacedBy(barSpacing),
        verticalAlignment = Alignment.CenterVertically
    ) {
        baseRatios.forEachIndexed { index, base ->
            val progress = index.toFloat() / (baseRatios.size - 1).toFloat()
            val barColor = if (progress < 0.48f) {
                lerp(MobAccentPeriwinkle, MobAccentLavender, progress / 0.48f)
            } else {
                lerp(MobAccentLavender, MobAccentCyan, (progress - 0.48f) / 0.52f)
            }
            val waveMod = if (animate) {
                1f + 0.10f * sin(phase + index * 0.75f)
            } else {
                1f
            }
            val heightFraction = (base * waveMod).coerceIn(0.20f, 1.0f)

            Box(
                modifier = Modifier
                    .width(barWidth)
                    .height(maxBarHeight * heightFraction)
                    .clip(CircleShape)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                barColor,
                                barColor.copy(alpha = 0.86f)
                            )
                        )
                    )
            )
        }
    }
}

/**
 * Compact 7-bar capsule waveform used inside the Floating MOB Assistant pill
 * during Listening (lavender) and Speaking (cyan-mint) states.
 */
@Composable
fun MobCompactWaveform(
    color: Color,
    isActive: Boolean = true,
    rmsNormalized: Float = 0f,
    maxBarHeight: Dp = 24.dp,
    barWidth: Dp = 3.dp,
    barSpacing: Dp = 3.dp,
    modifier: Modifier = Modifier
) {
    val baseRatios = listOf(0.32f, 0.56f, 0.88f, 1.0f, 0.76f, 0.52f, 0.30f)
    val transition = rememberInfiniteTransition(label = "mob_compact_wave")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100),
            repeatMode = RepeatMode.Restart
        ),
        label = "compact_wave_phase"
    )

    Row(
        modifier = modifier.height(maxBarHeight),
        horizontalArrangement = Arrangement.spacedBy(barSpacing),
        verticalAlignment = Alignment.CenterVertically
    ) {
        baseRatios.forEachIndexed { index, base ->
            val dynamicBoost = if (isActive) {
                val osc = 0.78f + 0.28f * sin(phase + index * 0.9f)
                val rmsLift = 1f + rmsNormalized.coerceIn(0f, 1f) * 0.30f
                (base * osc * rmsLift).coerceIn(0.22f, 1f)
            } else {
                base * 0.65f
            }
            Box(
                modifier = Modifier
                    .width(barWidth)
                    .height(maxBarHeight * dynamicBoost)
                    .clip(CircleShape)
                    .background(color)
            )
        }
    }
}
