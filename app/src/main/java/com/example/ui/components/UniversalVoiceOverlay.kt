package com.example.ui.components

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.universalvoice.ConversationDirection
import com.example.core.universalvoice.MovieOutputMode
import com.example.core.universalvoice.TranslationRetention
import com.example.core.universalvoice.UniversalVoiceLanguages
import com.example.core.universalvoice.UniversalVoiceMode
import com.example.core.universalvoice.UniversalVoiceScenario
import com.example.core.universalvoice.UniversalVoiceStatus
import com.example.core.universalvoice.VoiceProfile
import com.example.ui.LipiStudioViewModel
import kotlin.math.roundToInt

/**
 * Lightweight, theme-aware Live Translation Overlay & draggable Floating Bubble (🌍 S).
 * Runs inside the app window without requiring invasive SYSTEM_ALERT_WINDOW permissions.
 */
@Composable
fun BoxScope.UniversalVoiceFloatingHost(
    viewModel: LipiStudioViewModel,
    onOpenSettingsTab: () -> Unit,
    onOpenCameraOcrTab: () -> Unit
) {
    val context = LocalContext.current
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val uvState by viewModel.universalVoiceState.collectAsStateWithLifecycle()
    val kbState by viewModel.keyboardUiState.collectAsStateWithLifecycle()
    var showFullDialog by remember { mutableStateOf(false) }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.universalVoiceEngine.beginExplicitListening(
                hostPackageName = kbState.hostPackageName,
                isPasswordProtected = kbState.isPasswordProtected,
                hasMicPermission = true
            )
        }
    }

    // 1. Live Subtitle Overlay (when enabled and active or showing latest translated turn)
    AnimatedVisibility(
        visible = prefs.uvSubtitleEnabled &&
            (uvState.status == UniversalVoiceStatus.TRANSLATING ||
                uvState.status == UniversalVoiceStatus.PAUSED ||
                uvState.isSessionActive ||
                uvState.isMicActive) &&
            (uvState.lastOriginalText.isNotBlank() || uvState.lastTranslatedText.isNotBlank()),
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = 12.dp, start = 16.dp, end = 16.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
            tonalElevation = 6.dp,
            shadowElevation = 6.dp,
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .testTag("uv_live_subtitle_overlay")
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${uvState.detectedSourceLanguage.flag} ${uvState.activeSpeakerLabel} • ${uvState.detectedSourceLanguage.displayName}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                    IconButton(onClick = { viewModel.updatePrefs { it.copy(uvSubtitleEnabled = false) } }) {
                        Icon(Icons.Default.Close, contentDescription = "Hide Subtitle Overlay", modifier = Modifier.size(18.dp))
                    }
                }
                Text(
                    text = uvState.lastOriginalText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val targetLang = if (uvState.activeDirection == ConversationDirection.USER_TO_OTHER) {
                    uvState.otherLanguage
                } else uvState.preferredLanguage
                CompositionLocalProvider(
                    LocalLayoutDirection provides if (targetLang.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
                ) {
                    Text(
                        text = "${targetLang.flag} ${uvState.lastTranslatedText}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }

    // 2. Draggable Floating Translation Bubble (🌍 S)
    if (prefs.uvFloatingBubbleEnabled) {
        var offsetX by remember { mutableFloatStateOf(0f) }
        var offsetY by remember { mutableFloatStateOf(0f) }
        val maxOffsetX = with(androidx.compose.ui.platform.LocalDensity.current) { 320.dp.toPx() }
        val maxOffsetY = with(androidx.compose.ui.platform.LocalDensity.current) { 340.dp.toPx() }

        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 12.dp)
                .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
                .pointerInput(maxOffsetX, maxOffsetY) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        offsetX = (offsetX + dragAmount.x).coerceIn(-maxOffsetX, 0f)
                        offsetY = (offsetY + dragAmount.y).coerceIn(-maxOffsetY, maxOffsetY)
                    }
                },
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AnimatedVisibility(visible = uvState.floatingBubbleExpanded) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shadowElevation = 8.dp,
                    modifier = Modifier.testTag("uv_bubble_menu")
                ) {
                    Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "${uvState.status.badgeDot} Sayan Universal Voice",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            IconButton(onClick = {
                                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                if (granted) {
                                    viewModel.universalVoiceEngine.beginExplicitListening(
                                        hostPackageName = kbState.hostPackageName,
                                        isPasswordProtected = kbState.isPasswordProtected,
                                        hasMicPermission = true
                                    )
                                } else {
                                    micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            }) {
                                Icon(Icons.Default.Mic, contentDescription = "Listen")
                            }
                            IconButton(onClick = { showFullDialog = true }) {
                                Icon(Icons.Default.Translate, contentDescription = "Translate")
                            }
                            IconButton(onClick = { viewModel.updatePrefs { it.copy(uvSubtitleEnabled = !it.uvSubtitleEnabled) } }) {
                                Icon(Icons.Default.Subtitles, contentDescription = "Subtitle")
                            }
                            IconButton(onClick = {
                                val nextDir = if (uvState.activeDirection == ConversationDirection.USER_TO_OTHER) {
                                    ConversationDirection.OTHER_TO_USER
                                } else ConversationDirection.USER_TO_OTHER
                                viewModel.universalVoiceEngine.setDirection(nextDir)
                            }) {
                                Icon(Icons.Default.SwapHoriz, contentDescription = "Two-Way")
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            IconButton(onClick = { showFullDialog = true }) {
                                Icon(Icons.Default.Language, contentDescription = "Language")
                            }
                            IconButton(onClick = {
                                viewModel.universalVoiceEngine.setBubbleExpanded(false)
                                onOpenSettingsTab()
                            }) {
                                Icon(Icons.Default.Settings, contentDescription = "Settings")
                            }
                            IconButton(onClick = { viewModel.universalVoiceEngine.stopSession() }) {
                                Icon(Icons.Default.Stop, contentDescription = "Stop")
                            }
                            IconButton(onClick = { viewModel.toggleFloatingTranslateBubble(false) }) {
                                Icon(Icons.Default.Close, contentDescription = "Dismiss Bubble")
                            }
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .size(54.dp)
                    .shadow(8.dp, CircleShape)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
                    .clickable {
                        viewModel.universalVoiceEngine.setBubbleExpanded(!uvState.floatingBubbleExpanded)
                    }
                    .testTag("uv_floating_bubble"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "🌍S",
                    color = MaterialTheme.colorScheme.onPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }

    if (showFullDialog) {
        UniversalVoiceHomeDialog(
            viewModel = viewModel,
            onDismiss = { showFullDialog = false },
            onOpenCameraOcrTab = {
                showFullDialog = false
                onOpenCameraOcrTab()
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UniversalVoiceHomeDialog(
    viewModel: LipiStudioViewModel,
    onDismiss: () -> Unit,
    onOpenCameraOcrTab: () -> Unit
) {
    val context = LocalContext.current
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val uvState by viewModel.universalVoiceState.collectAsStateWithLifecycle()
    val kbState by viewModel.keyboardUiState.collectAsStateWithLifecycle()
    var inputDraft by remember { mutableStateOf("") }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.universalVoiceEngine.beginExplicitListening(
                hostPackageName = kbState.hostPackageName,
                isPasswordProtected = kbState.isPasswordProtected,
                hasMicPermission = true
            )
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 580.dp)
                .heightIn(max = 640.dp)
        ) {
            Column(
                modifier = Modifier
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("🌍 Sayan Universal Voice", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                Text(
                    "${uvState.status.badgeDot} ${uvState.status.label}  •  ${uvState.capability.level.badge}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )

                Text(
                    "Choose Voice Mode",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("uv_dialog_mode_selector"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    UniversalVoiceScenario.primaryModes.forEach { scenario ->
                        FilterChip(
                            selected = uvState.scenario == scenario ||
                                (scenario == UniversalVoiceScenario.MOVIE && uvState.scenario == UniversalVoiceScenario.MOVIE_VIDEO),
                            onClick = {
                                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                viewModel.selectUvScenario(scenario, granted)
                            },
                            label = { Text("${scenario.emoji} ${scenario.label}") },
                            modifier = Modifier.testTag("uv_dialog_scenario_${scenario.name.lowercase()}")
                        )
                    }
                }

                // AUTO / MANUAL Mode Toggle
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    UniversalVoiceMode.entries.forEach { m ->
                        FilterChip(
                            selected = uvState.mode == m,
                            onClick = { viewModel.setUniversalVoiceMode(m) },
                            label = { Text(m.label, fontWeight = FontWeight.Bold) },
                            modifier = Modifier.testTag("uv_dialog_mode_${m.name.lowercase()}")
                        )
                    }
                    Text(
                        text = if (uvState.mode == UniversalVoiceMode.AUTO) "Continuous turns" else "Step-by-step control",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Honest Platform / DRM Capability Card (always visible for Movie/Drama/Video/Meeting/etc.)
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("uv_dialog_capability_card")
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(uvState.capability.headline, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                        Text(uvState.capability.detail, style = MaterialTheme.typography.bodySmall)
                        Text(uvState.capability.recommendedAlternative, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }

                // Movie / Drama / Video Output Mode Controls
                if (uvState.scenario.isMediaScenario()) {
                    Text("${uvState.scenario.emoji} ${uvState.scenario.label} Output", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        MovieOutputMode.entries.forEach { mode ->
                            FilterChip(
                                selected = prefs.uvMovieOutputMode == mode,
                                onClick = { viewModel.setUvMovieOutputMode(mode) },
                                label = { Text(mode.label) }
                            )
                        }
                    }
                }

                // Meeting Speaker & Notes Controls
                if (uvState.scenario == UniversalVoiceScenario.MEETING) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { viewModel.universalVoiceEngine.rotateNextSpeaker() },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Speaker: ${uvState.activeSpeakerLabel}")
                        }
                        OutlinedButton(
                            onClick = { viewModel.universalVoiceEngine.generateMeetingSummaryNow() },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("uv_dialog_summary_btn")
                        ) {
                            Text("AI Summary")
                        }
                    }
                    OutlinedTextField(
                        value = uvState.meetingNotes,
                        onValueChange = { viewModel.universalVoiceEngine.updateMeetingNotes(it) },
                        label = { Text("Live Meeting Notes (saved with summary)") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("uv_dialog_meeting_notes")
                    )
                }

                Text("Preferred Language", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    UniversalVoiceLanguages.all.forEach { lang ->
                        FilterChip(
                            selected = prefs.uvPreferredLanguageCode == lang.code,
                            onClick = { viewModel.setUvPreferredLanguage(lang.code) },
                            label = { Text("${lang.flag} ${lang.nativeName}") }
                        )
                    }
                }

                OutlinedTextField(
                    value = inputDraft,
                    onValueChange = { inputDraft = it },
                    label = { Text("Speak, paste dialogue, or type phrase to translate") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("uv_dialog_input")
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    when {
                        uvState.isMicActive || uvState.isAutoLoopActive || uvState.status == UniversalVoiceStatus.TRANSLATING -> {
                            Button(
                                onClick = { viewModel.universalVoiceEngine.stopSession(generateSummaryIfMeeting = false) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("uv_dialog_stop_btn")
                            ) {
                                Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Stop")
                            }
                        }
                        uvState.isPaused -> {
                            Button(
                                onClick = {
                                    val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                    if (granted) {
                                        viewModel.universalVoiceEngine.resumeSession(
                                            hostPackageName = kbState.hostPackageName,
                                            isPasswordProtected = kbState.isPasswordProtected,
                                            hasMicPermission = true
                                        )
                                    } else {
                                        micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("uv_dialog_resume_btn")
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Resume")
                            }
                        }
                        else -> {
                            Button(
                                onClick = {
                                    val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                    if (granted) {
                                        viewModel.universalVoiceEngine.beginExplicitListening(
                                            hostPackageName = kbState.hostPackageName,
                                            isPasswordProtected = kbState.isPasswordProtected,
                                            hasMicPermission = true
                                        )
                                    } else {
                                        micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("uv_dialog_start_btn")
                            ) {
                                Icon(Icons.Default.Mic, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    when {
                                        uvState.scenario == UniversalVoiceScenario.MEETING -> "Start Meeting"
                                        uvState.mode == UniversalVoiceMode.AUTO -> "Start Auto"
                                        else -> "Start"
                                    }
                                )
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            viewModel.universalVoiceEngine.translateUtterance(
                                rawText = inputDraft,
                                speakResult = true,
                                isPasswordProtected = kbState.isPasswordProtected
                            )
                            inputDraft = ""
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("uv_dialog_translate_btn")
                    ) {
                        Icon(Icons.Default.Translate, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Translate")
                    }
                }

                // Session Management Controls: Pause, Clear, End Session / End Meeting
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    if (uvState.isMicActive || uvState.isAutoLoopActive) {
                        OutlinedButton(
                            onClick = { viewModel.universalVoiceEngine.pauseSession() },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("uv_dialog_pause_btn")
                        ) {
                            Icon(Icons.Default.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Pause")
                        }
                    }
                    OutlinedButton(
                        onClick = { viewModel.universalVoiceEngine.clearTranscript() },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("uv_dialog_clear_btn")
                    ) {
                        Text("Clear")
                    }
                    OutlinedButton(
                        onClick = { viewModel.universalVoiceEngine.endSession(generateSummaryIfMeeting = true) },
                        modifier = Modifier
                            .weight(1.1f)
                            .testTag("uv_dialog_end_btn")
                    ) {
                        Text(if (uvState.scenario == UniversalVoiceScenario.MEETING) "End Meeting" else "End Session")
                    }
                }
                if (uvState.isMicActive || uvState.isAutoLoopActive || uvState.isTranslatingChunk || uvState.isGeneratingSummary) {
                    Button(
                        onClick = { viewModel.universalVoiceEngine.emergencyStopAll() },
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("uv_dialog_emergency_stop_btn")
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Emergency Stop (Mic + Speech)")
                    }
                }

                if (uvState.isTranslatingChunk || uvState.isGeneratingSummary) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                uvState.errorMessage?.let { err ->
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("uv_dialog_error_banner")
                    ) {
                        Text(
                            text = err,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
                if (uvState.lastTranslatedText.isNotBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                "${uvState.detectedSourceLanguage.flag} ${uvState.activeSpeakerLabel}: ${uvState.lastOriginalText}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Spacer(Modifier.height(4.dp))
                            val previewTarget = if (uvState.activeDirection == ConversationDirection.USER_TO_OTHER) {
                                uvState.otherLanguage
                            } else uvState.preferredLanguage
                            CompositionLocalProvider(
                                LocalLayoutDirection provides if (previewTarget.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
                            ) {
                                Text(
                                    text = "${previewTarget.flag} ${uvState.lastTranslatedText}",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
                if (uvState.segments.isNotEmpty()) {
                    Text("Live Transcript (${uvState.segments.size})", style = MaterialTheme.typography.labelLarge)
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            uvState.segments.takeLast(5).forEach { seg ->
                                Text(
                                    text = "${seg.speakerLabel}: ${seg.translatedText}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
                uvState.latestSessionSummary?.let { summary ->
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("uv_dialog_meeting_summary_card")
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "${summary.scenario.emoji} ${summary.scenario.label} Summary (${summary.durationSec}s)",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold
                                )
                                IconButton(onClick = { viewModel.universalVoiceEngine.deleteSessionHistory(summary.id) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete summary", modifier = Modifier.size(18.dp))
                                }
                            }
                            Text(summary.summary, style = MaterialTheme.typography.bodySmall)
                            if (summary.keyPoints.isNotEmpty()) {
                                Text("Key Points:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                summary.keyPoints.forEach { kp ->
                                    Text("• $kp", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            if (summary.actionItems.isNotEmpty()) {
                                Text("Action Items:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                summary.actionItems.forEach { item ->
                                    Text("• $item", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
                if (uvState.savedSessionHistory.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("uv_dialog_history_card")
                    ) {
                        Column(
                            modifier = Modifier
                                .padding(10.dp)
                                .heightIn(max = 160.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "Session History (${uvState.savedSessionHistory.size})",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold
                                )
                                OutlinedButton(
                                    onClick = { viewModel.universalVoiceEngine.deleteSessionHistory(null) },
                                    modifier = Modifier.testTag("uv_dialog_history_clear_btn")
                                ) {
                                    Text("Clear All", fontSize = 11.sp)
                                }
                            }
                            uvState.savedSessionHistory.forEach { rec ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            "${rec.scenario.emoji} ${rec.scenario.label} • ${rec.durationSec}s",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            rec.transcriptPreview.ifBlank { rec.summary },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    IconButton(onClick = { viewModel.universalVoiceEngine.deleteSessionHistory(rec.id) }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Delete history item", modifier = Modifier.size(16.dp))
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

/**
 * Reusable Settings & Privacy configuration card embedded in CustomizePrivacyScreen & AI Lab.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UniversalVoiceSettingsCard(
    viewModel: LipiStudioViewModel,
    modifier: Modifier = Modifier
) {
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val uvState by viewModel.universalVoiceState.collectAsStateWithLifecycle()
    val myLangs = remember(prefs.uvMyLanguagesCsv) {
        prefs.uvMyLanguagesCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("🌍 Sayan Universal Voice & Privacy", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                "No silent/always-on microphone capture. Raw audio is never stored. Sensitive fields are strictly blocked.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Floating Translation Bubble (🌍 S)", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = prefs.uvFloatingBubbleEnabled,
                    onCheckedChange = { viewModel.toggleFloatingTranslateBubble(it) },
                    modifier = Modifier.testTag("uv_settings_bubble_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Live Subtitle Overlay", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = prefs.uvSubtitleEnabled,
                    onCheckedChange = { v -> viewModel.updatePrefs { it.copy(uvSubtitleEnabled = v) } }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Two-Way Translation", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = prefs.uvTwoWayEnabled,
                    onCheckedChange = { v -> viewModel.updatePrefs { it.copy(uvTwoWayEnabled = v) } }
                )
            }

            Text("My Languages (⭐ Preferred: ${UniversalVoiceLanguages.byCode(prefs.uvPreferredLanguageCode).nativeName})", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                UniversalVoiceLanguages.all.forEach { lang ->
                    FilterChip(
                        selected = lang.code in myLangs,
                        onClick = { viewModel.toggleUvMyLanguage(lang.code) },
                        label = { Text("${lang.flag} ${lang.displayName}") }
                    )
                }
            }

            Text("Translation Voice Profile", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                VoiceProfile.entries.forEach { profile ->
                    FilterChip(
                        selected = prefs.uvVoiceProfile == profile,
                        onClick = { viewModel.setUvVoiceProfile(profile) },
                        label = { Text(profile.label) }
                    )
                }
            }

            Text("Voice Speed", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0.8f, 1.0f, 1.2f, 1.5f).forEach { speed ->
                    FilterChip(
                        selected = kotlin.math.abs(prefs.uvVoiceSpeed - speed) < 0.05f,
                        onClick = { viewModel.setUvVoiceSpeed(speed) },
                        label = { Text("${speed}x") }
                    )
                }
            }

            Text("Movie / Video Output", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                MovieOutputMode.entries.forEach { mode ->
                    FilterChip(
                        selected = prefs.uvMovieOutputMode == mode,
                        onClick = { viewModel.setUvMovieOutputMode(mode) },
                        label = { Text(mode.label) }
                    )
                }
            }

            Text("Translation History Retention", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TranslationRetention.entries.forEach { ret ->
                    FilterChip(
                        selected = prefs.uvHistoryRetention == ret,
                        onClick = { viewModel.setUvHistoryRetention(ret) },
                        label = { Text(ret.label) }
                    )
                }
            }

            if (uvState.savedSessionHistory.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("uv_settings_history_card")
                ) {
                    Column(
                        modifier = Modifier
                            .padding(10.dp)
                            .heightIn(max = 180.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Encrypted Sessions (${uvState.savedSessionHistory.size})", style = MaterialTheme.typography.labelLarge)
                            OutlinedButton(onClick = { viewModel.universalVoiceEngine.deleteSessionHistory(null) }) {
                                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Clear All")
                            }
                        }
                        uvState.savedSessionHistory.forEach { rec ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "${rec.scenario.emoji} ${rec.scenario.label}: ${rec.transcriptPreview.ifBlank { rec.summary }}",
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(onClick = { viewModel.universalVoiceEngine.deleteSessionHistory(rec.id) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete session", modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
