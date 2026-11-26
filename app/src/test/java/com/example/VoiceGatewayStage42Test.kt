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
import com.example.services.AudioFilePlayer
import com.example.services.AudioFilePlayerFactory
import com.example.services.GatewayResult
import com.example.services.HybridSpeechService
import com.example.services.HybridVoiceOutputService
import com.example.services.NativeSpeechDelegate
import com.example.services.NativeVoiceDelegate
import com.example.services.PcmAudioCapture
import com.example.services.PcmAudioCaptureFactory
import com.example.services.SpeechService
import com.example.services.SpeechState
import com.example.services.SttTokenGateway
import com.example.services.SttTokenPayload
import com.example.services.TtsGatewayDelegate
import com.example.services.VoiceCatalogGateway
import com.example.services.VoiceGatewayClient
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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.SocketTimeoutException

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceGatewayStage42Test {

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
    fun `requireAppCheck blocks gateway calls cleanly when App Check token is missing`() = runBlocking {
        var networkCalls = 0
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                networkCalls++
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(ByteArray(0).toResponseBody(null))
                    .build()
            })
            .build()

        val client = VoiceGatewayClient(
            httpClient = okHttp,
            appCheckTokenProvider = { null },
            idTokenProvider = { "valid-id-token" },
            requireUserAuth = true,
            requireAppCheck = true
        )

        val stt = client.fetchElevenLabsSttToken("https://gw.example.com", "en-US")
        val voices = client.fetchElevenLabsVoices("https://gw.example.com")
        val target = File(tempFolder.newFolder("appcheck_req"), "out.mp3")
        val tts = client.streamTtsAudioToFile(
            gatewayUrl = "https://gw.example.com",
            provider = TtsProviderMode.ELEVENLABS,
            text = "Hello",
            languageTag = "en-US",
            speechRate = 1.0f,
            targetFile = target
        )
        val preview = client.downloadPreviewAudioToFile(
            gatewayUrl = "https://gw.example.com",
            previewUrl = "https://gw.example.com/v1/voice/previews/v1",
            targetFile = target
        )
        val del = client.deleteCustomVoice("https://gw.example.com", "v1")
        val sampleFile = File(tempFolder.newFolder("appcheck_clone"), "sample.m4a").apply {
            writeBytes(ByteArray(2048) { 0x11 })
        }
        val clone = client.cloneElevenLabsVoice(
            gatewayUrl = "https://gw.example.com",
            voiceName = "TestVoice",
            description = "Warm",
            sampleFile = sampleFile,
            mimeType = "audio/mp4",
            speakerConsentConfirmed = true
        )

        assertTrue((stt as? GatewayResult.Unavailable)?.isAuthError == true)
        assertTrue((voices as? GatewayResult.Unavailable)?.isAuthError == true)
        assertTrue((tts as? GatewayResult.Unavailable)?.isAuthError == true)
        assertTrue((preview as? GatewayResult.Unavailable)?.isAuthError == true)
        assertTrue((del as? GatewayResult.Unavailable)?.isAuthError == true)
        assertTrue((clone as? GatewayResult.Unavailable)?.isAuthError == true)
        assertEquals(0, networkCalls)
    }

    @Test
    fun `403 App Check rejection retries once with forced App Check refresh while ownership 403 does not retry`() = runBlocking {
        val seenAppCheck = mutableListOf<String?>()
        var refreshCalls = 0

        val appCheckRetryHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val appCheck = req.header("X-Firebase-AppCheck")
                seenAppCheck += appCheck
                if (seenAppCheck.size == 1) {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(403)
                        .message("Forbidden")
                        .header("X-Mob-Auth-Reason", "app_check")
                        .body("""{"error":"app_check_invalid"}""".toResponseBody("application/json".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", "audio/mpeg")
                        .body(byteArrayOf(0x49, 0x44, 0x33, 0x07).toResponseBody("audio/mpeg".toMediaType()))
                        .build()
                }
            })
            .build()

        val retryClient = VoiceGatewayClient(
            httpClient = appCheckRetryHttp,
            appCheckTokenProvider = { "stale-appcheck" },
            idTokenProvider = { "uid-token" },
            requireUserAuth = true,
            requireAppCheck = true,
            refreshAppCheckTokenProvider = { force ->
                if (force) {
                    refreshCalls++
                    "fresh-appcheck"
                } else {
                    "stale-appcheck"
                }
            }
        )

        val outFile = File(tempFolder.newFolder("appcheck_retry"), "tts.mp3")
        val ttsResult = retryClient.streamTtsAudioToFile(
            gatewayUrl = "https://gw.example.com",
            provider = TtsProviderMode.ELEVENLABS,
            text = "Hello",
            languageTag = "en-US",
            speechRate = 1.0f,
            targetFile = outFile,
            voiceId = "voice_owned"
        )
        assertTrue(ttsResult is GatewayResult.Success)
        assertEquals(1, refreshCalls)
        assertEquals(listOf("stale-appcheck", "fresh-appcheck"), seenAppCheck)

        // Ownership denial (403 voice_forbidden) must NOT trigger an App Check refresh
        var forbiddenCalls = 0
        var forbiddenRefreshCalls = 0
        val ownershipHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                forbiddenCalls++
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(403)
                    .message("Forbidden")
                    .header("X-Mob-Auth-Reason", "voice_forbidden")
                    .body("""{"error":"voice_forbidden","message":"Voice owned by another account."}""".toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val forbiddenClient = VoiceGatewayClient(
            httpClient = ownershipHttp,
            appCheckTokenProvider = { "fresh-appcheck" },
            idTokenProvider = { "uid-token" },
            requireUserAuth = true,
            requireAppCheck = true,
            refreshAppCheckTokenProvider = {
                forbiddenRefreshCalls++
                "other-appcheck"
            }
        )
        val deleteResult = forbiddenClient.deleteCustomVoice("https://gw.example.com", "voice_other")
        assertTrue((deleteResult as? GatewayResult.Unavailable)?.isAuthError == true)
        assertEquals(1, forbiddenCalls)
        assertEquals(0, forbiddenRefreshCalls)
    }

    @Test
    fun `default http client disables redirects and handles 504 timeout and SocketTimeoutException cleanly`() = runBlocking {
        val defaultClient = VoiceGatewayClient(
            idTokenProvider = { "tok" },
            requireUserAuth = true,
            requireAppCheck = true
        )
        assertFalse(defaultClient.httpClient.followRedirects)
        assertFalse(defaultClient.httpClient.followSslRedirects)

        // HTTP 504 Gateway Timeout
        val gateway504Http = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(504)
                    .message("Gateway Timeout")
                    .body("""{"error":"gateway_timeout"}""".toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()
        val gw504Client = VoiceGatewayClient(
            httpClient = gateway504Http,
            appCheckTokenProvider = { "ac-tok" },
            idTokenProvider = { "id-tok" }
        )
        val health504 = gw504Client.checkGatewayHealth("https://gw.example.com")
        assertTrue(health504 is GatewayResult.Unavailable)
        assertTrue((health504 as GatewayResult.Unavailable).message.contains("timed out", ignoreCase = true))

        // SocketTimeoutException during TTS leaves no partial file
        val timeoutHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { _ ->
                throw SocketTimeoutException("connect timed out")
            })
            .build()
        val timeoutClient = VoiceGatewayClient(
            httpClient = timeoutHttp,
            appCheckTokenProvider = { "ac-tok" },
            idTokenProvider = { "id-tok" }
        )
        val ttsFile = File(tempFolder.newFolder("timeout_tts"), "speech.mp3")
        val timeoutTts = timeoutClient.streamTtsAudioToFile(
            gatewayUrl = "https://gw.example.com",
            provider = TtsProviderMode.ELEVENLABS,
            text = "Test timeout",
            languageTag = "en-US",
            speechRate = 1.0f,
            targetFile = ttsFile
        )
        assertTrue(timeoutTts is GatewayResult.Unavailable)
        assertTrue((timeoutTts as GatewayResult.Unavailable).message.contains("timed out", ignoreCase = true))
        assertFalse(ttsFile.exists())
    }

    @Test
    fun `hybrid STT and TTS fall back cleanly to native Android engines on gateway timeout`() = runTest(testDispatcher) {
        val nativeSpeech = object : NativeSpeechDelegate {
            override val state = MutableStateFlow(SpeechState(isAvailable = true))
            var starts = 0
            var lastNotice: String? = null
            override fun isRecognitionAvailable(): Boolean = true
            override fun startWithPreservedPrefix(
                languageTag: String,
                prefix: String,
                notice: String?,
                onFinalResult: (String) -> Unit
            ) {
                starts++
                lastNotice = notice
            }
            override fun stopListening() = Unit
            override fun cancel() = Unit
            override fun clearError() = Unit
            override fun release() = Unit
        }
        val timeoutSttGateway = object : SttTokenGateway {
            override fun isValidGatewayUrl(rawUrl: String): Boolean = rawUrl.startsWith("https://")
            override suspend fun fetchElevenLabsSttToken(
                gatewayUrl: String,
                languageTag: String
            ): GatewayResult<SttTokenPayload> =
                GatewayResult.Unavailable("Voice Gateway timed out (HTTP 504); using Android SpeechRecognizer.")
            override fun openWebSocket(url: String, listener: WebSocketListener): WebSocket =
                throw AssertionError("WebSocket should not open when STT token request timed out")
        }
        val speechService = HybridSpeechService(
            nativeFallback = nativeSpeech,
            tokenGateway = timeoutSttGateway,
            audioCaptureFactory = PcmAudioCaptureFactory {
                object : PcmAudioCapture {
                    override val isInitialized: Boolean = true
                    override val isRecording: Boolean = false
                    override fun startRecording() = Unit
                    override fun read(buffer: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int = -1
                    override fun stopAndRelease() = Unit
                }
            },
            mainDispatcher = testDispatcher,
            ioDispatcher = testDispatcher
        )

        speechService.startListening(SttProviderMode.AUTO, "https://gw.example.com", "en-US") {}
        advanceUntilIdle()
        assertEquals(1, nativeSpeech.starts)
        assertTrue(nativeSpeech.lastNotice.orEmpty().contains("timed out", ignoreCase = true))
        speechService.release()

        val nativeTts = object : NativeVoiceDelegate {
            override val outputState = MutableStateFlow(VoiceOutputState())
            val spoken = mutableListOf<String>()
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
                spoken += text
            }
            override fun repeat(
                providerMode: TtsProviderMode,
                gatewayUrl: String,
                languageTag: String,
                speechRate: Float,
                messageId: String?,
                voiceId: String,
                userId: String
            ) = Unit
            override fun stop() = Unit
            override fun clearNotice() = Unit
            override fun release() = Unit
        }
        val timeoutTtsGateway = object : TtsGatewayDelegate {
            override fun isValidGatewayUrl(rawUrl: String): Boolean = rawUrl.startsWith("https://")
            override suspend fun streamTtsAudioToFile(
                gatewayUrl: String,
                provider: TtsProviderMode,
                text: String,
                languageTag: String,
                speechRate: Float,
                targetFile: File,
                voiceId: String?
            ): GatewayResult<File> =
                GatewayResult.Unavailable("Voice Gateway TTS timed out (HTTP 504); using Android TextToSpeech.")
            override suspend fun downloadPreviewAudioToFile(
                gatewayUrl: String,
                previewUrl: String,
                targetFile: File
            ): GatewayResult<File> = GatewayResult.Unavailable("Timeout")
        }
        val ttsService = HybridVoiceOutputService(
            cacheDir = tempFolder.newFolder("hybrid_tts_timeout"),
            nativeFallback = nativeTts,
            ttsGateway = timeoutTtsGateway,
            audioPlayerFactory = AudioFilePlayerFactory {
                object : AudioFilePlayer {
                    override fun startPlayback(
                        file: File,
                        onPrepared: () -> Unit,
                        onCompletion: () -> Unit,
                        onError: (Int, Int) -> Unit
                    ) = Unit
                    override fun stopAndRelease() = Unit
                }
            },
            mainDispatcher = testDispatcher
        )

        ttsService.speak("Fallback check", TtsProviderMode.ELEVENLABS, "https://gw.example.com", "en-US", 1.0f)
        advanceUntilIdle()
        assertEquals(listOf("Fallback check"), nativeTts.spoken)
        assertTrue(ttsService.outputState.value.statusNotice.orEmpty().contains("timed out", ignoreCase = true))
        ttsService.release()
    }

    @Test
    fun `voice output service and viewModel block selecting, previewing, or deleting another account's custom voice`() = runTest(testDispatcher) {
        val foreignVoice = VoiceProfile(
            voiceId = "voice_other_owner",
            name = "Other User Voice",
            category = "cloned",
            previewUrl = "https://gw.example.com/v1/voice/previews/voice_other_owner",
            isCustom = true,
            ownerUid = "uid-owner-A"
        )

        // 1. Direct HybridVoiceOutputService preview ownership check
        var downloadCalls = 0
        val spyGateway = object : TtsGatewayDelegate {
            override fun isValidGatewayUrl(rawUrl: String): Boolean = true
            override suspend fun streamTtsAudioToFile(
                gatewayUrl: String,
                provider: TtsProviderMode,
                text: String,
                languageTag: String,
                speechRate: Float,
                targetFile: File,
                voiceId: String?
            ): GatewayResult<File> {
                downloadCalls++
                return GatewayResult.Unavailable("should not be called")
            }
            override suspend fun downloadPreviewAudioToFile(
                gatewayUrl: String,
                previewUrl: String,
                targetFile: File
            ): GatewayResult<File> {
                downloadCalls++
                return GatewayResult.Unavailable("should not be called")
            }
        }
        val directTts = HybridVoiceOutputService(
            cacheDir = tempFolder.newFolder("preview_owner"),
            nativeFallback = object : NativeVoiceDelegate {
                override val outputState = MutableStateFlow(VoiceOutputState())
                override fun speak(text: String, providerMode: TtsProviderMode, gatewayUrl: String, languageTag: String, speechRate: Float, messageId: String?, voiceId: String, userId: String) = Unit
                override fun repeat(providerMode: TtsProviderMode, gatewayUrl: String, languageTag: String, speechRate: Float, messageId: String?, voiceId: String, userId: String) = Unit
                override fun stop() = Unit
                override fun clearNotice() = Unit
                override fun release() = Unit
            },
            ttsGateway = spyGateway,
            audioPlayerFactory = AudioFilePlayerFactory {
                object : AudioFilePlayer {
                    override fun startPlayback(
                        file: File,
                        onPrepared: () -> Unit,
                        onCompletion: () -> Unit,
                        onError: (Int, Int) -> Unit
                    ) = Unit
                    override fun stopAndRelease() = Unit
                }
            },
            mainDispatcher = testDispatcher
        )
        directTts.previewVoice(foreignVoice, "https://gw.example.com", "en-US", 1.0f, userId = "uid-caller-B")
        advanceUntilIdle()
        assertEquals(0, downloadCalls)
        assertTrue(directTts.outputState.value.previewAuthError)
        directTts.release()

        // 2. MobViewModel ownership guards for select / preview / delete
        var deleteCalls = 0
        val catalogGateway = object : VoiceCatalogGateway {
            override fun isValidGatewayUrl(rawUrl: String): Boolean = true
            override suspend fun fetchElevenLabsVoices(gatewayUrl: String): GatewayResult<List<VoiceProfile>> =
                GatewayResult.Success(emptyList())
            override suspend fun cloneElevenLabsVoice(gatewayUrl: String, voiceName: String, description: String, sampleFile: File, mimeType: String, speakerConsentConfirmed: Boolean): GatewayResult<VoiceProfile> =
                GatewayResult.Unavailable("unused")
            override suspend fun deleteCustomVoice(gatewayUrl: String, voiceId: String): GatewayResult<Unit> {
                deleteCalls++
                return GatewayResult.Success(Unit)
            }
        }
        val prefs = InMemoryPrefsStore()
        prefs.setCloudVoiceConsent(true)
        prefs.setVoiceGatewayUrl("https://gw.example.com")
        val auth = FixedUserAuthProvider(uid = "uid-caller-B")
        val viewModel = MobViewModel(
            conversationRepository = ConversationRepository(DummyDao(), LocalCryptoManager.createInMemoryForTesting()),
            preferencesRepository = prefs,
            speechService = DummySpeechService(),
            voiceOutputService = directTts,
            assistantService = DummyAssistantService(),
            authSessionProvider = auth,
            voiceCatalogGateway = catalogGateway
        )
        val collectJob = launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        viewModel.selectPersonalVoice(foreignVoice)
        advanceUntilIdle()
        assertEquals("", viewModel.uiState.value.preferences.selectedVoiceId)

        viewModel.previewVoice(foreignVoice)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.personalVoiceState.isAuthError)

        viewModel.requestDeleteCustomVoice(foreignVoice)
        assertEquals(null, viewModel.uiState.value.voiceCloningState.pendingDeleteVoice)
        viewModel.confirmDeleteCustomVoice()
        advanceUntilIdle()
        assertEquals(0, deleteCalls)

        collectJob.cancel()
    }

    private class FixedUserAuthProvider(uid: String) : AuthSessionProvider {
        private val _authState = MutableStateFlow(
            MobAuthState(
                user = AuthenticatedUser(uid = uid, email = "$uid@example.com", displayName = uid),
                isConfigured = true
            )
        )
        override val authState: StateFlow<MobAuthState> = _authState.asStateFlow()
        override suspend fun attemptSilentSignIn() = Unit
        override suspend fun signInWithGoogle(activityContext: Context?) = Unit
        override suspend fun refreshSessionIfNeeded() = Unit
        override suspend fun getIdToken(forceRefresh: Boolean): String? = "id-tok"
        override suspend fun signOut() {
            _authState.value = MobAuthState(user = null, isConfigured = true)
        }
        override fun clearError() = Unit
        override fun release() = Unit
    }

    private class InMemoryPrefsStore : PreferencesStore {
        private val flow = MutableStateFlow(UserPreferences())
        override val preferencesFlow: Flow<UserPreferences> = flow
        override val customVoicesFlow: Flow<List<VoiceProfile>> = flowOf(emptyList())
        override suspend fun setActiveVoiceUser(uid: String?) = Unit
        override suspend fun setSelectedVoice(voiceId: String, voiceName: String) {
            flow.update { it.copy(selectedVoiceId = voiceId, selectedVoiceName = voiceName) }
        }
        override suspend fun clearSelectedVoice() {
            flow.update { it.copy(selectedVoiceId = "", selectedVoiceName = "") }
        }
        override suspend fun saveCustomVoiceProfile(voice: VoiceProfile) = Unit
        override suspend fun removeCustomVoiceProfile(voiceId: String) = Unit
        override suspend fun setUserName(name: String) = Unit
        override suspend fun setPreferredMode(mode: InteractionMode) = Unit
        override suspend fun setTtsEnabled(enabled: Boolean) = Unit
        override suspend fun setSttProvider(provider: SttProviderMode) = Unit
        override suspend fun setTtsProvider(provider: TtsProviderMode) = Unit
        override suspend fun setSpeechRate(rate: SpeechRateOption) = Unit
        override suspend fun setVoiceGatewayUrl(url: String) = flow.update { it.copy(voiceGatewayUrl = url) }
        override suspend fun setLanguage(language: MobLanguage) = Unit
        override suspend fun setNotificationsEnabled(enabled: Boolean) = Unit
        override suspend fun setTextScale(scale: TextScaleOption) = Unit
        override suspend fun setHighContrastBorders(enabled: Boolean) = Unit
        override suspend fun setHapticsEnabled(enabled: Boolean) = Unit
        override suspend fun setSaveHistoryLocally(enabled: Boolean) = Unit
        override suspend fun setCloudAiConsent(enabled: Boolean) = Unit
        override suspend fun setCloudVoiceConsent(enabled: Boolean) = flow.update { it.copy(cloudVoiceConsent = enabled) }
        override suspend fun setGoogleDriveConnection(connected: Boolean, accountEmail: String) = Unit
        override suspend fun setAutoBackupEnabled(enabled: Boolean) = Unit
        override suspend fun updateBackupStatus(timestampMs: Long, sizeBytes: Long, statusMessage: String) = Unit
        override suspend fun setHasRecoveryCredential(configured: Boolean) = Unit
        override suspend fun saveWrappedRecoveryBundle(wrappedBundleJson: String) = Unit
        override suspend fun readWrappedRecoveryBundle(): String? = null
        override suspend fun clearWrappedRecoveryBundle() = Unit
        override suspend fun applyRestoredPreferences(restored: UserPreferences) = Unit
    }

    private class DummySpeechService : SpeechService {
        override val state: StateFlow<SpeechState> = MutableStateFlow(SpeechState())
        override fun isRecognitionAvailable(): Boolean = true
        override fun startListening(providerMode: SttProviderMode, gatewayUrl: String, languageTag: String, onFinalResult: (String) -> Unit) = Unit
        override fun stopListening() = Unit
        override fun cancel() = Unit
        override fun clearError() = Unit
        override fun release() = Unit
    }

    private class DummyAssistantService : AssistantService {
        override suspend fun sendMessage(userMessage: String, history: List<ChatMessage>, preferredMode: InteractionMode, language: MobLanguage): AssistantResponse =
            AssistantResponse("ok", InteractionMode.CONVERSATION, null)
    }

    private class DummyDao : ConversationDao {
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
        override suspend fun replaceAllConversationsAndMessagesForOwner(ownerUid: String, conversations: List<ConversationEntity>, messages: List<MessageEntity>) = Unit
        override suspend fun upsertConversationsAndMessages(conversations: List<ConversationEntity>, messages: List<MessageEntity>) = Unit
    }
}
