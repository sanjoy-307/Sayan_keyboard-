package com.example.ime

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.universalvoice.AudioCaptureCapability
import com.example.core.universalvoice.ConversationDirection
import com.example.core.universalvoice.MovieOutputMode
import com.example.core.universalvoice.UniversalVoiceEngine
import com.example.core.universalvoice.UniversalVoiceLanguages
import com.example.core.universalvoice.UniversalVoiceMode
import com.example.core.universalvoice.UniversalVoiceScenario
import com.example.core.universalvoice.UniversalVoiceStatus
import com.example.core.universalvoice.UniversalVoiceUiState
import com.example.core.universalvoice.VoiceProfile
import com.example.data.local.KeyboardPreferences

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UniversalVoiceImePanel(
    uvState: UniversalVoiceUiState,
    preferences: KeyboardPreferences,
    palette: KeyboardPalette,
    controller: KeyboardController,
    engine: UniversalVoiceEngine,
    hasMicPermission: Boolean,
    onRequestMicStart: (insertIntoField: Boolean) -> Unit,
    onGrantMicPermission: () -> Unit = {},
    onUpdatePrefs: ((KeyboardPreferences) -> KeyboardPreferences) -> Unit,
    onClose: () -> Unit,
    onFeedback: () -> Unit
) {
    val myLangCodes = remember(preferences.uvMyLanguagesCsv) {
        preferences.uvMyLanguagesCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            .ifEmpty { listOf("bn", "en", "hi", "ar", "ja") }
    }
    var quickInput by remember { mutableStateOf("") }
    val chipColors = FilterChipDefaults.filterChipColors(
        containerColor = palette.keyBg,
        labelColor = palette.textPrimary,
        selectedContainerColor = palette.accent,
        selectedLabelColor = palette.onAccent
    )
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = palette.textPrimary,
        unfocusedTextColor = palette.textPrimary,
        focusedBorderColor = palette.accent,
        unfocusedBorderColor = palette.textMuted.copy(alpha = 0.55f),
        cursorColor = palette.accent,
        focusedContainerColor = palette.keyBg,
        unfocusedContainerColor = palette.keyBg
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 310.dp)
            .verticalScroll(rememberScrollState())
            .clip(RoundedCornerShape(14.dp))
            .background(palette.specialKeyBg.copy(alpha = 0.96f))
            .padding(8.dp)
            .testTag("uv_ime_panel"),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Header + Status Badge + Close
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Text(
                    text = "🌍 Sayan Universal Voice",
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(palette.keyBg)
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                        .testTag("uv_status_badge")
                ) {
                    Text(
                        text = buildString {
                            append(uvState.status.badgeDot)
                            append(' ')
                            append(uvState.status.label)
                            if (uvState.isAutoLoopActive && (uvState.isMicActive || uvState.isTranslatingChunk || uvState.status == UniversalVoiceStatus.TRANSLATING)) {
                                append(" • AUTO ACTIVE")
                            }
                        },
                        color = palette.textPrimary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            IconButton(
                onClick = {
                    onFeedback()
                    onClose()
                },
                modifier = Modifier.testTag("uv_close_btn")
            ) {
                Icon(Icons.Default.Close, contentDescription = "Close Universal Voice", tint = palette.textPrimary, modifier = Modifier.size(18.dp))
            }
        }

        if (!hasMicPermission) {
            Surface(
                color = palette.keyBg,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, palette.accent.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
                    .testTag("uv_mic_permission_banner")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Microphone access needed for live Voice, Movie & Meeting modes.",
                        color = palette.textPrimary,
                        fontSize = 10.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            onFeedback()
                            onGrantMicPermission()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("uv_grant_mic_btn")
                    ) {
                        Text("Grant Mic", color = palette.onAccent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Choose Voice Mode — ALWAYS visible in BOTH AUTO and MANUAL!
        Text("Choose Voice Mode", color = palette.textMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            UniversalVoiceScenario.primaryModes.forEach { scenario ->
                FilterChip(
                    selected = uvState.scenario == scenario ||
                        (scenario == UniversalVoiceScenario.MOVIE && uvState.scenario == UniversalVoiceScenario.MOVIE_VIDEO),
                    onClick = {
                        onFeedback()
                        engine.selectScenario(
                            scenario = scenario,
                            hostPackageName = controller.state.value.hostPackageName,
                            isPasswordProtected = controller.state.value.isPasswordProtected,
                            hasMicPermission = hasMicPermission
                        )
                    },
                    colors = chipColors,
                    label = { Text("${scenario.emoji} ${scenario.label}", fontSize = 11.sp) },
                    modifier = Modifier.testTag("uv_scenario_${scenario.name.lowercase()}")
                )
            }
        }

        // AUTO / MANUAL Segmented Row + Capability Badge
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            UniversalVoiceMode.entries.forEach { mode ->
                FilterChip(
                    selected = uvState.mode == mode,
                    onClick = {
                        onFeedback()
                        engine.setMode(mode)
                        onUpdatePrefs { it.copy(universalVoiceMode = mode) }
                    },
                    colors = chipColors,
                    label = { Text(mode.label, fontSize = 11.sp, fontWeight = FontWeight.Bold) },
                    modifier = Modifier.testTag("uv_mode_${mode.name.lowercase()}")
                )
            }
            Spacer(Modifier.weight(1f))
            val capBorderColor = when (uvState.capability.level) {
                AudioCaptureCapability.DIRECT_AVAILABLE -> palette.accent
                AudioCaptureCapability.ALTERNATIVE_MODE -> palette.textMuted
                AudioCaptureCapability.HOST_RESTRICTED -> palette.textPrimary
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .border(1.dp, capBorderColor.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                    .background(palette.keyBg)
                    .padding(horizontal = 6.dp, vertical = 3.dp)
            ) {
                Text(
                    text = when (uvState.capability.level) {
                        AudioCaptureCapability.DIRECT_AVAILABLE -> "🟢 Direct"
                        AudioCaptureCapability.ALTERNATIVE_MODE -> "🟡 Alt Mode"
                        AudioCaptureCapability.HOST_RESTRICTED -> "🔴 Restricted"
                    },
                    color = palette.textPrimary,
                    fontSize = 10.sp,
                    maxLines = 1
                )
            }
        }

        val isAutoMode = uvState.mode == UniversalVoiceMode.AUTO

        if (isAutoMode) {
            // AUTO MODE: Compact status + live language pair/swap + Movie output controls so users never get stuck with hidden language state
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(palette.keyBg)
                    .padding(horizontal = 8.dp, vertical = 5.dp)
                    .testTag("uv_auto_minimal_bar"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = uvState.capability.level.badge,
                    color = palette.accent,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${uvState.preferredLanguage.flag} ${uvState.preferredLanguage.displayName} ↔ ${uvState.otherLanguage.flag} ${uvState.otherLanguage.displayName} • ${uvState.statusMessage}",
                    color = palette.textPrimary,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val fromLang = if (uvState.activeDirection == ConversationDirection.USER_TO_OTHER) uvState.preferredLanguage else uvState.otherLanguage
                val toLang = if (uvState.activeDirection == ConversationDirection.USER_TO_OTHER) uvState.otherLanguage else uvState.preferredLanguage
                FilterChip(
                    selected = false,
                    onClick = {
                        onFeedback()
                        val nextDir = if (uvState.activeDirection == ConversationDirection.USER_TO_OTHER) {
                            ConversationDirection.OTHER_TO_USER
                        } else {
                            ConversationDirection.USER_TO_OTHER
                        }
                        engine.setDirection(nextDir)
                    },
                    colors = chipColors,
                    label = { Text("⇄ ${fromLang.flag}→${toLang.flag}", fontSize = 10.sp, fontWeight = FontWeight.SemiBold) },
                    modifier = Modifier.testTag("uv_auto_swap_btn")
                )
                myLangCodes.forEach { code ->
                    val lang = UniversalVoiceLanguages.byCode(code)
                    FilterChip(
                        selected = preferences.uvPreferredLanguageCode == lang.code,
                        onClick = {
                            onFeedback()
                            onUpdatePrefs { it.withPreferredLanguage(lang.code) }
                        },
                        colors = chipColors,
                        label = { Text("${lang.flag} ${lang.displayName}", fontSize = 10.sp) },
                        modifier = Modifier.testTag("uv_auto_pref_lang_${lang.code}")
                    )
                }
            }
            if (uvState.scenario.isMediaScenario()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    MovieOutputMode.entries.forEach { out ->
                        FilterChip(
                            selected = preferences.uvMovieOutputMode == out,
                            onClick = { onUpdatePrefs { it.copy(uvMovieOutputMode = out) } },
                            colors = chipColors,
                            label = { Text(out.label, fontSize = 10.sp) }
                        )
                    }
                }
            }
        } else {
            // MANUAL MODE: Full step-by-step control cockpit inside Sayan Keyboard
            Surface(
                color = palette.keyBg,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("uv_manual_full_cockpit")
            ) {
                Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(uvState.capability.level.badge, color = palette.accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    Text(uvState.capability.headline, color = palette.textPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Text(uvState.capability.recommendedAlternative, color = palette.textMuted, fontSize = 10.sp)
                }
            }

            if (uvState.scenario.isMediaScenario()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    MovieOutputMode.entries.forEach { out ->
                        FilterChip(
                            selected = preferences.uvMovieOutputMode == out,
                            onClick = { onUpdatePrefs { it.copy(uvMovieOutputMode = out) } },
                            colors = chipColors,
                            label = { Text(out.label, fontSize = 10.sp) }
                        )
                    }
                }
            }

            if (uvState.scenario == UniversalVoiceScenario.MEETING) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = { engine.rotateNextSpeaker() },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Text("Speaker: ${uvState.activeSpeakerLabel}", color = palette.textPrimary, fontSize = 10.sp)
                        }
                        OutlinedButton(
                            onClick = { engine.generateMeetingSummaryNow() },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Text("AI Summary", color = palette.accent, fontSize = 10.sp)
                        }
                    }
                    OutlinedTextField(
                        value = uvState.meetingNotes,
                        onValueChange = { engine.updateMeetingNotes(it) },
                        placeholder = { Text("Meeting notes (saved with summary)…", color = palette.textMuted, fontSize = 10.sp) },
                        maxLines = 2,
                        colors = fieldColors,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("uv_meeting_notes_input")
                    )
                }
            }

            Text("My Preferred Language", color = palette.textMuted, fontSize = 10.sp, fontWeight = FontWeight.Medium)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                myLangCodes.forEach { code ->
                    val lang = UniversalVoiceLanguages.byCode(code)
                    FilterChip(
                        selected = preferences.uvPreferredLanguageCode == lang.code,
                        onClick = {
                            onFeedback()
                            onUpdatePrefs { it.withPreferredLanguage(lang.code) }
                        },
                        colors = chipColors,
                        label = { Text("${lang.flag} ${lang.nativeName}", fontSize = 11.sp) },
                        modifier = Modifier.testTag("uv_pref_lang_${lang.code}")
                    )
                }
            }

            Text("Target / Partner Language", color = palette.textMuted, fontSize = 10.sp, fontWeight = FontWeight.Medium)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                UniversalVoiceLanguages.all.forEach { lang ->
                    FilterChip(
                        selected = preferences.uvOtherLanguageCode == lang.code,
                        onClick = {
                            onFeedback()
                            onUpdatePrefs {
                                val nextPref = if (it.uvPreferredLanguageCode == lang.code) it.uvOtherLanguageCode else it.uvPreferredLanguageCode
                                it.copy(uvPreferredLanguageCode = nextPref, uvOtherLanguageCode = lang.code)
                            }
                        },
                        colors = chipColors,
                        label = { Text("${lang.flag} ${lang.displayName}", fontSize = 11.sp) },
                        modifier = Modifier.testTag("uv_other_lang_${lang.code}")
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FilterChip(
                    selected = preferences.uvAutoDetectLanguage,
                    onClick = { onUpdatePrefs { it.copy(uvAutoDetectLanguage = !it.uvAutoDetectLanguage) } },
                    colors = chipColors,
                    label = { Text("Auto Detect", fontSize = 10.sp) }
                )
                FilterChip(
                    selected = preferences.uvTwoWayEnabled,
                    onClick = { onUpdatePrefs { it.copy(uvTwoWayEnabled = !it.uvTwoWayEnabled) } },
                    colors = chipColors,
                    label = { Text("Two-Way", fontSize = 10.sp) }
                )
                FilterChip(
                    selected = preferences.uvSubtitleEnabled,
                    onClick = { onUpdatePrefs { it.copy(uvSubtitleEnabled = !it.uvSubtitleEnabled) } },
                    colors = chipColors,
                    label = { Text("Subtitle", fontSize = 10.sp) }
                )
                FilterChip(
                    selected = preferences.uvFloatingBubbleEnabled,
                    onClick = { onUpdatePrefs { it.copy(uvFloatingBubbleEnabled = !it.uvFloatingBubbleEnabled) } },
                    colors = chipColors,
                    label = { Text("Bubble", fontSize = 10.sp) }
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                VoiceProfile.entries.forEach { profile ->
                    FilterChip(
                        selected = preferences.uvVoiceProfile == profile,
                        onClick = { onUpdatePrefs { it.copy(uvVoiceProfile = profile) } },
                        colors = chipColors,
                        label = { Text(profile.label, fontSize = 10.sp) }
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Speed:", color = palette.textMuted, fontSize = 10.sp)
                listOf(0.8f, 1.0f, 1.2f, 1.5f).forEach { speed ->
                    FilterChip(
                        selected = kotlin.math.abs(preferences.uvVoiceSpeed - speed) < 0.05f,
                        onClick = { onUpdatePrefs { it.copy(uvVoiceSpeed = speed) } },
                        colors = chipColors,
                        label = { Text("${speed}x", fontSize = 10.sp) }
                    )
                }
            }

            // Two-way direction bar (Manual cockpit)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val fromLang = if (uvState.activeDirection == ConversationDirection.USER_TO_OTHER) uvState.preferredLanguage else uvState.otherLanguage
                val toLang = if (uvState.activeDirection == ConversationDirection.USER_TO_OTHER) uvState.otherLanguage else uvState.preferredLanguage
                OutlinedButton(
                    onClick = {
                        onFeedback()
                        val nextDir = if (uvState.activeDirection == ConversationDirection.USER_TO_OTHER) {
                            ConversationDirection.OTHER_TO_USER
                        } else {
                            ConversationDirection.USER_TO_OTHER
                        }
                        engine.setDirection(nextDir)
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("uv_swap_direction_btn")
                ) {
                    Icon(Icons.Default.SwapHoriz, contentDescription = "Swap direction", tint = palette.accent, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("${fromLang.flag} ${fromLang.displayName} → ${toLang.flag} ${toLang.displayName}", color = palette.textPrimary, fontSize = 11.sp)
                }
            }
        }

        // Primary Explicit Controls (never silent/always-on)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (uvState.isMicActive || uvState.isAutoLoopActive || uvState.status == UniversalVoiceStatus.TRANSLATING) {
                Button(
                    onClick = {
                        onFeedback()
                        engine.stopSession(generateSummaryIfMeeting = false)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("uv_stop_btn")
                ) {
                    Icon(Icons.Default.Stop, contentDescription = "Stop", tint = palette.onAccent, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Stop", color = palette.onAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            } else if (uvState.isPaused) {
                Button(
                    onClick = {
                        onFeedback()
                        engine.resumeSession(
                            hostPackageName = controller.state.value.hostPackageName,
                            isPasswordProtected = controller.state.value.isPasswordProtected,
                            hasMicPermission = hasMicPermission,
                            hostEpoch = controller.currentHostAttachEpoch()
                        )
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("uv_resume_btn")
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = "Resume", tint = palette.onAccent, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Resume", color = palette.onAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            } else {
                Button(
                    onClick = {
                        onFeedback()
                        onRequestMicStart(false)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("uv_listen_btn")
                ) {
                    Icon(Icons.Default.Mic, contentDescription = "Start listening", tint = palette.onAccent, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = when {
                            uvState.scenario == UniversalVoiceScenario.MEETING -> "Start Meeting"
                            isAutoMode -> "Start Auto"
                            else -> "Start Manual"
                        },
                        color = palette.onAccent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            if (!controller.state.value.isPasswordProtected) {
                OutlinedButton(
                    onClick = {
                        onFeedback()
                        onRequestMicStart(true)
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier
                        .weight(1.2f)
                        .testTag("uv_speak_insert_btn")
                ) {
                    Icon(Icons.Default.GraphicEq, contentDescription = "Speak Translate Insert", tint = palette.accent, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Speak → Insert", color = palette.textPrimary, fontSize = 10.sp, maxLines = 1)
                }
            }
        }

        // Secondary Session Controls: Pause, Clear, End Session, Emergency Stop
        if (uvState.isSessionActive || uvState.isMicActive || uvState.isPaused || uvState.segments.isNotEmpty() || uvState.lastTranslatedText.isNotBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (uvState.isMicActive || uvState.isAutoLoopActive) {
                    OutlinedButton(
                        onClick = {
                            onFeedback()
                            engine.pauseSession()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("uv_pause_btn")
                    ) {
                        Icon(Icons.Default.Pause, contentDescription = "Pause", tint = palette.textPrimary, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(3.dp))
                        Text("Pause", color = palette.textPrimary, fontSize = 10.sp)
                    }
                }
                if (!isAutoMode) {
                    OutlinedButton(
                        onClick = {
                            onFeedback()
                            engine.clearTranscript()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("uv_clear_btn")
                    ) {
                        Text("Clear", color = palette.textPrimary, fontSize = 10.sp)
                    }
                }
                OutlinedButton(
                    onClick = {
                        onFeedback()
                        engine.endSession(generateSummaryIfMeeting = true)
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier
                        .weight(1.1f)
                        .minimumInteractiveComponentSize()
                        .testTag("uv_end_session_btn")
                ) {
                    Text("End Session", color = palette.accent, fontSize = 10.sp, maxLines = 1)
                }
            }
            if (uvState.isMicActive || uvState.isAutoLoopActive || uvState.isTranslatingChunk || uvState.isGeneratingSummary) {
                Button(
                    onClick = {
                        onFeedback()
                        engine.emergencyStopAll()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = androidx.compose.ui.graphics.Color(0xFFDC2626)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("uv_emergency_stop_btn")
                ) {
                    Icon(Icons.Default.Stop, contentDescription = "Emergency Stop", tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Emergency Stop (Mic + Speech)", color = androidx.compose.ui.graphics.Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Typed / Subtitle Quick Translate Bar (Manual cockpit only)
        if (!isAutoMode) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = quickInput,
                    onValueChange = { quickInput = it },
                    placeholder = { Text("Type text or translate draft…", color = palette.textMuted, fontSize = 11.sp) },
                    singleLine = true,
                    colors = fieldColors,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("uv_quick_input")
                )
                Button(
                    onClick = {
                        onFeedback()
                        val text = quickInput.trim().ifBlank { controller.currentDraftText() }
                        engine.translateUtterance(
                            rawText = text,
                            speakResult = true,
                            isPasswordProtected = controller.state.value.isPasswordProtected,
                            insertIntoField = false,
                            hostEpoch = controller.currentHostAttachEpoch()
                        )
                        quickInput = ""
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("uv_translate_btn")
                ) {
                    Icon(Icons.Default.Translate, contentDescription = "Translate", tint = palette.onAccent, modifier = Modifier.size(16.dp))
                }
            }
        }

        if (uvState.isTranslatingChunk || uvState.isGeneratingSummary) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = palette.accent)
        }

        uvState.errorMessage?.let { err ->
            Surface(
                color = palette.keyBg,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, palette.accent.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                    .testTag("uv_error_banner")
            ) {
                Text(
                    text = err,
                    color = palette.accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                )
            }
        }

        // Live Subtitle Preview inside IME
        if (uvState.subtitleEnabled && (uvState.lastOriginalText.isNotBlank() || uvState.lastTranslatedText.isNotBlank())) {
            Surface(
                color = palette.keyBg,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = "${uvState.detectedSourceLanguage.flag} ${uvState.activeSpeakerLabel}: ${uvState.lastOriginalText}",
                        color = palette.textMuted,
                        fontSize = 10.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val targetRtl = uvState.activeTargetLanguage.isRtl
                    CompositionLocalProvider(
                        LocalLayoutDirection provides if (targetRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
                    ) {
                        Text(
                            text = uvState.lastTranslatedText,
                            color = palette.textPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (uvState.lastTranslatedText.isNotBlank() && !controller.state.value.isPasswordProtected) {
                        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = {
                                    controller.insertTranslatedIfHostUnchanged(
                                        uvState.lastTranslatedText,
                                        uvState.activeTargetHostEpoch
                                    )
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Text("Insert", color = palette.accent, fontSize = 10.sp)
                            }
                        }
                    }
                }
            }
        }

        // End-of-Session Summary Preview
        uvState.latestSessionSummary?.let { summary ->
            Surface(
                color = palette.keyBg,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Session Summary (${summary.durationSec}s)",
                            color = palette.accent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        IconButton(onClick = { engine.deleteSessionHistory(summary.id) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete session", tint = palette.textMuted, modifier = Modifier.size(16.dp))
                        }
                    }
                    Text(summary.summary, color = palette.textPrimary, fontSize = 10.sp)
                    if (summary.actionItems.isNotEmpty()) {
                        Text("Action: ${summary.actionItems.first()}", color = palette.textMuted, fontSize = 10.sp)
                    }
                }
            }
        }
    }
}
