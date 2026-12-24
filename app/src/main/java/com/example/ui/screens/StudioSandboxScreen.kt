package com.example.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.SettingsInputComponent
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import android.view.ViewTreeObserver
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.language.KeyboardLayoutKind
import com.example.core.multimodal.VoiceUiState
import com.example.ime.LipiKeyboardPanel
import com.example.ui.LipiStudioViewModel
import com.example.ui.components.UniversalVoiceHomeDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable
fun StudioSandboxScreen(
    viewModel: LipiStudioViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val imeStatus by viewModel.imeStatus.collectAsStateWithLifecycle()
    val keyboardState by viewModel.keyboardUiState.collectAsStateWithLifecycle()
    val sandboxText by viewModel.sandboxText.collectAsStateWithLifecycle()
    val sandboxComposing by viewModel.sandboxComposing.collectAsStateWithLifecycle()
    val clips by viewModel.clipboardItems.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()
    val isTtsSpeaking by viewModel.isTtsSpeaking.collectAsStateWithLifecycle()
    val uvState by viewModel.universalVoiceState.collectAsStateWithLifecycle()

    var permissionNotice by remember { mutableStateOf<String?>(null) }
    var pendingUvMicInsert by remember { mutableStateOf<Boolean?>(null) }
    var showUniversalVoiceDialog by remember { mutableStateOf(false) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val uvInsert = pendingUvMicInsert
        pendingUvMicInsert = null
        if (granted) {
            permissionNotice = null
            if (uvInsert != null) {
                viewModel.universalVoiceEngine.beginExplicitListening(
                    hostPackageName = keyboardState.hostPackageName,
                    isPasswordProtected = keyboardState.isPasswordProtected,
                    hasMicPermission = true,
                    insertIntoField = uvInsert,
                    hostEpoch = viewModel.keyboardController.currentHostAttachEpoch()
                )
            } else {
                val tag = prefs.resolveVoiceLocale(keyboardState.activeLayout)
                viewModel.speechTts.startListening(
                    languageTag = tag,
                    silenceTimeoutMs = prefs.voiceSilenceTimeoutSec * 1000L,
                    autoStopEnabled = prefs.voiceAutoStopEnabled
                )
            }
        } else {
            permissionNotice = context.getString(R.string.voice_permission_rationale)
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val hostView = LocalView.current

    LaunchedEffect(Unit) {
        viewModel.refreshImeStatus()
    }

    DisposableEffect(lifecycleOwner, hostView) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshImeStatus()
            }
        }
        val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (hasFocus) {
                viewModel.refreshImeStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        hostView.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (hostView.viewTreeObserver.isAlive) {
                hostView.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Hero Banner
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(156.dp)
                .clip(RoundedCornerShape(22.dp))
        ) {
            Image(
                painter = painterResource(id = R.drawable.img_hero_keyboard),
                contentDescription = "Sayan Keyboard Hero Illustration",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                Color(0xEE070D1D),
                                Color(0xAA070D1D),
                                Color(0x33070D1D)
                            )
                        )
                    )
                    .padding(16.dp)
            ) {
                Column(
                    modifier = Modifier.align(Alignment.CenterStart),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Text(
                            text = "${prefs.operatingMode.label.uppercase()} • PRIVACY-FIRST AI IME",
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                    Text(
                        text = "Sayan Keyboard",
                        style = MaterialTheme.typography.headlineMedium,
                        color = Color.White
                    )
                    Text(
                        text = "Bangla (Avro/Provat/National) • English • Banglish • 200+ Languages\nOn-Device Edge + Sayan AI",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFFCBD5E1)
                    )
                }
            }
        }

        // Quick Guided Onboarding Checklist Card
        if (!prefs.onboardingCompleted && !imeStatus.isSelectedDefault) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Quick Setup Guide", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "1. Enable Sayan Keyboard in Android Settings  •  2. Switch active IME  •  3. Pick up to 4 languages & themes in Customize.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    TextButton(onClick = { viewModel.updatePrefs { it.copy(onboardingCompleted = true) } }) {
                        Text("Done")
                    }
                }
            }
        }

        // System IME Activation Card
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (imeStatus.isEnabledInSystem) Icons.Default.CheckCircle else Icons.Default.Keyboard,
                        contentDescription = "IME Status",
                        tint = if (imeStatus.isEnabledInSystem) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when {
                                imeStatus.isSelectedDefault -> "Sayan Keyboard is Active System Keyboard"
                                imeStatus.isEnabledInSystem -> "Sayan Keyboard Enabled — Tap Switch to Use System-Wide"
                                else -> "Step 1: Enable Sayan Keyboard in Android Settings"
                            },
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "Works across WhatsApp, Gmail, Chrome, and all apps.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                })
                            }.onFailure {
                                permissionNotice = "Open Android Settings > System > Languages & input to enable Sayan Keyboard."
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("enable_ime_button"),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Icon(Icons.Default.SettingsInputComponent, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("1. Enable IME", maxLines = 1)
                    }
                    FilledTonalButton(
                        onClick = {
                            if (!imeStatus.isEnabledInSystem) {
                                permissionNotice = "Enable Sayan Keyboard in Android Settings first (Step 1), then tap Select IME."
                            } else {
                                runCatching {
                                    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                                    imm?.showInputMethodPicker()
                                    viewModel.refreshImeStatus()
                                }.onFailure {
                                    permissionNotice = "System keyboard picker is unavailable in this environment."
                                }
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("switch_ime_button"),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Icon(Icons.Default.Language, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("2. Select IME", maxLines = 1)
                    }
                }
                FilledTonalButton(
                    onClick = { showUniversalVoiceDialog = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("sandbox_open_uv_btn"),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Default.Mic, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Universal Voice (Movie, Drama, Video, Meeting)", maxLines = 1)
                }
            }
        }

        if (showUniversalVoiceDialog) {
            UniversalVoiceHomeDialog(
                viewModel = viewModel,
                onDismiss = { showUniversalVoiceDialog = false },
                onOpenCameraOcrTab = { showUniversalVoiceDialog = false }
            )
        }

        // Live Interactive Keyboard Sandbox
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp))
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Live Keyboard Sandbox", style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AssistChip(
                            onClick = {
                                viewModel.updatePrefs { it.copy(incognitoMode = !it.incognitoMode) }
                            },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.Shield,
                                    contentDescription = "Incognito toggle",
                                    modifier = Modifier.size(15.dp)
                                )
                            },
                            label = {
                                Text(if (prefs.incognitoMode) "Incognito ON" else "Standard", style = MaterialTheme.typography.labelSmall)
                            },
                            modifier = Modifier.testTag("sandbox_incognito_chip")
                        )
                        IconButton(
                            onClick = { viewModel.copySandboxToEncryptedVault() },
                            modifier = Modifier.testTag("sandbox_save_clip_btn")
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Save to encrypted clipboard")
                        }
                        IconButton(
                            onClick = { viewModel.clearSandbox() },
                            modifier = Modifier.testTag("sandbox_clear_btn")
                        ) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = "Clear sandbox text")
                        }
                    }
                }

                // Active 4-Language Slots Quick Switcher
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    prefs.activeLanguageSlots.forEach { slot ->
                        FilterChip(
                            selected = keyboardState.activeLayout == slot,
                            onClick = { viewModel.keyboardController.selectLanguageSlot(slot) },
                            label = { Text(slot.shortCode, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                // Live status chips
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = "Detected: ${keyboardState.languageDetection.primaryLanguage}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    if (sandboxComposing.isNotEmpty()) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = "Composing: $sandboxComposing",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = sandboxText + sandboxComposing,
                    onValueChange = { viewModel.updateSandboxText(it) },
                    label = { Text("Tap keys below, swipe spacebar, or try Banglish: ami bangla") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("sandbox_text_field")
                )

                if (voiceState is VoiceUiState.Starting ||
                    voiceState is VoiceUiState.Listening ||
                    voiceState is VoiceUiState.PartialResult ||
                    voiceState is VoiceUiState.Processing ||
                    voiceState is VoiceUiState.Error
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = when (val vs = voiceState) {
                                is VoiceUiState.Starting -> "Starting mic..."
                                is VoiceUiState.Listening -> "Listening..."
                                is VoiceUiState.Processing -> "Processing..."
                                is VoiceUiState.PartialResult -> "Listening... ${vs.text}"
                                is VoiceUiState.Error -> vs.message
                                else -> com.example.core.multimodal.voiceStatusLabel(vs, isTtsSpeaking)
                            },
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }

                if (permissionNotice != null) {
                    Text(
                        text = permissionNotice.orEmpty(),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }

                val micActive by viewModel.speechTts.isMicActive.collectAsStateWithLifecycle()
                LipiKeyboardPanel(
                    uiState = keyboardState,
                    preferences = prefs,
                    clipboardItems = clips,
                    controller = viewModel.keyboardController,
                    isVoiceListening = micActive && !isTtsSpeaking,
                    isTtsSpeaking = isTtsSpeaking,
                    voiceStatusText = com.example.core.multimodal.voiceStatusLabel(voiceState, isTtsSpeaking),
                    onVoiceTap = {
                        if (viewModel.speechTts.isListening()) {
                            viewModel.speechTts.stopListening()
                            if (viewModel.universalVoiceEngine.state.value.isMicActive) {
                                viewModel.universalVoiceEngine.stopSession(generateSummaryIfMeeting = false)
                            }
                        } else {
                            val granted = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.RECORD_AUDIO
                            ) == PackageManager.PERMISSION_GRANTED
                            if (granted) {
                                val tag = prefs.resolveVoiceLocale(keyboardState.activeLayout)
                                viewModel.speechTts.startListening(
                                    languageTag = tag,
                                    silenceTimeoutMs = prefs.voiceSilenceTimeoutSec * 1000L,
                                    autoStopEnabled = prefs.voiceAutoStopEnabled
                                )
                            } else {
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }
                    },
                    onSpeakDraftTap = {
                        if (viewModel.speechTts.isTtsSpeaking.value) {
                            viewModel.speechTts.stopSpeaking()
                            viewModel.keyboardController.showInlineStatus("Speech stopped.")
                        } else {
                            val draftToSpeak = (sandboxText + sandboxComposing).trim()
                            if (draftToSpeak.isEmpty()) {
                                viewModel.keyboardController.showInlineStatus("Type or paste text first to speak aloud.")
                            } else {
                                val detected = keyboardState.languageDetection.languageCode
                                val activeLayout = keyboardState.activeLayout
                                val locale = when {
                                    detected.startsWith("bn") -> "bn-BD"
                                    detected.startsWith("hi") -> "hi-IN"
                                    detected.startsWith("ar") -> "ar-SA"
                                    activeLayout != com.example.core.language.KeyboardLayoutKind.BANGLISH_HYBRID ->
                                        prefs.resolveVoiceLocale(activeLayout)
                                    else -> "en-US"
                                }
                                viewModel.speechTts.speak(draftToSpeak, locale)
                            }
                        }
                    },
                    onPinClipboard = { item ->
                        scope.launch(Dispatchers.IO) {
                            viewModel.database.clipboardDao().update(item.copy(isPinned = !item.isPinned))
                        }
                    },
                    onDeleteClipboard = { id ->
                        scope.launch(Dispatchers.IO) {
                            viewModel.database.clipboardDao().deleteById(id)
                        }
                    },
                    onClearUnpinnedClipboard = {
                        viewModel.clearUnpinnedClipboard()
                    },
                    universalVoiceState = uvState,
                    universalVoiceEngine = viewModel.universalVoiceEngine,
                    onRequestUvMicStart = { insertIntoField ->
                        val granted = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                        if (granted) {
                            viewModel.universalVoiceEngine.beginExplicitListening(
                                hostPackageName = keyboardState.hostPackageName,
                                isPasswordProtected = keyboardState.isPasswordProtected,
                                hasMicPermission = true,
                                insertIntoField = insertIntoField,
                                hostEpoch = viewModel.keyboardController.currentHostAttachEpoch()
                            )
                        } else {
                            pendingUvMicInsert = insertIntoField
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onUpdatePrefs = { transform -> viewModel.updatePrefs(transform) },
                    onPasteForSmartReply = { viewModel.readClipboardForSmartReply() },
                    modifier = Modifier.clip(RoundedCornerShape(14.dp))
                )
            }
        }
    }
}
