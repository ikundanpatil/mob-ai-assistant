package com.example

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import androidx.sqlite.db.SupportSQLiteDatabase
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
import com.example.data.security.AesKeyProvider
import com.example.data.security.LocalCryptoManager
import com.example.model.ChatMessage
import com.example.model.InteractionMode
import com.example.model.InteractionOverlayState
import com.example.model.MessageSender
import com.example.model.MobLanguage
import com.example.model.SpeechRateOption
import com.example.model.SttProviderMode
import com.example.model.TextScaleOption
import com.example.model.TtsProviderMode
import com.example.model.UserPreferences
import com.example.model.VoiceProfile
import com.example.services.AndroidSpeechService
import com.example.services.AssistantResponse
import com.example.services.AssistantService
import com.example.services.GatewayResult
import com.example.services.HybridSpeechService
import com.example.services.NativeSpeechDelegate
import com.example.services.PcmAudioCapture
import com.example.services.PcmAudioCaptureFactory
import com.example.services.SamplePlaybackState
import com.example.services.SpeechAudioFocusController
import com.example.services.SpeechFocusTarget
import com.example.services.SpeechRecognizerAdapter
import com.example.services.SpeechRecognizerAdapterFactory
import com.example.services.SpeechService
import com.example.services.SpeechState
import com.example.services.StagedVoiceSample
import com.example.services.SttTokenGateway
import com.example.services.SttTokenPayload
import com.example.services.VoiceOutputService
import com.example.services.VoiceOutputState
import com.example.services.VoiceSampleEvent
import com.example.services.VoiceSampleRecordingState
import com.example.services.VoiceSampleSource
import com.example.viewmodel.GroupedHistorySection
import com.example.viewmodel.MobUiState
import com.example.viewmodel.MobViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class Stage44Batch2RegressionTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // -------------------------------------------------------------------------
    // H1 — Conversation Search: debounce, off-Main IO/CPU, no blank message load, count query
    // -------------------------------------------------------------------------

    @Test
    fun `H1 search debounces rapid typing, skips message loading when blank, and uses observeConversationCount`() = runTest(testDispatcher) {
        val dao = H1TrackingDao()
        val crypto = LocalCryptoManager.createInMemoryForTesting()
        dao.seedConversation(
            ConversationEntity("c1", crypto.encrypt("Call Rahul"), 1_000L, 2_000L, ownerUid = "uid-1"),
            MessageEntity("m1", "c1", "USER", crypto.encrypt("Remind Rahul tomorrow"), "CONVERSATION", null, null, null, 2_000L, ownerUid = "uid-1")
        )
        dao.seedConversation(
            ConversationEntity("c2", crypto.encrypt("Grocery List"), 1_000L, 3_000L, ownerUid = "uid-1"),
            MessageEntity("m2", "c2", "USER", crypto.encrypt("Buy apples"), "CONVERSATION", null, null, null, 3_000L, ownerUid = "uid-1")
        )

        val repo = ConversationRepository(
            dao = dao,
            cryptoManager = crypto,
            cpuDispatcher = testDispatcher,
            ioDispatcher = testDispatcher
        )

        val vm = MobViewModel(
            conversationRepository = repo,
            preferencesRepository = Batch2PrefsStore(),
            speechService = Batch2FakeSpeechService(),
            voiceOutputService = Batch2FakeVoiceOutputService(),
            assistantService = Batch2FakeAssistantService(),
            currentTimeMillisProvider = { 4_000L },
            authSessionProvider = Batch2AuthProvider("uid-1"),
            searchDebounceMs = 250L
        )

        val collectJob = launch { vm.uiState.collect() }
        advanceUntilIdle()

        // Blank search must NOT subscribe to observeAllMessages and totalSavedCount uses observeConversationCount
        assertEquals(2, vm.uiState.value.totalSavedCount)
        assertTrue(dao.observeCountCalls.get() >= 1)
        assertEquals(0, dao.observeAllMessagesCalls.get())
        assertEquals(1, dao.observeConversationsCalls.get())

        // Rapid keystrokes within 250ms window must NOT trigger intermediate message searches
        vm.onHistorySearchQueryChanged("a")
        advanceTimeBy(100L)
        runCurrent()
        vm.onHistorySearchQueryChanged("ap")
        advanceTimeBy(100L)
        runCurrent()
        vm.onHistorySearchQueryChanged("apples")
        advanceTimeBy(150L)
        runCurrent()
        assertEquals(0, dao.observeAllMessagesCalls.get())

        // After 250ms debounce settles, only "apples" triggers search & matches c2
        advanceTimeBy(150L)
        advanceUntilIdle()
        assertEquals(1, dao.observeAllMessagesCalls.get())
        val filteredIds = vm.uiState.value.groupedHistory.flatMap { it.items }.map { it.id }
        assertEquals(listOf("c2"), filteredIds)

        // Clearing search returns immediately without extra observeAllMessages subscription
        vm.onHistorySearchQueryChanged("")
        runCurrent()
        advanceUntilIdle()
        assertEquals(1, dao.observeAllMessagesCalls.get())
        assertEquals(2, vm.uiState.value.groupedHistory.flatMap { it.items }.size)

        collectJob.cancel()
    }

    @Test
    fun `H1 ConversationRepository executes DAO collection on ioDispatcher and decryption on cpuDispatcher`() = runBlocking {
        val mainExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "h1-main-thread") }
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "h1-io-thread") }
        val cpuExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "h1-cpu-thread") }
        val mainDisp = mainExecutor.asCoroutineDispatcher()
        val ioDisp = ioExecutor.asCoroutineDispatcher()
        val cpuDisp = cpuExecutor.asCoroutineDispatcher()
        Dispatchers.setMain(mainDisp)

        try {
            val aesKey = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val decryptThreads = java.util.Collections.synchronizedList(mutableListOf<String>())
            val trackingKeyProvider = object : AesKeyProvider {
                override fun getOrCreateEncryptionKey(): javax.crypto.SecretKey = aesKey
                override fun getExistingDecryptionKey(): javax.crypto.SecretKey {
                    decryptThreads += Thread.currentThread().name
                    return aesKey
                }
                override fun needsExplicitIvOnEncrypt(): Boolean = true
            }
            val crypto = LocalCryptoManager(trackingKeyProvider)
            val dao = H1TrackingDao()
            dao.seedConversation(
                ConversationEntity("c1", crypto.encrypt("Morning Plan"), 1_000L, 2_000L, ownerUid = "uid-thread"),
                MessageEntity("m1", "c1", "USER", crypto.encrypt("Coffee at 9"), "CONVERSATION", null, null, null, 2_000L, ownerUid = "uid-thread")
            )

            val repo = ConversationRepository(
                dao = dao,
                cryptoManager = crypto,
                initialOwnerUid = "uid-thread",
                cpuDispatcher = cpuDisp,
                ioDispatcher = ioDisp
            )

            val count = repo.observeConversationCount().first()
            assertEquals(1, count)
            assertTrue(dao.lastCountThread?.startsWith("h1-io-thread") == true)

            decryptThreads.clear()
            val messages = repo.observeMessages("c1").first()
            assertEquals(1, messages.size)
            assertEquals("Coffee at 9", messages.single().content)
            assertTrue("Expected DAO messages flow on IO thread, got ${dao.lastMessagesThread}", dao.lastMessagesThread?.startsWith("h1-io-thread") == true)
            assertTrue("Expected decryption on CPU thread, got $decryptThreads", decryptThreads.isNotEmpty() && decryptThreads.all { it.startsWith("h1-cpu-thread") })

            decryptThreads.clear()
            val searchResults = repo.observeConversations("Coffee").first()
            assertEquals(1, searchResults.size)
            assertTrue("Expected search all-messages flow on IO thread, got ${dao.lastAllMessagesThread}", dao.lastAllMessagesThread?.startsWith("h1-io-thread") == true)
            assertTrue("Expected search decryption on CPU thread, got $decryptThreads", decryptThreads.isNotEmpty() && decryptThreads.all { it.startsWith("h1-cpu-thread") })
        } finally {
            Dispatchers.setMain(testDispatcher)
            mainExecutor.shutdownNow()
            ioExecutor.shutdownNow()
            cpuExecutor.shutdownNow()
        }
    }

    // -------------------------------------------------------------------------
    // H2 — Room Database Indices & MIGRATION_2_3
    // -------------------------------------------------------------------------

    @Test
    fun `H2 MobDatabase v3 schema and MIGRATION_2_3 declare and create all required composite indices`() {
        assertEquals(2, MobDatabase.MIGRATION_2_3.startVersion)
        assertEquals(3, MobDatabase.MIGRATION_2_3.endVersion)
        assertTrue(MobDatabase.ALL_MIGRATIONS.contains(MobDatabase.MIGRATION_1_2))
        assertTrue(MobDatabase.ALL_MIGRATIONS.contains(MobDatabase.MIGRATION_2_3))

        val executedSql = mutableListOf<String>()
        val recordingDb = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java)
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty() && args[0] is String) {
                executedSql += args[0] as String
            }
            when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                else -> null
            }
        } as SupportSQLiteDatabase

        MobDatabase.MIGRATION_2_3.migrate(recordingDb)
        assertEquals(
            listOf(
                "CREATE INDEX IF NOT EXISTS `index_conversations_ownerUid_updatedAt` ON `conversations` (`ownerUid`, `updatedAt`)",
                "CREATE INDEX IF NOT EXISTS `index_messages_conversationId_ownerUid_timestamp` ON `messages` (`conversationId`, `ownerUid`, `timestamp`)",
                "CREATE INDEX IF NOT EXISTS `index_messages_ownerUid_timestamp` ON `messages` (`ownerUid`, `timestamp`)"
            ),
            executedSql
        )

        val schemaV3 = listOf(
            File("schemas/com.example.data.local.MobDatabase/3.json"),
            File("app/schemas/com.example.data.local.MobDatabase/3.json")
        ).firstOrNull { it.exists() }
        assertNotNull("Expected Room exported schema 3.json to exist", schemaV3)
        val json = schemaV3!!.readText()
        assertTrue(json.contains("\"version\": 3"))
        assertTrue(json.contains("\"name\": \"index_conversations_ownerUid_updatedAt\""))
        assertTrue(json.contains("\"name\": \"index_messages_conversationId_ownerUid_timestamp\""))
        assertTrue(json.contains("\"name\": \"index_messages_ownerUid_timestamp\""))
        assertTrue(json.contains("CREATE INDEX IF NOT EXISTS `index_conversations_ownerUid_updatedAt` ON `\${TABLE_NAME}` (`ownerUid`, `updatedAt`)"))
        assertTrue(json.contains("CREATE INDEX IF NOT EXISTS `index_messages_conversationId_ownerUid_timestamp` ON `\${TABLE_NAME}` (`conversationId`, `ownerUid`, `timestamp`)"))
        assertTrue(json.contains("CREATE INDEX IF NOT EXISTS `index_messages_ownerUid_timestamp` ON `\${TABLE_NAME}` (`ownerUid`, `timestamp`)"))
    }

    // -------------------------------------------------------------------------
    // H4 — MobUiState: isolate RMS/recording ticks and prevent unnecessary regrouping
    // -------------------------------------------------------------------------

    @Test
    fun `H4 RMS updates recording elapsed ticks and draft edits do not re-emit uiState or regroup history`() = runTest(testDispatcher) {
        val dao = H1TrackingDao()
        val crypto = LocalCryptoManager.createInMemoryForTesting()
        dao.seedConversation(
            ConversationEntity("c1", crypto.encrypt("Today Chat"), 1_000L, 5_000L, ownerUid = "uid-1"),
            MessageEntity("m1", "c1", "USER", crypto.encrypt("Hi"), "CONVERSATION", null, null, null, 5_000L, ownerUid = "uid-1")
        )
        val speech = Batch2FakeSpeechService()
        val sampleSource = Batch2FakeVoiceSampleSource()

        val vm = MobViewModel(
            conversationRepository = ConversationRepository(
                dao = dao,
                cryptoManager = crypto,
                cpuDispatcher = testDispatcher,
                ioDispatcher = testDispatcher
            ),
            preferencesRepository = Batch2PrefsStore(),
            speechService = speech,
            voiceOutputService = Batch2FakeVoiceOutputService(),
            assistantService = Batch2FakeAssistantService(),
            currentTimeMillisProvider = { 5_000L },
            authSessionProvider = Batch2AuthProvider("uid-1"),
            voiceSampleSource = sampleSource
        )

        val emittedStates = mutableListOf<MobUiState>()
        val emittedRms = mutableListOf<Float>()
        val emittedElapsed = mutableListOf<Long>()
        val uiJob = launch { vm.uiState.collect { emittedStates += it } }
        val rmsJob = launch { vm.voiceRmsFlow.collect { emittedRms += it } }
        val timerJob = launch { vm.voiceRecordingElapsedMsFlow.collect { emittedElapsed += it } }
        advanceUntilIdle()

        val baselineStates = emittedStates.size
        val initialSections: List<GroupedHistorySection> = vm.uiState.value.groupedHistory
        assertEquals(1, initialSections.size)

        // Emit 20 RMS updates -> must go ONLY to voiceRmsFlow, zero MobUiState emissions
        for (i in 1..20) {
            speech.emitRms(i / 20f)
            runCurrent()
        }
        advanceUntilIdle()
        assertEquals(baselineStates, emittedStates.size)
        assertTrue(emittedRms.size >= 20)
        assertEquals(0f, vm.uiState.value.speechState.rmsNormalized, 0.0001f)
        assertSame(initialSections, vm.uiState.value.groupedHistory)

        // Emit 10 recording elapsed timer ticks -> must go ONLY to voiceRecordingElapsedMsFlow, zero MobUiState emissions
        sampleSource.setRecording(true, 0L)
        advanceUntilIdle()
        val statesAfterRecordingStarted = emittedStates.size
        for (tick in 1..10) {
            sampleSource.setRecording(true, tick * 200L)
            runCurrent()
        }
        advanceUntilIdle()
        assertEquals(statesAfterRecordingStarted, emittedStates.size)
        assertEquals(2000L, emittedElapsed.last())
        assertEquals(0L, vm.uiState.value.voiceCloningState.recordingElapsedMs)
        assertSame(initialSections, vm.uiState.value.groupedHistory)

        // Draft typing emits MobUiState for draftText, but must keep the exact same groupedHistory reference
        vm.onDraftChanged("Hello MOB")
        advanceUntilIdle()
        assertEquals("Hello MOB", vm.uiState.value.draftText)
        assertSame(initialSections, vm.uiState.value.groupedHistory)

        uiJob.cancel()
        rmsJob.cancel()
        timerJob.cancel()
    }

    // -------------------------------------------------------------------------
    // H5 — SpeechService: buffer reuse, off-Main AudioRecord/WS, AudioFocus
    // -------------------------------------------------------------------------

    @Test
    fun `H5 formatPcmChunkFrameInto reuses buffers and matches RFC 4648 little-endian PCM encoding`() {
        val shortBuf = ShortArray(1600)
        val byteScratch = ByteArray(shortBuf.size * 2)
        val out = StringBuilder(4600)

        val lengthsToTest = listOf(1, 2, 3, 7, 320, 1600)
        for (count in lengthsToTest) {
            val expectedBytes = ByteArray(count * 2)
            for (i in 0 until count) {
                val sample = ((i * 7919) - 16000).toShort()
                shortBuf[i] = sample
                expectedBytes[i * 2] = (sample.toInt() and 0xFF).toByte()
                expectedBytes[i * 2 + 1] = ((sample.toInt() ushr 8) and 0xFF).toByte()
            }
            HybridSpeechService.formatPcmChunkFrameInto(
                shortBuffer = shortBuf,
                shortCount = count,
                pcmBytesScratch = byteScratch,
                sampleRate = 16000,
                out = out
            )
            val expectedB64 = Base64.getEncoder().encodeToString(expectedBytes)
            val expectedJson =
                """{"message_type":"input_audio_chunk","audio_base_64":"$expectedB64","commit":false,"sample_rate":16000}"""
            assertEquals("Mismatch at sampleCount=$count", expectedJson, out.toString())
        }
    }

    @Test
    fun `H5 AudioRecord creation and AudioRecord plus WebSocket teardown execute off Main and strictly before native fallback`() = runBlocking {
        val mainExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "h5-main-thread") }
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "h5-io-thread") }
        val mainDisp = mainExecutor.asCoroutineDispatcher()
        val ioDisp = ioExecutor.asCoroutineDispatcher()

        try {
            val events = mutableListOf<String>()
            val createThreads = mutableListOf<String>()
            val releaseThreads = mutableListOf<String>()
            val sendThreads = mutableListOf<String>()
            val closeThreads = mutableListOf<String>()
            val nativeStartThreads = mutableListOf<String>()

            val capture = object : PcmAudioCapture {
                override val isInitialized: Boolean = true
                override val isRecording: Boolean = false
                override fun startRecording() = Unit
                override fun read(buffer: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int = -1
                override fun stopAndRelease() {
                    releaseThreads += Thread.currentThread().name
                    events += "capture_release"
                }
            }
            val fakeSocket = object : WebSocket {
                override fun request(): Request = Request.Builder().url("https://api.elevenlabs.io").build()
                override fun queueSize(): Long = 0L
                override fun send(text: String): Boolean {
                    sendThreads += Thread.currentThread().name
                    return true
                }
                override fun send(bytes: ByteString): Boolean = true
                override fun close(code: Int, reason: String?): Boolean {
                    closeThreads += Thread.currentThread().name
                    events += "ws_close"
                    return true
                }
                override fun cancel() = Unit
            }

            var activeListener: WebSocketListener? = null
            val gateway = object : SttTokenGateway {
                override fun isValidGatewayUrl(rawUrl: String): Boolean = true
                override suspend fun fetchElevenLabsSttToken(gatewayUrl: String, languageTag: String): GatewayResult<SttTokenPayload> =
                    GatewayResult.Success(SttTokenPayload("tok", "wss://api.elevenlabs.io/v1/speech-to-text/realtime?token=tok", Long.MAX_VALUE))
                override fun openWebSocket(url: String, listener: WebSocketListener): WebSocket {
                    activeListener = listener
                    return fakeSocket
                }
            }

            val nativeFallbackDone = CompletableDeferred<Unit>()
            val native = object : NativeSpeechDelegate {
                override val state: StateFlow<SpeechState> = MutableStateFlow(SpeechState()).asStateFlow()
                override fun isRecognitionAvailable(): Boolean = true
                override fun startWithPreservedPrefix(languageTag: String, prefix: String, notice: String?, onFinalResult: (String) -> Unit) {
                    nativeStartThreads += Thread.currentThread().name
                    events += "native_start"
                    nativeFallbackDone.complete(Unit)
                }
                override fun stopListening() = Unit
                override fun cancel() = Unit
                override fun clearError() = Unit
                override fun release() = Unit
            }

            val service = HybridSpeechService(
                nativeFallback = native,
                tokenGateway = gateway,
                audioCaptureFactory = PcmAudioCaptureFactory {
                    createThreads += Thread.currentThread().name
                    events += "capture_create"
                    capture
                },
                mainDispatcher = mainDisp,
                ioDispatcher = ioDisp,
                commitWaitTimeoutMs = 150L
            )

            // 1) Fallback path: verify create/release/ws_close run on IO thread and strictly before native_start
            service.startListening(SttProviderMode.AUTO, "https://gw.example.com", "en-US") {}
            kotlinx.coroutines.delay(80L)
            val listener = requireNotNull(activeListener)
            listener.onOpen(fakeSocket, dummyWsResponse())
            listener.onFailure(fakeSocket, RuntimeException("drop"), null)
            kotlinx.coroutines.withTimeout(2_000L) { nativeFallbackDone.await() }

            assertTrue(createThreads.all { it.startsWith("h5-io-thread") })
            assertTrue(releaseThreads.all { it.startsWith("h5-io-thread") })
            assertTrue(closeThreads.all { it.startsWith("h5-io-thread") })
            assertTrue(nativeStartThreads.all { it.startsWith("h5-main-thread") })
            assertTrue(events.indexOf("capture_release") < events.indexOf("native_start"))
            assertTrue(events.indexOf("ws_close") < events.indexOf("native_start"))

            // 2) stopListening commit + release path: verify ws.send(commit), capture.stopAndRelease, ws.close run on IO thread
            releaseThreads.clear()
            closeThreads.clear()
            sendThreads.clear()
            val delivered = CompletableDeferred<String>()
            service.startListening(SttProviderMode.AUTO, "https://gw.example.com", "en-US") { delivered.complete(it) }
            kotlinx.coroutines.delay(80L)
            val listener2 = requireNotNull(activeListener)
            listener2.onOpen(fakeSocket, dummyWsResponse())
            listener2.onMessage(fakeSocket, """{"message_type":"committed_transcript","text":"Done off main"}""")
            service.stopListening()
            listener2.onMessage(fakeSocket, """{"message_type":"committed_transcript","text":""}""")
            assertEquals("Done off main", kotlinx.coroutines.withTimeout(2_000L) { delivered.await() })
            kotlinx.coroutines.delay(50L)

            assertTrue(sendThreads.isNotEmpty() && sendThreads.all { it.startsWith("h5-io-thread") })
            assertTrue(releaseThreads.isNotEmpty() && releaseThreads.all { it.startsWith("h5-io-thread") })
            assertTrue(closeThreads.isNotEmpty() && closeThreads.all { it.startsWith("h5-io-thread") })

            service.release()
        } finally {
            Dispatchers.setMain(testDispatcher)
            mainExecutor.shutdownNow()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun `H5 AudioFocus controller handles denied focus, loss interruption, stopListening abandon, and fallback handoff`() = runTest(testDispatcher) {
        val focusController = FakeSpeechAudioFocusController()
        val recognizer = FakeSpeechRecognizerAdapter()
        val recognizerFactory = object : SpeechRecognizerAdapterFactory {
            override fun isRecognitionAvailable(): Boolean = true
            override fun create(): SpeechRecognizerAdapter = recognizer
        }

        // Case 1: Denied focus prevents native start and surfaces error
        focusController.allowGrant = false
        val nativeService = AndroidSpeechService(
            recognizerFactory = recognizerFactory,
            mainDispatcher = testDispatcher,
            audioFocusController = focusController
        )
        nativeService.startListening(SttProviderMode.ANDROID_NATIVE, "", "en-US") {}
        advanceUntilIdle()
        assertFalse(nativeService.state.value.isListening)
        assertTrue(nativeService.state.value.errorMessage?.contains("focus", ignoreCase = true) == true)
        assertEquals(0, recognizer.startCalls)

        // Case 2: Granted focus + external focus loss cancels recognizer cleanly
        focusController.allowGrant = true
        nativeService.startListening(SttProviderMode.ANDROID_NATIVE, "", "en-US") {}
        advanceUntilIdle()
        assertTrue(focusController.isCurrentlyFocused)
        assertEquals(1, recognizer.startCalls)

        focusController.simulateFocusLoss()
        advanceUntilIdle()
        assertFalse(focusController.isCurrentlyFocused)
        assertFalse(nativeService.state.value.isListening)
        assertEquals(1, recognizer.cancelCalls)
        assertTrue(nativeService.state.value.errorMessage?.contains("another app", ignoreCase = true) == true)
        nativeService.release()

        // Case 3: HybridSpeechService preserves focus during ElevenLabs -> native fallback, then abandons on native result
        val hybridFocus = FakeSpeechAudioFocusController()
        val wrappedNative = AndroidSpeechService(
            recognizerFactory = recognizerFactory,
            mainDispatcher = testDispatcher,
            audioFocusController = com.example.services.NoOpSpeechAudioFocusController
        )
        var lastListener: WebSocketListener? = null
        val socket = object : WebSocket {
            override fun request(): Request = Request.Builder().url("https://api.elevenlabs.io").build()
            override fun queueSize(): Long = 0L
            override fun send(text: String): Boolean = true
            override fun send(bytes: ByteString): Boolean = true
            override fun close(code: Int, reason: String?): Boolean = true
            override fun cancel() = Unit
        }
        val capture = object : PcmAudioCapture {
            override val isInitialized: Boolean = true
            override val isRecording: Boolean = false
            override fun startRecording() = Unit
            override fun read(buffer: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int = -1
            override fun stopAndRelease() = Unit
        }
        val gateway = object : SttTokenGateway {
            override fun isValidGatewayUrl(rawUrl: String): Boolean = true
            override suspend fun fetchElevenLabsSttToken(gatewayUrl: String, languageTag: String): GatewayResult<SttTokenPayload> =
                GatewayResult.Success(SttTokenPayload("tok", "wss://api.elevenlabs.io/v1/speech-to-text/realtime?token=tok", Long.MAX_VALUE))
            override fun openWebSocket(url: String, listener: WebSocketListener): WebSocket {
                lastListener = listener
                return socket
            }
        }
        val hybrid = HybridSpeechService(
            nativeFallback = wrappedNative,
            tokenGateway = gateway,
            audioCaptureFactory = { capture },
            mainDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            audioFocusController = hybridFocus
        )

        val results = mutableListOf<String>()
        hybrid.startListening(SttProviderMode.AUTO, "https://gw.example.com", "en-US") { results += it }
        advanceUntilIdle()
        assertEquals(1, hybridFocus.requestCount)
        assertTrue(hybridFocus.isCurrentlyFocused)

        lastListener?.onFailure(socket, RuntimeException("drop"), null)
        advanceUntilIdle()

        // Still focused across fallback transition!
        assertTrue("Focus must stay active during native fallback", hybridFocus.isCurrentlyFocused)
        assertEquals(0, hybridFocus.abandonCount)

        // When native completes via recognizer onError (or onResults), Hybrid abandons focus
        recognizer.lastListener?.onError(SpeechRecognizer.ERROR_NO_MATCH)
        advanceUntilIdle()
        assertFalse(hybridFocus.isCurrentlyFocused)
        assertEquals(1, hybridFocus.abandonCount)
        hybrid.release()
    }

    @Test
    fun `H5 AudioFocus uses SYSTEM_SPEECH_RECOGNIZER for native STT and prepares external recognizer on ElevenLabs fallback`() = runTest(testDispatcher) {
        val recognizer = FakeSpeechRecognizerAdapter()
        val recognizerFactory = object : SpeechRecognizerAdapterFactory {
            override fun isRecognitionAvailable(): Boolean = true
            override fun create(): SpeechRecognizerAdapter = recognizer
        }

        // Direct native SpeechRecognizer start uses SYSTEM_SPEECH_RECOGNIZER target
        val nativeFocus = FakeSpeechAudioFocusController()
        val directNative = AndroidSpeechService(
            recognizerFactory = recognizerFactory,
            mainDispatcher = testDispatcher,
            audioFocusController = nativeFocus
        )
        directNative.startListening(SttProviderMode.ANDROID_NATIVE, "", "en-US") {}
        advanceUntilIdle()
        assertEquals(listOf(SpeechFocusTarget.SYSTEM_SPEECH_RECOGNIZER), nativeFocus.requestedTargets)
        directNative.release()

        // HybridSpeechService: ANDROID_NATIVE -> SYSTEM_SPEECH_RECOGNIZER; ElevenLabs -> IN_PROCESS_AUDIO_CAPTURE -> prepareForExternalRecognizer() on fallback
        val hybridFocus = FakeSpeechAudioFocusController()
        val wrappedNative = AndroidSpeechService(
            recognizerFactory = recognizerFactory,
            mainDispatcher = testDispatcher,
            audioFocusController = com.example.services.NoOpSpeechAudioFocusController
        )
        var lastListener: WebSocketListener? = null
        val socket = object : WebSocket {
            override fun request(): Request = Request.Builder().url("https://api.elevenlabs.io").build()
            override fun queueSize(): Long = 0L
            override fun send(text: String): Boolean = true
            override fun send(bytes: ByteString): Boolean = true
            override fun close(code: Int, reason: String?): Boolean = true
            override fun cancel() = Unit
        }
        val capture = object : PcmAudioCapture {
            override val isInitialized: Boolean = true
            override val isRecording: Boolean = false
            override fun startRecording() = Unit
            override fun read(buffer: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int = -1
            override fun stopAndRelease() = Unit
        }
        val gateway = object : SttTokenGateway {
            override fun isValidGatewayUrl(rawUrl: String): Boolean = true
            override suspend fun fetchElevenLabsSttToken(gatewayUrl: String, languageTag: String): GatewayResult<SttTokenPayload> =
                GatewayResult.Success(SttTokenPayload("tok", "wss://api.elevenlabs.io/v1/speech-to-text/realtime?token=tok", Long.MAX_VALUE))
            override fun openWebSocket(url: String, listener: WebSocketListener): WebSocket {
                lastListener = listener
                return socket
            }
        }
        val hybrid = HybridSpeechService(
            nativeFallback = wrappedNative,
            tokenGateway = gateway,
            audioCaptureFactory = { capture },
            mainDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            audioFocusController = hybridFocus
        )

        hybrid.startListening(SttProviderMode.ANDROID_NATIVE, "https://gw.example.com", "en-US") {}
        advanceUntilIdle()
        assertEquals(listOf(SpeechFocusTarget.SYSTEM_SPEECH_RECOGNIZER), hybridFocus.requestedTargets)
        hybrid.cancel()

        hybrid.startListening(SttProviderMode.AUTO, "https://gw.example.com", "en-US") {}
        advanceUntilIdle()
        assertEquals(
            listOf(SpeechFocusTarget.SYSTEM_SPEECH_RECOGNIZER, SpeechFocusTarget.IN_PROCESS_AUDIO_CAPTURE),
            hybridFocus.requestedTargets
        )
        assertEquals(0, hybridFocus.prepareExternalCalls)

        lastListener?.onFailure(socket, RuntimeException("drop"), null)
        advanceUntilIdle()
        assertEquals(1, hybridFocus.prepareExternalCalls)

        hybrid.release()
    }

    // -------------------------------------------------------------------------
    // Helpers & Fakes
    // -------------------------------------------------------------------------

    private fun dummyWsResponse(): Response = Response.Builder()
        .request(Request.Builder().url("https://api.elevenlabs.io/v1/speech-to-text/realtime").build())
        .protocol(Protocol.HTTP_1_1)
        .code(101)
        .message("Switching Protocols")
        .build()

    private class H1TrackingDao : ConversationDao {
        private val conversations = MutableStateFlow<List<ConversationEntity>>(emptyList())
        private val messages = MutableStateFlow<List<MessageEntity>>(emptyList())
        val observeCountCalls = AtomicInteger(0)
        val observeConversationsCalls = AtomicInteger(0)
        val observeAllMessagesCalls = AtomicInteger(0)

        @Volatile var lastCountThread: String? = null
        @Volatile var lastMessagesThread: String? = null
        @Volatile var lastAllMessagesThread: String? = null

        fun seedConversation(conv: ConversationEntity, vararg msgs: MessageEntity) {
            conversations.value = conversations.value + conv
            messages.value = messages.value + msgs
        }

        override fun observeConversationCount(ownerUid: String): Flow<Int> {
            observeCountCalls.incrementAndGet()
            return conversations.map { list ->
                lastCountThread = Thread.currentThread().name
                if (ownerUid.isBlank()) 0 else list.count { it.ownerUid == ownerUid }
            }
        }

        override fun observeConversationsWithPreview(ownerUid: String): Flow<List<ConversationWithPreviewRow>> {
            observeConversationsCalls.incrementAndGet()
            return conversations.map { list ->
                val msgSnapshot = messages.value
                list.filter { ownerUid.isNotBlank() && it.ownerUid == ownerUid }
                    .sortedByDescending { it.updatedAt }
                    .map { conv ->
                        val preview = msgSnapshot.filter { it.conversationId == conv.id && it.ownerUid == ownerUid }
                            .maxByOrNull { it.timestamp }?.content
                        ConversationWithPreviewRow(conv.id, conv.title, conv.createdAt, conv.updatedAt, preview, conv.ownerUid)
                    }
            }
        }

        override fun searchConversationsWithPreview(ownerUid: String, query: String): Flow<List<ConversationWithPreviewRow>> =
            observeConversationsWithPreview(ownerUid)

        override fun observeMessages(ownerUid: String, conversationId: String): Flow<List<MessageEntity>> =
            messages.map { list ->
                lastMessagesThread = Thread.currentThread().name
                list.filter { ownerUid.isNotBlank() && it.ownerUid == ownerUid && it.conversationId == conversationId }
            }

        override fun observeAllMessages(ownerUid: String): Flow<List<MessageEntity>> {
            observeAllMessagesCalls.incrementAndGet()
            return messages.map { list ->
                lastAllMessagesThread = Thread.currentThread().name
                list.filter { ownerUid.isNotBlank() && it.ownerUid == ownerUid }
            }
        }

        override suspend fun getBackupEstimateRow(ownerUid: String): BackupEstimateRow = BackupEstimateRow()
        override suspend fun getAllConversationsOnce(ownerUid: String): List<ConversationEntity> =
            if (ownerUid.isBlank()) emptyList() else conversations.value.filter { it.ownerUid == ownerUid }
        override suspend fun getConversationForOwnerOnce(ownerUid: String, conversationId: String): ConversationEntity? =
            if (ownerUid.isBlank()) null else conversations.value.firstOrNull { it.id == conversationId && it.ownerUid == ownerUid }
        override suspend fun getConversationOwner(conversationId: String): String? =
            conversations.value.firstOrNull { it.id == conversationId }?.ownerUid
        override suspend fun getMessageOwner(messageId: String): String? =
            messages.value.firstOrNull { it.id == messageId }?.ownerUid
        override suspend fun getAllMessagesOnce(ownerUid: String): List<MessageEntity> =
            if (ownerUid.isBlank()) emptyList() else messages.value.filter { it.ownerUid == ownerUid }
        override suspend fun getMessagesOnce(ownerUid: String, conversationId: String): List<MessageEntity> =
            if (ownerUid.isBlank()) emptyList() else messages.value.filter { it.ownerUid == ownerUid && it.conversationId == conversationId }
        override suspend fun getRecentMessagesDescOnce(ownerUid: String, conversationId: String, limit: Int): List<MessageEntity> =
            if (ownerUid.isBlank() || limit <= 0) emptyList()
            else messages.value
                .filter { it.ownerUid == ownerUid && it.conversationId == conversationId }
                .asReversed()
                .sortedByDescending { it.timestamp }
                .take(limit)
        override suspend fun getAllConversationsForEncryptionMigrationOnce(): List<ConversationEntity> = emptyList()
        override suspend fun getAllMessagesForEncryptionMigrationOnce(): List<MessageEntity> = emptyList()
        override suspend fun upsertConversation(conversation: ConversationEntity) {
            conversations.value = conversations.value.filterNot { it.id == conversation.id } + conversation
        }
        override suspend fun upsertConversations(conversations: List<ConversationEntity>) {
            conversations.forEach { c -> this.conversations.value = this.conversations.value.filterNot { it.id == c.id } + c }
        }
        override suspend fun insertMessage(message: MessageEntity) {
            messages.value = messages.value + message
        }
        override suspend fun insertMessages(messages: List<MessageEntity>) {
            this.messages.value = this.messages.value + messages
        }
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

    private class FakeSpeechAudioFocusController : SpeechAudioFocusController {
        var allowGrant = true
        var requestCount = 0
        var abandonCount = 0
        var prepareExternalCalls = 0
        val requestedTargets = mutableListOf<SpeechFocusTarget>()
        var isCurrentlyFocused = false
        private var lossCallback: (() -> Unit)? = null

        override fun requestFocus(target: SpeechFocusTarget, onFocusLost: () -> Unit): Boolean {
            requestedTargets += target
            return requestFocus(onFocusLost)
        }

        override fun prepareForExternalRecognizer() {
            prepareExternalCalls++
        }

        override fun requestFocus(onFocusLost: () -> Unit): Boolean {
            requestCount++
            return if (allowGrant) {
                isCurrentlyFocused = true
                lossCallback = onFocusLost
                true
            } else {
                isCurrentlyFocused = false
                lossCallback = null
                false
            }
        }

        override fun abandonFocus() {
            if (isCurrentlyFocused) {
                isCurrentlyFocused = false
                lossCallback = null
                abandonCount++
            }
        }

        fun simulateFocusLoss() {
            if (isCurrentlyFocused) {
                isCurrentlyFocused = false
                val cb = lossCallback
                lossCallback = null
                cb?.invoke()
            }
        }
    }

    private class FakeSpeechRecognizerAdapter : SpeechRecognizerAdapter {
        var lastListener: RecognitionListener? = null
        var startCalls = 0
        var cancelCalls = 0
        override fun setRecognitionListener(listener: RecognitionListener) { lastListener = listener }
        override fun startListening(recognizerIntent: Intent) { startCalls++ }
        override fun startListeningForLanguage(languageTag: String) { startCalls++ }
        override fun stopListening() = Unit
        override fun cancel() { cancelCalls++ }
        override fun destroy() = Unit
    }

    private class Batch2FakeSpeechService : SpeechService {
        private val _state = MutableStateFlow(SpeechState(isListening = true, hasRealAudioLevels = true))
        override val state: StateFlow<SpeechState> = _state.asStateFlow()
        fun emitRms(value: Float) {
            _state.value = _state.value.copy(rmsNormalized = value, hasRealAudioLevels = true)
        }
        override fun isRecognitionAvailable(): Boolean = true
        override fun startListening(providerMode: SttProviderMode, gatewayUrl: String, languageTag: String, onFinalResult: (String) -> Unit) = Unit
        override fun stopListening() = Unit
        override fun cancel() = Unit
        override fun clearError() = Unit
        override fun release() = Unit
    }

    private class Batch2FakeVoiceSampleSource : VoiceSampleSource {
        private val _rec = MutableStateFlow(VoiceSampleRecordingState())
        override val recordingState: StateFlow<VoiceSampleRecordingState> = _rec.asStateFlow()
        private val _play = MutableStateFlow(SamplePlaybackState())
        override val samplePlaybackState: StateFlow<SamplePlaybackState> = _play.asStateFlow()
        private val _events = MutableSharedFlow<VoiceSampleEvent>()
        override val events: SharedFlow<VoiceSampleEvent> = _events.asSharedFlow()

        fun setRecording(isRecording: Boolean, elapsedMs: Long) {
            _rec.value = VoiceSampleRecordingState(isRecording = isRecording, elapsedMs = elapsedMs)
        }

        override suspend fun startRecording(): Result<Unit> = Result.success(Unit)
        override suspend fun stopRecording(): Result<StagedVoiceSample> = Result.failure(IllegalStateException("unused"))
        override suspend fun cancelRecording() = Unit
        override suspend fun stagePickedAudio(uri: Uri): Result<StagedVoiceSample> = Result.failure(IllegalStateException("unused"))
        override fun startSamplePlayback(file: File) = Unit
        override fun stopSamplePlayback() = Unit
        override fun deleteSampleFile(file: File?) = Unit
        override fun clearAllTempSamples() = Unit
        override fun release() = Unit
    }

    private class Batch2FakeVoiceOutputService : VoiceOutputService {
        override val outputState: StateFlow<VoiceOutputState> = MutableStateFlow(VoiceOutputState()).asStateFlow()
        override fun speak(text: String, providerMode: TtsProviderMode, gatewayUrl: String, languageTag: String, speechRate: Float, messageId: String?, voiceId: String, userId: String) = Unit
        override fun repeat(providerMode: TtsProviderMode, gatewayUrl: String, languageTag: String, speechRate: Float, messageId: String?, voiceId: String, userId: String) = Unit
        override fun stop() = Unit
        override fun clearNotice() = Unit
        override fun release() = Unit
    }

    private class Batch2FakeAssistantService : AssistantService {
        override suspend fun sendMessage(userMessage: String, history: List<ChatMessage>, preferredMode: InteractionMode, language: MobLanguage): AssistantResponse =
            AssistantResponse("Ok", InteractionMode.CONVERSATION, null)
    }

    private class Batch2AuthProvider(uid: String) : AuthSessionProvider {
        override val authState: StateFlow<MobAuthState> = MutableStateFlow(
            MobAuthState(
                user = AuthenticatedUser(uid = uid, email = "$uid@example.com", displayName = uid),
                isConfigured = true
            )
        ).asStateFlow()
        override suspend fun attemptSilentSignIn() = Unit
        override suspend fun signInWithGoogle(activityContext: Context?) = Unit
        override suspend fun refreshSessionIfNeeded() = Unit
        override suspend fun getIdToken(forceRefresh: Boolean): String? = "token"
        override suspend fun signOut() = Unit
        override fun clearError() = Unit
        override fun release() = Unit
    }

    private class Batch2PrefsStore : PreferencesStore {
        private val flow = MutableStateFlow(UserPreferences())
        override val preferencesFlow: Flow<UserPreferences> = flow
        override val customVoicesFlow: Flow<List<VoiceProfile>> = flowOf(emptyList())
        override suspend fun setActiveVoiceUser(uid: String?) = Unit
        override suspend fun setSelectedVoice(voiceId: String, voiceName: String) = Unit
        override suspend fun clearSelectedVoice() = Unit
        override suspend fun saveCustomVoiceProfile(voice: VoiceProfile) = Unit
        override suspend fun removeCustomVoiceProfile(voiceId: String) = Unit
        override suspend fun setUserName(name: String) = Unit
        override suspend fun setPreferredMode(mode: InteractionMode) = Unit
        override suspend fun setTtsEnabled(enabled: Boolean) = Unit
        override suspend fun setSttProvider(provider: SttProviderMode) = Unit
        override suspend fun setTtsProvider(provider: TtsProviderMode) = Unit
        override suspend fun setSpeechRate(rate: SpeechRateOption) = Unit
        override suspend fun setVoiceGatewayUrl(url: String) = Unit
        override suspend fun setLanguage(language: MobLanguage) = Unit
        override suspend fun setNotificationsEnabled(enabled: Boolean) = Unit
        override suspend fun setTextScale(scale: TextScaleOption) = Unit
        override suspend fun setHighContrastBorders(enabled: Boolean) = Unit
        override suspend fun setHapticsEnabled(enabled: Boolean) = Unit
        override suspend fun setSaveHistoryLocally(enabled: Boolean) = Unit
        override suspend fun setCloudAiConsent(enabled: Boolean) = Unit
        override suspend fun setCloudVoiceConsent(enabled: Boolean) = Unit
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
