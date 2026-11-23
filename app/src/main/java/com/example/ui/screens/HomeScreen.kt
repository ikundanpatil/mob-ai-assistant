package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.components.CircleIconBadge
import com.example.ui.components.GroupedCardContainer
import com.example.ui.components.NoticeCard
import com.example.ui.components.SettingsInsetDivider
import com.example.ui.components.SettingsRowItem
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobBadgeBlue
import com.example.ui.theme.MobBadgeOrange
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobIconChipBg
import com.example.ui.theme.MobSurface
import com.example.ui.theme.MobTextPrimary
import com.example.ui.theme.MobTextSecondary

@Composable
fun HomeScreen(
    saveHistoryLocally: Boolean,
    errorMessage: String?,
    hasRetryablePrompt: Boolean,
    micPermissionDeniedBanner: Boolean,
    highContrastBorders: Boolean,
    onOpenChat: () -> Unit,
    onStartVoice: () -> Unit,
    onOpenPersonalVoice: () -> Unit,
    onOpenHistory: () -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
    onDismissMicBanner: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cardShape = RoundedCornerShape(24.dp)
    val cardModifier = Modifier
        .fillMaxWidth()
        .clip(cardShape)
        .background(MobSurface)
        .let { base ->
            if (highContrastBorders) base.border(1.5.dp, MobDivider, cardShape) else base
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.Start
        ) {
            Text(
                text = stringResource(R.string.home_eyebrow),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.5.sp,
                    letterSpacing = 1.2.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = MobTextSecondary
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = stringResource(R.string.home_heading),
                style = MaterialTheme.typography.displaySmall.copy(
                    fontSize = 30.sp,
                    lineHeight = 36.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = MobTextPrimary,
                modifier = Modifier
                    .semantics { heading() }
                    .testTag("home_greeting_title")
            )

            Spacer(modifier = Modifier.height(22.dp))

            if (micPermissionDeniedBanner) {
                NoticeCard(
                    text = stringResource(R.string.mic_permission_needed),
                    isError = false,
                    isWarning = true,
                    actionLabel = stringResource(R.string.dismiss_action),
                    onAction = onDismissMicBanner,
                    modifier = Modifier.padding(bottom = 14.dp)
                )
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
                    modifier = Modifier.padding(bottom = 14.dp)
                )
            }

            // Primary Start a conversation charcoal card matching Home.png
            Column(
                modifier = cardModifier.padding(22.dp),
                verticalArrangement = Arrangement.Top
            ) {
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(MobIconChipBg)
                        .clickable(onClick = onStartVoice)
                        .testTag("home_voice_icon_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = stringResource(R.string.cd_mic_button),
                        tint = MobTextPrimary,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Spacer(modifier = Modifier.height(20.dp))

                Text(
                    text = stringResource(R.string.home_card_title),
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.Medium
                    ),
                    color = MobTextPrimary
                )

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = stringResource(R.string.home_card_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MobTextSecondary
                )

                Spacer(modifier = Modifier.height(22.dp))

                Button(
                    onClick = onOpenChat,
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = MobBackgroundBlack
                    ),
                    contentPadding = PaddingValues(vertical = 14.dp, horizontal = 20.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("home_open_chat_button")
                ) {
                    Text(
                        text = stringResource(R.string.home_open_chat_btn),
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.SemiBold
                        )
                    )
                }
            }

            if (!saveHistoryLocally) {
                Spacer(modifier = Modifier.height(14.dp))
                NoticeCard(
                    text = stringResource(R.string.ephemeral_conversation_note),
                    isError = false,
                    isWarning = false,
                    actionLabel = null,
                    onAction = null
                )
            }

            Spacer(modifier = Modifier.height(26.dp))

            Text(
                text = stringResource(R.string.home_section_your_assistant),
                style = MaterialTheme.typography.titleMedium,
                color = MobTextSecondary,
                modifier = Modifier
                    .padding(start = 4.dp, bottom = 12.dp)
                    .semantics { heading() }
            )

            GroupedCardContainer(
                highContrastBorders = highContrastBorders,
                cornerRadius = 20.dp
            ) {
                SettingsRowItem(
                    title = stringResource(R.string.home_personal_voice),
                    leadingBadge = {
                        CircleIconBadge(
                            backgroundColor = MobBadgeBlue,
                            icon = Icons.Rounded.GraphicEq,
                            size = 34.dp,
                            iconSize = 18.dp
                        )
                    },
                    onClick = onOpenPersonalVoice,
                    modifier = Modifier.testTag("home_personal_voice_row")
                )

                SettingsInsetDivider(startPadding = 64.dp)

                SettingsRowItem(
                    title = stringResource(R.string.home_conversation_history),
                    leadingBadge = {
                        CircleIconBadge(
                            backgroundColor = MobBadgeOrange,
                            icon = Icons.Outlined.History,
                            size = 34.dp,
                            iconSize = 18.dp
                        )
                    },
                    onClick = onOpenHistory,
                    modifier = Modifier.testTag("home_conversation_history_row")
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
