package com.example.ime

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * Lightweight translucent Activity that requests RECORD_AUDIO directly over the
 * active host app (Chrome, Messenger, WhatsApp, etc.) without kicking the user
 * back into MainActivity. Finishes immediately after Android returns the result.
 */
class MicPermissionActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (hasRecordAudio()) {
            finishSilently()
            return
        }
        try {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO),
                REQUEST_CODE_MIC
            )
        } catch (_: Throwable) {
            Toast.makeText(this, "Could not open microphone permission dialog.", Toast.LENGTH_SHORT).show()
            finishSilently()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE_MIC) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            Toast.makeText(
                this,
                if (granted) "Microphone ready — tap Mic to speak." else "Microphone permission denied.",
                Toast.LENGTH_SHORT
            ).show()
            MicPermissionResultBus.notifyResult(granted)
        }
        finishSilently()
    }

    private fun hasRecordAudio(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun finishSilently() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        private const val REQUEST_CODE_MIC = 4107
    }
}

internal object MicPermissionResultBus {
    private val listeners = java.util.concurrent.CopyOnWriteArraySet<(Boolean) -> Unit>()

    fun addListener(listener: (Boolean) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (Boolean) -> Unit) {
        listeners.remove(listener)
    }

    fun notifyResult(granted: Boolean) {
        listeners.forEach { listener ->
            runCatching { listener(granted) }
        }
    }
}
