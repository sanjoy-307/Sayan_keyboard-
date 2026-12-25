package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.core.ai.configureAppCheck
import com.example.core.security.AppLockManager
import com.example.core.security.AppLockSession
import com.example.core.security.BiometricStatus
import com.example.ui.LipiStudioViewModel
import com.example.ui.screens.AiMultimodalLabScreen
import com.example.ui.screens.AppLockScreen
import com.example.ui.screens.CustomizePrivacyScreen
import com.example.ui.screens.RagAgentsScreen
import com.example.ui.screens.StudioSandboxScreen
import com.example.ui.components.UniversalVoiceFloatingHost
import com.example.ui.theme.LipiAITheme

private data class NavTab(
    val titleRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val studioTabs = listOf(
    NavTab(R.string.nav_studio, Icons.Filled.Keyboard, Icons.Outlined.Keyboard, "nav_studio"),
    NavTab(R.string.nav_ai_lab, Icons.Filled.AutoAwesome, Icons.Outlined.AutoAwesome, "nav_ai_lab"),
    NavTab(R.string.nav_rag_agents, Icons.Filled.Hub, Icons.Outlined.Hub, "nav_rag_agents"),
    NavTab(R.string.nav_customize, Icons.Filled.Tune, Icons.Outlined.Tune, "nav_customize")
)

class MainActivity : FragmentActivity() {
    private val hostViewModel: LipiStudioViewModel by viewModels()
    private var pendingShareIntent: Intent? = null
    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val msg = if (granted) {
            "Microphone enabled! Switch back to your app to use Voice, Movie & Meeting modes."
        } else {
            "Microphone permission denied. Voice typing needs Mic access."
        }
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure App Check with launch intent before any UI or Firebase operations
        runCatching { configureAppCheck(this, intent) }
        runCatching { handleIncomingShareIntent(intent) }
        runCatching { maybePromptMicPermission(intent) }

        runCatching { enableEdgeToEdge() }
        setContent {
            val viewModel: LipiStudioViewModel = hostViewModel
            val prefs by viewModel.preferences.collectAsStateWithLifecycle()
            val prefsLoaded by viewModel.prefsLoaded.collectAsStateWithLifecycle()
            val isUnlocked by viewModel.isAppUnlocked.collectAsStateWithLifecycle()
            val lockError by viewModel.appLockError.collectAsStateWithLifecycle()
            val biometricStatus = remember(this@MainActivity) {
                AppLockManager.canAuthenticateBiometric(this@MainActivity)
            }
            val darkTheme = when (prefs.darkModeOverride) {
                "DARK" -> true
                "LIGHT" -> false
                else -> isSystemInDarkTheme()
            }

            // Block screenshots, screen recording, and recents thumbnails whenever App Lock or Incognito is active.
            LaunchedEffect(prefs.isAppLockConfigured(), prefs.incognitoMode) {
                runCatching {
                    val shouldSecure = prefs.isAppLockConfigured() || prefs.incognitoMode
                    if (shouldSecure) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    }
                }
            }

            LaunchedEffect(prefsLoaded) {
                if (prefsLoaded) {
                    val deferred = pendingShareIntent
                    pendingShareIntent = null
                    if (deferred != null) {
                        handleIncomingShareIntent(deferred)
                    }
                }
            }

            LipiAITheme(darkTheme = darkTheme, dynamicColor = prefs.dynamicColorEnabled) {
                when {
                    !prefsLoaded -> {
                        Surface(modifier = Modifier.fillMaxSize()) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        }
                    }
                    prefs.isAppLockConfigured() && !isUnlocked -> {
                        AppLockScreen(
                            errorMessage = lockError,
                            lockoutUntilMs = prefs.appLockLockoutUntilMs,
                            lockoutUntilElapsedMs = prefs.appLockLockoutUntilElapsedMs,
                            lockoutBootCount = prefs.appLockLockoutBootCount,
                            biometricAvailable = biometricStatus == BiometricStatus.AVAILABLE,
                            biometricEnabled = prefs.biometricUnlockEnabled,
                            onUnlockWithPin = { pin -> viewModel.unlockWithPin(pin) },
                            onRequestBiometric = {
                                AppLockManager.launchBiometricPrompt(
                                    activity = this@MainActivity,
                                    title = getString(R.string.app_lock_prompt_title),
                                    subtitle = getString(R.string.app_lock_prompt_subtitle),
                                    negativeButtonText = getString(R.string.app_lock_prompt_cancel),
                                    onSuccess = { viewModel.onBiometricSuccess() },
                                    onError = { msg -> viewModel.onBiometricError(msg) },
                                    onCancelled = { viewModel.clearAppLockError() }
                                )
                            }
                        )
                    }
                    else -> {
                        LipiStudioAppShell(viewModel = viewModel)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingShareIntent(intent)
        maybePromptMicPermission(intent)
    }

    private fun maybePromptMicPermission(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_REQUEST_MIC_PERMISSION, false) != true) return
        intent.removeExtra(EXTRA_REQUEST_MIC_PERMISSION)
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            Toast.makeText(this, "Microphone permission is already granted.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleIncomingShareIntent(intent: Intent?) {
        if (intent == null) return
        if (!hostViewModel.prefsLoaded.value) {
            pendingShareIntent = Intent(intent)
            return
        }
        val prefs = hostViewModel.preferences.value
        if (AppLockSession.isCurrentlyLocked(prefs.isAppLockConfigured())) return
        val sharedText = when (intent.action) {
            Intent.ACTION_SEND -> if (intent.type?.startsWith("text/") == true) {
                intent.getStringExtra(Intent.EXTRA_TEXT)
            } else null
            Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            else -> null
        }?.trim()?.take(MAX_SHARED_INTENT_CHARS).orEmpty()
        if (sharedText.isNotBlank()) {
            hostViewModel.onSharedTextForSmartReply(sharedText)
        }
    }

    companion object {
        private const val MAX_SHARED_INTENT_CHARS = 4_000
        const val EXTRA_REQUEST_MIC_PERMISSION = "extra_request_mic_permission"
    }

    override fun onPause() {
        super.onPause()
        if (!isChangingConfigurations) {
            hostViewModel.onHostBackgrounded(isConfigChange = false, relockApp = false)
        }
    }

    override fun onStop() {
        super.onStop()
        hostViewModel.onHostBackgrounded(isConfigChange = isChangingConfigurations, relockApp = !isChangingConfigurations)
    }
}

@Composable
fun LipiStudioAppShell(viewModel: LipiStudioViewModel) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val openAiLabTrigger by viewModel.openAiLabTrigger.collectAsStateWithLifecycle()

    LaunchedEffect(openAiLabTrigger) {
        if (openAiLabTrigger > 0) {
            selectedTab = 1
        }
    }

    BackHandler(enabled = selectedTab != 0) {
        selectedTab = 0
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (!useNavigationRail) {
                    NavigationBar {
                        studioTabs.forEachIndexed { idx, tab ->
                            val label = stringResource(tab.titleRes)
                            NavigationBarItem(
                                selected = selectedTab == idx,
                                onClick = { selectedTab = idx },
                                icon = {
                                    Icon(
                                        imageVector = if (selectedTab == idx) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = label
                                    )
                                },
                                label = { Text(label, maxLines = 1) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavigationRail) {
                    NavigationRail {
                        studioTabs.forEachIndexed { idx, tab ->
                            val label = stringResource(tab.titleRes)
                            NavigationRailItem(
                                selected = selectedTab == idx,
                                onClick = { selectedTab = idx },
                                icon = {
                                    Icon(
                                        imageVector = if (selectedTab == idx) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = label
                                    )
                                },
                                label = { Text(label) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }

                androidx.compose.foundation.layout.Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    val contentModifier = Modifier.widthIn(max = 840.dp)
                    when (selectedTab) {
                        0 -> StudioSandboxScreen(viewModel = viewModel, modifier = contentModifier)
                        1 -> AiMultimodalLabScreen(viewModel = viewModel, modifier = contentModifier)
                        2 -> RagAgentsScreen(viewModel = viewModel, modifier = contentModifier)
                        3 -> CustomizePrivacyScreen(viewModel = viewModel, modifier = contentModifier)
                    }
                    UniversalVoiceFloatingHost(
                        viewModel = viewModel,
                        onOpenSettingsTab = { selectedTab = 3 },
                        onOpenCameraOcrTab = { selectedTab = 1 }
                    )
                }
            }
        }
    }
}
