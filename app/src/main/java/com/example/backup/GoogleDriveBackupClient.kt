package com.example.backup

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

sealed interface DriveApiResult<out T> {
    data class Success<T>(val value: T) : DriveApiResult<T>
    data class Unauthorized(val message: String) : DriveApiResult<Nothing>
    data class QuotaExceeded(val message: String) : DriveApiResult<Nothing>
    data class PermissionRevoked(val message: String) : DriveApiResult<Nothing>
    data class NotFound(val message: String) : DriveApiResult<Nothing>
    data class NetworkError(val message: String) : DriveApiResult<Nothing>
}

interface DriveBackupApi {
    suspend fun fetchStorageQuota(accessToken: String): DriveApiResult<DriveStorageQuota>
    suspend fun listBackups(accessToken: String): DriveApiResult<List<DriveBackupEntry>>
    suspend fun uploadBackup(
        accessToken: String,
        fileName: String,
        encryptedEnvelopeBytes: ByteArray,
        appProperties: Map<String, String>
    ): DriveApiResult<DriveBackupEntry>
    suspend fun downloadBackupBytes(accessToken: String, fileId: String): DriveApiResult<ByteArray>
    suspend fun deleteBackup(accessToken: String, fileId: String): DriveApiResult<Unit>
}

/**
 * Pure-OkHttp Google Drive REST v3 client targeting ONLY the app-private `appDataFolder` space
 * and `about.get?fields=storageQuota(...)`.
 */
class GoogleDriveBackupClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val driveApiBaseUrl: String = DEFAULT_DRIVE_API_BASE,
    private val driveUploadBaseUrl: String = DEFAULT_DRIVE_UPLOAD_BASE
) : DriveBackupApi {

    init {
        require(driveApiBaseUrl.startsWith("https://", ignoreCase = true)) {
            "Google Drive API base URL must use HTTPS."
        }
        require(driveUploadBaseUrl.startsWith("https://", ignoreCase = true)) {
            "Google Drive upload base URL must use HTTPS."
        }
    }

    override suspend fun fetchStorageQuota(accessToken: String): DriveApiResult<DriveStorageQuota> =
        withContext(Dispatchers.IO) {
            val fields = URLEncoder.encode(
                "storageQuota(limit,usage,usageInDrive,usageInTrash),user(emailAddress,displayName)",
                "UTF-8"
            )
            val req = Request.Builder()
                .url("${driveApiBaseUrl.trimEnd('/')}/about?fields=$fields")
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()

            executeJsonCall(req) { body -> PureJsonCodec.parseDriveAbout(body) }
        }

    override suspend fun listBackups(accessToken: String): DriveApiResult<List<DriveBackupEntry>> =
        withContext(Dispatchers.IO) {
            val fields = URLEncoder.encode(
                "files(id,name,size,modifiedTime,appProperties)",
                "UTF-8"
            )
            val orderBy = URLEncoder.encode("modifiedTime desc", "UTF-8")
            val url = "${driveApiBaseUrl.trimEnd('/')}/files" +
                "?spaces=appDataFolder&fields=$fields&orderBy=$orderBy&pageSize=25"
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()

            executeJsonCall(req) { body -> PureJsonCodec.parseDriveFileList(body) }
        }

    override suspend fun uploadBackup(
        accessToken: String,
        fileName: String,
        encryptedEnvelopeBytes: ByteArray,
        appProperties: Map<String, String>
    ): DriveApiResult<DriveBackupEntry> = withContext(Dispatchers.IO) {
        val metadataJson = PureJsonCodec.serializeDriveMetadata(
            name = fileName,
            appProperties = appProperties
        )
        val boundary = "mob_drive_${UUID.randomUUID().toString().replace("-", "")}"
        val multipartBody = MultipartBody.Builder(boundary)
            .setType("multipart/related".toMediaType())
            .addPart(
                metadataJson.toRequestBody("application/json; charset=UTF-8".toMediaType())
            )
            .addPart(
                encryptedEnvelopeBytes.toRequestBody("application/octet-stream".toMediaType())
            )
            .build()

        val fields = URLEncoder.encode("id,name,size,modifiedTime,appProperties", "UTF-8")
        val url = "${driveUploadBaseUrl.trimEnd('/')}/files?uploadType=multipart&fields=$fields"
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .post(multipartBody)
            .build()

        executeJsonCall(req) { body -> PureJsonCodec.parseDriveSingleFile(body) }
    }

    override suspend fun downloadBackupBytes(
        accessToken: String,
        fileId: String
    ): DriveApiResult<ByteArray> = withContext(Dispatchers.IO) {
        val encodedId = URLEncoder.encode(fileId, "UTF-8")
        val url = "${driveApiBaseUrl.trimEnd('/')}/files/$encodedId?alt=media"
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        try {
            httpClient.newCall(req).execute().use { response ->
                val rawBytes = response.body?.bytes() ?: ByteArray(0)
                if (response.isSuccessful) {
                    DriveApiResult.Success(rawBytes)
                } else {
                    mapHttpFailure(
                        code = response.code,
                        errorBody = runCatching { String(rawBytes, Charsets.UTF_8) }.getOrDefault("")
                    )
                }
            }
        } catch (e: IOException) {
            safeLogW("Drive backup download interrupted", e)
            DriveApiResult.NetworkError("Network connection interrupted while downloading backup.")
        } catch (e: Exception) {
            safeLogW("Drive backup download failed", e)
            DriveApiResult.NetworkError(e.localizedMessage ?: "Unable to download backup from Google Drive.")
        }
    }

    override suspend fun deleteBackup(
        accessToken: String,
        fileId: String
    ): DriveApiResult<Unit> = withContext(Dispatchers.IO) {
        val encodedId = URLEncoder.encode(fileId, "UTF-8")
        val url = "${driveApiBaseUrl.trimEnd('/')}/files/$encodedId"
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .delete()
            .build()

        try {
            httpClient.newCall(req).execute().use { response ->
                val errBody = if (response.isSuccessful) "" else response.body?.string().orEmpty()
                if (response.isSuccessful || response.code == 204) {
                    DriveApiResult.Success(Unit)
                } else {
                    mapHttpFailure(response.code, errBody)
                }
            }
        } catch (e: IOException) {
            safeLogW("Drive backup delete failed due to IO error", e)
            DriveApiResult.NetworkError("Network error while deleting cloud backup.")
        } catch (e: Exception) {
            safeLogW("Drive backup delete failed", e)
            DriveApiResult.NetworkError(e.localizedMessage ?: "Could not delete cloud backup.")
        }
    }

    private inline fun <T> executeJsonCall(
        request: Request,
        parser: (String) -> T
    ): DriveApiResult<T> {
        return try {
            httpClient.newCall(request).execute().use { response ->
                val bodyString = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return mapHttpFailure(response.code, bodyString)
                }
                val parsed = parser(bodyString)
                DriveApiResult.Success(parsed)
            }
        } catch (e: IOException) {
            safeLogW("Drive network IO error", e)
            DriveApiResult.NetworkError("Network connection lost while talking to Google Drive.")
        } catch (e: Exception) {
            safeLogW("Drive response handling failed", e)
            DriveApiResult.NetworkError(e.localizedMessage ?: "Unexpected response from Google Drive.")
        }
    }

    private fun <T> mapHttpFailure(code: Int, errorBody: String): DriveApiResult<T> {
        safeLogW("Drive HTTP failure status=$code")
        return when (code) {
            401 -> DriveApiResult.Unauthorized(
                "Google Drive session expired or was revoked. Please reconnect Google Drive."
            )
            403 -> {
                val lower = errorBody.lowercase()
                when {
                    lower.contains("storagequotaexceeded") || lower.contains("quota") -> {
                        DriveApiResult.QuotaExceeded(
                            "Not enough Google Drive storage space available for this backup."
                        )
                    }
                    else -> {
                        DriveApiResult.PermissionRevoked(
                            "Google Drive access permission is missing or was revoked."
                        )
                    }
                }
            }
            404 -> DriveApiResult.NotFound("Selected backup no longer exists on Google Drive.")
            429 -> DriveApiResult.NetworkError(
                "Google Drive is temporarily rate-limiting requests. Please try again in a moment."
            )
            in 500..599 -> DriveApiResult.NetworkError(
                "Google Drive service is temporarily unavailable (HTTP $code)."
            )
            else -> DriveApiResult.NetworkError("Google Drive request failed (HTTP $code).")
        }
    }

    private fun safeLogW(msg: String, t: Throwable? = null) {
        try {
            if (t != null) Log.w(TAG, msg, t) else Log.w(TAG, msg)
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val TAG = "GoogleDriveBackupClient"
        const val DEFAULT_DRIVE_API_BASE = "https://www.googleapis.com/drive/v3"
        const val DEFAULT_DRIVE_UPLOAD_BASE = "https://www.googleapis.com/upload/drive/v3"

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
