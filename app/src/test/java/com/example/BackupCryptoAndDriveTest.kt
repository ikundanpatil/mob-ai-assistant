package com.example

import android.content.Intent
import com.example.backup.BackupCrypto
import com.example.backup.BackupPreferencesSnapshot
import com.example.backup.BackupRepository
import com.example.backup.BackupScheduler
import com.example.backup.CorruptedBackupException
import com.example.backup.DriveApiResult
import com.example.backup.DriveAuthOutcome
import com.example.backup.DriveAuthProvider
import com.example.backup.DriveBackupApi
import com.example.backup.DriveBackupEntry
import com.example.backup.DriveStorageQuota
import com.example.backup.GoogleDriveBackupClient
import com.example.backup.MobBackupPayloadV1
import com.example.backup.PureJsonCodec
import com.example.backup.RestoreConflictMode
import com.example.backup.UnsupportedBackupVersionException
import com.example.backup.WrongRecoveryPassphraseException
import com.example.data.local.ConversationDao
import com.example.data.local.ConversationEntity
import com.example.data.local.ConversationWithPreviewRow
import com.example.data.local.MessageEntity
import com.example.data.repository.ConversationRepository
import com.example.data.repository.PreferencesStore
import com.example.data.security.LocalCryptoManager
import com.example.model.ChatMessage
import com.example.model.ConversationSummary
import com.example.model.InteractionMode
import com.example.model.MessageSender
import com.example.model.MobLanguage
import com.example.model.SpeechRateOption
import com.example.model.SttProviderMode
import com.example.model.TextScaleOption
import com.example.model.TtsProviderMode
import com.example.model.UserPreferences
import com.example.model.VoiceProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

class BackupCryptoAndDriveTest {

    @Test
    fun `pbkdf2HmacSha256 matches JVM PBKDF2WithHmacSHA256 reference implementation`() {
        val crypto = BackupCrypto()
        val salt = "0123456789abcdef".toByteArray(Charsets.UTF_8)
        val actual = crypto.pbkdf2HmacSha256("correct-horse-battery", salt, 10_000, 32)

        val spec = PBEKeySpec("correct-horse-battery".toCharArray(), salt, 10_000, 256)
        val expected = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        assertArrayEquals(expected, actual)
    }

    @Test
    fun `backup encryption round-trips across devices and rejects wrong passphrase tampering and unknown versions`() {
        val crypto = BackupCrypto()
        val bundle = crypto.createRecoveryBundle("MySeniorSafePass123", iterations = 10_000)

        val payload = MobBackupPayloadV1(
            backupId = "bak-1",
            createdAtMs = 1_750_000_000_000L,
            appVersionName = "1.0",
            preferences = BackupPreferencesSnapshot.from(
                UserPreferences(
                    userName = "Asha",
                    voiceGatewayUrl = "https://secret-gateway.example.com",
                    googleDriveConnected = true,
                    googleDriveAccountEmail = "asha@example.com"
                )
            ),
            conversations = listOf(
                ConversationSummary("c1", "Medicine Schedule", "8 PM pill", 100L, 200L)
            ),
            messages = listOf(
                ChatMessage("m1", "c1", MessageSender.USER, "Remind me at 8 PM", InteractionMode.COMMAND, null, 150L)
            )
        )

        val envelope = crypto.encryptPayload(payload, bundle)
        val envelopeJson = PureJsonCodec.serializeEnvelope(envelope)

        // Envelope contains zero plaintext secrets or user prompt text
        assertFalse(envelopeJson.contains("Remind me at 8 PM"))
        assertFalse(envelopeJson.contains("MySeniorSafePass123"))
        assertFalse(envelopeJson.contains("secret-gateway"))

        // Cross-device decrypt using only recovery passphrase (no localBundle)
        val restored = crypto.decryptEnvelopeBytes(
            envelopeBytes = envelopeJson.toByteArray(Charsets.UTF_8),
            recoveryPassphrase = "MySeniorSafePass123",
            localBundle = null
        )
        assertEquals(payload.backupId, restored.backupId)
        assertEquals("Asha", restored.preferences.userName)
        assertEquals("Remind me at 8 PM", restored.messages.single().content)

        // Same-device decrypt via local wrapped KEK bundle
        val sameDevice = crypto.decryptEnvelopeBytes(
            envelopeBytes = envelopeJson.toByteArray(Charsets.UTF_8),
            recoveryPassphrase = null,
            localBundle = bundle
        )
        assertEquals(payload.backupId, sameDevice.backupId)

        // Wrong passphrase -> WrongRecoveryPassphraseException
        val wrongThrown = runCatching {
            crypto.decryptEnvelopeBytes(
                envelopeBytes = envelopeJson.toByteArray(Charsets.UTF_8),
                recoveryPassphrase = "WrongPassword999",
                localBundle = null
            )
        }.exceptionOrNull()
        assertTrue(wrongThrown is WrongRecoveryPassphraseException)

        // Tamper ciphertext -> CorruptedBackupException
        val mutatedCipher = envelope.ciphertextBase64.dropLast(2) + "AA"
        val tamperedCipherJson = PureJsonCodec.serializeEnvelope(envelope.copy(ciphertextBase64 = mutatedCipher))
        val tamperThrown = runCatching {
            crypto.decryptEnvelopeBytes(
                envelopeBytes = tamperedCipherJson.toByteArray(Charsets.UTF_8),
                recoveryPassphrase = "MySeniorSafePass123"
            )
        }.exceptionOrNull()
        assertTrue(tamperThrown is CorruptedBackupException)

        // Tamper AAD header (createdAtMs) -> AAD mismatch fails key unwrap
        val tamperedHeaderJson = PureJsonCodec.serializeEnvelope(envelope.copy(createdAtMs = 999L))
        val headerThrown = runCatching {
            crypto.decryptEnvelopeBytes(
                envelopeBytes = tamperedHeaderJson.toByteArray(Charsets.UTF_8),
                recoveryPassphrase = "MySeniorSafePass123"
            )
        }.exceptionOrNull()
        assertTrue(headerThrown != null)

        // Future unsupported format version -> UnsupportedBackupVersionException
        val futureJson = envelopeJson.replace("\"formatVersion\":1", "\"formatVersion\":9")
        val versionThrown = runCatching {
            crypto.decryptEnvelopeBytes(
                envelopeBytes = futureJson.toByteArray(Charsets.UTF_8),
                recoveryPassphrase = "MySeniorSafePass123"
            )
        }.exceptionOrNull()
        assertTrue(versionThrown is UnsupportedBackupVersionException)
    }

    @Test
    fun `GoogleDriveBackupClient parses bounded and unlimited quota, uploads to appDataFolder, and maps HTTP failures`() = runBlocking {
        // Bounded quota response
        val boundedClient = buildDriveClient { req ->
            when {
                req.url.encodedPath.endsWith("/about") -> jsonResponse(
                    req,
                    200,
                    """{"storageQuota":{"limit":"16106127360","usage":"1048576","usageInDrive":"524288","usageInTrash":"0"},"user":{"emailAddress":"asha@example.com","displayName":"Asha"}}"""
                )
                req.method == "POST" && req.url.encodedPath.endsWith("/files") -> jsonResponse(
                    req,
                    200,
                    """{"id":"file_1","name":"mob_backup_1.mobenc","size":"2048","modifiedTime":"2026-11-22T00:00:00Z","appProperties":{"mobCreatedAtMs":"1750000000000","mobAppVersion":"1.0","mobConversationCount":"2","mobMessageCount":"6","mobFormatVersion":"1"}}"""
                )
                req.method == "GET" && req.url.encodedPath.endsWith("/files") -> {
                    assertTrue(req.url.queryParameter("spaces") == "appDataFolder")
                    jsonResponse(
                        req,
                        200,
                        """{"files":[{"id":"file_1","name":"mob_backup_1.mobenc","size":"2048","modifiedTime":"2026-11-22T00:00:00Z","appProperties":{"mobCreatedAtMs":"1750000000000","mobAppVersion":"1.0","mobConversationCount":"2","mobMessageCount":"6","mobFormatVersion":"1"}}]}"""
                    )
                }
                req.method == "GET" && req.url.queryParameter("alt") == "media" -> Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("ENC_DATA".toByteArray().toResponseBody("application/octet-stream".toMediaType()))
                    .build()
                req.method == "DELETE" -> Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(204).message("No Content")
                    .body("".toResponseBody(null))
                    .build()
                else -> jsonResponse(req, 404, "{}")
            }
        }

        val quotaRes = boundedClient.fetchStorageQuota("tok") as DriveApiResult.Success
        assertFalse(quotaRes.value.isUnlimited)
        assertEquals(16106127360L - 1048576L, quotaRes.value.remainingBytes)
        assertEquals("asha@example.com", quotaRes.value.accountEmail)

        val uploaded = boundedClient.uploadBackup(
            "tok",
            "mob_backup_1.mobenc",
            "ENC_DATA".toByteArray(),
            mapOf("mobFormatVersion" to "1")
        ) as DriveApiResult.Success
        assertEquals("file_1", uploaded.value.fileId)
        assertEquals(2, uploaded.value.conversationCount)

        val listRes = boundedClient.listBackups("tok") as DriveApiResult.Success
        assertEquals(1, listRes.value.size)

        val downloaded = boundedClient.downloadBackupBytes("tok", "file_1") as DriveApiResult.Success
        assertEquals("ENC_DATA", String(downloaded.value))

        assertTrue(boundedClient.deleteBackup("tok", "file_1") is DriveApiResult.Success)

        // Unlimited Workspace account (no limit field)
        val unlimitedClient = buildDriveClient { req ->
            jsonResponse(
                req,
                200,
                """{"storageQuota":{"usage":"5000"},"user":{"emailAddress":"corp@example.com"}}"""
            )
        }
        val unlimitedQuota = (unlimitedClient.fetchStorageQuota("tok") as DriveApiResult.Success).value
        assertTrue(unlimitedQuota.isUnlimited)
        assertNull(unlimitedQuota.remainingBytes)

        // HTTP error mapping: 401, 403 quota, 403 revoked, 404, IOException
        val client401 = buildDriveClient { req -> jsonResponse(req, 401, "{}") }
        assertTrue(client401.listBackups("tok") is DriveApiResult.Unauthorized)

        val client403Quota = buildDriveClient { req ->
            jsonResponse(req, 403, """{"error":{"errors":[{"reason":"storageQuotaExceeded"}]}}""")
        }
        assertTrue(client403Quota.uploadBackup("tok", "b", byteArrayOf(1), emptyMap()) is DriveApiResult.QuotaExceeded)

        val client403Revoked = buildDriveClient { req ->
            jsonResponse(req, 403, """{"error":{"errors":[{"reason":"insufficientPermissions"}]}}""")
        }
        assertTrue(client403Revoked.listBackups("tok") is DriveApiResult.PermissionRevoked)

        val client404 = buildDriveClient { req -> jsonResponse(req, 404, "{}") }
        assertTrue(client404.downloadBackupBytes("tok", "missing") is DriveApiResult.NotFound)

        val clientIo = buildDriveClient { _ -> throw IOException("Connection reset") }
        assertTrue(clientIo.fetchStorageQuota("tok") is DriveApiResult.NetworkError)
    }

    @Test
    fun `BackupRepository blocks backup without credential or quota, handles 401 refresh, restores merge or replace with rollback, and disconnects cleanly`() = runBlocking {
        val dao = BackupTestDao()
        val cryptoMgr = LocalCryptoManager.createInMemoryForTesting()
        val repo = ConversationRepository(dao, cryptoMgr, initialOwnerUid = "uid-test")
        val prefs = FakePreferencesStore()
        val auth = FakeDriveAuthProvider()
        val driveApi = FakeDriveBackupApi()
        val scheduler = RecordingScheduler()

        val backupRepo = BackupRepository(
            conversationRepository = repo,
            preferencesStore = prefs,
            authProvider = auth,
            driveApi = driveApi,
            scheduler = scheduler,
            currentTimeMillisProvider = { 1_750_000_000_000L },
            initialOwnerUid = "uid-test"
        )

        // 1. Blocked when Drive disconnected or passphrase missing
        assertTrue(backupRepo.performManualBackup().isFailure)

        // Connect Drive + seed one local conversation
        backupRepo.connectGoogleDrive()
        assertTrue(backupRepo.performManualBackup().isFailure) // No recovery passphrase yet

        backupRepo.setRecoveryPassphrase("SafePassphrase99")
        val c1 = repo.createConversation("Morning Walk")
        repo.addMessage(ChatMessage("m1", c1, MessageSender.USER, "Track walk", InteractionMode.CONVERSATION, null, 10L))

        // 2. Quota insufficient preflight check aborts before upload
        driveApi.quota = DriveStorageQuota(limitBytes = 500L, usageBytes = 490L, usageInDriveBytes = 490L, usageInTrashBytes = 0L, accountEmail = "u@example.com")
        assertTrue(backupRepo.performManualBackup().isFailure)
        assertEquals(0, driveApi.uploadCount)

        // 3. Sufficient quota + simulated initial 401 refreshes token silently and succeeds
        driveApi.quota = DriveStorageQuota(limitBytes = 10_000_000L, usageBytes = 1_000L, usageInDriveBytes = 1_000L, usageInTrashBytes = 0L, accountEmail = "u@example.com")
        driveApi.failNextQuotaWithUnauthorized = true
        val uploadResult = backupRepo.performManualBackup()
        assertTrue(uploadResult.isSuccess)
        assertEquals(1, auth.invalidateCalls)
        assertEquals(1, driveApi.storedBackups.size)

        // 4. Local changes + restore preview + MERGE_KEEP_LOCAL preserves local conflict and restores missing
        val backupEntry = uploadResult.getOrThrow()
        repo.deleteConversation(c1)
        val cLocal = repo.createConversation("New Local Chat")
        repo.addMessage(ChatMessage("mLocal", cLocal, MessageSender.USER, "Keep this local chat", InteractionMode.CONVERSATION, null, 20L))

        val preview = backupRepo.prepareRestore(backupEntry).getOrThrow()
        assertEquals(0, preview.conflictingConversationCount)
        assertTrue(backupRepo.confirmRestore(RestoreConflictMode.MERGE_KEEP_LOCAL).isSuccess)
        val mergedTitles = dao.getAllConversationsOnce("uid-test").map { cryptoMgr.decryptStrict(it.title) }.toSet()
        assertEquals(setOf("Morning Walk", "New Local Chat"), mergedTitles)

        // 5. Conflict count detection + MERGE_KEEP_LOCAL leaves edited local version intact
        dao.upsertConversation(
            ConversationEntity(
                id = c1,
                title = cryptoMgr.encrypt("Edited Local Morning Walk"),
                createdAt = 10L,
                updatedAt = 99L,
                ownerUid = "uid-test"
            )
        )
        val previewWithConflict = backupRepo.prepareRestore(backupEntry).getOrThrow()
        assertEquals(1, previewWithConflict.conflictingConversationCount)
        assertTrue(backupRepo.confirmRestore(RestoreConflictMode.MERGE_KEEP_LOCAL).isSuccess)
        val afterMergeTitle = cryptoMgr.decryptStrict(dao.getAllConversationsOnce("uid-test").first { it.id == c1 }.title)
        assertEquals("Edited Local Morning Walk", afterMergeTitle)

        // 6. Simulated DB write failure during restore triggers rollback leaving local rows intact
        val preFailureConvs = dao.getAllConversationsOnce("uid-test").size
        backupRepo.prepareRestore(backupEntry).getOrThrow()
        dao.failNextReplace = true
        assertTrue(backupRepo.confirmRestore(RestoreConflictMode.REPLACE_ALL).isFailure)
        assertEquals(preFailureConvs, dao.getAllConversationsOnce("uid-test").size)

        // 7. Successful REPLACE_ALL replaces local state with backup snapshot
        backupRepo.prepareRestore(backupEntry).getOrThrow()
        assertTrue(backupRepo.confirmRestore(RestoreConflictMode.REPLACE_ALL).isSuccess)
        assertEquals(listOf("Morning Walk"), dao.getAllConversationsOnce("uid-test").map { cryptoMgr.decryptStrict(it.title) })

        // 8. Auto-backup schedule + disconnect deleting cloud backups preserves local DB
        assertTrue(backupRepo.setAutoBackupEnabled(true).isSuccess)
        assertEquals(1, scheduler.scheduleCalls)

        assertTrue(backupRepo.disconnectGoogleDrive(deleteCloudBackups = true).isSuccess)
        assertTrue(driveApi.storedBackups.isEmpty())
        assertEquals(1, auth.revokeCalls)
        assertEquals(1, scheduler.cancelCalls)
        assertEquals("Local DB must stay intact after cloud disconnect", 1, dao.getAllConversationsOnce("uid-test").size)
    }

    private fun buildDriveClient(handler: (okhttp3.Request) -> Response): GoogleDriveBackupClient {
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()
        return GoogleDriveBackupClient(httpClient = okHttp)
    }

    private fun jsonResponse(req: okhttp3.Request, code: Int, json: String): Response =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("HTTP $code")
            .header("Content-Type", "application/json")
            .body(json.toResponseBody("application/json".toMediaType()))
            .build()

    private class FakeDriveAuthProvider : DriveAuthProvider {
        var invalidateCalls = 0
        var revokeCalls = 0
        private var tokenSeq = 1

        override suspend fun authorize(): DriveAuthOutcome =
            DriveAuthOutcome.Authorized("token_$tokenSeq")

        override suspend fun tryAcquireTokenSilently(): DriveAuthOutcome =
            DriveAuthOutcome.Authorized("token_$tokenSeq")

        override fun parseAuthorizationIntentResult(data: Intent?): DriveAuthOutcome =
            DriveAuthOutcome.Cancelled

        override suspend fun invalidateToken(token: String) {
            invalidateCalls++
            tokenSeq++
        }

        override suspend fun revokeAccess() {
            revokeCalls++
        }
    }

    private class FakeDriveBackupApi : DriveBackupApi {
        var quota = DriveStorageQuota(10_000_000L, 1_000L, 1_000L, 0L, "u@example.com")
        var failNextQuotaWithUnauthorized = false
        var uploadCount = 0
        val storedBackups = linkedMapOf<String, Pair<DriveBackupEntry, ByteArray>>()

        override suspend fun fetchStorageQuota(accessToken: String): DriveApiResult<DriveStorageQuota> {
            if (failNextQuotaWithUnauthorized) {
                failNextQuotaWithUnauthorized = false
                return DriveApiResult.Unauthorized("Stale token")
            }
            return DriveApiResult.Success(quota)
        }

        override suspend fun listBackups(accessToken: String): DriveApiResult<List<DriveBackupEntry>> =
            DriveApiResult.Success(storedBackups.values.map { it.first })

        override suspend fun uploadBackup(
            accessToken: String,
            fileName: String,
            encryptedEnvelopeBytes: ByteArray,
            appProperties: Map<String, String>
        ): DriveApiResult<DriveBackupEntry> {
            uploadCount++
            val id = "drive_file_$uploadCount"
            val entry = DriveBackupEntry(
                fileId = id,
                fileName = fileName,
                sizeBytes = encryptedEnvelopeBytes.size.toLong(),
                modifiedTimeIso = "2026-11-22T00:00:00Z",
                createdAtMs = appProperties["mobCreatedAtMs"]?.toLongOrNull() ?: 0L,
                appVersionName = appProperties["mobAppVersion"].orEmpty(),
                conversationCount = appProperties["mobConversationCount"]?.toIntOrNull() ?: 0,
                messageCount = appProperties["mobMessageCount"]?.toIntOrNull() ?: 0,
                formatVersion = appProperties["mobFormatVersion"]?.toIntOrNull() ?: 1
            )
            storedBackups[id] = entry to encryptedEnvelopeBytes
            return DriveApiResult.Success(entry)
        }

        override suspend fun downloadBackupBytes(accessToken: String, fileId: String): DriveApiResult<ByteArray> {
            val pair = storedBackups[fileId] ?: return DriveApiResult.NotFound("Missing")
            return DriveApiResult.Success(pair.second)
        }

        override suspend fun deleteBackup(accessToken: String, fileId: String): DriveApiResult<Unit> {
            storedBackups.remove(fileId)
            return DriveApiResult.Success(Unit)
        }
    }

    private class RecordingScheduler : BackupScheduler {
        var scheduleCalls = 0
        var cancelCalls = 0
        override fun scheduleDailyBackup(ownerUid: String) { scheduleCalls++ }
        override fun cancelScheduledBackup() { cancelCalls++ }
    }

    private class BackupTestDao : ConversationDao {
        private val conversations = MutableStateFlow<List<ConversationEntity>>(emptyList())
        private val messages = MutableStateFlow<List<MessageEntity>>(emptyList())
        var failNextReplace = false

        override suspend fun getBackupEstimateRow(ownerUid: String): com.example.data.local.BackupEstimateRow {
            if (ownerUid.isBlank()) return com.example.data.local.BackupEstimateRow()
            val ownedConvs = conversations.value.filter { it.ownerUid == ownerUid }
            val ownedMsgs = messages.value.filter { it.ownerUid == ownerUid }
            return com.example.data.local.BackupEstimateRow(
                conversationCount = ownedConvs.size,
                messageCount = ownedMsgs.size,
                totalTitleChars = ownedConvs.sumOf { it.title.length.toLong() },
                totalMessageChars = ownedMsgs.sumOf {
                    it.content.length.toLong() + (it.actionLabel?.length?.toLong() ?: 0L) + (it.actionPayload?.length?.toLong() ?: 0L)
                }
            )
        }

        override fun observeConversationCount(ownerUid: String): Flow<Int> =
            conversations.map { list ->
                if (ownerUid.isBlank()) 0 else list.count { it.ownerUid == ownerUid }
            }

        override fun observeConversationsWithPreview(ownerUid: String): Flow<List<ConversationWithPreviewRow>> =
            conversations.map { list ->
                list.filter { ownerUid.isNotBlank() && it.ownerUid == ownerUid }
                    .map { c ->
                        ConversationWithPreviewRow(c.id, c.title, c.createdAt, c.updatedAt, null, c.ownerUid)
                    }
            }

        override fun searchConversationsWithPreview(ownerUid: String, query: String): Flow<List<ConversationWithPreviewRow>> =
            observeConversationsWithPreview(ownerUid)

        override fun observeMessages(ownerUid: String, conversationId: String): Flow<List<MessageEntity>> =
            messages.map { list ->
                list.filter { ownerUid.isNotBlank() && it.ownerUid == ownerUid && it.conversationId == conversationId }
            }

        override fun observeAllMessages(ownerUid: String): Flow<List<MessageEntity>> =
            messages.map { list -> list.filter { ownerUid.isNotBlank() && it.ownerUid == ownerUid } }

        override suspend fun getAllConversationsOnce(ownerUid: String): List<ConversationEntity> =
            if (ownerUid.isBlank()) emptyList() else conversations.value.filter { it.ownerUid == ownerUid }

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
            if (failNextReplace) {
                failNextReplace = false
                throw IllegalStateException("Simulated disk write failure")
            }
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
    }

    private class FakePreferencesStore : PreferencesStore {
        private val flow = MutableStateFlow(UserPreferences())
        override val preferencesFlow: Flow<UserPreferences> = flow
        override val customVoicesFlow: Flow<List<VoiceProfile>> = flowOf(emptyList())
        private var wrappedBundle: String? = null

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
        override suspend fun updateBackupStatus(timestampMs: Long, sizeBytes: Long, statusMessage: String) =
            flow.update { it.copy(lastBackupTimestampMs = timestampMs, lastBackupSizeBytes = sizeBytes, lastBackupStatus = statusMessage) }
        override suspend fun setHasRecoveryCredential(configured: Boolean) = flow.update { it.copy(hasRecoveryCredential = configured) }
        override suspend fun saveWrappedRecoveryBundle(wrappedBundleJson: String) {
            wrappedBundle = wrappedBundleJson
            flow.update { it.copy(hasRecoveryCredential = true) }
        }
        override suspend fun readWrappedRecoveryBundle(): String? = wrappedBundle
        override suspend fun clearWrappedRecoveryBundle() {
            wrappedBundle = null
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
}
