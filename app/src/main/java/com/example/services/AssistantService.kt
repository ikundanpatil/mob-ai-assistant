package com.example.services

import android.util.Log
import com.example.BuildConfig
import com.example.backup.PureJsonCodec
import com.example.model.ChatMessage
import com.example.model.DeviceAction
import com.example.model.DeviceActionType
import com.example.model.InteractionMode
import com.example.model.MessageSender
import com.example.model.MobLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

data class AssistantResponse(
    val reply: String,
    val mode: InteractionMode,
    val action: DeviceAction? = null
)

sealed interface AssistantStreamEvent {
    data class PartialReply(val text: String) : AssistantStreamEvent
    data class Completed(val response: AssistantResponse) : AssistantStreamEvent
}

data class AssistantContextSnapshot(
    val userName: String? = null,
    val timezone: String? = TimeZone.getDefault().id,
    val locale: String? = null,
    val deviceCapabilities: List<DeviceActionType> = listOf(
        DeviceActionType.DIAL_PHONE,
        DeviceActionType.SET_ALARM,
        DeviceActionType.CREATE_REMINDER,
        DeviceActionType.OPEN_MAPS
    )
)

sealed class CloudAiException(
    message: String,
    cause: Throwable? = null
) : IllegalStateException(message, cause)

class BackendNotConfiguredException(
    message: String,
    cause: Throwable? = null
) : CloudAiException(message, cause)

class BackendUnavailableException(
    message: String,
    cause: Throwable? = null
) : CloudAiException(message, cause)

class BackendAuthenticationException(
    message: String,
    cause: Throwable? = null
) : CloudAiException(message, cause)

class BackendTimeoutException(
    message: String,
    cause: Throwable? = null
) : CloudAiException(message, cause)

class AiProviderException(
    message: String,
    cause: Throwable? = null
) : CloudAiException(message, cause)

sealed interface BackendUrlValidation {
    data object Empty : BackendUrlValidation
    data class Valid(val normalizedBaseUrl: String) : BackendUrlValidation
    data class Invalid(val reason: String) : BackendUrlValidation
}

/**
 * Service boundary for AI reasoning & command routing,
 * backed by MOB's FastAPI + NVIDIA NIM streaming backend (`POST /v1/ai/chat`).
 */
interface AssistantService {
    suspend fun warmUp() {}

    suspend fun sendMessage(
        userMessage: String,
        history: List<ChatMessage>,
        preferredMode: InteractionMode,
        language: MobLanguage = MobLanguage.ENGLISH
    ): AssistantResponse

    fun streamMessage(
        userMessage: String,
        history: List<ChatMessage>,
        preferredMode: InteractionMode,
        language: MobLanguage = MobLanguage.ENGLISH
    ): Flow<AssistantStreamEvent> = flow {
        val response = sendMessage(userMessage, history, preferredMode, language)
        emit(AssistantStreamEvent.PartialReply(response.reply))
        emit(AssistantStreamEvent.Completed(response))
    }
}

class FastApiAssistantService internal constructor(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val backendUrlProvider: suspend () -> String = { BuildConfig.MOB_BACKEND_URL },
    private val contextSnapshotProvider: suspend () -> AssistantContextSnapshot = { AssistantContextSnapshot() },
    private val authTokenProvider: (suspend () -> String?)? = null,
    private val allowDebugHttp: Boolean = BuildConfig.DEBUG,
    private val streamTimeoutMs: Long = STREAM_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : AssistantService {

    constructor(
        httpClient: OkHttpClient,
        backendUrlProvider: suspend () -> String,
        contextSnapshotProvider: suspend () -> AssistantContextSnapshot = { AssistantContextSnapshot() }
    ) : this(
        httpClient = httpClient,
        backendUrlProvider = backendUrlProvider,
        contextSnapshotProvider = contextSnapshotProvider,
        authTokenProvider = null,
        allowDebugHttp = BuildConfig.DEBUG,
        streamTimeoutMs = STREAM_TIMEOUT_MS,
        ioDispatcher = Dispatchers.IO
    )

    override suspend fun warmUp() {
        // No-op: never triggers Firebase App Check or blocks startup with network errors.
    }

    override suspend fun sendMessage(
        userMessage: String,
        history: List<ChatMessage>,
        preferredMode: InteractionMode,
        language: MobLanguage
    ): AssistantResponse {
        var finalResponse: AssistantResponse? = null
        streamMessage(userMessage, history, preferredMode, language).collect { event ->
            if (event is AssistantStreamEvent.Completed) {
                finalResponse = event.response
            }
        }
        return finalResponse
            ?: throw AiProviderException("MOB received an empty response. Please try again.")
    }

    override fun streamMessage(
        userMessage: String,
        history: List<ChatMessage>,
        preferredMode: InteractionMode,
        language: MobLanguage
    ): Flow<AssistantStreamEvent> = flow {
        val rawUrl = backendUrlProvider().trim()
        val baseUrl = when (val validation = validateBackendUrl(rawUrl, allowDebugHttp = allowDebugHttp)) {
            BackendUrlValidation.Empty -> throw BackendNotConfiguredException(BACKEND_UNCONFIGURED_MESSAGE)
            is BackendUrlValidation.Invalid -> throw BackendNotConfiguredException(validation.reason)
            is BackendUrlValidation.Valid -> validation.normalizedBaseUrl
        }

        val cleanMessage = userMessage.trim()
        if (cleanMessage.isEmpty()) {
            throw AiProviderException("Please enter or speak a message first.")
        }

        val contextSnapshot = runCatching { contextSnapshotProvider() }
            .getOrDefault(AssistantContextSnapshot())
        val requestJson = serializeChatRequest(
            userMessage = cleanMessage,
            history = history,
            preferredMode = preferredMode,
            language = language,
            contextSnapshot = contextSnapshot
        )

        val requestBuilder = Request.Builder()
            .url("$baseUrl/v1/ai/chat")
            .header("Accept", "text/event-stream")
            .header("Cache-Control", "no-store")
            .post(requestJson.toRequestBody(JSON_MEDIA_TYPE))

        val bearerToken = authTokenProvider?.invoke()?.trim()?.takeIf { it.isNotEmpty() }
        if (bearerToken != null) {
            requestBuilder.header("Authorization", "Bearer $bearerToken")
        }

        var activeCall: Call? = null
        var activeResponse: Response? = null
        val jobHandle = currentCoroutineContext()[Job]?.invokeOnCompletion {
            activeCall?.cancel()
        }

        try {
            withTimeout(streamTimeoutMs) {
                val call = httpClient.newCall(requestBuilder.build())
                activeCall = call

                val response = try {
                    call.execute()
                } catch (e: IOException) {
                    currentCoroutineContext().ensureActive()
                    throw mapIoException(e)
                }
                activeResponse = response

                if (!response.isSuccessful) {
                    val errorBody = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
                    throw mapHttpError(response.code, errorBody)
                }

                val body = response.body
                    ?: throw AiProviderException("Cloud AI backend returned an empty response stream. Please try again.")

                var eventName = ""
                val dataLines = mutableListOf<String>()
                var lastEmittedReply = ""
                var completedResponse: AssistantResponse? = null

                suspend fun dispatchSseEvent() {
                    if (dataLines.isEmpty()) {
                        eventName = ""
                        return
                    }
                    val rawData = dataLines.joinToString("\n").trim()
                    val currentEvent = eventName.trim().lowercase(Locale.US)
                    eventName = ""
                    dataLines.clear()
                    if (rawData.isEmpty()) return

                    when (currentEvent) {
                        "delta" -> {
                            val map = runCatching { PureJsonCodec.parse(rawData) as? Map<*, *> }.getOrNull()
                            val partial = (map?.get("reply") as? String)?.trimStart().orEmpty()
                            if (partial.isNotEmpty() && partial != lastEmittedReply) {
                                lastEmittedReply = partial
                                emit(AssistantStreamEvent.PartialReply(partial))
                            }
                        }
                        "final" -> {
                            val parsed = parseBackendResponseJson(rawData)
                            completedResponse = parsed
                            emit(AssistantStreamEvent.Completed(parsed))
                        }
                        "error" -> {
                            val map = runCatching { PureJsonCodec.parse(rawData) as? Map<*, *> }.getOrNull()
                            val code = (map?.get("code") as? String).orEmpty()
                            val serverMessage = (map?.get("message") as? String).orEmpty()
                            throw mapSseErrorEvent(code, serverMessage)
                        }
                        else -> {
                            // Unlabeled event carrying a full response object
                            val parsed = runCatching { parseBackendResponseJson(rawData) }.getOrNull()
                            if (parsed != null) {
                                completedResponse = parsed
                                emit(AssistantStreamEvent.Completed(parsed))
                            }
                        }
                    }
                }

                val reader = BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8))
                try {
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val line = try {
                            reader.readLine()
                        } catch (e: IOException) {
                            currentCoroutineContext().ensureActive()
                            throw mapIoException(e)
                        }
                        if (line == null) break

                        when {
                            line.startsWith(":") -> {
                                // SSE keepalive/comment line; ignore
                            }
                            line.isEmpty() -> {
                                dispatchSseEvent()
                                if (completedResponse != null) break
                            }
                            line.startsWith("event:") -> {
                                eventName = line.substringAfter("event:").trim()
                            }
                            line.startsWith("data:") -> {
                                dataLines += line.substringAfter("data:").removePrefix(" ")
                            }
                        }
                    }
                    if (completedResponse == null && dataLines.isNotEmpty()) {
                        dispatchSseEvent()
                    }
                } finally {
                    runCatching { reader.close() }
                }

                if (completedResponse == null) {
                    throw AiProviderException("Cloud AI response ended before completion. Please try again.")
                }
            }
        } catch (e: TimeoutCancellationException) {
            safeLogE("FastAPI streaming request timed out", e)
            throw BackendTimeoutException(
                "MOB took too long to respond. Please check your connection and try again.",
                e
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: CloudAiException) {
            safeLogE("FastAPI Cloud AI request failed: ${e.javaClass.simpleName}")
            throw e
        } catch (e: Exception) {
            safeLogE("FastAPI Cloud AI unexpected failure", e)
            throw AiProviderException(mapUserFacingAiError(e), e)
        } finally {
            jobHandle?.dispose()
            activeCall?.cancel()
            runCatching { activeResponse?.close() }
        }
    }.flowOn(ioDispatcher)

    internal fun serializeChatRequest(
        userMessage: String,
        history: List<ChatMessage>,
        preferredMode: InteractionMode,
        language: MobLanguage,
        contextSnapshot: AssistantContextSnapshot
    ): String = buildString {
        val recentHistory = history
            .filter { it.content.trim().isNotEmpty() }
            .takeLast(MAX_HISTORY_MESSAGES)

        append('{')
        append("\"messages\":[")
        recentHistory.forEach { msg ->
            val role = if (msg.sender == MessageSender.USER) "user" else "assistant"
            append("{\"role\":")
            appendJsonString(role)
            append(",\"content\":")
            appendJsonString(msg.content.trim().take(MAX_MESSAGE_CHARS))
            append("},")
        }
        append("{\"role\":\"user\",\"content\":")
        appendJsonString(userMessage.trim().take(MAX_MESSAGE_CHARS))
        append("}],")

        append("\"language\":")
        appendJsonString(mapBackendLanguage(language))
        append(',')

        append("\"mode\":")
        appendJsonString(preferredMode.name)
        append(',')

        append("\"context\":{")
        var hasField = false
        contextSnapshot.userName?.trim()?.takeIf { it.isNotEmpty() }?.let { name ->
            append("\"user_name\":")
            appendJsonString(name.take(80))
            hasField = true
        }
        contextSnapshot.timezone?.trim()?.takeIf { it.isNotEmpty() }?.let { tz ->
            if (hasField) append(',')
            append("\"timezone\":")
            appendJsonString(tz.take(64))
            hasField = true
        }
        val localeTag = contextSnapshot.locale?.trim()?.takeIf { it.isNotEmpty() } ?: language.localeTag
        if (hasField) append(',')
        append("\"locale\":")
        appendJsonString(localeTag.take(32))
        append(",\"device_capabilities\":[")
        contextSnapshot.deviceCapabilities.forEachIndexed { idx, cap ->
            if (idx > 0) append(',')
            appendJsonString(cap.name)
        }
        append("]}")
        append('}')
    }

    internal fun parseBackendResponseJson(rawJson: String): AssistantResponse {
        @Suppress("UNCHECKED_CAST")
        val json = PureJsonCodec.parse(rawJson) as? Map<String, Any?>
            ?: throw AiProviderException("MOB returned an unexpected response format.")
        return parseStructuredResponseMap(json)
    }

    internal fun parseStructuredResponse(rawJson: String): AssistantResponse =
        parseBackendResponseJson(rawJson)

    internal fun parseStructuredResponseMap(json: Map<String, Any?>): AssistantResponse {
        val reply = (json["reply"] as? String)?.trim().orEmpty()
        if (reply.isEmpty()) {
            throw AiProviderException("MOB returned an empty message. Please try again.")
        }

        val modeStr = (json["mode"] as? String) ?: "CONVERSATION"
        val mode = if (modeStr.equals("COMMAND", ignoreCase = true)) {
            InteractionMode.COMMAND
        } else {
            InteractionMode.CONVERSATION
        }

        val actionTypeStr = (json["actionType"] as? String)?.trim()?.uppercase(Locale.US) ?: "NONE"
        val actionType = runCatching { DeviceActionType.valueOf(actionTypeStr) }
            .getOrDefault(DeviceActionType.NONE)
        val actionLabel = (json["actionLabel"] as? String)?.trim().orEmpty()
        val actionPayload = convertActionPayloadToString(actionType, json["actionPayload"])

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

    private fun convertActionPayloadToString(
        actionType: DeviceActionType,
        rawPayload: Any?
    ): String {
        if (rawPayload is String) return rawPayload.trim()
        val map = rawPayload as? Map<*, *> ?: return ""
        return when (actionType) {
            DeviceActionType.NONE -> ""
            DeviceActionType.DIAL_PHONE -> {
                val number = (map["phoneNumber"] as? String)
                    ?: (map["phone_number"] as? String)
                    ?: (map["number"] as? String)
                val contact = (map["contactName"] as? String)
                    ?: (map["contact_name"] as? String)
                    ?: (map["name"] as? String)
                number?.trim()?.takeIf { it.isNotEmpty() } ?: contact?.trim().orEmpty()
            }
            DeviceActionType.SET_ALARM -> {
                val hourNum = (map["hour"] as? Number)?.toInt()
                val minuteNum = (map["minute"] as? Number)?.toInt()
                val label = (map["label"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: "MOB Reminder"
                if (hourNum != null && minuteNum != null && hourNum in 0..23 && minuteNum in 0..59) {
                    String.format(Locale.US, "%02d:%02d|%s", hourNum, minuteNum, label)
                } else {
                    val time24 = ((map["time24"] as? String) ?: (map["time"] as? String))?.trim().orEmpty()
                    if (time24.isNotEmpty()) "$time24|$label" else ""
                }
            }
            DeviceActionType.CREATE_REMINDER -> {
                (map["title"] as? String)?.trim().orEmpty()
            }
            DeviceActionType.OPEN_MAPS -> {
                ((map["query"] as? String) ?: (map["destination"] as? String))?.trim().orEmpty()
            }
        }
    }

    private fun mapBackendLanguage(language: MobLanguage): String = when (language) {
        MobLanguage.ENGLISH -> "english"
        MobLanguage.ENGLISH_IN -> "english_in"
        MobLanguage.HINDI -> "hindi"
        MobLanguage.MARATHI,
        MobLanguage.TAMIL -> "english_in"
    }

    private fun mapIoException(e: IOException): CloudAiException {
        val causes = collectCauseChain(e)
        return if (causes.any { it is SocketTimeoutException || it is InterruptedIOException }) {
            BackendTimeoutException(
                "MOB took too long to reach the Cloud AI server. Please check your connection and try again.",
                e
            )
        } else {
            BackendUnavailableException(
                "MOB couldn’t reach the Cloud AI server right now. Check your internet connection and backend URL, or turn off Cloud AI in Settings → Account & Privacy for offline commands.",
                e
            )
        }
    }

    private fun mapHttpError(statusCode: Int, responseBody: String): CloudAiException {
        val detail = extractFastApiErrorDetail(responseBody)
        val detailCode = detail.first
        val detailMessage = detail.second

        return when (statusCode) {
            401, 403 -> BackendAuthenticationException(
                "Cloud AI authentication failed (HTTP $statusCode). Please check your account or backend access configuration."
            )
            408, 504 -> BackendTimeoutException(
                "The Cloud AI backend timed out while generating a response (HTTP $statusCode). Please try again."
            )
            429 -> AiProviderException(
                "Cloud AI is receiving too many requests right now. Please wait a moment and try again."
            )
            503 -> {
                if (detailCode == "nvidia_not_configured") {
                    AiProviderException(
                        "Cloud AI is not configured on the backend server (missing NVIDIA API key). Turn off Cloud AI in Settings → Account & Privacy for offline commands."
                    )
                } else {
                    BackendUnavailableException(
                        detailMessage.takeIf { it.isNotBlank() && it.length <= 180 }
                            ?: "Cloud AI backend is temporarily unavailable (HTTP 503). Please try again shortly."
                    )
                }
            }
            in 300..399 -> BackendUnavailableException(
                "Cloud AI backend redirected unexpectedly (HTTP $statusCode). Verify your HTTPS backend URL."
            )
            in 500..599 -> AiProviderException(
                detailMessage.takeIf { it.isNotBlank() && it.length <= 180 }
                    ?: "The Cloud AI provider returned an error (HTTP $statusCode). Please try again."
            )
            else -> AiProviderException(
                detailMessage.takeIf { it.isNotBlank() && it.length <= 180 }
                    ?: "Cloud AI request could not be completed (HTTP $statusCode). Please try again."
            )
        }
    }

    private fun mapSseErrorEvent(code: String, serverMessage: String): CloudAiException {
        val cleanCode = code.trim().lowercase(Locale.US)
        return when {
            cleanCode == "nvidia_timeout" || cleanCode.contains("timeout") ->
                BackendTimeoutException(
                    "Cloud AI took too long to respond. Please try again."
                )
            cleanCode == "nvidia_auth_error" || cleanCode.contains("auth") ->
                AiProviderException(
                    "Cloud AI provider authentication failed on the backend server. Please check the backend NVIDIA API configuration."
                )
            cleanCode == "nvidia_not_configured" ->
                AiProviderException(
                    "Cloud AI is not configured on the backend server (missing NVIDIA API key)."
                )
            cleanCode == "nvidia_rate_limited" || cleanCode.contains("rate_limit") ->
                AiProviderException(
                    "Cloud AI is receiving too many requests right now. Please wait a moment and try again."
                )
            else ->
                AiProviderException(
                    serverMessage.trim().takeIf { it.isNotEmpty() && it.length <= 180 }
                        ?: "Cloud AI provider encountered an error. Please try again."
                )
        }
    }

    private fun extractFastApiErrorDetail(body: String): Pair<String, String> {
        if (body.isBlank()) return "" to ""
        val root = runCatching { PureJsonCodec.parse(body) as? Map<*, *> }.getOrNull() ?: return "" to ""
        val detail = root["detail"]
        return when (detail) {
            is Map<*, *> -> {
                val code = (detail["code"] as? String)?.trim().orEmpty()
                val msg = (detail["message"] as? String)?.trim().orEmpty()
                code to msg
            }
            is String -> "" to detail.trim()
            else -> {
                val code = (root["code"] as? String)?.trim().orEmpty()
                val msg = (root["message"] as? String)?.trim().orEmpty()
                code to msg
            }
        }
    }

    internal fun mapUserFacingAiError(error: Throwable): String {
        if (error is CloudAiException && !error.message.isNullOrBlank()) {
            return error.message!!
        }
        val causes = collectCauseChain(error)
        val raw = buildString {
            for (cause in causes) {
                if (!cause.message.isNullOrBlank()) {
                    append(cause.message).append(' ')
                }
            }
        }

        val hasTimeoutCause = causes.any {
            it is TimeoutCancellationException || it is SocketTimeoutException || it is InterruptedIOException
        }
        val hasNetworkCause = causes.any {
            it is UnknownHostException || it is ConnectException || it is IOException
        }

        return when {
            causes.any { it is BackendNotConfiguredException } ->
                error.message ?: BACKEND_UNCONFIGURED_MESSAGE

            causes.any { it is BackendAuthenticationException } ->
                error.message ?: "Cloud AI authentication failed. Please check your account or backend access settings."

            hasTimeoutCause ||
                raw.contains("timed out", ignoreCase = true) ||
                raw.contains("timeout", ignoreCase = true) ->
                "MOB took too long to respond. Please check your connection and try again."

            hasNetworkCause ||
                raw.contains("Unable to resolve host", ignoreCase = true) ||
                raw.contains("Failed to connect", ignoreCase = true) ||
                raw.contains("network", ignoreCase = true) ||
                raw.contains("offline", ignoreCase = true) ->
                "MOB couldn’t reach the Cloud AI server right now. Check your internet connection or turn off Cloud AI in Settings → Account & Privacy for offline commands."

            raw.contains("429", ignoreCase = true) ||
                raw.contains("rate limit", ignoreCase = true) ->
                "MOB is getting too many requests right now. Please wait a moment and try again."

            raw.contains("empty response", ignoreCase = true) ||
                raw.contains("unexpected response format", ignoreCase = true) ||
                raw.contains("empty message", ignoreCase = true) ->
                error.message ?: "MOB couldn’t understand that response. Please try again."

            else ->
                "Cloud AI is temporarily unavailable right now. Please try again, or switch off Cloud AI in Settings → Account & Privacy to use offline commands."
        }
    }

    private fun collectCauseChain(error: Throwable): List<Throwable> {
        val causes = ArrayList<Throwable>(8)
        val seen = HashSet<Throwable>()
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 8 && seen.add(cur)) {
            causes.add(cur)
            cur = cur.cause
            depth++
        }
        return causes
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

    private fun safeLogE(message: String, throwable: Throwable? = null) {
        try {
            if (throwable != null) Log.e(TAG, message, throwable) else Log.e(TAG, message)
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val TAG = "FastApiAssistantSvc"
        const val STREAM_TIMEOUT_MS = 75_000L
        private const val MAX_HISTORY_MESSAGES = 12
        private const val MAX_MESSAGE_CHARS = 4_000
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        const val BACKEND_UNCONFIGURED_MESSAGE =
            "Cloud AI backend URL is not configured yet. Set your MOB FastAPI URL in Settings → Assistant Preferences (or MOB_BACKEND_URL), or turn off Cloud AI in Settings → Account & Privacy for offline commands."

        fun validateBackendUrl(
            rawUrl: String,
            allowDebugHttp: Boolean = BuildConfig.DEBUG
        ): BackendUrlValidation {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) return BackendUrlValidation.Empty
            if (trimmed.any { it.isWhitespace() || it.isISOControl() }) {
                return BackendUrlValidation.Invalid(
                    "Cloud AI backend URL contains invalid whitespace or control characters."
                )
            }
            val uri = runCatching { URI(trimmed) }.getOrNull()
                ?: return BackendUrlValidation.Invalid("Cloud AI backend URL is malformed.")
            if (!uri.userInfo.isNullOrEmpty()) {
                return BackendUrlValidation.Invalid(
                    "Cloud AI backend URL must not contain embedded credentials."
                )
            }
            val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
            val host = uri.host?.lowercase(Locale.US).orEmpty()
            if (host.isEmpty()) {
                return BackendUrlValidation.Invalid("Cloud AI backend URL must include a valid host name.")
            }
            if (scheme == "https") {
                return BackendUrlValidation.Valid(trimmed.trimEnd('/'))
            }
            if (allowDebugHttp && scheme == "http" && isAllowedLocalDebugHost(host)) {
                return BackendUrlValidation.Valid(trimmed.trimEnd('/'))
            }
            return BackendUrlValidation.Invalid(
                "Cloud AI backend URL must use HTTPS (received ${scheme.ifEmpty { "no scheme" }})."
            )
        }

        private fun isAllowedLocalDebugHost(host: String): Boolean {
            if (host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2") return true
            val parts = host.split('.')
            if (parts.size != 4) return false
            val octets = parts.map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false
            return octets[0] == 10 ||
                (octets[0] == 192 && octets[1] == 168) ||
                (octets[0] == 172 && octets[1] in 16..31)
        }

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .readTimeout(75, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}

/**
 * Incrementally extracts the top-level `"reply"` string field from a streaming JSON object
 * without requiring complete JSON and without flashing incomplete escape sequences.
 */
internal object StructuredJsonReplyExtractor {

    fun extractPartialReply(rawInput: String): String? {
        var i = skipWhitespaceAndFence(rawInput)
        val n = rawInput.length
        if (i >= n || rawInput[i] != '{') return null
        i++

        while (i < n) {
            i = skipWhitespace(rawInput, i)
            if (i >= n || rawInput[i] == '}') return null
            if (rawInput[i] != '"') return null

            val keyEndAndText = readCompleteJsonString(rawInput, i) ?: return null
            val key = keyEndAndText.first
            i = skipWhitespace(rawInput, keyEndAndText.second)
            if (i >= n || rawInput[i] != ':') return null
            i = skipWhitespace(rawInput, i + 1)
            if (i >= n) return null

            if (key == "reply" && rawInput[i] == '"') {
                return readPartialJsonString(rawInput, i).trimStart()
            }

            i = skipJsonValue(rawInput, i) ?: return null
            i = skipWhitespace(rawInput, i)
            if (i >= n) return null
            when (rawInput[i]) {
                ',' -> i++
                '}' -> return null
                else -> return null
            }
        }
        return null
    }

    private fun skipWhitespaceAndFence(s: String): Int {
        var i = skipWhitespace(s, 0)
        if (s.startsWith("```", startIndex = i)) {
            val nl = s.indexOf('\n', startIndex = i)
            if (nl < 0) return s.length
            i = skipWhitespace(s, nl + 1)
        }
        return i
    }

    private fun skipWhitespace(s: String, start: Int): Int {
        var i = start
        while (i < s.length && s[i].isWhitespace()) i++
        return i
    }

    private fun readCompleteJsonString(s: String, openQuoteIdx: Int): Pair<String, Int>? {
        val sb = StringBuilder()
        var i = openQuoteIdx + 1
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' -> return sb.toString() to (i + 1)
                c == '\\' -> {
                    val consumed = appendEscape(s, i, sb) ?: return null
                    i += consumed
                }
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        return null
    }

    private fun readPartialJsonString(s: String, openQuoteIdx: Int): String {
        val sb = StringBuilder()
        var i = openQuoteIdx + 1
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' -> return sb.toString()
                c == '\\' -> {
                    val consumed = appendEscape(s, i, sb) ?: break
                    i += consumed
                }
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        return sb.toString()
    }

    private fun appendEscape(s: String, escIdx: Int, out: StringBuilder): Int? {
        if (escIdx + 1 >= s.length) return null
        return when (val next = s[escIdx + 1]) {
            '"' -> { out.append('"'); 2 }
            '\\' -> { out.append('\\'); 2 }
            '/' -> { out.append('/'); 2 }
            'b' -> { out.append('\b'); 2 }
            'f' -> { out.append('\u000C'); 2 }
            'n' -> { out.append('\n'); 2 }
            'r' -> { out.append('\r'); 2 }
            't' -> { out.append('\t'); 2 }
            'u' -> {
                if (escIdx + 5 >= s.length) return null
                val hex = s.substring(escIdx + 2, escIdx + 6)
                val code = hex.toIntOrNull(16)
                if (code != null) {
                    out.append(code.toChar())
                } else {
                    out.append("\\u").append(hex)
                }
                6
            }
            else -> { out.append(next); 2 }
        }
    }

    private fun skipJsonValue(s: String, start: Int): Int? {
        val n = s.length
        if (start >= n) return null
        return when (s[start]) {
            '"' -> skipJsonString(s, start)
            '{', '[' -> {
                var depth = 1
                var i = start + 1
                while (i < n && depth > 0) {
                    when (s[i]) {
                        '"' -> i = skipJsonString(s, i) ?: return null
                        '{', '[' -> { depth++; i++ }
                        '}', ']' -> { depth--; i++ }
                        else -> i++
                    }
                }
                if (depth == 0) i else null
            }
            else -> {
                var i = start
                while (i < n && s[i] != ',' && s[i] != '}' && !s[i].isWhitespace()) {
                    i++
                }
                if (i >= n) null else i
            }
        }
    }

    private fun skipJsonString(s: String, openQuoteIdx: Int): Int? {
        var i = openQuoteIdx + 1
        while (i < s.length) {
            when (s[i]) {
                '"' -> return i + 1
                '\\' -> {
                    if (i + 1 >= s.length) return null
                    i += 2
                }
                else -> i++
            }
        }
        return null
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
