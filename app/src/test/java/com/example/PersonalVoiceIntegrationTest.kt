package com.example

import android.content.Context
import com.example.auth.AuthSessionProvider
import com.example.auth.AuthenticatedUser
import com.example.auth.MobAuthState
import com.example.data.local.ConversationDao
import com.example.data.local.ConversationEntity
import com.example.data.local.ConversationWithPreviewRow
import com.example.data.local.MessageEntity
import com.example.data.repository.ConversationRepository
import com.example.data.repository.PreferencesStore
import com.example.data.security.LocalCryptoManager
import com.example.model.ChatMessage
import com.example.model.InteractionMode
import com.example.model.MobLanguage
import com.example.model.SpeechRateOption
import com.example.model.SttProviderMode
import com.example.model.TextScaleOption
import com.example.model.TtsProviderMode
import com.example.model.UserPreferences
import com.example.model.VoiceProfile
import com.example.services.AssistantResponse
import com.example.services.AssistantService
import com.example.services.GatewayResult
import com.example.services.SpeechService
import com.example.services.SpeechState
import com.example.services.VoiceCatalogGateway
import com.example.services.VoiceOutputService
import com.example.services.VoiceOutputState
import com.example.viewmodel.MobViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class PersonalVoiceIntegrationTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `voice preferences stay isolated per authenticated user and restore on re-login without affecting Drive`() = runTest(testDispatcher) {
        val prefs = UserIsolatedPreferencesStore()
        prefs.setCloudVoiceConsent(true)
        prefs.setVoiceGatewayUrl("https://gw.example.com")
        prefs.setGoogleDriveConnection(connected = true, accountEmail = "drive.only@example.com")

        val tts = RecordingVoiceOutputService()
        val auth = MultiUserFakeAuthProvider()
        val gateway = FakeVoiceCatalogGateway(
            nextResult = GatewayResult.Success(
                listOf(
                    VoiceProfile("voice_a", "Asha Calm", "personal"),
                    VoiceProfile("voice_b", "Vikram Clear", "premade")
                )
            )
        )

        val viewModel = MobViewModel(
            conversationRepository = ConversationRepository(
                dao = NoOpDao(),
                cryptoManager = LocalCryptoManager.createInMemoryForTesting(),
                cpuDispatcher = testDispatcher,
                ioDispatcher = testDispatcher
            ),
            preferencesRepository = prefs,
            speechService = IdleSpeechService(),
            voiceOutputService = tts,
            assistantService = EchoAssistantService(),
            authSessionProvider = auth,
            voiceCatalogGateway = gateway
        )
        val collectJob = launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        // Signed out initially: default voice, no selectedVoiceId
        assertFalse(viewModel.uiState.value.authState.isSignedIn)
        assertEquals("", viewModel.uiState.value.preferences.selectedVoiceId)
        viewModel.speakMessage("Welcome", messageId = "m0")
        assertEquals("", tts.lastVoiceId)
        assertEquals("", tts.lastUserId)

        // Sign in User A and select voice_a
        auth.setSignedIn("uid-A", "a@example.com")
        advanceUntilIdle()
        viewModel.loadVoiceCatalog()
        advanceUntilIdle()
        assertEquals(2, viewModel.uiState.value.personalVoiceState.voices.size)
        viewModel.selectPersonalVoice(VoiceProfile("voice_a", "Asha Calm"))
        advanceUntilIdle()

        assertEquals("voice_a", viewModel.uiState.value.preferences.selectedVoiceId)
        assertEquals("Asha Calm", viewModel.uiState.value.preferences.selectedVoiceName)
        assertEquals(TtsProviderMode.ELEVENLABS, viewModel.uiState.value.preferences.ttsProvider)

        viewModel.speakMessage("User A line", messageId = "m1")
        assertEquals("voice_a", tts.lastVoiceId)
        assertEquals("uid-A", tts.lastUserId)
        assertEquals(TtsProviderMode.ELEVENLABS, tts.lastProvider)

        // Sign out resets visible selection to default & notifies VoiceOutputService to purge user cache
        viewModel.signOut()
        advanceUntilIdle()
        assertEquals("", viewModel.uiState.value.preferences.selectedVoiceId)
        assertTrue(tts.activeUserChanges.contains(""))
        assertTrue("Drive auth must remain independent", viewModel.uiState.value.preferences.googleDriveConnected)

        // Sign in User B: isolated default until User B selects voice_b
        auth.setSignedIn("uid-B", "b@example.com")
        advanceUntilIdle()
        assertEquals("", viewModel.uiState.value.preferences.selectedVoiceId)
        viewModel.selectPersonalVoice(VoiceProfile("voice_b", "Vikram Clear"))
        advanceUntilIdle()
        assertEquals("voice_b", viewModel.uiState.value.preferences.selectedVoiceId)

        // Sign back in as User A: voice_a must be restored cleanly
        auth.setSignedIn("uid-A", "a@example.com")
        advanceUntilIdle()
        assertEquals("voice_a", viewModel.uiState.value.preferences.selectedVoiceId)
        assertEquals("Asha Calm", viewModel.uiState.value.preferences.selectedVoiceName)
        assertTrue(viewModel.uiState.value.preferences.googleDriveConnected)

        // Reset back to MOB default voice switches to native TTS and clears voiceId
        viewModel.resetToDefaultVoice()
        advanceUntilIdle()
        assertEquals("", viewModel.uiState.value.preferences.selectedVoiceId)
        assertEquals(TtsProviderMode.ANDROID_NATIVE, viewModel.uiState.value.preferences.ttsProvider)
        viewModel.speakMessage("Back to default", messageId = "m2")
        assertEquals("", tts.lastVoiceId)
        assertEquals(TtsProviderMode.ANDROID_NATIVE, tts.lastProvider)

        collectJob.cancel()
    }

    @Test
    fun `catalog loading handles endpoint missing, expired session refresh, and preview stop on settings close`() = runTest(testDispatcher) {
        val prefs = UserIsolatedPreferencesStore()
        prefs.setCloudVoiceConsent(true)
        prefs.setVoiceGatewayUrl("https://gw.example.com")

        val tts = RecordingVoiceOutputService()
        val auth = MultiUserFakeAuthProvider()
        val gateway = FakeVoiceCatalogGateway(
            nextResult = GatewayResult.Unavailable(
                "Your Voice Gateway does not expose GET /v1/voice/voices (HTTP 404).",
                endpointMissing = true
            )
        )

        val viewModel = MobViewModel(
            conversationRepository = ConversationRepository(
                dao = NoOpDao(),
                cryptoManager = LocalCryptoManager.createInMemoryForTesting(),
                cpuDispatcher = testDispatcher,
                ioDispatcher = testDispatcher
            ),
            preferencesRepository = prefs,
            speechService = IdleSpeechService(),
            voiceOutputService = tts,
            assistantService = EchoAssistantService(),
            authSessionProvider = auth,
            voiceCatalogGateway = gateway
        )
        val collectJob = launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        auth.setSignedIn("uid-A", "a@example.com")
        advanceUntilIdle()

        // Opening settings triggers auto-load once; 404 returns empty list with endpointMissing flag (no fake voices)
        viewModel.openSettingsOverlay()
        advanceUntilIdle()
        val missingState = viewModel.uiState.value.personalVoiceState
        assertTrue(missingState.isEndpointMissing)
        assertTrue(missingState.voices.isEmpty())
        assertTrue(missingState.hasLoadedOnce)

        // Expired session 401 from gateway triggers auth refreshSessionIfNeeded()
        val refreshesBefore401 = auth.refreshCalls
        gateway.nextResult = GatewayResult.Unavailable("Session expired", isAuthError = true)
        viewModel.loadVoiceCatalog()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.personalVoiceState.isAuthError)
        assertEquals(refreshesBefore401 + 1, auth.refreshCalls)

        // Successful reload + voice preview + stopping preview when settings closes
        val voice = VoiceProfile("v_preview", "Preview Aria", "personal", "Clear calm", "https://gw.example.com/p.mp3")
        gateway.nextResult = GatewayResult.Success(listOf(voice))
        viewModel.loadVoiceCatalog()
        advanceUntilIdle()
        assertEquals(listOf(voice), viewModel.uiState.value.personalVoiceState.voices)

        viewModel.previewVoice(voice)
        advanceUntilIdle()
        assertEquals("v_preview", tts.lastPreviewVoice?.voiceId)
        assertEquals("uid-A", tts.lastUserId)

        viewModel.closeSettingsOverlay()
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.voiceOutputState.previewingVoiceId)
        assertTrue(tts.stopCalls > 0)

        collectJob.cancel()
    }

    @Test
    fun `voiceId is omitted for Fish Audio and restored into submitDraftMessage TTS replies`() = runTest(testDispatcher) {
        val prefs = UserIsolatedPreferencesStore()
        prefs.setCloudVoiceConsent(true)
        prefs.setVoiceGatewayUrl("https://gw.example.com")

        val tts = RecordingVoiceOutputService()
        val auth = MultiUserFakeAuthProvider()
        auth.setSignedIn("uid-reply", "reply@example.com")

        val viewModel = MobViewModel(
            conversationRepository = ConversationRepository(
                dao = NoOpDao(),
                cryptoManager = LocalCryptoManager.createInMemoryForTesting(),
                cpuDispatcher = testDispatcher,
                ioDispatcher = testDispatcher
            ),
            preferencesRepository = prefs,
            speechService = IdleSpeechService(),
            voiceOutputService = tts,
            assistantService = EchoAssistantService(),
            authSessionProvider = auth
        )
        val collectJob = launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        viewModel.selectPersonalVoice(VoiceProfile("voice_reply_1", "Mira"))
        advanceUntilIdle()

        viewModel.onDraftChanged("Set a reminder")
        viewModel.submitDraftMessage()
        advanceUntilIdle()

        assertNull(
            "Unexpected error=${viewModel.uiState.value.errorMessage}",
            viewModel.uiState.value.errorMessage
        )
        assertEquals(TtsProviderMode.ELEVENLABS, tts.lastProvider)
        assertEquals("voice_reply_1", tts.lastVoiceId)
        assertEquals("uid-reply", tts.lastUserId)

        // Switching engine to Fish Audio must NOT send an ElevenLabs voiceId
        viewModel.setTtsProvider(TtsProviderMode.FISH_AUDIO)
        advanceUntilIdle()
        viewModel.speakMessage("Fish line", messageId = "m_fish")
        assertEquals(TtsProviderMode.FISH_AUDIO, tts.lastProvider)
        assertEquals("", tts.lastVoiceId)

        collectJob.cancel()
    }

    private class FakeVoiceCatalogGateway(
        var nextResult: GatewayResult<List<VoiceProfile>>
    ) : VoiceCatalogGateway {
        override fun isValidGatewayUrl(rawUrl: String): Boolean = rawUrl.startsWith("https://")
        override suspend fun fetchElevenLabsVoices(gatewayUrl: String): GatewayResult<List<VoiceProfile>> = nextResult
        override suspend fun cloneElevenLabsVoice(
            gatewayUrl: String,
            voiceName: String,
            description: String,
            sampleFile: File,
            mimeType: String,
            speakerConsentConfirmed: Boolean
        ): GatewayResult<VoiceProfile> = GatewayResult.Unavailable("Not configured", endpointMissing = true)
        override suspend fun deleteCustomVoice(gatewayUrl: String, voiceId: String): GatewayResult<Unit> =
            GatewayResult.Unavailable("Not configured", endpointMissing = true)
    }

    private class MultiUserFakeAuthProvider : AuthSessionProvider {
        private val _authState = MutableStateFlow(MobAuthState(isConfigured = true))
        override val authState: StateFlow<MobAuthState> = _authState.asStateFlow()
        var refreshCalls = 0

        fun setSignedIn(uid: String, email: String) {
            _authState.value = MobAuthState(
                user = AuthenticatedUser(uid = uid, email = email, displayName = uid),
                isConfigured = true
            )
        }

        override suspend fun attemptSilentSignIn() = Unit
        override suspend fun signInWithGoogle(activityContext: Context?) = Unit
        override suspend fun refreshSessionIfNeeded() {
            refreshCalls++
        }
        override suspend fun getIdToken(forceRefresh: Boolean): String? =
            if (_authState.value.isSignedIn) "id-tok" else null
        override suspend fun signOut() {
            _authState.value = MobAuthState(user = null, isConfigured = true)
        }
        override fun clearError() = Unit
        override fun release() = Unit
    }

    private class UserIsolatedPreferencesStore : PreferencesStore {
        private val baseFlow = MutableStateFlow(UserPreferences(ttsProvider = TtsProviderMode.ANDROID_NATIVE))
        private val activeUidFlow = MutableStateFlow<String?>(null)
        private val perUserMap = mutableMapOf<String, Triple<String, String, TtsProviderMode?>>()
        private val mapRevisionFlow = MutableStateFlow(0)

        override val preferencesFlow: Flow<UserPreferences> = combine(
            baseFlow,
            activeUidFlow,
            mapRevisionFlow
        ) { base, uid, _ ->
            if (uid.isNullOrBlank()) {
                base.copy(selectedVoiceId = "", selectedVoiceName = "")
            } else {
                val entry = perUserMap[uid]
                base.copy(
                    selectedVoiceId = entry?.first.orEmpty(),
                    selectedVoiceName = entry?.second.orEmpty(),
                    ttsProvider = entry?.third ?: base.ttsProvider
                )
            }
        }

        override val customVoicesFlow: Flow<List<VoiceProfile>> = flowOf(emptyList())

        override suspend fun setActiveVoiceUser(uid: String?) {
            activeUidFlow.value = uid?.trim()?.takeIf { it.isNotEmpty() }
        }

        override suspend fun setSelectedVoice(voiceId: String, voiceName: String) {
            val uid = activeUidFlow.value ?: return
            perUserMap[uid] = Triple(voiceId, voiceName, TtsProviderMode.ELEVENLABS)
            mapRevisionFlow.update { it + 1 }
        }

        override suspend fun clearSelectedVoice() {
            val uid = activeUidFlow.value ?: return
            perUserMap[uid] = Triple("", "", TtsProviderMode.ANDROID_NATIVE)
            mapRevisionFlow.update { it + 1 }
        }

        override suspend fun saveCustomVoiceProfile(voice: VoiceProfile) = Unit
        override suspend fun removeCustomVoiceProfile(voiceId: String) = Unit

        override suspend fun setUserName(name: String) = baseFlow.update { it.copy(userName = name) }
        override suspend fun setPreferredMode(mode: InteractionMode) = baseFlow.update { it.copy(preferredMode = mode) }
        override suspend fun setTtsEnabled(enabled: Boolean) = baseFlow.update { it.copy(ttsEnabled = enabled) }
        override suspend fun setSttProvider(provider: SttProviderMode) = baseFlow.update { it.copy(sttProvider = provider) }
        override suspend fun setTtsProvider(provider: TtsProviderMode) {
            val uid = activeUidFlow.value
            if (uid.isNullOrBlank()) {
                baseFlow.update { it.copy(ttsProvider = provider) }
            } else {
                val existing = perUserMap[uid] ?: Triple("", "", null)
                perUserMap[uid] = Triple(existing.first, existing.second, provider)
                mapRevisionFlow.update { it + 1 }
            }
        }
        override suspend fun setSpeechRate(rate: SpeechRateOption) = baseFlow.update { it.copy(speechRate = rate) }
        override suspend fun setVoiceGatewayUrl(url: String) = baseFlow.update { it.copy(voiceGatewayUrl = url) }
        override suspend fun setLanguage(language: MobLanguage) = baseFlow.update { it.copy(language = language) }
        override suspend fun setNotificationsEnabled(enabled: Boolean) = baseFlow.update { it.copy(notificationsEnabled = enabled) }
        override suspend fun setTextScale(scale: TextScaleOption) = baseFlow.update { it.copy(textScale = scale) }
        override suspend fun setHighContrastBorders(enabled: Boolean) = baseFlow.update { it.copy(highContrastBorders = enabled) }
        override suspend fun setHapticsEnabled(enabled: Boolean) = baseFlow.update { it.copy(hapticsEnabled = enabled) }
        override suspend fun setSaveHistoryLocally(enabled: Boolean) = baseFlow.update { it.copy(saveHistoryLocally = enabled) }
        override suspend fun setCloudAiConsent(enabled: Boolean) = baseFlow.update { it.copy(cloudAiConsent = enabled) }
        override suspend fun setCloudVoiceConsent(enabled: Boolean) = baseFlow.update { it.copy(cloudVoiceConsent = enabled) }
        override suspend fun setGoogleDriveConnection(connected: Boolean, accountEmail: String) =
            baseFlow.update { it.copy(googleDriveConnected = connected, googleDriveAccountEmail = accountEmail) }
        override suspend fun setAutoBackupEnabled(enabled: Boolean) = baseFlow.update { it.copy(autoBackupEnabled = enabled) }
        override suspend fun updateBackupStatus(timestampMs: Long, sizeBytes: Long, statusMessage: String) = Unit
        override suspend fun setHasRecoveryCredential(configured: Boolean) = Unit
        override suspend fun saveWrappedRecoveryBundle(wrappedBundleJson: String) = Unit
        override suspend fun readWrappedRecoveryBundle(): String? = null
        override suspend fun clearWrappedRecoveryBundle() = Unit
        override suspend fun applyRestoredPreferences(restored: UserPreferences) = Unit
    }

    private class RecordingVoiceOutputService : VoiceOutputService {
        private val _outputState = MutableStateFlow(VoiceOutputState())
        override val outputState: StateFlow<VoiceOutputState> = _outputState.asStateFlow()

        var lastProvider: TtsProviderMode? = null
        var lastVoiceId: String = ""
        var lastUserId: String = ""
        var lastPreviewVoice: VoiceProfile? = null
        var stopCalls = 0
        val activeUserChanges = mutableListOf<String>()

        override fun speak(
            text: String,
            providerMode: TtsProviderMode,
            gatewayUrl: String,
            languageTag: String,
            speechRate: Float,
            messageId: String?,
            voiceId: String,
            userId: String
        ) {
            lastProvider = providerMode
            lastVoiceId = voiceId
            lastUserId = userId
            _outputState.update {
                it.copy(
                    isSpeaking = true,
                    speakingMessageId = messageId,
                    lastSpokenMessageId = messageId ?: it.lastSpokenMessageId,
                    canRepeat = true
                )
            }
        }

        override fun repeat(
            providerMode: TtsProviderMode,
            gatewayUrl: String,
            languageTag: String,
            speechRate: Float,
            messageId: String?,
            voiceId: String,
            userId: String
        ) {
            lastProvider = providerMode
            lastVoiceId = voiceId
            lastUserId = userId
        }

        override fun previewVoice(
            voice: VoiceProfile,
            gatewayUrl: String,
            languageTag: String,
            speechRate: Float,
            userId: String
        ) {
            lastPreviewVoice = voice
            lastUserId = userId
            _outputState.update { it.copy(previewingVoiceId = voice.voiceId) }
        }

        override fun onActiveUserChanged(userId: String) {
            activeUserChanges += userId
            _outputState.update {
                it.copy(isSpeaking = false, speakingMessageId = null, previewingVoiceId = null, canRepeat = false)
            }
        }

        override fun stop() {
            stopCalls++
            _outputState.update { it.copy(isSpeaking = false, speakingMessageId = null, previewingVoiceId = null) }
        }

        override fun clearNotice() {
            _outputState.update { it.copy(statusNotice = null, errorMessage = null, previewErrorMessage = null) }
        }

        override fun release() = Unit
    }

    private class IdleSpeechService : SpeechService {
        private val _state = MutableStateFlow(SpeechState())
        override val state: StateFlow<SpeechState> = _state.asStateFlow()
        override fun isRecognitionAvailable(): Boolean = true
        override fun startListening(
            providerMode: SttProviderMode,
            gatewayUrl: String,
            languageTag: String,
            onFinalResult: (String) -> Unit
        ) = Unit
        override fun stopListening() = Unit
        override fun cancel() = Unit
        override fun clearError() = Unit
        override fun release() = Unit
    }

    private class EchoAssistantService : AssistantService {
        override suspend fun sendMessage(
            userMessage: String,
            history: List<ChatMessage>,
            preferredMode: InteractionMode,
            language: MobLanguage
        ): AssistantResponse = AssistantResponse("Echo: $userMessage", InteractionMode.CONVERSATION, null)
    }

    private class NoOpDao : ConversationDao {
        private val conversations = linkedMapOf<String, ConversationEntity>()

        override suspend fun getBackupEstimateRow(ownerUid: String): com.example.data.local.BackupEstimateRow =
            com.example.data.local.BackupEstimateRow()
        override fun observeConversationCount(ownerUid: String): Flow<Int> = flowOf(
            if (ownerUid.isBlank()) 0 else conversations.values.count { it.ownerUid == ownerUid }
        )
        override fun observeConversationsWithPreview(ownerUid: String): Flow<List<ConversationWithPreviewRow>> = flowOf(emptyList())
        override fun searchConversationsWithPreview(ownerUid: String, query: String): Flow<List<ConversationWithPreviewRow>> = flowOf(emptyList())
        override fun observeMessages(ownerUid: String, conversationId: String): Flow<List<MessageEntity>> = flowOf(emptyList())
        override fun observeAllMessages(ownerUid: String): Flow<List<MessageEntity>> = flowOf(emptyList())
        override suspend fun getAllConversationsOnce(ownerUid: String): List<ConversationEntity> =
            conversations.values.filter { ownerUid.isNotBlank() && it.ownerUid == ownerUid }
        override suspend fun getConversationForOwnerOnce(ownerUid: String, conversationId: String): ConversationEntity? =
            conversations[conversationId]?.takeIf { ownerUid.isNotBlank() && it.ownerUid == ownerUid }
        override suspend fun getConversationOwner(conversationId: String): String? =
            conversations[conversationId]?.ownerUid
        override suspend fun getMessageOwner(messageId: String): String? = null
        override suspend fun getAllMessagesOnce(ownerUid: String): List<MessageEntity> = emptyList()
        override suspend fun getMessagesOnce(ownerUid: String, conversationId: String): List<MessageEntity> = emptyList()
        override suspend fun getRecentMessagesDescOnce(ownerUid: String, conversationId: String, limit: Int): List<MessageEntity> = emptyList()
        override suspend fun getAllConversationsForEncryptionMigrationOnce(): List<ConversationEntity> = emptyList()
        override suspend fun getAllMessagesForEncryptionMigrationOnce(): List<MessageEntity> = emptyList()
        override suspend fun upsertConversation(conversation: ConversationEntity) {
            conversations[conversation.id] = conversation
        }
        override suspend fun upsertConversations(conversations: List<ConversationEntity>) {
            conversations.forEach { this.conversations[it.id] = it }
        }
        override suspend fun insertMessage(message: MessageEntity) = Unit
        override suspend fun insertMessages(messages: List<MessageEntity>) = Unit
        override suspend fun updateConversationMeta(ownerUid: String, id: String, title: String, updatedAt: Long) = Unit
        override suspend fun touchConversation(ownerUid: String, id: String, updatedAt: Long) = Unit
        override suspend fun deleteMessagesForConversation(ownerUid: String, id: String) = Unit
        override suspend fun deleteConversationRowById(ownerUid: String, id: String) = Unit
        override suspend fun deleteConversationById(ownerUid: String, id: String) {
            if (ownerUid.isNotBlank() && conversations[id]?.ownerUid == ownerUid) {
                conversations.remove(id)
            }
        }
        override suspend fun deleteAllMessagesForOwner(ownerUid: String) = Unit
        override suspend fun deleteAllConversationsForOwner(ownerUid: String) {
            if (ownerUid.isNotBlank()) {
                conversations.entries.removeAll { it.value.ownerUid == ownerUid }
            }
        }
        override suspend fun clearAllHistory(ownerUid: String) = deleteAllConversationsForOwner(ownerUid)
        override suspend fun replaceAllConversationsAndMessagesForOwner(
            ownerUid: String,
            conversations: List<ConversationEntity>,
            messages: List<MessageEntity>
        ) = Unit
        override suspend fun upsertConversationsAndMessages(
            conversations: List<ConversationEntity>,
            messages: List<MessageEntity>
        ) = Unit
    }
}
