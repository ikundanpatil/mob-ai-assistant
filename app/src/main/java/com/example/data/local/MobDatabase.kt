package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [ConversationEntity::class, MessageEntity::class],
    version = 1,
    exportSchema = true
)
abstract class MobDatabase : RoomDatabase() {
    abstract fun conversationDao(): ConversationDao

    companion object {
        @Volatile
        private var INSTANCE: MobDatabase? = null

        // Placeholder for future non-destructive schema upgrades once version > 1.
        // Currently verified at version = 1 with zero destructive fallback.
        val NO_OP_FUTURE_MIGRATIONS: Array<Migration> = emptyArray()

        fun getInstance(context: Context): MobDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    MobDatabase::class.java,
                    "mob_assistant.db"
                )
                    .addMigrations(*NO_OP_FUTURE_MIGRATIONS)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
