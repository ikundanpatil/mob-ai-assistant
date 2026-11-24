package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.auth.MobAuthState
import com.example.model.AudioInputDeviceOption
import com.example.model.FloatingListeningMode
import com.example.model.TtsProviderMode
import com.example.model.UserPreferences
import com.example.model.VoiceProfile
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobElevatedSurface
import com.example.ui.theme.MobNavIndicator
import com.example.ui.theme.MobSurface
import com.example.ui.theme.MobTextMuted
import com.example.ui.theme.MobTextPrimary
import com.example.ui.theme.MobTextSecondary
import com.example.ui.theme.MobWarning
import com.example.ui.theme.MobWarningContainer
import com.example.viewmodel.PersonalVoiceUiState

@Composable
fun FloatingAssistantSettingsSheet(
    activeMicLabel: String,
    activeVoiceLabel: String,
    listeningMode: FloatingListeningMode,
    hasMicPermission: Boolean,
    borderWidth: Dp,
    borderColor: Color,
    onOpenMicPicker: () -> Unit,
    onOpenVoicePicker: () -> Unit,
    onSelectListeningMode: (FloatingListeningMode) -> Unit,
    onClose: () -> Unit
) {
    val sheetShape = RoundedCornerShape(28.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 420.dp)
            .clip(sheetShape)
            .background(MobSurface)
            .border(borderWidth, borderColor, sheetShape)
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
            .testTag("floating_assistant_settings_sheet"),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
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
                MobLogo(height = 30.dp)
                Text(
                    text = stringResource(R.string.floating_assistant_settings_title),
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = MobTextPrimary
                )
            }

            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .size(48.dp)
                    .testTag("floating_settings_close_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.cd_close_settings),
                    tint = MobTextSecondary
                )
            }
        }

        FloatingPickerTriggerCard(
            label = stringResource(R.string.floating_microphone_title),
            value = activeMicLabel,
            borderWidth = borderWidth,
            borderColor = borderColor,
            onClick = onOpenMicPicker,
            modifier = Modifier.testTag("floating_settings_microphone_row")
        )

        FloatingPickerTriggerCard(
            label = stringResource(R.string.floating_personal_voice_label),
            value = activeVoiceLabel,
            borderWidth = borderWidth,
            borderColor = borderColor,
            onClick = onOpenVoicePicker,
            modifier = Modifier.testTag("floating_settings_voice_row")
        )

        Spacer(modifier = Modifier.height(2.dp))

        Text(
            text = stringResource(R.string.floating_listening_mode_title),
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            ),
            color = MobTextSecondary
        )

        FloatingListeningModeRow(
            title = stringResource(R.string.floating_mode_tap_title),
            subtitle = stringResource(R.string.floating_mode_tap_sub),
            selected = listeningMode == FloatingListeningMode.TAP_TO_TALK,
            onClick = { onSelectListeningMode(FloatingListeningMode.TAP_TO_TALK) },
            modifier = Modifier.testTag("floating_mode_tap_row")
        )

        FloatingListeningModeRow(
            title = stringResource(R.string.floating_mode_wake_title),
            subtitle = stringResource(R.string.floating_mode_wake_sub),
            selected = listeningMode == FloatingListeningMode.WAKE_PHRASE,
            onClick = { onSelectListeningMode(FloatingListeningMode.WAKE_PHRASE) },
            modifier = Modifier.testTag("floating_mode_wake_row")
        )

        FloatingListeningModeRow(
            title = stringResource(R.string.floating_mode_continuous_title),
            subtitle = stringResource(R.string.floating_mode_continuous_sub),
            selected = listeningMode == FloatingListeningMode.CONTINUOUS,
            onClick = { onSelectListeningMode(FloatingListeningMode.CONTINUOUS) },
            modifier = Modifier.testTag("floating_mode_continuous_row")
        )

        if (!hasMicPermission || listeningMode != FloatingListeningMode.TAP_TO_TALK) {
            val modeNotice = when {
                !hasMicPermission -> stringResource(R.string.mic_permission_needed)
                listeningMode == FloatingListeningMode.WAKE_PHRASE -> stringResource(
                    R.string.floating_wake_limitation_note
                )
                else -> stringResource(R.string.floating_continuous_note)
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MobWarningContainer)
                    .border(1.dp, MobWarning.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                    .padding(12.dp)
                    .testTag("floating_settings_mode_notice")
            ) {
                Text(
                    text = modeNotice,
                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 17.sp),
                    color = MobWarning
                )
            }
        }

        HorizontalDivider(thickness = 1.dp, color = MobDivider)

        Text(
            text = stringResource(R.string.floating_settings_footer_disclosure),
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 12.sp,
                lineHeight = 17.sp
            ),
            color = MobTextMuted
        )
    }
}

@Composable
private fun FloatingPickerTriggerCard(
    label: String,
    value: String,
    borderWidth: Dp,
    borderColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clip(shape)
            .background(MobElevatedSurface)
            .border(borderWidth, borderColor, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = MobTextSecondary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = MobTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = MobTextSecondary,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun FloatingListeningModeRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = MobTextPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                color = MobTextSecondary
            )
        }
        MobRadioDot(selected = selected)
    }
}

@Composable
fun FloatingMicrophoneChoicesOverlay(
    devices: List<AudioInputDeviceOption>,
    selectedDeviceId: Int?,
    borderWidth: Dp,
    borderColor: Color,
    onSelectDevice: (Int?) -> Unit,
    onClose: () -> Unit
) {
    val sheetShape = RoundedCornerShape(28.dp)
    val hasExternalDevices = devices.any { it.deviceId != null }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 420.dp)
            .clip(sheetShape)
            .background(MobSurface)
            .border(borderWidth, borderColor, sheetShape)
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
            .testTag("floating_microphone_choices_overlay"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.floating_microphone_title),
                style = MaterialTheme.typography.titleLarge.copy(
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = MobTextPrimary
            )
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .size(48.dp)
                    .testTag("floating_mic_picker_close_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.cancel_action),
                    tint = MobTextSecondary
                )
            }
        }

        devices.forEach { device ->
            val selected = selectedDeviceId == device.deviceId
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (selected) MobNavIndicator.copy(alpha = 0.65f) else Color.Transparent)
                    .clickable { onSelectDevice(device.deviceId) }
                    .padding(horizontal = 8.dp, vertical = 10.dp)
                    .testTag("floating_mic_device_${device.deviceId ?: "default"}"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = device.title,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        color = MobTextPrimary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = device.subtitle,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                        color = MobTextSecondary
                    )
                }
                MobRadioDot(selected = selected)
            }
        }

        Spacer(modifier = Modifier.height(2.dp))

        Text(
            text = stringResource(
                if (hasExternalDevices) {
                    R.string.floating_mic_external_available
                } else {
                    R.string.floating_mic_none_external
                }
            ),
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
            color = MobTextMuted
        )
    }
}

@Composable
fun FloatingVoiceChoicesOverlay(
    preferences: UserPreferences,
    authState: MobAuthState,
    personalVoiceState: PersonalVoiceUiState,
    borderWidth: Dp,
    borderColor: Color,
    onSelectDefault: () -> Unit,
    onSelectVoice: (VoiceProfile) -> Unit,
    onLoadVoices: () -> Unit,
    onOpenPersonalVoiceSetup: () -> Unit,
    onClose: () -> Unit
) {
    val sheetShape = RoundedCornerShape(28.dp)
    val usingDefault = !authState.isSignedIn ||
        preferences.selectedVoiceId.isBlank() ||
        preferences.ttsProvider != TtsProviderMode.ELEVENLABS

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 420.dp)
            .clip(sheetShape)
            .background(MobSurface)
            .border(borderWidth, borderColor, sheetShape)
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
            .testTag("floating_voice_choices_overlay"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.floating_personal_voice_label),
                style = MaterialTheme.typography.titleLarge.copy(
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = MobTextPrimary
            )
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .size(48.dp)
                    .testTag("floating_voice_picker_close_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.cancel_action),
                    tint = MobTextSecondary
                )
            }
        }

        // Default MOB Original (with native Android TTS fallback when cloud is unconfigured)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clip(RoundedCornerShape(14.dp))
                .background(if (usingDefault) MobNavIndicator.copy(alpha = 0.65f) else Color.Transparent)
                .clickable(onClick = onSelectDefault)
                .padding(horizontal = 8.dp, vertical = 10.dp)
                .testTag("floating_voice_option_default"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = stringResource(R.string.voice_default_label),
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    color = MobTextPrimary
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.floating_voice_balanced_sub),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                    color = MobTextSecondary
                )
            }
            MobRadioDot(selected = usingDefault)
        }

        if (authState.isSignedIn) {
            personalVoiceState.voices.forEach { voice ->
                val selected = !usingDefault && preferences.selectedVoiceId == voice.voiceId
                val subtitle = listOf(voice.category, voice.description)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                    .ifBlank { stringResource(R.string.floating_voice_cloud_sub) }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (selected) MobNavIndicator.copy(alpha = 0.65f) else Color.Transparent)
                        .clickable { onSelectVoice(voice) }
                        .padding(horizontal = 8.dp, vertical = 10.dp)
                        .testTag("floating_voice_option_${voice.voiceId}"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = voice.name,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = MobTextPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                            color = MobTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    MobRadioDot(selected = selected)
                }
            }

            if (preferences.cloudVoiceConsent &&
                preferences.voiceGatewayUrl.trim().startsWith("https://", ignoreCase = true)
            ) {
                OutlinedButton(
                    onClick = onLoadVoices,
                    enabled = !personalVoiceState.isLoading,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(borderWidth, MobDivider),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MobAccentLavender),
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 48.dp)
                        .testTag("floating_load_voices_button")
                ) {
                    if (personalVoiceState.isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MobAccentLavender
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.floating_voice_load_catalog),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }

        OutlinedButton(
            onClick = onOpenPersonalVoiceSetup,
            shape = RoundedCornerShape(999.dp),
            border = BorderStroke(borderWidth, MobDivider),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MobTextPrimary),
            modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .heightIn(min = 48.dp)
                .testTag("floating_open_personal_voice_button")
        ) {
            Text(
                text = stringResource(R.string.floating_voice_open_setup),
                style = MaterialTheme.typography.labelLarge
            )
        }

        if (!authState.isSignedIn ||
            !preferences.cloudVoiceConsent ||
            !preferences.voiceGatewayUrl.trim().startsWith("https://", ignoreCase = true) ||
            personalVoiceState.voices.isEmpty()
        ) {
            Text(
                text = stringResource(R.string.floating_voice_fallback_note),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                ),
                color = MobTextMuted
            )
        }
    }
}
