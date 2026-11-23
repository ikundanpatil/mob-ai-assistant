package com.example.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.backup.PureJsonCodec
import com.example.data.security.DecryptResult
import com.example.data.security.LocalCryptoManager
import com.example.model.InteractionMode
import com.example.model.MobLanguage
import com.example.model.SpeechRateOption
import com.example.model.SttProviderMode
import com.example.model.TextScaleOption
import com.example.model.TtsProviderMode
import com.example.model.UserPreferences
import com.example.model.VoiceProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.MessageDigest

private val Context.mobDataStore: DataStore<Preferences> by preferencesDataStore(name = "mob_prefs")

interface PreferencesStore {
    val preferencesFlow: Flow<UserPreferences>
    suspend fun setUserName(name: String)
    suspend fun setPreferredMode(mode: InteractionMode)
    suspend fun setTtsEnabled(enabled: Boolean)
    suspend fun setSttProvider(provider: SttProviderMode)
    suspend fun setTtsProvider(provider: TtsProviderMode)
    suspend fun setSpeechRate(rate: SpeechRateOption)
    suspend fun setVoiceGatewayUrl(url: String)
    suspend fun setLanguage(language: MobLanguage)
    suspend fun setNotificationsEnabled(enabled: Boolean)
    suspend fun setTextScale(scale: TextScaleOption)
    suspend fun setHighContrastBorders(enabled: Boolean)
    suspend fun setHapticsEnabled(enabled: Boolean)
    suspend fun setSaveHistoryLocally(enabled: Boolean)

    // Per-user isolated personal voice selection & cloned profiles (keyed by Firebase UID)
    val customVoicesFlow: Flow<List<VoiceProfile>>
    suspend fun setActiveVoiceUser(uid: String?)
    suspend fun setSelectedVoice(voiceId: String, voiceName: String)
    suspend fun clearSelectedVoice()
    suspend fun saveCustomVoiceProfile(voice: VoiceProfile)
    suspend fun removeCustomVoiceProfile(voiceId: String)

    // Privacy & Cloud Consent
    suspend fun setCloudAiConsent(enabled: Boolean)
    suspend fun setCloudVoiceConsent(enabled: Boolean)

    // Optional Google Drive Backup Metadata & Recovery State
    suspend fun setGoogleDriveConnection(connected: Boolean, accountEmail: String)
    suspend fun setAutoBackupEnabled(enabled: Boolean)
    suspend fun updateBackupStatus(timestampMs: Long, sizeBytes: Long, statusMessage: String)
    suspend fun setHasRecoveryCredential(configured: Boolean)
    suspend fun saveWrappedRecoveryBundle(wrappedBundleJson: String)
    suspend fun readWrappedRecoveryBundle(): String?
    suspend fun clearWrappedRecoveryBundle()
    suspend fun applyRestoredPreferences(restored: UserPreferences)
}

class UserPreferencesRepository(
    private val context: Context,
    private val cryptoManager: LocalCryptoManager = LocalCryptoManager()
) : PreferencesStore {

    private val activeVoiceUidFlow = MutableStateFlow<String?>(null)

    private object Keys {
        val USER_NAME = stringPreferencesKey("user_name")
        val PREFERRED_MODE = stringPreferencesKey("preferred_mode")
        val TTS_ENABLED = booleanPreferencesKey("tts_enabled")
        val STT_PROVIDER = stringPreferencesKey("stt_provider")
        val TTS_PROVIDER = stringPreferencesKey("tts_provider")
        val SPEECH_RATE = stringPreferencesKey("speech_rate")
        val VOICE_GATEWAY_URL = stringPreferencesKey("voice_gateway_url")
        val LANGUAGE = stringPreferencesKey("language")
        val NOTIFICATIONS_ENABLED = booleanPreferencesKey("notifications_enabled")
        val TEXT_SCALE = stringPreferencesKey("text_scale")
        val HIGH_CONTRAST_BORDERS = booleanPreferencesKey("high_contrast_borders")
        val HAPTICS_ENABLED = booleanPreferencesKey("haptics_enabled")
        val SAVE_HISTORY_LOCALLY = booleanPreferencesKey("save_history_locally")

        val CLOUD_AI_CONSENT = booleanPreferencesKey("cloud_ai_consent")
        val CLOUD_VOICE_CONSENT = booleanPreferencesKey("cloud_voice_consent")
        val GOOGLE_DRIVE_CONNECTED = booleanPreferencesKey("google_drive_connected")
        val GOOGLE_DRIVE_ACCOUNT_EMAIL = stringPreferencesKey("google_drive_account_email")
        val AUTO_BACKUP_ENABLED = booleanPreferencesKey("auto_backup_enabled")
        val LAST_BACKUP_TIMESTAMP_MS = longPreferencesKey("last_backup_timestamp_ms")
        val LAST_BACKUP_SIZE_BYTES = longPreferencesKey("last_backup_size_bytes")
        val LAST_BACKUP_STATUS = stringPreferencesKey("last_backup_status")
        val HAS_RECOVERY_CREDENTIAL = booleanPreferencesKey("has_recovery_credential")
        val WRAPPED_RECOVERY_BUNDLE = stringPreferencesKey("wrapped_recovery_bundle")

        fun userVoicePrefsKey(uid: String): Preferences.Key<String> {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("mob_voice_v1:$uid".toByteArray(Charsets.UTF_8))
                .take(16)
                .joinToString("") { "%02x".format(it) }
            return stringPreferencesKey("voice_user_$digest")
        }
    }

    private data class UserVoiceProfilePref(
        val voiceId: String = "",
        val voiceName: String = "",
        val ttsProvider: TtsProviderMode? = null,
        val customVoices: List<VoiceProfile> = emptyList()
    )

    override val customVoicesFlow: Flow<List<VoiceProfile>> = combine(
        context.mobDataStore.data,
        activeVoiceUidFlow
    ) { prefs, activeUid ->
        if (activeUid.isNullOrBlank()) {
            emptyList()
        } else {
            readUserVoicePrefs(prefs[Keys.userVoicePrefsKey(activeUid)]).customVoices
        }
    }

    override val preferencesFlow: Flow<UserPreferences> = combine(
        context.mobDataStore.data,
        activeVoiceUidFlow
    ) { prefs, activeUid ->
        val baseTtsProvider = prefs[Keys.TTS_PROVIDER]
            ?.let { runCatching { TtsProviderMode.valueOf(it) }.getOrNull() }
            ?: TtsProviderMode.ELEVENLABS

        val userVoice = if (activeUid.isNullOrBlank()) {
            UserVoiceProfilePref()
        } else {
            readUserVoicePrefs(prefs[Keys.userVoicePrefsKey(activeUid)])
        }

        UserPreferences(
            userName = decryptOptionalPref(prefs[Keys.USER_NAME]),
            preferredMode = prefs[Keys.PREFERRED_MODE]
                ?.let { runCatching { InteractionMode.valueOf(it) }.getOrNull() }
                ?: InteractionMode.AUTO,
            ttsEnabled = prefs[Keys.TTS_ENABLED] ?: true,
            sttProvider = prefs[Keys.STT_PROVIDER]
                ?.let { runCatching { SttProviderMode.valueOf(it) }.getOrNull() }
                ?: SttProviderMode.AUTO,
            ttsProvider = userVoice.ttsProvider ?: baseTtsProvider,
            speechRate = prefs[Keys.SPEECH_RATE]
                ?.let { runCatching { SpeechRateOption.valueOf(it) }.getOrNull() }
                ?: SpeechRateOption.NORMAL,
            voiceGatewayUrl = decryptOptionalPref(prefs[Keys.VOICE_GATEWAY_URL]),
            selectedVoiceId = userVoice.voiceId,
            selectedVoiceName = userVoice.voiceName,
            language = prefs[Keys.LANGUAGE]
                ?.let { runCatching { MobLanguage.valueOf(it) }.getOrNull() }
                ?: MobLanguage.ENGLISH,
            notificationsEnabled = prefs[Keys.NOTIFICATIONS_ENABLED] ?: true,
            textScale = prefs[Keys.TEXT_SCALE]
                ?.let { runCatching { TextScaleOption.valueOf(it) }.getOrNull() }
                ?: TextScaleOption.STANDARD,
            highContrastBorders = prefs[Keys.HIGH_CONTRAST_BORDERS] ?: false,
            hapticsEnabled = prefs[Keys.HAPTICS_ENABLED] ?: true,
            saveHistoryLocally = prefs[Keys.SAVE_HISTORY_LOCALLY] ?: true,
            cloudAiConsent = prefs[Keys.CLOUD_AI_CONSENT] ?: true,
            cloudVoiceConsent = prefs[Keys.CLOUD_VOICE_CONSENT] ?: false,
            googleDriveConnected = prefs[Keys.GOOGLE_DRIVE_CONNECTED] ?: false,
            googleDriveAccountEmail = decryptOptionalPref(prefs[Keys.GOOGLE_DRIVE_ACCOUNT_EMAIL]),
            autoBackupEnabled = prefs[Keys.AUTO_BACKUP_ENABLED] ?: false,
            lastBackupTimestampMs = prefs[Keys.LAST_BACKUP_TIMESTAMP_MS] ?: 0L,
            lastBackupSizeBytes = prefs[Keys.LAST_BACKUP_SIZE_BYTES] ?: 0L,
            lastBackupStatus = prefs[Keys.LAST_BACKUP_STATUS].orEmpty(),
            hasRecoveryCredential = prefs[Keys.HAS_RECOVERY_CREDENTIAL] ?: false
        )
    }

    override suspend fun setActiveVoiceUser(uid: String?) {
        activeVoiceUidFlow.value = uid?.trim()?.takeIf { it.isNotEmpty() }
    }

    override suspend fun setSelectedVoice(voiceId: String, voiceName: String) {
        val uid = activeVoiceUidFlow.value ?: return
        val cleanId = voiceId.trim().take(128)
        val cleanName = voiceName.trim().take(80)
        if (cleanId.isEmpty()) {
            clearSelectedVoice()
            return
        }
        val key = Keys.userVoicePrefsKey(uid)
        context.mobDataStore.edit { prefs ->
            val existing = readUserVoicePrefs(prefs[key])
            val payload = encodeUserVoicePrefs(
                existing.copy(
                    voiceId = cleanId,
                    voiceName = cleanName,
                    ttsProvider = TtsProviderMode.ELEVENLABS
                )
            )
            prefs[key] = cryptoManager.encrypt(payload)
        }
    }

    override suspend fun clearSelectedVoice() {
        val uid = activeVoiceUidFlow.value ?: return
        val key = Keys.userVoicePrefsKey(uid)
        context.mobDataStore.edit { prefs ->
            val existing = readUserVoicePrefs(prefs[key])
            val payload = encodeUserVoicePrefs(
                existing.copy(
                    voiceId = "",
                    voiceName = "",
                    ttsProvider = TtsProviderMode.ANDROID_NATIVE
                )
            )
            prefs[key] = cryptoManager.encrypt(payload)
        }
    }

    override suspend fun saveCustomVoiceProfile(voice: VoiceProfile) {
        val uid = activeVoiceUidFlow.value ?: return
        val cleanId = voice.voiceId.trim().take(128)
        val cleanName = voice.name.trim().take(80)
        if (cleanId.isEmpty() || cleanName.isEmpty()) return

        val normalized = voice.copy(
            voiceId = cleanId,
            name = cleanName,
            category = voice.category.trim().ifBlank { "cloned" }.take(40),
            description = voice.description.trim().take(240),
            previewUrl = voice.previewUrl.trim().take(400),
            isCustom = true,
            ownerUid = uid
        )

        val key = Keys.userVoicePrefsKey(uid)
        context.mobDataStore.edit { prefs ->
            val existing = readUserVoicePrefs(prefs[key])
            val updatedList = listOf(normalized) + existing.customVoices.filterNot { it.voiceId == cleanId }
            val updated = existing.copy(customVoices = updatedList)
            prefs[key] = cryptoManager.encrypt(encodeUserVoicePrefs(updated))
        }
    }

    override suspend fun removeCustomVoiceProfile(voiceId: String) {
        val uid = activeVoiceUidFlow.value ?: return
        val cleanId = voiceId.trim()
        if (cleanId.isEmpty()) return

        val key = Keys.userVoicePrefsKey(uid)
        context.mobDataStore.edit { prefs ->
            val existing = readUserVoicePrefs(prefs[key])
            val remainingCustom = existing.customVoices.filterNot { it.voiceId == cleanId }
            val clearedSelection = existing.voiceId == cleanId
            val updated = existing.copy(
                voiceId = if (clearedSelection) "" else existing.voiceId,
                voiceName = if (clearedSelection) "" else existing.voiceName,
                ttsProvider = if (clearedSelection) TtsProviderMode.ANDROID_NATIVE else existing.ttsProvider,
                customVoices = remainingCustom
            )
            prefs[key] = cryptoManager.encrypt(encodeUserVoicePrefs(updated))
        }
    }

    override suspend fun setUserName(name: String) {
        val clean = name.trim().take(40)
        context.mobDataStore.edit {
            if (clean.isEmpty()) it.remove(Keys.USER_NAME)
            else it[Keys.USER_NAME] = cryptoManager.encrypt(clean)
        }
    }

    override suspend fun setPreferredMode(mode: InteractionMode) {
        context.mobDataStore.edit { it[Keys.PREFERRED_MODE] = mode.name }
    }

    override suspend fun setTtsEnabled(enabled: Boolean) {
        context.mobDataStore.edit { it[Keys.TTS_ENABLED] = enabled }
    }

    override suspend fun setSttProvider(provider: SttProviderMode) {
        context.mobDataStore.edit { it[Keys.STT_PROVIDER] = provider.name }
    }

    override suspend fun setTtsProvider(provider: TtsProviderMode) {
        val uid = activeVoiceUidFlow.value
        context.mobDataStore.edit { prefs ->
            if (uid.isNullOrBlank()) {
                prefs[Keys.TTS_PROVIDER] = provider.name
            } else {
                val key = Keys.userVoicePrefsKey(uid)
                val existing = readUserVoicePrefs(prefs[key])
                val updated = existing.copy(ttsProvider = provider)
                prefs[key] = cryptoManager.encrypt(encodeUserVoicePrefs(updated))
            }
        }
    }

    override suspend fun setSpeechRate(rate: SpeechRateOption) {
        context.mobDataStore.edit { it[Keys.SPEECH_RATE] = rate.name }
    }

    override suspend fun setVoiceGatewayUrl(url: String) {
        val clean = url.trim().take(200)
        context.mobDataStore.edit {
            if (clean.isEmpty()) it.remove(Keys.VOICE_GATEWAY_URL)
            else it[Keys.VOICE_GATEWAY_URL] = cryptoManager.encrypt(clean)
        }
    }

    override suspend fun setLanguage(language: MobLanguage) {
        context.mobDataStore.edit { it[Keys.LANGUAGE] = language.name }
    }

    override suspend fun setNotificationsEnabled(enabled: Boolean) {
        context.mobDataStore.edit { it[Keys.NOTIFICATIONS_ENABLED] = enabled }
    }

    override suspend fun setTextScale(scale: TextScaleOption) {
        context.mobDataStore.edit { it[Keys.TEXT_SCALE] = scale.name }
    }

    override suspend fun setHighContrastBorders(enabled: Boolean) {
        context.mobDataStore.edit { it[Keys.HIGH_CONTRAST_BORDERS] = enabled }
    }

    override suspend fun setHapticsEnabled(enabled: Boolean) {
        context.mobDataStore.edit { it[Keys.HAPTICS_ENABLED] = enabled }
    }

    override suspend fun setSaveHistoryLocally(enabled: Boolean) {
        context.mobDataStore.edit { it[Keys.SAVE_HISTORY_LOCALLY] = enabled }
    }

    override suspend fun setCloudAiConsent(enabled: Boolean) {
        context.mobDataStore.edit { it[Keys.CLOUD_AI_CONSENT] = enabled }
    }

    override suspend fun setCloudVoiceConsent(enabled: Boolean) {
        context.mobDataStore.edit { it[Keys.CLOUD_VOICE_CONSENT] = enabled }
    }

    override suspend fun setGoogleDriveConnection(connected: Boolean, accountEmail: String) {
        val cleanEmail = accountEmail.trim().take(120)
        context.mobDataStore.edit { prefs ->
            prefs[Keys.GOOGLE_DRIVE_CONNECTED] = connected
            if (!connected || cleanEmail.isEmpty()) {
                prefs.remove(Keys.GOOGLE_DRIVE_ACCOUNT_EMAIL)
            } else {
                prefs[Keys.GOOGLE_DRIVE_ACCOUNT_EMAIL] = cryptoManager.encrypt(cleanEmail)
            }
            if (!connected) {
                prefs[Keys.AUTO_BACKUP_ENABLED] = false
            }
        }
    }

    override suspend fun setAutoBackupEnabled(enabled: Boolean) {
        context.mobDataStore.edit { it[Keys.AUTO_BACKUP_ENABLED] = enabled }
    }

    override suspend fun updateBackupStatus(
        timestampMs: Long,
        sizeBytes: Long,
        statusMessage: String
    ) {
        context.mobDataStore.edit {
            it[Keys.LAST_BACKUP_TIMESTAMP_MS] = timestampMs
            it[Keys.LAST_BACKUP_SIZE_BYTES] = sizeBytes
            it[Keys.LAST_BACKUP_STATUS] = statusMessage.take(160)
        }
    }

    override suspend fun setHasRecoveryCredential(configured: Boolean) {
        context.mobDataStore.edit { it[Keys.HAS_RECOVERY_CREDENTIAL] = configured }
    }

    override suspend fun saveWrappedRecoveryBundle(wrappedBundleJson: String) {
        context.mobDataStore.edit {
            it[Keys.WRAPPED_RECOVERY_BUNDLE] = cryptoManager.encrypt(wrappedBundleJson)
            it[Keys.HAS_RECOVERY_CREDENTIAL] = true
        }
    }

    override suspend fun readWrappedRecoveryBundle(): String? {
        val prefs = context.mobDataStore.data.first()
        val stored = prefs[Keys.WRAPPED_RECOVERY_BUNDLE] ?: return null
        return when (val res = cryptoManager.decrypt(stored)) {
            is DecryptResult.Plaintext -> res.value
            is DecryptResult.PlaintextLegacy -> res.value
            DecryptResult.KeyInvalidated,
            DecryptResult.TagMismatchOrCorrupted -> null
        }
    }

    override suspend fun clearWrappedRecoveryBundle() {
        context.mobDataStore.edit {
            it.remove(Keys.WRAPPED_RECOVERY_BUNDLE)
            it[Keys.HAS_RECOVERY_CREDENTIAL] = false
            it[Keys.AUTO_BACKUP_ENABLED] = false
        }
    }

    override suspend fun applyRestoredPreferences(restored: UserPreferences) {
        context.mobDataStore.edit { prefs ->
            val cleanName = restored.userName.trim().take(40)
            if (cleanName.isEmpty()) prefs.remove(Keys.USER_NAME)
            else prefs[Keys.USER_NAME] = cryptoManager.encrypt(cleanName)

            prefs[Keys.PREFERRED_MODE] = restored.preferredMode.name
            prefs[Keys.TTS_ENABLED] = restored.ttsEnabled
            prefs[Keys.STT_PROVIDER] = restored.sttProvider.name
            prefs[Keys.TTS_PROVIDER] = restored.ttsProvider.name
            prefs[Keys.SPEECH_RATE] = restored.speechRate.name
            prefs[Keys.LANGUAGE] = restored.language.name
            prefs[Keys.NOTIFICATIONS_ENABLED] = restored.notificationsEnabled
            prefs[Keys.TEXT_SCALE] = restored.textScale.name
            prefs[Keys.HIGH_CONTRAST_BORDERS] = restored.highContrastBorders
            prefs[Keys.HAPTICS_ENABLED] = restored.hapticsEnabled
            prefs[Keys.SAVE_HISTORY_LOCALLY] = restored.saveHistoryLocally
            prefs[Keys.CLOUD_AI_CONSENT] = restored.cloudAiConsent
            prefs[Keys.CLOUD_VOICE_CONSENT] = restored.cloudVoiceConsent
            // Deliberately do NOT overwrite voiceGatewayUrl (device-specific endpoint),
            // googleDriveConnected/Email, autoBackupEnabled, or recovery keys from backup.
        }
    }

    private fun readUserVoicePrefs(rawEncrypted: String?): UserVoiceProfilePref {
        val json = decryptOptionalPref(rawEncrypted)
        if (json.isBlank()) return UserVoiceProfilePref()
        val parsed = runCatching { PureJsonCodec.parse(json) }.getOrNull() as? Map<*, *>
            ?: return UserVoiceProfilePref()
        val voiceId = (parsed["voiceId"] as? String)?.trim().orEmpty()
        val voiceName = (parsed["voiceName"] as? String)?.trim().orEmpty()
        val provider = (parsed["ttsProvider"] as? String)
            ?.let { runCatching { TtsProviderMode.valueOf(it) }.getOrNull() }
        val customList = (parsed["customVoices"] as? List<*>)?.mapNotNull { item ->
            val obj = item as? Map<*, *> ?: return@mapNotNull null
            val cId = (obj["voiceId"] as? String)?.trim().orEmpty()
            val cName = (obj["name"] as? String)?.trim().orEmpty()
            if (cId.isEmpty() || cName.isEmpty()) return@mapNotNull null
            VoiceProfile(
                voiceId = cId,
                name = cName,
                category = (obj["category"] as? String)?.trim().orEmpty().ifBlank { "cloned" },
                description = (obj["description"] as? String)?.trim().orEmpty(),
                previewUrl = (obj["previewUrl"] as? String)?.trim().orEmpty(),
                isCustom = true,
                ownerUid = (obj["ownerUid"] as? String)?.trim().orEmpty()
            )
        }.orEmpty()
        return UserVoiceProfilePref(
            voiceId = voiceId,
            voiceName = voiceName,
            ttsProvider = provider,
            customVoices = customList
        )
    }

    private fun encodeUserVoicePrefs(pref: UserVoiceProfilePref): String = buildString {
        append("""{"voiceId":""")
        appendJsonString(pref.voiceId)
        append(""","voiceName":""")
        appendJsonString(pref.voiceName)
        if (pref.ttsProvider != null) {
            append(""","ttsProvider":""")
            appendJsonString(pref.ttsProvider.name)
        }
        if (pref.customVoices.isNotEmpty()) {
            append(""","customVoices":[""")
            pref.customVoices.forEachIndexed { index, voice ->
                if (index > 0) append(',')
                append("""{"voiceId":""")
                appendJsonString(voice.voiceId)
                append(""","name":""")
                appendJsonString(voice.name)
                append(""","category":""")
                appendJsonString(voice.category)
                append(""","description":""")
                appendJsonString(voice.description)
                append(""","previewUrl":""")
                appendJsonString(voice.previewUrl)
                append(""","isCustom":true,"ownerUid":""")
                appendJsonString(voice.ownerUid)
                append('}')
            }
            append(']')
        }
        append('}')
    }

    private fun StringBuilder.appendJsonString(value: String) {
        append('"')
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) {
                    append("\\u%04x".format(ch.code))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }

    private fun decryptOptionalPref(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        return when (val res = cryptoManager.decrypt(raw)) {
            is DecryptResult.Plaintext -> res.value
            is DecryptResult.PlaintextLegacy -> res.value
            DecryptResult.KeyInvalidated,
            DecryptResult.TagMismatchOrCorrupted -> ""
        }
    }
}
