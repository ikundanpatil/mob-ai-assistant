package com.example.data.repository

import com.example.data.local.ConversationDao
import com.example.data.local.ConversationEntity
import com.example.data.local.ConversationWithPreviewRow
import com.example.data.local.MessageEntity
import com.example.data.security.LocalCryptoManager
import com.example.data.security.LocalEncryptionStatus
import com.example.model.ChatMessage
import com.example.model.ConversationSummary
import com.example.model.DeviceAction
import com.example.model.DeviceActionType
import com.example.model.InteractionMode
import com.example.model.MessageSender
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.util.UUID

data class DecryptedHistorySnapshot(
    val conversations: List<ConversationSummary>,
    val messages: List<ChatMessage>
)

class ConversationRepository(
    private val dao: ConversationDao,
    private val cryptoManager: LocalCryptoManager = LocalCryptoManager()
) {
    val encryptionStatus: StateFlow<LocalEncryptionStatus> = cryptoManager.status

    fun observeConversations(searchQuery: String = ""): Flow<List<ConversationSummary>> {
        val trimmed = searchQuery.trim()
        return if (trimmed.isEmpty()) {
            dao.observeConversationsWithPreview().map { rows ->
                rows.map { it.toDecryptedSummary() }
            }
        } else {
            combine(
                dao.observeConversationsWithPreview(),
                dao.observeAllMessages()
            ) { rows, allMessages ->
                val messagesByConversation = allMessages.groupBy { it.conversationId }
                rows.mapNotNull { row ->
                    val summary = row.toDecryptedSummary()
                    val titleMatches = summary.title.contains(trimmed, ignoreCase = true)
                    val previewMatches = summary.lastMessagePreview.contains(trimmed, ignoreCase = true)
                    val anyMessageMatches = if (titleMatches || previewMatches) {
                        true
                    } else {
                        messagesByConversation[row.id].orEmpty().any { msg ->
                            decryptSafeForDisplay(msg.content).contains(trimmed, ignoreCase = true)
                        }
                    }
                    if (titleMatches || previewMatches || anyMessageMatches) summary else null
                }
            }
        }
    }

    fun observeMessages(conversationId: String): Flow<List<ChatMessage>> =
        dao.observeMessages(conversationId).map { list ->
            list.map { it.toDomain() }
        }

    suspend fun getMessagesOnce(conversationId: String): List<ChatMessage> =
        dao.getMessagesOnce(conversationId).map { it.toDomain() }

    suspend fun createConversation(initialTitle: String): String {
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val cleanTitle = initialTitle.trim().take(48).ifBlank { "Conversation" }
        dao.upsertConversation(
            ConversationEntity(
                id = id,
                title = cryptoManager.encrypt(cleanTitle),
                createdAt = now,
                updatedAt = now
            )
        )
        return id
    }

    suspend fun addMessage(message: ChatMessage, updateTitleIfBlank: String? = null) {
        dao.insertMessage(message.toEncryptedEntity())
        val now = message.timestamp
        if (updateTitleIfBlank != null) {
            val cleanTitle = updateTitleIfBlank.trim().take(48).ifBlank { "Conversation" }
            dao.updateConversationMeta(
                id = message.conversationId,
                title = cryptoManager.encrypt(cleanTitle),
                updatedAt = now
            )
        } else {
            dao.touchConversation(message.conversationId, now)
        }
    }

    suspend fun deleteConversation(id: String) {
        dao.deleteConversationById(id)
    }

    suspend fun clearAllHistory() {
        dao.clearAllHistory()
    }

    /**
     * Non-destructive upgrade path: encrypts pre-existing plaintext rows in Room
     * without dropping or resetting user history. Safe to run repeatedly.
     */
    suspend fun migrateLegacyPlaintextRecords(): Int {
        val conversations = dao.getAllConversationsOnce()
        val messages = dao.getAllMessagesOnce()

        val updatedConversations = conversations.mapNotNull { conv ->
            if (cryptoManager.isEncryptedEnvelope(conv.title)) {
                null
            } else {
                conv.copy(title = cryptoManager.encrypt(conv.title))
            }
        }
        val updatedMessages = messages.mapNotNull { msg ->
            val needsContent = !cryptoManager.isEncryptedEnvelope(msg.content)
            val needsLabel = msg.actionLabel != null && !cryptoManager.isEncryptedEnvelope(msg.actionLabel)
            val needsPayload = msg.actionPayload != null && !cryptoManager.isEncryptedEnvelope(msg.actionPayload)
            if (!needsContent && !needsLabel && !needsPayload) {
                null
            } else {
                msg.copy(
                    content = if (needsContent) cryptoManager.encrypt(msg.content) else msg.content,
                    actionLabel = if (needsLabel) cryptoManager.encryptNullable(msg.actionLabel) else msg.actionLabel,
                    actionPayload = if (needsPayload) cryptoManager.encryptNullable(msg.actionPayload) else msg.actionPayload
                )
            }
        }

        if (updatedConversations.isNotEmpty() || updatedMessages.isNotEmpty()) {
            dao.upsertConversationsAndMessages(updatedConversations, updatedMessages)
        }
        return updatedConversations.size + updatedMessages.size
    }

    /**
     * Exports all conversations and messages in decrypted form for client-side backup encryption.
     * Fails closed if any encrypted record cannot be verified/decrypted so corrupt placeholders are
     * never backed up as valid data.
     */
    suspend fun exportDecryptedSnapshot(): DecryptedHistorySnapshot {
        val conversations = dao.getAllConversationsOnce()
        val messages = dao.getAllMessagesOnce()

        val decryptedMessages = messages.map { entity ->
            entity.toDomainStrict()
        }
        val previewByConv = decryptedMessages
            .groupBy { it.conversationId }
            .mapValues { (_, list) -> list.maxByOrNull { it.timestamp }?.content.orEmpty() }

        val decryptedConversations = conversations.map { conv ->
            ConversationSummary(
                id = conv.id,
                title = cryptoManager.decryptStrict(conv.title),
                lastMessagePreview = previewByConv[conv.id].orEmpty(),
                createdAt = conv.createdAt,
                updatedAt = conv.updatedAt
            )
        }
        return DecryptedHistorySnapshot(
            conversations = decryptedConversations,
            messages = decryptedMessages
        )
    }

    suspend fun countConflictingConversationIds(incomingIds: Set<String>): Int {
        if (incomingIds.isEmpty()) return 0
        val existingIds = dao.getAllConversationsOnce().mapTo(HashSet()) { it.id }
        return incomingIds.count { it in existingIds }
    }

    /**
     * Restores conversations and messages into encrypted local storage atomically.
     * All incoming entries are encrypted before any Room write begins; an in-memory snapshot of
     * existing rows is captured first so any write failure triggers explicit rollback.
     */
    suspend fun restoreFromSnapshot(
        conversations: List<ConversationSummary>,
        messages: List<ChatMessage>,
        replaceExisting: Boolean,
        keepLocalOnConflict: Boolean = true
    ) {
        val existingConversations = dao.getAllConversationsOnce()
        val existingMessages = dao.getAllMessagesOnce()
        val existingConvIds = existingConversations.mapTo(HashSet()) { it.id }
        val existingMsgIds = existingMessages.mapTo(HashSet()) { it.id }

        val validConversationIds = conversations.mapTo(HashSet()) { it.id }

        val filteredConversations = if (!replaceExisting && keepLocalOnConflict) {
            conversations.filter { it.id !in existingConvIds }
        } else {
            conversations
        }
        val filteredConversationIdSet = filteredConversations.mapTo(HashSet()) { it.id }
        val filteredMessages = messages.filter { msg ->
            msg.conversationId in validConversationIds &&
                if (!replaceExisting && keepLocalOnConflict) {
                    msg.conversationId in filteredConversationIdSet && msg.id !in existingMsgIds
                } else {
                    true
                }
        }

        // Prepare & encrypt all records BEFORE mutating Room.
        val encryptedConversations = filteredConversations.map { summary ->
            ConversationEntity(
                id = summary.id,
                title = cryptoManager.encrypt(summary.title.ifBlank { "Conversation" }),
                createdAt = summary.createdAt,
                updatedAt = summary.updatedAt
            )
        }
        val encryptedMessages = filteredMessages.map { msg ->
            msg.toEncryptedEntity()
        }

        try {
            if (replaceExisting) {
                dao.replaceAllConversationsAndMessages(encryptedConversations, encryptedMessages)
            } else {
                dao.upsertConversationsAndMessages(encryptedConversations, encryptedMessages)
            }
        } catch (e: Exception) {
            runCatching {
                dao.replaceAllConversationsAndMessages(existingConversations, existingMessages)
            }
            throw e
        }
    }

    private fun ConversationWithPreviewRow.toDecryptedSummary() = ConversationSummary(
        id = id,
        title = decryptSafeForDisplay(title),
        lastMessagePreview = lastMessagePreview?.let { decryptSafeForDisplay(it) }.orEmpty(),
        createdAt = createdAt,
        updatedAt = updatedAt
    )

    private fun MessageEntity.toDomain(): ChatMessage {
        val decryptedContent = decryptSafeForDisplay(content)
        val decryptedLabel = actionLabel?.let { decryptSafeForDisplay(it) }
        val decryptedPayload = actionPayload?.let { decryptSafeForDisplay(it) }
        return buildDomainMessage(
            decryptedContent = decryptedContent,
            decryptedLabel = decryptedLabel,
            decryptedPayload = decryptedPayload
        )
    }

    private fun MessageEntity.toDomainStrict(): ChatMessage {
        val decryptedContent = cryptoManager.decryptStrict(content)
        val decryptedLabel = actionLabel?.let { cryptoManager.decryptStrict(it) }
        val decryptedPayload = actionPayload?.let { cryptoManager.decryptStrict(it) }
        return buildDomainMessage(
            decryptedContent = decryptedContent,
            decryptedLabel = decryptedLabel,
            decryptedPayload = decryptedPayload
        )
    }

    private fun MessageEntity.buildDomainMessage(
        decryptedContent: String,
        decryptedLabel: String?,
        decryptedPayload: String?
    ): ChatMessage {
        val parsedSender = runCatching { MessageSender.valueOf(sender) }
            .getOrDefault(MessageSender.MOB)
        val parsedMode = runCatching { InteractionMode.valueOf(interactionMode) }
            .getOrDefault(InteractionMode.CONVERSATION)
        val parsedActionType = actionType?.let {
            runCatching { DeviceActionType.valueOf(it) }.getOrNull()
        }
        val action = if (
            parsedActionType != null &&
            parsedActionType != DeviceActionType.NONE &&
            !decryptedLabel.isNullOrBlank()
        ) {
            DeviceAction(
                type = parsedActionType,
                label = decryptedLabel,
                payload = decryptedPayload.orEmpty()
            )
        } else {
            null
        }
        return ChatMessage(
            id = id,
            conversationId = conversationId,
            sender = parsedSender,
            content = decryptedContent,
            mode = parsedMode,
            action = action,
            timestamp = timestamp
        )
    }

    private fun ChatMessage.toEncryptedEntity(): MessageEntity = MessageEntity(
        id = id,
        conversationId = conversationId,
        sender = sender.name,
        content = cryptoManager.encrypt(content),
        interactionMode = mode.name,
        actionType = action?.type?.name,
        actionLabel = cryptoManager.encryptNullable(action?.label),
        actionPayload = cryptoManager.encryptNullable(action?.payload),
        timestamp = timestamp
    )

    private fun decryptSafeForDisplay(value: String): String =
        cryptoManager.decryptDisplayOrPlaceholder(value)
}
