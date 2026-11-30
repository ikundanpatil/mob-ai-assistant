package com.example.services

import com.example.model.SttProviderMode
import com.example.model.TtsProviderMode
import com.example.model.UserPreferences

enum class ProcessingDomain(
    val isLocalOnly: Boolean,
    val providerName: String
) {
    LOCAL_ROOM(isLocalOnly = true, providerName = "On-device Room (AES-256-GCM encrypted)"),
    LOCAL_PREFERENCES(isLocalOnly = true, providerName = "On-device DataStore"),
    LOCAL_ANDROID_STT(isLocalOnly = true, providerName = "Android SpeechRecognizer"),
    LOCAL_ANDROID_TTS(isLocalOnly = true, providerName = "Android TextToSpeech"),
    CLOUD_AI_BACKEND(isLocalOnly = false, providerName = "MOB Cloud AI Backend (FastAPI / NVIDIA)"),
    CLOUD_VOICE_GATEWAY_STT(isLocalOnly = false, providerName = "ElevenLabs via Voice Gateway"),
    CLOUD_VOICE_GATEWAY_TTS(isLocalOnly = false, providerName = "ElevenLabs / Fish Audio via Voice Gateway"),
    CLOUD_GOOGLE_DRIVE(isLocalOnly = false, providerName = "Google Drive appDataFolder (Encrypted)")
}

sealed interface OutboundDecision {
    data class Allow(val domain: ProcessingDomain, val dataDescription: String) : OutboundDecision
    data class BlockUseLocal(
        val domain: ProcessingDomain,
        val localAlternative: ProcessingDomain,
        val reason: String
    ) : OutboundDecision
}

/**
 * Centralized consent & disclosure boundary enforcing MOB's local-first privacy rules
 * before any prompt, transcript, voice audio, or encrypted backup leaves the device.
 */
object NetworkPrivacyBoundary {

    fun evaluateCloudAi(preferences: UserPreferences): OutboundDecision {
        return if (preferences.cloudAiConsent) {
            OutboundDecision.Allow(
                domain = ProcessingDomain.CLOUD_AI_BACKEND,
                dataDescription = "Current prompt and recent thread context sent to your MOB FastAPI Cloud AI backend."
            )
        } else {
            OutboundDecision.BlockUseLocal(
                domain = ProcessingDomain.CLOUD_AI_BACKEND,
                localAlternative = ProcessingDomain.LOCAL_ROOM,
                reason = "Cloud AI consent is disabled in Privacy settings."
            )
        }
    }

    fun evaluateCloudStt(
        preferences: UserPreferences,
        gatewayValidator: (String) -> Boolean
    ): OutboundDecision {
        if (!preferences.cloudVoiceConsent) {
            return OutboundDecision.BlockUseLocal(
                domain = ProcessingDomain.CLOUD_VOICE_GATEWAY_STT,
                localAlternative = ProcessingDomain.LOCAL_ANDROID_STT,
                reason = "Voice Provider consent is disabled in Privacy settings."
            )
        }
        if (preferences.sttProvider != SttProviderMode.AUTO) {
            return OutboundDecision.BlockUseLocal(
                domain = ProcessingDomain.CLOUD_VOICE_GATEWAY_STT,
                localAlternative = ProcessingDomain.LOCAL_ANDROID_STT,
                reason = "On-device Android SpeechRecognizer is selected."
            )
        }
        val cleanUrl = preferences.voiceGatewayUrl.trim()
        if (cleanUrl.isEmpty() || !gatewayValidator(cleanUrl)) {
            return OutboundDecision.BlockUseLocal(
                domain = ProcessingDomain.CLOUD_VOICE_GATEWAY_STT,
                localAlternative = ProcessingDomain.LOCAL_ANDROID_STT,
                reason = "HTTPS Voice Gateway URL is not configured."
            )
        }
        return OutboundDecision.Allow(
            domain = ProcessingDomain.CLOUD_VOICE_GATEWAY_STT,
            dataDescription = "Live microphone PCM audio streamed to ElevenLabs via Voice Gateway."
        )
    }

    fun evaluateCloudTts(
        preferences: UserPreferences,
        gatewayValidator: (String) -> Boolean
    ): OutboundDecision {
        if (!preferences.cloudVoiceConsent) {
            return OutboundDecision.BlockUseLocal(
                domain = ProcessingDomain.CLOUD_VOICE_GATEWAY_TTS,
                localAlternative = ProcessingDomain.LOCAL_ANDROID_TTS,
                reason = "Voice Provider consent is disabled in Privacy settings."
            )
        }
        if (preferences.ttsProvider == TtsProviderMode.ANDROID_NATIVE) {
            return OutboundDecision.BlockUseLocal(
                domain = ProcessingDomain.CLOUD_VOICE_GATEWAY_TTS,
                localAlternative = ProcessingDomain.LOCAL_ANDROID_TTS,
                reason = "On-device Android TextToSpeech is selected."
            )
        }
        val cleanUrl = preferences.voiceGatewayUrl.trim()
        if (cleanUrl.isEmpty() || !gatewayValidator(cleanUrl)) {
            return OutboundDecision.BlockUseLocal(
                domain = ProcessingDomain.CLOUD_VOICE_GATEWAY_TTS,
                localAlternative = ProcessingDomain.LOCAL_ANDROID_TTS,
                reason = "HTTPS Voice Gateway URL is not configured."
            )
        }
        return OutboundDecision.Allow(
            domain = ProcessingDomain.CLOUD_VOICE_GATEWAY_TTS,
            dataDescription = "Assistant response text sent to ${preferences.ttsProvider.label} via Voice Gateway."
        )
    }

    fun evaluateDriveBackup(preferences: UserPreferences): OutboundDecision {
        if (!preferences.googleDriveConnected) {
            return OutboundDecision.BlockUseLocal(
                domain = ProcessingDomain.CLOUD_GOOGLE_DRIVE,
                localAlternative = ProcessingDomain.LOCAL_ROOM,
                reason = "Google Drive is not connected."
            )
        }
        if (!preferences.hasRecoveryCredential) {
            return OutboundDecision.BlockUseLocal(
                domain = ProcessingDomain.CLOUD_GOOGLE_DRIVE,
                localAlternative = ProcessingDomain.LOCAL_ROOM,
                reason = "Recovery credential must be set before encrypting a cloud backup."
            )
        }
        return OutboundDecision.Allow(
            domain = ProcessingDomain.CLOUD_GOOGLE_DRIVE,
            dataDescription = "Client-side AES-256-GCM encrypted backup uploaded to Drive appDataFolder."
        )
    }

    fun effectiveSttProvider(preferences: UserPreferences): SttProviderMode =
        if (preferences.cloudVoiceConsent) preferences.sttProvider else SttProviderMode.ANDROID_NATIVE

    fun effectiveTtsProvider(preferences: UserPreferences): TtsProviderMode =
        if (preferences.cloudVoiceConsent) preferences.ttsProvider else TtsProviderMode.ANDROID_NATIVE
}
