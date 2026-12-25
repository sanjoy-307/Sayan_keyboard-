package com.example.ime

import android.content.BroadcastReceiver
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodSubtype
import android.util.Log
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.example.core.agent.CalculatorTool
import com.example.core.ai.AiStreamEvent
import com.example.core.ai.AiTaskKind
import com.example.core.ai.EmailQuickIntent
import com.example.core.ai.GeminiAiService
import com.example.core.ai.PrivacyGuardConfig
import com.example.core.ai.configureAppCheck
import com.example.core.language.BanglishTransliterator
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.LanguageDetector
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandDispatcherGuard
import com.example.core.multimodal.VoicePipelineLog
import com.example.core.multimodal.VoiceUiState
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.platform.PlatformTarget
import com.example.core.platform.UserOperatingMode
import com.example.core.rag.LocalSemanticSearchEngine
import com.example.core.security.AppLockSession
import com.example.core.security.EditorInputClassifier
import com.example.core.security.KeystoreCryptoEngine
import com.example.core.security.SensitiveDataDetector
import com.example.core.universalvoice.UniversalVoiceEngine
import com.example.core.universalvoice.UniversalVoiceScenario
import com.example.data.local.ClipboardItemEntity
import com.example.data.local.KeyboardPreferences
import com.example.data.local.LipiDatabase
import com.example.data.local.LipiPreferencesRepository
import com.example.ui.theme.LipiAITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Full Android InputMethodService (IME) for Sayan Keyboard.
 * Properly manages LifecycleOwner, ViewModelStoreOwner, and SavedStateRegistryOwner
 * on the IME decorView so Jetpack Compose renders safely in any host application.
 */
class LipiInputMethodService :
    InputMethodService(),
    LifecycleOwner,
    ViewModelStoreOwner,
    SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val store = ViewModelStore()
    private val savedStateController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val viewModelStore: ViewModelStore get() = store
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private val coroutineExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable !is CancellationException) {
            Log.e("LipiIME", "Unhandled IME coroutine failure", throwable)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + coroutineExceptionHandler)

    private lateinit var database: LipiDatabase
    private lateinit var prefsRepo: LipiPreferencesRepository
    private lateinit var geminiService: GeminiAiService
    private lateinit var speechTts: SpeechAndTtsManager
    private lateinit var controller: KeyboardController
    private lateinit var universalVoiceEngine: UniversalVoiceEngine

    private var currentPrefs = KeyboardPreferences()
    private var clipboardManager: ClipboardManager? = null
    private var voiceTranslateJob: Job? = null
    private val voiceCommandGuard = VoiceCommandDispatcherGuard()
    private var activeEditorInfo: EditorInfo? = null
    private var lastSelfInputEditAtMs: Long = 0L
    private var screenOffReceiverRegistered = false
    private val needsMicPermissionBanner = kotlinx.coroutines.flow.MutableStateFlow(false)
    private val micPermissionListener: (Boolean) -> Unit = { granted ->
        needsMicPermissionBanner.value = !granted
        if (granted && ::controller.isInitialized) {
            controller.dismissAiPreview()
        }
    }

    private fun setLifecycleStateSafely(target: Lifecycle.State) {
        try {
            val current = lifecycleRegistry.currentState
            if (current == Lifecycle.State.DESTROYED || current == target) return
            if (target.isAtLeast(Lifecycle.State.STARTED) && !current.isAtLeast(Lifecycle.State.CREATED)) {
                lifecycleRegistry.currentState = Lifecycle.State.CREATED
            }
            lifecycleRegistry.currentState = target
        } catch (t: Throwable) {
            Log.w("LipiIME", "Skipped unsafe lifecycle transition to $target", t)
        }
    }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                cleanupInputSession()
            }
        }
    }

    private var lastClipboardTextHash: Int = 0
    private var lastClipboardSavedAtMs: Long = 0L

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (!currentPrefs.clipboardHistoryEnabled ||
            currentPrefs.incognitoMode ||
            currentPrefs.operatingMode == UserOperatingMode.PRIVATE ||
            AppLockSession.isCurrentlyLocked(currentPrefs.isAppLockConfigured()) ||
            (::controller.isInitialized && (controller.state.value.isPasswordProtected || controller.state.value.isLearningRestrictedByHost))
        ) {
            return@OnPrimaryClipChangedListener
        }
        val clip = runCatching { clipboardManager?.primaryClip }.getOrNull() ?: return@OnPrimaryClipChangedListener
        val markedSensitive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
        } else false
        if (markedSensitive || clip.itemCount <= 0) {
            return@OnPrimaryClipChangedListener
        }
        val text = runCatching { clip.getItemAt(0)?.coerceToText(this)?.toString() }.getOrNull().orEmpty()
        if (text.isNotBlank()) {
            val nowMs = System.currentTimeMillis()
            val textHash = text.hashCode()
            if (textHash == lastClipboardTextHash && (nowMs - lastClipboardSavedAtMs) < 3_000L) {
                return@OnPrimaryClipChangedListener
            }
            lastClipboardTextHash = textHash
            lastClipboardSavedAtMs = nowMs
            val assessment = SensitiveDataDetector.inspect(text)
            val encrypted = runCatching { KeystoreCryptoEngine.encrypt(text) }.getOrNull()
                ?: return@OnPrimaryClipChangedListener
            val expireHours = currentPrefs.clipboardAutoExpireHours
            val expiresAt = if (expireHours > 0) nowMs + expireHours * 3_600_000L else null
            serviceScope.launch(Dispatchers.IO) {
                runCatching {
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
                }.onFailure { Log.w("LipiIME", "Clipboard persist skipped", it) }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        runCatching { savedStateController.performRestore(null) }
            .onFailure { Log.w("LipiIME", "SavedState restore skipped", it) }
        setLifecycleStateSafely(Lifecycle.State.CREATED)
        MicPermissionResultBus.addListener(micPermissionListener)

        runCatching { configureAppCheck(applicationContext, null) }
            .onFailure { Log.w("LipiIME", "App Check init deferred", it) }
        database = LipiDatabase.getInstance(applicationContext)
        prefsRepo = LipiPreferencesRepository(applicationContext)
        geminiService = GeminiAiService(applicationContext)
        speechTts = SpeechAndTtsManager(applicationContext)
        universalVoiceEngine = UniversalVoiceEngine(serviceScope, geminiService, speechTts)
        val dictionary = OfflineDictionaryEngine()

        controller = KeyboardController(
            scope = serviceScope,
            dictionary = dictionary,
            geminiAiService = geminiService,
            onLearnWord = { word ->
                runCatching {
                    database.personalWordDao().upsertLearnedWord(
                        word = word,
                        languageCode = currentPrefs.activeLayout.shortCode
                    )
                }.onFailure { Log.w("LipiIME", "Personal word learn skipped", it) }
            },
            onLayoutChanged = { newLayout ->
                val uvCur = universalVoiceEngine.state.value
                val uvActive = uvCur.isMicActive || uvCur.isTranslatingChunk || uvCur.isAutoLoopActive
                if (!uvActive) {
                    voiceTranslateJob?.cancel()
                    voiceTranslateJob = null
                    if (speechTts.isListening()) {
                        speechTts.cancelListening()
                        speechTts.resetVoiceState()
                    }
                    if (speechTts.isTtsSpeaking.value) {
                        speechTts.stopSpeaking()
                    }
                }
                currentPrefs = currentPrefs.withLayoutSwitched(newLayout)
                universalVoiceEngine.syncPreferences(currentPrefs)
                serviceScope.launch {
                    runCatching { prefsRepo.update { it.withLayoutSwitched(newLayout) } }
                }
            }
        )

        serviceScope.launch {
            val safePrefsFlow = prefsRepo.preferences.catch { e ->
                Log.w("LipiIME", "Prefs flow error; using defaults", e)
                emit(currentPrefs)
            }
            val safeWordsFlow = database.personalWordDao().observeAll().catch { e ->
                Log.w("LipiIME", "Personal words flow error; using empty list", e)
                emit(emptyList())
            }
            combine(safePrefsFlow, safeWordsFlow) { prefs, words ->
                prefs to words
            }.collect { (prefs, words) ->
                currentPrefs = prefs
                controller.updatePreferences(prefs, words)
                universalVoiceEngine.syncPreferences(prefs)
            }
        }

        serviceScope.launch {
            speechTts.voiceState.collect { voiceState ->
                var handledAsAutoRetry = false
                if (voiceState is VoiceUiState.Error &&
                    (universalVoiceEngine.state.value.isMicActive || universalVoiceEngine.state.value.isAutoLoopActive)
                ) {
                    val wasAutoLoop = universalVoiceEngine.state.value.isAutoLoopActive
                    universalVoiceEngine.onRecognitionTransientError(
                        errorCode = speechTts.lastErrorCode,
                        message = voiceState.message
                    )
                    handledAsAutoRetry = wasAutoLoop && universalVoiceEngine.state.value.isAutoLoopActive
                }
                when (voiceState) {
                    is VoiceUiState.FinalResult -> {
                        val uvSnap = universalVoiceEngine.state.value
                        val cmdOverridesUv = com.example.core.multimodal.VoiceCommandParser.shouldCommandOverrideUniversalVoice(voiceState.detectedCommand)
                        if (uvSnap.isSessionActive && uvSnap.isMicActive && !cmdOverridesUv) {
                            universalVoiceEngine.translateUtterance(
                                rawText = voiceState.text,
                                speakResult = true,
                                isPasswordProtected = controller.state.value.isPasswordProtected,
                                insertIntoField = uvSnap.insertIntoFieldOnNextResult,
                                hostEpoch = uvSnap.activeTargetHostEpoch,
                                onInsertReady = { translated, epoch ->
                                    controller.insertTranslatedIfHostUnchanged(translated, epoch)
                                }
                            )
                            speechTts.resetVoiceState()
                            return@collect
                        }
                        val detectedCmd = voiceState.detectedCommand
                        if (detectedCmd != null) {
                            VoicePipelineLog.record("INTENT", "cmd=${detectedCmd::class.simpleName}")
                            if (!voiceCommandGuard.shouldExecute(detectedCmd)) {
                                speechTts.resetVoiceState()
                                return@collect
                            }
                            // Cancel any stale in-flight voice AI/translate job when a new command arrives
                            voiceTranslateJob?.cancel()
                            voiceTranslateJob = null
                            VoicePipelineLog.record("ACTION", "dispatch=${detectedCmd::class.simpleName}")
                        }
                        when (val cmd = detectedCmd) {
                            is VoiceCommand.ClearText -> {
                                controller.requestClearAllConfirmation()
                            }
                            is VoiceCommand.SelectAll -> {
                                controller.onSelectAll()
                            }
                            is VoiceCommand.DeleteWord -> {
                                controller.onBackspaceWord()
                                controller.showInlineStatus("Deleted previous word.")
                            }
                            is VoiceCommand.CopyText -> {
                                if (controller.state.value.isPasswordProtected) {
                                    controller.showInlineStatus("Copy blocked in password fields.")
                                } else {
                                    val selected = safeIcCall { it.getSelectedText(0)?.toString() }.orEmpty()
                                    val toCopy = selected.ifBlank {
                                        (safeIcCall { it.getTextBeforeCursor(500, 0)?.toString() }.orEmpty() +
                                            safeIcCall { it.getTextAfterCursor(500, 0)?.toString() }.orEmpty()).trim()
                                    }
                                    if (toCopy.isBlank()) {
                                        controller.showInlineStatus("No text to copy.")
                                    } else {
                                        val sensitive = SensitiveDataDetector.inspect(toCopy).hasSensitiveData
                                        val clip = android.content.ClipData.newPlainText("Sayan Keyboard", toCopy)
                                        if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                            clip.description.extras = android.os.PersistableBundle().apply {
                                                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                                            }
                                        }
                                        runCatching { clipboardManager?.setPrimaryClip(clip) }
                                        controller.showInlineStatus(if (sensitive) "Copied (masked in vault)." else "Copied text.")
                                    }
                                }
                            }
                            is VoiceCommand.CutText -> {
                                if (controller.state.value.isPasswordProtected) {
                                    controller.showInlineStatus("Cut blocked in password fields.")
                                } else {
                                    safeIcCall { it.finishComposingText() }
                                    val ok = safeIcCall { it.performContextMenuAction(android.R.id.cut) } == true
                                    controller.showInlineStatus(if (ok) "Cut text." else "Select text first to cut.")
                                }
                            }
                            is VoiceCommand.PasteText -> {
                                if (controller.state.value.isPasswordProtected ||
                                    AppLockSession.isCurrentlyLocked(currentPrefs.isAppLockConfigured())
                                ) {
                                    controller.showInlineStatus("Voice paste blocked for security.")
                                } else {
                                    val pasted = safeReadPrimaryClipText().orEmpty()
                                    if (pasted.isBlank()) {
                                        controller.showInlineStatus("Clipboard is empty.")
                                    } else {
                                        controller.commitTextDirect(pasted)
                                        controller.showInlineStatus("Pasted from clipboard.")
                                    }
                                }
                            }
                            is VoiceCommand.UndoAction -> {
                                val ok = safeIcCall { it.performContextMenuAction(android.R.id.undo) } == true
                                controller.showInlineStatus(if (ok) "Undid last edit." else "Undo unavailable in this field.")
                            }
                            is VoiceCommand.RedoAction -> {
                                val ok = safeIcCall { it.performContextMenuAction(android.R.id.redo) } == true
                                controller.showInlineStatus(if (ok) "Redid edit." else "Redo unavailable in this field.")
                            }
                            is VoiceCommand.InsertSpace -> {
                                controller.onSpaceTap()
                            }
                            is VoiceCommand.NewLine -> {
                                controller.onEnterTap()
                            }
                            is VoiceCommand.MoveCursor -> {
                                controller.onMoveCursor(cmd.delta)
                            }
                            is VoiceCommand.OpenKeyboard -> {
                                controller.setSubPanel(KeyboardSubPanel.LETTERS)
                                controller.showInlineStatus("Opened Keyboard.")
                            }
                            is VoiceCommand.CloseKeyboard -> {
                                cleanupInputSession()
                                requestHideSelf(0)
                            }
                            is VoiceCommand.StartVoice -> {
                                startVoiceForActiveLayout()
                            }
                            is VoiceCommand.SwitchBangla -> switchLayoutFromVoice(KeyboardLayoutKind.BANGLA_PHONETIC, "Switched to Bangla.")
                            is VoiceCommand.SwitchEnglish -> switchLayoutFromVoice(KeyboardLayoutKind.ENGLISH_QWERTY, "Switched to English QWERTY.")
                            is VoiceCommand.SwitchHindi -> switchLayoutFromVoice(KeyboardLayoutKind.HINDI_DEVANAGARI, "Switched to Hindi Devanagari.")
                            is VoiceCommand.SwitchArabic -> switchLayoutFromVoice(KeyboardLayoutKind.ARABIC_STANDARD, "Switched to Arabic.")
                            is VoiceCommand.EnableIncognito -> {
                                currentPrefs = currentPrefs.copy(incognitoMode = true)
                                universalVoiceEngine.syncPreferences(currentPrefs)
                                serviceScope.launch { prefsRepo.update { it.copy(incognitoMode = true) } }
                                controller.showInlineStatus("Incognito mode enabled.")
                            }
                            is VoiceCommand.Calculate -> {
                                val res = CalculatorTool.evaluate(cmd.expression).getOrElse { "Invalid expression" }
                                controller.showInlineStatus("${cmd.expression} = $res")
                            }
                            is VoiceCommand.OpenCalculator -> {
                                controller.setSubPanel(KeyboardSubPanel.TOOLS, toolTabIndex = 0)
                                controller.showInlineStatus("Opened Calculator.")
                            }
                            is VoiceCommand.OpenClipboard -> {
                                if (AppLockSession.isCurrentlyLocked(currentPrefs.isAppLockConfigured())) {
                                    controller.showInlineStatus("Unlock Sayan Keyboard to open Clipboard Vault.")
                                } else {
                                    controller.setSubPanel(KeyboardSubPanel.CLIPBOARD)
                                    controller.showInlineStatus("Opened Clipboard Vault.")
                                }
                            }
                            is VoiceCommand.OpenEmoji -> {
                                controller.setSubPanel(KeyboardSubPanel.EMOJI_STICKERS)
                                controller.showInlineStatus("Opened Emoji & Stickers.")
                            }
                            is VoiceCommand.OpenTools -> {
                                controller.setSubPanel(KeyboardSubPanel.TOOLS)
                                controller.showInlineStatus("Opened Pro Tools.")
                            }
                            is VoiceCommand.OpenMovieMode -> {
                                if (!currentPrefs.universalVoiceEnabled) {
                                    controller.showInlineStatus("Universal Voice is turned OFF in Settings.")
                                } else {
                                    val uvCur = universalVoiceEngine.state.value
                                    if (uvCur.isMicActive || uvCur.isTranslatingChunk) {
                                        universalVoiceEngine.pauseSession()
                                    }
                                    val hasMic = hasRecordAudioPermission()
                                    needsMicPermissionBanner.value = !hasMic
                                    val pkg = controller.state.value.hostPackageName
                                    universalVoiceEngine.selectScenario(
                                        scenario = UniversalVoiceScenario.MOVIE_VIDEO,
                                        hostPackageName = pkg,
                                        isPasswordProtected = controller.state.value.isPasswordProtected,
                                        hasMicPermission = hasMic
                                    )
                                    controller.setSubPanel(KeyboardSubPanel.UNIVERSAL_VOICE)
                                    controller.showInlineStatus(
                                        if (hasMic) "Opened Movie / Video translate mode."
                                        else "Movie mode opened — tap Grant Mic to enable live audio."
                                    )
                                }
                            }
                            is VoiceCommand.OpenMeetingMode -> {
                                if (!currentPrefs.universalVoiceEnabled) {
                                    controller.showInlineStatus("Universal Voice is turned OFF in Settings.")
                                } else {
                                    val uvCur = universalVoiceEngine.state.value
                                    if (uvCur.isMicActive || uvCur.isTranslatingChunk) {
                                        universalVoiceEngine.pauseSession()
                                    }
                                    val hasMic = hasRecordAudioPermission()
                                    needsMicPermissionBanner.value = !hasMic
                                    val pkg = controller.state.value.hostPackageName
                                    universalVoiceEngine.selectScenario(
                                        scenario = UniversalVoiceScenario.MEETING,
                                        hostPackageName = pkg,
                                        isPasswordProtected = controller.state.value.isPasswordProtected,
                                        hasMicPermission = hasMic
                                    )
                                    controller.setSubPanel(KeyboardSubPanel.UNIVERSAL_VOICE)
                                    controller.showInlineStatus(
                                        if (hasMic) "Opened Meeting mode."
                                        else "Meeting mode opened — tap Grant Mic to enable live audio."
                                    )
                                }
                            }
                            is VoiceCommand.SmartReply -> {
                                if (!currentPrefs.smartReplyEnabled) {
                                    controller.showInlineStatus("Smart Reply is turned OFF in Settings.")
                                } else if (controller.state.value.isPasswordProtected) {
                                    controller.showInlineStatus("Blocked: Smart Reply is disabled in password fields.")
                                } else {
                                    controller.setSubPanel(KeyboardSubPanel.AI_COPILOT)
                                    controller.generateSmartReplies()
                                    controller.showInlineStatus("Generating Smart Replies...")
                                }
                            }
                            is VoiceCommand.WriteEmailReply -> {
                                if (!currentPrefs.smartReplyEnabled) {
                                    controller.showInlineStatus("Smart Reply is turned OFF in Settings.")
                                } else if (controller.state.value.isPasswordProtected) {
                                    controller.showInlineStatus("Blocked: Email Reply is disabled in password fields.")
                                } else {
                                    controller.setSmartReplyEmailMode(true)
                                    controller.setSubPanel(KeyboardSubPanel.AI_COPILOT)
                                    controller.generateSmartReplies(emailIntent = EmailQuickIntent.REPLY_PROFESSIONALLY)
                                    controller.showInlineStatus("Drafting professional email reply...")
                                }
                            }
                            is VoiceCommand.SetPreferredLanguage -> {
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
                                currentPrefs = currentPrefs.withPreferredLanguage(cmd.languageCode)
                                controller.setLayout(currentPrefs.activeLayout, notifyHost = false)
                                universalVoiceEngine.syncPreferences(currentPrefs)
                                serviceScope.launch {
                                    prefsRepo.update { it.withPreferredLanguage(cmd.languageCode) }
                                }
                                val label = currentPrefs.preferredLanguageLabel(currentPrefs.activeLayout)
                                controller.showInlineStatus("Preferred language set to $label.")
                            }
                            is VoiceCommand.StopSpeaking -> {
                                speechTts.stopSpeaking()
                                controller.showInlineStatus("Speech output stopped.")
                            }
                            is VoiceCommand.StopListening -> {
                                speechTts.stopListening()
                                speechTts.stopSpeaking()
                                universalVoiceEngine.stopSession(generateSummaryIfMeeting = false)
                                controller.showInlineStatus("Voice listening stopped.")
                            }
                            is VoiceCommand.VoiceSearch -> {
                                if (AppLockSession.isCurrentlyLocked(currentPrefs.isAppLockConfigured())) {
                                    controller.showInlineStatus("Unlock Sayan Keyboard to search Vault notes.")
                                } else {
                                    val capturedEpoch = controller.currentHostAttachEpoch()
                                    serviceScope.launch(Dispatchers.IO) {
                                        val notes = database.knowledgeNoteDao().getAllSnapshot()
                                        val hits = LocalSemanticSearchEngine.searchNotes(cmd.query, notes, topK = 2)
                                        val msg = if (hits.isEmpty()) "No vault notes matched '${cmd.query}'."
                                        else hits.joinToString("\n") { "• ${it.title}: ${it.snippet}" }
                                        withContext(Dispatchers.Main) {
                                            if (controller.currentHostAttachEpoch() == capturedEpoch &&
                                                !AppLockSession.isCurrentlyLocked(currentPrefs.isAppLockConfigured()) &&
                                                !controller.state.value.isPasswordProtected
                                            ) {
                                                controller.showInlineStatus(msg)
                                            }
                                        }
                                    }
                                }
                            }
                            is VoiceCommand.VoiceRewrite -> {
                                val effectivePayload = cmd.payload.ifBlank {
                                    safeIcCall { it.getTextBeforeCursor(500, 0)?.toString() }.orEmpty().trim()
                                }
                                if (effectivePayload.isBlank()) {
                                    controller.showInlineStatus("Type or dictate text first to rewrite.")
                                } else {
                                    runVoiceGeminiTask(
                                        action = "IME Voice Rewrite",
                                        taskKind = AiTaskKind.TONE_REWRITE,
                                        prompt = "Rewrite in ${cmd.tone} tone:\n$effectivePayload",
                                        payload = effectivePayload,
                                        statusHeader = "Rewriting (${cmd.tone})..."
                                    )
                                }
                            }
                            is VoiceCommand.TranslateText -> {
                                if (!currentPrefs.translationEnabled) {
                                    controller.showInlineStatus("Translation is turned OFF in Settings.")
                                } else {
                                    val effectivePayload = cmd.payload.ifBlank {
                                        safeIcCall { it.getTextBeforeCursor(500, 0)?.toString() }.orEmpty().trim()
                                    }
                                    if (effectivePayload.isBlank()) {
                                        controller.showInlineStatus("Type or dictate text first to translate.")
                                    } else {
                                        val detected = LanguageDetector.detect(effectivePayload)
                                        val isBnToBanglish = cmd.targetLanguage.equals("Banglish", ignoreCase = true) &&
                                            detected.languageCode.startsWith("bn") && !detected.languageCode.equals("bn-Latn", ignoreCase = true)
                                        val isBanglishToBn = cmd.targetLanguage.equals("Bangla", ignoreCase = true) &&
                                            detected.languageCode.equals("bn-Latn", ignoreCase = true)
                                        if (isBnToBanglish || isBanglishToBn) {
                                            val offlineResult = if (isBnToBanglish) {
                                                BanglishTransliterator.toBanglish(effectivePayload)
                                            } else {
                                                BanglishTransliterator.transliterateSentence(effectivePayload)
                                            }
                                            val capturedEpoch = controller.beginVoiceAiPreview("Translating (offline) to ${cmd.targetLanguage}...", effectivePayload)
                                            controller.showInlineAiResult(offlineResult, capturedEpoch, canApply = offlineResult.isNotBlank())
                                        } else {
                                            runVoiceGeminiTask(
                                                action = "IME Voice Translate",
                                                taskKind = AiTaskKind.TRANSLATION,
                                                prompt = "Translate accurately to ${cmd.targetLanguage}. Return only translation:\n$effectivePayload",
                                                payload = effectivePayload,
                                                statusHeader = "Translating to ${cmd.targetLanguage}..."
                                            )
                                        }
                                    }
                                }
                            }
                            null -> {
                                handleDictationFinalResult(voiceState)
                            }
                        }
                        if (voiceState.detectedCommand !is VoiceCommand.StopListening &&
                            voiceState.detectedCommand !is VoiceCommand.StopSpeaking &&
                            voiceState.detectedCommand !is VoiceCommand.StartVoice
                        ) {
                            speechTts.resetVoiceState()
                        }
                    }
                    is VoiceUiState.Starting -> {
                        val langBadge = currentPrefs.resolveVoiceLocaleShortLabel(controller.state.value.activeLayout)
                        controller.showInlineStatus("Starting mic ($langBadge)...")
                    }
                    is VoiceUiState.Listening -> {
                        val langBadge = currentPrefs.resolveVoiceLocaleShortLabel(controller.state.value.activeLayout)
                        controller.showInlineStatus("Listening ($langBadge)...")
                    }
                    is VoiceUiState.Processing -> {
                        controller.showInlineStatus("Processing...")
                    }
                    is VoiceUiState.PartialResult -> {
                        controller.showInlineStatus("Listening... ${voiceState.text}")
                    }
                    is VoiceUiState.Error -> {
                        if (!handledAsAutoRetry) {
                            controller.showInlineStatus("Voice: ${voiceState.message}")
                        }
                    }
                    else -> {}
                }
            }
        }

        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        runCatching { clipboardManager?.addPrimaryClipChangedListener(clipListener) }
        runCatching {
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenOffReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(screenOffReceiver, filter)
            }
            screenOffReceiverRegistered = true
        }
    }

    private fun hasRecordAudioPermission(): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(
            this,
            android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun startVoiceForActiveLayout() {
        if (!currentPrefs.voiceEnabled) {
            controller.showInlineStatus("Voice input is turned OFF in Settings.")
            return
        }
        val granted = hasRecordAudioPermission()
        if (!granted) {
            needsMicPermissionBanner.value = true
            return
        }
        needsMicPermissionBanner.value = false
        val tag = currentPrefs.resolveVoiceLocale(controller.state.value.activeLayout)
        speechTts.startListening(
            languageTag = tag,
            silenceTimeoutMs = currentPrefs.voiceSilenceTimeoutSec * 1000L,
            autoStopEnabled = currentPrefs.voiceAutoStopEnabled
        )
    }

    private fun openPermissionHostApp() {
        runCatching {
            val intent = Intent(this, MicPermissionActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
            startActivity(intent)
        }.onFailure {
            Log.e("LipiIME", "Failed to launch translucent MicPermissionActivity", it)
        }
    }

    private fun resolveAuthorizedSmartReplyText(): String? {
        if (controller.state.value.isPasswordProtected) return null
        if (AppLockSession.isCurrentlyLocked(currentPrefs.isAppLockConfigured())) {
            controller.showInlineStatus("Unlock Sayan Keyboard to use Smart Reply.")
            return null
        }
        val isPrivate = currentPrefs.incognitoMode || currentPrefs.operatingMode == UserOperatingMode.PRIVATE
        val selected = safeIcCall { it.getSelectedText(0)?.toString() }?.trim()
        if (!selected.isNullOrEmpty()) {
            return when (
                val selectedCheck = SensitiveDataDetector.evaluateSmartReplyClipboard(
                    rawText = selected,
                    isPasswordField = controller.state.value.isPasswordProtected,
                    isIncognitoOrPrivate = isPrivate,
                    isMarkedSensitiveByOs = false,
                    autoBlockSensitiveData = currentPrefs.autoBlockSensitiveData
                )
            ) {
                is com.example.core.security.ClipboardPrivacyDecision.Allowed -> selectedCheck.text
                is com.example.core.security.ClipboardPrivacyDecision.Blocked -> {
                    controller.showInlineStatus(selectedCheck.reason)
                    null
                }
                is com.example.core.security.ClipboardPrivacyDecision.Empty -> null
            }
        }
        val shared = currentPrefs.pendingSharedSmartReplyText.trim()
        val sharedAgeMs = System.currentTimeMillis() - currentPrefs.pendingSharedSmartReplyAtMs
        if (shared.isNotEmpty() && currentPrefs.pendingSharedSmartReplyAtMs > 0L && sharedAgeMs in 0L..300_000L) {
            val sharedCheck = SensitiveDataDetector.evaluateSmartReplyClipboard(
                rawText = shared,
                isPasswordField = controller.state.value.isPasswordProtected,
                isIncognitoOrPrivate = isPrivate,
                isMarkedSensitiveByOs = false,
                autoBlockSensitiveData = currentPrefs.autoBlockSensitiveData
            )
            serviceScope.launch { prefsRepo.consumePendingSharedSmartReplyText() }
            if (sharedCheck is com.example.core.security.ClipboardPrivacyDecision.Allowed) {
                return sharedCheck.text
            }
            if (sharedCheck is com.example.core.security.ClipboardPrivacyDecision.Blocked) {
                controller.showInlineStatus(sharedCheck.reason)
            }
            return null
        }
        val clip = runCatching { clipboardManager?.primaryClip }.getOrNull() ?: return null
        val markedSensitive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
        } else false
        val clipText = if (clip.itemCount > 0) {
            runCatching { clip.getItemAt(0)?.coerceToText(this@LipiInputMethodService)?.toString() }.getOrNull()
        } else null
        return when (
            val decision = SensitiveDataDetector.evaluateSmartReplyClipboard(
                rawText = clipText,
                isPasswordField = controller.state.value.isPasswordProtected,
                isIncognitoOrPrivate = currentPrefs.incognitoMode || currentPrefs.operatingMode == UserOperatingMode.PRIVATE,
                isMarkedSensitiveByOs = markedSensitive,
                autoBlockSensitiveData = currentPrefs.autoBlockSensitiveData
            )
        ) {
            is com.example.core.security.ClipboardPrivacyDecision.Allowed -> decision.text
            is com.example.core.security.ClipboardPrivacyDecision.Blocked -> {
                controller.showInlineStatus(decision.reason)
                null
            }
            is com.example.core.security.ClipboardPrivacyDecision.Empty -> null
        }
    }

    private fun handleDictationFinalResult(voiceState: VoiceUiState.FinalResult) {
        val activeLayout = controller.state.value.activeLayout
        val preferBanglish = activeLayout == KeyboardLayoutKind.BANGLISH_HYBRID
        val candidates = voiceState.rawCandidates.ifEmpty { listOf(voiceState.text) }
        val localCleaned = com.example.core.multimodal.VoiceCommandParser.cleanImperfectDictation(
            raw = voiceState.text,
            preferBanglish = preferBanglish
        ).ifBlank { voiceState.text }
        val isPassword = controller.state.value.isPasswordProtected
        val guard = PrivacyGuardConfig(
            allowCloudAi = currentPrefs.isCloudAiPermitted(),
            incognitoMode = currentPrefs.incognitoMode || isPassword,
            autoBlockSensitiveData = currentPrefs.autoBlockSensitiveData
        )
        val shouldRefine = !isPassword &&
            guard.allowCloudAi &&
            !guard.incognitoMode &&
            geminiService.isNetworkOnline() &&
            com.example.core.multimodal.VoiceCommandParser.shouldRefineWithAi(candidates, voiceState.text, preferBanglish)

        if (!shouldRefine) {
            controller.dismissAiPreview()
            val textToInsert = if (localCleaned.endsWith("\n")) localCleaned else "$localCleaned "
            controller.commitTextDirect(textToInsert)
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
        val capturedEpoch = controller.currentHostAttachEpoch()
        val recentBefore = safeIcCall { it.getTextBeforeCursor(120, 0)?.toString() }.orEmpty()
        controller.showInlineStatus("Refining speech ($targetLangLabel)...")
        voiceTranslateJob?.cancel()
        voiceTranslateJob = serviceScope.launch {
            val refined = geminiService.refineDictationTranscript(
                candidates = candidates,
                targetLanguageLabel = targetLangLabel,
                targetScriptRule = scriptRule,
                recentContextBeforeCursor = recentBefore,
                guard = guard
            )
            if (controller.currentHostAttachEpoch() != capturedEpoch ||
                controller.state.value.isPasswordProtected ||
                currentPrefs.incognitoMode
            ) return@launch
            controller.dismissAiPreview()
            val finalOutput = refined?.takeIf { it.isNotBlank() } ?: localCleaned
            val textToInsert = if (finalOutput.endsWith("\n")) finalOutput else "$finalOutput "
            controller.commitTextDirect(textToInsert)
        }
    }

    private fun switchLayoutFromVoice(kind: KeyboardLayoutKind, notice: String) {
        voiceTranslateJob?.cancel()
        voiceTranslateJob = null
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
        currentPrefs = currentPrefs.withLayoutSwitched(kind)
        controller.setLayout(kind, notifyHost = false)
        universalVoiceEngine.syncPreferences(currentPrefs)
        serviceScope.launch { prefsRepo.update { it.withLayoutSwitched(kind) } }
        controller.showInlineStatus(notice)
    }

    private fun runVoiceGeminiTask(
        action: String,
        taskKind: AiTaskKind,
        prompt: String,
        payload: String,
        statusHeader: String
    ) {
        val guard = PrivacyGuardConfig(
            allowCloudAi = currentPrefs.isCloudAiPermitted(),
            incognitoMode = currentPrefs.incognitoMode || controller.state.value.isPasswordProtected,
            autoBlockSensitiveData = currentPrefs.autoBlockSensitiveData
        )
        val capturedEpoch = controller.beginVoiceAiPreview(statusHeader, payload)
        voiceTranslateJob?.cancel()
        voiceTranslateJob = serviceScope.launch {
            geminiService.streamTextTask(action, taskKind, prompt, payload, guard).collect { ev ->
                if (controller.currentHostAttachEpoch() != capturedEpoch) return@collect
                when (ev) {
                    is AiStreamEvent.Partial -> controller.showInlineAiResult(ev.accumulated, capturedEpoch, canApply = false)
                    is AiStreamEvent.Completed -> controller.showInlineAiResult(ev.text, capturedEpoch, canApply = ev.text.isNotBlank())
                    is AiStreamEvent.Blocked -> controller.showInlineAiResult(ev.reason, capturedEpoch, canApply = false)
                    is AiStreamEvent.Error -> controller.showInlineAiResult(ev.message, capturedEpoch, canApply = false)
                }
            }
        }
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        activeEditorInfo = attribute
        if (::controller.isInitialized) {
            if (!restarting) {
                controller.dismissAiPreview()
            } else {
                controller.refreshHostContextSnapshot()
            }
        }
    }

    override fun onCurrentInputMethodSubtypeChanged(newSubtype: InputMethodSubtype?) {
        super.onCurrentInputMethodSubtypeChanged(newSubtype)
        if (!::controller.isInitialized || newSubtype == null) return
        val extra = newSubtype.extraValue.orEmpty()
        val langTag = newSubtype.languageTag.orEmpty().lowercase()
        val mapped = when {
            extra == "banglish" -> KeyboardLayoutKind.BANGLISH_HYBRID
            extra == "bn_phonetic" -> KeyboardLayoutKind.BANGLA_PHONETIC
            extra == "hi_devanagari" -> KeyboardLayoutKind.HINDI_DEVANAGARI
            extra == "ar_standard" -> KeyboardLayoutKind.ARABIC_STANDARD
            extra == "en_qwerty" -> KeyboardLayoutKind.ENGLISH_QWERTY
            langTag.startsWith("bn-latn") -> KeyboardLayoutKind.BANGLISH_HYBRID
            langTag.startsWith("bn") -> KeyboardLayoutKind.BANGLA_PHONETIC
            langTag.startsWith("hi") -> KeyboardLayoutKind.HINDI_DEVANAGARI
            langTag.startsWith("ar") -> KeyboardLayoutKind.ARABIC_STANDARD
            else -> KeyboardLayoutKind.ENGLISH_QWERTY
        }
        val uvCur = universalVoiceEngine.state.value
        val uvActive = uvCur.isMicActive || uvCur.isTranslatingChunk || uvCur.isAutoLoopActive
        if (!uvActive) {
            voiceTranslateJob?.cancel()
            voiceTranslateJob = null
            if (speechTts.isListening()) {
                speechTts.cancelListening()
                speechTts.resetVoiceState()
            }
            if (speechTts.isTtsSpeaking.value) {
                speechTts.stopSpeaking()
            }
        }
        currentPrefs = currentPrefs.withLayoutSwitched(mapped)
        controller.setLayout(mapped, notifyHost = false)
        universalVoiceEngine.syncPreferences(currentPrefs)
        serviceScope.launch { prefsRepo.update { it.withLayoutSwitched(mapped) } }
    }

    private inline fun <T> safeIcCall(block: (InputConnection) -> T): T? {
        val ic = currentInputConnection ?: return null
        return try {
            block(ic)
        } catch (e: RuntimeException) {
            Log.w("LipiIME", "InputConnection IPC failed safely: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun safeReadPrimaryClipText(): String? {
        val clip = runCatching { clipboardManager?.primaryClip }.getOrNull() ?: return null
        if (clip.itemCount <= 0) return null
        return runCatching { clip.getItemAt(0)?.coerceToText(this)?.toString() }.getOrNull()
    }

    private fun bindViewTreeOwners(target: View?) {
        runCatching {
            target?.let {
                it.setViewTreeLifecycleOwner(this)
                it.setViewTreeViewModelStoreOwner(this)
                it.setViewTreeSavedStateRegistryOwner(this)
            }
        }.onFailure { Log.w("LipiIME", "ViewTreeOwner bind skipped", it) }
    }

    override fun onCreateInputView(): View {
        bindViewTreeOwners(window?.window?.decorView)
        return try {
            ComposeView(this).apply {
                bindViewTreeOwners(this)
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                setContent {
                    val uiState by controller.state.collectAsState()
                    val prefs by androidx.compose.runtime.remember {
                        prefsRepo.preferences.catch { emit(currentPrefs) }
                    }.collectAsState(initial = currentPrefs)
                    val clips by androidx.compose.runtime.remember {
                        database.clipboardDao().observeAll().catch { emit(emptyList()) }
                    }.collectAsState(initial = emptyList())
                    val uvState by universalVoiceEngine.state.collectAsState()
                    val voiceState by speechTts.voiceState.collectAsState()
                    val micActive by speechTts.isMicActive.collectAsState()
                    val ttsSpeaking by speechTts.isTtsSpeaking.collectAsState()
                val isListening = micActive && !ttsSpeaking
                val statusText = com.example.core.multimodal.voiceStatusLabel(voiceState, ttsSpeaking)
                val darkTheme = when (prefs.darkModeOverride) {
                    "DARK" -> true
                    "LIGHT" -> false
                    else -> isSystemInDarkTheme()
                }

                val isAppLocked = AppLockSession.isCurrentlyLocked(prefs.isAppLockConfigured())
                val appUnlocked by AppLockSession.unlocked.collectAsState()
                val showMicBanner by needsMicPermissionBanner.collectAsState()
                val effectiveClips = if (prefs.isAppLockConfigured() && !appUnlocked) emptyList() else clips
                LipiAITheme(darkTheme = darkTheme, dynamicColor = prefs.dynamicColorEnabled) {
                    LipiKeyboardPanel(
                        uiState = uiState,
                        preferences = prefs,
                        clipboardItems = effectiveClips,
                        controller = controller,
                        isVoiceListening = isListening,
                        isTtsSpeaking = ttsSpeaking,
                        voiceStatusText = statusText,
                        universalVoiceState = uvState,
                        modifier = Modifier.navigationBarsPadding(),
                        universalVoiceEngine = universalVoiceEngine,
                        isVaultLocked = isAppLocked && !appUnlocked,
                        showMicPermissionBanner = showMicBanner,
                        onGrantMicPermission = {
                            openPermissionHostApp()
                        },
                        onRequestUvMicStart = { insertIntoField ->
                            val granted = hasRecordAudioPermission()
                            if (granted) {
                                needsMicPermissionBanner.value = false
                                universalVoiceEngine.beginExplicitListening(
                                    hostPackageName = controller.state.value.hostPackageName,
                                    isPasswordProtected = controller.state.value.isPasswordProtected,
                                    hasMicPermission = true,
                                    insertIntoField = insertIntoField,
                                    hostEpoch = controller.currentHostAttachEpoch()
                                )
                            } else {
                                needsMicPermissionBanner.value = true
                                universalVoiceEngine.stopSession(
                                    generateSummaryIfMeeting = false,
                                    errorReason = "Tap 'Grant Mic' to allow microphone access."
                                )
                            }
                        },
                        onUpdatePrefs = { transform -> serviceScope.launch { prefsRepo.update(transform) } },
                        onPasteForSmartReply = {
                            resolveAuthorizedSmartReplyText()
                        },
                        onVoiceTap = {
                            val uvCur = universalVoiceEngine.state.value
                            if (speechTts.isListening() || uvCur.isMicActive || uvCur.isAutoLoopActive || uvCur.isTranslatingChunk) {
                                speechTts.stopListening()
                                if (uvCur.isMicActive || uvCur.isAutoLoopActive || uvCur.isTranslatingChunk) {
                                    universalVoiceEngine.stopSession(generateSummaryIfMeeting = false)
                                }
                            } else {
                                startVoiceForActiveLayout()
                            }
                        },
                        onSpeakDraftTap = {
                            if (!currentPrefs.ttsEnabled) {
                                controller.showInlineStatus("Text-to-Speech is turned OFF in Settings.")
                            } else if (speechTts.isTtsSpeaking.value) {
                                speechTts.stopSpeaking()
                                controller.showInlineStatus("Speech stopped.")
                            } else if (controller.state.value.isPasswordProtected) {
                                controller.showInlineStatus("Speak disabled in password fields.")
                            } else {
                                val txt = safeIcCall { it.getTextBeforeCursor(300, 0)?.toString() }.orEmpty().trim()
                                if (txt.isEmpty()) {
                                    controller.showInlineStatus("Type or paste text first to speak aloud.")
                                } else if (SensitiveDataDetector.inspect(txt).shouldBlockCloudUpload) {
                                    controller.showInlineStatus("Blocked: Sensitive data will not be read aloud.")
                                } else {
                                    val detected = com.example.core.language.LanguageDetector.detect(txt).languageCode
                                    val activeLayout = controller.state.value.activeLayout
                                    val locale = when {
                                        detected.startsWith("bn-Latn") -> "en-US"
                                        detected.startsWith("bn") -> "bn-BD"
                                        detected.startsWith("hi") -> "hi-IN"
                                        detected.startsWith("ar") -> "ar-SA"
                                        detected == "ja" -> "ja-JP"
                                        detected == "zh" -> "zh-CN"
                                        detected == "ko" -> "ko-KR"
                                        detected == "ru" -> "ru-RU"
                                        else -> currentPrefs.resolvePreferredTtsLocale(activeLayout)
                                    }
                                    speechTts.speak(txt, locale)
                                }
                            }
                        },
                        onPinClipboard = { item ->
                            serviceScope.launch(Dispatchers.IO) {
                                runCatching { database.clipboardDao().update(item.copy(isPinned = !item.isPinned)) }
                            }
                        },
                        onDeleteClipboard = { id ->
                            serviceScope.launch(Dispatchers.IO) {
                                runCatching { database.clipboardDao().deleteById(id) }
                            }
                        },
                        onClearUnpinnedClipboard = {
                            serviceScope.launch(Dispatchers.IO) {
                                runCatching { database.clipboardDao().clearUnpinned() }
                            }
                        }
                    )
                }
            }
            }
        } catch (t: Throwable) {
            Log.e("LipiIME", "ComposeView creation failed; returning safe fallback view", t)
            android.widget.TextView(this).apply {
                text = "Sayan Keyboard encountered a display error. Tap to reload."
                setPadding(32, 48, 32, 48)
                setOnClickListener { runCatching { setInputView(onCreateInputView()) } }
            }
        }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val effectiveInfo = info ?: activeEditorInfo
        activeEditorInfo = effectiveInfo
        bindViewTreeOwners(window?.window?.decorView)
        setLifecycleStateSafely(Lifecycle.State.RESUMED)

        if (hasRecordAudioPermission()) {
            needsMicPermissionBanner.value = false
        }
        serviceScope.launch(Dispatchers.IO) {
            runCatching { database.clipboardDao().deleteExpired(System.currentTimeMillis()) }
        }
        val isPassword = EditorInputClassifier.isPasswordField(effectiveInfo?.inputType ?: 0)
        if (!isPassword && !AppLockSession.isCurrentlyLocked(currentPrefs.isAppLockConfigured())) {
            serviceScope.launch {
                val pending = prefsRepo.consumePendingSharedSmartReplyText()
                if (!pending.isNullOrBlank()) {
                    val check = SensitiveDataDetector.evaluateSmartReplyClipboard(
                        rawText = pending,
                        isPasswordField = false,
                        isIncognitoOrPrivate = currentPrefs.incognitoMode || currentPrefs.operatingMode == UserOperatingMode.PRIVATE,
                        isMarkedSensitiveByOs = false,
                        autoBlockSensitiveData = currentPrefs.autoBlockSensitiveData
                    )
                    if (check is com.example.core.security.ClipboardPrivacyDecision.Allowed) {
                        controller.setSmartReplySourceText(check.text, resetEmailMode = true)
                        controller.setShowSmartReplyTab(true)
                        controller.setSubPanel(KeyboardSubPanel.AI_COPILOT)
                    }
                }
            }
        }

        controller.attachInputBridge(object : InputBridge {
            override fun commitText(text: String) {
                lastSelfInputEditAtMs = android.os.SystemClock.elapsedRealtime()
                safeIcCall { it.commitText(text, 1) }
            }

            override fun setComposingText(text: String) {
                lastSelfInputEditAtMs = android.os.SystemClock.elapsedRealtime()
                safeIcCall { it.setComposingText(text, 1) }
            }

            override fun finishComposing() {
                lastSelfInputEditAtMs = android.os.SystemClock.elapsedRealtime()
                safeIcCall { it.finishComposingText() }
            }

            override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
                lastSelfInputEditAtMs = android.os.SystemClock.elapsedRealtime()
                safeIcCall { it.deleteSurroundingText(beforeLength, afterLength) }
            }

            override fun performEnter() {
                lastSelfInputEditAtMs = android.os.SystemClock.elapsedRealtime()
                val infoNow = activeEditorInfo ?: effectiveInfo
                val options = infoNow?.imeOptions ?: 0
                val action = options and EditorInfo.IME_MASK_ACTION
                val allowAction = (options and EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0 &&
                    action != EditorInfo.IME_ACTION_NONE &&
                    action != EditorInfo.IME_ACTION_UNSPECIFIED
                val handled = if (allowAction) safeIcCall { it.performEditorAction(action) } == true else false
                if (!handled) {
                    runCatching { sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER) }
                }
            }

            override fun moveCursor(delta: Int) {
                lastSelfInputEditAtMs = android.os.SystemClock.elapsedRealtime()
                val extracted = safeIcCall { it.getExtractedText(ExtractedTextRequest(), 0) }
                if (extracted != null && extracted.selectionStart >= 0) {
                    val target = (extracted.selectionStart + delta).coerceIn(0, extracted.text?.length ?: Int.MAX_VALUE)
                    safeIcCall { it.setSelection(target, target) }
                } else {
                    val key = if (delta < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
                    repeat(abs(delta).coerceAtMost(20)) { runCatching { sendDownUpKeyEvents(key) } }
                }
            }

            override fun selectAllText(): Boolean {
                return safeIcCall { it.performContextMenuAction(android.R.id.selectAll) } == true
            }

            override fun deleteSelection(): Boolean {
                val selected = safeIcCall { it.getSelectedText(0) }
                if (selected.isNullOrEmpty()) return false
                lastSelfInputEditAtMs = android.os.SystemClock.elapsedRealtime()
                return safeIcCall { it.commitText("", 1) } == true
            }

            override fun getContextSnapshot(): InputContextSnapshot {
                val infoNow = activeEditorInfo ?: effectiveInfo
                val before = safeIcCall { it.getTextBeforeCursor(300, 0)?.toString() }.orEmpty()
                val after = safeIcCall { it.getTextAfterCursor(100, 0)?.toString() }.orEmpty()
                val inputType = infoNow?.inputType ?: 0
                val cls = EditorInputClassifier.classify(inputType)
                val noLearn = ((infoNow?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
                val pkgName = infoNow?.packageName.orEmpty()
                return InputContextSnapshot(
                    textBeforeCursor = before,
                    textAfterCursor = after,
                    isPasswordField = cls.isPassword,
                    isEmailField = cls.isEmail,
                    isEmailAppHost = !cls.isPassword && com.example.core.ai.SmartReplyContextDetector.isEmailHostApp(pkgName),
                    isNumericField = cls.isNumeric,
                    isUriOrCodeField = cls.isUri,
                    imeNoPersonalizedLearning = noLearn,
                    packageName = pkgName,
                    platformTarget = PlatformTarget.ANDROID_HANDHELD_IME
                )
            }
        })
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (candidatesStart == -1 && candidatesEnd == -1 && ::controller.isInitialized) {
            val isRangeSelection = newSelStart != newSelEnd
            val elapsedSinceOwnEditMs = android.os.SystemClock.elapsedRealtime() - lastSelfInputEditAtMs
            // Ignore asynchronous host-app echoes immediately after our own composing/keystroke IPC
            if (isRangeSelection || elapsedSinceOwnEditMs > 350L) {
                controller.onExternalSelectionCleared()
            }
        }
    }

    private fun cleanupInputSession() {
        voiceTranslateJob?.cancel()
        voiceTranslateJob = null
        voiceCommandGuard.reset()
        if (::universalVoiceEngine.isInitialized) {
            universalVoiceEngine.onInputSessionFinished()
        }
        if (::speechTts.isInitialized) {
            speechTts.cancelListening()
            speechTts.resetVoiceState()
        }
        if (::controller.isInitialized) {
            controller.onFinishInputSession()
        }
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        cleanupInputSession()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        cleanupInputSession()
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            setLifecycleStateSafely(Lifecycle.State.STARTED)
        }
    }

    override fun onFinishInput() {
        super.onFinishInput()
        cleanupInputSession()
        activeEditorInfo = null
    }

    override fun onDestroy() {
        MicPermissionResultBus.removeListener(micPermissionListener)
        if (screenOffReceiverRegistered) {
            runCatching { unregisterReceiver(screenOffReceiver) }
            screenOffReceiverRegistered = false
        }
        runCatching { clipboardManager?.removePrimaryClipChangedListener(clipListener) }
        if (::universalVoiceEngine.isInitialized) {
            runCatching { universalVoiceEngine.release() }
        }
        if (::speechTts.isInitialized) {
            runCatching { speechTts.release() }
        }
        setLifecycleStateSafely(Lifecycle.State.DESTROYED)
        runCatching { store.clear() }
        runCatching { serviceScope.cancel() }
        super.onDestroy()
    }
}
