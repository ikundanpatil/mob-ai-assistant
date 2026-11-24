package com.example.ui.screens

import android.Manifest
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.ui.draw.clip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.model.SpeechRateOption
import com.example.model.SttProviderMode
import com.example.model.TextScaleOption
import com.example.model.TtsProviderMode
import com.example.model.UserPreferences
import com.example.ui.components.ColorSwatchDot
import com.example.ui.components.PermissionStatusRow
import com.example.ui.components.SettingsDivider
import com.example.ui.components.SettingsOptionRow
import com.example.ui.components.SettingsPillChoice
import com.example.ui.components.SettingsSectionCard
import com.example.ui.components.SettingsSubPageScaffold
import com.example.ui.components.SettingsToggleRow
import com.example.ui.components.openAppDetailsSettings
import com.example.ui.components.settingsTextFieldColors
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobElevatedSurface
import com.example.ui.theme.MobSuccess
import com.example.ui.theme.MobSurface
import com.example.ui.theme.MobTextPrimary
import com.example.ui.theme.MobTextSecondary
import com.example.ui.theme.MobWarning

@Composable
fun NotificationsSubPage(
    preferences: UserPreferences,
    borderWidth: Dp,
    onToggleNotifications: (Boolean) -> Unit,
    onBack: () -> Unit
) {
    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_section_notifications),
        backContentDescription = stringResource(R.string.cd_navigate_back),
        onBack = onBack
    ) {
        SettingsSectionCard(
            title = stringResource(R.string.settings_section_notifications),
            icon = Icons.Outlined.Notifications,
            borderWidth = borderWidth
        ) {
            SettingsToggleRow(
                title = stringResource(R.string.settings_reminder_alerts_label),
                subtitle = stringResource(R.string.settings_reminder_alerts_desc),
                checked = preferences.notificationsEnabled,
                onCheckedChange = onToggleNotifications,
                modifier = Modifier.testTag("settings_notifications_switch")
            )
        }
    }
}

@Composable
fun PermissionsSubPage(
    micGranted: Boolean,
    notificationsGranted: Boolean,
    borderWidth: Dp,
    onRequestMicPermission: () -> Unit,
    onRequestNotificationsPermission: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current

    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_section_permissions),
        backContentDescription = stringResource(R.string.cd_navigate_back),
        onBack = onBack
    ) {
        SettingsSectionCard(
            title = stringResource(R.string.settings_section_permissions),
            icon = Icons.Outlined.VerifiedUser,
            borderWidth = borderWidth
        ) {
            PermissionStatusRow(
                title = stringResource(R.string.settings_perm_mic_title),
                granted = micGranted,
                actionLabel = if (micGranted) {
                    stringResource(R.string.settings_perm_open_settings)
                } else {
                    stringResource(R.string.settings_perm_allow)
                },
                borderWidth = borderWidth,
                onAction = {
                    if (micGranted) {
                        openAppDetailsSettings(context)
                    } else {
                        onRequestMicPermission()
                    }
                }
            )

            SettingsDivider()

            PermissionStatusRow(
                title = stringResource(R.string.settings_perm_notif_title),
                granted = notificationsGranted,
                actionLabel = if (notificationsGranted || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    stringResource(R.string.settings_perm_open_settings)
                } else {
                    stringResource(R.string.settings_perm_allow)
                },
                borderWidth = borderWidth,
                onAction = {
                    if (!notificationsGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        onRequestNotificationsPermission()
                    } else {
                        openAppDetailsSettings(context)
                    }
                }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppearanceSubPage(
    preferences: UserPreferences,
    borderWidth: Dp,
    onSelectTextScale: (TextScaleOption) -> Unit,
    onToggleHighContrastBorders: (Boolean) -> Unit,
    onToggleHaptics: (Boolean) -> Unit,
    onBack: () -> Unit
) {
    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_section_appearance),
        backContentDescription = stringResource(R.string.cd_navigate_back),
        onBack = onBack
    ) {
        SettingsSectionCard(
            title = stringResource(R.string.settings_section_appearance),
            icon = Icons.Outlined.Palette,
            borderWidth = borderWidth
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ColorSwatchDot(MobBackgroundBlack, MobDivider)
                ColorSwatchDot(MobSurface, MobDivider)
                ColorSwatchDot(MobTextPrimary, MobDivider)
                ColorSwatchDot(MobAccentLavender, MobDivider)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_appearance_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MobTextPrimary
                    )
                    Text(
                        text = stringResource(R.string.settings_appearance_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MobTextSecondary
                    )
                }
            }
        }

        SettingsSectionCard(
            title = stringResource(R.string.settings_section_accessibility),
            icon = Icons.Outlined.AccessibilityNew,
            borderWidth = borderWidth
        ) {
            Text(
                text = stringResource(R.string.settings_text_size_label),
                style = MaterialTheme.typography.titleMedium,
                color = MobTextPrimary
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.settings_text_size_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MobTextSecondary
            )
            Spacer(modifier = Modifier.height(10.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_text_scale_flow")
            ) {
                TextScaleOption.entries.forEach { scale ->
                    SettingsPillChoice(
                        label = stringResource(scale.labelRes),
                        selected = preferences.textScale == scale,
                        borderWidth = borderWidth,
                        onClick = { onSelectTextScale(scale) },
                        modifier = Modifier
                            .widthIn(min = 104.dp)
                            .testTag("settings_scale_${scale.name.lowercase()}")
                    )
                }
            }

            SettingsDivider()

            SettingsToggleRow(
                title = stringResource(R.string.settings_high_contrast_label),
                subtitle = stringResource(R.string.settings_high_contrast_desc),
                checked = preferences.highContrastBorders,
                onCheckedChange = onToggleHighContrastBorders,
                modifier = Modifier.testTag("settings_high_contrast_switch")
            )

            SettingsDivider()

            SettingsToggleRow(
                title = stringResource(R.string.settings_haptics_label),
                subtitle = stringResource(R.string.settings_haptics_desc),
                checked = preferences.hapticsEnabled,
                onCheckedChange = onToggleHaptics,
                modifier = Modifier.testTag("settings_haptics_switch")
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceSpeechSubPage(
    preferences: UserPreferences,
    borderWidth: Dp,
    onToggleTts: (Boolean) -> Unit,
    onSelectSpeechRate: (SpeechRateOption) -> Unit,
    onSelectSttProvider: (SttProviderMode) -> Unit,
    onSelectTtsProvider: (TtsProviderMode) -> Unit,
    onVoiceGatewayUrlChange: (String) -> Unit,
    onBack: () -> Unit
) {
    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_voice_speech_title),
        backContentDescription = stringResource(R.string.cd_navigate_back),
        onBack = onBack
    ) {
        SettingsSectionCard(
            title = stringResource(R.string.settings_voice_speech_title),
            icon = Icons.Outlined.RecordVoiceOver,
            borderWidth = borderWidth
        ) {
            val trimmedGatewayForStatus = preferences.voiceGatewayUrl.trim()
            val hasHttpsGateway = trimmedGatewayForStatus.startsWith("https://", ignoreCase = true)
            val isCloudVoiceConfigured = preferences.cloudVoiceConsent && hasHttpsGateway
            val statusMessage = when {
                !preferences.cloudVoiceConsent -> stringResource(R.string.voice_config_consent_off)
                trimmedGatewayForStatus.isEmpty() -> stringResource(R.string.voice_config_gateway_missing)
                !hasHttpsGateway -> stringResource(R.string.voice_config_gateway_invalid)
                else -> stringResource(R.string.voice_config_gateway_ready)
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MobElevatedSurface)
                    .border(
                        width = borderWidth,
                        color = if (isCloudVoiceConfigured) MobSuccess.copy(alpha = 0.55f) else MobWarning.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(14.dp)
                    )
                    .padding(12.dp)
                    .testTag("voice_cloud_config_status_card"),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(R.string.voice_config_status_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = if (isCloudVoiceConfigured) MobSuccess else MobWarning
                )
                Text(
                    text = statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MobTextSecondary
                )
            }

            SettingsDivider()

            SettingsToggleRow(
                title = stringResource(R.string.settings_tts_label),
                subtitle = stringResource(R.string.settings_tts_desc),
                checked = preferences.ttsEnabled,
                onCheckedChange = onToggleTts,
                modifier = Modifier.testTag("settings_tts_switch")
            )

            SettingsDivider()

            Text(
                text = stringResource(R.string.settings_speaking_pace_label),
                style = MaterialTheme.typography.titleMedium,
                color = MobTextPrimary
            )
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                SpeechRateOption.entries.forEach { rateOption ->
                    SettingsPillChoice(
                        label = stringResource(rateOption.labelRes),
                        selected = preferences.speechRate == rateOption,
                        borderWidth = borderWidth,
                        onClick = { onSelectSpeechRate(rateOption) },
                        modifier = Modifier
                            .widthIn(min = 96.dp)
                            .testTag("settings_rate_${rateOption.name.lowercase()}")
                    )
                }
            }

            SettingsDivider()

            Text(
                text = stringResource(R.string.settings_stt_engine_label),
                style = MaterialTheme.typography.titleMedium,
                color = MobTextPrimary
            )
            Spacer(modifier = Modifier.height(8.dp))
            SttProviderMode.entries.forEach { sttMode ->
                SettingsOptionRow(
                    title = stringResource(sttMode.labelRes),
                    subtitle = stringResource(sttMode.descriptionRes),
                    selected = preferences.sttProvider == sttMode,
                    borderWidth = borderWidth,
                    onClick = { onSelectSttProvider(sttMode) },
                    modifier = Modifier.testTag("settings_stt_${sttMode.name.lowercase()}")
                )
                Spacer(modifier = Modifier.height(8.dp))
            }

            SettingsDivider()

            Text(
                text = stringResource(R.string.settings_tts_engine_label),
                style = MaterialTheme.typography.titleMedium,
                color = MobTextPrimary
            )
            Spacer(modifier = Modifier.height(8.dp))
            val visibleTtsModes = TtsProviderMode.entries.filter { mode ->
                mode != TtsProviderMode.FISH_AUDIO || preferences.ttsProvider == TtsProviderMode.FISH_AUDIO
            }
            visibleTtsModes.forEach { ttsMode ->
                SettingsOptionRow(
                    title = stringResource(ttsMode.labelRes),
                    subtitle = stringResource(ttsMode.descriptionRes),
                    selected = preferences.ttsProvider == ttsMode,
                    borderWidth = borderWidth,
                    onClick = { onSelectTtsProvider(ttsMode) },
                    modifier = Modifier.testTag("settings_tts_provider_${ttsMode.name.lowercase()}")
                )
                Spacer(modifier = Modifier.height(8.dp))
            }

            SettingsDivider()

            Text(
                text = stringResource(R.string.settings_gateway_url_label),
                style = MaterialTheme.typography.titleMedium,
                color = MobTextPrimary
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.settings_gateway_url_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MobTextSecondary
            )
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedTextField(
                value = preferences.voiceGatewayUrl,
                onValueChange = onVoiceGatewayUrlChange,
                singleLine = true,
                placeholder = {
                    Text(
                        text = stringResource(R.string.settings_gateway_url_placeholder),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MobTextSecondary
                    )
                },
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MobTextPrimary),
                shape = RoundedCornerShape(16.dp),
                colors = settingsTextFieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_gateway_url_input")
            )
            val trimmedGateway = preferences.voiceGatewayUrl.trim()
            if (trimmedGateway.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                val isHttps = trimmedGateway.startsWith("https://", ignoreCase = true)
                Text(
                    text = if (isHttps) {
                        stringResource(R.string.settings_gateway_https_valid)
                    } else {
                        stringResource(R.string.settings_gateway_https_invalid)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isHttps) MobSuccess else MobWarning
                )
            }
        }
    }
}

@Composable
fun HelpSupportSubPage(
    borderWidth: Dp,
    onBack: () -> Unit
) {
    SettingsSubPageScaffold(
        title = stringResource(R.string.help_support_title),
        backContentDescription = stringResource(R.string.cd_navigate_back),
        onBack = onBack
    ) {
        SettingsSectionCard(
            title = stringResource(R.string.help_support_title),
            icon = Icons.AutoMirrored.Outlined.HelpOutline,
            borderWidth = borderWidth
        ) {
            Text(
                text = stringResource(R.string.help_support_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MobTextPrimary
            )
            SettingsDivider()
            Text(
                text = stringResource(R.string.help_support_commands_title),
                style = MaterialTheme.typography.titleMedium,
                color = MobTextPrimary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.help_support_commands_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MobTextSecondary
            )
            SettingsDivider()
            Text(
                text = stringResource(R.string.help_support_privacy_tip),
                style = MaterialTheme.typography.bodyMedium,
                color = MobTextSecondary
            )
        }
    }
}

@Composable
fun PrivacyPolicySubPage(
    borderWidth: Dp,
    onBack: () -> Unit
) {
    SettingsSubPageScaffold(
        title = stringResource(R.string.privacy_policy_title),
        backContentDescription = stringResource(R.string.cd_navigate_back),
        onBack = onBack
    ) {
        SettingsSectionCard(
            title = stringResource(R.string.privacy_policy_summary_title),
            icon = Icons.Outlined.Lock,
            borderWidth = borderWidth
        ) {
            Text(
                text = stringResource(R.string.privacy_policy_summary_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MobTextSecondary
            )
            SettingsDivider()
            Text(
                text = stringResource(R.string.privacy_voice_disclosure_title),
                style = MaterialTheme.typography.titleMedium,
                color = MobTextPrimary
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.privacy_voice_disclosure_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MobTextSecondary
            )
        }
    }
}

@Composable
fun AboutMobSubPage(
    borderWidth: Dp,
    onBack: () -> Unit
) {
    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_section_about),
        backContentDescription = stringResource(R.string.cd_navigate_back),
        onBack = onBack
    ) {
        SettingsSectionCard(
            title = stringResource(R.string.settings_section_about),
            icon = Icons.Outlined.Info,
            borderWidth = borderWidth
        ) {
            Text(
                text = stringResource(R.string.settings_about_version, BuildConfig.VERSION_NAME),
                style = MaterialTheme.typography.titleMedium,
                color = MobTextPrimary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.settings_about_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MobTextSecondary
            )
        }
    }
}
