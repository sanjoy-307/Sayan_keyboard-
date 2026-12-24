package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.local.KeyboardPreferences
import com.example.ui.LipiStudioViewModel

/**
 * Dedicated independent ON/OFF controls for every optional Sayan Keyboard feature.
 * Toggling any switch only mutates its own preference key and never forces or alters
 * any unrelated feature.
 */
@Composable
fun FeatureControlsCard(
    viewModel: LipiStudioViewModel,
    prefs: KeyboardPreferences,
    modifier: Modifier = Modifier
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("feature_controls_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Tune, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Feature Controls (Independent ON/OFF)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Text(
                text = "Turn any optional feature ON or OFF independently without affecting others.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HorizontalDivider()

            IndependentToggleItem(
                title = "Typing Speed Meter",
                subtitle = "Live WPM counter on toolbar (manual keystrokes only; resets after idle)",
                checked = prefs.showTypingSpeedMeter,
                testTag = "toggle_typing_speed_meter"
            ) { v -> viewModel.updatePrefs { it.copy(showTypingSpeedMeter = v) } }

            IndependentToggleItem(
                title = "Voice Input",
                subtitle = "Microphone button & voice dictation inside the keyboard",
                checked = prefs.voiceEnabled,
                testTag = "toggle_voice"
            ) { v -> viewModel.updatePrefs { it.copy(voiceEnabled = v) } }

            IndependentToggleItem(
                title = "Universal Voice",
                subtitle = "Meeting, Movie / Video, and live two-way interpreter modes",
                checked = prefs.universalVoiceEnabled,
                testTag = "toggle_universal_voice"
            ) { v -> viewModel.updatePrefs { it.copy(universalVoiceEnabled = v) } }

            IndependentToggleItem(
                title = "Text-to-Speech (TTS)",
                subtitle = "Read aloud button & spoken translation playback",
                checked = prefs.ttsEnabled,
                testTag = "toggle_tts"
            ) { v -> viewModel.updatePrefs { it.copy(ttsEnabled = v) } }

            IndependentToggleItem(
                title = "Smart Reply",
                subtitle = "Message and email reply suggestions inside keyboard & lab",
                checked = prefs.smartReplyEnabled,
                testTag = "toggle_smart_reply"
            ) { v -> viewModel.updatePrefs { it.copy(smartReplyEnabled = v) } }

            IndependentToggleItem(
                title = "Word Suggestions",
                subtitle = "Prediction strip above the keys while typing",
                checked = prefs.suggestionsEnabled,
                testTag = "toggle_suggestions"
            ) { v -> viewModel.updatePrefs { it.copy(suggestionsEnabled = v) } }

            IndependentToggleItem(
                title = "Autocorrect",
                subtitle = "Automatic spelling correction on space/enter (respects per-language toggles)",
                checked = prefs.autocorrectEnabled,
                testTag = "toggle_autocorrect"
            ) { v -> viewModel.updatePrefs { it.copy(autocorrectEnabled = v) } }

            IndependentToggleItem(
                title = "Swipe Typing",
                subtitle = "Glide across keys to compose words",
                checked = prefs.swipeTypingEnabled,
                testTag = "toggle_swipe_typing"
            ) { v -> viewModel.updatePrefs { it.copy(swipeTypingEnabled = v) } }

            IndependentToggleItem(
                title = "Clipboard Features",
                subtitle = "Save copied clips to the encrypted vault & show Clip toolbar button",
                checked = prefs.clipboardHistoryEnabled,
                testTag = "toggle_clipboard_history"
            ) { v -> viewModel.updatePrefs { it.copy(clipboardHistoryEnabled = v) } }

            IndependentToggleItem(
                title = "Translation",
                subtitle = "Inline, voice, and lab text translation features",
                checked = prefs.translationEnabled,
                testTag = "toggle_translation"
            ) { v -> viewModel.updatePrefs { it.copy(translationEnabled = v) } }

            IndependentToggleItem(
                title = "Camera / OCR",
                subtitle = "Photo, camera, and PDF OCR scanning in AI & Multimodal Lab",
                checked = prefs.cameraOcrEnabled,
                testTag = "toggle_camera_ocr"
            ) { v -> viewModel.updatePrefs { it.copy(cameraOcrEnabled = v) } }

            IndependentToggleItem(
                title = "Developer Tools",
                subtitle = "Dev Snippets tab inside keyboard Pro Tools",
                checked = prefs.developerToolsEnabled,
                testTag = "toggle_developer_tools"
            ) { v -> viewModel.updatePrefs { it.copy(developerToolsEnabled = v) } }

            HorizontalDivider()

            Text(
                text = "Cloud AI, Themes, and Floating/Compact keyboard controls remain separately configured in Privacy Shield & Layout Studio below.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun IndependentToggleItem(
    title: String,
    subtitle: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}
