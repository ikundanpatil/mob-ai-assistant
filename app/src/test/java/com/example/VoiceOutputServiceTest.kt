package com.example

import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.example.model.TtsProviderMode
import com.example.model.VoiceProfile
import com.example.services.AndroidTtsService
import com.example.services.AudioFilePlayer
import com.example.services.AudioFilePlayerFactory
import com.example.services.GatewayResult
import com.example.services.HybridVoiceOutputService
import com.example.services.NativeVoiceDelegate
import com.example.services.PlaybackAudioFocusController
import com.example.services.TextToSpeechEngine
import com.example.services.TextToSpeechEngineFactory
import com.example.services.TtsGatewayDelegate
import com.example.services.VoiceOutputState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceOutputServiceTest {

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
    fun `cache is invalidated after cloud fallback so repeat never replays older message audio`() = runTest(testDispatcher) {
        val cacheDir = tempFolder.newFolder("tts_cache_1")
        val native = FakeNativeVoiceDelegate()
        val gateway = FakeTtsGatewayDelegate()
        val playerFactory = RecordingAudioFilePlayerFactory()
        val service = HybridVoiceOutputService(
            cacheDir = cacheDir,
            nativeFallback = native,
            ttsGateway = gateway,
            audioPlayerFactory = playerFactory,
            mainDispatcher = testDispatcher
        )

        // 1. Message A succeeds from cloud and creates cached MP3
        service.speak("Message A", TtsProviderMode.ELEVENLABS, "https://gw.example.com", "en-US", 0.95f)
        advanceUntilIdle()
        assertEquals(1, gateway.streamCalls)
        assertEquals(1, playerFactory.createdPlayers.size)
        val firstFile = playerFactory.createdPlayers.first().lastFile!!
        assertTrue(firstFile.exists())
        playerFactory.createdPlayers.first().triggerPrepared()

        // 2. Message B fails on cloud -> falls back to native & must invalidate Message A cache
        gateway.failNextWith = GatewayResult.Unavailable("Gateway down")
        service.speak("Message B", TtsProviderMode.ELEVENLABS, "https://gw.example.com", "en-US", 0.95f)
        advanceUntilIdle()
        assertFalse("Old MP3 cache for Message A must be deleted on fallback", firstFile.exists())
        assertEquals(listOf("Message B"), native.spokenTexts)

        // 3. Repeat must try/speak Message B (falling back to native), never replaying Message A's MP3
        gateway.failNextWith = GatewayResult.Unavailable("Gateway down")
        service.repeat(TtsProviderMode.ELEVENLABS, "https://gw.example.com", "en-US", 0.95f)
        advanceUntilIdle()
        assertEquals(1, playerFactory.createdPlayers.size)
        assertEquals(listOf("Message B", "Message B"), native.spokenTexts)

        service.release()
    }

    @Test
    fun `repeat after stop reuses matching cache while changing language or speed regenerates audio`() = runTest(testDispatcher) {
        val cacheDir = tempFolder.newFolder("tts_cache_2")
        val native = FakeNativeVoiceDelegate()
        val gateway = FakeTtsGatewayDelegate()
        val playerFactory = RecordingAudioFilePlayerFactory()
        val service = HybridVoiceOutputService(
            cacheDir = cacheDir,
            nativeFallback = native,
            ttsGateway = gateway,
            audioPlayerFactory = playerFactory,
            mainDispatcher = testDispatcher
        )

        service.speak("Take medicine", TtsProviderMode.FISH_AUDIO, "https://gw.example.com", "en-US", 0.95f)
        advanceUntilIdle()
        playerFactory.createdPlayers[0].triggerPrepared()
        assertEquals(1, gateway.streamCalls)
        assertTrue(service.outputState.value.isSpeaking)

        // Stop halts playback immediately, keeps valid cache for matching Repeat
        service.stop()
        assertFalse(service.outputState.value.isSpeaking)
        assertTrue(playerFactory.createdPlayers[0].released)

        // Matching language & speed -> reuses cached MP3 (streamCalls stays 1)
        service.repeat(TtsProviderMode.FISH_AUDIO, "https://gw.example.com", "en-US", 0.95f)
        advanceUntilIdle()
        assertEquals(1, gateway.streamCalls)
        assertEquals(2, playerFactory.createdPlayers.size)
        playerFactory.createdPlayers[1].triggerPrepared()

        // Language changed -> must invalidate cache and fetch new audio
        service.repeat(TtsProviderMode.FISH_AUDIO, "https://gw.example.com", "hi-IN", 0.95f)
        advanceUntilIdle()
        assertEquals(2, gateway.streamCalls)
        assertEquals("hi-IN", gateway.lastLanguageTag)
        playerFactory.createdPlayers[2].triggerPrepared()

        // Speed changed -> must invalidate cache and fetch new audio
        service.repeat(TtsProviderMode.FISH_AUDIO, "https://gw.example.com", "hi-IN", 0.82f)
        advanceUntilIdle()
        assertEquals(3, gateway.streamCalls)
        assertEquals(0.82f, gateway.lastSpeechRate, 0.001f)

        service.release()
    }

    @Test
    fun `stale prepared callback after stop or new speak is ignored and does not restart audio`() = runTest(testDispatcher) {
        val cacheDir = tempFolder.newFolder("tts_cache_3")
        val native = FakeNativeVoiceDelegate()
        val gateway = FakeTtsGatewayDelegate()
        val playerFactory = RecordingAudioFilePlayerFactory()
        val service = HybridVoiceOutputService(
            cacheDir = cacheDir,
            nativeFallback = native,
            ttsGateway = gateway,
            audioPlayerFactory = playerFactory,
            mainDispatcher = testDispatcher
        )

        service.speak("First message", TtsProviderMode.ELEVENLABS, "https://gw.example.com", "en-US", 0.95f)
        advanceUntilIdle()
        val firstPlayer = playerFactory.createdPlayers[0]

        // User taps Stop before MediaPlayer.onPrepared fires
        service.stop()
        assertFalse(service.outputState.value.isSpeaking)
        firstPlayer.triggerPrepared(forceInvoke = true)
        assertFalse("Stale onPrepared after stop must not set isSpeaking=true", service.outputState.value.isSpeaking)

        // Pending gateway stream cancelled by new speak must delete stale download
        val firstGate = CompletableDeferred<Unit>()
        gateway.pendingGate = firstGate
        service.speak("Slow download", TtsProviderMode.ELEVENLABS, "https://gw.example.com", "en-US", 0.95f)
        advanceUntilIdle()
        val slowTargetFile = gateway.lastTargetFile!!

        gateway.pendingGate = null
        service.speak("New message", TtsProviderMode.ELEVENLABS, "https://gw.example.com", "en-US", 0.95f)
        firstGate.complete(Unit)
        advanceUntilIdle()

        assertFalse("Cancelled download target file must be deleted", slowTargetFile.exists())
        playerFactory.createdPlayers.last().triggerPrepared()
        assertTrue(service.outputState.value.isSpeaking)

        service.release()
    }

    @Test
    fun `android tts initialization failure surfaces explicit errorMessage`() = runTest(testDispatcher) {
        var initCallback: ((Int, TextToSpeechEngine) -> Unit)? = null
        val engine = FakeTextToSpeechEngine()
        val factory = TextToSpeechEngineFactory { cb ->
            initCallback = cb
            engine
        }

        val nativeTts = AndroidTtsService(factory)
        nativeTts.speak("Pending text")
        initCallback!!.invoke(TextToSpeech.ERROR, engine)

        val state = nativeTts.outputState.value
        assertFalse(state.isSpeaking)
        assertNotNull(state.errorMessage)
        assertTrue(state.errorMessage!!.contains("failed to initialize", ignoreCase = true))

        // Subsequent speak attempts continue reporting the initialization failure instead of hanging
        nativeTts.speak("Another message")
        assertNotNull(nativeTts.outputState.value.errorMessage)
        assertEquals(0, engine.speakCalls)
    }

    @Test
    fun `release removes both active and orphaned tts cache files`() = runTest(testDispatcher) {
        val cacheDir = tempFolder.newFolder("tts_cache_4")
        val legacyFile = File(cacheDir, "mob_tts_playback.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val service = HybridVoiceOutputService(
            cacheDir = cacheDir,
            nativeFallback = FakeNativeVoiceDelegate(),
            ttsGateway = FakeTtsGatewayDelegate(),
            audioPlayerFactory = RecordingAudioFilePlayerFactory(),
            mainDispatcher = testDispatcher
        )
        // Legacy/stale cache files are swept on init
        assertFalse(legacyFile.exists())

        service.speak("Hello", TtsProviderMode.ELEVENLABS, "https://gw.example.com", "en-US", 0.95f)
        advanceUntilIdle()
        val createdFiles = cacheDir.listFiles()?.toList().orEmpty()
        assertEquals(1, createdFiles.size)

        service.release()
        assertTrue(cacheDir.listFiles()?.isEmpty() == true)
    }

    @Test
    fun `speakingMessageId tracks only active message and clears stale message switching cleanly`() = runTest(testDispatcher) {
        val cacheDir = tempFolder.newFolder("tts_cache_5")
        val native = FakeNativeVoiceDelegate()
        val gateway = FakeTtsGatewayDelegate()
        val playerFactory = RecordingAudioFilePlayerFactory()
        val service = HybridVoiceOutputService(
            cacheDir = cacheDir,
            nativeFallback = native,
            ttsGateway = gateway,
            audioPlayerFactory = playerFactory,
            mainDispatcher = testDispatcher
        )

        service.speak(
            text = "First reply",
            providerMode = TtsProviderMode.ELEVENLABS,
            gatewayUrl = "https://gw.example.com",
            languageTag = "en-US",
            speechRate = 0.95f,
            messageId = "msg_1"
        )
        advanceUntilIdle()
        playerFactory.createdPlayers[0].triggerPrepared()
        assertEquals("msg_1", service.outputState.value.speakingMessageId)
        assertEquals("msg_1", service.outputState.value.lastSpokenMessageId)

        // Switching to msg_2 must immediately point speakingMessageId at msg_2, not msg_1
        service.speak(
            text = "Second reply",
            providerMode = TtsProviderMode.ANDROID_NATIVE,
            gatewayUrl = "",
            languageTag = "en-US",
            speechRate = 0.95f,
            messageId = "msg_2"
        )
        advanceUntilIdle()
        assertEquals("msg_2", service.outputState.value.speakingMessageId)
        assertEquals("msg_2", service.outputState.value.lastSpokenMessageId)

        service.stop()
        assertFalse(service.outputState.value.isSpeaking)
        assertEquals(null, service.outputState.value.speakingMessageId)
        assertEquals("msg_2", service.outputState.value.lastSpokenMessageId)

        service.release()
    }

    @Test
    fun `cache is isolated by voiceId and userId and onActiveUserChanged deletes old user audio`() = runTest(testDispatcher) {
        val cacheDir = tempFolder.newFolder("tts_cache_voice_user")
        val native = FakeNativeVoiceDelegate()
        val gateway = FakeTtsGatewayDelegate()
        val playerFactory = RecordingAudioFilePlayerFactory()
        val service = HybridVoiceOutputService(
            cacheDir = cacheDir,
            nativeFallback = native,
            ttsGateway = gateway,
            audioPlayerFactory = playerFactory,
            mainDispatcher = testDispatcher
        )

        // 1. User A with voice_1 synthesizes MP3
        service.speak(
            text = "Hello boss",
            providerMode = TtsProviderMode.ELEVENLABS,
            gatewayUrl = "https://gw.example.com",
            languageTag = "en-US",
            speechRate = 0.95f,
            messageId = "m1",
            voiceId = "voice_1",
            userId = "user_a"
        )
        advanceUntilIdle()
        assertEquals(1, gateway.streamCalls)
        assertEquals("voice_1", gateway.lastVoiceId)
        val userAFile = playerFactory.createdPlayers[0].lastFile!!
        assertTrue(userAFile.exists())
        playerFactory.createdPlayers[0].triggerPrepared()

        // 2. Repeat with SAME userId & voiceId reuses cached file
        service.repeat(
            providerMode = TtsProviderMode.ELEVENLABS,
            gatewayUrl = "https://gw.example.com",
            languageTag = "en-US",
            speechRate = 0.95f,
            messageId = "m1",
            voiceId = "voice_1",
            userId = "user_a"
        )
        advanceUntilIdle()
        assertEquals(1, gateway.streamCalls)
        playerFactory.createdPlayers[1].triggerPrepared()

        // 3. Switching voiceId for User A must miss cache and re-synthesize with voice_2
        service.repeat(
            providerMode = TtsProviderMode.ELEVENLABS,
            gatewayUrl = "https://gw.example.com",
            languageTag = "en-US",
            speechRate = 0.95f,
            messageId = "m1",
            voiceId = "voice_2",
            userId = "user_a"
        )
        advanceUntilIdle()
        assertEquals(2, gateway.streamCalls)
        assertEquals("voice_2", gateway.lastVoiceId)
        val voice2File = playerFactory.createdPlayers[2].lastFile!!
        playerFactory.createdPlayers[2].triggerPrepared()

        // 4. Switching active user clears active playback, deletes User A's file, and prevents repeat reuse
        service.onActiveUserChanged("user_b")
        assertFalse("Old user MP3 cache must be deleted on user change", voice2File.exists())
        assertFalse(service.outputState.value.canRepeat)
        assertFalse(service.outputState.value.isSpeaking)

        // 5. Same text/voiceId for User B must synthesize fresh audio (never reuse User A)
        service.speak(
            text = "Hello boss",
            providerMode = TtsProviderMode.ELEVENLABS,
            gatewayUrl = "https://gw.example.com",
            languageTag = "en-US",
            speechRate = 0.95f,
            messageId = "m2",
            voiceId = "voice_2",
            userId = "user_b"
        )
        advanceUntilIdle()
        assertEquals(3, gateway.streamCalls)

        service.release()
    }

    @Test
    fun `previewVoice downloads previewUrl or synthesizes fallback and never falls back to Android TTS`() = runTest(testDispatcher) {
        val cacheDir = tempFolder.newFolder("tts_cache_preview")
        val native = FakeNativeVoiceDelegate()
        val gateway = FakeTtsGatewayDelegate()
        val playerFactory = RecordingAudioFilePlayerFactory()
        val service = HybridVoiceOutputService(
            cacheDir = cacheDir,
            nativeFallback = native,
            ttsGateway = gateway,
            audioPlayerFactory = playerFactory,
            mainDispatcher = testDispatcher
        )

        val voiceWithPreview = VoiceProfile(
            voiceId = "v_aria",
            name = "Aria",
            previewUrl = "https://gw.example.com/v1/voice/previews/v_aria.mp3"
        )
        service.previewVoice(
            voice = voiceWithPreview,
            gatewayUrl = "https://gw.example.com",
            languageTag = "en-US",
            speechRate = 0.95f,
            userId = "uid_1"
        )
        advanceUntilIdle()
        assertEquals(1, gateway.previewDownloadCalls)
        assertEquals(0, gateway.streamCalls)
        playerFactory.createdPlayers[0].triggerPrepared()
        assertEquals("v_aria", service.outputState.value.previewingVoiceId)
        assertFalse("Voice preview must not toggle conversation speaking state", service.outputState.value.isSpeaking)
        playerFactory.createdPlayers[0].triggerCompletion()
        assertNull(service.outputState.value.previewingVoiceId)

        // Blank previewUrl falls back to synthesizing sample via streamTtsAudioToFile(voiceId = v_no_url)
        val voiceWithoutUrl = VoiceProfile(voiceId = "v_no_url", name = "Liam", previewUrl = "")
        service.previewVoice(
            voice = voiceWithoutUrl,
            gatewayUrl = "https://gw.example.com",
            languageTag = "en-US",
            speechRate = 0.95f,
            userId = "uid_1"
        )
        advanceUntilIdle()
        assertEquals(1, gateway.streamCalls)
        assertEquals("v_no_url", gateway.lastVoiceId)

        // Preview auth failure sets previewErrorMessage + previewAuthError and NEVER speaks via Android TTS
        gateway.failNextPreviewWith = GatewayResult.Unavailable("Session expired", isAuthError = true)
        service.previewVoice(
            voice = VoiceProfile(voiceId = "v_fail", name = "FailVoice", previewUrl = "https://gw.example.com/p.mp3"),
            gatewayUrl = "https://gw.example.com",
            userId = "uid_1"
        )
        advanceUntilIdle()
        assertNull(service.outputState.value.previewingVoiceId)
        assertTrue(service.outputState.value.previewAuthError)
        assertEquals("Session expired", service.outputState.value.previewErrorMessage)
        assertTrue("Preview failure must never fall back to Android TTS", native.spokenTexts.isEmpty())

        service.release()
    }

    @Test
    fun `clearCachedAudioForVoice stops active playback and deletes cached mp3 file for deleted voice`() = runTest(testDispatcher) {
        val cacheDir = tempFolder.newFolder("tts_cache_delete_voice")
        val native = FakeNativeVoiceDelegate()
        val gateway = FakeTtsGatewayDelegate()
        val playerFactory = RecordingAudioFilePlayerFactory()
        val service = HybridVoiceOutputService(
            cacheDir = cacheDir,
            nativeFallback = native,
            ttsGateway = gateway,
            audioPlayerFactory = playerFactory,
            mainDispatcher = testDispatcher
        )

        service.speak(
            text = "Custom clone reply",
            providerMode = TtsProviderMode.ELEVENLABS,
            gatewayUrl = "https://gw.example.com",
            messageId = "msg-custom-1",
            voiceId = "custom_v9",
            userId = "uid-owner"
        )
        advanceUntilIdle()
        val cachedFile = playerFactory.createdPlayers.single().lastFile!!
        playerFactory.createdPlayers.single().triggerPrepared()
        assertTrue(cachedFile.exists())
        assertTrue(service.outputState.value.isSpeaking)
        assertTrue(service.outputState.value.canRepeat)

        // Different userId must not clear owner's cache
        service.clearCachedAudioForVoice("custom_v9", "uid-other")
        assertTrue(cachedFile.exists())

        // Matching voice + user stops playback, clears repeat capability, and deletes cached MP3
        service.clearCachedAudioForVoice("custom_v9", "uid-owner")
        assertFalse(service.outputState.value.isSpeaking)
        assertFalse(service.outputState.value.canRepeat)
        assertFalse("Cached MP3 file must be deleted when custom voice is deleted", cachedFile.exists())

        service.release()
    }

    @Test
    fun `elevenlabs falls back to native Android TTS with config notice when default voice is unconfigured`() = runTest(testDispatcher) {
        val cacheDir = tempFolder.newFolder("tts_cache_default_voice_missing")
        val native = FakeNativeVoiceDelegate()
        val gateway = FakeTtsGatewayDelegate().apply {
            failNextWith = GatewayResult.Unavailable(
                "ElevenLabs default voice is not configured on the Voice Gateway server; using native Android TextToSpeech."
            )
        }
        val playerFactory = RecordingAudioFilePlayerFactory()
        val service = HybridVoiceOutputService(
            cacheDir = cacheDir,
            nativeFallback = native,
            ttsGateway = gateway,
            audioPlayerFactory = playerFactory,
            mainDispatcher = testDispatcher
        )

        service.speak("Fallback check", TtsProviderMode.ELEVENLABS, "https://gw.example.com", "en-US", 0.95f)
        advanceUntilIdle()

        assertEquals(listOf("Fallback check"), native.spokenTexts)
        assertEquals("Android TextToSpeech", service.outputState.value.activeEngineLabel)
        assertTrue(service.outputState.value.statusNotice.orEmpty().contains("default voice", ignoreCase = true))
        assertTrue(playerFactory.createdPlayers.isEmpty())

        service.release()
    }

    @Test
    fun `playback audio focus controller handles grant, denial during call, external loss, and completion abandon`() = runTest(testDispatcher) {
        val cacheDir = tempFolder.newFolder("tts_cache_focus")
        val native = FakeNativeVoiceDelegate()
        val gateway = FakeTtsGatewayDelegate()
        val playerFactory = RecordingAudioFilePlayerFactory()
        val focusController = FakePlaybackAudioFocusController()
        val service = HybridVoiceOutputService(
            cacheDir = cacheDir,
            nativeFallback = native,
            ttsGateway = gateway,
            audioPlayerFactory = playerFactory,
            mainDispatcher = testDispatcher,
            audioFocusController = focusController
        )

        // 1. Denied focus aborts playback cleanly without starting MediaPlayer or falling back to native TTS
        focusController.allowGrant = false
        service.speak("During call", TtsProviderMode.ELEVENLABS, "https://gw.example.com", "en-US", 0.95f)
        advanceUntilIdle()
        assertFalse(service.outputState.value.isSpeaking)
        assertTrue(playerFactory.createdPlayers.isEmpty())
        assertTrue(native.spokenTexts.isEmpty())

        // 2. Granted focus + completion abandons focus
        focusController.allowGrant = true
        service.speak("Hello world", TtsProviderMode.ELEVENLABS, "https://gw.example.com", "en-US", 0.95f)
        advanceUntilIdle()
        assertTrue(focusController.isCurrentlyFocused)
        assertEquals(1, playerFactory.createdPlayers.size)
        playerFactory.createdPlayers[0].triggerPrepared()
        assertTrue(service.outputState.value.isSpeaking)
        playerFactory.createdPlayers[0].triggerCompletion()
        assertFalse(service.outputState.value.isSpeaking)
        assertFalse(focusController.isCurrentlyFocused)
        assertEquals(1, focusController.abandonCount)

        // 3. External focus loss during active playback stops player and clears speaking state
        service.speak("Another reply", TtsProviderMode.ELEVENLABS, "https://gw.example.com", "en-US", 0.95f)
        advanceUntilIdle()
        playerFactory.createdPlayers[1].triggerPrepared()
        assertTrue(focusController.isCurrentlyFocused)
        focusController.simulateFocusLoss()
        advanceUntilIdle()
        assertFalse(service.outputState.value.isSpeaking)
        assertTrue(playerFactory.createdPlayers[1].released)
        assertFalse(focusController.isCurrentlyFocused)

        service.release()
    }

    private class FakeNativeVoiceDelegate : NativeVoiceDelegate {
        private val _outputState = MutableStateFlow(VoiceOutputState())
        override val outputState: StateFlow<VoiceOutputState> = _outputState.asStateFlow()
        val spokenTexts = mutableListOf<String>()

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
            spokenTexts.add(text)
            _outputState.value = VoiceOutputState(
                isSpeaking = true,
                speakingMessageId = messageId,
                lastSpokenMessageId = messageId ?: _outputState.value.lastSpokenMessageId,
                activeEngineLabel = "Android TextToSpeech",
                canRepeat = true
            )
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
            val last = spokenTexts.lastOrNull() ?: return
            speak(last, providerMode, gatewayUrl, languageTag, speechRate, messageId, voiceId, userId)
        }

        override fun stop() {
            _outputState.value = _outputState.value.copy(isSpeaking = false)
        }

        override fun clearNotice() {
            _outputState.value = _outputState.value.copy(statusNotice = null, errorMessage = null)
        }

        override fun release() = Unit
    }

    private class FakeTtsGatewayDelegate : TtsGatewayDelegate {
        var streamCalls = 0
        var previewDownloadCalls = 0
        var failNextWith: GatewayResult<File>? = null
        var failNextPreviewWith: GatewayResult<File>? = null
        var pendingGate: CompletableDeferred<Unit>? = null
        var lastLanguageTag: String? = null
        var lastSpeechRate: Float = 0f
        var lastTargetFile: File? = null
        var lastVoiceId: String? = null

        override fun isValidGatewayUrl(rawUrl: String): Boolean =
            rawUrl.startsWith("https://")

        override suspend fun streamTtsAudioToFile(
            gatewayUrl: String,
            provider: TtsProviderMode,
            text: String,
            languageTag: String,
            speechRate: Float,
            targetFile: File,
            voiceId: String?
        ): GatewayResult<File> {
            streamCalls++
            lastLanguageTag = languageTag
            lastSpeechRate = speechRate
            lastTargetFile = targetFile
            lastVoiceId = voiceId
            pendingGate?.await()
            failNextWith?.let { failure ->
                failNextWith = null
                return failure
            }
            targetFile.parentFile?.mkdirs()
            targetFile.writeBytes(byteArrayOf(0x49, 0x44, 0x33, 0x03))
            return GatewayResult.Success(targetFile)
        }

        override suspend fun downloadPreviewAudioToFile(
            gatewayUrl: String,
            previewUrl: String,
            targetFile: File
        ): GatewayResult<File> {
            previewDownloadCalls++
            lastTargetFile = targetFile
            failNextPreviewWith?.let { failure ->
                failNextPreviewWith = null
                return failure
            }
            targetFile.parentFile?.mkdirs()
            targetFile.writeBytes(byteArrayOf(0x49, 0x44, 0x33, 0x05))
            return GatewayResult.Success(targetFile)
        }
    }

    private class RecordingAudioFilePlayerFactory : AudioFilePlayerFactory {
        val createdPlayers = mutableListOf<FakeAudioFilePlayer>()
        override fun create(): AudioFilePlayer = FakeAudioFilePlayer().also { createdPlayers.add(it) }
    }

    private class FakeAudioFilePlayer : AudioFilePlayer {
        var lastFile: File? = null
        var released = false
        private var preparedCb: (() -> Unit)? = null
        private var completionCb: (() -> Unit)? = null

        override fun startPlayback(
            file: File,
            onPrepared: () -> Unit,
            onCompletion: () -> Unit,
            onError: (what: Int, extra: Int) -> Unit
        ) {
            lastFile = file
            preparedCb = onPrepared
            completionCb = onCompletion
        }

        fun triggerPrepared(forceInvoke: Boolean = false) {
            if (!released || forceInvoke) {
                preparedCb?.invoke()
            }
        }

        fun triggerCompletion() {
            completionCb?.invoke()
        }

        override fun stopAndRelease() {
            released = true
        }
    }

    private class FakeTextToSpeechEngine : TextToSpeechEngine {
        var speakCalls = 0
        override fun setLanguage(locale: Locale): Int = TextToSpeech.LANG_AVAILABLE
        override fun setSpeechRate(speechRate: Float): Int = TextToSpeech.SUCCESS
        override fun setOnUtteranceProgressListener(listener: UtteranceProgressListener): Int = TextToSpeech.SUCCESS
        override fun speak(text: String, queueMode: Int, utteranceId: String): Int {
            speakCalls++
            return TextToSpeech.SUCCESS
        }
        override fun stop(): Int = TextToSpeech.SUCCESS
        override fun shutdown() = Unit
    }

    private class FakePlaybackAudioFocusController : PlaybackAudioFocusController {
        var allowGrant = true
        var abandonCount = 0
        var isCurrentlyFocused = false
        private var lossCb: (() -> Unit)? = null

        override fun requestTransientDuckFocus(onFocusLost: () -> Unit): Boolean {
            return if (allowGrant) {
                isCurrentlyFocused = true
                lossCb = onFocusLost
                true
            } else {
                isCurrentlyFocused = false
                lossCb = null
                false
            }
        }

        override fun abandonFocus() {
            if (isCurrentlyFocused) {
                isCurrentlyFocused = false
                lossCb = null
                abandonCount++
            }
        }

        fun simulateFocusLoss() {
            if (isCurrentlyFocused) {
                isCurrentlyFocused = false
                val cb = lossCb
                lossCb = null
                cb?.invoke()
            }
        }
    }
}
