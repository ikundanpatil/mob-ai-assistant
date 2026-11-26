package com.example

import com.example.data.local.ConversationDao
import com.example.data.local.ConversationEntity
import com.example.data.local.ConversationWithPreviewRow
import com.example.data.local.MessageEntity
import com.example.data.repository.ConversationRepository
import com.example.data.security.AesKeyProvider
import com.example.data.security.DecryptResult
import com.example.data.security.LocalCryptoManager
import com.example.data.security.LocalEncryptionStatus
import java.security.UnrecoverableKeyException
import javax.crypto.SecretKey
import com.example.model.ChatMessage
import com.example.model.DeviceAction
import com.example.model.DeviceActionType
import com.example.model.InteractionMode
import com.example.model.MessageSender
import com.example.model.MobLanguage
import com.example.model.SttProviderMode
import com.example.model.TtsProviderMode
import com.example.model.UserPreferences
import com.example.services.LocalOfflineAssistant
import com.example.services.NetworkPrivacyBoundary
import com.example.services.OutboundDecision
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPrivacyAndCryptoTest {

    @Test
    fun `AES-256-GCM encryption uses random IVs and detects tampering or invalidated keys without reset`() {
        val crypto = LocalCryptoManager.createInMemoryForTesting()
        val enc1 = crypto.encrypt("Take morning blood pressure pill at 8 AM")
        val enc2 = crypto.encrypt("Take morning blood pressure pill at 8 AM")

        assertTrue(enc1.startsWith("enc:v1:"))
        assertNotEquals("Same plaintext must produce distinct IVs & ciphertexts", enc1, enc2)
        assertEquals(
            DecryptResult.Plaintext("Take morning blood pressure pill at 8 AM"),
            crypto.decrypt(enc1)
        )

        // Legacy plaintext rows remain readable without error
        assertEquals(
            DecryptResult.PlaintextLegacy("Plain legacy title"),
            crypto.decrypt("Plain legacy title")
        )

        // Bit-flip tampering fails GCM authentication
        val mutatedChar = if (enc1.last() == 'A') 'B' else 'A'
        val tampered = enc1.dropLast(1) + mutatedChar
        assertEquals(DecryptResult.TagMismatchOrCorrupted, crypto.decrypt(tampered))

        // Different AES key fails GCM tag check -> TagMismatchOrCorrupted
        val wrongKeyCrypto = LocalCryptoManager.createInMemoryForTesting()
        assertEquals(DecryptResult.TagMismatchOrCorrupted, wrongKeyCrypto.decrypt(enc1))

        // Invalidated Keystore key -> KeyInvalidated and updates status without resetting ciphertext
        val invalidatedCrypto = LocalCryptoManager(object : AesKeyProvider {
            override fun getOrCreateEncryptionKey(): SecretKey =
                throw UnrecoverableKeyException("Key invalidated")
            override fun getExistingDecryptionKey(): SecretKey? =
                throw UnrecoverableKeyException("Key invalidated")
            override fun needsExplicitIvOnEncrypt(): Boolean = true
        })
        assertEquals(DecryptResult.KeyInvalidated, invalidatedCrypto.decrypt(enc1))
        assertEquals(LocalEncryptionStatus.KEY_INVALIDATED, invalidatedCrypto.status.value)
    }

    @Test
    fun `ConversationRepository encrypts Room records searches decrypted content and migrates legacy rows`() = runBlocking {
        val dao = InMemoryConversationDao()
        val crypto = LocalCryptoManager.createInMemoryForTesting()
        val repo = ConversationRepository(dao, crypto, initialOwnerUid = "uid-test")

        // Legacy unowned unencrypted row (v1->v2 migration leaves ownerUid='') AND a plaintext owned row
        val legacyTime = 1_750_000_000_000L
        dao.upsertConversation(ConversationEntity("legacy_unowned", "Legacy Unowned", legacyTime, legacyTime, ownerUid = ""))
        dao.upsertConversation(ConversationEntity("legacy_1", "Legacy Hospital Visit", legacyTime, legacyTime, ownerUid = "uid-test"))
        dao.insertMessage(
            MessageEntity(
                id = "legacy_m1",
                conversationId = "legacy_1",
                sender = MessageSender.USER.name,
                content = "Remind me to bring insurance card",
                interactionMode = InteractionMode.CONVERSATION.name,
                actionType = DeviceActionType.CREATE_REMINDER.name,
                actionLabel = "Save Reminder",
                actionPayload = "Insurance card",
                timestamp = legacyTime,
                ownerUid = "uid-test"
            )
        )

        // Legacy unowned row must NEVER leak to signed-in account, while owned row is readable
        val beforeMig = repo.observeConversations("insurance").first()
        assertEquals(1, beforeMig.size)
        assertEquals("Legacy Hospital Visit", beforeMig.first().title)
        assertTrue(repo.observeConversations("Unowned").first().isEmpty())

        // Run non-destructive encryption migration across both owned & legacy unowned rows
        val migratedCount = repo.migrateLegacyPlaintextRecords()
        assertEquals(3, migratedCount)
        assertEquals("Zero rows re-encrypted on second run", 0, repo.migrateLegacyPlaintextRecords())
        assertEquals(
            "Unowned legacy row must keep blank ownerUid",
            "",
            dao.getAllConversationsForEncryptionMigrationOnce().first { it.id == "legacy_unowned" }.ownerUid
        )

        // Write a new encrypted conversation
        val convId = repo.createConversation("Call Dr. Mehta")
        repo.addMessage(
            ChatMessage(
                id = "m_new",
                conversationId = convId,
                sender = MessageSender.MOB,
                content = "Dialing Dr. Mehta for clinic timing",
                mode = InteractionMode.COMMAND,
                action = DeviceAction(DeviceActionType.DIAL_PHONE, "Open Dialer", "+919876543210"),
                timestamp = legacyTime + 5_000L
            )
        )

        // Raw DAO strings MUST NOT contain plaintext secrets
        val rawConvs = dao.getAllConversationsForEncryptionMigrationOnce()
        val rawMsgs = dao.getAllMessagesForEncryptionMigrationOnce()
        assertTrue(rawConvs.all { it.title.startsWith("enc:v1:") })
        assertTrue(rawMsgs.all { it.content.startsWith("enc:v1:") })
        assertFalse(rawMsgs.any { it.content.contains("clinic timing") || it.actionPayload?.contains("9876543210") == true })

        // Decrypted search matches message body and title even though Room holds ciphertext
        val searchByBody = repo.observeConversations("clinic timing").first()
        assertEquals(listOf(convId), searchByBody.map { it.id })

        val searchLegacyTitle = repo.observeConversations("Hospital").first()
        assertEquals(listOf("legacy_1"), searchLegacyTitle.map { it.id })

        val decryptedNew = repo.getMessagesOnce(convId)
        assertEquals("+919876543210", decryptedNew.single().action?.payload)
    }

    @Test
    fun `NetworkPrivacyBoundary gates outbound AI voice and Drive consistently`() {
        val privateDefaults = UserPreferences(
            voiceGatewayUrl = "https://gateway.example.com",
            sttProvider = SttProviderMode.AUTO,
            ttsProvider = TtsProviderMode.ELEVENLABS,
            cloudAiConsent = false,
            cloudVoiceConsent = false,
            googleDriveConnected = false,
            hasRecoveryCredential = false
        )

        assertTrue(NetworkPrivacyBoundary.evaluateCloudAi(privateDefaults) is OutboundDecision.BlockUseLocal)
        assertTrue(NetworkPrivacyBoundary.evaluateCloudStt(privateDefaults) { true } is OutboundDecision.BlockUseLocal)
        assertTrue(NetworkPrivacyBoundary.evaluateCloudTts(privateDefaults) { true } is OutboundDecision.BlockUseLocal)
        assertTrue(NetworkPrivacyBoundary.evaluateDriveBackup(privateDefaults) is OutboundDecision.BlockUseLocal)
        assertEquals(SttProviderMode.ANDROID_NATIVE, NetworkPrivacyBoundary.effectiveSttProvider(privateDefaults))
        assertEquals(TtsProviderMode.ANDROID_NATIVE, NetworkPrivacyBoundary.effectiveTtsProvider(privateDefaults))

        val consented = privateDefaults.copy(
            cloudAiConsent = true,
            cloudVoiceConsent = true,
            googleDriveConnected = true,
            hasRecoveryCredential = true
        )
        assertTrue(NetworkPrivacyBoundary.evaluateCloudAi(consented) is OutboundDecision.Allow)
        assertTrue(NetworkPrivacyBoundary.evaluateCloudStt(consented) { true } is OutboundDecision.Allow)
        assertTrue(NetworkPrivacyBoundary.evaluateCloudTts(consented) { true } is OutboundDecision.Allow)
        assertTrue(NetworkPrivacyBoundary.evaluateDriveBackup(consented) is OutboundDecision.Allow)
        assertEquals(SttProviderMode.AUTO, NetworkPrivacyBoundary.effectiveSttProvider(consented))
        assertEquals(TtsProviderMode.ELEVENLABS, NetworkPrivacyBoundary.effectiveTtsProvider(consented))
    }

    @Test
    fun `LocalOfflineAssistant handles commands locally without cloud and clarifies ambiguous numbers`() {
        val alarm = LocalOfflineAssistant.handleLocally("Wake me up at 7:30 am", MobLanguage.ENGLISH)
        assertEquals(InteractionMode.COMMAND, alarm.mode)
        assertEquals(DeviceActionType.SET_ALARM, alarm.action?.type)
        assertEquals("07:30|MOB Reminder", alarm.action?.payload)

        val dialAmbiguous = LocalOfflineAssistant.handleLocally("Call Rahul 101")
        assertEquals(InteractionMode.CONVERSATION, dialAmbiguous.mode)
        assertEquals(null, dialAmbiguous.action)

        val dialValid = LocalOfflineAssistant.handleLocally("Call +91 98765 43210")
        assertEquals(InteractionMode.COMMAND, dialValid.mode)
        assertEquals(DeviceActionType.DIAL_PHONE, dialValid.action?.type)
        assertEquals("+919876543210", dialValid.action?.payload)

        val maps = LocalOfflineAssistant.handleLocally("Directions to Apollo Hospital")
        assertEquals(DeviceActionType.OPEN_MAPS, maps.action?.type)
        assertNotNull(maps.action?.payload)
    }

    private class InMemoryConversationDao : ConversationDao {
        private val conversations = MutableStateFlow<List<ConversationEntity>>(emptyList())
        private val messages = MutableStateFlow<List<MessageEntity>>(emptyList())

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
                val msgs = messages.value
                list.filter { ownerUid.isNotBlank() && it.ownerUid == ownerUid }
                    .sortedByDescending { it.updatedAt }
                    .map { c ->
                        ConversationWithPreviewRow(
                            id = c.id,
                            title = c.title,
                            createdAt = c.createdAt,
                            updatedAt = c.updatedAt,
                            lastMessagePreview = msgs.filter { it.conversationId == c.id && it.ownerUid == ownerUid }
                                .maxByOrNull { it.timestamp }?.content,
                            ownerUid = c.ownerUid
                        )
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
}
