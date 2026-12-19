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
        _state.value = current.copy(
            mode = prefs.universalVoiceMode,
            preferredLanguageCode = prefs.uvPreferredLanguageCode,
            otherLanguageCode = prefs.uvOtherLanguageCode,
            autoDetectLanguage = prefs.uvAutoDetectLanguage,
            twoWayEnabled = prefs.uvTwoWayEnabled,
            subtitleEnabled = prefs.uvSubtitleEnabled,
            savedSessionHistory = prunedHistory
        )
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
        _state.value = _state.value.copy(
            scenario = scenario,
            capability = capability,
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
        val speakerLabel = if (direction == ConversationDirection.USER_TO_OTHER) {
            "You"
        } else {
            "Speaker $speakerRotationIndex"
        }
        _state.value = _state.value.copy(
            activeDirection = direction,
            activeSpeakerLabel = speakerLabel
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
        val recognitionTag = when {
            current.activeDirection == ConversationDirection.USER_TO_OTHER ->
                current.preferredLanguage.bcp47Tag
            current.otherLanguageCode != "auto" ->
                current.otherLanguage.bcp47Tag
            else -> current.preferredLanguage.bcp47Tag
        }

        val startedAt = if (current.sessionStartedAtMs == 0L) System.currentTimeMillis() else current.sessionStartedAtMs
        PrivacyAuditLog.record(
            action = "Universal Voice Session",
            route = if (currentPrefs.isCloudAiPermitted()) AuditRoute.CLOUD_GEMINI_APPROVED else AuditRoute.ON_DEVICE_ONLY,
            detail = "Explicit mic session (${current.scenario.name}, mode=${current.mode.name}, cont=$isAutoContinuation)"
        )
        speechTts.startListening(recognitionTag)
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
        _state.value = current.copy(
            status = UniversalVoiceStatus.TRANSLATING,
            capability = cap,
            isMicActive = true,
            isPaused = false,
            isSessionActive = true,
            isAutoLoopActive = enableAutoLoop,
            consecutiveEmptyRetries = if (isAutoContinuation) current.consecutiveEmptyRetries else 0,
            insertIntoFieldOnNextResult = insertIntoField,
            activeTargetHostEpoch = hostEpoch,
            sessionStartedAtMs = startedAt,
            statusMessage = "Listening (${recognitionTag})...",
            errorMessage = null
        )
        return true
    }

    fun pauseSession() {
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

    fun clearTranscript() {
        recentContextTurns.clear()
        _state.value = _state.value.copy(
            lastOriginalText = "",
            lastTranslatedText = "",
            segments = emptyList(),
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
            errorCode == android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT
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
            scheduleAutoContinuation(delayMs = 500L)
        } else {
            stopSession(
                generateSummaryIfMeeting = false,
                errorReason = message
            )
        }
    }

    private fun scheduleAutoContinuation(delayMs: Long) {
        autoContinueJob?.cancel()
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

        val shouldClearSegments = currentPrefs.uvHistoryRetention == TranslationRetention.DELETE_AFTER_SESSION && !shouldSummarize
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

    fun turnOffCompletely() {
        stopSession(generateSummaryIfMeeting = false)
        recentContextTurns.clear()
        _state.value = _state.value.copy(
            status = UniversalVoiceStatus.OFF,
            lastOriginalText = "",
            lastTranslatedText = "",
            segments = emptyList(),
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
        if (isPasswordProtected) {
            _state.value = _state.value.copy(
                isTranslatingChunk = false,
                errorMessage = "Blocked: Cannot translate inside a password field."
            )
            return
        }
        val current = _state.value
        val detectedSource = if (current.autoDetectLanguage) {
            UniversalVoiceLanguages.resolveDetectedLanguage(text)
        } else {
            if (current.activeDirection == ConversationDirection.USER_TO_OTHER) current.preferredLanguage else current.otherLanguage
        }

        val targetLang = if (current.twoWayEnabled) {
            when {
                current.activeDirection == ConversationDirection.USER_TO_OTHER && current.otherLanguageCode != "auto" ->
                    current.otherLanguage
                detectedSource.code == current.preferredLanguageCode && current.otherLanguageCode != "auto" ->
                    current.otherLanguage
                else -> current.preferredLanguage
            }
        } else {
            current.preferredLanguage
        }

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

        activeTranslationJob?.cancel()
        _state.value = current.copy(
            status = UniversalVoiceStatus.TRANSLATING,
            detectedSourceLangCode = detectedSource.code,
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
                _state.value = _state.value.copy(
                    isTranslatingChunk = false,
                    status = UniversalVoiceStatus.READY,
                    errorMessage = e.localizedMessage ?: "Translation failed."
                )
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
        onInsertReady: ((String, Long) -> Unit)?
    ) {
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

        val movieAllowsVoice = _state.value.scenario != UniversalVoiceScenario.MOVIE_VIDEO ||
            currentPrefs.uvMovieOutputMode == MovieOutputMode.TRANSLATED_VOICE ||
            currentPrefs.uvMovieOutputMode == MovieOutputMode.ORIGINAL_PLUS_TRANSLATION

        if (speakResult && movieAllowsVoice && maskedTrans.isNotBlank() && !currentPrefs.incognitoMode) {
            val profile = currentPrefs.uvVoiceProfile
            val speed = (currentPrefs.uvVoiceSpeed * profile.rateMultiplier).coerceIn(0.6f, 2.0f)
            speechTts.speak(
                text = maskedTrans,
                localeTag = targetLang.bcp47Tag,
                pitch = profile.pitchMultiplier,
                speechRate = speed
            )
        }

        if (insertIntoField && translated.isNotBlank() && onInsertReady != null) {
            onInsertReady(translated, capturedEpoch)
        }

        if (_state.value.mode == UniversalVoiceMode.AUTO &&
            _state.value.isAutoLoopActive &&
            !_state.value.isPaused &&
            isSessionForeground &&
            !speechTts.isStoppedByUser()
        ) {
            scheduleAutoContinuation(delayMs = 450L)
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
        val transcriptText = segments.joinToString("\n") {
            "${it.speakerLabel} (${it.sourceLangCode}->${it.targetLangCode}): ${it.translatedText}"
        }
        val guard = PrivacyGuardConfig(
            allowCloudAi = currentPrefs.isCloudAiPermitted(),
            incognitoMode = currentPrefs.incognitoMode,
            autoBlockSensitiveData = currentPrefs.autoBlockSensitiveData
        )
        if (!guard.allowCloudAi || guard.incognitoMode) {
            val local = buildLocalSummary(segments)
            archiveEncryptedSession(segments, durationSec, scenario, local)
            return
        }
        activeSummaryJob?.cancel()
        activeSummaryJob = scope.launch(Dispatchers.Main) {
            _state.value = _state.value.copy(isGeneratingSummary = true)
            try {
                val prompt = "Summarize this translated meeting transcript cleanly in 3 short sections labeled " +
                    "'Summary:', 'Key Points:', and 'Action Items:' using bullet points:\n$transcriptText"
                var finalOutput = ""
                geminiAiService.streamTextTask(
                    actionName = "Universal Voice Summary",
                    taskKind = AiTaskKind.LONG_FORM_WRITER,
                    prompt = prompt,
                    userContentToInspect = transcriptText,
                    guard = guard
                ).collect { ev ->
                    if (ev is AiStreamEvent.Completed) finalOutput = ev.text
                }
                val parsed = if (finalOutput.isNotBlank()) parseSummaryText(finalOutput, segments) else buildLocalSummary(segments)
                archiveEncryptedSession(segments, durationSec, scenario, parsed)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                archiveEncryptedSession(segments, durationSec, scenario, buildLocalSummary(segments))
            } finally {
                _state.value = _state.value.copy(isGeneratingSummary = false)
            }
        }
    }

    private data class ParsedSummary(
        val summary: String,
        val keyPoints: List<String>,
        val actionItems: List<String>
    )

    private fun buildLocalSummary(segments: List<TranscriptSegment>): ParsedSummary {
        val speakers = segments.map { it.speakerLabel }.distinct()
        val keyPoints = segments.takeLast(3).map { "${it.speakerLabel}: ${it.translatedText.take(90)}" }
        val actionItems = segments
            .filter { s ->
                val l = s.translatedText.lowercase()
                l.contains("tomorrow") || l.contains("will") || l.contains("need") || l.contains("করব") || l.contains("কাল")
            }
            .take(3)
            .map { "${it.speakerLabel}: ${it.translatedText.take(80)}" }
            .ifEmpty { listOf("Review transcript before sharing.") }
        return ParsedSummary(
            summary = "Offline summary: ${segments.size} translated turn(s) across ${speakers.joinToString(", ")}.",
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
        val encrypted = runCatching { KeystoreCryptoEngine.encrypt(rawTranscript) }.getOrDefault("")
        val record = UniversalVoiceSessionSummary(
            id = UUID.randomUUID().toString(),
            scenario = scenario,
            durationSec = durationSec,
            languagesUsed = languages,
            encryptedTranscriptPayload = encrypted,
            transcriptPreview = segments.lastOrNull()?.translatedText?.take(100).orEmpty(),
            summary = parsed.summary,
            keyPoints = parsed.keyPoints,
            actionItems = parsed.actionItems,
            retention = retention,
            createdAtMs = now,
            expiresAtMs = expiresAt
        )
        val nextHistory = if (retention == TranslationRetention.DELETE_AFTER_SESSION) {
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

    fun onInputSessionFinished() {
        isSessionForeground = false
        autoContinueJob?.cancel()
        autoContinueJob = null
        activeTranslationJob?.cancel()
        activeTranslationJob = null
        if (_state.value.isMicActive || speechTts.isListening()) {
            speechTts.stopListening()
        }
        val preserveMeeting = _state.value.scenario == UniversalVoiceScenario.MEETING && _state.value.segments.isNotEmpty()
        _state.value = _state.value.copy(
            status = if (preserveMeeting) UniversalVoiceStatus.PAUSED else UniversalVoiceStatus.READY,
            isMicActive = false,
            isAutoLoopActive = false,
            isPaused = preserveMeeting,
            isTranslatingChunk = false,
            insertIntoFieldOnNextResult = false,
            activeTargetHostEpoch = -1L,
            statusMessage = if (preserveMeeting) "Meeting paused while keyboard closed." else _state.value.statusMessage
        )
    }

    fun release() {
        isSessionForeground = false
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
            insertIntoFieldOnNextResult = false
        )
    }
}
