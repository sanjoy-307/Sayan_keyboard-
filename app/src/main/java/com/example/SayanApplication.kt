package com.example

import android.app.Application
import android.util.Log
import com.example.core.ai.configureAppCheck
import com.example.core.ai.ensureFirebaseInitialized

/**
 * Ensures FirebaseApp and App Check initialize safely in every app process,
 * including when Android starts LipiInputMethodService directly after boot
 * or process death before MainActivity is ever launched.
 */
class SayanApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        try {
            val ready = ensureFirebaseInitialized(this)
            if (ready) {
                configureAppCheck(this, null)
            }
        } catch (t: Throwable) {
            Log.e("SayanApp", "Non-fatal startup initialization issue", t)
        }
    }
}
