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
import android.view.inputmethod.InputMethodSubtype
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
import com.example.core.ai.GeminiAiService
import com.example.core.ai.PrivacyGuardConfig
import com.example.core.ai.configureAppCheck
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceUiState
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.platform.PlatformTarget
import com.example.core.platform.UserOperatingMode
import com.example.core.rag.LocalSemanticSearchEngine
import com.example.core.security.KeystoreCryptoEngine
import com.example.core.security.SensitiveDataDetector
import com.example.core.universalvoice.UniversalVoiceEngine
import com.example.data.local.ClipboardItemEntity
import com.example.data.local.KeyboardPreferences
import com.example.data.local.LipiDatabase
import com.example.data.local.LipiPreferencesRepository
import com.example.ui.theme.LipiAITheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var database: LipiDatabase
    private lateinit var prefsRepo: LipiPreferencesRepository
    private lateinit var geminiService: GeminiAiService
    private lateinit var speechTts: SpeechAndTtsManager
    private lateinit var controller: KeyboardController
    private lateinit var universalVoiceEngine: UniversalVoiceEngine

    private var currentPrefs = KeyboardPreferences()
    private var clipboardManager: ClipboardManager? = null
    private var voiceTranslateJob: Job? = null
    private var activeEditorInfo: EditorInfo? = null
    private var screenOffReceiverRegistered = false

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                cleanupInputSession()
            }
        }
    }

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (currentPrefs.incognitoMode ||
            currentPrefs.operatingMode == UserOperatingMode.PRIVATE ||
            (::controller.isInitialized && controller.state.value.isPasswordProtected)
        ) {
            return@OnPrimaryClipChangedListener
        }
        val clip = clipboardManager?.primaryClip ?: return@OnPrimaryClipChangedListener
        val markedSensitive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
        } else false
        if (markedSensitive) {
            return@OnPrimaryClipChangedListener
        }
        val text = clip.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (text.isNotBlank()) {
            val assessment = SensitiveDataDetector.inspect(text)
            val encrypted = runCatching { KeystoreCryptoEngine.encrypt(text) }.getOrNull()
                ?: return@OnPrimaryClipChangedListener
            val expireHours = currentPrefs.clipboardAutoExpireHours
            val expiresAt = if (expireHours > 0) System.currentTimeMillis() + expireHours * 3_600_000L else null
            serviceScope.launch(Dispatchers.IO) {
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
    }

    override fun onCreate() {
        super.onCreate()
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)

        configureAppCheck(applicationContext, null)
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
                database.personalWordDao().upsertLearnedWord(
                    word = word,
                    languageCode = currentPrefs.activeLayout.shortCode
                )
            }
        )

        serviceScope.launch {
            combine(prefsRepo.preferences, database.personalWordDao().observeAll()) { prefs, words ->
                prefs to words
            }.collect { (prefs, words) ->
                currentPrefs = prefs
                controller.updatePreferences(prefs, words)
                universalVoiceEngine.syncPreferences(prefs)
            }
        }

        serviceScope.launch {
            speechTts.voiceState.collect { voiceState ->
                if (voiceState is VoiceUiState.Error &&
                    (universalVoiceEngine.state.value.isMicActive || universalVoiceEngine.state.value.isAutoLoopActive)
                ) {
                    universalVoiceEngine.onRecognitionTransientError(
                        errorCode = speechTts.lastErrorCode,
                        message = voiceState.message
                    )
                }
                when (voiceState) {
                    is VoiceUiState.FinalResult -> {
                        val uvSnap = universalVoiceEngine.state.value
                        if (uvSnap.isMicActive && voiceState.detectedCommand !is VoiceCommand.StopListening) {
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
                        when (val cmd = voiceState.detectedCommand) {
                            is VoiceCommand.ClearText -> {
                                controller.dismissAiPreview()
                                val ic = currentInputConnection
                                ic?.finishComposingText()
                                val selectedAll = ic?.performContextMenuAction(android.R.id.selectAll) == true
                                if (selectedAll) {
                                    ic.commitText("", 1)
                                } else {
                                    val beforeLen = ic?.getTextBeforeCursor(2000, 0)?.length ?: 0
                                    val afterLen = ic?.getTextAfterCursor(2000, 0)?.length ?: 0
                                    if (beforeLen > 0 || afterLen > 0) {
                                        ic?.deleteSurroundingText(beforeLen, afterLen)
                                    }
                                }
                                controller.showInlineStatus("Cleared input field.")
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
                                    val ic = currentInputConnection
                                    val selected = ic?.getSelectedText(0)?.toString().orEmpty()
                                    val toCopy = selected.ifBlank {
                                        (ic?.getTextBeforeCursor(500, 0)?.toString().orEmpty() +
                                            ic?.getTextAfterCursor(500, 0)?.toString().orEmpty()).trim()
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
                                        clipboardManager?.setPrimaryClip(clip)
                                        controller.showInlineStatus(if (sensitive) "Copied (masked in vault)." else "Copied text.")
                                    }
                                }
                            }
                            is VoiceCommand.CutText -> {
                                if (controller.state.value.isPasswordProtected) {
                                    controller.showInlineStatus("Cut blocked in password fields.")
                                } else {
                                    val ic = currentInputConnection
                                    ic?.finishComposingText()
                                    val ok = ic?.performContextMenuAction(android.R.id.cut) == true
                                    controller.showInlineStatus(if (ok) "Cut text." else "Select text first to cut.")
                                }
                            }
                            is VoiceCommand.PasteText -> {
                                val pasted = clipboardManager?.primaryClip?.getItemAt(0)
                                    ?.coerceToText(this@LipiInputMethodService)?.toString().orEmpty()
                                if (pasted.isBlank()) {
                                    controller.showInlineStatus("Clipboard is empty.")
                                } else {
                                    controller.commitTextDirect(pasted)
                                    controller.showInlineStatus("Pasted from clipboard.")
                                }
                            }
                            is VoiceCommand.UndoAction -> {
                                val ok = currentInputConnection?.performContextMenuAction(android.R.id.undo) == true
                                controller.showInlineStatus(if (ok) "Undid last edit." else "Undo unavailable in this field.")
                            }
                            is VoiceCommand.RedoAction -> {
                                val ok = currentInputConnection?.performContextMenuAction(android.R.id.redo) == true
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
                                controller.setSubPanel(KeyboardSubPanel.CLIPBOARD)
                                controller.showInlineStatus("Opened Clipboard Vault.")
                            }
                            is VoiceCommand.OpenEmoji -> {
                                controller.setSubPanel(KeyboardSubPanel.EMOJI_STICKERS)
                                controller.showInlineStatus("Opened Emoji & Stickers.")
                            }
                            is VoiceCommand.OpenTools -> {
                                controller.setSubPanel(KeyboardSubPanel.TOOLS)
                                controller.showInlineStatus("Opened Pro Tools.")
                            }
                            is VoiceCommand.StopListening -> {
                                speechTts.stopListening()
                                universalVoiceEngine.stopSession(generateSummaryIfMeeting = false)
                                controller.showInlineStatus("Voice listening stopped.")
                            }
                            is VoiceCommand.VoiceSearch -> {
                                serviceScope.launch(Dispatchers.IO) {
                                    val notes = database.knowledgeNoteDao().getAllSnapshot()
                                    val hits = LocalSemanticSearchEngine.searchNotes(cmd.query, notes, topK = 2)
                                    val msg = if (hits.isEmpty()) "No vault notes matched '${cmd.query}'."
                                    else hits.joinToString("\n") { "• ${it.title}: ${it.snippet}" }
                                    withContext(Dispatchers.Main) {
                                        controller.showInlineStatus(msg)
                                    }
                                }
                            }
                            is VoiceCommand.VoiceRewrite -> {
                                val effectivePayload = cmd.payload.ifBlank {
                                    currentInputConnection?.getTextBeforeCursor(500, 0)?.toString().orEmpty().trim()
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
                                val effectivePayload = cmd.payload.ifBlank {
                                    currentInputConnection?.getTextBeforeCursor(500, 0)?.toString().orEmpty().trim()
                                }
                                if (effectivePayload.isBlank()) {
                                    controller.showInlineStatus("Type or dictate text first to translate.")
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
                            null -> {
                                controller.dismissAiPreview()
                                val textToInsert = if (voiceState.text.endsWith("\n")) voiceState.text else voiceState.text + " "
                                controller.commitTextDirect(textToInsert)
                            }
                        }
                        if (voiceState.detectedCommand !is VoiceCommand.StopListening) {
                            speechTts.resetVoiceState()
                        }
                    }
                    is VoiceUiState.Processing -> {
                        controller.showInlineStatus("Processing speech...")
                    }
                    is VoiceUiState.PartialResult -> {
                        controller.showInlineStatus("Hearing: ${voiceState.text}")
                    }
                    is VoiceUiState.Error -> {
                        controller.showInlineStatus("Voice: ${voiceState.message}")
                    }
                    else -> {}
                }
            }
        }

        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboardManager?.addPrimaryClipChangedListener(clipListener)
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

    private fun speechLocaleForLayout(layout: KeyboardLayoutKind): String = when (layout) {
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

    private fun startVoiceForActiveLayout() {
        speechTts.startListening(speechLocaleForLayout(controller.state.value.activeLayout))
    }

    private fun switchLayoutFromVoice(kind: KeyboardLayoutKind, notice: String) {
        controller.setLayout(kind)
        serviceScope.launch { prefsRepo.update { it.copy(activeLayout = kind) } }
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
        if (!restarting && ::controller.isInitialized) {
            controller.dismissAiPreview()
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
        controller.setLayout(mapped)
        serviceScope.launch { prefsRepo.update { it.copy(activeLayout = mapped) } }
    }

    private fun bindViewTreeOwners(target: View?) {
        target?.let {
            it.setViewTreeLifecycleOwner(this)
            it.setViewTreeViewModelStoreOwner(this)
            it.setViewTreeSavedStateRegistryOwner(this)
        }
    }

    override fun onCreateInputView(): View {
        bindViewTreeOwners(window?.window?.decorView)

        return ComposeView(this).apply {
            bindViewTreeOwners(this)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                val uiState by controller.state.collectAsState()
                val prefs by prefsRepo.preferences.collectAsState(initial = KeyboardPreferences())
                val clips by database.clipboardDao().observeAll().collectAsState(initial = emptyList())
                val uvState by universalVoiceEngine.state.collectAsState()
                val voiceState by speechTts.voiceState.collectAsState()
                val ttsSpeaking by speechTts.isTtsSpeaking.collectAsState()
                val isListening = voiceState is VoiceUiState.Listening ||
                    voiceState is VoiceUiState.PartialResult ||
                    voiceState is VoiceUiState.Processing
                val darkTheme = when (prefs.darkModeOverride) {
                    "DARK" -> true
                    "LIGHT" -> false
                    else -> isSystemInDarkTheme()
                }

                LipiAITheme(darkTheme = darkTheme, dynamicColor = prefs.dynamicColorEnabled) {
                    LipiKeyboardPanel(
                        uiState = uiState,
                        preferences = prefs,
                        clipboardItems = clips,
                        controller = controller,
                        isVoiceListening = isListening,
                        isTtsSpeaking = ttsSpeaking,
                        universalVoiceState = uvState,
                        modifier = Modifier.navigationBarsPadding(),
                        universalVoiceEngine = universalVoiceEngine,
                        onRequestUvMicStart = { insertIntoField ->
                            val granted = androidx.core.content.ContextCompat.checkSelfPermission(
                                this@LipiInputMethodService,
                                android.Manifest.permission.RECORD_AUDIO
                            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                            if (granted) {
                                universalVoiceEngine.beginExplicitListening(
                                    hostPackageName = controller.state.value.hostPackageName,
                                    isPasswordProtected = controller.state.value.isPasswordProtected,
                                    hasMicPermission = true,
                                    insertIntoField = insertIntoField,
                                    hostEpoch = controller.currentHostAttachEpoch()
                                )
                            } else {
                                controller.showInlineStatus("Grant Microphone permission in Sayan Keyboard app to use Universal Voice.")
                                universalVoiceEngine.stopSession(
                                    generateSummaryIfMeeting = false,
                                    errorReason = "Microphone permission required. Open Sayan Keyboard to grant Mic access."
                                )
                            }
                        },
                        onUpdatePrefs = { transform -> serviceScope.launch { prefsRepo.update(transform) } },
                        onVoiceTap = {
                            if (speechTts.isListening()) {
                                speechTts.stopListening()
                                if (universalVoiceEngine.state.value.isMicActive || universalVoiceEngine.state.value.isAutoLoopActive) {
                                    universalVoiceEngine.stopSession(generateSummaryIfMeeting = false)
                                }
                            } else {
                                startVoiceForActiveLayout()
                            }
                        },
                        onSpeakDraftTap = {
                            if (speechTts.isTtsSpeaking.value) {
                                speechTts.stopSpeaking()
                                controller.showInlineStatus("Speech stopped.")
                            } else if (controller.state.value.isPasswordProtected) {
                                controller.showInlineStatus("Speak disabled in password fields.")
                            } else {
                                val txt = currentInputConnection?.getTextBeforeCursor(300, 0)?.toString().orEmpty().trim()
                                if (txt.isEmpty()) {
                                    controller.showInlineStatus("Type or paste text first to speak aloud.")
                                } else {
                                    val locale = when {
                                        controller.state.value.languageDetection.languageCode.startsWith("bn") -> "bn-BD"
                                        controller.state.value.languageDetection.languageCode.startsWith("hi") -> "hi-IN"
                                        controller.state.value.languageDetection.languageCode.startsWith("ar") -> "ar-SA"
                                        else -> "en-US"
                                    }
                                    speechTts.speak(txt, locale)
                                }
                            }
                        },
                        onPinClipboard = { item ->
                            serviceScope.launch(Dispatchers.IO) {
                                database.clipboardDao().update(item.copy(isPinned = !item.isPinned))
                            }
                        },
                        onDeleteClipboard = { id ->
                            serviceScope.launch(Dispatchers.IO) {
                                database.clipboardDao().deleteById(id)
                            }
                        },
                        onClearUnpinnedClipboard = {
                            serviceScope.launch(Dispatchers.IO) {
                                database.clipboardDao().clearUnpinned()
                            }
                        }
                    )
                }
            }
        }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val effectiveInfo = info ?: activeEditorInfo
        activeEditorInfo = effectiveInfo
        bindViewTreeOwners(window?.window?.decorView)
        if (!lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            lifecycleRegistry.currentState = Lifecycle.State.STARTED
        }
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED

        serviceScope.launch(Dispatchers.IO) {
            database.clipboardDao().deleteExpired(System.currentTimeMillis())
        }

        controller.attachInputBridge(object : InputBridge {
            override fun commitText(text: String) {
                currentInputConnection?.commitText(text, 1)
            }

            override fun setComposingText(text: String) {
                currentInputConnection?.setComposingText(text, 1)
            }

            override fun finishComposing() {
                currentInputConnection?.finishComposingText()
            }

            override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
                currentInputConnection?.deleteSurroundingText(beforeLength, afterLength)
            }

            override fun performEnter() {
                val ic = currentInputConnection ?: return
                val options = effectiveInfo?.imeOptions ?: 0
                val action = options and EditorInfo.IME_MASK_ACTION
                val allowAction = (options and EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0 &&
                    action != EditorInfo.IME_ACTION_NONE &&
                    action != EditorInfo.IME_ACTION_UNSPECIFIED
                val handled = if (allowAction) ic.performEditorAction(action) else false
                if (!handled) {
                    sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
                }
            }

            override fun moveCursor(delta: Int) {
                val ic = currentInputConnection ?: return
                val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
                if (extracted != null && extracted.selectionStart >= 0) {
                    val target = (extracted.selectionStart + delta).coerceIn(0, extracted.text?.length ?: Int.MAX_VALUE)
                    ic.setSelection(target, target)
                } else {
                    val key = if (delta < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
                    repeat(abs(delta).coerceAtMost(20)) { sendDownUpKeyEvents(key) }
                }
            }

            override fun selectAllText(): Boolean {
                return currentInputConnection?.performContextMenuAction(android.R.id.selectAll) ?: false
            }

            override fun getContextSnapshot(): InputContextSnapshot {
                val ic = currentInputConnection
                val before = ic?.getTextBeforeCursor(300, 0)?.toString().orEmpty()
                val after = ic?.getTextAfterCursor(100, 0)?.toString().orEmpty()
                val inputType = effectiveInfo?.inputType ?: 0
                val inputClass = inputType and InputType.TYPE_MASK_CLASS
                val variation = inputType and InputType.TYPE_MASK_VARIATION
                val isPassword = variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
                val isEmail = variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
                val isNumeric = inputClass == InputType.TYPE_CLASS_NUMBER ||
                    inputClass == InputType.TYPE_CLASS_PHONE ||
                    inputClass == InputType.TYPE_CLASS_DATETIME
                val isUriOrCode = variation == InputType.TYPE_TEXT_VARIATION_URI
                val noLearn = ((effectiveInfo?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
                return InputContextSnapshot(
                    textBeforeCursor = before,
                    textAfterCursor = after,
                    isPasswordField = isPassword,
                    isEmailField = isEmail,
                    isNumericField = isNumeric,
                    isUriOrCodeField = isUriOrCode,
                    imeNoPersonalizedLearning = noLearn,
                    packageName = effectiveInfo?.packageName.orEmpty(),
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
            controller.onExternalSelectionCleared()
        }
    }

    private fun cleanupInputSession() {
        voiceTranslateJob?.cancel()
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
            lifecycleRegistry.currentState = Lifecycle.State.STARTED
        }
    }

    override fun onFinishInput() {
        super.onFinishInput()
        cleanupInputSession()
        activeEditorInfo = null
    }

    override fun onDestroy() {
        if (screenOffReceiverRegistered) {
            runCatching { unregisterReceiver(screenOffReceiver) }
            screenOffReceiverRegistered = false
        }
        clipboardManager?.removePrimaryClipChangedListener(clipListener)
        if (::universalVoiceEngine.isInitialized) {
            universalVoiceEngine.release()
        }
        speechTts.release()
        if (lifecycleRegistry.currentState != Lifecycle.State.DESTROYED) {
            lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        }
        store.clear()
        serviceScope.cancel()
        super.onDestroy()
    }
}
