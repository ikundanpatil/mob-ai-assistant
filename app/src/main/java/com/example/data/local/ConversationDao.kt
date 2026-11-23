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
    val lastMessagePreview: String?
)

@Dao
interface ConversationDao {
    @Query(
        """
        SELECT c.id, c.title, c.createdAt, c.updatedAt,
               (SELECT m.content FROM messages m WHERE m.conversationId = c.id ORDER BY m.timestamp DESC LIMIT 1) AS lastMessagePreview
        FROM conversations c
        ORDER BY c.updatedAt DESC
        """
    )
    fun observeConversationsWithPreview(): Flow<List<ConversationWithPreviewRow>>

    @Query(
        """
        SELECT DISTINCT c.id, c.title, c.createdAt, c.updatedAt,
               (SELECT m2.content FROM messages m2 WHERE m2.conversationId = c.id ORDER BY m2.timestamp DESC LIMIT 1) AS lastMessagePreview
        FROM conversations c
        LEFT JOIN messages m ON c.id = m.conversationId
        WHERE c.title LIKE '%' || :query || '%' ESCAPE '\'
           OR m.content LIKE '%' || :query || '%' ESCAPE '\'
        ORDER BY c.updatedAt DESC
        """
    )
    fun searchConversationsWithPreview(query: String): Flow<List<ConversationWithPreviewRow>>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY timestamp ASC")
    fun observeMessages(conversationId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages ORDER BY timestamp ASC")
    fun observeAllMessages(): Flow<List<MessageEntity>>

    @Query("SELECT * FROM conversations ORDER BY updatedAt DESC")
    suspend fun getAllConversationsOnce(): List<ConversationEntity>

    @Query("SELECT * FROM messages ORDER BY timestamp ASC")
    suspend fun getAllMessagesOnce(): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY timestamp ASC")
    suspend fun getMessagesOnce(conversationId: String): List<MessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversation(conversation: ConversationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversations(conversations: List<ConversationEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessages(messages: List<MessageEntity>)

    @Query("UPDATE conversations SET title = :title, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateConversationMeta(id: String, title: String, updatedAt: Long)

    @Query("UPDATE conversations SET updatedAt = :updatedAt WHERE id = :id")
    suspend fun touchConversation(id: String, updatedAt: Long)

    @Query("DELETE FROM messages WHERE conversationId = :id")
    suspend fun deleteMessagesForConversation(id: String)

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun deleteConversationRowById(id: String)

    @Transaction
    suspend fun deleteConversationById(id: String) {
        deleteMessagesForConversation(id)
        deleteConversationRowById(id)
    }

    @Query("DELETE FROM messages")
    suspend fun deleteAllMessages()

    @Query("DELETE FROM conversations")
    suspend fun deleteAllConversations()

    @Transaction
    suspend fun clearAllHistory() {
        deleteAllMessages()
        deleteAllConversations()
    }

    @Transaction
    suspend fun replaceAllConversationsAndMessages(
        conversations: List<ConversationEntity>,
        messages: List<MessageEntity>
    ) {
        deleteAllMessages()
        deleteAllConversations()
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
