package com.example

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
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
import com.example.data.repository.UserPreferencesRepository
import com.example.data.security.AesKeyProvider
import com.example.data.security.LocalCryptoManager
import com.example.model.ChatMessage
import com.example.model.InteractionMode
import com.example.model.MessageSender
import com.example.model.MobLanguage
import com.example.model.SpeechRateOption
import com.example.model.SttProviderMode
import com.example.model.TextScaleOption
import com.example.model.TtsProviderMode
import com.example.model.UserPreferences
import com.example.model.VoiceProfile
import com.example.services.AssistantResponse
import com.example.services.AssistantService
import com.example.services.FirebaseAssistantService
import com.example.services.SpeechService
import com.example.services.SpeechState
import com.example.services.VoiceOutputService
import com.example.services.VoiceOutputState
import com.example.viewmodel.MobViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase1And2ReliabilityTest {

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
    fun `bounded Room query returns latest 12 messages in chronological order including timestamp ties`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MobDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val crypto = LocalCryptoManager.createInMemoryForTesting()
            val repo = ConversationRepository(
                dao = db.conversationDao(),
                cryptoManager = crypto,
                initialOwnerUid = "uid-room"
            )
            val convId = repo.createConversation("Long Thread")
            // Insert 20 messages, including duplicate timestamps on the last two
            for (i in 1..18) {
                repo.addMessage(
                    ChatMessage(
                        id = "m_$i",
                        conversationId = convId,
                        sender = if (i % 2 == 1) MessageSender.USER else MessageSender.MOB,
                        content = "Message $i",
                        timestamp = 1_000L + i
                    )
                )
            }
            repo.addMessage(
                ChatMessage("m_19", convId, MessageSender.USER, "Message 19", timestamp = 2_000L)
            )
            repo.addMessage(
                ChatMessage("m_20", convId, MessageSender.MOB, "Message 20", timestamp = 2_000L)
            )

            val recent = repo.getRecentMessagesOnce(convId, limit = 12)
            assertEquals(12, recent.size)
            assertEquals((9..20).map { "Message $it" }, recent.map { it.content })
        } finally {
            db.close()
        }
    }

    @Test
    fun `ConversationRepository executes DAO writes and crypto off the main thread`() = runBlocking {
        val mainExec = Executors.newSingleThreadExecutor { r -> Thread(r, "p1-main") }
        val ioExec = Executors.newSingleThreadExecutor { r -> Thread(r, "p1-io") }
        val cpuExec = Executors.newSingleThreadExecutor { r -> Thread(r, "p1-cpu") }
        val mainDisp = mainExec.asCoroutineDispatcher()
        val ioDisp = ioExec.asCoroutineDispatcher()
        val cpuDisp = cpuExec.asCoroutineDispatcher()
        Dispatchers.setMain(mainDisp)

        try {
            val aesKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val encryptThreads = Collections.synchronizedList(mutableListOf<String>())
            val decryptThreads = Collections.synchronizedList(mutableListOf<String>())
            val keyProvider = object : AesKeyProvider {
                override fun getOrCreateEncryptionKey(): SecretKey {
                    encryptThreads += Thread.currentThread().name
                    return aesKey
                }
                override fun getExistingDecryptionKey(): SecretKey {
                    decryptThreads += Thread.currentThread().name
                    return aesKey
                }
                override fun needsExplicitIvOnEncrypt(): Boolean = true
            }
            val dao = TrackingConversationDao()
            val repo = ConversationRepository(
                dao = dao,
                cryptoManager = LocalCryptoManager(keyProvider),
                initialOwnerUid = "uid-1",
                cpuDispatcher = cpuDisp,
                ioDispatcher = ioDisp
            )

            val convId = repo.createConversation("Medicine chat")
            repo.addMessage(ChatMessage("m1", convId, MessageSender.USER, "First prompt", timestamp = 100L))
            val recent = repo.getRecentMessagesOnce(convId, limit = 12)

            assertEquals(1, recent.size)
            assertEquals("First prompt", recent.single().content)
            assertTrue(dao.ioThreads.isNotEmpty() && dao.ioThreads.all { it.startsWith("p1-io") })
            assertTrue(encryptThreads.isNotEmpty() && encryptThreads.all { it.startsWith("p1-cpu") })
            assertTrue(decryptThreads.isNotEmpty() && decryptThreads.all { it.startsWith("p1-cpu") })
            assertFalse(encryptThreads.any { it.startsWith("p1-main") })
            assertFalse(decryptThreads.any { it.startsWith("p1-main") })
        } finally {
            Dispatchers.setMain(testDispatcher)
            mainExec.shutdownNow()
            ioExec.shutdownNow()
            cpuExec.shutdownNow()
        }
    }

    @Test
    fun `UserPreferencesRepository processes DataStore and crypto off the main thread`() = runBlocking {
        val mainExec = Executors.newSingleThreadExecutor { r -> Thread(r, "prefs-main") }
        val ioExec = Executors.newSingleThreadExecutor { r -> Thread(r, "prefs-io") }
        val cpuExec = Executors.newSingleThreadExecutor { r -> Thread(r, "prefs-cpu") }
        val mainDisp = mainExec.asCoroutineDispatcher()
        val ioDisp = ioExec.asCoroutineDispatcher()
        val cpuDisp = cpuExec.asCoroutineDispatcher()
        Dispatchers.setMain(mainDisp)

        val dsScope = CoroutineScope(SupervisorJob() + ioDisp)
        try {
            val aesKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val cryptoThreads = Collections.synchronizedList(mutableListOf<String>())
            val keyProvider = object : AesKeyProvider {
                override fun getOrCreateEncryptionKey(): SecretKey {
                    cryptoThreads += Thread.currentThread().name
                    return aesKey
                }
                override fun getExistingDecryptionKey(): SecretKey {
                    cryptoThreads += Thread.currentThread().name
                    return aesKey
                }
                override fun needsExplicitIvOnEncrypt(): Boolean = true
            }
            val dataStore = PreferenceDataStoreFactory.create(
                scope = dsScope,
                produceFile = { File(tempFolder.newFolder(), "prefs_off_main.preferences_pb") }
            )
            val repo = UserPreferencesRepository(
                dataStore = dataStore,
                cryptoManager = LocalCryptoManager(keyProvider),
                initialUid = "uid-prefs",
                cpuDispatcher = cpuDisp,
                ioDispatcher = ioDisp
            )

            repo.setUserName("Asha")
            repo.setSelectedVoice("voice_1", "Warm Voice")
            repo.saveWrappedRecoveryBundle("""{"v":1}""")

            val loaded = repo.preferencesFlow.first()
            val bundle = repo.readWrappedRecoveryBundle()
            assertEquals("Asha", loaded.userName)
            assertEquals("voice_1", loaded.selectedVoiceId)
            assertEquals("""{"v":1}""", bundle)
            assertTrue(cryptoThreads.isNotEmpty())
            assertFalse(
                "Crypto must never run on Main thread, threads=$cryptoThreads",
                cryptoThreads.any { it.startsWith("prefs-main") }
            )
        } finally {
            dsScope.cancel()
            Dispatchers.setMain(testDispatcher)
            mainExec.shutdownNow()
            ioExec.shutdownNow()
            cpuExec.shutdownNow()
        }
    }

    @Test
    fun `mapUserFacingAiError inspects deep cause chain and classifies network timeout quota and API key errors accurately`() = runTest(testDispatcher) {
        val svc = FirebaseAssistantService()

        // Wrapped UnknownHostException inside SDK RuntimeException
        val wrappedDns = RuntimeException("Gemini request failed", IOException("Transport error", UnknownHostException("firebasevertexai.googleapis.com")))
        val dnsMsg = svc.mapUserFacingAiError(wrappedDns)
        assertTrue(dnsMsg.contains("internet connection", ignoreCase = true))

        // Wrapped ConnectException
        val wrappedConnect = IllegalStateException("Call failed", ConnectException("Failed to connect"))
        assertTrue(svc.mapUserFacingAiError(wrappedConnect).contains("internet connection", ignoreCase = true))

        // Wrapped SocketTimeoutException (must classify as timeout, not generic IOException)
        val wrappedTimeout = RuntimeException("SDK timeout", IOException("Socket closed", SocketTimeoutException("Read timed out")))
        assertTrue(svc.mapUserFacingAiError(wrappedTimeout).contains("took too long", ignoreCase = true))

        // Restricted / invalid API key must NOT falsely blame missing app/google-services.json
        val apiKeyErr = RuntimeException("HTTP 403", IllegalStateException("API key not valid. Please pass a valid API key."))
        val apiKeyMsg = svc.mapUserFacingAiError(apiKeyErr)
        assertNotEquals(FirebaseAssistantService.CLOUD_AI_UNCONFIGURED_MESSAGE, apiKeyMsg)
        assertFalse(apiKeyMsg.contains("google-services.json"))
        assertTrue(apiKeyMsg.contains("API key", ignoreCase = true))

        // Service disabled must distinguish from App Check failure
        val disabledErr = RuntimeException("HTTP 403 PERMISSION_DENIED: Firebase AI Logic API has not been used in project")
        val disabledMsg = svc.mapUserFacingAiError(disabledErr)
        assertNotEquals(FirebaseAssistantService.CLOUD_AI_APP_CHECK_MESSAGE, disabledMsg)
        assertTrue(disabledMsg.contains("not enabled", ignoreCase = true))

        // Rate limit 429
        val quotaErr = RuntimeException("HTTP 429 RESOURCE_EXHAUSTED: Quota exceeded")
        assertTrue(svc.mapUserFacingAiError(quotaErr).contains("too many requests", ignoreCase = true))

        // App Check 403 attestation
        val appCheckErr = RuntimeException("Firebase App Check token is invalid (403 App attestation failed)")
        assertEquals(FirebaseAssistantService.CLOUD_AI_APP_CHECK_MESSAGE, svc.mapUserFacingAiError(appCheckErr))

        // Unconfigured warmUp exits safely without throwing
        val unconfiguredSvc = FirebaseAssistantService(firebaseAvailabilityChecker = { false })
        unconfiguredSvc.warmUp()
    }

    @Test
    fun `MobViewModel warms up AI when Cloud AI consent is enabled, uses bounded 12-msg context, and prevents duplicate retries`() = runTest(testDispatcher) {
        val dao = TrackingConversationDao()
        val crypto = LocalCryptoManager.createInMemoryForTesting()
        val repo = ConversationRepository(
            dao = dao,
            cryptoManager = crypto,
            cpuDispatcher = testDispatcher,
            ioDispatcher = testDispatcher
        )

        val convId = "conv_long"
        dao.upsertConversation(ConversationEntity(convId, crypto.encrypt("Existing chat"), 100L, 1_000L, ownerUid = "uid-1"))
        for (i in 1..20) {
            dao.insertMessage(
                MessageEntity(
                    id = "msg_$i",
                    conversationId = convId,
                    sender = if (i % 2 == 1) MessageSender.USER.name else MessageSender.MOB.name,
                    content = crypto.encrypt("Turn $i"),
                    interactionMode = InteractionMode.CONVERSATION.name,
                    actionType = null,
                    actionLabel = null,
                    actionPayload = null,
                    timestamp = 1_000L + i,
                    ownerUid = "uid-1"
                )
            )
        }

        val prefs = InMemoryPrefsStore(cloudAiConsent = true)
        val gate = CompletableDeferred<Unit>()
        val assistant = RecordingAssistantService(gate)
        val viewModel = MobViewModel(
            conversationRepository = repo,
            preferencesRepository = prefs,
            speechService = IdleSpeechService(),
            voiceOutputService = IdleVoiceOutputService(),
            assistantService = assistant,
            authSessionProvider = StaticAuthProvider("uid-1")
        )
        val collectJob = launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        assertEquals(1, assistant.warmUpCalls.get())

        // Open existing 20-message conversation and submit a query -> must use bounded recent query
        viewModel.openConversation(convId)
        advanceUntilIdle()
        dao.getMessagesOnceCalls.set(0)
        dao.getRecentMessagesCalls.set(0)

        // First prompt fails so lastFailedPrompt is populated
        assistant.nextFailure = IllegalStateException("Temporary failure")
        viewModel.onDraftChanged("New question")
        viewModel.submitDraftMessage()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(0, dao.getMessagesOnceCalls.get())
        assertEquals(1, dao.getRecentMessagesCalls.get())
        assertEquals((9..20).map { "Turn $it" }, assistant.lastHistory?.map { it.content })
        assertEquals("New question", viewModel.uiState.value.lastFailedPrompt)

        // Rapid double-tap on retryLastFailedPrompt() while in-flight must only trigger ONE AI request
        val retryGate = CompletableDeferred<Unit>()
        assistant.nextFailure = null
        assistant.gate = retryGate
        assistant.sendCalls.set(0)

        viewModel.retryLastFailedPrompt()
        viewModel.retryLastFailedPrompt()
        advanceUntilIdle()
        assertEquals(1, assistant.sendCalls.get())

        retryGate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, assistant.sendCalls.get())
        // Trailing failed user message ("New question") must be dropped while keeping 12 prior messages
        assertEquals((9..20).map { "Turn $it" }, assistant.lastHistory?.map { it.content })

        collectJob.cancel()
    }

    @Test
    fun `MobViewModel skips warmUp on init when Cloud AI consent is disabled`() = runTest(testDispatcher) {
        val prefs = InMemoryPrefsStore(cloudAiConsent = false)
        val assistant = RecordingAssistantService(CompletableDeferred(Unit))
        val viewModel = MobViewModel(
            conversationRepository = ConversationRepository(
                dao = TrackingConversationDao(),
                cryptoManager = LocalCryptoManager.createInMemoryForTesting(),
                cpuDispatcher = testDispatcher,
                ioDispatcher = testDispatcher
            ),
            preferencesRepository = prefs,
            speechService = IdleSpeechService(),
            voiceOutputService = IdleVoiceOutputService(),
            assistantService = assistant
        )
        val collectJob = launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        assertEquals(0, assistant.warmUpCalls.get())
        collectJob.cancel()
    }

    private class RecordingAssistantService(
        var gate: CompletableDeferred<Unit>
    ) : AssistantService {
        val warmUpCalls = AtomicInteger(0)
        val sendCalls = AtomicInteger(0)
        var nextFailure: Exception? = null
        var lastHistory: List<ChatMessage>? = null

        override suspend fun warmUp() {
            warmUpCalls.incrementAndGet()
        }

        override suspend fun sendMessage(
            userMessage: String,
            history: List<ChatMessage>,
            preferredMode: InteractionMode,
            language: MobLanguage
        ): AssistantResponse {
            sendCalls.incrementAndGet()
            lastHistory = history.toList()
            gate.await()
            nextFailure?.let { throw it }
            return AssistantResponse("Reply for $userMessage", InteractionMode.CONVERSATION, null)
        }
    }

    private class TrackingConversationDao : ConversationDao {
        private val conversations = MutableStateFlow<List<ConversationEntity>>(emptyList())
        private val messages = MutableStateFlow<List<MessageEntity>>(emptyList())
        val ioThreads: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val getMessagesOnceCalls = AtomicInteger(0)
        val getRecentMessagesCalls = AtomicInteger(0)

        private fun recordIo() {
            ioThreads += Thread.currentThread().name
        }

        override suspend fun getBackupEstimateRow(ownerUid: String): BackupEstimateRow {
            recordIo()
            return BackupEstimateRow()
        }

        override fun observeConversationCount(ownerUid: String): Flow<Int> =
            conversations.map { list -> if (ownerUid.isBlank()) 0 else list.count { it.ownerUid == ownerUid } }

        override fun observeConversationsWithPreview(ownerUid: String): Flow<List<ConversationWithPreviewRow>> =
            flowOf(emptyList())

        override fun searchConversationsWithPreview(ownerUid: String, query: String): Flow<List<ConversationWithPreviewRow>> =
            flowOf(emptyList())

        override fun observeMessages(ownerUid: String, conversationId: String): Flow<List<MessageEntity>> =
            messages.map { list -> list.filter { ownerUid.isNotBlank() && it.ownerUid == ownerUid && it.conversationId == conversationId } }

        override fun observeAllMessages(ownerUid: String): Flow<List<MessageEntity>> =
            messages.map { list -> list.filter { ownerUid.isNotBlank() && it.ownerUid == ownerUid } }

        override suspend fun getAllConversationsOnce(ownerUid: String): List<ConversationEntity> {
            recordIo()
            return if (ownerUid.isBlank()) emptyList() else conversations.value.filter { it.ownerUid == ownerUid }
        }

        override suspend fun getConversationForOwnerOnce(ownerUid: String, conversationId: String): ConversationEntity? {
            recordIo()
            return if (ownerUid.isBlank()) null else conversations.value.firstOrNull { it.id == conversationId && it.ownerUid == ownerUid }
        }

        override suspend fun getConversationOwner(conversationId: String): String? {
            recordIo()
            return conversations.value.firstOrNull { it.id == conversationId }?.ownerUid
        }

        override suspend fun getMessageOwner(messageId: String): String? {
            recordIo()
            return messages.value.firstOrNull { it.id == messageId }?.ownerUid
        }

        override suspend fun getAllMessagesOnce(ownerUid: String): List<MessageEntity> {
            recordIo()
            return if (ownerUid.isBlank()) emptyList() else messages.value.filter { it.ownerUid == ownerUid }
        }

        override suspend fun getMessagesOnce(ownerUid: String, conversationId: String): List<MessageEntity> {
            recordIo()
            getMessagesOnceCalls.incrementAndGet()
            return if (ownerUid.isBlank()) emptyList() else messages.value.filter { it.ownerUid == ownerUid && it.conversationId == conversationId }
        }

        override suspend fun getRecentMessagesDescOnce(ownerUid: String, conversationId: String, limit: Int): List<MessageEntity> {
            recordIo()
            getRecentMessagesCalls.incrementAndGet()
            return if (ownerUid.isBlank() || limit <= 0) emptyList()
            else messages.value
                .filter { it.ownerUid == ownerUid && it.conversationId == conversationId }
                .asReversed()
                .sortedByDescending { it.timestamp }
                .take(limit)
        }

        override suspend fun getAllConversationsForEncryptionMigrationOnce(): List<ConversationEntity> = conversations.value
        override suspend fun getAllMessagesForEncryptionMigrationOnce(): List<MessageEntity> = messages.value

        override suspend fun upsertConversation(conversation: ConversationEntity) {
            recordIo()
            conversations.value = conversations.value.filterNot { it.id == conversation.id } + conversation
        }

        override suspend fun upsertConversations(conversations: List<ConversationEntity>) {
            recordIo()
            conversations.forEach { upsertConversation(it) }
        }

        override suspend fun insertMessage(message: MessageEntity) {
            recordIo()
            messages.value = messages.value.filterNot { it.id == message.id } + message
        }

        override suspend fun insertMessages(messages: List<MessageEntity>) {
            recordIo()
            messages.forEach { insertMessage(it) }
        }

        override suspend fun updateConversationMeta(ownerUid: String, id: String, title: String, updatedAt: Long) {
            recordIo()
            conversations.value = conversations.value.map {
                if (it.id == id && it.ownerUid == ownerUid) it.copy(title = title, updatedAt = updatedAt) else it
            }
        }

        override suspend fun touchConversation(ownerUid: String, id: String, updatedAt: Long) {
            recordIo()
            conversations.value = conversations.value.map {
                if (it.id == id && it.ownerUid == ownerUid) it.copy(updatedAt = updatedAt) else it
            }
        }

        override suspend fun deleteMessagesForConversation(ownerUid: String, id: String) {
            recordIo()
            messages.value = messages.value.filterNot { it.conversationId == id && it.ownerUid == ownerUid }
        }

        override suspend fun deleteConversationRowById(ownerUid: String, id: String) {
            recordIo()
            conversations.value = conversations.value.filterNot { it.id == id && it.ownerUid == ownerUid }
        }

        override suspend fun deleteConversationById(ownerUid: String, id: String) {
            deleteMessagesForConversation(ownerUid, id)
            deleteConversationRowById(ownerUid, id)
        }

        override suspend fun deleteAllMessagesForOwner(ownerUid: String) {
            recordIo()
            messages.value = messages.value.filterNot { it.ownerUid == ownerUid }
        }

        override suspend fun deleteAllConversationsForOwner(ownerUid: String) {
            recordIo()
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
        ) = Unit

        override suspend fun upsertConversationsAndMessages(
            conversations: List<ConversationEntity>,
            messages: List<MessageEntity>
        ) = Unit
    }

    private class StaticAuthProvider(uid: String) : AuthSessionProvider {
        private val _state = MutableStateFlow(
            MobAuthState(
                user = AuthenticatedUser(uid = uid, email = "$uid@example.com"),
                isConfigured = true
            )
        )
        override val authState: StateFlow<MobAuthState> = _state.asStateFlow()
        override suspend fun attemptSilentSignIn() = Unit
        override suspend fun signInWithGoogle(activityContext: Context?) = Unit
        override suspend fun refreshSessionIfNeeded() = Unit
        override suspend fun getIdToken(forceRefresh: Boolean): String? = "tok"
        override suspend fun signOut() = Unit
        override fun clearError() = Unit
        override fun release() = Unit
    }

    private class InMemoryPrefsStore(cloudAiConsent: Boolean) : PreferencesStore {
        private val flow = MutableStateFlow(UserPreferences(cloudAiConsent = cloudAiConsent))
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

    private class IdleSpeechService : SpeechService {
        override val state: StateFlow<SpeechState> = MutableStateFlow(SpeechState(isAvailable = true)).asStateFlow()
        override fun isRecognitionAvailable(): Boolean = true
        override fun startListening(providerMode: SttProviderMode, gatewayUrl: String, languageTag: String, onFinalResult: (String) -> Unit) = Unit
        override fun stopListening() = Unit
        override fun cancel() = Unit
        override fun clearError() = Unit
        override fun release() = Unit
    }

    private class IdleVoiceOutputService : VoiceOutputService {
        override val outputState: StateFlow<VoiceOutputState> = MutableStateFlow(VoiceOutputState()).asStateFlow()
        override fun speak(text: String, providerMode: TtsProviderMode, gatewayUrl: String, languageTag: String, speechRate: Float, messageId: String?, voiceId: String, userId: String) = Unit
        override fun repeat(providerMode: TtsProviderMode, gatewayUrl: String, languageTag: String, speechRate: Float, messageId: String?, voiceId: String, userId: String) = Unit
        override fun stop() = Unit
        override fun clearNotice() = Unit
        override fun release() = Unit
    }
}
