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
        val repo = ConversationRepository(dao, crypto)

        // Legacy unencrypted row seeded directly into Room
        val legacyTime = 1_750_000_000_000L
        dao.upsertConversation(ConversationEntity("legacy_1", "Legacy Hospital Visit", legacyTime, legacyTime))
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
                timestamp = legacyTime
            )
        )

        // Legacy row readable pre-migration
        val beforeMig = repo.observeConversations("insurance").first()
        assertEquals(1, beforeMig.size)
        assertEquals("Legacy Hospital Visit", beforeMig.first().title)

        // Run non-destructive migration
        val migratedCount = repo.migrateLegacyPlaintextRecords()
        assertEquals(2, migratedCount)
        assertEquals("Zero rows re-encrypted on second run", 0, repo.migrateLegacyPlaintextRecords())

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
        val rawConvs = dao.getAllConversationsOnce()
        val rawMsgs = dao.getAllMessagesOnce()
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

        override fun observeConversationsWithPreview(): Flow<List<ConversationWithPreviewRow>> =
            conversations.map { list ->
                val msgs = messages.value
                list.sortedByDescending { it.updatedAt }.map { c ->
                    ConversationWithPreviewRow(
                        id = c.id,
                        title = c.title,
                        createdAt = c.createdAt,
                        updatedAt = c.updatedAt,
                        lastMessagePreview = msgs.filter { it.conversationId == c.id }.maxByOrNull { it.timestamp }?.content
                    )
                }
            }

        override fun searchConversationsWithPreview(query: String): Flow<List<ConversationWithPreviewRow>> =
            observeConversationsWithPreview()

        override fun observeMessages(conversationId: String): Flow<List<MessageEntity>> =
            messages.map { list -> list.filter { it.conversationId == conversationId } }

        override fun observeAllMessages(): Flow<List<MessageEntity>> = messages

        override suspend fun getAllConversationsOnce(): List<ConversationEntity> = conversations.value

        override suspend fun getAllMessagesOnce(): List<MessageEntity> = messages.value

        override suspend fun getMessagesOnce(conversationId: String): List<MessageEntity> =
            messages.value.filter { it.conversationId == conversationId }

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

        override suspend fun updateConversationMeta(id: String, title: String, updatedAt: Long) {
            conversations.value = conversations.value.map {
                if (it.id == id) it.copy(title = title, updatedAt = updatedAt) else it
            }
        }

        override suspend fun touchConversation(id: String, updatedAt: Long) {
            conversations.value = conversations.value.map {
                if (it.id == id) it.copy(updatedAt = updatedAt) else it
            }
        }

        override suspend fun deleteMessagesForConversation(id: String) {
            messages.value = messages.value.filterNot { it.conversationId == id }
        }

        override suspend fun deleteConversationRowById(id: String) {
            conversations.value = conversations.value.filterNot { it.id == id }
        }

        override suspend fun deleteConversationById(id: String) {
            deleteMessagesForConversation(id)
            deleteConversationRowById(id)
        }

        override suspend fun deleteAllMessages() {
            messages.value = emptyList()
        }

        override suspend fun deleteAllConversations() {
            conversations.value = emptyList()
        }

        override suspend fun clearAllHistory() {
            deleteAllMessages()
            deleteAllConversations()
        }

        override suspend fun replaceAllConversationsAndMessages(
            conversations: List<ConversationEntity>,
            messages: List<MessageEntity>
        ) {
            deleteAllMessages()
            deleteAllConversations()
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
