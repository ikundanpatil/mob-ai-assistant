package com.example

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.auth.AuthSessionProvider
import com.example.auth.AuthenticatedUser
import com.example.auth.MobAuthState
import com.example.data.local.MobDatabase
import com.example.data.repository.ConversationRepository
import com.example.data.repository.UserPreferencesRepository
import com.example.data.security.LocalCryptoManager
import com.example.model.ChatMessage
import com.example.model.DeviceAction
import com.example.model.DeviceActionType
import com.example.model.InteractionMode
import com.example.model.InteractionOverlayState
import com.example.model.MessageSender
import com.example.model.MobDestination
import com.example.model.MobLanguage
import com.example.model.SttProviderMode
import com.example.model.TtsProviderMode
import com.example.services.AssistantResponse
import com.example.services.AssistantService
import com.example.services.SpeechService
import com.example.services.SpeechState
import com.example.services.VoiceOutputService
import com.example.services.VoiceOutputState
import com.example.viewmodel.MobViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var database: MobDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, MobDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `app name matches MOB branding`() {
        val appName = context.getString(R.string.app_name)
        assertEquals("MOB", appName)
    }

    @Test
    fun `submitting message persists conversation and transitions to conversation destination`() = runBlocking {
        val (dataStore, dsScope) = createIsolatedPrefsDataStore()
        try {
            val fakeSpeech = FakeSpeechService()
            val fakeTts = FakeVoiceOutputService()
            val fakeAssistant = FakeAssistantService(
                AssistantResponse(
                    reply = "Sure! Where would you like to go?",
                    mode = InteractionMode.CONVERSATION,
                    action = null
                )
            )
            val crypto = LocalCryptoManager.createInMemoryForTesting()
            val repo = ConversationRepository(database.conversationDao(), crypto)
            val prefsRepo = UserPreferencesRepository(dataStore, crypto)
            val viewModel = MobViewModel(
                conversationRepository = repo,
                preferencesRepository = prefsRepo,
                speechService = fakeSpeech,
                voiceOutputService = fakeTts,
                assistantService = fakeAssistant,
                authSessionProvider = SignedInTestAuthProvider("uid-robolectric")
            )
            val collectJob = launch { viewModel.uiState.collect() }
            try {
                awaitUntil { viewModel.uiState.value.authState.uid == "uid-robolectric" }

                viewModel.onDraftChanged("Book a ride for me.")
                viewModel.submitDraftMessage()
                awaitUntil {
                    viewModel.uiState.value.destination == MobDestination.CONVERSATION &&
                        !viewModel.uiState.value.isSending
                }

                val messages = repo.getMessagesOnce(
                    viewModel.uiState.value.activeConversationId ?: ""
                )
                assertEquals(MobDestination.CONVERSATION, viewModel.uiState.value.destination)
                assertEquals(InteractionOverlayState.NONE, viewModel.uiState.value.overlayState)
                assertEquals(2, messages.size)
                assertEquals(MessageSender.USER, messages[0].sender)
                assertEquals("Book a ride for me.", messages[0].content)
                assertEquals(MessageSender.MOB, messages[1].sender)
                assertEquals("Sure! Where would you like to go?", messages[1].content)
            } finally {
                collectJob.cancel()
            }
        } finally {
            dsScope.cancel()
        }
    }

    @Test
    fun `cancelling listening returns to home state`() = runBlocking {
        val (dataStore, dsScope) = createIsolatedPrefsDataStore()
        try {
            val fakeSpeech = FakeSpeechService()
            val crypto = LocalCryptoManager.createInMemoryForTesting()
            val prefsRepo = UserPreferencesRepository(dataStore, crypto)
            prefsRepo.preferencesFlow.first()
            val viewModel = MobViewModel(
                conversationRepository = ConversationRepository(database.conversationDao(), crypto),
                preferencesRepository = prefsRepo,
                speechService = fakeSpeech,
                voiceOutputService = FakeVoiceOutputService(),
                assistantService = FakeAssistantService(
                    AssistantResponse("Ok", InteractionMode.COMMAND, DeviceAction(DeviceActionType.NONE, "", ""))
                )
            )
            val collectJob = launch { viewModel.uiState.collect() }
            try {
                viewModel.startVoiceListening()
                awaitUntil { viewModel.uiState.value.overlayState == InteractionOverlayState.LISTENING }
                assertEquals(MobDestination.HOME, viewModel.uiState.value.destination)
                assertEquals(InteractionOverlayState.LISTENING, viewModel.uiState.value.overlayState)
                assertTrue(fakeSpeech.state.value.isListening)

                viewModel.cancelActiveOverlay()
                awaitUntil { viewModel.uiState.value.overlayState == InteractionOverlayState.NONE }
                assertEquals(InteractionOverlayState.NONE, viewModel.uiState.value.overlayState)
                assertFalse(fakeSpeech.state.value.isListening)
            } finally {
                collectJob.cancel()
            }
        } finally {
            dsScope.cancel()
        }
    }

    private fun createIsolatedPrefsDataStore(): Pair<DataStore<Preferences>, CoroutineScope> {
        val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val folder = tempFolder.newFolder()
        val dataStore = PreferenceDataStoreFactory.create(
            scope = dsScope,
            produceFile = { File(folder, "mob_prefs.preferences_pb") }
        )
        return dataStore to dsScope
    }

    private suspend fun awaitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) {
                testDispatcher.scheduler.advanceTimeBy(20)
                testDispatcher.scheduler.runCurrent()
                withContext(Dispatchers.Default) { delay(15) }
            }
        }
    }

    private class FakeSpeechService : SpeechService {
        private val _state = MutableStateFlow(SpeechState(isAvailable = true))
        override val state: StateFlow<SpeechState> = _state.asStateFlow()
        override fun isRecognitionAvailable(): Boolean = true
        override fun startListening(
            providerMode: SttProviderMode,
            gatewayUrl: String,
            languageTag: String,
            onFinalResult: (String) -> Unit
        ) {
            _state.value = _state.value.copy(isListening = true)
        }
        override fun stopListening() {
            _state.value = _state.value.copy(isListening = false)
        }
        override fun cancel() {
            _state.value = _state.value.copy(isListening = false, partialText = "")
        }
        override fun clearError() {
            _state.value = _state.value.copy(errorMessage = null, statusNotice = null)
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
        ) {
            _outputState.update {
                it.copy(
                    isSpeaking = true,
                    speakingMessageId = messageId ?: it.lastSpokenMessageId,
                    canRepeat = true
                )
            }
        }
        override fun stop() {
            _outputState.update { it.copy(isSpeaking = false) }
        }
        override fun clearNotice() {
            _outputState.update { it.copy(statusNotice = null, errorMessage = null) }
        }
        override fun release() = Unit
    }

    private class FakeAssistantService(
        private val response: AssistantResponse
    ) : AssistantService {
        override suspend fun sendMessage(
            userMessage: String,
            history: List<ChatMessage>,
            preferredMode: InteractionMode,
            language: MobLanguage
        ): AssistantResponse {
            delay(10)
            return response
        }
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
        override suspend fun signOut() {
            _authState.value = MobAuthState(isConfigured = true)
        }
        override fun clearError() = Unit
        override fun release() = Unit
    }
}
