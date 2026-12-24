package com.example.ime

import android.view.HapticFeedbackConstants
import android.view.SoundEffectConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.KeyboardCapslock
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.language.KeyboardLayouts
import com.example.core.language.SwipePoint
import com.example.core.platform.HapticIntensity
import com.example.core.platform.KeyShapeStyle
import com.example.core.platform.KeySoundPack
import com.example.core.platform.KeyboardLayoutMode
import com.example.core.platform.UserOperatingMode
import com.example.core.universalvoice.UniversalVoiceEngine
import com.example.core.universalvoice.UniversalVoiceUiState
import com.example.data.local.ClipboardItemEntity
import com.example.data.local.KeyboardPreferences

@Composable
fun LipiKeyboardPanel(
    uiState: KeyboardUiState,
    preferences: KeyboardPreferences,
    clipboardItems: List<ClipboardItemEntity>,
    controller: KeyboardController,
    onVoiceTap: () -> Unit,
    onSpeakDraftTap: () -> Unit,
    onPinClipboard: (ClipboardItemEntity) -> Unit,
    onDeleteClipboard: (Long) -> Unit,
    onClearUnpinnedClipboard: () -> Unit = {},
    isVoiceListening: Boolean = false,
    isTtsSpeaking: Boolean = false,
    voiceStatusText: String = if (isTtsSpeaking) "Speaking..." else if (isVoiceListening) "Listening..." else "Speak Now",
    universalVoiceState: UniversalVoiceUiState? = null,
    universalVoiceEngine: UniversalVoiceEngine? = null,
    onRequestUvMicStart: (Boolean) -> Unit = {},
    onUpdatePrefs: ((KeyboardPreferences) -> KeyboardPreferences) -> Unit = {},
    onPasteForSmartReply: () -> String? = { null },
    isVaultLocked: Boolean = false,
    modifier: Modifier = Modifier
) {
    val view = LocalView.current
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    val palette = remember(
        preferences.themeId,
        preferences.dynamicThemeTrigger,
        preferences.operatingMode,
        preferences.customAiThemeJson,
        preferences.useCustomAiTheme,
        systemDark
    ) {
        resolveKeyboardPalette(preferences, systemDark, context)
    }

    val keyCorner: Dp = when (preferences.keyShape) {
        KeyShapeStyle.ROUNDED -> 10.dp
        KeyShapeStyle.PILL -> 22.dp
        KeyShapeStyle.SHARP -> 4.dp
        KeyShapeStyle.GLASS -> 14.dp
    }

    fun triggerFeedback() {
        if (preferences.hapticEnabled && preferences.hapticIntensity != HapticIntensity.OFF) {
            val constant = when (preferences.hapticIntensity) {
                HapticIntensity.STRONG -> HapticFeedbackConstants.LONG_PRESS
                HapticIntensity.LIGHT -> HapticFeedbackConstants.CLOCK_TICK
                else -> HapticFeedbackConstants.KEYBOARD_TAP
            }
            view.performHapticFeedback(constant)
        }
        if (preferences.soundEnabled && preferences.soundPack != KeySoundPack.SILENT) {
            val sound = when (preferences.soundPack) {
                KeySoundPack.MECHANICAL, KeySoundPack.TYPEWRITER -> SoundEffectConstants.NAVIGATION_DOWN
                else -> SoundEffectConstants.CLICK
            }
            view.playSoundEffect(sound)
        }
    }

    val outerShape = if (preferences.layoutMode == KeyboardLayoutMode.FLOATING_COMPACT) {
        RoundedCornerShape(20.dp)
    } else {
        RoundedCornerShape(0.dp)
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (preferences.layoutMode == KeyboardLayoutMode.FLOATING_COMPACT) {
                    Modifier.padding(horizontal = 12.dp, vertical = 6.dp).shadow(8.dp, outerShape)
                } else Modifier
            )
            .clip(outerShape)
            .background(palette.boardBg)
    ) {
        KeyboardBackgroundLayer(preferences = preferences, palette = palette)

        val widthFraction = when (preferences.layoutMode) {
            KeyboardLayoutMode.ONE_HANDED_LEFT, KeyboardLayoutMode.ONE_HANDED_RIGHT -> 0.84f
            KeyboardLayoutMode.FLOATING_COMPACT -> 0.94f
            else -> 1f
        }
        val alignment = when (preferences.layoutMode) {
            KeyboardLayoutMode.ONE_HANDED_LEFT -> Alignment.CenterStart
            KeyboardLayoutMode.ONE_HANDED_RIGHT -> Alignment.CenterEnd
            else -> Alignment.Center
        }
        val isWideSplit = preferences.layoutMode == KeyboardLayoutMode.SPLIT_WIDE || maxWidth > 680.dp

        Column(
            modifier = Modifier
                .fillMaxWidth(widthFraction)
                .align(alignment)
                .padding(horizontal = 4.dp, vertical = 6.dp)
        ) {
            val animationsActive = preferences.animationsEnabled && !preferences.performanceModeEnabled
            val enterAnim = if (animationsActive) fadeIn() else EnterTransition.None
            val exitAnim = if (animationsActive) fadeOut() else ExitTransition.None

            // 1. Privacy / Sensitive / Operating Mode Banner
            AnimatedVisibility(
                visible = preferences.incognitoMode ||
                    uiState.isPasswordProtected ||
                    uiState.sensitiveWarning != null ||
                    preferences.operatingMode == UserOperatingMode.CHILD_SAFE ||
                    preferences.operatingMode == UserOperatingMode.PRIVATE,
                enter = enterAnim,
                exit = exitAnim
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(palette.accent.copy(alpha = 0.14f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (uiState.isPasswordProtected) Icons.Default.Lock else Icons.Default.Security,
                        contentDescription = "Privacy active",
                        tint = palette.accent,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = when {
                            uiState.isPasswordProtected -> "Password Field — Learning & Cloud AI paused"
                            uiState.sensitiveWarning != null -> uiState.sensitiveWarning
                            preferences.operatingMode == UserOperatingMode.CHILD_SAFE -> "Child Safe Mode — Cloud AI disabled"
                            preferences.operatingMode == UserOperatingMode.PRIVATE -> "Private Mode — 100% On-Device AI & Zero Learning"
                            else -> "Incognito Mode — Zero history & cloud upload paused"
                        },
                        color = palette.textPrimary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // 2. Inline AI Preview Banner
            AnimatedVisibility(
                visible = uiState.aiInlinePreview != null,
                enter = enterAnim,
                exit = exitAnim
            ) {
                Surface(
                    color = palette.specialKeyBg,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        if (uiState.isAiRunning) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 6.dp),
                                color = palette.accent
                            )
                        }
                        CompositionLocalProvider(
                            LocalLayoutDirection provides if (uiState.activeLayout.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
                        ) {
                            Text(
                                text = uiState.aiInlinePreview.orEmpty(),
                                color = palette.textPrimary,
                                fontSize = 13.sp,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(onClick = { controller.dismissAiPreview() }) {
                                Text("Dismiss", color = palette.textMuted, fontSize = 12.sp)
                            }
                            if (!uiState.isAiRunning && uiState.pendingClearAllConfirm) {
                                Button(
                                    onClick = {
                                        triggerFeedback()
                                        controller.confirmPendingClearAll()
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    modifier = Modifier.testTag("ime_confirm_clear_all_btn")
                                ) {
                                    Text("Clear All", fontSize = 12.sp, color = MaterialTheme.colorScheme.onError)
                                }
                            } else if (!uiState.isAiRunning && uiState.canApplyAiPreview) {
                                Button(
                                    onClick = {
                                        uiState.aiInlinePreview?.let {
                                            if (uiState.aiPreviewIsSmartReply) {
                                                controller.applySmartReplyText(it)
                                            } else {
                                                controller.replaceFullTextInSandboxOrSelection(it)
                                            }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    modifier = Modifier.testTag("ime_ai_apply_btn")
                                ) {
                                    Icon(Icons.Default.Check, contentDescription = "Apply AI draft", tint = palette.onAccent, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Apply", fontSize = 12.sp, color = palette.onAccent)
                                }
                            }
                        }
                    }
                }
            }

            // 3. Top Toolbar: Quick Customizable Icons (respects preferences.customToolbarTools)
            val enabledTools = remember(preferences.customToolbarTools) {
                preferences.customToolbarTools.ifEmpty {
                    listOf("Voice", "Translate", "AI", "Clip", "Speak", "Write", "Emoji", "Tools")
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                enabledTools.forEach { toolKey ->
                    when (toolKey) {
                        "Translate" -> if (preferences.universalVoiceEnabled) ToolbarIconPill(
                            icon = Icons.Default.Translate,
                            label = "Translate",
                            active = uiState.subPanel == KeyboardSubPanel.UNIVERSAL_VOICE,
                            palette = palette,
                            testTag = "ime_translate_toolbar_btn"
                        ) {
                            triggerFeedback()
                            val opening = uiState.subPanel != KeyboardSubPanel.UNIVERSAL_VOICE
                            if (opening) {
                                val hasMic = androidx.core.content.ContextCompat.checkSelfPermission(
                                    context,
                                    android.Manifest.permission.RECORD_AUDIO
                                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                                universalVoiceEngine?.markReady(
                                    hostPackageName = uiState.hostPackageName,
                                    isPasswordProtected = uiState.isPasswordProtected,
                                    hasMicPermission = hasMic
                                )
                            }
                            controller.setSubPanel(
                                if (opening) KeyboardSubPanel.UNIVERSAL_VOICE else KeyboardSubPanel.LETTERS
                            )
                        }
                        "AI" -> ToolbarIconPill(
                            icon = Icons.Default.AutoAwesome,
                            label = "AI",
                            active = uiState.subPanel == KeyboardSubPanel.AI_COPILOT,
                            palette = palette,
                            testTag = "ime_ai_toolbar_btn"
                        ) {
                            triggerFeedback()
                            controller.setSubPanel(
                                if (uiState.subPanel == KeyboardSubPanel.AI_COPILOT) KeyboardSubPanel.LETTERS else KeyboardSubPanel.AI_COPILOT
                            )
                        }
                        "Voice" -> if (preferences.voiceEnabled) {
                            val voiceLangBadge = remember(preferences.voiceLanguageOverride, uiState.activeLayout) {
                                preferences.resolveVoiceLocaleShortLabel(uiState.activeLayout)
                            }
                            val voiceLabel = when {
                                isTtsSpeaking -> voiceStatusText
                                isVoiceListening -> "$voiceStatusText · $voiceLangBadge"
                                voiceStatusText == "Starting mic..." || voiceStatusText == "Processing..." -> "$voiceStatusText · $voiceLangBadge"
                                else -> "Voice · $voiceLangBadge"
                            }
                            ToolbarIconPill(
                                icon = Icons.Default.Mic,
                                label = voiceLabel,
                                active = isVoiceListening || voiceStatusText == "Starting mic...",
                                palette = palette,
                                testTag = "ime_voice_btn"
                            ) {
                                triggerFeedback()
                                onVoiceTap()
                            }
                        }
                        "Speak" -> if (preferences.ttsEnabled) ToolbarIconPill(
                            icon = Icons.AutoMirrored.Filled.VolumeUp,
                            label = if (isTtsSpeaking) "Stop" else "Read",
                            active = isTtsSpeaking,
                            palette = palette,
                            testTag = "ime_tts_btn"
                        ) {
                            triggerFeedback()
                            onSpeakDraftTap()
                        }
                        "Clip" -> if (preferences.clipboardHistoryEnabled) ToolbarIconPill(
                            icon = Icons.Default.ContentPaste,
                            label = "Clip",
                            active = uiState.subPanel == KeyboardSubPanel.CLIPBOARD,
                            palette = palette,
                            testTag = "ime_clipboard_btn"
                        ) {
                            triggerFeedback()
                            controller.setSubPanel(
                                if (uiState.subPanel == KeyboardSubPanel.CLIPBOARD) KeyboardSubPanel.LETTERS else KeyboardSubPanel.CLIPBOARD
                            )
                        }
                        "Write" -> ToolbarIconPill(
                            icon = Icons.Default.Draw,
                            label = "Write",
                            active = uiState.subPanel == KeyboardSubPanel.HANDWRITING,
                            palette = palette,
                            testTag = "ime_handwriting_btn"
                        ) {
                            triggerFeedback()
                            controller.setSubPanel(
                                if (uiState.subPanel == KeyboardSubPanel.HANDWRITING) KeyboardSubPanel.LETTERS else KeyboardSubPanel.HANDWRITING
                            )
                        }
                        "Emoji" -> ToolbarIconPill(
                            icon = Icons.Default.EmojiEmotions,
                            label = "Emoji",
                            active = uiState.subPanel == KeyboardSubPanel.EMOJI_STICKERS,
                            palette = palette,
                            testTag = "ime_emoji_btn"
                        ) {
                            triggerFeedback()
                            controller.setSubPanel(
                                if (uiState.subPanel == KeyboardSubPanel.EMOJI_STICKERS) KeyboardSubPanel.LETTERS else KeyboardSubPanel.EMOJI_STICKERS
                            )
                        }
                        "Tools" -> ToolbarIconPill(
                            icon = Icons.Default.Build,
                            label = "Tools",
                            active = uiState.subPanel == KeyboardSubPanel.TOOLS,
                            palette = palette,
                            testTag = "ime_tools_btn"
                        ) {
                            triggerFeedback()
                            controller.setSubPanel(
                                if (uiState.subPanel == KeyboardSubPanel.TOOLS) KeyboardSubPanel.LETTERS else KeyboardSubPanel.TOOLS
                            )
                        }
                    }
                }
                }
                // Compact real live Typing Speed Meter (WPM) — independently controlled by showTypingSpeedMeter
                if (preferences.showTypingSpeedMeter) {
                    val wpm = uiState.typingWpm
                    val wpmColor = when {
                        wpm >= 40 -> Color(0xFF10B981)
                        wpm > 0 -> palette.accent
                        else -> palette.textMuted
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(palette.specialKeyBg.copy(alpha = 0.85f))
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                            .semantics(mergeDescendants = true) {
                                contentDescription = "Typing speed $wpm words per minute"
                            }
                            .testTag("ime_wpm_meter"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "$wpm WPM",
                            color = wpmColor,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
                val perfScore = uiState.perfScorePercent
                val perfAvg = uiState.avgCommitLatencyMs
                val perfDesc = remember(perfScore, perfAvg) {
                    if (perfScore != null && perfAvg != null) {
                        "Keystroke handler responsiveness ${perfScore} percent (local Kotlin budget vs 16.7ms), average ${String.format(java.util.Locale.US, "%.2f", perfAvg)} milliseconds"
                    } else {
                        "Keystroke handler responsiveness not measured yet"
                    }
                }
                val arcColor = when {
                    perfScore == null -> palette.textMuted.copy(alpha = 0.45f)
                    perfScore >= 80 -> Color(0xFF10B981)
                    perfScore >= 50 -> Color(0xFFF59E0B)
                    else -> Color(0xFFEF4444)
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(palette.specialKeyBg.copy(alpha = 0.85f))
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                        .semantics(mergeDescendants = true) { contentDescription = perfDesc }
                        .testTag("ime_perf_indicator"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(24.dp)) {
                        Canvas(modifier = Modifier.size(24.dp)) {
                            drawArc(
                                color = palette.borderColor.copy(alpha = 0.5f),
                                startAngle = 0f,
                                sweepAngle = 360f,
                                useCenter = false,
                                style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                            )
                            val sweep = if (perfScore != null) (perfScore / 100f) * 360f else 0f
                            if (sweep > 0f) {
                                drawArc(
                                    color = arcColor,
                                    startAngle = -90f,
                                    sweepAngle = sweep,
                                    useCenter = false,
                                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                                )
                            }
                        }
                        Text(
                            text = perfScore?.let { "$it%" } ?: "--",
                            color = palette.textPrimary,
                            fontSize = 7.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            }

            // 4. Quick 4-Slot Language Selector Overlay Bar
            AnimatedVisibility(visible = uiState.showLanguageQuickPicker, enter = enterAnim, exit = exitAnim) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    preferences.activeLanguageSlots.forEach { slot ->
                        FilterChip(
                            selected = slot == uiState.activeLayout,
                            onClick = {
                                triggerFeedback()
                                controller.selectLanguageSlot(slot)
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = palette.specialKeyBg,
                                labelColor = palette.textPrimary,
                                selectedContainerColor = palette.accent,
                                selectedLabelColor = palette.onAccent
                            ),
                            label = { Text(slot.label, fontSize = 11.sp) }
                        )
                    }
                }
            }

            // 5. Prediction Strip (respects RTL scripts such as Arabic & independent suggestionsEnabled toggle)
            if (!uiState.isPasswordProtected && preferences.suggestionsEnabled && uiState.subPanel == KeyboardSubPanel.LETTERS) {
                CompositionLocalProvider(
                    LocalLayoutDirection provides if (uiState.activeLayout.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 3.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        uiState.suggestions.take(3).forEachIndexed { idx, suggestion ->
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .padding(vertical = 4.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(palette.specialKeyBg.copy(alpha = preferences.keyAlpha))
                                    .clickable {
                                        triggerFeedback()
                                        controller.onSuggestionTap(suggestion)
                                    }
                                    .testTag("ime_suggestion_$idx"),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = suggestion,
                                    color = if (idx == 0) palette.accent else palette.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = if (idx == 0) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            val activeRows = remember(uiState.activeLayout, uiState.isShifted, preferences.customBanglaLayoutCsv) {
                KeyboardLayouts.rowsForLayout(
                    layout = uiState.activeLayout,
                    isShifted = uiState.isShifted,
                    customBanglaCsv = preferences.customBanglaLayoutCsv
                )
            }

            // 6. Sub-panel switcher
            when (uiState.subPanel) {
                KeyboardSubPanel.AI_COPILOT -> {
                    AiCopilotSubPanel(
                        uiState = uiState,
                        preferences = preferences,
                        palette = palette,
                        onFeedback = ::triggerFeedback,
                        controller = controller,
                        onPasteForSmartReply = onPasteForSmartReply,
                        isVaultLocked = isVaultLocked
                    )
                    if (!uiState.showSmartReplyTab) {
                        KeyGridLetters(
                            rows = activeRows,
                            uiState = uiState,
                            preferences = preferences,
                            palette = palette,
                            keyCorner = keyCorner,
                            isWideSplit = isWideSplit,
                            onFeedback = ::triggerFeedback,
                            controller = controller
                        )
                    }
                }

                KeyboardSubPanel.CLIPBOARD -> {
                    ClipboardSubPanel(
                        clipboardItems = clipboardItems,
                        palette = palette,
                        onFeedback = ::triggerFeedback,
                        controller = controller,
                        onPinClipboard = onPinClipboard,
                        onDeleteClipboard = onDeleteClipboard,
                        onClearUnpinnedClipboard = onClearUnpinnedClipboard,
                        isVaultLocked = isVaultLocked,
                        clipboardHistoryEnabled = preferences.clipboardHistoryEnabled
                    )
                }

                KeyboardSubPanel.EMOJI_STICKERS -> {
                    EmojiAndSymbolsSubPanel(
                        uiState = uiState,
                        palette = palette,
                        onFeedback = ::triggerFeedback,
                        controller = controller
                    )
                }

                KeyboardSubPanel.TOOLS -> {
                    ProToolsSubPanel(
                        palette = palette,
                        onFeedback = ::triggerFeedback,
                        controller = controller,
                        initialTab = uiState.preferredToolTab,
                        developerToolsEnabled = preferences.developerToolsEnabled
                    )
                }

                KeyboardSubPanel.HANDWRITING -> {
                    HandwritingPadPanel(
                        uiState = uiState,
                        palette = palette,
                        onStrokesChanged = { strokes -> controller.onHandwritingStrokes(strokes) },
                        onPickCandidate = { cand ->
                            triggerFeedback()
                            controller.commitTextDirect(cand)
                        },
                        onClose = { controller.setSubPanel(KeyboardSubPanel.LETTERS) }
                    )
                }

                KeyboardSubPanel.SYMBOLS -> {
                    KeyGridLetters(
                        rows = KeyboardLayouts.symbolRows,
                        uiState = uiState,
                        preferences = preferences,
                        palette = palette,
                        keyCorner = keyCorner,
                        isWideSplit = isWideSplit,
                        isSymbols = true,
                        onFeedback = ::triggerFeedback,
                        controller = controller
                    )
                }

                KeyboardSubPanel.UNIVERSAL_VOICE -> {
                    if (!preferences.universalVoiceEnabled) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(160.dp)
                                .padding(16.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text("Universal Voice is turned OFF", color = palette.accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(6.dp))
                            Text("Enable Universal Voice in Settings to use live modes.", color = palette.textMuted, fontSize = 12.sp)
                            Spacer(Modifier.height(8.dp))
                            TextButton(onClick = { controller.setSubPanel(KeyboardSubPanel.LETTERS) }) {
                                Text("Back to Keys", color = palette.textPrimary, fontSize = 12.sp)
                            }
                        }
                    } else if (universalVoiceEngine != null && universalVoiceState != null) {
                        val hasMic = androidx.core.content.ContextCompat.checkSelfPermission(
                            context,
                            android.Manifest.permission.RECORD_AUDIO
                        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                        UniversalVoiceImePanel(
                            uvState = universalVoiceState,
                            preferences = preferences,
                            palette = palette,
                            controller = controller,
                            engine = universalVoiceEngine,
                            hasMicPermission = hasMic,
                            onRequestMicStart = { insertIntoField ->
                                onRequestUvMicStart(insertIntoField)
                            },
                            onUpdatePrefs = onUpdatePrefs,
                            onClose = { controller.setSubPanel(KeyboardSubPanel.LETTERS) },
                            onFeedback = ::triggerFeedback
                        )
                    } else {
                        KeyGridLetters(
                            rows = activeRows,
                            uiState = uiState,
                            preferences = preferences,
                            palette = palette,
                            keyCorner = keyCorner,
                            isWideSplit = isWideSplit,
                            isSymbols = false,
                            onFeedback = ::triggerFeedback,
                            controller = controller
                        )
                    }
                }

                KeyboardSubPanel.LETTERS -> {
                    KeyGridLetters(
                        rows = activeRows,
                        uiState = uiState,
                        preferences = preferences,
                        palette = palette,
                        keyCorner = keyCorner,
                        isWideSplit = isWideSplit,
                        isSymbols = false,
                        onFeedback = ::triggerFeedback,
                        controller = controller
                    )
                }
            }
        }
    }
}

@Composable
private fun ToolbarIconPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    palette: KeyboardPalette,
    testTag: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clickable(onClick = onClick)
            .testTag(testTag),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .height(34.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(if (active) palette.accent else palette.specialKeyBg)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (active) palette.onAccent else palette.accent,
            modifier = Modifier.size(16.dp)
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            color = if (active) palette.onAccent else palette.textPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun KeyGridLetters(
    rows: List<List<String>>,
    uiState: KeyboardUiState,
    preferences: KeyboardPreferences,
    palette: KeyboardPalette,
    keyCorner: Dp,
    isWideSplit: Boolean,
    isSymbols: Boolean = false,
    onFeedback: () -> Unit,
    controller: KeyboardController
) {
    val swipeTrail = remember(uiState.activeLayout, isSymbols) { mutableStateListOf<Offset>() }
    val isElderly = preferences.operatingMode == UserOperatingMode.ELDERLY
    val isDev = preferences.operatingMode == UserOperatingMode.DEVELOPER
    val keyHeight = if (isElderly) maxOf(preferences.keyHeightDp, 62).dp else preferences.keyHeightDp.dp
    val fontSizeSp = if (isElderly) maxOf(preferences.fontSizeSp, 21) else preferences.fontSizeSp
    val keyGap = preferences.keySpacingDp.dp
    val keySurfaceColor = palette.keyBg.copy(alpha = preferences.keyAlpha)
    val specialSurfaceColor = palette.specialKeyBg.copy(alpha = preferences.keyAlpha)
    val borderWidth = if (preferences.keyShape == KeyShapeStyle.GLASS && preferences.keyBorderWidthDp == 0f) 1f else preferences.keyBorderWidthDp
    val keyShape = remember(keyCorner) { RoundedCornerShape(keyCorner) }
    val keyChrome: Modifier.(Color) -> Modifier = { bg ->
        this
            .then(
                if (preferences.keyShadowDp > 0.2f) {
                    Modifier.shadow(preferences.keyShadowDp.dp, keyShape)
                } else Modifier
            )
            .clip(keyShape)
            .background(bg)
            .then(
                if (borderWidth > 0.05f) {
                    Modifier.border(borderWidth.dp, palette.borderColor, keyShape)
                } else Modifier
            )
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(uiState.activeLayout, isSymbols, preferences.swipeTypingEnabled) {
                if (!isSymbols && preferences.swipeTypingEnabled && uiState.activeLayout.usesQwertyKeys) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            swipeTrail.clear()
                            swipeTrail.add(offset)
                        },
                        onDrag = { change, _ ->
                            swipeTrail.add(change.position)
                        },
                        onDragEnd = {
                            val w = size.width.toFloat().coerceAtLeast(1f)
                            val h = size.height.toFloat().coerceAtLeast(1f)
                            val normalized = swipeTrail.map { SwipePoint(it.x / w, it.y / h) }
                            if (isSignificantSwipeTrail(normalized)) {
                                controller.onSwipeCompleted(normalized)
                            }
                            swipeTrail.clear()
                        },
                        onDragCancel = { swipeTrail.clear() }
                    )
                }
            }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(keyGap)) {
            if (!isSymbols && (preferences.showFunctionRow || isDev)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(keyGap)
                ) {
                    KeyboardLayouts.functionShortcutRow.forEach { fnKey ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .clickable {
                                    onFeedback()
                                    controller.onKeyTap(fnKey)
                                }
                                .padding(vertical = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(36.dp)
                                    .keyChrome(specialSurfaceColor),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(fnKey, color = palette.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }

            if (!isSymbols && (preferences.showNumberRow || isDev)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(keyGap)
                ) {
                    KeyboardLayouts.numberRow.forEach { numKey ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .clickable {
                                    onFeedback()
                                    controller.onKeyTap(numKey)
                                }
                                .padding(vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(38.dp)
                                    .keyChrome(keySurfaceColor),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(numKey, color = palette.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }

            // Clean Bangla hasanta/fola/matra & conjunct (যুক্তাক্ষর) quick strip for readable, effortless typing
            if (!isSymbols && KeyboardLayouts.isBanglaLayout(uiState.activeLayout)) {
                var showConjuncts by remember { mutableStateOf(false) }
                val stripItems = if (showConjuncts) KeyboardLayouts.banglaConjunctStrip else KeyboardLayouts.banglaDiacriticAndFolaStrip
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(keyGap),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .height(48.dp)
                            .clickable {
                                onFeedback()
                                showConjuncts = !showConjuncts
                            }
                            .padding(vertical = 6.dp)
                            .testTag("bn_strip_toggle"),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .height(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(palette.accent.copy(alpha = 0.16f))
                                .border(1.dp, palette.accent.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (showConjuncts) "ফলা/কার" else "যুক্তাক্ষর",
                                color = palette.accent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }
                    stripItems.forEach { glyph ->
                        val displayGlyph = if (glyph == "্") "◌্" else if (glyph in setOf("া", "ি", "ী", "ু", "ূ", "ৃ", "ে", "ৈ", "ো", "ৌ", "ঁ", "ং", "ঃ")) "◌$glyph" else glyph
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .height(48.dp)
                                .clickable {
                                    onFeedback()
                                    controller.onKeyTap(glyph)
                                }
                                .padding(vertical = 6.dp)
                                .testTag("bn_quick_$glyph"),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .widthIn(min = 34.dp)
                                    .height(34.dp)
                                    .keyChrome(specialSurfaceColor)
                                    .padding(horizontal = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = displayGlyph,
                                    color = palette.textPrimary,
                                    fontSize = 15.sp,
                                    lineHeight = 20.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }

            CompositionLocalProvider(
                LocalLayoutDirection provides if (uiState.activeLayout.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            ) {
            Column(verticalArrangement = Arrangement.spacedBy(keyGap)) {
            rows.forEachIndexed { rowIdx, keys ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(keyGap),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (rowIdx == 2 && !isSymbols) {
                        Box(
                            modifier = Modifier
                                .weight(1.4f)
                                .height(keyHeight)
                                .keyChrome(if (uiState.isShifted) palette.accent else specialSurfaceColor)
                                .clickable {
                                    onFeedback()
                                    controller.toggleShift()
                                }
                                .testTag("key_shift"),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.KeyboardCapslock,
                                contentDescription = "Shift",
                                tint = if (uiState.isShifted) palette.onAccent else palette.textPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    val splitHalf = keys.size / 2
                    keys.forEachIndexed { colIdx, keyChar ->
                        if (isWideSplit && colIdx == splitHalf) {
                            Spacer(Modifier.width(24.dp))
                        }
                        val display = if (uiState.isShifted && keyChar.length == 1 && keyChar[0].isLetter()) {
                            keyChar.uppercase()
                        } else {
                            keyChar
                        }
                        val secondaryHint = remember(uiState.activeLayout, keyChar, uiState.isShifted, isSymbols) {
                            if (isSymbols) null else KeyboardLayouts.secondaryHintForKey(uiState.activeLayout, keyChar, uiState.isShifted)
                        }
                        LetterKeyButton(
                            display = display,
                            keyChar = keyChar,
                            secondaryHint = secondaryHint,
                            keyHeight = keyHeight,
                            keyShape = keyShape,
                            keyShadowDp = preferences.keyShadowDp,
                            keySurfaceColor = keySurfaceColor,
                            borderWidth = borderWidth,
                            borderColor = palette.borderColor,
                            textColor = palette.textPrimary,
                            hintColor = palette.textMuted,
                            fontSizeSp = fontSizeSp,
                            modifier = Modifier.weight(1f),
                            onTap = {
                                onFeedback()
                                controller.onKeyTap(keyChar)
                            },
                            onLongPress = secondaryHint?.let { hint ->
                                {
                                    onFeedback()
                                    controller.onKeyTap(hint)
                                }
                            }
                        )
                    }

                    if (rowIdx == 2) {
                        val backspaceScope = rememberCoroutineScope()
                        val swipeWordThresholdPx = with(LocalDensity.current) { -42.dp.toPx() }
                        var activeRepeatJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
                        var activeHoldRepeating by remember { mutableStateOf(false) }
                        DisposableEffect(controller) {
                            onDispose {
                                activeRepeatJob?.cancel()
                                activeRepeatJob = null
                                if (activeHoldRepeating) {
                                    activeHoldRepeating = false
                                    controller.onBackspaceHoldEnded()
                                }
                            }
                        }
                        Box(
                            modifier = Modifier
                                .weight(1.4f)
                                .height(keyHeight)
                                .keyChrome(specialSurfaceColor)
                                .pointerInput(controller, swipeWordThresholdPx) {
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        down.consume()
                                        onFeedback()
                                        controller.onBackspaceTap(fastRepeat = false)
                                        var swipedWord = false
                                        var dragAccumX = 0f
                                        activeHoldRepeating = false
                                        val repeatJob = backspaceScope.launch {
                                            delay(260L)
                                            if (swipedWord) return@launch
                                            activeHoldRepeating = true
                                            var count = 0
                                            while (true) {
                                                val deleted = controller.onBackspaceTap(fastRepeat = true)
                                                if (!deleted) break
                                                count++
                                                val intervalMs = when {
                                                    count < 12 -> 42L
                                                    count < 30 -> 30L
                                                    else -> 22L
                                                }
                                                delay(intervalMs)
                                            }
                                        }
                                        activeRepeatJob = repeatJob
                                        try {
                                            while (true) {
                                                val event = awaitPointerEvent()
                                                val change = event.changes.firstOrNull { it.id == down.id }
                                                if (change == null || !change.pressed) {
                                                    break
                                                }
                                                val dx = change.position.x - change.previousPosition.x
                                                dragAccumX += dx
                                                if (!activeHoldRepeating && !swipedWord && dragAccumX < swipeWordThresholdPx) {
                                                    swipedWord = true
                                                    repeatJob.cancel()
                                                    onFeedback()
                                                    controller.onBackspaceWord()
                                                    change.consume()
                                                } else if (activeHoldRepeating) {
                                                    change.consume()
                                                }
                                            }
                                        } finally {
                                            repeatJob.cancel()
                                            if (activeRepeatJob === repeatJob) activeRepeatJob = null
                                            if (activeHoldRepeating) {
                                                activeHoldRepeating = false
                                                controller.onBackspaceHoldEnded()
                                            }
                                        }
                                    }
                                }
                                .testTag("key_backspace"),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.Backspace,
                                contentDescription = "Backspace (Hold to delete continuously, swipe left to delete word)",
                                tint = palette.textPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
            }
            }

            // Bottom Action Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(keyGap),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .weight(1.3f)
                        .height(keyHeight)
                        .keyChrome(specialSurfaceColor)
                        .clickable {
                            onFeedback()
                            controller.setSubPanel(
                                if (isSymbols) KeyboardSubPanel.LETTERS else KeyboardSubPanel.SYMBOLS
                            )
                        }
                        .testTag("key_symbols_toggle"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (isSymbols) "ABC" else "?123",
                        color = palette.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1.1f)
                        .height(keyHeight)
                        .keyChrome(specialSurfaceColor)
                        .combinedClickable(
                            onClick = {
                                onFeedback()
                                controller.cycleLayout()
                            },
                            onLongClick = {
                                onFeedback()
                                controller.toggleLanguageQuickPicker()
                            }
                        )
                        .testTag("key_language_switch"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Language,
                        contentDescription = "Switch Language",
                        tint = palette.accent,
                        modifier = Modifier.size(20.dp)
                    )
                }

                var spaceDragOffset by remember { mutableFloatStateOf(0f) }
                Box(
                    modifier = Modifier
                        .weight(4.2f)
                        .height(keyHeight)
                        .keyChrome(keySurfaceColor)
                        .pointerInput(preferences.activeLanguageSlots) {
                            detectHorizontalDragGestures(
                                onDragStart = { spaceDragOffset = 0f },
                                onHorizontalDrag = { _, dragAmount -> spaceDragOffset += dragAmount },
                                onDragEnd = {
                                    when {
                                        spaceDragOffset > 45f -> {
                                            onFeedback()
                                            controller.cycleLayout(reverse = false)
                                        }
                                        spaceDragOffset < -45f -> {
                                            onFeedback()
                                            controller.cycleLayout(reverse = true)
                                        }
                                    }
                                    spaceDragOffset = 0f
                                }
                            )
                        }
                        .clickable {
                            onFeedback()
                            controller.onSpaceTap()
                        }
                        .testTag("key_space"),
                    contentAlignment = Alignment.Center
                ) {
                    val latencyLabel = remember(uiState.measuredKeystrokeCount, uiState.lastCommitLatencyMs, uiState.lastCommitLatencyExactMs) {
                        val exact = uiState.lastCommitLatencyExactMs
                        when {
                            uiState.measuredKeystrokeCount <= 0 -> "--"
                            exact != null && exact < 1.0 -> "<1ms"
                            exact != null -> "${exact.toLong()}ms"
                            else -> "${uiState.lastCommitLatencyMs}ms"
                        }
                    }
                    Text(
                        text = "◀ ${uiState.activeLayout.label} • $latencyLabel ▶",
                        color = palette.textMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(0.9f)
                        .height(keyHeight)
                        .clip(RoundedCornerShape(keyCorner))
                        .background(keySurfaceColor)
                        .then(
                            if (borderWidth > 0.05f) {
                                Modifier.border(borderWidth.dp, palette.borderColor, RoundedCornerShape(keyCorner))
                            } else Modifier
                        )
                        .clickable {
                            onFeedback()
                            controller.onKeyTap(".")
                        }
                        .testTag("key_period"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(".", color = palette.textPrimary, fontSize = fontSizeSp.sp, fontWeight = FontWeight.Bold)
                }

                Box(
                    modifier = Modifier
                        .weight(1.5f)
                        .height(keyHeight)
                        .keyChrome(palette.accent)
                        .clickable {
                            onFeedback()
                            controller.onEnterTap()
                        }
                        .testTag("key_enter"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardReturn,
                        contentDescription = "Enter",
                        tint = palette.onAccent,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        if (preferences.swipeTypingEnabled && swipeTrail.size > 1) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val path = Path().apply {
                    moveTo(swipeTrail.first().x, swipeTrail.first().y)
                    for (i in 1 until swipeTrail.size) {
                        lineTo(swipeTrail[i].x, swipeTrail[i].y)
                    }
                }
                drawPath(
                    path = path,
                    brush = Brush.horizontalGradient(listOf(palette.accent, Color(0xFFF59E0B))),
                    style = Stroke(width = 8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }
        }
    }
}

internal fun isSignificantSwipeTrail(points: List<SwipePoint>): Boolean {
    if (points.size < 4) return false
    var minX = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var pathLength = 0f
    for (i in points.indices) {
        val p = points[i]
        if (p.x < minX) minX = p.x
        if (p.x > maxX) maxX = p.x
        if (i > 0) {
            val prev = points[i - 1]
            val dx = p.x - prev.x
            val dy = p.y - prev.y
            pathLength += kotlin.math.sqrt(dx * dx + dy * dy)
        }
    }
    return (maxX - minX) >= 0.14f || pathLength >= 0.18f
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LetterKeyButton(
    display: String,
    keyChar: String,
    keyHeight: Dp,
    keyShape: RoundedCornerShape,
    keyShadowDp: Float,
    keySurfaceColor: Color,
    borderWidth: Float,
    borderColor: Color,
    textColor: Color,
    fontSizeSp: Int,
    modifier: Modifier = Modifier,
    secondaryHint: String? = null,
    hintColor: Color = textColor.copy(alpha = 0.55f),
    onLongPress: (() -> Unit)? = null,
    onTap: () -> Unit
) {
    val effectiveHeight = maxOf(keyHeight, 48.dp)
    val chromeModifier = remember(effectiveHeight, keyShape, keyShadowDp, keySurfaceColor, borderWidth, borderColor) {
        Modifier
            .height(effectiveHeight)
            .then(
                if (keyShadowDp > 0.2f) {
                    Modifier.shadow(keyShadowDp.dp, keyShape)
                } else Modifier
            )
            .clip(keyShape)
            .background(keySurfaceColor)
            .then(
                if (borderWidth > 0.05f) {
                    Modifier.border(borderWidth.dp, borderColor, keyShape)
                } else Modifier
            )
    }
    Box(
        modifier = modifier
            .then(chromeModifier)
            .combinedClickable(
                onClick = onTap,
                onLongClickLabel = secondaryHint?.let { "Insert $it" },
                onLongClick = onLongPress
            )
            .testTag("key_$keyChar"),
        contentAlignment = Alignment.Center
    ) {
        if (!secondaryHint.isNullOrEmpty()) {
            Text(
                text = secondaryHint,
                color = hintColor.copy(alpha = 0.78f),
                fontSize = 8.sp,
                lineHeight = 10.sp,
                fontWeight = FontWeight.Normal,
                maxLines = 1,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 2.dp, top = 1.dp)
                    .clearAndSetSemantics { }
            )
        }
        Text(
            text = display,
            color = textColor,
            fontSize = fontSizeSp.sp,
            lineHeight = (fontSizeSp + 4).sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier.padding(top = if (!secondaryHint.isNullOrEmpty()) 4.dp else 0.dp)
        )
    }
}


