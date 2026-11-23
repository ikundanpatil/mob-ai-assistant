package com.example.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.BuildConfig
import com.example.R
import com.example.auth.MobAuthState
import com.example.backup.BackupOperationState
import com.example.backup.DriveBackupEntry
import com.example.backup.RestoreConflictMode
import com.example.data.security.LocalEncryptionStatus
import com.example.model.InteractionMode
import com.example.model.MobLanguage
import com.example.model.SpeechRateOption
import com.example.model.SttProviderMode
import com.example.model.TextScaleOption
import com.example.model.TtsProviderMode
import com.example.model.UserPreferences
import com.example.model.VoiceProfile
import com.example.services.VoiceOutputState
import com.example.ui.components.DeleteCustomVoiceDialog
import com.example.ui.components.VoiceCloningOverlay
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobElevatedSurface
import com.example.ui.theme.MobError
import com.example.ui.theme.MobErrorContainer
import com.example.ui.theme.MobInkOnAccent
import com.example.ui.theme.MobSuccess
import com.example.ui.theme.MobSurface
import com.example.ui.theme.MobTextPrimary
import com.example.ui.theme.MobTextSecondary
import com.example.ui.theme.MobWarning
import com.example.ui.theme.MobWarningContainer
import com.example.viewmodel.BackupUiState
import com.example.viewmodel.PersonalVoiceUiState
import com.example.viewmodel.VoiceCloningUiState
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsOverlay(
    preferences: UserPreferences,
    totalSavedCount: Int,
    backupState: BackupUiState,
    authState: MobAuthState = MobAuthState(),
    personalVoiceState: PersonalVoiceUiState = PersonalVoiceUiState(),
    voiceOutputState: VoiceOutputState = VoiceOutputState(),
    voiceCloningState: VoiceCloningUiState = VoiceCloningUiState(),
    onUserNameChange: (String) -> Unit,
    onSignInWithGoogle: () -> Unit = {},
    onSignOut: () -> Unit = {},
    onClearAuthError: () -> Unit = {},
    onLoadVoiceCatalog: () -> Unit = {},
    onSelectPersonalVoice: (VoiceProfile) -> Unit = {},
    onResetDefaultVoice: () -> Unit = {},
    onPreviewVoice: (VoiceProfile) -> Unit = {},
    onStopVoicePreview: () -> Unit = {},
    onClearPersonalVoiceError: () -> Unit = {},
    onOpenVoiceCloning: () -> Unit = {},
    onCloseVoiceCloning: () -> Unit = {},
    onVoiceCloneNameChange: (String) -> Unit = {},
    onVoiceCloneDescriptionChange: (String) -> Unit = {},
    onSpeakerConsentChange: (Boolean) -> Unit = {},
    onStartVoiceCloneRecording: () -> Unit = {},
    onStopVoiceCloneRecording: () -> Unit = {},
    onCancelVoiceCloneRecording: () -> Unit = {},
    onVoiceCloneFileSelected: (Uri) -> Unit = {},
    onVoiceCloneMicPermissionDenied: () -> Unit = {},
    onDiscardVoiceCloneSample: () -> Unit = {},
    onClearVoiceCloneError: () -> Unit = {},
    onSubmitVoiceClone: () -> Unit = {},
    onRequestDeleteCustomVoice: (VoiceProfile) -> Unit = {},
    onConfirmDeleteCustomVoice: () -> Unit = {},
    onDismissDeleteCustomVoice: () -> Unit = {},
    onSelectMode: (InteractionMode) -> Unit,
    onToggleTts: (Boolean) -> Unit,
    onSelectSpeechRate: (SpeechRateOption) -> Unit,
    onSelectSttProvider: (SttProviderMode) -> Unit,
    onSelectTtsProvider: (TtsProviderMode) -> Unit,
    onVoiceGatewayUrlChange: (String) -> Unit,
    onSelectLanguage: (MobLanguage) -> Unit,
    onToggleNotifications: (Boolean) -> Unit,
    onSelectTextScale: (TextScaleOption) -> Unit,
    onToggleHighContrastBorders: (Boolean) -> Unit,
    onToggleHaptics: (Boolean) -> Unit,
    onToggleSaveHistoryLocally: (Boolean) -> Unit,
    onToggleCloudAiConsent: (Boolean) -> Unit,
    onToggleCloudVoiceConsent: (Boolean) -> Unit,
    onClearAllHistory: () -> Unit,
    onConnectGoogleDrive: () -> Unit,
    onRefreshDriveStatus: () -> Unit,
    onSetRecoveryPassphrase: (String) -> Unit,
    onTriggerManualBackup: () -> Unit,
    onToggleAutoBackup: (Boolean) -> Unit,
    onPrepareRestore: (DriveBackupEntry, String?) -> Unit,
    onConfirmRestore: (RestoreConflictMode) -> Unit,
    onCancelPendingRestore: () -> Unit,
    onDeleteDriveBackup: (String) -> Unit,
    onDisconnectGoogleDrive: (Boolean) -> Unit,
    onClearBackupOperationState: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onDismiss)

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val borderWidth = if (preferences.highContrastBorders) 1.5.dp else 1.dp

    var micGranted by remember { mutableStateOf(hasPermission(context, Manifest.permission.RECORD_AUDIO)) }
    var notificationsGranted by remember { mutableStateOf(hasNotificationPermission(context)) }
    var showClearHistoryDialog by remember { mutableStateOf(false) }
    var showRecoveryPassphraseDialog by remember { mutableStateOf(false) }
    var passphraseInput by remember { mutableStateOf("") }
    var passphraseConfirm by remember { mutableStateOf("") }
    var passphraseError by remember { mutableStateOf<String?>(null) }

    var unlockPassphraseInput by remember { mutableStateOf("") }
    var pendingDisconnectDeleteCloud by remember { mutableStateOf<Boolean?>(null) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                micGranted = hasPermission(context, Manifest.permission.RECORD_AUDIO)
                notificationsGranted = hasNotificationPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val micLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        micGranted = granted
    }

    val notificationsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationsGranted = granted
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MobBackgroundBlack)
            .displayCutoutPadding()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.settings_title),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MobTextPrimary,
                    modifier = Modifier.semantics { heading() }
                )

                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(48.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(MobSurface)
                        .border(borderWidth, MobDivider, RoundedCornerShape(16.dp))
                        .testTag("close_settings_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.cd_close_settings),
                        tint = MobTextPrimary
                    )
                }
            }

            HorizontalDivider(thickness = 1.dp, color = MobDivider)

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 18.dp)
                    .testTag("settings_scroll_container"),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // 1. Profile
                SettingsSectionCard(
                    title = stringResource(R.string.settings_section_profile),
                    icon = Icons.Outlined.PersonOutline,
                    borderWidth = borderWidth
                ) {
                    Text(
                        text = stringResource(R.string.settings_name_label),
                        style = MaterialTheme.typography.titleMedium,
                        color = MobTextPrimary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.settings_name_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MobTextSecondary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = preferences.userName,
                        onValueChange = onUserNameChange,
                        singleLine = true,
                        placeholder = {
                            Text(
                                text = stringResource(R.string.settings_name_placeholder),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MobTextSecondary
                            )
                        },
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MobTextPrimary),
                        shape = RoundedCornerShape(16.dp),
                        colors = settingsTextFieldColors(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_name_input")
                    )

                    SettingsDivider()

                    Text(
                        text = stringResource(R.string.settings_account_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MobTextPrimary
                    )
                    Spacer(modifier = Modifier.height(6.dp))

                    if (authState.isSignedIn) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(MobElevatedSurface)
                                .border(borderWidth, MobDivider, RoundedCornerShape(16.dp))
                                .padding(14.dp)
                                .testTag("account_signed_in_card"),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.settings_account_signed_in_label),
                                style = MaterialTheme.typography.labelLarge,
                                color = MobSuccess
                            )
                            val primaryIdentity = authState.email?.takeIf { it.isNotBlank() }
                                ?: authState.user?.displayName?.takeIf { it.isNotBlank() }
                                ?: authState.uid.orEmpty()
                            Text(
                                text = primaryIdentity,
                                style = MaterialTheme.typography.titleMedium,
                                color = MobTextPrimary,
                                modifier = Modifier.testTag("account_signed_in_email")
                            )
                            Text(
                                text = stringResource(
                                    R.string.settings_account_uid_format,
                                    authState.uid.orEmpty()
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MobTextSecondary,
                                modifier = Modifier.testTag("account_signed_in_uid")
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            OutlinedButton(
                                onClick = onSignOut,
                                enabled = !authState.isLoading,
                                shape = RoundedCornerShape(16.dp),
                                border = androidx.compose.foundation.BorderStroke(borderWidth, MobDivider),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MobAccentLavender),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .heightIn(min = 48.dp)
                                    .testTag("google_sign_out_button")
                            ) {
                                if (authState.isLoading) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = MobAccentLavender
                                    )
                                } else {
                                    Text(
                                        text = stringResource(R.string.settings_account_sign_out_btn),
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }
                            }
                        }
                    } else {
                        Text(
                            text = stringResource(R.string.settings_account_signed_out_desc),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MobTextSecondary
                        )
                        if (!authState.isConfigured) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.settings_account_config_missing),
                                style = MaterialTheme.typography.bodySmall,
                                color = MobWarning,
                                modifier = Modifier.testTag("account_config_missing_notice")
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = onSignInWithGoogle,
                            enabled = !authState.isLoading,
                            shape = RoundedCornerShape(16.dp),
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
                            if (authState.isLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = MobInkOnAccent
                                )
                            } else {
                                Text(
                                    text = stringResource(R.string.settings_account_sign_in_btn),
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                    }

                    if (!authState.errorMessage.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        BackupInlineStatusCard(
                            message = authState.errorMessage,
                            isError = true,
                            onDismiss = onClearAuthError
                        )
                    }
                }

                // 2. Voice
                SettingsSectionCard(
                    title = stringResource(R.string.settings_section_voice),
                    icon = Icons.Outlined.RecordVoiceOver,
                    borderWidth = borderWidth
                ) {
                    Text(
                        text = stringResource(R.string.settings_mode_label),
                        style = MaterialTheme.typography.titleMedium,
                        color = MobTextPrimary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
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
                    TtsProviderMode.entries.forEach { ttsMode ->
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

                    SettingsDivider()

                    PersonalVoiceCatalogSection(
                        preferences = preferences,
                        authState = authState,
                        personalVoiceState = personalVoiceState,
                        voiceOutputState = voiceOutputState,
                        voiceCloningState = voiceCloningState,
                        borderWidth = borderWidth,
                        onLoadVoiceCatalog = onLoadVoiceCatalog,
                        onSelectPersonalVoice = onSelectPersonalVoice,
                        onResetDefaultVoice = onResetDefaultVoice,
                        onPreviewVoice = onPreviewVoice,
                        onStopVoicePreview = onStopVoicePreview,
                        onClearPersonalVoiceError = onClearPersonalVoiceError,
                        onOpenVoiceCloning = onOpenVoiceCloning,
                        onRequestDeleteCustomVoice = onRequestDeleteCustomVoice
                    )
                }

                // 3. Language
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

                // 4. Notifications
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

                // 5. Permissions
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
                                micLauncher.launch(Manifest.permission.RECORD_AUDIO)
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
                                notificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                openAppDetailsSettings(context)
                            }
                        }
                    )
                }

                // 6. Appearance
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
                        ColorSwatchDot(MobAccentLavender, MobAccentLavender)
                        ColorSwatchDot(MobAccentLavender.copy(alpha = 0.7f), MobDivider)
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

                // 7. Accessibility (wrapping FlowRow so Extra Large + high Android fontScale never clips)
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

                // 8. Privacy & Data (Local Data Protection + Cloud AI Consent + Voice Provider Consent)
                SettingsSectionCard(
                    title = stringResource(R.string.settings_section_privacy),
                    icon = Icons.Outlined.Security,
                    borderWidth = borderWidth
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Lock,
                            contentDescription = null,
                            tint = when (backupState.localEncryptionStatus) {
                                LocalEncryptionStatus.ACTIVE -> MobSuccess
                                LocalEncryptionStatus.KEY_INVALIDATED -> MobWarning
                                LocalEncryptionStatus.UNAVAILABLE -> MobWarning
                            },
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.privacy_local_data_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MobTextPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = when (backupState.localEncryptionStatus) {
                            LocalEncryptionStatus.ACTIVE -> stringResource(R.string.privacy_local_status_active)
                            LocalEncryptionStatus.KEY_INVALIDATED -> stringResource(R.string.privacy_local_status_invalidated)
                            LocalEncryptionStatus.UNAVAILABLE -> stringResource(R.string.privacy_local_status_unavailable)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (backupState.localEncryptionStatus == LocalEncryptionStatus.ACTIVE) {
                            MobTextSecondary
                        } else {
                            MobWarning
                        },
                        modifier = Modifier.testTag("local_encryption_status_text")
                    )

                    SettingsDivider()

                    SettingsToggleRow(
                        title = stringResource(R.string.privacy_save_history_label),
                        subtitle = if (preferences.saveHistoryLocally) {
                            stringResource(R.string.privacy_save_history_on, totalSavedCount)
                        } else {
                            stringResource(R.string.privacy_save_history_off)
                        },
                        checked = preferences.saveHistoryLocally,
                        onCheckedChange = onToggleSaveHistoryLocally,
                        modifier = Modifier.testTag("settings_save_history_switch")
                    )

                    SettingsDivider()

                    SettingsToggleRow(
                        title = stringResource(R.string.privacy_cloud_ai_label),
                        subtitle = stringResource(R.string.privacy_cloud_ai_desc),
                        checked = preferences.cloudAiConsent,
                        onCheckedChange = onToggleCloudAiConsent,
                        modifier = Modifier.testTag("settings_cloud_ai_consent_switch")
                    )

                    SettingsDivider()

                    SettingsToggleRow(
                        title = stringResource(R.string.privacy_cloud_voice_label),
                        subtitle = stringResource(R.string.privacy_cloud_voice_desc),
                        checked = preferences.cloudVoiceConsent,
                        onCheckedChange = onToggleCloudVoiceConsent,
                        modifier = Modifier.testTag("settings_cloud_voice_consent_switch")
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

                    Spacer(modifier = Modifier.height(14.dp))

                    OutlinedButton(
                        onClick = { showClearHistoryDialog = true },
                        enabled = totalSavedCount > 0,
                        shape = RoundedCornerShape(18.dp),
                        border = androidx.compose.foundation.BorderStroke(
                            borderWidth,
                            if (totalSavedCount > 0) MobError.copy(alpha = 0.75f) else MobDivider
                        ),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MobError,
                            disabledContentColor = MobTextSecondary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("clear_all_history_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteSweep,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.privacy_clear_history_btn, totalSavedCount),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }

                // 9. Encrypted Google Drive Backup
                SettingsSectionCard(
                    title = stringResource(R.string.settings_section_backup),
                    icon = Icons.Outlined.Backup,
                    borderWidth = borderWidth
                ) {
                    // Operation feedback
                    when (val op = backupState.operationState) {
                        BackupOperationState.Idle -> Unit
                        is BackupOperationState.InProgress -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MobElevatedSurface)
                                    .padding(12.dp)
                                    .testTag("backup_status_progress")
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MobAccentLavender
                                )
                                Text(
                                    text = op.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MobTextPrimary
                                )
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                        }
                        is BackupOperationState.Success -> {
                            BackupInlineStatusCard(
                                message = op.message,
                                isError = false,
                                onDismiss = onClearBackupOperationState
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                        }
                        is BackupOperationState.Error -> {
                            BackupInlineStatusCard(
                                message = op.message,
                                isError = true,
                                onDismiss = onClearBackupOperationState
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                        }
                    }

                    // Google Drive Connection
                    Text(
                        text = if (preferences.googleDriveConnected) {
                            stringResource(R.string.backup_drive_connected_title)
                        } else {
                            stringResource(R.string.backup_drive_disconnected_title)
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = if (preferences.googleDriveConnected) MobSuccess else MobTextPrimary
                    )
                    if (preferences.googleDriveConnected && preferences.googleDriveAccountEmail.isNotBlank()) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = preferences.googleDriveAccountEmail,
                            style = MaterialTheme.typography.labelMedium,
                            color = MobAccentLavender
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.backup_drive_scope_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MobTextSecondary
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    if (!preferences.googleDriveConnected) {
                        Button(
                            onClick = onConnectGoogleDrive,
                            enabled = backupState.operationState !is BackupOperationState.InProgress,
                            shape = RoundedCornerShape(18.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MobAccentLavender,
                                contentColor = MobInkOnAccent
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 50.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("connect_google_drive_button")
                        ) {
                            Text(
                                text = stringResource(R.string.backup_connect_drive_btn),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    } else {
                        OutlinedButton(
                            onClick = onRefreshDriveStatus,
                            enabled = backupState.operationState !is BackupOperationState.InProgress,
                            shape = RoundedCornerShape(16.dp),
                            border = androidx.compose.foundation.BorderStroke(borderWidth, MobDivider),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MobAccentLavender),
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.backup_refresh_drive_btn),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }

                    SettingsDivider()

                    // Encryption & Recovery Passphrase
                    Text(
                        text = stringResource(R.string.backup_recovery_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MobTextPrimary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (preferences.hasRecoveryCredential) {
                            stringResource(R.string.backup_recovery_configured)
                        } else {
                            stringResource(R.string.backup_recovery_missing)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (preferences.hasRecoveryCredential) MobTextSecondary else MobWarning
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = {
                            passphraseInput = ""
                            passphraseConfirm = ""
                            passphraseError = null
                            showRecoveryPassphraseDialog = true
                        },
                        shape = RoundedCornerShape(16.dp),
                        border = androidx.compose.foundation.BorderStroke(borderWidth, MobDivider),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MobAccentLavender),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("set_recovery_passphrase_button")
                    ) {
                        Text(
                            text = if (preferences.hasRecoveryCredential) {
                                stringResource(R.string.backup_recovery_change_btn)
                            } else {
                                stringResource(R.string.backup_recovery_set_btn)
                            },
                            style = MaterialTheme.typography.labelLarge
                        )
                    }

                    SettingsDivider()

                    // Storage Usage
                    Text(
                        text = stringResource(R.string.backup_storage_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MobTextPrimary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(
                            R.string.backup_estimated_size,
                            formatBytesReadable(backupState.estimatedBackupBytes)
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MobTextSecondary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    val quota = backupState.storageQuota
                    Text(
                        text = when {
                            quota == null -> stringResource(R.string.backup_drive_quota_unknown)
                            quota.isUnlimited -> stringResource(
                                R.string.backup_drive_quota_unlimited,
                                formatBytesReadable(quota.usageBytes)
                            )
                            else -> stringResource(
                                R.string.backup_drive_quota_bounded,
                                formatBytesReadable(quota.usageBytes),
                                formatBytesReadable(quota.limitBytes ?: 0L),
                                formatBytesReadable(quota.remainingBytes ?: 0L)
                            )
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MobTextSecondary,
                        modifier = Modifier.testTag("drive_storage_quota_text")
                    )

                    SettingsDivider()

                    // Backup & Restore Actions
                    Text(
                        text = stringResource(R.string.backup_actions_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MobTextPrimary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (preferences.lastBackupTimestampMs > 0L) {
                            stringResource(
                                R.string.backup_last_status_some,
                                formatTimestampReadable(preferences.lastBackupTimestampMs),
                                formatBytesReadable(preferences.lastBackupSizeBytes)
                            )
                        } else {
                            stringResource(R.string.backup_last_status_none)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MobTextSecondary
                    )
                    if (preferences.lastBackupStatus.isNotBlank()) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = preferences.lastBackupStatus,
                            style = MaterialTheme.typography.labelMedium,
                            color = MobAccentLavender
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Button(
                        onClick = onTriggerManualBackup,
                        enabled = preferences.googleDriveConnected &&
                            preferences.hasRecoveryCredential &&
                            backupState.operationState !is BackupOperationState.InProgress,
                        shape = RoundedCornerShape(18.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MobAccentLavender,
                            contentColor = MobInkOnAccent,
                            disabledContainerColor = MobElevatedSurface,
                            disabledContentColor = MobTextSecondary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("backup_now_button")
                    ) {
                        Text(
                            text = stringResource(R.string.backup_now_btn),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    SettingsToggleRow(
                        title = stringResource(R.string.backup_auto_toggle_title),
                        subtitle = stringResource(R.string.backup_auto_toggle_desc),
                        checked = preferences.autoBackupEnabled,
                        onCheckedChange = onToggleAutoBackup,
                        modifier = Modifier.testTag("auto_backup_switch")
                    )

                    if (preferences.googleDriveConnected) {
                        SettingsDivider()

                        Text(
                            text = stringResource(R.string.backup_history_heading),
                            style = MaterialTheme.typography.titleMedium,
                            color = MobTextPrimary
                        )
                        Spacer(modifier = Modifier.height(8.dp))

                        if (backupState.backups.isEmpty()) {
                            Text(
                                text = stringResource(R.string.backup_history_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MobTextSecondary
                            )
                        } else {
                            backupState.backups.forEach { entry ->
                                DriveBackupHistoryRow(
                                    entry = entry,
                                    borderWidth = borderWidth,
                                    enabled = backupState.operationState !is BackupOperationState.InProgress,
                                    onRestoreClick = { onPrepareRestore(entry, null) },
                                    onDeleteClick = { onDeleteDriveBackup(entry.fileId) }
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                            }
                        }

                        SettingsDivider()

                        // Disconnect & Delete Cloud Backups
                        OutlinedButton(
                            onClick = { pendingDisconnectDeleteCloud = false },
                            shape = RoundedCornerShape(16.dp),
                            border = androidx.compose.foundation.BorderStroke(borderWidth, MobDivider),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MobTextPrimary),
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .testTag("disconnect_drive_button")
                        ) {
                            Text(
                                text = stringResource(R.string.backup_disconnect_btn),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        OutlinedButton(
                            onClick = { pendingDisconnectDeleteCloud = true },
                            shape = RoundedCornerShape(16.dp),
                            border = androidx.compose.foundation.BorderStroke(borderWidth, MobError.copy(alpha = 0.7f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MobError),
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .testTag("disconnect_delete_drive_button")
                        ) {
                            Text(
                                text = stringResource(R.string.backup_disconnect_delete_btn),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }

                // 10. About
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
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.settings_about_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MobTextSecondary
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    if (showClearHistoryDialog) {
        AlertDialog(
            onDismissRequest = { showClearHistoryDialog = false },
            containerColor = MobSurface,
            titleContentColor = MobTextPrimary,
            textContentColor = MobTextSecondary,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    text = stringResource(R.string.clear_all_history_title),
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.clear_all_history_body, totalSavedCount),
                    style = MaterialTheme.typography.bodyLarge
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearHistoryDialog = false
                        onClearAllHistory()
                    },
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MobError,
                        contentColor = MobInkOnAccent
                    ),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("confirm_clear_history_button")
                ) {
                    Text(
                        text = stringResource(R.string.clear_all_action),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showClearHistoryDialog = false },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text(
                        text = stringResource(R.string.cancel_action),
                        style = MaterialTheme.typography.labelLarge,
                        color = MobTextSecondary
                    )
                }
            },
            modifier = Modifier.testTag("confirm_clear_history_dialog")
        )
    }

    if (showRecoveryPassphraseDialog) {
        val mismatchMessage = stringResource(R.string.backup_recovery_mismatch)
        AlertDialog(
            onDismissRequest = { showRecoveryPassphraseDialog = false },
            containerColor = MobSurface,
            titleContentColor = MobTextPrimary,
            textContentColor = MobTextSecondary,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    text = stringResource(R.string.backup_recovery_dialog_title),
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.backup_recovery_dialog_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MobTextSecondary
                    )
                    OutlinedTextField(
                        value = passphraseInput,
                        onValueChange = {
                            passphraseInput = it
                            passphraseError = null
                        },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        label = { Text(stringResource(R.string.backup_recovery_input_label)) },
                        colors = settingsTextFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = passphraseConfirm,
                        onValueChange = {
                            passphraseConfirm = it
                            passphraseError = null
                        },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        label = { Text(stringResource(R.string.backup_recovery_confirm_label)) },
                        colors = settingsTextFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    passphraseError?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.labelMedium,
                            color = MobError
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = passphraseInput.trim()
                        if (trimmed.length < 8 || trimmed != passphraseConfirm.trim()) {
                            passphraseError = mismatchMessage
                        } else {
                            onSetRecoveryPassphrase(trimmed)
                            passphraseInput = ""
                            passphraseConfirm = ""
                            showRecoveryPassphraseDialog = false
                        }
                    },
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MobAccentLavender,
                        contentColor = MobInkOnAccent
                    ),
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text(
                        text = stringResource(R.string.backup_recovery_save_action),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        passphraseInput = ""
                        passphraseConfirm = ""
                        showRecoveryPassphraseDialog = false
                    },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text(
                        text = stringResource(R.string.cancel_action),
                        style = MaterialTheme.typography.labelLarge,
                        color = MobTextSecondary
                    )
                }
            }
        )
    }

    backupState.entryNeedingPassphrase?.let { entry ->
        AlertDialog(
            onDismissRequest = {
                unlockPassphraseInput = ""
                onCancelPendingRestore()
            },
            containerColor = MobSurface,
            titleContentColor = MobTextPrimary,
            textContentColor = MobTextSecondary,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    text = stringResource(R.string.backup_unlock_dialog_title),
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.backup_unlock_dialog_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MobTextSecondary
                    )
                    OutlinedTextField(
                        value = unlockPassphraseInput,
                        onValueChange = { unlockPassphraseInput = it },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        label = { Text(stringResource(R.string.backup_recovery_input_label)) },
                        colors = settingsTextFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val candidate = unlockPassphraseInput.trim()
                        unlockPassphraseInput = ""
                        onPrepareRestore(entry, candidate)
                    },
                    enabled = unlockPassphraseInput.isNotBlank(),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MobAccentLavender,
                        contentColor = MobInkOnAccent
                    ),
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text(
                        text = stringResource(R.string.backup_unlock_action),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        unlockPassphraseInput = ""
                        onCancelPendingRestore()
                    },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text(
                        text = stringResource(R.string.cancel_action),
                        style = MaterialTheme.typography.labelLarge,
                        color = MobTextSecondary
                    )
                }
            }
        )
    }

    backupState.pendingRestorePreview?.let { preview ->
        AlertDialog(
            onDismissRequest = onCancelPendingRestore,
            containerColor = MobSurface,
            titleContentColor = MobTextPrimary,
            textContentColor = MobTextSecondary,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    text = stringResource(R.string.backup_restore_preview_title),
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Text(
                    text = stringResource(
                        R.string.backup_restore_preview_body,
                        preview.payload.conversations.size,
                        preview.payload.messages.size,
                        preview.conflictingConversationCount
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MobTextSecondary
                )
            },
            confirmButton = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onConfirmRestore(RestoreConflictMode.MERGE_KEEP_LOCAL) },
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MobAccentLavender,
                            contentColor = MobInkOnAccent
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                    ) {
                        Text(
                            text = stringResource(R.string.backup_restore_merge_btn),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                    OutlinedButton(
                        onClick = { onConfirmRestore(RestoreConflictMode.REPLACE_ALL) },
                        shape = RoundedCornerShape(16.dp),
                        border = androidx.compose.foundation.BorderStroke(borderWidth, MobError.copy(alpha = 0.7f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MobError),
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                    ) {
                        Text(
                            text = stringResource(R.string.backup_restore_replace_btn),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onCancelPendingRestore,
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text(
                        text = stringResource(R.string.cancel_action),
                        style = MaterialTheme.typography.labelLarge,
                        color = MobTextSecondary
                    )
                }
            }
        )
    }

    pendingDisconnectDeleteCloud?.let { deleteCloud ->
        AlertDialog(
            onDismissRequest = { pendingDisconnectDeleteCloud = null },
            containerColor = MobSurface,
            titleContentColor = MobTextPrimary,
            textContentColor = MobTextSecondary,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    text = stringResource(R.string.backup_disconnect_dialog_title),
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Text(
                    text = stringResource(
                        if (deleteCloud) {
                            R.string.backup_disconnect_delete_body
                        } else {
                            R.string.backup_disconnect_keep_body
                        }
                    ),
                    style = MaterialTheme.typography.bodyLarge
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDisconnectDeleteCloud = null
                        onDisconnectGoogleDrive(deleteCloud)
                    },
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (deleteCloud) MobError else MobAccentLavender,
                        contentColor = MobInkOnAccent
                    ),
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text(
                        text = stringResource(
                            if (deleteCloud) {
                                R.string.backup_disconnect_delete_confirm
                            } else {
                                R.string.backup_disconnect_confirm
                            }
                        ),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDisconnectDeleteCloud = null },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text(
                        text = stringResource(R.string.cancel_action),
                        style = MaterialTheme.typography.labelLarge,
                        color = MobTextSecondary
                    )
                }
            }
        )
    }

    if (voiceCloningState.isSheetOpen && authState.isSignedIn) {
        VoiceCloningOverlay(
            state = voiceCloningState,
            borderWidth = borderWidth,
            onNameChange = onVoiceCloneNameChange,
            onDescriptionChange = onVoiceCloneDescriptionChange,
            onConsentChange = onSpeakerConsentChange,
            onStartRecording = onStartVoiceCloneRecording,
            onStopRecording = onStopVoiceCloneRecording,
            onCancelRecording = onCancelVoiceCloneRecording,
            onAudioFileSelected = onVoiceCloneFileSelected,
            onMicPermissionDenied = onVoiceCloneMicPermissionDenied,
            onDiscardSample = onDiscardVoiceCloneSample,
            onClearError = onClearVoiceCloneError,
            onSubmit = onSubmitVoiceClone,
            onDismiss = onCloseVoiceCloning
        )
    }

    voiceCloningState.pendingDeleteVoice?.let { voice ->
        DeleteCustomVoiceDialog(
            voice = voice,
            onConfirm = onConfirmDeleteCustomVoice,
            onDismiss = onDismissDeleteCustomVoice
        )
    }
}

@Composable
private fun DriveBackupHistoryRow(
    entry: DriveBackupEntry,
    borderWidth: androidx.compose.ui.unit.Dp,
    enabled: Boolean,
    onRestoreClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MobBackgroundBlack.copy(alpha = 0.45f))
            .border(borderWidth, MobDivider, shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                text = if (entry.createdAtMs > 0L) {
                    formatTimestampReadable(entry.createdAtMs)
                } else {
                    entry.modifiedTimeIso.ifBlank { entry.fileName }
                },
                style = MaterialTheme.typography.titleMedium,
                color = MobTextPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "${entry.conversationCount} chats · ${entry.messageCount} messages · ${formatBytesReadable(entry.sizeBytes)}",
                style = MaterialTheme.typography.bodyMedium,
                color = MobTextSecondary
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                onClick = onRestoreClick,
                enabled = enabled,
                shape = RoundedCornerShape(14.dp),
                border = androidx.compose.foundation.BorderStroke(borderWidth, MobDivider),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MobAccentLavender),
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Icon(
                    imageVector = Icons.Outlined.Restore,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.backup_restore_btn),
                    style = MaterialTheme.typography.labelLarge
                )
            }

            IconButton(
                onClick = onDeleteClick,
                enabled = enabled,
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = stringResource(R.string.backup_delete_one_cd),
                    tint = MobTextSecondary
                )
            }
        }
    }
}

@Composable
private fun PersonalVoiceCatalogSection(
    preferences: UserPreferences,
    authState: MobAuthState,
    personalVoiceState: PersonalVoiceUiState,
    voiceOutputState: VoiceOutputState,
    voiceCloningState: VoiceCloningUiState,
    borderWidth: androidx.compose.ui.unit.Dp,
    onLoadVoiceCatalog: () -> Unit,
    onSelectPersonalVoice: (VoiceProfile) -> Unit,
    onResetDefaultVoice: () -> Unit,
    onPreviewVoice: (VoiceProfile) -> Unit,
    onStopVoicePreview: () -> Unit,
    onClearPersonalVoiceError: () -> Unit,
    onOpenVoiceCloning: () -> Unit,
    onRequestDeleteCustomVoice: (VoiceProfile) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("personal_voice_section"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = stringResource(R.string.settings_personal_voice_title),
            style = MaterialTheme.typography.titleMedium,
            color = MobTextPrimary
        )

        if (!authState.isSignedIn) {
            Text(
                text = stringResource(R.string.settings_personal_voice_signed_out_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MobTextSecondary,
                modifier = Modifier.testTag("personal_voice_signed_out_hint")
            )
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
                    shape = RoundedCornerShape(14.dp),
                    border = androidx.compose.foundation.BorderStroke(borderWidth, MobDivider),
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
        } else if (preferences.voiceGatewayUrl.trim().isEmpty()) {
            Text(
                text = stringResource(R.string.settings_personal_voice_gateway_needed),
                style = MaterialTheme.typography.bodySmall,
                color = MobWarning,
                modifier = Modifier.testTag("personal_voice_gateway_notice")
            )
        }

        Button(
            onClick = onOpenVoiceCloning,
            shape = RoundedCornerShape(16.dp),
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
            shape = RoundedCornerShape(16.dp),
            border = androidx.compose.foundation.BorderStroke(borderWidth, MobDivider),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MobAccentLavender),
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
                    .background(if (isSelected) MobElevatedSurface else MobBackgroundBlack.copy(alpha = 0.45f))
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
                        color = if (isSelected) MobAccentLavender else MobTextPrimary,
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
                        shape = RoundedCornerShape(14.dp),
                        border = androidx.compose.foundation.BorderStroke(borderWidth, MobDivider),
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
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isSelected) MobElevatedSurface else MobAccentLavender,
                            contentColor = if (isSelected) MobAccentLavender else MobInkOnAccent
                        ),
                        border = if (isSelected) {
                            androidx.compose.foundation.BorderStroke(borderWidth, MobAccentLavender)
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

@Composable
private fun BackupInlineStatusCard(
    message: String,
    isError: Boolean,
    onDismiss: () -> Unit
) {
    val bg = if (isError) MobErrorContainer else MobElevatedSurface
    val border = if (isError) MobError.copy(alpha = 0.65f) else MobSuccess.copy(alpha = 0.55f)
    val textColor = if (isError) MobError else MobSuccess
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(14.dp))
            .padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = textColor,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = onDismiss) {
            Text(
                text = stringResource(R.string.dismiss_action),
                style = MaterialTheme.typography.labelLarge,
                color = textColor
            )
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    icon: ImageVector,
    borderWidth: androidx.compose.ui.unit.Dp,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(MobSurface)
            .border(borderWidth, MobDivider, RoundedCornerShape(22.dp))
            .padding(20.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(bottom = 14.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MobAccentLavender,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MobTextPrimary,
                modifier = Modifier.semantics { heading() }
            )
        }
        content()
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(
        thickness = 1.dp,
        color = MobDivider,
        modifier = Modifier.padding(vertical = 14.dp)
    )
}

@Composable
private fun SettingsOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    borderWidth: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clip(shape)
            .background(if (selected) MobElevatedSurface else MobBackgroundBlack.copy(alpha = 0.4f))
            .border(
                width = borderWidth,
                color = if (selected) MobAccentLavender else MobDivider,
                shape = shape
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = if (selected) MobAccentLavender else MobTextPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MobTextSecondary
            )
        }
        Box(
            modifier = Modifier
                .size(16.dp)
                .clip(CircleShape)
                .background(if (selected) MobAccentLavender else Color.Transparent)
                .border(1.5.dp, if (selected) MobAccentLavender else MobTextSecondary, CircleShape)
        )
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MobTextPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MobTextSecondary
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MobInkOnAccent,
                checkedTrackColor = MobAccentLavender,
                uncheckedThumbColor = MobTextSecondary,
                uncheckedTrackColor = MobElevatedSurface,
                uncheckedBorderColor = MobDivider
            )
        )
    }
}

@Composable
private fun SettingsPillChoice(
    label: String,
    selected: Boolean,
    borderWidth: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(if (selected) MobAccentLavender else MobElevatedSurface)
            .border(
                width = borderWidth,
                color = if (selected) MobAccentLavender else MobDivider,
                shape = shape
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) MobInkOnAccent else MobTextPrimary,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun PermissionStatusRow(
    title: String,
    granted: Boolean,
    actionLabel: String,
    borderWidth: androidx.compose.ui.unit.Dp,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MobTextPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = if (granted) {
                    stringResource(R.string.settings_perm_granted)
                } else {
                    stringResource(R.string.settings_perm_not_granted)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (granted) MobSuccess else MobWarning
            )
        }
        OutlinedButton(
            onClick = onAction,
            shape = RoundedCornerShape(16.dp),
            border = androidx.compose.foundation.BorderStroke(borderWidth, MobDivider),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MobAccentLavender),
            modifier = Modifier.minimumInteractiveComponentSize()
        ) {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelLarge
            )
        }
    }
}

@Composable
private fun ColorSwatchDot(
    fill: Color,
    border: Color
) {
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(fill)
            .border(1.dp, border, CircleShape)
    )
}

@Composable
private fun settingsTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = MobTextPrimary,
    unfocusedTextColor = MobTextPrimary,
    focusedContainerColor = MobElevatedSurface,
    unfocusedContainerColor = MobElevatedSurface,
    focusedBorderColor = MobAccentLavender,
    unfocusedBorderColor = MobDivider,
    cursorColor = MobAccentLavender
)

private fun formatBytesReadable(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.getDefault(), "%.1f KB", bytes / kb)
        bytes < 1024L * 1024L * 1024L -> String.format(Locale.getDefault(), "%.1f MB", bytes / mb)
        else -> String.format(Locale.getDefault(), "%.2f GB", bytes / gb)
    }
}

private fun formatTimestampReadable(timestampMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(timestampMs))

private fun hasPermission(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun hasNotificationPermission(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        hasPermission(context, Manifest.permission.POST_NOTIFICATIONS)
    } else {
        true
    }
}

private fun openAppDetailsSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null)
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
}
