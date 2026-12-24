package com.example.core.ai

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.firebase.FirebaseApp

private const val TAG = "AppCheckInit"

@Volatile
private var appCheckInstalled: Boolean = false

fun configureAppCheck(context: Context, intent: Intent?) {
    if (appCheckInstalled) return
    synchronized(AppCheckProviderInstaller::class.java) {
        if (appCheckInstalled) return
        try {
            if (FirebaseApp.getApps(context).isEmpty()) {
                FirebaseApp.initializeApp(context)
            }
            AppCheckProviderInstaller.install(context, intent)
            appCheckInstalled = true
        } catch (e: Exception) {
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
