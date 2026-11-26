package com.example

import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.example.model.ChatMessage
import com.example.model.DeviceAction
import com.example.model.DeviceActionType
import com.example.model.InteractionMode
import com.example.model.MessageSender
import com.example.services.VoiceOutputState
import com.example.ui.screens.ConversationScreen
import com.example.ui.theme.MobTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase3ConversationUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `ConversationScreen renders typing indicator then progressive streaming bubble then deduplicated final bubble`() {
        val msgId = "mob-stream-1"
        val userMsg = ChatMessage(
            id = "user-1",
            conversationId = "c1",
            sender = MessageSender.USER,
            content = "Guide me",
            timestamp = 1_000L
        )
        val messagesFlow = MutableStateFlow(listOf(userMsg))
        val streamingFlow = MutableStateFlow<ChatMessage?>(null)
        val isSendingFlow = MutableStateFlow(true)

        composeRule.setContent {
            val msgs = messagesFlow.collectAsState().value
            val streaming = streamingFlow.collectAsState().value
            val sending = isSendingFlow.collectAsState().value
            MobTheme {
                ConversationScreen(
                    messages = msgs,
                    streamingMessage = streaming,
                    isSending = sending,
                    isEphemeralSession = false,
                    voiceOutputState = VoiceOutputState(),
                    errorMessage = null,
                    hasRetryablePrompt = false,
                    highContrastBorders = false,
                    onRepeatOrSpeakClick = { _, _ -> },
                    onStopSpeakingClick = {},
                    onDismissVoiceNotice = {},
                    onExecuteDeviceAction = {},
                    onStartVoice = {},
                    onContinueByVoice = {},
                    onNewChat = {},
                    onRetry = {},
                    onDismissError = {},
                    onGoHome = {}
                )
            }
        }

        // 1. Before first reply token arrives, typing indicator shows
        composeRule.onNodeWithTag("mob_typing_indicator").assertIsDisplayed()
        composeRule.onAllNodesWithTag("streaming_mob_message_bubble").assertCountEquals(0)

        // 2. Partial reply arrives -> single streaming bubble replaces typing indicator, no action/repeat yet
        streamingFlow.value = ChatMessage(
            id = msgId,
            conversationId = "c1",
            sender = MessageSender.MOB,
            content = "Step 1: Breathe slowly",
            timestamp = 1_100L
        )
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("mob_typing_indicator").assertCountEquals(0)
        composeRule.onNodeWithTag("streaming_mob_message_bubble").assertIsDisplayed()
        composeRule.onNodeWithText("Step 1: Breathe slowly").assertIsDisplayed()
        composeRule.onAllNodesWithTag("device_action_button").assertCountEquals(0)
        composeRule.onAllNodesWithTag("repeat_message_button_$msgId").assertCountEquals(0)

        // 3. Final message persists while streamingMessage hasn't cleared yet -> deduplicated to ONE bubble
        val finalMsg = ChatMessage(
            id = msgId,
            conversationId = "c1",
            sender = MessageSender.MOB,
            content = "Step 1: Breathe slowly and relax.",
            mode = InteractionMode.COMMAND,
            action = DeviceAction(DeviceActionType.OPEN_MAPS, "Open Maps", "park"),
            timestamp = 1_200L
        )
        messagesFlow.value = listOf(userMsg, finalMsg)
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("streaming_mob_message_bubble").assertCountEquals(0)
        composeRule.onAllNodesWithTag("mob_message_bubble").assertCountEquals(1)
        composeRule.onNodeWithTag("device_action_button").assertIsDisplayed()
        composeRule.onNodeWithTag("repeat_message_button_$msgId").assertIsDisplayed()

        // 4. Streaming cleared cleanly
        streamingFlow.value = null
        isSendingFlow.value = false
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("mob_message_bubble").assertCountEquals(1)
    }
}
