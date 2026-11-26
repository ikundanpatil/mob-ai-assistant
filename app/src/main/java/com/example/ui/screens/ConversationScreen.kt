package com.example.ui.screens

import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.ChatMessage
import com.example.model.DeviceAction
import com.example.services.VoiceOutputState
import com.example.ui.components.MessageBubble
import com.example.ui.components.MobBrandWaveform
import com.example.ui.components.MobLogo
import com.example.ui.components.NoticeCard
import com.example.ui.components.ThinkingDotsIndicator
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobBorderStrong
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobElevatedSurface
import com.example.ui.theme.MobInkOnAccent
import com.example.ui.theme.MobNavIndicator
import com.example.ui.theme.MobSurface
import com.example.ui.theme.MobTextMuted
import com.example.ui.theme.MobTextPrimary
import com.example.ui.theme.MobTextSecondary
import java.text.DateFormat
import java.util.Date

@Composable
fun ConversationScreen(
    messages: List<ChatMessage>,
    streamingMessage: ChatMessage? = null,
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
    onContinueByVoice: () -> Unit,
    onNewChat: () -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
    onGoHome: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onGoHome)

    val listState = rememberLazyListState()
    val borderWidth = if (highContrastBorders) 1.5.dp else 1.dp
    val borderColor = if (highContrastBorders) MobBorderStrong else MobDivider
    var pendingConfirmationAction by remember { mutableStateOf<DeviceAction?>(null) }

    val activeStreamingMessage = remember(streamingMessage, messages) {
        streamingMessage?.takeIf { streamMsg ->
            streamMsg.content.isNotEmpty() && messages.none { it.id == streamMsg.id }
        }
    }
    val hasStreamingOrSending = activeStreamingMessage != null || isSending
    val streamingContentLength = activeStreamingMessage?.content?.length ?: 0

    LaunchedEffect(messages.size, hasStreamingOrSending, streamingContentLength) {
        if (messages.isNotEmpty() || hasStreamingOrSending) {
            val totalItems = 1 + messages.size + if (hasStreamingOrSending) 2 else 0
            val targetIndex = (totalItems - 1).coerceAtLeast(0)
            val layoutInfo = listState.layoutInfo
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val nearBottom = layoutInfo.totalItemsCount == 0 || lastVisible >= (layoutInfo.totalItemsCount - 3)
            if (activeStreamingMessage != null && streamingContentLength > 0) {
                if (nearBottom) {
                    listState.scrollToItem(targetIndex)
                }
            } else {
                listState.animateScrollToItem(targetIndex)
            }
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
            // Header row: "Let's talk." + circular "+" New Chat button matching Chat.png
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.chat_empty_title),
                        style = MaterialTheme.typography.displaySmall.copy(
                            fontSize = 30.sp,
                            lineHeight = 36.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = MobTextPrimary,
                        modifier = Modifier
                            .semantics { heading() }
                            .testTag("chat_header_title")
                    )
                    if (isEphemeralSession) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = stringResource(R.string.ephemeral_session_badge),
                            style = MaterialTheme.typography.labelMedium,
                            color = MobTextSecondary
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onNewChat)
                        .testTag("navbar_new_chat_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(MobSurface)
                            .border(borderWidth, borderColor, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = stringResource(R.string.new_chat_short),
                            tint = MobTextPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            if (voiceOutputState.isSpeaking) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 6.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(MobNavIndicator)
                        .border(borderWidth, MobAccentLavender.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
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
                        shape = RoundedCornerShape(999.dp),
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
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)
                )
            }

            if (!voiceOutputState.errorMessage.isNullOrBlank()) {
                NoticeCard(
                    text = voiceOutputState.errorMessage,
                    isError = true,
                    isWarning = false,
                    actionLabel = stringResource(R.string.dismiss_action),
                    onAction = onDismissVoiceNotice,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)
                )
            }

            if (messages.isEmpty() && !hasStreamingOrSending) {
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
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(24.dp))
                                .background(MobSurface)
                                .border(borderWidth, borderColor, RoundedCornerShape(24.dp))
                                .clickable(onClick = onStartVoice)
                                .padding(horizontal = 28.dp, vertical = 20.dp)
                                .testTag("chat_empty_voice_button"),
                            contentAlignment = Alignment.Center
                        ) {
                            MobBrandWaveform(
                                barWidth = 7.dp,
                                maxBarHeight = 46.dp,
                                barSpacing = 6.dp
                            )
                        }

                        Spacer(modifier = Modifier.height(20.dp))

                        Text(
                            text = stringResource(R.string.conversation_empty_title),
                            style = MaterialTheme.typography.headlineSmall.copy(
                                fontWeight = FontWeight.Medium
                            ),
                            color = MobTextPrimary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.testTag("chat_empty_title")
                        )

                        Spacer(modifier = Modifier.height(6.dp))

                        Text(
                            text = stringResource(R.string.chat_empty_subtitle),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MobTextSecondary,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                val sessionTimeLabel = remember(messages.firstOrNull()?.timestamp) {
                    val ts = messages.firstOrNull()?.timestamp ?: System.currentTimeMillis()
                    val timeFmt = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ts))
                    "TODAY, $timeFmt".uppercase()
                }

                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("conversation_list"),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    item(key = "session_timestamp_header") {
                        Text(
                            text = sessionTimeLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 11.sp,
                                letterSpacing = 0.8.sp
                            ),
                            color = MobTextMuted,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                        )
                    }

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

                    if (activeStreamingMessage != null) {
                        item(key = activeStreamingMessage.id) {
                            MessageBubble(
                                message = activeStreamingMessage,
                                isSpeaking = false,
                                highContrastBorders = highContrastBorders,
                                onRepeatOrSpeakClick = onRepeatOrSpeakClick,
                                onStopSpeakingClick = onStopSpeakingClick,
                                onDeviceActionClick = {},
                                isStreaming = true
                            )
                        }
                    } else if (isSending) {
                        item(key = "mob_typing_indicator") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                MobLogo(
                                    height = 24.dp,
                                    contentDescription = stringResource(R.string.cd_mob_avatar),
                                    modifier = Modifier.padding(end = 10.dp)
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(MobSurface)
                                        .border(borderWidth, borderColor, RoundedCornerShape(20.dp))
                                        .padding(horizontal = 18.dp, vertical = 14.dp)
                                        .testTag("mob_typing_indicator")
                                ) {
                                    ThinkingDotsIndicator()
                                }
                            }
                        }
                    }

                    if (hasStreamingOrSending) {
                        item(key = "streaming_bottom_anchor") {
                            Spacer(modifier = Modifier.height(1.dp))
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
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp)
                )
            }

            // "Continue by voice" action link matching Chat.png
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(onClick = onContinueByVoice)
                        .padding(horizontal = 6.dp, vertical = 8.dp)
                        .testTag("chat_continue_by_voice_button"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = MobTextPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.chat_continue_by_voice),
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        color = MobAccentLavender
                    )
                }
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
