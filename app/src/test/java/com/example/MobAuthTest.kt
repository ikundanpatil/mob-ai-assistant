package com.example

import android.content.Context
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialInterruptedException
import androidx.credentials.exceptions.NoCredentialException
import com.example.auth.AuthSessionProvider
import com.example.auth.AuthenticatedUser
import com.example.auth.FirebaseAuthGateway
import com.example.auth.FirebaseAuthManager
import com.example.auth.GoogleCredentialGateway
import com.example.auth.MobAuthState
import com.example.auth.SessionInvalidatedException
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
import com.example.services.SpeechService
import com.example.services.SpeechState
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class MobAuthTest {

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
    fun `missing web client id marks unconfigured and fails sign-in gracefully without crashing`() = runBlocking {
        val firebase = FakeFirebaseAuthGateway()
        val creds = FakeGoogleCredentialGateway()
        val manager = FirebaseAuthManager(
            firebaseGateway = firebase,
            credentialGateway = creds,
            webClientIdProvider = { null }
        )

        assertFalse(manager.authState.value.isConfigured)
        assertFalse(manager.authState.value.isSignedIn)

        manager.signInWithGoogle(null)
        assertFalse(manager.authState.value.isLoading)
        assertFalse(manager.authState.value.isSignedIn)
        assertTrue(manager.authState.value.errorMessage?.contains("google-services.json", ignoreCase = true) == true)
        assertEquals(0, creds.interactiveCalls)
    }

    @Test
    fun `interactive sign-in succeeds and exposes uid email and signed-in state`() = runBlocking {
        val firebase = FakeFirebaseAuthGateway(
            nextSignedInUser = AuthenticatedUser(
                uid = "uid-mob-123",
                email = "asha@example.com",
                displayName = "Asha"
            )
        )
        val creds = FakeGoogleCredentialGateway(interactiveToken = "google-id-token-sample")
        val manager = FirebaseAuthManager(
            firebaseGateway = firebase,
            credentialGateway = creds,
            webClientIdProvider = { "web-client-id" }
        )

        manager.signInWithGoogle(null)

        val state = manager.authState.value
        assertTrue(state.isSignedIn)
        assertFalse(state.isLoading)
        assertNull(state.errorMessage)
        assertEquals("uid-mob-123", state.uid)
        assertEquals("asha@example.com", state.email)
        assertEquals("Asha", state.user?.displayName)
    }

    @Test
    fun `user cancellation resets loading without error and no-credential or network errors surface clearly`() = runBlocking {
        val firebase = FakeFirebaseAuthGateway()
        val creds = FakeGoogleCredentialGateway(
            interactiveError = GetCredentialCancellationException("User dismissed")
        )
        val manager = FirebaseAuthManager(
            firebaseGateway = firebase,
            credentialGateway = creds,
            webClientIdProvider = { "web-client-id" }
        )

        manager.signInWithGoogle(null)
        assertFalse(manager.authState.value.isLoading)
        assertFalse(manager.authState.value.isSignedIn)
        assertNull(manager.authState.value.errorMessage)

        creds.interactiveError = NoCredentialException("No accounts")
        manager.signInWithGoogle(null)
        assertFalse(manager.authState.value.isLoading)
        assertTrue(manager.authState.value.errorMessage?.contains("No Google account", ignoreCase = true) == true)

        creds.interactiveError = GetCredentialInterruptedException("Network interrupted")
        manager.signInWithGoogle(null)
        assertFalse(manager.authState.value.isLoading)
        assertTrue(manager.authState.value.errorMessage?.contains("interrupted", ignoreCase = true) == true)

        creds.interactiveError = null
        firebase.signInError = IOException("Offline")
        manager.signInWithGoogle(null)
        assertFalse(manager.authState.value.isLoading)
        assertTrue(manager.authState.value.errorMessage?.contains("Network", ignoreCase = true) == true)

        manager.clearError()
        assertNull(manager.authState.value.errorMessage)
    }

    @Test
    fun `silent auto sign-in restores authorized session and ignores NoCredentialException quietly`() = runBlocking {
        val firebase = FakeFirebaseAuthGateway(
            nextSignedInUser = AuthenticatedUser(uid = "uid-silent", email = "silent@example.com")
        )
        val creds = FakeGoogleCredentialGateway(silentError = NoCredentialException("None"))
        val manager = FirebaseAuthManager(
            firebaseGateway = firebase,
            credentialGateway = creds,
            webClientIdProvider = { "web-client-id" }
        )

        manager.attemptSilentSignIn()
        assertFalse(manager.authState.value.isSignedIn)
        assertNull(manager.authState.value.errorMessage)

        creds.silentError = null
        creds.silentToken = "silent-id-token"
        manager.attemptSilentSignIn()
        assertTrue(manager.authState.value.isSignedIn)
        assertEquals("uid-silent", manager.authState.value.uid)
        assertEquals("silent@example.com", manager.authState.value.email)
    }

    @Test
    fun `expired session clears auth state while transient offline refresh preserves local session`() = runBlocking {
        val existingUser = AuthenticatedUser(uid = "uid-active", email = "active@example.com")
        val firebase = FakeFirebaseAuthGateway(initialUser = existingUser)
        val creds = FakeGoogleCredentialGateway()
        val manager = FirebaseAuthManager(
            firebaseGateway = firebase,
            credentialGateway = creds,
            webClientIdProvider = { "web-client-id" }
        )

        // Offline / network error should NOT sign the user out of local-first MOB
        firebase.fetchTokenError = IOException("Temporary network error")
        manager.refreshSessionIfNeeded()
        assertTrue(manager.authState.value.isSignedIn)
        assertNull(manager.authState.value.errorMessage)

        // Expired/revoked Firebase session MUST clear session and notify user cleanly
        firebase.fetchTokenError = SessionInvalidatedException(
            "ERROR_USER_TOKEN_EXPIRED",
            "User token expired"
        )
        manager.refreshSessionIfNeeded()
        assertFalse(manager.authState.value.isSignedIn)
        assertNull(manager.authState.value.uid)
        assertEquals(1, creds.clearCalls)
        assertEquals(1, firebase.signOutCalls)
        assertTrue(manager.authState.value.errorMessage?.contains("expired", ignoreCase = true) == true)
    }

    @Test
    fun `signOut clears credential state and signs out even if clearCredentialState fails`() = runBlocking {
        val firebase = FakeFirebaseAuthGateway(
            initialUser = AuthenticatedUser(uid = "uid-1", email = "user@example.com")
        )
        val creds = FakeGoogleCredentialGateway(clearError = RuntimeException("Provider unavailable"))
        val manager = FirebaseAuthManager(
            firebaseGateway = firebase,
            credentialGateway = creds,
            webClientIdProvider = { "web-client-id" }
        )

        manager.signOut()

        assertFalse(manager.authState.value.isSignedIn)
        assertNull(manager.authState.value.uid)
        assertNull(manager.authState.value.email)
        assertEquals(1, creds.clearCalls)
        assertEquals(1, firebase.signOutCalls)
    }

    @Test
    fun `MobViewModel exposes auth state without altering default voice or Google Drive connection`() = runTest(testDispatcher) {
        val prefs = FakePreferencesStore()
        prefs.setGoogleDriveConnection(connected = true, accountEmail = "drive.backup@example.com")
        val tts = RecordingVoiceOutputService()
        val fakeAuth = FakeAuthSessionProvider()

        val viewModel = MobViewModel(
            conversationRepository = ConversationRepository(
                NoOpConversationDao(),
                LocalCryptoManager.createInMemoryForTesting()
            ),
            preferencesRepository = prefs,
            speechService = IdleSpeechService(),
            voiceOutputService = tts,
            assistantService = EchoAssistantService(),
            authSessionProvider = fakeAuth
        )
        val job = launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        // First launch works without login and preserves default voice
        assertTrue(fakeAuth.silentAttempts == 1)
        assertFalse(viewModel.uiState.value.authState.isSignedIn)
        viewModel.onDraftChanged("Hello MOB")
        viewModel.submitDraftMessage()
        advanceUntilIdle()
        assertEquals(TtsProviderMode.ANDROID_NATIVE, tts.lastProvider)

        // Sign in exposes uid, email, and signed-in state without touching Drive backup auth
        viewModel.signInWithGoogle(null)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.authState.isSignedIn)
        assertEquals("uid-vm-99", viewModel.uiState.value.authState.uid)
        assertEquals("mob.user@example.com", viewModel.uiState.value.authState.email)
        assertTrue(viewModel.uiState.value.preferences.googleDriveConnected)
        assertEquals("drive.backup@example.com", viewModel.uiState.value.preferences.googleDriveAccountEmail)

        // Sign out clears user auth while preserving Drive backup connection independently
        viewModel.signOut()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.authState.isSignedIn)
        assertNull(viewModel.uiState.value.authState.uid)
        assertTrue(viewModel.uiState.value.preferences.googleDriveConnected)
        assertEquals("drive.backup@example.com", viewModel.uiState.value.preferences.googleDriveAccountEmail)

        job.cancel()
    }

    private class FakeFirebaseAuthGateway(
        initialUser: AuthenticatedUser? = null,
        var nextSignedInUser: AuthenticatedUser = AuthenticatedUser("uid-default", "default@example.com"),
        var signInError: Exception? = null,
        var fetchTokenError: Exception? = null
    ) : FirebaseAuthGateway {
        private var current: AuthenticatedUser? = initialUser
        private val listeners = mutableListOf<(AuthenticatedUser?) -> Unit>()
        var signOutCalls = 0

        override fun currentUser(): AuthenticatedUser? = current

        override fun addAuthStateListener(listener: (AuthenticatedUser?) -> Unit): AutoCloseable {
            listeners += listener
            return AutoCloseable { listeners.remove(listener) }
        }

        override suspend fun signInWithGoogleIdToken(idToken: String): AuthenticatedUser {
            signInError?.let { throw it }
            current = nextSignedInUser
            listeners.forEach { it(current) }
            return nextSignedInUser
        }

        override suspend fun fetchIdToken(forceRefresh: Boolean): String? {
            fetchTokenError?.let { throw it }
            return if (current != null) "firebase-jwt-sample" else null
        }

        override fun signOut() {
            signOutCalls++
            current = null
            listeners.forEach { it(null) }
        }
    }

    private class FakeGoogleCredentialGateway(
        var silentToken: String? = null,
        var silentError: Exception? = null,
        var interactiveToken: String = "interactive-token",
        var interactiveError: Exception? = null,
        var clearError: Exception? = null
    ) : GoogleCredentialGateway {
        var interactiveCalls = 0
        var clearCalls = 0

        override suspend fun requestSilentGoogleIdToken(webClientId: String): String? {
            silentError?.let { throw it }
            return silentToken
        }

        override suspend fun requestInteractiveGoogleIdToken(
            activityContext: Context?,
            webClientId: String
        ): String {
            interactiveCalls++
            interactiveError?.let { throw it }
            return interactiveToken
        }

        override suspend fun clearCredentialState() {
            clearCalls++
            clearError?.let { throw it }
        }
    }

    private class FakeAuthSessionProvider : AuthSessionProvider {
        private val _authState = MutableStateFlow(MobAuthState(isConfigured = true))
        override val authState: StateFlow<MobAuthState> = _authState.asStateFlow()
        var silentAttempts = 0

        override suspend fun attemptSilentSignIn() {
            silentAttempts++
        }

        override suspend fun signInWithGoogle(activityContext: Context?) {
            _authState.value = MobAuthState(
                user = AuthenticatedUser(
                    uid = "uid-vm-99",
                    email = "mob.user@example.com",
                    displayName = "Mob User"
                ),
                isLoading = false,
                isConfigured = true
            )
        }

        override suspend fun refreshSessionIfNeeded() = Unit
        override suspend fun getIdToken(forceRefresh: Boolean): String? =
            if (_authState.value.isSignedIn) "id-tok" else null

        override suspend fun signOut() {
            _authState.value = MobAuthState(user = null, isLoading = false, isConfigured = true)
        }

        override fun clearError() {
            _authState.update { it.copy(errorMessage = null) }
        }

        override fun release() = Unit
    }

    private class RecordingVoiceOutputService : VoiceOutputService {
        private val _outputState = MutableStateFlow(VoiceOutputState())
        override val outputState: StateFlow<VoiceOutputState> = _outputState.asStateFlow()
        var lastProvider: TtsProviderMode? = null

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
            lastProvider = providerMode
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
        private val _state = MutableStateFlow(SpeechState())
        override val state: StateFlow<SpeechState> = _state.asStateFlow()
        override fun isRecognitionAvailable(): Boolean = true
        override fun startListening(
            providerMode: SttProviderMode,
            gatewayUrl: String,
            languageTag: String,
            onFinalResult: (String) -> Unit
        ) = Unit
        override fun stopListening() = Unit
        override fun cancel() = Unit
        override fun clearError() = Unit
        override fun release() = Unit
    }

    private class EchoAssistantService : AssistantService {
        override suspend fun sendMessage(
            userMessage: String,
            history: List<ChatMessage>,
            preferredMode: InteractionMode,
            language: MobLanguage
        ): AssistantResponse = AssistantResponse("Reply to: $userMessage", InteractionMode.CONVERSATION, null)
    }

    private class FakePreferencesStore : PreferencesStore {
        private val flow = MutableStateFlow(UserPreferences())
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
        override suspend fun setAutoBackupEnabled(enabled: Boolean) = flow.update { it.copy(autoBackupEnabled = enabled) }
        override suspend fun updateBackupStatus(timestampMs: Long, sizeBytes: Long, statusMessage: String) = Unit
        override suspend fun setHasRecoveryCredential(configured: Boolean) = Unit
        override suspend fun saveWrappedRecoveryBundle(wrappedBundleJson: String) = Unit
        override suspend fun readWrappedRecoveryBundle(): String? = null
        override suspend fun clearWrappedRecoveryBundle() = Unit
        override suspend fun applyRestoredPreferences(restored: UserPreferences) = Unit
    }

    private class NoOpConversationDao : ConversationDao {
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
