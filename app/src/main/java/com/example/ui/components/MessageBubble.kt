package com.example.ui.components

import android.text.format.DateUtils
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.EventNote
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.ChatMessage
import com.example.model.DeviceAction
import com.example.model.DeviceActionType
import com.example.model.MessageSender
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobBorderStrong
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobInkOnAccent
import com.example.ui.theme.MobSurface
import com.example.ui.theme.MobTextMuted
import com.example.ui.theme.MobTextPrimary
import com.example.ui.theme.MobTextSecondary
import com.example.ui.theme.MobUserBubbleBg
import com.example.ui.theme.MobUserBubbleBorder

private val NUMBERED_STEP_REGEX = Regex("""^\s*(\d{1,2})[.)]?\s+(.+)$""")

@Composable
fun MessageBubble(
    message: ChatMessage,
    isSpeaking: Boolean,
    highContrastBorders: Boolean,
    onRepeatOrSpeakClick: (String, String) -> Unit,
    onStopSpeakingClick: () -> Unit,
    onDeviceActionClick: (DeviceAction) -> Unit,
    modifier: Modifier = Modifier,
    isStreaming: Boolean = false
) {
    val isUser = message.sender == MessageSender.USER
    val borderWidth = if (highContrastBorders) 1.5.dp else 1.dp

    if (isUser) {
        Row(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            val bubbleShape = RoundedCornerShape(22.dp)
            Column(
                modifier = Modifier
                    .widthIn(max = 310.dp)
                    .clip(bubbleShape)
                    .background(MobUserBubbleBg)
                    .border(
                        width = borderWidth,
                        color = if (highContrastBorders) MobAccentLavender.copy(alpha = 0.7f) else MobUserBubbleBorder,
                        shape = bubbleShape
                    )
                    .padding(horizontal = 18.dp, vertical = 14.dp)
                    .testTag("user_message_bubble")
            ) {
                Text(
                    text = message.content,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MobTextPrimary
                )
            }
        }
    } else {
        val justNowLabel = stringResource(R.string.chat_just_now)
        val relativeTime = remember(message.timestamp, justNowLabel) {
            val diffMs = (System.currentTimeMillis() - message.timestamp).coerceAtLeast(0L)
            if (diffMs < 60_000L) {
                justNowLabel
            } else {
                DateUtils.getRelativeTimeSpanString(
                    message.timestamp,
                    System.currentTimeMillis(),
                    DateUtils.MINUTE_IN_MILLIS
                ).toString()
            }
        }
        val cardShape = RoundedCornerShape(20.dp)
        val borderColor = if (highContrastBorders) MobBorderStrong else MobDivider

        Column(
            modifier = modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.Start
        ) {
            // Header row: MOB logo + MOB + timestamp matching Chat.png
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 10.dp)
            ) {
                MobLogo(
                    height = 24.dp,
                    contentDescription = stringResource(R.string.cd_mob_avatar)
                )
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MobTextPrimary
                )
                Text(
                    text = relativeTime,
                    style = MaterialTheme.typography.bodySmall,
                    color = MobTextMuted
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp)
                    .clip(cardShape)
                    .background(MobSurface)
                    .border(borderWidth, borderColor, cardShape)
                    .padding(horizontal = 18.dp, vertical = 16.dp)
                    .testTag(if (isStreaming) "streaming_mob_message_bubble" else "mob_message_bubble")
            ) {
                FormattedAssistantMessageBody(content = message.content)

                if (isStreaming) {
                    Spacer(modifier = Modifier.height(10.dp))
                    ThinkingDotsIndicator(
                        modifier = Modifier.testTag("streaming_bubble_indicator")
                    )
                } else {
                    val action = message.action
                    if (action != null && action.type != DeviceActionType.NONE) {
                        Spacer(modifier = Modifier.height(14.dp))
                        Button(
                            onClick = { onDeviceActionClick(action) },
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MobAccentLavender,
                                contentColor = MobInkOnAccent
                            ),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("device_action_button")
                        ) {
                            val actionIcon = when (action.type) {
                                DeviceActionType.DIAL_PHONE -> Icons.Outlined.Call
                                DeviceActionType.SET_ALARM -> Icons.Outlined.Alarm
                                DeviceActionType.CREATE_REMINDER -> Icons.AutoMirrored.Outlined.EventNote
                                DeviceActionType.OPEN_MAPS -> Icons.Outlined.Place
                                DeviceActionType.NONE -> Icons.Outlined.Call
                            }
                            Icon(
                                imageVector = actionIcon,
                                contentDescription = null,
                                modifier = Modifier
                                    .padding(end = 8.dp)
                                    .size(18.dp)
                            )
                            Text(
                                text = action.label,
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isSpeaking) {
                            Button(
                                onClick = onStopSpeakingClick,
                                shape = RoundedCornerShape(999.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MobAccentLavender,
                                    contentColor = MobInkOnAccent
                                ),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("stop_speaking_button_${message.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Stop,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .padding(end = 6.dp)
                                        .size(16.dp)
                                )
                                Text(
                                    text = stringResource(R.string.stop_action),
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }

                        OutlinedButton(
                            onClick = { onRepeatOrSpeakClick(message.content, message.id) },
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MobTextSecondary
                            ),
                            border = BorderStroke(borderWidth, MobDivider),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("repeat_message_button_${message.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Replay,
                                contentDescription = stringResource(R.string.cd_speak_message),
                                modifier = Modifier
                                    .padding(end = 6.dp)
                                    .size(16.dp)
                            )
                            Text(
                                text = stringResource(R.string.repeat_action),
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FormattedAssistantMessageBody(content: String) {
    val lines = remember(content) { content.lines() }
    val hasSteps = remember(lines) {
        lines.count { NUMBERED_STEP_REGEX.matches(it.trim()) } >= 2
    }

    if (!hasSteps) {
        Text(
            text = content,
            style = MaterialTheme.typography.bodyLarge,
            color = MobTextPrimary
        )
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        lines.forEach { rawLine ->
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) return@forEach
            val stepMatch = NUMBERED_STEP_REGEX.matchEntire(trimmed)
            if (stepMatch != null) {
                val numValue = stepMatch.groupValues[1].toIntOrNull()
                val formattedNum = if (numValue != null) {
                    numValue.toString().padStart(2, '0')
                } else {
                    stepMatch.groupValues[1]
                }
                val stepText = stepMatch.groupValues[2].trim()
                Row(
                    verticalAlignment = Alignment.Top,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = formattedNum,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 13.sp,
                            fontFeatureSettings = "tnum"
                        ),
                        color = MobAccentLavender,
                        modifier = Modifier.width(30.dp)
                    )
                    Text(
                        text = stepText,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MobTextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                Text(
                    text = trimmed,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MobTextSecondary
                )
            }
        }
    }
}
