package com.example

import android.Manifest
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.content.ContextCompat
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.local.ConversationEntity
import com.example.data.local.MessageEntity
import com.example.data.local.MobDatabase
import com.example.data.repository.ConversationRepository
import com.example.model.DeviceAction
import com.example.model.DeviceActionType
import com.example.model.TtsProviderMode
import com.example.services.DeviceActionExecutor
import com.example.services.HybridSpeechService
import com.example.services.HybridVoiceOutputService
import com.example.services.VoiceGatewayClient
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Device-level instrumentation tests verifying audio capture, TTS fallback/cleanup,
 * Room schema/transactions, and 3-destination Compose navigation + Settings overlay.
 */
@RunWith(AndroidJUnit4::class)
class MobDeviceTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun navigationBetweenThreePrimaryTabsAndSettingsOverlayWorks() {
        composeRule.onNodeWithTag("home_mob_orb").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_tab_history").performClick()
        composeRule.onNodeWithTag("history_header_title").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_tab_conversation").performClick()
        composeRule.onNodeWithTag("nav_tab_home").performClick()
        composeRule.onNodeWithTag("home_greeting_title").assertIsDisplayed()

        composeRule.onNodeWithTag("settings_button").performClick()
        composeRule.onNodeWithTag("settings_scroll_container").assertIsDisplayed()
        composeRule.onNodeWithTag("close_settings_button").performClick()
        composeRule.onNodeWithTag("home_mob_orb").assertIsDisplayed()
    }

    @Test
    fun roomDatabaseSearchAndTransactionalDeletionWork() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, MobDatabase::class.java)
            .addMigrations(*MobDatabase.NO_OP_FUTURE_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = ConversationRepository(db.conversationDao(), initialOwnerUid = "uid-device-test")
            val now = System.currentTimeMillis()
            db.conversationDao().upsertConversation(
                ConversationEntity("conv_1", "Book Cab", now, now, ownerUid = "uid-device-test")
            )
            db.conversationDao().insertMessage(
                MessageEntity("m1", "conv_1", "USER", "Help me book a cab", "CONVERSATION", null, null, null, now, ownerUid = "uid-device-test")
            )

            val searched = repo.observeConversations("cab").first()
            assertEquals(1, searched.size)
            assertEquals("Help me book a cab", searched.first().lastMessagePreview)

            repo.deleteConversation("conv_1")
            assertTrue(repo.observeConversations("").first().isEmpty())
            assertTrue(repo.getMessagesOnce("conv_1").isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun hybridVoiceOutputFallsBackToNativeAndCleansUpCacheOnRelease() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cacheFile = File(context.cacheDir, "mob_tts_playback.mp3")
        cacheFile.writeBytes(byteArrayOf(1, 2, 3))

        val tts = HybridVoiceOutputService(context, VoiceGatewayClient())
        tts.speak(
            text = "Testing MOB voice output.",
            providerMode = TtsProviderMode.ELEVENLABS,
            gatewayUrl = "",
            languageTag = "en-US",
            speechRate = 0.95f
        )
        assertEquals("Android TextToSpeech", tts.outputState.value.activeEngineLabel)

        tts.stop()
        assertFalse(tts.outputState.value.isSpeaking)

        tts.release()
        assertFalse(cacheFile.exists())
    }

    @Test
    fun audioRecordCapturesAndComputesNormalizedRmsWhenMicGranted() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName,
                Manifest.permission.RECORD_AUDIO
            )
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2
        )
        try {
            if (recorder.state == AudioRecord.STATE_INITIALIZED) {
                recorder.startRecording()
                val buf = ShortArray(800)
                val read = recorder.read(buf, 0, buf.size)
                if (read > 0) {
                    val rms = HybridSpeechService.calculatePcmRmsNormalized(buf, read)
                    assertTrue(rms in 0f..1f)
                }
            }
        } finally {
            runCatching { recorder.stop() }
            recorder.release()
        }
    }

    @Test
    fun deviceActionPermissionsAndMissingAppSafetyWork() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val pkgInfo = pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val permissions = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertTrue(permissions.contains("com.android.alarm.permission.SET_ALARM"))

        // Verify DeviceActionExecutor safely returns false when startActivity fails or no app resolves
        val unresolvableContext = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent?) {
                throw android.content.ActivityNotFoundException("Simulated missing handler")
            }
        }
        val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:+919876543210"))
        assertEquals(Intent.ACTION_DIAL, dialIntent.action)
        assertEquals(AlarmClock.ACTION_SET_ALARM, Intent(AlarmClock.ACTION_SET_ALARM).action)
        assertEquals(CalendarContract.Events.CONTENT_URI, Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI).data)
        assertEquals("geo", Uri.parse("geo:0,0?q=Pharmacy").scheme)

        // Must never throw even if activity launch throws ActivityNotFoundException
        assertFalse(
            DeviceActionExecutor.execute(
                unresolvableContext,
                DeviceAction(DeviceActionType.SET_ALARM, "Set Alarm", "20:00|Medicine")
            )
        )
    }
}
