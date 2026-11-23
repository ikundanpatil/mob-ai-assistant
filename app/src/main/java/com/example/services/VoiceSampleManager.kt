package com.example.services

import android.content.ContentResolver
import android.content.Context
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
    suspend fun startRecording(): Result<Unit>
    suspend fun stopRecording(): Result<StagedVoiceSample>
    suspend fun cancelRecording()
    suspend fun stagePickedAudio(uri: Uri): Result<StagedVoiceSample>
    fun deleteSampleFile(file: File?)
    fun clearAllTempSamples()
    fun release()
}

object NoOpVoiceSampleSource : VoiceSampleSource {
    private val _state = MutableStateFlow(VoiceSampleRecordingState())
    override val recordingState: StateFlow<VoiceSampleRecordingState> = _state.asStateFlow()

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
 * - In-app MediaRecorder sample capture into cacheDir/voice_samples
 * - Deterministic cleanup of all temporary files after upload, cancellation, or VM disposal
 */
class AndroidVoiceSampleManager(
    context: Context
) : VoiceSampleSource {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _recordingState = MutableStateFlow(VoiceSampleRecordingState())
    override val recordingState: StateFlow<VoiceSampleRecordingState> = _recordingState.asStateFlow()

    private val tempDir: File
        get() = File(appContext.cacheDir, VoiceSampleValidator.TEMP_DIR_NAME).apply { mkdirs() }

    private var recorder: MediaRecorder? = null
    private var activeRecordingFile: File? = null
    private var recordingStartedAtMs: Long = 0L
    private var timerJob: Job? = null

    init {
        clearAllTempSamples()
    }

    override suspend fun startRecording(): Result<Unit> {
        cancelRecording()
        return withContext(Dispatchers.IO) {
            try {
                val outFile = File(
                    tempDir,
                    "${VoiceSampleValidator.TEMP_FILE_PREFIX}${UUID.randomUUID()}.m4a"
                )
                val mr = createMediaRecorder().apply {
                    setAudioSource(MediaRecorder.AudioSource.MIC)
                    setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioEncodingBitRate(128_000)
                    setAudioSamplingRate(44_100)
                    setAudioChannels(1)
                    setMaxDuration(VoiceSampleValidator.MAX_RECORDING_DURATION_MS)
                    setMaxFileSize(VoiceSampleValidator.MAX_CLONE_SAMPLE_BYTES)
                    setOutputFile(outFile.absolutePath)
                    prepare()
                    start()
                }
                recorder = mr
                activeRecordingFile = outFile
                recordingStartedAtMs = System.currentTimeMillis()
                _recordingState.value = VoiceSampleRecordingState(isRecording = true, elapsedMs = 0L)
                startElapsedTimer()
                Result.success(Unit)
            } catch (e: Exception) {
                safeReleaseRecorder()
                deleteSampleFile(activeRecordingFile)
                activeRecordingFile = null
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

    override suspend fun stopRecording(): Result<StagedVoiceSample> = withContext(Dispatchers.IO) {
        timerJob?.cancel()
        timerJob = null
        val mr = recorder
        val file = activeRecordingFile
        recorder = null
        activeRecordingFile = null
        val elapsedMs = (System.currentTimeMillis() - recordingStartedAtMs).coerceAtLeast(0L)
        _recordingState.value = VoiceSampleRecordingState()

        if (mr == null || file == null) {
            return@withContext Result.failure(IllegalStateException("No active voice recording to stop."))
        }

        try {
            mr.stop()
        } catch (e: Exception) {
            safeReleaseRecorderInstance(mr)
            deleteSampleFile(file)
            safeLogW("Failed to stop voice sample recording cleanly", e)
            return@withContext Result.failure(
                IllegalStateException("Recording was too short or interrupted. Please speak for at least 3 seconds.")
            )
        }
        safeReleaseRecorderInstance(mr)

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
                durationMs = elapsedMs,
                isRecorded = true
            )
        )
    }

    override suspend fun cancelRecording() {
        withContext(Dispatchers.IO) {
            timerJob?.cancel()
            timerJob = null
            safeReleaseRecorder()
            deleteSampleFile(activeRecordingFile)
            activeRecordingFile = null
            _recordingState.value = VoiceSampleRecordingState()
        }
    }

    override suspend fun stagePickedAudio(uri: Uri): Result<StagedVoiceSample> = withContext(Dispatchers.IO) {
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

    override fun deleteSampleFile(file: File?) {
        if (file == null) return
        runCatching {
            if (file.exists()) {
                file.delete()
            }
        }
    }

    override fun clearAllTempSamples() {
        runCatching {
            val dir = File(appContext.cacheDir, VoiceSampleValidator.TEMP_DIR_NAME)
            if (!dir.exists()) return
            dir.listFiles()?.forEach { child ->
                if (child.isFile) {
                    runCatching { child.delete() }
                }
            }
        }
    }

    override fun release() {
        timerJob?.cancel()
        timerJob = null
        safeReleaseRecorder()
        deleteSampleFile(activeRecordingFile)
        activeRecordingFile = null
        clearAllTempSamples()
        _recordingState.value = VoiceSampleRecordingState()
        scope.cancel()
    }

    @Suppress("DEPRECATION")
    private fun createMediaRecorder(): MediaRecorder {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(appContext)
        } else {
            MediaRecorder()
        }
    }

    private fun startElapsedTimer() {
        timerJob?.cancel()
        timerJob = scope.launch {
            while (isActive && _recordingState.value.isRecording) {
                delay(250L)
                val elapsed = (System.currentTimeMillis() - recordingStartedAtMs).coerceAtLeast(0L)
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

    private fun safeReleaseRecorder() {
        val current = recorder
        recorder = null
        if (current != null) {
            safeReleaseRecorderInstance(current)
        }
    }

    private fun safeReleaseRecorderInstance(mr: MediaRecorder) {
        try {
            mr.reset()
        } catch (_: Exception) {
        }
        try {
            mr.release()
        } catch (_: Exception) {
        }
    }

    private fun safeLogW(msg: String, t: Throwable? = null) {
        try {
            if (t != null) Log.w(TAG, msg, t) else Log.w(TAG, msg)
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val TAG = "AndroidVoiceSampleMgr"
    }
}
