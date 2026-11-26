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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.UUID

data class DecryptedHistorySnapshot(
    val conversations: List<ConversationSummary>,
    val messages: List<ChatMessage>
)

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationRepository(
    private val dao: ConversationDao,
    private val cryptoManager: LocalCryptoManager = LocalCryptoManager(),
    initialOwnerUid: String? = null,
    private val cpuDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    val encryptionStatus: StateFlow<LocalEncryptionStatus> = cryptoManager.status

    private val activeOwnerUidFlow = MutableStateFlow(normalizeUid(initialOwnerUid))

    fun setActiveOwner(uid: String?) {
        activeOwnerUidFlow.value = normalizeUid(uid)
    }

    fun currentActiveOwner(): String? = activeOwnerUidFlow.value

    fun observeConversationCount(): Flow<Int> =
        activeOwnerUidFlow.flatMapLatest { uid ->
            if (uid.isNullOrBlank()) {
                flowOf(0)
            } else {
                dao.observeConversationCount(uid).flowOn(ioDispatcher)
            }
        }.distinctUntilChanged()

    fun observeConversations(searchQuery: String = ""): Flow<List<ConversationSummary>> {
        val trimmed = searchQuery.trim()
        return activeOwnerUidFlow.flatMapLatest { uid ->
            if (uid.isNullOrBlank()) {
                flowOf(emptyList())
            } else if (trimmed.isEmpty()) {
                dao.observeConversationsWithPreview(uid)
                    .flowOn(ioDispatcher)
                    .map { rows ->
                        rows.filter { it.ownerUid == uid && it.ownerUid.isNotBlank() }
                            .map { it.toDecryptedSummary() }
                    }
                    .flowOn(cpuDispatcher)
            } else {
                combine(
                    dao.observeConversationsWithPreview(uid).flowOn(ioDispatcher),
                    dao.observeAllMessages(uid).flowOn(ioDispatcher)
                ) { rows, allMessages ->
                    val messagesByConversation = allMessages
                        .filter { it.ownerUid == uid && it.ownerUid.isNotBlank() }
                        .groupBy { it.conversationId }
                    rows.filter { it.ownerUid == uid && it.ownerUid.isNotBlank() }
                        .mapNotNull { row ->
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
                }.flowOn(cpuDispatcher)
            }
        }
    }

    fun observeMessages(conversationId: String): Flow<List<ChatMessage>> {
        if (conversationId.isBlank()) return flowOf(emptyList())
        return activeOwnerUidFlow.flatMapLatest { uid ->
            if (uid.isNullOrBlank()) {
                flowOf(emptyList())
            } else {
                dao.observeMessages(uid, conversationId)
                    .flowOn(ioDispatcher)
                    .map { list ->
                        list.filter { it.ownerUid == uid && it.ownerUid.isNotBlank() }
                            .map { it.toDomain() }
                    }
                    .flowOn(cpuDispatcher)
            }
        }
    }

    suspend fun getMessagesOnce(conversationId: String): List<ChatMessage> {
        val uid = activeOwnerUidFlow.value?.takeIf { it.isNotBlank() } ?: return emptyList()
        if (conversationId.isBlank()) return emptyList()
        val rows = withContext(ioDispatcher) {
            dao.getMessagesOnce(uid, conversationId)
        }
        if (rows.isEmpty()) return emptyList()
        return withContext(cpuDispatcher) {
            rows.filter { it.ownerUid == uid && it.ownerUid.isNotBlank() }
                .map { it.toDomain() }
        }
    }

    suspend fun getRecentMessagesOnce(
        conversationId: String,
        limit: Int = DEFAULT_AI_CONTEXT_MESSAGE_LIMIT
    ): List<ChatMessage> {
        val uid = activeOwnerUidFlow.value?.takeIf { it.isNotBlank() } ?: return emptyList()
        if (conversationId.isBlank() || limit <= 0) return emptyList()
        val recentDesc = withContext(ioDispatcher) {
            dao.getRecentMessagesDescOnce(uid, conversationId, limit)
        }
        if (recentDesc.isEmpty()) return emptyList()
        return withContext(cpuDispatcher) {
            recentDesc
                .filter { it.ownerUid == uid && it.ownerUid.isNotBlank() }
                .asReversed()
                .map { it.toDomain() }
        }
    }

    suspend fun createConversation(initialTitle: String): String {
        val uid = requireAuthenticatedUid()
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val cleanTitle = initialTitle.trim().take(48).ifBlank { "Conversation" }
        val entity = withContext(cpuDispatcher) {
            ConversationEntity(
                id = id,
                title = cryptoManager.encrypt(cleanTitle),
                createdAt = now,
                updatedAt = now,
                ownerUid = uid
            )
        }
        withContext(ioDispatcher) {
            dao.upsertConversation(entity)
        }
        return id
    }

    suspend fun addMessage(message: ChatMessage, updateTitleIfBlank: String? = null) {
        val uid = requireAuthenticatedUid()
        val existingOwner = withContext(ioDispatcher) {
            dao.getConversationForOwnerOnce(uid, message.conversationId)?.ownerUid
        }
        if (existingOwner.isNullOrBlank() || existingOwner != uid) {
            throw SecurityException("Cannot add message to conversation not owned by the active account.")
        }
        val (encryptedMessage, encryptedTitle) = withContext(cpuDispatcher) {
            val entity = message.toEncryptedEntity(ownerUid = uid)
            val titleCipher = updateTitleIfBlank?.let {
                val cleanTitle = it.trim().take(48).ifBlank { "Conversation" }
                cryptoManager.encrypt(cleanTitle)
            }
            entity to titleCipher
        }
        withContext(ioDispatcher) {
            dao.insertMessage(encryptedMessage)
            val now = message.timestamp
            if (encryptedTitle != null) {
                dao.updateConversationMeta(
                    ownerUid = uid,
                    id = message.conversationId,
                    title = encryptedTitle,
                    updatedAt = now
                )
            } else {
                dao.touchConversation(ownerUid = uid, id = message.conversationId, updatedAt = now)
            }
        }
    }

    suspend fun deleteConversation(id: String) {
        val uid = activeOwnerUidFlow.value?.takeIf { it.isNotBlank() } ?: return
        if (id.isBlank()) return
        withContext(ioDispatcher) {
            dao.deleteConversationById(uid, id)
        }
    }

    suspend fun clearAllHistory() {
        val uid = activeOwnerUidFlow.value?.takeIf { it.isNotBlank() } ?: return
        withContext(ioDispatcher) {
            dao.clearAllHistory(uid)
        }
    }

    suspend fun estimateLocalBackupSizeBytes(): Long = withContext(ioDispatcher) {
        val uid = requireAuthenticatedUid()
        val metrics = dao.getBackupEstimateRow(uid)
        val approxTitleBytes =
            ((metrics.totalTitleChars - (metrics.conversationCount * 40L)).coerceAtLeast(0L) * 3L) / 4L
        val approxMessageBytes =
            ((metrics.totalMessageChars - (metrics.messageCount * 40L)).coerceAtLeast(0L) * 3L) / 4L
        val rawPayloadBytes = 450L +
            (metrics.conversationCount * 160L) +
            (metrics.messageCount * 190L) +
            approxTitleBytes +
            approxMessageBytes
        ((rawPayloadBytes * 4L) / 3L) + 800L
    }

    /**
     * Non-destructive upgrade path: encrypts pre-existing plaintext rows in Room
     * without dropping, resetting, or altering any row's ownerUid. Safe to run repeatedly.
     */
    suspend fun migrateLegacyPlaintextRecords(): Int {
        val (conversations, messages) = withContext(ioDispatcher) {
            dao.getAllConversationsForEncryptionMigrationOnce() to
                dao.getAllMessagesForEncryptionMigrationOnce()
        }

        val (updatedConversations, updatedMessages) = withContext(cpuDispatcher) {
            val convs = conversations.mapNotNull { conv ->
                if (cryptoManager.isEncryptedEnvelope(conv.title)) {
                    null
                } else {
                    conv.copy(title = cryptoManager.encrypt(conv.title))
                }
            }
            val msgs = messages.mapNotNull { msg ->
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
            convs to msgs
        }

        if (updatedConversations.isNotEmpty() || updatedMessages.isNotEmpty()) {
            withContext(ioDispatcher) {
                dao.upsertConversationsAndMessages(updatedConversations, updatedMessages)
            }
        }
        return updatedConversations.size + updatedMessages.size
    }

    /**
     * Exports conversations and messages owned by the authenticated user in decrypted form
     * for client-side backup encryption. Fails closed when unauthenticated or when encrypted
     * records cannot be verified/decrypted.
     */
    suspend fun exportDecryptedSnapshot(): DecryptedHistorySnapshot {
        val uid = requireAuthenticatedUid()
        val (conversations, messages) = withContext(ioDispatcher) {
            val convs = dao.getAllConversationsOnce(uid)
                .filter { it.ownerUid == uid && it.ownerUid.isNotBlank() }
            val ownedConvIds = convs.mapTo(HashSet()) { it.id }
            val msgs = dao.getAllMessagesOnce(uid)
                .filter { it.ownerUid == uid && it.ownerUid.isNotBlank() && it.conversationId in ownedConvIds }
            convs to msgs
        }

        return withContext(cpuDispatcher) {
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
            DecryptedHistorySnapshot(
                conversations = decryptedConversations,
                messages = decryptedMessages
            )
        }
    }

    suspend fun countConflictingConversationIds(incomingIds: Set<String>): Int {
        if (incomingIds.isEmpty()) return 0
        val uid = activeOwnerUidFlow.value?.takeIf { it.isNotBlank() } ?: return 0
        val existingIds = withContext(ioDispatcher) {
            dao.getAllConversationsOnce(uid)
                .filter { it.ownerUid == uid && it.ownerUid.isNotBlank() }
                .mapTo(HashSet()) { it.id }
        }
        return incomingIds.count { it in existingIds }
    }

    /**
     * Restores conversations and messages into encrypted local storage for the active
     * authenticated UID only. Never deletes or overwrites records belonging to another account
     * or legacy pre-auth records.
     */
    suspend fun restoreFromSnapshot(
        conversations: List<ConversationSummary>,
        messages: List<ChatMessage>,
        replaceExisting: Boolean,
        keepLocalOnConflict: Boolean = true
    ) {
        val uid = requireAuthenticatedUid()
        val (existingConversations, existingMessages, safeConversations, safeMessages) = withContext(ioDispatcher) {
            val currentConvs = dao.getAllConversationsOnce(uid)
                .filter { it.ownerUid == uid && it.ownerUid.isNotBlank() }
            val ownedConvIds = currentConvs.mapTo(HashSet()) { it.id }
            val currentMsgs = dao.getAllMessagesOnce(uid)
                .filter { it.ownerUid == uid && it.ownerUid.isNotBlank() && it.conversationId in ownedConvIds }
            val existingMsgIds = currentMsgs.mapTo(HashSet()) { it.id }

            val validConversationIds = conversations.mapTo(HashSet()) { it.id }

            val filteredConversations = if (!replaceExisting && keepLocalOnConflict) {
                conversations.filter { it.id !in ownedConvIds }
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

            // Remap any primary key owned by another account (or unowned legacy row) to prevent REPLACE
            // from overwriting another account's rows.
            val convIdRemap = HashMap<String, String>()
            val remappedConversations = filteredConversations.map { summary ->
                val currentOwner = dao.getConversationOwner(summary.id)
                val targetId = if (currentOwner != null && currentOwner != uid) {
                    UUID.randomUUID().toString().also { convIdRemap[summary.id] = it }
                } else {
                    summary.id
                }
                summary.copy(id = targetId)
            }
            val remappedMessages = filteredMessages.map { msg ->
                val mappedConvId = convIdRemap[msg.conversationId] ?: msg.conversationId
                val currentMsgOwner = dao.getMessageOwner(msg.id)
                val targetMsgId = if (currentMsgOwner != null && currentMsgOwner != uid) {
                    UUID.randomUUID().toString()
                } else {
                    msg.id
                }
                msg.copy(id = targetMsgId, conversationId = mappedConvId)
            }
            RestorePrep(currentConvs, currentMsgs, remappedConversations, remappedMessages)
        }

        // Prepare & encrypt all records on cpuDispatcher BEFORE mutating Room.
        val (encryptedConversations, encryptedMessages) = withContext(cpuDispatcher) {
            val encConvs = safeConversations.map { summary ->
                ConversationEntity(
                    id = summary.id,
                    title = cryptoManager.encrypt(summary.title.ifBlank { "Conversation" }),
                    createdAt = summary.createdAt,
                    updatedAt = summary.updatedAt,
                    ownerUid = uid
                )
            }
            val encMsgs = safeMessages.map { msg ->
                msg.toEncryptedEntity(ownerUid = uid)
            }
            encConvs to encMsgs
        }

        withContext(ioDispatcher) {
            try {
                if (replaceExisting) {
                    dao.replaceAllConversationsAndMessagesForOwner(uid, encryptedConversations, encryptedMessages)
                } else {
                    dao.upsertConversationsAndMessages(encryptedConversations, encryptedMessages)
                }
            } catch (e: Exception) {
                runCatching {
                    dao.replaceAllConversationsAndMessagesForOwner(uid, existingConversations, existingMessages)
                }
                throw e
            }
        }
    }

    private data class RestorePrep(
        val existingConversations: List<ConversationEntity>,
        val existingMessages: List<MessageEntity>,
        val safeConversations: List<ConversationSummary>,
        val safeMessages: List<ChatMessage>
    )

    private fun requireAuthenticatedUid(): String =
        activeOwnerUidFlow.value?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Authentication required to access account conversations.")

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

    private fun ChatMessage.toEncryptedEntity(ownerUid: String): MessageEntity = MessageEntity(
        id = id,
        conversationId = conversationId,
        sender = sender.name,
        content = cryptoManager.encrypt(content),
        interactionMode = mode.name,
        actionType = action?.type?.name,
        actionLabel = cryptoManager.encryptNullable(action?.label),
        actionPayload = cryptoManager.encryptNullable(action?.payload),
        timestamp = timestamp,
        ownerUid = ownerUid
    )

    private fun decryptSafeForDisplay(value: String): String =
        cryptoManager.decryptDisplayOrPlaceholder(value)

    companion object {
        const val DEFAULT_AI_CONTEXT_MESSAGE_LIMIT = 12
        private fun normalizeUid(uid: String?): String? = uid?.trim()?.takeIf { it.isNotEmpty() }
    }
}
