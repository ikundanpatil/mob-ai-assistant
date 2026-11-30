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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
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
import com.example.ui.theme.MobAccentLavender
import com.example.ui.theme.MobBackgroundBlack
import com.example.ui.theme.MobTextSecondary
import com.example.ui.theme.MobTheme
import com.example.viewmodel.MobViewModel
import kotlinx.coroutines.launch

@Composable
fun MobApp(viewModel: MobViewModel) {
    val uiStateState = viewModel.uiState.collectAsStateWithLifecycle()
    val uiState = uiStateState.value
    val latestUiState by rememberUpdatedState(uiState)
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val focusManager = LocalFocusManager.current
    val haptic = LocalHapticFeedback.current
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    var initialSettingsSubPage by remember { mutableStateOf<SettingsSubPage?>(null) }
    var showSplash by rememberSaveable { mutableStateOf(true) }
    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        )
    }

    DisposableEffect(lifecycleOwner, context, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    hasMicPermission = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                    viewModel.refreshAudioInputDevices()
                }
                Lifecycle.Event.ON_STOP -> {
                    viewModel.onAppBackgrounded()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val openSettingsAt: (SettingsSubPage?) -> Unit = remember(viewModel) {
        { subPage ->
            initialSettingsSubPage = subPage
            viewModel.openSettingsOverlay()
        }
    }

    val triggerHaptic: () -> Unit = remember(haptic) {
        {
            if (latestUiState.preferences.hapticsEnabled) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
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

    val requestOrStartListening: () -> Unit = remember(
        context,
        focusManager,
        viewModel,
        audioPermissionLauncher,
        triggerHaptic
    ) {
        {
            focusManager.clearFocus()
            triggerHaptic()
            if (latestUiState.overlayState == InteractionOverlayState.LISTENING) {
                viewModel.stopListeningAndSubmit()
            } else {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                hasMicPermission = granted
                if (granted) {
                    viewModel.startVoiceListening()
                } else {
                    audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        }
    }

    val selectDestination: (MobDestination) -> Unit = remember(viewModel, triggerHaptic) {
        { dest ->
            triggerHaptic()
            viewModel.navigateTo(dest)
        }
    }
    val navigateHome: () -> Unit = remember(viewModel) {
        { viewModel.navigateTo(MobDestination.HOME) }
    }
    val retryLastFailedPrompt: () -> Unit = remember(viewModel) {
        { viewModel.retryLastFailedPrompt() }
    }
    val dismissError: () -> Unit = remember(viewModel) {
        { viewModel.dismissError() }
    }
    val cancelActiveOverlay: () -> Unit = remember(viewModel) {
        { viewModel.cancelActiveOverlay() }
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    LaunchedEffect(uiState.destination, navBackStackEntry) {
        val currentRoute = navBackStackEntry?.destination?.route ?: return@LaunchedEffect
        val targetRoute = uiState.destination.route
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

    val isHistorySubScreen by remember {
        derivedStateOf { uiStateState.value.destination == MobDestination.HISTORY }
    }
    val showInputBar by remember {
        derivedStateOf {
            uiStateState.value.destination == MobDestination.CONVERSATION ||
                uiStateState.value.overlayState != InteractionOverlayState.NONE
        }
    }

    val activeVoiceName = if (uiState.authState.isSignedIn && uiState.preferences.selectedVoiceId.isNotBlank()) {
        uiState.preferences.selectedVoiceName.ifBlank { uiState.preferences.selectedVoiceId }
    } else {
        stringResource(R.string.voice_default_label)
    }

    MobTheme(textScaleFactor = uiState.preferences.textScale.factor) {
        MobBackground {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val isWideScreen by remember(maxWidth) {
                    derivedStateOf { maxWidth >= 600.dp }
                }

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
                                onSelectDestination = selectDestination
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
                                onSelectDestination = selectDestination,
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
                                    onLogoClick = remember(viewModel, triggerHaptic) {
                                        {
                                            triggerHaptic()
                                            viewModel.navigateTo(MobDestination.HOME)
                                        }
                                    },
                                    onSettingsClick = remember(openSettingsAt, triggerHaptic) {
                                        {
                                            triggerHaptic()
                                            openSettingsAt(null)
                                        }
                                    }
                                )
                            }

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
                                            onOpenChat = remember(viewModel, triggerHaptic) {
                                                {
                                                    triggerHaptic()
                                                    viewModel.navigateTo(MobDestination.CONVERSATION)
                                                }
                                            },
                                            onStartVoice = requestOrStartListening,
                                            onOpenPersonalVoice = remember(openSettingsAt, triggerHaptic) {
                                                {
                                                    triggerHaptic()
                                                    openSettingsAt(SettingsSubPage.PERSONAL_VOICE)
                                                }
                                            },
                                            onOpenHistory = remember(viewModel, triggerHaptic) {
                                                {
                                                    triggerHaptic()
                                                    viewModel.navigateTo(MobDestination.HISTORY)
                                                }
                                            },
                                            onRetry = retryLastFailedPrompt,
                                            onDismissError = dismissError,
                                            onDismissMicBanner = viewModel::dismissMicPermissionBanner
                                        )
                                    }

                                    composable(MobDestination.CONVERSATION.route) {
                                        ConversationScreen(
                                            messages = uiState.messages,
                                            streamingMessage = uiState.streamingMessage,
                                            isSending = uiState.isSending,
                                            isEphemeralSession = uiState.isEphemeralSession,
                                            voiceOutputState = uiState.voiceOutputState,
                                            errorMessage = uiState.errorMessage,
                                            hasRetryablePrompt = uiState.lastFailedPrompt != null,
                                            highContrastBorders = uiState.preferences.highContrastBorders,
                                            onRepeatOrSpeakClick = remember(viewModel) {
                                                { text, messageId ->
                                                    val voiceOut = latestUiState.voiceOutputState
                                                    if (voiceOut.canRepeat &&
                                                        voiceOut.lastSpokenMessageId == messageId
                                                    ) {
                                                        viewModel.repeatLastSpoken(
                                                            fallbackText = text,
                                                            messageId = messageId
                                                        )
                                                    } else {
                                                        viewModel.speakMessage(text, messageId = messageId)
                                                    }
                                                }
                                            },
                                            onStopSpeakingClick = viewModel::stopSpeaking,
                                            onDismissVoiceNotice = dismissError,
                                            onExecuteDeviceAction = remember(context, coroutineScope, snackbarHostState) {
                                                { action ->
                                                    val launched = DeviceActionExecutor.execute(context, action)
                                                    if (!launched) {
                                                        coroutineScope.launch {
                                                            snackbarHostState.showSnackbar(
                                                                context.getString(R.string.open_action_fallback)
                                                            )
                                                        }
                                                    }
                                                }
                                            },
                                            onStartVoice = requestOrStartListening,
                                            onContinueByVoice = requestOrStartListening,
                                            onNewChat = remember(viewModel, triggerHaptic) {
                                                {
                                                    triggerHaptic()
                                                    viewModel.startNewConversation(goToHome = false)
                                                }
                                            },
                                            onRetry = retryLastFailedPrompt,
                                            onDismissError = dismissError,
                                            onGoHome = navigateHome
                                        )
                                    }

                                    composable(MobDestination.PROFILE.route) {
                                        ProfileScreen(
                                            preferences = uiState.preferences,
                                            authState = uiState.authState,
                                            highContrastBorders = uiState.preferences.highContrastBorders,
                                            onOpenMobAccount = remember(openSettingsAt, triggerHaptic) {
                                                {
                                                    triggerHaptic()
                                                    openSettingsAt(SettingsSubPage.MOB_ACCOUNT)
                                                }
                                            },
                                            onOpenEditProfile = remember(openSettingsAt, triggerHaptic) {
                                                {
                                                    triggerHaptic()
                                                    openSettingsAt(SettingsSubPage.EDIT_PROFILE)
                                                }
                                            },
                                            onOpenGoogleAccount = remember(openSettingsAt, triggerHaptic) {
                                                {
                                                    triggerHaptic()
                                                    openSettingsAt(SettingsSubPage.GOOGLE_ACCOUNT)
                                                }
                                            },
                                            onOpenAccountPrivacy = remember(openSettingsAt, triggerHaptic) {
                                                {
                                                    triggerHaptic()
                                                    openSettingsAt(SettingsSubPage.ACCOUNT_PRIVACY)
                                                }
                                            },
                                            onOpenSettings = remember(openSettingsAt, triggerHaptic) {
                                                {
                                                    triggerHaptic()
                                                    openSettingsAt(null)
                                                }
                                            },
                                            onBackToHome = navigateHome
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
                                            onSelectConversation = remember(viewModel, triggerHaptic) {
                                                { id ->
                                                    triggerHaptic()
                                                    viewModel.openConversation(id)
                                                }
                                            },
                                            onDeleteConversation = viewModel::deleteConversation,
                                            onNewConversation = remember(viewModel, triggerHaptic) {
                                                {
                                                    triggerHaptic()
                                                    viewModel.startNewConversation(goToHome = false)
                                                    viewModel.navigateTo(MobDestination.CONVERSATION)
                                                }
                                            },
                                            onBackToHome = navigateHome,
                                            modifier = Modifier
                                                .statusBarsPadding()
                                                .navigationBarsPadding()
                                        )
                                    }
                                }

                                val showInlineOverlay = uiState.overlayState == InteractionOverlayState.LISTENING ||
                                    (uiState.overlayState == InteractionOverlayState.THINKING &&
                                        uiState.destination != MobDestination.CONVERSATION)
                                if (showInlineOverlay) {
                                    InlineInteractionStateOverlay(
                                        overlayState = uiState.overlayState,
                                        speechState = uiState.speechState,
                                        highContrastBorders = uiState.preferences.highContrastBorders,
                                        onRetryMic = requestOrStartListening,
                                        onCancel = cancelActiveOverlay,
                                        voiceRmsFlow = viewModel.voiceRmsFlow
                                    )
                                }
                            }

                            if (showInputBar) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(MobBackgroundBlack)
                                        .let { base ->
                                            if (isWideScreen) base.navigationBarsPadding() else base
                                        }
                                ) {
                                    MobInputBar(
                                        overlayState = uiState.overlayState,
                                        draftText = uiState.draftText,
                                        isSending = uiState.isSending,
                                        micPermissionDenied = uiState.micPermissionDeniedBanner,
                                        highContrastBorders = uiState.preferences.highContrastBorders,
                                        onDraftChange = viewModel::onDraftChanged,
                                        onSubmit = remember(focusManager, viewModel, triggerHaptic) {
                                            {
                                                focusManager.clearFocus()
                                                triggerHaptic()
                                                viewModel.submitDraftMessage()
                                            }
                                        },
                                        onMicClick = requestOrStartListening,
                                        onCancelClick = cancelActiveOverlay
                                    )

                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(bottom = 6.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .clickable { openSettingsAt(SettingsSubPage.PERSONAL_VOICE) }
                                                .padding(horizontal = 12.dp, vertical = 4.dp)
                                                .testTag("chat_personal_voice_footer"),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "${stringResource(R.string.home_personal_voice)} · ",
                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                                                color = MobTextSecondary
                                            )
                                            Text(
                                                text = activeVoiceName,
                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                                                color = MobAccentLavender
                                            )
                                        }
                                    }
                                }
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
                        onSignInWithGoogle = remember(context, viewModel) {
                            {
                                viewModel.signInWithGoogle(context.findActivity() ?: context)
                            }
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
                        onDiscardVoiceCloneSample = viewModel::discardStagedSample,
                        onPlayVoiceCloneSample = viewModel::playStagedVoiceSample,
                        onStopVoiceCloneSamplePlayback = viewModel::stopStagedVoiceSamplePlayback,
                        onClearVoiceCloneError = viewModel::clearVoiceCloningError,
                        onSubmitVoiceClone = viewModel::submitVoiceClone,
                        onRequestDeleteCustomVoice = viewModel::requestDeleteCustomVoice,
                        onConfirmDeleteCustomVoice = viewModel::confirmDeleteCustomVoice,
                        onDismissDeleteCustomVoice = viewModel::dismissDeleteCustomVoice,
                        onOpenConversationHistory = remember(viewModel) {
                            {
                                initialSettingsSubPage = null
                                viewModel.closeSettingsOverlay()
                                viewModel.navigateTo(MobDestination.HISTORY)
                            }
                        },
                        onSelectMode = viewModel::setPreferredMode,
                        onToggleTts = viewModel::setTtsEnabled,
                        onSelectSpeechRate = viewModel::setSpeechRate,
                        onSelectSttProvider = viewModel::setSttProvider,
                        onSelectTtsProvider = viewModel::setTtsProvider,
                        onVoiceGatewayUrlChange = viewModel::setVoiceGatewayUrl,
                        onAiBackendUrlChange = viewModel::setAiBackendUrl,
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
                        onDismiss = remember(viewModel) {
                            {
                                initialSettingsSubPage = null
                                viewModel.closeSettingsOverlay()
                            }
                        },
                        voiceRecordingElapsedMsFlow = viewModel.voiceRecordingElapsedMsFlow
                    )
                }

                MobSplashScreen(
                    visible = showSplash,
                    onFinished = remember { { showSplash = false } }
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
