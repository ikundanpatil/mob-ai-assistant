package com.example

import android.content.Context
import android.net.Uri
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
import com.example.services.StagedVoiceSample
import com.example.services.VoiceCatalogGateway
import com.example.services.VoiceOutputService
import com.example.services.VoiceOutputState
import com.example.services.VoiceSampleRecordingState
import com.example.services.VoiceSampleSource
import com.example.services.VoiceSampleValidator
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceCloningIntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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
    fun `voice sample validator rejects disallowed types and out-of-range file sizes`() {
        assertNull(VoiceSampleValidator.resolveAudioMimeAndExt("text/plain", "notes.txt"))
        assertNull(VoiceSampleValidator.resolveAudioMimeAndExt("image/png", "photo.png"))
        assertEquals("audio/mpeg" to "mp3", VoiceSampleValidator.resolveAudioMimeAndExt("audio/mpeg", "voice.mp3"))
        assertEquals("audio/mp4" to "m4a", VoiceSampleValidator.resolveAudioMimeAndExt(null, "clip.M4A"))
        assertNotNull(VoiceSampleValidator.validateSize(500L))
        assertNotNull(VoiceSampleValidator.validateSize(VoiceSampleValidator.MAX_CLONE_SAMPLE_BYTES + 1L))
        assertNull(VoiceSampleValidator.validateSize(4096L))
        assertEquals("my_sample.wav", VoiceSampleValidator.sanitizeFileName("../bad/path/my sample.wav", "wav"))
    }

    @Test
    fun `cloning enforces consent, deletes temp sample after upload and cancel, isolates by UID, and stops conflicting audio`() = runTest(testDispatcher) {
        val prefs = CustomVoiceIsolatedPreferencesStore()
        prefs.setCloudVoiceConsent(true)
        prefs.setVoiceGatewayUrl("https://gw.example.com")
        prefs.setGoogleDriveConnection(true, "drive@example.com")

        val speech = RecordingSpeechService()
        val tts = RecordingVoiceOutputService()
        val auth = MultiUserFakeAuthProvider()
        val sampleSource = FakeVoiceSampleSource(tempFolder.newFolder("samples_lifecycle"))
        val gateway = FakeVoiceCloneGateway()

        val viewModel = MobViewModel(
            conversationRepository = ConversationRepository(NoOpDao(), LocalCryptoManager.createInMemoryForTesting()),
            preferencesRepository = prefs,
            speechService = speech,
            voiceOutputService = tts,
            assistantService = EchoAssistantService(),
            authSessionProvider = auth,
            voiceCatalogGateway = gateway,
            voiceSampleSource = sampleSource
        )
        val collectJob = launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        // Signed out cannot open cloning sheet
        viewModel.openVoiceCloningDialog()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.voiceCloningState.isSheetOpen)

        // Sign in User A and start voice cloning
        auth.setSignedIn("uid-A", "a@example.com")
        advanceUntilIdle()
        viewModel.openVoiceCloningDialog()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.voiceCloningState.isSheetOpen)

        // Recording stops active SpeechService and VoiceOutputService before capturing mic
        viewModel.startVoiceSampleRecording()
        advanceUntilIdle()
        assertTrue(speech.cancelCalls > 0)
        assertTrue(tts.stopCalls > 0)
        assertTrue(viewModel.uiState.value.voiceCloningState.isRecording)

        viewModel.stopVoiceSampleRecording()
        advanceUntilIdle()
        val recordedFile = viewModel.uiState.value.voiceCloningState.stagedSample?.file
        assertNotNull(recordedFile)
        assertTrue(recordedFile!!.exists())

        // Attempting submit without explicit speaker consent must fail cleanly and NOT call gateway
        viewModel.onVoiceCloneNameChanged("Kundan Clone")
        viewModel.submitVoiceClone()
        advanceUntilIdle()
        assertEquals(0, gateway.cloneCalls)
        assertTrue(viewModel.uiState.value.voiceCloningState.errorMessage?.contains("consent", ignoreCase = true) == true)

        // Confirm speaker consent and submit -> uploads via gateway, saves under uid-A, deletes temp file
        viewModel.onSpeakerConsentConfirmedChanged(true)
        gateway.nextCloneResult = GatewayResult.Success(
            VoiceProfile(
                voiceId = "clone_a1",
                name = "Kundan Clone",
                category = "cloned",
                description = "Warm",
                previewUrl = "https://gw.example.com/v1/voice/previews/clone_a1.mp3",
                isCustom = true,
                ownerUid = "uid-A"
            )
        )
        viewModel.submitVoiceClone()
        advanceUntilIdle()

        assertEquals(1, gateway.cloneCalls)
        assertFalse("Dialog closes after successful clone", viewModel.uiState.value.voiceCloningState.isSheetOpen)
        assertFalse("Temp recording must be deleted immediately after upload", recordedFile.exists())
        val userAVoices = viewModel.uiState.value.personalVoiceState.voices
        assertEquals(1, userAVoices.size)
        assertEquals("clone_a1", userAVoices[0].voiceId)
        assertTrue(userAVoices[0].isCustom)

        // Select and preview custom voice
        viewModel.previewVoice(userAVoices[0])
        viewModel.selectPersonalVoice(userAVoices[0])
        advanceUntilIdle()
        assertEquals("clone_a1", viewModel.uiState.value.preferences.selectedVoiceId)
        assertEquals("clone_a1", tts.lastPreviewVoice?.voiceId)

        // Cancellation deletes any newly staged temp sample immediately
        viewModel.openVoiceCloningDialog()
        viewModel.startVoiceSampleRecording()
        advanceUntilIdle()
        viewModel.stopVoiceSampleRecording()
        advanceUntilIdle()
        val cancelFile = viewModel.uiState.value.voiceCloningState.stagedSample?.file
        assertNotNull(cancelFile)
        assertTrue(cancelFile!!.exists())
        viewModel.closeVoiceCloningDialog()
        advanceUntilIdle()
        assertFalse("Cancelled temp sample must be deleted", cancelFile.exists())

        // Switch to User B: User A's custom voice must NOT be visible or selected, and foreign gateway ownerUid is filtered
        auth.setSignedIn("uid-B", "b@example.com")
        advanceUntilIdle()
        assertEquals("", viewModel.uiState.value.preferences.selectedVoiceId)
        assertTrue(viewModel.uiState.value.personalVoiceState.voices.isEmpty())

        gateway.nextCatalogResult = GatewayResult.Success(
            listOf(
                VoiceProfile("public_1", "Rachel", "premade"),
                VoiceProfile("clone_a1", "Kundan Clone", "cloned", isCustom = true, ownerUid = "uid-A"),
                VoiceProfile("clone_b1", "User B Voice", "cloned", isCustom = true, ownerUid = "uid-B")
            )
        )
        viewModel.loadVoiceCatalog()
        advanceUntilIdle()
        val userBIds = viewModel.uiState.value.personalVoiceState.voices.map { it.voiceId }
        assertEquals(listOf("public_1", "clone_b1"), userBIds)

        // Drive connection remains completely untouched
        assertTrue(viewModel.uiState.value.preferences.googleDriveConnected)

        collectJob.cancel()
    }

    @Test
    fun `deleting custom voice removes ElevenLabs profile, clears cached TTS audio, and resets active voice to native fallback`() = runTest(testDispatcher) {
        val prefs = CustomVoiceIsolatedPreferencesStore()
        prefs.setCloudVoiceConsent(true)
        prefs.setVoiceGatewayUrl("https://gw.example.com")

        val tts = RecordingVoiceOutputService()
        val auth = MultiUserFakeAuthProvider()
        val sampleSource = FakeVoiceSampleSource(tempFolder.newFolder("samples_delete"))
        val gateway = FakeVoiceCloneGateway()

        val viewModel = MobViewModel(
            conversationRepository = ConversationRepository(NoOpDao(), LocalCryptoManager.createInMemoryForTesting()),
            preferencesRepository = prefs,
            speechService = RecordingSpeechService(),
            voiceOutputService = tts,
            assistantService = EchoAssistantService(),
            authSessionProvider = auth,
            voiceCatalogGateway = gateway,
            voiceSampleSource = sampleSource
        )
        val collectJob = launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        auth.setSignedIn("uid-del", "del@example.com")
        advanceUntilIdle()

        val customVoice = VoiceProfile(
            voiceId = "clone_del_1",
            name = "Delete Me",
            category = "cloned",
            isCustom = true,
            ownerUid = "uid-del"
        )
        prefs.saveCustomVoiceProfile(customVoice)
        viewModel.selectPersonalVoice(customVoice)
        advanceUntilIdle()
        assertEquals("clone_del_1", viewModel.uiState.value.preferences.selectedVoiceId)

        // Auth error during remote delete triggers refresh and preserves local profile
        val refreshesBefore = auth.refreshCalls
        gateway.nextDeleteResult = GatewayResult.Unavailable("Token expired", isAuthError = true)
        viewModel.requestDeleteCustomVoice(customVoice)
        advanceUntilIdle()
        assertEquals("clone_del_1", viewModel.uiState.value.voiceCloningState.pendingDeleteVoice?.voiceId)
        viewModel.confirmDeleteCustomVoice()
        advanceUntilIdle()
        assertEquals(refreshesBefore + 1, auth.refreshCalls)
        assertEquals(1, viewModel.uiState.value.personalVoiceState.voices.size)

        // Successful remote deletion clears local custom profile, TTS cache, and resets to Android native TTS
        gateway.nextDeleteResult = GatewayResult.Success(Unit)
        viewModel.requestDeleteCustomVoice(customVoice)
        viewModel.confirmDeleteCustomVoice()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.personalVoiceState.voices.isEmpty())
        assertEquals("", viewModel.uiState.value.preferences.selectedVoiceId)
        assertEquals(TtsProviderMode.ANDROID_NATIVE, viewModel.uiState.value.preferences.ttsProvider)
        assertEquals(listOf("clone_del_1" to "uid-del"), tts.clearedVoiceCaches)

        collectJob.cancel()
    }

    private class FakeVoiceSampleSource(
        private val dir: File
    ) : VoiceSampleSource {
        private val _recordingState = MutableStateFlow(VoiceSampleRecordingState())
        override val recordingState: StateFlow<VoiceSampleRecordingState> = _recordingState.asStateFlow()
        private var count = 0

        override suspend fun startRecording(): Result<Unit> {
            _recordingState.value = VoiceSampleRecordingState(isRecording = true, elapsedMs = 1500L)
            return Result.success(Unit)
        }

        override suspend fun stopRecording(): Result<StagedVoiceSample> {
            _recordingState.value = VoiceSampleRecordingState()
            count++
            val file = File(dir, "rec_$count.m4a").apply { writeBytes(ByteArray(2048) { 0x11 }) }
            return Result.success(
                StagedVoiceSample(
                    file = file,
                    displayName = "rec_$count.m4a",
                    mimeType = "audio/mp4",
                    sizeBytes = file.length(),
                    durationMs = 4500L,
                    isRecorded = true
                )
            )
        }

        override suspend fun cancelRecording() {
            _recordingState.value = VoiceSampleRecordingState()
        }

        override suspend fun stagePickedAudio(uri: Uri): Result<StagedVoiceSample> {
            count++
            val file = File(dir, "picked_$count.mp3").apply { writeBytes(ByteArray(2048) { 0x22 }) }
            return Result.success(
                StagedVoiceSample(
                    file = file,
                    displayName = "picked_$count.mp3",
                    mimeType = "audio/mpeg",
                    sizeBytes = file.length(),
                    durationMs = 0L,
                    isRecorded = false
                )
            )
        }

        override fun deleteSampleFile(file: File?) {
            if (file != null && file.exists()) {
                file.delete()
            }
        }

        override fun clearAllTempSamples() {
            dir.listFiles()?.forEach { if (it.isFile) it.delete() }
        }

        override fun release() {
            clearAllTempSamples()
        }
    }

    private class FakeVoiceCloneGateway : VoiceCatalogGateway {
        var cloneCalls = 0
        var nextCatalogResult: GatewayResult<List<VoiceProfile>> = GatewayResult.Success(emptyList())
        var nextCloneResult: GatewayResult<VoiceProfile> = GatewayResult.Unavailable("Unconfigured")
        var nextDeleteResult: GatewayResult<Unit> = GatewayResult.Success(Unit)

        override fun isValidGatewayUrl(rawUrl: String): Boolean = rawUrl.startsWith("https://")
        override suspend fun fetchElevenLabsVoices(gatewayUrl: String): GatewayResult<List<VoiceProfile>> = nextCatalogResult
        override suspend fun cloneElevenLabsVoice(
            gatewayUrl: String,
            voiceName: String,
            description: String,
            sampleFile: File,
            mimeType: String,
            speakerConsentConfirmed: Boolean
        ): GatewayResult<VoiceProfile> {
            cloneCalls++
            return nextCloneResult
        }
        override suspend fun deleteCustomVoice(gatewayUrl: String, voiceId: String): GatewayResult<Unit> =
            nextDeleteResult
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
        override suspend fun refreshSessionIfNeeded() { refreshCalls++ }
        override suspend fun getIdToken(forceRefresh: Boolean): String? = if (_authState.value.isSignedIn) "tok" else null
        override suspend fun signOut() { _authState.value = MobAuthState(isConfigured = true) }
        override fun clearError() = Unit
        override fun release() = Unit
    }

    private class CustomVoiceIsolatedPreferencesStore : PreferencesStore {
        private val baseFlow = MutableStateFlow(UserPreferences(ttsProvider = TtsProviderMode.ANDROID_NATIVE))
        private val activeUidFlow = MutableStateFlow<String?>(null)
        private val perUserSelected = mutableMapOf<String, Triple<String, String, TtsProviderMode?>>()
        private val perUserCustom = mutableMapOf<String, List<VoiceProfile>>()
        private val revFlow = MutableStateFlow(0)

        override val preferencesFlow: Flow<UserPreferences> = combine(baseFlow, activeUidFlow, revFlow) { base, uid, _ ->
            if (uid.isNullOrBlank()) {
                base.copy(selectedVoiceId = "", selectedVoiceName = "")
            } else {
                val entry = perUserSelected[uid]
                base.copy(
                    selectedVoiceId = entry?.first.orEmpty(),
                    selectedVoiceName = entry?.second.orEmpty(),
                    ttsProvider = entry?.third ?: base.ttsProvider
                )
            }
        }

        override val customVoicesFlow: Flow<List<VoiceProfile>> = combine(activeUidFlow, revFlow) { uid, _ ->
            if (uid.isNullOrBlank()) emptyList() else perUserCustom[uid].orEmpty()
        }

        override suspend fun setActiveVoiceUser(uid: String?) {
            activeUidFlow.value = uid?.trim()?.takeIf { it.isNotEmpty() }
        }

        override suspend fun setSelectedVoice(voiceId: String, voiceName: String) {
            val uid = activeUidFlow.value ?: return
            perUserSelected[uid] = Triple(voiceId, voiceName, TtsProviderMode.ELEVENLABS)
            revFlow.update { it + 1 }
        }

        override suspend fun clearSelectedVoice() {
            val uid = activeUidFlow.value ?: return
            perUserSelected[uid] = Triple("", "", TtsProviderMode.ANDROID_NATIVE)
            revFlow.update { it + 1 }
        }

        override suspend fun saveCustomVoiceProfile(voice: VoiceProfile) {
            val uid = activeUidFlow.value ?: return
            val existing = perUserCustom[uid].orEmpty()
            perUserCustom[uid] = listOf(voice.copy(isCustom = true, ownerUid = uid)) + existing.filterNot { it.voiceId == voice.voiceId }
            revFlow.update { it + 1 }
        }

        override suspend fun removeCustomVoiceProfile(voiceId: String) {
            val uid = activeUidFlow.value ?: return
            perUserCustom[uid] = perUserCustom[uid].orEmpty().filterNot { it.voiceId == voiceId }
            val sel = perUserSelected[uid]
            if (sel?.first == voiceId) {
                perUserSelected[uid] = Triple("", "", TtsProviderMode.ANDROID_NATIVE)
            }
            revFlow.update { it + 1 }
        }

        override suspend fun setUserName(name: String) = baseFlow.update { it.copy(userName = name) }
        override suspend fun setPreferredMode(mode: InteractionMode) = baseFlow.update { it.copy(preferredMode = mode) }
        override suspend fun setTtsEnabled(enabled: Boolean) = baseFlow.update { it.copy(ttsEnabled = enabled) }
        override suspend fun setSttProvider(provider: SttProviderMode) = baseFlow.update { it.copy(sttProvider = provider) }
        override suspend fun setTtsProvider(provider: TtsProviderMode) {
            val uid = activeUidFlow.value
            if (uid.isNullOrBlank()) baseFlow.update { it.copy(ttsProvider = provider) }
            else {
                val cur = perUserSelected[uid] ?: Triple("", "", null)
                perUserSelected[uid] = Triple(cur.first, cur.second, provider)
                revFlow.update { it + 1 }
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

    private class RecordingSpeechService : SpeechService {
        private val _state = MutableStateFlow(SpeechState())
        override val state: StateFlow<SpeechState> = _state.asStateFlow()
        var cancelCalls = 0
        override fun isRecognitionAvailable(): Boolean = true
        override fun startListening(providerMode: SttProviderMode, gatewayUrl: String, languageTag: String, onFinalResult: (String) -> Unit) = Unit
        override fun stopListening() = Unit
        override fun cancel() { cancelCalls++ }
        override fun clearError() = Unit
        override fun release() = Unit
    }

    private class RecordingVoiceOutputService : VoiceOutputService {
        private val _outputState = MutableStateFlow(VoiceOutputState())
        override val outputState: StateFlow<VoiceOutputState> = _outputState.asStateFlow()
        var stopCalls = 0
        var lastPreviewVoice: VoiceProfile? = null
        val clearedVoiceCaches = mutableListOf<Pair<String, String>>()

        override fun speak(text: String, providerMode: TtsProviderMode, gatewayUrl: String, languageTag: String, speechRate: Float, messageId: String?, voiceId: String, userId: String) = Unit
        override fun repeat(providerMode: TtsProviderMode, gatewayUrl: String, languageTag: String, speechRate: Float, messageId: String?, voiceId: String, userId: String) = Unit
        override fun previewVoice(voice: VoiceProfile, gatewayUrl: String, languageTag: String, speechRate: Float, userId: String) {
            lastPreviewVoice = voice
        }
        override fun clearCachedAudioForVoice(voiceId: String, userId: String) {
            clearedVoiceCaches += (voiceId to userId)
        }
        override fun stop() { stopCalls++ }
        override fun clearNotice() = Unit
        override fun release() = Unit
    }

    private class EchoAssistantService : AssistantService {
        override suspend fun sendMessage(userMessage: String, history: List<ChatMessage>, preferredMode: InteractionMode, language: MobLanguage): AssistantResponse =
            AssistantResponse("Echo: $userMessage", InteractionMode.CONVERSATION, null)
    }

    private class NoOpDao : ConversationDao {
        override suspend fun getBackupEstimateRow(ownerUid: String): com.example.data.local.BackupEstimateRow =
            com.example.data.local.BackupEstimateRow()
        override fun observeConversationCount(ownerUid: String): Flow<Int> = flowOf(0)
        override fun observeConversationsWithPreview(ownerUid: String): Flow<List<ConversationWithPreviewRow>> = flowOf(emptyList())
        override fun searchConversationsWithPreview(ownerUid: String, query: String): Flow<List<ConversationWithPreviewRow>> = flowOf(emptyList())
        override fun observeMessages(ownerUid: String, conversationId: String): Flow<List<MessageEntity>> = flowOf(emptyList())
        override fun observeAllMessages(ownerUid: String): Flow<List<MessageEntity>> = flowOf(emptyList())
        override suspend fun getAllConversationsOnce(ownerUid: String): List<ConversationEntity> = emptyList()
        override suspend fun getConversationForOwnerOnce(ownerUid: String, conversationId: String): ConversationEntity? = null
        override suspend fun getConversationOwner(conversationId: String): String? = null
        override suspend fun getMessageOwner(messageId: String): String? = null
        override suspend fun getAllMessagesOnce(ownerUid: String): List<MessageEntity> = emptyList()
        override suspend fun getMessagesOnce(ownerUid: String, conversationId: String): List<MessageEntity> = emptyList()
        override suspend fun getRecentMessagesDescOnce(ownerUid: String, conversationId: String, limit: Int): List<MessageEntity> = emptyList()
        override suspend fun getAllConversationsForEncryptionMigrationOnce(): List<ConversationEntity> = emptyList()
        override suspend fun getAllMessagesForEncryptionMigrationOnce(): List<MessageEntity> = emptyList()
        override suspend fun upsertConversation(conversation: ConversationEntity) = Unit
        override suspend fun upsertConversations(conversations: List<ConversationEntity>) = Unit
        override suspend fun insertMessage(message: MessageEntity) = Unit
        override suspend fun insertMessages(messages: List<MessageEntity>) = Unit
        override suspend fun updateConversationMeta(ownerUid: String, id: String, title: String, updatedAt: Long) = Unit
        override suspend fun touchConversation(ownerUid: String, id: String, updatedAt: Long) = Unit
        override suspend fun deleteMessagesForConversation(ownerUid: String, id: String) = Unit
        override suspend fun deleteConversationRowById(ownerUid: String, id: String) = Unit
        override suspend fun deleteConversationById(ownerUid: String, id: String) = Unit
        override suspend fun deleteAllMessagesForOwner(ownerUid: String) = Unit
        override suspend fun deleteAllConversationsForOwner(ownerUid: String) = Unit
        override suspend fun clearAllHistory(ownerUid: String) = Unit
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
