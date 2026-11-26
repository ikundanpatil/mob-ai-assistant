package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

data class ConversationWithPreviewRow(
    val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val lastMessagePreview: String?,
    val ownerUid: String = ""
)

data class BackupEstimateRow(
    val conversationCount: Int = 0,
    val messageCount: Int = 0,
    val totalTitleChars: Long = 0L,
    val totalMessageChars: Long = 0L
)

@Dao
interface ConversationDao {
    @Query(
        """
        SELECT
            (SELECT COUNT(*) FROM conversations WHERE ownerUid = :ownerUid AND :ownerUid != '') AS conversationCount,
            (SELECT COUNT(*) FROM messages WHERE ownerUid = :ownerUid AND :ownerUid != '') AS messageCount,
            (SELECT COALESCE(SUM(LENGTH(title)), 0) FROM conversations WHERE ownerUid = :ownerUid AND :ownerUid != '') AS totalTitleChars,
            (SELECT COALESCE(SUM(LENGTH(content) + COALESCE(LENGTH(actionLabel), 0) + COALESCE(LENGTH(actionPayload), 0)), 0) FROM messages WHERE ownerUid = :ownerUid AND :ownerUid != '') AS totalMessageChars
        """
    )
    suspend fun getBackupEstimateRow(ownerUid: String): BackupEstimateRow

    @Query("SELECT COUNT(*) FROM conversations WHERE ownerUid = :ownerUid AND :ownerUid != ''")
    fun observeConversationCount(ownerUid: String): Flow<Int>

    @Query(
        """
        SELECT c.id, c.title, c.createdAt, c.updatedAt, c.ownerUid,
               (SELECT m.content FROM messages m
                WHERE m.conversationId = c.id AND m.ownerUid = :ownerUid AND :ownerUid != ''
                ORDER BY m.timestamp DESC LIMIT 1) AS lastMessagePreview
        FROM conversations c
        WHERE c.ownerUid = :ownerUid AND :ownerUid != ''
        ORDER BY c.updatedAt DESC
        """
    )
    fun observeConversationsWithPreview(ownerUid: String): Flow<List<ConversationWithPreviewRow>>

    @Query(
        """
        SELECT DISTINCT c.id, c.title, c.createdAt, c.updatedAt, c.ownerUid,
               (SELECT m2.content FROM messages m2
                WHERE m2.conversationId = c.id AND m2.ownerUid = :ownerUid AND :ownerUid != ''
                ORDER BY m2.timestamp DESC LIMIT 1) AS lastMessagePreview
        FROM conversations c
        LEFT JOIN messages m ON c.id = m.conversationId AND m.ownerUid = :ownerUid
        WHERE c.ownerUid = :ownerUid AND :ownerUid != ''
          AND (c.title LIKE '%' || :query || '%' ESCAPE '\'
               OR m.content LIKE '%' || :query || '%' ESCAPE '\')
        ORDER BY c.updatedAt DESC
        """
    )
    fun searchConversationsWithPreview(ownerUid: String, query: String): Flow<List<ConversationWithPreviewRow>>

    @Query(
        """
        SELECT m.* FROM messages m
        INNER JOIN conversations c ON c.id = m.conversationId
        WHERE m.conversationId = :conversationId
          AND m.ownerUid = :ownerUid
          AND c.ownerUid = :ownerUid
          AND :ownerUid != ''
        ORDER BY m.timestamp ASC
        """
    )
    fun observeMessages(ownerUid: String, conversationId: String): Flow<List<MessageEntity>>

    @Query(
        """
        SELECT * FROM messages
        WHERE ownerUid = :ownerUid AND :ownerUid != ''
        ORDER BY timestamp ASC
        """
    )
    fun observeAllMessages(ownerUid: String): Flow<List<MessageEntity>>

    @Query(
        """
        SELECT * FROM conversations
        WHERE ownerUid = :ownerUid AND :ownerUid != ''
        ORDER BY updatedAt DESC
        """
    )
    suspend fun getAllConversationsOnce(ownerUid: String): List<ConversationEntity>

    @Query(
        """
        SELECT * FROM conversations
        WHERE id = :conversationId AND ownerUid = :ownerUid AND :ownerUid != ''
        LIMIT 1
        """
    )
    suspend fun getConversationForOwnerOnce(ownerUid: String, conversationId: String): ConversationEntity?

    @Query("SELECT ownerUid FROM conversations WHERE id = :conversationId LIMIT 1")
    suspend fun getConversationOwner(conversationId: String): String?

    @Query("SELECT ownerUid FROM messages WHERE id = :messageId LIMIT 1")
    suspend fun getMessageOwner(messageId: String): String?

    @Query(
        """
        SELECT * FROM messages
        WHERE ownerUid = :ownerUid AND :ownerUid != ''
        ORDER BY timestamp ASC
        """
    )
    suspend fun getAllMessagesOnce(ownerUid: String): List<MessageEntity>

    @Query(
        """
        SELECT m.* FROM messages m
        INNER JOIN conversations c ON c.id = m.conversationId
        WHERE m.conversationId = :conversationId
          AND m.ownerUid = :ownerUid
          AND c.ownerUid = :ownerUid
          AND :ownerUid != ''
        ORDER BY m.timestamp ASC
        """
    )
    suspend fun getMessagesOnce(ownerUid: String, conversationId: String): List<MessageEntity>

    @Query(
        """
        SELECT m.* FROM messages m
        INNER JOIN conversations c ON c.id = m.conversationId
        WHERE m.conversationId = :conversationId
          AND m.ownerUid = :ownerUid
          AND c.ownerUid = :ownerUid
          AND :ownerUid != ''
        ORDER BY m.timestamp DESC, m.rowid DESC
        LIMIT :limit
        """
    )
    suspend fun getRecentMessagesDescOnce(
        ownerUid: String,
        conversationId: String,
        limit: Int
    ): List<MessageEntity>

    // Used exclusively by at-rest plaintext encryption migration while preserving each row's ownerUid.
    @Query("SELECT * FROM conversations ORDER BY updatedAt DESC")
    suspend fun getAllConversationsForEncryptionMigrationOnce(): List<ConversationEntity>

    @Query("SELECT * FROM messages ORDER BY timestamp ASC")
    suspend fun getAllMessagesForEncryptionMigrationOnce(): List<MessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversation(conversation: ConversationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversations(conversations: List<ConversationEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessages(messages: List<MessageEntity>)

    @Query(
        """
        UPDATE conversations
        SET title = :title, updatedAt = :updatedAt
        WHERE id = :id AND ownerUid = :ownerUid AND :ownerUid != ''
        """
    )
    suspend fun updateConversationMeta(ownerUid: String, id: String, title: String, updatedAt: Long)

    @Query(
        """
        UPDATE conversations
        SET updatedAt = :updatedAt
        WHERE id = :id AND ownerUid = :ownerUid AND :ownerUid != ''
        """
    )
    suspend fun touchConversation(ownerUid: String, id: String, updatedAt: Long)

    @Query(
        """
        DELETE FROM messages
        WHERE conversationId = :id AND ownerUid = :ownerUid AND :ownerUid != ''
        """
    )
    suspend fun deleteMessagesForConversation(ownerUid: String, id: String)

    @Query(
        """
        DELETE FROM conversations
        WHERE id = :id AND ownerUid = :ownerUid AND :ownerUid != ''
        """
    )
    suspend fun deleteConversationRowById(ownerUid: String, id: String)

    @Transaction
    suspend fun deleteConversationById(ownerUid: String, id: String) {
        if (ownerUid.isBlank()) return
        deleteMessagesForConversation(ownerUid, id)
        deleteConversationRowById(ownerUid, id)
    }

    @Query("DELETE FROM messages WHERE ownerUid = :ownerUid AND :ownerUid != ''")
    suspend fun deleteAllMessagesForOwner(ownerUid: String)

    @Query("DELETE FROM conversations WHERE ownerUid = :ownerUid AND :ownerUid != ''")
    suspend fun deleteAllConversationsForOwner(ownerUid: String)

    @Transaction
    suspend fun clearAllHistory(ownerUid: String) {
        if (ownerUid.isBlank()) return
        deleteAllMessagesForOwner(ownerUid)
        deleteAllConversationsForOwner(ownerUid)
    }

    @Transaction
    suspend fun replaceAllConversationsAndMessagesForOwner(
        ownerUid: String,
        conversations: List<ConversationEntity>,
        messages: List<MessageEntity>
    ) {
        if (ownerUid.isBlank()) return
        deleteAllMessagesForOwner(ownerUid)
        deleteAllConversationsForOwner(ownerUid)
        if (conversations.isNotEmpty()) {
            upsertConversations(conversations)
        }
        if (messages.isNotEmpty()) {
            insertMessages(messages)
        }
    }

    @Transaction
    suspend fun upsertConversationsAndMessages(
        conversations: List<ConversationEntity>,
        messages: List<MessageEntity>
    ) {
        if (conversations.isNotEmpty()) {
            upsertConversations(conversations)
        }
        if (messages.isNotEmpty()) {
            insertMessages(messages)
        }
    }
}
