package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.MobDatabase
import com.example.ui.components.MobSplashScreen
import com.example.ui.components.VoiceCloningOverlay
import com.example.ui.theme.MobTheme
import com.example.viewmodel.VoiceCloningUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Stage44Batch2RobolectricTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `H2 Room migration v2 to v3 creates all composite indices and preserves existing records`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = tempFolder.newFile("mob_v2_migration.db")

        // Create pre-existing v2 SQLite database without v3 composite indices
        val rawDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        rawDb.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `conversations` (
                `id` TEXT NOT NULL,
                `title` TEXT NOT NULL,
                `createdAt` INTEGER NOT NULL,
                `updatedAt` INTEGER NOT NULL,
                `ownerUid` TEXT NOT NULL DEFAULT '',
                PRIMARY KEY(`id`)
            )
            """.trimIndent()
        )
        rawDb.execSQL("CREATE INDEX IF NOT EXISTS `index_conversations_ownerUid` ON `conversations` (`ownerUid`)")
        rawDb.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `messages` (
                `id` TEXT NOT NULL,
                `conversationId` TEXT NOT NULL,
                `sender` TEXT NOT NULL,
                `content` TEXT NOT NULL,
                `interactionMode` TEXT NOT NULL,
                `actionType` TEXT,
                `actionLabel` TEXT,
                `actionPayload` TEXT,
                `timestamp` INTEGER NOT NULL,
                `ownerUid` TEXT NOT NULL DEFAULT '',
                PRIMARY KEY(`id`),
                FOREIGN KEY(`conversationId`) REFERENCES `conversations`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent()
        )
        rawDb.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_conversationId` ON `messages` (`conversationId`)")
        rawDb.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_ownerUid` ON `messages` (`ownerUid`)")
        rawDb.execSQL(
            "INSERT INTO `conversations` (`id`, `title`, `createdAt`, `updatedAt`, `ownerUid`) VALUES ('c1', 'Saved Note', 1000, 2000, 'uid-mig')"
        )
        rawDb.execSQL(
            "INSERT INTO `messages` (`id`, `conversationId`, `sender`, `content`, `interactionMode`, `actionType`, `actionLabel`, `actionPayload`, `timestamp`, `ownerUid`) VALUES ('m1', 'c1', 'USER', 'Hello', 'CONVERSATION', NULL, NULL, NULL, 2000, 'uid-mig')"
        )
        rawDb.version = 2
        rawDb.close()

        val migratedDb = Room.databaseBuilder(context, MobDatabase::class.java, dbFile.absolutePath)
            .addMigrations(*MobDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()

        try {
            val convs = migratedDb.conversationDao().getAllConversationsOnce("uid-mig")
            val msgs = migratedDb.conversationDao().getMessagesOnce("uid-mig", "c1")
            assertEquals(1, convs.size)
            assertEquals(1, msgs.size)

            val sqlite = migratedDb.openHelper.readableDatabase
            val convIndices = mutableSetOf<String>()
            sqlite.query("PRAGMA index_list(`conversations`)").use { c ->
                val nameCol = c.getColumnIndexOrThrow("name")
                while (c.moveToNext()) convIndices += c.getString(nameCol)
            }
            assertTrue(convIndices.contains("index_conversations_ownerUid"))
            assertTrue(convIndices.contains("index_conversations_ownerUid_updatedAt"))

            val msgIndices = mutableSetOf<String>()
            sqlite.query("PRAGMA index_list(`messages`)").use { c ->
                val nameCol = c.getColumnIndexOrThrow("name")
                while (c.moveToNext()) msgIndices += c.getString(nameCol)
            }
            assertTrue(msgIndices.contains("index_messages_conversationId"))
            assertTrue(msgIndices.contains("index_messages_ownerUid"))
            assertTrue(msgIndices.contains("index_messages_conversationId_ownerUid_timestamp"))
            assertTrue(msgIndices.contains("index_messages_ownerUid_timestamp"))
        } finally {
            migratedDb.close()
        }
    }

    @Test
    fun `H3 MobSplashScreen removes itself from composition when hidden`() {
        val visibleState = mutableStateOf(true)
        composeTestRule.setContent {
            MobTheme {
                MobSplashScreen(
                    visible = visibleState.value,
                    onFinished = { visibleState.value = false }
                )
            }
        }

        composeTestRule.onNodeWithTag("mob_splash_screen").assertIsDisplayed()
        composeTestRule.runOnIdle { visibleState.value = false }
        composeTestRule.mainClock.advanceTimeBy(600L)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("mob_splash_screen").assertDoesNotExist()
    }

    @Test
    fun `H4 VoiceCloningOverlay renders isolated recordingElapsedMsFlow timer updates`() {
        val elapsedFlow = MutableStateFlow(0L)
        composeTestRule.setContent {
            MobTheme {
                VoiceCloningOverlay(
                    state = VoiceCloningUiState(isSheetOpen = true, isRecording = true),
                    borderWidth = 1.dp,
                    onNameChange = {},
                    onDescriptionChange = {},
                    onConsentChange = {},
                    onStartRecording = {},
                    onStopRecording = {},
                    onCancelRecording = {},
                    onAudioFileSelected = {},
                    onMicPermissionDenied = {},
                    onPlaySample = {},
                    onStopSamplePlayback = {},
                    onDiscardSample = {},
                    onClearError = {},
                    onSubmit = {},
                    onDismiss = {},
                    recordingElapsedMsFlow = elapsedFlow
                )
            }
        }

        elapsedFlow.value = 5_000L
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Stop Recording (0:05)").performScrollTo().assertIsDisplayed()
    }
}
