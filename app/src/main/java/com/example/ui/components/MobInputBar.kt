package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.InteractionOverlayState
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobAccentViolet
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobElevatedSurface
import com.example.ui.theme.MobInkOnAccent
import com.example.ui.theme.MobSurface
import com.example.ui.theme.MobTextPrimary
import com.example.ui.theme.MobTextSecondary

@Composable
fun MobInputBar(
    overlayState: InteractionOverlayState,
    draftText: String,
    isSending: Boolean,
    micPermissionDenied: Boolean,
    highContrastBorders: Boolean,
    onDraftChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onMicClick: () -> Unit,
    onCancelClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isListening = overlayState == InteractionOverlayState.LISTENING
    val isThinking = overlayState == InteractionOverlayState.THINKING
    val showCancelButton = isListening || isThinking
    val inputEnabled = !isListening && !isThinking && !isSending
    val borderWidth = if (highContrastBorders) 1.5.dp else 1.dp

    Box(
        modifier = modifier
            .fillMaxWidth()
            .imePadding()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Pill input field on #222226 charcoal surface
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 56.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(MobSurface)
                    .border(borderWidth, MobDivider, RoundedCornerShape(20.dp))
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (isListening) {
                    Text(
                        text = stringResource(R.string.listening_input_placeholder),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MobTextSecondary
                    )
                } else {
                    BasicTextField(
                        value = draftText,
                        onValueChange = onDraftChange,
                        enabled = inputEnabled,
                        singleLine = false,
                        maxLines = 3,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MobTextPrimary),
                        cursorBrush = SolidColor(MobAccentLavender),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                if (draftText.isNotBlank() && inputEnabled) onSubmit()
                            }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ask_mob_input"),
                        decorationBox = { innerTextField ->
                            if (draftText.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.ask_mob_placeholder),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MobTextSecondary
                                )
                            }
                            innerTextField()
                        }
                    )
                }
            }

            // Primary Microphone button (56dp target, 18dp corner radius)
            val micShape = RoundedCornerShape(18.dp)
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .size(56.dp)
                    .clip(micShape)
                    .background(if (isListening) MobAccentViolet else MobElevatedSurface)
                    .border(
                        width = borderWidth,
                        color = if (isListening) MobAccentLavender else MobDivider,
                        shape = micShape
                    )
                    .clickable(enabled = !isThinking && !isSending, onClick = onMicClick)
                    .testTag("mic_button"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = when {
                        isListening -> Icons.Rounded.Mic
                        micPermissionDenied -> Icons.Outlined.MicOff
                        else -> Icons.Outlined.Mic
                    },
                    contentDescription = stringResource(R.string.cd_mic_button),
                    tint = MobTextPrimary,
                    modifier = Modifier.size(24.dp)
                )
            }

            // Primary Submit / Cancel button (56dp target, 18dp corner radius)
            val canSubmit = draftText.isNotBlank() && inputEnabled
            val actionEnabled = showCancelButton || canSubmit
            val actionShape = RoundedCornerShape(18.dp)

            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .size(56.dp)
                    .clip(actionShape)
                    .background(
                        if (actionEnabled) MobAccentLavender else MobSurface
                    )
                    .border(
                        width = borderWidth,
                        color = if (actionEnabled) MobAccentLavender else MobDivider,
                        shape = actionShape
                    )
                    .clickable(
                        enabled = actionEnabled,
                        onClick = if (showCancelButton) onCancelClick else onSubmit
                    )
                    .testTag("primary_action_button"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = when {
                        showCancelButton -> Icons.Rounded.Close
                        canSubmit -> Icons.Rounded.ArrowUpward
                        else -> Icons.Outlined.ArrowUpward
                    },
                    contentDescription = if (showCancelButton) {
                        stringResource(R.string.cd_cancel_button)
                    } else {
                        stringResource(R.string.cd_submit_button)
                    },
                    tint = if (actionEnabled) MobInkOnAccent else MobTextSecondary,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}
