package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [ConversationEntity::class, MessageEntity::class],
    version = 3,
    exportSchema = true
)
abstract class MobDatabase : RoomDatabase() {
    abstract fun conversationDao(): ConversationDao

    companion object {
        @Volatile
        private var INSTANCE: MobDatabase? = null

        /**
         * Non-destructive v1 -> v2 migration adding account-ownership columns and indices.
         * Legacy rows retain ownerUid = '' so they are safely preserved on disk without being
         * assigned or exposed to any newly signed-in Firebase account.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE conversations ADD COLUMN ownerUid TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_conversations_ownerUid` ON `conversations` (`ownerUid`)"
                )
                db.execSQL(
                    "ALTER TABLE messages ADD COLUMN ownerUid TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_messages_ownerUid` ON `messages` (`ownerUid`)"
                )
            }
        }

        /**
         * Non-destructive v2 -> v3 migration adding composite query indices for per-account
         * conversation sorting, message thread loading, and owner-scoped message queries.
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_conversations_ownerUid_updatedAt` ON `conversations` (`ownerUid`, `updatedAt`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_messages_conversationId_ownerUid_timestamp` ON `messages` (`conversationId`, `ownerUid`, `timestamp`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_messages_ownerUid_timestamp` ON `messages` (`ownerUid`, `timestamp`)"
                )
            }
        }

        val ALL_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3)

        val NO_OP_FUTURE_MIGRATIONS: Array<Migration> = ALL_MIGRATIONS

        fun getInstance(context: Context): MobDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    MobDatabase::class.java,
                    "mob_assistant.db"
                )
                    .addMigrations(*ALL_MIGRATIONS)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
