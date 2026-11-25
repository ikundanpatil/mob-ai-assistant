package com.example.ui.screens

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.components.CircleIconBadge
import com.example.ui.components.MobBrandWaveform
import com.example.ui.components.NoticeCard
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobBadgeOrangeBg
import com.example.ui.theme.MobBadgeOrangeFg
import com.example.ui.theme.MobBadgePurpleBg
import com.example.ui.theme.MobBadgePurpleFg
import com.example.ui.theme.MobBorderStrong
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobEyebrowLavender
import com.example.ui.theme.MobInkOnAccent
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
    val borderWidth = if (highContrastBorders) 1.5.dp else 1.dp
    val borderColor = if (highContrastBorders) MobBorderStrong else MobDivider
    val heroCardShape = RoundedCornerShape(24.dp)
    val tileShape = RoundedCornerShape(20.dp)
    val micButtonCd = stringResource(R.string.cd_mic_button)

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
                .padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 28.dp),
            horizontalAlignment = Alignment.Start
        ) {
            Text(
                text = stringResource(R.string.home_eyebrow),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.5.sp,
                    letterSpacing = 1.4.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = MobEyebrowLavender
            )

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = stringResource(R.string.home_heading),
                style = MaterialTheme.typography.displaySmall.copy(
                    fontSize = 32.sp,
                    lineHeight = 38.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = MobTextPrimary,
                modifier = Modifier
                    .semantics { heading() }
                    .testTag("home_greeting_title")
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = stringResource(R.string.home_subtitle_figma),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                color = MobTextSecondary
            )

            Spacer(modifier = Modifier.height(20.dp))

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

            // Voice-first hero card matching Home.png
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(heroCardShape)
                    .background(MobSurface)
                    .border(borderWidth, borderColor, heroCardShape)
                    .padding(horizontal = 22.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = stringResource(R.string.home_ready_eyebrow),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.5.sp,
                        letterSpacing = 1.4.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    color = MobTextSecondary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(22.dp))

                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(20.dp))
                        .clickable(
                            role = Role.Button,
                            onClick = onStartVoice
                        )
                        .semantics { contentDescription = micButtonCd }
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .testTag("home_voice_icon_button"),
                    contentAlignment = Alignment.Center
                ) {
                    MobBrandWaveform(
                        barWidth = 9.dp,
                        maxBarHeight = 64.dp,
                        barSpacing = 8.dp
                    )
                }

                Spacer(modifier = Modifier.height(20.dp))

                Text(
                    text = stringResource(R.string.home_voice_pace),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.5.sp),
                    color = MobTextSecondary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(20.dp))

                Button(
                    onClick = onOpenChat,
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MobAccentLavender,
                        contentColor = MobInkOnAccent
                    ),
                    contentPadding = PaddingValues(vertical = 14.dp, horizontal = 20.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("home_open_chat_button")
                ) {
                    Text(
                        text = stringResource(R.string.home_start_conversation_btn),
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
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = MobTextPrimary,
                modifier = Modifier
                    .padding(start = 2.dp, bottom = 14.dp)
                    .semantics { heading() }
            )

            // Side-by-side Personal Voice & Conversation History tiles matching Home.png
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                HomeQuickTileCard(
                    title = stringResource(R.string.home_personal_voice),
                    badgeBg = MobBadgePurpleBg,
                    badgeFg = MobBadgePurpleFg,
                    icon = Icons.Rounded.GraphicEq,
                    borderWidth = borderWidth,
                    borderColor = borderColor,
                    shape = tileShape,
                    onClick = onOpenPersonalVoice,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("home_personal_voice_row")
                )

                HomeQuickTileCard(
                    title = stringResource(R.string.home_conversation_history),
                    badgeBg = MobBadgeOrangeBg,
                    badgeFg = MobBadgeOrangeFg,
                    icon = Icons.Outlined.History,
                    borderWidth = borderWidth,
                    borderColor = borderColor,
                    shape = tileShape,
                    onClick = onOpenHistory,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("home_conversation_history_row")
                )
            }
        }
    }
}

@Composable
private fun HomeQuickTileCard(
    title: String,
    badgeBg: androidx.compose.ui.graphics.Color,
    badgeFg: androidx.compose.ui.graphics.Color,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    borderWidth: androidx.compose.ui.unit.Dp,
    borderColor: androidx.compose.ui.graphics.Color,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 128.dp)
            .clip(shape)
            .background(MobSurface)
            .border(borderWidth, borderColor, shape)
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircleIconBadge(
                backgroundColor = badgeBg,
                icon = icon,
                size = 38.dp,
                iconSize = 19.dp,
                iconTint = badgeFg
            )
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                contentDescription = null,
                tint = MobTextPrimary.copy(alpha = 0.85f),
                modifier = Modifier.size(18.dp)
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall.copy(
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Medium
            ),
            color = MobTextPrimary
        )
    }
}
