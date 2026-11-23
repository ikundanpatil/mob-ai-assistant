package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.ChatMessage
import com.example.model.DeviceAction
import com.example.model.DeviceActionType
import com.example.model.MessageSender
import com.example.ui.components.MobLogo
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobElevatedSurface
import com.example.ui.theme.MobSurface
import com.example.ui.theme.MobTextPrimary

@Composable
fun MessageBubble(
    message: ChatMessage,
    isSpeaking: Boolean,
    highContrastBorders: Boolean,
    onRepeatOrSpeakClick: (String, String) -> Unit,
    onStopSpeakingClick: () -> Unit,
    onDeviceActionClick: (DeviceAction) -> Unit,
    modifier: Modifier = Modifier
) {
    val isUser = message.sender == MessageSender.USER
    val borderWidth = if (highContrastBorders) 1.5.dp else 1.dp

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Bottom
    ) {
        if (!isUser) {
            MobLogo(
                height = 28.dp,
                contentDescription = stringResource(R.string.cd_mob_avatar),
                modifier = Modifier.padding(end = 10.dp, bottom = 4.dp)
            )
        }

        val bubbleShape = RoundedCornerShape(22.dp)
        val backgroundColor = if (isUser) MobElevatedSurface else MobSurface
        val borderColor = if (highContrastBorders) MobDivider else MobDivider.copy(alpha = 0.7f)

        Column(
            modifier = Modifier
                .widthIn(max = 320.dp)
                .clip(bubbleShape)
                .background(backgroundColor)
                .border(borderWidth, borderColor, bubbleShape)
                .padding(horizontal = 18.dp, vertical = 14.dp)
                .testTag(if (isUser) "user_message_bubble" else "mob_message_bubble")
        ) {
            Text(
                text = message.content,
                style = MaterialTheme.typography.bodyLarge,
                color = MobTextPrimary
            )

            if (!isUser) {
                val action = message.action
                if (action != null && action.type != DeviceActionType.NONE) {
                    Spacer(modifier = Modifier.height(14.dp))
                    Button(
                        onClick = { onDeviceActionClick(action) },
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.White,
                            contentColor = MobBackgroundBlack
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
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.White,
                                contentColor = MobBackgroundBlack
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
                                    .size(18.dp)
                            )
                            Text(
                                text = stringResource(R.string.stop_action),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = { onRepeatOrSpeakClick(message.content, message.id) },
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MobTextPrimary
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
                                .size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.repeat_action),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }
    }
}
