package com.example.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.example.core.security.AppLockManager
import com.example.core.security.BiometricStatus
import com.example.core.security.KeystoreCryptoEngine
import com.example.ui.LipiStudioViewModel
import com.example.ui.components.AiProviderPoolCard
import com.example.ui.components.UniversalVoiceSettingsCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun CustomizePrivacyScreen(
    viewModel: LipiStudioViewModel,
    modifier: Modifier = Modifier
) {
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val profiles by viewModel.profiles.collectAsStateWithLifecycle()
    val personalWords by viewModel.personalWords.collectAsStateWithLifecycle()
    val auditEntries by viewModel.auditEntries.collectAsStateWithLifecycle()

    var section by remember { mutableIntStateOf(0) }
    val tabs = listOf("Keyboard Studio", "Privacy Shield", "Profiles & Dictionary")

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Customization & Privacy", style = MaterialTheme.typography.headlineSmall)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            tabs.forEachIndexed { idx, label ->
                FilterChip(
                    selected = section == idx,
                    onClick = { section = idx },
                    label = { Text(label) },
                    modifier = Modifier.testTag("cust_tab_$idx")
                )
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (section) {
                0 -> KeyboardStudioSection(viewModel = viewModel, prefs = prefs)

                1 -> {
                    var hardwareKeystore by remember { mutableStateOf(false) }
                    LaunchedEffect(Unit) {
                        hardwareKeystore = withContext(Dispatchers.IO) {
                            KeystoreCryptoEngine.isHardwareKeystoreActive()
                        }
                    }
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(8.dp))
                                Text("Zero-Trust Privacy & Security Controls", style = MaterialTheme.typography.titleMedium)
                            }
                            Surface(color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f), shape = RoundedCornerShape(10.dp)) {
                                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = if (hardwareKeystore) "AES-256-GCM Hardware AndroidKeyStore Field Encryption Active"
                                        else "AES-256-GCM Field Encryption (Keystore status unavailable in this runtime)",
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }
                            }

                            ToggleRow("Incognito / Private Keyboard Mode", prefs.incognitoMode, "privacy_incognito_switch") { v ->
                                viewModel.updatePrefs { it.copy(incognitoMode = v) }
                            }
                            ToggleRow("Allow Cloud Sayan AI (User Control)", prefs.allowCloudAi, "privacy_cloud_switch") { v ->
                                viewModel.updatePrefs { it.copy(allowCloudAi = v) }
                            }
                            ToggleRow("Auto-Block & Mask Sensitive Data", prefs.autoBlockSensitiveData, "privacy_sensitive_switch") { v ->
                                viewModel.updatePrefs { it.copy(autoBlockSensitiveData = v) }
                            }
                            ToggleRow("Adaptive Personal Style Learning", prefs.allowStyleLearning, "privacy_learning_switch") { v ->
                                viewModel.updatePrefs { it.copy(allowStyleLearning = v) }
                            }

                            Text("Clipboard Auto-Delete Timer", style = MaterialTheme.typography.labelLarge)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(0 to "Never", 1 to "1 Hour", 24 to "24 Hours").forEach { (hours, label) ->
                                    FilterChip(
                                        selected = prefs.clipboardAutoExpireHours == hours,
                                        onClick = { viewModel.updatePrefs { it.copy(clipboardAutoExpireHours = hours) } },
                                        label = { Text(label) }
                                    )
                                }
                            }

                            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp)) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("AI Data-Routing Transparency", style = MaterialTheme.typography.labelLarge)
                                    Text(
                                        text = if (prefs.isCloudAiPermitted()) {
                                            "Cloud AI permitted for explicit Writer/Translate/Agent actions (PII/OTPs/Passwords automatically blocked & masked). Keystrokes never leave device."
                                        } else {
                                            "Strict On-Device Mode active (${prefs.operatingMode.label}). Zero text is ever transmitted off-device."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            Button(
                                onClick = { viewModel.clearAllEncryptedUserData() },
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.DeleteForever, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Wipe Clipboard, Memory & Learned Style")
                            }
                        }
                    }

                    AppLockSettingsCard(viewModel = viewModel, prefs = prefs)

                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Voice Settings & Performance Mode", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text("Silence Timeout (auto-stop when no new speech arrives)", style = MaterialTheme.typography.labelLarge)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(5 to "5 sec (Default)", 10 to "10 sec").forEach { (sec, label) ->
                                    FilterChip(
                                        selected = prefs.voiceSilenceTimeoutSec == sec,
                                        onClick = { viewModel.updatePrefs { it.copy(voiceSilenceTimeoutSec = sec) } },
                                        label = { Text(label) },
                                        modifier = Modifier.testTag("voice_timeout_${sec}s")
                                    )
                                }
                            }
                            ToggleRow(
                                "Auto-stop Mic on Silence",
                                prefs.voiceAutoStopEnabled,
                                "voice_auto_stop_switch"
                            ) { v ->
                                viewModel.updatePrefs { it.copy(voiceAutoStopEnabled = v) }
                            }
                            Text("Voice Recognition Language", style = MaterialTheme.typography.labelLarge)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                listOf(
                                    "AUTO" to "Auto (Active)",
                                    "en-US" to "English",
                                    "bn-BD" to "বাংলা",
                                    "hi-IN" to "हिन्दी",
                                    "ar-SA" to "العربية"
                                ).forEach { (tag, label) ->
                                    FilterChip(
                                        selected = prefs.voiceLanguageOverride == tag,
                                        onClick = { viewModel.updatePrefs { it.copy(voiceLanguageOverride = tag) } },
                                        label = { Text(label) },
                                        modifier = Modifier.testTag("voice_lang_${tag.lowercase()}")
                                    )
                                }
                            }
                            ToggleRow(
                                "Performance Mode (reduced animations & lighter suggestions)",
                                prefs.performanceModeEnabled,
                                "performance_mode_switch"
                            ) { v ->
                                viewModel.updatePrefs { it.copy(performanceModeEnabled = v) }
                            }
                            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(10.dp)) {
                                Text(
                                    text = "User Data Isolation: Sensitive note and clipboard bodies are encrypted with AES-256-GCM (AndroidKeyStore). Metadata, settings, and local dictionary stay in app-private storage with Android cloud backup disabled (not full-DB SQLCipher).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                    }

                    UniversalVoiceSettingsCard(viewModel = viewModel)

                    AiProviderPoolCard(viewModel = viewModel)

                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Live Privacy Audit Log (${auditEntries.size} events)", style = MaterialTheme.typography.titleMedium)
                            if (auditEntries.isEmpty()) {
                                Text("No AI routing events logged yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else {
                                auditEntries.take(12).forEach { entry ->
                                    Text("• [${entry.route.name}] ${entry.action}: ${entry.detail}", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }

                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(8.dp))
                                Text("About & Help — Sayan Keyboard", style = MaterialTheme.typography.titleMedium)
                            }
                            Text(
                                "Gestures: Swipe Spacebar left/right to switch languages • Swipe left on Backspace to delete whole word • Long-press Globe for 4-slot picker • Type /calc=25*4 then Space for inline math.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                2 -> {
                    var profileName by remember { mutableStateOf("") }
                    var shortcutTrigger by remember { mutableStateOf("") }
                    var shortcutExpansion by remember { mutableStateOf("") }
                    var aiButtonsText by remember(prefs.customAiButtons) {
                        mutableStateOf(prefs.customAiButtons.joinToString(", "))
                    }

                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Profiles & Custom AI Toolbar Buttons", style = MaterialTheme.typography.titleMedium)
                            OutlinedTextField(
                                value = aiButtonsText,
                                onValueChange = { aiButtonsText = it },
                                label = { Text("Custom AI Buttons (Rewrite, Translate, Tone, Verify, Banglish)") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedButton(
                                onClick = {
                                    val list = aiButtonsText.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                                    if (list.isNotEmpty()) viewModel.updatePrefs { it.copy(customAiButtons = list) }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Update AI Bar Buttons")
                            }

                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = profileName,
                                    onValueChange = { profileName = it },
                                    label = { Text("New Profile Name") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(onClick = {
                                    viewModel.saveCurrentAsProfile(profileName)
                                    profileName = ""
                                }) {
                                    Icon(Icons.Default.Save, contentDescription = "Save profile", modifier = Modifier.size(18.dp))
                                }
                            }

                            profiles.forEach { prof ->
                                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp)) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(prof.name, fontWeight = FontWeight.Bold)
                                            Text("${prof.themeId} • ${prof.keyShape} • ${prof.keyHeightDp}dp", style = MaterialTheme.typography.labelSmall)
                                        }
                                        Button(onClick = { viewModel.applyProfile(prof) }) {
                                            Text("Apply")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Personal Dictionary & Custom Shortcuts", style = MaterialTheme.typography.titleMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = shortcutTrigger,
                                    onValueChange = { shortcutTrigger = it },
                                    label = { Text("Shortcut (;addr)") },
                                    singleLine = true,
                                    modifier = Modifier.weight(0.42f)
                                )
                                OutlinedTextField(
                                    value = shortcutExpansion,
                                    onValueChange = { shortcutExpansion = it },
                                    label = { Text("Word / Phrase") },
                                    singleLine = true,
                                    modifier = Modifier.weight(0.58f)
                                )
                            }
                            Button(
                                onClick = {
                                    viewModel.addShortcutWord(shortcutTrigger, shortcutExpansion, "bn-en")
                                    shortcutTrigger = ""
                                    shortcutExpansion = ""
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Add to Personal Dictionary")
                            }

                            personalWords.forEach { w ->
                                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(w.word, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            text = buildString {
                                                if (!w.shortcutTrigger.isNullOrBlank()) append("Shortcut: ${w.shortcutTrigger} • ")
                                                append("Freq: ${w.frequency}${if (w.isStyleLearned) " • Style-learned" else ""}")
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(onClick = { viewModel.deletePersonalWord(w.id) }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Delete word")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppLockSettingsCard(
    viewModel: LipiStudioViewModel,
    prefs: com.example.data.local.KeyboardPreferences
) {
    val context = LocalContext.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var biometricStatus by remember(context) { mutableStateOf(AppLockManager.canAuthenticateBiometric(context)) }
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                biometricStatus = AppLockManager.canAuthenticateBiometric(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val lockError by viewModel.appLockError.collectAsStateWithLifecycle()

    var currentPin by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    val configured = prefs.isAppLockConfigured()

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Fingerprint, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("App Lock & Biometric Authentication", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }

            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(10.dp)) {
                Text(
                    text = if (configured) {
                        "Active • Salted PBKDF2 PIN Lock • ${biometricStatus.label}"
                    } else {
                        "Off • Set a 4–8 digit PIN to protect Sayan Keyboard settings & saved vault data"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(10.dp)
                )
            }

            if (configured) {
                OutlinedTextField(
                    value = currentPin,
                    onValueChange = { currentPin = it.filter { c -> c in '0'..'9' }.take(AppLockManager.MAX_PIN_LENGTH) },
                    label = { Text("Current PIN") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("applock_current_pin_input")
                )
            }

            OutlinedTextField(
                value = newPin,
                onValueChange = { newPin = it.filter { c -> c in '0'..'9' }.take(AppLockManager.MAX_PIN_LENGTH) },
                label = { Text(if (configured) "New PIN (4–8 digits)" else "Create PIN (4–8 digits)") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("applock_new_pin_input")
            )

            OutlinedTextField(
                value = confirmPin,
                onValueChange = { confirmPin = it.filter { c -> c in '0'..'9' }.take(AppLockManager.MAX_PIN_LENGTH) },
                label = { Text("Confirm PIN") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("applock_confirm_pin_input")
            )

            if (configured) {
                ToggleRow(
                    "Enable Biometric Unlock (Fingerprint / Face)",
                    prefs.biometricUnlockEnabled,
                    "applock_biometric_switch"
                ) { enabled ->
                    if (enabled && biometricStatus != BiometricStatus.AVAILABLE) {
                        statusMessage = biometricStatus.label
                    } else {
                        viewModel.setBiometricUnlockEnabled(enabled)
                        statusMessage = if (enabled) "Biometric unlock enabled." else "Biometric unlock disabled."
                    }
                }
            }

            val message = statusMessage ?: lockError
            if (!message.isNullOrBlank()) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (lockError != null && statusMessage == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        when {
                            !AppLockManager.isValidPinFormat(newPin) -> {
                                statusMessage = "PIN must be 4–8 digits."
                            }
                            newPin != confirmPin -> {
                                statusMessage = "PIN confirmation does not match."
                            }
                            configured -> {
                                val ok = viewModel.changeAppLockPin(currentPin, newPin)
                                statusMessage = if (ok) {
                                    currentPin = ""
                                    newPin = ""
                                    confirmPin = ""
                                    "PIN updated."
                                } else null
                            }
                            else -> {
                                val ok = viewModel.enableAppLock(
                                    pin = newPin,
                                    enableBiometric = biometricStatus == BiometricStatus.AVAILABLE
                                )
                                statusMessage = if (ok) {
                                    newPin = ""
                                    confirmPin = ""
                                    "App Lock enabled."
                                } else null
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("applock_save_pin_btn")
                ) {
                    Text(if (configured) "Update PIN" else "Enable App Lock")
                }

                if (configured) {
                    OutlinedButton(
                        onClick = {
                            val ok = viewModel.disableAppLock(currentPin)
                            statusMessage = if (ok) {
                                currentPin = ""
                                newPin = ""
                                confirmPin = ""
                                "App Lock disabled."
                            } else null
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("applock_disable_btn")
                    ) {
                        Text("Disable")
                    }
                }
            }

            if (configured) {
                OutlinedButton(
                    onClick = { viewModel.lockApp() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("applock_lock_now_btn")
                ) {
                    Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Lock Now")
                }
            }
        }
    }
}
