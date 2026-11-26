package com.example

import com.example.services.GatewayResult
import com.example.services.HybridSpeechService
import com.example.services.NativeSpeechDelegate
import com.example.services.PcmAudioCapture
import com.example.services.PcmAudioCaptureFactory
import com.example.services.SpeechState
import com.example.services.SttTokenGateway
import com.example.services.SttTokenPayload
import com.example.model.SttProviderMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.Request
import okhttp3.Response
import okhttp3.Protocol
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class HybridSpeechServiceTest {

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
    fun `invalid or non-https gateway url uses native fallback and informs user`() = runTest(testDispatcher) {
        val native = RecordingNativeSpeechDelegate()
        val gateway = FakeSttTokenGateway(validUrl = false)
        val service = HybridSpeechService(
            nativeFallback = native,
            tokenGateway = gateway,
            audioCaptureFactory = PcmAudioCaptureFactory { FakePcmAudioCapture() },
            mainDispatcher = testDispatcher,
            ioDispatcher = testDispatcher
        )

        service.startListening(
            providerMode = SttProviderMode.AUTO,
            gatewayUrl = "http://insecure.example.com",
            languageTag = "en-US"
        ) {}
        advanceUntilIdle()

        assertEquals(1, native.startCalls)
        assertEquals("", native.lastPrefix)
        assertNotNull(native.lastNotice)
        assertTrue(native.lastNotice!!.contains("HTTPS", ignoreCase = true))
        assertEquals(0, gateway.tokenFetchCalls)

        service.release()
    }

    @Test
    fun `blank gateway url uses native fallback quietly without warning notice`() = runTest(testDispatcher) {
        val native = RecordingNativeSpeechDelegate()
        val gateway = FakeSttTokenGateway(validUrl = false)
        val service = HybridSpeechService(
            nativeFallback = native,
            tokenGateway = gateway,
            audioCaptureFactory = PcmAudioCaptureFactory { FakePcmAudioCapture() },
            mainDispatcher = testDispatcher,
            ioDispatcher = testDispatcher
        )

        service.startListening(
            providerMode = SttProviderMode.AUTO,
            gatewayUrl = "",
            languageTag = "en-US"
        ) {}
        advanceUntilIdle()

        assertEquals(1, native.startCalls)
        assertNull(native.lastNotice)

        service.release()
    }

    @Test
    fun `concurrent transcript frames produce deterministic merged transcript without races`() = runTest(testDispatcher) {
        val native = RecordingNativeSpeechDelegate()
        val capture = FakePcmAudioCapture(maxReadsBeforeBlock = 2)
        val fakeSocket = FakeWebSocket()
        val gateway = FakeSttTokenGateway(validUrl = true, socket = fakeSocket)

        val service = HybridSpeechService(
            nativeFallback = native,
            tokenGateway = gateway,
            audioCaptureFactory = PcmAudioCaptureFactory { capture },
            mainDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            commitWaitTimeoutMs = 200L
        )

        val results = mutableListOf<String>()
        service.startListening(
            providerMode = SttProviderMode.AUTO,
            gatewayUrl = "https://gw.example.com",
            languageTag = "en-US"
        ) { results.add(it) }
        advanceUntilIdle()

        val listener = requireNotNull(gateway.lastListener)
        listener.onOpen(fakeSocket, dummyResponse())

        val threadCount = 4
        val startGate = CountDownLatch(1)
        val doneLatch = CountDownLatch(threadCount)
        repeat(threadCount) { idx ->
            Thread {
                startGate.await(2, TimeUnit.SECONDS)
                listener.onMessage(
                    fakeSocket,
                    """{"message_type":"partial_transcript","text":"draft_$idx"}"""
                )
                listener.onMessage(
                    fakeSocket,
                    """{"message_type":"committed_transcript","text":"seg_$idx"}"""
                )
                doneLatch.countDown()
            }.start()
        }
        startGate.countDown()
        assertTrue(doneLatch.await(3, TimeUnit.SECONDS))

        service.stopListening()
        listener.onMessage(
            fakeSocket,
            """{"message_type":"committed_transcript","text":"final_end"}"""
        )
        advanceUntilIdle()

        assertEquals(1, results.size)
        val finalTranscript = results.single()
        repeat(threadCount) { idx ->
            assertTrue("Missing seg_$idx in $finalTranscript", finalTranscript.contains("seg_$idx"))
        }
        assertTrue(finalTranscript.endsWith("final_end"))
        assertEquals(1, capture.stopAndReleaseCount.get())

        service.release()
    }

    @Test
    fun `failed ws send stops AudioRecord releases resources once preserves committed text and switches to native`() = runTest(testDispatcher) {
        val events = mutableListOf<String>()
        val native = RecordingNativeSpeechDelegate(onStart = { events.add("native_start") })
        val capture = FakePcmAudioCapture(
            maxReadsBeforeBlock = 5,
            onStopAndRelease = { events.add("capture_released") }
        )
        val fakeSocket = FakeWebSocket(failNextChunkSend = true)
        val gateway = FakeSttTokenGateway(validUrl = true, socket = fakeSocket)

        val service = HybridSpeechService(
            nativeFallback = native,
            tokenGateway = gateway,
            audioCaptureFactory = PcmAudioCaptureFactory { capture },
            mainDispatcher = testDispatcher,
            ioDispatcher = testDispatcher
        )

        val finalResults = mutableListOf<String>()
        service.startListening(
            providerMode = SttProviderMode.AUTO,
            gatewayUrl = "https://gw.example.com",
            languageTag = "en-US"
        ) { finalResults.add(it) }
        advanceUntilIdle()

        val listener = requireNotNull(gateway.lastListener)
        listener.onMessage(fakeSocket, """{"message_type":"committed_transcript","text":"Call Rahul"}""")
        listener.onOpen(fakeSocket, dummyResponse())
        advanceUntilIdle()

        assertEquals(1, capture.stopAndReleaseCount.get())
        assertTrue("capture_released must happen strictly before native_start", events.indexOf("capture_released") < events.indexOf("native_start"))
        assertEquals(1, native.startCalls)
        assertEquals("Call Rahul", native.lastPrefix)
        assertNotNull(native.lastNotice)
        assertEquals(1, fakeSocket.closeCount.get())
        assertTrue(finalResults.isEmpty())

        service.release()
    }

    @Test
    fun `unexpected websocket failure and error frame trigger single fallback and preserve committed segments`() = runTest(testDispatcher) {
        val native = RecordingNativeSpeechDelegate()
        val capture = FakePcmAudioCapture(maxReadsBeforeBlock = 0)
        val fakeSocket = FakeWebSocket()
        val gateway = FakeSttTokenGateway(validUrl = true, socket = fakeSocket)

        val service = HybridSpeechService(
            nativeFallback = native,
            tokenGateway = gateway,
            audioCaptureFactory = PcmAudioCaptureFactory { capture },
            mainDispatcher = testDispatcher,
            ioDispatcher = testDispatcher
        )

        service.startListening(
            providerMode = SttProviderMode.AUTO,
            gatewayUrl = "https://gw.example.com",
            languageTag = "en-US"
        ) {}
        advanceUntilIdle()

        val listener = requireNotNull(gateway.lastListener)
        listener.onOpen(fakeSocket, dummyResponse())
        advanceUntilIdle()

        listener.onMessage(fakeSocket, """{"message_type":"committed_transcript","text":"Remind me"}""")
        // Concurrent error frame + onFailure + onClosed must clean up & start native strictly ONCE
        listener.onMessage(fakeSocket, """{"message_type":"quota_exceeded","error":"quota"}""")
        listener.onFailure(fakeSocket, RuntimeException("reset"), null)
        listener.onClosed(fakeSocket, 1006, "abnormal")
        advanceUntilIdle()

        assertEquals(1, capture.stopAndReleaseCount.get())
        assertEquals(1, native.startCalls)
        assertEquals("Remind me", native.lastPrefix)
        assertNotNull(native.lastNotice)

        service.release()
    }

    @Test
    fun `unexpected websocket closure stops AudioRecord and falls back with preserved transcript`() = runTest(testDispatcher) {
        val native = RecordingNativeSpeechDelegate()
        val capture = FakePcmAudioCapture(maxReadsBeforeBlock = 0)
        val fakeSocket = FakeWebSocket()
        val gateway = FakeSttTokenGateway(validUrl = true, socket = fakeSocket)

        val service = HybridSpeechService(
            nativeFallback = native,
            tokenGateway = gateway,
            audioCaptureFactory = PcmAudioCaptureFactory { capture },
            mainDispatcher = testDispatcher,
            ioDispatcher = testDispatcher
        )

        service.startListening(
            providerMode = SttProviderMode.AUTO,
            gatewayUrl = "https://gw.example.com",
            languageTag = "en-US"
        ) {}
        advanceUntilIdle()

        val listener = requireNotNull(gateway.lastListener)
        listener.onOpen(fakeSocket, dummyResponse())
        advanceUntilIdle()

        listener.onMessage(fakeSocket, """{"message_type":"committed_transcript","text":"Set alarm"}""")
        listener.onClosed(fakeSocket, 1001, "Server going away")
        advanceUntilIdle()

        assertEquals(1, capture.stopAndReleaseCount.get())
        assertEquals(1, native.startCalls)
        assertEquals("Set alarm", native.lastPrefix)
        assertTrue(native.lastNotice?.contains("closed", ignoreCase = true) == true)

        service.release()
    }

    @Test
    fun `stopListening sends commit waits for final committed transcript and fires callback once`() = runTest(testDispatcher) {
        val native = RecordingNativeSpeechDelegate()
        val capture = FakePcmAudioCapture(maxReadsBeforeBlock = 0)
        val fakeSocket = FakeWebSocket()
        val gateway = FakeSttTokenGateway(validUrl = true, socket = fakeSocket)

        val service = HybridSpeechService(
            nativeFallback = native,
            tokenGateway = gateway,
            audioCaptureFactory = PcmAudioCaptureFactory { capture },
            mainDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            commitWaitTimeoutMs = 1_000L
        )

        val delivered = mutableListOf<String>()
        service.startListening(
            providerMode = SttProviderMode.AUTO,
            gatewayUrl = "https://gw.example.com",
            languageTag = "en-US"
        ) { delivered.add(it) }
        advanceUntilIdle()

        val listener = requireNotNull(gateway.lastListener)
        listener.onOpen(fakeSocket, dummyResponse())
        advanceUntilIdle()
        listener.onMessage(fakeSocket, """{"message_type":"committed_transcript","text":"Hello"}""")

        service.stopListening()
        // Repeated stopListening calls must not duplicate commit or callback
        service.stopListening()
        advanceTimeBy(100L)

        assertEquals(1, capture.stopAndReleaseCount.get())
        assertTrue(fakeSocket.sentMessages.any { it.contains("\"commit\":true") })
        assertTrue("Callback should wait for committed transcript before timeout", delivered.isEmpty())

        listener.onMessage(fakeSocket, """{"message_type":"committed_transcript","text":"MOB"}""")
        advanceUntilIdle()

        assertEquals(listOf("Hello MOB"), delivered)
        assertEquals(1, fakeSocket.closeCount.get())

        service.release()
    }

    @Test
    fun `stopListening respects bounded timeout when server never replies to commit`() = runTest(testDispatcher) {
        val native = RecordingNativeSpeechDelegate()
        val capture = FakePcmAudioCapture(maxReadsBeforeBlock = 0)
        val fakeSocket = FakeWebSocket()
        val gateway = FakeSttTokenGateway(validUrl = true, socket = fakeSocket)

        val service = HybridSpeechService(
            nativeFallback = native,
            tokenGateway = gateway,
            audioCaptureFactory = PcmAudioCaptureFactory { capture },
            mainDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            commitWaitTimeoutMs = 250L
        )

        val delivered = mutableListOf<String>()
        service.startListening(
            providerMode = SttProviderMode.AUTO,
            gatewayUrl = "https://gw.example.com",
            languageTag = "en-US"
        ) { delivered.add(it) }
        advanceUntilIdle()

        val listener = requireNotNull(gateway.lastListener)
        listener.onOpen(fakeSocket, dummyResponse())
        advanceUntilIdle()
        listener.onMessage(fakeSocket, """{"message_type":"partial_transcript","text":"Book a cab"}""")

        service.stopListening()
        advanceTimeBy(300L)
        advanceUntilIdle()

        assertEquals(listOf("Book a cab"), delivered)
        assertEquals(1, fakeSocket.closeCount.get())
        assertEquals(1, capture.stopAndReleaseCount.get())

        service.release()
    }

    @Test
    fun `nested timestamps words escaped quotes and malformed frames do not corrupt transcript`() = runTest(testDispatcher) {
        val native = RecordingNativeSpeechDelegate()
        val capture = FakePcmAudioCapture(maxReadsBeforeBlock = 0)
        val fakeSocket = FakeWebSocket()
        val gateway = FakeSttTokenGateway(validUrl = true, socket = fakeSocket)

        val service = HybridSpeechService(
            nativeFallback = native,
            tokenGateway = gateway,
            audioCaptureFactory = PcmAudioCaptureFactory { capture },
            mainDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            commitWaitTimeoutMs = 200L
        )

        val delivered = mutableListOf<String>()
        service.startListening(
            providerMode = SttProviderMode.AUTO,
            gatewayUrl = "https://gw.example.com",
            languageTag = "en-US"
        ) { delivered.add(it) }
        advanceUntilIdle()

        val listener = requireNotNull(gateway.lastListener)
        listener.onOpen(fakeSocket, dummyResponse())
        advanceUntilIdle()

        listener.onMessage(fakeSocket, "not-valid-json")
        listener.onMessage(
            fakeSocket,
            """{"message_type":"committed_transcript_with_timestamps","words":[{"text":"wrong","start":0.0}],"text":"Say \"hi\""}"""
        )

        service.stopListening()
        listener.onMessage(
            fakeSocket,
            """{"message_type":"committed_transcript","text":"please"}"""
        )
        advanceUntilIdle()

        assertEquals(listOf("""Say "hi" please"""), delivered)
        assertEquals(0, native.startCalls)

        service.release()
    }

    @Test
    fun `cancelAndAwaitRelease waits for off-Main AudioRecord release before subsequent capture starts`() {
        val mainExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "hybrid-teardown-test-main").apply { isDaemon = true }
        }
        val ioExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "hybrid-teardown-test-io").apply { isDaemon = true }
        }
        val localMainDispatcher = mainExecutor.asCoroutineDispatcher()
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        Dispatchers.setMain(localMainDispatcher)
        try {
            kotlinx.coroutines.runBlocking {
                val events = java.util.Collections.synchronizedList(mutableListOf<String>())
                val releaseGate = CountDownLatch(1)
                val releaseStarted = CountDownLatch(1)
                val socket = FakeWebSocket()
                val firstCapture = object : PcmAudioCapture {
                    override val isInitialized: Boolean = true
                    override val isRecording: Boolean = true
                    override fun startRecording() = Unit
                    override fun read(buffer: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int = -1
                    override fun stopAndRelease() {
                        events.add("first_release_started")
                        releaseStarted.countDown()
                        releaseGate.await(2, TimeUnit.SECONDS)
                        events.add("first_release_finished")
                    }
                }
                val native = RecordingNativeSpeechDelegate()
                val gateway = FakeSttTokenGateway(validUrl = true, socket = socket)
                val service = HybridSpeechService(
                    nativeFallback = native,
                    tokenGateway = gateway,
                    audioCaptureFactory = PcmAudioCaptureFactory {
                        events.add("capture_created")
                        firstCapture
                    },
                    mainDispatcher = localMainDispatcher,
                    ioDispatcher = ioDispatcher
                )

                service.startListening(SttProviderMode.AUTO, "https://gw.example.com", "en-US") {}
                var attempts = 0
                while (gateway.lastListener == null && attempts < 100) {
                    kotlinx.coroutines.delay(20L)
                    attempts++
                }
                val listener = requireNotNull(gateway.lastListener)
                listener.onOpen(socket, dummyResponse())
                kotlinx.coroutines.delay(50L)

                val awaitDone = java.util.concurrent.atomic.AtomicBoolean(false)
                val awaitJob = CoroutineScope(localMainDispatcher).launch {
                    service.cancelAndAwaitRelease()
                    awaitDone.set(true)
                    events.add("await_release_returned")
                }

                assertTrue(releaseStarted.await(2, TimeUnit.SECONDS))
                kotlinx.coroutines.delay(40L)
                assertFalse("cancelAndAwaitRelease must suspend until AudioRecord.stopAndRelease finishes", awaitDone.get())

                releaseGate.countDown()
                kotlinx.coroutines.withTimeout(2_000L) {
                    while (!awaitDone.get()) {
                        kotlinx.coroutines.delay(10L)
                    }
                }
                awaitJob.join()

                val releaseFinishIdx = events.indexOf("first_release_finished")
                val awaitReturnIdx = events.indexOf("await_release_returned")
                assertTrue("Expected release to complete before cancelAndAwaitRelease returns: $events", releaseFinishIdx in 0 until awaitReturnIdx)

                service.release()
            }
        } finally {
            Dispatchers.setMain(testDispatcher)
            mainExecutor.shutdownNow()
            ioExecutor.shutdownNow()
        }
    }

    private fun dummyResponse(): Response = Response.Builder()
        .request(Request.Builder().url("https://api.elevenlabs.io/v1/speech-to-text/realtime").build())
        .protocol(Protocol.HTTP_1_1)
        .code(101)
        .message("Switching Protocols")
        .build()

    private class RecordingNativeSpeechDelegate(
        private val onStart: () -> Unit = {}
    ) : NativeSpeechDelegate {
        private val _state = MutableStateFlow(SpeechState(isAvailable = true))
        override val state: StateFlow<SpeechState> = _state.asStateFlow()

        var startCalls = 0
        var lastPrefix: String? = null
        var lastNotice: String? = null

        override fun isRecognitionAvailable(): Boolean = true

        override fun startWithPreservedPrefix(
            languageTag: String,
            prefix: String,
            notice: String?,
            onFinalResult: (String) -> Unit
        ) {
            onStart()
            startCalls++
            lastPrefix = prefix
            lastNotice = notice
            _state.value = SpeechState(
                isAvailable = true,
                isListening = true,
                partialText = prefix,
                activeEngineLabel = "Android SpeechRecognizer",
                statusNotice = notice
            )
        }

        override fun stopListening() {
            _state.value = _state.value.copy(isListening = false)
        }

        override fun cancel() {
            _state.value = _state.value.copy(isListening = false, partialText = "", statusNotice = null)
        }

        override fun clearError() {
            _state.value = _state.value.copy(errorMessage = null, statusNotice = null)
        }

        override fun release() = Unit
    }

    private class FakeSttTokenGateway(
        private val validUrl: Boolean,
        private val socket: WebSocket = FakeWebSocket()
    ) : SttTokenGateway {
        var tokenFetchCalls = 0
        var lastListener: WebSocketListener? = null

        override fun isValidGatewayUrl(rawUrl: String): Boolean = validUrl

        override suspend fun fetchElevenLabsSttToken(
            gatewayUrl: String,
            languageTag: String
        ): GatewayResult<SttTokenPayload> {
            tokenFetchCalls++
            return GatewayResult.Success(
                SttTokenPayload(
                    token = "ephemeral-token",
                    wsUrl = "wss://api.elevenlabs.io/v1/speech-to-text/realtime?token=ephemeral-token",
                    expiresAtMs = System.currentTimeMillis() + 60_000L
                )
            )
        }

        override fun openWebSocket(url: String, listener: WebSocketListener): WebSocket {
            lastListener = listener
            return socket
        }
    }

    private class FakePcmAudioCapture(
        private var maxReadsBeforeBlock: Int = 0,
        private val onStopAndRelease: () -> Unit = {}
    ) : PcmAudioCapture {
        @Volatile
        private var recording = false
        @Volatile
        private var released = false
        val stopAndReleaseCount = AtomicInteger(0)

        override val isInitialized: Boolean = true
        override val isRecording: Boolean get() = recording && !released

        override fun startRecording() {
            if (!released) recording = true
        }

        override fun read(buffer: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int {
            if (released || !recording || maxReadsBeforeBlock <= 0) return -1
            maxReadsBeforeBlock--
            val sampleCount = minOf(320, sizeInShorts)
            for (i in 0 until sampleCount) {
                buffer[offsetInShorts + i] = 4000
            }
            return sampleCount
        }

        override fun stopAndRelease() {
            if (!released) {
                released = true
                recording = false
                stopAndReleaseCount.incrementAndGet()
                onStopAndRelease()
            }
        }
    }

    private class FakeWebSocket(
        private val failNextChunkSend: Boolean = false
    ) : WebSocket {
        val sentMessages = mutableListOf<String>()
        val closeCount = AtomicInteger(0)

        override fun request(): Request = Request.Builder().url("https://api.elevenlabs.io").build()
        override fun queueSize(): Long = 0L

        override fun send(text: String): Boolean {
            synchronized(sentMessages) {
                sentMessages.add(text)
            }
            if (failNextChunkSend && text.contains("\"commit\":false")) {
                return false
            }
            return true
        }

        override fun send(bytes: ByteString): Boolean = !failNextChunkSend

        override fun close(code: Int, reason: String?): Boolean {
            closeCount.incrementAndGet()
            return true
        }

        override fun cancel() {
            closeCount.incrementAndGet()
        }
    }
}
