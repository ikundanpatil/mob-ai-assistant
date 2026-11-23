package com.example.backup

import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.util.Log
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed interface DriveAuthOutcome {
    data class Authorized(val accessToken: String) : DriveAuthOutcome
    data class NeedsUserConsent(val intentSender: IntentSender) : DriveAuthOutcome
    data object Cancelled : DriveAuthOutcome
    data class Error(val message: String, val isRecoverableAuthFailure: Boolean = false) : DriveAuthOutcome
}

interface DriveAuthProvider {
    suspend fun authorize(): DriveAuthOutcome
    suspend fun tryAcquireTokenSilently(): DriveAuthOutcome
    fun parseAuthorizationIntentResult(data: Intent?): DriveAuthOutcome
    suspend fun invalidateToken(token: String)
    suspend fun revokeAccess()
}

/**
 * Google Drive OAuth manager requesting ONLY the least-privilege app-private
 * `https://www.googleapis.com/auth/drive.appdata` scope via Google Identity AuthorizationClient.
 *
 * OAuth access tokens are held transiently in memory for immediate REST calls and are never
 * written to Room, DataStore, logs, or backup files.
 */
class GoogleDriveAuthManager(
    context: Context
) : DriveAuthProvider {

    private val client by lazy {
        Identity.getAuthorizationClient(context.applicationContext)
    }

    override suspend fun authorize(): DriveAuthOutcome {
        return try {
            val request = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope(DRIVE_APPDATA_SCOPE)))
                .build()
            val result = client.authorize(request).awaitTask()
            mapResult(result, allowConsentPrompt = true)
        } catch (e: ApiException) {
            mapApiException(e)
        } catch (e: Exception) {
            safeLogW("Google Drive authorization failed", e)
            DriveAuthOutcome.Error(
                e.localizedMessage ?: "Unable to connect to Google Drive on this device."
            )
        }
    }

    override suspend fun tryAcquireTokenSilently(): DriveAuthOutcome {
        return try {
            val request = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope(DRIVE_APPDATA_SCOPE)))
                .build()
            val result = client.authorize(request).awaitTask()
            mapResult(result, allowConsentPrompt = false)
        } catch (e: ApiException) {
            mapApiException(e)
        } catch (e: Exception) {
            safeLogW("Silent Drive token acquisition failed", e)
            DriveAuthOutcome.Error(
                "Google Drive authorization is needed before accessing your backups.",
                isRecoverableAuthFailure = true
            )
        }
    }

    override fun parseAuthorizationIntentResult(data: Intent?): DriveAuthOutcome {
        if (data == null) return DriveAuthOutcome.Cancelled
        return try {
            val result = client.getAuthorizationResultFromIntent(data)
            val token = result.accessToken
            if (!token.isNullOrBlank()) {
                DriveAuthOutcome.Authorized(token)
            } else {
                DriveAuthOutcome.Cancelled
            }
        } catch (e: ApiException) {
            mapApiException(e)
        } catch (e: Exception) {
            safeLogW("Failed parsing Drive OAuth result", e)
            DriveAuthOutcome.Error(
                e.localizedMessage ?: "Google Drive authorization did not complete."
            )
        }
    }

    override suspend fun invalidateToken(token: String) {
        if (token.isBlank()) return
        try {
            val req = ClearTokenRequest.builder()
                .setToken(token)
                .build()
            client.clearToken(req).awaitTask()
        } catch (e: Exception) {
            safeLogW("clearToken failed", e)
        }
    }

    override suspend fun revokeAccess() {
        try {
            val req = RevokeAccessRequest.builder()
                .setScopes(listOf(Scope(DRIVE_APPDATA_SCOPE)))
                .build()
            client.revokeAccess(req).awaitTask()
        } catch (e: Exception) {
            safeLogW("revokeAccess failed (account may already be disconnected)", e)
        }
    }

    private fun mapResult(
        result: AuthorizationResult,
        allowConsentPrompt: Boolean
    ): DriveAuthOutcome {
        if (result.hasResolution()) {
            val pendingIntent = result.pendingIntent
            return if (allowConsentPrompt && pendingIntent != null) {
                DriveAuthOutcome.NeedsUserConsent(pendingIntent.intentSender)
            } else {
                DriveAuthOutcome.Error(
                    "Google Drive permission needs to be re-authorized in Settings.",
                    isRecoverableAuthFailure = true
                )
            }
        }
        val token = result.accessToken
        return if (!token.isNullOrBlank()) {
            DriveAuthOutcome.Authorized(token)
        } else {
            DriveAuthOutcome.Error("Google Drive did not issue an access token.")
        }
    }

    private fun mapApiException(e: ApiException): DriveAuthOutcome {
        safeLogW("Google Drive Auth ApiException code=${e.statusCode}")
        return when (e.statusCode) {
            CommonStatusCodes.CANCELED -> DriveAuthOutcome.Cancelled
            CommonStatusCodes.SIGN_IN_REQUIRED -> DriveAuthOutcome.Error(
                "Please sign in with a Google account on this device and re-authorize Google Drive.",
                isRecoverableAuthFailure = true
            )
            CommonStatusCodes.NETWORK_ERROR -> DriveAuthOutcome.Error(
                "Network unavailable while contacting Google Drive."
            )
            CommonStatusCodes.DEVELOPER_ERROR -> DriveAuthOutcome.Error(
                "Google Drive OAuth client configuration could not be verified on this build."
            )
            else -> DriveAuthOutcome.Error(
                "Google Drive authorization error (code ${e.statusCode})."
            )
        }
    }

    private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { value ->
            if (cont.isActive) cont.resume(value)
        }
        addOnFailureListener { error ->
            if (cont.isActive) cont.resumeWithException(error)
        }
        addOnCanceledListener {
            if (cont.isActive) cont.cancel()
        }
    }

    private fun safeLogW(msg: String, t: Throwable? = null) {
        try {
            if (t != null) Log.w(TAG, msg, t) else Log.w(TAG, msg)
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val TAG = "GoogleDriveAuthManager"
        const val DRIVE_APPDATA_SCOPE = "https://www.googleapis.com/auth/drive.appdata"
    }
}
