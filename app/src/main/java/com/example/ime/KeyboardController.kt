package com.example.ime

import com.example.core.agent.CalculatorTool
import com.example.core.ai.AiStreamEvent
import com.example.core.ai.AiTaskKind
import com.example.core.ai.GeminiAiService
import com.example.core.ai.PrivacyGuardConfig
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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
    val isAiRunning: Boolean = false,
    val handwritingCandidates: List<String> = emptyList(),
    val isPasswordProtected: Boolean = false,
    val isStructuredNoCorrectField: Boolean = false,
    val isLearningRestrictedByHost: Boolean = false,
    val hostPackageName: String = "",
    val lastCommitLatencyMs: Long = 0L
)

class KeyboardController(
    private val scope: CoroutineScope,
    private val dictionary: OfflineDictionaryEngine,
    private val geminiAiService: GeminiAiService,
    private val onLearnWord: suspend (String) -> Unit
) {
    private var inputBridge: InputBridge? = null
    private var currentPrefs = KeyboardPreferences()
    private var previousCommittedWord: String? = null
    private var aiJob: Job? = null
    private var hostAttachEpoch: Long = 0L
    private var aiStartHostEpoch: Long = -1L
    private var aiSourceSnapshotText: String? = null
    private var aiStartLayout: KeyboardLayoutKind? = null
    private var pendingAutocorrectSwap: Pair<String, String>? = null
    private var lastAutocorrectSwap: Pair<String, String>? = null
    private var cachedBeforeCursor: String = ""

    private val _state = MutableStateFlow(KeyboardUiState())
    val state: StateFlow<KeyboardUiState> = _state.asStateFlow()

    fun attachInputBridge(bridge: InputBridge) {
        hostAttachEpoch++
        aiJob?.cancel()
        aiSourceSnapshotText = null
        aiStartLayout = null
        pendingAutocorrectSwap = null
        lastAutocorrectSwap = null
        inputBridge = bridge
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
            hostPackageName = snapshot.packageName,
            composingWord = "",
            aiInlinePreview = null,
            canApplyAiPreview = false,
            isAiRunning = false
        )
        refreshSuggestions("", includeHeavyAnalysis = true)
    }

    fun currentHostAttachEpoch(): Long = hostAttachEpoch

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
        aiJob?.cancel()
        aiSourceSnapshotText = null
        aiStartLayout = null
        pendingAutocorrectSwap = null
        lastAutocorrectSwap = null
        commitComposingRaw()
        cachedBeforeCursor = ""
        _state.value = _state.value.copy(
            isAiRunning = false,
            aiInlinePreview = null,
            canApplyAiPreview = false,
            showLanguageQuickPicker = false
        )
    }

    fun updatePreferences(prefs: KeyboardPreferences, personalWords: List<PersonalWordEntity>) {
        val layoutChangedInSettings = prefs.activeLayout != currentPrefs.activeLayout
        currentPrefs = prefs
        val wordFreqs = personalWords.map { it.word to it.frequency }
        val shortcuts = personalWords.mapNotNull { w ->
            w.shortcutTrigger?.takeIf { it.isNotBlank() }?.let { it to w.word }
        }
        dictionary.setPersonalWords(wordFreqs, shortcuts)
        if (layoutChangedInSettings) {
            _state.value = _state.value.copy(activeLayout = prefs.activeLayout)
        }
        refreshSuggestions(_state.value.composingWord)
    }

    fun setLayout(layout: KeyboardLayoutKind) {
        commitComposingRaw()
        _state.value = _state.value.copy(
            activeLayout = layout,
            subPanel = KeyboardSubPanel.LETTERS,
            showLanguageQuickPicker = false
        )
        refreshSuggestions("")
    }

    fun selectLanguageSlot(layout: KeyboardLayoutKind) {
        setLayout(layout)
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
        val bridge = inputBridge ?: return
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
                val latencyMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
                _state.value = current.copy(
                    composingWord = "",
                    isShifted = nextShift,
                    suggestions = emptyList(),
                    lastCommitLatencyMs = latencyMs
                )
            } else {
                bridge.setComposingText(nextComposing)
                val nextShift = if (current.isShifted && !current.isCapsLock) false else current.isShifted
                val nextSuggestions = dictionary.suggestForPrefix(nextComposing, current.activeLayout, limit = 3)
                val latencyMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
                // Single atomic state update per keystroke — zero cross-process IPC on typing hot path
                _state.value = current.copy(
                    composingWord = nextComposing,
                    isShifted = nextShift,
                    suggestions = nextSuggestions,
                    lastCommitLatencyMs = latencyMs
                )
            }
        } else {
            commitComposingSmart()
            bridge.commitText(ch)
            cachedBeforeCursor = (cachedBeforeCursor + ch).takeLast(300)
            val latencyMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
            _state.value = _state.value.copy(lastCommitLatencyMs = latencyMs)
            refreshSuggestions("", includeHeavyAnalysis = true)
            inspectContextPrivacy()
        }
    }

    fun onSpaceTap() {
        val bridge = inputBridge ?: return
        val current = _state.value
        lastAutocorrectSwap = null
        pendingAutocorrectSwap = null
        if (current.composingWord.isNotEmpty()) {
            if (current.composingWord.startsWith("/calc=")) {
                val expr = current.composingWord.removePrefix("/calc=")
                val res = CalculatorTool.evaluate(expr).getOrNull()
                if (res != null) {
                    bridge.commitText("$res ")
                    _state.value = current.copy(composingWord = "")
                    refreshSuggestions("")
                    return
                }
            }
            commitComposingSmart()
        }
        bridge.commitText(" ")
        cachedBeforeCursor = (cachedBeforeCursor + " ").takeLast(300)
        pendingAutocorrectSwap?.let { (orig, resolved) ->
            lastAutocorrectSwap = orig to "$resolved "
            pendingAutocorrectSwap = null
        }
        refreshSuggestions("", includeHeavyAnalysis = true)
        inspectContextPrivacy()
    }

    fun onBackspaceTap(fastRepeat: Boolean = false) {
        val bridge = inputBridge ?: return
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
                _state.value = current.copy(composingWord = trimmed)
            } else {
                val nextSuggestions = if (trimmed.isNotEmpty()) {
                    dictionary.suggestForPrefix(trimmed, current.activeLayout, limit = 3)
                } else {
                    dictionary.predictNextWords(previousCommittedWord.orEmpty(), current.activeLayout, cachedBeforeCursor)
                }
                _state.value = current.copy(
                    composingWord = trimmed,
                    suggestions = if (current.isPasswordProtected) emptyList() else nextSuggestions
                )
            }
        } else {
            val before = if (cachedBeforeCursor.isNotEmpty() || fastRepeat) {
                cachedBeforeCursor
            } else {
                bridge.getContextSnapshot().textBeforeCursor.also { cachedBeforeCursor = it.takeLast(300) }
            }
            val swap = if (fastRepeat) null else lastAutocorrectSwap
            if (swap != null && before.endsWith(swap.second)) {
                lastAutocorrectSwap = null
                bridge.deleteSurrounding(swap.second.length, 0)
                bridge.commitText(swap.first)
                cachedBeforeCursor = (before.dropLast(swap.second.length) + swap.first).takeLast(300)
                refreshSuggestions("", includeHeavyAnalysis = false)
                inspectContextPrivacy()
                return
            }
            lastAutocorrectSwap = null
            val deleteUnits = if (before.isNotEmpty()) trailingDeletionCodeUnitCount(before) else 1
            bridge.deleteSurrounding(deleteUnits, 0)
            cachedBeforeCursor = if (before.length >= deleteUnits) before.dropLast(deleteUnits) else ""
            if (!fastRepeat) {
                refreshSuggestions("", includeHeavyAnalysis = false)
                inspectContextPrivacy()
            }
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
        val before = bridge.getContextSnapshot().textBeforeCursor
        if (before.isEmpty()) {
            cachedBeforeCursor = ""
            return
        }
        var idx = before.length
        while (idx > 0 && before[idx - 1].isWhitespace()) idx--
        while (idx > 0 && !before[idx - 1].isWhitespace()) idx--
        val deleteCount = (before.length - idx).coerceAtLeast(1)
        bridge.deleteSurrounding(deleteCount, 0)
        cachedBeforeCursor = before.dropLast(deleteCount).takeLast(300)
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
        lastAutocorrectSwap = null
        commitComposingSmart()
        inputBridge?.performEnter()
        cachedBeforeCursor = (cachedBeforeCursor + "\n").takeLast(300)
        refreshSuggestions("", includeHeavyAnalysis = true)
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
            _state.value = _state.value.copy(
                suggestions = candidates,
                composingWord = ""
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
        lastAutocorrectSwap = null
        commitComposingRaw()
        inputBridge?.commitText(text)
        cachedBeforeCursor = (cachedBeforeCursor + text).takeLast(300)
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
            incognitoMode = currentPrefs.incognitoMode || isPasswordField,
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
            canApplyAiPreview = canApply && !_state.value.isPasswordProtected
        )
        return true
    }

    fun showInlineStatus(message: String) {
        _state.value = _state.value.copy(
            isAiRunning = false,
            aiInlinePreview = message,
            canApplyAiPreview = false
        )
    }

    fun dismissAiPreview() {
        aiJob?.cancel()
        _state.value = _state.value.copy(
            isAiRunning = false,
            aiInlinePreview = null,
            canApplyAiPreview = false
        )
    }

    private fun commitComposingSmart() {
        val bridge = inputBridge ?: return
        val word = _state.value.composingWord
        if (word.isEmpty()) return

        val layout = _state.value.activeLayout
        val fieldSuppressesAutocorrect = _state.value.isStructuredNoCorrectField ||
            (currentPrefs.operatingMode == UserOperatingMode.DEVELOPER && layout == KeyboardLayoutKind.ENGLISH_QWERTY)
        val autocorrectAllowed = !fieldSuppressesAutocorrect && currentPrefs.isAutocorrectEnabledFor(layout)
        val resolved = dictionary.resolveShortcut(word) ?: when (layout) {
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
        _state.value = _state.value.copy(composingWord = "")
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
        if (current.isPasswordProtected) {
            _state.value = current.copy(suggestions = emptyList())
            return
        }
        val fullBefore = cachedBeforeCursor
        val list = if (prefix.isNotEmpty()) {
            dictionary.suggestForPrefix(prefix, current.activeLayout, limit = 3)
        } else {
            dictionary.predictNextWords(previousCommittedWord.orEmpty(), current.activeLayout, fullBefore)
        }
        if (includeHeavyAnalysis) {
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
        /**
         * Returns the exact UTF-16 Char count of the trailing Unicode grapheme cluster
         * or emoji sequence (surrogate pairs, VS-16, skin tones, ZWJ chains, flag pairs),
         * while allowing single-mark backspace on Indic vowel signs/halant.
         */
        fun trailingDeletionCodeUnitCount(text: String): Int {
            if (text.isEmpty()) return 0
            val lastIdx = text.length - 1
            val lastChar = text[lastIdx]

            // 1. Indic dependent vowel signs / halant / anusvara -> delete 1 mark cleanly for fast Bangla/Hindi editing
            if (lastChar.code in 0x09BE..0x09CD ||
                lastChar.code in 0x0981..0x0983 ||
                lastChar.code in 0x093E..0x094D ||
                lastChar.code in 0x0901..0x0903
            ) {
                return 1
            }

            // 2. Walk backward across full Emoji / ZWJ / VS-16 / Skin-Tone / Keycap / Regional Indicator cluster
            var cursor = text.length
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

            // Regional Indicator Flag Pair (e.g. 🇧🇩 = U+1F1E7 U+1F1E9)
            if (trailingCp in 0x1F1E6..0x1F1FF && pos >= 2) {
                val prevStart = stepBackSingleAtom(pos)
                val prevCp = Character.codePointAt(text, prevStart)
                if (prevCp in 0x1F1E6..0x1F1FF) {
                    return cursor - prevStart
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

            // 3. Fallback to BreakIterator for any other grapheme cluster
            val iter = BreakIterator.getCharacterInstance()
            iter.setText(text)
            val end = iter.last()
            val prev = iter.previous()
            return if (prev != BreakIterator.DONE && end - prev in 1..16) end - prev else 1
        }
    }
}
