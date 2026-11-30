package com.example.viewmodel

import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.auth.AuthSessionProvider
import com.example.auth.MobAuthState
import com.example.auth.NoOpAuthSessionProvider
import com.example.backup.BackupOperationState
import com.example.backup.DriveBackupCoordinator
import com.example.backup.DriveAuthOutcome
import com.example.backup.DriveBackupEntry
import com.example.backup.DriveStorageQuota
import com.example.backup.RestoreConflictMode
import com.example.backup.RestorePreview
import com.example.data.repository.ConversationRepository
import com.example.data.repository.PreferencesStore
import com.example.data.security.LocalEncryptionStatus
import com.example.model.ChatMessage
import com.example.model.ConversationSummary
import com.example.model.HistoryDateGroup
import com.example.model.InteractionMode
import com.example.model.InteractionOverlayState
import com.example.model.MessageSender
import com.example.model.MobDestination
import com.example.model.MobLanguage
import com.example.model.SpeechRateOption
import com.example.model.SttProviderMode
import com.example.model.SuggestedCommand
import com.example.model.TextScaleOption
import com.example.model.TtsProviderMode
import com.example.model.UserPreferences
import com.example.model.VoiceProfile
import com.example.services.AiProviderException
import com.example.services.AssistantResponse
import com.example.services.AssistantService
import com.example.services.AssistantStreamEvent
import com.example.services.AudioInputDeviceOption
import com.example.services.AudioInputDeviceSource
import com.example.services.BackendAuthenticationException
import com.example.services.BackendNotConfiguredException
import com.example.services.BackendTimeoutException
import com.example.services.BackendUnavailableException
import com.example.services.CloudAiException
import com.example.services.DefaultPhoneOnlyInputSource
import com.example.services.FastApiAssistantService
import com.example.services.GatewayResult
import com.example.services.LocalOfflineAssistant
import com.example.services.NetworkPrivacyBoundary
import com.example.services.OutboundDecision
import com.example.services.NoOpVoiceSampleSource
import com.example.services.RecordingLimitReason
import com.example.services.SpeechService
import com.example.services.SpeechState
import com.example.services.StagedVoiceSample
import com.example.services.VoiceCatalogGateway
import com.example.services.VoiceOutputService
import com.example.services.VoiceOutputState
import com.example.services.VoiceSampleEvent
import com.example.services.VoiceSampleSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Calendar
import java.util.UUID

data class GroupedHistorySection(
    val group: HistoryDateGroup,
    val items: List<ConversationSummary>
)

data class BackupUiState(
    val operationState: BackupOperationState = BackupOperationState.Idle,
    val storageQuota: DriveStorageQuota? = null,
    val estimatedBackupBytes: Long = 0L,
    val backups: List<DriveBackupEntry> = emptyList(),
    val pendingRestorePreview: RestorePreview? = null,
    val entryNeedingPassphrase: DriveBackupEntry? = null,
    val pendingAuthIntentSender: IntentSender? = null,
    val localEncryptionStatus: LocalEncryptionStatus = LocalEncryptionStatus.ACTIVE
)

data class PersonalVoiceUiState(
    val isLoading: Boolean = false,
    val voices: List<VoiceProfile> = emptyList(),
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val isAuthError: Boolean = false,
    val isEndpointMissing: Boolean = false,
    val hasLoadedOnce: Boolean = false
)

data class VoiceCloningUiState(
    val isSheetOpen: Boolean = false,
    val voiceName: String = "",
    val voiceDescription: String = "",
    val speakerConsentConfirmed: Boolean = false,
    val isRecording: Boolean = false,
    val recordingElapsedMs: Long = 0L,
    val stagedSample: StagedVoiceSample? = null,
    val isPlayingSample: Boolean = false,
    val sampleNotice: String? = null,
    val isUploading: Boolean = false,
    val deletingVoiceId: String? = null,
    val pendingDeleteVoice: VoiceProfile? = null,
    val errorMessage: String? = null,
    val isAuthError: Boolean = false,
    val isEndpointMissing: Boolean = false
)

data class MobUiState(
    val destination: MobDestination = MobDestination.HOME,
    val overlayState: InteractionOverlayState = InteractionOverlayState.NONE,
    val draftText: String = "",
    val activeConversationId: String? = null,
    val isEphemeralSession: Boolean = false,
    val messages: List<ChatMessage> = emptyList(),
    val streamingMessage: ChatMessage? = null,
    val historySearchQuery: String = "",
    val groupedHistory: List<GroupedHistorySection> = emptyList(),
    val totalSavedCount: Int = 0,
    val preferences: UserPreferences = UserPreferences(),
    val speechState: SpeechState = SpeechState(),
    val voiceOutputState: VoiceOutputState = VoiceOutputState(),
    val isSending: Boolean = false,
    val errorMessage: String? = null,
    val lastFailedPrompt: String? = null,
    val micPermissionDeniedBanner: Boolean = false,
    val showSettingsOverlay: Boolean = false,
    val suggestedCommands: List<SuggestedCommand> = DEFAULT_SUGGESTED_COMMANDS,
    val backupState: BackupUiState = BackupUiState(),
    val authState: MobAuthState = MobAuthState(),
    val personalVoiceState: PersonalVoiceUiState = PersonalVoiceUiState(),
    val voiceCloningState: VoiceCloningUiState = VoiceCloningUiState()
)

val DEFAULT_SUGGESTED_COMMANDS = listOf(
    SuggestedCommand(
        title = "Call Rahul",
        prompt = "Hi MOB, call Rahul."
    ),
    SuggestedCommand(
        title = "Medicine at 8 PM",
        prompt = "Remind me to take my medicine at 8 PM."
    ),
    SuggestedCommand(
        title = "Make a UPI payment",
        prompt = "How do I make a UPI payment?"
    ),
    SuggestedCommand(
        title = "Help me book a cab",
        prompt = "Help me book a cab."
    )
)

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class MobViewModel(
    private val conversationRepository: ConversationRepository,
    private val preferencesRepository: PreferencesStore,
    private val speechService: SpeechService,
    private val voiceOutputService: VoiceOutputService,
    private val assistantService: AssistantService,
    private val backupCoordinator: DriveBackupCoordinator? = null,
    private val currentTimeMillisProvider: () -> Long = { System.currentTimeMillis() },
    private val authSessionProvider: AuthSessionProvider = NoOpAuthSessionProvider,
    private val voiceCatalogGateway: VoiceCatalogGateway? = null,
    private val voiceSampleSource: VoiceSampleSource = NoOpVoiceSampleSource,
    private val searchDebounceMs: Long = DEFAULT_SEARCH_DEBOUNCE_MS,
    private val audioInputDeviceSource: AudioInputDeviceSource = DefaultPhoneOnlyInputSource
) : ViewModel() {

    private val destinationFlow = MutableStateFlow(MobDestination.HOME)
    private val overlayStateFlow = MutableStateFlow(InteractionOverlayState.NONE)
    private val draftTextFlow = MutableStateFlow("")
    private val activeConversationIdFlow = MutableStateFlow<String?>(null)
    private val isEphemeralSessionFlow = MutableStateFlow(false)
    private val ephemeralMessagesFlow = MutableStateFlow<List<ChatMessage>>(emptyList())
    private val streamingMessageFlow = MutableStateFlow<ChatMessage?>(null)
    private val historySearchQueryFlow = MutableStateFlow("")
    private val isSendingFlow = MutableStateFlow(false)
    private val errorMessageFlow = MutableStateFlow<String?>(null)
    private val lastFailedPromptFlow = MutableStateFlow<String?>(null)
    private val micDeniedBannerFlow = MutableStateFlow(false)
    private val showSettingsOverlayFlow = MutableStateFlow(false)
    private val pendingDriveAuthIntentFlow = MutableStateFlow<IntentSender?>(null)
    private val personalVoiceStateFlow = MutableStateFlow(PersonalVoiceUiState())
    private val voiceCloningDraftFlow = MutableStateFlow(VoiceCloningUiState())
    private val availableInputDevicesFlow = MutableStateFlow(
        runCatching {
            audioInputDeviceSource.listAvailableInputs()
        }.getOrElse { DefaultPhoneOnlyInputSource.listAvailableInputs() }
    )
    private var selectedInputDeviceId: Int? = null

    private var activeRequestJob: Job? = null
    private var activeRequestToken: Long = 0L
    private var lastProcessedUid: String? = normalizeUid(authSessionProvider.authState.value.uid)

    init {
        conversationRepository.setActiveOwner(lastProcessedUid)
        backupCoordinator?.onActiveUserChanged(lastProcessedUid)

        viewModelScope.launch {
            val startupUid = lastProcessedUid
            preferencesRepository.setActiveUser(startupUid)
            voiceOutputService.onActiveUserChanged(startupUid.orEmpty())
            runCatching { conversationRepository.migrateLegacyPlaintextRecords() }
            if (startupUid != null) {
                backupCoordinator?.refreshLocalEstimate()
                backupCoordinator?.syncScheduledBackupForActiveUser()
            }
            val prefs = runCatching { preferencesRepository.preferencesFlow.first() }.getOrNull()
            if (prefs != null && NetworkPrivacyBoundary.evaluateCloudAi(prefs) is OutboundDecision.Allow) {
                launch { runCatching { assistantService.warmUp() } }
            }
            runCatching { authSessionProvider.attemptSilentSignIn() }
        }
        viewModelScope.launch {
            authSessionProvider.authState
                .map { normalizeUid(it.uid) }
                .distinctUntilChanged()
                .collect { uid ->
                    if (uid != lastProcessedUid) {
                        val previousUid = lastProcessedUid
                        lastProcessedUid = uid
                        resetSessionForAccountChange()
                        cleanupStagedVoiceSampleAndRecording()
                        voiceCloningDraftFlow.value = VoiceCloningUiState()
                        conversationRepository.setActiveOwner(uid)
                        preferencesRepository.setActiveUser(uid)
                        if (uid == null && previousUid != null) {
                            preferencesRepository.clearSignedOutTransientPreferences()
                        }
                        voiceOutputService.onActiveUserChanged(uid.orEmpty())
                        backupCoordinator?.onActiveUserChanged(uid)
                        personalVoiceStateFlow.value = PersonalVoiceUiState()
                        if (uid != null) {
                            backupCoordinator?.refreshLocalEstimate()
                            backupCoordinator?.syncScheduledBackupForActiveUser()
                        }
                    }
                }
        }
        viewModelScope.launch {
            voiceOutputService.outputState
                .map { it.previewAuthError }
                .distinctUntilChanged()
                .collect { isAuthError ->
                    if (isAuthError) {
                        runCatching { authSessionProvider.refreshSessionIfNeeded() }
                    }
                }
        }
        viewModelScope.launch {
            voiceSampleSource.events.collect { event ->
                when (event) {
                    is VoiceSampleEvent.RecordingAutoCompleted -> {
                        speechService.cancel()
                        voiceOutputService.stop()
                        val noticeMsg = if (event.reason == RecordingLimitReason.MAX_DURATION) {
                            "Reached 60-second recording limit. Listen or create your voice."
                        } else {
                            "Reached 10 MB recording limit. Listen or create your voice."
                        }
                        voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
                            stagedSample = event.sample,
                            sampleNotice = noticeMsg,
                            errorMessage = null
                        )
                    }
                    is VoiceSampleEvent.RecordingFailed -> {
                        voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
                            errorMessage = event.message,
                            sampleNotice = null
                        )
                    }
                }
            }
        }
    }

    private val activeMessagesFlow = combine(
        activeConversationIdFlow,
        isEphemeralSessionFlow,
        ephemeralMessagesFlow
    ) { id, isEphemeral, ephemeralMessages ->
        Triple(id, isEphemeral, ephemeralMessages)
    }.flatMapLatest { (id, isEphemeral, ephemeralMessages) ->
        when {
            isEphemeral -> flowOf(ephemeralMessages)
            id == null -> flowOf(emptyList())
            else -> conversationRepository.observeMessages(id)
        }
    }

    private val debouncedSearchQueryFlow = historySearchQueryFlow
        .map { it.trim() }
        .distinctUntilChanged()
        .debounce { query -> if (query.isEmpty()) 0L else searchDebounceMs }
        .distinctUntilChanged()

    private val filteredConversationsFlow = debouncedSearchQueryFlow.flatMapLatest { query ->
        conversationRepository.observeConversations(query)
    }

    private val groupedHistoryFlow = filteredConversationsFlow
        .distinctUntilChanged()
        .map { items ->
            groupConversationsByDate(
                items = items,
                nowMillis = currentTimeMillisProvider()
            )
        }
        .distinctUntilChanged()

    private val allConversationsCountFlow = conversationRepository.observeConversationCount()

    /**
     * High-frequency UI streams isolated from [uiState] so 10Hz audio RMS updates and
     * 200ms recording timer ticks never recompose the entire app scaffold or regroup history.
     */
    val voiceRmsFlow: StateFlow<Float> = speechService.state
        .map { it.rmsNormalized }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = 0f
        )

    val voiceRecordingElapsedMsFlow: StateFlow<Long> = voiceSampleSource.recordingState
        .map { it.elapsedMs }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = 0L
        )

    private val navAndThreadFlow = combine(
        destinationFlow,
        overlayStateFlow,
        draftTextFlow,
        activeConversationIdFlow,
        isEphemeralSessionFlow
    ) { dest, overlay, draft, activeId, isEphemeral ->
        NavSnapshot(dest, overlay, draft, activeId, isEphemeral)
    }

    private val historyAndMessagesFlow = combine(
        activeMessagesFlow,
        streamingMessageFlow,
        historySearchQueryFlow,
        groupedHistoryFlow,
        allConversationsCountFlow
    ) { messages, streamingMessage, query, groupedHistory, totalCount ->
        HistorySnapshot(messages, streamingMessage, query, groupedHistory, totalCount)
    }

    private val effectivePersonalVoiceFlow = combine(
        personalVoiceStateFlow,
        preferencesRepository.customVoicesFlow,
        authSessionProvider.authState
    ) { catalog, localCustomVoices, auth ->
        val uid = auth.uid?.trim().orEmpty()
        if (!auth.isSignedIn || uid.isEmpty()) {
            PersonalVoiceUiState()
        } else {
            val filteredLocal = localCustomVoices
                .filter { it.ownerUid.trim() == uid && it.ownerUid.isNotBlank() }
                .map { it.copy(isCustom = true, ownerUid = uid) }
            val filteredCatalog = catalog.voices.filter { voice ->
                !voice.isCustom || (voice.ownerUid.isNotBlank() && voice.ownerUid.trim() == uid)
            }
            val merged = mergeVoices(filteredLocal, filteredCatalog, uid)
            catalog.copy(voices = merged)
        }
    }

    private val isVoiceRecordingFlow = voiceSampleSource.recordingState
        .map { it.isRecording }
        .distinctUntilChanged()

    private val voiceCloningFlow = combine(
        voiceCloningDraftFlow,
        isVoiceRecordingFlow,
        voiceSampleSource.samplePlaybackState
    ) { draft, isRecording, playState ->
        draft.copy(
            isRecording = isRecording,
            recordingElapsedMs = 0L,
            isPlayingSample = playState.isPlaying,
            errorMessage = draft.errorMessage ?: playState.errorMessage
        )
    }

    private val speechStructureFlow = speechService.state
        .map { it.copy(rmsNormalized = 0f) }
        .distinctUntilChanged()

    private val servicesFlow = combine(
        preferencesRepository.preferencesFlow,
        speechStructureFlow,
        voiceOutputService.outputState,
        isSendingFlow,
        effectivePersonalVoiceFlow
    ) { prefs, speech, voiceOut, sending, personalVoice ->
        ServicesSnapshot(prefs, speech, voiceOut, sending, personalVoice)
    }

    private val alertsFlow = combine(
        errorMessageFlow,
        lastFailedPromptFlow,
        micDeniedBannerFlow,
        showSettingsOverlayFlow,
        combine(authSessionProvider.authState, voiceCloningFlow) { auth, cloning -> auth to cloning }
    ) { err, failed, micDenied, settings, (authState, cloningState) ->
        AlertsSnapshot(err, failed, micDenied, settings, authState, cloningState)
    }

    private val backupPrimaryFlow = if (backupCoordinator != null) {
        combine(
            backupCoordinator.operationState,
            backupCoordinator.storageQuota,
            backupCoordinator.estimatedBackupBytes,
            backupCoordinator.driveBackups
        ) { op, quota, estimate, list ->
            BackupPrimarySnapshot(op, quota, estimate, list)
        }
    } else {
        flowOf(BackupPrimarySnapshot())
    }

    private val backupSecondaryFlow = if (backupCoordinator != null) {
        combine(
            backupCoordinator.pendingRestorePreview,
            backupCoordinator.entryNeedingPassphrase,
            pendingDriveAuthIntentFlow,
            conversationRepository.encryptionStatus
        ) { preview, needPass, pendingIntent, encStatus ->
            BackupSecondarySnapshot(preview, needPass, pendingIntent, encStatus)
        }
    } else {
        combine(
            pendingDriveAuthIntentFlow,
            conversationRepository.encryptionStatus
        ) { pendingIntent, encStatus ->
            BackupSecondarySnapshot(null, null, pendingIntent, encStatus)
        }
    }

    private val backupUiFlow = combine(backupPrimaryFlow, backupSecondaryFlow) { primary, secondary ->
        BackupUiState(
            operationState = primary.operationState,
            storageQuota = primary.storageQuota,
            estimatedBackupBytes = primary.estimatedBackupBytes,
            backups = primary.backups,
            pendingRestorePreview = secondary.pendingRestorePreview,
            entryNeedingPassphrase = secondary.entryNeedingPassphrase,
            pendingAuthIntentSender = secondary.pendingAuthIntentSender,
            localEncryptionStatus = secondary.localEncryptionStatus
        )
    }

    val uiState: StateFlow<MobUiState> = combine(
        navAndThreadFlow,
        historyAndMessagesFlow,
        servicesFlow,
        alertsFlow,
        backupUiFlow
    ) { nav, hist, svc, alerts, backup ->
        MobUiState(
            destination = nav.destination,
            overlayState = nav.overlay,
            draftText = nav.draft,
            activeConversationId = nav.activeId,
            isEphemeralSession = nav.isEphemeral,
            messages = hist.messages,
            streamingMessage = hist.streamingMessage,
            historySearchQuery = hist.query,
            groupedHistory = hist.groupedHistory,
            totalSavedCount = hist.totalCount,
            preferences = svc.preferences,
            speechState = svc.speechState,
            voiceOutputState = svc.voiceOutputState,
            isSending = svc.isSending,
            errorMessage = alerts.errorMessage,
            lastFailedPrompt = alerts.lastFailedPrompt,
            micPermissionDeniedBanner = alerts.micDenied,
            showSettingsOverlay = alerts.showSettings,
            backupState = backup,
            authState = alerts.authState,
            personalVoiceState = svc.personalVoiceState,
            voiceCloningState = alerts.voiceCloningState
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = MobUiState()
    )

    fun navigateTo(destination: MobDestination) {
        if (overlayStateFlow.value != InteractionOverlayState.NONE) {
            cancelActiveOverlay()
        }
        destinationFlow.value = destination
    }

    fun onDraftChanged(text: String) {
        draftTextFlow.value = text
    }

    fun submitDraftMessage() {
        val text = draftTextFlow.value.trim()
        if (text.isEmpty() || isSendingFlow.value) return
        draftTextFlow.value = ""
        submitQuery(text)
    }

    fun submitSuggestedCommand(prompt: String) {
        if (isSendingFlow.value) return
        draftTextFlow.value = ""
        submitQuery(prompt)
    }

    fun startVoiceListening() {
        if (isSendingFlow.value) return
        voiceOutputService.stop()
        voiceSampleSource.stopSamplePlayback()
        errorMessageFlow.value = null
        micDeniedBannerFlow.value = false
        speechService.clearError()

        if (destinationFlow.value == MobDestination.HISTORY) {
            destinationFlow.value = MobDestination.HOME
        }
        overlayStateFlow.value = InteractionOverlayState.LISTENING

        val prefs = uiState.value.preferences
        val effectiveStt = NetworkPrivacyBoundary.effectiveSttProvider(prefs)
        val effectiveGatewayUrl = if (prefs.cloudVoiceConsent) prefs.voiceGatewayUrl else ""

        if (voiceSampleSource.recordingState.value.isRecording) {
            viewModelScope.launch {
                voiceSampleSource.cancelRecording()
                if (overlayStateFlow.value != InteractionOverlayState.LISTENING || isSendingFlow.value) {
                    return@launch
                }
                speechService.startListening(
                    providerMode = effectiveStt,
                    gatewayUrl = effectiveGatewayUrl,
                    languageTag = prefs.language.localeTag
                ) { recognizedText ->
                    if (recognizedText.isNotBlank() && !isSendingFlow.value) {
                        submitQuery(recognizedText)
                    }
                }
            }
            return
        }

        speechService.startListening(
            providerMode = effectiveStt,
            gatewayUrl = effectiveGatewayUrl,
            languageTag = prefs.language.localeTag
        ) { recognizedText ->
            if (recognizedText.isNotBlank() && !isSendingFlow.value) {
                submitQuery(recognizedText)
            }
        }
    }

    fun stopListeningAndSubmit() {
        speechService.stopListening()
    }

    fun onMicPermissionDenied() {
        micDeniedBannerFlow.value = true
        if (overlayStateFlow.value == InteractionOverlayState.LISTENING) {
            overlayStateFlow.value = InteractionOverlayState.NONE
        }
    }

    fun dismissMicPermissionBanner() {
        micDeniedBannerFlow.value = false
    }

    fun cancelActiveOverlay() {
        speechService.cancel()
        activeRequestToken += 1L
        activeRequestJob?.cancel()
        activeRequestJob = null
        streamingMessageFlow.value = null
        isSendingFlow.value = false
        overlayStateFlow.value = InteractionOverlayState.NONE
    }

    fun retryLastFailedPrompt() {
        if (isSendingFlow.value) return
        val failed = lastFailedPromptFlow.value ?: return
        errorMessageFlow.value = null
        lastFailedPromptFlow.value = null
        submitQuery(failed, appendUserBubble = false)
    }

    fun dismissError() {
        errorMessageFlow.value = null
        lastFailedPromptFlow.value = null
        micDeniedBannerFlow.value = false
        speechService.clearError()
        voiceOutputService.clearNotice()
    }

    fun refreshAudioInputDevices(): List<AudioInputDeviceOption> {
        val devices = runCatching {
            audioInputDeviceSource.listAvailableInputs()
        }.getOrElse { DefaultPhoneOnlyInputSource.listAvailableInputs() }
        val currentSelectedId = selectedInputDeviceId
        val stillExists = currentSelectedId == null ||
            devices.any { it.deviceId == currentSelectedId }
        if (!stillExists) {
            selectedInputDeviceId = null
            speechService.setPreferredInputDevice(null)
        }
        availableInputDevicesFlow.value = devices
        return devices
    }

    fun selectAudioInputDevice(deviceId: Int?) {
        selectedInputDeviceId = deviceId
        speechService.setPreferredInputDevice(deviceId)
    }

    fun startNewConversation(goToHome: Boolean = true) {
        speechService.cancel()
        voiceOutputService.stop()
        activeRequestToken += 1L
        activeRequestJob?.cancel()
        activeRequestJob = null
        streamingMessageFlow.value = null
        isSendingFlow.value = false
        overlayStateFlow.value = InteractionOverlayState.NONE
        errorMessageFlow.value = null
        lastFailedPromptFlow.value = null
        draftTextFlow.value = ""
        activeConversationIdFlow.value = null
        isEphemeralSessionFlow.value = false
        ephemeralMessagesFlow.value = emptyList()
        if (goToHome) {
            destinationFlow.value = MobDestination.HOME
        }
    }

    fun openConversation(conversationId: String) {
        speechService.cancel()
        voiceOutputService.stop()
        activeRequestToken += 1L
        activeRequestJob?.cancel()
        activeRequestJob = null
        streamingMessageFlow.value = null
        isSendingFlow.value = false
        errorMessageFlow.value = null
        lastFailedPromptFlow.value = null
        overlayStateFlow.value = InteractionOverlayState.NONE
        isEphemeralSessionFlow.value = false
        ephemeralMessagesFlow.value = emptyList()
        activeConversationIdFlow.value = conversationId
        destinationFlow.value = MobDestination.CONVERSATION
    }

    fun onHistorySearchQueryChanged(query: String) {
        historySearchQueryFlow.value = query
    }

    fun deleteConversation(conversationId: String) {
        viewModelScope.launch {
            if (activeConversationIdFlow.value == conversationId && !isEphemeralSessionFlow.value) {
                activeRequestToken += 1L
                activeRequestJob?.cancel()
                activeRequestJob = null
                streamingMessageFlow.value = null
                isSendingFlow.value = false
                overlayStateFlow.value = InteractionOverlayState.NONE
                activeConversationIdFlow.value = null
                if (destinationFlow.value == MobDestination.CONVERSATION) {
                    destinationFlow.value = MobDestination.HOME
                }
            }
            conversationRepository.deleteConversation(conversationId)
            if (showSettingsOverlayFlow.value) {
                backupCoordinator?.refreshLocalEstimate()
            }
        }
    }

    fun clearAllHistory() {
        viewModelScope.launch {
            if (!isEphemeralSessionFlow.value) {
                activeRequestToken += 1L
                activeRequestJob?.cancel()
                activeRequestJob = null
                streamingMessageFlow.value = null
                isSendingFlow.value = false
                overlayStateFlow.value = InteractionOverlayState.NONE
                activeConversationIdFlow.value = null
            }
            conversationRepository.clearAllHistory()
            if (showSettingsOverlayFlow.value) {
                backupCoordinator?.refreshLocalEstimate()
            }
        }
    }

    fun openSettingsOverlay() {
        showSettingsOverlayFlow.value = true
        val startingUid = normalizeUid(authSessionProvider.authState.value.uid)
        if (!authSessionProvider.authState.value.isSignedIn || startingUid == null) {
            return
        }
        viewModelScope.launch {
            backupCoordinator?.refreshLocalEstimate()
            val prefs = preferencesRepository.preferencesFlow.first()
            if (normalizeUid(authSessionProvider.authState.value.uid) != startingUid) return@launch
            if (prefs.googleDriveConnected) {
                backupCoordinator?.refreshQuotaAndBackups()
            }
            runCatching { authSessionProvider.refreshSessionIfNeeded() }
            val catalogState = personalVoiceStateFlow.value
            val gateway = voiceCatalogGateway
            if (normalizeUid(authSessionProvider.authState.value.uid) == startingUid &&
                authSessionProvider.authState.value.isSignedIn &&
                prefs.cloudVoiceConsent &&
                gateway != null &&
                gateway.isValidGatewayUrl(prefs.voiceGatewayUrl) &&
                !catalogState.hasLoadedOnce &&
                !catalogState.isLoading
            ) {
                loadVoiceCatalog()
            }
        }
    }

    fun closeSettingsOverlay() {
        if (voiceOutputService.outputState.value.previewingVoiceId != null) {
            voiceOutputService.stop()
        }
        closeVoiceCloningDialog()
        showSettingsOverlayFlow.value = false
        backupCoordinator?.clearOperationState()
        backupCoordinator?.cancelPendingRestore()
    }

    fun setUserName(name: String) {
        viewModelScope.launch { preferencesRepository.setUserName(name) }
    }

    fun setPreferredMode(mode: InteractionMode) {
        viewModelScope.launch { preferencesRepository.setPreferredMode(mode) }
    }

    fun setTtsEnabled(enabled: Boolean) {
        if (!enabled) voiceOutputService.stop()
        viewModelScope.launch { preferencesRepository.setTtsEnabled(enabled) }
    }

    fun setSttProvider(provider: SttProviderMode) {
        viewModelScope.launch { preferencesRepository.setSttProvider(provider) }
    }

    fun setTtsProvider(provider: TtsProviderMode) {
        viewModelScope.launch { preferencesRepository.setTtsProvider(provider) }
    }

    fun setSpeechRate(rate: SpeechRateOption) {
        viewModelScope.launch { preferencesRepository.setSpeechRate(rate) }
    }

    fun setVoiceGatewayUrl(url: String) {
        viewModelScope.launch { preferencesRepository.setVoiceGatewayUrl(url) }
    }

    fun setAiBackendUrl(url: String) {
        viewModelScope.launch { preferencesRepository.setAiBackendUrl(url) }
    }

    fun setLanguage(language: MobLanguage) {
        viewModelScope.launch { preferencesRepository.setLanguage(language) }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setNotificationsEnabled(enabled) }
    }

    fun setTextScale(scale: TextScaleOption) {
        viewModelScope.launch { preferencesRepository.setTextScale(scale) }
    }

    fun setHighContrastBorders(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setHighContrastBorders(enabled) }
    }

    fun setHapticsEnabled(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setHapticsEnabled(enabled) }
    }

    fun setSaveHistoryLocally(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setSaveHistoryLocally(enabled) }
    }

    fun setCloudAiConsent(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setCloudAiConsent(enabled)
            if (enabled) {
                launch { runCatching { assistantService.warmUp() } }
            }
        }
    }

    fun setCloudVoiceConsent(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setCloudVoiceConsent(enabled) }
    }

    fun connectGoogleDrive() {
        if (!isAuthenticatedSession()) return
        val coordinator = backupCoordinator ?: return
        viewModelScope.launch {
            when (val outcome = coordinator.connectGoogleDrive()) {
                is DriveAuthOutcome.NeedsUserConsent -> {
                    pendingDriveAuthIntentFlow.value = outcome.intentSender
                }
                else -> Unit
            }
        }
    }

    fun consumePendingDriveAuthIntent() {
        pendingDriveAuthIntentFlow.value = null
    }

    fun onDriveAuthIntentResult(data: Intent?) {
        if (!isAuthenticatedSession()) return
        val coordinator = backupCoordinator ?: return
        viewModelScope.launch {
            coordinator.handleAuthIntentResult(data)
        }
    }

    fun setRecoveryPassphrase(passphrase: String) {
        if (!isAuthenticatedSession()) return
        val coordinator = backupCoordinator ?: return
        viewModelScope.launch {
            coordinator.setRecoveryPassphrase(passphrase)
        }
    }

    fun refreshDriveBackups() {
        if (!isAuthenticatedSession()) return
        val coordinator = backupCoordinator ?: return
        viewModelScope.launch {
            coordinator.refreshQuotaAndBackups()
        }
    }

    fun triggerManualBackup() {
        if (!isAuthenticatedSession()) return
        val coordinator = backupCoordinator ?: return
        viewModelScope.launch {
            coordinator.performManualBackup()
        }
    }

    fun setAutoBackupEnabled(enabled: Boolean) {
        if (!isAuthenticatedSession()) return
        val coordinator = backupCoordinator ?: return
        viewModelScope.launch {
            coordinator.setAutoBackupEnabled(enabled)
        }
    }

    fun prepareRestore(entry: DriveBackupEntry, recoveryPassphrase: String? = null) {
        if (!isAuthenticatedSession()) return
        val coordinator = backupCoordinator ?: return
        viewModelScope.launch {
            coordinator.prepareRestore(entry, recoveryPassphrase)
        }
    }

    fun confirmRestore(mode: RestoreConflictMode) {
        if (!isAuthenticatedSession()) return
        val coordinator = backupCoordinator ?: return
        viewModelScope.launch {
            coordinator.confirmRestore(mode)
        }
    }

    fun cancelPendingRestore() {
        backupCoordinator?.cancelPendingRestore()
    }

    fun deleteDriveBackup(fileId: String) {
        if (!isAuthenticatedSession()) return
        val coordinator = backupCoordinator ?: return
        viewModelScope.launch {
            coordinator.deleteBackup(fileId)
        }
    }

    fun disconnectGoogleDrive(deleteCloudBackups: Boolean) {
        if (!isAuthenticatedSession()) return
        val coordinator = backupCoordinator ?: return
        viewModelScope.launch {
            coordinator.disconnectGoogleDrive(deleteCloudBackups)
        }
    }

    fun clearBackupOperationState() {
        backupCoordinator?.clearOperationState()
    }

    fun signInWithGoogle(activityContext: Context? = null) {
        viewModelScope.launch {
            authSessionProvider.signInWithGoogle(activityContext)
        }
    }

    fun signOut() {
        viewModelScope.launch {
            authSessionProvider.signOut()
        }
    }

    fun clearAuthError() {
        authSessionProvider.clearError()
    }

    fun loadVoiceCatalog() {
        val auth = authSessionProvider.authState.value
        val startingUid = normalizeUid(auth.uid)
        if (!auth.isSignedIn || startingUid == null) {
            personalVoiceStateFlow.value = PersonalVoiceUiState(
                errorMessage = "Sign in with Google to load personal ElevenLabs voices.",
                isAuthError = true
            )
            return
        }
        val gateway = voiceCatalogGateway
        if (gateway == null) {
            personalVoiceStateFlow.value = PersonalVoiceUiState(
                errorMessage = "Voice catalog gateway is unavailable in this configuration.",
                isEndpointMissing = true,
                hasLoadedOnce = true
            )
            return
        }
        viewModelScope.launch {
            val prefs = preferencesRepository.preferencesFlow.first()
            if (normalizeUid(authSessionProvider.authState.value.uid) != startingUid) return@launch
            if (!prefs.cloudVoiceConsent) {
                personalVoiceStateFlow.value = personalVoiceStateFlow.value.copy(
                    isLoading = false,
                    errorMessage = "Turn on Cloud Voice Providers consent in Privacy & Data to load your ElevenLabs voice catalog.",
                    isAuthError = false,
                    isEndpointMissing = false
                )
                return@launch
            }
            val cleanUrl = prefs.voiceGatewayUrl.trim()
            if (!gateway.isValidGatewayUrl(cleanUrl)) {
                personalVoiceStateFlow.value = personalVoiceStateFlow.value.copy(
                    isLoading = false,
                    errorMessage = if (cleanUrl.isEmpty()) {
                        "Configure an HTTPS Voice Gateway URL in Voice settings to load ElevenLabs voices."
                    } else {
                        "Voice Gateway URL must use HTTPS before loading ElevenLabs voices."
                    },
                    isAuthError = false,
                    isEndpointMissing = false
                )
                return@launch
            }

            personalVoiceStateFlow.value = personalVoiceStateFlow.value.copy(
                isLoading = true,
                errorMessage = null,
                isAuthError = false,
                isEndpointMissing = false
            )
            when (val result = gateway.fetchElevenLabsVoices(cleanUrl)) {
                is GatewayResult.Success -> {
                    if (normalizeUid(authSessionProvider.authState.value.uid) != startingUid) return@launch
                    personalVoiceStateFlow.value = PersonalVoiceUiState(
                        isLoading = false,
                        voices = result.value,
                        errorMessage = null,
                        isAuthError = false,
                        isEndpointMissing = false,
                        hasLoadedOnce = true
                    )
                }
                GatewayResult.Unconfigured -> {
                    if (normalizeUid(authSessionProvider.authState.value.uid) != startingUid) return@launch
                    personalVoiceStateFlow.value = personalVoiceStateFlow.value.copy(
                        isLoading = false,
                        errorMessage = "Configure an HTTPS Voice Gateway URL to load ElevenLabs voices.",
                        isAuthError = false,
                        isEndpointMissing = false,
                        hasLoadedOnce = true
                    )
                }
                is GatewayResult.RateLimited -> {
                    if (normalizeUid(authSessionProvider.authState.value.uid) != startingUid) return@launch
                    personalVoiceStateFlow.value = personalVoiceStateFlow.value.copy(
                        isLoading = false,
                        errorMessage = result.message,
                        isAuthError = false,
                        isEndpointMissing = false,
                        hasLoadedOnce = true
                    )
                }
                is GatewayResult.Unavailable -> {
                    if (normalizeUid(authSessionProvider.authState.value.uid) != startingUid) return@launch
                    personalVoiceStateFlow.value = personalVoiceStateFlow.value.copy(
                        isLoading = false,
                        voices = if (result.endpointMissing || result.isAuthError) {
                            emptyList()
                        } else {
                            personalVoiceStateFlow.value.voices
                        },
                        errorMessage = result.message,
                        isAuthError = result.isAuthError,
                        isEndpointMissing = result.endpointMissing,
                        hasLoadedOnce = true
                    )
                    if (result.isAuthError) {
                        runCatching { authSessionProvider.refreshSessionIfNeeded() }
                    }
                }
            }
        }
    }

    fun selectPersonalVoice(voice: VoiceProfile) {
        val uid = normalizeUid(authSessionProvider.authState.value.uid) ?: return
        if (voice.voiceId.isBlank()) return
        if (!hasStrictVoiceOwnership(voice, uid)) return
        viewModelScope.launch {
            preferencesRepository.setSelectedVoice(voice.voiceId, voice.name)
        }
    }

    fun resetToDefaultVoice() {
        voiceOutputService.stop()
        viewModelScope.launch {
            if (authSessionProvider.authState.value.isSignedIn) {
                preferencesRepository.clearSelectedVoice()
            } else {
                preferencesRepository.setTtsProvider(TtsProviderMode.ANDROID_NATIVE)
            }
        }
    }

    fun previewVoice(voice: VoiceProfile) {
        val auth = authSessionProvider.authState.value
        val uid = normalizeUid(auth.uid)
        if (!auth.isSignedIn || uid == null) {
            personalVoiceStateFlow.value = personalVoiceStateFlow.value.copy(
                errorMessage = "Sign in with Google to preview ElevenLabs voices.",
                isAuthError = true
            )
            return
        }
        if (!hasStrictVoiceOwnership(voice, uid)) {
            personalVoiceStateFlow.value = personalVoiceStateFlow.value.copy(
                errorMessage = "You are not authorized to preview this custom voice.",
                isAuthError = true
            )
            return
        }
        viewModelScope.launch {
            val prefs = preferencesRepository.preferencesFlow.first()
            if (normalizeUid(authSessionProvider.authState.value.uid) != uid) return@launch
            if (!prefs.cloudVoiceConsent) {
                personalVoiceStateFlow.value = personalVoiceStateFlow.value.copy(
                    errorMessage = "Turn on Cloud Voice Providers consent in Privacy & Data to preview voices.",
                    isAuthError = false
                )
                return@launch
            }
            stopActiveCaptureForPlayback()
            voiceOutputService.previewVoice(
                voice = voice,
                gatewayUrl = prefs.voiceGatewayUrl,
                languageTag = prefs.language.localeTag,
                speechRate = prefs.speechRate.rate,
                userId = uid
            )
        }
    }

    fun stopVoicePreview() {
        voiceOutputService.stop()
    }

    fun clearPersonalVoiceError() {
        personalVoiceStateFlow.value = personalVoiceStateFlow.value.copy(
            statusMessage = null,
            errorMessage = null,
            isAuthError = false,
            isEndpointMissing = false
        )
        voiceOutputService.clearNotice()
    }

    fun openVoiceCloningDialog() {
        val auth = authSessionProvider.authState.value
        if (!auth.isSignedIn) {
            personalVoiceStateFlow.value = personalVoiceStateFlow.value.copy(
                errorMessage = "Sign in with Google to create custom ElevenLabs voices.",
                isAuthError = true
            )
            return
        }
        personalVoiceStateFlow.value = personalVoiceStateFlow.value.copy(
            statusMessage = null,
            errorMessage = null
        )
        voiceCloningDraftFlow.value = VoiceCloningUiState(isSheetOpen = true)
    }

    fun closeVoiceCloningDialog() {
        viewModelScope.launch {
            cleanupStagedVoiceSampleAndRecording()
            voiceCloningDraftFlow.value = VoiceCloningUiState(isSheetOpen = false)
        }
    }

    fun onVoiceCloneNameChanged(name: String) {
        voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
            voiceName = name.take(60),
            errorMessage = null
        )
    }

    fun onVoiceCloneDescriptionChanged(description: String) {
        voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
            voiceDescription = description.take(240),
            errorMessage = null
        )
    }

    fun onSpeakerConsentConfirmedChanged(confirmed: Boolean) {
        voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
            speakerConsentConfirmed = confirmed,
            errorMessage = null
        )
    }

    fun startVoiceSampleRecording() {
        val auth = authSessionProvider.authState.value
        if (!auth.isSignedIn) return
        if (voiceCloningDraftFlow.value.isUploading) return

        // Release any active mic/playback owners before capturing a voice sample.
        if (overlayStateFlow.value == InteractionOverlayState.LISTENING) {
            overlayStateFlow.value = InteractionOverlayState.NONE
        }
        voiceOutputService.stop()
        voiceSampleSource.stopSamplePlayback()
        voiceSampleSource.clearSamplePlaybackError()

        viewModelScope.launch {
            speechService.cancelAndAwaitRelease()
            val previousSample = voiceCloningDraftFlow.value.stagedSample
            if (previousSample != null) {
                voiceSampleSource.deleteSampleFile(previousSample.file)
                voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
                    stagedSample = null,
                    sampleNotice = null
                )
            }
            voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
                errorMessage = null,
                sampleNotice = null
            )
            val result = voiceSampleSource.startRecording()
            result.onFailure { err ->
                voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
                    errorMessage = err.localizedMessage ?: "Unable to start microphone recording."
                )
            }
        }
    }

    fun stopVoiceSampleRecording() {
        viewModelScope.launch {
            val result = voiceSampleSource.stopRecording()
            result.onSuccess { sample ->
                voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
                    stagedSample = sample,
                    errorMessage = null
                )
            }.onFailure { err ->
                voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
                    errorMessage = err.localizedMessage ?: "Voice sample recording could not be saved."
                )
            }
        }
    }

    fun cancelVoiceSampleRecording() {
        viewModelScope.launch {
            voiceSampleSource.cancelRecording()
        }
    }

    fun onAudioFileSelected(uri: Uri) {
        if (voiceCloningDraftFlow.value.isUploading) return
        voiceSampleSource.stopSamplePlayback()
        voiceSampleSource.clearSamplePlaybackError()
        viewModelScope.launch {
            val previousSample = voiceCloningDraftFlow.value.stagedSample
            if (previousSample != null) {
                voiceSampleSource.deleteSampleFile(previousSample.file)
                voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
                    stagedSample = null,
                    sampleNotice = null
                )
            }
            val result = voiceSampleSource.stagePickedAudio(uri)
            result.onSuccess { sample ->
                voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
                    stagedSample = sample,
                    sampleNotice = null,
                    errorMessage = null
                )
            }.onFailure { err ->
                voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
                    errorMessage = err.localizedMessage ?: "Unable to load selected audio file."
                )
            }
        }
    }

    fun playStagedVoiceSample() {
        val draft = voiceCloningDraftFlow.value
        if (draft.isUploading || voiceSampleSource.recordingState.value.isRecording) return
        val sample = draft.stagedSample
        if (sample == null || !sample.file.exists()) {
            voiceCloningDraftFlow.value = draft.copy(
                errorMessage = "Record or select an audio voice sample first."
            )
            return
        }
        if (overlayStateFlow.value == InteractionOverlayState.LISTENING) {
            overlayStateFlow.value = InteractionOverlayState.NONE
        }
        voiceOutputService.stop()
        voiceSampleSource.clearSamplePlaybackError()
        voiceCloningDraftFlow.value = draft.copy(errorMessage = null)
        viewModelScope.launch {
            speechService.cancelAndAwaitRelease()
            voiceSampleSource.startSamplePlayback(sample.file)
        }
    }

    fun stopStagedVoiceSamplePlayback() {
        voiceSampleSource.stopSamplePlayback()
    }

    fun onVoiceCloneMicPermissionDenied() {
        voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
            errorMessage = "Microphone permission is required to record a voice sample. You can still select an existing audio recording."
        )
    }

    fun discardStagedSample() {
        voiceSampleSource.stopSamplePlayback()
        voiceSampleSource.clearSamplePlaybackError()
        val sample = voiceCloningDraftFlow.value.stagedSample
        voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
            stagedSample = null,
            sampleNotice = null,
            errorMessage = null
        )
        voiceSampleSource.deleteSampleFile(sample?.file)
    }

    fun clearVoiceCloningError() {
        voiceSampleSource.clearSamplePlaybackError()
        voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
            errorMessage = null,
            isAuthError = false,
            isEndpointMissing = false
        )
    }

    fun submitVoiceClone() {
        voiceSampleSource.stopSamplePlayback()
        val auth = authSessionProvider.authState.value
        val uid = auth.uid?.trim().orEmpty()
        if (!auth.isSignedIn || uid.isEmpty()) {
            voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
                errorMessage = "Sign in with Google before creating a custom voice.",
                isAuthError = true
            )
            return
        }

        val draft = voiceCloningDraftFlow.value
        if (draft.isUploading) return
        if (voiceSampleSource.recordingState.value.isRecording) {
            voiceCloningDraftFlow.value = draft.copy(
                errorMessage = "Stop the active voice recording before uploading."
            )
            return
        }
        val cleanName = draft.voiceName.trim()
        if (cleanName.isEmpty()) {
            voiceCloningDraftFlow.value = draft.copy(
                errorMessage = "Enter a name for your custom voice."
            )
            return
        }
        val sample = draft.stagedSample
        if (sample == null || !sample.file.exists()) {
            voiceCloningDraftFlow.value = draft.copy(
                errorMessage = "Record or select an audio voice sample first."
            )
            return
        }
        if (!draft.speakerConsentConfirmed) {
            voiceCloningDraftFlow.value = draft.copy(
                errorMessage = "Confirm speaker consent before uploading a voice sample to ElevenLabs."
            )
            return
        }

        val gateway = voiceCatalogGateway
        if (gateway == null) {
            voiceCloningDraftFlow.value = draft.copy(
                errorMessage = "Voice Gateway is unavailable in this configuration.",
                isEndpointMissing = true
            )
            return
        }

        viewModelScope.launch {
            val prefs = preferencesRepository.preferencesFlow.first()
            if (!prefs.cloudVoiceConsent) {
                voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
                    errorMessage = "Turn on Cloud Voice Providers consent in Privacy & Data before uploading a sample."
                )
                return@launch
            }
            val cleanUrl = prefs.voiceGatewayUrl.trim()
            if (!gateway.isValidGatewayUrl(cleanUrl)) {
                voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
                    errorMessage = if (cleanUrl.isEmpty()) {
                        "Configure an HTTPS Voice Gateway URL in Voice settings first."
                    } else {
                        "Voice Gateway URL must use HTTPS before uploading voice samples."
                    }
                )
                return@launch
            }

            voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
                isUploading = true,
                errorMessage = null,
                isAuthError = false,
                isEndpointMissing = false
            )

            val result = gateway.cloneElevenLabsVoice(
                gatewayUrl = cleanUrl,
                voiceName = cleanName,
                description = draft.voiceDescription.trim(),
                sampleFile = sample.file,
                mimeType = sample.mimeType,
                speakerConsentConfirmed = true
            )

            if (authSessionProvider.authState.value.uid?.trim() != uid) {
                voiceSampleSource.deleteSampleFile(sample.file)
                return@launch
            }

            when (result) {
                is GatewayResult.Success -> {
                    val created = result.value.copy(
                        isCustom = true,
                        ownerUid = uid,
                        category = result.value.category.ifBlank { "cloned" }
                    )
                    preferencesRepository.saveCustomVoiceProfile(created)
                    voiceSampleSource.deleteSampleFile(sample.file)
                    val updatedList = listOf(created) + personalVoiceStateFlow.value.voices
                        .filterNot { it.voiceId == created.voiceId }
                    personalVoiceStateFlow.value = personalVoiceStateFlow.value.copy(
                        voices = updatedList,
                        statusMessage = "Custom voice \u201c${created.name}\u201d created and added to your voice catalog.",
                        errorMessage = null,
                        isAuthError = false,
                        isEndpointMissing = false,
                        hasLoadedOnce = true
                    )
                    voiceCloningDraftFlow.value = VoiceCloningUiState(isSheetOpen = false)
                }
                GatewayResult.Unconfigured -> {
                    voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
                        isUploading = false,
                        errorMessage = "Configure an HTTPS Voice Gateway URL first."
                    )
                }
                is GatewayResult.RateLimited -> {
                    voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
                        isUploading = false,
                        errorMessage = result.message
                    )
                }
                is GatewayResult.Unavailable -> {
                    voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
                        isUploading = false,
                        errorMessage = result.message,
                        isAuthError = result.isAuthError,
                        isEndpointMissing = result.endpointMissing
                    )
                    if (result.isAuthError) {
                        runCatching { authSessionProvider.refreshSessionIfNeeded() }
                    }
                }
            }
        }
    }

    fun requestDeleteCustomVoice(voice: VoiceProfile) {
        if (!voice.isCustom) return
        val uid = normalizeUid(authSessionProvider.authState.value.uid) ?: return
        if (!hasStrictVoiceOwnership(voice, uid)) return
        voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
            pendingDeleteVoice = voice
        )
    }

    fun dismissDeleteCustomVoice() {
        voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
            pendingDeleteVoice = null
        )
    }

    fun confirmDeleteCustomVoice() {
        val voice = voiceCloningDraftFlow.value.pendingDeleteVoice ?: return
        val auth = authSessionProvider.authState.value
        val uid = normalizeUid(auth.uid)
        voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(pendingDeleteVoice = null)
        if (!auth.isSignedIn || uid == null) return
        if (!voice.isCustom || !hasStrictVoiceOwnership(voice, uid)) return

        viewModelScope.launch {
            voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(
                deletingVoiceId = voice.voiceId
            )
            val prefs = preferencesRepository.preferencesFlow.first()
            val gateway = voiceCatalogGateway
            val cleanUrl = prefs.voiceGatewayUrl.trim()

            var remoteDeleteNotice: String? = null
            if (gateway != null && prefs.cloudVoiceConsent && gateway.isValidGatewayUrl(cleanUrl)) {
                when (val result = gateway.deleteCustomVoice(cleanUrl, voice.voiceId)) {
                    is GatewayResult.Success -> {
                        remoteDeleteNotice = "Deleted custom voice \u201c${voice.name}\u201d from ElevenLabs and cleared local data."
                    }
                    is GatewayResult.Unavailable -> {
                        if (result.endpointMissing) {
                            remoteDeleteNotice = "Removed \u201c${voice.name}\u201d and cached audio from this device. Your Voice Gateway does not yet expose DELETE /v1/voice/{voiceId} for remote ElevenLabs deletion."
                        } else {
                            voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(deletingVoiceId = null)
                            personalVoiceStateFlow.value = personalVoiceStateFlow.value.copy(
                                errorMessage = result.message,
                                isAuthError = result.isAuthError
                            )
                            if (result.isAuthError) {
                                runCatching { authSessionProvider.refreshSessionIfNeeded() }
                            }
                            return@launch
                        }
                    }
                    is GatewayResult.RateLimited -> {
                        voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(deletingVoiceId = null)
                        personalVoiceStateFlow.value = personalVoiceStateFlow.value.copy(
                            errorMessage = result.message
                        )
                        return@launch
                    }
                    GatewayResult.Unconfigured -> {
                        remoteDeleteNotice = "Removed \u201c${voice.name}\u201d and cached audio from this device."
                    }
                }
            } else {
                remoteDeleteNotice = "Removed \u201c${voice.name}\u201d and cached audio from this device."
            }

            if (authSessionProvider.authState.value.uid?.trim() != uid) {
                voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(deletingVoiceId = null)
                return@launch
            }

            preferencesRepository.removeCustomVoiceProfile(voice.voiceId)
            voiceOutputService.clearCachedAudioForVoice(voice.voiceId, uid)
            personalVoiceStateFlow.value = personalVoiceStateFlow.value.copy(
                voices = personalVoiceStateFlow.value.voices.filterNot { it.voiceId == voice.voiceId },
                statusMessage = remoteDeleteNotice,
                errorMessage = null,
                isAuthError = false
            )
            voiceCloningDraftFlow.value = voiceCloningDraftFlow.value.copy(deletingVoiceId = null)
        }
    }

    private suspend fun cleanupStagedVoiceSampleAndRecording() {
        voiceSampleSource.stopSamplePlayback()
        voiceSampleSource.clearSamplePlaybackError()
        runCatching { voiceSampleSource.cancelRecording() }
        val staged = voiceCloningDraftFlow.value.stagedSample
        if (staged != null) {
            voiceSampleSource.deleteSampleFile(staged.file)
        }
        voiceSampleSource.clearAllTempSamples()
    }

    private fun hasStrictVoiceOwnership(voice: VoiceProfile, uid: String?): Boolean {
        if (!voice.isCustom) return true
        val normalizedUid = normalizeUid(uid) ?: return false
        val voiceOwner = voice.ownerUid.trim()
        return voiceOwner.isNotEmpty() && voiceOwner == normalizedUid
    }

    private fun mergeVoices(
        localCustom: List<VoiceProfile>,
        gatewayVoices: List<VoiceProfile>,
        uid: String
    ): List<VoiceProfile> {
        if (localCustom.isEmpty()) return gatewayVoices
        val gatewayById = gatewayVoices.associateBy { it.voiceId }
        val mergedCustom = localCustom.map { local ->
            val remote = gatewayById[local.voiceId]
            if (remote != null) {
                remote.copy(
                    isCustom = true,
                    ownerUid = uid,
                    category = remote.category.ifBlank { local.category.ifBlank { "cloned" } },
                    description = remote.description.ifBlank { local.description }
                )
            } else {
                local
            }
        }
        val customIds = mergedCustom.mapTo(HashSet()) { it.voiceId }
        val remainingGateway = gatewayVoices.filterNot { it.voiceId in customIds }
        return mergedCustom + remainingGateway
    }

    fun speakMessage(text: String, messageId: String? = null) {
        stopActiveCaptureForPlayback()
        val prefs = uiState.value.preferences
        val auth = authSessionProvider.authState.value
        val effectiveTts = NetworkPrivacyBoundary.effectiveTtsProvider(prefs)
        val effectiveGatewayUrl = if (prefs.cloudVoiceConsent) prefs.voiceGatewayUrl else ""
        voiceOutputService.speak(
            text = text,
            providerMode = effectiveTts,
            gatewayUrl = effectiveGatewayUrl,
            languageTag = prefs.language.localeTag,
            speechRate = prefs.speechRate.rate,
            messageId = messageId,
            voiceId = resolveActiveVoiceId(prefs, auth, effectiveTts),
            userId = auth.uid.orEmpty()
        )
    }

    fun repeatLastSpoken(fallbackText: String? = null, messageId: String? = null) {
        stopActiveCaptureForPlayback()
        val prefs = uiState.value.preferences
        val auth = authSessionProvider.authState.value
        val effectiveTts = NetworkPrivacyBoundary.effectiveTtsProvider(prefs)
        val effectiveGatewayUrl = if (prefs.cloudVoiceConsent) prefs.voiceGatewayUrl else ""
        val outState = uiState.value.voiceOutputState
        val matchesCachedMessage = outState.canRepeat &&
            (messageId == null || outState.lastSpokenMessageId == messageId)

        if (matchesCachedMessage) {
            voiceOutputService.repeat(
                providerMode = effectiveTts,
                gatewayUrl = effectiveGatewayUrl,
                languageTag = prefs.language.localeTag,
                speechRate = prefs.speechRate.rate,
                messageId = messageId,
                voiceId = resolveActiveVoiceId(prefs, auth, effectiveTts),
                userId = auth.uid.orEmpty()
            )
        } else if (!fallbackText.isNullOrBlank()) {
            speakMessage(fallbackText, messageId = messageId)
        }
    }

    fun stopSpeaking() {
        voiceOutputService.stop()
    }

    fun onAppBackgrounded() {
        if (overlayStateFlow.value == InteractionOverlayState.LISTENING) {
            overlayStateFlow.value = InteractionOverlayState.NONE
        }
        speechService.cancel()
        voiceOutputService.stop()
        voiceSampleSource.stopSamplePlayback()
        if (voiceSampleSource.recordingState.value.isRecording) {
            viewModelScope.launch {
                voiceSampleSource.cancelRecording()
            }
        }
    }

    private fun stopActiveCaptureForPlayback() {
        if (overlayStateFlow.value == InteractionOverlayState.LISTENING) {
            overlayStateFlow.value = InteractionOverlayState.NONE
        }
        speechService.cancel()
        voiceSampleSource.stopSamplePlayback()
        if (voiceSampleSource.recordingState.value.isRecording) {
            viewModelScope.launch {
                voiceSampleSource.cancelRecording()
            }
        }
    }

    private fun resolveActiveVoiceId(
        prefs: UserPreferences,
        authState: MobAuthState,
        effectiveTts: TtsProviderMode
    ): String {
        return if (authState.isSignedIn && effectiveTts == TtsProviderMode.ELEVENLABS) {
            prefs.selectedVoiceId
        } else {
            ""
        }
    }

    private fun submitQuery(
        query: String,
        appendUserBubble: Boolean = true
    ) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return

        val requestToken = ++activeRequestToken
        activeRequestJob?.cancel()
        streamingMessageFlow.value = null
        errorMessageFlow.value = null
        lastFailedPromptFlow.value = null
        voiceOutputService.stop()

        overlayStateFlow.value = InteractionOverlayState.THINKING
        isSendingFlow.value = true
        destinationFlow.value = MobDestination.CONVERSATION

        activeRequestJob = viewModelScope.launch {
            try {
                val startingUid = normalizeUid(authSessionProvider.authState.value.uid)
                val prefs = preferencesRepository.preferencesFlow.first()
                if (requestToken != activeRequestToken || normalizeUid(authSessionProvider.authState.value.uid) != startingUid) {
                    return@launch
                }

                val shouldSaveToRoom = startingUid != null && prefs.saveHistoryLocally && !isEphemeralSessionFlow.value
                val convId: String
                val rawHistory: List<ChatMessage>

                if (shouldSaveToRoom) {
                    val currentId = activeConversationIdFlow.value
                    val isFirst = currentId == null
                    convId = currentId ?: conversationRepository.createConversation(trimmed).also {
                        activeConversationIdFlow.value = it
                    }
                    rawHistory = if (isFirst) {
                        emptyList()
                    } else {
                        val contextLimit = if (appendUserBubble) {
                            ConversationRepository.DEFAULT_AI_CONTEXT_MESSAGE_LIMIT
                        } else {
                            ConversationRepository.DEFAULT_AI_CONTEXT_MESSAGE_LIMIT + 1
                        }
                        conversationRepository.getRecentMessagesOnce(convId, limit = contextLimit)
                    }
                    if (appendUserBubble) {
                        val userMsg = ChatMessage(
                            id = UUID.randomUUID().toString(),
                            conversationId = convId,
                            sender = MessageSender.USER,
                            content = trimmed,
                            timestamp = currentTimeMillisProvider()
                        )
                        conversationRepository.addMessage(
                            message = userMsg,
                            updateTitleIfBlank = if (isFirst) trimmed else null
                        )
                    }
                } else {
                    val currentId = activeConversationIdFlow.value
                    val priorVisibleMessages = if (!isEphemeralSessionFlow.value && currentId != null && startingUid != null) {
                        conversationRepository.getMessagesOnce(currentId)
                    } else {
                        ephemeralMessagesFlow.value
                    }
                    if (!isEphemeralSessionFlow.value) {
                        ephemeralMessagesFlow.value = priorVisibleMessages
                        isEphemeralSessionFlow.value = true
                    }
                    convId = currentId ?: UUID.randomUUID().toString().also {
                        activeConversationIdFlow.value = it
                    }
                    rawHistory = ephemeralMessagesFlow.value
                    if (appendUserBubble) {
                        val userMsg = ChatMessage(
                            id = UUID.randomUUID().toString(),
                            conversationId = convId,
                            sender = MessageSender.USER,
                            content = trimmed,
                            timestamp = currentTimeMillisProvider()
                        )
                        ephemeralMessagesFlow.value = rawHistory + userMsg
                    }
                }

                // On retry (appendUserBubble == false), drop the trailing failed user message so
                // sendMessage doesn't receive it twice in history.
                val historyForAi = if (!appendUserBubble) {
                    val last = rawHistory.lastOrNull()
                    if (last != null && last.sender == MessageSender.USER && last.content.trim() == trimmed) {
                        rawHistory.dropLast(1)
                    } else {
                        rawHistory
                    }
                } else {
                    rawHistory
                }

                val assistantMessageId = UUID.randomUUID().toString()
                val assistantStartTimestamp = currentTimeMillisProvider()

                val response = when (NetworkPrivacyBoundary.evaluateCloudAi(prefs)) {
                    is OutboundDecision.Allow -> {
                        var completed: AssistantResponse? = null
                        assistantService.streamMessage(
                            userMessage = trimmed,
                            history = historyForAi,
                            preferredMode = prefs.preferredMode,
                            language = prefs.language
                        ).collect { event ->
                            val currentUid = normalizeUid(authSessionProvider.authState.value.uid)
                            if (requestToken != activeRequestToken ||
                                activeConversationIdFlow.value != convId ||
                                currentUid != startingUid
                            ) {
                                throw CancellationException("Active session changed while streaming")
                            }
                            when (event) {
                                is AssistantStreamEvent.PartialReply -> {
                                    if (event.text.isNotEmpty()) {
                                        streamingMessageFlow.value = ChatMessage(
                                            id = assistantMessageId,
                                            conversationId = convId,
                                            sender = MessageSender.MOB,
                                            content = event.text,
                                            mode = InteractionMode.CONVERSATION,
                                            action = null,
                                            timestamp = assistantStartTimestamp
                                        )
                                    }
                                }
                                is AssistantStreamEvent.Completed -> {
                                    completed = event.response
                                }
                            }
                        }
                        completed ?: throw IllegalStateException("MOB received an empty response. Please try again.")
                    }
                    is OutboundDecision.BlockUseLocal -> {
                        LocalOfflineAssistant.handleLocally(
                            userMessage = trimmed,
                            language = prefs.language
                        )
                    }
                }

                val currentUid = normalizeUid(authSessionProvider.authState.value.uid)
                if (requestToken != activeRequestToken || activeConversationIdFlow.value != convId || currentUid != startingUid) {
                    return@launch
                }

                val mobMsg = ChatMessage(
                    id = assistantMessageId,
                    conversationId = convId,
                    sender = MessageSender.MOB,
                    content = response.reply,
                    mode = response.mode,
                    action = response.action,
                    timestamp = currentTimeMillisProvider()
                )

                if (shouldSaveToRoom) {
                    conversationRepository.addMessage(mobMsg)
                } else {
                    ephemeralMessagesFlow.value = ephemeralMessagesFlow.value + mobMsg
                }

                streamingMessageFlow.value = null
                overlayStateFlow.value = InteractionOverlayState.NONE
                destinationFlow.value = MobDestination.CONVERSATION

                if (prefs.ttsEnabled) {
                    val auth = authSessionProvider.authState.value
                    val effectiveTts = NetworkPrivacyBoundary.effectiveTtsProvider(prefs)
                    val effectiveGatewayUrl = if (prefs.cloudVoiceConsent) prefs.voiceGatewayUrl else ""
                    voiceOutputService.speak(
                        text = response.reply,
                        providerMode = effectiveTts,
                        gatewayUrl = effectiveGatewayUrl,
                        languageTag = prefs.language.localeTag,
                        speechRate = prefs.speechRate.rate,
                        messageId = mobMsg.id,
                        voiceId = resolveActiveVoiceId(prefs, auth, effectiveTts),
                        userId = auth.uid.orEmpty()
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                safeLogE("MOB assistant query failed", e)
                if (requestToken == activeRequestToken) {
                    streamingMessageFlow.value = null
                    lastFailedPromptFlow.value = trimmed
                    errorMessageFlow.value = sanitizeChatErrorMessage(e)
                    overlayStateFlow.value = InteractionOverlayState.NONE
                }
            } finally {
                if (requestToken == activeRequestToken) {
                    streamingMessageFlow.value = null
                    isSendingFlow.value = false
                }
            }
        }
    }

    private fun sanitizeChatErrorMessage(error: Exception): String {
        if (error is CloudAiException && !error.message.isNullOrBlank()) {
            return error.message!!
        }
        val causes = ArrayList<Throwable>(8)
        val seen = HashSet<Throwable>()
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 8 && seen.add(cur)) {
            causes.add(cur)
            cur = cur.cause
            depth++
        }
        val raw = buildString {
            for (cause in causes) {
                if (!cause.message.isNullOrBlank()) {
                    append(cause.message).append(' ')
                }
            }
        }
        val hasTimeoutCause = causes.any {
            it is TimeoutCancellationException || it is SocketTimeoutException
        }
        val hasNetworkCause = causes.any {
            it is UnknownHostException || it is ConnectException
        }
        return when {
            causes.any { it is BackendNotConfiguredException } ->
                error.message ?: FastApiAssistantService.BACKEND_UNCONFIGURED_MESSAGE
            causes.any { it is BackendAuthenticationException } ->
                error.message ?: "Cloud AI authentication failed. Please check your account or backend access settings."
            causes.any { it is BackendTimeoutException } || hasTimeoutCause ->
                error.message?.takeIf { it.startsWith("MOB ") || it.startsWith("The Cloud AI") }
                    ?: "MOB took too long to respond. Please check your connection and try again."
            causes.any { it is BackendUnavailableException } || hasNetworkCause ->
                error.message?.takeIf { it.startsWith("MOB ") || it.startsWith("Cloud AI") }
                    ?: "MOB couldn’t reach the Cloud AI server right now. Check your internet connection or turn off Cloud AI in Settings → Account & Privacy to use offline commands."
            causes.any { it is AiProviderException } ->
                error.message ?: "The Cloud AI provider encountered an error. Please try again."
            raw.contains("timeout", ignoreCase = true) || raw.contains("timed out", ignoreCase = true) ->
                "MOB took too long to respond. Please check your connection and try again."
            raw.contains("Unable to resolve host", ignoreCase = true) ||
                raw.contains("Failed to connect", ignoreCase = true) ->
                "MOB couldn’t reach the Cloud AI server right now. Check your internet connection or turn off Cloud AI in Settings → Account & Privacy to use offline commands."
            else ->
                error.localizedMessage?.takeIf { it.isNotBlank() }
                    ?: "Could not get a response from MOB. Please try again."
        }
    }

    private fun safeLogE(message: String, error: Throwable? = null) {
        try {
            if (error != null) Log.e(TAG, message, error) else Log.e(TAG, message)
        } catch (_: Throwable) {
        }
    }

    private fun resetSessionForAccountChange() {
        speechService.cancel()
        voiceOutputService.stop()
        activeRequestToken += 1L
        activeRequestJob?.cancel()
        activeRequestJob = null
        streamingMessageFlow.value = null
        isSendingFlow.value = false
        overlayStateFlow.value = InteractionOverlayState.NONE
        errorMessageFlow.value = null
        lastFailedPromptFlow.value = null
        draftTextFlow.value = ""
        activeConversationIdFlow.value = null
        isEphemeralSessionFlow.value = false
        ephemeralMessagesFlow.value = emptyList()
        historySearchQueryFlow.value = ""
        pendingDriveAuthIntentFlow.value = null
        micDeniedBannerFlow.value = false
        if (destinationFlow.value == MobDestination.CONVERSATION) {
            destinationFlow.value = MobDestination.HOME
        }
    }

    private fun isAuthenticatedSession(): Boolean {
        val auth = authSessionProvider.authState.value
        return auth.isSignedIn && normalizeUid(auth.uid) != null
    }

    private fun normalizeUid(uid: String?): String? =
        uid?.trim()?.takeIf { it.isNotEmpty() }

    override fun onCleared() {
        super.onCleared()
        speechService.release()
        voiceOutputService.release()
        voiceSampleSource.release()
        authSessionProvider.release()
    }

    private data class NavSnapshot(
        val destination: MobDestination,
        val overlay: InteractionOverlayState,
        val draft: String,
        val activeId: String?,
        val isEphemeral: Boolean
    )

    private data class HistorySnapshot(
        val messages: List<ChatMessage>,
        val streamingMessage: ChatMessage?,
        val query: String,
        val groupedHistory: List<GroupedHistorySection>,
        val totalCount: Int
    )

    private data class ServicesSnapshot(
        val preferences: UserPreferences,
        val speechState: SpeechState,
        val voiceOutputState: VoiceOutputState,
        val isSending: Boolean,
        val personalVoiceState: PersonalVoiceUiState
    )

    private data class AlertsSnapshot(
        val errorMessage: String?,
        val lastFailedPrompt: String?,
        val micDenied: Boolean,
        val showSettings: Boolean,
        val authState: MobAuthState,
        val voiceCloningState: VoiceCloningUiState
    )

    private data class BackupPrimarySnapshot(
        val operationState: BackupOperationState = BackupOperationState.Idle,
        val storageQuota: DriveStorageQuota? = null,
        val estimatedBackupBytes: Long = 0L,
        val backups: List<DriveBackupEntry> = emptyList()
    )

    private data class BackupSecondarySnapshot(
        val pendingRestorePreview: RestorePreview?,
        val entryNeedingPassphrase: DriveBackupEntry?,
        val pendingAuthIntentSender: IntentSender?,
        val localEncryptionStatus: LocalEncryptionStatus
    )

    companion object {
        private const val TAG = "MobViewModel"
        const val DEFAULT_SEARCH_DEBOUNCE_MS = 250L

        fun groupConversationsByDate(
            items: List<ConversationSummary>,
            nowMillis: Long
        ): List<GroupedHistorySection> {
            if (items.isEmpty()) return emptyList()
            val startOfToday = startOfDayMillis(nowMillis, daysAgo = 0)
            val startOfYesterday = startOfDayMillis(nowMillis, daysAgo = 1)
            val startOfWeek = startOfDayMillis(nowMillis, daysAgo = 6)

            val grouped = items.groupBy { item ->
                when {
                    item.updatedAt >= startOfToday -> HistoryDateGroup.TODAY
                    item.updatedAt >= startOfYesterday -> HistoryDateGroup.YESTERDAY
                    item.updatedAt >= startOfWeek -> HistoryDateGroup.EARLIER_THIS_WEEK
                    else -> HistoryDateGroup.OLDER
                }
            }

            return HistoryDateGroup.entries.mapNotNull { group ->
                val entries = grouped[group].orEmpty()
                if (entries.isEmpty()) null else GroupedHistorySection(group, entries)
            }
        }

        private fun startOfDayMillis(nowMillis: Long, daysAgo: Int): Long {
            val cal = Calendar.getInstance().apply {
                timeInMillis = nowMillis
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (daysAgo > 0) add(Calendar.DAY_OF_YEAR, -daysAgo)
            }
            return cal.timeInMillis
        }
    }
}

class MobViewModelFactory(
    private val conversationRepository: ConversationRepository,
    private val preferencesRepository: PreferencesStore,
    private val speechService: SpeechService,
    private val voiceOutputService: VoiceOutputService,
    private val assistantService: AssistantService,
    private val backupCoordinator: DriveBackupCoordinator? = null,
    private val authSessionProvider: AuthSessionProvider = NoOpAuthSessionProvider,
    private val voiceCatalogGateway: VoiceCatalogGateway? = null,
    private val voiceSampleSource: VoiceSampleSource = NoOpVoiceSampleSource,
    private val audioInputDeviceSource: AudioInputDeviceSource = DefaultPhoneOnlyInputSource
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(MobViewModel::class.java)) {
            return MobViewModel(
                conversationRepository = conversationRepository,
                preferencesRepository = preferencesRepository,
                speechService = speechService,
                voiceOutputService = voiceOutputService,
                assistantService = assistantService,
                backupCoordinator = backupCoordinator,
                authSessionProvider = authSessionProvider,
                voiceCatalogGateway = voiceCatalogGateway,
                voiceSampleSource = voiceSampleSource,
                audioInputDeviceSource = audioInputDeviceSource
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
