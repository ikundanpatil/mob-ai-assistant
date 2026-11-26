package com.example.services

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import com.example.model.SttProviderMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

data class SpeechState(
    val isAvailable: Boolean = true,
    val isListening: Boolean = false,
    val partialText: String = "",
    val finalText: String? = null,
    val rmsNormalized: Float = 0f,
    val hasRealAudioLevels: Boolean = false,
    val activeEngineLabel: String = "Android SpeechRecognizer",
    val statusNotice: String? = null,
    val errorMessage: String? = null
)

/**
 * Service boundary for Speech-to-Text.
 * Supports ElevenLabs real-time WebSocket STT (with single-owner AudioRecord PCM capture
 * and backend-issued short-lived tokens) plus automatic Android SpeechRecognizer fallback.
 */
interface SpeechService {
    val state: StateFlow<SpeechState>
    fun isRecognitionAvailable(): Boolean
    fun startListening(
        providerMode: SttProviderMode = SttProviderMode.AUTO,
        gatewayUrl: String = "",
        languageTag: String = "en-US",
        onFinalResult: (String) -> Unit
    )
    fun setPreferredInputDevice(deviceId: Int?) {}
    fun stopListening()
    fun cancel()
    suspend fun cancelAndAwaitRelease() {
        cancel()
    }
    fun clearError()
    fun release()
}

interface NativeSpeechDelegate {
    val state: StateFlow<SpeechState>
    fun isRecognitionAvailable(): Boolean
    fun startWithPreservedPrefix(
        languageTag: String,
        prefix: String,
        notice: String?,
        onFinalResult: (String) -> Unit
    )
    fun stopListening()
    fun cancel()
    fun clearError()
    fun release()
}

interface SttTokenGateway {
    fun isValidGatewayUrl(rawUrl: String): Boolean
    suspend fun fetchElevenLabsSttToken(
        gatewayUrl: String,
        languageTag: String
    ): GatewayResult<SttTokenPayload>
    fun openWebSocket(url: String, listener: WebSocketListener): WebSocket
}

private class VoiceGatewaySttAdapter(
    private val gatewayClient: VoiceGatewayClient
) : SttTokenGateway {
    override fun isValidGatewayUrl(rawUrl: String): Boolean =
        gatewayClient.isValidGatewayUrl(rawUrl)

    override suspend fun fetchElevenLabsSttToken(
        gatewayUrl: String,
        languageTag: String
    ): GatewayResult<SttTokenPayload> =
        gatewayClient.fetchElevenLabsSttToken(gatewayUrl, languageTag)

    override fun openWebSocket(url: String, listener: WebSocketListener): WebSocket {
        val wsRequest = Request.Builder().url(url).build()
        return gatewayClient.httpClient.newWebSocket(wsRequest, listener)
    }
}

interface PcmAudioCapture {
    val isInitialized: Boolean
    val isRecording: Boolean
    fun setPreferredDevice(deviceId: Int?) {}
    fun startRecording()
    fun read(buffer: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int
    fun stopAndRelease()
}

fun interface PcmAudioCaptureFactory {
    fun create(sampleRateHz: Int): PcmAudioCapture
}

private class AndroidPcmAudioCaptureFactory(
    private val appContext: Context
) : PcmAudioCaptureFactory {
    @SuppressLint("MissingPermission")
    override fun create(sampleRateHz: Int): PcmAudioCapture {
        val minBufSize = AudioRecord.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBufSize * 2
        )
        return AndroidPcmAudioCapture(recorder, appContext)
    }
}

private class AndroidPcmAudioCapture(
    private val recorder: AudioRecord,
    private val appContext: Context
) : PcmAudioCapture {
    private val lock = Any()
    @Volatile
    private var released = false

    override val isInitialized: Boolean
        get() = recorder.state == AudioRecord.STATE_INITIALIZED

    override val isRecording: Boolean
        get() = !released && recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING

    override fun setPreferredDevice(deviceId: Int?) {
        synchronized(lock) {
            if (released || !isInitialized) return
            if (deviceId == null) {
                runCatching { recorder.preferredDevice = null }
                return
            }
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val target = am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.id == deviceId }
            if (target != null) {
                runCatching { recorder.preferredDevice = target }
            }
        }
    }

    override fun startRecording() {
        synchronized(lock) {
            if (!released) {
                recorder.startRecording()
            }
        }
    }

    override fun read(buffer: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int {
        if (released) return -1
        return recorder.read(buffer, offsetInShorts, sizeInShorts)
    }

    override fun stopAndRelease() {
        synchronized(lock) {
            if (released) return
            released = true
            try {
                if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    recorder.stop()
                }
            } catch (_: Exception) {
            }
            try {
                recorder.release()
            } catch (_: Exception) {
            }
        }
    }
}

internal interface SpeechRecognizerAdapter {
    fun setRecognitionListener(listener: RecognitionListener)
    fun startListening(recognizerIntent: Intent)
    fun startListeningForLanguage(languageTag: String) {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        startListening(intent)
    }
    fun stopListening()
    fun cancel()
    fun destroy()
}

internal interface SpeechRecognizerAdapterFactory {
    fun isRecognitionAvailable(): Boolean
    fun create(): SpeechRecognizerAdapter
}

private class AndroidSpeechRecognizerAdapterFactory(
    private val appContext: Context
) : SpeechRecognizerAdapterFactory {
    override fun isRecognitionAvailable(): Boolean =
        SpeechRecognizer.isRecognitionAvailable(appContext)

    override fun create(): SpeechRecognizerAdapter =
        AndroidSpeechRecognizerAdapter(SpeechRecognizer.createSpeechRecognizer(appContext))
}

private class AndroidSpeechRecognizerAdapter(
    private val recognizer: SpeechRecognizer
) : SpeechRecognizerAdapter {
    override fun setRecognitionListener(listener: RecognitionListener) =
        recognizer.setRecognitionListener(listener)

    override fun startListening(recognizerIntent: Intent) =
        recognizer.startListening(recognizerIntent)

    override fun stopListening() = recognizer.stopListening()

    override fun cancel() = recognizer.cancel()

    override fun destroy() = recognizer.destroy()
}

internal enum class SpeechFocusTarget {
    IN_PROCESS_AUDIO_CAPTURE,
    SYSTEM_SPEECH_RECOGNIZER
}

internal interface SpeechAudioFocusController {
    fun requestFocus(onFocusLost: () -> Unit): Boolean
    fun requestFocus(target: SpeechFocusTarget, onFocusLost: () -> Unit): Boolean =
        requestFocus(onFocusLost)
    fun prepareForExternalRecognizer() {}
    fun isExternalCallActive(): Boolean = false
    fun abandonFocus()
}

internal object NoOpSpeechAudioFocusController : SpeechAudioFocusController {
    override fun requestFocus(onFocusLost: () -> Unit): Boolean = true
    override fun abandonFocus() = Unit
}

internal class AndroidSpeechAudioFocusController(
    context: Context
) : SpeechAudioFocusController {
    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val lock = Any()
    private var hasFocus = false
    private var legacyListener: AudioManager.OnAudioFocusChangeListener? = null
    private var focusRequest: Any? = null // AudioFocusRequest on API 26+

    override fun isExternalCallActive(): Boolean {
        val am = audioManager ?: return false
        val mode = try {
            am.mode
        } catch (_: Throwable) {
            AudioManager.MODE_NORMAL
        }
        return mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION
    }

    override fun requestFocus(onFocusLost: () -> Unit): Boolean =
        requestFocus(SpeechFocusTarget.IN_PROCESS_AUDIO_CAPTURE, onFocusLost)

    override fun requestFocus(target: SpeechFocusTarget, onFocusLost: () -> Unit): Boolean {
        val am = audioManager
        if (isExternalCallActive()) {
            abandonFocus()
            return false
        }
        if (target == SpeechFocusTarget.SYSTEM_SPEECH_RECOGNIZER) {
            // Android's system RecognitionService requests its own transient audio focus in its
            // separate process. Holding AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE here causes Android to
            // immediately dispatch AUDIOFOCUS_LOSS_TRANSIENT back to MOB, self-cancelling STT.
            if (am != null) {
                synchronized(lock) {
                    if (hasFocus) {
                        abandonLocked(am)
                    }
                }
            }
            return true
        }
        if (am == null) return true

        val listener = AudioManager.OnAudioFocusChangeListener { focusChange ->
            if (focusChange == AudioManager.AUDIOFOCUS_LOSS ||
                focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
            ) {
                val shouldNotify = synchronized(lock) {
                    if (hasFocus) {
                        abandonLocked(am)
                        true
                    } else {
                        false
                    }
                }
                if (shouldNotify) {
                    onFocusLost()
                }
            }
        }

        return synchronized(lock) {
            if (hasFocus) {
                abandonLocked(am)
            }
            val result = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        .setOnAudioFocusChangeListener(listener)
                        .build()
                    focusRequest = req
                    legacyListener = listener
                    am.requestAudioFocus(req)
                } else {
                    @Suppress("DEPRECATION")
                    val legacyResult = am.requestAudioFocus(
                        listener,
                        AudioManager.STREAM_MUSIC,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
                    )
                    legacyListener = listener
                    legacyResult
                }
            } catch (_: Throwable) {
                AudioManager.AUDIOFOCUS_REQUEST_FAILED
            }

            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                hasFocus = true
                true
            } else {
                hasFocus = false
                focusRequest = null
                legacyListener = null
                false
            }
        }
    }

    override fun prepareForExternalRecognizer() {
        abandonFocus()
    }

    override fun abandonFocus() {
        val am = audioManager ?: return
        synchronized(lock) {
            if (hasFocus) {
                abandonLocked(am)
            }
        }
    }

    private fun abandonLocked(am: AudioManager) {
        hasFocus = false
        val req = focusRequest
        val listener = legacyListener
        focusRequest = null
        legacyListener = null
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (req is AudioFocusRequest) {
                    am.abandonAudioFocusRequest(req)
                }
            } else if (listener != null) {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(listener)
            }
        } catch (_: Throwable) {
        }
    }
}

class AndroidSpeechService internal constructor(
    private val recognizerFactory: SpeechRecognizerAdapterFactory,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val stopFallbackTimeoutMs: Long = DEFAULT_STOP_FALLBACK_TIMEOUT_MS,
    private val audioFocusController: SpeechAudioFocusController = NoOpSpeechAudioFocusController
) : SpeechService, NativeSpeechDelegate {

    internal constructor(
        context: Context,
        audioFocusController: SpeechAudioFocusController
    ) : this(
        recognizerFactory = AndroidSpeechRecognizerAdapterFactory(context.applicationContext),
        audioFocusController = audioFocusController
    )

    constructor(context: Context) : this(
        context = context,
        audioFocusController = AndroidSpeechAudioFocusController(context.applicationContext)
    )

    private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
    private var recognizer: SpeechRecognizerAdapter? = null
    private var onFinalCallback: ((String) -> Unit)? = null
    private var firstRmsValue: Float? = null
    private var latestPartial: String = ""
    private var preservedPrefix: String = ""
    private var stopFallbackJob: Job? = null
    private var sessionToken: Long = 0L

    private val _state = MutableStateFlow(
        SpeechState(isAvailable = recognizerFactory.isRecognitionAvailable())
    )
    override val state: StateFlow<SpeechState> = _state.asStateFlow()

    override fun isRecognitionAvailable(): Boolean =
        recognizerFactory.isRecognitionAvailable()

    override fun startListening(
        providerMode: SttProviderMode,
        gatewayUrl: String,
        languageTag: String,
        onFinalResult: (String) -> Unit
    ) {
        startWithPreservedPrefix(
            languageTag = languageTag,
            prefix = "",
            notice = null,
            onFinalResult = onFinalResult
        )
    }

    override fun startWithPreservedPrefix(
        languageTag: String,
        prefix: String,
        notice: String?,
        onFinalResult: (String) -> Unit
    ) {
        scope.launch {
            stopFallbackJob?.cancel()
            stopFallbackJob = null
            sessionToken += 1L
            onFinalCallback = onFinalResult
            firstRmsValue = null
            latestPartial = ""
            preservedPrefix = prefix.trim()

            if (!recognizerFactory.isRecognitionAvailable()) {
                audioFocusController.abandonFocus()
                _state.update {
                    it.copy(
                        isAvailable = false,
                        isListening = false,
                        activeEngineLabel = "Android SpeechRecognizer",
                        statusNotice = notice,
                        errorMessage = "On-device speech recognition is unavailable on this device. Please type your message below."
                    )
                }
                return@launch
            }

            val token = sessionToken
            val focusGranted = audioFocusController.requestFocus(
                SpeechFocusTarget.SYSTEM_SPEECH_RECOGNIZER
            ) {
                scope.launch {
                    if (token == sessionToken && onFinalCallback != null) {
                        stopFallbackJob?.cancel()
                        stopFallbackJob = null
                        sessionToken += 1L
                        onFinalCallback = null
                        latestPartial = ""
                        preservedPrefix = ""
                        try {
                            recognizer?.cancel()
                        } catch (_: Exception) {
                        }
                        _state.update {
                            it.copy(
                                isListening = false,
                                rmsNormalized = 0f,
                                errorMessage = AUDIO_FOCUS_LOST_MESSAGE
                            )
                        }
                    }
                }
            }
            if (!focusGranted) {
                onFinalCallback = null
                _state.update {
                    it.copy(
                        isAvailable = true,
                        isListening = false,
                        rmsNormalized = 0f,
                        activeEngineLabel = "Android SpeechRecognizer",
                        statusNotice = notice,
                        errorMessage = AUDIO_FOCUS_UNAVAILABLE_MESSAGE
                    )
                }
                return@launch
            }

            try {
                recognizer?.destroy()
                val sr = recognizerFactory.create()
                sr.setRecognitionListener(createListener(token))
                recognizer = sr

                _state.update {
                    it.copy(
                        isAvailable = true,
                        isListening = true,
                        partialText = preservedPrefix,
                        finalText = null,
                        rmsNormalized = 0f,
                        hasRealAudioLevels = false,
                        activeEngineLabel = "Android SpeechRecognizer",
                        statusNotice = notice,
                        errorMessage = null
                    )
                }
                sr.startListeningForLanguage(languageTag)
            } catch (e: Exception) {
                safeLogE("Failed to start SpeechRecognizer", e)
                onFinalCallback = null
                audioFocusController.abandonFocus()
                _state.update {
                    it.copy(
                        isListening = false,
                        errorMessage = e.localizedMessage
                            ?: "Unable to start microphone listening."
                    )
                }
            }
        }
    }

    override fun stopListening() {
        scope.launch {
            val activeCb = onFinalCallback ?: return@launch
            val token = sessionToken
            try {
                recognizer?.stopListening()
            } catch (e: Exception) {
                safeLogE("Error stopping SpeechRecognizer", e)
            }
            _state.update { it.copy(isListening = false, rmsNormalized = 0f) }

            // Wait for SpeechRecognizer.onResults() / onError() before delivering final text
            // instead of prematurely completing with stale partial results.
            stopFallbackJob?.cancel()
            stopFallbackJob = scope.launch {
                delay(stopFallbackTimeoutMs)
                if (token != sessionToken || onFinalCallback == null) return@launch
                val combined = mergeTranscript(preservedPrefix, latestPartial)
                onFinalCallback = null
                latestPartial = ""
                preservedPrefix = ""
                audioFocusController.abandonFocus()
                if (combined.isNotBlank()) {
                    _state.update {
                        it.copy(
                            isListening = false,
                            partialText = combined,
                            finalText = combined,
                            rmsNormalized = 0f,
                            errorMessage = null
                        )
                    }
                    activeCb.invoke(combined)
                } else {
                    _state.update {
                        it.copy(
                            isListening = false,
                            rmsNormalized = 0f,
                            errorMessage = "I didn't catch that. Please tap the mic and try again."
                        )
                    }
                }
            }
        }
    }

    override fun cancel() {
        scope.launch {
            stopFallbackJob?.cancel()
            stopFallbackJob = null
            sessionToken += 1L
            onFinalCallback = null
            latestPartial = ""
            preservedPrefix = ""
            try {
                recognizer?.cancel()
            } catch (e: Exception) {
                safeLogE("Error cancelling SpeechRecognizer", e)
            }
            audioFocusController.abandonFocus()
            _state.update {
                it.copy(
                    isListening = false,
                    partialText = "",
                    rmsNormalized = 0f,
                    hasRealAudioLevels = false,
                    statusNotice = null,
                    errorMessage = null
                )
            }
        }
    }

    override fun clearError() {
        _state.update { it.copy(errorMessage = null, statusNotice = null) }
    }

    override fun release() {
        stopFallbackJob?.cancel()
        stopFallbackJob = null
        sessionToken += 1L
        onFinalCallback = null
        try {
            recognizer?.destroy()
        } catch (e: Exception) {
            safeLogE("Error destroying SpeechRecognizer", e)
        }
        recognizer = null
        audioFocusController.abandonFocus()
        scope.cancel()
    }

    private fun createListener(listenerToken: Long) = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            if (listenerToken != sessionToken) return
            _state.update { it.copy(isListening = true, errorMessage = null) }
        }

        override fun onBeginningOfSpeech() {
            if (listenerToken != sessionToken) return
            _state.update { it.copy(isListening = true) }
        }

        override fun onRmsChanged(rmsdB: Float) {
            if (listenerToken != sessionToken) return
            val baseline = firstRmsValue
            val sawVariation = if (baseline == null) {
                firstRmsValue = rmsdB
                false
            } else {
                abs(rmsdB - baseline) > 0.35f
            }
            val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            _state.update { current ->
                current.copy(
                    rmsNormalized = normalized,
                    hasRealAudioLevels = current.hasRealAudioLevels || sawVariation
                )
            }
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            if (listenerToken != sessionToken) return
            _state.update { it.copy(isListening = false, rmsNormalized = 0f) }
        }

        override fun onError(error: Int) {
            if (listenerToken != sessionToken) return
            stopFallbackJob?.cancel()
            stopFallbackJob = null
            val message = mapSpeechError(error)
            safeLogW("SpeechRecognizer error code=$error: $message")
            val combined = mergeTranscript(preservedPrefix, latestPartial)
            val cb = onFinalCallback
            onFinalCallback = null
            latestPartial = ""
            preservedPrefix = ""
            audioFocusController.abandonFocus()
            if (combined.isNotBlank() &&
                (error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || error == SpeechRecognizer.ERROR_NO_MATCH)
            ) {
                _state.update { it.copy(isListening = false, finalText = combined, errorMessage = null) }
                cb?.invoke(combined)
                return
            }
            _state.update {
                it.copy(
                    isListening = false,
                    rmsNormalized = 0f,
                    errorMessage = message
                )
            }
        }

        override fun onResults(results: Bundle?) {
            if (listenerToken != sessionToken) return
            stopFallbackJob?.cancel()
            stopFallbackJob = null
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val recognized = matches?.firstOrNull()?.trim().orEmpty()
            val segment = recognized.ifBlank { latestPartial.trim() }
            val finalOutput = mergeTranscript(preservedPrefix, segment)
            val cb = onFinalCallback
            onFinalCallback = null
            latestPartial = ""
            preservedPrefix = ""
            audioFocusController.abandonFocus()

            if (finalOutput.isNotBlank()) {
                _state.update {
                    it.copy(
                        isListening = false,
                        partialText = finalOutput,
                        finalText = finalOutput,
                        rmsNormalized = 0f,
                        errorMessage = null
                    )
                }
                cb?.invoke(finalOutput)
            } else {
                _state.update {
                    it.copy(
                        isListening = false,
                        rmsNormalized = 0f,
                        errorMessage = "I didn't catch that. Please tap the mic and try again."
                    )
                }
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (listenerToken != sessionToken) return
            // Ignore late partial updates once final callback has already been cleared.
            if (onFinalCallback == null) return
            val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val partial = matches?.firstOrNull()?.trim().orEmpty()
            if (partial.isNotBlank()) {
                latestPartial = partial
                val display = mergeTranscript(preservedPrefix, partial)
                _state.update { it.copy(partialText = display) }
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun mergeTranscript(prefix: String, segment: String): String {
        val cleanPrefix = prefix.trim()
        val cleanSegment = segment.trim()
        return when {
            cleanPrefix.isEmpty() -> cleanSegment
            cleanSegment.isEmpty() -> cleanPrefix
            else -> "$cleanPrefix $cleanSegment"
        }
    }

    private fun mapSpeechError(errorCode: Int): String = when (errorCode) {
        SpeechRecognizer.ERROR_AUDIO -> "Audio recording issue. Please check your microphone."
        SpeechRecognizer.ERROR_CLIENT -> "Speech listening was interrupted."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
            "Microphone permission is required to listen."
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
            "Network unavailable for speech recognition. Check your connection or type below."
        SpeechRecognizer.ERROR_NO_MATCH ->
            "I didn't hear any speech clearly. Tap the microphone to try again."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
            "Voice recognizer is busy right now. Please try again in a moment."
        SpeechRecognizer.ERROR_SERVER ->
            "Speech recognition service returned an error. Please try again."
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
            "No speech detected. Tap the microphone when you're ready to speak."
        else -> "Could not recognize speech (code $errorCode). Please try again."
    }

    private fun safeLogW(msg: String, t: Throwable? = null) {
        try {
            if (t != null) Log.w(TAG, msg, t) else Log.w(TAG, msg)
        } catch (_: Throwable) {
        }
    }

    private fun safeLogE(msg: String, t: Throwable? = null) {
        try {
            if (t != null) Log.e(TAG, msg, t) else Log.e(TAG, msg)
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val TAG = "AndroidSpeechService"
        internal const val DEFAULT_STOP_FALLBACK_TIMEOUT_MS = 1_500L
        internal const val AUDIO_FOCUS_LOST_MESSAGE =
            "Listening paused because another app is using audio."
        internal const val AUDIO_FOCUS_UNAVAILABLE_MESSAGE =
            "Audio focus unavailable — another app is using audio."
    }
}

class HybridSpeechService internal constructor(
    private val nativeFallback: NativeSpeechDelegate,
    private val tokenGateway: SttTokenGateway,
    private val audioCaptureFactory: PcmAudioCaptureFactory,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val commitWaitTimeoutMs: Long = DEFAULT_COMMIT_TIMEOUT_MS,
    private val audioFocusController: SpeechAudioFocusController = NoOpSpeechAudioFocusController
) : SpeechService {

    constructor(
        context: Context,
        gatewayClient: VoiceGatewayClient
    ) : this(
        nativeFallback = AndroidSpeechService(
            context = context,
            audioFocusController = NoOpSpeechAudioFocusController
        ),
        tokenGateway = VoiceGatewaySttAdapter(gatewayClient),
        audioCaptureFactory = AndroidPcmAudioCaptureFactory(context.applicationContext),
        audioFocusController = AndroidSpeechAudioFocusController(context.applicationContext)
    )

    private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
    private val teardownScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val stateLock = Any()

    private val _state = MutableStateFlow(
        SpeechState(isAvailable = nativeFallback.isRecognitionAvailable())
    )
    override val state: StateFlow<SpeechState> = _state.asStateFlow()

    private var nativeCollectorJob: Job? = null
    private var sessionJob: Job? = null
    private var captureJob: Job? = null
    private var stopJob: Job? = null
    private var activeTeardownJob: Job? = null

    private var activeSessionId: Long = 0L
    private var focusSessionId: Long = 0L
    private var startRequestToken: Long = 0L
    private var hasAudioFocus: Boolean = false
    private var isReleased: Boolean = false
    private var activeLanguageTag: String = "en-US"
    @Volatile
    private var preferredInputDeviceId: Int? = null
    private var activeAudioCapture: PcmAudioCapture? = null
    private var activeWebSocket: WebSocket? = null
    private var activeCallback: ((String) -> Unit)? = null
    private val committedSegments = mutableListOf<String>()
    private var latestPartialSegment: String = ""
    private var speechAudioStarted = false
    private var usingNativeFallback = false
    private var isStoppingCommit = false
    private var stopCommitDeferred: CompletableDeferred<Unit>? = null

    override fun setPreferredInputDevice(deviceId: Int?) {
        preferredInputDeviceId = deviceId
        val capture = synchronized(stateLock) { activeAudioCapture }
        capture?.setPreferredDevice(deviceId)
    }

    init {
        nativeCollectorJob = scope.launch {
            nativeFallback.state.collect { nativeState ->
                val forwardNative = synchronized(stateLock) { usingNativeFallback }
                if (forwardNative) {
                    _state.value = nativeState
                    if (!nativeState.isListening &&
                        (nativeState.finalText != null || nativeState.errorMessage != null)
                    ) {
                        abandonAudioFocusIfOwned()
                    }
                }
            }
        }
    }

    override fun isRecognitionAvailable(): Boolean =
        nativeFallback.isRecognitionAvailable()

    override fun startListening(
        providerMode: SttProviderMode,
        gatewayUrl: String,
        languageTag: String,
        onFinalResult: (String) -> Unit
    ) {
        val trimmedUrl = gatewayUrl.trim()
        val hasValidGateway = tokenGateway.isValidGatewayUrl(trimmedUrl)
        val shouldTryElevenLabs = providerMode == SttProviderMode.AUTO && hasValidGateway

        val pendingTeardown = stopActiveEnginesInternal(clearUi = false)
        val requestToken = synchronized(stateLock) {
            if (isReleased) return
            startRequestToken += 1L
            startRequestToken
        }

        if (pendingTeardown != null && pendingTeardown.isActive) {
            _state.value = SpeechState(
                isAvailable = isRecognitionAvailable(),
                isListening = false,
                activeEngineLabel = if (shouldTryElevenLabs) {
                    "ElevenLabs Real-Time STT"
                } else {
                    "Android SpeechRecognizer"
                }
            )
            sessionJob = scope.launch {
                withContext(NonCancellable + ioDispatcher) {
                    try {
                        pendingTeardown.join()
                    } catch (_: Throwable) {
                    }
                }
                val canProceed = synchronized(stateLock) {
                    !isReleased && startRequestToken == requestToken
                }
                if (!canProceed) return@launch
                beginListeningSession(
                    providerMode = providerMode,
                    trimmedUrl = trimmedUrl,
                    hasValidGateway = hasValidGateway,
                    shouldTryElevenLabs = shouldTryElevenLabs,
                    languageTag = languageTag,
                    onFinalResult = onFinalResult
                )
            }
            return
        }

        beginListeningSession(
            providerMode = providerMode,
            trimmedUrl = trimmedUrl,
            hasValidGateway = hasValidGateway,
            shouldTryElevenLabs = shouldTryElevenLabs,
            languageTag = languageTag,
            onFinalResult = onFinalResult
        )
    }

    private fun beginListeningSession(
        providerMode: SttProviderMode,
        trimmedUrl: String,
        hasValidGateway: Boolean,
        shouldTryElevenLabs: Boolean,
        languageTag: String,
        onFinalResult: (String) -> Unit
    ) {
        val sessionId: Long
        val focusToken = synchronized(stateLock) {
            focusSessionId += 1L
            focusSessionId
        }
        val focusTarget = if (shouldTryElevenLabs) {
            SpeechFocusTarget.IN_PROCESS_AUDIO_CAPTURE
        } else {
            SpeechFocusTarget.SYSTEM_SPEECH_RECOGNIZER
        }
        val focusGranted = audioFocusController.requestFocus(focusTarget) {
            handleAudioFocusLost(focusToken)
        }
        if (!focusGranted) {
            _state.value = SpeechState(
                isAvailable = isRecognitionAvailable(),
                isListening = false,
                errorMessage = AndroidSpeechService.AUDIO_FOCUS_UNAVAILABLE_MESSAGE
            )
            return
        }
        synchronized(stateLock) {
            if (focusSessionId == focusToken) {
                hasAudioFocus = true
            }
        }

        if (!shouldTryElevenLabs) {
            val invalidUrlNotice = if (
                providerMode == SttProviderMode.AUTO &&
                trimmedUrl.isNotEmpty() &&
                !hasValidGateway
            ) {
                "Voice Gateway URL is invalid or not HTTPS — using Android SpeechRecognizer."
            } else {
                null
            }
            synchronized(stateLock) {
                usingNativeFallback = true
            }
            nativeFallback.startWithPreservedPrefix(
                languageTag = languageTag,
                prefix = "",
                notice = invalidUrlNotice,
                onFinalResult = onFinalResult
            )
            return
        }

        synchronized(stateLock) {
            activeSessionId += 1L
            sessionId = activeSessionId
            activeLanguageTag = languageTag
            activeCallback = onFinalResult
            committedSegments.clear()
            latestPartialSegment = ""
            speechAudioStarted = false
            usingNativeFallback = false
            isStoppingCommit = false
            stopCommitDeferred = null
        }

        _state.value = SpeechState(
            isAvailable = true,
            isListening = true,
            partialText = "",
            activeEngineLabel = "ElevenLabs Real-Time STT",
            statusNotice = null,
            errorMessage = null
        )

        sessionJob = scope.launch {
            when (val tokenResult = tokenGateway.fetchElevenLabsSttToken(trimmedUrl, languageTag)) {
                is GatewayResult.Success -> {
                    if (!isElevenLabsSessionActive(sessionId)) return@launch
                    startElevenLabsWebSocketSession(
                        sessionId = sessionId,
                        tokenPayload = tokenResult.value,
                        languageTag = languageTag
                    )
                }
                is GatewayResult.Unconfigured -> {
                    switchToNativeFallback(
                        sessionId = sessionId,
                        languageTag = languageTag,
                        notice = null
                    )
                }
                is GatewayResult.RateLimited -> {
                    switchToNativeFallback(
                        sessionId = sessionId,
                        languageTag = languageTag,
                        notice = tokenResult.message
                    )
                }
                is GatewayResult.Unavailable -> {
                    switchToNativeFallback(
                        sessionId = sessionId,
                        languageTag = languageTag,
                        notice = tokenResult.message
                    )
                }
            }
        }
    }

    private suspend fun startElevenLabsWebSocketSession(
        sessionId: Long,
        tokenPayload: SttTokenPayload,
        languageTag: String
    ) {
        val sampleRate = 16000
        val captureResult = withContext(ioDispatcher) {
            try {
                Result.success(audioCaptureFactory.create(sampleRate))
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
        val capture = captureResult.getOrElse { e ->
            logE("AudioRecord creation failed; falling back to SpeechRecognizer", e)
            switchToNativeFallback(
                sessionId = sessionId,
                languageTag = languageTag,
                notice = "Audio capture unavailable; using Android SpeechRecognizer."
            )
            return
        }

        if (!capture.isInitialized) {
            withContext(NonCancellable + ioDispatcher) {
                capture.stopAndRelease()
            }
            switchToNativeFallback(
                sessionId = sessionId,
                languageTag = languageTag,
                notice = "Microphone initialization failed; using Android SpeechRecognizer."
            )
            return
        }

        val attached = synchronized(stateLock) {
            if (activeSessionId != sessionId || usingNativeFallback || activeCallback == null || isStoppingCommit) {
                false
            } else {
                activeAudioCapture = capture
                true
            }
        }
        if (attached) {
            preferredInputDeviceId?.let { id ->
                capture.setPreferredDevice(id)
            }
        }
        if (!attached) {
            withContext(NonCancellable + ioDispatcher) {
                capture.stopAndRelease()
            }
            return
        }

        val ws = try {
            tokenGateway.openWebSocket(
                tokenPayload.wsUrl,
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        if (!isElevenLabsSessionActive(sessionId)) {
                            teardownScope.launch {
                                try {
                                    webSocket.close(1000, "Stale session")
                                } catch (_: Exception) {
                                }
                            }
                            return
                        }
                        startPcmStreamingLoop(sessionId, capture, webSocket, sampleRate)
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        handleElevenLabsMessage(sessionId, text)
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        logW("ElevenLabs WebSocket failed", t)
                        handleSessionInterrupted(
                            sessionId = sessionId,
                            noticeWhenSpeechStarted = "Cloud transcription interrupted — continuing with Android SpeechRecognizer.",
                            noticeBeforeSpeech = "Cloud speech connection unavailable; using Android SpeechRecognizer."
                        )
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        logD("ElevenLabs WebSocket closed code=$code reason=$reason")
                        val stoppingDeferred = synchronized(stateLock) {
                            if (activeSessionId == sessionId && isStoppingCommit) {
                                stopCommitDeferred
                            } else {
                                null
                            }
                        }
                        if (stoppingDeferred != null) {
                            stoppingDeferred.complete(Unit)
                        } else if (isElevenLabsSessionActive(sessionId)) {
                            handleSessionInterrupted(
                                sessionId = sessionId,
                                noticeWhenSpeechStarted = "Cloud transcription closed unexpectedly — continuing with Android SpeechRecognizer.",
                                noticeBeforeSpeech = "Cloud speech connection closed; using Android SpeechRecognizer."
                            )
                        }
                    }
                }
            )
        } catch (e: Exception) {
            logE("Failed to open ElevenLabs WebSocket", e)
            handleSessionInterrupted(
                sessionId = sessionId,
                noticeWhenSpeechStarted = "Cloud speech connection failed — continuing with Android SpeechRecognizer.",
                noticeBeforeSpeech = "Cloud speech connection failed; using Android SpeechRecognizer."
            )
            return
        }

        val keepSocket = synchronized(stateLock) {
            if (activeSessionId == sessionId && !usingNativeFallback && activeCallback != null && !isStoppingCommit) {
                activeWebSocket = ws
                true
            } else {
                false
            }
        }
        if (!keepSocket) {
            withContext(NonCancellable + ioDispatcher) {
                try {
                    ws.close(1000, "Session ended")
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun startPcmStreamingLoop(
        sessionId: Long,
        capture: PcmAudioCapture,
        ws: WebSocket,
        sampleRate: Int
    ) {
        captureJob?.cancel()
        captureJob = scope.launch(ioDispatcher) {
            val shortBuffer = ShortArray(1600) // ~100ms chunks at 16 kHz
            val pcmBytes = ByteArray(shortBuffer.size * 2)
            val frameBuilder = StringBuilder(4600)
            try {
                capture.startRecording()
                synchronized(stateLock) {
                    if (activeSessionId == sessionId) {
                        speechAudioStarted = true
                    }
                }
                while (isActive && capture.isRecording && isElevenLabsSessionActive(sessionId)) {
                    val readCount = capture.read(shortBuffer, 0, shortBuffer.size)
                    if (readCount > 0) {
                        if (!isElevenLabsSessionActive(sessionId)) break

                        val rmsNormalized = calculatePcmRmsNormalized(shortBuffer, readCount)
                        _state.update {
                            it.copy(
                                rmsNormalized = rmsNormalized,
                                hasRealAudioLevels = true
                            )
                        }

                        formatPcmChunkFrameInto(
                            shortBuffer = shortBuffer,
                            shortCount = readCount,
                            pcmBytesScratch = pcmBytes,
                            sampleRate = sampleRate,
                            out = frameBuilder
                        )
                        val chunkFrame = frameBuilder.toString()

                        val sent = try {
                            ws.send(chunkFrame)
                        } catch (_: Exception) {
                            false
                        }
                        if (!sent) {
                            logW("WebSocket send() failed; stopping AudioRecord and switching to fallback")
                            handleSessionInterrupted(
                                sessionId = sessionId,
                                noticeWhenSpeechStarted = "Cloud audio send failed — continuing with Android SpeechRecognizer.",
                                noticeBeforeSpeech = "Cloud speech unavailable; using Android SpeechRecognizer."
                            )
                            break
                        }
                    } else if (readCount < 0) {
                        break
                    }
                }
            } catch (e: Exception) {
                logW("PCM streaming loop terminated", e)
            }
        }
    }

    private fun handleElevenLabsMessage(sessionId: Long, rawText: String) {
        val fields = parseTopLevelJsonStrings(rawText)
        if (fields == null) {
            logW("Unparseable ElevenLabs WebSocket frame")
            return
        }
        val msgType = fields["message_type"].orEmpty()
        val transcript = fields["text"].orEmpty().trim()
        when (msgType) {
            "partial_transcript" -> {
                val display = synchronized(stateLock) {
                    if (activeSessionId != sessionId || isStoppingCommit) return
                    latestPartialSegment = transcript
                    buildCombinedTranscriptLocked()
                }
                _state.update { it.copy(partialText = display) }
            }
            "committed_transcript", "committed_transcript_with_timestamps" -> {
                val (display, deferredToComplete) = synchronized(stateLock) {
                    if (activeSessionId != sessionId) return
                    if (transcript.isNotEmpty()) {
                        committedSegments.add(transcript)
                        latestPartialSegment = ""
                    }
                    buildCombinedTranscriptLocked() to if (isStoppingCommit) stopCommitDeferred else null
                }
                _state.update { it.copy(partialText = display) }
                deferredToComplete?.complete(Unit)
            }
            "error", "auth_error", "quota_exceeded", "rate_limited" -> {
                val errText = fields["error"].orEmpty().ifBlank { fields["message"].orEmpty() }
                logW("ElevenLabs STT message error: $msgType ($errText)")
                handleSessionInterrupted(
                    sessionId = sessionId,
                    noticeWhenSpeechStarted = "Cloud transcription error ($msgType) — continuing with Android SpeechRecognizer.",
                    noticeBeforeSpeech = "Cloud speech unavailable ($msgType); using Android SpeechRecognizer."
                )
            }
        }
    }

    private fun handleSessionInterrupted(
        sessionId: Long,
        noticeWhenSpeechStarted: String,
        noticeBeforeSpeech: String
    ) {
        val (shouldFinishStop, deferred, hadSpeech) = synchronized(stateLock) {
            if (activeSessionId != sessionId || usingNativeFallback || activeCallback == null) {
                return
            }
            Triple(isStoppingCommit, stopCommitDeferred, speechAudioStarted)
        }

        if (shouldFinishStop) {
            deferred?.complete(Unit)
            return
        }

        val notice = if (hadSpeech) noticeWhenSpeechStarted else noticeBeforeSpeech
        scope.launch {
            switchToNativeFallback(
                sessionId = sessionId,
                languageTag = activeLanguageTag,
                notice = notice
            )
        }
    }

    private suspend fun switchToNativeFallback(
        sessionId: Long,
        languageTag: String,
        notice: String?
    ) {
        val captureToRelease: PcmAudioCapture?
        val socketToClose: WebSocket?
        val preserved: String
        val callback: ((String) -> Unit)?

        synchronized(stateLock) {
            if (activeSessionId != sessionId || usingNativeFallback || activeCallback == null || isStoppingCommit) {
                return
            }
            activeSessionId += 1L
            preserved = buildCombinedTranscriptLocked()
            callback = activeCallback
            activeCallback = null
            committedSegments.clear()
            latestPartialSegment = ""
            captureToRelease = activeAudioCapture
            activeAudioCapture = null
            socketToClose = activeWebSocket
            activeWebSocket = null
            usingNativeFallback = true
        }

        // Single microphone owner: release AudioRecord, WebSocket, and exclusive AudioManager
        // focus off-Main BEFORE starting external system SpeechRecognizer.
        captureJob?.cancel()
        captureJob = null
        if (captureToRelease != null || socketToClose != null) {
            withContext(NonCancellable + ioDispatcher) {
                captureToRelease?.stopAndRelease()
                try {
                    socketToClose?.close(1000, "Switching to native SpeechRecognizer")
                } catch (_: Exception) {
                }
            }
        }
        audioFocusController.prepareForExternalRecognizer()

        if (callback != null) {
            nativeFallback.startWithPreservedPrefix(
                languageTag = languageTag,
                prefix = preserved,
                notice = notice,
                onFinalResult = callback
            )
        }
    }

    override fun stopListening() {
        val nativeActive = synchronized(stateLock) { usingNativeFallback }
        if (nativeActive) {
            nativeFallback.stopListening()
            return
        }

        val sessionId: Long
        val ws: WebSocket?
        val capture: PcmAudioCapture?
        val commitDeferred = CompletableDeferred<Unit>()

        synchronized(stateLock) {
            if (activeCallback == null || isStoppingCommit) return
            sessionId = activeSessionId
            isStoppingCommit = true
            stopCommitDeferred = commitDeferred
            ws = activeWebSocket
            capture = activeAudioCapture
            activeAudioCapture = null
        }

        // Cancel any pending token fetch if stopped before socket opened
        if (ws == null) {
            sessionJob?.cancel()
            sessionJob = null
        }
        captureJob?.cancel()
        captureJob = null
        _state.update { it.copy(isListening = false, rmsNormalized = 0f) }

        stopJob?.cancel()
        stopJob = scope.launch {
            if (capture != null) {
                withContext(NonCancellable + ioDispatcher) {
                    capture.stopAndRelease()
                }
            }
            val commitSent = if (ws != null) {
                val commitFrame =
                    """{"message_type":"input_audio_chunk","audio_base_64":"","commit":true}"""
                withContext(NonCancellable + ioDispatcher) {
                    try {
                        ws.send(commitFrame)
                    } catch (_: Exception) {
                        false
                    }
                }
            } else {
                false
            }

            if (commitSent) {
                withTimeoutOrNull(commitWaitTimeoutMs) {
                    commitDeferred.await()
                }
            }

            val (finalText, cb, socketToClose) = synchronized(stateLock) {
                if (activeSessionId != sessionId) {
                    abandonAudioFocusLocked()
                    return@launch
                }
                activeSessionId += 1L
                val text = buildCombinedTranscriptLocked()
                val callback = activeCallback
                activeCallback = null
                committedSegments.clear()
                latestPartialSegment = ""
                isStoppingCommit = false
                stopCommitDeferred = null
                val sock = activeWebSocket
                activeWebSocket = null
                Triple(text, callback, sock)
            }

            if (socketToClose != null) {
                withContext(NonCancellable + ioDispatcher) {
                    try {
                        socketToClose.close(1000, "Client stopped")
                    } catch (_: Exception) {
                    }
                }
            }
            abandonAudioFocusIfOwned()

            _state.update {
                it.copy(
                    isListening = false,
                    partialText = finalText,
                    finalText = finalText.ifBlank { null },
                    rmsNormalized = 0f,
                    errorMessage = if (finalText.isBlank()) {
                        "I didn't catch that. Please tap the mic and try again."
                    } else {
                        null
                    }
                )
            }
            if (finalText.isNotBlank()) {
                cb?.invoke(finalText)
            }
        }
    }

    override fun cancel() {
        stopActiveEnginesInternal(clearUi = true)
    }

    override suspend fun cancelAndAwaitRelease() {
        val pendingTeardown = stopActiveEnginesInternal(clearUi = true)
        if (pendingTeardown != null) {
            withContext(NonCancellable + ioDispatcher) {
                try {
                    pendingTeardown.join()
                } catch (_: Throwable) {
                }
            }
        }
    }

    override fun clearError() {
        nativeFallback.clearError()
        _state.update { it.copy(errorMessage = null, statusNotice = null) }
    }

    override fun release() {
        synchronized(stateLock) {
            isReleased = true
        }
        val pendingTeardown = stopActiveEnginesInternal(clearUi = false)
        nativeCollectorJob?.cancel()
        nativeFallback.release()
        scope.cancel()
        if (pendingTeardown != null && pendingTeardown.isActive) {
            pendingTeardown.invokeOnCompletion { teardownScope.cancel() }
        } else {
            teardownScope.cancel()
        }
    }

    private fun handleAudioFocusLost(lostFocusToken: Long) {
        scope.launch {
            val shouldPause = synchronized(stateLock) {
                if (focusSessionId != lostFocusToken) {
                    false
                } else {
                    hasAudioFocus = false
                    true
                }
            }
            if (!shouldPause) return@launch
            stopActiveEnginesInternal(clearUi = false)
            _state.update {
                it.copy(
                    isListening = false,
                    rmsNormalized = 0f,
                    errorMessage = AndroidSpeechService.AUDIO_FOCUS_LOST_MESSAGE
                )
            }
        }
    }

    private fun abandonAudioFocusIfOwned() {
        val shouldAbandon = synchronized(stateLock) {
            abandonAudioFocusLocked()
        }
        if (shouldAbandon) {
            audioFocusController.abandonFocus()
        }
    }

    private fun abandonAudioFocusLocked(): Boolean {
        return if (hasAudioFocus) {
            hasAudioFocus = false
            focusSessionId += 1L
            true
        } else {
            false
        }
    }

    private fun stopActiveEnginesInternal(clearUi: Boolean): Job? {
        sessionJob?.cancel()
        sessionJob = null
        val previousStopJob = stopJob
        stopJob = null
        previousStopJob?.cancel()
        captureJob?.cancel()
        captureJob = null

        val captureToRelease: PcmAudioCapture?
        val socketToClose: WebSocket?
        val pendingCommit: CompletableDeferred<Unit>?
        val shouldAbandonFocus: Boolean
        val previousTeardown: Job?

        synchronized(stateLock) {
            startRequestToken += 1L
            activeSessionId += 1L
            activeCallback = null
            committedSegments.clear()
            latestPartialSegment = ""
            speechAudioStarted = false
            usingNativeFallback = false
            isStoppingCommit = false
            pendingCommit = stopCommitDeferred
            stopCommitDeferred = null
            captureToRelease = activeAudioCapture
            activeAudioCapture = null
            socketToClose = activeWebSocket
            activeWebSocket = null
            shouldAbandonFocus = abandonAudioFocusLocked()
            previousTeardown = activeTeardownJob
        }

        pendingCommit?.cancel()
        val teardownJob = if (
            captureToRelease != null ||
            socketToClose != null ||
            previousStopJob?.isActive == true ||
            previousTeardown?.isActive == true
        ) {
            teardownScope.launch {
                try {
                    previousTeardown?.join()
                } catch (_: Throwable) {
                }
                try {
                    previousStopJob?.join()
                } catch (_: Throwable) {
                }
                captureToRelease?.stopAndRelease()
                try {
                    socketToClose?.close(1000, "Client cancelled")
                } catch (_: Exception) {
                }
            }.also { launched ->
                synchronized(stateLock) {
                    activeTeardownJob = launched
                }
            }
        } else {
            null
        }
        if (shouldAbandonFocus) {
            audioFocusController.abandonFocus()
        }
        nativeFallback.cancel()

        if (clearUi) {
            _state.update {
                it.copy(
                    isListening = false,
                    partialText = "",
                    rmsNormalized = 0f,
                    hasRealAudioLevels = false,
                    statusNotice = null,
                    errorMessage = null
                )
            }
        }
        return teardownJob
    }

    private fun isElevenLabsSessionActive(sessionId: Long): Boolean = synchronized(stateLock) {
        activeSessionId == sessionId && !usingNativeFallback && activeCallback != null && !isStoppingCommit
    }

    private fun buildCombinedTranscriptLocked(): String {
        val parts = (committedSegments + latestPartialSegment)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return parts.joinToString(" ")
    }

    private fun logD(msg: String) {
        try {
            Log.d(TAG, msg)
        } catch (_: Throwable) {
        }
    }

    private fun logW(msg: String, t: Throwable? = null) {
        try {
            if (t != null) Log.w(TAG, msg, t) else Log.w(TAG, msg)
        } catch (_: Throwable) {
        }
    }

    private fun logE(msg: String, t: Throwable? = null) {
        try {
            if (t != null) Log.e(TAG, msg, t) else Log.e(TAG, msg)
        } catch (_: Throwable) {
        }
    }

    private fun parseTopLevelJsonStrings(raw: String): Map<String, String>? {
        val s = raw.trim()
        if (s.isEmpty() || s[0] != '{') return null
        var idx = 1
        val len = s.length
        val result = HashMap<String, String>(4)
        val scratchSb = StringBuilder(128)

        fun skipWs() {
            while (idx < len && s[idx].isWhitespace()) idx++
        }

        fun readString(): String? {
            if (idx >= len || s[idx] != '"') return null
            idx++
            scratchSb.setLength(0)
            while (idx < len) {
                val ch = s[idx++]
                when (ch) {
                    '"' -> return scratchSb.toString()
                    '\\' -> {
                        if (idx >= len) return null
                        when (val esc = s[idx++]) {
                            '"' -> scratchSb.append('"')
                            '\\' -> scratchSb.append('\\')
                            '/' -> scratchSb.append('/')
                            'b' -> scratchSb.append('\b')
                            'f' -> scratchSb.append('\u000C')
                            'n' -> scratchSb.append('\n')
                            'r' -> scratchSb.append('\r')
                            't' -> scratchSb.append('\t')
                            'u' -> {
                                if (idx + 4 > len) return null
                                val code = s.substring(idx, idx + 4).toIntOrNull(16) ?: return null
                                scratchSb.append(code.toChar())
                                idx += 4
                            }
                            else -> scratchSb.append(esc)
                        }
                    }
                    else -> scratchSb.append(ch)
                }
            }
            return null
        }

        fun skipString(): Boolean {
            if (idx >= len || s[idx] != '"') return false
            idx++
            while (idx < len) {
                when (s[idx++]) {
                    '"' -> return true
                    '\\' -> {
                        if (idx >= len) return false
                        val esc = s[idx++]
                        if (esc == 'u') {
                            if (idx + 4 > len) return false
                            idx += 4
                        }
                    }
                }
            }
            return false
        }

        fun skipValue(): Boolean {
            skipWs()
            if (idx >= len) return false
            return when (s[idx]) {
                '"' -> skipString()
                '{', '[' -> {
                    var depth = 0
                    while (idx < len) {
                        when (s[idx]) {
                            '"' -> if (!skipString()) return false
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
                    false
                }
                else -> {
                    val start = idx
                    while (idx < len && s[idx] != ',' && s[idx] != '}' && !s[idx].isWhitespace()) {
                        idx++
                    }
                    idx > start
                }
            }
        }

        skipWs()
        if (idx < len && s[idx] == '}') return result

        while (idx < len) {
            skipWs()
            val key = readString() ?: return null
            skipWs()
            if (idx >= len || s[idx] != ':') return null
            idx++
            skipWs()
            if (idx >= len) return null
            if (s[idx] == '"') {
                val value = readString() ?: return null
                result[key] = value
            } else {
                if (!skipValue()) return null
            }
            skipWs()
            if (idx >= len) return null
            when (s[idx]) {
                ',' -> idx++
                '}' -> return result
                else -> return null
            }
        }
        return null
    }

    companion object {
        private const val TAG = "HybridSpeechService"
        private const val BASE64_TABLE =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        const val DEFAULT_COMMIT_TIMEOUT_MS = 1_500L

        internal fun formatPcmChunkFrameInto(
            shortBuffer: ShortArray,
            shortCount: Int,
            pcmBytesScratch: ByteArray,
            sampleRate: Int,
            out: StringBuilder
        ) {
            var byteIndex = 0
            for (i in 0 until shortCount) {
                val sample = shortBuffer[i].toInt()
                pcmBytesScratch[byteIndex++] = (sample and 0xFF).toByte()
                pcmBytesScratch[byteIndex++] = ((sample ushr 8) and 0xFF).toByte()
            }
            out.setLength(0)
            out.append("""{"message_type":"input_audio_chunk","audio_base_64":"""")
            encodeBase64Into(pcmBytesScratch, byteIndex, out)
            out.append("""","commit":false,"sample_rate":""")
            out.append(sampleRate)
            out.append('}')
        }

        internal fun encodeBase64Into(bytes: ByteArray, length: Int, out: StringBuilder) {
            if (length <= 0) return
            var i = 0
            while (i < length) {
                val b0 = bytes[i].toInt() and 0xFF
                val hasB1 = i + 1 < length
                val b1 = if (hasB1) bytes[i + 1].toInt() and 0xFF else 0
                val hasB2 = i + 2 < length
                val b2 = if (hasB2) bytes[i + 2].toInt() and 0xFF else 0
                val triple = (b0 shl 16) or (b1 shl 8) or b2
                out.append(BASE64_TABLE[(triple ushr 18) and 0x3F])
                out.append(BASE64_TABLE[(triple ushr 12) and 0x3F])
                out.append(if (hasB1) BASE64_TABLE[(triple ushr 6) and 0x3F] else '=')
                out.append(if (hasB2) BASE64_TABLE[triple and 0x3F] else '=')
                i += 3
            }
        }

        fun calculatePcmRmsNormalized(buffer: ShortArray, count: Int): Float {
            if (count <= 0) return 0f
            var sumSq = 0.0
            for (i in 0 until count) {
                val sample = buffer[i].toDouble() / Short.MAX_VALUE
                sumSq += sample * sample
            }
            val rms = sqrt(sumSq / count)
            if (rms <= 1e-6) return 0f
            val db = 20.0 * log10(rms) // ~ -60 dB (quiet) to 0 dB (loud)
            return ((db + 50.0) / 45.0).toFloat().coerceIn(0f, 1f)
        }
    }
}
