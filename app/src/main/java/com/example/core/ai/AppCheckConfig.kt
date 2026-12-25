package com.example.core.ai

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions

private const val TAG = "AppCheckInit"

@Volatile
private var appCheckInstalled: Boolean = false

/**
 * Ensures default FirebaseApp exists in the current process (including IME processes
 * started before MainActivity or after process death). Never hardcodes credentials:
 * reads only the standard google-services.json generated string resources if needed.
 */
fun ensureFirebaseInitialized(context: Context): Boolean {
    val appCtx = context.applicationContext ?: context
    return try {
        if (FirebaseApp.getApps(appCtx).isNotEmpty()) {
            true
        } else {
            val defaultApp = FirebaseApp.initializeApp(appCtx)
            if (defaultApp != null) {
                true
            } else {
                val res = appCtx.resources
                val pkg = appCtx.packageName
                fun resStr(name: String): String? {
                    val id = res.getIdentifier(name, "string", pkg)
                    return if (id != 0) appCtx.getString(id).takeIf { it.isNotBlank() } else null
                }
                val appId = resStr("google_app_id")
                val apiKey = resStr("google_api_key")
                val projectId = resStr("project_id")
                if (appId != null && apiKey != null) {
                    val builder = FirebaseOptions.Builder()
                        .setApplicationId(appId)
                        .setApiKey(apiKey)
                    projectId?.let { builder.setProjectId(it) }
                    resStr("gcm_defaultSenderId")?.let { builder.setGcmSenderId(it) }
                    resStr("google_storage_bucket")?.let { builder.setStorageBucket(it) }
                    FirebaseApp.initializeApp(appCtx, builder.build()) != null
                } else {
                    Log.e(TAG, "Firebase resources (google_app_id / google_api_key) missing in APK.")
                    false
                }
            }
        }
    } catch (e: Throwable) {
        Log.e(TAG, "Failed to initialize FirebaseApp", e)
        false
    }
}

fun configureAppCheck(context: Context, intent: Intent?) {
    val appCtx = context.applicationContext ?: context
    if (appCheckInstalled && FirebaseApp.getApps(appCtx).isNotEmpty()) return
    synchronized(AppCheckProviderInstaller::class.java) {
        if (appCheckInstalled && FirebaseApp.getApps(appCtx).isNotEmpty()) return
        try {
            if (!ensureFirebaseInitialized(appCtx)) {
                return
            }
            AppCheckProviderInstaller.install(appCtx, intent)
            appCheckInstalled = true
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to initialize Firebase App Check", e)
        }
    }
}

/**
 * Reads the locally stored Firebase App Check debug secret strictly in DEBUG builds.
 * Returns null in release builds, unit tests without FirebaseApp, or before a token is persisted.
 * Never logs the raw secret value.
 */
fun readLocalAppCheckDebugToken(context: Context): String? =
    AppCheckProviderInstaller.readDebugToken(context)
