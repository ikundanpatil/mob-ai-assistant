package com.example.model

import androidx.annotation.StringRes
import com.example.R

enum class MobDestination(
    val route: String,
    val label: String,
    @StringRes val labelRes: Int
) {
    HOME("home", "Home", R.string.nav_home),
    CONVERSATION("conversation", "Chat", R.string.nav_chat),
    PROFILE("profile", "Profile", R.string.nav_profile),
    HISTORY("history", "History", R.string.nav_history);

    companion object {
        val bottomTabs: List<MobDestination> = listOf(HOME, CONVERSATION, PROFILE)
    }
}

enum class InteractionOverlayState {
    NONE,
    LISTENING,
    THINKING
}

enum class InteractionMode(
    val label: String,
    val subtitle: String,
    @StringRes val labelRes: Int,
    @StringRes val subtitleRes: Int
) {
    AUTO(
        "Auto",
        "Automatically switches between Commands & Conversation",
        R.string.mode_auto_label,
        R.string.mode_auto_subtitle
    ),
    COMMAND(
        "Command",
        "Prioritizes direct phone actions like calls and alarms",
        R.string.mode_command_label,
        R.string.mode_command_subtitle
    ),
    CONVERSATION(
        "Conversation",
        "Calm step-by-step guidance and natural Q&A",
        R.string.mode_conversation_label,
        R.string.mode_conversation_subtitle
    )
}

enum class SttProviderMode(
    val label: String,
    val description: String,
    @StringRes val labelRes: Int,
    @StringRes val descriptionRes: Int
) {
    AUTO(
        "ElevenLabs + Android Fallback",
        "Uses ElevenLabs real-time STT via Voice Gateway when configured; falls back automatically to Android SpeechRecognizer",
        R.string.stt_auto_label,
        R.string.stt_auto_desc
    ),
    ANDROID_NATIVE(
        "Android SpeechRecognizer",
        "Uses on-device Android speech recognition directly",
        R.string.stt_native_label,
        R.string.stt_native_desc
    )
}

enum class TtsProviderMode(
    val label: String,
    val description: String,
    @StringRes val labelRes: Int,
    @StringRes val descriptionRes: Int
) {
    ELEVENLABS(
        "ElevenLabs (Evaluation)",
        "Streams neural voice from Voice Gateway when configured; falls back to Android TextToSpeech",
        R.string.tts_elevenlabs_label,
        R.string.tts_elevenlabs_desc
    ),
    FISH_AUDIO(
        "Fish Audio (Evaluation)",
        "Evaluates Fish Audio synthesis from Voice Gateway when configured; falls back to Android TextToSpeech",
        R.string.tts_fish_label,
        R.string.tts_fish_desc
    ),
    ANDROID_NATIVE(
        "Android TextToSpeech",
        "Uses native device voice synthesis",
        R.string.tts_native_label,
        R.string.tts_native_desc
    )
}

enum class SpeechRateOption(
    val label: String,
    val rate: Float,
    @StringRes val labelRes: Int
) {
    SLOW("Slow", 0.82f, R.string.rate_slow),
    NORMAL("Normal", 0.95f, R.string.rate_normal),
    CRISP("Crisp", 1.08f, R.string.rate_crisp)
}

enum class MobLanguage(
    val label: String,
    val localeTag: String,
    @StringRes val labelRes: Int
) {
    ENGLISH("English", "en-US", R.string.lang_english),
    ENGLISH_IN("English (India)", "en-IN", R.string.lang_english_in),
    HINDI("Hindi", "hi-IN", R.string.lang_hindi),
    MARATHI("Marathi", "mr-IN", R.string.lang_marathi),
    TAMIL("Tamil", "ta-IN", R.string.lang_tamil)
}

enum class TextScaleOption(
    val label: String,
    val factor: Float,
    @StringRes val labelRes: Int
) {
    STANDARD("Standard", 1.0f, R.string.scale_standard),
    LARGE("Large", 1.15f, R.string.scale_large),
    EXTRA_LARGE("Extra Large", 1.3f, R.string.scale_extra_large)
}

enum class MessageSender {
    USER,
    MOB
}

enum class DeviceActionType {
    NONE,
    DIAL_PHONE,
    SET_ALARM,
    CREATE_REMINDER,
    OPEN_MAPS
}

data class DeviceAction(
    val type: DeviceActionType,
    val label: String,
    val payload: String,
    val requiresConfirmation: Boolean = type in setOf(
        DeviceActionType.DIAL_PHONE,
        DeviceActionType.SET_ALARM,
        DeviceActionType.CREATE_REMINDER
    )
)

data class ChatMessage(
    val id: String,
    val conversationId: String,
    val sender: MessageSender,
    val content: String,
    val mode: InteractionMode = InteractionMode.CONVERSATION,
    val action: DeviceAction? = null,
    val timestamp: Long = System.currentTimeMillis()
)

enum class HistoryDateGroup(
    val label: String,
    @StringRes val labelRes: Int
) {
    TODAY("Today", R.string.history_group_today),
    YESTERDAY("Yesterday", R.string.history_group_yesterday),
    EARLIER_THIS_WEEK("Earlier This Week", R.string.history_group_week),
    OLDER("Older", R.string.history_group_older)
}

data class ConversationSummary(
    val id: String,
    val title: String,
    val lastMessagePreview: String = "",
    val createdAt: Long,
    val updatedAt: Long
)

data class VoiceProfile(
    val voiceId: String,
    val name: String,
    val category: String = "",
    val description: String = "",
    val previewUrl: String = "",
    val isCustom: Boolean = false,
    val ownerUid: String = ""
)

data class UserPreferences(
    val userName: String = "",
    val preferredMode: InteractionMode = InteractionMode.AUTO,
    val ttsEnabled: Boolean = true,
    val sttProvider: SttProviderMode = SttProviderMode.AUTO,
    val ttsProvider: TtsProviderMode = TtsProviderMode.ELEVENLABS,
    val speechRate: SpeechRateOption = SpeechRateOption.NORMAL,
    val voiceGatewayUrl: String = "",
    val selectedVoiceId: String = "",
    val selectedVoiceName: String = "",
    val language: MobLanguage = MobLanguage.ENGLISH,
    val notificationsEnabled: Boolean = true,
    val textScale: TextScaleOption = TextScaleOption.STANDARD,
    val highContrastBorders: Boolean = false,
    val hapticsEnabled: Boolean = true,
    val saveHistoryLocally: Boolean = true,
    val cloudAiConsent: Boolean = true,
    val cloudVoiceConsent: Boolean = false,
    val googleDriveConnected: Boolean = false,
    val googleDriveAccountEmail: String = "",
    val autoBackupEnabled: Boolean = false,
    val lastBackupTimestampMs: Long = 0L,
    val lastBackupSizeBytes: Long = 0L,
    val lastBackupStatus: String = "",
    val hasRecoveryCredential: Boolean = false,
    val aiBackendUrl: String = ""
)

data class SuggestedCommand(
    val title: String,
    val prompt: String
)
