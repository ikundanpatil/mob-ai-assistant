package com.example.backup

import android.content.Intent
import com.example.BuildConfig
import com.example.data.repository.ConversationRepository
import com.example.data.repository.PreferencesStore
import com.example.services.NetworkPrivacyBoundary
import com.example.services.OutboundDecision
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.UUID

interface BackupScheduler {
    fun scheduleDailyBackup(ownerUid: String = "")
    fun cancelScheduledBackup()
}

interface DriveBackupCoordinator {
    val operationState: StateFlow<BackupOperationState>
    val storageQuota: StateFlow<DriveStorageQuota?>
    val estimatedBackupBytes: StateFlow<Long>
    val driveBackups: StateFlow<List<DriveBackupEntry>>
    val pendingRestorePreview: StateFlow<RestorePreview?>
    val entryNeedingPassphrase: StateFlow<DriveBackupEntry?>

    fun onActiveUserChanged(uid: String?) {}
    suspend fun syncScheduledBackupForActiveUser() {}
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
    private val appVersionNameProvider: () -> String = { BuildConfig.VERSION_NAME },
    initialOwnerUid: String? = null,
    private val cpuDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : DriveBackupCoordinator {

    @Volatile
    private var activeOwnerUid: String? = normalizeUid(initialOwnerUid)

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

    override fun onActiveUserChanged(uid: String?) {
        val normalized = normalizeUid(uid)
        val changed = normalized != activeOwnerUid
        activeOwnerUid = normalized
        if (changed || normalized == null) {
            _storageQuota.value = null
            _driveBackups.value = emptyList()
            _pendingRestorePreview.value = null
            _entryNeedingPassphrase.value = null
            _estimatedBackupBytes.value = 0L
            _operationState.value = BackupOperationState.Idle
            scheduler?.cancelScheduledBackup()
        }
    }

    override suspend fun syncScheduledBackupForActiveUser() {
        val uid = currentVerifiedUid()
        if (uid == null) {
            scheduler?.cancelScheduledBackup()
            return
        }
        val prefs = preferencesStore.preferencesFlow.first()
        if (activeOwnerUid != uid) return
        if (prefs.autoBackupEnabled && prefs.googleDriveConnected && prefs.hasRecoveryCredential) {
            scheduler?.scheduleDailyBackup(uid)
        } else {
            scheduler?.cancelScheduledBackup()
        }
    }

    override suspend fun refreshLocalEstimate() {
        val uid = currentVerifiedUid()
        if (uid == null) {
            _estimatedBackupBytes.value = 0L
            return
        }
        runCatching {
            withContext(ioDispatcher) {
                if (activeOwnerUid != uid || conversationRepository.currentActiveOwner() != uid) {
                    return@withContext null
                }
                conversationRepository.estimateLocalBackupSizeBytes()
            }
        }.onSuccess { bytes ->
            if (bytes != null && activeOwnerUid == uid) {
                _estimatedBackupBytes.value = bytes
            }
        }
    }

    override suspend fun connectGoogleDrive(): DriveAuthOutcome {
        val uid = activeOwnerUid
        if (uid.isNullOrBlank()) {
            val msg = "Sign in with Google before connecting Google Drive backups."
            _operationState.value = BackupOperationState.Error(msg)
            return DriveAuthOutcome.Error(msg)
        }
        _operationState.value = BackupOperationState.InProgress("Connecting to Google Drive…")
        val outcome = authProvider.authorize()
        if (activeOwnerUid != uid) {
            return DriveAuthOutcome.Cancelled
        }
        when (outcome) {
            is DriveAuthOutcome.Authorized -> {
                finalizeConnectedSession(uid, outcome.accessToken)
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
        val uid = activeOwnerUid
        if (uid.isNullOrBlank()) {
            val msg = "Sign in with Google before connecting Google Drive backups."
            _operationState.value = BackupOperationState.Error(msg)
            return DriveAuthOutcome.Error(msg)
        }
        _operationState.value = BackupOperationState.InProgress("Finishing Google Drive setup…")
        val outcome = authProvider.parseAuthorizationIntentResult(data)
        if (activeOwnerUid != uid) {
            return DriveAuthOutcome.Cancelled
        }
        when (outcome) {
            is DriveAuthOutcome.Authorized -> {
                finalizeConnectedSession(uid, outcome.accessToken)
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

    private suspend fun finalizeConnectedSession(expectedUid: String, accessToken: String) {
        val quotaRes = driveApi.fetchStorageQuota(accessToken)
        if (activeOwnerUid != expectedUid) return
        val email = (quotaRes as? DriveApiResult.Success)?.value?.accountEmail.orEmpty()
        if (quotaRes is DriveApiResult.Success) {
            _storageQuota.value = quotaRes.value
        }
        preferencesStore.setGoogleDriveConnection(connected = true, accountEmail = email)

        when (val listRes = driveApi.listBackups(accessToken)) {
            is DriveApiResult.Success -> {
                if (activeOwnerUid != expectedUid) return
                _driveBackups.value = listRes.value
            }
            else -> Unit
        }
        refreshLocalEstimate()
        if (activeOwnerUid == expectedUid) {
            _operationState.value = BackupOperationState.Success("Google Drive connected for encrypted app backups.")
        }
    }

    override suspend fun setRecoveryPassphrase(passphrase: String): Result<Unit> {
        val uid = activeOwnerUid
        if (uid.isNullOrBlank()) {
            val msg = "Sign in with Google before setting a recovery passphrase."
            _operationState.value = BackupOperationState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }
        return try {
            val json = withContext(cpuDispatcher) {
                val bundle = backupCrypto.createRecoveryBundle(passphrase)
                PureJsonCodec.serializeLocalRecoveryBundle(bundle)
            }
            if (activeOwnerUid != uid) {
                return Result.failure(IllegalStateException("Account changed before recovery passphrase was saved."))
            }
            preferencesStore.saveWrappedRecoveryBundle(json)
            val prefs = preferencesStore.preferencesFlow.first()
            if (activeOwnerUid == uid && prefs.googleDriveConnected && prefs.autoBackupEnabled) {
                scheduler?.scheduleDailyBackup(uid)
            }
            if (activeOwnerUid == uid) {
                _operationState.value = BackupOperationState.Success(
                    "Encrypted recovery passphrase saved. Keys remain on your device."
                )
            }
            Result.success(Unit)
        } catch (e: Exception) {
            if (activeOwnerUid == uid) {
                val msg = e.localizedMessage ?: "Could not save recovery passphrase."
                _operationState.value = BackupOperationState.Error(msg)
            }
            Result.failure(e)
        }
    }

    override suspend fun refreshQuotaAndBackups(): Result<Unit> {
        val uid = activeOwnerUid
        if (uid.isNullOrBlank()) {
            _storageQuota.value = null
            _driveBackups.value = emptyList()
            _estimatedBackupBytes.value = 0L
            return Result.success(Unit)
        }
        val prefs = preferencesStore.preferencesFlow.first()
        if (activeOwnerUid != uid) {
            return Result.failure(IllegalStateException("Active account changed during refresh."))
        }
        if (!prefs.googleDriveConnected) {
            _storageQuota.value = null
            _driveBackups.value = emptyList()
            refreshLocalEstimate()
            return Result.success(Unit)
        }
        _operationState.value = BackupOperationState.InProgress("Refreshing Google Drive status…")
        refreshLocalEstimate()

        val quotaRes = executeWithSilentRefresh { token -> driveApi.fetchStorageQuota(token) }
        if (activeOwnerUid != uid) {
            return Result.failure(IllegalStateException("Active account changed during refresh."))
        }
        val listRes = executeWithSilentRefresh { token -> driveApi.listBackups(token) }
        if (activeOwnerUid != uid) {
            return Result.failure(IllegalStateException("Active account changed during refresh."))
        }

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
        val uid = currentVerifiedUid()
        if (uid == null) {
            val msg = "Sign in with Google before backing up conversations."
            _operationState.value = BackupOperationState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }
        _operationState.value = BackupOperationState.InProgress("Encrypting and uploading backup…")
        return executeBackupInternal(uid)
    }

    override suspend fun performScheduledBackup(): Boolean {
        val uid = currentVerifiedUid() ?: return false
        val prefs = preferencesStore.preferencesFlow.first()
        if (activeOwnerUid != uid || conversationRepository.currentActiveOwner() != uid) return false
        if (!prefs.autoBackupEnabled) return true
        if (NetworkPrivacyBoundary.evaluateDriveBackup(prefs) !is OutboundDecision.Allow) return false
        return executeBackupInternal(uid).isSuccess
    }

    private suspend fun executeBackupInternal(expectedUid: String): Result<DriveBackupEntry> {
        if (activeOwnerUid != expectedUid || conversationRepository.currentActiveOwner() != expectedUid) {
            return Result.failure(IllegalStateException("Account mismatch during backup."))
        }
        val prefs = preferencesStore.preferencesFlow.first()
        val privacyDecision = NetworkPrivacyBoundary.evaluateDriveBackup(prefs)
        if (privacyDecision is OutboundDecision.BlockUseLocal) {
            if (activeOwnerUid == expectedUid) {
                _operationState.value = BackupOperationState.Error(privacyDecision.reason)
            }
            return Result.failure(IllegalStateException(privacyDecision.reason))
        }

        val bundleJson = withContext(ioDispatcher) {
            preferencesStore.readWrappedRecoveryBundle()
        }
        if (activeOwnerUid != expectedUid) {
            return Result.failure(IllegalStateException("Account changed during backup."))
        }
        if (bundleJson.isNullOrBlank()) {
            val msg = "Set a recovery passphrase before creating an encrypted backup."
            _operationState.value = BackupOperationState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }

        val localBundle = try {
            withContext(cpuDispatcher) {
                PureJsonCodec.parseLocalRecoveryBundle(bundleJson)
            }
        } catch (e: Exception) {
            val msg = "Local recovery credential could not be read. Please re-enter your passphrase."
            _operationState.value = BackupOperationState.Error(msg)
            return Result.failure(e)
        }

        val now = currentTimeMillisProvider()
        val envelopeBytes: ByteArray
        val payload: MobBackupPayloadV1
        try {
            if (activeOwnerUid != expectedUid || conversationRepository.currentActiveOwner() != expectedUid) {
                return Result.failure(IllegalStateException("Account changed before exporting conversations."))
            }
            val snapshot = conversationRepository.exportDecryptedSnapshot()
            val builtPayload = MobBackupPayloadV1(
                backupId = UUID.randomUUID().toString(),
                createdAtMs = now,
                appVersionName = appVersionNameProvider(),
                preferences = BackupPreferencesSnapshot.from(prefs),
                conversations = snapshot.conversations,
                messages = snapshot.messages
            )
            payload = builtPayload
            envelopeBytes = withContext(cpuDispatcher) {
                val envelope = backupCrypto.encryptPayload(builtPayload, localBundle)
                PureJsonCodec.serializeEnvelope(envelope).toByteArray(Charsets.UTF_8)
            }
            if (activeOwnerUid == expectedUid) {
                _estimatedBackupBytes.value = envelopeBytes.size.toLong()
            }
        } catch (e: Exception) {
            val msg = e.localizedMessage ?: "Failed to encrypt local backup."
            if (activeOwnerUid == expectedUid) {
                preferencesStore.updateBackupStatus(prefs.lastBackupTimestampMs, prefs.lastBackupSizeBytes, "Encryption failed: $msg")
                _operationState.value = BackupOperationState.Error(msg)
            }
            return Result.failure(e)
        }

        if (activeOwnerUid != expectedUid || conversationRepository.currentActiveOwner() != expectedUid) {
            return Result.failure(IllegalStateException("Account changed before uploading backup."))
        }

        val quotaRes = executeWithSilentRefresh { token -> driveApi.fetchStorageQuota(token) }
        if (activeOwnerUid != expectedUid) {
            return Result.failure(IllegalStateException("Account changed during quota check."))
        }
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

        if (activeOwnerUid != expectedUid) {
            return Result.failure(IllegalStateException("Account changed before recording backup status."))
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
                if (activeOwnerUid == expectedUid && listRes is DriveApiResult.Success) {
                    _driveBackups.value = listRes.value
                }
                val afterQuotaRes = executeWithSilentRefresh { token -> driveApi.fetchStorageQuota(token) }
                if (activeOwnerUid == expectedUid && afterQuotaRes is DriveApiResult.Success) {
                    _storageQuota.value = afterQuotaRes.value
                }
                if (activeOwnerUid == expectedUid) {
                    _operationState.value = BackupOperationState.Success(
                        "Encrypted backup uploaded to Google Drive."
                    )
                }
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
        val uid = currentVerifiedUid()
        if (uid == null) {
            val msg = "Sign in with Google before restoring a backup."
            _operationState.value = BackupOperationState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }
        _operationState.value = BackupOperationState.InProgress("Downloading and verifying backup…")
        val downloadRes = executeWithSilentRefresh { token ->
            driveApi.downloadBackupBytes(token, entry.fileId)
        }
        if (activeOwnerUid != uid) {
            return Result.failure(IllegalStateException("Account changed during backup download."))
        }
        val rawBytes = when (downloadRes) {
            is DriveApiResult.Success -> downloadRes.value
            else -> {
                val msg = extractFailureMessage(downloadRes) ?: "Could not download backup."
                _operationState.value = BackupOperationState.Error(msg)
                return Result.failure(IllegalStateException(msg))
            }
        }

        val localBundle = withContext(cpuDispatcher) {
            preferencesStore.readWrappedRecoveryBundle()?.let { raw ->
                runCatching { PureJsonCodec.parseLocalRecoveryBundle(raw) }.getOrNull()
            }
        }
        if (activeOwnerUid != uid) {
            return Result.failure(IllegalStateException("Account changed during backup verification."))
        }

        return try {
            val payload = withContext(cpuDispatcher) {
                backupCrypto.decryptEnvelopeBytes(
                    envelopeBytes = rawBytes,
                    recoveryPassphrase = recoveryPassphrase,
                    localBundle = localBundle
                )
            }
            if (activeOwnerUid != uid || conversationRepository.currentActiveOwner() != uid) {
                return Result.failure(IllegalStateException("Account changed before preparing restore preview."))
            }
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
            if (activeOwnerUid == uid) {
                _entryNeedingPassphrase.value = entry
                val msg = e.message ?: "Enter your recovery passphrase to unlock this backup."
                _operationState.value = BackupOperationState.Error(msg)
            }
            Result.failure(e)
        } catch (e: Exception) {
            if (activeOwnerUid == uid) {
                _entryNeedingPassphrase.value = null
                val msg = e.localizedMessage ?: "Backup verification failed."
                _operationState.value = BackupOperationState.Error(msg)
            }
            Result.failure(e)
        }
    }

    override suspend fun confirmRestore(mode: RestoreConflictMode): Result<Unit> {
        val uid = currentVerifiedUid()
            ?: return Result.failure(IllegalStateException("Sign in with Google before restoring a backup."))
        val preview = _pendingRestorePreview.value
            ?: return Result.failure(IllegalStateException("No verified backup selected for restore."))
        _operationState.value = BackupOperationState.InProgress("Restoring conversations locally…")

        return try {
            if (activeOwnerUid != uid || conversationRepository.currentActiveOwner() != uid) {
                return Result.failure(IllegalStateException("Account changed before restore could apply."))
            }
            withContext(cpuDispatcher) {
                conversationRepository.restoreFromSnapshot(
                    conversations = preview.payload.conversations,
                    messages = preview.payload.messages,
                    replaceExisting = (mode == RestoreConflictMode.REPLACE_ALL),
                    keepLocalOnConflict = true
                )
            }
            if (activeOwnerUid != uid) {
                return Result.failure(IllegalStateException("Account changed during restore."))
            }
            preferencesStore.applyRestoredPreferences(preview.payload.preferences.toUserPreferences())
            _pendingRestorePreview.value = null
            refreshLocalEstimate()
            if (activeOwnerUid == uid) {
                _operationState.value = BackupOperationState.Success(
                    "Restored ${preview.payload.conversations.size} conversations privately to this device."
                )
            }
            Result.success(Unit)
        } catch (e: Exception) {
            if (activeOwnerUid == uid) {
                val msg = "Restore aborted safely (local data unchanged): ${e.localizedMessage ?: "write failure"}"
                _operationState.value = BackupOperationState.Error(msg)
            }
            Result.failure(e)
        }
    }

    override fun cancelPendingRestore() {
        _pendingRestorePreview.value = null
        _entryNeedingPassphrase.value = null
    }

    override suspend fun deleteBackup(fileId: String): Result<Unit> {
        val uid = activeOwnerUid
        if (uid.isNullOrBlank()) {
            val msg = "Sign in with Google before deleting cloud backups."
            _operationState.value = BackupOperationState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }
        _operationState.value = BackupOperationState.InProgress("Deleting cloud backup…")
        val res = executeWithSilentRefresh { token -> driveApi.deleteBackup(token, fileId) }
        if (activeOwnerUid != uid) {
            return Result.failure(IllegalStateException("Account changed during backup deletion."))
        }
        return when (res) {
            is DriveApiResult.Success -> {
                _driveBackups.value = _driveBackups.value.filterNot { it.fileId == fileId }
                val afterQuota = executeWithSilentRefresh { token -> driveApi.fetchStorageQuota(token) }
                if (activeOwnerUid == uid && afterQuota is DriveApiResult.Success) {
                    _storageQuota.value = afterQuota.value
                }
                if (activeOwnerUid == uid) {
                    _operationState.value = BackupOperationState.Success("Cloud backup deleted.")
                }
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
        val uid = activeOwnerUid
        if (uid.isNullOrBlank()) {
            val msg = "Sign in with Google before managing Google Drive backups."
            _operationState.value = BackupOperationState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }
        _operationState.value = BackupOperationState.InProgress(
            if (deleteCloudBackups) "Deleting cloud backups and disconnecting…" else "Disconnecting Google Drive…"
        )

        if (deleteCloudBackups) {
            val listRes = executeWithSilentRefresh { token -> driveApi.listBackups(token) }
            if (activeOwnerUid != uid) {
                return Result.failure(IllegalStateException("Account changed during disconnect."))
            }
            if (listRes is DriveApiResult.Success) {
                for (entry in listRes.value) {
                    val delRes = executeWithSilentRefresh { token -> driveApi.deleteBackup(token, entry.fileId) }
                    if (activeOwnerUid != uid) {
                        return Result.failure(IllegalStateException("Account changed during disconnect."))
                    }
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

        if (activeOwnerUid != uid) {
            return Result.failure(IllegalStateException("Account changed before disconnect finished."))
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
        val uid = activeOwnerUid
        if (uid.isNullOrBlank()) {
            val msg = "Sign in with Google before configuring scheduled backups."
            _operationState.value = BackupOperationState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }
        val prefs = preferencesStore.preferencesFlow.first()
        if (activeOwnerUid != uid) {
            return Result.failure(IllegalStateException("Account changed while updating auto backup."))
        }
        if (enabled && (!prefs.googleDriveConnected || !prefs.hasRecoveryCredential)) {
            val msg = "Connect Google Drive and set a recovery passphrase before enabling scheduled backups."
            _operationState.value = BackupOperationState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }
        preferencesStore.setAutoBackupEnabled(enabled)
        if (activeOwnerUid == uid) {
            if (enabled) {
                scheduler?.scheduleDailyBackup(uid)
            } else {
                scheduler?.cancelScheduledBackup()
            }
        }
        return Result.success(Unit)
    }

    override fun clearOperationState() {
        _operationState.value = BackupOperationState.Idle
    }

    private fun currentVerifiedUid(): String? {
        val uid = activeOwnerUid?.takeIf { it.isNotBlank() } ?: return null
        val repoUid = conversationRepository.currentActiveOwner()?.takeIf { it.isNotBlank() } ?: return null
        return if (uid == repoUid) uid else null
    }

    private fun normalizeUid(uid: String?): String? =
        uid?.trim()?.takeIf { it.isNotEmpty() }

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
