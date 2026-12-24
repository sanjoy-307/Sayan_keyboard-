package com.example.core.ai

enum class AdoptionStage(val label: String) {
    DISCOVER("Discover"),
    VERIFY("Verify"),
    AUTHORIZE("Authorize"),
    CAPABILITY_CHECK("Capability Check"),
    HEALTH_CHECK("Health Check"),
    LIVE_TEST("Live Test"),
    REGISTER("Register"),
    FAILOVER_POOL("Failover Pool")
}

data class AdoptionStageResult(
    val stage: AdoptionStage,
    val passed: Boolean,
    val detail: String
)

data class ProviderAdoptionReport(
    val providerId: String,
    val adopted: Boolean,
    val failedStage: AdoptionStage?,
    val stages: List<AdoptionStageResult>,
    val registeredProvider: SayanAiProvider?
)

/**
 * Strict 8-stage future-proof AI provider adoption pipeline:
 * DISCOVER -> VERIFY -> AUTHORIZE -> CAPABILITY CHECK -> HEALTH CHECK -> LIVE TEST -> REGISTER -> FAILOVER POOL
 *
 * Unknown, unverified, non-HTTPS, credential-less, or failing providers are strictly stopped
 * and NEVER auto-join the active failover pool.
 */
object ProviderAdoptionPipeline {
    suspend fun adopt(
        descriptor: AuthorizedProviderDescriptor,
        apiKeySupplier: () -> String,
        requiredCapabilities: Set<SayanAiCapability> = setOf(SayanAiCapability.TEXT),
        healthCheck: (suspend () -> Result<Unit>)? = null,
        liveTestProbe: (suspend (SayanAiProvider) -> Result<String>)? = null,
        requireLiveProbe: Boolean = true
    ): ProviderAdoptionReport {
        val traces = mutableListOf<AdoptionStageResult>()
        fun fail(stage: AdoptionStage, detail: String): ProviderAdoptionReport {
            traces += AdoptionStageResult(stage, false, detail)
            return ProviderAdoptionReport(descriptor.id, false, stage, traces, null)
        }

        // 1. DISCOVER
        if (descriptor.id.isBlank() || descriptor.displayName.isBlank() || descriptor.modelId.isBlank()) {
            return fail(AdoptionStage.DISCOVER, "Missing provider ID, display name, or model ID.")
        }
        traces += AdoptionStageResult(AdoptionStage.DISCOVER, true, "Discovered ${descriptor.displayName} (${descriptor.modelId}).")

        // 2. VERIFY
        val validated = SayanAiProviderRegistry.validateAuthorizedDescriptor(descriptor)
        if (validated.isFailure) {
            return fail(AdoptionStage.VERIFY, validated.exceptionOrNull()?.message ?: "Descriptor verification failed.")
        }
        traces += AdoptionStageResult(AdoptionStage.VERIFY, true, "Verified admin trust flag and public HTTPS endpoint.")

        // 3. AUTHORIZE
        if (!ProviderCredentialGuard.isValidKey(apiKeySupplier())) {
            return fail(AdoptionStage.AUTHORIZE, "Missing or placeholder API credential.")
        }
        traces += AdoptionStageResult(AdoptionStage.AUTHORIZE, true, "Authorized credential format present.")

        // 4. CAPABILITY CHECK
        if (!descriptor.capabilities.containsAll(requiredCapabilities)) {
            val missing = requiredCapabilities - descriptor.capabilities
            return fail(AdoptionStage.CAPABILITY_CHECK, "Missing required capability: ${missing.joinToString { it.name }}.")
        }
        traces += AdoptionStageResult(AdoptionStage.CAPABILITY_CHECK, true, "Supports ${descriptor.capabilities.joinToString { it.name }}.")

        // 5. HEALTH CHECK
        if (healthCheck != null) {
            val hc = healthCheck()
            if (hc.isFailure) {
                return fail(AdoptionStage.HEALTH_CHECK, hc.exceptionOrNull()?.message ?: "Health check failed.")
            }
            traces += AdoptionStageResult(AdoptionStage.HEALTH_CHECK, true, "Health check passed.")
        } else {
            traces += AdoptionStageResult(AdoptionStage.HEALTH_CHECK, true, "No pre-flight health probe supplied.")
        }

        // Build candidate adapter (not yet added to pool)
        val candidate = SayanAiProviderRegistry.registerAuthorizedProvider(descriptor, apiKeySupplier)
            .getOrElse { return fail(AdoptionStage.REGISTER, it.message ?: "Adapter registration failed.") }

        // 6. LIVE TEST
        if (requireLiveProbe) {
            if (liveTestProbe == null) {
                return fail(AdoptionStage.LIVE_TEST, "Live verification probe required but not executed.")
            }
            val live = liveTestProbe(candidate)
            val text = live.getOrNull()?.trim().orEmpty()
            if (live.isFailure || text.isEmpty()) {
                return fail(AdoptionStage.LIVE_TEST, live.exceptionOrNull()?.message ?: "Live probe returned empty response.")
            }
            traces += AdoptionStageResult(AdoptionStage.LIVE_TEST, true, "Live probe returned valid response.")
        } else {
            traces += AdoptionStageResult(AdoptionStage.LIVE_TEST, true, "Live probe deferred (not live verified).")
        }

        // 7. REGISTER
        traces += AdoptionStageResult(AdoptionStage.REGISTER, true, "Adapter registered via OpenAI-compatible HTTPS contract.")

        // 8. FAILOVER POOL
        traces += AdoptionStageResult(AdoptionStage.FAILOVER_POOL, true, "Eligible for failover pool (priority=${descriptor.priority}).")

        return ProviderAdoptionReport(
            providerId = descriptor.id,
            adopted = true,
            failedStage = null,
            stages = traces,
            registeredProvider = candidate
        )
    }
}

data class EcosystemCatalogEntry(
    val id: String,
    val displayName: String,
    val defaultModelId: String,
    val endpointTemplate: String,
    val capabilities: Set<SayanAiCapability>,
    val supportedLanguages: Set<String> = SayanAiProviderRegistry.CORE_SUPPORTED_LANGUAGES,
    val costTier: CostTier,
    val adapterReady: Boolean,
    val notes: String
)

/**
 * Honest catalog of officially documented AI ecosystems supported by Sayan AI's
 * provider-neutral orchestration architecture.
 *
 * Listing an ecosystem here does NOT mean it is configured, authorized, or live-verified.
 * Only built-in configured lanes or providers passing ProviderAdoptionPipeline enter the active pool.
 */
object UniversalProviderCatalog {
    private val baseText = setOf(
        SayanAiCapability.TEXT,
        SayanAiCapability.TRANSLATION,
        SayanAiCapability.SMART_REPLY,
        SayanAiCapability.EMAIL_REPLY,
        SayanAiCapability.STRUCTURED_OUTPUT,
        SayanAiCapability.TOOL_CALLING
    )

    val allEcosystems: List<EcosystemCatalogEntry> = listOf(
        EcosystemCatalogEntry(
            "gemini-hydrogen", "Google Gemini", "gemini-4-hydrogen",
            "firebase://ai-logic",
            baseText + setOf(SayanAiCapability.VISION_OCR, SayanAiCapability.AUDIO, SayanAiCapability.REASONING, SayanAiCapability.CODING, SayanAiCapability.STREAMING),
            costTier = CostTier.MEDIUM, adapterReady = true,
            notes = "Built-in keyless Firebase AI Logic adapter (App Check required)."
        ),
        EcosystemCatalogEntry(
            "openai", "OpenAI", "gpt-4o-mini",
            "https://api.openai.com/v1/chat/completions",
            baseText + setOf(SayanAiCapability.VISION_OCR, SayanAiCapability.REASONING, SayanAiCapability.CODING),
            costTier = CostTier.MEDIUM, adapterReady = true,
            notes = "Built-in HTTPS adapter. Awaiting OPENAI_API_KEY."
        ),
        EcosystemCatalogEntry(
            "anthropic-claude", "Anthropic Claude", "claude-3-5-sonnet-latest",
            "https://api.anthropic.com/v1/messages",
            baseText + setOf(SayanAiCapability.VISION_OCR, SayanAiCapability.REASONING, SayanAiCapability.CODING),
            costTier = CostTier.HIGH, adapterReady = true,
            notes = "Built-in HTTPS adapter. Awaiting ANTHROPIC_API_KEY."
        ),
        EcosystemCatalogEntry(
            "xai-grok", "xAI Grok", "grok-2-latest",
            "https://api.x.ai/v1/chat/completions",
            baseText + setOf(SayanAiCapability.REASONING, SayanAiCapability.CODING),
            costTier = CostTier.MEDIUM, adapterReady = true,
            notes = "Built-in HTTPS adapter. Awaiting XAI_API_KEY."
        ),
        EcosystemCatalogEntry(
            "deepseek", "DeepSeek", "deepseek-chat",
            "https://api.deepseek.com/v1/chat/completions",
            baseText + setOf(SayanAiCapability.REASONING, SayanAiCapability.CODING),
            costTier = CostTier.LOW, adapterReady = true,
            notes = "Built-in HTTPS adapter. Awaiting DEEPSEEK_API_KEY."
        ),
        EcosystemCatalogEntry(
            "azure-openai", "Microsoft Copilot / Azure AI", "gpt-4o-mini",
            "https://{resource}.openai.azure.com/openai/deployments/{deployment}/chat/completions",
            baseText + setOf(SayanAiCapability.VISION_OCR, SayanAiCapability.REASONING, SayanAiCapability.CODING),
            costTier = CostTier.MEDIUM, adapterReady = true,
            notes = "OpenAI-compatible via enterprise Azure endpoint & key."
        ),
        EcosystemCatalogEntry(
            "meta-llama", "Meta AI / Llama Ecosystem", "llama-3.3-70b-instruct",
            "https://api.together.xyz/v1/chat/completions",
            baseText + setOf(SayanAiCapability.REASONING, SayanAiCapability.CODING),
            costTier = CostTier.LOW, adapterReady = true,
            notes = "Accessible via official hosted OpenAI-compatible partners."
        ),
        EcosystemCatalogEntry(
            "perplexity", "Perplexity", "sonar",
            "https://api.perplexity.ai/chat/completions",
            baseText + SayanAiCapability.REASONING,
            costTier = CostTier.MEDIUM, adapterReady = true,
            notes = "Requires authorized Perplexity API key."
        ),
        EcosystemCatalogEntry(
            "mistral", "Mistral AI", "mistral-large-latest",
            "https://api.mistral.ai/v1/chat/completions",
            baseText + setOf(SayanAiCapability.REASONING, SayanAiCapability.CODING),
            costTier = CostTier.MEDIUM, adapterReady = true,
            notes = "Requires authorized Mistral API key."
        ),
        EcosystemCatalogEntry(
            "cohere", "Cohere", "command-r-plus",
            "https://api.cohere.com/compatibility/v1/chat/completions",
            baseText + SayanAiCapability.REASONING,
            costTier = CostTier.MEDIUM, adapterReady = true,
            notes = "OpenAI-compatible endpoint; requires Cohere API key."
        ),
        EcosystemCatalogEntry(
            "ai21", "AI21 Labs", "jamba-large",
            "https://api.ai21.com/studio/v1/chat/completions",
            baseText,
            costTier = CostTier.MEDIUM, adapterReady = true,
            notes = "Requires authorized AI21 API key."
        ),
        EcosystemCatalogEntry(
            "qwen", "Qwen / Alibaba Cloud", "qwen-plus",
            "https://dashscope-intl.aliyuncs.com/compatible-mode/v1/chat/completions",
            baseText + setOf(SayanAiCapability.REASONING, SayanAiCapability.CODING),
            costTier = CostTier.LOW, adapterReady = true,
            notes = "Requires authorized DashScope API key."
        ),
        EcosystemCatalogEntry(
            "moonshot-kimi", "Moonshot AI / Kimi", "moonshot-v1-8k",
            "https://api.moonshot.cn/v1/chat/completions",
            baseText + SayanAiCapability.REASONING,
            costTier = CostTier.LOW, adapterReady = true,
            notes = "Requires authorized Moonshot API key."
        ),
        EcosystemCatalogEntry(
            "zhipu-glm", "Zhipu AI / GLM", "glm-4-plus",
            "https://open.bigmodel.cn/api/paas/v4/chat/completions",
            baseText + setOf(SayanAiCapability.REASONING, SayanAiCapability.CODING),
            costTier = CostTier.LOW, adapterReady = true,
            notes = "Requires authorized Zhipu API key."
        ),
        EcosystemCatalogEntry(
            "together-ai", "Together AI", "meta-llama/Llama-3.3-70B-Instruct-Turbo",
            "https://api.together.xyz/v1/chat/completions",
            baseText + setOf(SayanAiCapability.REASONING, SayanAiCapability.CODING),
            costTier = CostTier.LOW, adapterReady = true,
            notes = "Requires authorized Together AI API key."
        ),
        EcosystemCatalogEntry(
            "fireworks-ai", "Fireworks AI", "accounts/fireworks/models/llama-v3p3-70b-instruct",
            "https://api.fireworks.ai/inference/v1/chat/completions",
            baseText + setOf(SayanAiCapability.REASONING, SayanAiCapability.CODING),
            costTier = CostTier.LOW, adapterReady = true,
            notes = "Requires authorized Fireworks API key."
        ),
        EcosystemCatalogEntry(
            "groq", "Groq", "llama-3.3-70b-versatile",
            "https://api.groq.com/openai/v1/chat/completions",
            baseText + setOf(SayanAiCapability.REASONING, SayanAiCapability.CODING),
            costTier = CostTier.LOW, adapterReady = true,
            notes = "Requires authorized Groq API key."
        ),
        EcosystemCatalogEntry(
            "nvidia-nim", "NVIDIA AI / NIM", "meta/llama-3.3-70b-instruct",
            "https://integrate.api.nvidia.com/v1/chat/completions",
            baseText + setOf(SayanAiCapability.REASONING, SayanAiCapability.CODING),
            costTier = CostTier.MEDIUM, adapterReady = true,
            notes = "Requires authorized NVIDIA API key."
        ),
        EcosystemCatalogEntry(
            "amazon-bedrock", "Amazon Bedrock", "anthropic.claude-3-5-sonnet",
            "https://bedrock-runtime.{region}.amazonaws.com",
            baseText + setOf(SayanAiCapability.VISION_OCR, SayanAiCapability.REASONING, SayanAiCapability.CODING),
            costTier = CostTier.HIGH, adapterReady = false,
            notes = "Requires AWS SigV4 adapter / backend proxy."
        ),
        EcosystemCatalogEntry(
            "ibm-watsonx", "IBM watsonx / Granite", "ibm/granite-3-8b-instruct",
            "https://{region}.ml.cloud.ibm.com/ml/v1/text/chat",
            baseText + SayanAiCapability.CODING,
            costTier = CostTier.MEDIUM, adapterReady = false,
            notes = "Requires IBM IAM token exchange / backend proxy."
        ),
        EcosystemCatalogEntry(
            "hugging-face", "Hugging Face", "Qwen/Qwen2.5-72B-Instruct",
            "https://router.huggingface.co/v1/chat/completions",
            baseText + setOf(SayanAiCapability.CODING),
            costTier = CostTier.LOW, adapterReady = true,
            notes = "Requires authorized Hugging Face token."
        ),
        EcosystemCatalogEntry(
            "enterprise-compatible", "Enterprise OpenAI-Compatible", "custom-model",
            "https://{authorized-host}/v1/chat/completions",
            baseText,
            costTier = CostTier.MEDIUM, adapterReady = true,
            notes = "Plugs in via ProviderAdoptionPipeline after admin verification."
        )
    )
}
