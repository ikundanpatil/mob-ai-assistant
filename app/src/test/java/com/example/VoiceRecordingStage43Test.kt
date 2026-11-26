package com.example

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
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
import com.example.model.InteractionOverlayState
import com.example.model.MobLanguage
import com.example.model.SpeechRateOption
import com.example.model.SttProviderMode
import com.example.model.TextScaleOption
import com.example.model.TtsProviderMode
import com.example.model.UserPreferences
import com.example.model.VoiceProfile
import com.example.services.AndroidSpeechAudioFocusController
import com.example.services.AndroidSpeechService
import com.example.services.AndroidVoiceSampleManager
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
import com.example.services.RecordingLimitReason
import com.example.services.SampleAudioFocusController
import com.example.services.SamplePlaybackState
import com.example.services.SampleRecorder
import com.example.services.SampleRecorderFactory
import com.example.services.SpeechFocusTarget
import com.example.services.SpeechRecognizerAdapter
import com.example.services.SpeechRecognizerAdapterFactory
import com.example.services.SpeechService
import com.example.services.SpeechState
import com.example.services.StagedVoiceSample
import com.example.services.SttTokenGateway
import com.example.services.SttTokenPayload
import com.example.services.TtsGatewayDelegate
import com.example.services.VoiceCatalogGateway
import com.example.services.VoiceGatewayClient
import com.example.services.VoiceOutputService
import com.example.services.VoiceOutputState
import com.example.services.VoiceSampleEvent
import com.example.services.VoiceSampleRecordingState
import com.example.services.VoiceSampleSource
import com.example.ui.components.VoiceCloningOverlay
import com.example.ui.theme.MobTheme
import com.example.viewmodel.MobViewModel
import com.example.viewmodel.VoiceCloningUiState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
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
import okio.ByteString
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VoiceRecordingStage43Test {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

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
    fun `voice sample manager handles 60s max duration callback cleanly without state desync or stop crash`() = runTest(testDispatcher) {
        val fakeRecorder = FakeSampleRecorder(throwOnStopAfterLimit = true)
        val fakePlayer = FakeAudioFilePlayer()
        var clockMs = 1_000L
        val manager = AndroidVoiceSampleManager(
            context = context,
            recorderFactory = SampleRecorderFactory { fakeRecorder },
            audioPlayerFactory = AudioFilePlayerFactory { fakePlayer },
            mainDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            nowMsProvider = { clockMs }
        )

        val collectedEvents = mutableListOf<VoiceSampleEvent>()
        val eventJob = launch { manager.events.collect { collectedEvents += it } }

        val startRes = manager.startRecording()
        assertTrue(startRes.isSuccess)
        assertTrue(manager.recordingState.value.isRecording)
        val recordedFile = fakeRecorder.lastOutputFile!!
        recordedFile.writeBytes(ByteArray(4096) { 0x33 })

        // Simulate MediaRecorder 60s max-duration OnInfo callback
        clockMs += 60_000L
        fakeRecorder.triggerMaxDurationReached()
        advanceUntilIdle()

        assertFalse("Recording state must flip off on max-duration callback", manager.recordingState.value.isRecording)
        assertEquals(0, fakeRecorder.stopCalls)
        assertEquals(1, fakeRecorder.resetAndReleaseCalls)
        assertEquals(1, collectedEvents.size)
        val completed = collectedEvents.single() as VoiceSampleEvent.RecordingAutoCompleted
        assertEquals(RecordingLimitReason.MAX_DURATION, completed.reason)
        assertEquals(60_000L, completed.sample.durationMs)
        assertTrue(completed.sample.file.exists())

        // Subsequent stopRecording() race after auto-stop must return the completed sample instead of failing
        val lateStopRes = manager.stopRecording()
        assertTrue(lateStopRes.isSuccess)
        assertEquals(completed.sample.file.absolutePath, lateStopRes.getOrThrow().file.absolutePath)
        assertEquals(0, fakeRecorder.stopCalls)

        eventJob.cancel()
        manager.release()
        assertFalse("release() must clean up temporary sample files", recordedFile.exists())
    }

    @Test
    fun `voice sample manager cleans invalid temp files on max filesize and recorder error and supports sample playback`() = runTest(testDispatcher) {
        val fakeRecorder = FakeSampleRecorder()
        val fakePlayer = FakeAudioFilePlayer()
        val manager = AndroidVoiceSampleManager(
            context = context,
            recorderFactory = SampleRecorderFactory { fakeRecorder },
            audioPlayerFactory = AudioFilePlayerFactory { fakePlayer },
            mainDispatcher = testDispatcher,
            ioDispatcher = testDispatcher
        )

        val events = mutableListOf<VoiceSampleEvent>()
        val eventJob = launch { manager.events.collect { events += it } }

        // Too-small file on max-filesize info emits failure and deletes temp file
        assertTrue(manager.startRecording().isSuccess)
        val tinyFile = fakeRecorder.lastOutputFile!!
        tinyFile.writeBytes(ByteArray(64))
        fakeRecorder.triggerMaxFileSizeReached()
        advanceUntilIdle()

        assertFalse(manager.recordingState.value.isRecording)
        assertFalse("Undersized auto-stopped sample must be deleted", tinyFile.exists())
        assertTrue(events.last() is VoiceSampleEvent.RecordingFailed)

        // Native recorder error resets recording state, deletes file, and emits RecordingFailed
        assertTrue(manager.startRecording().isSuccess)
        val errFile = fakeRecorder.lastOutputFile!!
        errFile.writeBytes(ByteArray(2048))
        fakeRecorder.triggerError(what = 100, extra = -1)
        advanceUntilIdle()

        assertFalse(manager.recordingState.value.isRecording)
        assertFalse("Interrupted recording temp file must be deleted", errFile.exists())
        assertTrue(events.last() is VoiceSampleEvent.RecordingFailed)

        // Local sample playback toggles state and handles completion/errors cleanly
        val sampleFile = File(tempFolder.newFolder("sample_play"), "preview_sample.m4a").apply {
            writeBytes(ByteArray(2048) { 0x42 })
        }
        manager.startSamplePlayback(sampleFile)
        assertEquals(sampleFile, fakePlayer.lastFile)
        fakePlayer.triggerPrepared()
        assertTrue(manager.samplePlaybackState.value.isPlaying)

        manager.stopSamplePlayback()
        assertFalse(manager.samplePlaybackState.value.isPlaying)
        assertTrue(fakePlayer.stopAndReleaseCalls >= 1)

        // Cancel recording deletes active recording file
        assertTrue(manager.startRecording().isSuccess)
        val canceledFile = fakeRecorder.lastOutputFile!!
        canceledFile.writeBytes(ByteArray(2048))
        manager.cancelRecording()
        assertFalse(manager.recordingState.value.isRecording)
        assertFalse(canceledFile.exists())

        eventJob.cancel()
        manager.release()
    }

    @Test
    fun `voice cloning overlay shows local Listen and Stop controls and notice for staged sample`() {
        val sampleFile = File(tempFolder.newFolder("ui_sample"), "clip.m4a").apply {
            writeBytes(ByteArray(4096) { 0x1A })
        }
        val sample = StagedVoiceSample(
            file = sampleFile,
            displayName = "Recorded Voice Sample.m4a",
            mimeType = "audio/mp4",
            sizeBytes = 4096L,
            durationMs = 60_000L,
            isRecorded = true
        )

        var playClicks = 0
        var stopClicks = 0
        var discardClicks = 0
        val isPlayingState = androidx.compose.runtime.mutableStateOf(false)

        composeRule.setContent {
            MobTheme {
                VoiceCloningOverlay(
                    state = VoiceCloningUiState(
                        isSheetOpen = true,
                        stagedSample = sample,
                        isPlayingSample = isPlayingState.value,
                        sampleNotice = "Reached 60-second recording limit. Listen or create your voice."
                    ),
                    borderWidth = 1.dp,
                    onNameChange = {},
                    onDescriptionChange = {},
                    onConsentChange = {},
                    onStartRecording = {},
                    onStopRecording = {},
                    onCancelRecording = {},
                    onAudioFileSelected = {},
                    onMicPermissionDenied = {},
                    onPlaySample = { playClicks++ },
                    onStopSamplePlayback = { stopClicks++ },
                    onDiscardSample = { discardClicks++ },
                    onClearError = {},
                    onSubmit = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("staged_voice_sample_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("staged_voice_sample_notice").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Reached 60-second recording limit. Listen or create your voice.")
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithTag("play_staged_sample_button").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, playClicks)

        isPlayingState.value = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("stop_staged_sample_button").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, stopClicks)

        composeRule.onNodeWithTag("discard_staged_sample_button").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, discardClicks)
    }

    @Test
    fun `viewModel handles auto-stop staging, upload retry retention, sample playback conflict stop, and blank ownerUid defense`() = runTest(testDispatcher) {
        val prefs = Stage43PrefsStore()
        prefs.setCloudVoiceConsent(true)
        prefs.setVoiceGatewayUrl("https://gw.example.com")

        val speech = SpySpeechService()
        val tts = SpyVoiceOutputService()
        val auth = Stage43AuthProvider("uid-owner-1")
        val sampleSource = ControllableVoiceSampleSource(tempFolder.newFolder("vm_samples"))
        val gateway = RetryableVoiceCatalogGateway()

        val viewModel = MobViewModel(
            conversationRepository = ConversationRepository(Stage43NoOpDao(), LocalCryptoManager.createInMemoryForTesting()),
            preferencesRepository = prefs,
            speechService = speech,
            voiceOutputService = tts,
            assistantService = Stage43AssistantService(),
            authSessionProvider = auth,
            voiceCatalogGateway = gateway,
            voiceSampleSource = sampleSource
        )
        val collectJob = launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        viewModel.openVoiceCloningDialog()
        viewModel.startVoiceSampleRecording()
        advanceUntilIdle()

        // 1. Auto-completed 60s recording updates stagedSample and sampleNotice
        val autoFile = File(tempFolder.newFolder("auto_sample"), "auto_60s.m4a").apply {
            writeBytes(ByteArray(4096) { 0x55 })
        }
        sampleSource.emitAutoCompleted(
            StagedVoiceSample(
                file = autoFile,
                displayName = "Recorded Voice Sample.m4a",
                mimeType = "audio/mp4",
                sizeBytes = autoFile.length(),
                durationMs = 60_000L,
                isRecorded = true
            ),
            RecordingLimitReason.MAX_DURATION
        )
        advanceUntilIdle()

        val afterAuto = viewModel.uiState.value.voiceCloningState
        assertEquals(autoFile, afterAuto.stagedSample?.file)
        assertTrue(afterAuto.sampleNotice.orEmpty().contains("60-second"))

        // 2. Playing staged sample stops active STT/TTS and exposes isPlayingSample=true
        viewModel.playStagedVoiceSample()
        advanceUntilIdle()
        assertTrue(speech.cancelCalls > 0)
        assertTrue(tts.stopCalls > 0)
        assertTrue(viewModel.uiState.value.voiceCloningState.isPlayingSample)

        viewModel.stopStagedVoiceSamplePlayback()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.voiceCloningState.isPlayingSample)

        // 3. Upload failure keeps stagedSample & temp file intact for retry
        viewModel.onVoiceCloneNameChanged("Retry Voice")
        viewModel.onSpeakerConsentConfirmedChanged(true)
        gateway.nextCloneResult = GatewayResult.RateLimited(5, "Rate limited; try again.")
        viewModel.submitVoiceClone()
        advanceUntilIdle()

        assertTrue("Sample file must survive transient upload failure for retry", autoFile.exists())
        assertEquals(autoFile, viewModel.uiState.value.voiceCloningState.stagedSample?.file)
        assertEquals("Rate limited; try again.", viewModel.uiState.value.voiceCloningState.errorMessage)

        // Retry succeeds and deletes temp file
        gateway.nextCloneResult = GatewayResult.Success(
            VoiceProfile(
                voiceId = "clone_retry_1",
                name = "Retry Voice",
                category = "cloned",
                previewUrl = "/v1/voice/previews/clone_retry_1",
                isCustom = true,
                ownerUid = "uid-owner-1"
            )
        )
        viewModel.submitVoiceClone()
        advanceUntilIdle()

        assertFalse("Temp sample file must be deleted after successful retry", autoFile.exists())
        assertFalse(viewModel.uiState.value.voiceCloningState.isSheetOpen)

        // 4. Blank ownerUid or mismatched ownerUid custom voices are strictly blocked everywhere
        val blankOwnerCustom = VoiceProfile(
            voiceId = "custom_blank_owner",
            name = "Blank Owner Voice",
            category = "cloned",
            isCustom = true,
            ownerUid = ""
        )
        val foreignOwnerCustom = VoiceProfile(
            voiceId = "custom_foreign_owner",
            name = "Foreign Owner Voice",
            category = "cloned",
            isCustom = true,
            ownerUid = "uid-other"
        )
        val ownedCustom = VoiceProfile(
            voiceId = "clone_retry_1",
            name = "Retry Voice",
            category = "cloned",
            isCustom = true,
            ownerUid = "uid-owner-1"
        )

        gateway.nextCatalogResult = GatewayResult.Success(
            listOf(
                VoiceProfile("premade_1", "Rachel", "premade", isCustom = false),
                blankOwnerCustom,
                foreignOwnerCustom,
                ownedCustom
            )
        )
        viewModel.loadVoiceCatalog()
        advanceUntilIdle()

        val catalogIds = viewModel.uiState.value.personalVoiceState.voices.map { it.voiceId }
        assertEquals(listOf("clone_retry_1", "premade_1"), catalogIds)

        viewModel.selectPersonalVoice(blankOwnerCustom)
        advanceUntilIdle()
        assertEquals("", viewModel.uiState.value.preferences.selectedVoiceId)

        viewModel.previewVoice(blankOwnerCustom)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.personalVoiceState.isAuthError)

        viewModel.requestDeleteCustomVoice(blankOwnerCustom)
        assertNull(viewModel.uiState.value.voiceCloningState.pendingDeleteVoice)
        viewModel.confirmDeleteCustomVoice()
        advanceUntilIdle()
        assertEquals(0, gateway.deleteCalls)

        collectJob.cancel()
    }

    @Test
    fun `protected voice previews enforce non-blank ownership and attach Firebase ID token and App Check headers`() = runTest(testDispatcher) {
        val capturedRequests = mutableListOf<Request>()
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                capturedRequests += req
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "audio/mpeg")
                    .body(byteArrayOf(0x49, 0x44, 0x33, 0x09).toResponseBody("audio/mpeg".toMediaType()))
                    .build()
            })
            .build()

        val client = VoiceGatewayClient(
            httpClient = okHttp,
            appCheckTokenProvider = { "app-check-secret" },
            idTokenProvider = { "firebase-id-secret" },
            requireUserAuth = true,
            requireAppCheck = true
        )
        val playerFactory = Stage43AudioFilePlayerFactory()
        val service = HybridVoiceOutputService(
            cacheDir = tempFolder.newFolder("preview_auth_cache"),
            nativeFallback = Stage43NativeVoiceDelegate(),
            ttsGateway = object : TtsGatewayDelegate {
                override fun isValidGatewayUrl(rawUrl: String): Boolean = client.isValidGatewayUrl(rawUrl)
                override suspend fun streamTtsAudioToFile(
                    gatewayUrl: String,
                    provider: TtsProviderMode,
                    text: String,
                    languageTag: String,
                    speechRate: Float,
                    targetFile: File,
                    voiceId: String?
                ) = client.streamTtsAudioToFile(gatewayUrl, provider, text, languageTag, speechRate, targetFile, voiceId)

                override suspend fun downloadPreviewAudioToFile(
                    gatewayUrl: String,
                    previewUrl: String,
                    targetFile: File
                ) = client.downloadPreviewAudioToFile(gatewayUrl, previewUrl, targetFile)
            },
            audioPlayerFactory = playerFactory,
            mainDispatcher = testDispatcher
        )

        // Blank userId or blank ownerUid custom voice must fail locally before any HTTP call
        val blankOwnerVoice = VoiceProfile(
            voiceId = "custom_no_owner",
            name = "Orphan Custom",
            category = "cloned",
            previewUrl = "/v1/voice/previews/custom_no_owner",
            isCustom = true,
            ownerUid = ""
        )
        service.previewVoice(blankOwnerVoice, "https://gw.example.com", "en-US", 1.0f, userId = "uid-1")
        advanceUntilIdle()
        assertTrue(service.outputState.value.previewAuthError)
        assertEquals(0, capturedRequests.size)

        // Spoofed/external previewUrl on an owned custom voice must rewrite to authenticated gateway preview endpoint
        val spoofedCustomVoice = VoiceProfile(
            voiceId = "custom_v1",
            name = "My Clone",
            category = "cloned",
            previewUrl = "https://gw.example.com.evil.com/public-leak.mp3",
            isCustom = true,
            ownerUid = "uid-1"
        )
        service.previewVoice(spoofedCustomVoice, "https://gw.example.com", "en-US", 1.0f, userId = "uid-1")
        val deadline1 = System.currentTimeMillis() + 3_000L
        while (capturedRequests.isEmpty() && System.currentTimeMillis() < deadline1) {
            advanceUntilIdle()
            Thread.sleep(10)
        }
        advanceUntilIdle()

        assertEquals(1, capturedRequests.size)
        val req1 = capturedRequests.single()
        assertEquals("https://gw.example.com/v1/voice/previews/custom_v1", req1.url.toString())
        assertEquals("Bearer firebase-id-secret", req1.header("Authorization"))
        assertEquals("app-check-secret", req1.header("X-Firebase-AppCheck"))

        // Relative /v1/voice/previews/... path resolves cleanly and attaches auth + App Check headers
        capturedRequests.clear()
        val relativeVoice = VoiceProfile(
            voiceId = "premade_rel",
            name = "Aria",
            category = "premade",
            previewUrl = "/v1/voice/previews/premade_rel",
            isCustom = false
        )
        service.previewVoice(relativeVoice, "https://gw.example.com", "en-US", 1.0f, userId = "uid-1")
        val deadline2 = System.currentTimeMillis() + 3_000L
        while (capturedRequests.isEmpty() && System.currentTimeMillis() < deadline2) {
            advanceUntilIdle()
            Thread.sleep(10)
        }
        advanceUntilIdle()

        assertEquals(1, capturedRequests.size)
        val req2 = capturedRequests.single()
        assertEquals("https://gw.example.com/v1/voice/previews/premade_rel", req2.url.toString())
        assertEquals("Bearer firebase-id-secret", req2.header("Authorization"))
        assertEquals("app-check-secret", req2.header("X-Firebase-AppCheck"))

        service.release()
    }

    @Test
    fun `android speech service waits for refined onResults before completing and uses bounded timeout fallback if hung`() = runTest(testDispatcher) {
        val adapter = FakeSpeechRecognizerAdapter()
        val factory = object : SpeechRecognizerAdapterFactory {
            override fun isRecognitionAvailable(): Boolean = true
            override fun create(): SpeechRecognizerAdapter = adapter
        }
        val service = AndroidSpeechService(
            recognizerFactory = factory,
            mainDispatcher = testDispatcher,
            stopFallbackTimeoutMs = 500L
        )

        // Case 1: onResults delivers refined final text after stopListening()
        val delivered1 = mutableListOf<String>()
        service.startListening(languageTag = "en-US") { delivered1 += it }
        runCurrent()

        adapter.listener!!.onPartialResults(bundleWithSpeech("call mom at"))
        service.stopListening()
        runCurrent()

        assertTrue("stopListening() must NOT prematurely deliver partial text before onResults()", delivered1.isEmpty())
        assertTrue(adapter.stopListeningCalls == 1)

        adapter.listener!!.onResults(bundleWithSpeech("call Mom at 5 PM"))
        runCurrent()
        assertEquals(listOf("call Mom at 5 PM"), delivered1)
        assertEquals("call Mom at 5 PM", service.state.value.finalText)

        // Late partial results after final callback cleared must be ignored
        adapter.listener!!.onPartialResults(bundleWithSpeech("stale noise"))
        assertEquals("call Mom at 5 PM", service.state.value.partialText)

        // Case 2: If platform recognizer never emits onResults(), bounded fallback delivers partial after timeout
        val delivered2 = mutableListOf<String>()
        service.startListening(languageTag = "en-US") { delivered2 += it }
        runCurrent()
        adapter.listener!!.onPartialResults(bundleWithSpeech("set an alarm"))
        service.stopListening()
        runCurrent()
        assertTrue(delivered2.isEmpty())

        advanceTimeBy(550L)
        runCurrent()
        assertEquals(listOf("set an alarm"), delivered2)

        service.release()
    }

    @Test
    fun `hybrid speech service ignores late partials during stop commit, keeps partial across empty commits, and cancels pre-open stop`() = runTest(testDispatcher) {
        val native = Stage43RecordingNativeSpeech()
        val capture = Stage43FakePcmCapture()
        val fakeSocket = Stage43FakeWebSocket()
        val tokenGate = CompletableDeferred<GatewayResult<SttTokenPayload>>()
        val delayedGateway = object : SttTokenGateway {
            var openedSockets = 0
            override fun isValidGatewayUrl(rawUrl: String): Boolean = true
            override suspend fun fetchElevenLabsSttToken(gatewayUrl: String, languageTag: String): GatewayResult<SttTokenPayload> =
                tokenGate.await()
            override fun openWebSocket(url: String, listener: WebSocketListener): WebSocket {
                openedSockets++
                return fakeSocket
            }
        }

        // Part A: stopListening() while token fetch is still in-flight cancels token job and never opens WebSocket
        val preOpenService = HybridSpeechService(
            nativeFallback = native,
            tokenGateway = delayedGateway,
            audioCaptureFactory = PcmAudioCaptureFactory { capture },
            mainDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            commitWaitTimeoutMs = 200L
        )
        preOpenService.startListening(SttProviderMode.AUTO, "https://gw.example.com", "en-US") {}
        runCurrent()
        preOpenService.stopListening()
        tokenGate.complete(
            GatewayResult.Success(SttTokenPayload("tok", "wss://api.elevenlabs.io/v1/speech-to-text/realtime?token=tok", Long.MAX_VALUE))
        )
        advanceUntilIdle()
        assertEquals(0, delayedGateway.openedSockets)
        preOpenService.release()

        // Part B: ignore late partial_transcript during stop commit + preserve partial if empty committed_transcript arrives
        var activeListener: WebSocketListener? = null
        val liveGateway = object : SttTokenGateway {
            override fun isValidGatewayUrl(rawUrl: String): Boolean = true
            override suspend fun fetchElevenLabsSttToken(gatewayUrl: String, languageTag: String): GatewayResult<SttTokenPayload> =
                GatewayResult.Success(SttTokenPayload("tok", "wss://api.elevenlabs.io/v1/speech-to-text/realtime?token=tok", Long.MAX_VALUE))
            override fun openWebSocket(url: String, listener: WebSocketListener): WebSocket {
                activeListener = listener
                return fakeSocket
            }
        }
        val liveService = HybridSpeechService(
            nativeFallback = native,
            tokenGateway = liveGateway,
            audioCaptureFactory = PcmAudioCaptureFactory { capture },
            mainDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            commitWaitTimeoutMs = 300L
        )
        val delivered = mutableListOf<String>()
        liveService.startListening(SttProviderMode.AUTO, "https://gw.example.com", "en-US") { delivered += it }
        advanceUntilIdle()
        val listener = requireNotNull(activeListener)
        listener.onOpen(fakeSocket, dummyWsResponse())
        advanceUntilIdle()

        listener.onMessage(fakeSocket, """{"message_type":"partial_transcript","text":"navigate home"}""")
        liveService.stopListening()
        listener.onMessage(fakeSocket, """{"message_type":"partial_transcript","text":"garbled late chunk"}""")
        listener.onMessage(fakeSocket, """{"message_type":"committed_transcript","text":""}""")
        advanceUntilIdle()

        assertEquals(listOf("navigate home"), delivered)
        liveService.release()
    }

    @Test
    fun `AndroidSpeechAudioFocusController skips AudioManager focus for system SpeechRecognizer, blocks calls, and abandons on handoff`() {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val shadowAudioManager = Shadows.shadowOf(audioManager)
        val controller = AndroidSpeechAudioFocusController(context)

        // 1. System SpeechRecognizer target must NOT request exclusive AudioManager focus
        audioManager.mode = AudioManager.MODE_NORMAL
        shadowAudioManager.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        var focusLostCalls = 0
        assertTrue(controller.requestFocus(SpeechFocusTarget.SYSTEM_SPEECH_RECOGNIZER) { focusLostCalls++ })
        assertNull(
            "System SpeechRecognizer must own its focus in RecognitionService without MOB requesting AudioManager focus",
            shadowAudioManager.getLastAudioFocusRequest()
        )
        assertEquals(0, focusLostCalls)

        // 2. Active phone call mode blocks speech recognition
        audioManager.mode = AudioManager.MODE_IN_CALL
        assertTrue(controller.isExternalCallActive())
        assertFalse(controller.requestFocus(SpeechFocusTarget.SYSTEM_SPEECH_RECOGNIZER) {})
        assertFalse(controller.requestFocus(SpeechFocusTarget.IN_PROCESS_AUDIO_CAPTURE) {})

        // 3. In-process PCM capture acquires AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE and prepareForExternalRecognizer abandons it
        audioManager.mode = AudioManager.MODE_NORMAL
        assertTrue(controller.requestFocus(SpeechFocusTarget.IN_PROCESS_AUDIO_CAPTURE) { focusLostCalls++ })
        val capturedReq = shadowAudioManager.getLastAudioFocusRequest()
        assertNotNull("In-process ElevenLabs PCM capture must acquire AudioFocusRequest", capturedReq)
        assertEquals(
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE,
            capturedReq!!.audioFocusRequest.focusGain
        )

        // Duckable focus loss during speech capture does not trigger interruption
        capturedReq.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertEquals(0, focusLostCalls)

        // Transient exclusive loss triggers interruption callback
        capturedReq.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(1, focusLostCalls)

        // Re-acquire and verify prepareForExternalRecognizer abandons focus cleanly before SpeechRecognizer starts
        assertTrue(controller.requestFocus(SpeechFocusTarget.IN_PROCESS_AUDIO_CAPTURE) { focusLostCalls++ })
        controller.prepareForExternalRecognizer()
        assertNotNull(shadowAudioManager.getLastAbandonedAudioFocusRequest())
    }

    @Test
    fun `AndroidVoiceSampleManager enforces audio focus on recording and playback and cleans temp file on external focus loss`() = runTest(testDispatcher) {
        val fakeRecorder = FakeSampleRecorder()
        val fakePlayer = FakeAudioFilePlayer()
        val focusController = object : SampleAudioFocusController {
            var allowRec = true
            var allowPlay = true
            var recAbandoned = 0
            var playAbandoned = 0
            var recLossCb: (() -> Unit)? = null
            var playLossCb: (() -> Unit)? = null

            override fun requestRecordingFocus(onFocusLost: () -> Unit): Boolean {
                recLossCb = if (allowRec) onFocusLost else null
                return allowRec
            }
            override fun requestPlaybackFocus(onFocusLost: () -> Unit): Boolean {
                playLossCb = if (allowPlay) onFocusLost else null
                return allowPlay
            }
            override fun abandonRecordingFocus() { recAbandoned++ }
            override fun abandonPlaybackFocus() { playAbandoned++ }
        }
        val manager = AndroidVoiceSampleManager(
            context = context,
            recorderFactory = SampleRecorderFactory { fakeRecorder },
            audioPlayerFactory = AudioFilePlayerFactory { fakePlayer },
            mainDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            audioFocusController = focusController
        )

        val events = mutableListOf<VoiceSampleEvent>()
        val eventJob = launch { manager.events.collect { events += it } }

        // Denied recording focus fails without creating MediaRecorder
        focusController.allowRec = false
        val deniedRes = manager.startRecording()
        assertTrue(deniedRes.isFailure)
        assertFalse(manager.recordingState.value.isRecording)

        // Granted recording + external focus loss stops recorder, deletes temp file, emits RecordingFailed
        focusController.allowRec = true
        assertTrue(manager.startRecording().isSuccess)
        val tempFile = fakeRecorder.lastOutputFile!!
        tempFile.writeBytes(ByteArray(2048) { 0x22 })
        focusController.recLossCb!!.invoke()
        advanceUntilIdle()
        assertFalse(manager.recordingState.value.isRecording)
        assertFalse("Interrupted recording temp file must be deleted on focus loss", tempFile.exists())
        assertTrue(events.lastOrNull() is VoiceSampleEvent.RecordingFailed)

        // Denied sample playback focus aborts playback cleanly
        val sampleFile = File(tempFolder.newFolder("sample_focus_play"), "clip.m4a").apply {
            writeBytes(ByteArray(2048) { 0x11 })
        }
        focusController.allowPlay = false
        manager.startSamplePlayback(sampleFile)
        assertNull(fakePlayer.lastFile)
        assertFalse(manager.samplePlaybackState.value.isPlaying)
        assertNotNull(manager.samplePlaybackState.value.errorMessage)

        // Granted sample playback + external focus loss stops playback and abandons playback focus
        focusController.allowPlay = true
        manager.startSamplePlayback(sampleFile)
        fakePlayer.triggerPrepared()
        assertTrue(manager.samplePlaybackState.value.isPlaying)
        focusController.playLossCb!!.invoke()
        advanceUntilIdle()
        assertFalse(manager.samplePlaybackState.value.isPlaying)
        assertTrue(focusController.playAbandoned >= 1)

        eventJob.cancel()
        manager.release()
    }

    @Test
    fun `MobViewModel enforces single-owner audio exclusion and backgrounding releases audio without cancelling THINKING`() = runTest(testDispatcher) {
        val prefs = Stage43PrefsStore()
        prefs.setCloudAiConsent(true)
        prefs.setCloudVoiceConsent(true)
        prefs.setVoiceGatewayUrl("https://gw.example.com")

        val events = mutableListOf<String>()
        val sttReleaseGate = CompletableDeferred<Unit>()
        val speech = object : SpeechService {
            override val state: StateFlow<SpeechState> = MutableStateFlow(SpeechState())
            var cancelCalls = 0
            override fun isRecognitionAvailable(): Boolean = true
            override fun startListening(providerMode: SttProviderMode, gatewayUrl: String, languageTag: String, onFinalResult: (String) -> Unit) {
                events += "stt_start"
            }
            override fun stopListening() = Unit
            override fun cancel() {
                cancelCalls++
                events += "stt_cancel"
            }
            override suspend fun cancelAndAwaitRelease() {
                cancelCalls++
                events += "stt_await_start"
                sttReleaseGate.await()
                events += "stt_await_done"
            }
            override fun clearError() = Unit
            override fun release() = Unit
        }
        val tts = SpyVoiceOutputService()
        val auth = Stage43AuthProvider("uid-owner-audio")
        val baseSampleSource = ControllableVoiceSampleSource(tempFolder.newFolder("vm_audio_coord"))
        val sampleSource = object : VoiceSampleSource by baseSampleSource {
            override suspend fun startRecording(): Result<Unit> {
                events += "sample_rec_start"
                return baseSampleSource.startRecording()
            }
        }
        val aiGate = CompletableDeferred<String>()
        val assistant = object : AssistantService {
            override suspend fun sendMessage(
                userMessage: String,
                history: List<ChatMessage>,
                preferredMode: InteractionMode,
                language: MobLanguage
            ): AssistantResponse = AssistantResponse(aiGate.await(), InteractionMode.CONVERSATION, null)
        }

        val storedConversations = mutableMapOf<String, ConversationEntity>()
        val testDao = object : ConversationDao by Stage43NoOpDao() {
            override suspend fun upsertConversation(conversation: ConversationEntity) {
                storedConversations[conversation.id] = conversation
            }
            override suspend fun getConversationForOwnerOnce(
                ownerUid: String,
                conversationId: String
            ): ConversationEntity? = storedConversations[conversationId]?.takeIf { it.ownerUid == ownerUid }
        }
        val viewModel = MobViewModel(
            conversationRepository = ConversationRepository(
                dao = testDao,
                cryptoManager = LocalCryptoManager.createInMemoryForTesting(),
                cpuDispatcher = testDispatcher,
                ioDispatcher = testDispatcher
            ),
            preferencesRepository = prefs,
            speechService = speech,
            voiceOutputService = tts,
            assistantService = assistant,
            authSessionProvider = auth,
            voiceCatalogGateway = RetryableVoiceCatalogGateway(),
            voiceSampleSource = sampleSource
        )
        val collectJob = launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        // 1. startVoiceSampleRecording awaits speechService.cancelAndAwaitRelease() before starting sample recording
        viewModel.openVoiceCloningDialog()
        viewModel.startVoiceSampleRecording()
        runCurrent()
        assertFalse("Sample recording must wait for AudioRecord hardware release", baseSampleSource.recordingState.value.isRecording)
        sttReleaseGate.complete(Unit)
        advanceUntilIdle()
        assertTrue(baseSampleSource.recordingState.value.isRecording)
        assertTrue(events.indexOf("stt_await_done") in 0 until events.indexOf("sample_rec_start"))

        // 2. startVoiceListening cancels active sample recording before starting STT
        viewModel.startVoiceListening()
        advanceUntilIdle()
        assertFalse(baseSampleSource.recordingState.value.isRecording)
        assertTrue(events.contains("stt_start"))
        assertEquals(InteractionOverlayState.LISTENING, viewModel.uiState.value.overlayState)

        // 3. speakMessage cancels active listening
        val cancelsBeforeSpeak = speech.cancelCalls
        viewModel.speakMessage("Hello", "msg-audio-1")
        runCurrent()
        assertTrue(speech.cancelCalls > cancelsBeforeSpeak)
        assertEquals(InteractionOverlayState.NONE, viewModel.uiState.value.overlayState)

        // 4. onAppBackgrounded stops mic & TTS without cancelling active THINKING Gemini request
        viewModel.submitSuggestedCommand("Explain gravity")
        runCurrent()
        assertEquals(InteractionOverlayState.THINKING, viewModel.uiState.value.overlayState)
        val stopsBeforeBg = tts.stopCalls
        val cancelsBeforeBg = speech.cancelCalls
        viewModel.onAppBackgrounded()
        advanceUntilIdle()
        assertTrue(tts.stopCalls > stopsBeforeBg)
        assertTrue(speech.cancelCalls > cancelsBeforeBg)
        assertEquals("THINKING overlay must remain active across ON_STOP", InteractionOverlayState.THINKING, viewModel.uiState.value.overlayState)

        aiGate.complete("Gravity bends spacetime.")
        advanceUntilIdle()
        assertEquals(InteractionOverlayState.NONE, viewModel.uiState.value.overlayState)

        collectJob.cancel()
    }

    private fun bundleWithSpeech(text: String): Bundle = Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
    }

    private fun dummyWsResponse(): Response = Response.Builder()
        .request(Request.Builder().url("https://api.elevenlabs.io/v1/speech-to-text/realtime").build())
        .protocol(Protocol.HTTP_1_1)
        .code(101)
        .message("Switching Protocols")
        .build()

    private class FakeSampleRecorder(
        private val throwOnStopAfterLimit: Boolean = false
    ) : SampleRecorder {
        var lastOutputFile: File? = null
        var stopCalls = 0
        var resetAndReleaseCalls = 0
        private var maxDurationCb: (() -> Unit)? = null
        private var maxSizeCb: (() -> Unit)? = null
        private var errorCb: ((Int, Int) -> Unit)? = null
        private var limitFired = false

        override fun configureAndStart(
            outputFile: File,
            maxDurationMs: Int,
            maxFileSizeBytes: Long,
            onMaxDurationReached: () -> Unit,
            onMaxFileSizeReached: () -> Unit,
            onError: (what: Int, extra: Int) -> Unit
        ) {
            lastOutputFile = outputFile
            maxDurationCb = onMaxDurationReached
            maxSizeCb = onMaxFileSizeReached
            errorCb = onError
            limitFired = false
        }

        fun triggerMaxDurationReached() {
            limitFired = true
            maxDurationCb?.invoke()
        }

        fun triggerMaxFileSizeReached() {
            limitFired = true
            maxSizeCb?.invoke()
        }

        fun triggerError(what: Int, extra: Int) {
            errorCb?.invoke(what, extra)
        }

        override fun stop() {
            stopCalls++
            if (throwOnStopAfterLimit && limitFired) {
                throw IllegalStateException("MediaRecorder already stopped after max duration")
            }
        }

        override fun resetAndRelease() {
            resetAndReleaseCalls++
        }
    }

    private class FakeAudioFilePlayer : AudioFilePlayer {
        var lastFile: File? = null
        var stopAndReleaseCalls = 0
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

        fun triggerPrepared() = preparedCb?.invoke()

        override fun stopAndRelease() {
            stopAndReleaseCalls++
        }
    }

    private class Stage43AudioFilePlayerFactory : AudioFilePlayerFactory {
        override fun create(): AudioFilePlayer = FakeAudioFilePlayer()
    }

    private class FakeSpeechRecognizerAdapter : SpeechRecognizerAdapter {
        var listener: RecognitionListener? = null
        var stopListeningCalls = 0
        override fun setRecognitionListener(listener: RecognitionListener) {
            this.listener = listener
        }
        override fun startListening(recognizerIntent: Intent) = Unit
        override fun stopListening() {
            stopListeningCalls++
        }
        override fun cancel() = Unit
        override fun destroy() = Unit
    }

    private class ControllableVoiceSampleSource(
        private val dir: File
    ) : VoiceSampleSource {
        private val _recordingState = MutableStateFlow(VoiceSampleRecordingState())
        override val recordingState: StateFlow<VoiceSampleRecordingState> = _recordingState.asStateFlow()

        private val _samplePlaybackState = MutableStateFlow(SamplePlaybackState())
        override val samplePlaybackState: StateFlow<SamplePlaybackState> = _samplePlaybackState.asStateFlow()

        private val _events = MutableSharedFlow<VoiceSampleEvent>(extraBufferCapacity = 8)
        override val events: SharedFlow<VoiceSampleEvent> = _events.asSharedFlow()

        override suspend fun startRecording(): Result<Unit> {
            _recordingState.value = VoiceSampleRecordingState(isRecording = true, elapsedMs = 0L)
            return Result.success(Unit)
        }

        fun emitAutoCompleted(sample: StagedVoiceSample, reason: RecordingLimitReason) {
            _recordingState.value = VoiceSampleRecordingState(isRecording = false, elapsedMs = 0L)
            _events.tryEmit(VoiceSampleEvent.RecordingAutoCompleted(sample, reason))
        }

        override suspend fun stopRecording(): Result<StagedVoiceSample> {
            _recordingState.value = VoiceSampleRecordingState()
            val file = File(dir, "manual_sample.m4a").apply { writeBytes(ByteArray(2048)) }
            return Result.success(
                StagedVoiceSample(file, "manual_sample.m4a", "audio/mp4", file.length(), 3000L, true)
            )
        }

        override suspend fun cancelRecording() {
            _recordingState.value = VoiceSampleRecordingState()
        }

        override suspend fun stagePickedAudio(uri: Uri): Result<StagedVoiceSample> =
            Result.failure(IllegalStateException("unused"))

        override fun startSamplePlayback(file: File) {
            _samplePlaybackState.value = SamplePlaybackState(isPlaying = true, errorMessage = null)
        }

        override fun stopSamplePlayback() {
            _samplePlaybackState.value = SamplePlaybackState(isPlaying = false, errorMessage = null)
        }

        override fun deleteSampleFile(file: File?) {
            if (file != null && file.exists()) file.delete()
        }

        override fun clearAllTempSamples() {
            dir.listFiles()?.forEach { if (it.isFile) it.delete() }
        }

        override fun release() {
            stopSamplePlayback()
            clearAllTempSamples()
        }
    }

    private class RetryableVoiceCatalogGateway : VoiceCatalogGateway {
        var deleteCalls = 0
        var nextCatalogResult: GatewayResult<List<VoiceProfile>> = GatewayResult.Success(emptyList())
        var nextCloneResult: GatewayResult<VoiceProfile> = GatewayResult.Unavailable("Unconfigured")

        override fun isValidGatewayUrl(rawUrl: String): Boolean = rawUrl.startsWith("https://")
        override suspend fun fetchElevenLabsVoices(gatewayUrl: String): GatewayResult<List<VoiceProfile>> = nextCatalogResult
        override suspend fun cloneElevenLabsVoice(
            gatewayUrl: String,
            voiceName: String,
            description: String,
            sampleFile: File,
            mimeType: String,
            speakerConsentConfirmed: Boolean
        ): GatewayResult<VoiceProfile> = nextCloneResult
        override suspend fun deleteCustomVoice(gatewayUrl: String, voiceId: String): GatewayResult<Unit> {
            deleteCalls++
            return GatewayResult.Success(Unit)
        }
    }

    private class Stage43AuthProvider(uid: String) : AuthSessionProvider {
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
        override suspend fun getIdToken(forceRefresh: Boolean): String? = "id-token"
        override suspend fun signOut() { _authState.value = MobAuthState(isConfigured = true) }
        override fun clearError() = Unit
        override fun release() = Unit
    }

    private class Stage43PrefsStore : PreferencesStore {
        private val baseFlow = MutableStateFlow(UserPreferences(ttsProvider = TtsProviderMode.ANDROID_NATIVE))
        private val activeUidFlow = MutableStateFlow<String?>(null)
        private val perUserSelected = mutableMapOf<String, Pair<String, String>>()
        private val perUserCustom = mutableMapOf<String, List<VoiceProfile>>()
        private val revFlow = MutableStateFlow(0)

        override val preferencesFlow: Flow<UserPreferences> = combine(baseFlow, activeUidFlow, revFlow) { base, uid, _ ->
            if (uid.isNullOrBlank()) base.copy(selectedVoiceId = "", selectedVoiceName = "")
            else {
                val sel = perUserSelected[uid]
                base.copy(selectedVoiceId = sel?.first.orEmpty(), selectedVoiceName = sel?.second.orEmpty())
            }
        }

        override val customVoicesFlow: Flow<List<VoiceProfile>> = combine(activeUidFlow, revFlow) { uid, _ ->
            if (uid.isNullOrBlank()) emptyList() else perUserCustom[uid].orEmpty()
        }

        override suspend fun setActiveVoiceUser(uid: String?) { activeUidFlow.value = uid?.trim()?.takeIf { it.isNotEmpty() } }
        override suspend fun setSelectedVoice(voiceId: String, voiceName: String) {
            val uid = activeUidFlow.value ?: return
            perUserSelected[uid] = voiceId to voiceName
            revFlow.update { it + 1 }
        }
        override suspend fun clearSelectedVoice() {
            val uid = activeUidFlow.value ?: return
            perUserSelected[uid] = "" to ""
            revFlow.update { it + 1 }
        }
        override suspend fun saveCustomVoiceProfile(voice: VoiceProfile) {
            val uid = activeUidFlow.value ?: return
            perUserCustom[uid] = listOf(voice.copy(isCustom = true, ownerUid = uid)) +
                perUserCustom[uid].orEmpty().filterNot { it.voiceId == voice.voiceId }
            revFlow.update { it + 1 }
        }
        override suspend fun removeCustomVoiceProfile(voiceId: String) = Unit
        override suspend fun setUserName(name: String) = Unit
        override suspend fun setPreferredMode(mode: InteractionMode) = Unit
        override suspend fun setTtsEnabled(enabled: Boolean) = Unit
        override suspend fun setSttProvider(provider: SttProviderMode) = Unit
        override suspend fun setTtsProvider(provider: TtsProviderMode) = Unit
        override suspend fun setSpeechRate(rate: SpeechRateOption) = Unit
        override suspend fun setVoiceGatewayUrl(url: String) = baseFlow.update { it.copy(voiceGatewayUrl = url) }
        override suspend fun setLanguage(language: MobLanguage) = Unit
        override suspend fun setNotificationsEnabled(enabled: Boolean) = Unit
        override suspend fun setTextScale(scale: TextScaleOption) = Unit
        override suspend fun setHighContrastBorders(enabled: Boolean) = Unit
        override suspend fun setHapticsEnabled(enabled: Boolean) = Unit
        override suspend fun setSaveHistoryLocally(enabled: Boolean) = Unit
        override suspend fun setCloudAiConsent(enabled: Boolean) = baseFlow.update { it.copy(cloudAiConsent = enabled) }
        override suspend fun setCloudVoiceConsent(enabled: Boolean) = baseFlow.update { it.copy(cloudVoiceConsent = enabled) }
        override suspend fun setGoogleDriveConnection(connected: Boolean, accountEmail: String) = Unit
        override suspend fun setAutoBackupEnabled(enabled: Boolean) = Unit
        override suspend fun updateBackupStatus(timestampMs: Long, sizeBytes: Long, statusMessage: String) = Unit
        override suspend fun setHasRecoveryCredential(configured: Boolean) = Unit
        override suspend fun saveWrappedRecoveryBundle(wrappedBundleJson: String) = Unit
        override suspend fun readWrappedRecoveryBundle(): String? = null
        override suspend fun clearWrappedRecoveryBundle() = Unit
        override suspend fun applyRestoredPreferences(restored: UserPreferences) = Unit
    }

    private class SpySpeechService : SpeechService {
        override val state: StateFlow<SpeechState> = MutableStateFlow(SpeechState())
        var cancelCalls = 0
        override fun isRecognitionAvailable(): Boolean = true
        override fun startListening(providerMode: SttProviderMode, gatewayUrl: String, languageTag: String, onFinalResult: (String) -> Unit) = Unit
        override fun stopListening() = Unit
        override fun cancel() { cancelCalls++ }
        override fun clearError() = Unit
        override fun release() = Unit
    }

    private class SpyVoiceOutputService : VoiceOutputService {
        override val outputState: StateFlow<VoiceOutputState> = MutableStateFlow(VoiceOutputState())
        var stopCalls = 0
        override fun speak(text: String, providerMode: TtsProviderMode, gatewayUrl: String, languageTag: String, speechRate: Float, messageId: String?, voiceId: String, userId: String) = Unit
        override fun repeat(providerMode: TtsProviderMode, gatewayUrl: String, languageTag: String, speechRate: Float, messageId: String?, voiceId: String, userId: String) = Unit
        override fun stop() { stopCalls++ }
        override fun clearNotice() = Unit
        override fun release() = Unit
    }

    private class Stage43NativeVoiceDelegate : NativeVoiceDelegate {
        override val outputState: StateFlow<VoiceOutputState> = MutableStateFlow(VoiceOutputState())
        override fun speak(text: String, providerMode: TtsProviderMode, gatewayUrl: String, languageTag: String, speechRate: Float, messageId: String?, voiceId: String, userId: String) = Unit
        override fun repeat(providerMode: TtsProviderMode, gatewayUrl: String, languageTag: String, speechRate: Float, messageId: String?, voiceId: String, userId: String) = Unit
        override fun stop() = Unit
        override fun clearNotice() = Unit
        override fun release() = Unit
    }

    private class Stage43RecordingNativeSpeech : NativeSpeechDelegate {
        override val state: StateFlow<SpeechState> = MutableStateFlow(SpeechState())
        override fun isRecognitionAvailable(): Boolean = true
        override fun startWithPreservedPrefix(languageTag: String, prefix: String, notice: String?, onFinalResult: (String) -> Unit) = Unit
        override fun stopListening() = Unit
        override fun cancel() = Unit
        override fun clearError() = Unit
        override fun release() = Unit
    }

    private class Stage43FakePcmCapture : PcmAudioCapture {
        override val isInitialized: Boolean = true
        override val isRecording: Boolean = false
        override fun startRecording() = Unit
        override fun read(buffer: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int = -1
        override fun stopAndRelease() = Unit
    }

    private class Stage43FakeWebSocket : WebSocket {
        override fun request(): Request = Request.Builder().url("https://api.elevenlabs.io").build()
        override fun queueSize(): Long = 0L
        override fun send(text: String): Boolean = true
        override fun send(bytes: ByteString): Boolean = true
        override fun close(code: Int, reason: String?): Boolean = true
        override fun cancel() = Unit
    }

    private class Stage43AssistantService : AssistantService {
        override suspend fun sendMessage(userMessage: String, history: List<ChatMessage>, preferredMode: InteractionMode, language: MobLanguage): AssistantResponse =
            AssistantResponse("ok", InteractionMode.CONVERSATION, null)
    }

    private class Stage43NoOpDao : ConversationDao {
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
