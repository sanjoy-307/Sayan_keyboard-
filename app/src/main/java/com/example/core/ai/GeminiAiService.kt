package com.example.core.ai

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.example.core.security.AuditRoute
import com.example.core.security.PrivacyAuditLog
import com.example.core.security.SensitiveDataDetector
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.ImagePart
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "GeminiAiService"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
private const val SMART_REPLY_PRIMARY_TIMEOUT_MS = 12_000L
private const val DICTATION_REFINE_TIMEOUT_MS = 4_500L
private const val IMAGE_TIMEOUT_MS = 60_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded"
)

data class PrivacyGuardConfig(
    val allowCloudAi: Boolean,
    val incognitoMode: Boolean,
    val autoBlockSensitiveData: Boolean
)

sealed interface AiStreamEvent {
    data class Partial(val accumulated: String, val routeUsed: ModelRoute) : AiStreamEvent
    data class Completed(val text: String, val routeUsed: ModelRoute) : AiStreamEvent
    data class Blocked(val reason: String) : AiStreamEvent
    data class Error(val message: String) : AiStreamEvent
}

data class IntentAndVerificationResult(
    val detectedIntent: String,
    val suggestedTone: String,
    val verificationStatus: String,
    val verificationNotes: String,
    val improvedDraft: String
)

class PrivacyBlockedAiException(message: String) : IllegalStateException(message)

class GeminiAiService(private val context: Context) {

    private fun ensureFirebaseReady(): Boolean {
        val ready = ensureFirebaseInitialized(context)
        if (ready) {
            configureAppCheck(context, null)
        }
        return ready
    }

    private fun createGeneralModel(modelName: String, level: ThinkingLevel): GenerativeModel {
        ensureFirebaseReady()
        return Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            }
        )
    }

    private val hydrogenModel by lazy {
        createGeneralModel("gemini-4-hydrogen", ThinkingLevel.LOW)
    }

    private val flashLiteModel by lazy {
        createGeneralModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL)
    }

    private val structuredSchema = Schema.obj(
        properties = mapOf(
            "detectedIntent" to Schema.string(description = "Primary user intent such as Reply, Inquiry, Apology, Announcement, Request"),
            "suggestedTone" to Schema.string(description = "Best matching tone such as Professional, Friendly, Formal, Concise"),
            "verificationStatus" to Schema.string(description = "VERIFIED, NEEDS_CONTEXT, or CAUTION"),
            "verificationNotes" to Schema.string(description = "Brief self-verification or fact/grammar check note"),
            "improvedDraft" to Schema.string(description = "Polished and verified message draft")
        )
    )

    private fun structuredConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = structuredSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryStructuredModel by lazy {
        ensureFirebaseReady()
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = structuredConfig(ThinkingLevel.LOW)
        )
    }

    private val smartReplySchema = Schema.obj(
        properties = mapOf(
            "detectedLanguage" to Schema.string(description = "Detected language of incoming message: Bangla, English, Banglish, or Mixed"),
            "messageIntent" to Schema.string(description = "Brief intent such as Question, Request, Invitation, Email Follow-up, Greeting, Confirmation"),
            "senderAsk" to Schema.string(description = "Short 1-line summary of what the sender is asking or saying"),
            "recommendedTone" to Schema.string(description = "Recommended reply tone: Formal, Professional, Friendly, Casual, Brief"),
            "replies" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "label" to Schema.string(description = "Short label like Reply 1, Reply 2, Reply 3"),
                        "tone" to Schema.string(description = "Tone label like Professional, Friendly, Short"),
                        "language" to Schema.string(description = "Language used for this reply"),
                        "text" to Schema.string(description = "Actual natural reply text ready to insert and send")
                    )
                ),
                description = "Exactly 3 distinct contextual reply options"
            )
        )
    )

    private fun smartReplyConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = smartReplySchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primarySmartReplyModel by lazy {
        ensureFirebaseReady()
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = smartReplyConfig(ThinkingLevel.MINIMAL)
        )
    }

    private val imageModel by lazy {
        ensureFirebaseReady()
        Firebase.ai.generativeModel(
            modelName = "gemini-nano-banana-2.1",
            generationConfig = generationConfig {
                responseModalities = listOf(ResponseModality.IMAGE)
            }
        )
    }

    val aiRouter: SayanAiRouter by lazy {
        SayanAiRouter(
            providers = SayanAiProviderRegistry.buildDefaultPool(
                hydrogenModelSupplier = { hydrogenModel },
                flashLiteModelSupplier = { flashLiteModel },
                structuredHydrogenSupplier = { primaryStructuredModel },
                smartReplyFlashLiteSupplier = { primarySmartReplyModel },
                firebaseReadySupplier = { ensureFirebaseReady() }
            ),
            isNetworkOnline = { isNetworkOnline() },
            policy = FallbackPolicy(
                maxProvidersPerRequest = 5,
                perProviderTimeoutMs = PRIMARY_TIMEOUT_MS,
                globalDeadlineMs = PRIMARY_TIMEOUT_MS + FALLBACK_TIMEOUT_MS
            )
        )
    }

    fun getProviderPoolReport(): List<ProviderPoolEntry> = aiRouter.getPoolReport()

    @Volatile
    private var imageLaneVerified: Boolean = false

    fun getImageLaneStatus(): ProviderPoolEntry = ProviderPoolEntry(
        id = "gemini-nano-banana-image",
        displayName = "Google Gemini Nano Banana 2.1 (Image Lane)",
        modelId = "gemini-nano-banana-2.1",
        priority = 70,
        configured = true,
        liveVerified = imageLaneVerified,
        status = if (imageLaneVerified) ProviderStatus.ACTIVE else ProviderStatus.LIVE_NOT_TESTED,
        capabilities = setOf(SayanAiCapability.IMAGE_GEN),
        circuitState = CircuitState.CLOSED,
        avgLatencyMs = 0L,
        remainingCooldownMs = 0L
    )

    val providerHealthFlow get() = aiRouter.healthState

    suspend fun probeProviderPool(guard: PrivacyGuardConfig): Result<SayanAiResponse> {
        val (safeText, blockMsg) = checkPrivacyAndNetwork("AI Pool Health Check", "health-check", guard)
        if (blockMsg != null || safeText == null) {
            return Result.failure(PrivacyBlockedAiException(blockMsg ?: "Blocked by privacy policy."))
        }
        return aiRouter.execute(
            SayanAiRequest(
                requestId = "probe-${System.nanoTime()}",
                actionName = "AI Pool Health Check",
                taskKind = AiTaskKind.QUICK_GRAMMAR_FIX,
                requiredCapabilities = setOf(SayanAiCapability.TEXT),
                prompt = "Respond with exactly one word: OK",
                userContentToInspect = "health-check",
                guard = guard,
                timeoutOverrideMs = 10_000L
            )
        )
    }

    private fun requiredCapabilitiesFor(taskKind: AiTaskKind, imagesPresent: Boolean = false): Set<SayanAiCapability> {
        val base = when (taskKind) {
            AiTaskKind.TRANSLATION -> setOf(SayanAiCapability.TRANSLATION)
            AiTaskKind.REPLY_AND_INTENT -> setOf(SayanAiCapability.SMART_REPLY, SayanAiCapability.STRUCTURED_OUTPUT)
            AiTaskKind.MULTIMODAL_VISION_OCR,
            AiTaskKind.DOCUMENT_PDF_QA -> setOf(SayanAiCapability.VISION_OCR)
            AiTaskKind.FACT_VERIFICATION,
            AiTaskKind.AGENT_WORKFLOW,
            AiTaskKind.RAG_SYNTHESIS -> setOf(SayanAiCapability.REASONING, SayanAiCapability.TEXT)
            AiTaskKind.IMAGE_GENERATION -> setOf(SayanAiCapability.IMAGE_GEN)
            else -> setOf(SayanAiCapability.TEXT)
        }
        return if (imagesPresent) base + SayanAiCapability.VISION_OCR else base
    }

    private fun routeForProvider(providerId: String, fallbackRoute: ModelRoute): ModelRoute = when (providerId) {
        "gemini-hydrogen" -> ModelRoute.GEMINI_HYDROGEN
        "gemini-flash-lite" -> ModelRoute.GEMINI_FLASH_LITE
        "on-device-local" -> ModelRoute.ON_DEVICE_FAST
        else -> fallbackRoute
    }

    fun isNetworkOnline(): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Throwable) {
            false
        }
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { it in message }
        }
        return false
    }

    internal fun isTransientErrorForTest(e: Exception): Boolean = isTransientAiFailure(e)

    fun formatUserFacingAiError(e: Throwable): String {
        val raw = e.message.orEmpty()
        val lower = raw.lowercase()
        return when {
            e is TimeoutCancellationException || e is RequestTimeoutException || "timeout" in lower || "deadline exceeded" in lower ->
                "TIMEOUT_ERROR: AI request timed out. Please try again."
            e is QuotaExceededException || Regex("\\b429\\b").containsMatchIn(lower) || "quota" in lower || "rate limit" in lower ->
                "GEMINI_429_QUOTA: AI provider rate limit reached (429). Failing over when backups are available; retry shortly or use offline tools."
            "default firebaseapp is not initialized" in lower || "no default options" in lower ->
                "FIREBASE_NOT_CONFIGURED: Firebase config (app/google-services.json) is missing in this APK build. Rebuild from AI Studio or include app/google-services.json in GitHub."
            "app check" in lower || "appcheck" in lower || "attestation" in lower || Regex("\\b403\\b").containsMatchIn(lower) ->
                "GEMINI_403_APPCHECK: AI blocked by Firebase App Check (403). Sideloaded debug builds must register their App Check debug token in Firebase Console or use an authorized release build."
            Regex("\\b401\\b").containsMatchIn(lower) || "unauthenticated" in lower || "api key" in lower ->
                "GEMINI_401_AUTH: AI authentication failed (401). Verify provider credentials or Firebase AI Logic configuration."
            Regex("\\b404\\b").containsMatchIn(lower) || "not found" in lower || "model" in lower && "unavailable" in lower ->
                "GEMINI_404_MODEL: Selected AI model is currently unavailable (404). Please try again later."
            "unknownhost" in lower || "unable to resolve host" in lower || "network" in lower || "failed to connect" in lower ->
                "NETWORK_ERROR: Network connection failed while reaching AI provider. Check your internet connection."
            raw.isNotBlank() -> raw
            else -> "AI_ERROR: AI generation failed. Please try again."
        }
    }

    internal fun formatAiErrorForTest(e: Throwable): String = formatUserFacingAiError(e)

    internal suspend fun <T> executeFailoverForTest(
        primary: suspend () -> T,
        fallback: suspend () -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { primary() }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary attempt timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) throw e
            Log.w(TAG, "Primary attempt hit transient failure; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { fallback() }
    }

    private fun checkPrivacyAndNetwork(
        action: String,
        rawUserInput: String,
        guard: PrivacyGuardConfig
    ): Pair<String?, String?> {
        if (guard.incognitoMode) {
            PrivacyAuditLog.record(action, AuditRoute.BLOCKED_INCOGNITO, "Incognito mode prevented cloud call")
            return null to "Incognito Mode is active. Cloud AI is paused; using on-device engine only."
        }
        if (!guard.allowCloudAi) {
            PrivacyAuditLog.record(action, AuditRoute.BLOCKED_CLOUD_DISABLED, "User disabled cloud processing")
            return null to "Cloud AI is turned off in Privacy Controls. Enable Cloud AI to use AI providers."
        }
        if (!isNetworkOnline()) {
            PrivacyAuditLog.record(action, AuditRoute.ON_DEVICE_ONLY, "Offline mode — no network")
            return null to "NETWORK_ERROR: Device is offline. Reconnect to use cloud AI."
        }
        val assessment = SensitiveDataDetector.inspect(rawUserInput)
        if (guard.autoBlockSensitiveData && assessment.shouldBlockCloudUpload) {
            PrivacyAuditLog.record(
                action,
                AuditRoute.BLOCKED_SENSITIVE_DATA,
                "Blocked upload: ${assessment.categories.joinToString { it.label }}"
            )
            return null to "Sensitive data detected (${assessment.categories.joinToString { it.label }}). Blocked cloud transmission for your safety."
        }
        val safePromptText = if (guard.autoBlockSensitiveData && assessment.hasSensitiveData) {
            assessment.maskedText
        } else {
            rawUserInput
        }
        return safePromptText to null
    }

    fun streamTextTask(
        actionName: String,
        taskKind: AiTaskKind,
        prompt: String,
        userContentToInspect: String,
        guard: PrivacyGuardConfig
    ): Flow<AiStreamEvent> = flow {
        val (safeContent, blockMsg) = checkPrivacyAndNetwork(actionName, userContentToInspect, guard)
        if (blockMsg != null || safeContent == null) {
            emit(AiStreamEvent.Blocked(blockMsg ?: "Blocked by privacy policy."))
            return@flow
        }

        val safePrompt = if (safeContent != userContentToInspect && userContentToInspect.isNotEmpty() && prompt.contains(userContentToInspect)) {
            prompt.replace(userContentToInspect, safeContent)
        } else if (guard.autoBlockSensitiveData) {
            SensitiveDataDetector.inspect(prompt).maskedText
        } else {
            prompt
        }

        val routing = AiModelRouter.route(taskKind, true, guard.allowCloudAi, guard.incognitoMode)
        val defaultRoute = routing.route
        val request = SayanAiRequest(
            requestId = "txt-${System.nanoTime()}",
            actionName = actionName,
            taskKind = taskKind,
            requiredCapabilities = requiredCapabilitiesFor(taskKind),
            prompt = safePrompt,
            userContentToInspect = safeContent,
            guard = guard
        )
        try {
            val res = aiRouter.execute(request)
            res.fold(
                onSuccess = { resp ->
                    val activeRoute = routeForProvider(resp.providerId, defaultRoute)
                    emit(AiStreamEvent.Partial(resp.text, activeRoute))
                    emit(AiStreamEvent.Completed(resp.text.trim(), activeRoute))
                },
                onFailure = { err ->
                    val msg = err.message ?: formatUserFacingAiError(err)
                    if (err is SayanAiException && err.kind == AiFailureKind.PERMISSION_DENIED) {
                        emit(AiStreamEvent.Blocked(msg))
                    } else {
                        emit(AiStreamEvent.Error(formatUserFacingAiError(err)))
                    }
                }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "$actionName failed", e)
            emit(AiStreamEvent.Error(formatUserFacingAiError(e)))
        }
    }

    suspend fun analyzeIntentAndVerify(
        draft: String,
        ragContext: String,
        guard: PrivacyGuardConfig
    ): Result<IntentAndVerificationResult> {
        val (safeDraft, blockMsg) = checkPrivacyAndNetwork("Intent & Self-Verify", draft, guard)
        if (blockMsg != null || safeDraft == null) {
            return Result.failure(IllegalStateException(blockMsg ?: "Blocked by privacy guard"))
        }

        val safeRagContext = if (ragContext.isNotBlank() && guard.autoBlockSensitiveData) {
            val ragAssessment = SensitiveDataDetector.inspect(ragContext)
            if (ragAssessment.shouldBlockCloudUpload) "" else ragAssessment.maskedText
        } else {
            ragContext
        }

        val prompt = buildString {
            appendLine("Analyze the user's draft message, detect intent and optimal tone, perform self-verification for clarity/factual consistency, and provide an improved draft.")
            if (safeRagContext.isNotBlank()) {
                appendLine("Personal verified context (use only if relevant):")
                appendLine(safeRagContext)
            }
            appendLine("Draft:")
            appendLine(safeDraft)
        }

        return try {
            val response = aiRouter.execute(
                SayanAiRequest(
                    requestId = "verify-${System.nanoTime()}",
                    actionName = "Intent & Self-Verify",
                    taskKind = AiTaskKind.FACT_VERIFICATION,
                    requiredCapabilities = setOf(SayanAiCapability.STRUCTURED_OUTPUT),
                    prompt = prompt,
                    userContentToInspect = safeDraft,
                    expectedJsonMode = true,
                    guard = guard
                )
            ).getOrThrow()
            val obj = JSONObject(extractJsonObjectText(response.text))
            Result.success(
                IntentAndVerificationResult(
                    detectedIntent = obj.optString("detectedIntent", "General"),
                    suggestedTone = obj.optString("suggestedTone", "Natural"),
                    verificationStatus = obj.optString("verificationStatus", "VERIFIED"),
                    verificationNotes = obj.optString("verificationNotes", ""),
                    improvedDraft = obj.optString("improvedDraft", safeDraft)
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Structured intent/verification failed", e)
            Result.failure(IllegalStateException(formatUserFacingAiError(e), e))
        }
    }

    suspend fun generateSmartReplies(
        incomingMessage: String,
        isEmailContext: Boolean,
        languageChoice: ReplyLanguageChoice,
        styleChoice: ReplyStyleChoice,
        emailIntent: EmailQuickIntent?,
        guard: PrivacyGuardConfig,
        keyboardLanguageHint: String = "",
        threadContext: String = ""
    ): Result<SmartReplyResponse> {
        val actionLabel = if (isEmailContext) "Email Smart Reply" else "Smart Reply"
        val combinedToInspect = if (threadContext.isBlank()) incomingMessage else "$threadContext\n$incomingMessage"
        val (safeCombined, blockMsg) = checkPrivacyAndNetwork(actionLabel, combinedToInspect, guard)
        if (blockMsg != null || safeCombined == null) {
            return Result.failure(PrivacyBlockedAiException(blockMsg ?: "Blocked by privacy guard."))
        }
        val safeMessage = if (guard.autoBlockSensitiveData) SensitiveDataDetector.inspect(incomingMessage).maskedText else incomingMessage
        val safeThread = if (threadContext.isNotBlank() && guard.autoBlockSensitiveData) {
            SensitiveDataDetector.inspect(threadContext).maskedText
        } else threadContext

        val targetCode = when (languageChoice) {
            ReplyLanguageChoice.AUTO -> ""
            ReplyLanguageChoice.BANGLA -> "bn"
            ReplyLanguageChoice.ENGLISH -> "en"
            ReplyLanguageChoice.BANGLISH -> "bn-Latn"
            ReplyLanguageChoice.HINDI -> "hi"
            ReplyLanguageChoice.ARABIC -> "ar"
        }

        val prompt = SmartReplyContextDetector.buildPrompt(
            incomingMessage = safeMessage,
            isEmailContext = isEmailContext,
            languageChoice = languageChoice,
            styleChoice = styleChoice,
            emailIntent = emailIntent,
            keyboardLanguageHint = keyboardLanguageHint,
            threadContext = safeThread
        )
        return try {
            val reqCaps = buildSet {
                add(SayanAiCapability.SMART_REPLY)
                add(SayanAiCapability.STRUCTURED_OUTPUT)
                if (isEmailContext) add(SayanAiCapability.EMAIL_REPLY)
            }
            val response = aiRouter.execute(
                SayanAiRequest(
                    requestId = "reply-${System.nanoTime()}",
                    actionName = actionLabel,
                    taskKind = AiTaskKind.REPLY_AND_INTENT,
                    requiredCapabilities = reqCaps,
                    prompt = prompt,
                    userContentToInspect = safeCombined,
                    expectedJsonMode = true,
                    languageHint = keyboardLanguageHint,
                    targetLanguageCode = targetCode,
                    guard = guard,
                    timeoutOverrideMs = SMART_REPLY_PRIMARY_TIMEOUT_MS
                )
            ).getOrThrow()
            parseSmartReplyJson(extractJsonObjectText(response.text))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "$actionLabel failed", e)
            Result.failure(IllegalStateException(formatUserFacingAiError(e), e))
        }
    }

    /**
     * Reconstructs the speaker's single most likely intended utterance from real Android
     * SpeechRecognizer N-best candidates while strictly preserving meaning.
     * Uses gemini-3.5-flash-lite (MINIMAL thinking) with a tight timeout and returns null
     * on privacy block, offline, timeout, or any error so callers fall back immediately to
     * the real locally cleaned SpeechRecognizer transcript.
     */
    suspend fun refineDictationTranscript(
        candidates: List<String>,
        targetLanguageLabel: String,
        targetScriptRule: String,
        recentContextBeforeCursor: String,
        guard: PrivacyGuardConfig
    ): String? {
        val uniqueCandidates = candidates.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(5)
        if (uniqueCandidates.isEmpty()) return null
        val joinedToInspect = uniqueCandidates.joinToString("\n")
        val (safeJoined, blockMsg) = checkPrivacyAndNetwork("Voice Dictation Refine", joinedToInspect, guard)
        if (blockMsg != null || safeJoined == null) return null

        val safeContext = if (recentContextBeforeCursor.isNotBlank() && guard.autoBlockSensitiveData) {
            val ctxAssess = SensitiveDataDetector.inspect(recentContextBeforeCursor.takeLast(120))
            if (ctxAssess.shouldBlockCloudUpload) "" else ctxAssess.maskedText
        } else {
            recentContextBeforeCursor.takeLast(120)
        }

        val prompt = buildString {
            appendLine("You clean real voice recognition transcripts for a mobile keyboard.")
            appendLine("Select or reconstruct the single most likely text the speaker actually intended from the speech recognizer candidates below.")
            appendLine("Rules:")
            appendLine("- Target mode/language: $targetLanguageLabel ($targetScriptRule)")
            appendLine("- Remove only pure hesitation fillers (um, uh, erm, ইয়ে), accidental false starts, or stuttered repeats.")
            appendLine("- Preserve meaningful emphasis, names, numbers, mixed-language words, and the speaker's exact original meaning.")
            appendLine("- Do NOT add new facts, do NOT answer questions, do NOT summarize, do NOT rewrite tone, and do NOT invent content.")
            appendLine("- Output ONLY the final cleaned text to insert (no quotes, no explanation).")
            if (safeContext.isNotBlank()) {
                appendLine("Recent text before cursor (for context only, do not repeat it): $safeContext")
            }
            appendLine("Speech recognizer candidates (ranked best-first):")
            safeJoined.lines().forEachIndexed { idx, line ->
                appendLine("${idx + 1}. $line")
            }
        }

        return try {
            val response = aiRouter.execute(
                SayanAiRequest(
                    requestId = "dictate-${System.nanoTime()}",
                    actionName = "Voice Dictation Refine",
                    taskKind = AiTaskKind.QUICK_GRAMMAR_FIX,
                    requiredCapabilities = setOf(SayanAiCapability.TEXT),
                    prompt = prompt,
                    userContentToInspect = safeJoined,
                    guard = guard,
                    timeoutOverrideMs = DICTATION_REFINE_TIMEOUT_MS
                )
            ).getOrNull()
            response?.text?.trim()?.trim('"', '“', '”')?.takeIf { it.isNotBlank() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Dictation refine skipped; using raw STT transcript", e)
            null
        }
    }

    suspend fun analyzeMultimodal(
        instruction: String,
        images: List<Bitmap>,
        extractedDocText: String,
        guard: PrivacyGuardConfig
    ): Result<String> {
        val textToInspect = if (extractedDocText.isBlank()) {
            instruction
        } else {
            "$instruction\n$extractedDocText"
        }
        val (safeInspected, blockMsg) = checkPrivacyAndNetwork("Multimodal Vision/Doc", textToInspect, guard)
        if (blockMsg != null || safeInspected == null) {
            return Result.failure(IllegalStateException(blockMsg ?: "Blocked by privacy guard"))
        }
        val safeInstruction = if (guard.autoBlockSensitiveData) {
            SensitiveDataDetector.inspect(instruction).maskedText
        } else {
            instruction
        }

        return try {
            val response = aiRouter.execute(
                SayanAiRequest(
                    requestId = "mm-${System.nanoTime()}",
                    actionName = "Multimodal Vision/Doc",
                    taskKind = AiTaskKind.MULTIMODAL_VISION_OCR,
                    requiredCapabilities = setOf(SayanAiCapability.VISION_OCR),
                    prompt = safeInstruction,
                    userContentToInspect = textToInspect,
                    images = images.take(4),
                    guard = guard
                )
            ).getOrThrow()
            if (response.text.isBlank()) Result.failure(IllegalStateException("Empty multimodal response"))
            else Result.success(response.text.trim())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Multimodal analysis failed", e)
            Result.failure(IllegalStateException(formatUserFacingAiError(e), e))
        }
    }

    suspend fun generateOrEditImage(
        promptText: String,
        sourceBitmap: Bitmap?,
        guard: PrivacyGuardConfig
    ): Result<Bitmap> {
        val (safePrompt, blockMsg) = checkPrivacyAndNetwork("Nano Banana Image Gen", promptText, guard)
        if (blockMsg != null || safePrompt == null) {
            return Result.failure(IllegalStateException(blockMsg ?: "Blocked by privacy guard"))
        }

        PrivacyAuditLog.record("Nano Banana Image Gen", AuditRoute.CLOUD_GEMINI_APPROVED, "Model: gemini-nano-banana-2.1")

        return try {
            val bitmap = withTimeout(IMAGE_TIMEOUT_MS) {
                val response = if (sourceBitmap != null) {
                    imageModel.generateContent(
                        content {
                            image(sourceBitmap)
                            text(safePrompt)
                        }
                    )
                } else {
                    imageModel.generateContent(safePrompt)
                }
                response.candidates.firstOrNull()
                    ?.content?.parts?.filterIsInstance<ImagePart>()
                    ?.firstOrNull()?.image
            }
            if (bitmap != null) {
                imageLaneVerified = true
                Result.success(bitmap)
            } else {
                Result.failure(IllegalStateException("No image was returned by AI Image Generation."))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Image generation failed", e)
            Result.failure(IllegalStateException(formatUserFacingAiError(e), e))
        }
    }
}
