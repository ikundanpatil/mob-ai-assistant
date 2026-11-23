package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.backup.DriveBackupEntry
import com.example.backup.RestoreConflictMode
import com.example.backup.RestorePreview
import com.example.ui.components.settingsTextFieldColors
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobError
import com.example.ui.theme.MobInkOnAccent
import com.example.ui.theme.MobSurface
import com.example.ui.theme.MobTextPrimary
import com.example.ui.theme.MobTextSecondary

@Composable
fun ClearHistoryConfirmationDialog(
    totalSavedCount: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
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
                onClick = onConfirm,
                shape = RoundedCornerShape(999.dp),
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
                onClick = onDismiss,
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

@Composable
fun RecoveryPassphraseDialog(
    passphraseInput: String,
    passphraseConfirm: String,
    passphraseError: String?,
    onPassphraseInputChange: (String) -> Unit,
    onPassphraseConfirmChange: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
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
                    onValueChange = onPassphraseInputChange,
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    label = { Text(stringResource(R.string.backup_recovery_input_label)) },
                    colors = settingsTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = passphraseConfirm,
                    onValueChange = onPassphraseConfirmChange,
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
                onClick = onSave,
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.White,
                    contentColor = MobBackgroundBlack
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
                onClick = onDismiss,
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

@Composable
fun UnlockBackupPassphraseDialog(
    entry: DriveBackupEntry,
    unlockPassphraseInput: String,
    onUnlockInputChange: (String) -> Unit,
    onUnlock: (DriveBackupEntry) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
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
                    onValueChange = onUnlockInputChange,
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
                onClick = { onUnlock(entry) },
                enabled = unlockPassphraseInput.isNotBlank(),
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.White,
                    contentColor = MobBackgroundBlack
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
                onClick = onDismiss,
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

@Composable
fun RestorePreviewConfirmationDialog(
    preview: RestorePreview,
    borderWidth: Dp,
    onConfirmRestore: (RestoreConflictMode) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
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
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = MobBackgroundBlack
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
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(borderWidth, MobError.copy(alpha = 0.7f)),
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
                onClick = onDismiss,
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

@Composable
fun DisconnectDriveDialog(
    deleteCloud: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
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
                onClick = onConfirm,
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (deleteCloud) MobError else Color.White,
                    contentColor = MobBackgroundBlack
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
                onClick = onDismiss,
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
