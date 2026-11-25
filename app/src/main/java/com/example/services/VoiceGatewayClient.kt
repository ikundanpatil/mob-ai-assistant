package com.example.services

import android.util.Log
import com.example.BuildConfig
import com.example.backup.PureJsonCodec
import com.example.model.TtsProviderMode
import com.example.model.VoiceProfile
import com.google.firebase.appcheck.FirebaseAppCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

data class SttTokenPayload(
    val token: String,
    val wsUrl: String,
    val expiresAtMs: Long
)

sealed interface GatewayResult<out T> {
    data class Success<T>(val value: T) : GatewayResult<T>
    data object Unconfigured : GatewayResult<Nothing>
    data class RateLimited(val retryAfterSeconds: Int?, val message: String) : GatewayResult<Nothing>
    data class Unavailable(
        val message: String,
        val isAuthError: Boolean = false,
        val endpointMissing: Boolean = false
    ) : GatewayResult<Nothing>
}

interface VoiceCatalogGateway {
    fun isValidGatewayUrl(rawUrl: String): Boolean
    suspend fun fetchElevenLabsVoices(gatewayUrl: String): GatewayResult<List<VoiceProfile>>
    suspend fun cloneElevenLabsVoice(
        gatewayUrl: String,
        voiceName: String,
        description: String,
        sampleFile: File,
        mimeType: String,
        speakerConsentConfirmed: Boolean
    ): GatewayResult<VoiceProfile>
    suspend fun deleteCustomVoice(
        gatewayUrl: String,
        voiceId: String
    ): GatewayResult<Unit>
}

sealed interface GatewayUrlValidation {
    data object Empty : GatewayUrlValidation
    data class Valid(val normalizedBaseUrl: String) : GatewayUrlValidation
    data class Invalid(val reason: String) : GatewayUrlValidation
}

/**
 * HTTP client for MOB's optional HTTPS Voice Gateway (ElevenLabs STT tokens, authenticated
 * ElevenLabs voice catalog, and ElevenLabs / Fish Audio TTS).
 *
 * Security & Auth Contract:
 * - **App Check (`X-Firebase-AppCheck`)**: Attests requests originate from the genuine app.
 * - **Firebase ID Token (`Authorization: Bearer <token>`)**: Sent on protected/authenticated gateway
 *   requests whenever the user is signed in, with single-retry forced refresh on HTTP 401.
 * - Third-party provider API keys (ElevenLabs / Fish Audio) stay strictly on the Voice Gateway server.
 */
class VoiceGatewayClient internal constructor(
    val httpClient: OkHttpClient,
    private val appCheckTokenProvider: suspend () -> String?,
    private val idTokenProvider: (suspend () -> String?)? = null,
    private val requireUserAuth: Boolean = false,
    private val refreshIdTokenProvider: (suspend (Boolean) -> String?)? = null,
    private val requireAppCheck: Boolean = false,
    private val refreshAppCheckTokenProvider: (suspend (Boolean) -> String?)? = null
) : VoiceCatalogGateway {

    constructor(
        idTokenProvider: (suspend () -> String?)? = null,
        requireUserAuth: Boolean = false,
        refreshIdTokenProvider: (suspend (Boolean) -> String?)? = null,
        requireAppCheck: Boolean = false,
        refreshAppCheckTokenProvider: (suspend (Boolean) -> String?)? = null
    ) : this(
        httpClient = defaultHttpClient(),
        appCheckTokenProvider = { fetchFirebaseAppCheckToken(forceRefresh = false) },
        idTokenProvider = idTokenProvider,
        requireUserAuth = requireUserAuth,
        refreshIdTokenProvider = refreshIdTokenProvider,
        requireAppCheck = requireAppCheck,
        refreshAppCheckTokenProvider = refreshAppCheckTokenProvider
    )

    fun validateGatewayUrl(rawUrl: String): GatewayUrlValidation {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return GatewayUrlValidation.Empty
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) {
            return GatewayUrlValidation.Invalid("Voice Gateway URL contains invalid whitespace or control characters.")
        }
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return GatewayUrlValidation.Invalid("Voice Gateway URL is malformed.")
        if (!uri.userInfo.isNullOrEmpty()) {
            return GatewayUrlValidation.Invalid("Voice Gateway URL must not contain embedded credentials.")
        }
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        if (host.isEmpty()) {
            return GatewayUrlValidation.Invalid("Voice Gateway URL must include a valid host name.")
        }
        if (scheme == "https") {
            return GatewayUrlValidation.Valid(trimmed.trimEnd('/'))
        }
        if (BuildConfig.DEBUG && scheme == "http" &&
            (host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2")
        ) {
            return GatewayUrlValidation.Valid(trimmed.trimEnd('/'))
        }
        return GatewayUrlValidation.Invalid(
            "Voice Gateway URL must use HTTPS (received ${scheme.ifEmpty { "no scheme" }})."
        )
    }

    override fun isValidGatewayUrl(rawUrl: String): Boolean =
        validateGatewayUrl(rawUrl) is GatewayUrlValidation.Valid

    fun isValidSttWebSocketUrl(rawWsUrl: String): Boolean {
        val trimmed = rawWsUrl.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return false
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        if (!uri.userInfo.isNullOrEmpty()) return false
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase().orEmpty()
        return scheme == "wss" && host.isNotEmpty()
    }

    suspend fun checkGatewayHealth(
        gatewayUrl: String
    ): GatewayResult<Unit> = withContext(Dispatchers.IO) {
        val base = when (val validation = validateGatewayUrl(gatewayUrl)) {
            GatewayUrlValidation.Empty -> return@withContext GatewayResult.Unconfigured
            is GatewayUrlValidation.Invalid -> return@withContext GatewayResult.Unavailable(validation.reason)
            is GatewayUrlValidation.Valid -> validation.normalizedBaseUrl
        }
        val appCheckToken = resolveAppCheckToken(forceRefresh = false)
        val requestBuilder = Request.Builder()
            .url("$base/health")
            .get()
        if (!appCheckToken.isNullOrBlank()) {
            requestBuilder.header("X-Firebase-AppCheck", appCheckToken)
        }
        try {
            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                when {
                    response.code in 300..399 -> GatewayResult.Unavailable(
                        "Voice Gateway health check redirected unexpectedly (HTTP ${response.code})."
                    )
                    response.code == 503 -> GatewayResult.Unavailable(
                        parseServiceUnavailableMessage(
                            response = response,
                            actionLabel = "Voice Gateway",
                            fallbackSuffix = "."
                        )
                    )
                    response.code in TIMEOUT_AND_GATEWAY_CODES -> GatewayResult.Unavailable(
                        "Voice Gateway health check timed out or upstream unavailable (HTTP ${response.code})."
                    )
                    !response.isSuccessful -> GatewayResult.Unavailable(
                        "Voice Gateway health check returned HTTP ${response.code}."
                    )
                    else -> GatewayResult.Success(Unit)
                }
            }
        } catch (e: Exception) {
            safeLogW("Voice Gateway health check failed", e)
            GatewayResult.Unavailable(
                formatNetworkExceptionMessage(e, "Voice Gateway health check unreachable.")
            )
        }
    }

    suspend fun fetchElevenLabsSttToken(
        gatewayUrl: String,
        languageTag: String
    ): GatewayResult<SttTokenPayload> = withContext(Dispatchers.IO) {
        val base = when (val validation = validateGatewayUrl(gatewayUrl)) {
            GatewayUrlValidation.Empty -> return@withContext GatewayResult.Unconfigured
            is GatewayUrlValidation.Invalid -> return@withContext GatewayResult.Unavailable(validation.reason)
            is GatewayUrlValidation.Valid -> validation.normalizedBaseUrl
        }

        val initialToken = resolveIdToken(forceRefresh = false)
        if (requireUserAuth && initialToken.isNullOrBlank()) {
            return@withContext GatewayResult.Unavailable(
                "Firebase user sign-in is required for the Voice Gateway; using Android SpeechRecognizer.",
                isAuthError = true
            )
        }
        val initialAppCheckToken = resolveAppCheckToken(forceRefresh = false)
        if (requireAppCheck && initialAppCheckToken.isNullOrBlank()) {
            return@withContext GatewayResult.Unavailable(
                "Firebase App Check verification unavailable for Voice Gateway; using Android SpeechRecognizer.",
                isAuthError = true
            )
        }

        val bodyJson = buildString {
            append("""{"provider":"elevenlabs","language":""")
            appendJsonString(languageTag)
            append('}')
        }

        fun buildRequest(idToken: String?, appCheckToken: String?): Request {
            val builder = Request.Builder()
                .url("$base/v1/voice/stt-token")
                .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            if (!appCheckToken.isNullOrBlank()) {
                builder.header("X-Firebase-AppCheck", appCheckToken)
            }
            if (!idToken.isNullOrBlank()) {
                builder.header("Authorization", "Bearer $idToken")
            }
            return builder.build()
        }

        try {
            executeWithAuthRefresh(
                initialIdToken = initialToken,
                initialAppCheckToken = initialAppCheckToken,
                allowAppCheckRefresh = true,
                buildRequest = ::buildRequest
            ) { response ->
                when {
                    response.code == 401 -> GatewayResult.Unavailable(
                        "Voice Gateway rejected authentication (HTTP 401); using Android SpeechRecognizer.",
                        isAuthError = true
                    )
                    response.code == 403 -> GatewayResult.Unavailable(
                        "Voice Gateway denied App Check or authorization (HTTP 403); using Android SpeechRecognizer.",
                        isAuthError = true
                    )
                    response.code in 300..399 -> GatewayResult.Unavailable(
                        "Voice Gateway redirected unexpectedly (HTTP ${response.code}); using Android SpeechRecognizer."
                    )
                    response.code == 503 -> GatewayResult.Unavailable(
                        parseServiceUnavailableMessage(
                            response = response,
                            actionLabel = "Cloud speech-to-text",
                            fallbackSuffix = "; using Android SpeechRecognizer."
                        )
                    )
                    response.code in TIMEOUT_AND_GATEWAY_CODES -> GatewayResult.Unavailable(
                        "Voice Gateway timed out (HTTP ${response.code}); using Android SpeechRecognizer."
                    )
                    response.code == 429 -> {
                        val retryAfter = response.header("Retry-After")?.toIntOrNull()
                        GatewayResult.RateLimited(
                            retryAfterSeconds = retryAfter,
                            message = "Voice Gateway rate limit reached; using Android SpeechRecognizer."
                        )
                    }
                    !response.isSuccessful -> GatewayResult.Unavailable(
                        "Voice Gateway returned HTTP ${response.code}; using Android SpeechRecognizer."
                    )
                    else -> {
                        val raw = response.body?.string().orEmpty()
                        val fields = parseTopLevelJsonFields(raw)
                            ?: return@executeWithAuthRefresh GatewayResult.Unavailable(
                                "Voice Gateway returned malformed STT token JSON."
                            )
                        val token = fields.strings["token"]?.trim().orEmpty()
                        if (token.isEmpty()) {
                            return@executeWithAuthRefresh GatewayResult.Unavailable(
                                "Voice Gateway returned an empty STT token."
                            )
                        }
                        val providedWsUrl = fields.strings["wsUrl"]?.trim().orEmpty()
                        val wsUrl = if (providedWsUrl.isEmpty()) {
                            "wss://api.elevenlabs.io/v1/speech-to-text/realtime?model_id=scribe_v2_realtime&audio_format=pcm_16000&token=$token"
                        } else {
                            if (!isValidSttWebSocketUrl(providedWsUrl)) {
                                return@executeWithAuthRefresh GatewayResult.Unavailable(
                                    "Voice Gateway returned an invalid or insecure STT WebSocket URL (wss:// required)."
                                )
                            }
                            providedWsUrl
                        }
                        val expiresAt = fields.longs["expiresAt"] ?: (System.currentTimeMillis() + 60_000L)
                        GatewayResult.Success(SttTokenPayload(token, wsUrl, expiresAt))
                    }
                }
            }
        } catch (e: Exception) {
            safeLogW("Failed to reach Voice Gateway for STT token", e)
            GatewayResult.Unavailable(
                formatNetworkExceptionMessage(e, "Voice Gateway unreachable; using Android SpeechRecognizer.")
            )
        }
    }

    override suspend fun fetchElevenLabsVoices(
        gatewayUrl: String
    ): GatewayResult<List<VoiceProfile>> = withContext(Dispatchers.IO) {
        val base = when (val validation = validateGatewayUrl(gatewayUrl)) {
            GatewayUrlValidation.Empty -> return@withContext GatewayResult.Unconfigured
            is GatewayUrlValidation.Invalid -> return@withContext GatewayResult.Unavailable(validation.reason)
            is GatewayUrlValidation.Valid -> validation.normalizedBaseUrl
        }

        val initialToken = resolveIdToken(forceRefresh = false)
        if (initialToken.isNullOrBlank()) {
            return@withContext GatewayResult.Unavailable(
                "Sign in with Google to load personal ElevenLabs voices.",
                isAuthError = true
            )
        }
        val initialAppCheckToken = resolveAppCheckToken(forceRefresh = false)
        if (requireAppCheck && initialAppCheckToken.isNullOrBlank()) {
            return@withContext GatewayResult.Unavailable(
                "Firebase App Check verification unavailable. Please try again in a moment.",
                isAuthError = true
            )
        }

        fun buildRequest(idToken: String?, appCheckToken: String?): Request {
            val builder = Request.Builder()
                .url("$base/v1/voice/voices")
                .get()
            if (!appCheckToken.isNullOrBlank()) {
                builder.header("X-Firebase-AppCheck", appCheckToken)
            }
            if (!idToken.isNullOrBlank()) {
                builder.header("Authorization", "Bearer $idToken")
            }
            return builder.build()
        }

        try {
            executeWithAuthRefresh(
                initialIdToken = initialToken,
                initialAppCheckToken = initialAppCheckToken,
                allowAppCheckRefresh = true,
                buildRequest = ::buildRequest
            ) { response ->
                when {
                    response.code == 401 -> GatewayResult.Unavailable(
                        "Your Google session expired or was rejected (HTTP 401). Please sign in again.",
                        isAuthError = true
                    )
                    response.code == 403 -> GatewayResult.Unavailable(
                        "Voice Gateway denied App Check or account authorization (HTTP 403).",
                        isAuthError = true
                    )
                    response.code in 300..399 -> GatewayResult.Unavailable(
                        "Voice Gateway redirected unexpectedly (HTTP ${response.code}); redirects are blocked for security."
                    )
                    response.code in setOf(404, 405, 501) -> GatewayResult.Unavailable(
                        "Your Voice Gateway does not expose the voice catalog endpoint (GET /v1/voice/voices, HTTP ${response.code}).",
                        endpointMissing = true
                    )
                    response.code == 503 -> GatewayResult.Unavailable(
                        parseServiceUnavailableMessage(
                            response = response,
                            actionLabel = "ElevenLabs voice catalog",
                            fallbackSuffix = "."
                        )
                    )
                    response.code in TIMEOUT_AND_GATEWAY_CODES -> GatewayResult.Unavailable(
                        "Voice catalog request timed out or upstream unavailable (HTTP ${response.code})."
                    )
                    response.code == 429 -> {
                        val retryAfter = response.header("Retry-After")?.toIntOrNull()
                        GatewayResult.RateLimited(
                            retryAfterSeconds = retryAfter,
                            message = "Voice catalog rate limit reached. Please wait a moment and try again."
                        )
                    }
                    !response.isSuccessful -> GatewayResult.Unavailable(
                        "Voice Gateway returned HTTP ${response.code} while loading voices."
                    )
                    else -> {
                        val raw = response.body?.string().orEmpty()
                        val voices = parseVoiceCatalogJson(raw, base)
                            ?: return@executeWithAuthRefresh GatewayResult.Unavailable(
                                "Voice Gateway returned malformed voice catalog JSON."
                            )
                        GatewayResult.Success(voices)
                    }
                }
            }
        } catch (e: Exception) {
            safeLogW("Failed to reach Voice Gateway for voice catalog", e)
            GatewayResult.Unavailable(
                formatNetworkExceptionMessage(e, "Network error while loading voices from Voice Gateway.")
            )
        }
    }

    override suspend fun cloneElevenLabsVoice(
        gatewayUrl: String,
        voiceName: String,
        description: String,
        sampleFile: File,
        mimeType: String,
        speakerConsentConfirmed: Boolean
    ): GatewayResult<VoiceProfile> = withContext(Dispatchers.IO) {
        val base = when (val validation = validateGatewayUrl(gatewayUrl)) {
            GatewayUrlValidation.Empty -> return@withContext GatewayResult.Unconfigured
            is GatewayUrlValidation.Invalid -> return@withContext GatewayResult.Unavailable(validation.reason)
            is GatewayUrlValidation.Valid -> validation.normalizedBaseUrl
        }
        if (!speakerConsentConfirmed) {
            return@withContext GatewayResult.Unavailable(
                "Speaker consent must be confirmed before uploading a voice sample."
            )
        }
        val cleanName = voiceName.trim()
        if (cleanName.isEmpty() || cleanName.length > MAX_VOICE_NAME_CHARS) {
            return@withContext GatewayResult.Unavailable(
                "Enter a custom voice name between 1 and $MAX_VOICE_NAME_CHARS characters."
            )
        }
        if (!sampleFile.exists() || !sampleFile.isFile) {
            return@withContext GatewayResult.Unavailable("Voice sample file is missing.")
        }
        val sizeBytes = sampleFile.length()
        if (sizeBytes < VoiceSampleValidator.MIN_CLONE_SAMPLE_BYTES) {
            return@withContext GatewayResult.Unavailable(
                "Voice sample is too short or empty. Record or choose a clearer audio clip."
            )
        }
        if (sizeBytes > VoiceSampleValidator.MAX_CLONE_SAMPLE_BYTES) {
            return@withContext GatewayResult.Unavailable(
                "Voice sample exceeds the 10 MB upload limit."
            )
        }
        val cleanMime = mimeType.trim().lowercase()
        val mediaType = cleanMime.toMediaTypeOrNull()
        if (mediaType == null || !VoiceSampleValidator.isAllowedAudioMime(cleanMime)) {
            return@withContext GatewayResult.Unavailable(
                "Unsupported audio format. Choose MP3, WAV, M4A, AAC, OGG, FLAC, or WebM."
            )
        }

        val initialToken = resolveIdToken(forceRefresh = false)
        if (initialToken.isNullOrBlank()) {
            return@withContext GatewayResult.Unavailable(
                "Sign in with Google to create a custom ElevenLabs voice.",
                isAuthError = true
            )
        }
        val initialAppCheckToken = resolveAppCheckToken(forceRefresh = false)
        if (requireAppCheck && initialAppCheckToken.isNullOrBlank()) {
            return@withContext GatewayResult.Unavailable(
                "Firebase App Check verification unavailable for voice cloning.",
                isAuthError = true
            )
        }
        val safeFileName = VoiceSampleValidator.sanitizeFileName(sampleFile.name)
        val cleanDescription = description.trim().take(MAX_VOICE_DESC_CHARS)

        fun buildRequest(idToken: String?, appCheckToken: String?): Request {
            val multipartBuilder = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("name", cleanName)
                .addFormDataPart("speakerConsentConfirmed", "true")
            if (cleanDescription.isNotEmpty()) {
                multipartBuilder.addFormDataPart("description", cleanDescription)
            }
            multipartBuilder.addFormDataPart(
                "file",
                safeFileName,
                sampleFile.asRequestBody(mediaType)
            )
            val builder = Request.Builder()
                .url("$base/v1/voice/clone")
                .post(multipartBuilder.build())
            if (!appCheckToken.isNullOrBlank()) {
                builder.header("X-Firebase-AppCheck", appCheckToken)
            }
            if (!idToken.isNullOrBlank()) {
                builder.header("Authorization", "Bearer $idToken")
            }
            return builder.build()
        }

        try {
            executeWithAuthRefresh(
                initialIdToken = initialToken,
                initialAppCheckToken = initialAppCheckToken,
                allowAppCheckRefresh = true,
                buildRequest = ::buildRequest
            ) { response ->
                when {
                    response.code == 401 -> GatewayResult.Unavailable(
                        "Your Google session expired or was rejected (HTTP 401). Please sign in again.",
                        isAuthError = true
                    )
                    response.code == 403 -> GatewayResult.Unavailable(
                        "Voice Gateway denied App Check or account authorization for voice cloning (HTTP 403).",
                        isAuthError = true
                    )
                    response.code in 300..399 -> GatewayResult.Unavailable(
                        "Voice Gateway redirected unexpectedly (HTTP ${response.code}); redirects are blocked for security."
                    )
                    response.code in setOf(404, 405, 501) -> GatewayResult.Unavailable(
                        "Your Voice Gateway does not expose voice cloning yet (POST /v1/voice/clone, HTTP ${response.code}).",
                        endpointMissing = true
                    )
                    response.code == 413 -> GatewayResult.Unavailable(
                        "Voice sample is too large for the Voice Gateway (HTTP 413)."
                    )
                    response.code == 415 || response.code == 422 -> GatewayResult.Unavailable(
                        "Voice Gateway rejected the audio sample format or quality (HTTP ${response.code})."
                    )
                    response.code == 503 -> GatewayResult.Unavailable(
                        parseServiceUnavailableMessage(
                            response = response,
                            actionLabel = "Cloud voice cloning",
                            fallbackSuffix = "."
                        )
                    )
                    response.code in TIMEOUT_AND_GATEWAY_CODES -> GatewayResult.Unavailable(
                        "Voice cloning request timed out or upstream unavailable (HTTP ${response.code})."
                    )
                    response.code == 429 -> {
                        val retryAfter = response.header("Retry-After")?.toIntOrNull()
                        GatewayResult.RateLimited(
                            retryAfterSeconds = retryAfter,
                            message = "Voice cloning rate limit reached. Please wait a moment and try again."
                        )
                    }
                    !response.isSuccessful -> GatewayResult.Unavailable(
                        "Voice cloning failed with HTTP ${response.code}."
                    )
                    else -> {
                        val raw = response.body?.string().orEmpty()
                        val created = parseCreatedCustomVoiceJson(raw, base, cleanName, cleanDescription)
                            ?: return@executeWithAuthRefresh GatewayResult.Unavailable(
                                "Voice Gateway returned malformed cloned voice JSON."
                            )
                        GatewayResult.Success(created)
                    }
                }
            }
        } catch (e: Exception) {
            safeLogW("Failed to upload voice sample for cloning", e)
            GatewayResult.Unavailable(
                formatNetworkExceptionMessage(e, "Network error while uploading voice sample.")
            )
        }
    }

    override suspend fun deleteCustomVoice(
        gatewayUrl: String,
        voiceId: String
    ): GatewayResult<Unit> = withContext(Dispatchers.IO) {
        val base = when (val validation = validateGatewayUrl(gatewayUrl)) {
            GatewayUrlValidation.Empty -> return@withContext GatewayResult.Unconfigured
            is GatewayUrlValidation.Invalid -> return@withContext GatewayResult.Unavailable(validation.reason)
            is GatewayUrlValidation.Valid -> validation.normalizedBaseUrl
        }
        val cleanVoiceId = voiceId.trim()
        if (cleanVoiceId.isEmpty()) {
            return@withContext GatewayResult.Unavailable("Voice ID is required to delete a custom voice.")
        }
        val initialToken = resolveIdToken(forceRefresh = false)
        if (initialToken.isNullOrBlank()) {
            return@withContext GatewayResult.Unavailable(
                "Sign in with Google to delete custom ElevenLabs voices.",
                isAuthError = true
            )
        }
        val initialAppCheckToken = resolveAppCheckToken(forceRefresh = false)
        if (requireAppCheck && initialAppCheckToken.isNullOrBlank()) {
            return@withContext GatewayResult.Unavailable(
                "Firebase App Check verification unavailable for voice deletion.",
                isAuthError = true
            )
        }
        val encodedVoiceId = URLEncoder.encode(cleanVoiceId, "UTF-8").replace("+", "%20")

        fun buildRequest(idToken: String?, appCheckToken: String?): Request {
            val builder = Request.Builder()
                .url("$base/v1/voice/$encodedVoiceId")
                .delete()
            if (!appCheckToken.isNullOrBlank()) {
                builder.header("X-Firebase-AppCheck", appCheckToken)
            }
            if (!idToken.isNullOrBlank()) {
                builder.header("Authorization", "Bearer $idToken")
            }
            return builder.build()
        }

        try {
            executeWithAuthRefresh(
                initialIdToken = initialToken,
                initialAppCheckToken = initialAppCheckToken,
                allowAppCheckRefresh = true,
                buildRequest = ::buildRequest
            ) { response ->
                when {
                    response.code == 401 -> GatewayResult.Unavailable(
                        "Your Google session expired or was rejected (HTTP 401). Please sign in again.",
                        isAuthError = true
                    )
                    response.code == 403 -> GatewayResult.Unavailable(
                        "You are not authorized to delete this voice profile (HTTP 403).",
                        isAuthError = true
                    )
                    response.code in 300..399 -> GatewayResult.Unavailable(
                        "Voice Gateway redirected unexpectedly (HTTP ${response.code}); redirects are blocked for security."
                    )
                    response.code in setOf(404, 405, 501) -> GatewayResult.Unavailable(
                        "Voice Gateway does not support remote voice deletion (DELETE /v1/voice/{voiceId}, HTTP ${response.code}).",
                        endpointMissing = true
                    )
                    response.code == 503 -> GatewayResult.Unavailable(
                        parseServiceUnavailableMessage(
                            response = response,
                            actionLabel = "Custom voice deletion",
                            fallbackSuffix = "."
                        )
                    )
                    response.code in TIMEOUT_AND_GATEWAY_CODES -> GatewayResult.Unavailable(
                        "Voice deletion request timed out or upstream unavailable (HTTP ${response.code})."
                    )
                    response.code == 429 -> {
                        val retryAfter = response.header("Retry-After")?.toIntOrNull()
                        GatewayResult.RateLimited(
                            retryAfterSeconds = retryAfter,
                            message = "Voice deletion rate limit reached. Please wait a moment."
                        )
                    }
                    !response.isSuccessful -> GatewayResult.Unavailable(
                        "Failed to delete custom voice on Voice Gateway (HTTP ${response.code})."
                    )
                    else -> GatewayResult.Success(Unit)
                }
            }
        } catch (e: Exception) {
            safeLogW("Failed to delete custom voice on Voice Gateway", e)
            GatewayResult.Unavailable(
                formatNetworkExceptionMessage(e, "Network error while deleting custom voice.")
            )
        }
    }

    suspend fun streamTtsAudioToFile(
        gatewayUrl: String,
        provider: TtsProviderMode,
        text: String,
        languageTag: String,
        speechRate: Float,
        targetFile: File,
        voiceId: String? = null
    ): GatewayResult<File> = withContext(Dispatchers.IO) {
        val base = when (val validation = validateGatewayUrl(gatewayUrl)) {
            GatewayUrlValidation.Empty -> return@withContext GatewayResult.Unconfigured
            is GatewayUrlValidation.Invalid -> return@withContext GatewayResult.Unavailable(validation.reason)
            is GatewayUrlValidation.Valid -> validation.normalizedBaseUrl
        }
        val providerKey = when (provider) {
            TtsProviderMode.ELEVENLABS -> "elevenlabs"
            TtsProviderMode.FISH_AUDIO -> "fish_audio"
            TtsProviderMode.ANDROID_NATIVE -> return@withContext GatewayResult.Unconfigured
        }

        val cleanVoiceId = if (provider == TtsProviderMode.ELEVENLABS) {
            voiceId?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val needsAuth = requireUserAuth || cleanVoiceId != null
        val initialToken = resolveIdToken(forceRefresh = false)
        if (needsAuth && initialToken.isNullOrBlank()) {
            return@withContext GatewayResult.Unavailable(
                "Firebase user sign-in is required for Voice Gateway TTS; using Android TextToSpeech.",
                isAuthError = true
            )
        }
        val initialAppCheckToken = resolveAppCheckToken(forceRefresh = false)
        if (requireAppCheck && initialAppCheckToken.isNullOrBlank()) {
            return@withContext GatewayResult.Unavailable(
                "Firebase App Check verification unavailable for Voice Gateway TTS; using Android TextToSpeech.",
                isAuthError = true
            )
        }

        val bodyJson = buildString {
            append("""{"provider":""")
            appendJsonString(providerKey)
            append(""","text":""")
            appendJsonString(text)
            append(""","language":""")
            appendJsonString(languageTag)
            append(""","speechRate":""")
            append(speechRate.toDouble())
            if (cleanVoiceId != null) {
                append(""","voiceId":""")
                appendJsonString(cleanVoiceId)
            }
            append('}')
        }

        fun buildRequest(idToken: String?, appCheckToken: String?): Request {
            val builder = Request.Builder()
                .url("$base/v1/voice/tts")
                .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            if (!appCheckToken.isNullOrBlank()) {
                builder.header("X-Firebase-AppCheck", appCheckToken)
            }
            if (!idToken.isNullOrBlank()) {
                builder.header("Authorization", "Bearer $idToken")
            }
            return builder.build()
        }

        val stagingFile = File(targetFile.parentFile ?: File("."), "${targetFile.name}.tmp")
        try {
            executeWithAuthRefresh(
                initialIdToken = initialToken,
                initialAppCheckToken = initialAppCheckToken,
                allowAppCheckRefresh = true,
                buildRequest = ::buildRequest
            ) { response ->
                when {
                    response.code == 401 -> GatewayResult.Unavailable(
                        "Voice Gateway rejected authentication (HTTP 401); using Android TextToSpeech.",
                        isAuthError = true
                    )
                    response.code == 403 -> GatewayResult.Unavailable(
                        "Voice Gateway denied App Check or authorization (HTTP 403); using Android TextToSpeech.",
                        isAuthError = true
                    )
                    response.code in 300..399 -> GatewayResult.Unavailable(
                        "Voice Gateway TTS redirected unexpectedly (HTTP ${response.code}); using Android TextToSpeech."
                    )
                    response.code in setOf(404, 405, 501) -> GatewayResult.Unavailable(
                        "Voice Gateway TTS endpoint is unavailable (HTTP ${response.code}); using Android TextToSpeech.",
                        endpointMissing = true
                    )
                    response.code == 503 -> GatewayResult.Unavailable(
                        parseServiceUnavailableMessage(
                            response = response,
                            actionLabel = "Cloud voice synthesis",
                            fallbackSuffix = "; using Android TextToSpeech."
                        )
                    )
                    response.code in TIMEOUT_AND_GATEWAY_CODES -> GatewayResult.Unavailable(
                        "Voice Gateway TTS timed out (HTTP ${response.code}); using Android TextToSpeech."
                    )
                    response.code == 429 -> {
                        val retryAfter = response.header("Retry-After")?.toIntOrNull()
                        GatewayResult.RateLimited(
                            retryAfterSeconds = retryAfter,
                            message = "${provider.label} rate limit reached; using Android TextToSpeech."
                        )
                    }
                    !response.isSuccessful -> GatewayResult.Unavailable(
                        "Voice Gateway TTS returned HTTP ${response.code}; using Android TextToSpeech."
                    )
                    else -> writeAudioResponseToFile(
                        response = response,
                        targetFile = targetFile,
                        stagingFile = stagingFile,
                        emptyErrorMessage = "Empty audio stream from Voice Gateway.",
                        unexpectedTypeErrorPrefix = "Voice Gateway returned unexpected TTS content type"
                    )
                }
            }
        } catch (e: Exception) {
            if (stagingFile.exists()) stagingFile.delete()
            if (targetFile.exists()) targetFile.delete()
            safeLogW("Failed to stream TTS from Voice Gateway", e)
            GatewayResult.Unavailable(
                formatNetworkExceptionMessage(e, "Voice Gateway TTS unavailable; using Android TextToSpeech.")
            )
        }
    }

    suspend fun downloadPreviewAudioToFile(
        gatewayUrl: String,
        previewUrl: String,
        targetFile: File
    ): GatewayResult<File> = withContext(Dispatchers.IO) {
        val cleanGateway = (validateGatewayUrl(gatewayUrl) as? GatewayUrlValidation.Valid)?.normalizedBaseUrl
        val rawPreview = previewUrl.trim()
        val resolvedPreviewInput = when {
            rawPreview.isEmpty() -> ""
            rawPreview.startsWith("/") && cleanGateway != null -> "$cleanGateway$rawPreview"
            else -> rawPreview
        }
        val cleanPreview = when (val v = validateGatewayUrl(resolvedPreviewInput)) {
            GatewayUrlValidation.Empty -> return@withContext GatewayResult.Unavailable("Voice preview URL is missing.")
            is GatewayUrlValidation.Invalid -> return@withContext GatewayResult.Unavailable(v.reason)
            is GatewayUrlValidation.Valid -> v.normalizedBaseUrl
        }
        val attachGatewayAuth = cleanGateway != null && isSameOrigin(cleanGateway, cleanPreview)

        val initialToken = if (attachGatewayAuth) {
            val tok = resolveIdToken(forceRefresh = false)
            if (tok.isNullOrBlank()) {
                return@withContext GatewayResult.Unavailable(
                    "Sign in with Google to preview voices from this Voice Gateway.",
                    isAuthError = true
                )
            }
            tok
        } else {
            null
        }
        val initialAppCheckToken = if (attachGatewayAuth) {
            resolveAppCheckToken(forceRefresh = false).also { tok ->
                if (requireAppCheck && tok.isNullOrBlank()) {
                    return@withContext GatewayResult.Unavailable(
                        "Firebase App Check verification unavailable to preview voices.",
                        isAuthError = true
                    )
                }
            }
        } else {
            null
        }

        fun buildRequest(idToken: String?, appCheckToken: String?): Request {
            val builder = Request.Builder().url(cleanPreview).get()
            if (attachGatewayAuth) {
                if (!appCheckToken.isNullOrBlank()) {
                    builder.header("X-Firebase-AppCheck", appCheckToken)
                }
                if (!idToken.isNullOrBlank()) {
                    builder.header("Authorization", "Bearer $idToken")
                }
            }
            return builder.build()
        }

        val stagingFile = File(targetFile.parentFile ?: File("."), "${targetFile.name}.tmp")
        try {
            if (attachGatewayAuth) {
                executeWithAuthRefresh(
                    initialIdToken = initialToken,
                    initialAppCheckToken = initialAppCheckToken,
                    allowAppCheckRefresh = true,
                    buildRequest = ::buildRequest
                ) { response ->
                    mapPreviewAudioResponse(response, targetFile, stagingFile)
                }
            } else {
                httpClient.newCall(buildRequest(null, null)).execute().use { response ->
                    mapPreviewAudioResponse(response, targetFile, stagingFile)
                }
            }
        } catch (e: Exception) {
            if (stagingFile.exists()) stagingFile.delete()
            if (targetFile.exists()) targetFile.delete()
            safeLogW("Failed to download voice preview", e)
            GatewayResult.Unavailable(
                formatNetworkExceptionMessage(e, "Network error while loading voice preview.")
            )
        }
    }

    private fun mapPreviewAudioResponse(
        response: Response,
        targetFile: File,
        stagingFile: File
    ): GatewayResult<File> = when {
        response.code == 401 -> GatewayResult.Unavailable(
            "Voice preview authentication rejected (HTTP 401).",
            isAuthError = true
        )
        response.code == 403 -> GatewayResult.Unavailable(
            "Voice preview access denied (HTTP 403).",
            isAuthError = true
        )
        response.code in 300..399 -> GatewayResult.Unavailable(
            "Voice preview redirected unexpectedly (HTTP ${response.code})."
        )
        response.code in setOf(404, 405, 501) -> GatewayResult.Unavailable(
            "Voice preview audio endpoint is unavailable (HTTP ${response.code}).",
            endpointMissing = true
        )
        response.code == 503 -> GatewayResult.Unavailable(
            parseServiceUnavailableMessage(
                response = response,
                actionLabel = "Voice preview",
                fallbackSuffix = "."
            )
        )
        response.code in TIMEOUT_AND_GATEWAY_CODES -> GatewayResult.Unavailable(
            "Voice preview request timed out or upstream unavailable (HTTP ${response.code})."
        )
        response.code == 429 -> {
            val retryAfter = response.header("Retry-After")?.toIntOrNull()
            GatewayResult.RateLimited(
                retryAfterSeconds = retryAfter,
                message = "Voice preview rate limit reached. Please wait a moment."
            )
        }
        !response.isSuccessful -> GatewayResult.Unavailable(
            "Voice preview returned HTTP ${response.code}."
        )
        else -> writeAudioResponseToFile(
            response = response,
            targetFile = targetFile,
            stagingFile = stagingFile,
            emptyErrorMessage = "Voice preview returned an empty audio stream.",
            unexpectedTypeErrorPrefix = "Voice preview returned unexpected content type"
        )
    }

    private suspend fun resolveIdToken(forceRefresh: Boolean): String? {
        val refresh = refreshIdTokenProvider
        return if (refresh != null) {
            runCatching { refresh.invoke(forceRefresh) }.getOrNull()
        } else {
            runCatching { idTokenProvider?.invoke() }.getOrNull()
        }
    }

    private suspend fun resolveAppCheckToken(forceRefresh: Boolean): String? {
        val refresh = refreshAppCheckTokenProvider
        return if (forceRefresh && refresh != null) {
            runCatching { refresh.invoke(true) }.getOrNull()
        } else {
            runCatching { appCheckTokenProvider() }.getOrNull()
        }
    }

    private fun looksLikeAppCheckRejection(response: Response): Boolean {
        val reasonHeader = response.header("X-Mob-Auth-Reason")?.trim().orEmpty()
        if (reasonHeader.equals("app_check", ignoreCase = true)) return true
        if (reasonHeader.equals("voice_forbidden", ignoreCase = true)) return false
        val snippet = runCatching { response.peekBody(1024L).string() }.getOrNull().orEmpty().lowercase()
        if (snippet.contains("voice_forbidden")) return false
        return snippet.contains("app_check") || snippet.contains("appcheck")
    }

    private fun parseServiceUnavailableMessage(
        response: Response,
        actionLabel: String,
        fallbackSuffix: String
    ): String {
        val raw = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
        val fields = parseTopLevelJsonFields(raw)
        val errorCode = fields?.strings?.get("error")?.trim().orEmpty()
        val serverMessage = fields?.strings?.get("message")?.trim().orEmpty()
        return when (errorCode) {
            "provider_not_configured" ->
                "Cloud voice requires ELEVENLABS_API_KEY configuration on the Voice Gateway server (HTTP 503)$fallbackSuffix"
            "default_voice_not_configured" ->
                "Cloud default voice is not configured on Voice Gateway (HTTP 503)$fallbackSuffix"
            else -> if (serverMessage.isNotEmpty()) {
                val base = serverMessage.trimEnd('.')
                "$base (HTTP 503)$fallbackSuffix"
            } else {
                "$actionLabel requires configuration or is temporarily unavailable (HTTP 503)$fallbackSuffix"
            }
        }
    }

    private fun formatNetworkExceptionMessage(e: Exception, fallback: String): String = when (e) {
        is SocketTimeoutException, is InterruptedIOException ->
            "Voice Gateway request timed out. Falling back cleanly."
        else -> e.localizedMessage ?: fallback
    }

    private suspend fun <T> executeWithAuthRefresh(
        initialIdToken: String?,
        initialAppCheckToken: String?,
        allowAppCheckRefresh: Boolean,
        buildRequest: (idToken: String?, appCheckToken: String?) -> Request,
        handleResponse: (Response) -> GatewayResult<T>
    ): GatewayResult<T> {
        httpClient.newCall(buildRequest(initialIdToken, initialAppCheckToken)).execute().use { firstResponse ->
            if (firstResponse.code == 401 && !initialIdToken.isNullOrBlank() && refreshIdTokenProvider != null) {
                val refreshedId = resolveIdToken(forceRefresh = true)
                if (!refreshedId.isNullOrBlank()) {
                    firstResponse.close()
                    httpClient.newCall(buildRequest(refreshedId, initialAppCheckToken)).execute().use { retryResponse ->
                        return handleResponse(retryResponse)
                    }
                }
            }
            if (firstResponse.code == 403 &&
                allowAppCheckRefresh &&
                refreshAppCheckTokenProvider != null &&
                looksLikeAppCheckRejection(firstResponse)
            ) {
                val refreshedAppCheck = resolveAppCheckToken(forceRefresh = true)
                if (!refreshedAppCheck.isNullOrBlank() && refreshedAppCheck != initialAppCheckToken) {
                    firstResponse.close()
                    httpClient.newCall(buildRequest(initialIdToken, refreshedAppCheck)).execute().use { retryResponse ->
                        return handleResponse(retryResponse)
                    }
                }
            }
            return handleResponse(firstResponse)
        }
    }

    private fun writeAudioResponseToFile(
        response: Response,
        targetFile: File,
        stagingFile: File,
        emptyErrorMessage: String,
        unexpectedTypeErrorPrefix: String
    ): GatewayResult<File> {
        val body = response.body
            ?: return GatewayResult.Unavailable(emptyErrorMessage)
        val mediaType: MediaType? = body.contentType()
            ?: response.header("Content-Type")?.toMediaTypeOrNull()
        if (mediaType == null || !mediaType.type.equals("audio", ignoreCase = true)) {
            if (targetFile.exists()) targetFile.delete()
            return GatewayResult.Unavailable(
                "$unexpectedTypeErrorPrefix (${mediaType ?: "missing"})."
            )
        }

        targetFile.parentFile?.mkdirs()
        if (stagingFile.exists()) stagingFile.delete()
        val bytesWritten = body.byteStream().use { input ->
            FileOutputStream(stagingFile).use { output ->
                input.copyTo(output)
            }
        }
        if (bytesWritten <= 0L || stagingFile.length() <= 0L) {
            stagingFile.delete()
            if (targetFile.exists()) targetFile.delete()
            return GatewayResult.Unavailable("Voice Gateway returned 0 audio bytes.")
        }
        if (targetFile.exists()) targetFile.delete()
        if (!stagingFile.renameTo(targetFile)) {
            stagingFile.copyTo(targetFile, overwrite = true)
            stagingFile.delete()
        }
        return GatewayResult.Success(targetFile)
    }

    private fun isSameOrigin(urlA: String, urlB: String): Boolean {
        val a = runCatching { URI(urlA) }.getOrNull() ?: return false
        val b = runCatching { URI(urlB) }.getOrNull() ?: return false
        val schemeA = a.scheme?.lowercase() ?: return false
        val schemeB = b.scheme?.lowercase() ?: return false
        val hostA = a.host?.lowercase() ?: return false
        val hostB = b.host?.lowercase() ?: return false
        val portA = if (a.port != -1) a.port else defaultPortForScheme(schemeA)
        val portB = if (b.port != -1) b.port else defaultPortForScheme(schemeB)
        return schemeA == schemeB && hostA == hostB && portA == portB
    }

    private fun defaultPortForScheme(scheme: String): Int = when (scheme) {
        "https" -> 443
        "http" -> 80
        else -> -1
    }

    private fun parseVoiceCatalogJson(raw: String, gatewayBaseUrl: String): List<VoiceProfile>? {
        val parsed = runCatching { PureJsonCodec.parse(raw) }.getOrNull() ?: return null
        val list: List<*> = when (parsed) {
            is Map<*, *> -> (parsed["voices"] as? List<*>) ?: return null
            is List<*> -> parsed
            else -> return null
        }
        return list.mapNotNull { item ->
            val obj = item as? Map<*, *> ?: return@mapNotNull null
            parseVoiceProfileObject(obj, gatewayBaseUrl)
        }
    }

    private fun parseCreatedCustomVoiceJson(
        raw: String,
        gatewayBaseUrl: String,
        fallbackName: String,
        fallbackDescription: String
    ): VoiceProfile? {
        val parsed = runCatching { PureJsonCodec.parse(raw) }.getOrNull() as? Map<*, *> ?: return null
        val obj = (parsed["voice"] as? Map<*, *>)
            ?: (parsed["data"] as? Map<*, *>)
            ?: parsed
        return parseVoiceProfileObject(
            obj = obj,
            gatewayBaseUrl = gatewayBaseUrl,
            forceCustom = true,
            fallbackName = fallbackName,
            fallbackDescription = fallbackDescription
        )
    }

    private fun parseVoiceProfileObject(
        obj: Map<*, *>,
        gatewayBaseUrl: String,
        forceCustom: Boolean = false,
        fallbackName: String = "",
        fallbackDescription: String = ""
    ): VoiceProfile? {
        val voiceId = ((obj["voiceId"] ?: obj["voice_id"]) as? String)?.trim().orEmpty()
        val name = ((obj["name"] as? String)?.trim().orEmpty()).ifEmpty { fallbackName.trim() }
        if (voiceId.isEmpty() || name.isEmpty()) return null
        val category = (obj["category"] as? String)?.trim().orEmpty()
        val description = ((obj["description"] as? String)?.trim().orEmpty()).ifEmpty { fallbackDescription.trim() }
        val rawPreview = ((obj["previewUrl"] ?: obj["preview_url"]) as? String)?.trim().orEmpty()
        val resolvedPreview = if (rawPreview.startsWith("/") && !rawPreview.startsWith("//")) {
            "${gatewayBaseUrl.trimEnd('/')}$rawPreview"
        } else {
            rawPreview
        }
        val safePreview = when (val v = validateGatewayUrl(resolvedPreview)) {
            is GatewayUrlValidation.Valid -> v.normalizedBaseUrl
            else -> ""
        }
        val explicitCustom = (obj["isCustom"] as? Boolean) ?: (obj["is_custom"] as? Boolean) ?: false
        val ownerUid = ((obj["ownerUid"] ?: obj["owner_uid"]) as? String)?.trim().orEmpty()
        val isCustom = forceCustom ||
            explicitCustom ||
            category.equals("cloned", ignoreCase = true) ||
            category.equals("custom", ignoreCase = true)
        return VoiceProfile(
            voiceId = voiceId,
            name = name,
            category = if (isCustom && category.isEmpty()) "cloned" else category,
            description = description,
            previewUrl = safePreview,
            isCustom = isCustom,
            ownerUid = ownerUid
        )
    }

    private fun safeLogW(message: String, throwable: Throwable? = null) {
        try {
            if (throwable != null) Log.w(TAG, message, throwable) else Log.w(TAG, message)
        } catch (_: Throwable) {
        }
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

    private data class ParsedJsonFields(
        val strings: Map<String, String>,
        val longs: Map<String, Long>
    )

    private fun parseTopLevelJsonFields(raw: String): ParsedJsonFields? {
        val s = raw.trim()
        if (s.isEmpty() || s[0] != '{') return null
        var idx = 1
        val len = s.length
        val strings = HashMap<String, String>()
        val longs = HashMap<String, Long>()

        fun skipWs() {
            while (idx < len && s[idx].isWhitespace()) idx++
        }

        fun readString(): String? {
            if (idx >= len || s[idx] != '"') return null
            idx++
            val sb = StringBuilder()
            while (idx < len) {
                val ch = s[idx++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (idx >= len) return null
                        when (val esc = s[idx++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (idx + 4 > len) return null
                                val code = s.substring(idx, idx + 4).toIntOrNull(16) ?: return null
                                sb.append(code.toChar())
                                idx += 4
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            return null
        }

        fun skipCompound(): Boolean {
            var depth = 0
            while (idx < len) {
                when (s[idx]) {
                    '"' -> if (readString() == null) return false
                    '{', '[' -> {
                        depth++
                        idx++
                    }
                    '}', ']' -> {
                        depth--
                        idx++
                        if (depth == 0) return true
                    }
                    else -> idx++
                }
            }
            return false
        }

        skipWs()
        if (idx < len && s[idx] == '}') return ParsedJsonFields(strings, longs)

        while (idx < len) {
            skipWs()
            val key = readString() ?: return null
            skipWs()
            if (idx >= len || s[idx] != ':') return null
            idx++
            skipWs()
            if (idx >= len) return null
            when (s[idx]) {
                '"' -> {
                    val value = readString() ?: return null
                    strings[key] = value
                }
                '{', '[' -> if (!skipCompound()) return null
                else -> {
                    val start = idx
                    while (idx < len && s[idx] != ',' && s[idx] != '}' && !s[idx].isWhitespace()) {
                        idx++
                    }
                    if (idx == start) return null
                    val token = s.substring(start, idx)
                    token.toLongOrNull()?.let { longs[key] = it }
                }
            }
            skipWs()
            if (idx >= len) return null
            when (s[idx]) {
                ',' -> idx++
                '}' -> return ParsedJsonFields(strings, longs)
                else -> return null
            }
        }
        return null
    }

    companion object {
        private const val TAG = "VoiceGatewayClient"
        private const val MAX_VOICE_NAME_CHARS = 60
        private const val MAX_VOICE_DESC_CHARS = 240
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val TIMEOUT_AND_GATEWAY_CODES = setOf(408, 502, 504)

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        internal suspend fun fetchFirebaseAppCheckToken(forceRefresh: Boolean = false): String? =
            suspendCancellableCoroutine { cont ->
                if (!com.example.ai.isFirebaseInitialized()) {
                    try {
                        Log.w(TAG, "FirebaseApp is not initialized; App Check token unavailable.")
                    } catch (_: Throwable) {
                    }
                    if (cont.isActive) cont.resume(null)
                    return@suspendCancellableCoroutine
                }
                try {
                    FirebaseAppCheck.getInstance()
                        .getAppCheckToken(forceRefresh)
                        .addOnSuccessListener { result ->
                            if (cont.isActive) cont.resume(result.token)
                        }
                        .addOnFailureListener { e ->
                            try {
                                Log.w(TAG, "App Check token unavailable for Voice Gateway request", e)
                            } catch (_: Throwable) {
                            }
                            if (cont.isActive) cont.resume(null)
                        }
                } catch (e: Exception) {
                    try {
                        Log.w(TAG, "FirebaseAppCheck not initialized", e)
                    } catch (_: Throwable) {
                    }
                    if (cont.isActive) cont.resume(null)
                }
            }
    }
}
