package com.example.auth

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.gms.tasks.Task
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.firebase.Firebase
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class AuthenticatedUser(
    val uid: String,
    val email: String? = null,
    val displayName: String? = null
)

data class MobAuthState(
    val user: AuthenticatedUser? = null,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val isConfigured: Boolean = true
) {
    val isSignedIn: Boolean get() = user != null && user.uid.isNotBlank()
    val uid: String? get() = user?.uid
    val email: String? get() = user?.email
}

interface AuthSessionProvider {
    val authState: StateFlow<MobAuthState>
    suspend fun attemptSilentSignIn()
    suspend fun signInWithGoogle(activityContext: Context?)
    suspend fun refreshSessionIfNeeded()
    suspend fun getIdToken(forceRefresh: Boolean = false): String?
    suspend fun signOut()
    fun clearError()
    fun release()
}

object NoOpAuthSessionProvider : AuthSessionProvider {
    private val _state = MutableStateFlow(MobAuthState(user = null, isLoading = false, isConfigured = false))
    override val authState: StateFlow<MobAuthState> = _state.asStateFlow()
    override suspend fun attemptSilentSignIn() = Unit
    override suspend fun signInWithGoogle(activityContext: Context?) = Unit
    override suspend fun refreshSessionIfNeeded() = Unit
    override suspend fun getIdToken(forceRefresh: Boolean): String? = null
    override suspend fun signOut() = Unit
    override fun clearError() = Unit
    override fun release() = Unit
}

internal interface FirebaseAuthGateway {
    fun isFirebaseInitialized(): Boolean = true
    fun currentUser(): AuthenticatedUser?
    fun addAuthStateListener(listener: (AuthenticatedUser?) -> Unit): AutoCloseable
    suspend fun signInWithGoogleIdToken(idToken: String): AuthenticatedUser
    suspend fun fetchIdToken(forceRefresh: Boolean): String?
    fun signOut()
}

internal interface GoogleCredentialGateway {
    suspend fun requestSilentGoogleIdToken(webClientId: String): String?
    suspend fun requestInteractiveGoogleIdToken(activityContext: Context?, webClientId: String): String
    suspend fun clearCredentialState()
}

/**
 * Manages optional Google Sign-In via Jetpack Credential Manager + Firebase Authentication.
 *
 * Security & privacy invariants:
 * - Never exposes tokens, credentials, or user PII in Logcat logs.
 * - Keeps Google Drive `drive.appdata` backup authorization completely separate.
 * - Never blocks first-launch usage: MOB defaults to signed-out mode with its default voice.
 */
class FirebaseAuthManager internal constructor(
    private val firebaseGateway: FirebaseAuthGateway,
    private val credentialGateway: GoogleCredentialGateway,
    private val webClientIdProvider: () -> String?
) : AuthSessionProvider {

    constructor(context: Context) : this(
        firebaseGateway = DefaultFirebaseAuthGateway(),
        credentialGateway = DefaultGoogleCredentialGateway(context.applicationContext),
        webClientIdProvider = { resolveDefaultWebClientId(context.applicationContext) }
    )

    private fun isAuthConfigured(): Boolean =
        firebaseGateway.isFirebaseInitialized() && !webClientIdProvider().isNullOrBlank()

    private val _authState = MutableStateFlow(
        MobAuthState(
            user = firebaseGateway.currentUser(),
            isLoading = false,
            errorMessage = null,
            isConfigured = isAuthConfigured()
        )
    )
    override val authState: StateFlow<MobAuthState> = _authState.asStateFlow()

    private val listenerHandle: AutoCloseable = firebaseGateway.addAuthStateListener { updatedUser ->
        _authState.update { current ->
            current.copy(
                user = updatedUser,
                isConfigured = isAuthConfigured()
            )
        }
    }

    override suspend fun attemptSilentSignIn() {
        if (!firebaseGateway.isFirebaseInitialized()) {
            _authState.update { it.copy(isConfigured = false) }
            safeLogW("Silent Google sign-in skipped: Firebase is not initialized (missing app/google-services.json).")
            return
        }

        val current = firebaseGateway.currentUser()
        if (current != null) {
            _authState.update { it.copy(user = current, errorMessage = null, isConfigured = isAuthConfigured()) }
            refreshSessionIfNeeded()
            return
        }

        val clientId = webClientIdProvider()
        if (clientId.isNullOrBlank()) {
            _authState.update { it.copy(isConfigured = false) }
            return
        }

        try {
            val idToken = credentialGateway.requestSilentGoogleIdToken(clientId)
                ?: return
            val signedInUser = firebaseGateway.signInWithGoogleIdToken(idToken)
            _authState.update {
                it.copy(
                    user = signedInUser,
                    isLoading = false,
                    errorMessage = null,
                    isConfigured = true
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: NoCredentialException) {
            safeLogD("Silent Google sign-in skipped: no authorized credential")
        } catch (e: GetCredentialCancellationException) {
            safeLogD("Silent Google sign-in dismissed")
        } catch (e: Exception) {
            // Silent startup sign-in must never disrupt first-launch or offline experience.
            safeLogW("Silent Google sign-in skipped (${e::class.java.simpleName})")
        }
    }

    override suspend fun signInWithGoogle(activityContext: Context?) {
        if (_authState.value.isLoading) return

        val firebaseReady = firebaseGateway.isFirebaseInitialized()
        val clientId = webClientIdProvider()
        if (!firebaseReady || clientId.isNullOrBlank()) {
            safeLogW(
                "Google Sign-In unavailable (firebaseReady=$firebaseReady, hasWebClientId=${!clientId.isNullOrBlank()})."
            )
            _authState.update {
                it.copy(
                    isLoading = false,
                    isConfigured = false,
                    errorMessage = "Google Sign-In is not configured yet. Add your SHA-1 in Firebase Console, enable Google Sign-In, and add app/google-services.json."
                )
            }
            return
        }

        _authState.update { it.copy(isLoading = true, errorMessage = null, isConfigured = true) }
        try {
            val idToken = credentialGateway.requestInteractiveGoogleIdToken(activityContext, clientId)
            val signedInUser = firebaseGateway.signInWithGoogleIdToken(idToken)
            _authState.update {
                it.copy(
                    user = signedInUser,
                    isLoading = false,
                    errorMessage = null
                )
            }
        } catch (e: CancellationException) {
            _authState.update { it.copy(isLoading = false) }
            throw e
        } catch (_: GetCredentialCancellationException) {
            safeLogW("Google Sign-In cancelled or dismissed")
            _authState.update { it.copy(isLoading = false, errorMessage = null) }
        } catch (_: NoCredentialException) {
            safeLogW("Google Sign-In failed: no Google credential available")
            _authState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = "No Google account found on this device. Add a Google account in Android Settings and try again."
                )
            }
        } catch (e: GetCredentialException) {
            safeLogW("Google Sign-In credential request failed (${e::class.java.simpleName})")
            _authState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = mapCredentialErrorMessage(e)
                )
            }
        } catch (e: Exception) {
            safeLogE("Firebase authentication failed (${e::class.java.simpleName})")
            _authState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = mapFirebaseAuthErrorMessage(e)
                )
            }
        }
    }

    override suspend fun refreshSessionIfNeeded() {
        if (firebaseGateway.currentUser() == null) return
        try {
            firebaseGateway.fetchIdToken(forceRefresh = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isSessionInvalidatedError(e)) {
                safeLogW("Firebase session expired or revoked; signing out")
                withContext(NonCancellable) {
                    runCatching { credentialGateway.clearCredentialState() }
                    runCatching { firebaseGateway.signOut() }
                }
                _authState.update {
                    it.copy(
                        user = null,
                        isLoading = false,
                        errorMessage = "Your Google session expired. Please sign in again."
                    )
                }
            } else {
                // Network errors on startup refresh should keep cached local session intact.
                safeLogW("Session refresh deferred (${e::class.java.simpleName})")
            }
        }
    }

    override suspend fun getIdToken(forceRefresh: Boolean): String? {
        if (firebaseGateway.currentUser() == null) return null
        return try {
            firebaseGateway.fetchIdToken(forceRefresh)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isSessionInvalidatedError(e)) {
                safeLogW("Firebase session invalid while fetching token; clearing session")
                withContext(NonCancellable) {
                    runCatching { credentialGateway.clearCredentialState() }
                    runCatching { firebaseGateway.signOut() }
                }
                _authState.update {
                    it.copy(
                        user = null,
                        isLoading = false,
                        errorMessage = "Your Google session expired. Please sign in again."
                    )
                }
            }
            null
        }
    }

    override suspend fun signOut() {
        _authState.update { it.copy(isLoading = true, errorMessage = null) }
        withContext(NonCancellable) {
            try {
                credentialGateway.clearCredentialState()
            } catch (e: Exception) {
                safeLogW("Failed to clear Credential Manager state (${e::class.java.simpleName})")
            } finally {
                runCatching { firebaseGateway.signOut() }
                _authState.update {
                    it.copy(
                        user = null,
                        isLoading = false,
                        errorMessage = null
                    )
                }
            }
        }
    }

    override fun clearError() {
        _authState.update { it.copy(errorMessage = null) }
    }

    override fun release() {
        runCatching { listenerHandle.close() }
    }

    internal fun isSessionInvalidatedError(e: Exception): Boolean {
        if (e is SessionInvalidatedException ||
            e is FirebaseAuthInvalidUserException ||
            e is FirebaseAuthInvalidCredentialsException
        ) {
            return true
        }
        if (e is FirebaseAuthException) {
            return e.errorCode in SESSION_INVALIDATED_ERROR_CODES
        }
        return false
    }

    private fun mapCredentialErrorMessage(e: GetCredentialException): String {
        val rawType = e.type
        return when {
            rawType.contains("NETWORK", ignoreCase = true) ->
                "Network unavailable during Google Sign-In. Please check your connection and try again."
            rawType.contains("INTERRUPTED", ignoreCase = true) ->
                "Google Sign-In was interrupted. Please try again."
            else ->
                "Unable to complete Google Sign-In on this device. Please verify your Google Play services and Firebase configuration."
        }
    }

    private fun mapFirebaseAuthErrorMessage(e: Exception): String {
        return when (e) {
            is FirebaseNetworkException, is IOException ->
                "Network unavailable while verifying your Google account. Please check your connection and try again."
            is FirebaseAuthInvalidUserException, is FirebaseAuthInvalidCredentialsException ->
                "Your Google credentials could not be verified. Please try signing in again."
            is FirebaseAuthException ->
                "Authentication failed (${e.errorCode}). Please try again."
            else ->
                "Unable to sign in with Google right now. Please try again."
        }
    }

    private fun safeLogD(msg: String) {
        try {
            Log.d(TAG, msg)
        } catch (_: Throwable) {
        }
    }

    private fun safeLogW(msg: String) {
        try {
            Log.w(TAG, msg)
        } catch (_: Throwable) {
        }
    }

    private fun safeLogE(msg: String) {
        try {
            Log.e(TAG, msg)
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val TAG = "MobAuth"
        private val SESSION_INVALIDATED_ERROR_CODES = setOf(
            "ERROR_USER_TOKEN_EXPIRED",
            "ERROR_USER_DISABLED",
            "ERROR_USER_NOT_FOUND",
            "ERROR_INVALID_USER_TOKEN"
        )
    }
}

internal class SessionInvalidatedException(
    val errorCode: String,
    message: String
) : Exception(message)

internal class DefaultFirebaseAuthGateway : FirebaseAuthGateway {
    override fun isFirebaseInitialized(): Boolean = com.example.ai.isFirebaseInitialized()

    private fun authOrNull(): FirebaseAuth? =
        if (isFirebaseInitialized()) runCatching { Firebase.auth }.getOrNull() else null

    override fun currentUser(): AuthenticatedUser? = authOrNull()?.currentUser?.toModel()

    override fun addAuthStateListener(listener: (AuthenticatedUser?) -> Unit): AutoCloseable {
        val firebaseAuth = authOrNull() ?: return AutoCloseable { }
        val authListener = FirebaseAuth.AuthStateListener { auth ->
            listener(auth.currentUser?.toModel())
        }
        firebaseAuth.addAuthStateListener(authListener)
        return AutoCloseable { firebaseAuth.removeAuthStateListener(authListener) }
    }

    override suspend fun signInWithGoogleIdToken(idToken: String): AuthenticatedUser {
        val firebaseAuth = authOrNull()
            ?: throw IllegalStateException("Firebase is not initialized. Add app/google-services.json to enable Google Sign-In.")
        val credential = GoogleAuthProvider.getCredential(idToken, null)
        val result = firebaseAuth.signInWithCredential(credential).awaitTask()
        return result.user?.toModel()
            ?: firebaseAuth.currentUser?.toModel()
            ?: throw IllegalStateException("Firebase user missing after Google sign-in.")
    }

    override suspend fun fetchIdToken(forceRefresh: Boolean): String? {
        val user = authOrNull()?.currentUser ?: return null
        return try {
            val result = user.getIdToken(forceRefresh).awaitTask()
            result.token
        } catch (e: FirebaseAuthInvalidUserException) {
            throw SessionInvalidatedException(e.errorCode, "Firebase user session invalidated.")
        } catch (e: FirebaseAuthInvalidCredentialsException) {
            throw SessionInvalidatedException(e.errorCode, "Firebase user credentials invalidated.")
        } catch (e: FirebaseAuthException) {
            if (e.errorCode in setOf(
                    "ERROR_USER_TOKEN_EXPIRED",
                    "ERROR_USER_DISABLED",
                    "ERROR_USER_NOT_FOUND",
                    "ERROR_INVALID_USER_TOKEN"
                )
            ) {
                throw SessionInvalidatedException(e.errorCode, "Firebase token expired or revoked.")
            }
            throw e
        }
    }

    override fun signOut() {
        authOrNull()?.signOut()
    }

    private fun FirebaseUser.toModel(): AuthenticatedUser = AuthenticatedUser(
        uid = uid,
        email = email,
        displayName = displayName
    )
}

internal class DefaultGoogleCredentialGateway(
    private val appContext: Context
) : GoogleCredentialGateway {

    private val credentialManager: CredentialManager by lazy {
        CredentialManager.create(appContext)
    }

    override suspend fun requestSilentGoogleIdToken(webClientId: String): String? {
        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(true)
            .setServerClientId(webClientId)
            .setAutoSelectEnabled(true)
            .build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(googleIdOption)
            .build()
        val credential = credentialManager.getCredential(appContext, request).credential
        return if (credential is CustomCredential && credential.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            GoogleIdTokenCredential.createFrom(credential.data).idToken
        } else {
            null
        }
    }

    override suspend fun requestInteractiveGoogleIdToken(
        activityContext: Context?,
        webClientId: String
    ): String {
        val signInOption = GetSignInWithGoogleOption.Builder(serverClientId = webClientId).build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(signInOption)
            .build()
        val credential = credentialManager.getCredential(activityContext ?: appContext, request).credential
        if (credential is CustomCredential && credential.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            return GoogleIdTokenCredential.createFrom(credential.data).idToken
        }
        throw IllegalStateException("Unexpected Google credential type.")
    }

    override suspend fun clearCredentialState() {
        credentialManager.clearCredentialState(ClearCredentialStateRequest())
    }
}

@SuppressLint("DiscouragedApi")
internal fun resolveDefaultWebClientId(context: Context): String? {
    val resId = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
    if (resId == 0) return null
    return runCatching {
        context.getString(resId).trim().takeIf { it.isNotEmpty() }
    }.getOrNull()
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
