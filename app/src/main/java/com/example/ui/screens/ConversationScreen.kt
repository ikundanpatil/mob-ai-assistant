package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.ChatMessage
import com.example.model.DeviceAction
import com.example.services.VoiceOutputState
import com.example.ui.components.MessageBubble
import com.example.ui.components.MobLogo
import com.example.ui.components.NoticeCard
import com.example.ui.components.ThinkingDotsIndicator
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobElevatedSurface
import com.example.ui.theme.MobSurface
import com.example.ui.theme.MobTextPrimary
import com.example.ui.theme.MobTextSecondary

@Composable
fun ConversationScreen(
    messages: List<ChatMessage>,
    isSending: Boolean,
    isEphemeralSession: Boolean,
    voiceOutputState: VoiceOutputState,
    errorMessage: String?,
    hasRetryablePrompt: Boolean,
    highContrastBorders: Boolean,
    onRepeatOrSpeakClick: (String, String) -> Unit,
    onStopSpeakingClick: () -> Unit,
    onDismissVoiceNotice: () -> Unit,
    onExecuteDeviceAction: (DeviceAction) -> Unit,
    onStartVoice: () -> Unit,
    onNewChat: () -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
    onGoHome: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onGoHome)

    val listState = rememberLazyListState()
    val borderWidth = if (highContrastBorders) 1.5.dp else 1.dp
    var pendingConfirmationAction by remember { mutableStateOf<DeviceAction?>(null) }

    LaunchedEffect(messages.size, isSending) {
        val targetIndex = (messages.size + if (isSending) 1 else 0) - 1
        if (targetIndex >= 0) {
            listState.animateScrollToItem(targetIndex)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MobBackgroundBlack),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp)
        ) {
            if (messages.isNotEmpty() || isSending) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isEphemeralSession) {
                        Text(
                            text = stringResource(R.string.ephemeral_session_badge),
                            style = MaterialTheme.typography.labelMedium,
                            color = MobTextSecondary,
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }

                    OutlinedButton(
                        onClick = onNewChat,
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(borderWidth, MobDivider),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MobTextPrimary),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("navbar_new_chat_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AddComment,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.new_chat_short),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            } else if (isEphemeralSession) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.ephemeral_conversation_note),
                        style = MaterialTheme.typography.labelMedium,
                        color = MobTextSecondary,
                        textAlign = TextAlign.Center
                    )
                }
            }

            if (voiceOutputState.isSpeaking) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(MobElevatedSurface)
                        .border(borderWidth, MobDivider, RoundedCornerShape(20.dp))
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .testTag("speaking_status_banner"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(Color.White)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = stringResource(R.string.speaking_status_title),
                                style = MaterialTheme.typography.labelLarge,
                                color = MobTextPrimary
                            )
                            Text(
                                text = voiceOutputState.activeEngineLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = MobTextSecondary
                            )
                        }
                    }

                    Button(
                        onClick = onStopSpeakingClick,
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.White,
                            contentColor = MobBackgroundBlack
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("banner_stop_speaking_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Stop,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.stop_action),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }

            if (!voiceOutputState.statusNotice.isNullOrBlank()) {
                NoticeCard(
                    text = voiceOutputState.statusNotice,
                    isError = false,
                    isWarning = true,
                    actionLabel = stringResource(R.string.dismiss_action),
                    onAction = onDismissVoiceNotice,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                )
            }

            if (!voiceOutputState.errorMessage.isNullOrBlank()) {
                NoticeCard(
                    text = voiceOutputState.errorMessage,
                    isError = true,
                    isWarning = false,
                    actionLabel = stringResource(R.string.dismiss_action),
                    onAction = onDismissVoiceNotice,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                )
            }

            if (messages.isEmpty() && !isSending) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(76.dp)
                                .clip(CircleShape)
                                .background(MobSurface)
                                .let { base ->
                                    if (highContrastBorders) base.border(1.5.dp, MobDivider, CircleShape) else base
                                }
                                .clickable(onClick = onStartVoice)
                                .testTag("chat_empty_voice_button"),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = stringResource(R.string.cd_mic_button),
                                tint = MobTextPrimary,
                                modifier = Modifier.size(32.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(22.dp))

                        Text(
                            text = stringResource(R.string.chat_empty_title),
                            style = MaterialTheme.typography.headlineLarge.copy(
                                fontSize = 28.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = MobTextPrimary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.testTag("chat_empty_title")
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Text(
                            text = stringResource(R.string.chat_empty_subtitle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MobTextSecondary,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("conversation_list"),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    items(items = messages, key = { it.id }) { msg ->
                        val isThisMessageSpeaking = voiceOutputState.isSpeaking &&
                            voiceOutputState.speakingMessageId == msg.id
                        MessageBubble(
                            message = msg,
                            isSpeaking = isThisMessageSpeaking,
                            highContrastBorders = highContrastBorders,
                            onRepeatOrSpeakClick = onRepeatOrSpeakClick,
                            onStopSpeakingClick = onStopSpeakingClick,
                            onDeviceActionClick = { action ->
                                if (action.requiresConfirmation) {
                                    pendingConfirmationAction = action
                                } else {
                                    onExecuteDeviceAction(action)
                                }
                            }
                        )
                    }

                    if (isSending) {
                        item(key = "mob_typing_indicator") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Bottom
                            ) {
                                MobLogo(
                                    height = 28.dp,
                                    contentDescription = stringResource(R.string.cd_mob_avatar),
                                    modifier = Modifier.padding(end = 10.dp, bottom = 2.dp)
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(22.dp))
                                        .background(MobSurface)
                                        .border(borderWidth, MobDivider, RoundedCornerShape(22.dp))
                                        .padding(horizontal = 18.dp, vertical = 14.dp)
                                ) {
                                    ThinkingDotsIndicator()
                                }
                            }
                        }
                    }
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                NoticeCard(
                    text = errorMessage,
                    isError = true,
                    isWarning = false,
                    actionLabel = if (hasRetryablePrompt) {
                        stringResource(R.string.retry_action)
                    } else {
                        stringResource(R.string.dismiss_action)
                    },
                    onAction = if (hasRetryablePrompt) onRetry else onDismissError,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )
            }
        }
    }

    pendingConfirmationAction?.let { action ->
        AlertDialog(
            onDismissRequest = { pendingConfirmationAction = null },
            containerColor = MobSurface,
            titleContentColor = MobTextPrimary,
            textContentColor = MobTextSecondary,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    text = stringResource(R.string.confirm_action_title),
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.confirm_action_body, action.label),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MobTextPrimary
                    )
                    if (action.payload.isNotBlank()) {
                        Text(
                            text = action.payload,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MobAccentLavender
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingConfirmationAction = null
                        onExecuteDeviceAction(action)
                    },
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = MobBackgroundBlack
                    ),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("confirm_action_button")
                ) {
                    Text(
                        text = action.label,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingConfirmationAction = null },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("cancel_action_button")
                ) {
                    Text(
                        text = stringResource(R.string.cancel_action),
                        style = MaterialTheme.typography.labelLarge,
                        color = MobTextSecondary
                    )
                }
            },
            modifier = Modifier.testTag("confirm_device_action_dialog")
        )
    }
}
