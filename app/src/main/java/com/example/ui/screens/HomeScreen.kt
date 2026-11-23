package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.example.R
import com.example.model.InteractionMode
import com.example.model.SuggestedCommand
import com.example.ui.components.MobOrb
import com.example.ui.components.NoticeCard
import com.example.ui.components.OrbVisualState
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobElevatedSurface
import com.example.ui.theme.MobSurface
import com.example.ui.theme.MobTextPrimary
import com.example.ui.theme.MobTextSecondary
import java.util.Calendar

@Composable
fun HomeScreen(
    userName: String,
    preferredMode: InteractionMode,
    saveHistoryLocally: Boolean,
    suggestedCommands: List<SuggestedCommand>,
    errorMessage: String?,
    hasRetryablePrompt: Boolean,
    micPermissionDeniedBanner: Boolean,
    highContrastBorders: Boolean,
    onSuggestedCommandClick: (String) -> Unit,
    onOrbClick: () -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
    onDismissMicBanner: () -> Unit,
    modifier: Modifier = Modifier
) {
    val borderWidth = if (highContrastBorders) 1.5.dp else 1.dp
    val baseGreeting = stringResource(timeOfDayGreetingRes())
    val cleanName = userName.trim()
    val greetingTitle = if (cleanName.isNotEmpty()) {
        stringResource(R.string.greeting_named, baseGreeting, cleanName)
    } else {
        baseGreeting
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(MobBackgroundBlack),
        contentAlignment = Alignment.TopCenter
    ) {
        val isWide = maxWidth >= 600.dp
        val orbSize = min(maxWidth * 0.44f, maxHeight * 0.28f).coerceIn(148.dp, 212.dp)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = greetingTitle,
                    style = MaterialTheme.typography.headlineLarge,
                    color = MobTextPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .semantics { heading() }
                        .testTag("home_greeting_title")
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.home_subtitle),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MobTextSecondary,
                    textAlign = TextAlign.Center
                )
            }

            Spacer(modifier = Modifier.height(22.dp))

            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(onClick = onOrbClick)
                    .padding(6.dp)
                    .testTag("home_mob_orb"),
                contentAlignment = Alignment.Center
            ) {
                MobOrb(
                    orbState = OrbVisualState.IDLE,
                    orbSize = orbSize
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusChip(
                    label = stringResource(R.string.mode_chip_format, stringResource(preferredMode.labelRes)),
                    borderWidth = borderWidth
                )
                if (!saveHistoryLocally) {
                    StatusChip(
                        label = stringResource(R.string.ephemeral_session_badge),
                        borderWidth = borderWidth
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            if (micPermissionDeniedBanner) {
                NoticeCard(
                    text = stringResource(R.string.mic_permission_needed),
                    isError = false,
                    isWarning = true,
                    actionLabel = stringResource(R.string.dismiss_action),
                    onAction = onDismissMicBanner,
                    modifier = Modifier.padding(bottom = 12.dp)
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
                    modifier = Modifier.padding(bottom = 12.dp)
                )
            }

            Text(
                text = stringResource(R.string.home_suggested_heading),
                style = MaterialTheme.typography.titleMedium,
                color = MobTextSecondary,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .semantics { heading() }
            )

            if (isWide) {
                val rows = suggestedCommands.chunked(2)
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    rows.forEachIndexed { rowIndex, rowItems ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            rowItems.forEachIndexed { colIndex, command ->
                                val index = rowIndex * 2 + colIndex
                                SuggestedCommandCard(
                                    command = command,
                                    icon = iconForSuggestedCommand(index),
                                    highContrastBorders = highContrastBorders,
                                    onClick = { onSuggestedCommandClick(command.prompt) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("suggested_command_$index")
                                )
                            }
                            if (rowItems.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            } else {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    suggestedCommands.forEachIndexed { index, command ->
                        SuggestedCommandCard(
                            command = command,
                            icon = iconForSuggestedCommand(index),
                            highContrastBorders = highContrastBorders,
                            onClick = { onSuggestedCommandClick(command.prompt) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("suggested_command_$index")
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun StatusChip(
    label: String,
    borderWidth: androidx.compose.ui.unit.Dp
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(MobSurface)
            .border(borderWidth, MobDivider, RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MobAccentLavender
        )
    }
}

@Composable
private fun SuggestedCommandCard(
    command: SuggestedCommand,
    icon: ImageVector,
    highContrastBorders: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val borderWidth = if (highContrastBorders) 1.5.dp else 1.dp
    val shape = RoundedCornerShape(22.dp)

    Row(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 64.dp)
            .clip(shape)
            .background(MobSurface)
            .border(borderWidth, MobDivider, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(MobElevatedSurface),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MobAccentLavender,
                modifier = Modifier.size(20.dp)
            )
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = command.title,
                style = MaterialTheme.typography.titleMedium,
                color = MobTextPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = command.prompt,
                style = MaterialTheme.typography.bodyMedium,
                color = MobTextSecondary
            )
        }

        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
            contentDescription = null,
            tint = MobTextSecondary,
            modifier = Modifier.size(18.dp)
        )
    }
}

private fun iconForSuggestedCommand(index: Int): ImageVector = when (index) {
    0 -> Icons.Outlined.Call
    1 -> Icons.Outlined.Alarm
    2 -> Icons.Outlined.Payments
    else -> Icons.Outlined.DirectionsCar
}

private fun timeOfDayGreetingRes(): Int {
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    return when {
        hour < 12 -> R.string.greeting_morning
        hour < 17 -> R.string.greeting_afternoon
        else -> R.string.greeting_evening
    }
}
