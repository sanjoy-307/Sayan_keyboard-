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

class GeminiAiService(private val context: Context) {

    private fun createGeneralModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            }
        )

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
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = structuredConfig(ThinkingLevel.LOW)
        )
    }

    private val fallbackStructuredModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = structuredConfig(ThinkingLevel.MINIMAL)
        )
    }

    private val imageModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-nano-banana-2.1",
            generationConfig = generationConfig {
                responseModalities = listOf(ResponseModality.IMAGE)
            }
        )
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
                "AI request timed out. Please try again."
            e is QuotaExceededException || Regex("\\b429\\b").containsMatchIn(lower) || "quota" in lower || "rate limit" in lower ->
                "Gemini rate limit reached (429). Please retry shortly or use offline tools."
            "app check" in lower || "appcheck" in lower || "attestation" in lower || Regex("\\b403\\b").containsMatchIn(lower) ->
                "AI blocked by Firebase App Check (403). Sideloaded debug builds must register their App Check debug token in Firebase Console or use an authorized release build."
            Regex("\\b401\\b").containsMatchIn(lower) || "unauthenticated" in lower || "api key" in lower ->
                "AI authentication failed (401). Verify Firebase AI Logic configuration."
            Regex("\\b404\\b").containsMatchIn(lower) || "not found" in lower || "model" in lower && "unavailable" in lower ->
                "Selected Gemini model is currently unavailable (404). Please try again later."
            "unknownhost" in lower || "unable to resolve host" in lower || "network" in lower || "failed to connect" in lower ->
                "Network connection failed while reaching Gemini AI. Check your internet connection."
            raw.isNotBlank() -> raw
            else -> "AI generation failed. Please try again."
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

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        primaryRoute: ModelRoute,
        fallback: GenerativeModel,
        fallbackRoute: ModelRoute,
        block: suspend (GenerativeModel, ModelRoute) -> T
    ): T = executeFailoverForTest(
        primary = { block(primary, primaryRoute) },
        fallback = { block(fallback, fallbackRoute) }
    )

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
            return null to "Cloud AI is turned off in Privacy Controls. Enable Cloud AI to use Gemini."
        }
        if (!isNetworkOnline()) {
            PrivacyAuditLog.record(action, AuditRoute.ON_DEVICE_ONLY, "Offline mode — no network")
            return null to "Device is offline. Switch to on-device tools or reconnect for Gemini AI."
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

        val routing = AiModelRouter.route(taskKind, true, guard.allowCloudAi, guard.incognitoMode)
        val useFlashLitePrimary = routing.route == ModelRoute.GEMINI_FLASH_LITE
        val primary = if (useFlashLitePrimary) flashLiteModel else hydrogenModel
        val primaryRoute = if (useFlashLitePrimary) ModelRoute.GEMINI_FLASH_LITE else ModelRoute.GEMINI_HYDROGEN
        val fallback = if (useFlashLitePrimary) hydrogenModel else flashLiteModel
        val fallbackRoute = if (useFlashLitePrimary) ModelRoute.GEMINI_HYDROGEN else ModelRoute.GEMINI_FLASH_LITE

        // Ensure PII masked in safeContent is actually applied inside the outbound prompt
        val safePrompt = if (safeContent != userContentToInspect && userContentToInspect.isNotEmpty() && prompt.contains(userContentToInspect)) {
            prompt.replace(userContentToInspect, safeContent)
        } else if (guard.autoBlockSensitiveData) {
            SensitiveDataDetector.inspect(prompt).maskedText
        } else {
            prompt
        }

        PrivacyAuditLog.record(actionName, AuditRoute.CLOUD_GEMINI_APPROVED, "Routed via ${primaryRoute.modelId}")

        try {
            val result = runWithFallback(primary, primaryRoute, fallback, fallbackRoute) { model, activeRoute ->
                val sb = StringBuilder()
                model.generateContentStream(safePrompt).collect { chunk ->
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        sb.append(delta)
                        emit(AiStreamEvent.Partial(sb.toString(), activeRoute))
                    }
                }
                sb.toString() to activeRoute
            }
            if (result.first.isBlank()) {
                emit(AiStreamEvent.Error("Gemini returned an empty response."))
            } else {
                emit(AiStreamEvent.Completed(result.first.trim(), result.second))
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "$actionName timed out", e)
            emit(AiStreamEvent.Error("AI request timed out. Please try again."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: QuotaExceededException) {
            Log.e(TAG, "$actionName hit rate limit", e)
            emit(AiStreamEvent.Error("Gemini rate limit reached (429). Please retry shortly or use offline tools."))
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

        PrivacyAuditLog.record("Intent & Self-Verify", AuditRoute.CLOUD_GEMINI_APPROVED, "Structured JSON schema via gemini-4-hydrogen")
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
            val jsonStr = runWithFallback(
                primary = primaryStructuredModel,
                primaryRoute = ModelRoute.GEMINI_HYDROGEN,
                fallback = fallbackStructuredModel,
                fallbackRoute = ModelRoute.GEMINI_FLASH_LITE
            ) { model, _ ->
                val sb = StringBuilder()
                model.generateContentStream(prompt).collect { chunk ->
                    sb.append(chunk.text.orEmpty())
                }
                sb.toString()
            }
            val obj = JSONObject(jsonStr)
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

    suspend fun analyzeMultimodal(
        instruction: String,
        images: List<Bitmap>,
        extractedDocText: String,
        guard: PrivacyGuardConfig
    ): Result<String> {
        val textToInspect = if (extractedDocText.isBlank() || instruction.contains(extractedDocText.take(80))) {
            instruction
        } else {
            "$instruction\n$extractedDocText"
        }
        val (safeInstruction, blockMsg) = checkPrivacyAndNetwork("Multimodal Vision/Doc", textToInspect, guard)
        if (blockMsg != null || safeInstruction == null) {
            return Result.failure(IllegalStateException(blockMsg ?: "Blocked by privacy guard"))
        }

        PrivacyAuditLog.record("Multimodal Vision/Doc", AuditRoute.CLOUD_GEMINI_APPROVED, "Multimodal call (${images.size} images)")

        return try {
            val promptContent = content {
                text(safeInstruction)
                images.take(4).forEach { bmp -> image(bmp) }
            }
            val text = runWithFallback(
                primary = hydrogenModel,
                primaryRoute = ModelRoute.GEMINI_HYDROGEN,
                fallback = flashLiteModel,
                fallbackRoute = ModelRoute.GEMINI_FLASH_LITE
            ) { model, _ ->
                val sb = StringBuilder()
                model.generateContentStream(promptContent).collect { chunk ->
                    sb.append(chunk.text.orEmpty())
                }
                sb.toString()
            }
            if (text.isBlank()) Result.failure(IllegalStateException("Empty multimodal response"))
            else Result.success(text.trim())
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
            if (bitmap != null) Result.success(bitmap)
            else Result.failure(IllegalStateException("No image was returned by Nano Banana 2.1."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Image generation failed", e)
            Result.failure(IllegalStateException(formatUserFacingAiError(e), e))
        }
    }
}
