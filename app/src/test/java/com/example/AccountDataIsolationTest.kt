package com.example

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import com.example.auth.AuthSessionProvider
import com.example.auth.AuthenticatedUser
import com.example.auth.MobAuthState
import com.example.backup.BackupCrypto
import com.example.backup.BackupRepository
import com.example.backup.BackupScheduler
import com.example.backup.DriveApiResult
import com.example.backup.DriveAuthOutcome
import com.example.backup.DriveAuthProvider
import com.example.backup.DriveBackupApi
import com.example.backup.DriveBackupEntry
import com.example.backup.DriveStorageQuota
import com.example.backup.PureJsonCodec
import com.example.backup.executeScheduledBackupWork
import com.example.data.local.ConversationEntity
import com.example.data.local.MessageEntity
import com.example.data.local.MobDatabase
import com.example.data.repository.ConversationRepository
import com.example.data.repository.UserPreferencesRepository
import com.example.data.security.LocalCryptoManager
import com.example.model.ChatMessage
import com.example.model.InteractionMode
import com.example.model.MessageSender
import com.example.model.MobDestination
import com.example.model.MobLanguage
import com.example.model.SttProviderMode
import com.example.model.TtsProviderMode
import com.example.model.UserPreferences
import com.example.model.VoiceProfile
import com.example.services.AssistantResponse
import com.example.services.AssistantService
import com.example.services.GatewayResult
import com.example.services.SpeechService
import com.example.services.SpeechState
import com.example.services.VoiceCatalogGateway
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
class AccountDataIsolationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `room v1 to v2 migration preserves legacy data with blank ownerUid and never exposes it to any account`() = runBlocking {
        val dbName = "mob_migration_v1_v2.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        // Create authentic v1 Room SQLite database matching 1.json schema
        val sqlite = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            sqlite.execSQL(
                "CREATE TABLE IF NOT EXISTS `conversations` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
            )
            sqlite.execSQL(
                "CREATE TABLE IF NOT EXISTS `messages` (`id` TEXT NOT NULL, `conversationId` TEXT NOT NULL, `sender` TEXT NOT NULL, `content` TEXT NOT NULL, `interactionMode` TEXT NOT NULL, `actionType` TEXT, `actionLabel` TEXT, `actionPayload` TEXT, `timestamp` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`conversationId`) REFERENCES `conversations`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
            )
            sqlite.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_messages_conversationId` ON `messages` (`conversationId`)"
            )
            sqlite.execSQL(
                "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)"
            )
            sqlite.execSQL(
                "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '2acc5ad9810b2aa9237e9f0ab41671c7')"
            )
            sqlite.execSQL(
                "INSERT INTO conversations (id, title, createdAt, updatedAt) VALUES ('legacy_conv_1', 'Legacy Medical Notes', 1000, 2000)"
            )
            sqlite.execSQL(
                "INSERT INTO messages (id, conversationId, sender, content, interactionMode, actionType, actionLabel, actionPayload, timestamp) VALUES ('legacy_msg_1', 'legacy_conv_1', 'USER', 'Blood pressure log', 'CONVERSATION', NULL, NULL, NULL, 1500)"
            )
            sqlite.version = 1
        } finally {
            sqlite.close()
        }

        val migratedDb = Room.databaseBuilder(context, MobDatabase::class.java, dbName)
            .addMigrations(*MobDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .setJournalMode(androidx.room.RoomDatabase.JournalMode.TRUNCATE)
            .build()
        try {
            val dao = migratedDb.conversationDao()
            val crypto = LocalCryptoManager.createInMemoryForTesting()
            val repo = ConversationRepository(dao, crypto)

            // Verify raw legacy rows are preserved intact on disk with blank ownerUid
            val allConvs = dao.getAllConversationsForEncryptionMigrationOnce()
            val allMsgs = dao.getAllMessagesForEncryptionMigrationOnce()
            assertEquals(1, allConvs.size)
            assertEquals("legacy_conv_1", allConvs[0].id)
            assertEquals("", allConvs[0].ownerUid)
            assertEquals(1, allMsgs.size)
            assertEquals("", allMsgs[0].ownerUid)

            // Signed-out user, User A, and User B MUST NOT receive or adopt legacy rows
            assertTrue(repo.observeConversations("").first().isEmpty())

            repo.setActiveOwner("uid-A")
            assertTrue(repo.observeConversations("").first().isEmpty())
            assertTrue(repo.getMessagesOnce("legacy_conv_1").isEmpty())

            // Appending to a legacy conversation under User A must be rejected
            val appendRejected = runCatching {
                repo.addMessage(
                    ChatMessage("m_bad", "legacy_conv_1", MessageSender.USER, "Inject", InteractionMode.CONVERSATION, null, 3000L)
                )
            }
            assertTrue(appendRejected.exceptionOrNull() is SecurityException)

            // Deleting history as User A must NOT delete legacy unowned rows
            repo.deleteConversation("legacy_conv_1")
            repo.clearAllHistory()
            assertEquals(1, dao.getAllConversationsForEncryptionMigrationOnce().size)

            // Switching to User B also never sees legacy rows
            repo.setActiveOwner("uid-B")
            assertTrue(repo.observeConversations("").first().isEmpty())

            // Plaintext encryption migration encrypts legacy rows in-place while preserving ownerUid=''
            val encryptedCount = repo.migrateLegacyPlaintextRecords()
            assertEquals(2, encryptedCount)
            val afterMigConv = dao.getAllConversationsForEncryptionMigrationOnce().single()
            assertEquals("", afterMigConv.ownerUid)
            assertTrue(afterMigConv.title.startsWith("enc:v1:"))
            assertEquals("", dao.getAllMessagesForEncryptionMigrationOnce().single().ownerUid)
            assertTrue(repo.observeConversations("").first().isEmpty())
        } finally {
            migratedDb.close()
            dbFile.delete()
        }
    }

    @Test
    fun `conversation repository enforces UID isolation blank UID guards and restore collision safety`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, MobDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.conversationDao()
            val crypto = LocalCryptoManager.createInMemoryForTesting()
            val repo = ConversationRepository(dao, crypto)

            // Signed-out / blank UIDs cannot write or query
            assertTrue(repo.observeConversations("").first().isEmpty())
            assertTrue(runCatching { repo.createConversation("Should fail signed out") }.isFailure)
            repo.setActiveOwner("   ")
            assertNull(repo.currentActiveOwner())
            assertTrue(runCatching { repo.createConversation("Should fail blank") }.isFailure)

            // Direct DAO SQL also refuses blank ownerUid
            dao.upsertConversation(ConversationEntity("blank_1", "Blank", 1L, 1L, ownerUid = ""))
            assertTrue(dao.getAllConversationsOnce("").isEmpty())
            assertTrue(dao.observeConversationsWithPreview("").first().isEmpty())
            dao.clearAllHistory("")
            assertEquals(1, dao.getAllConversationsForEncryptionMigrationOnce().size)

            // User A writes a conversation
            repo.setActiveOwner("uid-A")
            val convA = repo.createConversation("Alice Pharmacy")
            repo.addMessage(
                ChatMessage("msg_a1", convA, MessageSender.USER, "Order refill", InteractionMode.CONVERSATION, null, 100L)
            )
            assertEquals(1, repo.observeConversations("refill").first().size)

            // User B writes a conversation and CANNOT read, search, append, or delete User A's data
            repo.setActiveOwner("uid-B")
            assertTrue(repo.observeConversations("").first().isEmpty())
            assertTrue(repo.observeConversations("refill").first().isEmpty())
            assertTrue(repo.observeMessages(convA).first().isEmpty())
            assertTrue(repo.getMessagesOnce(convA).isEmpty())

            assertTrue(
                runCatching {
                    repo.addMessage(ChatMessage("msg_hijack", convA, MessageSender.USER, "Hijack", InteractionMode.CONVERSATION, null, 200L))
                }.exceptionOrNull() is SecurityException
            )

            repo.deleteConversation(convA)
            repo.clearAllHistory()

            val convB = repo.createConversation("Bob Groceries")
            repo.addMessage(
                ChatMessage("msg_b1", convB, MessageSender.USER, "Buy apples", InteractionMode.CONVERSATION, null, 300L)
            )

            // Snapshot restore with REPLACE_ALL + colliding PK ID under User B must remap PK and leave User A intact
            val snapshotSummaryA = com.example.model.ConversationSummary(
                id = convA,
                title = "Alice Pharmacy",
                lastMessagePreview = "Order refill",
                createdAt = 100L,
                updatedAt = 100L
            )
            val snapshotMsgA = ChatMessage("msg_a1", convA, MessageSender.USER, "Cloned payload", InteractionMode.CONVERSATION, null, 100L)
            repo.restoreFromSnapshot(
                conversations = listOf(snapshotSummaryA),
                messages = listOf(snapshotMsgA),
                replaceExisting = true,
                keepLocalOnConflict = true
            )

            val bConvs = repo.observeConversations("").first()
            assertEquals(1, bConvs.size)
            assertFalse("Colliding ID must be remapped instead of overwriting User A", bConvs[0].id == convA)
            assertEquals("Alice Pharmacy", bConvs[0].title)
            assertEquals("Cloned payload", repo.getMessagesOnce(bConvs[0].id).single().content)

            // User A's original conversation & message remain completely untouched
            repo.setActiveOwner("uid-A")
            val aConvs = repo.observeConversations("").first()
            assertEquals(listOf(convA), aConvs.map { it.id })
            assertEquals("Order refill", repo.getMessagesOnce(convA).single().content)
        } finally {
            db.close()
        }
    }

    @Test
    fun `user preferences repository isolates all fields per UID ignores legacy keys and scopes restored TTS settings`() = runBlocking {
        val (dataStore, dsScope) = createIsolatedPrefsDataStore()
        try {
            // Seed legacy un-prefixed DataStore keys that MUST NOT leak into any account
            dataStore.edit { prefs ->
                prefs[stringPreferencesKey("user_name")] = "Legacy Shared User"
                prefs[stringPreferencesKey("tts_provider")] = TtsProviderMode.ANDROID_NATIVE.name
                prefs[booleanPreferencesKey("google_drive_connected")] = true
                prefs[stringPreferencesKey("google_drive_account_email")] = "legacy@gmail.com"
            }

            val crypto = LocalCryptoManager.createInMemoryForTesting()
            val repo = UserPreferencesRepository(dataStore, crypto)

            // Signed-out state must NOT inherit legacy keys and ignores account-scoped writes
            val signedOutPrefs = repo.preferencesFlow.first()
            assertEquals("", signedOutPrefs.userName)
            assertEquals(TtsProviderMode.ELEVENLABS, signedOutPrefs.ttsProvider)
            assertFalse(signedOutPrefs.googleDriveConnected)
            repo.setUserName("Should Not Persist Signed Out")
            repo.setGoogleDriveConnection(true, "blocked@gmail.com")
            repo.saveWrappedRecoveryBundle("""{"v":1}""")
            assertNull(repo.readWrappedRecoveryBundle())
            assertEquals("", repo.preferencesFlow.first().userName)
            assertFalse(repo.preferencesFlow.first().googleDriveConnected)

            // Configure User A
            repo.setActiveUser("uid-A")
            assertEquals("", repo.preferencesFlow.first().userName)
            assertEquals(TtsProviderMode.ELEVENLABS, repo.preferencesFlow.first().ttsProvider)
            assertFalse(repo.preferencesFlow.first().googleDriveConnected)
            repo.setUserName("Alice")
            repo.setTtsProvider(TtsProviderMode.ELEVENLABS)
            repo.setVoiceGatewayUrl("https://alice-gw.example.com")
            repo.setCloudAiConsent(false)
            repo.setCloudVoiceConsent(true)
            repo.setGoogleDriveConnection(true, "alice@drive.test")
            repo.setAutoBackupEnabled(true)
            repo.saveWrappedRecoveryBundle("""{"salt":"alice"}""")
            repo.saveCustomVoiceProfile(VoiceProfile("voice_a", "Alice Custom", "cloned", isCustom = true, ownerUid = "uid-A"))
            repo.setSelectedVoice("voice_a", "Alice Custom")

            // Blank-owner custom voice must never bypass ownership
            repo.saveCustomVoiceProfile(VoiceProfile("voice_blank", "Blank Voice", "cloned", isCustom = true, ownerUid = ""))
            val aLoadedVoices = repo.customVoicesFlow.first()
            assertTrue(aLoadedVoices.all { it.ownerUid == "uid-A" })

            // Switch to User B -> clean account isolation
            repo.setActiveUser("uid-B")
            val bInitial = repo.preferencesFlow.first()
            assertEquals("", bInitial.userName)
            assertEquals("", bInitial.voiceGatewayUrl)
            assertEquals(TtsProviderMode.ELEVENLABS, bInitial.ttsProvider)
            assertTrue(bInitial.cloudAiConsent)
            assertFalse(bInitial.cloudVoiceConsent)
            assertFalse(bInitial.googleDriveConnected)
            assertFalse(bInitial.autoBackupEnabled)
            assertFalse(bInitial.hasRecoveryCredential)
            assertNull(repo.readWrappedRecoveryBundle())
            assertTrue(repo.customVoicesFlow.first().isEmpty())

            // Apply restored preferences under User B (including TTS provider & consent)
            repo.setUserName("Bob")
            repo.setGoogleDriveConnection(true, "bob@drive.test")
            repo.applyRestoredPreferences(
                UserPreferences(
                    userName = "Bob Restored",
                    preferredMode = InteractionMode.COMMAND,
                    ttsProvider = TtsProviderMode.ANDROID_NATIVE,
                    sttProvider = SttProviderMode.ANDROID_NATIVE,
                    language = MobLanguage.HINDI,
                    selectedVoiceId = "restored_voice_b",
                    selectedVoiceName = "Bob Restored Voice",
                    cloudAiConsent = false,
                    cloudVoiceConsent = true
                )
            )

            val bRestored = repo.preferencesFlow.first()
            assertEquals("Bob Restored", bRestored.userName)
            assertEquals(TtsProviderMode.ANDROID_NATIVE, bRestored.ttsProvider)
            assertEquals("bob@drive.test", bRestored.googleDriveAccountEmail)
            assertFalse(bRestored.cloudAiConsent)

            // Switching back to User A preserves Alice's exact prefs, TTS provider, voice, and recovery bundle untouched
            repo.setActiveUser("uid-A")
            val aRestored = repo.preferencesFlow.first()
            assertEquals("Alice", aRestored.userName)
            assertEquals("alice@drive.test", aRestored.googleDriveAccountEmail)
            assertEquals("https://alice-gw.example.com", aRestored.voiceGatewayUrl)
            assertEquals("voice_a", aRestored.selectedVoiceId)
            assertEquals(TtsProviderMode.ELEVENLABS, aRestored.ttsProvider)
            assertFalse(aRestored.cloudAiConsent)
            assertEquals("""{"salt":"alice"}""", repo.readWrappedRecoveryBundle())

            // Switching back to User B preserves Bob's restored ANDROID_NATIVE TTS provider
            repo.setActiveUser("uid-B")
            assertEquals(TtsProviderMode.ANDROID_NATIVE, repo.preferencesFlow.first().ttsProvider)

            // Sign out clears active identity/Drive/voice state
            repo.setActiveUser(null)
            val signedOutAgain = repo.preferencesFlow.first()
            assertEquals("", signedOutAgain.userName)
            assertEquals("", signedOutAgain.selectedVoiceId)
            assertFalse(signedOutAgain.googleDriveConnected)
            assertEquals(TtsProviderMode.ELEVENLABS, signedOutAgain.ttsProvider)
        } finally {
            dsScope.cancel()
        }
    }

    @Test
    fun `mob viewModel account switching and sign-out clear active session preferences drive cache and custom voices`() = runBlocking {
        val (dataStore, dsScope) = createIsolatedPrefsDataStore()
        val db = Room.inMemoryDatabaseBuilder(context, MobDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val crypto = LocalCryptoManager.createInMemoryForTesting()
        val convRepo = ConversationRepository(db.conversationDao(), crypto)
        val prefsRepo = UserPreferencesRepository(dataStore, crypto)
        val auth = MultiUserAuthProvider()
        val driveApi = FakeAccountDriveApi()
        val scheduler = RecordingAccountScheduler()
        val backupRepo = BackupRepository(
            conversationRepository = convRepo,
            preferencesStore = prefsRepo,
            authProvider = StaticDriveAuthProvider(),
            driveApi = driveApi,
            scheduler = scheduler
        )
        val gateway = FakeVoiceGateway()

        val viewModel = MobViewModel(
            conversationRepository = convRepo,
            preferencesRepository = prefsRepo,
            speechService = StubSpeechService(),
            voiceOutputService = StubVoiceOutputService(),
            assistantService = StubAssistantService(),
            backupCoordinator = backupRepo,
            authSessionProvider = auth,
            voiceCatalogGateway = gateway
        )
        val collectJob = launch { viewModel.uiState.collect() }

        try {
            // 1. Sign in User A and populate chats, draft, Drive, and catalog
            auth.setUser("uid-A", "alice@example.com")
            awaitUntil { viewModel.uiState.value.authState.uid == "uid-A" }

            viewModel.setUserName("Alice")
            viewModel.setCloudVoiceConsent(true)
            viewModel.setVoiceGatewayUrl("https://gw.example.com")
            viewModel.onDraftChanged("Alice question")
            viewModel.submitDraftMessage()
            awaitUntil { viewModel.uiState.value.totalSavedCount == 1 && !viewModel.uiState.value.isSending }

            val convAId = viewModel.uiState.value.activeConversationId
            assertNotNull(convAId)
            assertEquals(MobDestination.CONVERSATION, viewModel.uiState.value.destination)

            gateway.catalogVoices = listOf(
                VoiceProfile("public_v", "Rachel", "premade"),
                VoiceProfile("blank_custom", "Leaky Blank", "cloned", isCustom = true, ownerUid = ""),
                VoiceProfile("foreign_custom", "Bob Clone", "cloned", isCustom = true, ownerUid = "uid-B"),
                VoiceProfile("alice_custom", "Alice Clone", "cloned", isCustom = true, ownerUid = "uid-A")
            )
            viewModel.loadVoiceCatalog()
            awaitUntil { viewModel.uiState.value.personalVoiceState.hasLoadedOnce }
            assertEquals(
                listOf("public_v", "alice_custom"),
                viewModel.uiState.value.personalVoiceState.voices.map { it.voiceId }
            )

            viewModel.connectGoogleDrive()
            viewModel.setRecoveryPassphrase("AliceBackupPass123")
            awaitUntil {
                viewModel.uiState.value.preferences.googleDriveConnected &&
                    viewModel.uiState.value.preferences.hasRecoveryCredential
            }
            viewModel.triggerManualBackup()
            awaitUntil { viewModel.uiState.value.backupState.backups.size == 1 }
            val aliceEstimateBytes = viewModel.uiState.value.backupState.estimatedBackupBytes
            assertTrue(aliceEstimateBytes > 1500L)
            viewModel.onDraftChanged("Unsent draft from Alice")

            // 2. Switch to User B -> everything belonging to Alice MUST disappear immediately
            auth.setUser("uid-B", "bob@example.com")
            awaitUntil {
                viewModel.uiState.value.authState.uid == "uid-B" &&
                    viewModel.uiState.value.preferences.userName.isEmpty() &&
                    viewModel.uiState.value.totalSavedCount == 0 &&
                    viewModel.uiState.value.backupState.backups.isEmpty()
            }

            val bState = viewModel.uiState.value
            assertEquals(MobDestination.HOME, bState.destination)
            assertNull(bState.activeConversationId)
            assertTrue(bState.messages.isEmpty())
            assertEquals("", bState.draftText)
            assertFalse(bState.preferences.googleDriveConnected)
            assertNull(bState.backupState.storageQuota)
            assertTrue(
                "Bob's recalculated empty-account estimate must exclude Alice's conversations",
                bState.backupState.estimatedBackupBytes < aliceEstimateBytes
            )
            assertTrue(bState.personalVoiceState.voices.isEmpty())

            // 3. Sign out -> clean signed-out mode, backup estimate cleared to 0, sending stays ephemeral without Room writes
            viewModel.setUserName("Bob")
            awaitUntil { viewModel.uiState.value.preferences.userName == "Bob" }
            auth.signOut()
            awaitUntil {
                !viewModel.uiState.value.authState.isSignedIn &&
                    viewModel.uiState.value.preferences.userName.isEmpty() &&
                    viewModel.uiState.value.backupState.estimatedBackupBytes == 0L
            }

            viewModel.onDraftChanged("Signed-out private prompt")
            viewModel.submitDraftMessage()
            awaitUntil { viewModel.uiState.value.messages.size == 2 && !viewModel.uiState.value.isSending }
            assertTrue(viewModel.uiState.value.isEphemeralSession)
            assertEquals(0, viewModel.uiState.value.totalSavedCount)
            assertEquals(0, db.conversationDao().getAllConversationsOnce("").size)

            // 4. Sign back in as User A -> Alice's saved chats & preferences return cleanly
            auth.setUser("uid-A", "alice@example.com")
            awaitUntil {
                viewModel.uiState.value.authState.uid == "uid-A" &&
                    viewModel.uiState.value.preferences.userName == "Alice" &&
                    viewModel.uiState.value.totalSavedCount == 1 &&
                    viewModel.uiState.value.groupedHistory.isNotEmpty()
            }
            assertEquals("Alice question", viewModel.uiState.value.groupedHistory.first().items.first().title)
            assertTrue(viewModel.uiState.value.preferences.googleDriveConnected)
        } finally {
            collectJob.cancel()
            db.close()
            dsScope.cancel()
        }
    }

    @Test
    fun `scheduled backup worker never runs while signed out or under wrong account and respects owner UID`() = runBlocking {
        val (dataStore, dsScope) = createIsolatedPrefsDataStore()
        val db = Room.inMemoryDatabaseBuilder(context, MobDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val crypto = LocalCryptoManager.createInMemoryForTesting()
        val convRepo = ConversationRepository(db.conversationDao(), crypto)
        val prefsRepo = UserPreferencesRepository(dataStore, crypto)
        val driveApi = FakeAccountDriveApi()
        val scheduler = RecordingAccountScheduler()
        val backupCrypto = BackupCrypto()

        try {
            // Prepare User A with conversation, passphrase, Drive, and auto-backup enabled
            convRepo.setActiveOwner("uid-A")
            val convA = convRepo.createConversation("Alice Scheduled Chat")
            convRepo.addMessage(ChatMessage("ma1", convA, MessageSender.USER, "Alice secret", InteractionMode.CONVERSATION, null, 100L))
            prefsRepo.setActiveUser("uid-A")
            prefsRepo.setUserName("Alice")
            prefsRepo.setGoogleDriveConnection(true, "alice@gmail.com")
            prefsRepo.setAutoBackupEnabled(true)
            val bundle = backupCrypto.createRecoveryBundle("PassphraseA123")
            prefsRepo.saveWrappedRecoveryBundle(PureJsonCodec.serializeLocalRecoveryBundle(bundle))

            // Prepare User B with different conversation
            convRepo.setActiveOwner("uid-B")
            val convB = convRepo.createConversation("Bob Secret Chat")
            convRepo.addMessage(ChatMessage("mb1", convB, MessageSender.USER, "Bob secret", InteractionMode.CONVERSATION, null, 200L))
            prefsRepo.setActiveUser("uid-B")
            prefsRepo.setUserName("Bob")

            // 1. Signed-out state MUST skip without touching Drive
            val signedOutResult = executeScheduledBackupWork(
                expectedOwnerUid = "uid-A",
                activeUidProvider = { null },
                conversationRepo = convRepo,
                prefsStore = prefsRepo,
                authProvider = StaticDriveAuthProvider(),
                driveApi = driveApi,
                scheduler = scheduler
            )
            assertEquals(ListenableWorker.Result.success(), signedOutResult)
            assertEquals(0, driveApi.uploads.size)

            // 2. Missing/blank expected owner UID MUST skip
            val blankOwnerResult = executeScheduledBackupWork(
                expectedOwnerUid = "   ",
                activeUidProvider = { "uid-A" },
                conversationRepo = convRepo,
                prefsStore = prefsRepo,
                authProvider = StaticDriveAuthProvider(),
                driveApi = driveApi,
                scheduler = scheduler
            )
            assertEquals(ListenableWorker.Result.success(), blankOwnerResult)
            assertEquals(0, driveApi.uploads.size)

            // 3. Mismatched active account (scheduled for uid-A while uid-B is signed in) MUST skip
            val wrongAccountResult = executeScheduledBackupWork(
                expectedOwnerUid = "uid-A",
                activeUidProvider = { "uid-B" },
                conversationRepo = convRepo,
                prefsStore = prefsRepo,
                authProvider = StaticDriveAuthProvider(),
                driveApi = driveApi,
                scheduler = scheduler
            )
            assertEquals(ListenableWorker.Result.success(), wrongAccountResult)
            assertEquals(0, driveApi.uploads.size)

            // 4. Matching active account uid-A succeeds and backs up ONLY Alice's data
            val matchingResult = executeScheduledBackupWork(
                expectedOwnerUid = "uid-A",
                activeUidProvider = { "uid-A" },
                conversationRepo = convRepo,
                prefsStore = prefsRepo,
                authProvider = StaticDriveAuthProvider(),
                driveApi = driveApi,
                scheduler = scheduler
            )
            assertEquals(ListenableWorker.Result.success(), matchingResult)
            assertEquals(1, driveApi.uploads.size)

            val uploadedBytes = driveApi.uploads.values.single().second
            val decrypted = backupCrypto.decryptEnvelopeBytes(uploadedBytes, recoveryPassphrase = "PassphraseA123", localBundle = null)
            assertEquals("Alice", decrypted.preferences.userName)
            assertEquals(listOf("Alice Scheduled Chat"), decrypted.conversations.map { it.title })
            assertEquals(listOf("Alice secret"), decrypted.messages.map { it.content })

            // Verify BackupRepository refuses manual operations while signed out
            val unauthBackupRepo = BackupRepository(
                conversationRepository = convRepo,
                preferencesStore = prefsRepo,
                authProvider = StaticDriveAuthProvider(),
                driveApi = driveApi,
                scheduler = scheduler,
                initialOwnerUid = null
            )
            assertTrue(unauthBackupRepo.performManualBackup().isFailure)
            assertTrue(unauthBackupRepo.setAutoBackupEnabled(true).isFailure)
        } finally {
            db.close()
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
                withContext(Dispatchers.Default) { delay(15) }
            }
        }
    }

    private class MultiUserAuthProvider : AuthSessionProvider {
        private val _authState = MutableStateFlow(MobAuthState(isConfigured = true))
        override val authState: StateFlow<MobAuthState> = _authState.asStateFlow()

        fun setUser(uid: String, email: String) {
            _authState.value = MobAuthState(
                user = AuthenticatedUser(uid = uid, email = email, displayName = uid),
                isConfigured = true
            )
        }

        override suspend fun attemptSilentSignIn() = Unit
        override suspend fun signInWithGoogle(activityContext: Context?) = Unit
        override suspend fun refreshSessionIfNeeded() = Unit
        override suspend fun getIdToken(forceRefresh: Boolean): String? = if (_authState.value.isSignedIn) "id-token" else null
        override suspend fun signOut() {
            _authState.value = MobAuthState(isConfigured = true)
        }
        override fun clearError() = Unit
        override fun release() = Unit
    }

    private class StaticDriveAuthProvider : DriveAuthProvider {
        override suspend fun authorize(): DriveAuthOutcome = DriveAuthOutcome.Authorized("drive-token")
        override suspend fun tryAcquireTokenSilently(): DriveAuthOutcome = DriveAuthOutcome.Authorized("drive-token")
        override fun parseAuthorizationIntentResult(data: Intent?): DriveAuthOutcome = DriveAuthOutcome.Cancelled
        override suspend fun invalidateToken(token: String) = Unit
        override suspend fun revokeAccess() = Unit
    }

    private class FakeAccountDriveApi : DriveBackupApi {
        val uploads = linkedMapOf<String, Pair<DriveBackupEntry, ByteArray>>()
        var seq = 0

        override suspend fun fetchStorageQuota(accessToken: String): DriveApiResult<DriveStorageQuota> =
            DriveApiResult.Success(DriveStorageQuota(10_000_000L, 100L, 100L, 0L, "drive@example.com"))

        override suspend fun listBackups(accessToken: String): DriveApiResult<List<DriveBackupEntry>> =
            DriveApiResult.Success(uploads.values.map { it.first })

        override suspend fun uploadBackup(
            accessToken: String,
            fileName: String,
            encryptedEnvelopeBytes: ByteArray,
            appProperties: Map<String, String>
        ): DriveApiResult<DriveBackupEntry> {
            seq++
            val id = "file_$seq"
            val entry = DriveBackupEntry(
                fileId = id,
                fileName = fileName,
                sizeBytes = encryptedEnvelopeBytes.size.toLong(),
                modifiedTimeIso = "2026-11-23T00:00:00Z",
                createdAtMs = appProperties["mobCreatedAtMs"]?.toLongOrNull() ?: 0L,
                appVersionName = appProperties["mobAppVersion"].orEmpty(),
                conversationCount = appProperties["mobConversationCount"]?.toIntOrNull() ?: 0,
                messageCount = appProperties["mobMessageCount"]?.toIntOrNull() ?: 0,
                formatVersion = appProperties["mobFormatVersion"]?.toIntOrNull() ?: 1
            )
            uploads[id] = entry to encryptedEnvelopeBytes
            return DriveApiResult.Success(entry)
        }

        override suspend fun downloadBackupBytes(accessToken: String, fileId: String): DriveApiResult<ByteArray> =
            uploads[fileId]?.second?.let { DriveApiResult.Success(it) } ?: DriveApiResult.NotFound("Missing")

        override suspend fun deleteBackup(accessToken: String, fileId: String): DriveApiResult<Unit> {
            uploads.remove(fileId)
            return DriveApiResult.Success(Unit)
        }
    }

    private class RecordingAccountScheduler : BackupScheduler {
        val scheduledOwners = mutableListOf<String>()
        var cancelCalls = 0
        override fun scheduleDailyBackup(ownerUid: String) {
            scheduledOwners += ownerUid
        }
        override fun cancelScheduledBackup() {
            cancelCalls++
        }
    }

    private class FakeVoiceGateway : VoiceCatalogGateway {
        var catalogVoices: List<VoiceProfile> = emptyList()
        override fun isValidGatewayUrl(rawUrl: String): Boolean = rawUrl.startsWith("https://")
        override suspend fun fetchElevenLabsVoices(gatewayUrl: String): GatewayResult<List<VoiceProfile>> =
            GatewayResult.Success(catalogVoices)
        override suspend fun cloneElevenLabsVoice(
            gatewayUrl: String,
            voiceName: String,
            description: String,
            sampleFile: File,
            mimeType: String,
            speakerConsentConfirmed: Boolean
        ): GatewayResult<VoiceProfile> = GatewayResult.Unavailable("Unused")
        override suspend fun deleteCustomVoice(gatewayUrl: String, voiceId: String): GatewayResult<Unit> =
            GatewayResult.Success(Unit)
    }

    private class StubSpeechService : SpeechService {
        private val _state = MutableStateFlow(SpeechState(isAvailable = true))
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
        override fun repeat(providerMode: TtsProviderMode, gatewayUrl: String, languageTag: String, speechRate: Float, messageId: String?, voiceId: String, userId: String) = Unit
        override fun stop() = Unit
        override fun clearNotice() = Unit
        override fun release() = Unit
    }

    private class StubAssistantService : AssistantService {
        override suspend fun sendMessage(
            userMessage: String,
            history: List<ChatMessage>,
            preferredMode: InteractionMode,
            language: MobLanguage
        ): AssistantResponse = AssistantResponse("Reply to: $userMessage", InteractionMode.CONVERSATION, null)
    }
}
