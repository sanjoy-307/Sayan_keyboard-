package com.example.core.ai

import com.example.BuildConfig
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.content
import kotlinx.coroutines.CancellationException

private fun classifyFirebaseFailure(error: Throwable): AiFailureKind {
    if (error is SayanAiException) return error.kind
    if (error is RequestTimeoutException) return AiFailureKind.TIMEOUT
    if (error is QuotaExceededException) return AiFailureKind.RATE_LIMITED
    if (error is ServerException) {
        val msg = error.message.orEmpty().lowercase()
        return when {
            msg.contains("app check") || msg.contains("appcheck") || msg.contains("403") || msg.contains("401") ->
                AiFailureKind.INVALID_CREDENTIALS
            msg.contains("429") || msg.contains("quota") || msg.contains("rate") ->
                AiFailureKind.RATE_LIMITED
            msg.contains("400") || msg.contains("404") ->
                AiFailureKind.MALFORMED_REQUEST
            else -> AiFailureKind.SERVER_UNAVAILABLE
        }
    }
    val rawMsg = error.message.orEmpty().lowercase()
    if (rawMsg.contains("default firebaseapp is not initialized") || rawMsg.contains("no default options")) {
        return AiFailureKind.INVALID_CREDENTIALS
    }
    return classifyThrowableFailure(error)
}

/**
 * Adapter wrapping existing keyless Firebase AI Logic Gemini models inside the
 * provider-neutral SayanAiProvider contract.
 */
class FirebaseGeminiProvider(
    override val id: String,
    override val displayName: String,
    override val modelId: String,
    override val priority: Int,
    override val capabilities: Set<SayanAiCapability>,
    override val supportedLanguages: Set<String> = SayanAiProviderRegistry.CORE_SUPPORTED_LANGUAGES,
    override val costTier: CostTier = CostTier.MEDIUM,
    private val textModelSupplier: () -> GenerativeModel,
    private val structuredModelSupplier: (() -> GenerativeModel)? = null,
    private val firebaseReadySupplier: () -> Boolean = { true }
) : SayanAiProvider {

    override fun isAuthorized(): Boolean = true
    override fun isConfigured(): Boolean = firebaseReadySupplier()
    override fun isLiveVerified(): Boolean = false

    override fun classifyFailure(error: Throwable): AiFailureKind = classifyFirebaseFailure(error)

    override suspend fun execute(request: SayanAiRequest): Result<String> {
        if (!firebaseReadySupplier()) {
            return Result.failure(
                SayanAiException(
                    AiFailureKind.INVALID_CREDENTIALS,
                    "FIREBASE_NOT_CONFIGURED: FirebaseApp is not initialized in this process. Ensure app/google-services.json is configured and rebuild."
                )
            )
        }
        return try {
            val useStructured = request.expectedJsonMode && structuredModelSupplier != null
            val model = if (useStructured) structuredModelSupplier.invoke() else textModelSupplier()
            val fullPrompt = if (request.systemInstruction.isNotBlank()) {
                "${request.systemInstruction}\n\n${request.prompt}"
            } else {
                request.prompt
            }
            val sb = StringBuilder()
            if (request.images.isNotEmpty()) {
                val promptContent = content {
                    text(fullPrompt)
                    request.images.take(4).forEach { bmp -> image(bmp) }
                }
                model.generateContentStream(promptContent).collect { chunk ->
                    sb.append(chunk.text.orEmpty())
                }
            } else {
                model.generateContentStream(fullPrompt).collect { chunk ->
                    sb.append(chunk.text.orEmpty())
                }
            }
            val out = sb.toString().trim()
            if (out.isBlank()) {
                Result.failure(SayanAiException(AiFailureKind.TRANSIENT_ERROR, "$displayName returned an empty response."))
            } else {
                Result.success(out)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(SayanAiException(classifyFirebaseFailure(t), t.message ?: "$displayName error", t))
        }
    }
}

/**
 * Authorized descriptor enabling future providers/models to register cleanly
 * through adapter/configuration without rewriting Sayan Keyboard.
 * Unknown, unverified, or non-HTTPS/private endpoints are strictly rejected.
 */
data class AuthorizedProviderDescriptor(
    val id: String,
    val displayName: String,
    val modelId: String,
    val priority: Int,
    val endpointUrl: String,
    val capabilities: Set<SayanAiCapability>,
    val supportedLanguages: Set<String> = SayanAiProviderRegistry.CORE_SUPPORTED_LANGUAGES,
    val costTier: CostTier = CostTier.MEDIUM,
    val verifiedByAdmin: Boolean
)

internal fun extractJsonObjectText(raw: String): String {
    val trimmed = raw.trim()
    val fenceMatch = Regex("""```(?:json)?\s*([\s\S]*?)```""", RegexOption.IGNORE_CASE).find(trimmed)
    val candidate = fenceMatch?.groupValues?.get(1)?.trim() ?: trimmed
    val start = candidate.indexOf('{')
    val end = candidate.lastIndexOf('}')
    return if (start >= 0 && end > start) candidate.substring(start, end + 1) else candidate
}

object SayanAiProviderRegistry {
    val CORE_SUPPORTED_LANGUAGES: Set<String> = setOf(
        "bn", "bn-Latn", "en", "hi", "ar", "ja", "zh", "es", "fr", "de", "ko", "ru"
    )

    fun validateAuthorizedDescriptor(descriptor: AuthorizedProviderDescriptor): Result<AuthorizedProviderDescriptor> {
        if (!descriptor.verifiedByAdmin) {
            return Result.failure(IllegalArgumentException("Provider '${descriptor.id}' is not verified/authorized."))
        }
        if (descriptor.id.isBlank() || !descriptor.id.matches(Regex("""[a-z0-9][a-z0-9._-]{1,48}"""))) {
            return Result.failure(IllegalArgumentException("Invalid provider ID '${descriptor.id}'."))
        }
        if (descriptor.displayName.isBlank() || descriptor.modelId.isBlank()) {
            return Result.failure(IllegalArgumentException("Provider display name and modelId are required."))
        }
        if (descriptor.capabilities.isEmpty()) {
            return Result.failure(IllegalArgumentException("Provider must declare at least one capability."))
        }
        if (!ProviderCredentialGuard.isSafeHttpsEndpoint(descriptor.endpointUrl)) {
            return Result.failure(IllegalArgumentException("Provider endpoint must be a public HTTPS URL."))
        }
        return Result.success(descriptor)
    }

    fun registerAuthorizedProvider(
        descriptor: AuthorizedProviderDescriptor,
        apiKeySupplier: () -> String
    ): Result<SayanAiProvider> = validateAuthorizedDescriptor(descriptor).map { safe ->
        OpenAiCompatibleProvider(
            id = safe.id,
            displayName = safe.displayName,
            modelId = safe.modelId,
            priority = safe.priority,
            capabilities = safe.capabilities,
            supportedLanguages = safe.supportedLanguages,
            costTier = safe.costTier,
            endpointUrl = safe.endpointUrl,
            apiKeySupplier = apiKeySupplier,
            authorizedFlag = true
        )
    }

    fun buildDefaultPool(
        hydrogenModelSupplier: () -> GenerativeModel,
        flashLiteModelSupplier: () -> GenerativeModel,
        structuredHydrogenSupplier: () -> GenerativeModel,
        smartReplyFlashLiteSupplier: () -> GenerativeModel,
        extraAuthorizedProviders: List<SayanAiProvider> = emptyList(),
        firebaseReadySupplier: () -> Boolean = { true }
    ): List<SayanAiProvider> {
        val geminiFullCaps = setOf(
            SayanAiCapability.TEXT,
            SayanAiCapability.TRANSLATION,
            SayanAiCapability.SMART_REPLY,
            SayanAiCapability.EMAIL_REPLY,
            SayanAiCapability.VISION_OCR,
            SayanAiCapability.AUDIO,
            SayanAiCapability.REASONING,
            SayanAiCapability.CODING,
            SayanAiCapability.STRUCTURED_OUTPUT,
            SayanAiCapability.TOOL_CALLING,
            SayanAiCapability.STREAMING
        )
        val textOnlyCaps = setOf(
            SayanAiCapability.TEXT,
            SayanAiCapability.TRANSLATION,
            SayanAiCapability.SMART_REPLY,
            SayanAiCapability.EMAIL_REPLY,
            SayanAiCapability.STRUCTURED_OUTPUT,
            SayanAiCapability.TOOL_CALLING
        )

        val builtIn = listOf(
            FirebaseGeminiProvider(
                id = "gemini-hydrogen",
                displayName = "Google Gemini 4 Hydrogen",
                modelId = "gemini-4-hydrogen",
                priority = 10,
                capabilities = geminiFullCaps,
                supportedLanguages = CORE_SUPPORTED_LANGUAGES,
                costTier = CostTier.MEDIUM,
                textModelSupplier = hydrogenModelSupplier,
                structuredModelSupplier = structuredHydrogenSupplier,
                firebaseReadySupplier = firebaseReadySupplier
            ),
            FirebaseGeminiProvider(
                id = "gemini-flash-lite",
                displayName = "Google Gemini 3.5 Flash-Lite",
                modelId = "gemini-3.5-flash-lite",
                priority = 20,
                capabilities = geminiFullCaps,
                supportedLanguages = CORE_SUPPORTED_LANGUAGES,
                costTier = CostTier.LOW,
                textModelSupplier = flashLiteModelSupplier,
                structuredModelSupplier = smartReplyFlashLiteSupplier,
                firebaseReadySupplier = firebaseReadySupplier
            ),
            OpenAiCompatibleProvider(
                id = "openai",
                displayName = "OpenAI",
                modelId = "gpt-4o-mini",
                priority = 30,
                capabilities = textOnlyCaps + setOf(SayanAiCapability.VISION_OCR, SayanAiCapability.REASONING, SayanAiCapability.CODING),
                supportedLanguages = CORE_SUPPORTED_LANGUAGES,
                costTier = CostTier.MEDIUM,
                endpointUrl = "https://api.openai.com/v1/chat/completions",
                apiKeySupplier = { BuildConfig.OPENAI_API_KEY }
            ),
            AnthropicClaudeProvider(
                id = "anthropic-claude",
                displayName = "Anthropic Claude",
                modelId = "claude-3-5-sonnet-latest",
                priority = 40,
                supportedLanguages = CORE_SUPPORTED_LANGUAGES,
                costTier = CostTier.HIGH,
                apiKeySupplier = { BuildConfig.ANTHROPIC_API_KEY }
            ),
            OpenAiCompatibleProvider(
                id = "xai-grok",
                displayName = "xAI Grok",
                modelId = "grok-2-latest",
                priority = 50,
                capabilities = textOnlyCaps + setOf(SayanAiCapability.REASONING, SayanAiCapability.CODING),
                supportedLanguages = CORE_SUPPORTED_LANGUAGES,
                costTier = CostTier.MEDIUM,
                endpointUrl = "https://api.x.ai/v1/chat/completions",
                apiKeySupplier = { BuildConfig.XAI_API_KEY }
            ),
            OpenAiCompatibleProvider(
                id = "deepseek",
                displayName = "DeepSeek",
                modelId = "deepseek-chat",
                priority = 60,
                capabilities = textOnlyCaps + setOf(SayanAiCapability.REASONING, SayanAiCapability.CODING),
                supportedLanguages = CORE_SUPPORTED_LANGUAGES,
                costTier = CostTier.LOW,
                endpointUrl = "https://api.deepseek.com/v1/chat/completions",
                apiKeySupplier = { BuildConfig.DEEPSEEK_API_KEY }
            )
        )
        return (builtIn + extraAuthorizedProviders.filter { it.isAuthorized() })
            .distinctBy { it.id }
            .sortedBy { it.priority }
    }
}
