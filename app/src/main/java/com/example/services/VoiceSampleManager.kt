package com.example.services

import android.content.ContentResolver
import android.content.Context
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID

data class StagedVoiceSample(
    val file: File,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val isRecorded: Boolean
)

data class VoiceSampleRecordingState(
    val isRecording: Boolean = false,
    val elapsedMs: Long = 0L
)

data class SamplePlaybackState(
    val isPlaying: Boolean = false,
    val errorMessage: String? = null
)

enum class RecordingLimitReason {
    MAX_DURATION,
    MAX_FILE_SIZE
}

sealed interface VoiceSampleEvent {
    data class RecordingAutoCompleted(
        val sample: StagedVoiceSample,
        val reason: RecordingLimitReason
    ) : VoiceSampleEvent

    data class RecordingFailed(val message: String) : VoiceSampleEvent
}

internal interface SampleRecorder {
    fun configureAndStart(
        outputFile: File,
        maxDurationMs: Int,
        maxFileSizeBytes: Long,
        onMaxDurationReached: () -> Unit,
        onMaxFileSizeReached: () -> Unit,
        onError: (what: Int, extra: Int) -> Unit
    )
    fun stop()
    fun resetAndRelease()
}

internal fun interface SampleRecorderFactory {
    fun create(): SampleRecorder
}

private class AndroidSampleRecorderFactory(
    private val appContext: Context
) : SampleRecorderFactory {
    override fun create(): SampleRecorder = AndroidSampleRecorder(appContext)
}

private class AndroidSampleRecorder(
    private val appContext: Context
) : SampleRecorder {
    @Suppress("DEPRECATION")
    private val mediaRecorder: MediaRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        MediaRecorder(appContext)
    } else {
        MediaRecorder()
    }

    override fun configureAndStart(
        outputFile: File,
        maxDurationMs: Int,
        maxFileSizeBytes: Long,
        onMaxDurationReached: () -> Unit,
        onMaxFileSizeReached: () -> Unit,
        onError: (what: Int, extra: Int) -> Unit
    ) {
        mediaRecorder.apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioEncodingBitRate(128_000)
            setAudioSamplingRate(44_100)
            setAudioChannels(1)
            setMaxDuration(maxDurationMs)
            setMaxFileSize(maxFileSizeBytes)
            setOnInfoListener { _, what, _ ->
                when (what) {
                    MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED -> onMaxDurationReached()
                    MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED -> onMaxFileSizeReached()
                }
            }
            setOnErrorListener { _, what, extra ->
                onError(what, extra)
            }
            setOutputFile(outputFile.absolutePath)
            prepare()
            start()
        }
    }

    override fun stop() {
        mediaRecorder.stop()
    }

    override fun resetAndRelease() {
        try {
            mediaRecorder.reset()
        } catch (_: Exception) {
        }
        try {
            mediaRecorder.release()
        } catch (_: Exception) {
        }
    }
}

object VoiceSampleValidator {
    const val MIN_CLONE_SAMPLE_BYTES: Long = 1024L
    const val MAX_CLONE_SAMPLE_BYTES: Long = 10L * 1024L * 1024L
    const val MAX_RECORDING_DURATION_MS: Int = 60_000
    const val TEMP_DIR_NAME = "voice_samples"
    const val TEMP_FILE_PREFIX = "mob_clone_sample_"

    private val extensionToMime = mapOf(
        "mp3" to "audio/mpeg",
        "wav" to "audio/wav",
        "m4a" to "audio/mp4",
        "mp4" to "audio/mp4",
        "aac" to "audio/aac",
        "ogg" to "audio/ogg",
        "oga" to "audio/ogg",
        "flac" to "audio/flac",
        "webm" to "audio/webm"
    )

    private val mimeToExtension = mapOf(
        "audio/mpeg" to "mp3",
        "audio/mp3" to "mp3",
        "audio/wav" to "wav",
        "audio/x-wav" to "wav",
        "audio/wave" to "wav",
        "audio/vnd.wave" to "wav",
        "audio/mp4" to "m4a",
        "audio/m4a" to "m4a",
        "audio/x-m4a" to "m4a",
        "audio/aac" to "aac",
        "audio/aacp" to "aac",
        "audio/ogg" to "ogg",
        "audio/opus" to "ogg",
        "audio/flac" to "flac",
        "audio/x-flac" to "flac",
        "audio/webm" to "webm"
    )

    fun resolveAudioMimeAndExt(mimeType: String?, fileName: String?): Pair<String, String>? {
        val cleanMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        val extFromMime = mimeToExtension[cleanMime]
        if (extFromMime != null) {
            return cleanMime to extFromMime
        }

        val cleanName = fileName?.trim().orEmpty()
        val rawExt = cleanName.substringAfterLast('.', "").lowercase(Locale.US)
        val mimeFromExt = extensionToMime[rawExt]
        if (mimeFromExt != null) {
            return mimeFromExt to rawExt
        }

        return null
    }

    fun isAllowedAudioMime(mimeType: String?): Boolean {
        val clean = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        return clean in mimeToExtension
    }

    fun validateSize(sizeBytes: Long): String? {
        if (sizeBytes < MIN_CLONE_SAMPLE_BYTES) {
            return "Audio sample is too short or empty. Record or pick a clearer clip."
        }
        if (sizeBytes > MAX_CLONE_SAMPLE_BYTES) {
            return "Audio sample exceeds the 10 MB limit. Choose a shorter clip."
        }
        return null
    }

    fun sanitizeFileName(rawName: String?, fallbackExt: String = "m4a"): String {
        val base = rawName
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.trim()
            .orEmpty()
        val cleaned = base.replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('_')
            .take(64)
        if (cleaned.isNotEmpty() && '.' in cleaned) {
            return cleaned
        }
        val cleanExt = fallbackExt.lowercase(Locale.US).ifBlank { "m4a" }
        return if (cleaned.isNotEmpty()) "$cleaned.$cleanExt" else "voice_sample.$cleanExt"
    }
}

interface VoiceSampleSource {
    val recordingState: StateFlow<VoiceSampleRecordingState>
    val samplePlaybackState: StateFlow<SamplePlaybackState>
        get() = MutableStateFlow(SamplePlaybackState()).asStateFlow()
    val events: SharedFlow<VoiceSampleEvent>
        get() = MutableSharedFlow<VoiceSampleEvent>().asSharedFlow()

    suspend fun startRecording(): Result<Unit>
    suspend fun stopRecording(): Result<StagedVoiceSample>
    suspend fun cancelRecording()
    suspend fun stagePickedAudio(uri: Uri): Result<StagedVoiceSample>
    fun startSamplePlayback(file: File) {}
    fun stopSamplePlayback() {}
    fun clearSamplePlaybackError() {}
    fun deleteSampleFile(file: File?)
    fun clearAllTempSamples()
    fun release()
}

object NoOpVoiceSampleSource : VoiceSampleSource {
    private val _state = MutableStateFlow(VoiceSampleRecordingState())
    override val recordingState: StateFlow<VoiceSampleRecordingState> = _state.asStateFlow()

    private val _playbackState = MutableStateFlow(SamplePlaybackState())
    override val samplePlaybackState: StateFlow<SamplePlaybackState> = _playbackState.asStateFlow()

    private val _events = MutableSharedFlow<VoiceSampleEvent>()
    override val events: SharedFlow<VoiceSampleEvent> = _events.asSharedFlow()

    override suspend fun startRecording(): Result<Unit> =
        Result.failure(IllegalStateException("Voice sample recorder unavailable in this configuration."))

    override suspend fun stopRecording(): Result<StagedVoiceSample> =
        Result.failure(IllegalStateException("Voice sample recorder unavailable in this configuration."))

    override suspend fun cancelRecording() {}

    override suspend fun stagePickedAudio(uri: Uri): Result<StagedVoiceSample> =
        Result.failure(IllegalStateException("Audio file picker is unavailable in this configuration."))

    override fun deleteSampleFile(file: File?) {
        runCatching { if (file != null && file.exists()) file.delete() }
    }

    override fun clearAllTempSamples() {}

    override fun release() {}
}

/**
 * Manages temporary local audio samples for ElevenLabs voice cloning:
 * - Zero-permission SAF OpenDocument audio staging with strict MIME/size bounds
 * - In-app MediaRecorder sample capture into cacheDir/voice_samples with safe 60s/10MB auto-stop callbacks
 * - Local staged sample playback/stop verification prior to upload
 * - Deterministic cleanup of all temporary files after upload, cancellation, or VM disposal
 */
class AndroidVoiceSampleManager internal constructor(
    context: Context,
    private val recorderFactory: SampleRecorderFactory,
    private val audioPlayerFactory: AudioFilePlayerFactory,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() }
) : VoiceSampleSource {

    constructor(context: Context) : this(
        context = context.applicationContext,
        recorderFactory = AndroidSampleRecorderFactory(context.applicationContext),
        audioPlayerFactory = AndroidAudioFilePlayerFactory()
    )

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
    private val recorderLock = Any()

    private val _recordingState = MutableStateFlow(VoiceSampleRecordingState())
    override val recordingState: StateFlow<VoiceSampleRecordingState> = _recordingState.asStateFlow()

    private val _samplePlaybackState = MutableStateFlow(SamplePlaybackState())
    override val samplePlaybackState: StateFlow<SamplePlaybackState> = _samplePlaybackState.asStateFlow()

    private val _events = MutableSharedFlow<VoiceSampleEvent>(extraBufferCapacity = 16)
    override val events: SharedFlow<VoiceSampleEvent> = _events.asSharedFlow()

    private val tempDir: File
        get() = File(appContext.cacheDir, VoiceSampleValidator.TEMP_DIR_NAME).apply { mkdirs() }

    private var activeSessionId: Long = 0L
    private var activeRecorder: SampleRecorder? = null
    private var activeRecordingFile: File? = null
    private var recordingStartedAtMs: Long = 0L
    private var timerJob: Job? = null
    private var lastAutoCompletedSessionId: Long = -1L
    private var lastAutoCompletedSample: StagedVoiceSample? = null

    private val playbackLock = Any()
    private var playbackSessionId: Long = 0L
    private var activeSamplePlayer: AudioFilePlayer? = null

    override suspend fun startRecording(): Result<Unit> {
        stopSamplePlayback()
        cancelRecording()
        return withContext(ioDispatcher) {
            val outFile = File(
                tempDir,
                "${VoiceSampleValidator.TEMP_FILE_PREFIX}${UUID.randomUUID()}.m4a"
            )
            var createdRecorder: SampleRecorder? = null
            try {
                val mr = recorderFactory.create()
                createdRecorder = mr
                val sessionId = synchronized(recorderLock) {
                    activeSessionId += 1L
                    lastAutoCompletedSessionId = -1L
                    lastAutoCompletedSample = null
                    activeRecorder = mr
                    activeRecordingFile = outFile
                    recordingStartedAtMs = nowMsProvider()
                    activeSessionId
                }

                mr.configureAndStart(
                    outputFile = outFile,
                    maxDurationMs = VoiceSampleValidator.MAX_RECORDING_DURATION_MS,
                    maxFileSizeBytes = VoiceSampleValidator.MAX_CLONE_SAMPLE_BYTES,
                    onMaxDurationReached = {
                        handleMaxLimitReached(sessionId, RecordingLimitReason.MAX_DURATION)
                    },
                    onMaxFileSizeReached = {
                        handleMaxLimitReached(sessionId, RecordingLimitReason.MAX_FILE_SIZE)
                    },
                    onError = { what, _ ->
                        handleRecorderError(sessionId, what)
                    }
                )

                val stillActive = synchronized(recorderLock) {
                    activeSessionId == sessionId && activeRecorder === mr
                }
                if (!stillActive) {
                    runCatching { mr.stop() }
                    mr.resetAndRelease()
                    deleteSampleFile(outFile)
                    return@withContext Result.failure(IllegalStateException("Recording was cancelled."))
                }

                _recordingState.value = VoiceSampleRecordingState(isRecording = true, elapsedMs = 0L)
                startElapsedTimer(sessionId)
                Result.success(Unit)
            } catch (e: Exception) {
                synchronized(recorderLock) {
                    if (activeRecorder === createdRecorder) {
                        activeRecorder = null
                    }
                    if (activeRecordingFile == outFile) {
                        activeRecordingFile = null
                    }
                    lastAutoCompletedSample = null
                }
                createdRecorder?.resetAndRelease()
                deleteSampleFile(outFile)
                _recordingState.value = VoiceSampleRecordingState()
                safeLogW("Failed to start voice sample recording", e)
                Result.failure(
                    IllegalStateException(
                        "Unable to start microphone recording. Check microphone availability and try again."
                    )
                )
            }
        }
    }

    override suspend fun stopRecording(): Result<StagedVoiceSample> = withContext(ioDispatcher) {
        timerJob?.cancel()
        timerJob = null

        val claimed = synchronized(recorderLock) {
            val mr = activeRecorder
            val file = activeRecordingFile
            if (mr == null || file == null) {
                val autoSample = if (lastAutoCompletedSessionId == activeSessionId) {
                    lastAutoCompletedSample
                } else {
                    null
                }
                lastAutoCompletedSample = null
                lastAutoCompletedSessionId = -1L
                return@synchronized ClaimedStop(null, null, 0L, autoSample)
            }
            activeSessionId += 1L
            activeRecorder = null
            activeRecordingFile = null
            lastAutoCompletedSample = null
            lastAutoCompletedSessionId = -1L
            val elapsedMs = (nowMsProvider() - recordingStartedAtMs).coerceIn(
                0L,
                VoiceSampleValidator.MAX_RECORDING_DURATION_MS.toLong()
            )
            ClaimedStop(mr, file, elapsedMs, null)
        }

        _recordingState.value = VoiceSampleRecordingState()

        if (claimed.alreadyCompleted != null) {
            return@withContext Result.success(claimed.alreadyCompleted)
        }

        val mr = claimed.recorder
        val file = claimed.file
        if (mr == null || file == null) {
            return@withContext Result.failure(IllegalStateException("No active voice recording to stop."))
        }

        try {
            mr.stop()
        } catch (e: Exception) {
            mr.resetAndRelease()
            deleteSampleFile(file)
            safeLogW("Failed to stop voice sample recording cleanly", e)
            return@withContext Result.failure(
                IllegalStateException("Recording was too short or interrupted. Please speak for at least 3 seconds.")
            )
        }
        mr.resetAndRelease()

        val size = file.length()
        val sizeError = VoiceSampleValidator.validateSize(size)
        if (sizeError != null) {
            deleteSampleFile(file)
            return@withContext Result.failure(IllegalStateException(sizeError))
        }

        Result.success(
            StagedVoiceSample(
                file = file,
                displayName = "Recorded Voice Sample.m4a",
                mimeType = "audio/mp4",
                sizeBytes = size,
                durationMs = claimed.elapsedMs,
                isRecorded = true
            )
        )
    }

    override suspend fun cancelRecording() {
        withContext(ioDispatcher) {
            timerJob?.cancel()
            timerJob = null
            val mr: SampleRecorder?
            val file: File?
            val staleAutoFile: File?
            synchronized(recorderLock) {
                activeSessionId += 1L
                mr = activeRecorder
                file = activeRecordingFile
                activeRecorder = null
                activeRecordingFile = null
                staleAutoFile = lastAutoCompletedSample?.file
                lastAutoCompletedSample = null
                lastAutoCompletedSessionId = -1L
            }
            _recordingState.value = VoiceSampleRecordingState()
            if (mr != null) {
                runCatching { mr.stop() }
                mr.resetAndRelease()
            }
            deleteSampleFile(file)
            deleteSampleFile(staleAutoFile)
        }
    }

    override suspend fun stagePickedAudio(uri: Uri): Result<StagedVoiceSample> = withContext(ioDispatcher) {
        stopSamplePlayback()
        cancelRecording()
        val resolver = appContext.contentResolver
        val (displayName, reportedSize) = queryUriMetadata(resolver, uri)
        if (reportedSize != null && reportedSize > VoiceSampleValidator.MAX_CLONE_SAMPLE_BYTES) {
            return@withContext Result.failure(
                IllegalStateException("Audio sample exceeds the 10 MB limit. Choose a shorter clip.")
            )
        }

        val rawMime = resolver.getType(uri)
            ?: MimeTypeMap.getFileExtensionFromUrl(uri.toString())
                ?.takeIf { it.isNotBlank() }
                ?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.lowercase(Locale.US)) }

        val resolved = VoiceSampleValidator.resolveAudioMimeAndExt(rawMime, displayName)
            ?: return@withContext Result.failure(
                IllegalStateException("Unsupported audio format. Pick MP3, WAV, M4A, AAC, OGG, FLAC, or WebM.")
            )
        val (safeMime, ext) = resolved
        val safeName = VoiceSampleValidator.sanitizeFileName(displayName, ext)
        val targetFile = File(
            tempDir,
            "${VoiceSampleValidator.TEMP_FILE_PREFIX}${UUID.randomUUID()}.$ext"
        )

        try {
            val bytesCopied = resolver.openInputStream(uri)?.use { input ->
                FileOutputStream(targetFile).use { output ->
                    copyBounded(input, output, VoiceSampleValidator.MAX_CLONE_SAMPLE_BYTES)
                }
            } ?: run {
                deleteSampleFile(targetFile)
                return@withContext Result.failure(
                    IllegalStateException("Could not open the selected audio file.")
                )
            }

            if (bytesCopied < 0L) {
                deleteSampleFile(targetFile)
                return@withContext Result.failure(
                    IllegalStateException("Audio sample exceeds the 10 MB limit. Choose a shorter clip.")
                )
            }

            val sizeError = VoiceSampleValidator.validateSize(bytesCopied)
            if (sizeError != null) {
                deleteSampleFile(targetFile)
                return@withContext Result.failure(IllegalStateException(sizeError))
            }

            Result.success(
                StagedVoiceSample(
                    file = targetFile,
                    displayName = safeName,
                    mimeType = safeMime,
                    sizeBytes = bytesCopied,
                    durationMs = 0L,
                    isRecorded = false
                )
            )
        } catch (e: Exception) {
            deleteSampleFile(targetFile)
            safeLogW("Failed to stage picked audio sample", e)
            Result.failure(
                IllegalStateException("Unable to read the selected audio file. Please pick another recording.")
            )
        }
    }

    override fun startSamplePlayback(file: File) {
        if (!file.exists() || file.length() <= 0L) {
            _samplePlaybackState.value = SamplePlaybackState(
                isPlaying = false,
                errorMessage = "Audio sample file is missing or empty."
            )
            return
        }

        val previousPlayer: AudioFilePlayer?
        val currentSession: Long
        val player = audioPlayerFactory.create()
        synchronized(playbackLock) {
            playbackSessionId += 1L
            currentSession = playbackSessionId
            previousPlayer = activeSamplePlayer
            activeSamplePlayer = player
        }
        previousPlayer?.stopAndRelease()
        _samplePlaybackState.value = SamplePlaybackState(isPlaying = false, errorMessage = null)

        try {
            player.startPlayback(
                file = file,
                onPrepared = {
                    val active = synchronized(playbackLock) {
                        playbackSessionId == currentSession && activeSamplePlayer === player
                    }
                    if (!active) {
                        player.stopAndRelease()
                        return@startPlayback
                    }
                    _samplePlaybackState.value = SamplePlaybackState(isPlaying = true, errorMessage = null)
                },
                onCompletion = {
                    synchronized(playbackLock) {
                        if (activeSamplePlayer === player) {
                            activeSamplePlayer = null
                        }
                    }
                    player.stopAndRelease()
                    if (playbackSessionId == currentSession) {
                        _samplePlaybackState.value = SamplePlaybackState(isPlaying = false, errorMessage = null)
                    }
                },
                onError = { what, extra ->
                    safeLogW("Voice sample playback error what=$what extra=$extra")
                    synchronized(playbackLock) {
                        if (activeSamplePlayer === player) {
                            activeSamplePlayer = null
                        }
                    }
                    player.stopAndRelease()
                    if (playbackSessionId == currentSession) {
                        _samplePlaybackState.value = SamplePlaybackState(
                            isPlaying = false,
                            errorMessage = "Unable to play this audio sample on your device."
                        )
                    }
                }
            )
        } catch (e: Exception) {
            safeLogW("Failed to start voice sample playback", e)
            synchronized(playbackLock) {
                if (activeSamplePlayer === player) {
                    activeSamplePlayer = null
                }
            }
            player.stopAndRelease()
            if (playbackSessionId == currentSession) {
                _samplePlaybackState.value = SamplePlaybackState(
                    isPlaying = false,
                    errorMessage = "Unable to play this audio sample on your device."
                )
            }
        }
    }

    override fun stopSamplePlayback() {
        val playerToStop: AudioFilePlayer?
        synchronized(playbackLock) {
            playbackSessionId += 1L
            playerToStop = activeSamplePlayer
            activeSamplePlayer = null
        }
        playerToStop?.stopAndRelease()
        _samplePlaybackState.value = SamplePlaybackState(isPlaying = false, errorMessage = null)
    }

    override fun clearSamplePlaybackError() {
        _samplePlaybackState.value = _samplePlaybackState.value.copy(errorMessage = null)
    }

    override fun deleteSampleFile(file: File?) {
        if (file == null) return
        runCatching {
            if (file.exists()) {
                file.delete()
            }
        }
    }

    override fun clearAllTempSamples() {
        clearTempSamples(forceDeleteAll = false)
    }

    private fun clearTempSamples(forceDeleteAll: Boolean) {
        val protectedPaths = if (forceDeleteAll) {
            emptySet()
        } else {
            synchronized(recorderLock) {
                setOfNotNull(
                    activeRecordingFile?.absolutePath,
                    lastAutoCompletedSample?.file?.absolutePath
                )
            }
        }
        runCatching {
            val dir = File(appContext.cacheDir, VoiceSampleValidator.TEMP_DIR_NAME)
            if (!dir.exists()) return
            dir.listFiles()?.forEach { child ->
                if (child.isFile && child.absolutePath !in protectedPaths) {
                    runCatching { child.delete() }
                }
            }
        }
    }

    override fun release() {
        stopSamplePlayback()
        timerJob?.cancel()
        timerJob = null
        val mr: SampleRecorder?
        val file: File?
        val staleAutoFile: File?
        synchronized(recorderLock) {
            activeSessionId += 1L
            mr = activeRecorder
            file = activeRecordingFile
            activeRecorder = null
            activeRecordingFile = null
            staleAutoFile = lastAutoCompletedSample?.file
            lastAutoCompletedSample = null
            lastAutoCompletedSessionId = -1L
        }
        if (mr != null) {
            runCatching { mr.stop() }
            mr.resetAndRelease()
        }
        deleteSampleFile(file)
        deleteSampleFile(staleAutoFile)
        clearTempSamples(forceDeleteAll = true)
        _recordingState.value = VoiceSampleRecordingState()
        scope.cancel()
    }

    private fun handleMaxLimitReached(sessionId: Long, reason: RecordingLimitReason) {
        val claimedRecorder: SampleRecorder?
        val claimedFile: File?
        val startedAt: Long
        synchronized(recorderLock) {
            if (activeSessionId != sessionId || activeRecorder == null || activeRecordingFile == null) {
                return
            }
            claimedRecorder = activeRecorder
            claimedFile = activeRecordingFile
            startedAt = recordingStartedAtMs
            activeRecorder = null
            activeRecordingFile = null
        }

        timerJob?.cancel()
        timerJob = null
        _recordingState.value = VoiceSampleRecordingState(isRecording = false, elapsedMs = 0L)

        scope.launch(ioDispatcher) {
            // Per Android MediaRecorder contract, native recording has already stopped when OnInfo fires;
            // resetAndRelease() flushes/closes the file cleanly without throwing stop() IllegalStateException.
            claimedRecorder?.resetAndRelease()

            val file = claimedFile ?: return@launch
            val size = file.length()
            val sizeError = VoiceSampleValidator.validateSize(size)
            if (sizeError != null) {
                deleteSampleFile(file)
                _events.tryEmit(VoiceSampleEvent.RecordingFailed(sizeError))
                return@launch
            }

            val elapsedMs = if (reason == RecordingLimitReason.MAX_DURATION) {
                VoiceSampleValidator.MAX_RECORDING_DURATION_MS.toLong()
            } else {
                (nowMsProvider() - startedAt).coerceIn(
                    1L,
                    VoiceSampleValidator.MAX_RECORDING_DURATION_MS.toLong()
                )
            }
            val sample = StagedVoiceSample(
                file = file,
                displayName = "Recorded Voice Sample.m4a",
                mimeType = "audio/mp4",
                sizeBytes = size,
                durationMs = elapsedMs,
                isRecorded = true
            )

            val shouldEmit = synchronized(recorderLock) {
                if (activeSessionId == sessionId) {
                    lastAutoCompletedSessionId = sessionId
                    lastAutoCompletedSample = sample
                    true
                } else {
                    false
                }
            }
            if (shouldEmit) {
                _events.tryEmit(VoiceSampleEvent.RecordingAutoCompleted(sample, reason))
            } else {
                deleteSampleFile(file)
            }
        }
    }

    private fun handleRecorderError(sessionId: Long, what: Int) {
        val claimedRecorder: SampleRecorder?
        val claimedFile: File?
        synchronized(recorderLock) {
            if (activeSessionId != sessionId || activeRecorder == null) {
                return
            }
            activeSessionId += 1L
            claimedRecorder = activeRecorder
            claimedFile = activeRecordingFile
            activeRecorder = null
            activeRecordingFile = null
            lastAutoCompletedSample = null
            lastAutoCompletedSessionId = -1L
        }

        timerJob?.cancel()
        timerJob = null
        _recordingState.value = VoiceSampleRecordingState()

        scope.launch(ioDispatcher) {
            claimedRecorder?.resetAndRelease()
            deleteSampleFile(claimedFile)
            _events.tryEmit(
                VoiceSampleEvent.RecordingFailed(
                    "Microphone recording was interrupted (error $what). Please try again."
                )
            )
        }
    }

    private fun startElapsedTimer(sessionId: Long) {
        timerJob?.cancel()
        timerJob = scope.launch {
            while (isActive) {
                val keepRunning = synchronized(recorderLock) {
                    activeSessionId == sessionId && activeRecorder != null
                }
                if (!keepRunning || !_recordingState.value.isRecording) break
                delay(250L)
                val stillSame = synchronized(recorderLock) {
                    activeSessionId == sessionId && activeRecorder != null
                }
                if (!stillSame) break
                val elapsed = (nowMsProvider() - recordingStartedAtMs)
                    .coerceIn(0L, VoiceSampleValidator.MAX_RECORDING_DURATION_MS.toLong())
                _recordingState.value = VoiceSampleRecordingState(isRecording = true, elapsedMs = elapsed)
                if (elapsed >= VoiceSampleValidator.MAX_RECORDING_DURATION_MS) {
                    break
                }
            }
        }
    }

    private fun copyBounded(
        input: java.io.InputStream,
        output: FileOutputStream,
        maxBytes: Long
    ): Long {
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                return -1L
            }
            output.write(buffer, 0, read)
        }
        output.flush()
        return total
    }

    private fun queryUriMetadata(resolver: ContentResolver, uri: Uri): Pair<String?, Long?> {
        var displayName: String? = null
        var sizeBytes: Long? = null
        runCatching {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        displayName = cursor.getString(nameIdx)
                    }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        sizeBytes = cursor.getLong(sizeIdx)
                    }
                }
            }
        }
        return displayName to sizeBytes
    }

    private fun safeLogW(msg: String, t: Throwable? = null) {
        try {
            if (t != null) Log.w(TAG, msg, t) else Log.w(TAG, msg)
        } catch (_: Throwable) {
        }
    }

    private data class ClaimedStop(
        val recorder: SampleRecorder?,
        val file: File?,
        val elapsedMs: Long,
        val alreadyCompleted: StagedVoiceSample?
    )

    companion object {
        private const val TAG = "AndroidVoiceSampleMgr"
    }
}
