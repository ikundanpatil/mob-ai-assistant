package com.example.model

enum class FloatingListeningMode {
    TAP_TO_TALK,
    WAKE_PHRASE,
    CONTINUOUS
}

enum class FloatingAssistantPhase {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING,
    ERROR
}

enum class FloatingAudioDeviceKind {
    PHONE_MIC,
    BLUETOOTH,
    WIRED_HEADSET,
    USB,
    OTHER
}

data class AudioInputDeviceOption(
    val deviceId: Int?,
    val title: String,
    val subtitle: String,
    val kind: FloatingAudioDeviceKind,
    val isAvailable: Boolean = true
)

data class FloatingAssistantUiState(
    val isDismissed: Boolean = false,
    val isExpanded: Boolean = false,
    val isSettingsOpen: Boolean = false,
    val isMicPickerOpen: Boolean = false,
    val isVoicePickerOpen: Boolean = false,
    val isMicMuted: Boolean = false,
    val listeningMode: FloatingListeningMode = FloatingListeningMode.TAP_TO_TALK,
    val selectedInputDeviceId: Int? = null,
    val availableInputDevices: List<AudioInputDeviceOption> = listOf(
        AudioInputDeviceOption(
            deviceId = null,
            title = "Phone microphone",
            subtitle = "Built-in · Default",
            kind = FloatingAudioDeviceKind.PHONE_MIC
        )
    ),
    val lastSpokenQuery: String = "",
    val floatingSessionActive: Boolean = false
)
