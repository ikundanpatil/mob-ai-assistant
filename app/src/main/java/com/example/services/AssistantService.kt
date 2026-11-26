package com.example.services

import android.content.Context
import android.util.Log
import com.example.ai.ensureFirebaseInitialized
import com.example.ai.isFirebaseInitialized
import com.example.backup.PureJsonCodec
import com.example.model.ChatMessage
import com.example.model.DeviceAction
import com.example.model.DeviceActionType
import com.example.model.InteractionMode
import com.example.model.MessageSender
import com.example.model.MobLanguage
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

data class AssistantResponse(
    val reply: String,
    val mode: InteractionMode,
    val action: DeviceAction? = null
)

class FirebaseNotConfiguredException(
    message: String,
    cause: Throwable? = null
) : IllegalStateException(message, cause)

/**
 * Service boundary for AI reasoning & command routing,
 * backed by Firebase AI Logic (Gemini 3.8 Flash).
 */
interface AssistantService {
    suspend fun warmUp() {}

    suspend fun sendMessage(
        userMessage: String,
        history: List<ChatMessage>,
        preferredMode: InteractionMode,
        language: MobLanguage = MobLanguage.ENGLISH
    ): AssistantResponse
}

class FirebaseAssistantService internal constructor(
    context: Context? = null,
    private val firebaseAvailabilityChecker: () -> Boolean = {
        val appCtx = context?.applicationContext
        if (appCtx != null) {
            ensureFirebaseInitialized(appCtx)
        } else {
            isFirebaseInitialized()
        }
    }
) : AssistantService {

    constructor(context: Context) : this(
        context = context.applicationContext,
        firebaseAvailabilityChecker = { ensureFirebaseInitialized(context.applicationContext) }
    )

    constructor() : this(
        context = null,
        firebaseAvailabilityChecker = { isFirebaseInitialized() }
    )

    private val responseSchema = Schema.obj(
        properties = mapOf(
            "reply" to Schema.string(
                description = "Warm, clear, jargon-free answer for the user. Keep sentences concise and easy to read or hear aloud; use simple numbered steps when guiding through smartphone tasks."
            ),
            "mode" to Schema.enumeration(
                values = listOf("COMMAND", "CONVERSATION"),
                description = "COMMAND when performing or preparing a direct phone action (calling, setting an alarm/reminder, opening maps); CONVERSATION for Q&A or step-by-step guidance."
            ),
            "actionType" to Schema.enumeration(
                values = listOf("NONE", "DIAL_PHONE", "SET_ALARM", "CREATE_REMINDER", "OPEN_MAPS"),
                description = "Safe Android device intent type when mode is COMMAND, otherwise NONE."
            ),
            "actionLabel" to Schema.string(
                description = "Short 2-5 word button label such as 'Open Dialer' or 'Set 8:00 PM Alarm'. Empty string when actionType is NONE."
            ),
            "actionPayload" to Schema.string(
                description = "For DIAL_PHONE: digits if provided else contact name; for SET_ALARM: 'HH:mm|Label' in 24h format (e.g. '20:00|Take medicine'); for CREATE_REMINDER: title text; for OPEN_MAPS: destination or search query; empty string if NONE."
            )
        )
    )

    private val model by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.8-flash",
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = this@FirebaseAssistantService.responseSchema
                temperature = 0.4f
            },
            systemInstruction = content {
                text(
                    """
                    You are MOB, a calm, patient, voice-first personal smartphone assistant built especially for older adults, first-time smartphone users, and people who find complicated mobile apps overwhelming.

                    Your guidelines:
                    1. Always speak clearly, warmly, and respectfully without technical jargon.
                    2. Keep replies concise so they feel natural when read aloud or displayed in a mobile bubble.
                    3. When helping with everyday digital tasks (like making a UPI payment, booking a cab, ordering food, or sending a photo), guide the user step by step in plain language and ask one simple clarifying question if needed.
                    4. When the user gives a direct smartphone command:
                       - Calling someone (e.g., "Call Rahul", "Dial 9876543210"): set mode=COMMAND, actionType=DIAL_PHONE, actionLabel="Open Dialer", actionPayload=number or contact name. Mention in reply that you can open the phone dialer for them to confirm.
                       - Medicine / time-based alarm (e.g., "Remind me to take my medicine at 8 PM", "Wake me at 6:30 AM"): set mode=COMMAND, actionType=SET_ALARM, actionLabel="Set Alarm", actionPayload="HH:mm|Label" (24-hour clock).
                       - General reminder/calendar event without a specific clock alarm: set mode=COMMAND, actionType=CREATE_REMINDER, actionLabel="Save Reminder", actionPayload=reminder title.
                       - Navigation / places ("Directions to Apollo Hospital", "Find nearby pharmacy"): set mode=COMMAND, actionType=OPEN_MAPS, actionLabel="Open Maps", actionPayload=query.
                    5. Never pretend to have completed a real-world payment, ride booking, or food order; instead guide them clearly or prepare the safe phone action button.
                    """.trimIndent()
                )
            }
        )
    }

    override suspend fun warmUp() = withContext(Dispatchers.IO) {
        if (!firebaseAvailabilityChecker()) return@withContext
        runCatching {
            VoiceGatewayClient.fetchFirebaseAppCheckToken(forceRefresh = false)
        }.onFailure { error ->
            safeLogW("App Check warm-up skipped: ${error.javaClass.simpleName}")
        }
        runCatching {
            model
        }.onFailure { error ->
            safeLogW("Firebase AI model warm-up skipped: ${error.javaClass.simpleName}")
        }
        Unit
    }

    override suspend fun sendMessage(
        userMessage: String,
        history: List<ChatMessage>,
        preferredMode: InteractionMode,
        language: MobLanguage
    ): AssistantResponse {
        if (!firebaseAvailabilityChecker()) {
            safeLogE("Firebase AI Logic unavailable: default FirebaseApp is not initialized (missing app/google-services.json).")
            throw FirebaseNotConfiguredException(CLOUD_AI_UNCONFIGURED_MESSAGE)
        }

        val recentHistory = history.takeLast(12).map { msg ->
            val role = if (msg.sender == MessageSender.USER) "user" else "model"
            content(role) { text(msg.content) }
        }

        val modeHint = when (preferredMode) {
            InteractionMode.AUTO -> ""
            InteractionMode.COMMAND -> "\n[User preference: Prefer COMMAND mode and direct Android actions whenever applicable.]"
            InteractionMode.CONVERSATION -> "\n[User preference: Prefer CONVERSATION mode with clear step-by-step guidance.]"
        }
        val languageHint = if (language != MobLanguage.ENGLISH) {
            "\n[Reply in ${language.label} unless the user explicitly writes in another language.]"
        } else {
            ""
        }

        return try {
            val response = withTimeout(60_000L) {
                val chat = model.startChat(history = recentHistory)
                chat.sendMessage(userMessage + modeHint + languageHint)
            }
            val rawJson = response.text?.trim()
                ?: throw IllegalStateException("MOB received an empty response. Please try again.")

            parseStructuredResponse(rawJson)
        } catch (e: TimeoutCancellationException) {
            safeLogE("Firebase AI request timed out", e)
            throw IllegalStateException("MOB took too long to respond. Please check your connection and try again.", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseNotConfiguredException) {
            throw e
        } catch (e: Exception) {
            safeLogE("Firebase AI generation failed", e)
            throw IllegalStateException(mapUserFacingAiError(e), e)
        }
    }

    internal fun mapUserFacingAiError(error: Throwable): String {
        val causes = ArrayList<Throwable>(8)
        val seen = HashSet<Throwable>()
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 8 && seen.add(cur)) {
            causes.add(cur)
            cur = cur.cause
            depth++
        }

        val raw = buildString {
            for (cause in causes) {
                if (!cause.message.isNullOrBlank()) {
                    append(cause.message).append(' ')
                }
            }
        }

        val hasTimeoutCause = causes.any {
            it is TimeoutCancellationException || it is SocketTimeoutException
        }
        val hasNetworkCause = causes.any {
            it is UnknownHostException || it is ConnectException || it is IOException
        }
        val isMissingFirebaseInit =
            causes.any { it is FirebaseNotConfiguredException } ||
                raw.contains("FirebaseApp", ignoreCase = true) ||
                raw.contains("initializeApp", ignoreCase = true) ||
                raw.contains("google_app_id", ignoreCase = true)
        val isAppCheckError =
            raw.contains("App Check", ignoreCase = true) ||
                raw.contains("AppCheck", ignoreCase = true) ||
                raw.contains("attestation", ignoreCase = true)
        val isServiceDisabled =
            raw.contains("SERVICE_DISABLED", ignoreCase = true) ||
                raw.contains("has not been used in project", ignoreCase = true) ||
                raw.contains("Generative Language API", ignoreCase = true) ||
                raw.contains("Firebase AI Logic API", ignoreCase = true)
        val isApiKeyError =
            raw.contains("API_KEY_INVALID", ignoreCase = true) ||
                raw.contains("API key not valid", ignoreCase = true) ||
                raw.contains("API key expired", ignoreCase = true) ||
                raw.contains("API key", ignoreCase = true)
        val isForbidden =
            raw.contains("403", ignoreCase = true) ||
                raw.contains("PERMISSION_DENIED", ignoreCase = true)
        val isRateLimited =
            raw.contains("429", ignoreCase = true) ||
                raw.contains("RESOURCE_EXHAUSTED", ignoreCase = true) ||
                raw.contains("quota", ignoreCase = true) ||
                raw.contains("rate limit", ignoreCase = true)

        return when {
            isMissingFirebaseInit ->
                CLOUD_AI_UNCONFIGURED_MESSAGE

            isAppCheckError ->
                CLOUD_AI_APP_CHECK_MESSAGE

            isServiceDisabled ->
                "Cloud AI service is not enabled for this Firebase project right now. Please try again later, or turn off Cloud AI in Settings → Account & Privacy for offline commands."

            isApiKeyError ->
                "Cloud AI API access was rejected for this build. Check the Firebase API key configuration, or turn off Cloud AI in Settings → Account & Privacy for offline commands."

            isForbidden ->
                CLOUD_AI_APP_CHECK_MESSAGE

            isRateLimited ->
                "MOB is getting too many requests right now. Please wait a moment and try again."

            hasTimeoutCause ||
                raw.contains("timed out", ignoreCase = true) ||
                raw.contains("timeout", ignoreCase = true) ->
                "MOB took too long to respond. Please check your connection and try again."

            hasNetworkCause ||
                raw.contains("Unable to resolve host", ignoreCase = true) ||
                raw.contains("Failed to connect", ignoreCase = true) ||
                raw.contains("network", ignoreCase = true) ||
                raw.contains("offline", ignoreCase = true) ->
                "MOB couldn’t reach Cloud AI right now. Check your internet connection or turn off Cloud AI in Settings → Account & Privacy to use offline commands."

            raw.contains("empty response", ignoreCase = true) ||
                raw.contains("unexpected response format", ignoreCase = true) ||
                raw.contains("empty message", ignoreCase = true) ->
                error.message ?: "MOB couldn’t understand that response. Please try again."

            else ->
                "Cloud AI is temporarily unavailable right now. Please try again, or switch off Cloud AI in Settings → Account & Privacy to use offline commands."
        }
    }

    internal fun parseStructuredResponse(rawJson: String): AssistantResponse {
        @Suppress("UNCHECKED_CAST")
        val json = PureJsonCodec.parse(rawJson) as? Map<String, Any?>
            ?: throw IllegalStateException("MOB returned an unexpected response format.")
        val reply = (json["reply"] as? String)?.trim().orEmpty()
        if (reply.isEmpty()) {
            throw IllegalStateException("MOB returned an empty message. Please try again.")
        }

        val modeStr = (json["mode"] as? String) ?: "CONVERSATION"
        val mode = if (modeStr.equals("COMMAND", ignoreCase = true)) {
            InteractionMode.COMMAND
        } else {
            InteractionMode.CONVERSATION
        }

        val actionTypeStr = (json["actionType"] as? String) ?: "NONE"
        val actionType = runCatching { DeviceActionType.valueOf(actionTypeStr) }
            .getOrDefault(DeviceActionType.NONE)
        val actionLabel = (json["actionLabel"] as? String)?.trim().orEmpty()
        val actionPayload = (json["actionPayload"] as? String)?.trim().orEmpty()

        val rawAction = if (actionType != DeviceActionType.NONE && actionLabel.isNotEmpty()) {
            DeviceAction(
                type = actionType,
                label = actionLabel,
                payload = actionPayload
            )
        } else {
            null
        }
        val validatedAction = rawAction?.let { DeviceActionExecutor.validateAndSanitize(it) }

        if (actionType == DeviceActionType.DIAL_PHONE && validatedAction == null) {
            val clarifiedReply = if (reply.contains("?") || reply.contains("clarify", ignoreCase = true)) {
                reply
            } else {
                "$reply Could you confirm the full phone number or contact name you would like me to dial?"
            }
            return AssistantResponse(
                reply = clarifiedReply,
                mode = InteractionMode.CONVERSATION,
                action = null
            )
        }

        return AssistantResponse(
            reply = reply,
            mode = if (validatedAction == null && mode == InteractionMode.COMMAND) {
                InteractionMode.CONVERSATION
            } else {
                mode
            },
            action = validatedAction
        )
    }

    private fun safeLogW(message: String) {
        try {
            Log.w(TAG, message)
        } catch (_: Throwable) {
        }
    }

    private fun safeLogE(message: String, throwable: Throwable? = null) {
        try {
            if (throwable != null) Log.e(TAG, message, throwable) else Log.e(TAG, message)
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val TAG = "FirebaseAssistantSvc"
        const val CLOUD_AI_UNCONFIGURED_MESSAGE =
            "Cloud AI is unavailable because Firebase isn’t configured for this build (missing app/google-services.json). Turn off Cloud AI in Settings → Account & Privacy to use offline phone commands."
        const val CLOUD_AI_APP_CHECK_MESSAGE =
            "Cloud AI verification (Firebase App Check) is not active for this build. Check your Firebase App Check setup, or turn off Cloud AI in Settings → Account & Privacy for offline commands."
    }
}

/**
 * Strictly on-device command & guidance router used when Cloud AI consent is disabled
 * or when operating in local-only privacy mode. Zero network requests are made.
 */
object LocalOfflineAssistant {

    private val TIME_REGEX = Regex("""(?i)\b(\d{1,2})(?::(\d{2}))?\s*(am|pm)?\b""")
    private val CALL_PREFIX_REGEX = Regex("""(?i)^(?:hi\s+mob[,.\s]*)?(?:please\s+)?(?:call|dial|phone|ring)\s+(.+)$""")
    private val ALARM_PREFIX_REGEX = Regex("""(?i).*\b(?:alarm|wake\s+me|medicine)\b.*""")
    private val REMINDER_PREFIX_REGEX = Regex("""(?i)^(?:please\s+)?(?:remind\s+me\s+(?:to\s+)?|save\s+a?\s*reminder\s*(?:to|for)?\s*)(.+)$""")
    private val MAPS_PREFIX_REGEX = Regex("""(?i)^(?:directions\s+to|navigate\s+to|open\s+maps\s+(?:for|to)?|find\s+(?:nearby\s+)?)(.+)$""")

    fun handleLocally(
        userMessage: String,
        language: MobLanguage = MobLanguage.ENGLISH
    ): AssistantResponse {
        val trimmed = userMessage.trim()

        CALL_PREFIX_REGEX.matchEntire(trimmed)?.let { match ->
            val target = match.groupValues[1].trim().trimEnd('.', '!', '?')
            return when (val parsed = PhoneNumberParser.parse(target)) {
                is PhoneParseResult.ValidNumber -> AssistantResponse(
                    reply = "Cloud AI is turned off, so I handled this on your device. Tap Open Dialer to review and call ${parsed.normalizedNumber}.",
                    mode = InteractionMode.COMMAND,
                    action = DeviceAction(
                        type = DeviceActionType.DIAL_PHONE,
                        label = "Open Dialer",
                        payload = parsed.normalizedNumber
                    )
                )
                is PhoneParseResult.ContactName -> AssistantResponse(
                    reply = "Cloud AI is turned off, so I kept this on your device. Tap Open Dialer to choose ${parsed.displayName} from your phone.",
                    mode = InteractionMode.COMMAND,
                    action = DeviceAction(
                        type = DeviceActionType.DIAL_PHONE,
                        label = "Open Dialer",
                        payload = parsed.displayName
                    )
                )
                is PhoneParseResult.AmbiguousOrInvalid -> AssistantResponse(
                    reply = "I didn't open the dialer because that number looks ambiguous (${parsed.reason}). Please say or type the exact 7–15 digit phone number or contact name.",
                    mode = InteractionMode.CONVERSATION,
                    action = null
                )
            }
        }

        if (ALARM_PREFIX_REGEX.matches(trimmed)) {
            val timeMatch = TIME_REGEX.find(trimmed)
            if (timeMatch != null) {
                var hour = timeMatch.groupValues[1].toIntOrNull() ?: -1
                val minute = timeMatch.groupValues[2].toIntOrNull() ?: 0
                val meridiem = timeMatch.groupValues[3].lowercase()
                if (meridiem == "pm" && hour in 1..11) hour += 12
                if (meridiem == "am" && hour == 12) hour = 0
                if (hour in 0..23 && minute in 0..59) {
                    val label = if (trimmed.contains("medicine", ignoreCase = true)) {
                        "Take medicine"
                    } else {
                        "MOB Reminder"
                    }
                    val payload = "%02d:%02d|%s".format(hour, minute, label)
                    return AssistantResponse(
                        reply = "Cloud AI is turned off, so I prepared this alarm locally on your device.",
                        mode = InteractionMode.COMMAND,
                        action = DeviceAction(
                            type = DeviceActionType.SET_ALARM,
                            label = "Set Alarm",
                            payload = payload
                        )
                    )
                }
            }
        }

        REMINDER_PREFIX_REGEX.matchEntire(trimmed)?.let { match ->
            val title = match.groupValues[1].trim().take(80)
            if (title.isNotEmpty()) {
                return AssistantResponse(
                    reply = "Cloud AI is turned off, so I prepared this calendar reminder locally.",
                    mode = InteractionMode.COMMAND,
                    action = DeviceAction(
                        type = DeviceActionType.CREATE_REMINDER,
                        label = "Save Reminder",
                        payload = title
                    )
                )
            }
        }

        MAPS_PREFIX_REGEX.matchEntire(trimmed)?.let { match ->
            val destination = match.groupValues[1].trim().trimEnd('.', '!', '?').take(100)
            if (destination.isNotEmpty()) {
                return AssistantResponse(
                    reply = "Cloud AI is turned off, so I prepared a local Maps shortcut for $destination.",
                    mode = InteractionMode.COMMAND,
                    action = DeviceAction(
                        type = DeviceActionType.OPEN_MAPS,
                        label = "Open Maps",
                        payload = destination
                    )
                )
            }
        }

        return AssistantResponse(
            reply = "Cloud AI is turned off in Privacy settings, so nothing was sent off your device. I can still handle local commands like \"Call 9876543210\", \"Set alarm at 8 PM\", \"Remind me to take medicine\", or \"Directions to pharmacy\" — or you can turn on Cloud AI in Settings → Privacy.",
            mode = InteractionMode.CONVERSATION,
            action = null
        )
    }
}
