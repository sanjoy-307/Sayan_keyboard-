package com.example.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.agent.AgentExecutionReport
import com.example.core.agent.MultiAgentOrchestrator
import com.example.core.ai.AiStreamEvent
import com.example.core.ai.AiTaskKind
import com.example.core.ai.GeminiAiService
import com.example.core.ai.IntentAndVerificationResult
import com.example.core.ai.ModelRoute
import com.example.core.ai.PrivacyGuardConfig
import com.example.core.language.BanglishTransliterator
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.LanguageDetector
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.DocumentMediaLoader
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceUiState
import com.example.core.platform.AiThemeGeneratorEngine
import com.example.core.platform.CustomAiThemeSpec
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.platform.KeyShapeStyle
import com.example.core.platform.KeyboardLayoutMode
import com.example.core.platform.KeyboardThemeId
import com.example.core.platform.PlatformTarget
import com.example.core.platform.UserOperatingMode
import com.example.core.platform.WallpaperPreset
import com.example.core.rag.LocalSemanticSearchEngine
import com.example.core.rag.RagSearchResult
import com.example.core.security.AuditRoute
import com.example.core.security.KeystoreCryptoEngine
import com.example.core.security.PrivacyAuditEntry
import com.example.core.security.PrivacyAuditLog
import com.example.core.security.SensitiveDataDetector
import com.example.core.universalvoice.ConversationDirection
import com.example.core.universalvoice.MovieOutputMode
import com.example.core.universalvoice.TranslationRetention
import com.example.core.universalvoice.UniversalVoiceEngine
import com.example.core.universalvoice.UniversalVoiceMode
import com.example.core.universalvoice.UniversalVoiceScenario
import com.example.core.universalvoice.UniversalVoiceUiState
import com.example.core.universalvoice.VoiceProfile
import com.example.data.local.ClipboardItemEntity
import com.example.data.local.KeyboardPreferences
import com.example.data.local.KeyboardProfileEntity
import com.example.data.local.KnowledgeNoteEntity
import com.example.data.local.LipiDatabase
import com.example.data.local.LipiPreferencesRepository
import com.example.data.local.MemoryFactEntity
import com.example.data.local.PersonalWordEntity
import com.example.data.local.PluginExtensionEntity
import com.example.data.local.WorkflowRuleEntity
import com.example.ime.KeyboardController
import com.example.ime.KeyboardSubPanel
import com.example.ime.KeyboardUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

sealed interface AiLabState {
    data object Idle : AiLabState
    data object Loading : AiLabState
    data class Streaming(val text: String, val route: ModelRoute) : AiLabState
    data class Success(val text: String, val route: ModelRoute) : AiLabState
    data class Blocked(val reason: String) : AiLabState
    data class Error(val message: String) : AiLabState
}

sealed interface ImageGenUiState {
    data object Idle : ImageGenUiState
    data object Loading : ImageGenUiState
    data class Success(val bitmap: Bitmap) : ImageGenUiState
    data class Error(val message: String) : ImageGenUiState
}

data class ImeSetupStatus(
    val isEnabledInSystem: Boolean = false,
    val isSelectedDefault: Boolean = false
)

class LipiStudioViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    val database = LipiDatabase.getInstance(appContext)
    val prefsRepo = LipiPreferencesRepository(appContext)
    val geminiService = GeminiAiService(appContext)
    val dictionary = OfflineDictionaryEngine()
    val orchestrator = MultiAgentOrchestrator(geminiService)
    val speechTts = SpeechAndTtsManager(appContext)
    val universalVoiceEngine = UniversalVoiceEngine(viewModelScope, geminiService, speechTts)
    val universalVoiceState: StateFlow<UniversalVoiceUiState> = universalVoiceEngine.state

    val preferences: StateFlow<KeyboardPreferences> = prefsRepo.preferences
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), KeyboardPreferences())

    val clipboardItems: StateFlow<List<ClipboardItemEntity>> = database.clipboardDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val personalWords: StateFlow<List<PersonalWordEntity>> = database.personalWordDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val knowledgeNotes: StateFlow<List<KnowledgeNoteEntity>> = database.knowledgeNoteDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val memoryFacts: StateFlow<List<MemoryFactEntity>> = database.memoryFactDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val profiles: StateFlow<List<KeyboardProfileEntity>> = database.keyboardProfileDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val workflows: StateFlow<List<WorkflowRuleEntity>> = database.workflowRuleDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val plugins: StateFlow<List<PluginExtensionEntity>> = database.pluginExtensionDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val auditEntries: StateFlow<List<PrivacyAuditEntry>> = PrivacyAuditLog.entries
    val voiceState: StateFlow<VoiceUiState> = speechTts.voiceState
    val isTtsSpeaking: StateFlow<Boolean> = speechTts.isTtsSpeaking

    private val _sandboxText = MutableStateFlow("")
    val sandboxText: StateFlow<String> = _sandboxText.asStateFlow()

    private val _sandboxComposing = MutableStateFlow("")
    val sandboxComposing: StateFlow<String> = _sandboxComposing.asStateFlow()

    private val _sandboxCursor = MutableStateFlow(0)
    val sandboxCursor: StateFlow<Int> = _sandboxCursor.asStateFlow()

    private var sandboxSelectAll = false

    private val _imeStatus = MutableStateFlow(ImeSetupStatus())
    val imeStatus: StateFlow<ImeSetupStatus> = _imeStatus.asStateFlow()

    private val _aiLabState = MutableStateFlow<AiLabState>(AiLabState.Idle)
    val aiLabState: StateFlow<AiLabState> = _aiLabState.asStateFlow()

    private val _intentVerifyState = MutableStateFlow<Result<IntentAndVerificationResult>?>(null)
    val intentVerifyState: StateFlow<Result<IntentAndVerificationResult>?> = _intentVerifyState.asStateFlow()

    private val _multimodalOutput = MutableStateFlow<AiLabState>(AiLabState.Idle)
    val multimodalOutput: StateFlow<AiLabState> = _multimodalOutput.asStateFlow()

    private val _selectedImage = MutableStateFlow<Bitmap?>(null)
    val selectedImage: StateFlow<Bitmap?> = _selectedImage.asStateFlow()

    private val _loadedDocSummary = MutableStateFlow<String?>(null)
    val loadedDocSummary: StateFlow<String?> = _loadedDocSummary.asStateFlow()

    private var loadedDocBitmaps: List<Bitmap> = emptyList()
    private var loadedDocText: String = ""

    private val _imageGenState = MutableStateFlow<ImageGenUiState>(ImageGenUiState.Idle)
    val imageGenState: StateFlow<ImageGenUiState> = _imageGenState.asStateFlow()

    private val _generatedAiThemePreview = MutableStateFlow<CustomAiThemeSpec?>(null)
    val generatedAiThemePreview: StateFlow<CustomAiThemeSpec?> = _generatedAiThemePreview.asStateFlow()

    private val _agentReport = MutableStateFlow<AgentExecutionReport?>(null)
    val agentReport: StateFlow<AgentExecutionReport?> = _agentReport.asStateFlow()

    private val _isAgentRunning = MutableStateFlow(false)
    val isAgentRunning: StateFlow<Boolean> = _isAgentRunning.asStateFlow()

    private val _isIntentVerifying = MutableStateFlow(false)
    val isIntentVerifying: StateFlow<Boolean> = _isIntentVerifying.asStateFlow()

    private val _ragResults = MutableStateFlow<List<RagSearchResult>>(emptyList())
    val ragResults: StateFlow<List<RagSearchResult>> = _ragResults.asStateFlow()

    private var activeAiJob: Job? = null
    private var intentVerifyJob: Job? = null
    private var multimodalJob: Job? = null
    private var imageGenJob: Job? = null
    private var agentJob: Job? = null
    private var ragSearchJob: Job? = null

    val keyboardController = KeyboardController(
        scope = viewModelScope,
        dictionary = dictionary,
        geminiAiService = geminiService,
        onLearnWord = { word ->
            database.personalWordDao().upsertLearnedWord(
                word = word,
                languageCode = preferences.value.activeLayout.shortCode
            )
        }
    )

    val keyboardUiState: StateFlow<KeyboardUiState> = keyboardController.state

    init {
        refreshImeStatus()
        speechTts.initTts()

        viewModelScope.launch(Dispatchers.IO) {
            database.clipboardDao().deleteExpired(System.currentTimeMillis())
        }

        keyboardController.attachInputBridge(object : InputBridge {
            override fun commitText(text: String) {
                _sandboxComposing.value = ""
                if (sandboxSelectAll) {
                    sandboxSelectAll = false
                    _sandboxText.value = text
                    _sandboxCursor.value = text.length
                } else {
                    val cur = _sandboxText.value
                    val pos = _sandboxCursor.value.coerceIn(0, cur.length)
                    val updated = cur.substring(0, pos) + text + cur.substring(pos)
                    _sandboxText.value = updated
                    _sandboxCursor.value = pos + text.length
                }
            }

            override fun setComposingText(text: String) {
                sandboxSelectAll = false
                _sandboxComposing.value = text
            }

            override fun finishComposing() {
                if (_sandboxComposing.value.isNotEmpty()) {
                    val cur = _sandboxText.value
                    val pos = _sandboxCursor.value.coerceIn(0, cur.length)
                    val comp = _sandboxComposing.value
                    _sandboxText.value = cur.substring(0, pos) + comp + cur.substring(pos)
                    _sandboxCursor.value = pos + comp.length
                    _sandboxComposing.value = ""
                }
            }

            override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
                if (sandboxSelectAll) {
                    sandboxSelectAll = false
                    _sandboxText.value = ""
                    _sandboxCursor.value = 0
                    return
                }
                val cur = _sandboxText.value
                val pos = _sandboxCursor.value.coerceIn(0, cur.length)
                val delBefore = beforeLength.coerceIn(0, pos)
                val delAfter = afterLength.coerceIn(0, cur.length - pos)
                if (delBefore > 0 || delAfter > 0) {
                    _sandboxText.value = cur.substring(0, pos - delBefore) + cur.substring(pos + delAfter)
                    _sandboxCursor.value = pos - delBefore
                }
            }

            override fun performEnter() {
                commitText("\n")
            }

            override fun moveCursor(delta: Int) {
                sandboxSelectAll = false
                val curLen = _sandboxText.value.length
                _sandboxCursor.value = (_sandboxCursor.value + delta).coerceIn(0, curLen)
            }

            override fun selectAllText(): Boolean {
                val hasText = _sandboxText.value.isNotEmpty()
                sandboxSelectAll = hasText
                return hasText
            }

            override fun getContextSnapshot(): InputContextSnapshot {
                val cur = _sandboxText.value
                val pos = _sandboxCursor.value.coerceIn(0, cur.length)
                return InputContextSnapshot(
                    textBeforeCursor = cur.substring(0, pos) + _sandboxComposing.value,
                    textAfterCursor = cur.substring(pos),
                    platformTarget = PlatformTarget.ANDROID_HANDHELD_IME
                )
            }
        })

        viewModelScope.launch {
            combine(preferences, personalWords) { prefs, words -> prefs to words }
                .collect { (prefs, words) ->
                    keyboardController.updatePreferences(prefs, words)
                    universalVoiceEngine.syncPreferences(prefs)
                }
        }

        viewModelScope.launch {
            speechTts.voiceState.collect { st ->
                if (st is VoiceUiState.Error &&
                    (universalVoiceEngine.state.value.isMicActive || universalVoiceEngine.state.value.isAutoLoopActive)
                ) {
                    universalVoiceEngine.onRecognitionTransientError(
                        errorCode = speechTts.lastErrorCode,
                        message = st.message
                    )
                }
                if (st is VoiceUiState.FinalResult) {
                    val uvSnap = universalVoiceEngine.state.value
                    if (uvSnap.isMicActive && st.detectedCommand !is VoiceCommand.StopListening) {
                        val shouldInsert = uvSnap.insertIntoFieldOnNextResult
                        val capturedEpoch = uvSnap.activeTargetHostEpoch
                        universalVoiceEngine.translateUtterance(
                            rawText = st.text,
                            speakResult = true,
                            isPasswordProtected = keyboardController.state.value.isPasswordProtected,
                            insertIntoField = shouldInsert,
                            hostEpoch = capturedEpoch,
                            onInsertReady = { translated, epoch ->
                                keyboardController.insertTranslatedIfHostUnchanged(translated, epoch)
                            }
                        )
                        speechTts.resetVoiceState()
                        return@collect
                    }
                    when (val cmd = st.detectedCommand) {
                        is VoiceCommand.ClearText -> {
                            clearSandbox()
                            keyboardController.showInlineStatus("Cleared input field.")
                        }
                        is VoiceCommand.SelectAll -> keyboardController.onSelectAll()
                        is VoiceCommand.DeleteWord -> {
                            keyboardController.onBackspaceWord()
                            keyboardController.showInlineStatus("Deleted previous word.")
                        }
                        is VoiceCommand.CopyText -> {
                            if (keyboardController.state.value.isPasswordProtected) {
                                keyboardController.showInlineStatus("Copy blocked in password fields.")
                            } else {
                                val text = (_sandboxText.value + _sandboxComposing.value).trim()
                                if (text.isBlank()) {
                                    keyboardController.showInlineStatus("No text to copy.")
                                } else {
                                    val sensitive = SensitiveDataDetector.inspect(text).hasSensitiveData
                                    val cm = appContext.getSystemService(android.content.ClipboardManager::class.java)
                                    val clip = android.content.ClipData.newPlainText("Sayan Keyboard", text)
                                    if (sensitive && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                                        clip.description.extras = android.os.PersistableBundle().apply {
                                            putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
                                        }
                                    }
                                    cm?.setPrimaryClip(clip)
                                    copySandboxToEncryptedVault()
                                    keyboardController.showInlineStatus(if (sensitive) "Copied (masked in vault)." else "Copied text.")
                                }
                            }
                        }
                        is VoiceCommand.CutText -> {
                            val text = (_sandboxText.value + _sandboxComposing.value).trim()
                            if (text.isBlank()) {
                                keyboardController.showInlineStatus("No text to cut.")
                            } else {
                                val cm = appContext.getSystemService(android.content.ClipboardManager::class.java)
                                cm?.setPrimaryClip(android.content.ClipData.newPlainText("Sayan Keyboard", text))
                                clearSandbox()
                                keyboardController.showInlineStatus("Cut text to clipboard.")
                            }
                        }
                        is VoiceCommand.PasteText -> {
                            val cm = appContext.getSystemService(android.content.ClipboardManager::class.java)
                            val pasted = cm?.primaryClip?.getItemAt(0)?.coerceToText(appContext)?.toString().orEmpty()
                            if (pasted.isBlank()) {
                                keyboardController.showInlineStatus("Clipboard is empty.")
                            } else {
                                keyboardController.commitTextDirect(pasted)
                                keyboardController.showInlineStatus("Pasted from clipboard.")
                            }
                        }
                        is VoiceCommand.UndoAction -> {
                            keyboardController.showInlineStatus("Undo is supported inside host app text fields.")
                        }
                        is VoiceCommand.RedoAction -> {
                            keyboardController.showInlineStatus("Redo is supported inside host app text fields.")
                        }
                        is VoiceCommand.InsertSpace -> keyboardController.onSpaceTap()
                        is VoiceCommand.NewLine -> keyboardController.onEnterTap()
                        is VoiceCommand.MoveCursor -> keyboardController.onMoveCursor(cmd.delta)
                        is VoiceCommand.OpenKeyboard -> {
                            keyboardController.setSubPanel(KeyboardSubPanel.LETTERS)
                            keyboardController.showInlineStatus("Opened Keyboard.")
                        }
                        is VoiceCommand.CloseKeyboard -> {
                            speechTts.stopListening()
                            universalVoiceEngine.stopSession(generateSummaryIfMeeting = false)
                            keyboardController.showInlineStatus("Keyboard voice session closed.")
                        }
                        is VoiceCommand.StartVoice -> {
                            val tag = when (keyboardController.state.value.activeLayout) {
                                KeyboardLayoutKind.BANGLA_PHONETIC,
                                KeyboardLayoutKind.BANGLA_FIXED,
                                KeyboardLayoutKind.BANGLA_PROVAT,
                                KeyboardLayoutKind.BANGLA_NATIONAL,
                                KeyboardLayoutKind.BANGLA_CUSTOM -> "bn-BD"
                                KeyboardLayoutKind.HINDI_DEVANAGARI -> "hi-IN"
                                KeyboardLayoutKind.ARABIC_STANDARD -> "ar-SA"
                                KeyboardLayoutKind.BANGLISH_HYBRID,
                                KeyboardLayoutKind.ENGLISH_QWERTY -> "en-US"
                            }
                            speechTts.startListening(tag)
                        }
                        is VoiceCommand.SwitchBangla -> {
                            keyboardController.setLayout(KeyboardLayoutKind.BANGLA_PHONETIC)
                            updatePrefs { it.copy(activeLayout = KeyboardLayoutKind.BANGLA_PHONETIC) }
                        }
                        is VoiceCommand.SwitchEnglish -> {
                            keyboardController.setLayout(KeyboardLayoutKind.ENGLISH_QWERTY)
                            updatePrefs { it.copy(activeLayout = KeyboardLayoutKind.ENGLISH_QWERTY) }
                        }
                        is VoiceCommand.SwitchHindi -> {
                            keyboardController.setLayout(KeyboardLayoutKind.HINDI_DEVANAGARI)
                            updatePrefs { it.copy(activeLayout = KeyboardLayoutKind.HINDI_DEVANAGARI) }
                        }
                        is VoiceCommand.SwitchArabic -> {
                            keyboardController.setLayout(KeyboardLayoutKind.ARABIC_STANDARD)
                            updatePrefs { it.copy(activeLayout = KeyboardLayoutKind.ARABIC_STANDARD) }
                        }
                        is VoiceCommand.EnableIncognito -> updatePrefs { it.copy(incognitoMode = true) }
                        is VoiceCommand.OpenCalculator -> {
                            keyboardController.setSubPanel(KeyboardSubPanel.TOOLS, toolTabIndex = 0)
                            keyboardController.showInlineStatus("Opened Calculator.")
                        }
                        is VoiceCommand.OpenClipboard -> {
                            keyboardController.setSubPanel(KeyboardSubPanel.CLIPBOARD)
                            keyboardController.showInlineStatus("Opened Clipboard Vault.")
                        }
                        is VoiceCommand.OpenEmoji -> {
                            keyboardController.setSubPanel(KeyboardSubPanel.EMOJI_STICKERS)
                            keyboardController.showInlineStatus("Opened Emoji & Stickers.")
                        }
                        is VoiceCommand.OpenTools -> {
                            keyboardController.setSubPanel(KeyboardSubPanel.TOOLS)
                            keyboardController.showInlineStatus("Opened Pro Tools.")
                        }
                        is VoiceCommand.StopListening -> {
                            speechTts.stopListening()
                            universalVoiceEngine.stopSession(generateSummaryIfMeeting = false)
                            keyboardController.showInlineStatus("Voice listening stopped.")
                        }
                        is VoiceCommand.Calculate -> runAgentTask("/calc ${cmd.expression}")
                        is VoiceCommand.VoiceSearch -> searchLocalRag(cmd.query)
                        is VoiceCommand.VoiceRewrite -> {
                            val payload = cmd.payload.ifBlank { _sandboxText.value.trim() }
                            runAiWriterTask(cmd.tone, payload)
                        }
                        is VoiceCommand.TranslateText -> {
                            val payload = cmd.payload.ifBlank { _sandboxText.value.trim() }
                            runTranslation(payload, cmd.targetLanguage)
                        }
                        null -> {
                            val cur = _sandboxText.value
                            val needsLeadingSpace = cur.isNotEmpty() && !cur.endsWith(" ") && !cur.endsWith("\n") && !sandboxSelectAll
                            val textToInsert = (if (needsLeadingSpace) " " else "") + st.text
                            keyboardController.commitTextDirect(textToInsert)
                        }
                    }
                    if (st.detectedCommand !is VoiceCommand.StopListening) {
                        speechTts.resetVoiceState()
                    }
                }
            }
        }
    }

    fun refreshImeStatus() {
        val imm = appContext.getSystemService(InputMethodManager::class.java)
        val pkg = appContext.packageName
        val serviceClass = "com.example.ime.LipiInputMethodService"
        val enabled = imm?.enabledInputMethodList?.any {
            it.packageName == pkg && it.serviceName == serviceClass
        } == true
        val defaultIme = Settings.Secure.getString(appContext.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()
        _imeStatus.value = ImeSetupStatus(
            isEnabledInSystem = enabled,
            isSelectedDefault = defaultIme == "$pkg/$serviceClass" || defaultIme.startsWith("$pkg/")
        )
    }

    fun updateSandboxText(text: String) {
        sandboxSelectAll = false
        _sandboxComposing.value = ""
        _sandboxText.value = text
        _sandboxCursor.value = text.length
        keyboardController.onExternalSelectionCleared()
    }

    fun clearSandbox() {
        sandboxSelectAll = false
        _sandboxText.value = ""
        _sandboxComposing.value = ""
        _sandboxCursor.value = 0
        keyboardController.onExternalSelectionCleared()
    }

    fun copySandboxToEncryptedVault() {
        val text = (_sandboxText.value + _sandboxComposing.value).trim()
        val p = preferences.value
        if (text.isBlank() || p.incognitoMode || p.operatingMode == UserOperatingMode.PRIVATE) return
        val assessment = SensitiveDataDetector.inspect(text)
        val expireHours = p.clipboardAutoExpireHours
        val expiresAt = if (expireHours > 0) System.currentTimeMillis() + expireHours * 3_600_000L else null
        viewModelScope.launch(Dispatchers.IO) {
            val encrypted = runCatching { KeystoreCryptoEngine.encrypt(text) }.getOrNull() ?: return@launch
            database.clipboardDao().insert(
                ClipboardItemEntity(
                    encryptedContent = encrypted,
                    previewMasked = if (assessment.hasSensitiveData) assessment.maskedText else text.take(120),
                    isSensitive = assessment.hasSensitiveData,
                    category = if (assessment.hasSensitiveData) "OTP/Masked" else "Text",
                    expiresAt = expiresAt
                )
            )
        }
    }

    fun clearUnpinnedClipboard() {
        viewModelScope.launch(Dispatchers.IO) {
            database.clipboardDao().clearUnpinned()
        }
    }

    private fun currentGuard(): PrivacyGuardConfig {
        val p = preferences.value
        return PrivacyGuardConfig(
            allowCloudAi = p.isCloudAiPermitted(),
            incognitoMode = p.incognitoMode,
            autoBlockSensitiveData = p.autoBlockSensitiveData
        )
    }

    fun toggleLanguageSlot(kind: KeyboardLayoutKind) {
        updatePrefs { p ->
            val current = p.activeLanguageSlots.toMutableList()
            if (kind in current) {
                if (current.size > 1) current.remove(kind)
            } else {
                if (current.size < 4) current.add(kind)
                else {
                    current.removeAt(current.lastIndex)
                    current.add(kind)
                }
            }
            p.copy(activeLanguageSlots = current)
        }
    }

    fun togglePerSlotAutocorrect(kind: KeyboardLayoutKind) {
        updatePrefs { p ->
            val next = p.perSlotAutocorrectDisabled.toMutableSet()
            if (kind.name in next) next.remove(kind.name) else next.add(kind.name)
            p.copy(perSlotAutocorrectDisabled = next)
        }
    }

    fun applyOperatingMode(mode: UserOperatingMode) {
        updatePrefs { p ->
            val cleanBase = p.copy(
                operatingMode = mode,
                showNumberRow = if (p.operatingMode == UserOperatingMode.DEVELOPER) false else p.showNumberRow,
                showFunctionRow = if (p.operatingMode == UserOperatingMode.DEVELOPER) false else p.showFunctionRow,
                keyHeightDp = if (p.operatingMode == UserOperatingMode.ELDERLY) 50 else p.keyHeightDp,
                keySpacingDp = if (p.operatingMode == UserOperatingMode.ELDERLY) 4 else p.keySpacingDp,
                fontSizeSp = if (p.operatingMode == UserOperatingMode.ELDERLY || p.operatingMode == UserOperatingMode.DEVELOPER) 17 else p.fontSizeSp,
                themeId = if (p.operatingMode == UserOperatingMode.DEVELOPER && p.themeId == KeyboardThemeId.AMBER_TERMINAL) {
                    KeyboardThemeId.MIDNIGHT_NEURAL
                } else p.themeId
            )
            when (mode) {
                UserOperatingMode.STANDARD -> cleanBase.copy(
                    showNumberRow = false,
                    showFunctionRow = false,
                    keyHeightDp = 50,
                    keySpacingDp = 4,
                    fontSizeSp = 17,
                    allowStyleLearning = true
                )
                UserOperatingMode.DEVELOPER -> cleanBase.copy(
                    showNumberRow = true,
                    showFunctionRow = true,
                    keyHeightDp = 50,
                    fontSizeSp = 16,
                    themeId = KeyboardThemeId.AMBER_TERMINAL
                )
                UserOperatingMode.ELDERLY -> cleanBase.copy(
                    keyHeightDp = maxOf(cleanBase.keyHeightDp, 62),
                    fontSizeSp = maxOf(cleanBase.fontSizeSp, 21),
                    keySpacingDp = maxOf(cleanBase.keySpacingDp, 6)
                )
                UserOperatingMode.PRIVATE -> cleanBase.copy(
                    allowStyleLearning = false,
                    useCustomAiTheme = false
                )
                UserOperatingMode.CHILD_SAFE -> cleanBase.copy(
                    useCustomAiTheme = false
                )
                else -> cleanBase
            }
        }
    }

    fun generateAndApplyAiTheme(prompt: String) {
        if (prompt.isBlank()) return
        val spec = AiThemeGeneratorEngine.generateFromPrompt(prompt)
        _generatedAiThemePreview.value = spec
        val json = AiThemeGeneratorEngine.toJson(spec)
        updatePrefs { p ->
            p.copy(
                customAiThemeJson = json,
                useCustomAiTheme = true,
                keyAlpha = spec.keyAlpha,
                keyBorderWidthDp = spec.keyBorderWidthDp,
                keyShadowDp = spec.keyShadowDp
            )
        }
    }

    fun saveLocalWallpaper(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val dest = File(appContext.filesDir, "sayan_wallpaper.jpg")
            val copied = runCatching {
                appContext.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(dest).use { output ->
                        input.copyTo(output)
                    }
                }
                dest.exists() && dest.length() > 0L
            }.getOrDefault(false)

            if (copied) {
                prefsRepo.update { p ->
                    p.copy(
                        localWallpaperPath = dest.absolutePath,
                        wallpaperPreset = WallpaperPreset.CUSTOM_PHOTO
                    )
                }
            }
        }
    }

    fun clearLocalWallpaper() {
        viewModelScope.launch(Dispatchers.IO) {
            File(appContext.filesDir, "sayan_wallpaper.jpg").delete()
            prefsRepo.update { p ->
                p.copy(localWallpaperPath = "", wallpaperPreset = WallpaperPreset.NONE)
            }
        }
    }

    fun runAiWriterTask(mode: String, input: String) {
        if (input.isBlank()) {
            _aiLabState.value = AiLabState.Error("Please enter text or a prompt first.")
            return
        }
        val (taskKind, prompt) = when (mode) {
            "Grammar & Spelling" -> AiTaskKind.QUICK_GRAMMAR_FIX to "Fix grammar, spelling, and punctuation. Preserve language (Bangla/English/Banglish). Return the corrected text:\n$input"
            "Spell Fix" -> AiTaskKind.QUICK_GRAMMAR_FIX to "Fix spelling and punctuation mistakes cleanly:\n$input"
            "Rewrite" -> AiTaskKind.TONE_REWRITE to "Rewrite this text smoothly while preserving exact meaning:\n$input"
            "Shorten" -> AiTaskKind.TONE_REWRITE to "Make this text concise while keeping all key facts:\n$input"
            "Expand" -> AiTaskKind.LONG_FORM_WRITER to "Expand this into a rich, well-structured paragraph:\n$input"
            "Summarize" -> AiTaskKind.LONG_FORM_WRITER to "Summarize the core points in 2-4 crisp bullet points:\n$input"
            "Formal" -> AiTaskKind.TONE_REWRITE to "Rewrite in a formal, executive tone:\n$input"
            "Professional" -> AiTaskKind.TONE_REWRITE to "Rewrite in a clear, professional workplace tone:\n$input"
            "Casual" -> AiTaskKind.TONE_REWRITE to "Rewrite in a relaxed, natural casual tone:\n$input"
            "Friendly" -> AiTaskKind.TONE_REWRITE to "Rewrite in a warm, friendly tone:\n$input"
            "Polite" -> AiTaskKind.TONE_REWRITE to "Rewrite politely and courteously:\n$input"
            "Creative" -> AiTaskKind.LONG_FORM_WRITER to "Rewrite creatively with vivid expression:\n$input"
            "Explain" -> AiTaskKind.REPLY_AND_INTENT to "Explain this clearly in simple terms:\n$input"
            "Improve" -> AiTaskKind.TONE_REWRITE to "Improve flow, vocabulary, and clarity:\n$input"
            "Email Writer" -> AiTaskKind.LONG_FORM_WRITER to "Write a complete, polished email (with Subject line) based on this brief:\n$input"
            "Smart Reply" -> AiTaskKind.REPLY_AND_INTENT to "Generate 3 distinct smart reply options (Formal, Friendly, Brief) for this incoming message:\n$input"
            else -> AiTaskKind.LONG_FORM_WRITER to input
        }

        activeAiJob?.cancel()
        activeAiJob = viewModelScope.launch {
            _aiLabState.value = AiLabState.Loading
            geminiService.streamTextTask("AI Lab: $mode", taskKind, prompt, input, currentGuard())
                .collect { event ->
                    _aiLabState.value = when (event) {
                        is AiStreamEvent.Partial -> AiLabState.Streaming(event.accumulated, event.routeUsed)
                        is AiStreamEvent.Completed -> AiLabState.Success(event.text, event.routeUsed)
                        is AiStreamEvent.Blocked -> AiLabState.Blocked(event.reason)
                        is AiStreamEvent.Error -> AiLabState.Error(event.message)
                    }
                }
        }
    }

    fun runIntentAndSelfVerify(draft: String) {
        if (draft.isBlank()) {
            _intentVerifyState.value = Result.failure(IllegalArgumentException("Enter a message draft first."))
            return
        }
        intentVerifyJob?.cancel()
        intentVerifyJob = viewModelScope.launch {
            _isIntentVerifying.value = true
            try {
                val ragContext = buildRagContextForQuery(draft)
                _intentVerifyState.value = geminiService.analyzeIntentAndVerify(draft, ragContext, currentGuard())
            } finally {
                _isIntentVerifying.value = false
            }
        }
    }

    fun runTranslation(sourceText: String, targetLanguage: String) {
        if (sourceText.isBlank()) {
            _aiLabState.value = AiLabState.Error("Enter text to translate.")
            return
        }
        if (targetLanguage.equals("Banglish", ignoreCase = true)) {
            val lang = LanguageDetector.detect(sourceText)
            val result = if (lang.languageCode == "bn") {
                BanglishTransliterator.toBanglish(sourceText)
            } else {
                BanglishTransliterator.transliterateSentence(sourceText)
            }
            PrivacyAuditLog.record("Offline Transliterate", AuditRoute.ON_DEVICE_ONLY, "Bangla <-> Banglish offline")
            _aiLabState.value = AiLabState.Success(result, ModelRoute.ON_DEVICE_FAST)
            return
        }

        val detected = LanguageDetector.detect(sourceText)
        val prompt = "Translate the following text (detected: ${detected.primaryLanguage}) accurately into $targetLanguage. Preserve tone and mixed-language context. Return only the translation:\n$sourceText"
        activeAiJob?.cancel()
        activeAiJob = viewModelScope.launch {
            _aiLabState.value = AiLabState.Loading
            geminiService.streamTextTask("Translate -> $targetLanguage", AiTaskKind.TRANSLATION, prompt, sourceText, currentGuard())
                .collect { event ->
                    _aiLabState.value = when (event) {
                        is AiStreamEvent.Partial -> AiLabState.Streaming(event.accumulated, event.routeUsed)
                        is AiStreamEvent.Completed -> AiLabState.Success(event.text, event.routeUsed)
                        is AiStreamEvent.Blocked -> AiLabState.Blocked(event.reason)
                        is AiStreamEvent.Error -> AiLabState.Error(event.message)
                    }
                }
        }
    }

    fun onPickImage(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val bmp = DocumentMediaLoader.loadBitmapFromUri(appContext, uri)
            _selectedImage.value = bmp
            if (bmp == null) {
                _multimodalOutput.value = AiLabState.Error("Could not decode the selected image.")
            }
        }
    }

    fun onPickDocument(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val doc = DocumentMediaLoader.loadDocument(appContext, uri)
            loadedDocBitmaps = doc.pageImages
            loadedDocText = doc.extractedText
            _loadedDocSummary.value = if (doc.pageImages.isEmpty() && doc.extractedText.isBlank()) {
                "Could not extract content from ${doc.fileName}."
            } else {
                "${doc.fileName}: ${doc.pageImages.size} PDF page(s), ${doc.extractedText.length} chars loaded"
            }
        }
    }

    fun runMultimodalAnalysis(question: String, isOcrMode: Boolean) {
        val img = _selectedImage.value
        val docImages = loadedDocBitmaps
        val images = buildList {
            if (img != null) add(img)
            addAll(docImages)
        }
        if (images.isEmpty() && loadedDocText.isBlank()) {
            _multimodalOutput.value = AiLabState.Error("Please pick an image, screenshot, or PDF/document first.")
            return
        }
        val instruction = buildString {
            if (isOcrMode) {
                appendLine("Extract all readable text (OCR) accurately across English, Bangla, or other scripts, preserving structure.")
            } else {
                appendLine("Analyze the attached visual/document content carefully and answer the user's request.")
            }
            if (loadedDocText.isNotBlank()) {
                appendLine("Document text extract:")
                appendLine(loadedDocText.take(6000))
            }
            if (question.isNotBlank()) {
                appendLine("User instruction: $question")
            }
        }
        multimodalJob?.cancel()
        multimodalJob = viewModelScope.launch {
            _multimodalOutput.value = AiLabState.Loading
            val res = geminiService.analyzeMultimodal(instruction, images, loadedDocText, currentGuard())
            _multimodalOutput.value = res.fold(
                onSuccess = { AiLabState.Success(it, ModelRoute.GEMINI_HYDROGEN) },
                onFailure = { AiLabState.Error(it.localizedMessage ?: "Multimodal analysis failed.") }
            )
        }
    }

    fun generateStickerImage(prompt: String, useSelectedAsBase: Boolean) {
        if (prompt.isBlank()) {
            _imageGenState.value = ImageGenUiState.Error("Enter an image/sticker prompt.")
            return
        }
        imageGenJob?.cancel()
        imageGenJob = viewModelScope.launch {
            _imageGenState.value = ImageGenUiState.Loading
            val base = if (useSelectedAsBase) _selectedImage.value else null
            val res = geminiService.generateOrEditImage(prompt, base, currentGuard())
            _imageGenState.value = res.fold(
                onSuccess = { ImageGenUiState.Success(it) },
                onFailure = { ImageGenUiState.Error(it.localizedMessage ?: "Image generation failed.") }
            )
        }
    }

    fun runAgentTask(query: String) {
        if (query.isBlank()) return
        agentJob?.cancel()
        agentJob = viewModelScope.launch {
            _isAgentRunning.value = true
            try {
                val report = withContext(Dispatchers.Default) {
                    val notes = database.knowledgeNoteDao().getAllSnapshot()
                    val facts = database.memoryFactDao().getApprovedSnapshot()
                    val pluginList = plugins.value
                    val workflowList = workflows.value
                    orchestrator.runTask(query, notes, facts, currentGuard(), pluginList, workflowList)
                }
                _agentReport.value = report
            } finally {
                _isAgentRunning.value = false
            }
        }
    }

    fun addKnowledgeNote(title: String, body: String, tags: String) {
        if (title.isBlank() || body.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            val encrypted = runCatching { KeystoreCryptoEngine.encrypt(body) }.getOrNull() ?: return@launch
            database.knowledgeNoteDao().insert(
                KnowledgeNoteEntity(title = title.trim(), encryptedBody = encrypted, tagsCsv = tags.trim())
            )
            val (s, p, o) = LocalSemanticSearchEngine.extractTriple(body, "Knowledge")
            database.memoryFactDao().insert(
                MemoryFactEntity(category = "Knowledge", subject = s, predicate = p, objectValue = o)
            )
        }
    }

    fun searchLocalRag(query: String) {
        ragSearchJob?.cancel()
        ragSearchJob = viewModelScope.launch(Dispatchers.Default) {
            val notes = database.knowledgeNoteDao().getAllSnapshot()
            _ragResults.value = LocalSemanticSearchEngine.searchNotes(query, notes)
        }
    }

    fun addMemoryFact(statement: String, category: String) {
        if (statement.isBlank()) return
        val (s, p, o) = LocalSemanticSearchEngine.extractTriple(statement, category)
        viewModelScope.launch(Dispatchers.IO) {
            database.memoryFactDao().insert(
                MemoryFactEntity(category = category, subject = s, predicate = p, objectValue = o)
            )
        }
    }

    fun toggleMemoryApproval(fact: MemoryFactEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            database.memoryFactDao().update(fact.copy(userApproved = !fact.userApproved))
        }
    }

    fun deleteMemoryFact(id: Long) {
        viewModelScope.launch(Dispatchers.IO) { database.memoryFactDao().deleteById(id) }
    }

    fun deleteKnowledgeNote(id: Long) {
        viewModelScope.launch(Dispatchers.IO) { database.knowledgeNoteDao().deleteById(id) }
    }

    fun addShortcutWord(trigger: String, expansion: String, langCode: String) {
        if (expansion.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            database.personalWordDao().insert(
                PersonalWordEntity(
                    word = expansion.trim(),
                    languageCode = langCode,
                    frequency = 950,
                    shortcutTrigger = trigger.trim().ifBlank { null },
                    isStyleLearned = false
                )
            )
        }
    }

    fun deletePersonalWord(id: Long) {
        viewModelScope.launch(Dispatchers.IO) { database.personalWordDao().deleteById(id) }
    }

    fun applyProfile(profile: KeyboardProfileEntity) {
        updatePrefs { current ->
            current.copy(
                themeId = runCatching { KeyboardThemeId.valueOf(profile.themeId) }.getOrDefault(current.themeId),
                layoutMode = runCatching { KeyboardLayoutMode.valueOf(profile.layoutMode) }.getOrDefault(current.layoutMode),
                keyShape = runCatching { KeyShapeStyle.valueOf(profile.keyShape) }.getOrDefault(current.keyShape),
                keyHeightDp = profile.keyHeightDp,
                keySpacingDp = profile.keySpacingDp,
                fontSizeSp = profile.fontSizeSp,
                hapticEnabled = profile.hapticEnabled,
                soundEnabled = profile.soundEnabled,
                animationsEnabled = profile.animationsEnabled,
                useCustomAiTheme = false,
                customAiButtons = profile.customAiButtonsCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            )
        }
    }

    fun saveCurrentAsProfile(name: String) {
        if (name.isBlank()) return
        val p = preferences.value
        viewModelScope.launch(Dispatchers.IO) {
            database.keyboardProfileDao().insert(
                KeyboardProfileEntity(
                    name = name.trim(),
                    themeId = p.themeId.name,
                    layoutMode = p.layoutMode.name,
                    keyShape = p.keyShape.name,
                    keyHeightDp = p.keyHeightDp,
                    keySpacingDp = p.keySpacingDp,
                    fontSizeSp = p.fontSizeSp,
                    hapticEnabled = p.hapticEnabled,
                    soundEnabled = p.soundEnabled,
                    animationsEnabled = p.animationsEnabled,
                    customAiButtonsCsv = p.customAiButtons.joinToString(",")
                )
            )
        }
    }

    fun addWorkflowRule(name: String, trigger: String, template: String) {
        if (name.isBlank() || template.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            database.workflowRuleDao().insert(
                WorkflowRuleEntity(
                    name = name.trim(),
                    triggerCommand = trigger.trim().ifBlank { "/custom" },
                    stepsDescription = "Analyze -> RAG Context -> Gemini Synthesis -> Verify",
                    promptTemplate = template.trim()
                )
            )
        }
    }

    fun toggleWorkflow(rule: WorkflowRuleEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            database.workflowRuleDao().update(rule.copy(enabled = !rule.enabled))
        }
    }

    fun deleteWorkflow(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            database.workflowRuleDao().deleteById(id)
        }
    }

    fun togglePlugin(plugin: PluginExtensionEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            database.pluginExtensionDao().update(plugin.copy(enabled = !plugin.enabled))
        }
    }

    fun toggleOfflinePack(code: String) {
        updatePrefs { p ->
            val next = p.downloadedLanguagePacks.toMutableSet()
            if (code in next) next.remove(code) else next.add(code)
            p.copy(downloadedLanguagePacks = next)
        }
    }

    fun updatePrefs(transform: (KeyboardPreferences) -> KeyboardPreferences) {
        viewModelScope.launch {
            prefsRepo.update { transform(it) }
        }
    }

    fun clearAllEncryptedUserData() {
        viewModelScope.launch(Dispatchers.IO) {
            database.clipboardDao().clearAll()
            database.personalWordDao().clearLearnedStyleWords()
            database.knowledgeNoteDao().clearAll()
            database.memoryFactDao().clearAll()
            PrivacyAuditLog.clear()
        }
    }

    private suspend fun buildRagContextForQuery(query: String): String = withContext(Dispatchers.Default) {
        val notes = database.knowledgeNoteDao().getAllSnapshot()
        val facts = database.memoryFactDao().getApprovedSnapshot()
        val noteHits = LocalSemanticSearchEngine.searchNotes(query, notes, topK = 2)
        val kgHits = LocalSemanticSearchEngine.queryKnowledgeGraph(query, facts, topK = 4)
        buildString {
            kgHits.forEach { appendLine("${it.subject} ${it.predicate} ${it.objectValue}") }
            noteHits.forEach { appendLine("${it.title}: ${it.snippet}") }
        }
    }

    fun setUniversalVoiceMode(mode: UniversalVoiceMode) {
        universalVoiceEngine.setMode(mode)
        updatePrefs { it.copy(universalVoiceMode = mode) }
    }

    fun setUvPreferredLanguage(code: String) {
        updatePrefs { it.copy(uvPreferredLanguageCode = code) }
    }

    fun setUvOtherLanguage(code: String) {
        updatePrefs { it.copy(uvOtherLanguageCode = code) }
    }

    fun toggleUvMyLanguage(code: String) {
        updatePrefs { p ->
            val list = p.uvMyLanguagesCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
            if (code in list) {
                if (list.size > 1) list.remove(code)
            } else {
                list.add(code)
            }
            p.copy(uvMyLanguagesCsv = list.joinToString(","))
        }
    }

    fun setUvVoiceProfile(profile: VoiceProfile) {
        updatePrefs { it.copy(uvVoiceProfile = profile) }
    }

    fun setUvVoiceSpeed(speed: Float) {
        updatePrefs { it.copy(uvVoiceSpeed = speed.coerceIn(0.8f, 1.5f)) }
    }

    fun setUvMovieOutputMode(mode: MovieOutputMode) {
        updatePrefs { it.copy(uvMovieOutputMode = mode) }
    }

    fun setUvHistoryRetention(retention: TranslationRetention) {
        updatePrefs { it.copy(uvHistoryRetention = retention) }
    }

    fun selectUvScenario(scenario: UniversalVoiceScenario, hasMicPermission: Boolean) {
        universalVoiceEngine.selectScenario(
            scenario = scenario,
            hostPackageName = keyboardController.state.value.hostPackageName,
            isPasswordProtected = keyboardController.state.value.isPasswordProtected,
            hasMicPermission = hasMicPermission
        )
    }

    fun toggleFloatingTranslateBubble(enabled: Boolean) {
        updatePrefs { it.copy(uvFloatingBubbleEnabled = enabled) }
        if (!enabled) universalVoiceEngine.setBubbleExpanded(false)
    }

    override fun onCleared() {
        universalVoiceEngine.release()
        speechTts.release()
        super.onCleared()
    }
}
