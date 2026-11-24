package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModelProvider
import com.example.ai.configureAppCheck
import com.example.auth.FirebaseAuthManager
import com.example.backup.BackupRepository
import com.example.backup.GoogleDriveAuthManager
import com.example.backup.GoogleDriveBackupClient
import com.example.backup.WorkManagerBackupScheduler
import com.example.data.local.MobDatabase
import com.example.data.repository.ConversationRepository
import com.example.data.repository.UserPreferencesRepository
import com.example.data.security.LocalCryptoManager
import com.example.services.AndroidVoiceSampleManager
import com.example.services.FirebaseAssistantService
import com.example.services.HybridSpeechService
import com.example.services.HybridVoiceOutputService
import com.example.services.VoiceGatewayClient
import com.example.ui.MobApp
import com.example.viewmodel.MobViewModel
import com.example.viewmodel.MobViewModelFactory

class MainActivity : ComponentActivity() {

    private lateinit var mobViewModel: MobViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure Firebase App Check with launch intent before any UI, ViewModels, or AI calls
        configureAppCheck(this, intent)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

        val database = MobDatabase.getInstance(applicationContext)
        val cryptoManager = LocalCryptoManager()
        val conversationRepository = ConversationRepository(database.conversationDao(), cryptoManager)
        val preferencesRepository = UserPreferencesRepository(applicationContext, cryptoManager)
        val backupRepository = BackupRepository(
            conversationRepository = conversationRepository,
            preferencesStore = preferencesRepository,
            authProvider = GoogleDriveAuthManager(applicationContext),
            driveApi = GoogleDriveBackupClient(),
            scheduler = WorkManagerBackupScheduler(applicationContext)
        )
        val authManager = FirebaseAuthManager(applicationContext)
        val gatewayClient = VoiceGatewayClient(
            idTokenProvider = { authManager.getIdToken(forceRefresh = false) },
            requireUserAuth = true,
            refreshIdTokenProvider = { forceRefresh -> authManager.getIdToken(forceRefresh = forceRefresh) },
            requireAppCheck = true,
            refreshAppCheckTokenProvider = { forceRefresh ->
                VoiceGatewayClient.fetchFirebaseAppCheckToken(forceRefresh = forceRefresh)
            }
        )
        val speechService = HybridSpeechService(applicationContext, gatewayClient)
        val voiceOutputService = HybridVoiceOutputService(applicationContext, gatewayClient)
        val voiceSampleManager = AndroidVoiceSampleManager(applicationContext)
        val assistantService = FirebaseAssistantService()

        val factory = MobViewModelFactory(
            conversationRepository = conversationRepository,
            preferencesRepository = preferencesRepository,
            speechService = speechService,
            voiceOutputService = voiceOutputService,
            assistantService = assistantService,
            backupCoordinator = backupRepository,
            authSessionProvider = authManager,
            voiceCatalogGateway = gatewayClient,
            voiceSampleSource = voiceSampleManager
        )
        mobViewModel = ViewModelProvider(this, factory)[MobViewModel::class.java]

        setContent {
            MobApp(viewModel = mobViewModel)
        }
    }
}
