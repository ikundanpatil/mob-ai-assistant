package com.example.backup

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.data.local.MobDatabase
import com.example.data.repository.ConversationRepository
import com.example.data.repository.PreferencesStore
import com.example.data.repository.UserPreferencesRepository
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.auth
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

class ScheduledBackupWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val expectedOwnerUid = inputData.getString(KEY_OWNER_UID)
        val container = com.example.MobAppContainer.from(applicationContext)
        // Use an isolated ConversationRepository instance so background worker UID scoping never
        // mutates the foreground UI's activeOwnerUidFlow while sharing LocalCryptoManager & OkHttp pool.
        val conversationRepo = ConversationRepository(
            dao = container.database.conversationDao(),
            cryptoManager = container.cryptoManager
        )

        return executeScheduledBackupWork(
            expectedOwnerUid = expectedOwnerUid,
            activeUidProvider = { resolveFirebaseActiveUid(applicationContext) },
            conversationRepo = conversationRepo,
            prefsStore = container.preferencesRepository,
            authProvider = GoogleDriveAuthManager(applicationContext),
            driveApi = GoogleDriveBackupClient(httpClient = container.driveOkHttpClient),
            scheduler = WorkManagerBackupScheduler(applicationContext),
            runAttemptCount = runAttemptCount
        )
    }

    companion object {
        const val KEY_OWNER_UID = "owner_uid"
    }
}

internal fun resolveFirebaseActiveUid(context: Context): String? {
    return runCatching {
        if (FirebaseApp.getApps(context.applicationContext).isEmpty()) {
            null
        } else {
            Firebase.auth.currentUser?.uid?.trim()?.takeIf { it.isNotEmpty() }
        }
    }.getOrNull()
}

internal suspend fun executeScheduledBackupWork(
    expectedOwnerUid: String?,
    activeUidProvider: () -> String?,
    conversationRepo: ConversationRepository,
    prefsStore: PreferencesStore,
    authProvider: DriveAuthProvider,
    driveApi: DriveBackupApi,
    scheduler: BackupScheduler?,
    runAttemptCount: Int = 0
): androidx.work.ListenableWorker.Result {
    val cleanExpectedUid = expectedOwnerUid?.trim()?.takeIf { it.isNotEmpty() }
    val currentUid = activeUidProvider()?.trim()?.takeIf { it.isNotEmpty() }

    // Never run while signed out, without an explicit owner, or under a different signed-in account.
    if (cleanExpectedUid == null || currentUid == null || cleanExpectedUid != currentUid) {
        return androidx.work.ListenableWorker.Result.success()
    }

    conversationRepo.setActiveOwner(currentUid)
    prefsStore.setActiveUser(currentUid)

    val prefs = prefsStore.preferencesFlow.first()
    if (!prefs.autoBackupEnabled || !prefs.googleDriveConnected || !prefs.hasRecoveryCredential) {
        return androidx.work.ListenableWorker.Result.success()
    }

    val repo = BackupRepository(
        conversationRepository = conversationRepo,
        preferencesStore = prefsStore,
        authProvider = authProvider,
        driveApi = driveApi,
        scheduler = scheduler,
        initialOwnerUid = currentUid
    )

    // Re-verify active user hasn't changed right before performing network/storage backup.
    if (activeUidProvider()?.trim() != currentUid) {
        return androidx.work.ListenableWorker.Result.success()
    }

    return if (repo.performScheduledBackup()) {
        androidx.work.ListenableWorker.Result.success()
    } else {
        if (activeUidProvider()?.trim() != currentUid) {
            androidx.work.ListenableWorker.Result.success()
        } else {
            val latest = prefsStore.preferencesFlow.first()
            if (!latest.autoBackupEnabled || !latest.googleDriveConnected) {
                androidx.work.ListenableWorker.Result.success()
            } else if (runAttemptCount < 3) {
                androidx.work.ListenableWorker.Result.retry()
            } else {
                androidx.work.ListenableWorker.Result.failure()
            }
        }
    }
}

class WorkManagerBackupScheduler(
    context: Context
) : BackupScheduler {

    private val appContext = context.applicationContext

    override fun scheduleDailyBackup(ownerUid: String) {
        val cleanUid = ownerUid.trim()
        if (cleanUid.isEmpty()) {
            cancelScheduledBackup()
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()

        val request = PeriodicWorkRequestBuilder<ScheduledBackupWorker>(24, TimeUnit.HOURS)
            .setConstraints(constraints)
            .setInputData(workDataOf(ScheduledBackupWorker.KEY_OWNER_UID to cleanUid))
            .build()

        WorkManager.getInstance(appContext).enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    override fun cancelScheduledBackup() {
        WorkManager.getInstance(appContext).cancelUniqueWork(UNIQUE_WORK_NAME)
    }

    companion object {
        const val UNIQUE_WORK_NAME = "mob_drive_daily_backup"
    }
}
