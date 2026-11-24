package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Security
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
import com.example.R
import com.example.auth.MobAuthState
import com.example.backup.BackupOperationState
import com.example.backup.DriveBackupEntry
import com.example.data.security.LocalEncryptionStatus
import com.example.model.UserPreferences
import com.example.ui.components.BackupInlineStatusCard
import com.example.ui.components.MobLogo
import com.example.ui.components.SettingsDivider
import com.example.ui.components.SettingsSectionCard
import com.example.ui.components.SettingsSubPageScaffold
import com.example.ui.components.SettingsToggleRow
import com.example.ui.components.formatBytesReadable
import com.example.ui.components.formatTimestampReadable
import com.example.ui.components.settingsTextFieldColors
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobElevatedSurface
import com.example.ui.theme.MobError
import com.example.ui.theme.MobInkOnAccent
import com.example.ui.theme.MobSuccess
import com.example.ui.theme.MobTextPrimary
import com.example.ui.theme.MobTextSecondary
import com.example.ui.theme.MobWarning
import com.example.viewmodel.BackupUiState

@Composable
fun MobAccountSubPage(
    authState: MobAuthState,
    borderWidth: Dp,
    onSignInWithGoogle: () -> Unit,
    onSignOut: () -> Unit,
    onClearAuthError: () -> Unit,
    onBack: () -> Unit
) {
    SettingsSubPageScaffold(
        title = stringResource(R.string.mob_account_title),
        backContentDescription = stringResource(R.string.cd_navigate_back),
        onBack = onBack
    ) {
        SettingsSectionCard(
            title = stringResource(R.string.settings_account_title),
            icon = Icons.Outlined.PersonOutline,
            borderWidth = borderWidth
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(bottom = 12.dp)
            ) {
                MobLogo(height = 44.dp)
                Column {
                    Text(
                        text = stringResource(R.string.mob_account_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MobTextPrimary
                    )
                    Text(
                        text = stringResource(R.string.mob_account_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MobTextSecondary
                    )
                }
            }

            FirebaseGoogleAccountContent(
                authState = authState,
                borderWidth = borderWidth,
                onSignInWithGoogle = onSignInWithGoogle,
                onSignOut = onSignOut,
                onClearAuthError = onClearAuthError
            )
        }
    }
}

@Composable
fun EditProfileSubPage(
    preferences: UserPreferences,
    authState: MobAuthState,
    borderWidth: Dp,
    onUserNameChange: (String) -> Unit,
    onBack: () -> Unit
) {
    SettingsSubPageScaffold(
        title = stringResource(R.string.edit_profile_title),
        backContentDescription = stringResource(R.string.cd_navigate_back),
        onBack = onBack
    ) {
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

            if (authState.isSignedIn) {
                SettingsDivider()
                Text(
                    text = stringResource(R.string.settings_account_signed_in_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MobSuccess
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = authState.email ?: authState.user?.displayName ?: authState.uid.orEmpty(),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MobTextPrimary
                )
            }
        }
    }
}

@Composable
fun GoogleAccountSubPage(
    preferences: UserPreferences,
    authState: MobAuthState,
    backupState: BackupUiState,
    borderWidth: Dp,
    onSignInWithGoogle: () -> Unit,
    onSignOut: () -> Unit,
    onClearAuthError: () -> Unit,
    onConnectGoogleDrive: () -> Unit,
    onRefreshDriveStatus: () -> Unit,
    onOpenRecoveryPassphraseDialog: () -> Unit,
    onTriggerManualBackup: () -> Unit,
    onToggleAutoBackup: (Boolean) -> Unit,
    onPrepareRestore: (DriveBackupEntry, String?) -> Unit,
    onDeleteDriveBackup: (String) -> Unit,
    onRequestDisconnectDrive: (Boolean) -> Unit,
    onClearBackupOperationState: () -> Unit,
    onBack: () -> Unit
) {
    SettingsSubPageScaffold(
        title = stringResource(R.string.google_account_title),
        backContentDescription = stringResource(R.string.cd_navigate_back),
        onBack = onBack
    ) {
        SettingsSectionCard(
            title = stringResource(R.string.google_account_title),
            icon = Icons.Outlined.PersonOutline,
            borderWidth = borderWidth
        ) {
            FirebaseGoogleAccountContent(
                authState = authState,
                borderWidth = borderWidth,
                onSignInWithGoogle = onSignInWithGoogle,
                onSignOut = onSignOut,
                onClearAuthError = onClearAuthError
            )
        }

        SettingsSectionCard(
            title = stringResource(R.string.settings_section_backup),
            icon = Icons.Outlined.Backup,
            borderWidth = borderWidth
        ) {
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
                    shape = RoundedCornerShape(999.dp),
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
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(borderWidth, MobDivider),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MobTextPrimary),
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
                onClick = onOpenRecoveryPassphraseDialog,
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(borderWidth, MobDivider),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MobTextPrimary),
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
                shape = RoundedCornerShape(999.dp),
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

                OutlinedButton(
                    onClick = { onRequestDisconnectDrive(false) },
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(borderWidth, MobDivider),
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
                    onClick = { onRequestDisconnectDrive(true) },
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(borderWidth, MobError.copy(alpha = 0.7f)),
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
    }
}

@Composable
fun AccountPrivacySubPage(
    preferences: UserPreferences,
    totalSavedCount: Int,
    backupState: BackupUiState,
    borderWidth: Dp,
    onToggleSaveHistoryLocally: (Boolean) -> Unit,
    onToggleCloudAiConsent: (Boolean) -> Unit,
    onToggleCloudVoiceConsent: (Boolean) -> Unit,
    onRequestClearHistory: () -> Unit,
    onBack: () -> Unit
) {
    SettingsSubPageScaffold(
        title = stringResource(R.string.account_privacy_title),
        backContentDescription = stringResource(R.string.cd_navigate_back),
        onBack = onBack
    ) {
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
                        LocalEncryptionStatus.KEY_INVALIDATED,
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
                onClick = onRequestClearHistory,
                enabled = totalSavedCount > 0,
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(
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
    }
}

@Composable
fun FirebaseGoogleAccountContent(
    authState: MobAuthState,
    borderWidth: Dp,
    onSignInWithGoogle: () -> Unit,
    onSignOut: () -> Unit,
    onClearAuthError: () -> Unit
) {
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
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(borderWidth, MobDivider),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MobTextPrimary),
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
        Spacer(modifier = Modifier.height(12.dp))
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

@Composable
private fun DriveBackupHistoryRow(
    entry: DriveBackupEntry,
    borderWidth: Dp,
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
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(borderWidth, MobDivider),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MobTextPrimary),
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
