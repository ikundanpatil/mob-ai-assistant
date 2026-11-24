package com.example

import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.auth.AuthSessionProvider
import com.example.auth.AuthenticatedUser
import com.example.auth.MobAuthState
import com.example.data.local.MobDatabase
import com.example.data.repository.ConversationRepository
import com.example.data.repository.PreferencesStore
import com.example.data.security.LocalCryptoManager
import com.example.model.AudioInputDeviceOption
import com.example.model.ChatMessage
import com.example.model.FloatingAudioDeviceKind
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
import com.example.services.AudioInputDeviceSource
import com.example.services.GatewayResult
import com.example.services.SpeechService
import com.example.services.SpeechState
import com.example.services.VoiceCatalogGateway
import com.example.services.VoiceOutputService
import com.example.services.VoiceOutputState
import com.example.ui.MobApp
import com.example.viewmodel.MobViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FigmaRedesignUiRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var database: MobDatabase
    private lateinit var authProvider: FakeAuthProvider
    private lateinit var prefsStore: FakePrefsStore
    private lateinit var speechService: FakeSpeechService
    private lateinit var voiceOutputService: FakeVoiceOutputService
    private lateinit var audioDeviceSource: FakeAudioInputDeviceSource
    private lateinit var voiceCatalogGateway: FakeVoiceGateway
    private lateinit var viewModel: MobViewModel

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, MobDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        authProvider = FakeAuthProvider()
        prefsStore = FakePrefsStore()
        speechService = FakeSpeechService()
        voiceOutputService = FakeVoiceOutputService()
        audioDeviceSource = FakeAudioInputDeviceSource()
        voiceCatalogGateway = FakeVoiceGateway(
            voices = listOf(
                VoiceProfile("voice_calm", "Asha Calm", "personal", "Warm and unhurried"),
                VoiceProfile("voice_clear", "Vikram Clear", "premade", "Crisp pronunciation")
            )
        )
        viewModel = MobViewModel(
            conversationRepository = ConversationRepository(
                database.conversationDao(),
                LocalCryptoManager.createInMemoryForTesting()
            ),
            preferencesRepository = prefsStore,
            speechService = speechService,
            voiceOutputService = voiceOutputService,
            assistantService = FakeStepAssistantService(),
            authSessionProvider = authProvider,
            voiceCatalogGateway = voiceCatalogGateway,
            audioInputDeviceSource = audioDeviceSource
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun launchAndDismissSplash() {
        composeTestRule.setContent {
            MobApp(viewModel = viewModel)
        }
        composeTestRule.onNodeWithTag("mob_splash_screen").performClick()
        composeTestRule.mainClock.advanceTimeBy(500L)
        composeTestRule.waitForIdle()
    }

    @Test
    fun `three bottom tabs Home Chat Profile plus Settings History and Personal Voice navigation work`() {
        launchAndDismissSplash()

        // Home assertions
        composeTestRule.onNodeWithTag("home_greeting_title").assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_open_chat_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("nav_tab_home").assertIsDisplayed()
        composeTestRule.onNodeWithTag("nav_tab_conversation").assertIsDisplayed()
        composeTestRule.onNodeWithTag("nav_tab_profile").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("nav_tab_history").assertCountEquals(0)

        // Personal Voice from Home
        composeTestRule.onNodeWithTag("home_personal_voice_row").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("personal_voice_section").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_subpage_back_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("close_settings_button").performClick()
        composeTestRule.waitForIdle()

        // Conversation History from Home
        composeTestRule.onNodeWithTag("home_conversation_history_row").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("history_header_title").assertIsDisplayed()
        composeTestRule.onNodeWithTag("history_back_button").performClick()
        composeTestRule.waitForIdle()

        // Switch to Profile tab
        composeTestRule.onNodeWithTag("nav_tab_profile").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("profile_header_title").assertIsDisplayed()
        composeTestRule.onNodeWithTag("profile_mob_account_hero").assertIsDisplayed()

        // Open Settings overlay
        composeTestRule.onNodeWithTag("settings_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_scroll_container").assertIsDisplayed()
        composeTestRule.onNodeWithTag("close_settings_button").performClick()
        composeTestRule.waitForIdle()

        // Switch to Chat tab
        composeTestRule.onNodeWithTag("nav_tab_conversation").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("chat_header_title").assertIsDisplayed()
        composeTestRule.onNodeWithTag("chat_continue_by_voice_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("chat_personal_voice_footer").assertIsDisplayed()
    }

    @Test
    fun `chat text input submits query and renders 01 02 numbered response steps`() {
        launchAndDismissSplash()

        composeTestRule.onNodeWithTag("nav_tab_conversation").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("ask_mob_input").performTextInput("Help me plan a light evening")
        composeTestRule.onNodeWithTag("primary_action_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("conversation_list").assertIsDisplayed()
        composeTestRule.onNodeWithText("Help me plan a light evening").assertIsDisplayed()
        composeTestRule.onNodeWithText("01").assertIsDisplayed()
        composeTestRule.onNodeWithText("02").assertIsDisplayed()
    }

    @Test
    fun `authentication and account switching isolate displayed account identity and voice catalog`() {
        launchAndDismissSplash()

        // Sign in User A
        authProvider.setSignedIn("uid-alpha", "alpha@mob.example", "Alpha User")
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("nav_tab_profile").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("alpha@mob.example").assertIsDisplayed()

        // Open Personal Voice and select Asha Calm
        composeTestRule.onNodeWithTag("settings_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_row_personal_voice").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("select_voice_voice_calm").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("personal_voice_active_label")
            .assertTextContains("Asha Calm", substring = true)

        // Switch to User B: personal voice resets cleanly
        authProvider.setSignedIn("uid-beta", "beta@mob.example", "Beta User")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("personal_voice_active_label")
            .assertTextContains("MOB\u2019s default voice", substring = true)

        composeTestRule.onNodeWithTag("settings_subpage_back_button").performClick()
        composeTestRule.onNodeWithTag("close_settings_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("beta@mob.example").assertIsDisplayed()
    }

    @Test
    fun `floating assistant expand collapse dismiss reopen and mic audio settings controls work`() {
        launchAndDismissSplash()

        // Compact pill visible on Home
        composeTestRule.onNodeWithTag("floating_assistant_compact_pill").assertIsDisplayed()

        // Expand
        composeTestRule.onNodeWithTag("floating_assistant_compact_pill").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("floating_assistant_expanded_card").assertIsDisplayed()

        // Toggle Mic off and back on
        composeTestRule.onNodeWithTag("floating_mic_toggle_tile").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Mic off").assertIsDisplayed()
        assertTrue(viewModel.uiState.value.floatingAssistant.isMicMuted)
        composeTestRule.onNodeWithTag("floating_mic_toggle_tile").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Mic on").assertIsDisplayed()
        assertFalse(viewModel.uiState.value.floatingAssistant.isMicMuted)

        // Toggle Audio off and back on
        composeTestRule.onNodeWithTag("floating_audio_toggle_tile").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Audio off").assertIsDisplayed()
        composeTestRule.onNodeWithTag("floating_audio_toggle_tile").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Audio on").assertIsDisplayed()

        // Collapse and Re-expand
        composeTestRule.onNodeWithTag("floating_collapse_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("floating_assistant_compact_pill").assertIsDisplayed()
        composeTestRule.onNodeWithTag("floating_assistant_compact_pill").performClick()
        composeTestRule.waitForIdle()

        // Dismiss -> Floating hides, Navbar reopen button appears -> Reopen restores expanded card
        composeTestRule.onNodeWithTag("floating_dismiss_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithTag("floating_assistant_compact_pill").assertCountEquals(0)
        composeTestRule.onNodeWithTag("reopen_floating_assistant_button").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("floating_assistant_expanded_card").assertIsDisplayed()
    }

    @Test
    fun `floating assistant settings mic picker and voice picker reflect real inputs and honest mode limits`() {
        authProvider.setSignedIn("uid-alpha", "alpha@mob.example", "Alpha User")
        launchAndDismissSplash()

        // Open expanded card -> Settings
        composeTestRule.onNodeWithTag("floating_assistant_compact_pill").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("floating_settings_tile").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("floating_assistant_settings_sheet").assertIsDisplayed()

        // Select Hello MOB -> verify honest wake-word limitation disclosure appears (no fake wake-word)
        composeTestRule.onNodeWithTag("floating_mode_wake_row").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("floating_settings_mode_notice")
            .assertIsDisplayed()
            .assertTextContains("wake-word", substring = true)

        // Select Continuous -> verify honest foreground limitation disclosure
        composeTestRule.onNodeWithTag("floating_mode_continuous_row").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("floating_settings_mode_notice")
            .assertTextContains("while MOB is open", substring = true)

        // Reset back to Tap to talk
        composeTestRule.onNodeWithTag("floating_mode_tap_row").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        // Microphone picker: only real phone mic initially (no fabricated Bluetooth)
        composeTestRule.onNodeWithTag("floating_settings_microphone_row").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("floating_microphone_choices_overlay").assertIsDisplayed()
        composeTestRule.onNodeWithTag("floating_mic_device_default").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("floating_mic_device_77").assertCountEquals(0)
        composeTestRule.onNodeWithTag("floating_mic_picker_close_button").performClick()
        composeTestRule.waitForIdle()

        // Connect real external device in source -> picker shows and routes selected device ID
        audioDeviceSource.setExternalBluetoothConnected(deviceId = 77, name = "Pixel Buds Pro")
        composeTestRule.onNodeWithTag("floating_settings_microphone_row").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("floating_mic_device_77").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        assertEquals(77, speechService.preferredDeviceId)

        // Open Voice picker -> select loaded ElevenLabs voice
        composeTestRule.onNodeWithTag("floating_settings_voice_row").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("floating_voice_choices_overlay").assertIsDisplayed()
        composeTestRule.onNodeWithTag("floating_voice_option_voice_calm").performClick()
        composeTestRule.waitForIdle()
        assertEquals("voice_calm", viewModel.uiState.value.preferences.selectedVoiceId)
    }

    @Test
    fun `floating assistant renders listening thinking speaking and error states faithfully`() {
        launchAndDismissSplash()

        // Trigger Listening state via floating session
        composeTestRule.runOnUiThread {
            viewModel.startVoiceListening(fromFloating = true)
            speechService.emitPartial("Help me make this week feel lighter.")
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("floating_listening_pill").assertIsDisplayed()
        composeTestRule.onNodeWithTag("floating_listening_context_card")
            .assertIsDisplayed()
            .assertTextContains("Help me make this week feel lighter.", substring = true)

        // Complete STT -> Assistant responds -> Speaking state renders when TTS speaks
        composeTestRule.runOnUiThread {
            speechService.completeFinal("Help me make this week feel lighter.")
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("floating_speaking_pill").assertIsDisplayed()
        composeTestRule.onNodeWithTag("floating_speaking_context_card").assertIsDisplayed()

        // Tap Speaking pill interrupts TTS
        composeTestRule.onNodeWithTag("floating_speaking_pill").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("floating_assistant_compact_pill").assertIsDisplayed()

        // Error state from speech service surfaces Floating Error Card
        composeTestRule.runOnUiThread {
            speechService.emitError("Speech service temporarily unavailable.")
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("floating_error_pill").assertIsDisplayed()
        composeTestRule.onNodeWithTag("floating_error_context_card")
            .assertIsDisplayed()
            .assertTextContains("Speech service temporarily unavailable.", substring = true)
    }

    private class FakeAuthProvider : AuthSessionProvider {
        private val _authState = MutableStateFlow(MobAuthState(isConfigured = true))
        override val authState: StateFlow<MobAuthState> = _authState.asStateFlow()

        fun setSignedIn(uid: String, email: String, name: String) {
            _authState.value = MobAuthState(
                user = AuthenticatedUser(uid = uid, email = email, displayName = name),
                isConfigured = true
            )
        }

        override suspend fun attemptSilentSignIn() = Unit
        override suspend fun signInWithGoogle(activityContext: Context?) = Unit
        override suspend fun refreshSessionIfNeeded() = Unit
        override suspend fun getIdToken(forceRefresh: Boolean): String? =
            if (_authState.value.isSignedIn) "fake-token" else null
        override suspend fun signOut() {
            _authState.value = MobAuthState(user = null, isConfigured = true)
        }
        override fun clearError() = Unit
        override fun release() = Unit
    }

    private class FakePrefsStore : PreferencesStore {
        private val baseFlow = MutableStateFlow(
            UserPreferences(
                cloudVoiceConsent = true,
                voiceGatewayUrl = "https://gateway.example.com",
                ttsEnabled = true,
                ttsProvider = TtsProviderMode.ANDROID_NATIVE
            )
        )
        private val activeUidFlow = MutableStateFlow<String?>(null)
        private val userVoices = mutableMapOf<String, Triple<String, String, TtsProviderMode>>()
        private val rev = MutableStateFlow(0)

        override val preferencesFlow: Flow<UserPreferences> = combine(baseFlow, activeUidFlow, rev) { base, uid, _ ->
            if (uid.isNullOrBlank()) {
                base.copy(selectedVoiceId = "", selectedVoiceName = "")
            } else {
                val selected = userVoices[uid]
                base.copy(
                    selectedVoiceId = selected?.first.orEmpty(),
                    selectedVoiceName = selected?.second.orEmpty(),
                    ttsProvider = selected?.third ?: base.ttsProvider
                )
            }
        }
        override val customVoicesFlow: Flow<List<VoiceProfile>> = flowOf(emptyList())

        override suspend fun setActiveVoiceUser(uid: String?) {
            activeUidFlow.value = uid?.trim()?.takeIf { it.isNotEmpty() }
        }
        override suspend fun setSelectedVoice(voiceId: String, voiceName: String) {
            val uid = activeUidFlow.value ?: return
            userVoices[uid] = Triple(voiceId, voiceName, TtsProviderMode.ELEVENLABS)
            rev.update { it + 1 }
        }
        override suspend fun clearSelectedVoice() {
            val uid = activeUidFlow.value ?: return
            userVoices.remove(uid)
            rev.update { it + 1 }
        }
        override suspend fun saveCustomVoiceProfile(voice: VoiceProfile) = Unit
        override suspend fun removeCustomVoiceProfile(voiceId: String) = Unit
        override suspend fun setUserName(name: String) = baseFlow.update { it.copy(userName = name) }
        override suspend fun setPreferredMode(mode: InteractionMode) = baseFlow.update { it.copy(preferredMode = mode) }
        override suspend fun setTtsEnabled(enabled: Boolean) = baseFlow.update { it.copy(ttsEnabled = enabled) }
        override suspend fun setSttProvider(provider: SttProviderMode) = baseFlow.update { it.copy(sttProvider = provider) }
        override suspend fun setTtsProvider(provider: TtsProviderMode) = baseFlow.update { it.copy(ttsProvider = provider) }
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

    private class FakeSpeechService : SpeechService {
        private val _state = MutableStateFlow(SpeechState())
        override val state: StateFlow<SpeechState> = _state.asStateFlow()
        var preferredDeviceId: Int? = null
        private var finalCallback: ((String) -> Unit)? = null

        override fun isRecognitionAvailable(): Boolean = true

        override fun startListening(
            providerMode: SttProviderMode,
            gatewayUrl: String,
            languageTag: String,
            onFinalResult: (String) -> Unit
        ) {
            finalCallback = onFinalResult
            _state.update { it.copy(isListening = true, errorMessage = null, partialText = "") }
        }

        fun emitPartial(text: String) {
            _state.update { it.copy(partialText = text, isListening = true) }
        }

        fun completeFinal(text: String) {
            _state.update { it.copy(isListening = false, finalText = text) }
            finalCallback?.invoke(text)
            finalCallback = null
        }

        fun emitError(message: String) {
            _state.update { it.copy(isListening = false, errorMessage = message) }
        }

        override fun setPreferredInputDevice(deviceId: Int?) {
            preferredDeviceId = deviceId
        }

        override fun stopListening() {
            val pending = _state.value.partialText.ifBlank { "Hello MOB" }
            completeFinal(pending)
        }

        override fun cancel() {
            finalCallback = null
            _state.update { it.copy(isListening = false, partialText = "") }
        }

        override fun clearError() {
            _state.update { it.copy(errorMessage = null) }
        }

        override fun release() = Unit
    }

    private class FakeVoiceOutputService : VoiceOutputService {
        private val _outputState = MutableStateFlow(VoiceOutputState())
        override val outputState: StateFlow<VoiceOutputState> = _outputState.asStateFlow()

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
        ) = Unit

        override fun previewVoice(
            voice: VoiceProfile,
            gatewayUrl: String,
            languageTag: String,
            speechRate: Float,
            userId: String
        ) {
            _outputState.update { it.copy(previewingVoiceId = voice.voiceId) }
        }

        override fun onActiveUserChanged(userId: String) {
            _outputState.update { it.copy(isSpeaking = false, speakingMessageId = null, canRepeat = false) }
        }

        override fun stop() {
            _outputState.update { it.copy(isSpeaking = false, speakingMessageId = null, previewingVoiceId = null) }
        }

        override fun clearNotice() {
            _outputState.update { it.copy(statusNotice = null, errorMessage = null, previewErrorMessage = null) }
        }

        override fun release() = Unit
    }

    private class FakeStepAssistantService : AssistantService {
        override suspend fun sendMessage(
            userMessage: String,
            history: List<ChatMessage>,
            preferredMode: InteractionMode,
            language: MobLanguage
        ): AssistantResponse {
            return AssistantResponse(
                reply = "1. Pick one main thing — The task that makes the evening easier.\n2. Drop two extras — Move anything non-urgent to tomorrow.",
                mode = InteractionMode.CONVERSATION,
                action = null
            )
        }
    }

    private class FakeAudioInputDeviceSource : AudioInputDeviceSource {
        private var devices: List<AudioInputDeviceOption> = listOf(
            AudioInputDeviceOption(
                deviceId = null,
                title = "Phone microphone",
                subtitle = "Built-in · Default",
                kind = FloatingAudioDeviceKind.PHONE_MIC
            )
        )

        fun setExternalBluetoothConnected(deviceId: Int, name: String) {
            devices = listOf(
                AudioInputDeviceOption(
                    deviceId = null,
                    title = "Phone microphone",
                    subtitle = "Built-in · Default",
                    kind = FloatingAudioDeviceKind.PHONE_MIC
                ),
                AudioInputDeviceOption(
                    deviceId = deviceId,
                    title = name,
                    subtitle = "Connected device · Bluetooth",
                    kind = FloatingAudioDeviceKind.BLUETOOTH
                )
            )
        }

        override fun listAvailableInputs(): List<AudioInputDeviceOption> = devices
    }

    private class FakeVoiceGateway(
        private val voices: List<VoiceProfile>
    ) : VoiceCatalogGateway {
        override fun isValidGatewayUrl(rawUrl: String): Boolean =
            rawUrl.trim().startsWith("https://", ignoreCase = true)

        override suspend fun fetchElevenLabsVoices(gatewayUrl: String): GatewayResult<List<VoiceProfile>> =
            GatewayResult.Success(voices)

        override suspend fun cloneElevenLabsVoice(
            gatewayUrl: String,
            voiceName: String,
            description: String,
            sampleFile: File,
            mimeType: String,
            speakerConsentConfirmed: Boolean
        ): GatewayResult<VoiceProfile> = GatewayResult.Unconfigured

        override suspend fun deleteCustomVoice(
            gatewayUrl: String,
            voiceId: String
        ): GatewayResult<Unit> = GatewayResult.Success(Unit)
    }
}
