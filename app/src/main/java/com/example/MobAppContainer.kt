package com.example

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.example.auth.FirebaseAuthManager
import com.example.backup.BackupRepository
import com.example.backup.GoogleDriveAuthManager
import com.example.backup.GoogleDriveBackupClient
import com.example.backup.WorkManagerBackupScheduler
import com.example.data.local.MobDatabase
import com.example.data.repository.ConversationRepository
import com.example.data.repository.UserPreferencesRepository
import com.example.data.security.LocalCryptoManager
import com.example.services.AndroidAudioInputDeviceManager
import com.example.services.AndroidVoiceSampleManager
import com.example.services.AssistantContextSnapshot
import com.example.services.FastApiAssistantService
import com.example.services.HybridSpeechService
import com.example.services.HybridVoiceOutputService
import com.example.services.VoiceGatewayClient
import com.example.services.VoiceSampleValidator
import com.example.viewmodel.MobViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process-scoped dependency container for MOB.
 *
 * Shared singletons (Room database, LocalCryptoManager, repositories, and shared OkHttpClient
 * connection/thread pools) live for the lifetime of the Application process, while ViewModel-scoped
 * services (TTS, STT, VoiceSampleManager, Auth listener) are instantiated lazily ONLY inside
 * [ViewModelProvider.Factory.create] so Activity configuration changes never recreate or leak them.
 */
class MobAppContainer private constructor(
    context: Context
) {
    val appContext: Context = context.applicationContext

    private val backgroundCleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val orphanedSamplesCleaned = AtomicBoolean(false)

    val sharedOkHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    val voiceGatewayOkHttpClient: OkHttpClient by lazy {
        sharedOkHttpClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    val driveOkHttpClient: OkHttpClient by lazy {
        sharedOkHttpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    val aiBackendOkHttpClient: OkHttpClient by lazy {
        sharedOkHttpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .readTimeout(75, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    val database: MobDatabase by lazy { MobDatabase.getInstance(appContext) }
    val cryptoManager: LocalCryptoManager by lazy { LocalCryptoManager() }
    val conversationRepository: ConversationRepository by lazy {
        ConversationRepository(database.conversationDao(), cryptoManager)
    }
    val preferencesRepository: UserPreferencesRepository by lazy {
        UserPreferencesRepository(appContext, cryptoManager)
    }

    fun cleanupOrphanedVoiceSamplesOnce() {
        if (!orphanedSamplesCleaned.compareAndSet(false, true)) return
        backgroundCleanupScope.launch {
            runCatching {
                val dir = File(appContext.cacheDir, VoiceSampleValidator.TEMP_DIR_NAME)
                if (!dir.exists()) return@runCatching
                dir.listFiles()?.forEach { child ->
                    if (child.isFile) {
                        runCatching { child.delete() }
                    }
                }
            }
        }
    }

    fun createViewModelFactory(): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (!modelClass.isAssignableFrom(MobViewModel::class.java)) {
                throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
            }
            val authManager = FirebaseAuthManager(appContext)
            val gatewayClient = VoiceGatewayClient(
                httpClient = voiceGatewayOkHttpClient,
                appCheckTokenProvider = { VoiceGatewayClient.fetchFirebaseAppCheckToken(forceRefresh = false) },
                idTokenProvider = { authManager.getIdToken(forceRefresh = false) },
                requireUserAuth = true,
                refreshIdTokenProvider = { forceRefresh -> authManager.getIdToken(forceRefresh = forceRefresh) },
                requireAppCheck = true,
                refreshAppCheckTokenProvider = { forceRefresh ->
                    VoiceGatewayClient.fetchFirebaseAppCheckToken(forceRefresh = forceRefresh)
                }
            )
            val backupRepository = BackupRepository(
                conversationRepository = conversationRepository,
                preferencesStore = preferencesRepository,
                authProvider = GoogleDriveAuthManager(appContext),
                driveApi = GoogleDriveBackupClient(httpClient = driveOkHttpClient),
                scheduler = WorkManagerBackupScheduler(appContext)
            )
            val speechService = HybridSpeechService(appContext, gatewayClient)
            val voiceOutputService = HybridVoiceOutputService(appContext, gatewayClient)
            val voiceSampleManager = AndroidVoiceSampleManager(appContext)
            val assistantService = FastApiAssistantService(
                httpClient = aiBackendOkHttpClient,
                backendUrlProvider = {
                    val prefs = runCatching { preferencesRepository.preferencesFlow.first() }.getOrNull()
                    prefs?.aiBackendUrl?.trim()?.takeIf { it.isNotEmpty() }
                        ?: BuildConfig.MOB_BACKEND_URL.trim()
                },
                contextSnapshotProvider = {
                    val prefs = runCatching { preferencesRepository.preferencesFlow.first() }.getOrNull()
                    AssistantContextSnapshot(
                        userName = prefs?.userName?.trim()?.takeIf { it.isNotEmpty() },
                        timezone = TimeZone.getDefault().id,
                        locale = prefs?.language?.localeTag
                    )
                }
            )
            val audioInputDeviceManager = AndroidAudioInputDeviceManager(appContext)

            return MobViewModel(
                conversationRepository = conversationRepository,
                preferencesRepository = preferencesRepository,
                speechService = speechService,
                voiceOutputService = voiceOutputService,
                assistantService = assistantService,
                backupCoordinator = backupRepository,
                authSessionProvider = authManager,
                voiceCatalogGateway = gatewayClient,
                voiceSampleSource = voiceSampleManager,
                audioInputDeviceSource = audioInputDeviceManager
            ) as T
        }
    }

    companion object {
        @Volatile
        private var INSTANCE: MobAppContainer? = null

        fun from(context: Context): MobAppContainer {
            val existing = INSTANCE
            if (existing != null) return existing
            return synchronized(this) {
                INSTANCE ?: MobAppContainer(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
