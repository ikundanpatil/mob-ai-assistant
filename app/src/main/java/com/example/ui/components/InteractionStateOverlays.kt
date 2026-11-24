package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.model.InteractionOverlayState
import com.example.services.SpeechState
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobError
import com.example.ui.theme.MobErrorContainer
import com.example.ui.theme.MobSurface
import com.example.ui.theme.MobTextPrimary
import com.example.ui.theme.MobTextSecondary
import com.example.ui.theme.MobWarning
import com.example.ui.theme.MobWarningContainer
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs

@Composable
fun InlineInteractionStateOverlay(
    overlayState: InteractionOverlayState,
    speechState: SpeechState,
    highContrastBorders: Boolean,
    onRetryMic: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    voiceRmsFlow: StateFlow<Float>? = null
) {
    if (overlayState == InteractionOverlayState.NONE) return

    BackHandler(onBack = onCancel)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(MobBackgroundBlack.copy(alpha = 0.96f))
    ) {
        val orbSize = min(maxWidth * 0.50f, maxHeight * 0.30f).coerceIn(156.dp, 224.dp)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            if (overlayState == InteractionOverlayState.LISTENING) {
                ListeningOrbSection(
                    orbSize = orbSize,
                    fallbackRms = speechState.rmsNormalized,
                    hasRealAudioLevels = speechState.hasRealAudioLevels,
                    voiceRmsFlow = voiceRmsFlow
                )

                Spacer(modifier = Modifier.height(22.dp))

                Text(
                    text = stringResource(R.string.listening_title),
                    style = MaterialTheme.typography.headlineLarge,
                    color = MobTextPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("listening_title_text")
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = stringResource(R.string.listening_subtitle),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MobTextSecondary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(10.dp))

                // Active STT engine badge
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(MobSurface)
                        .border(
                            width = if (highContrastBorders) 1.5.dp else 1.dp,
                            color = MobDivider,
                            shape = RoundedCornerShape(14.dp)
                        )
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("stt_engine_badge")
                ) {
                    Text(
                        text = speechState.activeEngineLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MobAccentLavender
                    )
                }

                Spacer(modifier = Modifier.height(18.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 520.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (!speechState.statusNotice.isNullOrBlank()) {
                        NoticeCard(
                            text = speechState.statusNotice,
                            isError = false,
                            isWarning = true,
                            actionLabel = null,
                            onAction = null
                        )
                    }

                    when {
                        !speechState.isAvailable -> {
                            NoticeCard(
                                text = stringResource(R.string.speech_unavailable),
                                isError = true,
                                isWarning = false,
                                actionLabel = stringResource(R.string.dismiss_action),
                                onAction = onCancel
                            )
                        }
                        !speechState.errorMessage.isNullOrBlank() -> {
                            NoticeCard(
                                text = speechState.errorMessage,
                                isError = true,
                                isWarning = false,
                                actionLabel = stringResource(R.string.retry_action),
                                onAction = onRetryMic
                            )
                        }
                        speechState.partialText.isNotBlank() -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(MobSurface)
                                    .border(
                                        width = if (highContrastBorders) 1.5.dp else 1.dp,
                                        color = MobDivider,
                                        shape = RoundedCornerShape(20.dp)
                                    )
                                    .padding(20.dp)
                            ) {
                                Text(
                                    text = speechState.partialText,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MobTextPrimary,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("recognized_speech_text")
                                )
                            }
                        }
                        else -> {
                            Text(
                                text = stringResource(R.string.listening_waiting_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MobTextSecondary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.testTag("listening_hint_text")
                            )
                        }
                    }
                }
            } else {
                MobOrb(
                    orbState = OrbVisualState.THINKING,
                    orbSize = orbSize,
                    modifier = Modifier.testTag("thinking_mob_orb")
                )

                Spacer(modifier = Modifier.height(24.dp))

                Text(
                    text = stringResource(R.string.thinking_title),
                    style = MaterialTheme.typography.headlineLarge,
                    color = MobTextPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("thinking_title_text")
                )

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = stringResource(R.string.thinking_subtitle),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MobTextSecondary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(22.dp))

                ThinkingDotsIndicator(modifier = Modifier.testTag("thinking_dots"))
            }
        }
    }
}

@Composable
fun NoticeCard(
    text: String,
    isError: Boolean,
    isWarning: Boolean,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val bg = when {
        isError -> MobErrorContainer
        isWarning -> MobWarningContainer
        else -> MobSurface
    }
    val borderColor = when {
        isError -> MobError.copy(alpha = 0.65f)
        isWarning -> MobWarning.copy(alpha = 0.65f)
        else -> MobDivider
    }
    val textColor = when {
        isError -> MobError
        isWarning -> MobWarning
        else -> MobTextPrimary
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 580.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(bg)
            .border(1.dp, borderColor, RoundedCornerShape(20.dp))
            .padding(start = 18.dp, top = 12.dp, bottom = 12.dp, end = 10.dp)
            .testTag("status_banner"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = textColor,
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp)
        )
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            TextButton(onClick = onAction) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isError) MobError else MobAccentLavender
                )
            }
        }
    }
}

@Composable
fun ThinkingDotsIndicator(modifier: Modifier = Modifier) {
    val infiniteTransition = rememberInfiniteTransition(label = "thinking_dots")
    val progress by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 3f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "dots_progress"
    )

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(3) { index ->
            val distance = abs(progress - index).coerceIn(0f, 1f)
            val active = 1f - distance
            val color = lerp(MobDivider, MobAccentLavender, active)
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(color)
            )
        }
    }
}

@Composable
private fun ListeningOrbSection(
    orbSize: androidx.compose.ui.unit.Dp,
    fallbackRms: Float,
    hasRealAudioLevels: Boolean,
    voiceRmsFlow: StateFlow<Float>?
) {
    val rms = if (voiceRmsFlow != null) {
        voiceRmsFlow.collectAsStateWithLifecycle().value
    } else {
        fallbackRms
    }
    MobOrb(
        orbState = OrbVisualState.LISTENING,
        orbSize = orbSize,
        voiceRmsNormalized = rms,
        hasRealAudioLevels = hasRealAudioLevels,
        modifier = Modifier.testTag("listening_mob_orb")
    )
}
