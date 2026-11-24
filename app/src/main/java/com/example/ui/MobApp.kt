package com.example.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.R
import com.example.model.InteractionOverlayState
import com.example.model.MobDestination
import com.example.services.DeviceActionExecutor
import com.example.ui.components.InlineInteractionStateOverlay
import com.example.ui.components.MobBackground
import com.example.ui.components.MobBottomNavigationBar
import com.example.ui.components.MobInputBar
import com.example.ui.components.MobNavbar
import com.example.ui.components.MobSideNavigationRail
import com.example.ui.components.MobSplashScreen
import com.example.ui.components.SettingsSubPage
import com.example.ui.screens.ConversationScreen
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.ProfileScreen
import com.example.ui.screens.SettingsOverlay
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobTheme
import com.example.viewmodel.MobViewModel
import kotlinx.coroutines.launch

@Composable
fun MobApp(viewModel: MobViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val haptic = LocalHapticFeedback.current
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    var initialSettingsSubPage by remember { mutableStateOf<SettingsSubPage?>(null) }
    var showSplash by rememberSaveable { mutableStateOf(true) }

    val openSettingsAt: (SettingsSubPage?) -> Unit = { subPage ->
        initialSettingsSubPage = subPage
        viewModel.openSettingsOverlay()
    }

    val triggerHaptic: () -> Unit = {
        if (uiState.preferences.hapticsEnabled) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.startVoiceListening()
        } else {
            viewModel.onMicPermissionDenied()
        }
    }

    val driveAuthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onDriveAuthIntentResult(result.data)
    }

    val pendingDriveAuthIntent = uiState.backupState.pendingAuthIntentSender
    LaunchedEffect(pendingDriveAuthIntent) {
        if (pendingDriveAuthIntent != null) {
            viewModel.consumePendingDriveAuthIntent()
            driveAuthLauncher.launch(
                IntentSenderRequest.Builder(pendingDriveAuthIntent).build()
            )
        }
    }

    val requestOrStartListening: () -> Unit = {
        focusManager.clearFocus()
        triggerHaptic()
        if (uiState.overlayState == InteractionOverlayState.LISTENING) {
            viewModel.stopListeningAndSubmit()
        } else {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) {
                viewModel.startVoiceListening()
            } else {
                audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    LaunchedEffect(uiState.destination) {
        val targetRoute = uiState.destination.route
        val currentRoute = navController.currentDestination?.route
        if (currentRoute != targetRoute) {
            navController.navigate(targetRoute) {
                launchSingleTop = true
                restoreState = true
                popUpTo(MobDestination.HOME.route) {
                    saveState = true
                }
            }
        }
    }

    val isHistorySubScreen = uiState.destination == MobDestination.HISTORY

    MobTheme(textScaleFactor = uiState.preferences.textScale.factor) {
        MobBackground {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val isWideScreen = maxWidth >= 600.dp

                Scaffold(
                    containerColor = MobBackgroundBlack,
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    snackbarHost = {
                        SnackbarHost(
                            hostState = snackbarHostState,
                            modifier = Modifier.navigationBarsPadding()
                        )
                    },
                    bottomBar = {
                        if (!isWideScreen && !uiState.showSettingsOverlay && !isHistorySubScreen) {
                            MobBottomNavigationBar(
                                currentDestination = uiState.destination,
                                onSelectDestination = { dest ->
                                    triggerHaptic()
                                    viewModel.navigateTo(dest)
                                }
                            )
                        }
                    }
                ) { innerPadding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .consumeWindowInsets(innerPadding)
                    ) {
                        if (isWideScreen && !uiState.showSettingsOverlay && !isHistorySubScreen) {
                            MobSideNavigationRail(
                                currentDestination = uiState.destination,
                                onSelectDestination = { dest ->
                                    triggerHaptic()
                                    viewModel.navigateTo(dest)
                                },
                                modifier = Modifier.fillMaxHeight()
                            )
                        }

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .windowInsetsPadding(
                                    WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)
                                )
                        ) {
                            if (!isHistorySubScreen) {
                                MobNavbar(
                                    onLogoClick = {
                                        triggerHaptic()
                                        viewModel.navigateTo(MobDestination.HOME)
                                    },
                                    onSettingsClick = {
                                        triggerHaptic()
                                        openSettingsAt(null)
                                    }
                                )
                            }

                            val showInputBar = uiState.destination == MobDestination.CONVERSATION ||
                                uiState.overlayState != InteractionOverlayState.NONE

                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxSize()
                                    .then(
                                        if (isWideScreen && !showInputBar && !isHistorySubScreen) {
                                            Modifier.navigationBarsPadding()
                                        } else {
                                            Modifier
                                        }
                                    )
                            ) {
                                NavHost(
                                    navController = navController,
                                    startDestination = MobDestination.HOME.route,
                                    enterTransition = { fadeIn(animationSpec = tween(180)) },
                                    exitTransition = { fadeOut(animationSpec = tween(140)) }
                                ) {
                                    composable(MobDestination.HOME.route) {
                                        HomeScreen(
                                            saveHistoryLocally = uiState.preferences.saveHistoryLocally,
                                            errorMessage = uiState.errorMessage,
                                            hasRetryablePrompt = uiState.lastFailedPrompt != null,
                                            micPermissionDeniedBanner = uiState.micPermissionDeniedBanner,
                                            highContrastBorders = uiState.preferences.highContrastBorders,
                                            onOpenChat = {
                                                triggerHaptic()
                                                viewModel.navigateTo(MobDestination.CONVERSATION)
                                            },
                                            onStartVoice = requestOrStartListening,
                                            onOpenPersonalVoice = {
                                                triggerHaptic()
                                                openSettingsAt(SettingsSubPage.PERSONAL_VOICE)
                                            },
                                            onOpenHistory = {
                                                triggerHaptic()
                                                viewModel.navigateTo(MobDestination.HISTORY)
                                            },
                                            onRetry = { viewModel.retryLastFailedPrompt() },
                                            onDismissError = { viewModel.dismissError() },
                                            onDismissMicBanner = { viewModel.dismissMicPermissionBanner() }
                                        )
                                    }

                                    composable(MobDestination.CONVERSATION.route) {
                                        ConversationScreen(
                                            messages = uiState.messages,
                                            isSending = uiState.isSending,
                                            isEphemeralSession = uiState.isEphemeralSession,
                                            voiceOutputState = uiState.voiceOutputState,
                                            errorMessage = uiState.errorMessage,
                                            hasRetryablePrompt = uiState.lastFailedPrompt != null,
                                            highContrastBorders = uiState.preferences.highContrastBorders,
                                            onRepeatOrSpeakClick = { text, messageId ->
                                                if (uiState.voiceOutputState.canRepeat &&
                                                    uiState.voiceOutputState.lastSpokenMessageId == messageId
                                                ) {
                                                    viewModel.repeatLastSpoken(
                                                        fallbackText = text,
                                                        messageId = messageId
                                                    )
                                                } else {
                                                    viewModel.speakMessage(text, messageId = messageId)
                                                }
                                            },
                                            onStopSpeakingClick = { viewModel.stopSpeaking() },
                                            onDismissVoiceNotice = { viewModel.dismissError() },
                                            onExecuteDeviceAction = { action ->
                                                val launched = DeviceActionExecutor.execute(context, action)
                                                if (!launched) {
                                                    coroutineScope.launch {
                                                        snackbarHostState.showSnackbar(
                                                            context.getString(R.string.open_action_fallback)
                                                        )
                                                    }
                                                }
                                            },
                                            onStartVoice = requestOrStartListening,
                                            onNewChat = {
                                                triggerHaptic()
                                                viewModel.startNewConversation(goToHome = false)
                                            },
                                            onRetry = { viewModel.retryLastFailedPrompt() },
                                            onDismissError = { viewModel.dismissError() },
                                            onGoHome = { viewModel.navigateTo(MobDestination.HOME) }
                                        )
                                    }

                                    composable(MobDestination.PROFILE.route) {
                                        ProfileScreen(
                                            preferences = uiState.preferences,
                                            authState = uiState.authState,
                                            highContrastBorders = uiState.preferences.highContrastBorders,
                                            onOpenMobAccount = {
                                                triggerHaptic()
                                                openSettingsAt(SettingsSubPage.MOB_ACCOUNT)
                                            },
                                            onOpenEditProfile = {
                                                triggerHaptic()
                                                openSettingsAt(SettingsSubPage.EDIT_PROFILE)
                                            },
                                            onOpenGoogleAccount = {
                                                triggerHaptic()
                                                openSettingsAt(SettingsSubPage.GOOGLE_ACCOUNT)
                                            },
                                            onOpenAccountPrivacy = {
                                                triggerHaptic()
                                                openSettingsAt(SettingsSubPage.ACCOUNT_PRIVACY)
                                            },
                                            onOpenSettings = {
                                                triggerHaptic()
                                                openSettingsAt(null)
                                            },
                                            onBackToHome = { viewModel.navigateTo(MobDestination.HOME) }
                                        )
                                    }

                                    composable(MobDestination.HISTORY.route) {
                                        HistoryScreen(
                                            groupedSections = uiState.groupedHistory,
                                            searchQuery = uiState.historySearchQuery,
                                            activeConversationId = uiState.activeConversationId,
                                            saveHistoryLocally = uiState.preferences.saveHistoryLocally,
                                            highContrastBorders = uiState.preferences.highContrastBorders,
                                            onSearchQueryChange = viewModel::onHistorySearchQueryChanged,
                                            onSelectConversation = { id ->
                                                triggerHaptic()
                                                viewModel.openConversation(id)
                                            },
                                            onDeleteConversation = viewModel::deleteConversation,
                                            onNewConversation = {
                                                triggerHaptic()
                                                viewModel.startNewConversation(goToHome = false)
                                                viewModel.navigateTo(MobDestination.CONVERSATION)
                                            },
                                            onBackToHome = { viewModel.navigateTo(MobDestination.HOME) },
                                            modifier = Modifier
                                                .statusBarsPadding()
                                                .navigationBarsPadding()
                                        )
                                    }
                                }

                                if (uiState.overlayState != InteractionOverlayState.NONE) {
                                    InlineInteractionStateOverlay(
                                        overlayState = uiState.overlayState,
                                        speechState = uiState.speechState,
                                        highContrastBorders = uiState.preferences.highContrastBorders,
                                        onRetryMic = requestOrStartListening,
                                        onCancel = { viewModel.cancelActiveOverlay() }
                                    )
                                }
                            }

                            if (showInputBar) {
                                MobInputBar(
                                    overlayState = uiState.overlayState,
                                    draftText = uiState.draftText,
                                    isSending = uiState.isSending,
                                    micPermissionDenied = uiState.micPermissionDeniedBanner,
                                    highContrastBorders = uiState.preferences.highContrastBorders,
                                    onDraftChange = viewModel::onDraftChanged,
                                    onSubmit = {
                                        focusManager.clearFocus()
                                        triggerHaptic()
                                        viewModel.submitDraftMessage()
                                    },
                                    onMicClick = requestOrStartListening,
                                    onCancelClick = {
                                        triggerHaptic()
                                        viewModel.cancelActiveOverlay()
                                    },
                                    modifier = if (isWideScreen) Modifier.navigationBarsPadding() else Modifier
                                )
                            }
                        }
                    }
                }

                if (uiState.showSettingsOverlay) {
                    SettingsOverlay(
                        preferences = uiState.preferences,
                        totalSavedCount = uiState.totalSavedCount,
                        backupState = uiState.backupState,
                        authState = uiState.authState,
                        personalVoiceState = uiState.personalVoiceState,
                        voiceOutputState = uiState.voiceOutputState,
                        voiceCloningState = uiState.voiceCloningState,
                        initialSubPage = initialSettingsSubPage,
                        onUserNameChange = viewModel::setUserName,
                        onSignInWithGoogle = {
                            viewModel.signInWithGoogle(context.findActivity() ?: context)
                        },
                        onSignOut = viewModel::signOut,
                        onClearAuthError = viewModel::clearAuthError,
                        onLoadVoiceCatalog = viewModel::loadVoiceCatalog,
                        onSelectPersonalVoice = viewModel::selectPersonalVoice,
                        onResetDefaultVoice = viewModel::resetToDefaultVoice,
                        onPreviewVoice = viewModel::previewVoice,
                        onStopVoicePreview = viewModel::stopVoicePreview,
                        onClearPersonalVoiceError = viewModel::clearPersonalVoiceError,
                        onOpenVoiceCloning = viewModel::openVoiceCloningDialog,
                        onCloseVoiceCloning = viewModel::closeVoiceCloningDialog,
                        onVoiceCloneNameChange = viewModel::onVoiceCloneNameChanged,
                        onVoiceCloneDescriptionChange = viewModel::onVoiceCloneDescriptionChanged,
                        onSpeakerConsentChange = viewModel::onSpeakerConsentConfirmedChanged,
                        onStartVoiceCloneRecording = viewModel::startVoiceSampleRecording,
                        onStopVoiceCloneRecording = viewModel::stopVoiceSampleRecording,
                        onCancelVoiceCloneRecording = viewModel::cancelVoiceSampleRecording,
                        onVoiceCloneFileSelected = viewModel::onAudioFileSelected,
                        onVoiceCloneMicPermissionDenied = viewModel::onVoiceCloneMicPermissionDenied,
                        onPlayVoiceCloneSample = viewModel::playStagedVoiceSample,
                        onStopVoiceCloneSamplePlayback = viewModel::stopStagedVoiceSamplePlayback,
                        onDiscardVoiceCloneSample = viewModel::discardStagedSample,
                        onClearVoiceCloneError = viewModel::clearVoiceCloningError,
                        onSubmitVoiceClone = viewModel::submitVoiceClone,
                        onRequestDeleteCustomVoice = viewModel::requestDeleteCustomVoice,
                        onConfirmDeleteCustomVoice = viewModel::confirmDeleteCustomVoice,
                        onDismissDeleteCustomVoice = viewModel::dismissDeleteCustomVoice,
                        onOpenConversationHistory = {
                            initialSettingsSubPage = null
                            viewModel.closeSettingsOverlay()
                            viewModel.navigateTo(MobDestination.HISTORY)
                        },
                        onSelectMode = viewModel::setPreferredMode,
                        onToggleTts = viewModel::setTtsEnabled,
                        onSelectSpeechRate = viewModel::setSpeechRate,
                        onSelectSttProvider = viewModel::setSttProvider,
                        onSelectTtsProvider = viewModel::setTtsProvider,
                        onVoiceGatewayUrlChange = viewModel::setVoiceGatewayUrl,
                        onSelectLanguage = viewModel::setLanguage,
                        onToggleNotifications = viewModel::setNotificationsEnabled,
                        onSelectTextScale = viewModel::setTextScale,
                        onToggleHighContrastBorders = viewModel::setHighContrastBorders,
                        onToggleHaptics = viewModel::setHapticsEnabled,
                        onToggleSaveHistoryLocally = viewModel::setSaveHistoryLocally,
                        onToggleCloudAiConsent = viewModel::setCloudAiConsent,
                        onToggleCloudVoiceConsent = viewModel::setCloudVoiceConsent,
                        onClearAllHistory = viewModel::clearAllHistory,
                        onConnectGoogleDrive = viewModel::connectGoogleDrive,
                        onRefreshDriveStatus = viewModel::refreshDriveBackups,
                        onSetRecoveryPassphrase = viewModel::setRecoveryPassphrase,
                        onTriggerManualBackup = viewModel::triggerManualBackup,
                        onToggleAutoBackup = viewModel::setAutoBackupEnabled,
                        onPrepareRestore = viewModel::prepareRestore,
                        onConfirmRestore = viewModel::confirmRestore,
                        onCancelPendingRestore = viewModel::cancelPendingRestore,
                        onDeleteDriveBackup = viewModel::deleteDriveBackup,
                        onDisconnectGoogleDrive = viewModel::disconnectGoogleDrive,
                        onClearBackupOperationState = viewModel::clearBackupOperationState,
                        onDismiss = {
                            initialSettingsSubPage = null
                            viewModel.closeSettingsOverlay()
                        }
                    )
                }

                MobSplashScreen(
                    visible = showSplash,
                    onFinished = { showSplash = false }
                )
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
