package com.example.backup

import android.content.Intent
import com.example.BuildConfig
import com.example.data.repository.ConversationRepository
import com.example.data.repository.PreferencesStore
import com.example.services.NetworkPrivacyBoundary
import com.example.services.OutboundDecision
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import java.util.UUID

interface BackupScheduler {
    fun scheduleDailyBackup()
    fun cancelScheduledBackup()
}

interface DriveBackupCoordinator {
    val operationState: StateFlow<BackupOperationState>
    val storageQuota: StateFlow<DriveStorageQuota?>
    val estimatedBackupBytes: StateFlow<Long>
    val driveBackups: StateFlow<List<DriveBackupEntry>>
    val pendingRestorePreview: StateFlow<RestorePreview?>
    val entryNeedingPassphrase: StateFlow<DriveBackupEntry?>

    suspend fun refreshLocalEstimate()
    suspend fun connectGoogleDrive(): DriveAuthOutcome
    suspend fun handleAuthIntentResult(data: Intent?): DriveAuthOutcome
    suspend fun setRecoveryPassphrase(passphrase: String): Result<Unit>
    suspend fun refreshQuotaAndBackups(): Result<Unit>
    suspend fun performManualBackup(): Result<DriveBackupEntry>
    suspend fun performScheduledBackup(): Boolean
    suspend fun prepareRestore(entry: DriveBackupEntry, recoveryPassphrase: String? = null): Result<RestorePreview>
    suspend fun confirmRestore(mode: RestoreConflictMode): Result<Unit>
    fun cancelPendingRestore()
    suspend fun deleteBackup(fileId: String): Result<Unit>
    suspend fun disconnectGoogleDrive(deleteCloudBackups: Boolean): Result<Unit>
    suspend fun setAutoBackupEnabled(enabled: Boolean): Result<Unit>
    fun clearOperationState()
}

class BackupRepository(
    private val conversationRepository: ConversationRepository,
    private val preferencesStore: PreferencesStore,
    private val authProvider: DriveAuthProvider,
    private val driveApi: DriveBackupApi,
    private val backupCrypto: BackupCrypto = BackupCrypto(),
    private val scheduler: BackupScheduler? = null,
    private val currentTimeMillisProvider: () -> Long = { System.currentTimeMillis() },
    private val appVersionNameProvider: () -> String = { BuildConfig.VERSION_NAME }
) : DriveBackupCoordinator {

    private val _operationState = MutableStateFlow<BackupOperationState>(BackupOperationState.Idle)
    override val operationState: StateFlow<BackupOperationState> = _operationState.asStateFlow()

    private val _storageQuota = MutableStateFlow<DriveStorageQuota?>(null)
    override val storageQuota: StateFlow<DriveStorageQuota?> = _storageQuota.asStateFlow()

    private val _estimatedBackupBytes = MutableStateFlow(0L)
    override val estimatedBackupBytes: StateFlow<Long> = _estimatedBackupBytes.asStateFlow()

    private val _driveBackups = MutableStateFlow<List<DriveBackupEntry>>(emptyList())
    override val driveBackups: StateFlow<List<DriveBackupEntry>> = _driveBackups.asStateFlow()

    private val _pendingRestorePreview = MutableStateFlow<RestorePreview?>(null)
    override val pendingRestorePreview: StateFlow<RestorePreview?> = _pendingRestorePreview.asStateFlow()

    private val _entryNeedingPassphrase = MutableStateFlow<DriveBackupEntry?>(null)
    override val entryNeedingPassphrase: StateFlow<DriveBackupEntry?> = _entryNeedingPassphrase.asStateFlow()

    override suspend fun refreshLocalEstimate() {
        runCatching {
            val prefs = preferencesStore.preferencesFlow.first()
            val snapshot = conversationRepository.exportDecryptedSnapshot()
            val payload = MobBackupPayloadV1(
                backupId = UUID.randomUUID().toString(),
                createdAtMs = currentTimeMillisProvider(),
                appVersionName = appVersionNameProvider(),
                preferences = BackupPreferencesSnapshot.from(prefs),
                conversations = snapshot.conversations,
                messages = snapshot.messages
            )
            val rawBytes = PureJsonCodec.serializePayload(payload).toByteArray(Charsets.UTF_8).size
            // Base64 expansion (~4/3) + envelope JSON headers (~750 bytes)
            ((rawBytes * 4L) / 3L) + 800L
        }.onSuccess { bytes ->
            _estimatedBackupBytes.value = bytes
        }
    }

    override suspend fun connectGoogleDrive(): DriveAuthOutcome {
        _operationState.value = BackupOperationState.InProgress("Connecting to Google Drive…")
        val outcome = authProvider.authorize()
        when (outcome) {
            is DriveAuthOutcome.Authorized -> {
                finalizeConnectedSession(outcome.accessToken)
            }
            is DriveAuthOutcome.NeedsUserConsent -> {
                _operationState.value = BackupOperationState.Idle
            }
            DriveAuthOutcome.Cancelled -> {
                _operationState.value = BackupOperationState.Error("Google Drive connection was cancelled.")
            }
            is DriveAuthOutcome.Error -> {
                _operationState.value = BackupOperationState.Error(outcome.message)
            }
        }
        return outcome
    }

    override suspend fun handleAuthIntentResult(data: Intent?): DriveAuthOutcome {
        _operationState.value = BackupOperationState.InProgress("Finishing Google Drive setup…")
        val outcome = authProvider.parseAuthorizationIntentResult(data)
        when (outcome) {
            is DriveAuthOutcome.Authorized -> {
                finalizeConnectedSession(outcome.accessToken)
            }
            DriveAuthOutcome.Cancelled -> {
                _operationState.value = BackupOperationState.Error("Google Drive permission was not granted.")
            }
            is DriveAuthOutcome.Error -> {
                _operationState.value = BackupOperationState.Error(outcome.message)
            }
            is DriveAuthOutcome.NeedsUserConsent -> {
                _operationState.value = BackupOperationState.Idle
            }
        }
        return outcome
    }

    private suspend fun finalizeConnectedSession(accessToken: String) {
        val quotaRes = driveApi.fetchStorageQuota(accessToken)
        val email = (quotaRes as? DriveApiResult.Success)?.value?.accountEmail.orEmpty()
        if (quotaRes is DriveApiResult.Success) {
            _storageQuota.value = quotaRes.value
        }
        preferencesStore.setGoogleDriveConnection(connected = true, accountEmail = email)

        when (val listRes = driveApi.listBackups(accessToken)) {
            is DriveApiResult.Success -> _driveBackups.value = listRes.value
            else -> Unit
        }
        refreshLocalEstimate()
        _operationState.value = BackupOperationState.Success("Google Drive connected for encrypted app backups.")
    }

    override suspend fun setRecoveryPassphrase(passphrase: String): Result<Unit> {
        return try {
            val bundle = backupCrypto.createRecoveryBundle(passphrase)
            val json = PureJsonCodec.serializeLocalRecoveryBundle(bundle)
            preferencesStore.saveWrappedRecoveryBundle(json)
            val prefs = preferencesStore.preferencesFlow.first()
            if (prefs.googleDriveConnected && prefs.autoBackupEnabled) {
                scheduler?.scheduleDailyBackup()
            }
            _operationState.value = BackupOperationState.Success(
                "Encrypted recovery passphrase saved. Keys remain on your device."
            )
            Result.success(Unit)
        } catch (e: Exception) {
            val msg = e.localizedMessage ?: "Could not save recovery passphrase."
            _operationState.value = BackupOperationState.Error(msg)
            Result.failure(e)
        }
    }

    override suspend fun refreshQuotaAndBackups(): Result<Unit> {
        val prefs = preferencesStore.preferencesFlow.first()
        if (!prefs.googleDriveConnected) {
            _storageQuota.value = null
            _driveBackups.value = emptyList()
            refreshLocalEstimate()
            return Result.success(Unit)
        }
        _operationState.value = BackupOperationState.InProgress("Refreshing Google Drive status…")
        refreshLocalEstimate()

        val quotaRes = executeWithSilentRefresh { token -> driveApi.fetchStorageQuota(token) }
        val listRes = executeWithSilentRefresh { token -> driveApi.listBackups(token) }

        return when {
            quotaRes is DriveApiResult.Success && listRes is DriveApiResult.Success -> {
                _storageQuota.value = quotaRes.value
                _driveBackups.value = listRes.value
                if (quotaRes.value.accountEmail.isNotBlank() && quotaRes.value.accountEmail != prefs.googleDriveAccountEmail) {
                    preferencesStore.setGoogleDriveConnection(true, quotaRes.value.accountEmail)
                }
                _operationState.value = BackupOperationState.Idle
                Result.success(Unit)
            }
            quotaRes is DriveApiResult.Unauthorized || listRes is DriveApiResult.Unauthorized -> {
                val msg = (quotaRes as? DriveApiResult.Unauthorized)?.message
                    ?: (listRes as? DriveApiResult.Unauthorized)?.message
                    ?: "Google Drive session expired."
                _operationState.value = BackupOperationState.Error(msg)
                Result.failure(IllegalStateException(msg))
            }
            quotaRes is DriveApiResult.PermissionRevoked || listRes is DriveApiResult.PermissionRevoked -> {
                val msg = (quotaRes as? DriveApiResult.PermissionRevoked)?.message
                    ?: (listRes as? DriveApiResult.PermissionRevoked)?.message
                    ?: "Google Drive permission was revoked."
                _operationState.value = BackupOperationState.Error(msg)
                Result.failure(IllegalStateException(msg))
            }
            else -> {
                val msg = extractFailureMessage(quotaRes) ?: extractFailureMessage(listRes)
                    ?: "Unable to refresh Google Drive status."
                _operationState.value = BackupOperationState.Error(msg)
                Result.failure(IllegalStateException(msg))
            }
        }
    }

    override suspend fun performManualBackup(): Result<DriveBackupEntry> {
        _operationState.value = BackupOperationState.InProgress("Encrypting and uploading backup…")
        return executeBackupInternal()
    }

    override suspend fun performScheduledBackup(): Boolean {
        val prefs = preferencesStore.preferencesFlow.first()
        if (!prefs.autoBackupEnabled) return true
        if (NetworkPrivacyBoundary.evaluateDriveBackup(prefs) !is OutboundDecision.Allow) return false
        return executeBackupInternal().isSuccess
    }

    private suspend fun executeBackupInternal(): Result<DriveBackupEntry> {
        val prefs = preferencesStore.preferencesFlow.first()
        val privacyDecision = NetworkPrivacyBoundary.evaluateDriveBackup(prefs)
        if (privacyDecision is OutboundDecision.BlockUseLocal) {
            _operationState.value = BackupOperationState.Error(privacyDecision.reason)
            return Result.failure(IllegalStateException(privacyDecision.reason))
        }

        val bundleJson = preferencesStore.readWrappedRecoveryBundle()
        if (bundleJson.isNullOrBlank()) {
            val msg = "Set a recovery passphrase before creating an encrypted backup."
            _operationState.value = BackupOperationState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }

        val localBundle = try {
            PureJsonCodec.parseLocalRecoveryBundle(bundleJson)
        } catch (e: Exception) {
            val msg = "Local recovery credential could not be read. Please re-enter your passphrase."
            _operationState.value = BackupOperationState.Error(msg)
            return Result.failure(e)
        }

        val now = currentTimeMillisProvider()
        val envelopeBytes: ByteArray
        val payload: MobBackupPayloadV1
        try {
            val snapshot = conversationRepository.exportDecryptedSnapshot()
            payload = MobBackupPayloadV1(
                backupId = UUID.randomUUID().toString(),
                createdAtMs = now,
                appVersionName = appVersionNameProvider(),
                preferences = BackupPreferencesSnapshot.from(prefs),
                conversations = snapshot.conversations,
                messages = snapshot.messages
            )
            val envelope = backupCrypto.encryptPayload(payload, localBundle)
            envelopeBytes = PureJsonCodec.serializeEnvelope(envelope).toByteArray(Charsets.UTF_8)
            _estimatedBackupBytes.value = envelopeBytes.size.toLong()
        } catch (e: Exception) {
            val msg = e.localizedMessage ?: "Failed to encrypt local backup."
            preferencesStore.updateBackupStatus(prefs.lastBackupTimestampMs, prefs.lastBackupSizeBytes, "Encryption failed: $msg")
            _operationState.value = BackupOperationState.Error(msg)
            return Result.failure(e)
        }

        val quotaRes = executeWithSilentRefresh { token -> driveApi.fetchStorageQuota(token) }
        if (quotaRes is DriveApiResult.Success) {
            val quota = quotaRes.value
            _storageQuota.value = quota
            val remaining = quota.remainingBytes
            if (!quota.isUnlimited && remaining != null && envelopeBytes.size.toLong() > remaining) {
                val msg = "Not enough Google Drive storage remaining for this backup."
                preferencesStore.updateBackupStatus(prefs.lastBackupTimestampMs, prefs.lastBackupSizeBytes, msg)
                _operationState.value = BackupOperationState.Error(msg)
                return Result.failure(IllegalStateException(msg))
            }
        } else if (quotaRes is DriveApiResult.Unauthorized || quotaRes is DriveApiResult.PermissionRevoked) {
            val msg = extractFailureMessage(quotaRes) ?: "Google Drive authorization required."
            preferencesStore.updateBackupStatus(prefs.lastBackupTimestampMs, prefs.lastBackupSizeBytes, msg)
            _operationState.value = BackupOperationState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }

        val shortId = payload.backupId.take(8)
        val fileName = "mob_backup_${now}_$shortId.mobenc"
        val appProperties = mapOf(
            "mobFormatVersion" to payload.formatVersion.toString(),
            "mobCreatedAtMs" to now.toString(),
            "mobAppVersion" to payload.appVersionName,
            "mobConversationCount" to payload.conversations.size.toString(),
            "mobMessageCount" to payload.messages.size.toString()
        )

        val uploadRes = executeWithSilentRefresh { token ->
            driveApi.uploadBackup(
                accessToken = token,
                fileName = fileName,
                encryptedEnvelopeBytes = envelopeBytes,
                appProperties = appProperties
            )
        }

        return when (uploadRes) {
            is DriveApiResult.Success -> {
                val uploaded = uploadRes.value
                val finalEntry = if (uploaded.sizeBytes > 0L) {
                    uploaded
                } else {
                    uploaded.copy(sizeBytes = envelopeBytes.size.toLong())
                }
                preferencesStore.updateBackupStatus(
                    timestampMs = now,
                    sizeBytes = finalEntry.sizeBytes,
                    statusMessage = "Encrypted backup saved (${finalEntry.conversationCount} chats)"
                )
                val listRes = executeWithSilentRefresh { token -> driveApi.listBackups(token) }
                if (listRes is DriveApiResult.Success) {
                    _driveBackups.value = listRes.value
                }
                val afterQuotaRes = executeWithSilentRefresh { token -> driveApi.fetchStorageQuota(token) }
                if (afterQuotaRes is DriveApiResult.Success) {
                    _storageQuota.value = afterQuotaRes.value
                }
                _operationState.value = BackupOperationState.Success(
                    "Encrypted backup uploaded to Google Drive."
                )
                Result.success(finalEntry)
            }
            else -> {
                val msg = extractFailureMessage(uploadRes) ?: "Google Drive backup upload failed."
                preferencesStore.updateBackupStatus(prefs.lastBackupTimestampMs, prefs.lastBackupSizeBytes, msg)
                _operationState.value = BackupOperationState.Error(msg)
                Result.failure(IllegalStateException(msg))
            }
        }
    }

    override suspend fun prepareRestore(
        entry: DriveBackupEntry,
        recoveryPassphrase: String?
    ): Result<RestorePreview> {
        _operationState.value = BackupOperationState.InProgress("Downloading and verifying backup…")
        val downloadRes = executeWithSilentRefresh { token ->
            driveApi.downloadBackupBytes(token, entry.fileId)
        }
        val rawBytes = when (downloadRes) {
            is DriveApiResult.Success -> downloadRes.value
            else -> {
                val msg = extractFailureMessage(downloadRes) ?: "Could not download backup."
                _operationState.value = BackupOperationState.Error(msg)
                return Result.failure(IllegalStateException(msg))
            }
        }

        val localBundle = preferencesStore.readWrappedRecoveryBundle()?.let { raw ->
            runCatching { PureJsonCodec.parseLocalRecoveryBundle(raw) }.getOrNull()
        }

        return try {
            val payload = backupCrypto.decryptEnvelopeBytes(
                envelopeBytes = rawBytes,
                recoveryPassphrase = recoveryPassphrase,
                localBundle = localBundle
            )
            val conflicts = conversationRepository.countConflictingConversationIds(
                payload.conversations.mapTo(HashSet()) { it.id }
            )
            val preview = RestorePreview(
                entry = entry,
                payload = payload,
                conflictingConversationCount = conflicts
            )
            _entryNeedingPassphrase.value = null
            _pendingRestorePreview.value = preview
            _operationState.value = BackupOperationState.Idle
            Result.success(preview)
        } catch (e: WrongRecoveryPassphraseException) {
            _entryNeedingPassphrase.value = entry
            val msg = e.message ?: "Enter your recovery passphrase to unlock this backup."
            _operationState.value = BackupOperationState.Error(msg)
            Result.failure(e)
        } catch (e: Exception) {
            _entryNeedingPassphrase.value = null
            val msg = e.localizedMessage ?: "Backup verification failed."
            _operationState.value = BackupOperationState.Error(msg)
            Result.failure(e)
        }
    }

    override suspend fun confirmRestore(mode: RestoreConflictMode): Result<Unit> {
        val preview = _pendingRestorePreview.value
            ?: return Result.failure(IllegalStateException("No verified backup selected for restore."))
        _operationState.value = BackupOperationState.InProgress("Restoring conversations locally…")

        return try {
            conversationRepository.restoreFromSnapshot(
                conversations = preview.payload.conversations,
                messages = preview.payload.messages,
                replaceExisting = (mode == RestoreConflictMode.REPLACE_ALL),
                keepLocalOnConflict = true
            )
            preferencesStore.applyRestoredPreferences(preview.payload.preferences.toUserPreferences())
            _pendingRestorePreview.value = null
            refreshLocalEstimate()
            _operationState.value = BackupOperationState.Success(
                "Restored ${preview.payload.conversations.size} conversations privately to this device."
            )
            Result.success(Unit)
        } catch (e: Exception) {
            val msg = "Restore aborted safely (local data unchanged): ${e.localizedMessage ?: "write failure"}"
            _operationState.value = BackupOperationState.Error(msg)
            Result.failure(e)
        }
    }

    override fun cancelPendingRestore() {
        _pendingRestorePreview.value = null
        _entryNeedingPassphrase.value = null
    }

    override suspend fun deleteBackup(fileId: String): Result<Unit> {
        _operationState.value = BackupOperationState.InProgress("Deleting cloud backup…")
        val res = executeWithSilentRefresh { token -> driveApi.deleteBackup(token, fileId) }
        return when (res) {
            is DriveApiResult.Success -> {
                _driveBackups.value = _driveBackups.value.filterNot { it.fileId == fileId }
                val afterQuota = executeWithSilentRefresh { token -> driveApi.fetchStorageQuota(token) }
                if (afterQuota is DriveApiResult.Success) {
                    _storageQuota.value = afterQuota.value
                }
                _operationState.value = BackupOperationState.Success("Cloud backup deleted.")
                Result.success(Unit)
            }
            else -> {
                val msg = extractFailureMessage(res) ?: "Failed to delete cloud backup."
                _operationState.value = BackupOperationState.Error(msg)
                Result.failure(IllegalStateException(msg))
            }
        }
    }

    override suspend fun disconnectGoogleDrive(deleteCloudBackups: Boolean): Result<Unit> {
        _operationState.value = BackupOperationState.InProgress(
            if (deleteCloudBackups) "Deleting cloud backups and disconnecting…" else "Disconnecting Google Drive…"
        )

        if (deleteCloudBackups) {
            val listRes = executeWithSilentRefresh { token -> driveApi.listBackups(token) }
            if (listRes is DriveApiResult.Success) {
                for (entry in listRes.value) {
                    val delRes = executeWithSilentRefresh { token -> driveApi.deleteBackup(token, entry.fileId) }
                    if (delRes !is DriveApiResult.Success && delRes !is DriveApiResult.NotFound) {
                        val msg = extractFailureMessage(delRes) ?: "Failed deleting some cloud backups."
                        _operationState.value = BackupOperationState.Error(msg)
                        return Result.failure(IllegalStateException(msg))
                    }
                }
            } else if (listRes !is DriveApiResult.Unauthorized) {
                val msg = extractFailureMessage(listRes) ?: "Could not verify cloud backups before disconnect."
                _operationState.value = BackupOperationState.Error(msg)
                return Result.failure(IllegalStateException(msg))
            }
        }

        scheduler?.cancelScheduledBackup()
        authProvider.revokeAccess()
        preferencesStore.setGoogleDriveConnection(connected = false, accountEmail = "")
        if (deleteCloudBackups) {
            preferencesStore.updateBackupStatus(0L, 0L, "")
        }
        _storageQuota.value = null
        _driveBackups.value = emptyList()
        _pendingRestorePreview.value = null
        _entryNeedingPassphrase.value = null
        _operationState.value = BackupOperationState.Success(
            if (deleteCloudBackups) {
                "Cloud backups deleted and Google Drive disconnected. Local chats remain safe."
            } else {
                "Google Drive disconnected. Local chats remain safe on your device."
            }
        )
        return Result.success(Unit)
    }

    override suspend fun setAutoBackupEnabled(enabled: Boolean): Result<Unit> {
        val prefs = preferencesStore.preferencesFlow.first()
        if (enabled && (!prefs.googleDriveConnected || !prefs.hasRecoveryCredential)) {
            val msg = "Connect Google Drive and set a recovery passphrase before enabling scheduled backups."
            _operationState.value = BackupOperationState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }
        preferencesStore.setAutoBackupEnabled(enabled)
        if (enabled) {
            scheduler?.scheduleDailyBackup()
        } else {
            scheduler?.cancelScheduledBackup()
        }
        return Result.success(Unit)
    }

    override fun clearOperationState() {
        _operationState.value = BackupOperationState.Idle
    }

    private suspend fun <T> executeWithSilentRefresh(
        call: suspend (accessToken: String) -> DriveApiResult<T>
    ): DriveApiResult<T> {
        val firstToken = when (val auth = authProvider.tryAcquireTokenSilently()) {
            is DriveAuthOutcome.Authorized -> auth.accessToken
            DriveAuthOutcome.Cancelled -> return DriveApiResult.Unauthorized("Google Drive sign-in cancelled.")
            is DriveAuthOutcome.NeedsUserConsent -> return DriveApiResult.Unauthorized(
                "Please reconnect Google Drive in Settings."
            )
            is DriveAuthOutcome.Error -> {
                return if (auth.isRecoverableAuthFailure) {
                    DriveApiResult.Unauthorized(auth.message)
                } else {
                    DriveApiResult.NetworkError(auth.message)
                }
            }
        }

        val firstRes = call(firstToken)
        if (firstRes !is DriveApiResult.Unauthorized) {
            return firstRes
        }

        // Clear stale cached token and retry silently once before surfacing auth error
        authProvider.invalidateToken(firstToken)
        val retryToken = when (val retryAuth = authProvider.tryAcquireTokenSilently()) {
            is DriveAuthOutcome.Authorized -> retryAuth.accessToken
            DriveAuthOutcome.Cancelled -> return DriveApiResult.Unauthorized("Google Drive session expired.")
            is DriveAuthOutcome.NeedsUserConsent -> return DriveApiResult.Unauthorized(
                "Google Drive permission needs re-authorization in Settings."
            )
            is DriveAuthOutcome.Error -> return DriveApiResult.Unauthorized(retryAuth.message)
        }
        return call(retryToken)
    }

    private fun extractFailureMessage(res: DriveApiResult<*>): String? = when (res) {
        is DriveApiResult.Success -> null
        is DriveApiResult.Unauthorized -> res.message
        is DriveApiResult.QuotaExceeded -> res.message
        is DriveApiResult.PermissionRevoked -> res.message
        is DriveApiResult.NotFound -> res.message
        is DriveApiResult.NetworkError -> res.message
    }
}
