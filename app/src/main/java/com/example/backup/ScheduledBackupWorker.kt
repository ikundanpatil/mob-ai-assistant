package com.example.backup

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.data.local.MobDatabase
import com.example.data.repository.ConversationRepository
import com.example.data.repository.UserPreferencesRepository
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

class ScheduledBackupWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val db = MobDatabase.getInstance(applicationContext)
        val conversationRepo = ConversationRepository(db.conversationDao())
        val prefsRepo = UserPreferencesRepository(applicationContext)

        val prefs = prefsRepo.preferencesFlow.first()
        if (!prefs.autoBackupEnabled || !prefs.googleDriveConnected || !prefs.hasRecoveryCredential) {
            return Result.success()
        }

        val repo = BackupRepository(
            conversationRepository = conversationRepo,
            preferencesStore = prefsRepo,
            authProvider = GoogleDriveAuthManager(applicationContext),
            driveApi = GoogleDriveBackupClient(),
            scheduler = WorkManagerBackupScheduler(applicationContext)
        )
        return if (repo.performScheduledBackup()) {
            Result.success()
        } else {
            val latest = prefsRepo.preferencesFlow.first()
            if (!latest.autoBackupEnabled || !latest.googleDriveConnected) {
                Result.success()
            } else if (runAttemptCount < 3) {
                Result.retry()
            } else {
                Result.failure()
            }
        }
    }
}

class WorkManagerBackupScheduler(
    context: Context
) : BackupScheduler {

    private val appContext = context.applicationContext

    override fun scheduleDailyBackup() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()

        val request = PeriodicWorkRequestBuilder<ScheduledBackupWorker>(24, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(appContext).enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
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
