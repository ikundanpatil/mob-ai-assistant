package com.example.ui.screens

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.auth.MobAuthState
import com.example.backup.DriveBackupEntry
import com.example.backup.RestoreConflictMode
import com.example.model.InteractionMode
import com.example.model.MobLanguage
import com.example.model.SpeechRateOption
import com.example.model.SttProviderMode
import com.example.model.TextScaleOption
import com.example.model.TtsProviderMode
import com.example.model.UserPreferences
import com.example.model.VoiceProfile
import com.example.services.VoiceOutputState
import com.example.ui.components.CircleIconBadge
import com.example.ui.components.CircleTextBadge
import com.example.ui.components.DeleteCustomVoiceDialog
import com.example.ui.components.GroupedCardContainer
import com.example.ui.components.MobLogo
import com.example.ui.components.SettingsInsetDivider
import com.example.ui.components.SettingsRowItem
import com.example.ui.components.SettingsSubPage
import com.example.ui.components.VoiceCloningOverlay
import com.example.ui.components.hasAppPermission
import com.example.ui.components.hasNotificationPermission
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobBadgeBlueBg
import com.example.ui.theme.MobBadgeBlueFg
import com.example.ui.theme.MobBadgeGrayBg
import com.example.ui.theme.MobBadgeGrayFg
import com.example.ui.theme.MobBadgeGreenBg
import com.example.ui.theme.MobBadgeGreenFg
import com.example.ui.theme.MobBadgeOrangeBg
import com.example.ui.theme.MobBadgeOrangeFg
import com.example.ui.theme.MobBadgePinkBg
import com.example.ui.theme.MobBadgePinkFg
import com.example.ui.theme.MobBadgePurpleBg
import com.example.ui.theme.MobBadgePurpleFg
import com.example.ui.theme.MobBadgeRedBg
import com.example.ui.theme.MobBadgeRedFg
import com.example.ui.theme.MobBadgeTealBg
import com.example.ui.theme.MobBadgeTealFg
import com.example.ui.theme.MobBadgeVioletBg
import com.example.ui.theme.MobBadgeVioletFg
import com.example.ui.theme.MobDivider
import com.example.ui.theme.MobError
import com.example.ui.theme.MobSurface
import com.example.ui.theme.MobTextMuted
import com.example.ui.theme.MobTextPrimary
import com.example.ui.theme.MobTextSecondary
import com.example.viewmodel.BackupUiState
import com.example.viewmodel.PersonalVoiceUiState
import com.example.viewmodel.VoiceCloningUiState
import kotlinx.coroutines.flow.StateFlow

@Composable
fun SettingsOverlay(
    preferences: UserPreferences,
    totalSavedCount: Int,
    backupState: BackupUiState,
    authState: MobAuthState = MobAuthState(),
    personalVoiceState: PersonalVoiceUiState = PersonalVoiceUiState(),
    voiceOutputState: VoiceOutputState = VoiceOutputState(),
    voiceCloningState: VoiceCloningUiState = VoiceCloningUiState(),
    initialSubPage: SettingsSubPage? = null,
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
    onPlayVoiceCloneSample: () -> Unit = {},
    onStopVoiceCloneSamplePlayback: () -> Unit = {},
    onClearVoiceCloneError: () -> Unit = {},
    onSubmitVoiceClone: () -> Unit = {},
    onRequestDeleteCustomVoice: (VoiceProfile) -> Unit = {},
    onConfirmDeleteCustomVoice: () -> Unit = {},
    onDismissDeleteCustomVoice: () -> Unit = {},
    onOpenConversationHistory: () -> Unit = {},
    onSelectMode: (InteractionMode) -> Unit,
    onToggleTts: (Boolean) -> Unit,
    onSelectSpeechRate: (SpeechRateOption) -> Unit,
    onSelectSttProvider: (SttProviderMode) -> Unit,
    onSelectTtsProvider: (TtsProviderMode) -> Unit,
    onVoiceGatewayUrlChange: (String) -> Unit,
    onAiBackendUrlChange: (String) -> Unit = {},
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
    modifier: Modifier = Modifier,
    voiceRecordingElapsedMsFlow: StateFlow<Long>? = null
) {
    var activeSubPage by remember(initialSubPage) { mutableStateOf(initialSubPage) }

    val handleBack: () -> Unit = {
        val current = activeSubPage
        if (current != null && initialSubPage == null) {
            activeSubPage = null
        } else {
            onDismiss()
        }
    }

    BackHandler(onBack = handleBack)

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val highContrastBorders = preferences.highContrastBorders
    val borderWidth = if (highContrastBorders) 1.5.dp else 1.dp

    var micGranted by remember { mutableStateOf(hasAppPermission(context, Manifest.permission.RECORD_AUDIO)) }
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
                micGranted = hasAppPermission(context, Manifest.permission.RECORD_AUDIO)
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

    when (activeSubPage) {
        null -> SettingsRootView(
            preferences = preferences,
            authState = authState,
            highContrastBorders = highContrastBorders,
            onNavigateSubPage = { activeSubPage = it },
            onOpenVoiceCloning = {
                if (authState.isSignedIn) {
                    onOpenVoiceCloning()
                } else {
                    activeSubPage = SettingsSubPage.PERSONAL_VOICE
                }
            },
            onOpenConversationHistory = onOpenConversationHistory,
            onSignOutClick = {
                if (authState.isSignedIn) {
                    onSignOut()
                } else {
                    activeSubPage = SettingsSubPage.MOB_ACCOUNT
                }
            },
            onDismiss = onDismiss,
            modifier = modifier
        )

        SettingsSubPage.MOB_ACCOUNT -> MobAccountSubPage(
            authState = authState,
            borderWidth = borderWidth,
            onSignInWithGoogle = onSignInWithGoogle,
            onSignOut = onSignOut,
            onClearAuthError = onClearAuthError,
            onBack = handleBack
        )

        SettingsSubPage.EDIT_PROFILE -> EditProfileSubPage(
            preferences = preferences,
            authState = authState,
            borderWidth = borderWidth,
            onUserNameChange = onUserNameChange,
            onBack = handleBack
        )

        SettingsSubPage.GOOGLE_ACCOUNT -> GoogleAccountSubPage(
            preferences = preferences,
            authState = authState,
            backupState = backupState,
            borderWidth = borderWidth,
            onSignInWithGoogle = onSignInWithGoogle,
            onSignOut = onSignOut,
            onClearAuthError = onClearAuthError,
            onConnectGoogleDrive = onConnectGoogleDrive,
            onRefreshDriveStatus = onRefreshDriveStatus,
            onOpenRecoveryPassphraseDialog = {
                passphraseInput = ""
                passphraseConfirm = ""
                passphraseError = null
                showRecoveryPassphraseDialog = true
            },
            onTriggerManualBackup = onTriggerManualBackup,
            onToggleAutoBackup = onToggleAutoBackup,
            onPrepareRestore = onPrepareRestore,
            onDeleteDriveBackup = onDeleteDriveBackup,
            onRequestDisconnectDrive = { pendingDisconnectDeleteCloud = it },
            onClearBackupOperationState = onClearBackupOperationState,
            onBack = handleBack
        )

        SettingsSubPage.ACCOUNT_PRIVACY -> AccountPrivacySubPage(
            preferences = preferences,
            totalSavedCount = totalSavedCount,
            backupState = backupState,
            borderWidth = borderWidth,
            onToggleSaveHistoryLocally = onToggleSaveHistoryLocally,
            onToggleCloudAiConsent = onToggleCloudAiConsent,
            onToggleCloudVoiceConsent = onToggleCloudVoiceConsent,
            onRequestClearHistory = { showClearHistoryDialog = true },
            onBack = handleBack
        )

        SettingsSubPage.NOTIFICATIONS -> NotificationsSubPage(
            preferences = preferences,
            borderWidth = borderWidth,
            onToggleNotifications = onToggleNotifications,
            onBack = handleBack
        )

        SettingsSubPage.PERMISSIONS -> PermissionsSubPage(
            micGranted = micGranted,
            notificationsGranted = notificationsGranted,
            borderWidth = borderWidth,
            onRequestMicPermission = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
            onRequestNotificationsPermission = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            },
            onBack = handleBack
        )

        SettingsSubPage.APPEARANCE -> AppearanceSubPage(
            preferences = preferences,
            borderWidth = borderWidth,
            onSelectTextScale = onSelectTextScale,
            onToggleHighContrastBorders = onToggleHighContrastBorders,
            onToggleHaptics = onToggleHaptics,
            onBack = handleBack
        )

        SettingsSubPage.VOICE_SPEECH -> VoiceSpeechSubPage(
            preferences = preferences,
            borderWidth = borderWidth,
            onToggleTts = onToggleTts,
            onSelectSpeechRate = onSelectSpeechRate,
            onSelectSttProvider = onSelectSttProvider,
            onSelectTtsProvider = onSelectTtsProvider,
            onVoiceGatewayUrlChange = onVoiceGatewayUrlChange,
            onBack = handleBack
        )

        SettingsSubPage.PERSONAL_VOICE -> PersonalVoiceSubPage(
            preferences = preferences,
            authState = authState,
            personalVoiceState = personalVoiceState,
            voiceOutputState = voiceOutputState,
            voiceCloningState = voiceCloningState,
            borderWidth = borderWidth,
            onSignInWithGoogle = onSignInWithGoogle,
            onLoadVoiceCatalog = onLoadVoiceCatalog,
            onSelectPersonalVoice = onSelectPersonalVoice,
            onResetDefaultVoice = onResetDefaultVoice,
            onPreviewVoice = onPreviewVoice,
            onStopVoicePreview = onStopVoicePreview,
            onClearPersonalVoiceError = onClearPersonalVoiceError,
            onOpenVoiceCloning = onOpenVoiceCloning,
            onRequestDeleteCustomVoice = onRequestDeleteCustomVoice,
            onBack = handleBack
        )

        SettingsSubPage.ASSISTANT_PREFERENCES -> AssistantPreferencesSubPage(
            preferences = preferences,
            borderWidth = borderWidth,
            onSelectMode = onSelectMode,
            onSelectLanguage = onSelectLanguage,
            onAiBackendUrlChange = onAiBackendUrlChange,
            onBack = handleBack
        )

        SettingsSubPage.HELP_SUPPORT -> HelpSupportSubPage(
            borderWidth = borderWidth,
            onBack = handleBack
        )

        SettingsSubPage.PRIVACY_POLICY -> PrivacyPolicySubPage(
            borderWidth = borderWidth,
            onBack = handleBack
        )

        SettingsSubPage.ABOUT_MOB -> AboutMobSubPage(
            borderWidth = borderWidth,
            onBack = handleBack
        )
    }

    if (showClearHistoryDialog) {
        ClearHistoryConfirmationDialog(
            totalSavedCount = totalSavedCount,
            onConfirm = {
                showClearHistoryDialog = false
                onClearAllHistory()
            },
            onDismiss = { showClearHistoryDialog = false }
        )
    }

    if (showRecoveryPassphraseDialog) {
        val mismatchMessage = stringResource(R.string.backup_recovery_mismatch)
        RecoveryPassphraseDialog(
            passphraseInput = passphraseInput,
            passphraseConfirm = passphraseConfirm,
            passphraseError = passphraseError,
            onPassphraseInputChange = {
                passphraseInput = it
                passphraseError = null
            },
            onPassphraseConfirmChange = {
                passphraseConfirm = it
                passphraseError = null
            },
            onSave = {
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
            onDismiss = {
                passphraseInput = ""
                passphraseConfirm = ""
                showRecoveryPassphraseDialog = false
            }
        )
    }

    backupState.entryNeedingPassphrase?.let { entry ->
        UnlockBackupPassphraseDialog(
            entry = entry,
            unlockPassphraseInput = unlockPassphraseInput,
            onUnlockInputChange = { unlockPassphraseInput = it },
            onUnlock = { targetEntry ->
                val candidate = unlockPassphraseInput.trim()
                unlockPassphraseInput = ""
                onPrepareRestore(targetEntry, candidate)
            },
            onDismiss = {
                unlockPassphraseInput = ""
                onCancelPendingRestore()
            }
        )
    }

    backupState.pendingRestorePreview?.let { preview ->
        RestorePreviewConfirmationDialog(
            preview = preview,
            borderWidth = borderWidth,
            onConfirmRestore = onConfirmRestore,
            onDismiss = onCancelPendingRestore
        )
    }

    pendingDisconnectDeleteCloud?.let { deleteCloud ->
        DisconnectDriveDialog(
            deleteCloud = deleteCloud,
            onConfirm = {
                pendingDisconnectDeleteCloud = null
                onDisconnectGoogleDrive(deleteCloud)
            },
            onDismiss = { pendingDisconnectDeleteCloud = null }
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
            onPlaySample = onPlayVoiceCloneSample,
            onStopSamplePlayback = onStopVoiceCloneSamplePlayback,
            onClearError = onClearVoiceCloneError,
            onSubmit = onSubmitVoiceClone,
            onDismiss = onCloseVoiceCloning,
            recordingElapsedMsFlow = voiceRecordingElapsedMsFlow,
            cloudVoiceConsent = preferences.cloudVoiceConsent,
            voiceGatewayUrl = preferences.voiceGatewayUrl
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
private fun SettingsRootView(
    preferences: UserPreferences,
    authState: MobAuthState,
    highContrastBorders: Boolean,
    onNavigateSubPage: (SettingsSubPage) -> Unit,
    onOpenVoiceCloning: () -> Unit,
    onOpenConversationHistory: () -> Unit,
    onSignOutClick: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val googleTrailing = if (authState.isSignedIn) {
        authState.email?.takeIf { it.isNotBlank() }?.substringBefore("@")
            ?: stringResource(R.string.settings_account_signed_in_label)
    } else {
        null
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
            // Top bar matching Settings.png with clear circular back button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MobLogo(height = 34.dp)
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontSize = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.2).sp
                        ),
                        color = MobTextPrimary
                    )
                }

                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDismiss)
                        .testTag("close_settings_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(MobSurface)
                            .border(1.dp, MobDivider, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.cd_close_settings),
                            tint = MobTextPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 8.dp)
                    .testTag("settings_scroll_container"),
                verticalArrangement = Arrangement.spacedBy(22.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.settings_title),
                        style = MaterialTheme.typography.displaySmall.copy(
                            fontSize = 30.sp,
                            lineHeight = 36.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = MobTextPrimary,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        text = stringResource(R.string.settings_subtitle),
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                        color = MobTextSecondary
                    )
                }

                // Account
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SettingsGroupHeading(stringResource(R.string.section_account))
                    GroupedCardContainer(highContrastBorders = highContrastBorders, cornerRadius = 22.dp) {
                        SettingsRowItem(
                            title = stringResource(R.string.google_account_title),
                            trailingValue = googleTrailing,
                            leadingBadge = {
                                CircleTextBadge(
                                    backgroundColor = MobBadgeBlueBg,
                                    letter = "G",
                                    textTint = MobBadgeBlueFg
                                )
                            },
                            onClick = { onNavigateSubPage(SettingsSubPage.GOOGLE_ACCOUNT) },
                            modifier = Modifier.testTag("settings_google_account_row")
                        )
                        SettingsInsetDivider()
                        SettingsRowItem(
                            title = stringResource(R.string.account_privacy_title),
                            leadingBadge = {
                                CircleIconBadge(
                                    backgroundColor = MobBadgeGrayBg,
                                    icon = Icons.Outlined.VerifiedUser,
                                    iconTint = MobBadgeGrayFg
                                )
                            },
                            onClick = { onNavigateSubPage(SettingsSubPage.ACCOUNT_PRIVACY) },
                            modifier = Modifier.testTag("settings_account_privacy_row")
                        )
                    }
                }

                // Preferences
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SettingsGroupHeading(stringResource(R.string.section_preferences))
                    GroupedCardContainer(highContrastBorders = highContrastBorders, cornerRadius = 22.dp) {
                        SettingsRowItem(
                            title = stringResource(R.string.settings_section_notifications),
                            leadingBadge = {
                                CircleIconBadge(
                                    backgroundColor = MobBadgeRedBg,
                                    icon = Icons.Outlined.Notifications,
                                    iconTint = MobBadgeRedFg
                                )
                            },
                            onClick = { onNavigateSubPage(SettingsSubPage.NOTIFICATIONS) },
                            modifier = Modifier.testTag("settings_notifications_row")
                        )
                        SettingsInsetDivider()
                        SettingsRowItem(
                            title = stringResource(R.string.settings_section_permissions),
                            leadingBadge = {
                                CircleIconBadge(
                                    backgroundColor = MobBadgeGreenBg,
                                    icon = Icons.Outlined.VerifiedUser,
                                    iconTint = MobBadgeGreenFg
                                )
                            },
                            onClick = { onNavigateSubPage(SettingsSubPage.PERMISSIONS) },
                            modifier = Modifier.testTag("settings_permissions_row")
                        )
                        SettingsInsetDivider()
                        SettingsRowItem(
                            title = stringResource(R.string.settings_section_appearance),
                            leadingBadge = {
                                CircleIconBadge(
                                    backgroundColor = MobBadgePinkBg,
                                    icon = Icons.Outlined.Contrast,
                                    iconTint = MobBadgePinkFg
                                )
                            },
                            trailingValue = stringResource(R.string.settings_appearance_value_system),
                            onClick = { onNavigateSubPage(SettingsSubPage.APPEARANCE) },
                            modifier = Modifier.testTag("settings_appearance_row")
                        )
                        SettingsInsetDivider()
                        SettingsRowItem(
                            title = stringResource(R.string.settings_voice_speech_title),
                            leadingBadge = {
                                CircleIconBadge(
                                    backgroundColor = MobBadgePurpleBg,
                                    icon = Icons.Outlined.Mic,
                                    iconTint = MobBadgePurpleFg
                                )
                            },
                            onClick = { onNavigateSubPage(SettingsSubPage.VOICE_SPEECH) },
                            modifier = Modifier.testTag("settings_voice_speech_row")
                        )
                    }
                }

                // Personal Assistant
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SettingsGroupHeading(stringResource(R.string.section_personal_assistant))
                    GroupedCardContainer(highContrastBorders = highContrastBorders, cornerRadius = 22.dp) {
                        SettingsRowItem(
                            title = stringResource(R.string.home_personal_voice),
                            leadingBadge = {
                                CircleIconBadge(
                                    backgroundColor = MobBadgeBlueBg,
                                    icon = Icons.Rounded.GraphicEq,
                                    iconTint = MobBadgeBlueFg
                                )
                            },
                            onClick = { onNavigateSubPage(SettingsSubPage.PERSONAL_VOICE) },
                            modifier = Modifier.testTag("settings_personal_voice_row")
                        )
                        SettingsInsetDivider()
                        SettingsRowItem(
                            title = stringResource(R.string.voice_cloning_title),
                            leadingBadge = {
                                CircleIconBadge(
                                    backgroundColor = MobBadgePinkBg,
                                    icon = Icons.Outlined.LibraryMusic,
                                    iconTint = MobBadgePinkFg
                                )
                            },
                            onClick = onOpenVoiceCloning,
                            modifier = Modifier.testTag("settings_voice_cloning_row")
                        )
                        SettingsInsetDivider()
                        SettingsRowItem(
                            title = stringResource(R.string.home_conversation_history),
                            leadingBadge = {
                                CircleIconBadge(
                                    backgroundColor = MobBadgeOrangeBg,
                                    icon = Icons.Outlined.History,
                                    iconTint = MobBadgeOrangeFg
                                )
                            },
                            onClick = onOpenConversationHistory,
                            modifier = Modifier.testTag("settings_conversation_history_row")
                        )
                        SettingsInsetDivider()
                        SettingsRowItem(
                            title = stringResource(R.string.assistant_preferences_title),
                            leadingBadge = {
                                CircleIconBadge(
                                    backgroundColor = MobBadgeTealBg,
                                    icon = Icons.Outlined.Tune,
                                    iconTint = MobBadgeTealFg
                                )
                            },
                            onClick = { onNavigateSubPage(SettingsSubPage.ASSISTANT_PREFERENCES) },
                            modifier = Modifier.testTag("settings_assistant_preferences_row")
                        )
                    }
                }

                // Resources
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SettingsGroupHeading(stringResource(R.string.section_resources))
                    GroupedCardContainer(highContrastBorders = highContrastBorders, cornerRadius = 22.dp) {
                        SettingsRowItem(
                            title = stringResource(R.string.help_support_title),
                            leadingBadge = {
                                CircleIconBadge(
                                    backgroundColor = MobBadgeBlueBg,
                                    icon = Icons.AutoMirrored.Outlined.HelpOutline,
                                    iconTint = MobBadgeBlueFg
                                )
                            },
                            onClick = { onNavigateSubPage(SettingsSubPage.HELP_SUPPORT) },
                            modifier = Modifier.testTag("settings_help_support_row")
                        )
                        SettingsInsetDivider()
                        SettingsRowItem(
                            title = stringResource(R.string.privacy_policy_title),
                            leadingBadge = {
                                CircleIconBadge(
                                    backgroundColor = MobBadgeGrayBg,
                                    icon = Icons.Outlined.Lock,
                                    iconTint = MobBadgeGrayFg
                                )
                            },
                            onClick = { onNavigateSubPage(SettingsSubPage.PRIVACY_POLICY) },
                            modifier = Modifier.testTag("settings_privacy_policy_row")
                        )
                        SettingsInsetDivider()
                        SettingsRowItem(
                            title = stringResource(R.string.settings_section_about),
                            leadingBadge = {
                                CircleIconBadge(
                                    backgroundColor = MobBadgeVioletBg,
                                    icon = Icons.Outlined.Info,
                                    iconTint = MobBadgeVioletFg
                                )
                            },
                            onClick = { onNavigateSubPage(SettingsSubPage.ABOUT_MOB) },
                            modifier = Modifier.testTag("settings_about_mob_row")
                        )
                    }
                }

                // Sign Out / Sign In card matching Settings full scroll screenshot
                GroupedCardContainer(highContrastBorders = highContrastBorders, cornerRadius = 22.dp) {
                    SettingsRowItem(
                        title = if (authState.isSignedIn) {
                            stringResource(R.string.sign_out_title)
                        } else {
                            stringResource(R.string.sign_in_title)
                        },
                        titleColor = if (authState.isSignedIn) MobError else MobTextPrimary,
                        leadingBadge = {
                            CircleIconBadge(
                                backgroundColor = if (authState.isSignedIn) MobBadgeRedBg else MobBadgeBlueBg,
                                icon = Icons.AutoMirrored.Outlined.Logout,
                                iconTint = if (authState.isSignedIn) MobBadgeRedFg else MobBadgeBlueFg
                            )
                        },
                        onClick = onSignOutClick,
                        modifier = Modifier.testTag("settings_sign_out_row")
                    )
                }

                Text(
                    text = stringResource(R.string.settings_footer_tagline),
                    style = MaterialTheme.typography.bodySmall,
                    color = MobTextMuted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 26.dp)
                )
            }
        }
    }
}

@Composable
private fun SettingsGroupHeading(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.5.sp),
        color = MobTextSecondary,
        modifier = Modifier
            .padding(start = 4.dp)
            .semantics { heading() }
    )
}
