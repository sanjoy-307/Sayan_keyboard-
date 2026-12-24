package com.example.ime

import com.example.core.agent.CalculatorTool
import com.example.core.ai.AiStreamEvent
import com.example.core.ai.AiTaskKind
import com.example.core.ai.EmailQuickIntent
import com.example.core.ai.GeminiAiService
import com.example.core.ai.PrivacyBlockedAiException
import com.example.core.ai.PrivacyGuardConfig
import com.example.core.ai.ReplyLanguageChoice
import com.example.core.ai.ReplyStyleChoice
import com.example.core.ai.SmartReplyContextDetector
import com.example.core.ai.SmartReplyUiState
import com.example.core.language.BanglishTransliterator
import com.example.core.language.HandwritingRecognizer
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.LanguageDetectionResult
import com.example.core.language.LanguageDetector
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.language.SwipeGestureDecoder
import com.example.core.language.SwipePoint
import com.example.core.platform.InputBridge
import com.example.core.platform.UserOperatingMode
import com.example.core.security.AuditRoute
import com.example.core.security.PrivacyAuditLog
import com.example.core.security.SensitiveDataDetector
import com.example.data.local.KeyboardPreferences
import com.example.data.local.PersonalWordEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.text.BreakIterator

enum class KeyboardSubPanel {
    LETTERS,
    SYMBOLS,
    EMOJI_STICKERS,
    CLIPBOARD,
    HANDWRITING,
    AI_COPILOT,
    TOOLS,
    UNIVERSAL_VOICE
}

data class KeyboardUiState(
    val activeLayout: KeyboardLayoutKind = KeyboardLayoutKind.ENGLISH_QWERTY,
    val subPanel: KeyboardSubPanel = KeyboardSubPanel.LETTERS,
    val preferredToolTab: Int = 0,
    val isShifted: Boolean = false,
    val isCapsLock: Boolean = false,
    val composingWord: String = "",
    val suggestions: List<String> = listOf("the", "I", "hello"),
    val contextualEmojis: List<String> = listOf("😊", "👍", "✨", "🙏", "❤️", "🚀"),
    val showLanguageQuickPicker: Boolean = false,
    val languageDetection: LanguageDetectionResult = LanguageDetector.detect(""),
    val sensitiveWarning: String? = null,
    val aiInlinePreview: String? = null,
    val canApplyAiPreview: Boolean = false,
    val aiPreviewIsSmartReply: Boolean = false,
    val isAiRunning: Boolean = false,
    val handwritingCandidates: List<String> = emptyList(),
    val isPasswordProtected: Boolean = false,
    val isStructuredNoCorrectField: Boolean = false,
    val isLearningRestrictedByHost: Boolean = false,
    val hostPackageName: String = "",
    val lastCommitLatencyMs: Long = 0L,
    val lastCommitLatencyExactMs: Double? = null,
    val measuredKeystrokeCount: Int = 0,
    val avgCommitLatencyMs: Double? = null,
    val perfScorePercent: Int? = null,
    val typingWpm: Int = 0,
    val showSmartReplyTab: Boolean = true,
    val smartReplySourceText: String = "",
    val smartReplyLanguage: ReplyLanguageChoice = ReplyLanguageChoice.AUTO,
    val smartReplyStyle: ReplyStyleChoice = ReplyStyleChoice.AUTO,
    val smartReplyIsEmail: Boolean = false,
    val smartReplySelectedIndex: Int? = null,
    val smartReplyState: SmartReplyUiState = SmartReplyUiState.Idle,
    val pendingClearAllConfirm: Boolean = false
)

class KeyboardController(
    private val scope: CoroutineScope,
    private val dictionary: OfflineDictionaryEngine,
    private val geminiAiService: GeminiAiService,
    private val onLayoutChanged: ((KeyboardLayoutKind) -> Unit)? = null,
    private val typingSpeedTracker: TypingSpeedTracker = TypingSpeedTracker(),
    private val onLearnWord: suspend (String) -> Unit
) {
    private var inputBridge: InputBridge? = null
    private var currentPrefs = KeyboardPreferences()
    private var previousCommittedWord: String? = null
    private var aiJob: Job? = null
    private var smartReplyJob: Job? = null
    private var wpmResetJob: Job? = null
    private var hostAttachEpoch: Long = 0L
    private var smartReplyRequestId: Long = 0L
    private var aiStartHostEpoch: Long = -1L
    private var aiSourceSnapshotText: String? = null
    private var aiStartLayout: KeyboardLayoutKind? = null
    private var pendingAutocorrectSwap: Pair<String, String>? = null
    private var lastAutocorrectSwap: Pair<String, String>? = null
    private var lastAppliedSmartReplyText: String? = null
    private var lastAppliedSmartReplyAtMs: Long = 0L
    private var lastAppliedSmartReplyEpoch: Long = -1L
    private var cachedBeforeCursor: String = ""
    private var emaLatencyMs: Double = 0.0
    private var latencySamples: Int = 0

    private data class LatencySample(
        val displayMs: Long,
        val exactMs: Double,
        val emaMs: Double,
        val scorePercent: Int
    )

    private fun recordLatencySample(elapsedNanos: Long): LatencySample {
        val exactMs = (elapsedNanos / 1_000_000.0).coerceAtLeast(0.01)
        val displayMs = exactMs.toLong().coerceAtLeast(1L)
        latencySamples += 1
        emaLatencyMs = if (latencySamples == 1) exactMs else (emaLatencyMs * 0.7) + (exactMs * 0.3)
        // Local Kotlin keystroke-handler budget score vs 16.67ms (60 FPS budget); does NOT include GPU frame render or host IPC commit
        val score = (((16.67 - emaLatencyMs) / 16.67) * 100.0).toInt().coerceIn(0, 100)
        return LatencySample(displayMs, exactMs, emaLatencyMs, score)
    }

    private fun scheduleWpmIdleReset() {
        wpmResetJob?.cancel()
        wpmResetJob = scope.launch {
            delay(typingSpeedTracker.idleTimeoutMs)
            val refreshed = typingSpeedTracker.currentWpm()
            if (_state.value.typingWpm != refreshed) {
                _state.value = _state.value.copy(typingWpm = refreshed)
            }
        }
    }

    private fun recordRealTypingWpm(charCount: Int = 1): Int {
        if (!currentPrefs.showTypingSpeedMeter) return 0
        val wpm = typingSpeedTracker.recordTyping(charCount)
        if (wpm > 0) {
            scheduleWpmIdleReset()
        }
        return wpm
    }

    private fun recordRealBackspaceWpm(): Int {
        if (!currentPrefs.showTypingSpeedMeter) return 0
        val wpm = typingSpeedTracker.recordBackspace()
        if (wpm == 0) {
            wpmResetJob?.cancel()
            wpmResetJob = null
        }
        return wpm
    }

    private fun resetTypingSpeed() {
        wpmResetJob?.cancel()
        wpmResetJob = null
        typingSpeedTracker.reset()
    }

    private val _state = MutableStateFlow(KeyboardUiState())
    val state: StateFlow<KeyboardUiState> = _state.asStateFlow()

    fun attachInputBridge(bridge: InputBridge) {
        val previousPackage = _state.value.hostPackageName
        hostAttachEpoch++
        smartReplyRequestId++
        aiJob?.cancel()
        smartReplyJob?.cancel()
        aiSourceSnapshotText = null
        aiStartLayout = null
        pendingAutocorrectSwap = null
        lastAutocorrectSwap = null
        lastAppliedSmartReplyText = null
        lastAppliedSmartReplyAtMs = 0L
        lastAppliedSmartReplyEpoch = -1L
        resetTypingSpeed()
        inputBridge = bridge
        val snapshot = bridge.getContextSnapshot()
        cachedBeforeCursor = snapshot.textBeforeCursor.takeLast(300)
        val noCorrectField = snapshot.isPasswordField ||
            snapshot.isEmailField ||
            snapshot.isNumericField ||
            snapshot.isUriOrCodeField
        val noLearnField = snapshot.isPasswordField || snapshot.imeNoPersonalizedLearning
        val switchedHostApp = previousPackage.isNotEmpty() &&
            snapshot.packageName.isNotEmpty() &&
            previousPackage != snapshot.packageName
        val isEmailContext = !snapshot.isPasswordField && (snapshot.isEmailAppHost || snapshot.isEmailField)
        val clearSmartReply = snapshot.isPasswordField || switchedHostApp
        _state.value = _state.value.copy(
            isPasswordProtected = snapshot.isPasswordField,
            isStructuredNoCorrectField = noCorrectField,
            isLearningRestrictedByHost = noLearnField,
            hostPackageName = snapshot.packageName,
            composingWord = "",
            aiInlinePreview = null,
            canApplyAiPreview = false,
            aiPreviewIsSmartReply = false,
            pendingClearAllConfirm = false,
            isAiRunning = false,
            typingWpm = 0,
            smartReplySourceText = if (clearSmartReply) "" else _state.value.smartReplySourceText,
            smartReplyIsEmail = when {
                snapshot.isPasswordField -> false
                isEmailContext -> true
                switchedHostApp -> false
                else -> _state.value.smartReplyIsEmail
            },
            smartReplySelectedIndex = null,
            smartReplyState = if (clearSmartReply) SmartReplyUiState.Idle else _state.value.smartReplyState
        )
        refreshSuggestions("", includeHeavyAnalysis = true)
    }

    fun currentHostAttachEpoch(): Long = hostAttachEpoch

    fun refreshHostContextSnapshot() {
        val bridge = inputBridge ?: return
        val snapshot = bridge.getContextSnapshot()
        cachedBeforeCursor = snapshot.textBeforeCursor.takeLast(300)
        val noCorrectField = snapshot.isPasswordField ||
            snapshot.isEmailField ||
            snapshot.isNumericField ||
            snapshot.isUriOrCodeField
        val noLearnField = snapshot.isPasswordField || snapshot.imeNoPersonalizedLearning
        _state.value = _state.value.copy(
            isPasswordProtected = snapshot.isPasswordField,
            isStructuredNoCorrectField = noCorrectField,
            isLearningRestrictedByHost = noLearnField,
            hostPackageName = snapshot.packageName
        )
    }

    fun currentDraftText(): String {
        val snap = inputBridge?.getContextSnapshot() ?: return ""
        return (snap.textBeforeCursor + snap.textAfterCursor).trim()
    }

    fun insertTranslatedIfHostUnchanged(text: String, expectedEpoch: Long): Boolean {
        if (expectedEpoch != -1L && expectedEpoch != hostAttachEpoch) {
            showInlineStatus("Input field changed — canceled stale voice translation insert.")
            return false
        }
        if (_state.value.isPasswordProtected) {
            showInlineStatus("Blocked: Translation cannot be inserted in password fields.")
            return false
        }
        commitTextDirect(text)
        return true
    }

    fun onFinishInputSession() {
        hostAttachEpoch++
        smartReplyRequestId++
        aiJob?.cancel()
        smartReplyJob?.cancel()
        aiSourceSnapshotText = null
        aiStartLayout = null
        pendingAutocorrectSwap = null
        lastAutocorrectSwap = null
        resetTypingSpeed()
        commitComposingRaw()
        cachedBeforeCursor = ""
        _state.value = _state.value.copy(
            isAiRunning = false,
            aiInlinePreview = null,
            canApplyAiPreview = false,
            aiPreviewIsSmartReply = false,
            pendingClearAllConfirm = false,
            smartReplySelectedIndex = null,
            showLanguageQuickPicker = false,
            typingWpm = 0
        )
    }

    fun updatePreferences(prefs: KeyboardPreferences, personalWords: List<PersonalWordEntity>) {
        val layoutChangedInSettings = prefs.activeLayout != currentPrefs.activeLayout
        val meterTurnedOff = currentPrefs.showTypingSpeedMeter && !prefs.showTypingSpeedMeter
        currentPrefs = prefs
        val wordFreqs = personalWords.map { it.word to it.frequency }
        val shortcuts = personalWords.mapNotNull { w ->
            w.shortcutTrigger?.takeIf { it.isNotBlank() }?.let { it to w.word }
        }
        dictionary.setPersonalWords(wordFreqs, shortcuts)
        if (meterTurnedOff) {
            resetTypingSpeed()
        }
        _state.value = _state.value.copy(
            activeLayout = if (layoutChangedInSettings) prefs.activeLayout else _state.value.activeLayout,
            typingWpm = if (!prefs.showTypingSpeedMeter) 0 else _state.value.typingWpm
        )
        refreshSuggestions(_state.value.composingWord)
    }

    fun setLayout(layout: KeyboardLayoutKind, notifyHost: Boolean = true) {
        val changed = _state.value.activeLayout != layout
        commitComposingRaw()
        pendingAutocorrectSwap = null
        lastAutocorrectSwap = null
        if (changed) {
            aiJob?.cancel()
            aiJob = null
            smartReplyJob?.cancel()
            smartReplyJob = null
            smartReplyRequestId++
            resetTypingSpeed()
        }
        _state.value = _state.value.copy(
            activeLayout = layout,
            subPanel = KeyboardSubPanel.LETTERS,
            showLanguageQuickPicker = false,
            isShifted = if (changed) false else _state.value.isShifted,
            isCapsLock = if (changed) false else _state.value.isCapsLock,
            isAiRunning = if (changed) false else _state.value.isAiRunning,
            aiInlinePreview = if (changed) null else _state.value.aiInlinePreview,
            canApplyAiPreview = if (changed) false else _state.value.canApplyAiPreview,
            aiPreviewIsSmartReply = if (changed) false else _state.value.aiPreviewIsSmartReply,
            pendingClearAllConfirm = if (changed) false else _state.value.pendingClearAllConfirm,
            handwritingCandidates = if (changed) emptyList() else _state.value.handwritingCandidates,
            smartReplySelectedIndex = if (changed) null else _state.value.smartReplySelectedIndex,
            smartReplyState = if (changed && _state.value.smartReplyState is SmartReplyUiState.Loading) SmartReplyUiState.Idle else _state.value.smartReplyState,
            typingWpm = if (changed) 0 else _state.value.typingWpm
        )
        refreshSuggestions("")
        if (changed && notifyHost) {
            onLayoutChanged?.invoke(layout)
        }
    }

    fun selectLanguageSlot(layout: KeyboardLayoutKind) {
        setLayout(layout, notifyHost = true)
    }

    fun toggleLanguageQuickPicker(show: Boolean? = null) {
        _state.value = _state.value.copy(
            showLanguageQuickPicker = show ?: !_state.value.showLanguageQuickPicker
        )
    }

    fun cycleLayout(reverse: Boolean = false) {
        val slots = currentPrefs.activeLanguageSlots
            .ifEmpty { listOf(KeyboardLayoutKind.ENGLISH_QWERTY, KeyboardLayoutKind.BANGLA_PHONETIC) }
        val currentIdx = slots.indexOf(_state.value.activeLayout)
        val next = if (currentIdx < 0) {
            slots.first()
        } else {
            val step = if (reverse) -1 else 1
            slots[(currentIdx + step + slots.size) % slots.size]
        }
        setLayout(next)
    }

    fun setSubPanel(panel: KeyboardSubPanel, toolTabIndex: Int? = null) {
        _state.value = _state.value.copy(
            subPanel = panel,
            preferredToolTab = toolTabIndex ?: _state.value.preferredToolTab,
            showLanguageQuickPicker = false
        )
    }

    fun toggleShift() {
        val current = _state.value
        when {
            !current.isShifted -> _state.value = current.copy(isShifted = true, isCapsLock = false)
            current.isShifted && !current.isCapsLock -> _state.value = current.copy(isShifted = true, isCapsLock = true)
            else -> _state.value = current.copy(isShifted = false, isCapsLock = false)
        }
    }

    private fun isSingleComposingTokenChar(c: Char, inCalcMode: Boolean): Boolean {
        val isUnicodeMark = c.category == CharCategory.NON_SPACING_MARK ||
            c.category == CharCategory.COMBINING_SPACING_MARK ||
            c.category == CharCategory.ENCLOSING_MARK
        val isJoiner = c == '\u200C' || c == '\u200D'
        return c.isLetter() ||
            isUnicodeMark ||
            isJoiner ||
            c == '^' ||
            c == ':' ||
            c == ';' ||
            c == '/' ||
            (inCalcMode && (c.isDigit() || c in charArrayOf('=', '+', '-', '*', '.', '(', ')')))
    }

    fun onKeyTap(rawChar: String) {
        if (rawChar.isEmpty()) return
        lastAutocorrectSwap = null
        val t0 = System.nanoTime()
        val bridge = inputBridge ?: run {
            showInlineStatus("INPUT_CONNECTION_UNAVAILABLE: Host text field is not active.")
            return
        }
        val current = _state.value
        val ch = if (current.isShifted && rawChar.length == 1 && rawChar[0].isLetter()) {
            rawChar.uppercase()
        } else {
            rawChar
        }

        val inCalcMode = current.composingWord.startsWith("/calc", ignoreCase = true)
        val allComposingChars = ch.length in 1..4 && ch.all { isSingleComposingTokenChar(it, inCalcMode) }

        if (allComposingChars) {
            val nextComposing = current.composingWord + ch
            if (current.isPasswordProtected) {
                bridge.commitText(ch)
                cachedBeforeCursor = (cachedBeforeCursor + ch).takeLast(300)
                val nextShift = if (current.isShifted && !current.isCapsLock) false else current.isShifted
                val sample = recordLatencySample(System.nanoTime() - t0)
                val liveWpm = recordRealTypingWpm(ch.length)
                _state.value = current.copy(
                    composingWord = "",
                    isShifted = nextShift,
                    suggestions = emptyList(),
                    lastCommitLatencyMs = sample.displayMs,
                    lastCommitLatencyExactMs = sample.exactMs,
                    measuredKeystrokeCount = latencySamples,
                    avgCommitLatencyMs = sample.emaMs,
                    perfScorePercent = sample.scorePercent,
                    typingWpm = liveWpm
                )
            } else {
                bridge.setComposingText(nextComposing)
                val nextShift = if (current.isShifted && !current.isCapsLock) false else current.isShifted
                val suggestionLimit = if (currentPrefs.performanceModeEnabled) 2 else 3
                val nextSuggestions = if (!currentPrefs.suggestionsEnabled) {
                    emptyList()
                } else {
                    dictionary.suggestForPrefix(
                        prefix = nextComposing,
                        layout = current.activeLayout,
                        limit = suggestionLimit,
                        allowFuzzy = !currentPrefs.performanceModeEnabled
                    )
                }
                val sample = recordLatencySample(System.nanoTime() - t0)
                val liveWpm = recordRealTypingWpm(ch.length)
                // Single atomic state update per keystroke — zero cross-process IPC on typing hot path
                _state.value = current.copy(
                    composingWord = nextComposing,
                    isShifted = nextShift,
                    suggestions = nextSuggestions,
                    lastCommitLatencyMs = sample.displayMs,
                    lastCommitLatencyExactMs = sample.exactMs,
                    measuredKeystrokeCount = latencySamples,
                    avgCommitLatencyMs = sample.emaMs,
                    perfScorePercent = sample.scorePercent,
                    typingWpm = liveWpm
                )
            }
        } else {
            val committed = commitComposingSmartInternal()
            bridge.commitText(ch)
            val newBefore = ((if (committed != null) cachedBeforeCursor else cachedBeforeCursor) + ch).takeLast(300)
            cachedBeforeCursor = newBefore
            val sample = recordLatencySample(System.nanoTime() - t0)
            val liveWpm = recordRealTypingWpm(ch.length)
            // Single atomic state emission (was 4 separate emissions per punctuation keystroke!)
            val base = _state.value
            val perfMode = currentPrefs.performanceModeEnabled
            val nextSuggestions = if (base.isPasswordProtected || !currentPrefs.suggestionsEnabled || perfMode) {
                emptyList()
            } else {
                dictionary.predictNextWords(previousCommittedWord.orEmpty(), base.activeLayout, newBefore)
            }
            val assessment = SensitiveDataDetector.inspect(newBefore)
            _state.value = base.copy(
                composingWord = "",
                suggestions = nextSuggestions,
                contextualEmojis = if (!perfMode && !base.isPasswordProtected) dictionary.suggestContextualEmojis(newBefore) else base.contextualEmojis,
                languageDetection = if (!perfMode && !base.isPasswordProtected) LanguageDetector.detect(newBefore) else base.languageDetection,
                sensitiveWarning = if (assessment.hasSensitiveData) "Sensitive: ${assessment.categories.joinToString { it.label }}" else null,
                lastCommitLatencyMs = sample.displayMs,
                lastCommitLatencyExactMs = sample.exactMs,
                measuredKeystrokeCount = latencySamples,
                avgCommitLatencyMs = sample.emaMs,
                perfScorePercent = sample.scorePercent,
                typingWpm = liveWpm
            )
        }
    }

    fun onSpaceTap() {
        val bridge = inputBridge ?: run {
            showInlineStatus("INPUT_CONNECTION_UNAVAILABLE: Host text field is not active.")
            return
        }
        val t0 = System.nanoTime()
        val current = _state.value
        lastAutocorrectSwap = null
        pendingAutocorrectSwap = null
        if (current.composingWord.isNotEmpty()) {
            if (current.composingWord.startsWith("/calc=", ignoreCase = true)) {
                val expr = current.composingWord.substring(6)
                val res = CalculatorTool.evaluate(expr).getOrNull()
                if (res != null) {
                    val inserted = "$res "
                    bridge.commitText(inserted)
                    cachedBeforeCursor = (cachedBeforeCursor + inserted).takeLast(300)
                    val sample = recordLatencySample(System.nanoTime() - t0)
                    val liveWpm = recordRealTypingWpm(1)
                    val nextSuggestions = if (current.isPasswordProtected || currentPrefs.performanceModeEnabled) {
                        emptyList()
                    } else {
                        dictionary.predictNextWords(previousCommittedWord.orEmpty(), current.activeLayout, cachedBeforeCursor)
                    }
                    _state.value = current.copy(
                        composingWord = "",
                        suggestions = nextSuggestions,
                        lastCommitLatencyMs = sample.displayMs,
                        lastCommitLatencyExactMs = sample.exactMs,
                        measuredKeystrokeCount = latencySamples,
                        avgCommitLatencyMs = sample.emaMs,
                        perfScorePercent = sample.scorePercent,
                        typingWpm = liveWpm
                    )
                    return
                }
            }
            commitComposingSmartInternal()
        }
        bridge.commitText(" ")
        val newBefore = (cachedBeforeCursor + " ").takeLast(300)
        cachedBeforeCursor = newBefore
        pendingAutocorrectSwap?.let { (orig, resolved) ->
            lastAutocorrectSwap = orig to "$resolved "
            pendingAutocorrectSwap = null
        }
        val sample = recordLatencySample(System.nanoTime() - t0)
        val liveWpm = recordRealTypingWpm(1)
        val base = _state.value
        val perfMode = currentPrefs.performanceModeEnabled
        val nextSuggestions = if (base.isPasswordProtected || !currentPrefs.suggestionsEnabled || perfMode) {
            emptyList()
        } else {
            dictionary.predictNextWords(previousCommittedWord.orEmpty(), base.activeLayout, newBefore)
        }
        val assessment = SensitiveDataDetector.inspect(newBefore)
        _state.value = base.copy(
            composingWord = "",
            suggestions = nextSuggestions,
            contextualEmojis = if (!perfMode && !base.isPasswordProtected) dictionary.suggestContextualEmojis(newBefore) else base.contextualEmojis,
            languageDetection = if (!perfMode && !base.isPasswordProtected) LanguageDetector.detect(newBefore) else base.languageDetection,
            sensitiveWarning = if (assessment.hasSensitiveData) "Sensitive: ${assessment.categories.joinToString { it.label }}" else null,
            lastCommitLatencyMs = sample.displayMs,
            lastCommitLatencyExactMs = sample.exactMs,
            measuredKeystrokeCount = latencySamples,
            avgCommitLatencyMs = sample.emaMs,
            perfScorePercent = sample.scorePercent,
            typingWpm = liveWpm
        )
    }

    /**
     * Deletes one grapheme/mark/selection unit. Returns true if something was deleted,
     * or false when safely stopped at start-of-field / empty field (no wasted IPC).
     */
    fun onBackspaceTap(fastRepeat: Boolean = false): Boolean {
        val bridge = inputBridge ?: run {
            showInlineStatus("INPUT_CONNECTION_UNAVAILABLE: Host text field is not active.")
            return false
        }
        val current = _state.value
        if (current.composingWord.isNotEmpty()) {
            lastAutocorrectSwap = null
            val dropLen = trailingDeletionCodeUnitCount(current.composingWord)
            val trimmed = current.composingWord.dropLast(dropLen)
            if (trimmed.isEmpty()) {
                bridge.setComposingText("")
                bridge.finishComposing()
            } else {
                bridge.setComposingText(trimmed)
            }
            if (fastRepeat) {
                _state.value = current.copy(composingWord = trimmed, typingWpm = recordRealBackspaceWpm())
            } else {
                val nextSuggestions = if (!currentPrefs.suggestionsEnabled || current.isPasswordProtected) {
                    emptyList()
                } else if (trimmed.isNotEmpty()) {
                    dictionary.suggestForPrefix(
                        prefix = trimmed,
                        layout = current.activeLayout,
                        limit = if (currentPrefs.performanceModeEnabled) 2 else 3,
                        allowFuzzy = !currentPrefs.performanceModeEnabled
                    )
                } else {
                    dictionary.predictNextWords(previousCommittedWord.orEmpty(), current.activeLayout, cachedBeforeCursor)
                }
                _state.value = current.copy(
                    composingWord = trimmed,
                    suggestions = nextSuggestions,
                    typingWpm = recordRealBackspaceWpm()
                )
            }
            return true
        } else {
            // Selection delete takes precedence on single tap
            if (!fastRepeat && bridge.deleteSelection()) {
                lastAutocorrectSwap = null
                cachedBeforeCursor = bridge.getContextSnapshot().textBeforeCursor.takeLast(300)
                if (cachedBeforeCursor.isEmpty()) resetTypingSpeed()
                _state.value = _state.value.copy(typingWpm = if (cachedBeforeCursor.isEmpty()) 0 else recordRealBackspaceWpm())
                refreshSuggestions("", includeHeavyAnalysis = false)
                inspectContextPrivacy()
                return true
            }
            val before = if (cachedBeforeCursor.isNotEmpty()) {
                cachedBeforeCursor
            } else {
                // Re-sync once when cache drains (handles >300-char hold delete & empty-field stop)
                bridge.getContextSnapshot().textBeforeCursor.also { cachedBeforeCursor = it.takeLast(300) }
            }
            if (before.isEmpty()) {
                lastAutocorrectSwap = null
                resetTypingSpeed()
                if (_state.value.typingWpm != 0) _state.value = _state.value.copy(typingWpm = 0)
                // Safe empty stop — never fire wasted deleteSurrounding(1, 0) IPC at cursor index 0!
                return false
            }
            val swap = if (fastRepeat) null else lastAutocorrectSwap
            if (swap != null && before.endsWith(swap.second)) {
                lastAutocorrectSwap = null
                bridge.deleteSurrounding(swap.second.length, 0)
                bridge.commitText(swap.first)
                cachedBeforeCursor = (before.dropLast(swap.second.length) + swap.first).takeLast(300)
                refreshSuggestions("", includeHeavyAnalysis = false)
                inspectContextPrivacy()
                return true
            }
            lastAutocorrectSwap = null
            val deleteUnits = trailingDeletionCodeUnitCount(before).coerceAtMost(before.length)
            bridge.deleteSurrounding(deleteUnits, 0)
            cachedBeforeCursor = before.dropLast(deleteUnits)
            val nextWpm = if (cachedBeforeCursor.isEmpty()) {
                resetTypingSpeed(); 0
            } else {
                recordRealBackspaceWpm()
            }
            if (_state.value.typingWpm != nextWpm) {
                _state.value = _state.value.copy(typingWpm = nextWpm)
            }
            if (!fastRepeat) {
                refreshSuggestions("", includeHeavyAnalysis = false)
                inspectContextPrivacy()
            }
            return true
        }
    }

    fun onBackspaceHoldEnded() {
        val bridge = inputBridge ?: return
        if (_state.value.composingWord.isEmpty()) {
            cachedBeforeCursor = bridge.getContextSnapshot().textBeforeCursor.takeLast(300)
        }
        refreshSuggestions(_state.value.composingWord, includeHeavyAnalysis = true)
        inspectContextPrivacy()
    }

    fun onBackspaceWord() {
        val bridge = inputBridge ?: return
        val current = _state.value
        if (current.composingWord.isNotEmpty()) {
            bridge.setComposingText("")
            bridge.finishComposing()
            _state.value = current.copy(composingWord = "")
            refreshSuggestions("", includeHeavyAnalysis = false)
            return
        }
        if (bridge.deleteSelection()) {
            cachedBeforeCursor = bridge.getContextSnapshot().textBeforeCursor.takeLast(300)
            refreshSuggestions("", includeHeavyAnalysis = true)
            inspectContextPrivacy()
            return
        }
        val before = bridge.getContextSnapshot().textBeforeCursor
        if (before.isEmpty()) {
            cachedBeforeCursor = ""
            return
        }
        var idx = before.length
        while (idx > 0 && before[idx - 1].isWhitespace()) idx--
        while (idx > 0 && !before[idx - 1].isWhitespace()) idx--
        // Never split a surrogate pair or ZWJ sequence at the word boundary
        if (idx > 0 && idx < before.length && Character.isLowSurrogate(before[idx]) && Character.isHighSurrogate(before[idx - 1])) {
            idx--
        }
        while (idx > 0 && before[idx - 1] == '\u200D') {
            idx--
            if (idx > 0 && Character.isLowSurrogate(before[idx - 1]) && idx >= 2 && Character.isHighSurrogate(before[idx - 2])) {
                idx -= 2
            } else if (idx > 0) {
                idx--
            }
        }
        val deleteCount = (before.length - idx).coerceIn(1, before.length)
        bridge.deleteSurrounding(deleteCount, 0)
        cachedBeforeCursor = before.dropLast(deleteCount).takeLast(300)
        val nextWpm = if (cachedBeforeCursor.isEmpty()) {
            resetTypingSpeed(); 0
        } else {
            var updated = 0
            repeat(deleteCount.coerceAtMost(32)) { updated = recordRealBackspaceWpm() }
            updated
        }
        _state.value = _state.value.copy(typingWpm = nextWpm)
        refreshSuggestions("", includeHeavyAnalysis = true)
        inspectContextPrivacy()
    }

    fun onMoveCursor(delta: Int) {
        if (delta == 0) return
        lastAutocorrectSwap = null
        commitComposingRaw()
        inputBridge?.moveCursor(delta)
    }

    fun onSelectAll() {
        commitComposingRaw()
        val ok = inputBridge?.selectAllText() ?: false
        if (ok) {
            showInlineStatus("All text selected.")
        }
    }

    fun onEnterTap() {
        val bridge = inputBridge ?: run {
            showInlineStatus("INPUT_CONNECTION_UNAVAILABLE: Host text field is not active.")
            return
        }
        lastAutocorrectSwap = null
        commitComposingSmart()
        bridge.performEnter()
        cachedBeforeCursor = (cachedBeforeCursor + "\n").takeLast(300)
        val liveWpm = recordRealTypingWpm(1)
        _state.value = _state.value.copy(typingWpm = liveWpm)
        refreshSuggestions("", includeHeavyAnalysis = true)
        inspectContextPrivacy()
    }

    fun onSuggestionTap(word: String) {
        val bridge = inputBridge ?: return
        lastAutocorrectSwap = null
        bridge.commitText("$word ")
        cachedBeforeCursor = (cachedBeforeCursor + "$word ").takeLast(300)
        learnIfAllowed(word)
        previousCommittedWord = word
        _state.value = _state.value.copy(composingWord = "")
        refreshSuggestions("", includeHeavyAnalysis = true)
        inspectContextPrivacy()
    }

    fun onSwipeCompleted(points: List<SwipePoint>) {
        if (!currentPrefs.swipeTypingEnabled) return
        val bridge = inputBridge ?: return
        if (_state.value.isPasswordProtected) return
        val candidates = SwipeGestureDecoder.decodePath(points, dictionary, _state.value.activeLayout)
        if (candidates.isNotEmpty()) {
            val best = candidates.first()
            if (_state.value.composingWord.isNotEmpty()) {
                commitComposingRaw()
                bridge.commitText(" ")
                cachedBeforeCursor = (cachedBeforeCursor + " ").takeLast(300)
            }
            bridge.commitText("$best ")
            cachedBeforeCursor = (cachedBeforeCursor + "$best ").takeLast(300)
            learnIfAllowed(best)
            previousCommittedWord = best
            val liveWpm = recordRealTypingWpm(best.length + 1)
            _state.value = _state.value.copy(
                suggestions = candidates,
                composingWord = "",
                typingWpm = liveWpm
            )
        }
    }

    fun onExternalSelectionCleared() {
        cachedBeforeCursor = inputBridge?.getContextSnapshot()?.textBeforeCursor?.takeLast(300).orEmpty()
        if (_state.value.composingWord.isNotEmpty()) {
            _state.value = _state.value.copy(composingWord = "")
            refreshSuggestions("", includeHeavyAnalysis = false)
        }
    }

    fun onHandwritingStrokes(strokes: List<List<SwipePoint>>) {
        val candidates = HandwritingRecognizer.recognizeStrokes(strokes)
        _state.value = _state.value.copy(handwritingCandidates = candidates)
    }

    fun commitTextDirect(text: String) {
        val bridge = inputBridge ?: return
        lastAutocorrectSwap = null
        val hadPendingComposing = _state.value.composingWord.isNotEmpty()
        commitComposingRaw()
        val needsBoundarySpace = hadPendingComposing &&
            text.isNotEmpty() &&
            !text.first().isWhitespace() &&
            cachedBeforeCursor.isNotEmpty() &&
            !cachedBeforeCursor.last().isWhitespace() &&
            text.first() !in charArrayOf(',', '.', '!', '?', ';', ':', ')', ']', '}', '।', '،', '؛', '؟')
        val toInsert = if (needsBoundarySpace) " $text" else text
        bridge.commitText(toInsert)
        cachedBeforeCursor = (cachedBeforeCursor + toInsert).takeLast(300)
        refreshSuggestions("", includeHeavyAnalysis = true)
        inspectContextPrivacy()
    }

    fun replaceFullTextInSandboxOrSelection(newText: String) {
        val bridge = inputBridge ?: return
        if (aiStartHostEpoch != -1L && aiStartHostEpoch != hostAttachEpoch) {
            showInlineStatus("Input field changed — canceled stale AI replacement.")
            return
        }
        bridge.finishComposing()
        val snap = bridge.getContextSnapshot()
        if (aiStartHostEpoch != -1L) {
            val currentContent = (snap.textBeforeCursor + snap.textAfterCursor).trim()
            val expectedContent = aiSourceSnapshotText?.trim()
            val layoutDrifted = aiStartLayout != null && aiStartLayout != _state.value.activeLayout
            if ((expectedContent != null && currentContent != expectedContent) || layoutDrifted) {
                aiSourceSnapshotText = null
                aiStartLayout = null
                showInlineStatus("Draft or language changed after AI started — canceled stale replacement.")
                return
            }
        }
        if (snap.textBeforeCursor.length >= 290 || snap.textAfterCursor.length >= 90) {
            if (bridge.selectAllText()) {
                bridge.commitText(newText)
            } else {
                bridge.deleteSurrounding(snap.textBeforeCursor.length, snap.textAfterCursor.length)
                bridge.commitText(newText)
            }
        } else {
            bridge.deleteSurrounding(snap.textBeforeCursor.length, snap.textAfterCursor.length)
            bridge.commitText(newText)
        }
        aiStartHostEpoch = -1L
        aiSourceSnapshotText = null
        aiStartLayout = null
        cachedBeforeCursor = newText.takeLast(300)
        _state.value = _state.value.copy(
            composingWord = "",
            aiInlinePreview = null,
            canApplyAiPreview = false
        )
        refreshSuggestions("", includeHeavyAnalysis = true)
        inspectContextPrivacy()
    }

    fun runInlineAiAction(actionType: String, customPrompt: String? = null) {
        val bridge = inputBridge ?: return
        val snap = bridge.getContextSnapshot()
        if (snap.isPasswordField || _state.value.isPasswordProtected) {
            _state.value = _state.value.copy(
                isAiRunning = false,
                aiInlinePreview = "Blocked: AI actions are disabled in password fields.",
                canApplyAiPreview = false
            )
            return
        }
        if (actionType == "Translate" && !currentPrefs.translationEnabled) {
            _state.value = _state.value.copy(
                isAiRunning = false,
                aiInlinePreview = "Translation is turned OFF in Settings.",
                canApplyAiPreview = false
            )
            return
        }
        val sourceText = (snap.textBeforeCursor + snap.textAfterCursor).trim()

        if (actionType == "Ask AI") {
            val askQ = customPrompt?.trim().orEmpty()
            if (askQ.isBlank()) {
                showInlineStatus("Enter a question or prompt in the Ask AI bar.")
                return
            }
            if (askQ.startsWith("/calc ", ignoreCase = true)) {
                val evalResult = CalculatorTool.evaluate(askQ.drop(6))
                aiStartHostEpoch = hostAttachEpoch
                aiSourceSnapshotText = sourceText
                aiStartLayout = _state.value.activeLayout
                _state.value = _state.value.copy(
                    aiInlinePreview = evalResult.getOrElse { "Calc error: ${it.message}" },
                    canApplyAiPreview = evalResult.isSuccess
                )
                return
            }
            val effectivePrompt = if (sourceText.isNotBlank()) {
                "User request: $askQ\nContext draft:\n$sourceText"
            } else askQ
            dispatchInlineGemini("Ask AI", AiTaskKind.REPLY_AND_INTENT, effectivePrompt, effectivePrompt, snap.isPasswordField, sourceText)
            return
        }

        if (sourceText.isBlank()) {
            _state.value = _state.value.copy(
                aiInlinePreview = "Type some text first to apply $actionType.",
                canApplyAiPreview = false
            )
            return
        }

        if (actionType == "Banglish") {
            aiStartHostEpoch = hostAttachEpoch
            aiSourceSnapshotText = sourceText
            aiStartLayout = _state.value.activeLayout
            val converted = BanglishTransliterator.transliterateSentence(sourceText)
            _state.value = _state.value.copy(aiInlinePreview = converted, canApplyAiPreview = true)
            PrivacyAuditLog.record("Inline Banglish", AuditRoute.ON_DEVICE_ONLY, "Transliterated locally")
            return
        }

        if (actionType == "Calc" || sourceText.startsWith("/calc ", ignoreCase = true)) {
            aiStartHostEpoch = hostAttachEpoch
            aiSourceSnapshotText = sourceText
            aiStartLayout = _state.value.activeLayout
            val expr = if (sourceText.startsWith("/calc ", ignoreCase = true)) sourceText.drop(6) else sourceText
            val evalResult = CalculatorTool.evaluate(expr)
            _state.value = _state.value.copy(
                aiInlinePreview = evalResult.getOrElse { "Calc error: ${it.message}" },
                canApplyAiPreview = evalResult.isSuccess
            )
            return
        }

        val (taskKind, prompt) = when (actionType) {
            "Rewrite" -> AiTaskKind.TONE_REWRITE to "Rewrite this text cleanly and naturally while keeping its exact meaning:\n$sourceText"
            "Grammar", "Grammar Fix" -> AiTaskKind.QUICK_GRAMMAR_FIX to "Fix only spelling and grammar errors in this text. Return only the corrected text:\n$sourceText"
            "Spell Fix" -> AiTaskKind.QUICK_GRAMMAR_FIX to "Fix spelling and punctuation errors accurately while preserving Bangla/English/Banglish script:\n$sourceText"
            "Translate" -> AiTaskKind.TRANSLATION to "Detect the language. If Bangla or Banglish, translate to natural English. If English or other, translate to natural Bangla. Return only the translation:\n$sourceText"
            "Shorten" -> AiTaskKind.TONE_REWRITE to "Make this text concise and direct without losing key meaning:\n$sourceText"
            "Expand" -> AiTaskKind.LONG_FORM_WRITER to "Expand this draft into a clear, rich, well-structured message:\n$sourceText"
            "Summarize" -> AiTaskKind.LONG_FORM_WRITER to "Summarize the key points clearly in 1-3 crisp sentences:\n$sourceText"
            "Formal" -> AiTaskKind.TONE_REWRITE to "Rewrite in a formal, executive tone:\n$sourceText"
            "Professional", "Tone" -> AiTaskKind.TONE_REWRITE to "Make this message polite, warm, and professional. Return only the improved message:\n$sourceText"
            "Friendly" -> AiTaskKind.TONE_REWRITE to "Rewrite in a warm, friendly tone:\n$sourceText"
            "Casual" -> AiTaskKind.TONE_REWRITE to "Rewrite in a relaxed, natural casual tone:\n$sourceText"
            "Polite" -> AiTaskKind.TONE_REWRITE to "Rewrite politely and respectfully:\n$sourceText"
            "Creative" -> AiTaskKind.LONG_FORM_WRITER to "Rewrite creatively with vivid phrasing:\n$sourceText"
            "Explain" -> AiTaskKind.REPLY_AND_INTENT to "Explain this concept or message clearly and simply:\n$sourceText"
            "Improve" -> AiTaskKind.TONE_REWRITE to "Polish clarity, flow, and vocabulary of this text:\n$sourceText"
            "Generate Reply" -> AiTaskKind.REPLY_AND_INTENT to "Generate a concise, context-appropriate reply to this message:\n$sourceText"
            "Verify" -> AiTaskKind.FACT_VERIFICATION to "Briefly verify grammar, clarity, and factual soundness of this text in 1-2 crisp lines, then provide a refined version:\n$sourceText"
            else -> AiTaskKind.REPLY_AND_INTENT to "Help complete or improve this message concisely:\n$sourceText"
        }

        dispatchInlineGemini("IME $actionType", taskKind, prompt, sourceText, snap.isPasswordField, sourceText)
    }

    private fun dispatchInlineGemini(
        actionName: String,
        taskKind: AiTaskKind,
        prompt: String,
        userContentToInspect: String,
        isPasswordField: Boolean,
        sourceSnapshot: String = userContentToInspect
    ) {
        val guard = PrivacyGuardConfig(
            allowCloudAi = currentPrefs.isCloudAiPermitted(),
            incognitoMode = currentPrefs.incognitoMode ||
                currentPrefs.operatingMode == UserOperatingMode.PRIVATE ||
                isPasswordField,
            autoBlockSensitiveData = currentPrefs.autoBlockSensitiveData
        )

        val capturedEpoch = hostAttachEpoch
        aiStartHostEpoch = capturedEpoch
        aiSourceSnapshotText = sourceSnapshot
        aiStartLayout = _state.value.activeLayout
        aiJob?.cancel()
        aiJob = scope.launch(Dispatchers.Main) {
            _state.value = _state.value.copy(
                isAiRunning = true,
                aiInlinePreview = "Thinking...",
                canApplyAiPreview = false
            )
            geminiAiService.streamTextTask(
                actionName = actionName,
                taskKind = taskKind,
                prompt = prompt,
                userContentToInspect = userContentToInspect,
                guard = guard
            ).collect { event ->
                if (hostAttachEpoch != capturedEpoch) return@collect
                when (event) {
                    is AiStreamEvent.Partial -> _state.value = _state.value.copy(
                        aiInlinePreview = event.accumulated,
                        canApplyAiPreview = false
                    )
                    is AiStreamEvent.Completed -> _state.value = _state.value.copy(
                        isAiRunning = false,
                        aiInlinePreview = event.text,
                        canApplyAiPreview = event.text.isNotBlank()
                    )
                    is AiStreamEvent.Blocked -> _state.value = _state.value.copy(
                        isAiRunning = false,
                        aiInlinePreview = event.reason,
                        canApplyAiPreview = false
                    )
                    is AiStreamEvent.Error -> _state.value = _state.value.copy(
                        isAiRunning = false,
                        aiInlinePreview = event.message,
                        canApplyAiPreview = false
                    )
                }
            }
        }
    }

    fun beginVoiceAiPreview(statusHeader: String, sourceSnapshot: String): Long {
        val captured = hostAttachEpoch
        aiStartHostEpoch = captured
        aiSourceSnapshotText = sourceSnapshot
        aiStartLayout = _state.value.activeLayout
        _state.value = _state.value.copy(
            isAiRunning = true,
            aiInlinePreview = statusHeader,
            canApplyAiPreview = false
        )
        return captured
    }

    fun showInlineAiResult(
        text: String,
        expectedEpoch: Long,
        canApply: Boolean = text.isNotBlank()
    ): Boolean {
        if (expectedEpoch != -1L && expectedEpoch != hostAttachEpoch) {
            return false
        }
        _state.value = _state.value.copy(
            isAiRunning = false,
            aiInlinePreview = text,
            canApplyAiPreview = canApply && !_state.value.isPasswordProtected,
            aiPreviewIsSmartReply = false
        )
        return true
    }

    fun showInlineStatus(message: String) {
        _state.value = _state.value.copy(
            isAiRunning = false,
            aiInlinePreview = message,
            canApplyAiPreview = false,
            aiPreviewIsSmartReply = false,
            pendingClearAllConfirm = false
        )
    }

    fun requestClearAllConfirmation() {
        aiJob?.cancel()
        _state.value = _state.value.copy(
            isAiRunning = false,
            aiInlinePreview = "Clear all text in this input field?",
            canApplyAiPreview = false,
            aiPreviewIsSmartReply = false,
            pendingClearAllConfirm = true
        )
    }

    fun confirmPendingClearAll(): Boolean {
        val bridge = inputBridge ?: run {
            showInlineStatus("INPUT_CONNECTION_UNAVAILABLE: Host text field is not active.")
            return false
        }
        bridge.finishComposing()
        val selectedAll = bridge.selectAllText()
        if (selectedAll) {
            bridge.commitText("")
        } else {
            val snap = bridge.getContextSnapshot()
            if (snap.textBeforeCursor.isNotEmpty() || snap.textAfterCursor.isNotEmpty()) {
                bridge.deleteSurrounding(snap.textBeforeCursor.length, snap.textAfterCursor.length)
            }
        }
        cachedBeforeCursor = ""
        pendingAutocorrectSwap = null
        lastAutocorrectSwap = null
        resetTypingSpeed()
        _state.value = _state.value.copy(
            composingWord = "",
            isAiRunning = false,
            aiInlinePreview = "Cleared input field.",
            canApplyAiPreview = false,
            aiPreviewIsSmartReply = false,
            pendingClearAllConfirm = false,
            typingWpm = 0
        )
        refreshSuggestions("", includeHeavyAnalysis = true)
        return true
    }

    fun dismissAiPreview() {
        aiJob?.cancel()
        if (_state.value.aiPreviewIsSmartReply) {
            smartReplyRequestId++
        }
        _state.value = _state.value.copy(
            isAiRunning = false,
            aiInlinePreview = null,
            canApplyAiPreview = false,
            aiPreviewIsSmartReply = false,
            pendingClearAllConfirm = false
        )
    }

    fun setShowSmartReplyTab(show: Boolean) {
        _state.value = _state.value.copy(showSmartReplyTab = show)
    }

    fun setSmartReplySourceText(text: String, resetEmailMode: Boolean = false) {
        val isEmailApp = !_state.value.isPasswordProtected && SmartReplyContextDetector.isEmailHostApp(_state.value.hostPackageName)
        val looksEmail = SmartReplyContextDetector.looksLikeEmail(text)
        val nextIsEmail = when {
            _state.value.isPasswordProtected -> false
            text.isBlank() -> isEmailApp
            resetEmailMode -> looksEmail || isEmailApp
            else -> _state.value.smartReplyIsEmail || looksEmail || isEmailApp
        }
        _state.value = _state.value.copy(
            smartReplySourceText = text.take(2000),
            smartReplyIsEmail = nextIsEmail,
            smartReplySelectedIndex = null
        )
    }

    fun setSmartReplyLanguage(choice: ReplyLanguageChoice) {
        val changed = _state.value.smartReplyLanguage != choice
        _state.value = _state.value.copy(smartReplyLanguage = choice)
        if (changed && _state.value.smartReplySourceText.isNotBlank() &&
            (_state.value.smartReplyState is SmartReplyUiState.Success || _state.value.smartReplyState is SmartReplyUiState.Error)
        ) {
            generateSmartReplies()
        }
    }

    fun setSmartReplyStyle(choice: ReplyStyleChoice) {
        val changed = _state.value.smartReplyStyle != choice
        _state.value = _state.value.copy(smartReplyStyle = choice)
        if (changed && _state.value.smartReplySourceText.isNotBlank() &&
            (_state.value.smartReplyState is SmartReplyUiState.Success || _state.value.smartReplyState is SmartReplyUiState.Error)
        ) {
            generateSmartReplies()
        }
    }

    fun setSmartReplyEmailMode(isEmail: Boolean) {
        _state.value = _state.value.copy(smartReplyIsEmail = isEmail)
    }

    fun loadAuthorizedContextForSmartReply(clipboardText: String?): Boolean {
        val isIncognitoOrPrivate = currentPrefs.incognitoMode || currentPrefs.operatingMode == UserOperatingMode.PRIVATE
        val clipDecision = SensitiveDataDetector.evaluateSmartReplyClipboard(
            rawText = clipboardText,
            isPasswordField = _state.value.isPasswordProtected,
            isIncognitoOrPrivate = isIncognitoOrPrivate,
            isMarkedSensitiveByOs = false,
            autoBlockSensitiveData = currentPrefs.autoBlockSensitiveData
        )
        if (clipDecision is com.example.core.security.ClipboardPrivacyDecision.Blocked) {
            _state.value = _state.value.copy(
                smartReplySourceText = "",
                smartReplyState = SmartReplyUiState.Blocked(clipDecision.reason)
            )
            return false
        }
        val allowedClip = (clipDecision as? com.example.core.security.ClipboardPrivacyDecision.Allowed)?.text
        val fieldDraft = currentDraftText()
        val chosen = allowedClip ?: fieldDraft
        if (chosen.isBlank()) {
            _state.value = _state.value.copy(
                smartReplyState = SmartReplyUiState.Error(
                    "EMPTY_MESSAGE_CONTEXT: Select, Share or Paste the message text to generate Smart Reply."
                )
            )
            return false
        }
        setSmartReplySourceText(chosen, resetEmailMode = true)
        _state.value = _state.value.copy(smartReplyState = SmartReplyUiState.Idle)
        return true
    }

    fun selectSmartReplyForPreview(index: Int) {
        val success = _state.value.smartReplyState as? SmartReplyUiState.Success ?: return
        val option = success.response.replies.getOrNull(index) ?: return
        aiStartHostEpoch = hostAttachEpoch
        aiSourceSnapshotText = currentDraftText()
        aiStartLayout = _state.value.activeLayout
        _state.value = _state.value.copy(
            smartReplySelectedIndex = index,
            aiInlinePreview = option.text,
            canApplyAiPreview = !_state.value.isPasswordProtected,
            aiPreviewIsSmartReply = true,
            isAiRunning = false
        )
    }

    fun applySmartReplyText(replyText: String): Boolean {
        val clean = replyText.trim()
        if (clean.isEmpty()) return false
        if (_state.value.isPasswordProtected) {
            showInlineStatus("Blocked: Smart Reply cannot be inserted into password fields.")
            return false
        }
        if (_state.value.aiPreviewIsSmartReply && aiStartHostEpoch != -1L && aiStartHostEpoch != hostAttachEpoch) {
            showInlineStatus("Input field changed — canceled stale Smart Reply apply.")
            return false
        }
        val nowMs = System.currentTimeMillis()
        if (lastAppliedSmartReplyEpoch == hostAttachEpoch &&
            lastAppliedSmartReplyText == clean &&
            (nowMs - lastAppliedSmartReplyAtMs) in 0L..1_200L
        ) {
            return false
        }
        val bridge = inputBridge ?: run {
            showInlineStatus("INPUT_CONNECTION_UNAVAILABLE: Host text field is not active.")
            return false
        }
        // Preserve any active composing text & existing draft; insert smart word-boundary spacing for Unicode/Bangla/Arabic/English/emoji
        bridge.finishComposing()
        val before = runCatching { bridge.getContextSnapshot().textBeforeCursor }.getOrNull() ?: cachedBeforeCursor
        val needsLeadingSpace = before.isNotEmpty() &&
            !before.last().isWhitespace() &&
            before.last() !in charArrayOf('(', '[', '{', '"', '\'', '“', '‘', '/', '-', '—', '।') &&
            clean.first() !in charArrayOf(',', '.', '!', '?', ';', ':', ')', ']', '}', '।', '،', '؛', '؟')
        val textToInsert = if (needsLeadingSpace) " $clean" else clean
        bridge.commitText(textToInsert)
        lastAppliedSmartReplyText = clean
        lastAppliedSmartReplyAtMs = nowMs
        lastAppliedSmartReplyEpoch = hostAttachEpoch
        aiStartHostEpoch = -1L
        cachedBeforeCursor = (before + textToInsert).takeLast(300)
        _state.value = _state.value.copy(
            composingWord = "",
            aiInlinePreview = null,
            canApplyAiPreview = false,
            aiPreviewIsSmartReply = false,
            pendingClearAllConfirm = false,
            smartReplySelectedIndex = null
        )
        refreshSuggestions("", includeHeavyAnalysis = true)
        inspectContextPrivacy()
        return true
    }

    fun cancelSmartReplyRequest() {
        smartReplyRequestId++
        smartReplyJob?.cancel()
        smartReplyJob = null
        if (_state.value.smartReplyState is SmartReplyUiState.Loading) {
            _state.value = _state.value.copy(
                smartReplyState = SmartReplyUiState.Idle,
                smartReplySelectedIndex = null
            )
        }
    }

    fun clearSmartReply() {
        smartReplyRequestId++
        smartReplyJob?.cancel()
        smartReplyJob = null
        val clearPreview = _state.value.aiPreviewIsSmartReply
        _state.value = _state.value.copy(
            smartReplySourceText = "",
            smartReplySelectedIndex = null,
            smartReplyState = SmartReplyUiState.Idle,
            aiInlinePreview = if (clearPreview) null else _state.value.aiInlinePreview,
            canApplyAiPreview = if (clearPreview) false else _state.value.canApplyAiPreview,
            aiPreviewIsSmartReply = if (clearPreview) false else _state.value.aiPreviewIsSmartReply
        )
    }

    fun generateSmartReplies(
        incomingOverride: String? = null,
        emailIntent: EmailQuickIntent? = null
    ) {
        if (!currentPrefs.smartReplyEnabled) {
            _state.value = _state.value.copy(
                smartReplyState = SmartReplyUiState.Blocked(
                    "Smart Reply is turned OFF in Settings."
                )
            )
            return
        }
        if (_state.value.isPasswordProtected) {
            _state.value = _state.value.copy(
                smartReplyState = SmartReplyUiState.Blocked(
                    "Blocked: Smart Reply is disabled in password fields."
                )
            )
            return
        }
        val rawIncoming = (incomingOverride ?: _state.value.smartReplySourceText)
            .trim()
            .ifBlank { currentDraftText() }
        if (rawIncoming.isBlank()) {
            _state.value = _state.value.copy(
                smartReplyState = SmartReplyUiState.Error(
                    "EMPTY_MESSAGE_CONTEXT: Select, Share or Paste the message text to generate Smart Reply."
                )
            )
            return
        }
        val isEmailApp = SmartReplyContextDetector.isEmailHostApp(_state.value.hostPackageName)
        val isEmail = _state.value.smartReplyIsEmail || emailIntent != null || isEmailApp || SmartReplyContextDetector.looksLikeEmail(rawIncoming)
        val langChoice = _state.value.smartReplyLanguage
        val styleChoice = _state.value.smartReplyStyle
        val guard = PrivacyGuardConfig(
            allowCloudAi = currentPrefs.isCloudAiPermitted(),
            incognitoMode = currentPrefs.incognitoMode ||
                currentPrefs.operatingMode == UserOperatingMode.PRIVATE ||
                _state.value.isPasswordProtected,
            autoBlockSensitiveData = currentPrefs.autoBlockSensitiveData
        )
        val capturedEpoch = hostAttachEpoch
        val capturedRequestId = ++smartReplyRequestId
        smartReplyJob?.cancel()
        smartReplyJob = scope.launch(Dispatchers.Main) {
            _state.value = _state.value.copy(
                smartReplySourceText = rawIncoming,
                smartReplyIsEmail = isEmail,
                smartReplySelectedIndex = null,
                smartReplyState = SmartReplyUiState.Loading
            )
            val kbLangHint = currentPrefs.preferredLanguageLabel(_state.value.activeLayout)
            val result = try {
                withTimeout(38_000L) {
                    geminiAiService.generateSmartReplies(
                        incomingMessage = rawIncoming,
                        isEmailContext = isEmail,
                        languageChoice = langChoice,
                        styleChoice = styleChoice,
                        emailIntent = emailIntent,
                        guard = guard,
                        keyboardLanguageHint = kbLangHint
                    )
                }
            } catch (toe: TimeoutCancellationException) {
                Result.failure(IllegalStateException("Smart Reply timed out. Please retry."))
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
            if (hostAttachEpoch != capturedEpoch ||
                smartReplyRequestId != capturedRequestId ||
                _state.value.isPasswordProtected
            ) return@launch
            _state.value = _state.value.copy(
                smartReplyState = result.fold(
                    onSuccess = { SmartReplyUiState.Success(it) },
                    onFailure = { err ->
                        if (err is PrivacyBlockedAiException) {
                            SmartReplyUiState.Blocked(err.message ?: "Blocked by privacy controls.")
                        } else {
                            SmartReplyUiState.Error(err.message ?: "Smart Reply generation failed.")
                        }
                    }
                )
            )
        }
    }

    private fun commitComposingSmartInternal(): String? {
        val bridge = inputBridge ?: return null
        val word = _state.value.composingWord
        if (word.isEmpty()) return null

        val layout = _state.value.activeLayout
        val fieldSuppressesAutocorrect = _state.value.isStructuredNoCorrectField ||
            (currentPrefs.operatingMode == UserOperatingMode.DEVELOPER && layout == KeyboardLayoutKind.ENGLISH_QWERTY)
        val autocorrectAllowed = !fieldSuppressesAutocorrect &&
            currentPrefs.autocorrectEnabled &&
            currentPrefs.isAutocorrectEnabledFor(layout)
        val shortcutExpansion = if (_state.value.isStructuredNoCorrectField || _state.value.isPasswordProtected) {
            null
        } else {
            dictionary.resolveShortcut(word)
        }
        val resolved = shortcutExpansion ?: when (layout) {
            KeyboardLayoutKind.BANGLA_PHONETIC ->
                if (_state.value.isStructuredNoCorrectField) word else BanglishTransliterator.transliterateWord(word)
            KeyboardLayoutKind.BANGLISH_HYBRID,
            KeyboardLayoutKind.ENGLISH_QWERTY,
            KeyboardLayoutKind.BANGLA_FIXED,
            KeyboardLayoutKind.BANGLA_PROVAT,
            KeyboardLayoutKind.BANGLA_NATIONAL,
            KeyboardLayoutKind.BANGLA_CUSTOM,
            KeyboardLayoutKind.HINDI_DEVANAGARI,
            KeyboardLayoutKind.ARABIC_STANDARD -> {
                if (autocorrectAllowed) dictionary.autocorrectWord(word, layout) else word
            }
        }
        bridge.commitText(resolved)
        cachedBeforeCursor = (cachedBeforeCursor + resolved).takeLast(300)
        if (resolved != word && !layout.name.startsWith("BANGLA_PHONETIC")) {
            pendingAutocorrectSwap = word to resolved
        } else {
            pendingAutocorrectSwap = null
        }
        learnIfAllowed(resolved)
        previousCommittedWord = resolved
        return resolved
    }

    private fun commitComposingSmart() {
        val resolved = commitComposingSmartInternal()
        if (resolved != null) {
            _state.value = _state.value.copy(composingWord = "")
        }
    }

    private fun commitComposingRaw() {
        val bridge = inputBridge ?: return
        val word = _state.value.composingWord
        if (word.isNotEmpty()) {
            bridge.commitText(word)
            cachedBeforeCursor = (cachedBeforeCursor + word).takeLast(300)
            _state.value = _state.value.copy(composingWord = "")
        }
    }

    private fun learnIfAllowed(word: String) {
        val clean = word.trim()
        if (clean.length < 2) return
        if (!currentPrefs.incognitoMode &&
            currentPrefs.allowStyleLearning &&
            currentPrefs.operatingMode != UserOperatingMode.PRIVATE &&
            !_state.value.isPasswordProtected &&
            !_state.value.isLearningRestrictedByHost
        ) {
            if (!SensitiveDataDetector.inspect(clean).hasSensitiveData) {
                dictionary.learnWord(clean, previousCommittedWord)
                scope.launch(Dispatchers.IO) { onLearnWord(clean) }
            }
        }
    }

    private fun refreshSuggestions(prefix: String, includeHeavyAnalysis: Boolean = false) {
        val current = _state.value
        if (current.isPasswordProtected || !currentPrefs.suggestionsEnabled) {
            _state.value = current.copy(suggestions = emptyList())
            return
        }
        val perfMode = currentPrefs.performanceModeEnabled
        val fullBefore = cachedBeforeCursor
        val list = if (perfMode) {
            if (prefix.isNotEmpty()) {
                dictionary.suggestForPrefix(prefix, current.activeLayout, limit = 2)
            } else {
                emptyList()
            }
        } else if (prefix.isNotEmpty()) {
            dictionary.suggestForPrefix(prefix, current.activeLayout, limit = 3)
        } else {
            dictionary.predictNextWords(previousCommittedWord.orEmpty(), current.activeLayout, fullBefore)
        }
        if (includeHeavyAnalysis && !perfMode) {
            val fullText = fullBefore + prefix
            _state.value = current.copy(
                suggestions = list,
                contextualEmojis = dictionary.suggestContextualEmojis(fullText),
                languageDetection = LanguageDetector.detect(fullText)
            )
        } else {
            _state.value = current.copy(suggestions = list)
        }
    }

    private fun inspectContextPrivacy() {
        val text = cachedBeforeCursor
        val assessment = SensitiveDataDetector.inspect(text)
        _state.value = _state.value.copy(
            sensitiveWarning = if (assessment.hasSensitiveData) {
                "Sensitive: ${assessment.categories.joinToString { it.label }}"
            } else null
        )
    }

    companion object {
        private val breakIteratorLocal = ThreadLocal.withInitial { BreakIterator.getCharacterInstance() }

        /**
         * Returns the exact UTF-16 Char count of the trailing Unicode grapheme cluster
         * or emoji sequence (surrogate pairs, VS-16, skin tones, ZWJ chains, flag pairs),
         * while allowing single-mark backspace on Indic vowel signs/nukta/halant.
         */
        fun trailingDeletionCodeUnitCount(text: String): Int {
            if (text.isEmpty()) return 0
            val lastIdx = text.length - 1
            val lastChar = text[lastIdx]

            // 0. Zero-allocation fast path for ASCII printable characters (not trailing a ZWJ)
            if (lastChar.code in 0x20..0x7E && (lastIdx == 0 || text[lastIdx - 1] != '\u200D')) {
                return 1
            }

            // 1. Indic dependent vowel signs / nukta / halant / anusvara / length mark / Vedic marks -> delete 1 mark cleanly for fast Bangla/Hindi editing
            if (lastChar.code in 0x09BE..0x09CD ||
                lastChar.code == 0x09D7 ||
                lastChar.code == 0x09BC ||
                lastChar.code in 0x0981..0x0983 ||
                lastChar.code in 0x093C..0x094D ||
                lastChar.code in 0x0951..0x0954 ||
                lastChar.code in 0x0962..0x0963 ||
                lastChar.code in 0x0901..0x0903
            ) {
                return 1
            }

            // 2. Walk backward across full Emoji / ZWJ / VS-16 / Skin-Tone / Keycap / Regional Indicator cluster
            val cursor = text.length
            fun stepBackSingleAtom(end: Int): Int {
                if (end <= 0) return end
                val c = text[end - 1]
                return if (Character.isLowSurrogate(c) && end >= 2 && Character.isHighSurrogate(text[end - 2])) {
                    end - 2
                } else {
                    end - 1
                }
            }
            fun isModifierOrSelector(cp: Int): Boolean =
                cp == 0xFE0E || cp == 0xFE0F || cp == 0x20E3 || (cp in 0x1F3FB..0x1F3FF)

            var pos = stepBackSingleAtom(cursor)
            var trailingCp = Character.codePointAt(text, pos)

            // Consume any Variation Selector / Keycap / Fitzpatrick skin tone plus its base emoji atom
            while (pos > 0 && isModifierOrSelector(trailingCp)) {
                pos = stepBackSingleAtom(pos)
                trailingCp = Character.codePointAt(text, pos)
            }

            // Regional Indicator Flag Pair (Unicode UAX #29 GB12/GB13: pair only on even contiguous run length)
            if (trailingCp in 0x1F1E6..0x1F1FF && pos >= 2) {
                var riCount = 1
                var scanPos = pos
                while (scanPos >= 2) {
                    val prevStart = stepBackSingleAtom(scanPos)
                    val prevCp = Character.codePointAt(text, prevStart)
                    if (prevCp in 0x1F1E6..0x1F1FF) {
                        riCount++
                        scanPos = prevStart
                    } else {
                        break
                    }
                }
                if (riCount % 2 == 0) {
                    val pairStart = stepBackSingleAtom(pos)
                    return cursor - pairStart
                }
            }

            // Consume ZWJ (\u200D) chains (e.g. 👨‍👩‍👧, 👩🏽‍🔬, 👩‍⚕️)
            while (pos > 0 && text[pos - 1] == '\u200D') {
                pos -= 1 // step over ZWJ
                if (pos > 0) {
                    pos = stepBackSingleAtom(pos)
                    var cp = Character.codePointAt(text, pos)
                    while (pos > 0 && isModifierOrSelector(cp)) {
                        pos = stepBackSingleAtom(pos)
                        cp = Character.codePointAt(text, pos)
                    }
                }
            }

            val walkedLen = cursor - pos
            if (walkedLen >= 2) return walkedLen

            // 3. Fallback to ThreadLocal BreakIterator for any other grapheme cluster (Arabic tashkeel, Latin accents, etc.)
            val iter = breakIteratorLocal.get() ?: BreakIterator.getCharacterInstance()
            iter.setText(text)
            val end = iter.last()
            val prev = iter.previous()
            return if (prev != BreakIterator.DONE && end - prev in 1..16) end - prev else 1
        }
    }
}
