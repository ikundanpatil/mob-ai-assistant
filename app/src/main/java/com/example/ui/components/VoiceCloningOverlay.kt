package com.example.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.model.VoiceProfile
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobElevatedSurface
import com.example.ui.theme.MobError
import com.example.ui.theme.MobErrorContainer
import com.example.ui.theme.MobInkOnAccent
import com.example.ui.theme.MobSurface
import com.example.ui.theme.MobTextPrimary
import com.example.ui.theme.MobTextSecondary
import com.example.ui.theme.MobWarning
import com.example.viewmodel.VoiceCloningUiState
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

@Composable
fun VoiceCloningOverlay(
    state: VoiceCloningUiState,
    borderWidth: Dp,
    onNameChange: (String) -> Unit,
    onDescriptionChange: (String) -> Unit,
    onConsentChange: (Boolean) -> Unit,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit,
    onCancelRecording: () -> Unit,
    onAudioFileSelected: (Uri) -> Unit,
    onMicPermissionDenied: () -> Unit,
    onPlaySample: () -> Unit,
    onStopSamplePlayback: () -> Unit,
    onDiscardSample: () -> Unit,
    onClearError: () -> Unit,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    recordingElapsedMsFlow: StateFlow<Long>? = null,
    cloudVoiceConsent: Boolean? = null,
    voiceGatewayUrl: String? = null
) {
    BackHandler(enabled = !state.isUploading, onBack = onDismiss)

    val context = LocalContext.current

    val audioPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            onAudioFileSelected(uri)
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            onStartRecording()
        } else {
            onMicPermissionDenied()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MobBackgroundBlack.copy(alpha = 0.96f))
            .displayCutoutPadding()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .testTag("voice_cloning_overlay"),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = stringResource(R.string.voice_clone_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MobTextPrimary,
                        modifier = Modifier.semantics { heading() }
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.voice_clone_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MobTextSecondary
                    )
                }

                IconButton(
                    onClick = onDismiss,
                    enabled = !state.isUploading,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(48.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(MobSurface)
                        .border(borderWidth, MobDivider, RoundedCornerShape(16.dp))
                        .testTag("close_voice_cloning_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.cancel_action),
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
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Cloud Processing Disclosure
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(MobElevatedSurface)
                        .border(borderWidth, MobDivider, RoundedCornerShape(18.dp))
                        .padding(14.dp)
                        .testTag("voice_clone_cloud_disclosure"),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Security,
                            contentDescription = null,
                            tint = MobAccentLavender,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.voice_clone_cloud_disclosure_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = MobTextPrimary
                        )
                    }
                    Text(
                        text = stringResource(R.string.voice_clone_cloud_disclosure_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MobTextSecondary
                    )
                }

                val missingConsent = cloudVoiceConsent == false
                val missingGateway = voiceGatewayUrl != null &&
                    !voiceGatewayUrl.trim().startsWith("https://", ignoreCase = true)
                if (missingConsent || missingGateway) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(MobElevatedSurface)
                            .border(borderWidth, MobWarning.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                            .padding(14.dp)
                            .testTag("voice_clone_config_notice"),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.voice_config_status_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = MobWarning
                        )
                        Text(
                            text = if (missingConsent) {
                                stringResource(R.string.voice_clone_config_missing_consent)
                            } else {
                                stringResource(R.string.voice_clone_config_missing_gateway)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MobTextSecondary
                        )
                    }
                }

                // Voice Name & Description
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.voice_clone_name_label),
                        style = MaterialTheme.typography.titleMedium,
                        color = MobTextPrimary
                    )
                    OutlinedTextField(
                        value = state.voiceName,
                        onValueChange = onNameChange,
                        enabled = !state.isUploading,
                        singleLine = true,
                        placeholder = {
                            Text(
                                text = stringResource(R.string.voice_clone_name_placeholder),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MobTextSecondary
                            )
                        },
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MobTextPrimary),
                        shape = RoundedCornerShape(16.dp),
                        colors = cloningTextFieldColors(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("voice_clone_name_input")
                    )

                    Text(
                        text = stringResource(R.string.voice_clone_desc_label),
                        style = MaterialTheme.typography.titleMedium,
                        color = MobTextPrimary
                    )
                    OutlinedTextField(
                        value = state.voiceDescription,
                        onValueChange = onDescriptionChange,
                        enabled = !state.isUploading,
                        maxLines = 2,
                        placeholder = {
                            Text(
                                text = stringResource(R.string.voice_clone_desc_placeholder),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MobTextSecondary
                            )
                        },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MobTextPrimary),
                        shape = RoundedCornerShape(16.dp),
                        colors = cloningTextFieldColors(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("voice_clone_description_input")
                    )
                }

                // Sample Recording or SAF Audio File Selection
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(MobSurface)
                        .border(borderWidth, MobDivider, RoundedCornerShape(18.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.voice_clone_sample_heading),
                        style = MaterialTheme.typography.titleSmall,
                        color = MobTextPrimary
                    )

                    if (state.isRecording) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = onStopRecording,
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MobError,
                                    contentColor = MobTextPrimary
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .heightIn(min = 48.dp)
                                    .testTag("stop_record_sample_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Stop,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                RecordingElapsedTimerText(
                                    fallbackElapsedMs = state.recordingElapsedMs,
                                    elapsedMsFlow = recordingElapsedMsFlow
                                )
                            }

                            OutlinedButton(
                                onClick = onCancelRecording,
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(borderWidth, MobDivider),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MobTextSecondary),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .heightIn(min = 48.dp)
                                    .testTag("cancel_record_sample_button")
                            ) {
                                Text(
                                    text = stringResource(R.string.voice_clone_cancel_record_btn),
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(
                                onClick = {
                                    val granted = ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.RECORD_AUDIO
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (granted) {
                                        onStartRecording()
                                    } else {
                                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                },
                                enabled = !state.isUploading,
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(borderWidth, MobDivider),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MobAccentLavender),
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .heightIn(min = 48.dp)
                                    .testTag("record_sample_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Mic,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.voice_clone_record_btn),
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }

                            OutlinedButton(
                                onClick = { audioPickerLauncher.launch(arrayOf("audio/*")) },
                                enabled = !state.isUploading,
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(borderWidth, MobDivider),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MobTextPrimary),
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .heightIn(min = 48.dp)
                                    .testTag("pick_audio_sample_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.AudioFile,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.voice_clone_pick_file_btn),
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                    }

                    val staged = state.stagedSample
                    if (staged != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(MobElevatedSurface)
                                .border(borderWidth, MobAccentLavender.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                                .testTag("staged_voice_sample_card"),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = staged.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MobTextPrimary
                                )
                                val details = buildString {
                                    append(formatSampleBytes(staged.sizeBytes))
                                    append(" · ")
                                    append(staged.mimeType)
                                    if (staged.durationMs > 0L) {
                                        append(" · ")
                                        append(formatDurationShort(staged.durationMs))
                                    }
                                }
                                Text(
                                    text = details,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MobTextSecondary
                                )
                                if (!state.sampleNotice.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = state.sampleNotice,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MobAccentLavender,
                                        modifier = Modifier.testTag("staged_voice_sample_notice")
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (state.isPlayingSample) {
                                    OutlinedButton(
                                        onClick = onStopSamplePlayback,
                                        enabled = !state.isUploading,
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(borderWidth, MobAccentLavender),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MobAccentLavender),
                                        modifier = Modifier
                                            .weight(1f)
                                            .minimumInteractiveComponentSize()
                                            .heightIn(min = 48.dp)
                                            .testTag("stop_staged_sample_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Stop,
                                            contentDescription = stringResource(R.string.cd_stop_staged_sample),
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = stringResource(R.string.voice_clone_stop_sample_btn),
                                            style = MaterialTheme.typography.labelLarge
                                        )
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = onPlaySample,
                                        enabled = !state.isUploading && !state.isRecording,
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(borderWidth, MobDivider),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MobAccentLavender),
                                        modifier = Modifier
                                            .weight(1f)
                                            .minimumInteractiveComponentSize()
                                            .heightIn(min = 48.dp)
                                            .testTag("play_staged_sample_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.PlayArrow,
                                            contentDescription = stringResource(R.string.cd_play_staged_sample),
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = stringResource(R.string.voice_clone_play_sample_btn),
                                            style = MaterialTheme.typography.labelLarge
                                        )
                                    }
                                }
                                TextButton(
                                    onClick = onDiscardSample,
                                    enabled = !state.isUploading,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .heightIn(min = 48.dp)
                                        .testTag("discard_staged_sample_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.DeleteOutline,
                                        contentDescription = null,
                                        tint = MobError,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = stringResource(R.string.voice_clone_discard_sample_btn),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MobError
                                    )
                                }
                            }
                        }
                    }
                }

                // Explicit Speaker Consent Checkbox
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MobSurface)
                        .border(
                            width = borderWidth,
                            color = if (state.speakerConsentConfirmed) MobAccentLavender else MobDivider,
                            shape = RoundedCornerShape(16.dp)
                        )
                        .clickable(enabled = !state.isUploading) {
                            onConsentChange(!state.speakerConsentConfirmed)
                        }
                        .padding(horizontal = 12.dp, vertical = 12.dp)
                        .testTag("voice_clone_consent_row"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = state.speakerConsentConfirmed,
                        onCheckedChange = if (!state.isUploading) onConsentChange else null,
                        colors = CheckboxDefaults.colors(
                            checkedColor = MobAccentLavender,
                            uncheckedColor = MobTextSecondary,
                            checkmarkColor = MobInkOnAccent
                        ),
                        modifier = Modifier.testTag("voice_clone_consent_checkbox")
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.voice_clone_consent_checkbox),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MobTextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                }

                if (!state.errorMessage.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MobErrorContainer)
                            .border(1.dp, MobError.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                            .padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 6.dp)
                            .testTag("voice_clone_error_card"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = state.errorMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MobError,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onClearError) {
                            Text(
                                text = stringResource(R.string.dismiss_action),
                                style = MaterialTheme.typography.labelLarge,
                                color = MobError
                            )
                        }
                    }
                }

                Button(
                    onClick = onSubmit,
                    enabled = !state.isUploading && !state.isRecording,
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MobAccentLavender,
                        contentColor = MobInkOnAccent
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 52.dp)
                        .testTag("submit_voice_clone_button")
                ) {
                    if (state.isUploading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MobInkOnAccent
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = stringResource(R.string.voice_clone_uploading_btn),
                            style = MaterialTheme.typography.labelLarge
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.voice_clone_create_btn),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DeleteCustomVoiceDialog(
    voice: VoiceProfile,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MobSurface,
        titleContentColor = MobTextPrimary,
        textContentColor = MobTextSecondary,
        title = {
            Text(
                text = stringResource(R.string.voice_clone_delete_dialog_title),
                style = MaterialTheme.typography.headlineSmall
            )
        },
        text = {
            Text(
                text = stringResource(R.string.voice_clone_delete_dialog_body, voice.name),
                style = MaterialTheme.typography.bodyMedium
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("confirm_delete_custom_voice_button")
            ) {
                Text(
                    text = stringResource(R.string.delete_action),
                    style = MaterialTheme.typography.labelLarge,
                    color = MobError
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("cancel_delete_custom_voice_button")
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
private fun cloningTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = MobTextPrimary,
    unfocusedTextColor = MobTextPrimary,
    focusedContainerColor = MobElevatedSurface,
    unfocusedContainerColor = MobElevatedSurface,
    focusedBorderColor = MobAccentLavender,
    unfocusedBorderColor = MobDivider,
    cursorColor = MobAccentLavender
)

private fun formatDurationShort(durationMs: Long): String {
    val totalSeconds = (durationMs / 1000L).coerceAtLeast(0L)
    val mins = totalSeconds / 60L
    val secs = totalSeconds % 60L
    return String.format(Locale.US, "%d:%02d", mins, secs)
}

private fun formatSampleBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    return String.format(Locale.US, "%.2f MB", kb / 1024.0)
}

@Composable
private fun RecordingElapsedTimerText(
    fallbackElapsedMs: Long,
    elapsedMsFlow: StateFlow<Long>?
) {
    val elapsedMs by if (elapsedMsFlow != null) {
        elapsedMsFlow.collectAsStateWithLifecycle()
    } else {
        rememberUpdatedState(fallbackElapsedMs)
    }
    Text(
        text = stringResource(
            R.string.voice_clone_stop_record_btn,
            formatDurationShort(elapsedMs)
        ),
        style = MaterialTheme.typography.labelLarge
    )
}
