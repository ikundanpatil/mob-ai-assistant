package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.auth.AuthSessionProvider
import com.example.auth.AuthenticatedUser
import com.example.auth.MobAuthState
import com.example.data.local.BackupEstimateRow
import com.example.data.local.ConversationDao
import com.example.data.local.ConversationEntity
import com.example.data.local.ConversationWithPreviewRow
import com.example.data.local.MessageEntity
import com.example.data.local.MobDatabase
import com.example.data.repository.ConversationRepository
import com.example.data.repository.PreferencesStore
import com.example.data.security.LocalCryptoManager
import com.example.model.ChatMessage
import com.example.model.DeviceAction
import com.example.model.DeviceActionType
import com.example.model.InteractionMode
import com.example.model.InteractionOverlayState
import com.example.model.MessageSender
import com.example.model.MobDestination
import com.example.model.MobLanguage
import com.example.model.SpeechRateOption
import com.example.model.SttProviderMode
import com.example.model.TextScaleOption
import com.example.model.TtsProviderMode
import com.example.model.UserPreferences
import com.example.model.VoiceProfile
import com.example.services.AiProviderException
import com.example.services.AssistantContextSnapshot
import com.example.services.AssistantResponse
import com.example.services.AssistantService
import com.example.services.AssistantStreamEvent
import com.example.services.BackendAuthenticationException
import com.example.services.BackendNotConfiguredException
import com.example.services.BackendTimeoutException
import com.example.services.BackendUnavailableException
import com.example.services.FastApiAssistantService
import com.example.services.SpeechService
import com.example.services.SpeechState
import com.example.services.StructuredJsonReplyExtractor
import com.example.services.VoiceOutputService
import com.example.services.VoiceOutputState
import com.example.ui.screens.ConversationScreen
import com.example.ui.theme.MobTheme
import com.example.viewmodel.MobViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase3StreamingTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `StructuredJsonReplyExtractor decodes partial reply chunks escapes and handles key order safely`() {
        assertNull(StructuredJsonReplyExtractor.extractPartialReply("{\"mode\":\"CONVERSA"))
        assertNull(StructuredJsonReplyExtractor.extractPartialReply("{\"actionPayload\":\"\\\"reply\\\": fake\",\"mode\":\"CONVERSATION\""))

        // Trailing incomplete backslash escape must not leak a raw backslash
        assertEquals(
            "Step 1",
            StructuredJsonReplyExtractor.extractPartialReply(
                "{\"actionPayload\":\"\\\"reply\\\": decoy\",\"reply\":\"Step 1\\"
            )
        )

        // Trailing incomplete unicode escape must not corrupt output
        assertEquals(
            "Hi ",
            StructuredJsonReplyExtractor.extractPartialReply(
                "{\"reply\":\"Hi \\u00"
            )
        )

        // Complete escapes decode accurately
        assertEquals(
            "Line 1\nLine \"2\"!",
            StructuredJsonReplyExtractor.extractPartialReply(
                "{\"mode\":\"COMMAND\",\"reply\":\"Line 1\\nLine \\\"2\\\"\\u0021"
            )
        )

        // Once closing quote arrives, trailing keys do not alter extracted reply
        assertEquals(
            "All set.",
            StructuredJsonReplyExtractor.extractPartialReply(
                "{\"reply\":\"All set.\",\"mode\":\"COMMAND\",\"actionType\":\"SET_ALARM\"}"
            )
        )
    }

    @Test
    fun `FastApiAssistantService streamMessage parses SSE keepalive delta final events and posts FastAPI contract payload`() = runTest(testDispatcher) {
        var capturedUrl = ""
        var capturedBody = ""
        val sseBody = buildString {
            append(": keepalive\n\n")
            append("event: delta\n")
            append("""data: {"delta":"Setting your ","reply":"Setting your "}""").append("\n\n")
            append("event: delta\n")
            append("""data: {"delta":"alarm for 8:00 PM.","reply":"Setting your alarm for 8:00 PM.\nRest well."}""").append("\n\n")
            append("event: final\n")
            append("""data: {"reply":"Setting your alarm for 8:00 PM.\nRest well.","mode":"COMMAND","actionType":"SET_ALARM","actionLabel":"Set Alarm","actionPayload":{"hour":20,"minute":0,"time24":"20:00","label":"Take medicine"}}""").append("\n\n")
        }

        val httpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedUrl = req.url.toString()
                val buf = Buffer()
                req.body?.writeTo(buf)
                capturedBody = buf.readUtf8()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sseBody.toResponseBody("text/event-stream; charset=utf-8".toMediaType()))
                    .build()
            }
            .build()

        val service = FastApiAssistantService(
            httpClient = httpClient,
            backendUrlProvider = { "https://mob-api.example.com/" },
            contextSnapshotProvider = {
                AssistantContextSnapshot(userName = "Asha", timezone = "Asia/Kolkata", locale = "en-IN")
            },
            ioDispatcher = testDispatcher
        )

        val events = service.streamMessage(
            userMessage = "Remind me to take medicine at 8 PM",
            history = listOf(
                ChatMessage("m0", "c1", MessageSender.USER, "Hi MOB"),
                ChatMessage("m1", "c1", MessageSender.MOB, "Hello Asha!")
            ),
            preferredMode = InteractionMode.AUTO,
            language = MobLanguage.ENGLISH_IN
        ).toList()

        assertEquals("https://mob-api.example.com/v1/ai/chat", capturedUrl)
        assertTrue(capturedBody.contains("\"language\":\"english_in\""))
        assertTrue(capturedBody.contains("\"user_name\":\"Asha\""))
        assertTrue(capturedBody.contains("\"role\":\"assistant\""))

        val partials = events.filterIsInstance<AssistantStreamEvent.PartialReply>().map { it.text }
        assertEquals(
            listOf(
                "Setting your ",
                "Setting your alarm for 8:00 PM.\nRest well."
            ),
            partials
        )

        val completed = events.last() as AssistantStreamEvent.Completed
        assertEquals("Setting your alarm for 8:00 PM.\nRest well.", completed.response.reply)
        assertEquals(InteractionMode.COMMAND, completed.response.mode)
        assertEquals(DeviceActionType.SET_ALARM, completed.response.action?.type)
        assertEquals("20:00|Take medicine", completed.response.action?.payload)
    }

    @Test
    fun `FastApiAssistantService classifies backend unavailable auth failure timeout and AI provider errors`() = runTest(testDispatcher) {
        fun serviceFor(url: String = "https://mob-api.example.com", handler: (Interceptor.Chain) -> Response): FastApiAssistantService {
            val client = OkHttpClient.Builder().addInterceptor(Interceptor { chain -> handler(chain) }).build()
            return FastApiAssistantService(
                httpClient = client,
                backendUrlProvider = { url },
                ioDispatcher = testDispatcher
            )
        }

        // 1. Unconfigured URL
        val unconfiguredErr = runCatching {
            serviceFor(url = "") { error("unused") }.streamMessage("hi", emptyList(), InteractionMode.AUTO).toList()
        }.exceptionOrNull()
        assertTrue(unconfiguredErr is BackendNotConfiguredException)

        // 2. Backend unreachable (ConnectException)
        val offlineErr = runCatching {
            serviceFor { throw ConnectException("Connection refused") }
                .streamMessage("hi", emptyList(), InteractionMode.AUTO).toList()
        }.exceptionOrNull()
        assertTrue(offlineErr is BackendUnavailableException)

        // 3. Authentication failure (HTTP 401)
        val authErr = runCatching {
            serviceFor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(401)
                    .message("Unauthorized")
                    .body("""{"detail":"Invalid token"}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }.streamMessage("hi", emptyList(), InteractionMode.AUTO).toList()
        }.exceptionOrNull()
        assertTrue(authErr is BackendAuthenticationException)

        // 4. Timeout (SocketTimeoutException)
        val timeoutErr = runCatching {
            serviceFor { throw SocketTimeoutException("Read timed out") }
                .streamMessage("hi", emptyList(), InteractionMode.AUTO).toList()
        }.exceptionOrNull()
        assertTrue(timeoutErr is BackendTimeoutException)

        // 5. AI provider HTTP 503 nvidia_not_configured & SSE event: error
        val provider503Err = runCatching {
            serviceFor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(503)
                    .message("Service Unavailable")
                    .body("""{"detail":{"code":"nvidia_not_configured","message":"Missing key"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }.streamMessage("hi", emptyList(), InteractionMode.AUTO).toList()
        }.exceptionOrNull()
        assertTrue(provider503Err is AiProviderException)
        assertTrue(provider503Err?.message.orEmpty().contains("NVIDIA", ignoreCase = true))

        val sseErrorBody = "event: error\ndata: {\"code\":\"nvidia_upstream_error\",\"message\":\"Upstream NVIDIA error\"}\n\n"
        val sseProviderErr = runCatching {
            serviceFor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sseErrorBody.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }.streamMessage("hi", emptyList(), InteractionMode.AUTO).toList()
        }.exceptionOrNull()
        assertTrue(sseProviderErr is AiProviderException)
        assertFalse(sseProviderErr?.message.orEmpty().contains("App Check", ignoreCase = true))

        // 6. Malformed final JSON
        val malformedBody = "event: final\ndata: {\"reply\":\n\n"
        val malformedErr = runCatching {
            serviceFor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(malformedBody.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }.streamMessage("hi", emptyList(), InteractionMode.AUTO).toList()
        }.exceptionOrNull()
        assertTrue(malformedErr is AiProviderException)

        // 7. Incomplete stream (EOF without final)
        val eofBody = "event: delta\ndata: {\"delta\":\"Hi\",\"reply\":\"Hi\"}\n\n"
        val eofErr = runCatching {
            serviceFor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(eofBody.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }.streamMessage("hi", emptyList(), InteractionMode.AUTO).toList()
        }.exceptionOrNull()
        assertTrue(eofErr is AiProviderException)

        // 8. CancellationException propagates directly
        var cancelJob: Job? = null
        val cancelSvc = serviceFor {
            cancelJob?.cancel(CancellationException("user cancelled"))
            throw IOException("Canceled")
        }
        var capturedCancel: Throwable? = null
        cancelJob = launch {
            try {
                cancelSvc.streamMessage("hi", emptyList(), InteractionMode.AUTO).collect()
            } catch (t: Throwable) {
                capturedCancel = t
            }
        }
        advanceUntilIdle()
        assertTrue(capturedCancel is CancellationException)
    }

    @Test
    fun `MobViewModel navigates immediately streams into single temporary bubble and persists to Room once on completion`() = runTest(testDispatcher) {
        val db = Room.inMemoryDatabaseBuilder(context, MobDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        try {
            val countingDao = CountingConversationDao(db.conversationDao())
            val crypto = LocalCryptoManager.createInMemoryForTesting()
            val repo = ConversationRepository(
                dao = countingDao,
                cryptoManager = crypto,
                cpuDispatcher = testDispatcher,
                ioDispatcher = testDispatcher
            )
            val assistant = ControlledStreamingAssistant()
            val tts = RecordingTtsService()
            val viewModel = MobViewModel(
                conversationRepository = repo,
                preferencesRepository = InMemoryPreferencesStore(cloudAiConsent = true, ttsEnabled = true),
                speechService = IdleSpeechService(),
                voiceOutputService = tts,
                assistantService = assistant,
                authSessionProvider = StaticAuthProvider("uid-stream-1")
            )
            val collectJob = launch { viewModel.uiState.collect() }
            advanceUntilIdle()

            viewModel.onDraftChanged("How do I stay calm?")
            viewModel.submitDraftMessage()
            runCurrent()

            // Immediately navigates to CONVERSATION while request streams
            assertEquals(MobDestination.CONVERSATION, viewModel.uiState.value.destination)
            assertTrue(viewModel.uiState.value.isSending)
            assertEquals(InteractionOverlayState.THINKING, viewModel.uiState.value.overlayState)
            assertEquals(1, countingDao.insertedMessages.size) // Only user message so far
            val historyBeforeStreaming = viewModel.uiState.value.groupedHistory

            // Emit progressive chunks -> temporary streaming bubble updates, Room untouched, TTS silent
            assistant.emitPartial("Take a slow ")
            runCurrent()
            assertEquals("Take a slow ", viewModel.uiState.value.streamingMessage?.content)
            assertEquals(1, countingDao.insertedMessages.size)
            assertEquals(0, tts.speakCalls.get())
            assertSame(historyBeforeStreaming, viewModel.uiState.value.groupedHistory)

            assistant.emitPartial("Take a slow breath.")
            runCurrent()
            assertEquals("Take a slow breath.", viewModel.uiState.value.streamingMessage?.content)
            assertEquals(1, countingDao.insertedMessages.size)
            assertSame(historyBeforeStreaming, viewModel.uiState.value.groupedHistory)

            // Duplicate submit while streaming must be ignored
            viewModel.onDraftChanged("Ignored second prompt")
            viewModel.submitDraftMessage()
            viewModel.submitSuggestedCommand("Ignored suggestion")
            runCurrent()
            assertEquals(1, assistant.streamCalls.get())

            // Complete stream -> single Room write + clear streamingMessage + speak once
            assistant.emitCompleted(
                AssistantResponse(
                    reply = "Take a slow breath.",
                    mode = InteractionMode.COMMAND,
                    action = DeviceAction(DeviceActionType.OPEN_MAPS, "Open Maps", "park")
                )
            )
            advanceUntilIdle()

            assertNull(viewModel.uiState.value.streamingMessage)
            assertFalse(viewModel.uiState.value.isSending)
            assertEquals(InteractionOverlayState.NONE, viewModel.uiState.value.overlayState)
            assertEquals(2, countingDao.insertedMessages.size) // User once + Assistant once
            val persistedAssistant = viewModel.uiState.value.messages.last()
            assertEquals("Take a slow breath.", persistedAssistant.content)
            assertEquals(InteractionMode.COMMAND, persistedAssistant.mode)
            assertEquals(DeviceActionType.OPEN_MAPS, persistedAssistant.action?.type)
            assertEquals(1, tts.speakCalls.get())

            collectJob.cancel()
        } finally {
            db.close()
        }
    }

    @Test
    fun `MobViewModel cancels active stream and clears temporary state across cancel navigation delete clear and account switch`() = runTest(testDispatcher) {
        val db = Room.inMemoryDatabaseBuilder(context, MobDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        try {
            val countingDao = CountingConversationDao(db.conversationDao())
            val crypto = LocalCryptoManager.createInMemoryForTesting()
            val repo = ConversationRepository(
                dao = countingDao,
                cryptoManager = crypto,
                cpuDispatcher = testDispatcher,
                ioDispatcher = testDispatcher
            )
            val assistant = ControlledStreamingAssistant()
            val authProvider = StaticAuthProvider("uid-cancel-a")
            val viewModel = MobViewModel(
                conversationRepository = repo,
                preferencesRepository = InMemoryPreferencesStore(cloudAiConsent = true, ttsEnabled = false),
                speechService = IdleSpeechService(),
                voiceOutputService = RecordingTtsService(),
                assistantService = assistant,
                authSessionProvider = authProvider
            )
            val collectJob = launch { viewModel.uiState.collect() }
            advanceUntilIdle()

            repo.setActiveOwner("uid-cancel-a")
            val otherConvId = repo.createConversation("Existing chat")

            suspend fun startStreamingTurn(prompt: String) {
                viewModel.onDraftChanged(prompt)
                viewModel.submitDraftMessage()
                runCurrent()
                assistant.emitPartial("Working on $prompt...")
                runCurrent()
                assertNotNull(viewModel.uiState.value.streamingMessage)
                assertTrue(viewModel.uiState.value.isSending)
            }

            // 1. Explicit overlay cancel
            startStreamingTurn("First")
            viewModel.cancelActiveOverlay()
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.streamingMessage)
            assertFalse(viewModel.uiState.value.isSending)
            assertEquals(InteractionOverlayState.NONE, viewModel.uiState.value.overlayState)

            // 2. Start new conversation
            startStreamingTurn("Second")
            viewModel.startNewConversation(goToHome = true)
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.streamingMessage)
            assertFalse(viewModel.uiState.value.isSending)
            assertEquals(MobDestination.HOME, viewModel.uiState.value.destination)

            // 3. Open another conversation
            startStreamingTurn("Third")
            viewModel.openConversation(otherConvId)
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.streamingMessage)
            assertFalse(viewModel.uiState.value.isSending)

            // 4. Delete active conversation
            startStreamingTurn("Fourth")
            val activeId = viewModel.uiState.value.activeConversationId!!
            viewModel.deleteConversation(activeId)
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.streamingMessage)
            assertFalse(viewModel.uiState.value.isSending)

            // 5. Clear all history
            startStreamingTurn("Fifth")
            viewModel.clearAllHistory()
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.streamingMessage)
            assertFalse(viewModel.uiState.value.isSending)

            // 6. Account switch
            startStreamingTurn("Sixth")
            authProvider.switchUser("uid-cancel-b")
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.streamingMessage)
            assertFalse(viewModel.uiState.value.isSending)
            assertEquals(6, assistant.cancelledStreams.get())

            collectJob.cancel()
        } finally {
            db.close()
        }
    }

    @Test
    fun `LocalOfflineAssistant works unchanged when Cloud AI consent is disabled`() = runTest(testDispatcher) {
        val db = Room.inMemoryDatabaseBuilder(context, MobDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        try {
            val countingDao = CountingConversationDao(db.conversationDao())
            val crypto = LocalCryptoManager.createInMemoryForTesting()
            val repo = ConversationRepository(
                dao = countingDao,
                cryptoManager = crypto,
                cpuDispatcher = testDispatcher,
                ioDispatcher = testDispatcher
            )
            val assistant = ControlledStreamingAssistant()
            val viewModel = MobViewModel(
                conversationRepository = repo,
                preferencesRepository = InMemoryPreferencesStore(cloudAiConsent = false, ttsEnabled = false),
                speechService = IdleSpeechService(),
                voiceOutputService = RecordingTtsService(),
                assistantService = assistant,
                authSessionProvider = StaticAuthProvider("uid-offline")
            )
            val collectJob = launch { viewModel.uiState.collect() }
            advanceUntilIdle()

            viewModel.onDraftChanged("Set alarm at 8 PM")
            viewModel.submitDraftMessage()
            advanceUntilIdle()

            assertEquals(0, assistant.streamCalls.get())
            assertEquals(MobDestination.CONVERSATION, viewModel.uiState.value.destination)
            assertEquals(2, viewModel.uiState.value.messages.size)
            assertEquals(DeviceActionType.SET_ALARM, viewModel.uiState.value.messages.last().action?.type)

            collectJob.cancel()
        } finally {
            db.close()
        }
    }

    private class ControlledStreamingAssistant : AssistantService {
        val streamCalls = AtomicInteger(0)
        val cancelledStreams = AtomicInteger(0)
        private var currentChannel: Channel<AssistantStreamEvent>? = null

        suspend fun emitPartial(text: String) {
            currentChannel?.send(AssistantStreamEvent.PartialReply(text))
        }

        suspend fun emitCompleted(response: AssistantResponse) {
            val ch = currentChannel ?: return
            ch.send(AssistantStreamEvent.Completed(response))
            ch.close()
        }

        override suspend fun sendMessage(
            userMessage: String,
            history: List<ChatMessage>,
            preferredMode: InteractionMode,
            language: MobLanguage
        ): AssistantResponse {
            error("Phase 3 should stream via streamMessage")
        }

        override fun streamMessage(
            userMessage: String,
            history: List<ChatMessage>,
            preferredMode: InteractionMode,
            language: MobLanguage
        ): Flow<AssistantStreamEvent> = flow {
            streamCalls.incrementAndGet()
            val channel = Channel<AssistantStreamEvent>(Channel.UNLIMITED)
            currentChannel = channel
            try {
                for (event in channel) {
                    emit(event)
                }
            } catch (e: CancellationException) {
                cancelledStreams.incrementAndGet()
                throw e
            } finally {
                channel.close()
            }
        }
    }

    private class CountingConversationDao(
        private val delegate: ConversationDao
    ) : ConversationDao by delegate {
        val insertedMessages = mutableListOf<MessageEntity>()
        override suspend fun insertMessage(message: MessageEntity) {
            insertedMessages += message
            delegate.insertMessage(message)
        }
    }

    private class RecordingTtsService : VoiceOutputService {
        val speakCalls = AtomicInteger(0)
        override val outputState: StateFlow<VoiceOutputState> = MutableStateFlow(VoiceOutputState()).asStateFlow()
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
            speakCalls.incrementAndGet()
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

    private class IdleSpeechService : SpeechService {
        override val state: StateFlow<SpeechState> = MutableStateFlow(SpeechState(isAvailable = true)).asStateFlow()
        override fun isRecognitionAvailable(): Boolean = true
        override fun startListening(providerMode: SttProviderMode, gatewayUrl: String, languageTag: String, onFinalResult: (String) -> Unit) = Unit
        override fun stopListening() = Unit
        override fun cancel() = Unit
        override fun clearError() = Unit
        override fun release() = Unit
    }

    private class StaticAuthProvider(uid: String) : AuthSessionProvider {
        private val _state = MutableStateFlow(
            MobAuthState(
                user = AuthenticatedUser(uid = uid, email = "$uid@example.com"),
                isConfigured = true
            )
        )
        override val authState: StateFlow<MobAuthState> = _state.asStateFlow()
        fun switchUser(newUid: String) {
            _state.value = MobAuthState(
                user = AuthenticatedUser(uid = newUid, email = "$newUid@example.com"),
                isConfigured = true
            )
        }
        override suspend fun attemptSilentSignIn() = Unit
        override suspend fun signInWithGoogle(activityContext: Context?) = Unit
        override suspend fun refreshSessionIfNeeded() = Unit
        override suspend fun getIdToken(forceRefresh: Boolean): String? = "tok"
        override suspend fun signOut() = Unit
        override fun clearError() = Unit
        override fun release() = Unit
    }

    private class InMemoryPreferencesStore(
        cloudAiConsent: Boolean,
        ttsEnabled: Boolean
    ) : PreferencesStore {
        private val flow = MutableStateFlow(
            UserPreferences(
                cloudAiConsent = cloudAiConsent,
                ttsEnabled = ttsEnabled,
                saveHistoryLocally = true
            )
        )
        override val preferencesFlow: Flow<UserPreferences> = flow
        override val customVoicesFlow: Flow<List<VoiceProfile>> = flowOf(emptyList())
        override suspend fun setUserName(name: String) = flow.update { it.copy(userName = name) }
        override suspend fun setPreferredMode(mode: InteractionMode) = flow.update { it.copy(preferredMode = mode) }
        override suspend fun setTtsEnabled(enabled: Boolean) = flow.update { it.copy(ttsEnabled = enabled) }
        override suspend fun setSttProvider(provider: SttProviderMode) = flow.update { it.copy(sttProvider = provider) }
        override suspend fun setTtsProvider(provider: TtsProviderMode) = flow.update { it.copy(ttsProvider = provider) }
        override suspend fun setSpeechRate(rate: SpeechRateOption) = flow.update { it.copy(speechRate = rate) }
        override suspend fun setVoiceGatewayUrl(url: String) = flow.update { it.copy(voiceGatewayUrl = url) }
        override suspend fun setLanguage(language: MobLanguage) = flow.update { it.copy(language = language) }
        override suspend fun setNotificationsEnabled(enabled: Boolean) = flow.update { it.copy(notificationsEnabled = enabled) }
        override suspend fun setTextScale(scale: TextScaleOption) = flow.update { it.copy(textScale = scale) }
        override suspend fun setHighContrastBorders(enabled: Boolean) = flow.update { it.copy(highContrastBorders = enabled) }
        override suspend fun setHapticsEnabled(enabled: Boolean) = flow.update { it.copy(hapticsEnabled = enabled) }
        override suspend fun setSaveHistoryLocally(enabled: Boolean) = flow.update { it.copy(saveHistoryLocally = enabled) }
        override suspend fun setActiveVoiceUser(uid: String?) = Unit
        override suspend fun setSelectedVoice(voiceId: String, voiceName: String) = Unit
        override suspend fun clearSelectedVoice() = Unit
        override suspend fun saveCustomVoiceProfile(voice: VoiceProfile) = Unit
        override suspend fun removeCustomVoiceProfile(voiceId: String) = Unit
        override suspend fun setCloudAiConsent(enabled: Boolean) = flow.update { it.copy(cloudAiConsent = enabled) }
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
}
