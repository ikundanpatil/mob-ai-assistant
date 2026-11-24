package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.auth.MobAuthState
import com.example.model.AudioInputDeviceOption
import com.example.model.FloatingAssistantPhase
import com.example.model.FloatingAssistantUiState
import com.example.model.FloatingListeningMode
import com.example.model.InteractionOverlayState
import com.example.model.UserPreferences
import com.example.model.VoiceProfile
import com.example.services.SpeechState
import com.example.services.VoiceOutputState
import com.example.ui.theme.MobAccentCyan
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobBorderStrong
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobElevatedControl
import com.example.ui.theme.MobElevatedSurface
import com.example.ui.theme.MobError
import com.example.ui.theme.MobErrorContainer
import com.example.ui.theme.MobEyebrowLavender
import com.example.ui.theme.MobInkOnAccent
import com.example.ui.theme.MobNavIndicator
import com.example.ui.theme.MobSurface
import com.example.ui.theme.MobTextMuted
import com.example.ui.theme.MobTextPrimary
import com.example.ui.theme.MobTextSecondary
import com.example.ui.theme.MobWarning
import com.example.ui.theme.MobWarningContainer
import com.example.viewmodel.PersonalVoiceUiState
import kotlinx.coroutines.flow.StateFlow

@Composable
fun FloatingMobAssistantOverlay(
    floatingState: FloatingAssistantUiState,
    preferences: UserPreferences,
    authState: MobAuthState,
    personalVoiceState: PersonalVoiceUiState,
    overlayState: InteractionOverlayState,
    speechState: SpeechState,
    voiceOutputState: VoiceOutputState,
    isSending: Boolean,
    errorMessage: String?,
    micPermissionDeniedBanner: Boolean,
    hasMicPermission: Boolean,
    latestAssistantReply: String?,
    bottomClearance: Dp,
    voiceRmsFlow: StateFlow<Float>?,
    onExpand: () -> Unit,
    onCollapse: () -> Unit,
    onDismiss: () -> Unit,
    onToggleMicMute: () -> Unit,
    onToggleAudioOutput: () -> Unit,
    onOpenSettings: () -> Unit,
    onCloseSettings: () -> Unit,
    onOpenMicPicker: () -> Unit,
    onCloseMicPicker: () -> Unit,
    onSelectMicDevice: (Int?) -> Unit,
    onOpenVoicePicker: () -> Unit,
    onCloseVoicePicker: () -> Unit,
    onSelectListeningMode: (FloatingListeningMode) -> Unit,
    onSelectVoice: (VoiceProfile) -> Unit,
    onResetDefaultVoice: () -> Unit,
    onLoadVoiceCatalog: () -> Unit,
    onOpenPersonalVoiceSetup: () -> Unit,
    onTalkOrResume: () -> Unit,
    onFinishListening: () -> Unit,
    onInterruptSpeaking: () -> Unit,
    onCancelThinking: () -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (floatingState.isDismissed) return

    val activeError = speechState.errorMessage
        ?: (if (micPermissionDeniedBanner) stringResource(R.string.mic_permission_needed) else null)
        ?: (if (floatingState.floatingSessionActive) errorMessage else null)

    val phase = remember(
        overlayState,
        speechState.isListening,
        speechState.isAvailable,
        isSending,
        voiceOutputState.isSpeaking,
        activeError,
        floatingState.floatingSessionActive
    ) {
        when {
            activeError != null || (floatingState.floatingSessionActive && !speechState.isAvailable) -> {
                FloatingAssistantPhase.ERROR
            }
            overlayState == InteractionOverlayState.LISTENING || speechState.isListening -> {
                FloatingAssistantPhase.LISTENING
            }
            overlayState == InteractionOverlayState.THINKING || (isSending && floatingState.floatingSessionActive) -> {
                FloatingAssistantPhase.THINKING
            }
            voiceOutputState.isSpeaking -> FloatingAssistantPhase.SPEAKING
            else -> FloatingAssistantPhase.IDLE
        }
    }

    val activeVoiceName = remember(preferences.selectedVoiceName, preferences.selectedVoiceId, authState.isSignedIn) {
        if (authState.isSignedIn && preferences.selectedVoiceId.isNotBlank()) {
            preferences.selectedVoiceName.ifBlank { preferences.selectedVoiceId }
        } else {
            null
        }
    } ?: stringResource(R.string.voice_default_label)

    val activeMicOption = remember(floatingState.selectedInputDeviceId, floatingState.availableInputDevices) {
        floatingState.availableInputDevices.firstOrNull { it.deviceId == floatingState.selectedInputDeviceId }
            ?: floatingState.availableInputDevices.firstOrNull()
    }

    val borderWidth = if (preferences.highContrastBorders) 1.5.dp else 1.dp
    val borderColor = if (preferences.highContrastBorders) MobBorderStrong else MobDivider
    val hasModalOpen = floatingState.isExpanded ||
        floatingState.isSettingsOpen ||
        floatingState.isMicPickerOpen ||
        floatingState.isVoicePickerOpen

    val showScrim = hasModalOpen || phase != FloatingAssistantPhase.IDLE

    BackHandler(enabled = hasModalOpen) {
        when {
            floatingState.isMicPickerOpen -> onCloseMicPicker()
            floatingState.isVoicePickerOpen -> onCloseVoicePicker()
            floatingState.isSettingsOpen -> onCloseSettings()
            floatingState.isExpanded -> onCollapse()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        if (showScrim && hasModalOpen) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MobBackgroundBlack.copy(alpha = 0.56f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        when {
                            floatingState.isMicPickerOpen -> onCloseMicPicker()
                            floatingState.isVoicePickerOpen -> onCloseVoicePicker()
                            floatingState.isSettingsOpen -> onCloseSettings()
                            floatingState.isExpanded -> onCollapse()
                        }
                    }
            )
        }

        val alignment = if (hasModalOpen || phase != FloatingAssistantPhase.IDLE) {
            Alignment.BottomCenter
        } else {
            Alignment.BottomEnd
        }

        val horizontalPad = if (hasModalOpen || phase != FloatingAssistantPhase.IDLE) 16.dp else 16.dp
        val effectiveBottomPad = if (hasModalOpen) 16.dp else bottomClearance

        Box(
            modifier = Modifier
                .align(alignment)
                .navigationBarsPadding()
                .padding(start = horizontalPad, end = horizontalPad, bottom = effectiveBottomPad)
        ) {
            when {
                floatingState.isMicPickerOpen -> {
                    FloatingMicrophoneChoicesOverlay(
                        devices = floatingState.availableInputDevices,
                        selectedDeviceId = floatingState.selectedInputDeviceId,
                        borderWidth = borderWidth,
                        borderColor = borderColor,
                        onSelectDevice = onSelectMicDevice,
                        onClose = onCloseMicPicker
                    )
                }
                floatingState.isVoicePickerOpen -> {
                    FloatingVoiceChoicesOverlay(
                        preferences = preferences,
                        authState = authState,
                        personalVoiceState = personalVoiceState,
                        borderWidth = borderWidth,
                        borderColor = borderColor,
                        onSelectDefault = onResetDefaultVoice,
                        onSelectVoice = onSelectVoice,
                        onLoadVoices = onLoadVoiceCatalog,
                        onOpenPersonalVoiceSetup = onOpenPersonalVoiceSetup,
                        onClose = onCloseVoicePicker
                    )
                }
                floatingState.isSettingsOpen -> {
                    FloatingAssistantSettingsSheet(
                        activeMicLabel = activeMicOption?.title
                            ?: stringResource(R.string.floating_mic_phone_default),
                        activeVoiceLabel = activeVoiceName,
                        listeningMode = floatingState.listeningMode,
                        hasMicPermission = hasMicPermission,
                        borderWidth = borderWidth,
                        borderColor = borderColor,
                        onOpenMicPicker = onOpenMicPicker,
                        onOpenVoicePicker = onOpenVoicePicker,
                        onSelectListeningMode = onSelectListeningMode,
                        onClose = onCloseSettings
                    )
                }
                floatingState.isExpanded -> {
                    FloatingAssistantExpandedCard(
                        phase = phase,
                        isMicMuted = floatingState.isMicMuted,
                        isAudioEnabled = preferences.ttsEnabled,
                        listeningMode = floatingState.listeningMode,
                        activeVoiceName = activeVoiceName,
                        hasMicPermission = hasMicPermission,
                        errorMessage = activeError,
                        borderWidth = borderWidth,
                        borderColor = borderColor,
                        onCollapse = onCollapse,
                        onDismiss = onDismiss,
                        onToggleMicMute = onToggleMicMute,
                        onToggleAudioOutput = onToggleAudioOutput,
                        onOpenSettings = onOpenSettings,
                        onOpenVoicePicker = onOpenVoicePicker,
                        onPrimaryAction = {
                            when (phase) {
                                FloatingAssistantPhase.LISTENING -> onFinishListening()
                                FloatingAssistantPhase.SPEAKING -> onInterruptSpeaking()
                                FloatingAssistantPhase.THINKING -> onCancelThinking()
                                FloatingAssistantPhase.IDLE,
                                FloatingAssistantPhase.ERROR -> onTalkOrResume()
                            }
                        }
                    )
                }
                else -> {
                    FloatingAssistantCompactCluster(
                        phase = phase,
                        speechState = speechState,
                        lastSpokenQuery = floatingState.lastSpokenQuery,
                        latestAssistantReply = latestAssistantReply,
                        errorMessage = activeError ?: if (!speechState.isAvailable) {
                            stringResource(R.string.speech_unavailable)
                        } else {
                            null
                        },
                        isMicMuted = floatingState.isMicMuted,
                        hasMicPermission = hasMicPermission,
                        borderWidth = borderWidth,
                        borderColor = borderColor,
                        voiceRmsFlow = voiceRmsFlow,
                        onExpand = onExpand,
                        onFinishListening = onFinishListening,
                        onInterruptSpeaking = onInterruptSpeaking,
                        onCancelThinking = onCancelThinking,
                        onRetryOrGrantMic = onTalkOrResume,
                        onDismissError = onDismissError
                    )
                }
            }
        }
    }
}

@Composable
private fun FloatingAssistantCompactCluster(
    phase: FloatingAssistantPhase,
    speechState: SpeechState,
    lastSpokenQuery: String,
    latestAssistantReply: String?,
    errorMessage: String?,
    isMicMuted: Boolean,
    hasMicPermission: Boolean,
    borderWidth: Dp,
    borderColor: DpColor,
    voiceRmsFlow: StateFlow<Float>?,
    onExpand: () -> Unit,
    onFinishListening: () -> Unit,
    onInterruptSpeaking: () -> Unit,
    onCancelThinking: () -> Unit,
    onRetryOrGrantMic: () -> Unit,
    onDismissError: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.widthIn(max = 420.dp)
    ) {
        when (phase) {
            FloatingAssistantPhase.IDLE -> {
                Row(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 48.dp)
                        .clip(CircleShape)
                        .background(MobSurface)
                        .border(borderWidth, borderColor, CircleShape)
                        .clickable(onClick = onExpand)
                        .padding(start = 10.dp, end = 16.dp, top = 7.dp, bottom = 7.dp)
                        .testTag("floating_assistant_compact_pill"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MobLogo(height = 28.dp)
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = MobTextPrimary
                    )
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    isMicMuted || !hasMicPermission -> MobWarning
                                    else -> MobAccentLavender
                                }
                            )
                    )
                }
            }

            FloatingAssistantPhase.LISTENING -> {
                if (speechState.partialText.isNotBlank()) {
                    FloatingContextCard(
                        speakerLabel = stringResource(R.string.floating_you_label),
                        bodyText = speechState.partialText,
                        borderWidth = borderWidth,
                        borderColor = borderColor,
                        testTag = "floating_listening_context_card"
                    )
                }

                Text(
                    text = stringResource(R.string.floating_mic_active_banner),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.5.sp,
                        letterSpacing = 1.0.sp
                    ),
                    color = MobTextMuted
                )

                val rms = if (voiceRmsFlow != null) {
                    voiceRmsFlow.collectAsStateWithLifecycle().value
                } else {
                    speechState.rmsNormalized
                }

                Row(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 56.dp)
                        .clip(CircleShape)
                        .background(MobSurface)
                        .border(borderWidth, borderColor, CircleShape)
                        .clickable(onClick = onFinishListening)
                        .padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)
                        .testTag("floating_listening_pill"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    MobLogo(height = 30.dp)
                    Column(verticalArrangement = Arrangement.Center) {
                        Text(
                            text = stringResource(R.string.floating_listening_short),
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = MobTextPrimary
                        )
                        Text(
                            text = stringResource(R.string.floating_listening_sub),
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = MobTextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    MobCompactWaveform(
                        color = MobAccentLavender,
                        isActive = true,
                        rmsNormalized = rms,
                        maxBarHeight = 22.dp
                    )
                }
            }

            FloatingAssistantPhase.THINKING -> {
                if (lastSpokenQuery.isNotBlank()) {
                    FloatingContextCard(
                        speakerLabel = stringResource(R.string.floating_you_label),
                        bodyText = lastSpokenQuery,
                        borderWidth = borderWidth,
                        borderColor = borderColor,
                        testTag = "floating_thinking_context_card"
                    )
                }

                Text(
                    text = stringResource(R.string.floating_preparing_banner),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.5.sp,
                        letterSpacing = 1.0.sp
                    ),
                    color = MobTextMuted
                )

                Row(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 56.dp)
                        .clip(CircleShape)
                        .background(MobSurface)
                        .border(borderWidth, borderColor, CircleShape)
                        .clickable(onClick = onCancelThinking)
                        .padding(start = 12.dp, end = 18.dp, top = 8.dp, bottom = 8.dp)
                        .testTag("floating_thinking_pill"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    MobLogo(height = 30.dp)
                    Column(verticalArrangement = Arrangement.Center) {
                        Text(
                            text = stringResource(R.string.floating_thinking_short),
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = MobTextPrimary
                        )
                        Text(
                            text = stringResource(R.string.floating_thinking_sub),
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = MobTextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    ThinkingDotsIndicator()
                }
            }

            FloatingAssistantPhase.SPEAKING -> {
                if (!latestAssistantReply.isNullOrBlank()) {
                    FloatingContextCard(
                        speakerLabel = stringResource(R.string.app_name),
                        bodyText = latestAssistantReply,
                        borderWidth = borderWidth,
                        borderColor = borderColor,
                        testTag = "floating_speaking_context_card"
                    )
                }

                Text(
                    text = stringResource(R.string.floating_speaking_banner),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.5.sp,
                        letterSpacing = 1.0.sp
                    ),
                    color = MobTextMuted
                )

                Row(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 56.dp)
                        .clip(CircleShape)
                        .background(MobSurface)
                        .border(borderWidth, borderColor, CircleShape)
                        .clickable(onClick = onInterruptSpeaking)
                        .padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)
                        .testTag("floating_speaking_pill"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    MobLogo(height = 30.dp)
                    Column(verticalArrangement = Arrangement.Center) {
                        Text(
                            text = stringResource(R.string.floating_speaking_short),
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = MobTextPrimary
                        )
                        Text(
                            text = stringResource(R.string.floating_interrupt_cta),
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = MobTextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    MobCompactWaveform(
                        color = MobAccentCyan,
                        isActive = true,
                        maxBarHeight = 22.dp
                    )
                }
            }

            FloatingAssistantPhase.ERROR -> {
                if (!errorMessage.isNullOrBlank()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(MobErrorContainer)
                            .border(borderWidth, MobError.copy(alpha = 0.55f), RoundedCornerShape(20.dp))
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                            .testTag("floating_error_context_card"),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.floating_error_banner),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.5.sp,
                                letterSpacing = 0.8.sp
                            ),
                            color = MobError
                        )
                        Text(
                            text = errorMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MobTextPrimary
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = onRetryOrGrantMic,
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Text(
                                    text = if (!hasMicPermission) {
                                        stringResource(R.string.floating_allow_mic_cta)
                                    } else {
                                        stringResource(R.string.retry_action)
                                    },
                                    color = MobAccentLavender
                                )
                            }
                            TextButton(
                                onClick = onDismissError,
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Text(
                                    text = stringResource(R.string.dismiss_action),
                                    color = MobTextSecondary
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 52.dp)
                        .clip(CircleShape)
                        .background(MobSurface)
                        .border(borderWidth, MobError.copy(alpha = 0.55f), CircleShape)
                        .clickable(onClick = onExpand)
                        .padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)
                        .testTag("floating_error_pill"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MobLogo(height = 28.dp)
                    Text(
                        text = stringResource(R.string.floating_error_short),
                        style = MaterialTheme.typography.titleSmall,
                        color = MobTextPrimary
                    )
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(MobError)
                    )
                }
            }
        }
    }
}

private typealias DpColor = Color

@Composable
private fun FloatingContextCard(
    speakerLabel: String,
    bodyText: String,
    borderWidth: Dp,
    borderColor: Color,
    testTag: String
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MobSurface)
            .border(borderWidth, borderColor, RoundedCornerShape(20.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag(testTag),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = speakerLabel,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.8.sp
            ),
            color = MobEyebrowLavender
        )
        Text(
            text = bodyText,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 15.sp,
                lineHeight = 22.sp
            ),
            color = MobTextPrimary,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun FloatingAssistantExpandedCard(
    phase: FloatingAssistantPhase,
    isMicMuted: Boolean,
    isAudioEnabled: Boolean,
    listeningMode: FloatingListeningMode,
    activeVoiceName: String,
    hasMicPermission: Boolean,
    errorMessage: String?,
    borderWidth: Dp,
    borderColor: Color,
    onCollapse: () -> Unit,
    onDismiss: () -> Unit,
    onToggleMicMute: () -> Unit,
    onToggleAudioOutput: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenVoicePicker: () -> Unit,
    onPrimaryAction: () -> Unit
) {
    val cardShape = RoundedCornerShape(28.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 420.dp)
            .clip(cardShape)
            .background(MobSurface)
            .border(borderWidth, borderColor, cardShape)
            .padding(20.dp)
            .testTag("floating_assistant_expanded_card"),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Header: MOB logo + title + subtitle + collapse + dismiss
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f)
            ) {
                MobLogo(height = 36.dp)
                Column {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = MobTextPrimary
                    )
                    Text(
                        text = when {
                            !hasMicPermission -> stringResource(R.string.settings_perm_not_granted)
                            isMicMuted -> stringResource(R.string.floating_mic_muted_subtitle)
                            phase == FloatingAssistantPhase.LISTENING -> stringResource(R.string.floating_listening_short)
                            phase == FloatingAssistantPhase.THINKING -> stringResource(R.string.floating_thinking_short)
                            phase == FloatingAssistantPhase.SPEAKING -> stringResource(R.string.floating_speaking_short)
                            else -> stringResource(R.string.floating_ready_subtitle)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (!hasMicPermission || isMicMuted) MobWarning else MobTextSecondary
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onCollapse,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(48.dp)
                        .testTag("floating_collapse_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.cd_floating_collapse),
                        tint = MobTextPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(48.dp)
                        .testTag("floating_dismiss_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.cd_floating_dismiss),
                        tint = MobTextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        // 3 control tiles: Mic on/off, Audio on/off, Settings
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FloatingControlTile(
                icon = if (isMicMuted) Icons.Outlined.MicOff else Icons.Outlined.Mic,
                label = stringResource(
                    if (isMicMuted) R.string.floating_mic_off else R.string.floating_mic_on
                ),
                highlightedWarning = isMicMuted || !hasMicPermission,
                borderWidth = borderWidth,
                onClick = onToggleMicMute,
                modifier = Modifier
                    .weight(1f)
                    .testTag("floating_mic_toggle_tile")
            )
            FloatingControlTile(
                icon = if (isAudioEnabled) {
                    Icons.AutoMirrored.Rounded.VolumeUp
                } else {
                    Icons.AutoMirrored.Rounded.VolumeOff
                },
                label = stringResource(
                    if (isAudioEnabled) R.string.floating_audio_on else R.string.floating_audio_off
                ),
                highlightedWarning = false,
                borderWidth = borderWidth,
                onClick = onToggleAudioOutput,
                modifier = Modifier
                    .weight(1f)
                    .testTag("floating_audio_toggle_tile")
            )
            FloatingControlTile(
                icon = Icons.Outlined.Settings,
                label = stringResource(R.string.floating_settings_label),
                highlightedWarning = false,
                borderWidth = borderWidth,
                onClick = onOpenSettings,
                modifier = Modifier
                    .weight(1f)
                    .testTag("floating_settings_tile")
            )
        }

        // Honest permission / hardware / mode status notice
        AnimatedVisibility(
            visible = !errorMessage.isNullOrBlank() ||
                listeningMode != FloatingListeningMode.TAP_TO_TALK ||
                !hasMicPermission,
            enter = fadeIn() + slideInVertically { it / 4 },
            exit = fadeOut() + slideOutVertically { it / 4 }
        ) {
            val isError = !errorMessage.isNullOrBlank()
            val noticeText = when {
                !errorMessage.isNullOrBlank() -> errorMessage
                !hasMicPermission -> stringResource(R.string.mic_permission_needed)
                listeningMode == FloatingListeningMode.WAKE_PHRASE -> stringResource(
                    R.string.floating_wake_limitation_note
                )
                listeningMode == FloatingListeningMode.CONTINUOUS -> stringResource(
                    R.string.floating_continuous_note
                )
                else -> ""
            }
            if (noticeText.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (isError) MobErrorContainer else MobWarningContainer)
                        .border(
                            width = 1.dp,
                            color = (if (isError) MobError else MobWarning).copy(alpha = 0.45f),
                            shape = RoundedCornerShape(14.dp)
                        )
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .testTag("floating_status_limitation_banner")
                ) {
                    Text(
                        text = noticeText,
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 17.sp),
                        color = if (isError) MobError else MobWarning
                    )
                }
            }
        }

        // Primary Talk CTA pill matching Controls.png
        val ctaLabel = when {
            phase == FloatingAssistantPhase.LISTENING -> stringResource(R.string.floating_finish_send_cta)
            phase == FloatingAssistantPhase.SPEAKING -> stringResource(R.string.floating_interrupt_cta)
            phase == FloatingAssistantPhase.THINKING -> stringResource(R.string.cancel_action)
            !hasMicPermission -> stringResource(R.string.floating_allow_mic_cta)
            else -> stringResource(R.string.floating_talk_cta)
        }
        Button(
            onClick = onPrimaryAction,
            shape = RoundedCornerShape(999.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MobAccentLavender,
                contentColor = MobInkOnAccent
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 50.dp)
                .minimumInteractiveComponentSize()
                .testTag("floating_primary_talk_button")
        ) {
            Text(
                text = ctaLabel,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium
                )
            )
        }

        // Footer row: Personal Voice | <activeVoiceName>
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClick = onOpenVoicePicker)
                .padding(horizontal = 4.dp, vertical = 6.dp)
                .testTag("floating_personal_voice_footer"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.floating_personal_voice_label),
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                color = MobTextSecondary
            )
            Text(
                text = activeVoiceName,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = MobAccentLavender,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun FloatingControlTile(
    icon: ImageVector,
    label: String,
    highlightedWarning: Boolean,
    borderWidth: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(18.dp)
    val bgColor = if (highlightedWarning) MobWarningContainer else MobElevatedSurface
    val tileBorder = if (highlightedWarning) MobWarning.copy(alpha = 0.55f) else MobDivider
    val iconColor = if (highlightedWarning) MobWarning else MobTextPrimary

    Column(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 76.dp)
            .clip(shape)
            .background(bgColor)
            .border(borderWidth, tileBorder, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = iconColor,
            modifier = Modifier.size(21.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium
            ),
            color = if (highlightedWarning) MobWarning else MobTextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
