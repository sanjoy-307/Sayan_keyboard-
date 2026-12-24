package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.core.language.KeyboardLayoutKind
import com.example.core.platform.DynamicThemeTrigger
import com.example.core.platform.HapticIntensity
import com.example.core.platform.KeyShapeStyle
import com.example.core.platform.KeySoundPack
import com.example.core.platform.KeyboardLayoutMode
import com.example.core.platform.KeyboardThemeId
import com.example.core.platform.UserOperatingMode
import com.example.core.platform.WallpaperPreset
import com.example.data.local.KeyboardPreferences
import com.example.ui.LipiStudioViewModel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KeyboardStudioSection(
    viewModel: LipiStudioViewModel,
    prefs: KeyboardPreferences
) {
    var aiThemePrompt by remember { mutableStateOf("Create a dark blue cyber glass keyboard") }
    var customBanglaText by remember(prefs.customBanglaLayoutCsv) { mutableStateOf(prefs.customBanglaLayoutCsv) }

    val wallpaperPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.saveLocalWallpaper(uri)
        }
    }

    // 0. Independent ON/OFF Controls for every optional feature
    com.example.ui.components.FeatureControlsCard(
        viewModel = viewModel,
        prefs = prefs
    )

    // 1. User Operating Modes (8 Modes)
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Sayan Operating Modes", style = MaterialTheme.typography.titleMedium)
            Text(prefs.operatingMode.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                UserOperatingMode.entries.forEach { mode ->
                    FilterChip(
                        selected = prefs.operatingMode == mode,
                        onClick = { viewModel.applyOperatingMode(mode) },
                        label = { Text(mode.label) }
                    )
                }
            }
        }
    }

    // 2. 4-Language Multi-Slot & Custom Bangla Layout
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Active Keyboard Languages (Pick 1–4 Slots)", style = MaterialTheme.typography.titleMedium)
            Text("Swipe the Spacebar or long-press the Globe key to switch seamlessly.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                KeyboardLayoutKind.entries.forEach { kind ->
                    val inSlots = kind in prefs.activeLanguageSlots
                    FilterChip(
                        selected = inSlots,
                        onClick = { viewModel.toggleLanguageSlot(kind) },
                        label = { Text(kind.label) }
                    )
                }
            }

            Text("Default Active Layout", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                KeyboardLayoutKind.entries.forEach { kind ->
                    FilterChip(
                        selected = prefs.activeLayout == kind,
                        onClick = { viewModel.updatePrefs { it.copy(activeLayout = kind) } },
                        label = { Text(kind.shortCode) }
                    )
                }
            }

            Text("Per-Language Autocorrect Controls", style = MaterialTheme.typography.labelLarge)
            prefs.activeLanguageSlots.forEach { slot ->
                ToggleRow(
                    label = "Autocorrect for ${slot.label}",
                    checked = prefs.isAutocorrectEnabledFor(slot)
                ) { viewModel.togglePerSlotAutocorrect(slot) }
            }

            OutlinedTextField(
                value = customBanglaText,
                onValueChange = { customBanglaText = it },
                label = { Text("Custom Bangla Key Rows (3 rows separated by |)") },
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedButton(
                onClick = {
                    viewModel.updatePrefs {
                        it.copy(customBanglaLayoutCsv = customBanglaText, activeLayout = KeyboardLayoutKind.BANGLA_CUSTOM)
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Save & Activate Custom Bangla Layout")
            }
        }
    }

    // 3. Themes, AI Theme Generator & Wallpaper Studio
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("App Appearance & Dynamic Triggers", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("SYSTEM" to "System", "DARK" to "Dark", "LIGHT" to "Light").forEach { (mode, label) ->
                    FilterChip(
                        selected = prefs.darkModeOverride == mode,
                        onClick = { viewModel.updatePrefs { it.copy(darkModeOverride = mode) } },
                        label = { Text(label) }
                    )
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DynamicThemeTrigger.entries.forEach { trigger ->
                    FilterChip(
                        selected = prefs.dynamicThemeTrigger == trigger,
                        onClick = { viewModel.updatePrefs { it.copy(dynamicThemeTrigger = trigger, useCustomAiTheme = false) } },
                        label = { Text(trigger.label) }
                    )
                }
            }

            Text("Keyboard Theme Studio (20+ Palettes)", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                KeyboardThemeId.entries.forEach { theme ->
                    FilterChip(
                        selected = !prefs.useCustomAiTheme && prefs.themeId == theme,
                        onClick = { viewModel.updatePrefs { it.copy(themeId = theme, useCustomAiTheme = false) } },
                        label = { Text(theme.displayName) }
                    )
                }
            }

            Text("AI Theme Generator", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = aiThemePrompt,
                onValueChange = { aiThemePrompt = it },
                label = { Text("Describe your theme (e.g., dark blue cyber glass)") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ai_theme_prompt_input")
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { viewModel.generateAndApplyAiTheme(aiThemePrompt) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("generate_ai_theme_btn")
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Generate Theme")
                }
                if (prefs.useCustomAiTheme) {
                    OutlinedButton(onClick = { viewModel.updatePrefs { it.copy(useCustomAiTheme = false) } }) {
                        Text("Reset")
                    }
                }
            }

            Text("Local Keyboard Wallpaper (100% Private, Zero Upload)", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                WallpaperPreset.entries.filter { it != WallpaperPreset.CUSTOM_PHOTO }.forEach { preset ->
                    FilterChip(
                        selected = prefs.wallpaperPreset == preset,
                        onClick = { viewModel.updatePrefs { it.copy(wallpaperPreset = preset) } },
                        label = { Text(preset.label) }
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        wallpaperPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Wallpaper, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Pick Local Photo")
                }
                if (prefs.localWallpaperPath.isNotBlank()) {
                    OutlinedButton(onClick = { viewModel.clearLocalWallpaper() }) {
                        Text("Remove Photo")
                    }
                }
            }
        }
    }

    // 4. Layout Geometry, Transparency, Rows, Sound & Haptics
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Layout, Key Geometry & Feedback", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                KeyboardLayoutMode.entries.forEach { mode ->
                    FilterChip(
                        selected = prefs.layoutMode == mode,
                        onClick = { viewModel.updatePrefs { it.copy(layoutMode = mode) } },
                        label = { Text(mode.label) }
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KeyShapeStyle.entries.forEach { shape ->
                    FilterChip(
                        selected = prefs.keyShape == shape,
                        onClick = { viewModel.updatePrefs { it.copy(keyShape = shape) } },
                        label = { Text(shape.label) }
                    )
                }
            }

            Text("Quick Toolbar Tools", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Voice", "Translate", "AI", "Clip", "Speak", "Write", "Emoji", "Tools").forEach { toolKey ->
                    val isEnabled = toolKey in prefs.customToolbarTools
                    FilterChip(
                        selected = isEnabled,
                        onClick = {
                            viewModel.updatePrefs { p ->
                                val next = p.customToolbarTools.toMutableList()
                                if (toolKey in next) {
                                    if (next.size > 1) next.remove(toolKey)
                                } else {
                                    next.add(toolKey)
                                }
                                p.copy(customToolbarTools = next)
                            }
                        },
                        label = { Text(toolKey) },
                        modifier = Modifier.testTag("toolbar_toggle_$toolKey")
                    )
                }
            }

            var draftKeyHeight by remember(prefs.keyHeightDp) { androidx.compose.runtime.mutableFloatStateOf(prefs.keyHeightDp.toFloat()) }
            var draftKeySpacing by remember(prefs.keySpacingDp) { androidx.compose.runtime.mutableFloatStateOf(prefs.keySpacingDp.toFloat()) }
            var draftFontSize by remember(prefs.fontSizeSp) { androidx.compose.runtime.mutableFloatStateOf(prefs.fontSizeSp.toFloat()) }
            var draftKeyAlpha by remember(prefs.keyAlpha) { androidx.compose.runtime.mutableFloatStateOf(prefs.keyAlpha) }
            var draftBorderWidth by remember(prefs.keyBorderWidthDp) { androidx.compose.runtime.mutableFloatStateOf(prefs.keyBorderWidthDp) }
            var draftShadowDepth by remember(prefs.keyShadowDp) { androidx.compose.runtime.mutableFloatStateOf(prefs.keyShadowDp) }

            Text("Key Height: ${draftKeyHeight.toInt()}dp")
            Slider(
                value = draftKeyHeight,
                onValueChange = { draftKeyHeight = it },
                onValueChangeFinished = { viewModel.updatePrefs { it.copy(keyHeightDp = draftKeyHeight.toInt()) } },
                valueRange = 48f..68f
            )

            Text("Key Spacing: ${draftKeySpacing.toInt()}dp")
            Slider(
                value = draftKeySpacing,
                onValueChange = { draftKeySpacing = it },
                onValueChangeFinished = { viewModel.updatePrefs { it.copy(keySpacingDp = draftKeySpacing.toInt()) } },
                valueRange = 2f..9f
            )

            Text("Key Font Size: ${draftFontSize.toInt()}sp")
            Slider(
                value = draftFontSize,
                onValueChange = { draftFontSize = it },
                onValueChangeFinished = { viewModel.updatePrefs { it.copy(fontSizeSp = draftFontSize.toInt()) } },
                valueRange = 13f..23f
            )

            Text("Key Transparency: ${(draftKeyAlpha * 100).toInt()}%")
            Slider(
                value = draftKeyAlpha,
                onValueChange = { draftKeyAlpha = it },
                onValueChangeFinished = { viewModel.updatePrefs { it.copy(keyAlpha = draftKeyAlpha) } },
                valueRange = 0.4f..1.0f
            )

            Text("Key Border Width: ${"%.1f".format(draftBorderWidth)}dp")
            Slider(
                value = draftBorderWidth,
                onValueChange = { draftBorderWidth = it },
                onValueChangeFinished = { viewModel.updatePrefs { it.copy(keyBorderWidthDp = draftBorderWidth) } },
                valueRange = 0f..2.5f
            )

            Text("Key Shadow Depth: ${"%.1f".format(draftShadowDepth)}dp")
            Slider(
                value = draftShadowDepth,
                onValueChange = { draftShadowDepth = it },
                onValueChangeFinished = { viewModel.updatePrefs { it.copy(keyShadowDp = draftShadowDepth) } },
                valueRange = 0f..5f
            )

            ToggleRow("Always Show Dedicated Number Row", prefs.showNumberRow) { v ->
                viewModel.updatePrefs { it.copy(showNumberRow = v) }
            }
            ToggleRow("Show Function Shortcut Row", prefs.showFunctionRow) { v ->
                viewModel.updatePrefs { it.copy(showFunctionRow = v) }
            }
            ToggleRow("Haptic Keypress Feedback", prefs.hapticEnabled) { v ->
                viewModel.updatePrefs { it.copy(hapticEnabled = v) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HapticIntensity.entries.forEach { intensity ->
                    FilterChip(
                        selected = prefs.hapticIntensity == intensity,
                        onClick = { viewModel.updatePrefs { it.copy(hapticIntensity = intensity, hapticEnabled = intensity != HapticIntensity.OFF) } },
                        label = { Text(intensity.label) }
                    )
                }
            }
            ToggleRow("Key Click Sound", prefs.soundEnabled) { v ->
                viewModel.updatePrefs { it.copy(soundEnabled = v) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KeySoundPack.entries.forEach { pack ->
                    FilterChip(
                        selected = prefs.soundPack == pack,
                        onClick = { viewModel.updatePrefs { it.copy(soundPack = pack, soundEnabled = pack != KeySoundPack.SILENT) } },
                        label = { Text(pack.label) }
                    )
                }
            }
            ToggleRow("Motion & Ripple Animations", prefs.animationsEnabled) { v ->
                viewModel.updatePrefs { it.copy(animationsEnabled = v) }
            }
        }
    }
}

@Composable
internal fun ToggleRow(
    label: String,
    checked: Boolean,
    tag: String? = null,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (tag != null) Modifier.testTag(tag) else Modifier
        )
    }
}
