package com.example.ai

import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory

private const val TAG = "AppCheckInit"

private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"

private val firebaseInitLock = Any()

/**
 * Ensures the default [FirebaseApp] is initialized at most once when valid Firebase
 * configuration resources (generated from `app/google-services.json`) are present.
 *
 * Returns `true` if a [FirebaseApp] instance is available, or `false` when configuration
 * is missing—never throwing or creating duplicate instances.
 */
fun ensureFirebaseInitialized(context: Context): Boolean {
    val appContext = context.applicationContext
    return synchronized(firebaseInitLock) {
        if (FirebaseApp.getApps(appContext).isNotEmpty()) {
            return@synchronized true
        }
        val options = runCatching { FirebaseOptions.fromResource(appContext) }.getOrNull()
        if (options == null) {
            safeLogW(
                "Firebase configuration is missing (app/google-services.json / google_app_id not found). " +
                    "Firebase Auth and Voice Gateway App Check will stay disabled until configured."
            )
            return@synchronized false
        }
        val app = runCatching {
            if (FirebaseApp.getApps(appContext).isEmpty()) {
                FirebaseApp.initializeApp(appContext, options)
            } else {
                FirebaseApp.getApps(appContext).firstOrNull()
            }
        }.onFailure { error ->
            safeLogE("Failed to initialize default FirebaseApp.", error)
        }.getOrNull()
        app != null || FirebaseApp.getApps(appContext).isNotEmpty()
    }
}

fun isFirebaseInitialized(context: Context? = null): Boolean {
    if (context != null) {
        val hasApps = runCatching { FirebaseApp.getApps(context.applicationContext).isNotEmpty() }
            .getOrDefault(false)
        if (hasApps) return true
    }
    return runCatching { FirebaseApp.getInstance() }.isSuccess
}

fun configureAppCheck(context: Context, intent: Intent?) {
    try {
        if (!ensureFirebaseInitialized(context)) {
            safeLogW("Skipping Firebase App Check initialization because FirebaseApp is not configured.")
            return
        }

        if (BuildConfig.DEBUG) {
            val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)

            if (!debugToken.isNullOrEmpty()) {
                val persistenceKey = FirebaseApp.getInstance().persistenceKey
                val prefs = context.getSharedPreferences(
                    "$DEBUG_STORE_PREFIX$persistenceKey",
                    Context.MODE_PRIVATE
                )
                prefs.edit()
                    .putString(DEBUG_SECRET_KEY, debugToken)
                    .commit()
                safeLogD("App Check debug secret configured successfully.")
            } else {
                safeLogW("No debug token found in Intent extra.")
            }

            FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                DebugAppCheckProviderFactory.getInstance()
            )
            safeLogD("DebugAppCheckProviderFactory installed.")
        } else {
            val resId = context.resources.getIdentifier(
                RECAPTCHA_SITE_KEY_RES,
                "string",
                context.packageName
            )
            if (resId != 0) {
                val siteKey = context.getString(resId)
                if (siteKey.isNotBlank()) {
                    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                        RecaptchaAppCheckProviderFactory.getInstance(siteKey)
                    )
                    safeLogD("RecaptchaAppCheckProviderFactory installed.")
                } else {
                    safeLogE("recaptcha_site_key resource string is blank.")
                }
            } else {
                safeLogE("recaptcha_site_key string resource not found in package.")
            }
        }
    } catch (e: Exception) {
        safeLogE("Failed to initialize Firebase App Check", e)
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

private fun safeLogE(msg: String, error: Throwable? = null) {
    try {
        if (error != null) Log.e(TAG, msg, error) else Log.e(TAG, msg)
    } catch (_: Throwable) {
    }
}

