package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.outlined.ChatBubbleOutline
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.ChatMessage
import com.example.model.DeviceAction
import com.example.services.VoiceOutputState
import com.example.ui.components.MessageBubble
import com.example.ui.components.NoticeCard
import com.example.ui.components.ThinkingDotsIndicator
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobElevatedSurface
import com.example.ui.theme.MobInkOnAccent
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
            if (isEphemeralSession) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.ephemeral_conversation_note),
                        style = MaterialTheme.typography.labelMedium,
                        color = MobTextSecondary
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
                        .border(borderWidth, MobAccentLavender.copy(alpha = 0.55f), RoundedCornerShape(20.dp))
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
                                .background(MobAccentLavender)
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
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MobAccentLavender,
                            contentColor = MobInkOnAccent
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 460.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(MobSurface)
                            .border(borderWidth, MobDivider, RoundedCornerShape(24.dp))
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ChatBubbleOutline,
                            contentDescription = null,
                            tint = MobAccentLavender,
                            modifier = Modifier.size(32.dp)
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = stringResource(R.string.conversation_empty_title),
                            style = MaterialTheme.typography.titleLarge,
                            color = MobTextPrimary,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.conversation_empty_subtitle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MobTextSecondary,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(18.dp))
                        OutlinedButton(
                            onClick = onGoHome,
                            shape = RoundedCornerShape(18.dp),
                            border = androidx.compose.foundation.BorderStroke(borderWidth, MobDivider),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MobAccentLavender),
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Text(
                                text = stringResource(R.string.back_to_home_action),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("conversation_list"),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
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
                                Image(
                                    painter = painterResource(id = R.drawable.mob_orb),
                                    contentDescription = stringResource(R.string.cd_mob_avatar),
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .padding(end = 10.dp, bottom = 2.dp)
                                        .size(28.dp)
                                        .clip(CircleShape)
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
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MobAccentLavender,
                        contentColor = MobInkOnAccent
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
