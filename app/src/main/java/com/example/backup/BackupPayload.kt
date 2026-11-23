package com.example.backup

import com.example.model.ChatMessage
import com.example.model.ConversationSummary
import com.example.model.DeviceAction
import com.example.model.DeviceActionType
import com.example.model.InteractionMode
import com.example.model.MessageSender
import com.example.model.MobLanguage
import com.example.model.SpeechRateOption
import com.example.model.SttProviderMode
import com.example.model.TextScaleOption
import com.example.model.TtsProviderMode
import com.example.model.UserPreferences

enum class RestoreConflictMode {
    MERGE_KEEP_LOCAL,
    REPLACE_ALL
}

data class DriveStorageQuota(
    val limitBytes: Long?,
    val usageBytes: Long,
    val usageInDriveBytes: Long,
    val usageInTrashBytes: Long,
    val accountEmail: String = "",
    val accountDisplayName: String = ""
) {
    val isUnlimited: Boolean get() = limitBytes == null || limitBytes <= 0L
    val remainingBytes: Long?
        get() = limitBytes?.takeIf { it > 0L }?.let { (it - usageBytes).coerceAtLeast(0L) }
}

data class DriveBackupEntry(
    val fileId: String,
    val fileName: String,
    val sizeBytes: Long,
    val modifiedTimeIso: String,
    val createdAtMs: Long,
    val appVersionName: String,
    val conversationCount: Int,
    val messageCount: Int,
    val formatVersion: Int
)

data class BackupPreferencesSnapshot(
    val userName: String,
    val preferredMode: InteractionMode,
    val ttsEnabled: Boolean,
    val sttProvider: SttProviderMode,
    val ttsProvider: TtsProviderMode,
    val speechRate: SpeechRateOption,
    val language: MobLanguage,
    val notificationsEnabled: Boolean,
    val textScale: TextScaleOption,
    val highContrastBorders: Boolean,
    val hapticsEnabled: Boolean,
    val saveHistoryLocally: Boolean,
    val cloudAiConsent: Boolean,
    val cloudVoiceConsent: Boolean
) {
    fun toUserPreferences(): UserPreferences = UserPreferences(
        userName = userName,
        preferredMode = preferredMode,
        ttsEnabled = ttsEnabled,
        sttProvider = sttProvider,
        ttsProvider = ttsProvider,
        speechRate = speechRate,
        language = language,
        notificationsEnabled = notificationsEnabled,
        textScale = textScale,
        highContrastBorders = highContrastBorders,
        hapticsEnabled = hapticsEnabled,
        saveHistoryLocally = saveHistoryLocally,
        cloudAiConsent = cloudAiConsent,
        cloudVoiceConsent = cloudVoiceConsent
    )

    companion object {
        fun from(prefs: UserPreferences) = BackupPreferencesSnapshot(
            userName = prefs.userName,
            preferredMode = prefs.preferredMode,
            ttsEnabled = prefs.ttsEnabled,
            sttProvider = prefs.sttProvider,
            ttsProvider = prefs.ttsProvider,
            speechRate = prefs.speechRate,
            language = prefs.language,
            notificationsEnabled = prefs.notificationsEnabled,
            textScale = prefs.textScale,
            highContrastBorders = prefs.highContrastBorders,
            hapticsEnabled = prefs.hapticsEnabled,
            saveHistoryLocally = prefs.saveHistoryLocally,
            cloudAiConsent = prefs.cloudAiConsent,
            cloudVoiceConsent = prefs.cloudVoiceConsent
        )
    }
}

data class MobBackupPayloadV1(
    val formatVersion: Int = CURRENT_FORMAT_VERSION,
    val backupId: String,
    val createdAtMs: Long,
    val appVersionName: String,
    val preferences: BackupPreferencesSnapshot,
    val conversations: List<ConversationSummary>,
    val messages: List<ChatMessage>
) {
    companion object {
        const val CURRENT_FORMAT_VERSION = 1
    }
}

data class EncryptedBackupEnvelopeV1(
    val formatVersion: Int = MobBackupPayloadV1.CURRENT_FORMAT_VERSION,
    val backupId: String,
    val createdAtMs: Long,
    val appVersionName: String,
    val conversationCount: Int,
    val messageCount: Int,
    val kdfAlgorithm: String = KDF_PBKDF2_HMAC_SHA256,
    val kdfIterations: Int,
    val kdfSaltBase64: String,
    val keyWrapIvBase64: String,
    val wrappedDekBase64: String,
    val payloadIvBase64: String,
    val ciphertextBase64: String
) {
    companion object {
        const val KDF_PBKDF2_HMAC_SHA256 = "PBKDF2WithHmacSHA256"
    }
}

data class LocalRecoveryCredentialBundle(
    val formatVersion: Int = 1,
    val kdfSaltBase64: String,
    val kdfIterations: Int,
    val kekBase64: String
)

data class RestorePreview(
    val entry: DriveBackupEntry,
    val payload: MobBackupPayloadV1,
    val conflictingConversationCount: Int
)

sealed interface BackupOperationState {
    data object Idle : BackupOperationState
    data class InProgress(val label: String) : BackupOperationState
    data class Error(val message: String) : BackupOperationState
    data class Success(val message: String) : BackupOperationState
}

/**
 * Pure-Kotlin RFC 8259 JSON serializer and recursive-descent parser.
 * Avoids android/org.json dependencies so backup serialization and Drive REST parsing
 * run identically on Android and pure-JVM unit tests.
 */
internal object PureJsonCodec {

    fun serializePayload(payload: MobBackupPayloadV1): String = buildString {
        append('{')
        field("formatVersion", payload.formatVersion); comma()
        field("backupId", payload.backupId); comma()
        field("createdAtMs", payload.createdAtMs); comma()
        field("appVersionName", payload.appVersionName); comma()
        append("\"preferences\":")
        appendPreferences(payload.preferences)
        comma()
        append("\"conversations\":[")
        payload.conversations.forEachIndexed { idx, conv ->
            if (idx > 0) comma()
            append('{')
            field("id", conv.id); comma()
            field("title", conv.title); comma()
            field("lastMessagePreview", conv.lastMessagePreview); comma()
            field("createdAt", conv.createdAt); comma()
            field("updatedAt", conv.updatedAt)
            append('}')
        }
        append("],")
        append("\"messages\":[")
        payload.messages.forEachIndexed { idx, msg ->
            if (idx > 0) comma()
            append('{')
            field("id", msg.id); comma()
            field("conversationId", msg.conversationId); comma()
            field("sender", msg.sender.name); comma()
            field("content", msg.content); comma()
            field("mode", msg.mode.name); comma()
            field("timestamp", msg.timestamp); comma()
            field("actionType", msg.action?.type?.name); comma()
            field("actionLabel", msg.action?.label); comma()
            field("actionPayload", msg.action?.payload)
            append('}')
        }
        append("]}")
    }

    fun parsePayload(json: String): MobBackupPayloadV1 {
        val root = asObject(parse(json), "Backup payload root")
        val formatVersion = root.int("formatVersion")
            ?: throw IllegalArgumentException("Missing formatVersion in backup payload.")
        if (formatVersion != MobBackupPayloadV1.CURRENT_FORMAT_VERSION) {
            throw UnsupportedBackupVersionException(formatVersion)
        }
        val backupId = root.string("backupId").orEmpty()
        val createdAtMs = root.long("createdAtMs") ?: 0L
        val appVersionName = root.string("appVersionName").orEmpty()

        val prefsObj = asObject(root["preferences"], "preferences")
        val preferences = BackupPreferencesSnapshot(
            userName = prefsObj.string("userName").orEmpty(),
            preferredMode = enumOrDefault(prefsObj.string("preferredMode"), InteractionMode.AUTO),
            ttsEnabled = prefsObj.bool("ttsEnabled") ?: true,
            sttProvider = enumOrDefault(prefsObj.string("sttProvider"), SttProviderMode.AUTO),
            ttsProvider = enumOrDefault(prefsObj.string("ttsProvider"), TtsProviderMode.ELEVENLABS),
            speechRate = enumOrDefault(prefsObj.string("speechRate"), SpeechRateOption.NORMAL),
            language = enumOrDefault(prefsObj.string("language"), MobLanguage.ENGLISH),
            notificationsEnabled = prefsObj.bool("notificationsEnabled") ?: true,
            textScale = enumOrDefault(prefsObj.string("textScale"), TextScaleOption.STANDARD),
            highContrastBorders = prefsObj.bool("highContrastBorders") ?: false,
            hapticsEnabled = prefsObj.bool("hapticsEnabled") ?: true,
            saveHistoryLocally = prefsObj.bool("saveHistoryLocally") ?: true,
            cloudAiConsent = prefsObj.bool("cloudAiConsent") ?: true,
            cloudVoiceConsent = prefsObj.bool("cloudVoiceConsent") ?: false
        )

        val conversations = asArray(root["conversations"], "conversations").map { raw ->
            val obj = asObject(raw, "conversation")
            ConversationSummary(
                id = obj.string("id") ?: throw IllegalArgumentException("Conversation missing id"),
                title = obj.string("title").orEmpty(),
                lastMessagePreview = obj.string("lastMessagePreview").orEmpty(),
                createdAt = obj.long("createdAt") ?: 0L,
                updatedAt = obj.long("updatedAt") ?: 0L
            )
        }

        val messages = asArray(root["messages"], "messages").map { raw ->
            val obj = asObject(raw, "message")
            val actionType = obj.string("actionType")?.let { rawType ->
                runCatching { DeviceActionType.valueOf(rawType) }.getOrNull()
            }
            val actionLabel = obj.string("actionLabel")
            val actionPayload = obj.string("actionPayload")
            val action = if (
                actionType != null &&
                actionType != DeviceActionType.NONE &&
                !actionLabel.isNullOrBlank()
            ) {
                DeviceAction(
                    type = actionType,
                    label = actionLabel,
                    payload = actionPayload.orEmpty()
                )
            } else {
                null
            }
            ChatMessage(
                id = obj.string("id") ?: throw IllegalArgumentException("Message missing id"),
                conversationId = obj.string("conversationId")
                    ?: throw IllegalArgumentException("Message missing conversationId"),
                sender = enumOrDefault(obj.string("sender"), MessageSender.MOB),
                content = obj.string("content").orEmpty(),
                mode = enumOrDefault(obj.string("mode"), InteractionMode.CONVERSATION),
                action = action,
                timestamp = obj.long("timestamp") ?: 0L
            )
        }

        return MobBackupPayloadV1(
            formatVersion = formatVersion,
            backupId = backupId,
            createdAtMs = createdAtMs,
            appVersionName = appVersionName,
            preferences = preferences,
            conversations = conversations,
            messages = messages
        )
    }

    fun serializeEnvelope(envelope: EncryptedBackupEnvelopeV1): String = buildString {
        append('{')
        field("formatVersion", envelope.formatVersion); comma()
        field("backupId", envelope.backupId); comma()
        field("createdAtMs", envelope.createdAtMs); comma()
        field("appVersionName", envelope.appVersionName); comma()
        field("conversationCount", envelope.conversationCount); comma()
        field("messageCount", envelope.messageCount); comma()
        field("kdfAlgorithm", envelope.kdfAlgorithm); comma()
        field("kdfIterations", envelope.kdfIterations); comma()
        field("kdfSaltBase64", envelope.kdfSaltBase64); comma()
        field("keyWrapIvBase64", envelope.keyWrapIvBase64); comma()
        field("wrappedDekBase64", envelope.wrappedDekBase64); comma()
        field("payloadIvBase64", envelope.payloadIvBase64); comma()
        field("ciphertextBase64", envelope.ciphertextBase64)
        append('}')
    }

    fun parseEnvelope(json: String): EncryptedBackupEnvelopeV1 {
        val root = asObject(parse(json), "Backup envelope")
        val version = root.int("formatVersion")
            ?: throw CorruptedBackupException("Backup file is missing formatVersion.")
        if (version != MobBackupPayloadV1.CURRENT_FORMAT_VERSION) {
            throw UnsupportedBackupVersionException(version)
        }
        return EncryptedBackupEnvelopeV1(
            formatVersion = version,
            backupId = root.string("backupId").orBlankThrow("backupId"),
            createdAtMs = root.long("createdAtMs") ?: 0L,
            appVersionName = root.string("appVersionName").orEmpty(),
            conversationCount = root.int("conversationCount") ?: 0,
            messageCount = root.int("messageCount") ?: 0,
            kdfAlgorithm = root.string("kdfAlgorithm").orBlankThrow("kdfAlgorithm"),
            kdfIterations = root.int("kdfIterations")
                ?: throw CorruptedBackupException("Backup missing kdfIterations."),
            kdfSaltBase64 = root.string("kdfSaltBase64").orBlankThrow("kdfSaltBase64"),
            keyWrapIvBase64 = root.string("keyWrapIvBase64").orBlankThrow("keyWrapIvBase64"),
            wrappedDekBase64 = root.string("wrappedDekBase64").orBlankThrow("wrappedDekBase64"),
            payloadIvBase64 = root.string("payloadIvBase64").orBlankThrow("payloadIvBase64"),
            ciphertextBase64 = root.string("ciphertextBase64").orBlankThrow("ciphertextBase64")
        )
    }

    fun serializeLocalRecoveryBundle(bundle: LocalRecoveryCredentialBundle): String = buildString {
        append('{')
        field("formatVersion", bundle.formatVersion); comma()
        field("kdfSaltBase64", bundle.kdfSaltBase64); comma()
        field("kdfIterations", bundle.kdfIterations); comma()
        field("kekBase64", bundle.kekBase64)
        append('}')
    }

    fun parseLocalRecoveryBundle(json: String): LocalRecoveryCredentialBundle {
        val root = asObject(parse(json), "Recovery bundle")
        return LocalRecoveryCredentialBundle(
            formatVersion = root.int("formatVersion") ?: 1,
            kdfSaltBase64 = root.string("kdfSaltBase64").orBlankThrow("kdfSaltBase64"),
            kdfIterations = root.int("kdfIterations") ?: 120_000,
            kekBase64 = root.string("kekBase64").orBlankThrow("kekBase64")
        )
    }

    fun serializeDriveMetadata(
        name: String,
        appProperties: Map<String, String>
    ): String = buildString {
        append('{')
        field("name", name); comma()
        append("\"parents\":[\"appDataFolder\"],")
        append("\"appProperties\":{")
        appProperties.entries.forEachIndexed { idx, (k, v) ->
            if (idx > 0) comma()
            field(k, v)
        }
        append("}}")
    }

    fun parseDriveAbout(json: String): DriveStorageQuota {
        val root = asObject(parse(json), "Drive about")
        val quota = (root["storageQuota"] as? Map<*, *>) ?: emptyMap<String, Any?>()
        val user = (root["user"] as? Map<*, *>) ?: emptyMap<String, Any?>()
        return DriveStorageQuota(
            limitBytes = quota.long("limit"),
            usageBytes = quota.long("usage") ?: 0L,
            usageInDriveBytes = quota.long("usageInDrive") ?: 0L,
            usageInTrashBytes = quota.long("usageInTrash") ?: 0L,
            accountEmail = user.string("emailAddress").orEmpty(),
            accountDisplayName = user.string("displayName").orEmpty()
        )
    }

    fun parseDriveFileList(json: String): List<DriveBackupEntry> {
        val root = asObject(parse(json), "Drive file list")
        val files = (root["files"] as? List<*>) ?: emptyList<Any?>()
        return files.mapNotNull { item ->
            val obj = item as? Map<*, *> ?: return@mapNotNull null
            val props = (obj["appProperties"] as? Map<*, *>) ?: emptyMap<String, Any?>()
            val id = obj.string("id") ?: return@mapNotNull null
            DriveBackupEntry(
                fileId = id,
                fileName = obj.string("name").orEmpty(),
                sizeBytes = obj.long("size") ?: 0L,
                modifiedTimeIso = obj.string("modifiedTime").orEmpty(),
                createdAtMs = props.long("mobCreatedAtMs") ?: 0L,
                appVersionName = props.string("mobAppVersion").orEmpty(),
                conversationCount = props.int("mobConversationCount") ?: 0,
                messageCount = props.int("mobMessageCount") ?: 0,
                formatVersion = props.int("mobFormatVersion") ?: 1
            )
        }
    }

    fun parseDriveSingleFile(json: String): DriveBackupEntry {
        val obj = asObject(parse(json), "Drive file")
        val props = (obj["appProperties"] as? Map<*, *>) ?: emptyMap<String, Any?>()
        return DriveBackupEntry(
            fileId = obj.string("id") ?: throw IllegalStateException("Uploaded Drive file missing id"),
            fileName = obj.string("name").orEmpty(),
            sizeBytes = obj.long("size") ?: 0L,
            modifiedTimeIso = obj.string("modifiedTime").orEmpty(),
            createdAtMs = props.long("mobCreatedAtMs") ?: 0L,
            appVersionName = props.string("mobAppVersion").orEmpty(),
            conversationCount = props.int("mobConversationCount") ?: 0,
            messageCount = props.int("mobMessageCount") ?: 0,
            formatVersion = props.int("mobFormatVersion") ?: 1
        )
    }

    private fun StringBuilder.appendPreferences(prefs: BackupPreferencesSnapshot) {
        append('{')
        field("userName", prefs.userName); comma()
        field("preferredMode", prefs.preferredMode.name); comma()
        field("ttsEnabled", prefs.ttsEnabled); comma()
        field("sttProvider", prefs.sttProvider.name); comma()
        field("ttsProvider", prefs.ttsProvider.name); comma()
        field("speechRate", prefs.speechRate.name); comma()
        field("language", prefs.language.name); comma()
        field("notificationsEnabled", prefs.notificationsEnabled); comma()
        field("textScale", prefs.textScale.name); comma()
        field("highContrastBorders", prefs.highContrastBorders); comma()
        field("hapticsEnabled", prefs.hapticsEnabled); comma()
        field("saveHistoryLocally", prefs.saveHistoryLocally); comma()
        field("cloudAiConsent", prefs.cloudAiConsent); comma()
        field("cloudVoiceConsent", prefs.cloudVoiceConsent)
        append('}')
    }

    private fun StringBuilder.comma() {
        append(',')
    }

    private fun StringBuilder.field(name: String, value: String?) {
        appendQuoted(name)
        append(':')
        if (value == null) append("null") else appendQuoted(value)
    }

    private fun StringBuilder.field(name: String, value: Int) {
        appendQuoted(name)
        append(':')
        append(value)
    }

    private fun StringBuilder.field(name: String, value: Long) {
        appendQuoted(name)
        append(':')
        append(value)
    }

    private fun StringBuilder.field(name: String, value: Boolean) {
        appendQuoted(name)
        append(':')
        append(value)
    }

    private fun StringBuilder.appendQuoted(str: String) {
        append('"')
        for (ch in str) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        append("\\u")
                        append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        append(ch)
                    }
                }
            }
        }
        append('"')
    }

    private fun asObject(value: Any?, context: String): Map<String, Any?> {
        @Suppress("UNCHECKED_CAST")
        return (value as? Map<String, Any?>)
            ?: throw CorruptedBackupException("$context must be a JSON object.")
    }

    private fun asArray(value: Any?, context: String): List<Any?> =
        (value as? List<Any?>)
            ?: throw CorruptedBackupException("$context must be a JSON array.")

    private fun Map<*, *>.string(key: String): String? = this[key]?.let {
        when (it) {
            is String -> it
            else -> it.toString()
        }
    }

    private fun Map<*, *>.long(key: String): Long? = when (val v = this[key]) {
        is Number -> v.toLong()
        is String -> v.toLongOrNull()
        else -> null
    }

    private fun Map<*, *>.int(key: String): Int? = when (val v = this[key]) {
        is Number -> v.toInt()
        is String -> v.toIntOrNull()
        else -> null
    }

    private fun Map<*, *>.bool(key: String): Boolean? = when (val v = this[key]) {
        is Boolean -> v
        is String -> v.toBooleanStrictOrNull()
        else -> null
    }

    private fun String?.orBlankThrow(fieldName: String): String {
        if (this.isNullOrBlank()) throw CorruptedBackupException("Backup missing required field $fieldName.")
        return this
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(raw: String?, default: T): T {
        if (raw.isNullOrBlank()) return default
        return runCatching { enumValueOf<T>(raw) }.getOrDefault(default)
    }

    internal fun parse(json: String): Any? = JsonReader(json).parseRoot()

    private class JsonReader(private val input: String) {
        private var pos = 0

        fun parseRoot(): Any? {
            skipWhitespace()
            val value = readValue()
            skipWhitespace()
            if (pos != input.length) {
                throw CorruptedBackupException("Trailing data after JSON root at position $pos.")
            }
            return value
        }

        private fun readValue(): Any? {
            skipWhitespace()
            if (pos >= input.length) throw CorruptedBackupException("Unexpected end of JSON input.")
            return when (val ch = input[pos]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                '-', in '0'..'9' -> readNumber()
                else -> throw CorruptedBackupException("Unexpected character '$ch' at $pos.")
            }
        }

        private fun readObject(): Map<String, Any?> {
            expect('{')
            skipWhitespace()
            val map = LinkedHashMap<String, Any?>()
            if (peek('}')) {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                if (!peek('"')) throw CorruptedBackupException("Expected string key at $pos.")
                val key = readString()
                skipWhitespace()
                expect(':')
                val value = readValue()
                map[key] = value
                skipWhitespace()
                when {
                    peek(',') -> pos++
                    peek('}') -> {
                        pos++
                        return map
                    }
                    else -> throw CorruptedBackupException("Expected ',' or '}' in object at $pos.")
                }
            }
        }

        private fun readArray(): List<Any?> {
            expect('[')
            skipWhitespace()
            val list = ArrayList<Any?>()
            if (peek(']')) {
                pos++
                return list
            }
            while (true) {
                list.add(readValue())
                skipWhitespace()
                when {
                    peek(',') -> pos++
                    peek(']') -> {
                        pos++
                        return list
                    }
                    else -> throw CorruptedBackupException("Expected ',' or ']' in array at $pos.")
                }
            }
        }

        private fun readString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < input.length) {
                val ch = input[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= input.length) throw CorruptedBackupException("Unterminated escape in JSON string.")
                        when (val esc = input[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > input.length) {
                                    throw CorruptedBackupException("Invalid unicode escape in JSON string.")
                                }
                                val hex = input.substring(pos, pos + 4)
                                pos += 4
                                val code = hex.toIntOrNull(16)
                                    ?: throw CorruptedBackupException("Invalid hex escape \\u$hex.")
                                sb.append(code.toChar())
                            }
                            else -> throw CorruptedBackupException("Invalid escape \\$esc.")
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            throw CorruptedBackupException("Unterminated JSON string.")
        }

        private fun readNumber(): Number {
            val start = pos
            if (peek('-')) pos++
            if (pos >= input.length || !input[pos].isDigit()) {
                throw CorruptedBackupException("Invalid number at $start.")
            }
            while (pos < input.length && input[pos].isDigit()) pos++
            var isFloat = false
            if (peek('.')) {
                isFloat = true
                pos++
                if (pos >= input.length || !input[pos].isDigit()) {
                    throw CorruptedBackupException("Invalid fraction at $pos.")
                }
                while (pos < input.length && input[pos].isDigit()) pos++
            }
            if (peek('e') || peek('E')) {
                isFloat = true
                pos++
                if (peek('+') || peek('-')) pos++
                if (pos >= input.length || !input[pos].isDigit()) {
                    throw CorruptedBackupException("Invalid exponent at $pos.")
                }
                while (pos < input.length && input[pos].isDigit()) pos++
            }
            val token = input.substring(start, pos)
            return if (isFloat) {
                token.toDoubleOrNull() ?: throw CorruptedBackupException("Invalid double $token.")
            } else {
                token.toLongOrNull() ?: throw CorruptedBackupException("Invalid integer $token.")
            }
        }

        private fun readLiteral(expected: String, result: Any?): Any? {
            if (!input.regionMatches(pos, expected, 0, expected.length)) {
                throw CorruptedBackupException("Invalid JSON literal at $pos.")
            }
            pos += expected.length
            return result
        }

        private fun skipWhitespace() {
            while (pos < input.length && input[pos].isWhitespace()) {
                pos++
            }
        }

        private fun expect(expected: Char) {
            if (pos >= input.length || input[pos] != expected) {
                throw CorruptedBackupException("Expected '$expected' at $pos.")
            }
            pos++
        }

        private fun peek(expected: Char): Boolean = pos < input.length && input[pos] == expected
    }
}
