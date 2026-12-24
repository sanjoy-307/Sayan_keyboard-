package com.example.core.universalvoice

import com.example.core.ai.AiStreamEvent
import com.example.core.ai.AiTaskKind
import com.example.core.ai.GeminiAiService
import com.example.core.ai.PrivacyGuardConfig
import com.example.core.language.BanglishTransliterator
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.security.AuditRoute
import com.example.core.security.KeystoreCryptoEngine
import com.example.core.security.PrivacyAuditLog
import com.example.core.security.SensitiveDataDetector
import com.example.data.local.KeyboardPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Modular Sayan Universal Voice engine reusing existing GeminiAiService, SpeechAndTtsManager,
 * LanguageDetector, BanglishTransliterator, SensitiveDataDetector, KeystoreCryptoEngine,
 * and PrivacyAuditLog.
 *
 * Strictly privacy-first:
 * - Never listens continuously or silently in the background.
 * - Never stores raw microphone audio.
 * - Never logs raw spoken text into debug/audit logs.
 * - Blocks password/OTP/protected host fields.
 * - Guards against stale insertion across host input field switches.
 */
class UniversalVoiceEngine(
    private val scope: CoroutineScope,
    private val geminiAiService: GeminiAiService,
    private val speechTts: SpeechAndTtsManager
) {
    private val _state = MutableStateFlow(UniversalVoiceUiState())
    val state: StateFlow<UniversalVoiceUiState> = _state.asStateFlow()

    private var currentPrefs = KeyboardPreferences()
    private var activeTranslationJob: Job? = null
    private var activeSummaryJob: Job? = null
    private var autoContinueJob: Job? = null
    private var segmentCounter = 0L
    private var speakerRotationIndex = 1
    private val recentContextTurns = ArrayDeque<String>()

    @Volatile
    private var isSessionForeground = true
    @Volatile
    private var sessionEpoch: Long = 0L
    @Volatile
    private var translationGeneration: Long = 0L
    @Volatile
    private var summaryGeneration: Long = 0L
    private var lastSyncedPrefMode: UniversalVoiceMode? = null
    private var lastHostPackageName: String = ""
    private var lastInsertIntoField: Boolean = false
    private var lastHostEpoch: Long = -1L
    private var lastHasMicPermission: Boolean = true
    private var lastPasswordProtected: Boolean = false
    private var lastOnInsertReady: ((String, Long) -> Unit)? = null

    fun syncPreferences(prefs: KeyboardPreferences) {
        currentPrefs = prefs
        val current = _state.value
        val prunedHistory = current.savedSessionHistory.filter {
            it.expiresAtMs == null || it.expiresAtMs > System.currentTimeMillis()
        }
        val resolvedMode = if (lastSyncedPrefMode != prefs.universalVoiceMode) {
            lastSyncedPrefMode = prefs.universalVoiceMode
            prefs.universalVoiceMode
        } else {
            current.mode
        }
        val pairChanged = current.preferredLanguageCode != prefs.uvPreferredLanguageCode ||
            current.otherLanguageCode != prefs.uvOtherLanguageCode
        val wasActiveWithOldLang = pairChanged &&
            (current.isMicActive || current.isTranslatingChunk || current.isAutoLoopActive ||
                speechTts.isListening() || speechTts.isTtsSpeaking.value)
        if (wasActiveWithOldLang) {
            sessionEpoch++
            translationGeneration++
            autoContinueJob?.cancel()
            autoContinueJob = null
            activeTranslationJob?.cancel()
            activeTranslationJob = null
            if (speechTts.isListening()) speechTts.stopListening()
            if (speechTts.isTtsSpeaking.value) speechTts.stopSpeaking()
        }
        val nextRecLang = resolveRecognitionLanguageCode(
            direction = current.activeDirection,
            preferredCode = prefs.uvPreferredLanguageCode,
            otherCode = prefs.uvOtherLanguageCode
        )
        val nextTargetLang = resolveDefaultTargetCode(
            direction = current.activeDirection,
            preferredCode = prefs.uvPreferredLanguageCode,
            otherCode = prefs.uvOtherLanguageCode
        )
        val prefLangObj = UniversalVoiceLanguages.byCode(prefs.uvPreferredLanguageCode)
        val otherLangObj = UniversalVoiceLanguages.byCode(prefs.uvOtherLanguageCode)
        _state.value = current.copy(
            mode = resolvedMode,
            preferredLanguageCode = prefs.uvPreferredLanguageCode,
            otherLanguageCode = prefs.uvOtherLanguageCode,
            activeRecognitionLangCode = nextRecLang,
            activeTargetLangCode = nextTargetLang,
            autoDetectLanguage = prefs.uvAutoDetectLanguage,
            twoWayEnabled = prefs.uvTwoWayEnabled,
            subtitleEnabled = prefs.uvSubtitleEnabled,
            savedSessionHistory = prunedHistory,
            isMicActive = if (wasActiveWithOldLang) false else current.isMicActive,
            isTranslatingChunk = if (wasActiveWithOldLang) false else current.isTranslatingChunk,
            isAutoLoopActive = if (wasActiveWithOldLang) false else current.isAutoLoopActive,
            status = if (wasActiveWithOldLang) UniversalVoiceStatus.READY else current.status,
            statusMessage = if (wasActiveWithOldLang) {
                "Language updated: ${prefLangObj.flag} ${prefLangObj.displayName} ↔ ${otherLangObj.flag} ${otherLangObj.displayName} — tap Listen to restart."
            } else {
                current.statusMessage
            }
        )
    }

    private fun resolveRecognitionLanguageCode(
        direction: ConversationDirection,
        preferredCode: String,
        otherCode: String
    ): String {
        val pref = preferredCode.trim().ifEmpty { "bn" }
        val other = otherCode.trim().ifEmpty { "en" }
        return when {
            direction == ConversationDirection.USER_TO_OTHER -> pref
            !other.equals("auto", ignoreCase = true) && !other.equals(pref, ignoreCase = true) -> other
            other.equals(pref, ignoreCase = true) -> if (pref.equals("en", ignoreCase = true)) "bn" else "en"
            else -> pref
        }
    }

    private fun resolveDefaultTargetCode(
        direction: ConversationDirection,
        preferredCode: String,
        otherCode: String
    ): String {
        val pref = preferredCode.trim().ifEmpty { "bn" }
        val other = otherCode.trim().ifEmpty { "en" }
        return when {
            direction == ConversationDirection.USER_TO_OTHER && !other.equals("auto", ignoreCase = true) && !other.equals(pref, ignoreCase = true) -> other
            direction == ConversationDirection.USER_TO_OTHER -> if (pref.equals("en", ignoreCase = true)) "bn" else "en"
            else -> pref
        }
    }

    internal fun resolveTurnLanguages(
        text: String,
        current: UniversalVoiceUiState
    ): Pair<SupportedTranslationLanguage, SupportedTranslationLanguage> {
        val prefLang = current.preferredLanguage
        val otherIsAuto = current.otherLanguageCode.equals("auto", ignoreCase = true)
        val otherLang = if (otherIsAuto) {
            if (prefLang.code == "en") UniversalVoiceLanguages.byCode("bn") else UniversalVoiceLanguages.byCode("en")
        } else {
            current.otherLanguage
        }
        val detectedSource = if (current.autoDetectLanguage) {
            UniversalVoiceLanguages.resolveDetectedLanguage(text)
        } else {
            if (current.activeDirection == ConversationDirection.USER_TO_OTHER) prefLang else otherLang
        }
        val targetLang = when {
            !current.twoWayEnabled -> {
                if (detectedSource.code == prefLang.code && !otherIsAuto && otherLang.code != prefLang.code) otherLang else prefLang
            }
            current.autoDetectLanguage -> {
                // Always translate AWAY from the detected source so Bangla <-> English never collapses to X -> X!
                if (detectedSource.code == prefLang.code) {
                    if (otherLang.code != prefLang.code) otherLang
                    else if (prefLang.code == "en") UniversalVoiceLanguages.byCode("bn") else UniversalVoiceLanguages.byCode("en")
                } else {
                    prefLang
                }
            }
            current.activeDirection == ConversationDirection.USER_TO_OTHER -> {
                if (otherLang.code != prefLang.code) otherLang
                else if (prefLang.code == "en") UniversalVoiceLanguages.byCode("bn") else UniversalVoiceLanguages.byCode("en")
            }
            else -> prefLang
        }
        return detectedSource to targetLang
    }

    fun setMode(mode: UniversalVoiceMode) {
        if (mode == UniversalVoiceMode.MANUAL) {
            autoContinueJob?.cancel()
            autoContinueJob = null
        }
        _state.value = _state.value.copy(
            mode = mode,
            isAutoLoopActive = if (mode == UniversalVoiceMode.MANUAL) false else _state.value.isAutoLoopActive,
            consecutiveEmptyRetries = 0
        )
    }

    fun selectScenario(
        scenario: UniversalVoiceScenario,
        hostPackageName: String = "",
        isPasswordProtected: Boolean = false,
        hasMicPermission: Boolean = true
    ) {
        val capability = PlatformCapabilityManager.evaluateCapability(
            scenario = scenario,
            hostPackageName = hostPackageName,
            isPasswordProtected = isPasswordProtected,
            hasMicPermission = hasMicPermission,
            isInPhoneCall = speechTts.isInPhoneCall(),
            isCloudAiPermitted = currentPrefs.isCloudAiPermitted()
        )
        val enteringMeeting = scenario == UniversalVoiceScenario.MEETING &&
            _state.value.scenario != UniversalVoiceScenario.MEETING
        val leavingMeeting = scenario != UniversalVoiceScenario.MEETING &&
            _state.value.scenario == UniversalVoiceScenario.MEETING
        if (enteringMeeting || leavingMeeting) {
            speakerRotationIndex = 1
        }
        _state.value = _state.value.copy(
            scenario = scenario,
            capability = capability,
            activeSpeakerLabel = when {
                enteringMeeting -> "Speaker 1"
                leavingMeeting -> ""
                else -> _state.value.activeSpeakerLabel
            },
            statusMessage = capability.headline,
            errorMessage = null
        )
    }

    fun refreshCapability(
        hostPackageName: String = "",
        isPasswordProtected: Boolean = false,
        hasMicPermission: Boolean = true
    ) {
        val current = _state.value
        val cap = PlatformCapabilityManager.evaluateCapability(
            scenario = current.scenario,
            hostPackageName = hostPackageName,
            isPasswordProtected = isPasswordProtected,
            hasMicPermission = hasMicPermission,
            isInPhoneCall = speechTts.isInPhoneCall(),
            isCloudAiPermitted = currentPrefs.isCloudAiPermitted()
        )
        _state.value = current.copy(capability = cap)
    }

    fun markReady(
        hostPackageName: String = "",
        isPasswordProtected: Boolean = false,
        hasMicPermission: Boolean = true
    ) {
        refreshCapability(hostPackageName, isPasswordProtected, hasMicPermission)
        if (_state.value.status == UniversalVoiceStatus.OFF) {
            _state.value = _state.value.copy(
                status = UniversalVoiceStatus.READY,
                statusMessage = "Ready — tap Listen or Translate to start an active session.",
                errorMessage = null
            )
        }
    }

    fun setDirection(direction: ConversationDirection) {
        val current = _state.value
        val speakerLabel = if (direction == ConversationDirection.USER_TO_OTHER) {
            "You"
        } else {
            "Speaker $speakerRotationIndex"
        }
        val nextRec = resolveRecognitionLanguageCode(direction, current.preferredLanguageCode, current.otherLanguageCode)
        val nextTarget = resolveDefaultTargetCode(direction, current.preferredLanguageCode, current.otherLanguageCode)
        val directionChanged = current.activeDirection != direction
        if (directionChanged && (current.isMicActive || speechTts.isListening() || speechTts.isTtsSpeaking.value)) {
            sessionEpoch++
            translationGeneration++
            autoContinueJob?.cancel()
            autoContinueJob = null
            activeTranslationJob?.cancel()
            activeTranslationJob = null
            if (speechTts.isListening()) speechTts.stopListening()
            if (speechTts.isTtsSpeaking.value) speechTts.stopSpeaking()
        }
        _state.value = current.copy(
            activeDirection = direction,
            activeSpeakerLabel = speakerLabel,
            activeRecognitionLangCode = nextRec,
            activeTargetLangCode = nextTarget,
            isMicActive = if (directionChanged) false else current.isMicActive,
            isTranslatingChunk = if (directionChanged) false else current.isTranslatingChunk,
            status = if (directionChanged && current.status == UniversalVoiceStatus.TRANSLATING) UniversalVoiceStatus.READY else current.status,
            statusMessage = "${UniversalVoiceLanguages.byCode(nextRec).flag} ${UniversalVoiceLanguages.byCode(nextRec).displayName} → ${UniversalVoiceLanguages.byCode(nextTarget).flag} ${UniversalVoiceLanguages.byCode(nextTarget).displayName}"
        )
    }

    fun rotateNextSpeaker() {
        speakerRotationIndex = (speakerRotationIndex % 6) + 1
        _state.value = _state.value.copy(
            activeDirection = ConversationDirection.OTHER_TO_USER,
            activeSpeakerLabel = "Speaker $speakerRotationIndex"
        )
    }

    fun setBubbleExpanded(expanded: Boolean) {
        _state.value = _state.value.copy(floatingBubbleExpanded = expanded)
    }

    fun beginExplicitListening(
        hostPackageName: String = "",
        isPasswordProtected: Boolean = false,
        hasMicPermission: Boolean = true,
        insertIntoField: Boolean = false,
        hostEpoch: Long = -1L,
        isAutoContinuation: Boolean = false
    ): Boolean {
        autoContinueJob?.cancel()
        autoContinueJob = null
        isSessionForeground = true
        lastHostPackageName = hostPackageName
        lastPasswordProtected = isPasswordProtected
        lastHasMicPermission = hasMicPermission
        lastInsertIntoField = insertIntoField
        lastHostEpoch = hostEpoch

        val cap = PlatformCapabilityManager.evaluateCapability(
            scenario = _state.value.scenario,
            hostPackageName = hostPackageName,
            isPasswordProtected = isPasswordProtected,
            hasMicPermission = hasMicPermission,
            isInPhoneCall = speechTts.isInPhoneCall(),
            isCloudAiPermitted = currentPrefs.isCloudAiPermitted()
        )

        if (!currentPrefs.universalVoiceEnabled) {
            _state.value = _state.value.copy(
                capability = cap,
                isMicActive = false,
                isAutoLoopActive = false,
                errorMessage = "Universal Voice is turned OFF in Settings."
            )
            return false
        }

        if (isPasswordProtected) {
            _state.value = _state.value.copy(
                capability = cap,
                isMicActive = false,
                isAutoLoopActive = false,
                errorMessage = "Blocked: Universal Voice is disabled in password fields."
            )
            return false
        }

        if (!hasMicPermission) {
            _state.value = _state.value.copy(
                capability = cap,
                isMicActive = false,
                isAutoLoopActive = false,
                errorMessage = "Microphone permission required to start live voice translation."
            )
            return false
        }

        if (speechTts.isInPhoneCall()) {
            _state.value = _state.value.copy(
                capability = cap,
                isMicActive = false,
                isAutoLoopActive = false,
                errorMessage = "Direct Call Translation Unavailable during an active call."
            )
            return false
        }

        if (cap.level == AudioCaptureCapability.HOST_RESTRICTED && cap.headline.contains("Security Restriction")) {
            _state.value = _state.value.copy(
                capability = cap,
                isMicActive = false,
                isAutoLoopActive = false,
                errorMessage = "Blocked: Universal Voice is disabled in banking/payment apps."
            )
            return false
        }

        val current = _state.value
        val recCode = resolveRecognitionLanguageCode(
            direction = current.activeDirection,
            preferredCode = current.preferredLanguageCode,
            otherCode = current.otherLanguageCode
        )
        val targetCode = resolveDefaultTargetCode(
            direction = current.activeDirection,
            preferredCode = current.preferredLanguageCode,
            otherCode = current.otherLanguageCode
        )
        val recognitionTag = UniversalVoiceLanguages.byCode(recCode).bcp47Tag

        val startedAt = if (current.sessionStartedAtMs == 0L) System.currentTimeMillis() else current.sessionStartedAtMs
        PrivacyAuditLog.record(
            action = "Universal Voice Session",
            route = if (currentPrefs.isCloudAiPermitted()) AuditRoute.CLOUD_GEMINI_APPROVED else AuditRoute.ON_DEVICE_ONLY,
            detail = "Explicit mic session (${current.scenario.name}, mode=${current.mode.name}, cont=$isAutoContinuation)"
        )
        speechTts.startListening(
            languageTag = recognitionTag,
            silenceTimeoutMs = currentPrefs.voiceSilenceTimeoutSec * 1000L,
            autoStopEnabled = currentPrefs.voiceAutoStopEnabled
        )
        if (!speechTts.isListening()) {
            val err = (speechTts.voiceState.value as? com.example.core.multimodal.VoiceUiState.Error)?.message
                ?: "Unable to start microphone listening."
            _state.value = _state.value.copy(
                status = UniversalVoiceStatus.READY,
                capability = cap,
                isMicActive = false,
                isAutoLoopActive = false,
                isPaused = false,
                insertIntoFieldOnNextResult = false,
                errorMessage = err,
                statusMessage = err
            )
            return false
        }

        val enableAutoLoop = current.mode == UniversalVoiceMode.AUTO
        val actuallyReadyForSpeech = speechTts.isMicActive.value
        val scenarioTag = if (current.scenario.isMediaScenario()) "Media audio " else ""
        _state.value = current.copy(
            status = UniversalVoiceStatus.TRANSLATING,
            capability = cap,
            activeRecognitionLangCode = recCode,
            activeTargetLangCode = targetCode,
            isMicActive = true,
            isPaused = false,
            isSessionActive = true,
            isAutoLoopActive = enableAutoLoop,
            consecutiveEmptyRetries = if (isAutoContinuation) current.consecutiveEmptyRetries else 0,
            insertIntoFieldOnNextResult = insertIntoField,
            activeTargetHostEpoch = hostEpoch,
            sessionStartedAtMs = startedAt,
            statusMessage = if (actuallyReadyForSpeech) {
                "Listening (${scenarioTag}$recognitionTag → $targetCode)..."
            } else {
                "Starting (${scenarioTag}$recognitionTag → $targetCode)..."
            },
            errorMessage = null
        )
        return true
    }

    fun pauseSession() {
        sessionEpoch++
        translationGeneration++
        autoContinueJob?.cancel()
        autoContinueJob = null
        activeTranslationJob?.cancel()
        activeTranslationJob = null
        speechTts.stopListening()
        speechTts.stopSpeaking()
        _state.value = _state.value.copy(
            status = UniversalVoiceStatus.PAUSED,
            isMicActive = false,
            isPaused = true,
            isAutoLoopActive = false,
            isTranslatingChunk = false,
            insertIntoFieldOnNextResult = false,
            statusMessage = "Paused — tap Resume to continue."
        )
    }

    fun resumeSession(
        hostPackageName: String = lastHostPackageName,
        isPasswordProtected: Boolean = lastPasswordProtected,
        hasMicPermission: Boolean = lastHasMicPermission,
        hostEpoch: Long = lastHostEpoch
    ): Boolean {
        return beginExplicitListening(
            hostPackageName = hostPackageName,
            isPasswordProtected = isPasswordProtected,
            hasMicPermission = hasMicPermission,
            insertIntoField = lastInsertIntoField,
            hostEpoch = hostEpoch,
            isAutoContinuation = false
        )
    }

    fun updateMeetingNotes(notes: String) {
        _state.value = _state.value.copy(meetingNotes = notes.take(4000))
    }

    fun clearTranscript() {
        recentContextTurns.clear()
        _state.value = _state.value.copy(
            lastOriginalText = "",
            lastTranslatedText = "",
            segments = emptyList(),
            meetingNotes = "",
            latestSessionSummary = null,
            errorMessage = null,
            statusMessage = "Transcript cleared."
        )
    }

    fun endSession(generateSummaryIfMeeting: Boolean = true) {
        stopSession(generateSummaryIfMeeting = generateSummaryIfMeeting, errorReason = null)
        _state.value = _state.value.copy(
            isSessionActive = false,
            isPaused = false,
            isAutoLoopActive = false,
            consecutiveEmptyRetries = 0,
            status = UniversalVoiceStatus.READY,
            statusMessage = "Session ended."
        )
    }

    fun onRecognitionTransientError(errorCode: Int?, message: String) {
        val current = _state.value
        val isTransientEmpty = errorCode == android.speech.SpeechRecognizer.ERROR_NO_MATCH ||
            errorCode == android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
            (errorCode == android.speech.SpeechRecognizer.ERROR_RECOGNIZER_BUSY && current.consecutiveEmptyRetries == 0)
        val canRetry = current.mode == UniversalVoiceMode.AUTO &&
            current.isAutoLoopActive &&
            !current.isPaused &&
            isSessionForeground &&
            !speechTts.isStoppedByUser() &&
            isTransientEmpty &&
            current.consecutiveEmptyRetries < current.maxAutoRetries

        if (canRetry) {
            val nextRetry = current.consecutiveEmptyRetries + 1
            _state.value = current.copy(
                isMicActive = false,
                consecutiveEmptyRetries = nextRetry,
                status = UniversalVoiceStatus.READY,
                statusMessage = "Listening again ($nextRetry/${current.maxAutoRetries})...",
                errorMessage = null
            )
            scheduleAutoContinuation(delayMs = 750L)
        } else {
            stopSession(
                generateSummaryIfMeeting = false,
                errorReason = message
            )
        }
    }

    private fun scheduleAutoContinuation(delayMs: Long) {
        autoContinueJob?.cancel()
        val capturedSessionEpoch = sessionEpoch
        val current = _state.value
        if (current.mode != UniversalVoiceMode.AUTO ||
            !current.isAutoLoopActive ||
            current.isPaused ||
            !isSessionForeground ||
            lastPasswordProtected ||
            speechTts.isStoppedByUser()
        ) {
            return
        }
        autoContinueJob = scope.launch(Dispatchers.Main) {
            val startTtsCount = speechTts.ttsCompletionCounter.value
            if (speechTts.isTtsSpeaking.value) {
                var waitedMs = 0L
                while (speechTts.isTtsSpeaking.value &&
                    speechTts.ttsCompletionCounter.value == startTtsCount &&
                    waitedMs < 15_000L
                ) {
                    delay(120L)
                    waitedMs += 120L
                }
            }
            delay(delayMs)
            if (sessionEpoch != capturedSessionEpoch) return@launch
            val snap = _state.value
            if (snap.mode == UniversalVoiceMode.AUTO &&
                snap.isAutoLoopActive &&
                !snap.isPaused &&
                isSessionForeground &&
                !lastPasswordProtected &&
                !speechTts.isStoppedByUser() &&
                !speechTts.isListening()
            ) {
                beginExplicitListening(
                    hostPackageName = lastHostPackageName,
                    isPasswordProtected = lastPasswordProtected,
                    hasMicPermission = lastHasMicPermission,
                    insertIntoField = lastInsertIntoField,
                    hostEpoch = lastHostEpoch,
                    isAutoContinuation = true
                )
            }
        }
    }

    fun stopSession(generateSummaryIfMeeting: Boolean = true, errorReason: String? = null) {
        sessionEpoch++
        translationGeneration++
        autoContinueJob?.cancel()
        autoContinueJob = null
        activeTranslationJob?.cancel()
        activeTranslationJob = null
        speechTts.stopListening()
        speechTts.stopSpeaking()

        val current = _state.value
        val shouldSummarize = generateSummaryIfMeeting &&
            current.scenario == UniversalVoiceScenario.MEETING &&
            current.segments.isNotEmpty()

        val durationSec = if (current.sessionStartedAtMs > 0L) {
            ((System.currentTimeMillis() - current.sessionStartedAtMs) / 1000L).coerceAtLeast(1L)
        } else 0L

        if (shouldSummarize) {
            generateAndArchiveSummary(current.segments, durationSec, current.scenario)
        } else if (current.segments.isNotEmpty() && currentPrefs.uvHistoryRetention != TranslationRetention.DELETE_AFTER_SESSION) {
            archiveEncryptedSession(current.segments, durationSec, current.scenario, buildLocalSummary(current.segments))
        }

        val shouldClearSegments = currentPrefs.uvHistoryRetention == TranslationRetention.DELETE_AFTER_SESSION
        _state.value = _state.value.copy(
            status = UniversalVoiceStatus.READY,
            isMicActive = false,
            isPaused = false,
            isAutoLoopActive = false,
            isSessionActive = false,
            consecutiveEmptyRetries = 0,
            isTranslatingChunk = false,
            insertIntoFieldOnNextResult = false,
            sessionStartedAtMs = 0L,
            segments = if (shouldClearSegments) emptyList() else _state.value.segments,
            errorMessage = errorReason,
            statusMessage = if (errorReason != null) errorReason else "Translation session stopped."
        )
        if (shouldClearSegments) {
            recentContextTurns.clear()
        }
    }

    fun emergencyStopAll() {
        sessionEpoch++
        translationGeneration++
        summaryGeneration++
        autoContinueJob?.cancel()
        autoContinueJob = null
        activeTranslationJob?.cancel()
        activeTranslationJob = null
        activeSummaryJob?.cancel()
        activeSummaryJob = null
        speechTts.stopListening()
        speechTts.stopSpeaking()
        _state.value = _state.value.copy(
            status = UniversalVoiceStatus.READY,
            isMicActive = false,
            isPaused = false,
            isAutoLoopActive = false,
            isSessionActive = false,
            isTranslatingChunk = false,
            isGeneratingSummary = false,
            insertIntoFieldOnNextResult = false,
            consecutiveEmptyRetries = 0,
            sessionStartedAtMs = 0L,
            errorMessage = null,
            statusMessage = "Emergency stop — microphone & speech stopped."
        )
    }

    fun turnOffCompletely() {
        summaryGeneration++
        activeSummaryJob?.cancel()
        activeSummaryJob = null
        stopSession(generateSummaryIfMeeting = false)
        recentContextTurns.clear()
        _state.value = _state.value.copy(
            status = UniversalVoiceStatus.OFF,
            isGeneratingSummary = false,
            lastOriginalText = "",
            lastTranslatedText = "",
            segments = emptyList(),
            meetingNotes = "",
            latestSessionSummary = null,
            floatingBubbleExpanded = false,
            statusMessage = "Universal Voice is OFF."
        )
    }

    fun translateUtterance(
        rawText: String,
        speakResult: Boolean = true,
        isPasswordProtected: Boolean = false,
        insertIntoField: Boolean = false,
        hostEpoch: Long = -1L,
        onInsertReady: ((String, Long) -> Unit)? = null
    ) {
        val text = rawText.trim()
        if (text.isEmpty()) {
            _state.value = _state.value.copy(errorMessage = "Enter or speak text to translate.")
            return
        }
        if (!currentPrefs.universalVoiceEnabled || !currentPrefs.translationEnabled) {
            val disabledLabel = if (!currentPrefs.universalVoiceEnabled) "Universal Voice" else "Translation"
            _state.value = _state.value.copy(
                isTranslatingChunk = false,
                errorMessage = "$disabledLabel is turned OFF in Settings."
            )
            return
        }
        if (isPasswordProtected) {
            _state.value = _state.value.copy(
                isTranslatingChunk = false,
                errorMessage = "Blocked: Cannot translate inside a password field."
            )
            return
        }
        val current = _state.value
        val (detectedSource, targetLang) = resolveTurnLanguages(text, current)

        val sensitive = SensitiveDataDetector.inspect(text)
        val guard = PrivacyGuardConfig(
            allowCloudAi = currentPrefs.isCloudAiPermitted(),
            incognitoMode = currentPrefs.incognitoMode || isPasswordProtected,
            autoBlockSensitiveData = currentPrefs.autoBlockSensitiveData
        )

        val capturedEpoch = if (hostEpoch != -1L) hostEpoch else current.activeTargetHostEpoch
        lastOnInsertReady = onInsertReady
        val capturedDirection = current.activeDirection
        val capturedSpeaker = if (current.scenario == UniversalVoiceScenario.MEETING) {
            if (capturedDirection == ConversationDirection.USER_TO_OTHER) "You" else current.activeSpeakerLabel
        } else if (capturedDirection == ConversationDirection.USER_TO_OTHER) {
            "You"
        } else {
            detectedSource.displayName
        }
        val startedAt = if (current.sessionStartedAtMs == 0L) System.currentTimeMillis() else current.sessionStartedAtMs

        val capturedSessionEpoch = sessionEpoch
        val capturedGen = ++translationGeneration
        activeTranslationJob?.cancel()
        activeTranslationJob = null
        _state.value = current.copy(
            status = UniversalVoiceStatus.TRANSLATING,
            detectedSourceLangCode = detectedSource.code,
            activeTargetLangCode = targetLang.code,
            lastOriginalText = if (sensitive.hasSensitiveData) sensitive.maskedText else text,
            lastTranslatedText = "",
            isTranslatingChunk = true,
            isMicActive = false,
            errorMessage = null,
            sessionStartedAtMs = startedAt,
            statusMessage = "${detectedSource.flag} → ${targetLang.flag} Translating..."
        )

        // Instant offline path for Bangla <-> Banglish
        if ((detectedSource.code == "bn" && targetLang.code == "bn-Latn") ||
            (detectedSource.code == "bn-Latn" && targetLang.code == "bn")
        ) {
            val offlineResult = if (detectedSource.code == "bn") {
                BanglishTransliterator.toBanglish(text)
            } else {
                BanglishTransliterator.transliterateSentence(text)
            }
            PrivacyAuditLog.record("Universal Voice Offline", AuditRoute.ON_DEVICE_ONLY, "len=${text.length}")
            completeTranslation(
                original = text,
                translated = offlineResult,
                sourceLang = detectedSource,
                targetLang = targetLang,
                speakerLabel = capturedSpeaker,
                direction = capturedDirection,
                speakResult = speakResult,
                insertIntoField = insertIntoField,
                capturedEpoch = capturedEpoch,
                capturedSessionEpoch = capturedSessionEpoch,
                capturedGen = capturedGen,
                onInsertReady = onInsertReady
            )
            return
        }

        if (detectedSource.code == targetLang.code) {
            completeTranslation(
                original = text,
                translated = text,
                sourceLang = detectedSource,
                targetLang = targetLang,
                speakerLabel = capturedSpeaker,
                direction = capturedDirection,
                speakResult = speakResult,
                insertIntoField = insertIntoField,
                capturedEpoch = capturedEpoch,
                capturedSessionEpoch = capturedSessionEpoch,
                capturedGen = capturedGen,
                onInsertReady = onInsertReady
            )
            return
        }

        val contextBlock = if (recentContextTurns.isNotEmpty()) {
            "\nRecent conversation context:\n" + recentContextTurns.joinToString("\n")
        } else ""

        val prompt = buildString {
            append("You are Sayan Universal Voice, a natural real-time speech translator.\n")
            append("Translate the spoken utterance from ${detectedSource.displayName} into natural, conversational ${targetLang.displayName}.\n")
            append("Preserve meaning, tone, names, numbers, dates, URLs, and technical terms. Do not add commentary or quotes.")
            append(contextBlock)
            append("\nUtterance:\n$text")
        }

        activeTranslationJob = scope.launch(Dispatchers.Main) {
            try {
                geminiAiService.streamTextTask(
                    actionName = "Universal Voice (${detectedSource.code}->${targetLang.code})",
                    taskKind = AiTaskKind.TRANSLATION,
                    prompt = prompt,
                    userContentToInspect = text,
                    guard = guard
                ).collect { ev ->
                    if (sessionEpoch != capturedSessionEpoch || translationGeneration != capturedGen) {
                        return@collect
                    }
                    when (ev) {
                        is AiStreamEvent.Partial -> {
                            val partialMasked = SensitiveDataDetector.inspect(ev.accumulated)
                                .let { if (it.hasSensitiveData) it.maskedText else ev.accumulated }
                            _state.value = _state.value.copy(
                                lastTranslatedText = partialMasked,
                                isTranslatingChunk = true
                            )
                        }
                        is AiStreamEvent.Completed -> {
                            completeTranslation(
                                original = text,
                                translated = ev.text.trim(),
                                sourceLang = detectedSource,
                                targetLang = targetLang,
                                speakerLabel = capturedSpeaker,
                                direction = capturedDirection,
                                speakResult = speakResult,
                                insertIntoField = insertIntoField,
                                capturedEpoch = capturedEpoch,
                                capturedSessionEpoch = capturedSessionEpoch,
                                capturedGen = capturedGen,
                                onInsertReady = onInsertReady
                            )
                        }
                        is AiStreamEvent.Blocked -> {
                            _state.value = _state.value.copy(
                                isTranslatingChunk = false,
                                status = UniversalVoiceStatus.READY,
                                errorMessage = ev.reason
                            )
                        }
                        is AiStreamEvent.Error -> {
                            _state.value = _state.value.copy(
                                isTranslatingChunk = false,
                                status = UniversalVoiceStatus.READY,
                                errorMessage = ev.message
                            )
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (sessionEpoch == capturedSessionEpoch && translationGeneration == capturedGen) {
                    _state.value = _state.value.copy(
                        isTranslatingChunk = false,
                        status = UniversalVoiceStatus.READY,
                        errorMessage = e.localizedMessage ?: "Translation failed."
                    )
                }
            }
        }
    }

    private fun completeTranslation(
        original: String,
        translated: String,
        sourceLang: SupportedTranslationLanguage,
        targetLang: SupportedTranslationLanguage,
        speakerLabel: String,
        direction: ConversationDirection,
        speakResult: Boolean,
        insertIntoField: Boolean,
        capturedEpoch: Long,
        capturedSessionEpoch: Long,
        capturedGen: Long,
        onInsertReady: ((String, Long) -> Unit)?
    ) {
        if (sessionEpoch != capturedSessionEpoch || translationGeneration != capturedGen) return
        val maskedOrig = SensitiveDataDetector.inspect(original).let { if (it.hasSensitiveData) it.maskedText else original }
        val maskedTrans = SensitiveDataDetector.inspect(translated).let { if (it.hasSensitiveData) it.maskedText else translated }

        // Keep short bounded context window (max 4 turns)
        recentContextTurns.addLast("${sourceLang.code}: ${maskedOrig.take(120)} -> ${targetLang.code}: ${maskedTrans.take(120)}")
        while (recentContextTurns.size > 4) recentContextTurns.removeFirst()

        val segment = TranscriptSegment(
            id = ++segmentCounter,
            speakerLabel = speakerLabel,
            sourceLangCode = sourceLang.code,
            targetLangCode = targetLang.code,
            originalText = maskedOrig,
            translatedText = maskedTrans,
            direction = direction,
            timestampMs = System.currentTimeMillis()
        )
        val nextSegments = (_state.value.segments + segment).takeLast(60)
        _state.value = _state.value.copy(
            status = UniversalVoiceStatus.READY,
            detectedSourceLangCode = sourceLang.code,
            activeTargetLangCode = targetLang.code,
            lastOriginalText = maskedOrig,
            lastTranslatedText = maskedTrans,
            isTranslatingChunk = false,
            isMicActive = false,
            consecutiveEmptyRetries = 0,
            insertIntoFieldOnNextResult = false,
            segments = nextSegments,
            statusMessage = "${sourceLang.flag} ${sourceLang.displayName} → ${targetLang.flag} ${targetLang.displayName}",
            errorMessage = null
        )

        val movieAllowsVoice = !_state.value.scenario.isMediaScenario() ||
            currentPrefs.uvMovieOutputMode == MovieOutputMode.TRANSLATED_VOICE ||
            currentPrefs.uvMovieOutputMode == MovieOutputMode.ORIGINAL_PLUS_TRANSLATION

        if (speakResult && currentPrefs.ttsEnabled && movieAllowsVoice && maskedTrans.isNotBlank() && !currentPrefs.incognitoMode) {
            val profile = currentPrefs.uvVoiceProfile
            val speed = (currentPrefs.uvVoiceSpeed * profile.rateMultiplier).coerceIn(0.6f, 2.0f)
            speechTts.speak(
                text = maskedTrans,
                localeTag = targetLang.bcp47Tag,
                pitch = profile.pitchMultiplier,
                speechRate = speed,
                voiceProfileName = profile.name
            )
        }

        if (!lastPasswordProtected && insertIntoField && translated.isNotBlank() && onInsertReady != null) {
            onInsertReady(translated, capturedEpoch)
        }

        if (_state.value.mode == UniversalVoiceMode.AUTO &&
            _state.value.isAutoLoopActive &&
            !_state.value.isPaused &&
            isSessionForeground &&
            !speechTts.isStoppedByUser()
        ) {
            scheduleAutoContinuation(delayMs = 750L)
        }
    }

    fun generateMeetingSummaryNow() {
        val current = _state.value
        if (current.segments.isEmpty()) {
            _state.value = current.copy(errorMessage = "No transcript segments yet to summarize.")
            return
        }
        val durationSec = if (current.sessionStartedAtMs > 0L) {
            ((System.currentTimeMillis() - current.sessionStartedAtMs) / 1000L).coerceAtLeast(1L)
        } else current.segments.size * 5L
        generateAndArchiveSummary(current.segments, durationSec, current.scenario)
    }

    private fun generateAndArchiveSummary(
        segments: List<TranscriptSegment>,
        durationSec: Long,
        scenario: UniversalVoiceScenario
    ) {
        val notesBlock = _state.value.meetingNotes.trim()
        val transcriptText = buildString {
            append(
                segments.joinToString("\n") {
                    "${it.speakerLabel} (${it.sourceLangCode}->${it.targetLangCode}): ${it.translatedText}"
                }
            )
            if (notesBlock.isNotEmpty()) {
                append("\n\nUser Meeting Notes:\n")
                append(notesBlock)
            }
        }
        val guard = PrivacyGuardConfig(
            allowCloudAi = currentPrefs.isCloudAiPermitted(),
            incognitoMode = currentPrefs.incognitoMode,
            autoBlockSensitiveData = currentPrefs.autoBlockSensitiveData
        )
        if (!guard.allowCloudAi || guard.incognitoMode) {
            val local = buildLocalSummary(segments, notesBlock)
            archiveEncryptedSession(segments, durationSec, scenario, local)
            return
        }
        val capturedSummaryGen = ++summaryGeneration
        activeSummaryJob?.cancel()
        activeSummaryJob = scope.launch(Dispatchers.Main) {
            _state.value = _state.value.copy(isGeneratingSummary = true)
            try {
                val prompt = "Summarize this translated meeting transcript cleanly in 3 short sections labeled " +
                    "'Summary:', 'Key Points:', and 'Action Items:' using bullet points:\n$transcriptText"
                var finalOutput = ""
                var cloudError: String? = null
                geminiAiService.streamTextTask(
                    actionName = "Universal Voice Summary",
                    taskKind = AiTaskKind.LONG_FORM_WRITER,
                    prompt = prompt,
                    userContentToInspect = transcriptText,
                    guard = guard
                ).collect { ev ->
                    if (summaryGeneration != capturedSummaryGen) return@collect
                    when (ev) {
                        is AiStreamEvent.Completed -> finalOutput = ev.text
                        is AiStreamEvent.Error -> cloudError = ev.message
                        is AiStreamEvent.Blocked -> cloudError = ev.reason
                        is AiStreamEvent.Partial -> Unit
                    }
                }
                if (summaryGeneration != capturedSummaryGen) return@launch
                if (finalOutput.isNotBlank()) {
                    val parsed = parseSummaryText(finalOutput, segments)
                    archiveEncryptedSession(segments, durationSec, scenario, parsed)
                } else {
                    val errText = cloudError ?: "AI meeting summary could not be generated. Transcript and notes are preserved."
                    _state.value = _state.value.copy(
                        errorMessage = errText,
                        statusMessage = "AI Summary unavailable — transcript preserved."
                    )
                    archiveEncryptedSession(segments, durationSec, scenario, buildLocalSummary(segments, notesBlock))
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                if (summaryGeneration != capturedSummaryGen) return@launch
                val msg = geminiAiService.formatUserFacingAiError(e)
                _state.value = _state.value.copy(
                    errorMessage = "Meeting AI summary failed: $msg",
                    statusMessage = "AI Summary unavailable — transcript preserved."
                )
                archiveEncryptedSession(segments, durationSec, scenario, buildLocalSummary(segments, notesBlock))
            } finally {
                if (summaryGeneration == capturedSummaryGen) {
                    _state.value = _state.value.copy(isGeneratingSummary = false)
                }
            }
        }
    }

    private data class ParsedSummary(
        val summary: String,
        val keyPoints: List<String>,
        val actionItems: List<String>
    )

    private fun buildLocalSummary(
        segments: List<TranscriptSegment>,
        meetingNotes: String = _state.value.meetingNotes.trim()
    ): ParsedSummary {
        val speakers = segments.map { it.speakerLabel }.distinct()
        val notePoints = if (meetingNotes.isNotBlank()) listOf("Notes: ${meetingNotes.take(160)}") else emptyList()
        val keyPoints = (segments.takeLast(3).map { "${it.speakerLabel}: ${it.translatedText.take(90)}" } + notePoints)
        val actionItems = segments
            .filter { s ->
                val l = s.translatedText.lowercase()
                l.contains("tomorrow") || l.contains("will") || l.contains("need") || l.contains("করব") || l.contains("কাল")
            }
            .take(3)
            .map { "${it.speakerLabel}: ${it.translatedText.take(80)}" }
            .ifEmpty { listOf("Review transcript before sharing.") }
        val notesSuffix = if (meetingNotes.isNotBlank()) " Includes saved notes." else ""
        return ParsedSummary(
            summary = "Offline summary: ${segments.size} translated turn(s) across ${speakers.joinToString(", ")}.$notesSuffix",
            keyPoints = keyPoints,
            actionItems = actionItems
        )
    }

    private fun parseSummaryText(raw: String, fallbackSegments: List<TranscriptSegment>): ParsedSummary {
        val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
        var section = "summary"
        val summaryLines = mutableListOf<String>()
        val keyPoints = mutableListOf<String>()
        val actions = mutableListOf<String>()
        for (line in lines) {
            val l = line.lowercase()
            when {
                l.startsWith("summary") -> {
                    section = "summary"
                    line.substringAfter(":", "").trim().takeIf { it.isNotEmpty() }?.let(summaryLines::add)
                }
                l.startsWith("key points") -> section = "keys"
                l.startsWith("action items") -> section = "actions"
                else -> {
                    val cleaned = line.removePrefix("-").removePrefix("•").removePrefix("*").trim()
                    if (cleaned.isNotEmpty()) {
                        when (section) {
                            "keys" -> keyPoints.add(cleaned)
                            "actions" -> actions.add(cleaned)
                            else -> summaryLines.add(cleaned)
                        }
                    }
                }
            }
        }
        val fallback = buildLocalSummary(fallbackSegments)
        return ParsedSummary(
            summary = summaryLines.joinToString(" ").ifBlank { fallback.summary },
            keyPoints = keyPoints.ifEmpty { fallback.keyPoints },
            actionItems = actions.ifEmpty { fallback.actionItems }
        )
    }

    private fun archiveEncryptedSession(
        segments: List<TranscriptSegment>,
        durationSec: Long,
        scenario: UniversalVoiceScenario,
        parsed: ParsedSummary
    ) {
        val retention = currentPrefs.uvHistoryRetention
        val now = System.currentTimeMillis()
        val expiresAt = when (retention) {
            TranslationRetention.DELETE_AFTER_SESSION -> now
            TranslationRetention.NEVER -> null
            else -> now + retention.durationMs
        }
        val languages = segments.flatMap { listOf(it.sourceLangCode, it.targetLangCode) }.distinct()
        val rawTranscript = segments.joinToString("\n") { "${it.speakerLabel}: ${it.originalText} -> ${it.translatedText}" }
        val deleteAfterSession = retention == TranslationRetention.DELETE_AFTER_SESSION
        val encrypted = if (deleteAfterSession) {
            ""
        } else {
            runCatching { KeystoreCryptoEngine.encrypt(rawTranscript) }.getOrDefault("")
        }
        val rawPreview = segments.lastOrNull()?.translatedText?.take(100).orEmpty()
        val safePreview = if (deleteAfterSession) {
            "[Transcript deleted per retention policy]"
        } else {
            val inspected = SensitiveDataDetector.inspect(rawPreview)
            if (inspected.hasSensitiveData) "[Sensitive transcript redacted]" else rawPreview
        }
        val record = UniversalVoiceSessionSummary(
            id = UUID.randomUUID().toString(),
            scenario = scenario,
            durationSec = durationSec,
            languagesUsed = languages,
            encryptedTranscriptPayload = encrypted,
            transcriptPreview = safePreview,
            summary = parsed.summary,
            keyPoints = parsed.keyPoints,
            actionItems = parsed.actionItems,
            retention = retention,
            createdAtMs = now,
            expiresAtMs = expiresAt
        )
        val nextHistory = if (deleteAfterSession) {
            _state.value.savedSessionHistory
        } else {
            (listOf(record) + _state.value.savedSessionHistory).take(20)
        }
        _state.value = _state.value.copy(
            latestSessionSummary = record,
            savedSessionHistory = nextHistory
        )
    }

    fun deleteSessionHistory(id: String? = null) {
        summaryGeneration++
        activeSummaryJob?.cancel()
        activeSummaryJob = null
        _state.value = if (id == null) {
            recentContextTurns.clear()
            _state.value.copy(
                savedSessionHistory = emptyList(),
                latestSessionSummary = null,
                segments = emptyList(),
                isGeneratingSummary = false
            )
        } else {
            _state.value.copy(
                savedSessionHistory = _state.value.savedSessionHistory.filterNot { it.id == id },
                latestSessionSummary = _state.value.latestSessionSummary?.takeUnless { it.id == id },
                isGeneratingSummary = false
            )
        }
        PrivacyAuditLog.record("Universal Voice Delete", AuditRoute.ON_DEVICE_ONLY, "Cleared session record")
    }

    fun clearError() {
        _state.value = _state.value.copy(errorMessage = null)
    }

    fun onHostBackgrounded(isConfigChange: Boolean) {
        isSessionForeground = false
        sessionEpoch++
        translationGeneration++
        autoContinueJob?.cancel()
        autoContinueJob = null
        activeTranslationJob?.cancel()
        activeTranslationJob = null
        if (_state.value.isMicActive || speechTts.isListening()) {
            speechTts.stopListening()
        }
        val preserveMeeting = _state.value.scenario == UniversalVoiceScenario.MEETING &&
            (_state.value.segments.isNotEmpty() || _state.value.meetingNotes.isNotBlank())
        _state.value = _state.value.copy(
            status = if (preserveMeeting) UniversalVoiceStatus.PAUSED else UniversalVoiceStatus.READY,
            isMicActive = false,
            isAutoLoopActive = false,
            isPaused = preserveMeeting,
            isTranslatingChunk = false,
            insertIntoFieldOnNextResult = false,
            statusMessage = when {
                isConfigChange && preserveMeeting -> "Meeting state preserved across rotation."
                preserveMeeting -> "Meeting paused while app is in background (mic stopped)."
                else -> _state.value.statusMessage
            }
        )
    }

    fun onInputSessionFinished() {
        onHostBackgrounded(isConfigChange = false)
        _state.value = _state.value.copy(activeTargetHostEpoch = -1L)
    }

    fun release() {
        isSessionForeground = false
        sessionEpoch++
        translationGeneration++
        summaryGeneration++
        autoContinueJob?.cancel()
        autoContinueJob = null
        activeTranslationJob?.cancel()
        activeSummaryJob?.cancel()
        activeTranslationJob = null
        activeSummaryJob = null
        recentContextTurns.clear()
        _state.value = _state.value.copy(
            status = UniversalVoiceStatus.OFF,
            isMicActive = false,
            isAutoLoopActive = false,
            isPaused = false,
            isSessionActive = false,
            isTranslatingChunk = false,
            isGeneratingSummary = false,
            insertIntoFieldOnNextResult = false
        )
    }
}
