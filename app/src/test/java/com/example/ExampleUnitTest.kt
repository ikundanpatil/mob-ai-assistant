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
import com.example.services.FastApiAssistantService
import com.example.model.ChatMessage
import com.example.model.DeviceAction
import com.example.model.DeviceActionType
import com.example.model.HistoryDateGroup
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
import com.example.services.AssistantResponse
import com.example.services.AssistantService
import com.example.services.DeviceActionExecutor
import com.example.services.HybridSpeechService
import com.example.services.SpeechService
import com.example.services.SpeechState
import com.example.services.VoiceOutputService
import com.example.services.VoiceOutputState
import com.example.viewmodel.MobViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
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
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ExampleUnitTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun testRepo(dao: ConversationDao = FakeConversationDao()): ConversationRepository =
        ConversationRepository(
            dao = dao,
            cryptoManager = LocalCryptoManager.createInMemoryForTesting(),
            cpuDispatcher = testDispatcher,
            ioDispatcher = testDispatcher
        )

    @Test
    fun `submitting message transitions through thinking to conversation and saves messages`() = runTest(testDispatcher) {
        val dao = FakeConversationDao()
        val tts = FakeVoiceOutputService()
        val prefs = FakePreferencesStore()
        prefs.setCloudVoiceConsent(true)
        prefs.setTtsProvider(TtsProviderMode.FISH_AUDIO)
        prefs.setVoiceGatewayUrl("https://voice-gateway.example.com")
        prefs.setLanguage(MobLanguage.HINDI)
        prefs.setSpeechRate(SpeechRateOption.SLOW)

        val viewModel = MobViewModel(
            conversationRepository = testRepo(dao),
            preferencesRepository = prefs,
            speechService = FakeSpeechService(),
            voiceOutputService = tts,
            assistantService = FakeAssistantService(
                Result.success(
                    AssistantResponse(
                        reply = "Sure! Where would you like to go?",
                        mode = InteractionMode.CONVERSATION,
                        action = null
                    )
                )
            )
        )
        val collectJob = launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        viewModel.onDraftChanged("Book a ride for me.")
        viewModel.submitDraftMessage()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(MobDestination.CONVERSATION, state.destination)
        assertEquals(InteractionOverlayState.NONE, state.overlayState)
        assertEquals("", state.draftText)
        assertNotNull(state.activeConversationId)
        assertEquals(2, state.messages.size)
        assertEquals(MessageSender.USER, state.messages[0].sender)
        assertEquals("Book a ride for me.", state.messages[0].content)
        assertEquals(MessageSender.MOB, state.messages[1].sender)
        assertEquals("Sure! Where would you like to go?", state.messages[1].content)
        assertEquals("Sure! Where would you like to go?", tts.lastSpoken)
        assertEquals(TtsProviderMode.FISH_AUDIO, tts.lastProvider)
        assertEquals("https://voice-gateway.example.com", tts.lastGatewayUrl)
        assertEquals("hi-IN", tts.lastLanguageTag)
        assertEquals(SpeechRateOption.SLOW.rate, tts.lastSpeechRate, 0.001f)

        collectJob.cancel()
    }

    @Test
    fun `cancelling listening restores prior destination and stops speech recognition`() = runTest(testDispatcher) {
        val speech = FakeSpeechService()
        val viewModel = MobViewModel(
            conversationRepository = testRepo(),
            preferencesRepository = FakePreferencesStore(),
            speechService = speech,
            voiceOutputService = FakeVoiceOutputService(),
            assistantService = FakeAssistantService(
                Result.success(
                    AssistantResponse(
                        reply = "Opening dialer.",
                        mode = InteractionMode.COMMAND,
                        action = DeviceAction(DeviceActionType.DIAL_PHONE, "Open Dialer", "Rahul")
                    )
                )
            )
        )
        val collectJob = launch { viewModel.uiState.collect() }

        viewModel.startVoiceListening()
        advanceUntilIdle()
        assertEquals(MobDestination.HOME, viewModel.uiState.value.destination)
        assertEquals(InteractionOverlayState.LISTENING, viewModel.uiState.value.overlayState)
        assertTrue(speech.state.value.isListening)

        viewModel.cancelActiveOverlay()
        advanceUntilIdle()
        assertEquals(MobDestination.HOME, viewModel.uiState.value.destination)
        assertEquals(InteractionOverlayState.NONE, viewModel.uiState.value.overlayState)
        assertFalse(speech.state.value.isListening)

        collectJob.cancel()
    }

    @Test
    fun `stt mid-session fallback preserves committed transcript and submits combined text`() = runTest(testDispatcher) {
        val speech = FakeSpeechService()
        val assistant = FakeAssistantService(
            Result.success(AssistantResponse("Calling Rahul.", InteractionMode.COMMAND, null))
        )
        val viewModel = MobViewModel(
            conversationRepository = testRepo(),
            preferencesRepository = FakePreferencesStore(),
            speechService = speech,
            voiceOutputService = FakeVoiceOutputService(),
            assistantService = assistant
        )
        val collectJob = launch { viewModel.uiState.collect() }

        viewModel.startVoiceListening()
        advanceUntilIdle()

        // Simulate mid-session ElevenLabs disconnect preserving prefix and finishing on native fallback
        speech.simulateMidSessionFallback(
            preservedPrefix = "Hi MOB",
            fallbackNotice = "Cloud transcription interrupted — continuing with Android SpeechRecognizer."
        )
        advanceUntilIdle()
        assertEquals("Android SpeechRecognizer", viewModel.uiState.value.speechState.activeEngineLabel)
        assertEquals("Hi MOB", viewModel.uiState.value.speechState.partialText)
        assertNotNull(viewModel.uiState.value.speechState.statusNotice)

        speech.completeWith("Hi MOB call Rahul")
        advanceUntilIdle()
        assertEquals("Hi MOB call Rahul", assistant.lastUserMessage)
        assertEquals(MobDestination.CONVERSATION, viewModel.uiState.value.destination)

        collectJob.cancel()
    }

    @Test
    fun `assistant failure surfaces explicit error and supports retry`() = runTest(testDispatcher) {
        val assistant = FakeAssistantService(
            Result.failure(IllegalStateException("Network unavailable"))
        )
        val viewModel = MobViewModel(
            conversationRepository = testRepo(),
            preferencesRepository = FakePreferencesStore(),
            speechService = FakeSpeechService(),
            voiceOutputService = FakeVoiceOutputService(),
            assistantService = assistant
        )
        val collectJob = launch { viewModel.uiState.collect() }

        viewModel.onDraftChanged("How do I make a UPI payment?")
        viewModel.submitDraftMessage()
        advanceUntilIdle()

        assertEquals("Network unavailable", viewModel.uiState.value.errorMessage)
        assertEquals("How do I make a UPI payment?", viewModel.uiState.value.lastFailedPrompt)

        assistant.nextResult = Result.success(
            AssistantResponse(
                reply = "Step 1: Open your UPI app.",
                mode = InteractionMode.CONVERSATION,
                action = null
            )
        )
        viewModel.retryLastFailedPrompt()
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.errorMessage)
        assertEquals(2, viewModel.uiState.value.messages.size)
        assertEquals("Step 1: Open your UPI app.", viewModel.uiState.value.messages[1].content)

        collectJob.cancel()
    }

    @Test
    fun `ephemeral mode when saveHistoryLocally is false keeps messages in memory without dao writes`() = runTest(testDispatcher) {
        val dao = FakeConversationDao()
        val prefs = FakePreferencesStore()
        prefs.setSaveHistoryLocally(false)
        val viewModel = MobViewModel(
            conversationRepository = testRepo(dao),
            preferencesRepository = prefs,
            speechService = FakeSpeechService(),
            voiceOutputService = FakeVoiceOutputService(),
            assistantService = FakeAssistantService(
                Result.success(AssistantResponse("Temporary answer.", InteractionMode.CONVERSATION, null))
            )
        )
        val collectJob = launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        viewModel.onDraftChanged("Private question")
        viewModel.submitDraftMessage()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isEphemeralSession)
        assertEquals(2, viewModel.uiState.value.messages.size)
        assertEquals(0, viewModel.uiState.value.totalSavedCount)
        assertEquals(0, dao.savedConversationCount())

        collectJob.cancel()
    }

    @Test
    fun `history search date grouping delete and clear all history work accurately`() = runTest(testDispatcher) {
        val now = 1_750_000_000_000L
        val oneDay = 24 * 60 * 60 * 1000L
        val dao = FakeConversationDao()
        dao.upsertConversation(ConversationEntity("c1", "Call Rahul", now - 10_000L, now - 10_000L, ownerUid = "uid-test"))
        dao.upsertConversation(ConversationEntity("c2", "Medicine Alarm", now - oneDay, now - oneDay, ownerUid = "uid-test"))
        dao.upsertConversation(ConversationEntity("c3", "UPI Help", now - 3 * oneDay, now - 3 * oneDay, ownerUid = "uid-test"))
        dao.upsertConversation(ConversationEntity("c4", "Old Cab Ride", now - 20 * oneDay, now - 20 * oneDay, ownerUid = "uid-test"))

        val viewModel = MobViewModel(
            conversationRepository = testRepo(dao),
            preferencesRepository = FakePreferencesStore(),
            speechService = FakeSpeechService(),
            voiceOutputService = FakeVoiceOutputService(),
            assistantService = FakeAssistantService(
                Result.success(AssistantResponse("Ok", InteractionMode.CONVERSATION, null))
            ),
            currentTimeMillisProvider = { now },
            authSessionProvider = SignedInTestAuthProvider("uid-test")
        )
        val collectJob = launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        val sections = viewModel.uiState.value.groupedHistory
        assertEquals(
            listOf(
                HistoryDateGroup.TODAY,
                HistoryDateGroup.YESTERDAY,
                HistoryDateGroup.EARLIER_THIS_WEEK,
                HistoryDateGroup.OLDER
            ),
            sections.map { it.group }
        )

        viewModel.onHistorySearchQueryChanged("Medicine")
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.groupedHistory.size)
        assertEquals("c2", viewModel.uiState.value.groupedHistory.first().items.first().id)

        viewModel.onHistorySearchQueryChanged("")
        viewModel.deleteConversation("c2")
        advanceUntilIdle()
        assertEquals(3, viewModel.uiState.value.totalSavedCount)

        viewModel.clearAllHistory()
        advanceUntilIdle()
        assertEquals(0, viewModel.uiState.value.totalSavedCount)
        assertTrue(viewModel.uiState.value.groupedHistory.isEmpty())

        collectJob.cancel()
    }

    @Test
    fun `tts repeat and stop and three-destination navigation work cleanly`() = runTest(testDispatcher) {
        val tts = FakeVoiceOutputService()
        val viewModel = MobViewModel(
            conversationRepository = testRepo(),
            preferencesRepository = FakePreferencesStore(),
            speechService = FakeSpeechService(),
            voiceOutputService = tts,
            assistantService = FakeAssistantService(
                Result.success(AssistantResponse("Hello there!", InteractionMode.CONVERSATION, null))
            )
        )
        val collectJob = launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        viewModel.speakMessage("Hello there!")
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.voiceOutputState.isSpeaking)
        viewModel.stopSpeaking()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.voiceOutputState.isSpeaking)
        viewModel.repeatLastSpoken()
        advanceUntilIdle()
        assertEquals(2, tts.speakCount)

        viewModel.navigateTo(MobDestination.HISTORY)
        advanceUntilIdle()
        assertEquals(MobDestination.HISTORY, viewModel.uiState.value.destination)

        viewModel.startVoiceListening()
        advanceUntilIdle()
        assertEquals(MobDestination.HOME, viewModel.uiState.value.destination)
        assertEquals(InteractionOverlayState.LISTENING, viewModel.uiState.value.overlayState)

        viewModel.navigateTo(MobDestination.CONVERSATION)
        advanceUntilIdle()
        assertEquals(MobDestination.CONVERSATION, viewModel.uiState.value.destination)
        assertEquals(InteractionOverlayState.NONE, viewModel.uiState.value.overlayState)

        collectJob.cancel()
    }

    @Test
    fun `calculatePcmRmsNormalized scales silence to zero and loud signal within unit range`() {
        val silence = ShortArray(1600) { 0 }
        assertEquals(0f, HybridSpeechService.calculatePcmRmsNormalized(silence, silence.size), 0.001f)

        val loud = ShortArray(1600) { idx -> if (idx % 2 == 0) 24000 else -24000 }
        val loudRms = HybridSpeechService.calculatePcmRmsNormalized(loud, loud.size)
        assertTrue("Expected positive RMS for loud buffer, got $loudRms", loudRms in 0.7f..1.0f)
    }

    @Test
    fun `device action validation sanitizes valid commands and blocks malformed payloads`() {
        val validPhone = DeviceActionExecutor.validateAndSanitize(
            DeviceAction(DeviceActionType.DIAL_PHONE, "Open Dialer", "+91 98765 43210")
        )
        assertNotNull(validPhone)
        assertEquals("+919876543210", validPhone?.payload)
        assertTrue(validPhone?.requiresConfirmation == true)

        val validAlarm = DeviceActionExecutor.validateAndSanitize(
            DeviceAction(DeviceActionType.SET_ALARM, "Set Alarm", "20:05|Take medicine")
        )
        assertNotNull(validAlarm)
        assertEquals("20:05|Take medicine", validAlarm?.payload)

        val invalidAlarm = DeviceActionExecutor.validateAndSanitize(
            DeviceAction(DeviceActionType.SET_ALARM, "Set Alarm", "99:75|Bad")
        )
        assertNull(invalidAlarm)

        val invalidBlankMaps = DeviceActionExecutor.validateAndSanitize(
            DeviceAction(DeviceActionType.OPEN_MAPS, "Open Maps", "   ")
        )
        assertNull(invalidBlankMaps)
    }

    @Test
    fun `retrying failed prompt does not duplicate user message in assistant history`() = runTest(testDispatcher) {
        val dao = FakeConversationDao()
        val assistant = FakeAssistantService(
            Result.failure(IllegalStateException("Temporary outage"))
        )
        val viewModel = MobViewModel(
            conversationRepository = testRepo(dao),
            preferencesRepository = FakePreferencesStore(),
            speechService = FakeSpeechService(),
            voiceOutputService = FakeVoiceOutputService(),
            assistantService = assistant
        )
        val collectJob = launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        // First turn succeeds so history already has 2 messages
        assistant.nextResult = Result.success(AssistantResponse("Hello! How can I help?", InteractionMode.CONVERSATION, null))
        viewModel.onDraftChanged("Hi MOB")
        viewModel.submitDraftMessage()
        advanceUntilIdle()

        // Second turn fails
        assistant.nextResult = Result.failure(IllegalStateException("Temporary outage"))
        viewModel.onDraftChanged("How do I book a cab?")
        viewModel.submitDraftMessage()
        advanceUntilIdle()
        assertEquals(listOf("Hi MOB", "Hello! How can I help?"), assistant.lastHistory?.map { it.content })

        // Retry after failure -> trailing failed user message must NOT be duplicated in history sent to Gemini
        assistant.nextResult = Result.success(AssistantResponse("Open your cab app.", InteractionMode.CONVERSATION, null))
        viewModel.retryLastFailedPrompt()
        advanceUntilIdle()

        assertEquals("How do I book a cab?", assistant.lastUserMessage)
        assertEquals(
            "Retry must not resend the failed prompt inside history",
            listOf("Hi MOB", "Hello! How can I help?"),
            assistant.lastHistory?.map { it.content }
        )
        assertEquals(
            listOf("Hi MOB", "Hello! How can I help?", "How do I book a cab?", "Open your cab app."),
            viewModel.uiState.value.messages.map { it.content }
        )

        collectJob.cancel()
    }

    @Test
    fun `openConversation cancels previous request and ignores delayed response from old conversation`() = runTest(testDispatcher) {
        val now = 1_750_000_000_000L
        val dao = FakeConversationDao()
        dao.upsertConversation(ConversationEntity("conv_a", "Conv A", now, now, ownerUid = "uid-test"))
        dao.insertMessage(MessageEntity("ma1", "conv_a", "USER", "Old A user", "CONVERSATION", null, null, null, now, ownerUid = "uid-test"))
        dao.upsertConversation(ConversationEntity("conv_b", "Conv B", now, now, ownerUid = "uid-test"))
        dao.insertMessage(MessageEntity("mb1", "conv_b", "USER", "Conv B question", "CONVERSATION", null, null, null, now, ownerUid = "uid-test"))
        dao.insertMessage(MessageEntity("mb2", "conv_b", "MOB", "Conv B answer", "CONVERSATION", null, null, null, now + 1, ownerUid = "uid-test"))

        val assistant = FakeAssistantService(
            Result.success(AssistantResponse("Stale reply for A", InteractionMode.CONVERSATION, null))
        )
        val tts = FakeVoiceOutputService()
        val viewModel = MobViewModel(
            conversationRepository = testRepo(dao),
            preferencesRepository = FakePreferencesStore(),
            speechService = FakeSpeechService(),
            voiceOutputService = tts,
            assistantService = assistant,
            authSessionProvider = SignedInTestAuthProvider("uid-test")
        )
        val collectJob = launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        viewModel.openConversation("conv_a")
        advanceUntilIdle()
        val gate = CompletableDeferred<Unit>()
        assistant.pauseGate = gate

        viewModel.onDraftChanged("Slow question in A")
        viewModel.submitDraftMessage()
        // Advance only until assistant suspends on gate
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isSending)

        // User switches to Conv B while Conv A is still awaiting response
        viewModel.openConversation("conv_b")
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isSending)
        assertEquals("conv_b", viewModel.uiState.value.activeConversationId)

        // Complete the old gate (even if response resolved before/during cancellation)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals("conv_b", viewModel.uiState.value.activeConversationId)
        assertEquals(listOf("Conv B question", "Conv B answer"), viewModel.uiState.value.messages.map { it.content })
        assertFalse(dao.getMessagesOnce("uid-test", "conv_a").any { it.content == "Stale reply for A" })
        assertFalse(dao.getMessagesOnce("uid-test", "conv_b").any { it.content == "Stale reply for A" })
        assertNull(tts.lastSpoken)

        collectJob.cancel()
    }

    @Test
    fun `disabling saveHistoryLocally mid-conversation preserves visible messages without persisting new ones`() = runTest(testDispatcher) {
        val dao = FakeConversationDao()
        val prefs = FakePreferencesStore()
        val assistant = FakeAssistantService(
            Result.success(AssistantResponse("First saved reply.", InteractionMode.CONVERSATION, null))
        )
        val repo = testRepo(dao)
        val viewModel = MobViewModel(
            conversationRepository = repo,
            preferencesRepository = prefs,
            speechService = FakeSpeechService(),
            voiceOutputService = FakeVoiceOutputService(),
            assistantService = assistant,
            authSessionProvider = SignedInTestAuthProvider("uid-test")
        )
        val collectJob = launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        // Turn 1 with saving enabled -> saved encrypted to Room
        viewModel.onDraftChanged("Saved question 1")
        viewModel.submitDraftMessage()
        advanceUntilIdle()
        val convId = viewModel.uiState.value.activeConversationId!!
        assertEquals(2, viewModel.uiState.value.messages.size)
        assertEquals(2, dao.getMessagesOnce("uid-test", convId).size)
        assertTrue(dao.getMessagesOnce("uid-test", convId).all { it.content.startsWith("enc:v1:") })

        // Disable History Saving mid-conversation
        viewModel.setSaveHistoryLocally(false)
        advanceUntilIdle()
        // Saved messages must remain visible immediately
        assertEquals(2, viewModel.uiState.value.messages.size)

        // Turn 2 after disabling saving -> existing messages preserved in UI & AI history, new turn not written to Room
        assistant.nextResult = Result.success(AssistantResponse("Private follow-up reply.", InteractionMode.CONVERSATION, null))
        viewModel.onDraftChanged("Private question 2")
        viewModel.submitDraftMessage()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isEphemeralSession)
        assertEquals(
            listOf("Saved question 1", "First saved reply.", "Private question 2", "Private follow-up reply."),
            viewModel.uiState.value.messages.map { it.content }
        )
        assertEquals(
            listOf("Saved question 1", "First saved reply."),
            assistant.lastHistory?.map { it.content }
        )
        // Room still retains only the original 2 encrypted messages and decrypts them accurately
        assertEquals(2, dao.getMessagesOnce("uid-test", convId).size)
        assertEquals(
            listOf("Saved question 1", "First saved reply."),
            repo.getMessagesOnce(convId).map { it.content }
        )

        collectJob.cancel()
    }

    @Test
    fun `disabling cloudVoiceConsent forces native STT and TTS even when gateway url is configured`() = runTest(testDispatcher) {
        val prefs = FakePreferencesStore()
        prefs.setVoiceGatewayUrl("https://voice-gateway.example.com")
        prefs.setSttProvider(SttProviderMode.AUTO)
        prefs.setTtsProvider(TtsProviderMode.ELEVENLABS)
        prefs.setCloudVoiceConsent(false)

        val speech = FakeSpeechService()
        val tts = FakeVoiceOutputService()
        val viewModel = MobViewModel(
            conversationRepository = testRepo(),
            preferencesRepository = prefs,
            speechService = speech,
            voiceOutputService = tts,
            assistantService = FakeAssistantService(
                Result.success(AssistantResponse("Hello locally", InteractionMode.CONVERSATION, null))
            )
        )
        val collectJob = launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        viewModel.startVoiceListening()
        advanceUntilIdle()
        assertEquals("Android SpeechRecognizer", viewModel.uiState.value.speechState.activeEngineLabel)
        viewModel.cancelActiveOverlay()

        viewModel.onDraftChanged("Hi")
        viewModel.submitDraftMessage()
        advanceUntilIdle()

        assertEquals(TtsProviderMode.ANDROID_NATIVE, tts.lastProvider)
        assertEquals("", tts.lastGatewayUrl)

        collectJob.cancel()
    }

    @Test
    fun `disabling cloudAiConsent routes queries to LocalOfflineAssistant with zero cloud calls`() = runTest(testDispatcher) {
        val prefs = FakePreferencesStore()
        prefs.setCloudAiConsent(false)
        val assistant = FakeAssistantService(
            Result.failure(AssertionError("Cloud AssistantService must not be called when cloudAiConsent is false"))
        )
        val tts = FakeVoiceOutputService()
        val viewModel = MobViewModel(
            conversationRepository = testRepo(),
            preferencesRepository = prefs,
            speechService = FakeSpeechService(),
            voiceOutputService = tts,
            assistantService = assistant
        )
        val collectJob = launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        viewModel.onDraftChanged("Call 9876543210")
        viewModel.submitDraftMessage()
        advanceUntilIdle()

        assertNull("Cloud assistant must not receive message", assistant.lastUserMessage)
        val mobMsg = viewModel.uiState.value.messages.last()
        assertEquals(MessageSender.MOB, mobMsg.sender)
        assertEquals(DeviceActionType.DIAL_PHONE, mobMsg.action?.type)
        assertEquals("9876543210", mobMsg.action?.payload)
        assertEquals(mobMsg.id, tts.lastMessageId)
        assertEquals(mobMsg.id, viewModel.uiState.value.voiceOutputState.speakingMessageId)

        collectJob.cancel()
    }

    @Test
    fun `assistantService downgrades malformed or mixed dial payload to clarification question`() {
        val svc = FastApiAssistantService()
        val mixedJson = """
            {
              "reply": "Calling Rahul 101 now.",
              "mode": "COMMAND",
              "actionType": "DIAL_PHONE",
              "actionLabel": "Open Dialer",
              "actionPayload": {"contactName": "Rahul 101"}
            }
        """.trimIndent()
        val parsed = svc.parseStructuredResponse(mixedJson)
        assertEquals(InteractionMode.CONVERSATION, parsed.mode)
        assertNull(parsed.action)
        assertTrue(parsed.reply.contains("confirm", ignoreCase = true) || parsed.reply.contains("?"))
    }

    private class FakeConversationDao : ConversationDao {
        private val conversations = MutableStateFlow<List<ConversationEntity>>(emptyList())
        private val messages = MutableStateFlow<List<MessageEntity>>(emptyList())

        fun savedConversationCount(): Int = conversations.value.size

        override fun observeConversationCount(ownerUid: String): Flow<Int> =
            conversations.map { list ->
                if (ownerUid.isBlank()) 0 else list.count { it.ownerUid == ownerUid }
            }

        override fun observeConversationsWithPreview(ownerUid: String): Flow<List<ConversationWithPreviewRow>> =
            combineRows(ownerUid, "")

        override fun searchConversationsWithPreview(ownerUid: String, query: String): Flow<List<ConversationWithPreviewRow>> =
            combineRows(ownerUid, query.replace("\\%", "%").replace("\\_", "_").replace("\\\\", "\\"))

        private fun combineRows(ownerUid: String, query: String): Flow<List<ConversationWithPreviewRow>> =
            conversations.map { list ->
                if (ownerUid.isBlank()) return@map emptyList()
                val msgSnapshot = messages.value.filter { it.ownerUid == ownerUid }
                list.filter { it.ownerUid == ownerUid }
                    .sortedByDescending { it.updatedAt }
                    .filter { conv ->
                        if (query.isBlank()) true
                        else conv.title.contains(query, ignoreCase = true) ||
                            msgSnapshot.any { it.conversationId == conv.id && it.content.contains(query, ignoreCase = true) }
                    }
                    .map { conv ->
                        val preview = msgSnapshot.filter { it.conversationId == conv.id }
                            .maxByOrNull { it.timestamp }?.content
                        ConversationWithPreviewRow(
                            id = conv.id,
                            title = conv.title,
                            createdAt = conv.createdAt,
                            updatedAt = conv.updatedAt,
                            lastMessagePreview = preview,
                            ownerUid = conv.ownerUid
                        )
                    }
            }

        override fun observeMessages(ownerUid: String, conversationId: String): Flow<List<MessageEntity>> =
            messages.map { list ->
                list.filter { ownerUid.isNotBlank() && it.ownerUid == ownerUid && it.conversationId == conversationId }
            }

        override fun observeAllMessages(ownerUid: String): Flow<List<MessageEntity>> =
            messages.map { list -> list.filter { ownerUid.isNotBlank() && it.ownerUid == ownerUid } }

        override suspend fun getAllConversationsOnce(ownerUid: String): List<ConversationEntity> =
            if (ownerUid.isBlank()) emptyList() else conversations.value.filter { it.ownerUid == ownerUid }.sortedByDescending { it.updatedAt }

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

        override suspend fun getAllConversationsForEncryptionMigrationOnce(): List<ConversationEntity> =
            conversations.value.sortedByDescending { it.updatedAt }

        override suspend fun getAllMessagesForEncryptionMigrationOnce(): List<MessageEntity> =
            messages.value

        override suspend fun upsertConversation(conversation: ConversationEntity) {
            conversations.value = conversations.value.filterNot { it.id == conversation.id } + conversation
        }

        override suspend fun upsertConversations(conversations: List<ConversationEntity>) {
            conversations.forEach { conv ->
                this.conversations.value = this.conversations.value.filterNot { it.id == conv.id } + conv
            }
        }

        override suspend fun insertMessage(message: MessageEntity) {
            messages.value = messages.value.filterNot { it.id == message.id } + message
        }

        override suspend fun insertMessages(messages: List<MessageEntity>) {
            messages.forEach { msg ->
                this.messages.value = this.messages.value.filterNot { it.id == msg.id } + msg
            }
        }

        override suspend fun updateConversationMeta(ownerUid: String, id: String, title: String, updatedAt: Long) {
            if (ownerUid.isBlank()) return
            conversations.value = conversations.value.map {
                if (it.id == id && it.ownerUid == ownerUid) it.copy(title = title, updatedAt = updatedAt) else it
            }
        }

        override suspend fun touchConversation(ownerUid: String, id: String, updatedAt: Long) {
            if (ownerUid.isBlank()) return
            conversations.value = conversations.value.map {
                if (it.id == id && it.ownerUid == ownerUid) it.copy(updatedAt = updatedAt) else it
            }
        }

        override suspend fun deleteMessagesForConversation(ownerUid: String, id: String) {
            if (ownerUid.isBlank()) return
            messages.value = messages.value.filterNot { it.conversationId == id && it.ownerUid == ownerUid }
        }

        override suspend fun deleteConversationRowById(ownerUid: String, id: String) {
            if (ownerUid.isBlank()) return
            conversations.value = conversations.value.filterNot { it.id == id && it.ownerUid == ownerUid }
        }

        override suspend fun deleteConversationById(ownerUid: String, id: String) {
            deleteMessagesForConversation(ownerUid, id)
            deleteConversationRowById(ownerUid, id)
        }

        override suspend fun deleteAllMessagesForOwner(ownerUid: String) {
            if (ownerUid.isBlank()) return
            messages.value = messages.value.filterNot { it.ownerUid == ownerUid }
        }

        override suspend fun deleteAllConversationsForOwner(ownerUid: String) {
            if (ownerUid.isBlank()) return
            conversations.value = conversations.value.filterNot { it.ownerUid == ownerUid }
        }

        override suspend fun clearAllHistory(ownerUid: String) {
            deleteAllMessagesForOwner(ownerUid)
            deleteAllConversationsForOwner(ownerUid)
        }

        override suspend fun replaceAllConversationsAndMessagesForOwner(
            ownerUid: String,
            conversations: List<ConversationEntity>,
            messages: List<MessageEntity>
        ) {
            if (ownerUid.isBlank()) return
            deleteAllMessagesForOwner(ownerUid)
            deleteAllConversationsForOwner(ownerUid)
            upsertConversations(conversations)
            insertMessages(messages)
        }

        override suspend fun upsertConversationsAndMessages(
            conversations: List<ConversationEntity>,
            messages: List<MessageEntity>
        ) {
            upsertConversations(conversations)
            insertMessages(messages)
        }

        override suspend fun getBackupEstimateRow(ownerUid: String): com.example.data.local.BackupEstimateRow =
            com.example.data.local.BackupEstimateRow()
    }

    private class SignedInTestAuthProvider(uid: String) : AuthSessionProvider {
        private val _authState = MutableStateFlow(
            MobAuthState(
                user = AuthenticatedUser(uid = uid, email = "$uid@example.com"),
                isConfigured = true
            )
        )
        override val authState: StateFlow<MobAuthState> = _authState.asStateFlow()
        override suspend fun attemptSilentSignIn() = Unit
        override suspend fun signInWithGoogle(activityContext: Context?) = Unit
        override suspend fun refreshSessionIfNeeded() = Unit
        override suspend fun getIdToken(forceRefresh: Boolean): String? = "tok"
        override suspend fun signOut() { _authState.value = MobAuthState(isConfigured = true) }
        override fun clearError() = Unit
        override fun release() = Unit
    }

    private class FakePreferencesStore : PreferencesStore {
        private val flow = MutableStateFlow(UserPreferences())
        override val preferencesFlow: Flow<UserPreferences> = flow
        override val customVoicesFlow: Flow<List<VoiceProfile>> = flowOf(emptyList())
        private var recoveryBundle: String? = null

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
        override suspend fun setSelectedVoice(voiceId: String, voiceName: String) =
            flow.update { it.copy(selectedVoiceId = voiceId, selectedVoiceName = voiceName, ttsProvider = TtsProviderMode.ELEVENLABS) }
        override suspend fun clearSelectedVoice() =
            flow.update { it.copy(selectedVoiceId = "", selectedVoiceName = "", ttsProvider = TtsProviderMode.ANDROID_NATIVE) }
        override suspend fun saveCustomVoiceProfile(voice: VoiceProfile) = Unit
        override suspend fun removeCustomVoiceProfile(voiceId: String) = Unit
        override suspend fun setCloudAiConsent(enabled: Boolean) = flow.update { it.copy(cloudAiConsent = enabled) }
        override suspend fun setCloudVoiceConsent(enabled: Boolean) = flow.update { it.copy(cloudVoiceConsent = enabled) }
        override suspend fun setGoogleDriveConnection(connected: Boolean, accountEmail: String) =
            flow.update { it.copy(googleDriveConnected = connected, googleDriveAccountEmail = accountEmail) }
        override suspend fun setAutoBackupEnabled(enabled: Boolean) =
            flow.update { it.copy(autoBackupEnabled = enabled) }
        override suspend fun updateBackupStatus(timestampMs: Long, sizeBytes: Long, statusMessage: String) =
            flow.update {
                it.copy(
                    lastBackupTimestampMs = timestampMs,
                    lastBackupSizeBytes = sizeBytes,
                    lastBackupStatus = statusMessage
                )
            }
        override suspend fun setHasRecoveryCredential(configured: Boolean) =
            flow.update { it.copy(hasRecoveryCredential = configured) }
        override suspend fun saveWrappedRecoveryBundle(wrappedBundleJson: String) {
            recoveryBundle = wrappedBundleJson
            flow.update { it.copy(hasRecoveryCredential = true) }
        }
        override suspend fun readWrappedRecoveryBundle(): String? = recoveryBundle
        override suspend fun clearWrappedRecoveryBundle() {
            recoveryBundle = null
            flow.update { it.copy(hasRecoveryCredential = false, autoBackupEnabled = false) }
        }
        override suspend fun applyRestoredPreferences(restored: UserPreferences) {
            flow.update { current ->
                restored.copy(
                    voiceGatewayUrl = current.voiceGatewayUrl,
                    googleDriveConnected = current.googleDriveConnected,
                    googleDriveAccountEmail = current.googleDriveAccountEmail,
                    autoBackupEnabled = current.autoBackupEnabled,
                    lastBackupTimestampMs = current.lastBackupTimestampMs,
                    lastBackupSizeBytes = current.lastBackupSizeBytes,
                    lastBackupStatus = current.lastBackupStatus,
                    hasRecoveryCredential = current.hasRecoveryCredential
                )
            }
        }
    }

    private class FakeSpeechService : SpeechService {
        private val _state = MutableStateFlow(SpeechState(isAvailable = true))
        override val state: StateFlow<SpeechState> = _state.asStateFlow()
        private var callback: ((String) -> Unit)? = null

        override fun isRecognitionAvailable(): Boolean = true

        override fun startListening(
            providerMode: SttProviderMode,
            gatewayUrl: String,
            languageTag: String,
            onFinalResult: (String) -> Unit
        ) {
            callback = onFinalResult
            _state.value = _state.value.copy(
                isListening = true,
                activeEngineLabel = if (providerMode == SttProviderMode.AUTO && gatewayUrl.isNotBlank()) {
                    "ElevenLabs Real-Time STT"
                } else {
                    "Android SpeechRecognizer"
                },
                errorMessage = null
            )
        }

        fun simulateMidSessionFallback(preservedPrefix: String, fallbackNotice: String) {
            _state.value = _state.value.copy(
                isListening = true,
                partialText = preservedPrefix,
                activeEngineLabel = "Android SpeechRecognizer",
                statusNotice = fallbackNotice
            )
        }

        fun completeWith(finalTranscript: String) {
            _state.value = _state.value.copy(isListening = false, finalText = finalTranscript)
            callback?.invoke(finalTranscript)
        }

        override fun stopListening() {
            _state.value = _state.value.copy(isListening = false)
        }

        override fun cancel() {
            callback = null
            _state.value = _state.value.copy(isListening = false, partialText = "", statusNotice = null)
        }

        override fun clearError() {
            _state.value = _state.value.copy(errorMessage = null, statusNotice = null)
        }

        override fun release() = Unit
    }

    private class FakeVoiceOutputService : VoiceOutputService {
        private val _outputState = MutableStateFlow(VoiceOutputState())
        override val outputState: StateFlow<VoiceOutputState> = _outputState.asStateFlow()

        var lastSpoken: String? = null
        var lastProvider: TtsProviderMode? = null
        var lastGatewayUrl: String? = null
        var lastLanguageTag: String? = null
        var lastSpeechRate: Float = 0f
        var lastMessageId: String? = null
        var speakCount: Int = 0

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
            lastSpoken = text
            lastProvider = providerMode
            lastGatewayUrl = gatewayUrl
            lastLanguageTag = languageTag
            lastSpeechRate = speechRate
            lastMessageId = messageId
            speakCount++
            _outputState.value = VoiceOutputState(
                isSpeaking = true,
                speakingMessageId = messageId,
                lastSpokenMessageId = messageId ?: _outputState.value.lastSpokenMessageId,
                activeEngineLabel = providerMode.label,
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
            val text = lastSpoken ?: return
            speak(text, providerMode, gatewayUrl, languageTag, speechRate, messageId ?: lastMessageId, voiceId, userId)
        }

        override fun stop() {
            _outputState.update { it.copy(isSpeaking = false, speakingMessageId = null) }
        }

        override fun clearNotice() {
            _outputState.update { it.copy(statusNotice = null, errorMessage = null) }
        }

        override fun release() = Unit
    }

    private class FakeAssistantService(
        var nextResult: Result<AssistantResponse>
    ) : AssistantService {
        var lastUserMessage: String? = null
        var lastHistory: List<ChatMessage>? = null
        var pauseGate: CompletableDeferred<Unit>? = null

        override suspend fun sendMessage(
            userMessage: String,
            history: List<ChatMessage>,
            preferredMode: InteractionMode,
            language: MobLanguage
        ): AssistantResponse {
            lastUserMessage = userMessage
            lastHistory = history.toList()
            pauseGate?.await()
            delay(10)
            return nextResult.getOrThrow()
        }
    }
}
