package com.example.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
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
    suspend fun setAiBackendUrl(url: String) {}
    suspend fun setLanguage(language: MobLanguage)
    suspend fun setNotificationsEnabled(enabled: Boolean)
    suspend fun setTextScale(scale: TextScaleOption)
    suspend fun setHighContrastBorders(enabled: Boolean)
    suspend fun setHapticsEnabled(enabled: Boolean)
    suspend fun setSaveHistoryLocally(enabled: Boolean)

    // Per-user isolated account & voice preferences (keyed by Firebase UID)
    val customVoicesFlow: Flow<List<VoiceProfile>>
    suspend fun setActiveUser(uid: String?) {
        setActiveVoiceUser(uid)
    }
    suspend fun setActiveVoiceUser(uid: String?)
    suspend fun clearSignedOutTransientPreferences() {}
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

class UserPreferencesRepository internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val cryptoManager: LocalCryptoManager = LocalCryptoManager(),
    initialUid: String? = null,
    private val cpuDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : PreferencesStore {

    constructor(
        context: Context,
        cryptoManager: LocalCryptoManager = LocalCryptoManager(),
        initialUid: String? = null,
        cpuDispatcher: CoroutineDispatcher = Dispatchers.Default,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ) : this(context.mobDataStore, cryptoManager, initialUid, cpuDispatcher, ioDispatcher)

    private val activeUserUidFlow = MutableStateFlow(normalizeUid(initialUid))

    private class ScopedPreferenceKeys(prefix: String) {
        val userName = stringPreferencesKey("${prefix}user_name")
        val preferredMode = stringPreferencesKey("${prefix}preferred_mode")
        val ttsEnabled = booleanPreferencesKey("${prefix}tts_enabled")
        val sttProvider = stringPreferencesKey("${prefix}stt_provider")
        val ttsProvider = stringPreferencesKey("${prefix}tts_provider")
        val speechRate = stringPreferencesKey("${prefix}speech_rate")
        val voiceGatewayUrl = stringPreferencesKey("${prefix}voice_gateway_url")
        val aiBackendUrl = stringPreferencesKey("${prefix}ai_backend_url")
        val language = stringPreferencesKey("${prefix}language")
        val notificationsEnabled = booleanPreferencesKey("${prefix}notifications_enabled")
        val textScale = stringPreferencesKey("${prefix}text_scale")
        val highContrastBorders = booleanPreferencesKey("${prefix}high_contrast_borders")
        val hapticsEnabled = booleanPreferencesKey("${prefix}haptics_enabled")
        val saveHistoryLocally = booleanPreferencesKey("${prefix}save_history_locally")
        val cloudAiConsent = booleanPreferencesKey("${prefix}cloud_ai_consent")
        val cloudVoiceConsent = booleanPreferencesKey("${prefix}cloud_voice_consent")
        val googleDriveConnected = booleanPreferencesKey("${prefix}google_drive_connected")
        val googleDriveAccountEmail = stringPreferencesKey("${prefix}google_drive_account_email")
        val autoBackupEnabled = booleanPreferencesKey("${prefix}auto_backup_enabled")
        val lastBackupTimestampMs = longPreferencesKey("${prefix}last_backup_timestamp_ms")
        val lastBackupSizeBytes = longPreferencesKey("${prefix}last_backup_size_bytes")
        val lastBackupStatus = stringPreferencesKey("${prefix}last_backup_status")
        val hasRecoveryCredential = booleanPreferencesKey("${prefix}has_recovery_credential")
        val wrappedRecoveryBundle = stringPreferencesKey("${prefix}wrapped_recovery_bundle")

        val allKeys: List<Preferences.Key<*>> = listOf(
            userName,
            preferredMode,
            ttsEnabled,
            sttProvider,
            ttsProvider,
            speechRate,
            voiceGatewayUrl,
            aiBackendUrl,
            language,
            notificationsEnabled,
            textScale,
            highContrastBorders,
            hapticsEnabled,
            saveHistoryLocally,
            cloudAiConsent,
            cloudVoiceConsent,
            googleDriveConnected,
            googleDriveAccountEmail,
            autoBackupEnabled,
            lastBackupTimestampMs,
            lastBackupSizeBytes,
            lastBackupStatus,
            hasRecoveryCredential,
            wrappedRecoveryBundle
        )
    }

    private object Keys {
        val signedOutKeys = ScopedPreferenceKeys("guest_")

        fun accountKeys(uid: String): ScopedPreferenceKeys {
            val digest = sha256HexPrefix("mob_account_v1:$uid")
            return ScopedPreferenceKeys("acct_${digest}_")
        }

        fun userVoicePrefsKey(uid: String): Preferences.Key<String> {
            val digest = sha256HexPrefix("mob_voice_v1:$uid")
            return stringPreferencesKey("voice_user_$digest")
        }

        private fun sha256HexPrefix(input: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(Charsets.UTF_8))
                .take(16)
                .joinToString("") { "%02x".format(it) }
    }

    private data class UserVoiceProfilePref(
        val voiceId: String = "",
        val voiceName: String = "",
        val ttsProvider: TtsProviderMode? = null,
        val customVoices: List<VoiceProfile> = emptyList()
    )

    override val customVoicesFlow: Flow<List<VoiceProfile>> = combine(
        dataStore.data,
        activeUserUidFlow
    ) { prefs, activeUid ->
        if (activeUid.isNullOrBlank()) {
            emptyList()
        } else {
            readUserVoicePrefs(
                rawEncrypted = prefs[Keys.userVoicePrefsKey(activeUid)],
                expectedUid = activeUid
            ).customVoices
        }
    }.flowOn(cpuDispatcher)

    override val preferencesFlow: Flow<UserPreferences> = combine(
        dataStore.data,
        activeUserUidFlow
    ) { prefs, activeUid ->
        if (activeUid.isNullOrBlank()) {
            val guest = Keys.signedOutKeys
            val guestTtsProvider = prefs[guest.ttsProvider]
                ?.let { runCatching { TtsProviderMode.valueOf(it) }.getOrNull() }
                ?: TtsProviderMode.ELEVENLABS
            UserPreferences(
                userName = "",
                preferredMode = prefs[guest.preferredMode]
                    ?.let { runCatching { InteractionMode.valueOf(it) }.getOrNull() }
                    ?: InteractionMode.AUTO,
                ttsEnabled = prefs[guest.ttsEnabled] ?: true,
                sttProvider = prefs[guest.sttProvider]
                    ?.let { runCatching { SttProviderMode.valueOf(it) }.getOrNull() }
                    ?: SttProviderMode.AUTO,
                ttsProvider = guestTtsProvider,
                speechRate = prefs[guest.speechRate]
                    ?.let { runCatching { SpeechRateOption.valueOf(it) }.getOrNull() }
                    ?: SpeechRateOption.NORMAL,
                voiceGatewayUrl = decryptOptionalPref(prefs[guest.voiceGatewayUrl]),
                selectedVoiceId = "",
                selectedVoiceName = "",
                language = prefs[guest.language]
                    ?.let { runCatching { MobLanguage.valueOf(it) }.getOrNull() }
                    ?: MobLanguage.ENGLISH,
                notificationsEnabled = prefs[guest.notificationsEnabled] ?: true,
                textScale = prefs[guest.textScale]
                    ?.let { runCatching { TextScaleOption.valueOf(it) }.getOrNull() }
                    ?: TextScaleOption.STANDARD,
                highContrastBorders = prefs[guest.highContrastBorders] ?: false,
                hapticsEnabled = prefs[guest.hapticsEnabled] ?: true,
                saveHistoryLocally = prefs[guest.saveHistoryLocally] ?: true,
                cloudAiConsent = prefs[guest.cloudAiConsent] ?: true,
                cloudVoiceConsent = prefs[guest.cloudVoiceConsent] ?: false,
                googleDriveConnected = false,
                googleDriveAccountEmail = "",
                autoBackupEnabled = false,
                lastBackupTimestampMs = 0L,
                lastBackupSizeBytes = 0L,
                lastBackupStatus = "",
                hasRecoveryCredential = false,
                aiBackendUrl = decryptOptionalPref(prefs[guest.aiBackendUrl])
            )
        } else {
            val acct = Keys.accountKeys(activeUid)
            val userVoice = readUserVoicePrefs(
                rawEncrypted = prefs[Keys.userVoicePrefsKey(activeUid)],
                expectedUid = activeUid
            )
            val accountTtsFallback = prefs[acct.ttsProvider]
                ?.let { runCatching { TtsProviderMode.valueOf(it) }.getOrNull() }
                ?: TtsProviderMode.ELEVENLABS

            UserPreferences(
                userName = decryptOptionalPref(prefs[acct.userName]),
                preferredMode = prefs[acct.preferredMode]
                    ?.let { runCatching { InteractionMode.valueOf(it) }.getOrNull() }
                    ?: InteractionMode.AUTO,
                ttsEnabled = prefs[acct.ttsEnabled] ?: true,
                sttProvider = prefs[acct.sttProvider]
                    ?.let { runCatching { SttProviderMode.valueOf(it) }.getOrNull() }
                    ?: SttProviderMode.AUTO,
                ttsProvider = userVoice.ttsProvider ?: accountTtsFallback,
                speechRate = prefs[acct.speechRate]
                    ?.let { runCatching { SpeechRateOption.valueOf(it) }.getOrNull() }
                    ?: SpeechRateOption.NORMAL,
                voiceGatewayUrl = decryptOptionalPref(prefs[acct.voiceGatewayUrl]),
                selectedVoiceId = userVoice.voiceId,
                selectedVoiceName = userVoice.voiceName,
                language = prefs[acct.language]
                    ?.let { runCatching { MobLanguage.valueOf(it) }.getOrNull() }
                    ?: MobLanguage.ENGLISH,
                notificationsEnabled = prefs[acct.notificationsEnabled] ?: true,
                textScale = prefs[acct.textScale]
                    ?.let { runCatching { TextScaleOption.valueOf(it) }.getOrNull() }
                    ?: TextScaleOption.STANDARD,
                highContrastBorders = prefs[acct.highContrastBorders] ?: false,
                hapticsEnabled = prefs[acct.hapticsEnabled] ?: true,
                saveHistoryLocally = prefs[acct.saveHistoryLocally] ?: true,
                cloudAiConsent = prefs[acct.cloudAiConsent] ?: true,
                cloudVoiceConsent = prefs[acct.cloudVoiceConsent] ?: false,
                googleDriveConnected = prefs[acct.googleDriveConnected] ?: false,
                googleDriveAccountEmail = decryptOptionalPref(prefs[acct.googleDriveAccountEmail]),
                autoBackupEnabled = prefs[acct.autoBackupEnabled] ?: false,
                lastBackupTimestampMs = prefs[acct.lastBackupTimestampMs] ?: 0L,
                lastBackupSizeBytes = prefs[acct.lastBackupSizeBytes] ?: 0L,
                lastBackupStatus = prefs[acct.lastBackupStatus].orEmpty(),
                hasRecoveryCredential = prefs[acct.hasRecoveryCredential] ?: false,
                aiBackendUrl = decryptOptionalPref(prefs[acct.aiBackendUrl])
            )
        }
    }.flowOn(cpuDispatcher)

    override suspend fun setActiveUser(uid: String?) {
        activeUserUidFlow.value = normalizeUid(uid)
    }

    override suspend fun setActiveVoiceUser(uid: String?) {
        setActiveUser(uid)
    }

    override suspend fun clearSignedOutTransientPreferences() {
        withContext(ioDispatcher) {
            dataStore.edit { prefs ->
                Keys.signedOutKeys.allKeys.forEach { key ->
                    prefs.remove(key)
                }
            }
        }
    }

    override suspend fun setSelectedVoice(voiceId: String, voiceName: String) {
        val uid = activeUserUidFlow.value?.takeIf { it.isNotBlank() } ?: return
        val cleanId = voiceId.trim().take(128)
        val cleanName = voiceName.trim().take(80)
        if (cleanId.isEmpty()) {
            clearSelectedVoice()
            return
        }
        withContext(ioDispatcher) {
            val key = Keys.userVoicePrefsKey(uid)
            dataStore.edit { prefs ->
                val existing = readUserVoicePrefs(prefs[key], uid)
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
    }

    override suspend fun clearSelectedVoice() {
        val uid = activeUserUidFlow.value?.takeIf { it.isNotBlank() } ?: return
        withContext(ioDispatcher) {
            val key = Keys.userVoicePrefsKey(uid)
            dataStore.edit { prefs ->
                val existing = readUserVoicePrefs(prefs[key], uid)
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
    }

    override suspend fun saveCustomVoiceProfile(voice: VoiceProfile) {
        val uid = activeUserUidFlow.value?.takeIf { it.isNotBlank() } ?: return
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

        withContext(ioDispatcher) {
            val key = Keys.userVoicePrefsKey(uid)
            dataStore.edit { prefs ->
                val existing = readUserVoicePrefs(prefs[key], uid)
                val updatedList = listOf(normalized) + existing.customVoices.filterNot { it.voiceId == cleanId }
                val updated = existing.copy(customVoices = updatedList)
                prefs[key] = cryptoManager.encrypt(encodeUserVoicePrefs(updated))
            }
        }
    }

    override suspend fun removeCustomVoiceProfile(voiceId: String) {
        val uid = activeUserUidFlow.value?.takeIf { it.isNotBlank() } ?: return
        val cleanId = voiceId.trim()
        if (cleanId.isEmpty()) return

        withContext(ioDispatcher) {
            val key = Keys.userVoicePrefsKey(uid)
            dataStore.edit { prefs ->
                val existing = readUserVoicePrefs(prefs[key], uid)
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
    }

    override suspend fun setUserName(name: String) {
        val acct = activeAccountKeysOrNull() ?: return
        val clean = name.trim().take(40)
        val encrypted = if (clean.isEmpty()) null else withContext(cpuDispatcher) { cryptoManager.encrypt(clean) }
        withContext(ioDispatcher) {
            dataStore.edit {
                if (encrypted == null) it.remove(acct.userName)
                else it[acct.userName] = encrypted
            }
        }
    }

    override suspend fun setPreferredMode(mode: InteractionMode) {
        editTargetKeys { prefs, keys -> prefs[keys.preferredMode] = mode.name }
    }

    override suspend fun setTtsEnabled(enabled: Boolean) {
        editTargetKeys { prefs, keys -> prefs[keys.ttsEnabled] = enabled }
    }

    override suspend fun setSttProvider(provider: SttProviderMode) {
        editTargetKeys { prefs, keys -> prefs[keys.sttProvider] = provider.name }
    }

    override suspend fun setTtsProvider(provider: TtsProviderMode) {
        val uid = activeUserUidFlow.value?.takeIf { it.isNotBlank() }
        withContext(ioDispatcher) {
            dataStore.edit { prefs ->
                if (uid == null) {
                    prefs[Keys.signedOutKeys.ttsProvider] = provider.name
                } else {
                    val acct = Keys.accountKeys(uid)
                    prefs[acct.ttsProvider] = provider.name
                    val voiceKey = Keys.userVoicePrefsKey(uid)
                    val existing = readUserVoicePrefs(prefs[voiceKey], uid)
                    val updated = existing.copy(ttsProvider = provider)
                    prefs[voiceKey] = cryptoManager.encrypt(encodeUserVoicePrefs(updated))
                }
            }
        }
    }

    override suspend fun setSpeechRate(rate: SpeechRateOption) {
        editTargetKeys { prefs, keys -> prefs[keys.speechRate] = rate.name }
    }

    override suspend fun setVoiceGatewayUrl(url: String) {
        val clean = url.trim().take(200)
        val encrypted = if (clean.isEmpty()) null else withContext(cpuDispatcher) { cryptoManager.encrypt(clean) }
        editTargetKeys { prefs, keys ->
            if (encrypted == null) prefs.remove(keys.voiceGatewayUrl)
            else prefs[keys.voiceGatewayUrl] = encrypted
        }
    }

    override suspend fun setAiBackendUrl(url: String) {
        val clean = url.trim().take(200)
        val encrypted = if (clean.isEmpty()) null else withContext(cpuDispatcher) { cryptoManager.encrypt(clean) }
        editTargetKeys { prefs, keys ->
            if (encrypted == null) prefs.remove(keys.aiBackendUrl)
            else prefs[keys.aiBackendUrl] = encrypted
        }
    }

    override suspend fun setLanguage(language: MobLanguage) {
        editTargetKeys { prefs, keys -> prefs[keys.language] = language.name }
    }

    override suspend fun setNotificationsEnabled(enabled: Boolean) {
        editTargetKeys { prefs, keys -> prefs[keys.notificationsEnabled] = enabled }
    }

    override suspend fun setTextScale(scale: TextScaleOption) {
        editTargetKeys { prefs, keys -> prefs[keys.textScale] = scale.name }
    }

    override suspend fun setHighContrastBorders(enabled: Boolean) {
        editTargetKeys { prefs, keys -> prefs[keys.highContrastBorders] = enabled }
    }

    override suspend fun setHapticsEnabled(enabled: Boolean) {
        editTargetKeys { prefs, keys -> prefs[keys.hapticsEnabled] = enabled }
    }

    override suspend fun setSaveHistoryLocally(enabled: Boolean) {
        editTargetKeys { prefs, keys -> prefs[keys.saveHistoryLocally] = enabled }
    }

    override suspend fun setCloudAiConsent(enabled: Boolean) {
        editTargetKeys { prefs, keys -> prefs[keys.cloudAiConsent] = enabled }
    }

    override suspend fun setCloudVoiceConsent(enabled: Boolean) {
        editTargetKeys { prefs, keys -> prefs[keys.cloudVoiceConsent] = enabled }
    }

    override suspend fun setGoogleDriveConnection(connected: Boolean, accountEmail: String) {
        val acct = activeAccountKeysOrNull() ?: return
        val cleanEmail = accountEmail.trim().take(120)
        val encryptedEmail = if (!connected || cleanEmail.isEmpty()) {
            null
        } else {
            withContext(cpuDispatcher) { cryptoManager.encrypt(cleanEmail) }
        }
        withContext(ioDispatcher) {
            dataStore.edit { prefs ->
                prefs[acct.googleDriveConnected] = connected
                if (encryptedEmail == null) {
                    prefs.remove(acct.googleDriveAccountEmail)
                } else {
                    prefs[acct.googleDriveAccountEmail] = encryptedEmail
                }
                if (!connected) {
                    prefs[acct.autoBackupEnabled] = false
                }
            }
        }
    }

    override suspend fun setAutoBackupEnabled(enabled: Boolean) {
        val acct = activeAccountKeysOrNull() ?: return
        withContext(ioDispatcher) {
            dataStore.edit { it[acct.autoBackupEnabled] = enabled }
        }
    }

    override suspend fun updateBackupStatus(
        timestampMs: Long,
        sizeBytes: Long,
        statusMessage: String
    ) {
        val acct = activeAccountKeysOrNull() ?: return
        withContext(ioDispatcher) {
            dataStore.edit {
                it[acct.lastBackupTimestampMs] = timestampMs
                it[acct.lastBackupSizeBytes] = sizeBytes
                it[acct.lastBackupStatus] = statusMessage.take(160)
            }
        }
    }

    override suspend fun setHasRecoveryCredential(configured: Boolean) {
        val acct = activeAccountKeysOrNull() ?: return
        withContext(ioDispatcher) {
            dataStore.edit { it[acct.hasRecoveryCredential] = configured }
        }
    }

    override suspend fun saveWrappedRecoveryBundle(wrappedBundleJson: String) {
        val acct = activeAccountKeysOrNull() ?: return
        val encryptedBundle = withContext(cpuDispatcher) {
            cryptoManager.encrypt(wrappedBundleJson)
        }
        withContext(ioDispatcher) {
            dataStore.edit {
                it[acct.wrappedRecoveryBundle] = encryptedBundle
                it[acct.hasRecoveryCredential] = true
            }
        }
    }

    override suspend fun readWrappedRecoveryBundle(): String? {
        val acct = activeAccountKeysOrNull() ?: return null
        val stored = withContext(ioDispatcher) {
            dataStore.data.first()[acct.wrappedRecoveryBundle]
        } ?: return null
        return withContext(cpuDispatcher) {
            when (val res = cryptoManager.decrypt(stored)) {
                is DecryptResult.Plaintext -> res.value
                is DecryptResult.PlaintextLegacy -> res.value
                DecryptResult.KeyInvalidated,
                DecryptResult.TagMismatchOrCorrupted -> null
            }
        }
    }

    override suspend fun clearWrappedRecoveryBundle() {
        val acct = activeAccountKeysOrNull() ?: return
        withContext(ioDispatcher) {
            dataStore.edit {
                it.remove(acct.wrappedRecoveryBundle)
                it[acct.hasRecoveryCredential] = false
                it[acct.autoBackupEnabled] = false
            }
        }
    }

    override suspend fun applyRestoredPreferences(restored: UserPreferences) {
        val uid = activeUserUidFlow.value?.takeIf { it.isNotBlank() } ?: return
        withContext(ioDispatcher) {
            val acct = Keys.accountKeys(uid)
            val voiceKey = Keys.userVoicePrefsKey(uid)
            dataStore.edit { prefs ->
                val cleanName = restored.userName.trim().take(40)
                if (cleanName.isEmpty()) prefs.remove(acct.userName)
                else prefs[acct.userName] = cryptoManager.encrypt(cleanName)

                prefs[acct.preferredMode] = restored.preferredMode.name
                prefs[acct.ttsEnabled] = restored.ttsEnabled
                prefs[acct.sttProvider] = restored.sttProvider.name
                prefs[acct.ttsProvider] = restored.ttsProvider.name
                prefs[acct.speechRate] = restored.speechRate.name
                prefs[acct.language] = restored.language.name
                prefs[acct.notificationsEnabled] = restored.notificationsEnabled
                prefs[acct.textScale] = restored.textScale.name
                prefs[acct.highContrastBorders] = restored.highContrastBorders
                prefs[acct.hapticsEnabled] = restored.hapticsEnabled
                prefs[acct.saveHistoryLocally] = restored.saveHistoryLocally
                prefs[acct.cloudAiConsent] = restored.cloudAiConsent
                prefs[acct.cloudVoiceConsent] = restored.cloudVoiceConsent

                // Scope restored TTS provider to the active user's encrypted voice profile payload.
                val existingVoice = readUserVoicePrefs(prefs[voiceKey], uid)
                val updatedVoice = existingVoice.copy(ttsProvider = restored.ttsProvider)
                prefs[voiceKey] = cryptoManager.encrypt(encodeUserVoicePrefs(updatedVoice))
                // Deliberately do NOT overwrite voiceGatewayUrl (device-specific endpoint),
                // googleDriveConnected/Email, autoBackupEnabled, or recovery keys from backup.
            }
        }
    }

    private fun activeAccountKeysOrNull(): ScopedPreferenceKeys? {
        val uid = activeUserUidFlow.value?.takeIf { it.isNotBlank() } ?: return null
        return Keys.accountKeys(uid)
    }

    private suspend fun editTargetKeys(
        block: (MutablePreferences, ScopedPreferenceKeys) -> Unit
    ) {
        val uid = activeUserUidFlow.value?.takeIf { it.isNotBlank() }
        withContext(ioDispatcher) {
            val keys = if (uid == null) Keys.signedOutKeys else Keys.accountKeys(uid)
            dataStore.edit { prefs ->
                block(prefs, keys)
            }
        }
    }

    private fun readUserVoicePrefs(
        rawEncrypted: String?,
        expectedUid: String
    ): UserVoiceProfilePref {
        if (expectedUid.isBlank()) return UserVoiceProfilePref()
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
            val cOwner = (obj["ownerUid"] as? String)?.trim().orEmpty()
            if (cId.isEmpty() || cName.isEmpty() || cOwner.isEmpty() || cOwner != expectedUid) {
                return@mapNotNull null
            }
            VoiceProfile(
                voiceId = cId,
                name = cName,
                category = (obj["category"] as? String)?.trim().orEmpty().ifBlank { "cloned" },
                description = (obj["description"] as? String)?.trim().orEmpty(),
                previewUrl = (obj["previewUrl"] as? String)?.trim().orEmpty(),
                isCustom = true,
                ownerUid = cOwner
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

    private companion object {
        fun normalizeUid(uid: String?): String? = uid?.trim()?.takeIf { it.isNotEmpty() }
    }
}
