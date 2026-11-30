package com.example

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import com.example.ai.configureAppCheck
import com.example.ai.ensureFirebaseInitialized
import com.example.ai.isFirebaseInitialized
import com.example.auth.FirebaseAuthManager
import com.example.model.InteractionMode
import com.example.model.MobLanguage
import com.example.services.BackendNotConfiguredException
import com.example.services.FastApiAssistantService
import com.example.services.VoiceGatewayClient
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FirebaseInitRegressionTest {

    @After
    fun cleanUpFirebaseApps() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        FirebaseApp.getApps(context).toList().forEach { app ->
            runCatching { app.delete() }
        }
    }

    @Test
    fun `missing google-services config prevents crash in init AppCheck Auth and AI`() = runTest {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        FirebaseApp.getApps(baseContext).toList().forEach { it.delete() }
        val context = unconfiguredFirebaseContext(baseContext)

        assertFalse(ensureFirebaseInitialized(context))
        assertFalse(isFirebaseInitialized(context))

        // AppCheck must exit cleanly without crashing
        configureAppCheck(context, null)
        assertFalse(isFirebaseInitialized(context))

        // Auth manager marks Firebase unconfigured and avoids raw exception messages
        val authManager = FirebaseAuthManager(context)
        assertFalse(authManager.authState.value.isConfigured)
        authManager.attemptSilentSignIn()
        assertNull(authManager.authState.value.errorMessage)
        authManager.signInWithGoogle(context)
        val authError = authManager.authState.value.errorMessage.orEmpty()
        assertTrue(authError.contains("google-services.json"))
        assertFalse(authError.contains("Default FirebaseApp is not initialized"))

        // VoiceGatewayClient token fetch safely returns null when unconfigured
        assertNull(VoiceGatewayClient.fetchFirebaseAppCheckToken(forceRefresh = false))

        // FastApiAssistantService does not depend on Firebase; missing backend URL throws BackendNotConfiguredException
        val assistant = FastApiAssistantService(backendUrlProvider = { "" })
        try {
            assistant.sendMessage(
                userMessage = "Hello MOB",
                history = emptyList(),
                preferredMode = InteractionMode.AUTO,
                language = MobLanguage.ENGLISH
            )
            fail("Expected BackendNotConfiguredException when FastAPI backend URL is empty")
        } catch (e: BackendNotConfiguredException) {
            val msg = e.message.orEmpty()
            assertTrue(msg.contains("Assistant Preferences", ignoreCase = true))
            assertFalse(msg.contains("App Check", ignoreCase = true))
            assertFalse(msg.contains("Default FirebaseApp is not initialized"))
        }
    }

    private fun unconfiguredFirebaseContext(base: Context): Context {
        val baseResources = base.resources
        @Suppress("DEPRECATION")
        val isolatedResources = object : Resources(
            baseResources.assets,
            baseResources.displayMetrics,
            baseResources.configuration
        ) {
            override fun getIdentifier(name: String, defType: String?, defPackage: String?): Int {
                if (name in GOOGLE_SERVICES_RESOURCE_KEYS) return 0
                return super.getIdentifier(name, defType, defPackage)
            }
        }
        return object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getResources(): Resources = isolatedResources
        }
    }

    private companion object {
        val GOOGLE_SERVICES_RESOURCE_KEYS = setOf(
            "google_app_id",
            "google_api_key",
            "gcm_defaultSenderId",
            "google_storage_bucket",
            "project_id",
            "firebase_database_url",
            "default_web_client_id",
            "recaptcha_site_key"
        )
    }

    @Test
    fun `mapUserFacingAiError never exposes App Check or FirebaseApp SDK exception text`() {
        val assistant = FastApiAssistantService()
        val mapped = assistant.mapUserFacingAiError(
            IllegalStateException(
                "Default FirebaseApp is not initialized in this process."
            )
        )
        assertFalse(mapped.contains("Default FirebaseApp is not initialized"))
        assertFalse(mapped.contains("App Check", ignoreCase = true))
    }

    @Test
    fun `when valid FirebaseOptions exist initialization runs once with zero duplicate instances`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        FirebaseApp.getApps(context).toList().forEach { it.delete() }

        val options = FirebaseOptions.Builder()
            .setApplicationId("1:1234567890:android:abcdef123456")
            .setApiKey("test-only-dummy-key")
            .setProjectId("mob-test-project")
            .build()

        FirebaseApp.initializeApp(context, options)

        assertTrue(ensureFirebaseInitialized(context))
        assertTrue(ensureFirebaseInitialized(context))
        assertTrue(isFirebaseInitialized(context))
        configureAppCheck(context, null)
        assertEquals(1, FirebaseApp.getApps(context).size)
    }
}
