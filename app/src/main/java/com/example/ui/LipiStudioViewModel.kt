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
import com.example.core.ai.EmailQuickIntent
import com.example.core.ai.GeminiAiService
import com.example.core.ai.IntentAndVerificationResult
import com.example.core.ai.ModelRoute
import com.example.core.ai.PrivacyGuardConfig
import com.example.core.ai.ProviderPoolEntry
import com.example.core.language.BanglishTransliterator
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.LanguageDetector
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.DocumentMediaLoader
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandDispatcherGuard
import com.example.core.multimodal.VoicePipelineLog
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
import com.example.core.security.AppLockManager
import com.example.core.security.AppLockSession
import com.example.core.security.AuditRoute
import com.example.core.security.ClipboardPrivacyDecision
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
import kotlinx.coroutines.flow.catch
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

sealed interface ProviderProbeUiState {
    data object Idle : ProviderProbeUiState
    data object Checking : ProviderProbeUiState
    data class Result(
        val message: String,
        val isError: Boolean,
        val diagnosticDetail: String? = null
    ) : ProviderProbeUiState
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

    private val _preferences = MutableStateFlow(KeyboardPreferences())
    val preferences: StateFlow<KeyboardPreferences> = _preferences.asStateFlow()

    private val _prefsLoaded = MutableStateFlow(false)
    val prefsLoaded: StateFlow<Boolean> = _prefsLoaded.asStateFlow()

    private val _isAppUnlocked = MutableStateFlow(false)
    val isAppUnlocked: StateFlow<Boolean> = _isAppUnlocked.asStateFlow()

    private val _appLockError = MutableStateFlow<String?>(null)
    val appLockError: StateFlow<String?> = _appLockError.asStateFlow()

    val clipboardItems: StateFlow<List<ClipboardItemEntity>> = database.clipboardDao().observeAll()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val personalWords: StateFlow<List<PersonalWordEntity>> = database.personalWordDao().observeAll()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val knowledgeNotes: StateFlow<List<KnowledgeNoteEntity>> = database.knowledgeNoteDao().observeAll()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val memoryFacts: StateFlow<List<MemoryFactEntity>> = database.memoryFactDao().observeAll()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val profiles: StateFlow<List<KeyboardProfileEntity>> = database.keyboardProfileDao().observeAll()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val workflows: StateFlow<List<WorkflowRuleEntity>> = database.workflowRuleDao().observeAll()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val plugins: StateFlow<List<PluginExtensionEntity>> = database.pluginExtensionDao().observeAll()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val auditEntries: StateFlow<List<PrivacyAuditEntry>> = PrivacyAuditLog.entries
    val voiceState: StateFlow<VoiceUiState> = speechTts.voiceState
    val isTtsSpeaking: StateFlow<Boolean> = speechTts.isTtsSpeaking

    private val _providerPoolEntries = MutableStateFlow<List<ProviderPoolEntry>>(geminiService.getProviderPoolReport())
    val providerPoolEntries: StateFlow<List<ProviderPoolEntry>> = _providerPoolEntries.asStateFlow()

    private val _imageLaneStatus = MutableStateFlow<ProviderPoolEntry>(geminiService.getImageLaneStatus())
    val imageLaneStatus: StateFlow<ProviderPoolEntry> = _imageLaneStatus.asStateFlow()

    private val _providerProbeState = MutableStateFlow<ProviderProbeUiState>(ProviderProbeUiState.Idle)
    val providerProbeState: StateFlow<ProviderProbeUiState> = _providerProbeState.asStateFlow()

    init {
        viewModelScope.launch {
            geminiService.providerHealthFlow.collect {
                _providerPoolEntries.value = geminiService.getProviderPoolReport()
            }
        }
    }

    fun refreshProviderPool() {
        _providerPoolEntries.value = geminiService.getProviderPoolReport()
        _imageLaneStatus.value = geminiService.getImageLaneStatus()
    }

    fun runLiveProviderCheck() {
        if (_providerProbeState.value is ProviderProbeUiState.Checking) return
        _providerProbeState.value = ProviderProbeUiState.Checking
        viewModelScope.launch {
            val res = geminiService.probeProviderPool(currentGuard())
            refreshProviderPool()
            res.fold(
                onSuccess = { resp ->
                    val failoverNote = if (resp.usedFailover) " (via failover, ${resp.attempts.size} attempts)" else ""
                    _providerProbeState.value = ProviderProbeUiState.Result(
                        message = "Sayan AI is connected and ready.",
                        isError = false,
                        diagnosticDetail = "Connected to ${resp.providerDisplayName} (${resp.modelId}) in ${resp.latencyMs}ms$failoverNote."
                    )
                },
                onFailure = { err ->
                    _providerProbeState.value = ProviderProbeUiState.Result(
                        message = "Sayan AI is currently unavailable. Core keyboard features continue normally offline.",
                        isError = true,
                        diagnosticDetail = geminiService.formatUserFacingAiError(err)
                    )
                }
            )
        }
    }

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

    private val _openAiLabTrigger = MutableStateFlow(0)
    val openAiLabTrigger: StateFlow<Int> = _openAiLabTrigger.asStateFlow()

    private var activeAiJob: Job? = null
    private val voiceCommandGuard = VoiceCommandDispatcherGuard()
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
            runCatching {
                database.personalWordDao().upsertLearnedWord(
                    word = word,
                    languageCode = preferences.value.activeLayout.shortCode
                )
            }
        },
        onLayoutChanged = { newLayout ->
            if (speechTts.isListening()) {
                speechTts.cancelListening()
                speechTts.resetVoiceState()
            }
            if (speechTts.isTtsSpeaking.value) {
                speechTts.stopSpeaking()
            }
            val synced = _preferences.value.withLayoutSwitched(newLayout)
            _preferences.value = synced
            universalVoiceEngine.syncPreferences(synced)
            updatePrefs { it.withLayoutSwitched(newLayout) }
        }
    )

    val keyboardUiState: StateFlow<KeyboardUiState> = keyboardController.state

    init {
        refreshImeStatus()
        viewModelScope.launch {
            prefsRepo.preferences
                .catch { emit(KeyboardPreferences()) }
                .collect { loaded ->
                    val isFirstEmission = !_prefsLoaded.value
                    _preferences.value = loaded
                    if (isFirstEmission) {
                        val initiallyUnlocked = !loaded.isAppLockConfigured()
                        _isAppUnlocked.value = initiallyUnlocked
                        AppLockSession.setUnlocked(initiallyUnlocked)
                        _prefsLoaded.value = true
                    }
                }
        }
        viewModelScope.launch(Dispatchers.Main.immediate) {
            runCatching { speechTts.initTts() }
        }

        viewModelScope.launch(Dispatchers.IO) {
            runCatching { database.clipboardDao().deleteExpired(System.currentTimeMillis()) }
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

            override fun deleteSelection(): Boolean {
                if (!sandboxSelectAll) return false
                sandboxSelectAll = false
                _sandboxText.value = ""
                _sandboxCursor.value = 0
                return true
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
                    val cmdOverridesUv = st.detectedCommand is VoiceCommand.StopListening ||
                        st.detectedCommand is VoiceCommand.StopSpeaking ||
                        st.detectedCommand is VoiceCommand.OpenMeetingMode ||
                        st.detectedCommand is VoiceCommand.OpenMovieMode ||
                        st.detectedCommand is VoiceCommand.SwitchBangla ||
                        st.detectedCommand is VoiceCommand.SwitchEnglish ||
                        st.detectedCommand is VoiceCommand.SwitchHindi ||
                        st.detectedCommand is VoiceCommand.SwitchArabic ||
                        st.detectedCommand is VoiceCommand.SetPreferredLanguage
                    if (uvSnap.isSessionActive && uvSnap.isMicActive && !cmdOverridesUv) {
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
                    val detectedCmd = st.detectedCommand
                    if (detectedCmd != null) {
                        VoicePipelineLog.record("INTENT", "cmd=${detectedCmd::class.simpleName}")
                        if (!voiceCommandGuard.shouldExecute(detectedCmd)) {
                            speechTts.resetVoiceState()
                            return@collect
                        }
                        activeAiJob?.cancel()
                        activeAiJob = null
                        VoicePipelineLog.record("ACTION", "dispatch=${detectedCmd::class.simpleName}")
                    }
                    when (val cmd = detectedCmd) {
                        is VoiceCommand.ClearText -> {
                            keyboardController.requestClearAllConfirmation()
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
                                    runCatching { cm?.setPrimaryClip(clip) }
                                    copySandboxToEncryptedVault()
                                    keyboardController.showInlineStatus(if (sensitive) "Copied (masked in vault)." else "Copied text.")
                                }
                            }
                        }
                        is VoiceCommand.CutText -> {
                            if (keyboardController.state.value.isPasswordProtected) {
                                keyboardController.showInlineStatus("Cut blocked in password fields.")
                            } else {
                                val text = (_sandboxText.value + _sandboxComposing.value).trim()
                                if (text.isBlank()) {
                                    keyboardController.showInlineStatus("No text to cut.")
                                } else {
                                    val sensitive = SensitiveDataDetector.inspect(text).hasSensitiveData
                                    val cm = appContext.getSystemService(android.content.ClipboardManager::class.java)
                                    val clip = android.content.ClipData.newPlainText("Sayan Keyboard", text)
                                    if (sensitive && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                                        clip.description.extras = android.os.PersistableBundle().apply {
                                            putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
                                        }
                                    }
                                    runCatching { cm?.setPrimaryClip(clip) }
                                    clearSandbox()
                                    keyboardController.showInlineStatus(if (sensitive) "Cut sensitive text (protected)." else "Cut text to clipboard.")
                                }
                            }
                        }
                        is VoiceCommand.PasteText -> {
                            if (keyboardController.state.value.isPasswordProtected ||
                                AppLockSession.isCurrentlyLocked(preferences.value.isAppLockConfigured())
                            ) {
                                keyboardController.showInlineStatus("Voice paste blocked for security.")
                            } else {
                                val cm = appContext.getSystemService(android.content.ClipboardManager::class.java)
                                val clip = runCatching { cm?.primaryClip }.getOrNull()
                                val pasted = if (clip != null && clip.itemCount > 0) {
                                    runCatching { clip.getItemAt(0)?.coerceToText(appContext)?.toString() }.getOrNull().orEmpty()
                                } else ""
                                if (pasted.isBlank()) {
                                    keyboardController.showInlineStatus("Clipboard is empty.")
                                } else {
                                    keyboardController.commitTextDirect(pasted)
                                    keyboardController.showInlineStatus("Pasted from clipboard.")
                                }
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
                            val prefs = preferences.value
                            val tag = prefs.resolveVoiceLocale(keyboardController.state.value.activeLayout)
                            speechTts.startListening(
                                languageTag = tag,
                                silenceTimeoutMs = prefs.voiceSilenceTimeoutSec * 1000L,
                                autoStopEnabled = prefs.voiceAutoStopEnabled
                            )
                        }
                        is VoiceCommand.SwitchBangla -> switchLanguageFromVoice(KeyboardLayoutKind.BANGLA_PHONETIC)
                        is VoiceCommand.SwitchEnglish -> switchLanguageFromVoice(KeyboardLayoutKind.ENGLISH_QWERTY)
                        is VoiceCommand.SwitchHindi -> switchLanguageFromVoice(KeyboardLayoutKind.HINDI_DEVANAGARI)
                        is VoiceCommand.SwitchArabic -> switchLanguageFromVoice(KeyboardLayoutKind.ARABIC_STANDARD)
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
                        is VoiceCommand.OpenMovieMode -> {
                            val hasMic = androidx.core.content.ContextCompat.checkSelfPermission(
                                appContext,
                                android.Manifest.permission.RECORD_AUDIO
                            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                            val uvCur = universalVoiceEngine.state.value
                            if (uvCur.isMicActive || uvCur.isTranslatingChunk) {
                                universalVoiceEngine.pauseSession()
                            }
                            universalVoiceEngine.selectScenario(
                                scenario = UniversalVoiceScenario.MOVIE_VIDEO,
                                hasMicPermission = hasMic
                            )
                            keyboardController.setSubPanel(KeyboardSubPanel.UNIVERSAL_VOICE)
                            keyboardController.showInlineStatus("Opened Movie / Video translate mode.")
                        }
                        is VoiceCommand.OpenMeetingMode -> {
                            val hasMic = androidx.core.content.ContextCompat.checkSelfPermission(
                                appContext,
                                android.Manifest.permission.RECORD_AUDIO
                            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                            val uvCur = universalVoiceEngine.state.value
                            if (uvCur.isMicActive || uvCur.isTranslatingChunk) {
                                universalVoiceEngine.pauseSession()
                            }
                            universalVoiceEngine.selectScenario(
                                scenario = UniversalVoiceScenario.MEETING,
                                hasMicPermission = hasMic
                            )
                            keyboardController.setSubPanel(KeyboardSubPanel.UNIVERSAL_VOICE)
                            keyboardController.showInlineStatus("Opened Meeting mode.")
                        }
                        is VoiceCommand.SmartReply -> {
                            keyboardController.setSubPanel(KeyboardSubPanel.AI_COPILOT)
                            keyboardController.generateSmartReplies(incomingOverride = _sandboxText.value.trim().ifBlank { null })
                            keyboardController.showInlineStatus("Generating Smart Replies...")
                        }
                        is VoiceCommand.WriteEmailReply -> {
                            keyboardController.setSmartReplyEmailMode(true)
                            keyboardController.setSubPanel(KeyboardSubPanel.AI_COPILOT)
                            keyboardController.generateSmartReplies(
                                incomingOverride = _sandboxText.value.trim().ifBlank { null },
                                emailIntent = EmailQuickIntent.REPLY_PROFESSIONALLY
                            )
                            keyboardController.showInlineStatus("Drafting professional email reply...")
                        }
                        is VoiceCommand.SetPreferredLanguage -> {
                            setUvPreferredLanguage(cmd.languageCode)
                            val label = _preferences.value.preferredLanguageLabel(_preferences.value.activeLayout)
                            keyboardController.showInlineStatus("Preferred language set to $label.")
                        }
                        is VoiceCommand.StopSpeaking -> {
                            speechTts.stopSpeaking()
                            keyboardController.showInlineStatus("Speech output stopped.")
                        }
                        is VoiceCommand.StopListening -> {
                            speechTts.stopListening()
                            speechTts.stopSpeaking()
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
                            handleSandboxDictationFinalResult(st)
                        }
                    }
                    if (st.detectedCommand !is VoiceCommand.StopListening &&
                        st.detectedCommand !is VoiceCommand.StopSpeaking &&
                        st.detectedCommand !is VoiceCommand.StartVoice
                    ) {
                        speechTts.resetVoiceState()
                    }
                }
            }
        }
    }

    private fun handleSandboxDictationFinalResult(st: VoiceUiState.FinalResult) {
        val activeLayout = keyboardController.state.value.activeLayout
        val preferBanglish = activeLayout == KeyboardLayoutKind.BANGLISH_HYBRID
        val candidates = st.rawCandidates.ifEmpty { listOf(st.text) }
        val localCleaned = com.example.core.multimodal.VoiceCommandParser.cleanImperfectDictation(
            raw = st.text,
            preferBanglish = preferBanglish
        ).ifBlank { st.text }
        val guard = currentGuard()
        val shouldRefine = guard.allowCloudAi &&
            !guard.incognitoMode &&
            geminiService.isNetworkOnline() &&
            com.example.core.multimodal.VoiceCommandParser.shouldRefineWithAi(candidates, st.text, preferBanglish)

        fun insertText(value: String) {
            val cur = _sandboxText.value
            val needsLeadingSpace = cur.isNotEmpty() && !cur.endsWith(" ") && !cur.endsWith("\n") && !sandboxSelectAll
            val textToInsert = (if (needsLeadingSpace) " " else "") + value
            keyboardController.commitTextDirect(textToInsert)
        }

        if (!shouldRefine) {
            insertText(localCleaned)
            return
        }
        val (targetLangLabel, scriptRule) = when (activeLayout) {
            KeyboardLayoutKind.BANGLISH_HYBRID -> "Banglish" to "Write natural Romanized Bengali (Banglish) in Latin letters, keeping English loanwords in English"
            KeyboardLayoutKind.BANGLA_PHONETIC,
            KeyboardLayoutKind.BANGLA_FIXED,
            KeyboardLayoutKind.BANGLA_PROVAT,
            KeyboardLayoutKind.BANGLA_NATIONAL,
            KeyboardLayoutKind.BANGLA_CUSTOM -> "Bangla" to "Write natural Bangla script (বাংলা), keeping English technical terms/names accurate"
            KeyboardLayoutKind.HINDI_DEVANAGARI -> "Hindi" to "Write natural Hindi Devanagari script (हिन्दी)"
            KeyboardLayoutKind.ARABIC_STANDARD -> "Arabic" to "Write natural Arabic script (العربية)"
            KeyboardLayoutKind.ENGLISH_QWERTY -> "English" to "Write natural English"
        }
        val capturedEpoch = keyboardController.currentHostAttachEpoch()
        val recentBefore = _sandboxText.value.takeLast(120)
        keyboardController.showInlineStatus("Refining speech ($targetLangLabel)...")
        viewModelScope.launch {
            val refined = geminiService.refineDictationTranscript(
                candidates = candidates,
                targetLanguageLabel = targetLangLabel,
                targetScriptRule = scriptRule,
                recentContextBeforeCursor = recentBefore,
                guard = guard
            )
            if (keyboardController.currentHostAttachEpoch() != capturedEpoch) return@launch
            keyboardController.dismissAiPreview()
            insertText(refined?.takeIf { it.isNotBlank() } ?: localCleaned)
        }
    }

    /**
     * Called when the host activity backgrounds or rotates.
     * Immediately kills any active microphone capture so background audio is never recorded.
     * Preserves Meeting transcript & notes across rotation and temporary backgrounding.
     */
    fun onHostBackgrounded(isConfigChange: Boolean = false, relockApp: Boolean = !isConfigChange) {
        if (!isConfigChange) {
            speechTts.cancelListening()
            speechTts.resetVoiceState()
        }
        universalVoiceEngine.onHostBackgrounded(isConfigChange = isConfigChange)
        if (!isConfigChange && relockApp && preferences.value.isAppLockConfigured()) {
            lockApp()
        }
    }

    fun lockApp() {
        if (preferences.value.isAppLockConfigured()) {
            _isAppUnlocked.value = false
            AppLockSession.lock()
            _appLockError.value = null
        }
    }

    fun clearAppLockError() {
        _appLockError.value = null
    }

    fun enableAppLock(pin: String, enableBiometric: Boolean = false): Boolean {
        if (!AppLockManager.isValidPinFormat(pin)) {
            _appLockError.value = "PIN must be ${AppLockManager.MIN_PIN_LENGTH}–${AppLockManager.MAX_PIN_LENGTH} digits."
            return false
        }
        val record = AppLockManager.hashPin(pin)
        val current = _preferences.value
        val updated = current.copy(
            appLockEnabled = true,
            biometricUnlockEnabled = enableBiometric,
            appLockPinHash = record.hash,
            appLockPinSalt = record.saltHex,
            appLockFailedAttempts = 0,
            appLockLockoutUntilMs = 0L,
            appLockLockoutUntilElapsedMs = 0L,
            appLockLockoutBootCount = -1
        )
        _preferences.value = updated
        _isAppUnlocked.value = true
        AppLockSession.setUnlocked(true)
        AppLockManager.resetMonotonicLockoutAnchor()
        _appLockError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            prefsRepo.update {
                it.copy(
                    appLockEnabled = true,
                    biometricUnlockEnabled = enableBiometric,
                    appLockPinHash = record.hash,
                    appLockPinSalt = record.saltHex,
                    appLockFailedAttempts = 0,
                    appLockLockoutUntilMs = 0L,
                    appLockLockoutUntilElapsedMs = 0L,
                    appLockLockoutBootCount = -1
                )
            }
        }
        PrivacyAuditLog.record("App Lock", AuditRoute.ON_DEVICE_ONLY, "Enabled App Lock with salted PBKDF2 PIN.")
        return true
    }

    fun changeAppLockPin(currentPin: String, newPin: String): Boolean {
        val prefs = _preferences.value
        if (!prefs.isAppLockConfigured()) {
            return enableAppLock(newPin, prefs.biometricUnlockEnabled)
        }
        val bootCount = AppLockManager.currentBootCount(appContext)
        if (AppLockManager.isLockedOut(
                lockoutUntilMs = prefs.appLockLockoutUntilMs,
                lockoutUntilElapsedMs = prefs.appLockLockoutUntilElapsedMs,
                lockoutBootCount = prefs.appLockLockoutBootCount,
                currentBootCount = bootCount
            )
        ) {
            val sec = AppLockManager.remainingLockoutSeconds(
                lockoutUntilMs = prefs.appLockLockoutUntilMs,
                lockoutUntilElapsedMs = prefs.appLockLockoutUntilElapsedMs,
                lockoutBootCount = prefs.appLockLockoutBootCount,
                currentBootCount = bootCount
            )
            _appLockError.value = "Locked out due to failed attempts. Try again in ${sec}s."
            return false
        }
        if (!AppLockManager.verifyPin(currentPin, prefs.appLockPinHash, prefs.appLockPinSalt)) {
            recordFailedPinAttempt()
            return false
        }
        if (!AppLockManager.isValidPinFormat(newPin)) {
            _appLockError.value = "New PIN must be ${AppLockManager.MIN_PIN_LENGTH}–${AppLockManager.MAX_PIN_LENGTH} digits."
            return false
        }
        val record = AppLockManager.hashPin(newPin)
        _preferences.value = prefs.copy(
            appLockPinHash = record.hash,
            appLockPinSalt = record.saltHex,
            appLockFailedAttempts = 0,
            appLockLockoutUntilMs = 0L,
            appLockLockoutUntilElapsedMs = 0L,
            appLockLockoutBootCount = -1
        )
        _appLockError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            prefsRepo.update {
                it.copy(
                    appLockPinHash = record.hash,
                    appLockPinSalt = record.saltHex,
                    appLockFailedAttempts = 0,
                    appLockLockoutUntilMs = 0L,
                    appLockLockoutUntilElapsedMs = 0L,
                    appLockLockoutBootCount = -1
                )
            }
        }
        PrivacyAuditLog.record("App Lock", AuditRoute.ON_DEVICE_ONLY, "PIN updated successfully.")
        return true
    }

    fun disableAppLock(currentPin: String): Boolean {
        val prefs = _preferences.value
        if (!prefs.isAppLockConfigured()) {
            _isAppUnlocked.value = true
            AppLockSession.setUnlocked(true)
            return true
        }
        val bootCount = AppLockManager.currentBootCount(appContext)
        if (AppLockManager.isLockedOut(
                lockoutUntilMs = prefs.appLockLockoutUntilMs,
                lockoutUntilElapsedMs = prefs.appLockLockoutUntilElapsedMs,
                lockoutBootCount = prefs.appLockLockoutBootCount,
                currentBootCount = bootCount
            )
        ) {
            val sec = AppLockManager.remainingLockoutSeconds(
                lockoutUntilMs = prefs.appLockLockoutUntilMs,
                lockoutUntilElapsedMs = prefs.appLockLockoutUntilElapsedMs,
                lockoutBootCount = prefs.appLockLockoutBootCount,
                currentBootCount = bootCount
            )
            _appLockError.value = "Locked out due to failed attempts. Try again in ${sec}s."
            return false
        }
        if (!AppLockManager.verifyPin(currentPin, prefs.appLockPinHash, prefs.appLockPinSalt)) {
            recordFailedPinAttempt()
            return false
        }
        _preferences.value = prefs.copy(
            appLockEnabled = false,
            biometricUnlockEnabled = false,
            appLockPinHash = "",
            appLockPinSalt = "",
            appLockFailedAttempts = 0,
            appLockLockoutUntilMs = 0L,
            appLockLockoutUntilElapsedMs = 0L,
            appLockLockoutBootCount = -1
        )
        _isAppUnlocked.value = true
        AppLockSession.setUnlocked(true)
        AppLockManager.resetMonotonicLockoutAnchor()
        _appLockError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            prefsRepo.update {
                it.copy(
                    appLockEnabled = false,
                    biometricUnlockEnabled = false,
                    appLockPinHash = "",
                    appLockPinSalt = "",
                    appLockFailedAttempts = 0,
                    appLockLockoutUntilMs = 0L,
                    appLockLockoutUntilElapsedMs = 0L,
                    appLockLockoutBootCount = -1
                )
            }
        }
        PrivacyAuditLog.record("App Lock", AuditRoute.ON_DEVICE_ONLY, "App Lock disabled after PIN verification.")
        return true
    }

    fun setBiometricUnlockEnabled(enabled: Boolean) {
        val prefs = _preferences.value
        if (!prefs.isAppLockConfigured() && enabled) {
            _appLockError.value = "Set a PIN first before enabling biometric unlock."
            return
        }
        _preferences.value = prefs.copy(biometricUnlockEnabled = enabled)
        viewModelScope.launch {
            prefsRepo.update { it.copy(biometricUnlockEnabled = enabled) }
        }
    }

    fun unlockWithPin(pin: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val prefs = _preferences.value
        if (!prefs.isAppLockConfigured()) {
            _isAppUnlocked.value = true
            AppLockSession.setUnlocked(true)
            _appLockError.value = null
            return true
        }
        val bootCount = AppLockManager.currentBootCount(appContext)
        if (AppLockManager.isLockedOut(
                lockoutUntilMs = prefs.appLockLockoutUntilMs,
                nowMs = nowMs,
                lockoutUntilElapsedMs = prefs.appLockLockoutUntilElapsedMs,
                lockoutBootCount = prefs.appLockLockoutBootCount,
                currentBootCount = bootCount
            )
        ) {
            val sec = AppLockManager.remainingLockoutSeconds(
                lockoutUntilMs = prefs.appLockLockoutUntilMs,
                nowMs = nowMs,
                lockoutUntilElapsedMs = prefs.appLockLockoutUntilElapsedMs,
                lockoutBootCount = prefs.appLockLockoutBootCount,
                currentBootCount = bootCount
            )
            _appLockError.value = "Too many failed attempts. Try again in ${sec}s."
            return false
        }
        return if (AppLockManager.verifyPin(pin, prefs.appLockPinHash, prefs.appLockPinSalt)) {
            _preferences.value = prefs.copy(
                appLockFailedAttempts = 0,
                appLockLockoutUntilMs = 0L,
                appLockLockoutUntilElapsedMs = 0L,
                appLockLockoutBootCount = -1
            )
            _isAppUnlocked.value = true
            AppLockSession.setUnlocked(true)
            AppLockManager.resetMonotonicLockoutAnchor()
            _appLockError.value = null
            viewModelScope.launch {
                prefsRepo.update {
                    it.copy(
                        appLockFailedAttempts = 0,
                        appLockLockoutUntilMs = 0L,
                        appLockLockoutUntilElapsedMs = 0L,
                        appLockLockoutBootCount = -1
                    )
                }
            }
            true
        } else {
            recordFailedPinAttempt(nowMs)
            false
        }
    }

    fun onBiometricSuccess() {
        val prefs = _preferences.value
        val bootCount = AppLockManager.currentBootCount(appContext)
        if (AppLockManager.isLockedOut(
                lockoutUntilMs = prefs.appLockLockoutUntilMs,
                lockoutUntilElapsedMs = prefs.appLockLockoutUntilElapsedMs,
                lockoutBootCount = prefs.appLockLockoutBootCount,
                currentBootCount = bootCount
            )
        ) {
            val sec = AppLockManager.remainingLockoutSeconds(
                lockoutUntilMs = prefs.appLockLockoutUntilMs,
                lockoutUntilElapsedMs = prefs.appLockLockoutUntilElapsedMs,
                lockoutBootCount = prefs.appLockLockoutBootCount,
                currentBootCount = bootCount
            )
            _appLockError.value = "Too many failed attempts. Try again in ${sec}s."
            return
        }
        _preferences.value = prefs.copy(
            appLockFailedAttempts = 0,
            appLockLockoutUntilMs = 0L,
            appLockLockoutUntilElapsedMs = 0L,
            appLockLockoutBootCount = -1
        )
        _isAppUnlocked.value = true
        AppLockSession.setUnlocked(true)
        AppLockManager.resetMonotonicLockoutAnchor()
        _appLockError.value = null
        viewModelScope.launch {
            prefsRepo.update {
                it.copy(
                    appLockFailedAttempts = 0,
                    appLockLockoutUntilMs = 0L,
                    appLockLockoutUntilElapsedMs = 0L,
                    appLockLockoutBootCount = -1
                )
            }
        }
    }

    fun onBiometricError(message: String) {
        if (message.isNotBlank()) {
            _appLockError.value = message
        }
    }

    private fun recordFailedPinAttempt(nowMs: Long = System.currentTimeMillis()) {
        val prefs = _preferences.value
        val bootCount = AppLockManager.currentBootCount(appContext)
        val outcome = AppLockManager.recordFailedAttempt(
            currentAttempts = prefs.appLockFailedAttempts,
            nowMs = nowMs,
            bootCount = bootCount
        )
        _preferences.value = prefs.copy(
            appLockFailedAttempts = outcome.attempts,
            appLockLockoutUntilMs = outcome.lockoutUntilMs,
            appLockLockoutUntilElapsedMs = outcome.lockoutUntilElapsedMs,
            appLockLockoutBootCount = outcome.lockoutBootCount
        )
        _appLockError.value = if (outcome.isLockedOut) {
            val lockoutSec = AppLockManager.remainingLockoutSeconds(
                lockoutUntilMs = outcome.lockoutUntilMs,
                nowMs = nowMs,
                lockoutUntilElapsedMs = outcome.lockoutUntilElapsedMs,
                lockoutBootCount = outcome.lockoutBootCount,
                currentBootCount = bootCount
            )
            "Too many failed attempts. Locked for ${lockoutSec}s."
        } else {
            "Incorrect PIN. ${outcome.remainingAttempts} attempt(s) left before lockout."
        }
        viewModelScope.launch(Dispatchers.IO) {
            prefsRepo.update {
                it.copy(
                    appLockFailedAttempts = outcome.attempts,
                    appLockLockoutUntilMs = outcome.lockoutUntilMs,
                    appLockLockoutUntilElapsedMs = outcome.lockoutUntilElapsedMs,
                    appLockLockoutBootCount = outcome.lockoutBootCount
                )
            }
        }
        PrivacyAuditLog.record(
            "App Lock",
            AuditRoute.BLOCKED_SENSITIVE_DATA,
            if (outcome.isLockedOut) "Brute-force lockout activated." else "Failed PIN attempt."
        )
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
                    previewMasked = if (assessment.hasSensitiveData) "[Sensitive item redacted]" else text.take(120),
                    isSensitive = assessment.hasSensitiveData,
                    category = if (assessment.hasSensitiveData) "OTP/Masked" else "Text",
                    expiresAt = expiresAt
                )
            )
            database.clipboardDao().trimUnpinnedToLimit(100)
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
            val tempFile = File(appContext.filesDir, "sayan_wallpaper.tmp")
            val maxBytes = 10L * 1024L * 1024L
            val copied = runCatching {
                val bmp = DocumentMediaLoader.loadBitmapFromUri(appContext, uri, maxDim = 1600)
                if (bmp != null) {
                    try {
                        FileOutputStream(tempFile).use { output ->
                            bmp.compress(Bitmap.CompressFormat.JPEG, 88, output)
                        }
                    } finally {
                        bmp.recycle()
                    }
                } else {
                    return@runCatching false
                }
                if (tempFile.exists() && tempFile.length() in 1L..maxBytes) {
                    if (!tempFile.renameTo(dest)) {
                        tempFile.copyTo(dest, overwrite = true)
                        tempFile.delete()
                    }
                    dest.exists() && dest.length() > 0L
                } else {
                    tempFile.delete()
                    false
                }
            }.getOrDefault(false)
            if (!copied) tempFile.delete()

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
            val old = _selectedImage.value
            _selectedImage.value = bmp
            if (old != null && old !== bmp && !old.isRecycled) {
                runCatching { old.recycle() }
            }
            if (bmp == null) {
                _multimodalOutput.value = AiLabState.Error("Could not decode the selected image.")
            }
        }
    }

    fun setCapturedImageBitmap(bitmap: Bitmap) {
        val old = _selectedImage.value
        _selectedImage.value = bitmap
        if (old != null && old !== bitmap && !old.isRecycled) {
            runCatching { old.recycle() }
        }
        _multimodalOutput.value = AiLabState.Idle
    }

    fun onPickDocument(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val doc = DocumentMediaLoader.loadDocument(appContext, uri)
            val oldPages = loadedDocBitmaps
            loadedDocBitmaps = doc.pageImages
            oldPages.forEach { if (!it.isRecycled) runCatching { it.recycle() } }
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
            // Never extract plaintext sensitive secrets (passwords/OTPs/cards/API keys/NIDs) into unencrypted memory_facts (DEF-004).
            val privacyCheck = SensitiveDataDetector.inspect(body)
            if (!privacyCheck.shouldBlockCloudUpload) {
                val safeText = if (privacyCheck.hasSensitiveData) privacyCheck.maskedText else body
                val (s, p, o) = LocalSemanticSearchEngine.extractTriple(safeText, "Knowledge")
                database.memoryFactDao().insert(
                    MemoryFactEntity(category = "Knowledge", subject = s, predicate = p, objectValue = o)
                )
            }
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
        val privacyCheck = SensitiveDataDetector.inspect(statement)
        if (privacyCheck.shouldBlockCloudUpload) {
            PrivacyAuditLog.record(
                "Memory Vault",
                AuditRoute.BLOCKED_SENSITIVE_DATA,
                "Blocked storing high-risk secret in plaintext knowledge graph."
            )
            return
        }
        val safeText = if (privacyCheck.hasSensitiveData) privacyCheck.maskedText else statement
        val (s, p, o) = LocalSemanticSearchEngine.extractTriple(safeText, category)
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
                    stepsDescription = "Analyze -> RAG Context -> Sayan AI Synthesis -> Verify",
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
        viewModelScope.launch(Dispatchers.IO) {
            prefsRepo.update { transform(it) }
        }
    }

    fun clearAllEncryptedUserData() {
        universalVoiceEngine.deleteSessionHistory(id = null)
        keyboardController.clearSmartReply()
        com.example.core.multimodal.VoicePipelineLog.clear()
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

    private fun switchLanguageFromVoice(layout: KeyboardLayoutKind) {
        activeAiJob?.cancel()
        activeAiJob = null
        val uvCur = universalVoiceEngine.state.value
        if (uvCur.isMicActive || uvCur.isTranslatingChunk) {
            universalVoiceEngine.pauseSession()
        }
        if (speechTts.isListening()) {
            speechTts.cancelListening()
            speechTts.resetVoiceState()
        }
        if (speechTts.isTtsSpeaking.value) {
            speechTts.stopSpeaking()
        }
        val synced = _preferences.value.withLayoutSwitched(layout)
        _preferences.value = synced
        keyboardController.setLayout(layout, notifyHost = false)
        universalVoiceEngine.syncPreferences(synced)
        updatePrefs { it.withLayoutSwitched(layout) }
    }

    fun setUvPreferredLanguage(code: String) {
        activeAiJob?.cancel()
        activeAiJob = null
        val uvCur = universalVoiceEngine.state.value
        if (uvCur.isMicActive || uvCur.isTranslatingChunk) {
            universalVoiceEngine.pauseSession()
        }
        if (speechTts.isListening()) {
            speechTts.cancelListening()
            speechTts.resetVoiceState()
        }
        if (speechTts.isTtsSpeaking.value) {
            speechTts.stopSpeaking()
        }
        val synced = _preferences.value.withPreferredLanguage(code)
        _preferences.value = synced
        keyboardController.setLayout(synced.activeLayout, notifyHost = false)
        universalVoiceEngine.syncPreferences(synced)
        updatePrefs { it.withPreferredLanguage(code) }
    }

    fun setUvOtherLanguage(code: String) {
        updatePrefs {
            val nextPref = if (it.uvPreferredLanguageCode.equals(code, ignoreCase = true)) it.uvOtherLanguageCode else it.uvPreferredLanguageCode
            it.copy(uvPreferredLanguageCode = nextPref, uvOtherLanguageCode = code)
        }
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

    fun onSharedTextForSmartReply(rawText: String) {
        val prefs = preferences.value
        if (AppLockSession.isCurrentlyLocked(prefs.isAppLockConfigured())) return
        val cappedText = rawText.trim().take(4_000)
        val isPrivate = prefs.incognitoMode || prefs.operatingMode == UserOperatingMode.PRIVATE
        when (val decision = SensitiveDataDetector.evaluateSmartReplyClipboard(
            rawText = cappedText,
            isPasswordField = keyboardController.state.value.isPasswordProtected,
            isIncognitoOrPrivate = isPrivate,
            isMarkedSensitiveByOs = false,
            autoBlockSensitiveData = prefs.autoBlockSensitiveData
        )) {
            is ClipboardPrivacyDecision.Allowed -> {
                keyboardController.setSmartReplySourceText(decision.text, resetEmailMode = true)
                keyboardController.setShowSmartReplyTab(true)
                viewModelScope.launch {
                    prefsRepo.setPendingSharedSmartReplyText(decision.text)
                }
                _openAiLabTrigger.value = _openAiLabTrigger.value + 1
            }
            is ClipboardPrivacyDecision.Blocked -> {
                keyboardController.showInlineStatus(decision.reason)
                PrivacyAuditLog.record(
                    "Shared Smart Reply",
                    if (isPrivate) AuditRoute.BLOCKED_INCOGNITO else AuditRoute.BLOCKED_SENSITIVE_DATA,
                    decision.reason
                )
            }
            ClipboardPrivacyDecision.Empty -> Unit
        }
    }

    fun readClipboardForSmartReply(): String? {
        val prefs = preferences.value
        val cm = appContext.getSystemService(android.content.ClipboardManager::class.java)
        val clip = cm?.primaryClip ?: return null
        if (clip.itemCount <= 0) return null
        val markedSensitive = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            clip.description?.extras?.getBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, false) == true
        } else {
            false
        }
        val raw = runCatching { clip.getItemAt(0)?.coerceToText(appContext)?.toString() }.getOrNull()
        val isPrivate = prefs.incognitoMode || prefs.operatingMode == UserOperatingMode.PRIVATE
        return when (val decision = SensitiveDataDetector.evaluateSmartReplyClipboard(
            rawText = raw,
            isPasswordField = keyboardController.state.value.isPasswordProtected,
            isIncognitoOrPrivate = isPrivate,
            isMarkedSensitiveByOs = markedSensitive,
            autoBlockSensitiveData = prefs.autoBlockSensitiveData
        )) {
            is ClipboardPrivacyDecision.Allowed -> decision.text
            is ClipboardPrivacyDecision.Blocked -> {
                keyboardController.showInlineStatus(decision.reason)
                PrivacyAuditLog.record(
                    "Smart Reply Clipboard",
                    if (isPrivate) AuditRoute.BLOCKED_INCOGNITO else AuditRoute.BLOCKED_SENSITIVE_DATA,
                    decision.reason
                )
                null
            }
            ClipboardPrivacyDecision.Empty -> null
        }
    }

    override fun onCleared() {
        val img = _selectedImage.value
        _selectedImage.value = null
        if (img != null && !img.isRecycled) runCatching { img.recycle() }
        loadedDocBitmaps.forEach { if (!it.isRecycled) runCatching { it.recycle() } }
        loadedDocBitmaps = emptyList()
        universalVoiceEngine.release()
        speechTts.release()
        super.onCleared()
    }
}
