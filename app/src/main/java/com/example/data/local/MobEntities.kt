package com.example.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "conversations",
    indices = [
        Index(value = ["ownerUid"]),
        Index(value = ["ownerUid", "updatedAt"])
    ]
)
data class ConversationEntity(
    @PrimaryKey val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    @ColumnInfo(defaultValue = "''")
    val ownerUid: String = ""
)

@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversationId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["conversationId"]),
        Index(value = ["ownerUid"]),
        Index(value = ["conversationId", "ownerUid", "timestamp"]),
        Index(value = ["ownerUid", "timestamp"])
    ]
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val sender: String,
    val content: String,
    val interactionMode: String,
    val actionType: String?,
    val actionLabel: String?,
    val actionPayload: String?,
    val timestamp: Long,
    @ColumnInfo(defaultValue = "''")
    val ownerUid: String = ""
)
