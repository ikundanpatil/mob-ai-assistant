package com.example.services

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.example.model.TtsProviderMode
import com.example.model.VoiceProfile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID

data class VoiceOutputState(
    val isSpeaking: Boolean = false,
    val speakingMessageId: String? = null,
    val lastSpokenMessageId: String? = null,
    val activeEngineLabel: String = "Android TextToSpeech",
    val statusNotice: String? = null,
    val errorMessage: String? = null,
    val canRepeat: Boolean = false,
    val previewingVoiceId: String? = null,
    val previewErrorMessage: String? = null,
    val previewAuthError: Boolean = false
)

/**
 * Service boundary for Text-to-Speech.
 * Evaluates ElevenLabs and Fish Audio via the Voice Gateway using temporary user- and voice-isolated
 * audio cache playback with MediaPlayer, falling back cleanly to Android TextToSpeech for replies.
 */
interface VoiceOutputService {
    val outputState: StateFlow<VoiceOutputState>
    fun speak(
        text: String,
        providerMode: TtsProviderMode = TtsProviderMode.ANDROID_NATIVE,
        gatewayUrl: String = "",
        languageTag: String = "en-US",
        speechRate: Float = 0.95f,
        messageId: String? = null,
        voiceId: String = "",
        userId: String = ""
    )
    fun repeat(
        providerMode: TtsProviderMode = TtsProviderMode.ANDROID_NATIVE,
        gatewayUrl: String = "",
        languageTag: String = "en-US",
        speechRate: Float = 0.95f,
        messageId: String? = null,
        voiceId: String = "",
        userId: String = ""
    )
    fun previewVoice(
        voice: VoiceProfile,
        gatewayUrl: String,
        languageTag: String = "en-US",
        speechRate: Float = 0.95f,
        userId: String = ""
    ) {}
    fun onActiveUserChanged(userId: String) {}
    fun clearCachedAudioForVoice(voiceId: String, userId: String = "") {}
    fun stop()
    fun clearNotice()
    fun release()
}

internal interface NativeVoiceDelegate : VoiceOutputService

internal interface TtsGatewayDelegate {
    fun isValidGatewayUrl(rawUrl: String): Boolean
    suspend fun streamTtsAudioToFile(
        gatewayUrl: String,
        provider: TtsProviderMode,
        text: String,
        languageTag: String,
        speechRate: Float,
        targetFile: File,
        voiceId: String? = null
    ): GatewayResult<File>
    suspend fun downloadPreviewAudioToFile(
        gatewayUrl: String,
        previewUrl: String,
        targetFile: File
    ): GatewayResult<File>
}

private class VoiceGatewayTtsAdapter(
    private val gatewayClient: VoiceGatewayClient
) : TtsGatewayDelegate {
    override fun isValidGatewayUrl(rawUrl: String): Boolean =
        gatewayClient.isValidGatewayUrl(rawUrl)

    override suspend fun streamTtsAudioToFile(
        gatewayUrl: String,
        provider: TtsProviderMode,
        text: String,
        languageTag: String,
        speechRate: Float,
        targetFile: File,
        voiceId: String?
    ): GatewayResult<File> = gatewayClient.streamTtsAudioToFile(
        gatewayUrl = gatewayUrl,
        provider = provider,
        text = text,
        languageTag = languageTag,
        speechRate = speechRate,
        targetFile = targetFile,
        voiceId = voiceId
    )

    override suspend fun downloadPreviewAudioToFile(
        gatewayUrl: String,
        previewUrl: String,
        targetFile: File
    ): GatewayResult<File> = gatewayClient.downloadPreviewAudioToFile(
        gatewayUrl = gatewayUrl,
        previewUrl = previewUrl,
        targetFile = targetFile
    )
}

internal interface TextToSpeechEngine {
    fun setLanguage(locale: Locale): Int
    fun setSpeechRate(speechRate: Float): Int
    fun setOnUtteranceProgressListener(listener: UtteranceProgressListener): Int
    fun speak(text: String, queueMode: Int, utteranceId: String): Int
    fun stop(): Int
    fun shutdown()
}

internal fun interface TextToSpeechEngineFactory {
    fun create(onInit: (status: Int, engine: TextToSpeechEngine) -> Unit): TextToSpeechEngine
}

private class AndroidTextToSpeechEngineFactory(
    private val appContext: Context
) : TextToSpeechEngineFactory {
    override fun create(onInit: (status: Int, engine: TextToSpeechEngine) -> Unit): TextToSpeechEngine {
        var wrapper: AndroidTextToSpeechEngine? = null
        val platformTts = TextToSpeech(appContext) { status ->
            wrapper?.let { onInit(status, it) }
        }
        return AndroidTextToSpeechEngine(platformTts).also { wrapper = it }
    }
}

private class AndroidTextToSpeechEngine(
    private val tts: TextToSpeech
) : TextToSpeechEngine {
    override fun setLanguage(locale: Locale): Int = tts.setLanguage(locale)

    override fun setSpeechRate(speechRate: Float): Int = tts.setSpeechRate(speechRate)

    override fun setOnUtteranceProgressListener(listener: UtteranceProgressListener): Int =
        tts.setOnUtteranceProgressListener(listener)

    override fun speak(text: String, queueMode: Int, utteranceId: String): Int =
        tts.speak(text, queueMode, null, utteranceId)

    override fun stop(): Int = tts.stop()

    override fun shutdown() = tts.shutdown()
}

internal interface AudioFilePlayer {
    fun startPlayback(
        file: File,
        onPrepared: () -> Unit,
        onCompletion: () -> Unit,
        onError: (what: Int, extra: Int) -> Unit
    )
    fun stopAndRelease()
}

internal fun interface AudioFilePlayerFactory {
    fun create(): AudioFilePlayer
}

internal class AndroidAudioFilePlayerFactory : AudioFilePlayerFactory {
    override fun create(): AudioFilePlayer = AndroidAudioFilePlayer()
}

internal interface PlaybackAudioFocusController {
    fun requestTransientDuckFocus(onFocusLost: () -> Unit): Boolean
    fun abandonFocus()
}

internal object NoOpPlaybackAudioFocusController : PlaybackAudioFocusController {
    override fun requestTransientDuckFocus(onFocusLost: () -> Unit): Boolean = true
    override fun abandonFocus() = Unit
}

internal class AndroidPlaybackAudioFocusController(
    context: Context
) : PlaybackAudioFocusController {
    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val lock = Any()
    private var hasFocus = false
    private var legacyListener: AudioManager.OnAudioFocusChangeListener? = null
    private var focusRequest: Any? = null

    private fun isExternalCallActive(am: AudioManager): Boolean {
        val mode = try {
            am.mode
        } catch (_: Throwable) {
            AudioManager.MODE_NORMAL
        }
        return mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION
    }

    override fun requestTransientDuckFocus(onFocusLost: () -> Unit): Boolean {
        val am = audioManager ?: return true
        if (isExternalCallActive(am)) {
            abandonFocus()
            return false
        }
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
                    val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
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
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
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

private class AndroidAudioFilePlayer : AudioFilePlayer {
    private val lock = Any()
    private var mediaPlayer: MediaPlayer? = null
    @Volatile
    private var released = false

    override fun startPlayback(
        file: File,
        onPrepared: () -> Unit,
        onCompletion: () -> Unit,
        onError: (what: Int, extra: Int) -> Unit
    ) {
        synchronized(lock) {
            if (released) return
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(file.absolutePath)
                setOnPreparedListener { mp ->
                    val shouldStart = synchronized(lock) {
                        !released && mediaPlayer === mp
                    }
                    if (!shouldStart) {
                        safeRelease(mp)
                        return@setOnPreparedListener
                    }
                    try {
                        mp.start()
                        onPrepared()
                    } catch (_: Exception) {
                        stopAndRelease()
                        onError(-1, -1)
                    }
                }
                setOnCompletionListener { mp ->
                    val active = synchronized(lock) {
                        !released && mediaPlayer === mp
                    }
                    stopAndRelease()
                    if (active) {
                        onCompletion()
                    }
                }
                setOnErrorListener { mp, what, extra ->
                    val active = synchronized(lock) {
                        !released && mediaPlayer === mp
                    }
                    stopAndRelease()
                    if (active) {
                        onError(what, extra)
                    }
                    true
                }
                prepareAsync()
            }
            mediaPlayer = player
        }
    }

    override fun stopAndRelease() {
        val playerToRelease: MediaPlayer?
        synchronized(lock) {
            if (released && mediaPlayer == null) return
            released = true
            playerToRelease = mediaPlayer
            mediaPlayer = null
        }
        playerToRelease?.let(::safeRelease)
    }

    private fun safeRelease(mp: MediaPlayer) {
        try {
            if (mp.isPlaying) mp.stop()
        } catch (_: Exception) {
        }
        try {
            mp.reset()
        } catch (_: Exception) {
        }
        try {
            mp.release()
        } catch (_: Exception) {
        }
    }
}

class AndroidTtsService internal constructor(
    engineFactory: TextToSpeechEngineFactory,
    private val audioFocusController: PlaybackAudioFocusController = NoOpPlaybackAudioFocusController
) : NativeVoiceDelegate {

    internal constructor(
        context: Context,
        audioFocusController: PlaybackAudioFocusController
    ) : this(
        engineFactory = AndroidTextToSpeechEngineFactory(context.applicationContext),
        audioFocusController = audioFocusController
    )

    constructor(context: Context) : this(
        context = context,
        audioFocusController = AndroidPlaybackAudioFocusController(context.applicationContext)
    )

    private val _outputState = MutableStateFlow(VoiceOutputState())
    override val outputState: StateFlow<VoiceOutputState> = _outputState.asStateFlow()

    private var ttsReady = false
    private var ttsInitFailed = false
    private var initErrorStatus: Int? = null
    private var pendingText: String? = null
    private var pendingLocaleTag: String = "en-US"
    private var pendingSpeechRate: Float = 0.95f
    private var pendingMessageId: String? = null
    private var lastSpokenText: String? = null
    private var lastMessageId: String? = null
    private var activeUtteranceId: String? = null
    private var activeMessageId: String? = null
    private var tts: TextToSpeechEngine? = null

    init {
        tts = engineFactory.create { status, engine ->
            if (status == TextToSpeech.SUCCESS) {
                ttsReady = true
                ttsInitFailed = false
                initErrorStatus = null
                applyLocaleAndRate(engine, pendingLocaleTag, pendingSpeechRate)
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        if (utteranceId != null && utteranceId != activeUtteranceId) return
                        _outputState.update {
                            it.copy(
                                isSpeaking = true,
                                speakingMessageId = activeMessageId,
                                lastSpokenMessageId = lastMessageId,
                                activeEngineLabel = "Android TextToSpeech",
                                errorMessage = null
                            )
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        if (utteranceId != null && utteranceId != activeUtteranceId) return
                        activeUtteranceId = null
                        activeMessageId = null
                        audioFocusController.abandonFocus()
                        _outputState.update {
                            it.copy(isSpeaking = false, speakingMessageId = null)
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        if (utteranceId != null && utteranceId != activeUtteranceId) return
                        activeUtteranceId = null
                        activeMessageId = null
                        audioFocusController.abandonFocus()
                        _outputState.update {
                            it.copy(
                                isSpeaking = false,
                                speakingMessageId = null,
                                errorMessage = "Unable to play spoken audio on this device."
                            )
                        }
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        if (utteranceId != null && utteranceId != activeUtteranceId) return
                        activeUtteranceId = null
                        activeMessageId = null
                        audioFocusController.abandonFocus()
                        _outputState.update {
                            it.copy(
                                isSpeaking = false,
                                speakingMessageId = null,
                                errorMessage = "Device speech playback error (code $errorCode)."
                            )
                        }
                    }
                })
                pendingText?.let { queued ->
                    val queuedMsgId = pendingMessageId
                    pendingText = null
                    pendingMessageId = null
                    speak(
                        text = queued,
                        providerMode = TtsProviderMode.ANDROID_NATIVE,
                        gatewayUrl = "",
                        languageTag = pendingLocaleTag,
                        speechRate = pendingSpeechRate,
                        messageId = queuedMsgId
                    )
                }
            } else {
                ttsReady = false
                ttsInitFailed = true
                initErrorStatus = status
                pendingText = null
                pendingMessageId = null
                safeLogW("TextToSpeech initialization failed with status=$status")
                _outputState.update {
                    it.copy(
                        isSpeaking = false,
                        speakingMessageId = null,
                        activeEngineLabel = "Android TextToSpeech",
                        errorMessage = "Device voice engine failed to initialize (status $status).",
                        canRepeat = lastSpokenText != null
                    )
                }
            }
        }
    }

    override fun speak(
        text: String,
        providerMode: TtsProviderMode,
        gatewayUrl: String,
        languageTag: String,
        speechRate: Float,
        messageId: String?,
        voiceId: String,
        userId: String
    ) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        lastSpokenText = clean
        if (messageId != null) {
            lastMessageId = messageId
        }
        pendingLocaleTag = languageTag
        pendingSpeechRate = speechRate

        if (ttsInitFailed) {
            pendingText = null
            pendingMessageId = null
            _outputState.update {
                it.copy(
                    isSpeaking = false,
                    speakingMessageId = null,
                    lastSpokenMessageId = lastMessageId,
                    activeEngineLabel = "Android TextToSpeech",
                    errorMessage = "Device voice engine unavailable (init status ${initErrorStatus ?: -1}).",
                    canRepeat = true
                )
            }
            return
        }

        val engine = tts
        if (!ttsReady || engine == null) {
            pendingText = clean
            pendingMessageId = messageId
            _outputState.update {
                it.copy(
                    canRepeat = true,
                    lastSpokenMessageId = lastMessageId,
                    errorMessage = null
                )
            }
            return
        }
        try {
            val focusGranted = audioFocusController.requestTransientDuckFocus {
                stop()
            }
            if (!focusGranted) {
                activeUtteranceId = null
                activeMessageId = null
                _outputState.update {
                    it.copy(
                        isSpeaking = false,
                        speakingMessageId = null,
                        lastSpokenMessageId = lastMessageId,
                        activeEngineLabel = "Android TextToSpeech",
                        statusNotice = HybridVoiceOutputService.PLAYBACK_FOCUS_UNAVAILABLE_NOTICE,
                        canRepeat = true
                    )
                }
                return
            }
            val utteranceId = UUID.randomUUID().toString()
            activeUtteranceId = utteranceId
            activeMessageId = messageId
            applyLocaleAndRate(engine, languageTag, speechRate)
            _outputState.update {
                it.copy(
                    activeEngineLabel = "Android TextToSpeech",
                    lastSpokenMessageId = lastMessageId,
                    canRepeat = true,
                    errorMessage = null
                )
            }
            val speakResult = engine.speak(
                clean,
                TextToSpeech.QUEUE_FLUSH,
                utteranceId
            )
            if (speakResult == TextToSpeech.ERROR) {
                activeUtteranceId = null
                activeMessageId = null
                audioFocusController.abandonFocus()
                _outputState.update {
                    it.copy(
                        isSpeaking = false,
                        speakingMessageId = null,
                        errorMessage = "Device voice playback failed to start."
                    )
                }
            }
        } catch (e: Exception) {
            activeUtteranceId = null
            activeMessageId = null
            audioFocusController.abandonFocus()
            safeLogE("TTS speak failed", e)
            _outputState.update {
                it.copy(
                    isSpeaking = false,
                    speakingMessageId = null,
                    errorMessage = e.localizedMessage ?: "Speech playback failed."
                )
            }
        }
    }

    override fun repeat(
        providerMode: TtsProviderMode,
        gatewayUrl: String,
        languageTag: String,
        speechRate: Float,
        messageId: String?,
        voiceId: String,
        userId: String
    ) {
        val text = lastSpokenText ?: return
        speak(text, providerMode, gatewayUrl, languageTag, speechRate, messageId ?: lastMessageId, voiceId, userId)
    }

    override fun stop() {
        pendingText = null
        pendingMessageId = null
        activeUtteranceId = null
        activeMessageId = null
        try {
            tts?.stop()
        } catch (e: Exception) {
            safeLogE("TTS stop failed", e)
        }
        audioFocusController.abandonFocus()
        _outputState.update { it.copy(isSpeaking = false, speakingMessageId = null) }
    }

    override fun clearNotice() {
        _outputState.update { it.copy(statusNotice = null, errorMessage = null) }
    }

    override fun release() {
        pendingText = null
        pendingMessageId = null
        activeUtteranceId = null
        activeMessageId = null
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (e: Exception) {
            safeLogE("TTS release failed", e)
        }
        audioFocusController.abandonFocus()
        tts = null
        _outputState.update { it.copy(isSpeaking = false, speakingMessageId = null) }
    }

    private fun applyLocaleAndRate(
        engine: TextToSpeechEngine,
        languageTag: String,
        speechRate: Float
    ) {
        val locale = Locale.forLanguageTag(languageTag)
        val langResult = engine.setLanguage(locale)
        if (langResult == TextToSpeech.LANG_MISSING_DATA ||
            langResult == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            engine.setLanguage(Locale.US)
        }
        engine.setSpeechRate(speechRate.coerceIn(0.6f, 1.5f))
    }

    private fun safeLogW(msg: String) {
        try {
            Log.w(TAG, msg)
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
        private const val TAG = "AndroidTtsService"
    }
}

class HybridVoiceOutputService internal constructor(
    private val cacheDir: File,
    private val nativeFallback: NativeVoiceDelegate,
    private val ttsGateway: TtsGatewayDelegate,
    private val audioPlayerFactory: AudioFilePlayerFactory,
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS,
    private val currentTimeMsProvider: () -> Long = { System.currentTimeMillis() },
    private val audioFocusController: PlaybackAudioFocusController = NoOpPlaybackAudioFocusController
) : VoiceOutputService {

    constructor(
        context: Context,
        gatewayClient: VoiceGatewayClient
    ) : this(
        cacheDir = context.applicationContext.cacheDir,
        nativeFallback = AndroidTtsService(
            context = context.applicationContext,
            audioFocusController = NoOpPlaybackAudioFocusController
        ),
        ttsGateway = VoiceGatewayTtsAdapter(gatewayClient),
        audioPlayerFactory = AndroidAudioFilePlayerFactory(),
        audioFocusController = AndroidPlaybackAudioFocusController(context.applicationContext)
    )

    private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)

    private val _outputState = MutableStateFlow(VoiceOutputState())
    override val outputState: StateFlow<VoiceOutputState> = _outputState.asStateFlow()

    private var nativeCollectorJob: Job? = null
    private var streamingJob: Job? = null
    private var activePlayer: AudioFilePlayer? = null
    private var usingNative = true
    private var nativeUtteranceStarted = false
    private var playbackSessionId: Long = 0L

    private var lastRequest: TtsRequest? = null
    private var cachedAudio: CachedTtsAudio? = null
    private var activeMessageId: String? = null
    private var activeUserId: String = ""

    init {
        cleanupStaleCacheFiles(keepFile = null)
        nativeCollectorJob = scope.launch {
            nativeFallback.outputState.collect { nativeState ->
                if (usingNative) {
                    if (nativeState.isSpeaking) {
                        nativeUtteranceStarted = true
                    } else if (nativeUtteranceStarted || nativeState.errorMessage != null) {
                        nativeUtteranceStarted = false
                        audioFocusController.abandonFocus()
                    }
                    _outputState.update { current ->
                        nativeState.copy(
                            speakingMessageId = if (nativeState.isSpeaking) {
                                nativeState.speakingMessageId ?: activeMessageId
                            } else {
                                null
                            },
                            lastSpokenMessageId = nativeState.lastSpokenMessageId ?: lastRequest?.messageId,
                            statusNotice = current.statusNotice ?: nativeState.statusNotice,
                            canRepeat = lastRequest != null || nativeState.canRepeat,
                            previewingVoiceId = null,
                            previewErrorMessage = current.previewErrorMessage,
                            previewAuthError = current.previewAuthError
                        )
                    }
                }
            }
        }
    }

    override fun onActiveUserChanged(userId: String) {
        val normalized = userId.trim()
        if (normalized == activeUserId) return
        activeUserId = normalized
        playbackSessionId += 1L
        activeMessageId = null
        lastRequest = null
        stopActivePlaybackOnly()
        invalidateCache()
        _outputState.update {
            it.copy(
                isSpeaking = false,
                speakingMessageId = null,
                lastSpokenMessageId = null,
                canRepeat = false,
                previewingVoiceId = null,
                previewErrorMessage = null,
                previewAuthError = false
            )
        }
    }

    override fun clearCachedAudioForVoice(voiceId: String, userId: String) {
        val cleanVoiceId = voiceId.trim()
        if (cleanVoiceId.isEmpty()) return
        val cleanUserId = userId.trim()

        val matchesActivePreview = _outputState.value.previewingVoiceId == cleanVoiceId
        val matchesLastRequest = lastRequest?.voiceId == cleanVoiceId &&
            (cleanUserId.isEmpty() || lastRequest?.userId == cleanUserId)
        val matchesCached = cachedAudio?.let { entry ->
            entry.voiceId == cleanVoiceId && (cleanUserId.isEmpty() || entry.userId == cleanUserId)
        } == true

        if (matchesActivePreview || matchesLastRequest) {
            playbackSessionId += 1L
            activeMessageId = null
            if (matchesLastRequest) {
                lastRequest = null
            }
            stopActivePlaybackOnly()
            _outputState.update {
                it.copy(
                    isSpeaking = false,
                    speakingMessageId = null,
                    lastSpokenMessageId = if (matchesLastRequest) null else it.lastSpokenMessageId,
                    canRepeat = if (matchesLastRequest) false else it.canRepeat,
                    previewingVoiceId = if (matchesActivePreview) null else it.previewingVoiceId
                )
            }
        }
        if (matchesCached) {
            invalidateCache()
        }
    }

    override fun speak(
        text: String,
        providerMode: TtsProviderMode,
        gatewayUrl: String,
        languageTag: String,
        speechRate: Float,
        messageId: String?,
        voiceId: String,
        userId: String
    ) {
        val clean = text.trim()
        if (clean.isEmpty()) return

        val normalizedVoiceId = if (providerMode == TtsProviderMode.ELEVENLABS) voiceId.trim() else ""
        val normalizedUserId = userId.trim()
        activeUserId = normalizedUserId

        val sessionId = ++playbackSessionId
        stopActivePlaybackOnly()

        activeMessageId = messageId
        lastRequest = TtsRequest(
            text = clean,
            providerMode = providerMode,
            languageTag = languageTag,
            speechRate = speechRate,
            messageId = messageId,
            voiceId = normalizedVoiceId,
            userId = normalizedUserId
        )

        val trimmedUrl = gatewayUrl.trim()
        val hasValidGateway = ttsGateway.isValidGatewayUrl(trimmedUrl)
        val shouldTryRemote = providerMode != TtsProviderMode.ANDROID_NATIVE && hasValidGateway

        if (!shouldTryRemote) {
            invalidateCache()
            val invalidUrlNotice = if (providerMode != TtsProviderMode.ANDROID_NATIVE && trimmedUrl.isNotEmpty()) {
                "Voice Gateway URL is invalid or not HTTPS — using Android TextToSpeech."
            } else {
                null
            }
            fallbackToNative(
                sessionId = sessionId,
                text = clean,
                languageTag = languageTag,
                speechRate = speechRate,
                messageId = messageId,
                notice = invalidUrlNotice
            )
            return
        }

        val matchingCache = findValidCachedAudio(
            text = clean,
            providerMode = providerMode,
            languageTag = languageTag,
            speechRate = speechRate,
            voiceId = normalizedVoiceId,
            userId = normalizedUserId,
            isPreview = false
        )
        if (matchingCache != null) {
            usingNative = false
            playAudioFile(
                sessionId = sessionId,
                file = matchingCache.file,
                providerMode = providerMode,
                fallbackText = clean,
                languageTag = languageTag,
                speechRate = speechRate,
                messageId = messageId
            )
            return
        }

        // Previous cache is for another message/provider/language/speed/voice/user or expired: remove it now.
        invalidateCache()
        usingNative = false

        val engineLabel = when (providerMode) {
            TtsProviderMode.ELEVENLABS -> "ElevenLabs Voice"
            TtsProviderMode.FISH_AUDIO -> "Fish Audio Voice"
            TtsProviderMode.ANDROID_NATIVE -> "Android TextToSpeech"
        }

        _outputState.value = VoiceOutputState(
            isSpeaking = true,
            speakingMessageId = messageId,
            lastSpokenMessageId = messageId,
            activeEngineLabel = engineLabel,
            statusNotice = null,
            errorMessage = null,
            canRepeat = true,
            previewingVoiceId = null,
            previewErrorMessage = null,
            previewAuthError = false
        )

        val targetFile = File(cacheDir, "$CACHE_FILE_PREFIX${UUID.randomUUID()}.mp3")
        streamingJob = scope.launch {
            val result = ttsGateway.streamTtsAudioToFile(
                gatewayUrl = trimmedUrl,
                provider = providerMode,
                text = clean,
                languageTag = languageTag,
                speechRate = speechRate,
                targetFile = targetFile,
                voiceId = normalizedVoiceId.ifEmpty { null }
            )

            if (sessionId != playbackSessionId) {
                safeDeleteFile(targetFile)
                return@launch
            }

            when (result) {
                is GatewayResult.Success -> {
                    val downloaded = result.value
                    if (!downloaded.exists() || downloaded.length() <= 0L) {
                        safeDeleteFile(downloaded)
                        invalidateCache()
                        fallbackToNative(
                            sessionId = sessionId,
                            text = clean,
                            languageTag = languageTag,
                            speechRate = speechRate,
                            messageId = messageId,
                            notice = "Cloud audio stream was empty — using Android TextToSpeech."
                        )
                    } else {
                        cachedAudio = CachedTtsAudio(
                            file = downloaded,
                            text = clean,
                            providerMode = providerMode,
                            languageTag = languageTag,
                            speechRate = speechRate,
                            voiceId = normalizedVoiceId,
                            userId = normalizedUserId,
                            isPreview = false,
                            createdAtMs = currentTimeMsProvider()
                        )
                        cleanupStaleCacheFiles(keepFile = downloaded)
                        playAudioFile(
                            sessionId = sessionId,
                            file = downloaded,
                            providerMode = providerMode,
                            fallbackText = clean,
                            languageTag = languageTag,
                            speechRate = speechRate,
                            messageId = messageId
                        )
                    }
                }
                is GatewayResult.Unconfigured -> {
                    safeDeleteFile(targetFile)
                    invalidateCache()
                    fallbackToNative(sessionId, clean, languageTag, speechRate, messageId, notice = null)
                }
                is GatewayResult.RateLimited -> {
                    safeDeleteFile(targetFile)
                    invalidateCache()
                    fallbackToNative(sessionId, clean, languageTag, speechRate, messageId, notice = result.message)
                }
                is GatewayResult.Unavailable -> {
                    safeDeleteFile(targetFile)
                    invalidateCache()
                    fallbackToNative(sessionId, clean, languageTag, speechRate, messageId, notice = result.message)
                }
            }
        }
    }

    override fun repeat(
        providerMode: TtsProviderMode,
        gatewayUrl: String,
        languageTag: String,
        speechRate: Float,
        messageId: String?,
        voiceId: String,
        userId: String
    ) {
        val text = lastRequest?.text ?: return
        val resolvedMessageId = messageId ?: lastRequest?.messageId
        val normalizedVoiceId = if (providerMode == TtsProviderMode.ELEVENLABS) voiceId.trim() else ""
        val normalizedUserId = userId.trim()
        activeUserId = normalizedUserId

        val hasValidGateway = ttsGateway.isValidGatewayUrl(gatewayUrl.trim())
        val matchingCache = if (providerMode != TtsProviderMode.ANDROID_NATIVE && hasValidGateway) {
            findValidCachedAudio(
                text = text,
                providerMode = providerMode,
                languageTag = languageTag,
                speechRate = speechRate,
                voiceId = normalizedVoiceId,
                userId = normalizedUserId,
                isPreview = false
            )
        } else {
            null
        }

        if (matchingCache != null) {
            val sessionId = ++playbackSessionId
            stopActivePlaybackOnly()
            activeMessageId = resolvedMessageId
            lastRequest = TtsRequest(
                text = text,
                providerMode = providerMode,
                languageTag = languageTag,
                speechRate = speechRate,
                messageId = resolvedMessageId,
                voiceId = normalizedVoiceId,
                userId = normalizedUserId
            )
            usingNative = false
            playAudioFile(
                sessionId = sessionId,
                file = matchingCache.file,
                providerMode = providerMode,
                fallbackText = text,
                languageTag = languageTag,
                speechRate = speechRate,
                messageId = resolvedMessageId
            )
        } else {
            invalidateCache()
            speak(
                text = text,
                providerMode = providerMode,
                gatewayUrl = gatewayUrl,
                languageTag = languageTag,
                speechRate = speechRate,
                messageId = resolvedMessageId,
                voiceId = normalizedVoiceId,
                userId = normalizedUserId
            )
        }
    }

    override fun previewVoice(
        voice: VoiceProfile,
        gatewayUrl: String,
        languageTag: String,
        speechRate: Float,
        userId: String
    ) {
        val cleanVoiceId = voice.voiceId.trim()
        if (cleanVoiceId.isEmpty()) return
        val normalizedUserId = userId.trim()
        if (normalizedUserId.isEmpty()) {
            _outputState.update {
                it.copy(
                    isSpeaking = false,
                    speakingMessageId = null,
                    previewingVoiceId = null,
                    previewErrorMessage = "Sign in with Google to preview voices.",
                    previewAuthError = true
                )
            }
            return
        }
        val voiceOwnerUid = voice.ownerUid.trim()
        if (voice.isCustom && (voiceOwnerUid.isEmpty() || voiceOwnerUid != normalizedUserId)) {
            _outputState.update {
                it.copy(
                    isSpeaking = false,
                    speakingMessageId = null,
                    previewingVoiceId = null,
                    previewErrorMessage = "You are not authorized to preview this custom voice.",
                    previewAuthError = true
                )
            }
            return
        }
        activeUserId = normalizedUserId

        val sessionId = ++playbackSessionId
        activeMessageId = null
        stopActivePlaybackOnly()

        val trimmedUrl = gatewayUrl.trim().trimEnd('/')
        if (!ttsGateway.isValidGatewayUrl(trimmedUrl)) {
            _outputState.update {
                it.copy(
                    isSpeaking = false,
                    speakingMessageId = null,
                    previewingVoiceId = null,
                    previewErrorMessage = "Configure a valid HTTPS Voice Gateway URL to preview voices.",
                    previewAuthError = false
                )
            }
            return
        }

        val matchingCache = findValidCachedAudio(
            text = PREVIEW_SAMPLE_TEXT,
            providerMode = TtsProviderMode.ELEVENLABS,
            languageTag = languageTag,
            speechRate = speechRate,
            voiceId = cleanVoiceId,
            userId = normalizedUserId,
            isPreview = true
        )
        if (matchingCache != null) {
            usingNative = false
            playPreviewAudioFile(sessionId, matchingCache.file, voice)
            return
        }

        invalidateCache()
        usingNative = false

        _outputState.update {
            it.copy(
                isSpeaking = false,
                speakingMessageId = null,
                activeEngineLabel = "ElevenLabs Preview · ${voice.name}",
                previewingVoiceId = cleanVoiceId,
                previewErrorMessage = null,
                previewAuthError = false
            )
        }

        val resolvedPreviewUrl = resolveProtectedPreviewUrl(
            gatewayUrl = trimmedUrl,
            voice = voice,
            cleanVoiceId = cleanVoiceId
        )

        val targetFile = File(cacheDir, "$CACHE_FILE_PREFIX${UUID.randomUUID()}.mp3")
        streamingJob = scope.launch {
            val result = if (resolvedPreviewUrl.isNotBlank()) {
                ttsGateway.downloadPreviewAudioToFile(
                    gatewayUrl = trimmedUrl,
                    previewUrl = resolvedPreviewUrl,
                    targetFile = targetFile
                )
            } else {
                ttsGateway.streamTtsAudioToFile(
                    gatewayUrl = trimmedUrl,
                    provider = TtsProviderMode.ELEVENLABS,
                    text = PREVIEW_SAMPLE_TEXT,
                    languageTag = languageTag,
                    speechRate = speechRate,
                    targetFile = targetFile,
                    voiceId = cleanVoiceId
                )
            }

            if (sessionId != playbackSessionId) {
                safeDeleteFile(targetFile)
                return@launch
            }

            when (result) {
                is GatewayResult.Success -> {
                    val downloaded = result.value
                    if (!downloaded.exists() || downloaded.length() <= 0L) {
                        safeDeleteFile(downloaded)
                        invalidateCache()
                        _outputState.update {
                            it.copy(
                                previewingVoiceId = null,
                                previewErrorMessage = "Voice preview returned empty audio.",
                                previewAuthError = false
                            )
                        }
                    } else {
                        cachedAudio = CachedTtsAudio(
                            file = downloaded,
                            text = PREVIEW_SAMPLE_TEXT,
                            providerMode = TtsProviderMode.ELEVENLABS,
                            languageTag = languageTag,
                            speechRate = speechRate,
                            voiceId = cleanVoiceId,
                            userId = normalizedUserId,
                            isPreview = true,
                            createdAtMs = currentTimeMsProvider()
                        )
                        cleanupStaleCacheFiles(keepFile = downloaded)
                        playPreviewAudioFile(sessionId, downloaded, voice)
                    }
                }
                is GatewayResult.Unconfigured -> {
                    safeDeleteFile(targetFile)
                    invalidateCache()
                    _outputState.update {
                        it.copy(
                            previewingVoiceId = null,
                            previewErrorMessage = "Voice Gateway URL is not configured.",
                            previewAuthError = false
                        )
                    }
                }
                is GatewayResult.RateLimited -> {
                    safeDeleteFile(targetFile)
                    invalidateCache()
                    _outputState.update {
                        it.copy(
                            previewingVoiceId = null,
                            previewErrorMessage = result.message,
                            previewAuthError = false
                        )
                    }
                }
                is GatewayResult.Unavailable -> {
                    safeDeleteFile(targetFile)
                    invalidateCache()
                    _outputState.update {
                        it.copy(
                            previewingVoiceId = null,
                            previewErrorMessage = result.message,
                            previewAuthError = result.isAuthError
                        )
                    }
                }
            }
        }
    }

    private fun playAudioFile(
        sessionId: Long,
        file: File,
        providerMode: TtsProviderMode,
        fallbackText: String,
        languageTag: String,
        speechRate: Float,
        messageId: String?
    ) {
        releaseActivePlayer()
        val focusGranted = audioFocusController.requestTransientDuckFocus {
            handleExternalFocusLoss(sessionId)
        }
        if (!focusGranted) {
            if (sessionId == playbackSessionId) {
                activeMessageId = null
                _outputState.update {
                    it.copy(
                        isSpeaking = false,
                        speakingMessageId = null,
                        statusNotice = PLAYBACK_FOCUS_UNAVAILABLE_NOTICE
                    )
                }
            }
            return
        }
        val engineLabel = if (providerMode == TtsProviderMode.FISH_AUDIO) {
            "Fish Audio Voice"
        } else {
            "ElevenLabs Voice"
        }
        val player = audioPlayerFactory.create()
        activePlayer = player
        try {
            player.startPlayback(
                file = file,
                onPrepared = {
                    if (sessionId != playbackSessionId || activePlayer !== player) {
                        player.stopAndRelease()
                        return@startPlayback
                    }
                    _outputState.update {
                        it.copy(
                            isSpeaking = true,
                            speakingMessageId = messageId,
                            lastSpokenMessageId = messageId ?: lastRequest?.messageId,
                            activeEngineLabel = engineLabel,
                            canRepeat = true,
                            errorMessage = null,
                            previewingVoiceId = null,
                            previewErrorMessage = null,
                            previewAuthError = false
                        )
                    }
                },
                onCompletion = {
                    if (activePlayer === player) {
                        activePlayer = null
                    }
                    player.stopAndRelease()
                    if (sessionId == playbackSessionId) {
                        audioFocusController.abandonFocus()
                        activeMessageId = null
                        _outputState.update {
                            it.copy(isSpeaking = false, speakingMessageId = null)
                        }
                    }
                },
                onError = { what, extra ->
                    safeLogE("MediaPlayer TTS playback error what=$what extra=$extra")
                    if (activePlayer === player) {
                        activePlayer = null
                    }
                    player.stopAndRelease()
                    if (sessionId != playbackSessionId) return@startPlayback
                    invalidateCache()
                    fallbackToNative(
                        sessionId = sessionId,
                        text = fallbackText,
                        languageTag = languageTag,
                        speechRate = speechRate,
                        messageId = messageId,
                        notice = "Cloud audio playback error — using Android TextToSpeech."
                    )
                }
            )
        } catch (e: Exception) {
            safeLogE("Failed to configure MediaPlayer for TTS", e)
            if (activePlayer === player) {
                activePlayer = null
            }
            player.stopAndRelease()
            if (sessionId != playbackSessionId) return
            invalidateCache()
            fallbackToNative(
                sessionId = sessionId,
                text = fallbackText,
                languageTag = languageTag,
                speechRate = speechRate,
                messageId = messageId,
                notice = "Cloud audio playback unavailable — using Android TextToSpeech."
            )
        }
    }

    private fun playPreviewAudioFile(
        sessionId: Long,
        file: File,
        voice: VoiceProfile
    ) {
        releaseActivePlayer()
        val focusGranted = audioFocusController.requestTransientDuckFocus {
            handleExternalFocusLoss(sessionId)
        }
        if (!focusGranted) {
            if (sessionId == playbackSessionId) {
                _outputState.update {
                    it.copy(
                        isSpeaking = false,
                        speakingMessageId = null,
                        previewingVoiceId = null,
                        previewErrorMessage = PLAYBACK_FOCUS_UNAVAILABLE_NOTICE,
                        previewAuthError = false
                    )
                }
            }
            return
        }
        val player = audioPlayerFactory.create()
        activePlayer = player
        try {
            player.startPlayback(
                file = file,
                onPrepared = {
                    if (sessionId != playbackSessionId || activePlayer !== player) {
                        player.stopAndRelease()
                        return@startPlayback
                    }
                    _outputState.update {
                        it.copy(
                            isSpeaking = false,
                            speakingMessageId = null,
                            activeEngineLabel = "ElevenLabs Preview · ${voice.name}",
                            previewingVoiceId = voice.voiceId,
                            previewErrorMessage = null,
                            previewAuthError = false
                        )
                    }
                },
                onCompletion = {
                    if (activePlayer === player) {
                        activePlayer = null
                    }
                    player.stopAndRelease()
                    if (sessionId == playbackSessionId) {
                        audioFocusController.abandonFocus()
                        _outputState.update {
                            it.copy(previewingVoiceId = null)
                        }
                    }
                },
                onError = { what, extra ->
                    safeLogE("MediaPlayer preview playback error what=$what extra=$extra")
                    if (activePlayer === player) {
                        activePlayer = null
                    }
                    player.stopAndRelease()
                    if (sessionId != playbackSessionId) return@startPlayback
                    audioFocusController.abandonFocus()
                    invalidateCache()
                    _outputState.update {
                        it.copy(
                            previewingVoiceId = null,
                            previewErrorMessage = "Unable to play audio preview for ${voice.name}.",
                            previewAuthError = false
                        )
                    }
                }
            )
        } catch (e: Exception) {
            safeLogE("Failed to configure MediaPlayer for voice preview", e)
            if (activePlayer === player) {
                activePlayer = null
            }
            player.stopAndRelease()
            if (sessionId != playbackSessionId) return
            audioFocusController.abandonFocus()
            invalidateCache()
            _outputState.update {
                it.copy(
                    previewingVoiceId = null,
                    previewErrorMessage = "Unable to play audio preview for ${voice.name}.",
                    previewAuthError = false
                )
            }
        }
    }

    private fun fallbackToNative(
        sessionId: Long,
        text: String,
        languageTag: String,
        speechRate: Float,
        messageId: String?,
        notice: String?
    ) {
        if (sessionId != playbackSessionId) return
        val focusGranted = audioFocusController.requestTransientDuckFocus {
            handleExternalFocusLoss(sessionId)
        }
        if (!focusGranted) {
            usingNative = true
            nativeUtteranceStarted = false
            activeMessageId = null
            _outputState.update {
                it.copy(
                    isSpeaking = false,
                    speakingMessageId = null,
                    lastSpokenMessageId = messageId ?: lastRequest?.messageId,
                    activeEngineLabel = "Android TextToSpeech",
                    statusNotice = notice ?: PLAYBACK_FOCUS_UNAVAILABLE_NOTICE,
                    canRepeat = lastRequest != null || it.canRepeat,
                    previewingVoiceId = null
                )
            }
            return
        }
        usingNative = true
        nativeUtteranceStarted = false
        activeMessageId = messageId
        nativeFallback.speak(
            text = text,
            providerMode = TtsProviderMode.ANDROID_NATIVE,
            gatewayUrl = "",
            languageTag = languageTag,
            speechRate = speechRate,
            messageId = messageId,
            voiceId = "",
            userId = activeUserId
        )
        val nativeState = nativeFallback.outputState.value
        _outputState.update {
            nativeState.copy(
                speakingMessageId = if (nativeState.isSpeaking) {
                    nativeState.speakingMessageId ?: messageId
                } else {
                    null
                },
                lastSpokenMessageId = nativeState.lastSpokenMessageId ?: messageId ?: lastRequest?.messageId,
                activeEngineLabel = "Android TextToSpeech",
                statusNotice = notice ?: nativeState.statusNotice,
                canRepeat = lastRequest != null || nativeState.canRepeat,
                previewingVoiceId = null,
                previewErrorMessage = it.previewErrorMessage,
                previewAuthError = it.previewAuthError
            )
        }
    }

    private fun handleExternalFocusLoss(lostSessionId: Long) {
        scope.launch {
            if (lostSessionId != playbackSessionId) return@launch
            playbackSessionId += 1L
            activeMessageId = null
            stopActivePlaybackOnly()
            _outputState.update {
                it.copy(
                    isSpeaking = false,
                    speakingMessageId = null,
                    previewingVoiceId = null
                )
            }
        }
    }

    override fun stop() {
        playbackSessionId += 1L
        activeMessageId = null
        stopActivePlaybackOnly()
        _outputState.update {
            it.copy(
                isSpeaking = false,
                speakingMessageId = null,
                previewingVoiceId = null
            )
        }
    }

    override fun clearNotice() {
        nativeFallback.clearNotice()
        _outputState.update {
            it.copy(
                statusNotice = null,
                errorMessage = null,
                previewErrorMessage = null,
                previewAuthError = false
            )
        }
    }

    override fun release() {
        playbackSessionId += 1L
        activeMessageId = null
        stopActivePlaybackOnly()
        invalidateCache()
        cleanupStaleCacheFiles(keepFile = null)
        nativeCollectorJob?.cancel()
        nativeFallback.release()
        scope.cancel()
    }

    private fun findValidCachedAudio(
        text: String,
        providerMode: TtsProviderMode,
        languageTag: String,
        speechRate: Float,
        voiceId: String,
        userId: String,
        isPreview: Boolean
    ): CachedTtsAudio? {
        val entry = cachedAudio ?: return null
        val isExpired = (currentTimeMsProvider() - entry.createdAtMs) > cacheTtlMs
        val matches = entry.text == text &&
            entry.providerMode == providerMode &&
            entry.languageTag == languageTag &&
            entry.speechRate == speechRate &&
            entry.voiceId == voiceId &&
            entry.userId == userId &&
            entry.isPreview == isPreview
        if (!matches || isExpired || !entry.file.exists() || entry.file.length() <= 0L) {
            return null
        }
        return entry
    }

    private fun stopActivePlaybackOnly() {
        streamingJob?.cancel()
        streamingJob = null
        nativeUtteranceStarted = false
        releaseActivePlayer()
        nativeFallback.stop()
        audioFocusController.abandonFocus()
    }

    private fun releaseActivePlayer() {
        val current = activePlayer
        activePlayer = null
        current?.stopAndRelease()
    }

    private fun invalidateCache() {
        val previous = cachedAudio
        cachedAudio = null
        previous?.file?.let(::safeDeleteFile)
        cleanupStaleCacheFiles(keepFile = null)
    }

    private fun cleanupStaleCacheFiles(keepFile: File?) {
        val files = cacheDir.listFiles { _, name ->
            name == LEGACY_CACHE_FILE_NAME ||
                (name.startsWith(CACHE_FILE_PREFIX) && (name.endsWith(".mp3") || name.endsWith(".tmp")))
        } ?: return
        for (file in files) {
            if (keepFile == null || file.absolutePath != keepFile.absolutePath) {
                safeDeleteFile(file)
            }
        }
    }

    private fun safeDeleteFile(file: File) {
        try {
            if (file.exists()) file.delete()
        } catch (_: Exception) {
        }
    }

    private fun resolveProtectedPreviewUrl(
        gatewayUrl: String,
        voice: VoiceProfile,
        cleanVoiceId: String
    ): String {
        val raw = voice.previewUrl.trim()
        val encodedVoiceId = URLEncoder.encode(cleanVoiceId, "UTF-8").replace("+", "%20")
        val gatewayPreviewFallback = "$gatewayUrl/v1/voice/previews/$encodedVoiceId"
        if (raw.isEmpty()) {
            return ""
        }
        if (raw.startsWith("/")) {
            return "$gatewayUrl$raw"
        }
        // Custom voices must always route through the authenticated Voice Gateway endpoint
        // so Firebase ID token and X-Firebase-AppCheck headers are enforced.
        if (voice.isCustom && !isSameHttpsOrigin(gatewayUrl, raw)) {
            return gatewayPreviewFallback
        }
        return raw
    }

    private fun isSameHttpsOrigin(baseUrl: String, candidateUrl: String): Boolean {
        val base = runCatching { URI(baseUrl) }.getOrNull() ?: return false
        val target = runCatching { URI(candidateUrl) }.getOrNull() ?: return false
        val baseScheme = base.scheme?.lowercase(Locale.US) ?: return false
        val targetScheme = target.scheme?.lowercase(Locale.US) ?: return false
        val baseHost = base.host?.lowercase(Locale.US) ?: return false
        val targetHost = target.host?.lowercase(Locale.US) ?: return false
        val basePort = if (base.port == -1) 443 else base.port
        val targetPort = if (target.port == -1) 443 else target.port
        return baseScheme == "https" &&
            targetScheme == "https" &&
            baseHost == targetHost &&
            basePort == targetPort
    }

    private fun safeLogE(msg: String, t: Throwable? = null) {
        try {
            if (t != null) Log.e(TAG, msg, t) else Log.e(TAG, msg)
        } catch (_: Throwable) {
        }
    }

    private data class TtsRequest(
        val text: String,
        val providerMode: TtsProviderMode,
        val languageTag: String,
        val speechRate: Float,
        val messageId: String? = null,
        val voiceId: String = "",
        val userId: String = ""
    )

    private data class CachedTtsAudio(
        val file: File,
        val text: String,
        val providerMode: TtsProviderMode,
        val languageTag: String,
        val speechRate: Float,
        val voiceId: String,
        val userId: String,
        val isPreview: Boolean,
        val createdAtMs: Long
    )

    companion object {
        private const val TAG = "HybridVoiceOutput"
        private const val CACHE_FILE_PREFIX = "mob_tts_"
        private const val LEGACY_CACHE_FILE_NAME = "mob_tts_playback.mp3"
        const val DEFAULT_CACHE_TTL_MS = 10 * 60 * 1000L
        internal const val PREVIEW_SAMPLE_TEXT = "Hi, I am MOB. Ready whenever you need a hand."
        internal const val PLAYBACK_FOCUS_UNAVAILABLE_NOTICE =
            "Speech playback paused while another app or call is using audio."
    }
}
