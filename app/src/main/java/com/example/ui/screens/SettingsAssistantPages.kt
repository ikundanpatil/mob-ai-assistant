package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.auth.MobAuthState
import com.example.model.InteractionMode
import com.example.model.MobLanguage
import com.example.model.TtsProviderMode
import com.example.model.UserPreferences
import com.example.model.VoiceProfile
import com.example.services.BackendUrlValidation
import com.example.services.FastApiAssistantService
import com.example.services.VoiceOutputState
import com.example.ui.components.BackupInlineStatusCard
import com.example.ui.components.SettingsOptionRow
import com.example.ui.components.SettingsSectionCard
import com.example.ui.components.SettingsSubPageScaffold
import com.example.ui.components.settingsTextFieldColors
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobElevatedSurface
import com.example.ui.theme.MobError
import com.example.ui.theme.MobInkOnAccent
import com.example.ui.theme.MobNavIndicator
import com.example.ui.theme.MobSuccess
import com.example.ui.theme.MobSurface
import com.example.ui.theme.MobTextPrimary
import com.example.ui.theme.MobTextSecondary
import com.example.ui.theme.MobWarning
import com.example.viewmodel.PersonalVoiceUiState
import com.example.viewmodel.VoiceCloningUiState

@Composable
fun PersonalVoiceSubPage(
    preferences: UserPreferences,
    authState: MobAuthState,
    personalVoiceState: PersonalVoiceUiState,
    voiceOutputState: VoiceOutputState,
    voiceCloningState: VoiceCloningUiState,
    borderWidth: Dp,
    onSignInWithGoogle: () -> Unit,
    onLoadVoiceCatalog: () -> Unit,
    onSelectPersonalVoice: (VoiceProfile) -> Unit,
    onResetDefaultVoice: () -> Unit,
    onPreviewVoice: (VoiceProfile) -> Unit,
    onStopVoicePreview: () -> Unit,
    onClearPersonalVoiceError: () -> Unit,
    onOpenVoiceCloning: () -> Unit,
    onRequestDeleteCustomVoice: (VoiceProfile) -> Unit,
    onBack: () -> Unit
) {
    SettingsSubPageScaffold(
        title = stringResource(R.string.home_personal_voice),
        backContentDescription = stringResource(R.string.cd_navigate_back),
        onBack = onBack
    ) {
        SettingsSectionCard(
            title = stringResource(R.string.settings_personal_voice_title),
            icon = Icons.Outlined.RecordVoiceOver,
            borderWidth = borderWidth
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("personal_voice_section"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val trimmedGateway = preferences.voiceGatewayUrl.trim()
                val hasHttpsGateway = trimmedGateway.startsWith("https://", ignoreCase = true)
                val needsCloudConfig = !authState.isSignedIn || !preferences.cloudVoiceConsent || !hasHttpsGateway

                if (needsCloudConfig) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MobElevatedSurface)
                            .border(borderWidth, MobWarning.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                            .padding(12.dp)
                            .testTag("personal_voice_config_banner"),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.voice_config_status_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = MobWarning
                        )
                        Text(
                            text = stringResource(R.string.personal_voice_config_checklist),
                            style = MaterialTheme.typography.bodySmall,
                            color = MobTextSecondary
                        )
                    }
                }

                if (!authState.isSignedIn) {
                    Text(
                        text = stringResource(R.string.settings_personal_voice_signed_out_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MobTextSecondary,
                        modifier = Modifier.testTag("personal_voice_signed_out_hint")
                    )
                    Button(
                        onClick = onSignInWithGoogle,
                        enabled = !authState.isLoading,
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MobAccentLavender,
                            contentColor = MobInkOnAccent
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .heightIn(min = 48.dp)
                            .testTag("google_sign_in_button")
                    ) {
                        Text(
                            text = stringResource(R.string.settings_account_sign_in_btn),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                    return@Column
                }

                val activeVoiceName = preferences.selectedVoiceName.ifBlank { preferences.selectedVoiceId }
                val hasPersonalSelection = preferences.selectedVoiceId.isNotBlank()

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MobElevatedSurface)
                        .border(borderWidth, MobDivider, RoundedCornerShape(16.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = if (hasPersonalSelection) {
                            stringResource(R.string.settings_personal_voice_active_format, activeVoiceName)
                        } else {
                            stringResource(R.string.settings_personal_voice_using_default)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (hasPersonalSelection) MobAccentLavender else MobTextSecondary,
                        modifier = Modifier.testTag("personal_voice_active_label")
                    )

                    if (hasPersonalSelection) {
                        OutlinedButton(
                            onClick = onResetDefaultVoice,
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(borderWidth, MobDivider),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MobTextPrimary),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .heightIn(min = 48.dp)
                                .testTag("reset_default_voice_button")
                        ) {
                            Text(
                                text = stringResource(R.string.settings_personal_voice_reset_btn),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }

                if (!preferences.cloudVoiceConsent) {
                    Text(
                        text = stringResource(R.string.settings_personal_voice_consent_needed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MobWarning,
                        modifier = Modifier.testTag("personal_voice_consent_notice")
                    )
                } else if (trimmedGateway.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_personal_voice_gateway_needed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MobWarning,
                        modifier = Modifier.testTag("personal_voice_gateway_notice")
                    )
                }

                Button(
                    onClick = onOpenVoiceCloning,
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MobAccentLavender,
                        contentColor = MobInkOnAccent
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 48.dp)
                        .testTag("open_voice_cloning_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.RecordVoiceOver,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.settings_personal_voice_cloning_btn),
                        style = MaterialTheme.typography.labelLarge
                    )
                }

                OutlinedButton(
                    onClick = onLoadVoiceCatalog,
                    enabled = !personalVoiceState.isLoading,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(borderWidth, MobDivider),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MobTextPrimary),
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 48.dp)
                        .testTag("load_voices_button")
                ) {
                    if (personalVoiceState.isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MobAccentLavender
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (personalVoiceState.hasLoadedOnce) {
                                stringResource(R.string.settings_personal_voice_refresh_btn)
                            } else {
                                stringResource(R.string.settings_personal_voice_load_btn)
                            },
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }

                val combinedError = personalVoiceState.errorMessage ?: voiceOutputState.previewErrorMessage
                if (!combinedError.isNullOrBlank()) {
                    BackupInlineStatusCard(
                        message = combinedError,
                        isError = true,
                        onDismiss = onClearPersonalVoiceError
                    )
                } else if (!personalVoiceState.statusMessage.isNullOrBlank()) {
                    BackupInlineStatusCard(
                        message = personalVoiceState.statusMessage,
                        isError = false,
                        onDismiss = onClearPersonalVoiceError
                    )
                }

                if (personalVoiceState.hasLoadedOnce &&
                    !personalVoiceState.isLoading &&
                    personalVoiceState.voices.isEmpty() &&
                    personalVoiceState.errorMessage == null
                ) {
                    Text(
                        text = stringResource(R.string.settings_personal_voice_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MobTextSecondary,
                        modifier = Modifier.testTag("personal_voice_empty_text")
                    )
                }

                personalVoiceState.voices.forEach { voice ->
                    val isSelected = preferences.selectedVoiceId == voice.voiceId &&
                        preferences.ttsProvider == TtsProviderMode.ELEVENLABS
                    val isPreviewing = voiceOutputState.previewingVoiceId == voice.voiceId
                    val isDeleting = voiceCloningState.deletingVoiceId == voice.voiceId
                    val shape = RoundedCornerShape(16.dp)

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(if (isSelected) MobNavIndicator else MobSurface)
                            .border(
                                width = borderWidth,
                                color = if (isSelected) MobAccentLavender else MobDivider,
                                shape = shape
                            )
                            .padding(14.dp)
                            .testTag("personal_voice_item_${voice.voiceId}"),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = voice.name,
                                style = MaterialTheme.typography.titleMedium,
                                color = MobTextPrimary,
                                modifier = Modifier.weight(1f).padding(end = 8.dp)
                            )
                            if (voice.isCustom) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MobAccentLavender.copy(alpha = 0.16f))
                                        .border(1.dp, MobAccentLavender.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                        .testTag("custom_voice_badge_${voice.voiceId}")
                                ) {
                                    Text(
                                        text = stringResource(R.string.settings_personal_voice_custom_badge),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MobAccentLavender
                                    )
                                }
                            }
                        }

                        val meta = listOf(voice.category, voice.description)
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                        if (meta.isNotEmpty()) {
                            Text(
                                text = meta,
                                style = MaterialTheme.typography.bodySmall,
                                color = MobTextSecondary
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(
                                onClick = {
                                    if (isPreviewing) onStopVoicePreview() else onPreviewVoice(voice)
                                },
                                enabled = !isDeleting,
                                shape = RoundedCornerShape(999.dp),
                                border = BorderStroke(borderWidth, MobDivider),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MobTextPrimary),
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .heightIn(min = 48.dp)
                                    .testTag("preview_voice_${voice.voiceId}")
                            ) {
                                Icon(
                                    imageVector = if (isPreviewing) Icons.Outlined.Stop else Icons.Outlined.PlayArrow,
                                    contentDescription = if (isPreviewing) {
                                        stringResource(R.string.cd_stop_preview_voice, voice.name)
                                    } else {
                                        stringResource(R.string.cd_preview_voice, voice.name)
                                    },
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (isPreviewing) {
                                        stringResource(R.string.settings_personal_voice_stop_preview_btn)
                                    } else {
                                        stringResource(R.string.settings_personal_voice_preview_btn)
                                    },
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }

                            Button(
                                onClick = { onSelectPersonalVoice(voice) },
                                enabled = !isDeleting,
                                shape = RoundedCornerShape(999.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isSelected) MobNavIndicator else MobAccentLavender,
                                    contentColor = if (isSelected) MobAccentLavender else MobInkOnAccent
                                ),
                                border = if (isSelected) {
                                    BorderStroke(borderWidth, MobAccentLavender)
                                } else {
                                    null
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .heightIn(min = 48.dp)
                                    .testTag("select_voice_${voice.voiceId}")
                            ) {
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Outlined.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                }
                                Text(
                                    text = if (isSelected) {
                                        stringResource(R.string.settings_personal_voice_selected_btn)
                                    } else {
                                        stringResource(R.string.settings_personal_voice_select_btn)
                                    },
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }

                            if (voice.isCustom) {
                                IconButton(
                                    onClick = { onRequestDeleteCustomVoice(voice) },
                                    enabled = !isDeleting,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .size(48.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(MobElevatedSurface)
                                        .border(borderWidth, MobError.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                                        .testTag("delete_voice_${voice.voiceId}")
                                ) {
                                    if (isDeleting) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp,
                                            color = MobError
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Outlined.DeleteOutline,
                                            contentDescription = stringResource(R.string.cd_delete_custom_voice, voice.name),
                                            tint = MobError
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AssistantPreferencesSubPage(
    preferences: UserPreferences,
    borderWidth: Dp,
    onSelectMode: (InteractionMode) -> Unit,
    onSelectLanguage: (MobLanguage) -> Unit,
    onAiBackendUrlChange: (String) -> Unit = {},
    onBack: () -> Unit
) {
    SettingsSubPageScaffold(
        title = stringResource(R.string.assistant_preferences_title),
        backContentDescription = stringResource(R.string.cd_navigate_back),
        onBack = onBack
    ) {
        SettingsSectionCard(
            title = stringResource(R.string.settings_mode_label),
            icon = Icons.Outlined.Tune,
            borderWidth = borderWidth
        ) {
            InteractionMode.entries.forEach { mode ->
                SettingsOptionRow(
                    title = stringResource(mode.labelRes),
                    subtitle = stringResource(mode.subtitleRes),
                    selected = preferences.preferredMode == mode,
                    borderWidth = borderWidth,
                    onClick = { onSelectMode(mode) },
                    modifier = Modifier.testTag("settings_mode_${mode.name.lowercase()}")
                )
                Spacer(modifier = Modifier.height(8.dp))
            }
        }

        SettingsSectionCard(
            title = stringResource(R.string.settings_section_language),
            icon = Icons.Outlined.Language,
            borderWidth = borderWidth
        ) {
            Text(
                text = stringResource(R.string.settings_language_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MobTextSecondary
            )
            Spacer(modifier = Modifier.height(10.dp))
            MobLanguage.entries.forEach { lang ->
                SettingsOptionRow(
                    title = stringResource(lang.labelRes),
                    subtitle = lang.localeTag,
                    selected = preferences.language == lang,
                    borderWidth = borderWidth,
                    onClick = { onSelectLanguage(lang) },
                    modifier = Modifier.testTag("settings_lang_${lang.name.lowercase()}")
                )
                Spacer(modifier = Modifier.height(8.dp))
            }
        }

        SettingsSectionCard(
            title = stringResource(R.string.settings_ai_backend_section),
            icon = Icons.Outlined.CloudQueue,
            borderWidth = borderWidth
        ) {
            Text(
                text = stringResource(R.string.settings_ai_backend_url_label),
                style = MaterialTheme.typography.titleMedium,
                color = MobTextPrimary
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.settings_ai_backend_url_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MobTextSecondary
            )
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedTextField(
                value = preferences.aiBackendUrl,
                onValueChange = onAiBackendUrlChange,
                singleLine = true,
                placeholder = {
                    Text(
                        text = stringResource(R.string.settings_ai_backend_url_placeholder),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MobTextSecondary
                    )
                },
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MobTextPrimary),
                shape = RoundedCornerShape(16.dp),
                colors = settingsTextFieldColors(),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_ai_backend_url_input")
            )
            Spacer(modifier = Modifier.height(6.dp))
            val trimmedInput = preferences.aiBackendUrl.trim()
            val buildDefault = BuildConfig.MOB_BACKEND_URL.trim()
            when {
                trimmedInput.isNotEmpty() -> {
                    val isValid = FastApiAssistantService.validateBackendUrl(trimmedInput) is BackendUrlValidation.Valid
                    Text(
                        text = if (isValid) {
                            stringResource(R.string.settings_ai_backend_url_valid)
                        } else {
                            stringResource(R.string.settings_ai_backend_url_invalid)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isValid) MobSuccess else MobWarning
                    )
                }
                buildDefault.isNotEmpty() -> {
                    Text(
                        text = stringResource(R.string.settings_ai_backend_build_default, buildDefault),
                        style = MaterialTheme.typography.labelMedium,
                        color = MobSuccess
                    )
                }
                else -> {
                    Text(
                        text = stringResource(R.string.settings_ai_backend_not_configured),
                        style = MaterialTheme.typography.labelMedium,
                        color = MobWarning
                    )
                }
            }
        }
    }
}
