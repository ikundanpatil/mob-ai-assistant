package com.example

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModelProvider
import androidx.startup.AppInitializer
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.WorkManagerInitializer
import com.example.auth.AuthSessionProvider
import com.example.auth.AuthenticatedUser
import com.example.auth.MobAuthState
import com.example.backup.BackupCrypto
import com.example.backup.BackupRepository
import com.example.backup.DriveApiResult
import com.example.backup.DriveAuthOutcome
import com.example.backup.DriveAuthProvider
import com.example.backup.DriveBackupApi
import com.example.backup.DriveBackupEntry
import com.example.backup.DriveStorageQuota
import com.example.backup.RestoreConflictMode
import com.example.data.local.BackupEstimateRow
import com.example.data.local.ConversationDao
import com.example.data.local.ConversationEntity
import com.example.data.local.ConversationWithPreviewRow
import com.example.data.local.MessageEntity
import com.example.data.repository.ConversationRepository
import com.example.data.repository.PreferencesStore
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
import com.example.services.AndroidVoiceSampleManager
import com.example.services.AssistantResponse
import com.example.services.AssistantService
import com.example.services.SpeechService
import com.example.services.SpeechState
import com.example.services.VoiceOutputService
import com.example.services.VoiceOutputState
import com.example.services.VoiceSampleValidator
import com.example.viewmodel.MobViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Stage44Batch1RegressionTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `C1 backup crypto, serialization, restore, and lightweight estimate run off Main dispatcher`() = runBlocking {
        val mainExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-main-thread") }
        val cpuExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-cpu-thread") }
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-io-thread") }
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        val cpuDispatcher = cpuExecutor.asCoroutineDispatcher()
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        Dispatchers.setMain(mainDispatcher)

        try {
            val dao = TrackingBackupDao()
            val cryptoMgr = LocalCryptoManager.createInMemoryForTesting()
            val cpuDispatchCount = AtomicInteger(0)
            val trackingCpuDispatcher = object : kotlinx.coroutines.CoroutineDispatcher() {
                override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                    cpuDispatchCount.incrementAndGet()
                    cpuDispatcher.dispatch(context, block)
                }
            }
            val convRepo = ConversationRepository(
                dao = dao,
                cryptoManager = cryptoMgr,
                initialOwnerUid = "uid-c1",
                cpuDispatcher = trackingCpuDispatcher,
                ioDispatcher = ioDispatcher
            )
            val prefs = InMemoryPrefsStore()
            val driveApi = FakeDriveApi()

            val seenCryptoThreads = mutableSetOf<String>()
            val backupRepo = BackupRepository(
                conversationRepository = convRepo,
                preferencesStore = prefs,
                authProvider = AlwaysAuthorizedDriveProvider(),
                driveApi = driveApi,
                backupCrypto = BackupCrypto(),
                cpuDispatcher = trackingCpuDispatcher,
                ioDispatcher = ioDispatcher,
                initialOwnerUid = "uid-c1"
            )

            // Seed one chat
            convRepo.createConversation("Health Log")
            val convId = dao.getAllConversationsOnce("uid-c1").single().id
            convRepo.addMessage(
                ChatMessage("m1", convId, MessageSender.USER, "Check blood pressure", InteractionMode.CONVERSATION, null, 100L)
            )
            dao.fullReadThreadNames.clear()

            withContext(mainDispatcher) {
                assertTrue(
                    "Expected test-main-thread, was ${Thread.currentThread().name}",
                    Thread.currentThread().name.startsWith("test-main-thread")
                )
                // 1. Lightweight estimate uses SQL aggregate on IO dispatcher and never calls full-snapshot reads
                val beforeFullConvCalls = dao.getAllConversationsCalls.get()
                val beforeFullMsgCalls = dao.getAllMessagesCalls.get()
                backupRepo.refreshLocalEstimate()
                assertTrue(backupRepo.estimatedBackupBytes.value > 0L)
                assertEquals(1, dao.estimateRowCalls.get())
                assertEquals(beforeFullConvCalls, dao.getAllConversationsCalls.get())
                assertEquals(beforeFullMsgCalls, dao.getAllMessagesCalls.get())
                assertTrue(dao.estimateThreadNames.all { it.startsWith("test-io-thread") })

                // 2. Passphrase setup, manual backup, prepareRestore, confirmRestore all succeed without blocking Main
                assertTrue(backupRepo.connectGoogleDrive() is DriveAuthOutcome.Authorized)
                val dispatchesBeforePassphrase = cpuDispatchCount.get()
                assertTrue(backupRepo.setRecoveryPassphrase("StrongPass123!").isSuccess)
                assertTrue("setRecoveryPassphrase must dispatch PBKDF2 onto cpuDispatcher", cpuDispatchCount.get() > dispatchesBeforePassphrase)

                val dispatchesBeforeBackup = cpuDispatchCount.get()
                val entry = backupRepo.performManualBackup().getOrThrow()
                assertTrue("performManualBackup must dispatch encryption/JSON onto cpuDispatcher", cpuDispatchCount.get() > dispatchesBeforeBackup)
                seenCryptoThreads += dao.fullReadThreadNames
                assertTrue("Expected DAO reads during backup", seenCryptoThreads.isNotEmpty())
                assertTrue(
                    "Expected all backup DAO reads on test-io-thread, was $seenCryptoThreads",
                    seenCryptoThreads.all { it.startsWith("test-io-thread") }
                )

                val dispatchesBeforeRestore = cpuDispatchCount.get()
                val preview = backupRepo.prepareRestore(entry, "StrongPass123!").getOrThrow()
                assertTrue("prepareRestore must dispatch decryption onto cpuDispatcher", cpuDispatchCount.get() > dispatchesBeforeRestore)
                assertEquals(1, preview.payload.conversations.size)
                assertTrue(backupRepo.confirmRestore(RestoreConflictMode.MERGE_KEEP_LOCAL).isSuccess)
                assertTrue(
                    "Expected test-main-thread, was ${Thread.currentThread().name}",
                    Thread.currentThread().name.startsWith("test-main-thread")
                )
            }
        } finally {
            Dispatchers.resetMain()
            mainExecutor.shutdownNow()
            cpuExecutor.shutdownNow()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun `C1 sending chat messages does not trigger backup estimate per message`() = runBlocking {
        val testDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(testDispatcher)

        val dao = TrackingBackupDao()
        val cryptoMgr = LocalCryptoManager.createInMemoryForTesting()
        val convRepo = ConversationRepository(
            dao = dao,
            cryptoManager = cryptoMgr,
            initialOwnerUid = "uid-msg",
            cpuDispatcher = testDispatcher,
            ioDispatcher = testDispatcher
        )
        val prefs = InMemoryPrefsStore()
        val backupRepo = BackupRepository(
            conversationRepository = convRepo,
            preferencesStore = prefs,
            authProvider = AlwaysAuthorizedDriveProvider(),
            driveApi = FakeDriveApi(),
            cpuDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            initialOwnerUid = "uid-msg"
        )
        val auth = StaticAuthProvider("uid-msg")
        val viewModel = MobViewModel(
            conversationRepository = convRepo,
            preferencesRepository = prefs,
            speechService = StubSpeechService(),
            voiceOutputService = StubVoiceOutputService(),
            assistantService = StubAssistantService(),
            backupCoordinator = backupRepo,
            authSessionProvider = auth
        )

        val collectJob = launch { viewModel.uiState.collect() }
        try {
            withTimeout(5_000L) {
                while (viewModel.uiState.value.authState.uid != "uid-msg") {
                    delay(10L)
                }
            }
            val estimatesAfterStartup = dao.estimateRowCalls.get()

            viewModel.onDraftChanged("First chat prompt")
            viewModel.submitDraftMessage()
            withTimeout(5_000L) {
                while (viewModel.uiState.value.isSending || viewModel.uiState.value.messages.size < 2) {
                    delay(10L)
                }
            }

            viewModel.onDraftChanged("Second chat prompt")
            viewModel.submitDraftMessage()
            withTimeout(5_000L) {
                while (viewModel.uiState.value.isSending || viewModel.uiState.value.messages.size < 4) {
                    delay(10L)
                }
            }

            assertEquals(
                "Chat messages must not recompute backup estimate on every turn",
                estimatesAfterStartup,
                dao.estimateRowCalls.get()
            )
        } finally {
            collectJob.cancel()
        }
    }

    @Test
    fun `C1 pbkdf2HmacSha256 buffer reuse matches standard SecretKeyFactory across multi-block outputs`() {
        val crypto = BackupCrypto()
        val salt = "salt-stage-44-test".toByteArray(Charsets.UTF_8)
        for (len in listOf(32, 64)) {
            val actual = crypto.pbkdf2HmacSha256("SeniorSafePass44", salt, 10_000, len)
            val spec = PBEKeySpec("SeniorSafePass44".toCharArray(), salt, 10_000, len * 8)
            val expected = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            assertArrayEquals(expected, actual)
        }
    }

    @Test
    fun `C2 MainActivity configuration change retains ViewModel and preserves active staged voice samples and singletons`() {
        val wasChoreographerPaused = org.robolectric.shadows.ShadowChoreographer.isPaused()
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val container = MobAppContainer.from(context)
        val tempDir = File(context.cacheDir, VoiceSampleValidator.TEMP_DIR_NAME).apply { mkdirs() }
        val stagedFile = File(tempDir, "${VoiceSampleValidator.TEMP_FILE_PREFIX}retained.m4a").apply {
            writeBytes(ByteArray(2048) { 0x1A })
        }

        if (!WorkManager.isInitialized()) {
            AppInitializer.getInstance(context).initializeComponent(WorkManagerInitializer::class.java)
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        var standaloneMgr: AndroidVoiceSampleManager? = null
        try {
            val activity1 = controller.get()
            val vm1 = ViewModelProvider(activity1)[MobViewModel::class.java]
            val client1 = container.voiceGatewayOkHttpClient
            val db1 = container.database

            assertTrue("Staged file must survive Activity launch", stagedFile.exists())

            // Simulate configuration change (rotation / dark mode / foldable posture)
            controller.configurationChange()
            val activity2 = controller.get()
            val vm2 = ViewModelProvider(activity2)[MobViewModel::class.java]

            assertSame("Retained MobViewModel must remain identical across configuration changes", vm1, vm2)
            assertSame("Shared OkHttpClient must remain singleton across configuration changes", client1, container.voiceGatewayOkHttpClient)
            assertSame("Shared Room database must remain singleton across configuration changes", db1, container.database)
            assertTrue("Staged voice sample must NOT be deleted during configuration change", stagedFile.exists())

            // Direct construction of AndroidVoiceSampleManager must also never delete existing temp samples in init
            standaloneMgr = AndroidVoiceSampleManager(context)
            assertTrue("AndroidVoiceSampleManager init must not delete staged temp samples", stagedFile.exists())
        } finally {
            standaloneMgr?.release()
            runCatching {
                controller.get().findViewById<android.view.ViewGroup>(android.R.id.content)?.removeAllViews()
            }
            controller.pause().stop().destroy()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            org.robolectric.shadows.ShadowChoreographer.setPaused(wasChoreographerPaused)
        }
    }

    private class TrackingBackupDao : ConversationDao {
        private val conversations = MutableStateFlow<List<ConversationEntity>>(emptyList())
        private val messages = MutableStateFlow<List<MessageEntity>>(emptyList())
        val estimateRowCalls = AtomicInteger(0)
        val getAllConversationsCalls = AtomicInteger(0)
        val getAllMessagesCalls = AtomicInteger(0)
        val estimateThreadNames = mutableListOf<String>()
        val fullReadThreadNames = mutableListOf<String>()

        override suspend fun getBackupEstimateRow(ownerUid: String): BackupEstimateRow {
            estimateRowCalls.incrementAndGet()
            estimateThreadNames += Thread.currentThread().name
            if (ownerUid.isBlank()) return BackupEstimateRow()
            val convs = conversations.value.filter { it.ownerUid == ownerUid }
            val msgs = messages.value.filter { it.ownerUid == ownerUid }
            return BackupEstimateRow(
                conversationCount = convs.size,
                messageCount = msgs.size,
                totalTitleChars = convs.sumOf { it.title.length.toLong() },
                totalMessageChars = msgs.sumOf { it.content.length.toLong() }
            )
        }

        override fun observeConversationCount(ownerUid: String): Flow<Int> =
            conversations.map { list ->
                if (ownerUid.isBlank()) 0 else list.count { it.ownerUid == ownerUid }
            }

        override fun observeConversationsWithPreview(ownerUid: String): Flow<List<ConversationWithPreviewRow>> =
            conversations.map { list ->
                list.filter { ownerUid.isNotBlank() && it.ownerUid == ownerUid }.map {
                    ConversationWithPreviewRow(it.id, it.title, it.createdAt, it.updatedAt, null, it.ownerUid)
                }
            }

        override fun searchConversationsWithPreview(ownerUid: String, query: String): Flow<List<ConversationWithPreviewRow>> =
            observeConversationsWithPreview(ownerUid)

        override fun observeMessages(ownerUid: String, conversationId: String): Flow<List<MessageEntity>> =
            messages.map { list -> list.filter { ownerUid.isNotBlank() && it.ownerUid == ownerUid && it.conversationId == conversationId } }

        override fun observeAllMessages(ownerUid: String): Flow<List<MessageEntity>> =
            messages.map { list -> list.filter { ownerUid.isNotBlank() && it.ownerUid == ownerUid } }

        override suspend fun getAllConversationsOnce(ownerUid: String): List<ConversationEntity> {
            getAllConversationsCalls.incrementAndGet()
            fullReadThreadNames += Thread.currentThread().name
            return if (ownerUid.isBlank()) emptyList() else conversations.value.filter { it.ownerUid == ownerUid }
        }

        override suspend fun getConversationForOwnerOnce(ownerUid: String, conversationId: String): ConversationEntity? =
            if (ownerUid.isBlank()) null else conversations.value.firstOrNull { it.id == conversationId && it.ownerUid == ownerUid }

        override suspend fun getConversationOwner(conversationId: String): String? =
            conversations.value.firstOrNull { it.id == conversationId }?.ownerUid

        override suspend fun getMessageOwner(messageId: String): String? =
            messages.value.firstOrNull { it.id == messageId }?.ownerUid

        override suspend fun getAllMessagesOnce(ownerUid: String): List<MessageEntity> {
            getAllMessagesCalls.incrementAndGet()
            fullReadThreadNames += Thread.currentThread().name
            return if (ownerUid.isBlank()) emptyList() else messages.value.filter { it.ownerUid == ownerUid }
        }

        override suspend fun getMessagesOnce(ownerUid: String, conversationId: String): List<MessageEntity> =
            if (ownerUid.isBlank()) emptyList() else messages.value.filter { it.ownerUid == ownerUid && it.conversationId == conversationId }

        override suspend fun getRecentMessagesDescOnce(ownerUid: String, conversationId: String, limit: Int): List<MessageEntity> =
            if (ownerUid.isBlank() || limit <= 0) emptyList()
            else messages.value
                .filter { it.ownerUid == ownerUid && it.conversationId == conversationId }
                .asReversed()
                .sortedByDescending { it.timestamp }
                .take(limit)

        override suspend fun getAllConversationsForEncryptionMigrationOnce(): List<ConversationEntity> = conversations.value
        override suspend fun getAllMessagesForEncryptionMigrationOnce(): List<MessageEntity> = messages.value
        override suspend fun upsertConversation(conversation: ConversationEntity) {
            conversations.value = conversations.value.filterNot { it.id == conversation.id } + conversation
        }
        override suspend fun upsertConversations(conversations: List<ConversationEntity>) {
            conversations.forEach { upsertConversation(it) }
        }
        override suspend fun insertMessage(message: MessageEntity) {
            messages.value = messages.value.filterNot { it.id == message.id } + message
        }
        override suspend fun insertMessages(messages: List<MessageEntity>) {
            messages.forEach { insertMessage(it) }
        }
        override suspend fun updateConversationMeta(ownerUid: String, id: String, title: String, updatedAt: Long) {
            conversations.value = conversations.value.map {
                if (it.id == id && it.ownerUid == ownerUid) it.copy(title = title, updatedAt = updatedAt) else it
            }
        }
        override suspend fun touchConversation(ownerUid: String, id: String, updatedAt: Long) {
            conversations.value = conversations.value.map {
                if (it.id == id && it.ownerUid == ownerUid) it.copy(updatedAt = updatedAt) else it
            }
        }
        override suspend fun deleteMessagesForConversation(ownerUid: String, id: String) {
            messages.value = messages.value.filterNot { it.conversationId == id && it.ownerUid == ownerUid }
        }
        override suspend fun deleteConversationRowById(ownerUid: String, id: String) {
            conversations.value = conversations.value.filterNot { it.id == id && it.ownerUid == ownerUid }
        }
        override suspend fun deleteConversationById(ownerUid: String, id: String) {
            deleteMessagesForConversation(ownerUid, id)
            deleteConversationRowById(ownerUid, id)
        }
        override suspend fun deleteAllMessagesForOwner(ownerUid: String) {
            messages.value = messages.value.filterNot { it.ownerUid == ownerUid }
        }
        override suspend fun deleteAllConversationsForOwner(ownerUid: String) {
            conversations.value = conversations.value.filterNot { it.ownerUid == ownerUid }
        }
        override suspend fun clearAllHistory(ownerUid: String) {
            deleteAllMessagesForOwner(ownerUid)
            deleteAllConversationsForOwner(ownerUid)
        }
        override suspend fun replaceAllConversationsAndMessagesForOwner(ownerUid: String, conversations: List<ConversationEntity>, messages: List<MessageEntity>) {
            clearAllHistory(ownerUid)
            upsertConversations(conversations)
            insertMessages(messages)
        }
        override suspend fun upsertConversationsAndMessages(conversations: List<ConversationEntity>, messages: List<MessageEntity>) {
            upsertConversations(conversations)
            insertMessages(messages)
        }
    }

    private class InMemoryPrefsStore : PreferencesStore {
        private val flow = MutableStateFlow(UserPreferences())
        override val preferencesFlow: Flow<UserPreferences> = flow
        override val customVoicesFlow: Flow<List<VoiceProfile>> = flowOf(emptyList())
        private var bundle: String? = null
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
        override suspend fun setGoogleDriveConnection(connected: Boolean, accountEmail: String) =
            flow.update { it.copy(googleDriveConnected = connected, googleDriveAccountEmail = accountEmail) }
        override suspend fun setAutoBackupEnabled(enabled: Boolean) = flow.update { it.copy(autoBackupEnabled = enabled) }
        override suspend fun updateBackupStatus(timestampMs: Long, sizeBytes: Long, statusMessage: String) =
            flow.update { it.copy(lastBackupTimestampMs = timestampMs, lastBackupSizeBytes = sizeBytes, lastBackupStatus = statusMessage) }
        override suspend fun setHasRecoveryCredential(configured: Boolean) = flow.update { it.copy(hasRecoveryCredential = configured) }
        override suspend fun saveWrappedRecoveryBundle(wrappedBundleJson: String) {
            bundle = wrappedBundleJson
            flow.update { it.copy(hasRecoveryCredential = true) }
        }
        override suspend fun readWrappedRecoveryBundle(): String? = bundle
        override suspend fun clearWrappedRecoveryBundle() {
            bundle = null
            flow.update { it.copy(hasRecoveryCredential = false, autoBackupEnabled = false) }
        }
        override suspend fun applyRestoredPreferences(restored: UserPreferences) = Unit
    }

    private class AlwaysAuthorizedDriveProvider : DriveAuthProvider {
        override suspend fun authorize(): DriveAuthOutcome = DriveAuthOutcome.Authorized("tok")
        override suspend fun tryAcquireTokenSilently(): DriveAuthOutcome = DriveAuthOutcome.Authorized("tok")
        override fun parseAuthorizationIntentResult(data: Intent?): DriveAuthOutcome = DriveAuthOutcome.Cancelled
        override suspend fun invalidateToken(token: String) = Unit
        override suspend fun revokeAccess() = Unit
    }

    private class FakeDriveApi : DriveBackupApi {
        private val files = linkedMapOf<String, Pair<DriveBackupEntry, ByteArray>>()
        override suspend fun fetchStorageQuota(accessToken: String): DriveApiResult<DriveStorageQuota> =
            DriveApiResult.Success(DriveStorageQuota(10_000_000L, 1_000L, 1_000L, 0L, "u@example.com"))
        override suspend fun listBackups(accessToken: String): DriveApiResult<List<DriveBackupEntry>> =
            DriveApiResult.Success(files.values.map { it.first })
        override suspend fun uploadBackup(accessToken: String, fileName: String, encryptedEnvelopeBytes: ByteArray, appProperties: Map<String, String>): DriveApiResult<DriveBackupEntry> {
            val id = "f_${files.size + 1}"
            val entry = DriveBackupEntry(id, fileName, encryptedEnvelopeBytes.size.toLong(), "2026-11-24T00:00:00Z", 10L, "1.0", 1, 1, 1)
            files[id] = entry to encryptedEnvelopeBytes
            return DriveApiResult.Success(entry)
        }
        override suspend fun downloadBackupBytes(accessToken: String, fileId: String): DriveApiResult<ByteArray> =
            files[fileId]?.let { DriveApiResult.Success(it.second) } ?: DriveApiResult.NotFound("missing")
        override suspend fun deleteBackup(accessToken: String, fileId: String): DriveApiResult<Unit> =
            DriveApiResult.Success(Unit)
    }

    private class StaticAuthProvider(uid: String) : AuthSessionProvider {
        private val _authState = MutableStateFlow(MobAuthState(user = AuthenticatedUser(uid, "$uid@example.com")))
        override val authState: StateFlow<MobAuthState> = _authState.asStateFlow()
        override suspend fun attemptSilentSignIn() = Unit
        override suspend fun signInWithGoogle(activityContext: Context?) = Unit
        override suspend fun refreshSessionIfNeeded() = Unit
        override suspend fun getIdToken(forceRefresh: Boolean): String? = "tok"
        override suspend fun signOut() = Unit
        override fun clearError() = Unit
        override fun release() = Unit
    }

    private class StubSpeechService : SpeechService {
        private val _state = MutableStateFlow(SpeechState())
        override val state: StateFlow<SpeechState> = _state.asStateFlow()
        override fun isRecognitionAvailable(): Boolean = true
        override fun startListening(providerMode: SttProviderMode, gatewayUrl: String, languageTag: String, onFinalResult: (String) -> Unit) = Unit
        override fun stopListening() = Unit
        override fun cancel() = Unit
        override fun clearError() = Unit
        override fun release() = Unit
    }

    private class StubVoiceOutputService : VoiceOutputService {
        private val _outputState = MutableStateFlow(VoiceOutputState())
        override val outputState: StateFlow<VoiceOutputState> = _outputState.asStateFlow()
        override fun speak(text: String, providerMode: TtsProviderMode, gatewayUrl: String, languageTag: String, speechRate: Float, messageId: String?, voiceId: String, userId: String) = Unit
        override fun previewVoice(voice: VoiceProfile, gatewayUrl: String, languageTag: String, speechRate: Float, userId: String) = Unit
        override fun repeat(providerMode: TtsProviderMode, gatewayUrl: String, languageTag: String, speechRate: Float, messageId: String?, voiceId: String, userId: String) = Unit
        override fun stop() = Unit
        override fun clearNotice() = Unit
        override fun release() = Unit
    }

    private class StubAssistantService : AssistantService {
        override suspend fun sendMessage(userMessage: String, history: List<ChatMessage>, preferredMode: InteractionMode, language: MobLanguage): AssistantResponse =
            AssistantResponse("Ack: $userMessage", InteractionMode.CONVERSATION, null)
    }
}
