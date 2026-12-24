package com.example.core.ai

import android.graphics.Bitmap

enum class SayanAiCapability {
    TEXT,
    TRANSLATION,
    SMART_REPLY,
    EMAIL_REPLY,
    VISION_OCR,
    AUDIO,
    REASONING,
    CODING,
    IMAGE_GEN,
    VIDEO,
    STRUCTURED_OUTPUT,
    TOOL_CALLING,
    STREAMING
}

enum class CostTier(val rank: Int, val label: String) {
    LOW(1, "Low Cost"),
    MEDIUM(2, "Balanced"),
    HIGH(3, "Premium")
}

enum class CostPolicy {
    BALANCED,
    LOWEST_COST,
    FASTEST,
    HIGHEST_RELIABILITY
}

enum class ProviderRole(val label: String) {
    PRIMARY("Primary"),
    SECONDARY("Secondary"),
    STANDBY("Standby"),
    RECOVERING("Recovering"),
    COOLING_DOWN("Cooldown"),
    UNCONFIGURED("Unconfigured"),
    UNAUTHORIZED("Unauthorized")
}

enum class ProviderStatus(val label: String) {
    ACTIVE("Active"),
    DEGRADED("Degraded"),
    COOLDOWN("Cooldown"),
    RATE_LIMITED("Rate Limited"),
    NOT_CONFIGURED("Not Configured"),
    UNAVAILABLE("Unavailable"),
    LIVE_NOT_TESTED("Configured (Live Not Tested)")
}

enum class CircuitState {
    CLOSED,
    OPEN,
    HALF_OPEN
}

enum class AiFailureKind(val isRetryable: Boolean, val shouldOpenCircuit: Boolean) {
    TRANSIENT_ERROR(isRetryable = true, shouldOpenCircuit = true),
    TIMEOUT(isRetryable = true, shouldOpenCircuit = true),
    RATE_LIMITED(isRetryable = true, shouldOpenCircuit = true),
    SERVER_UNAVAILABLE(isRetryable = true, shouldOpenCircuit = true),
    INVALID_CREDENTIALS(isRetryable = false, shouldOpenCircuit = true),
    MALFORMED_REQUEST(isRetryable = false, shouldOpenCircuit = false),
    UNSUPPORTED_FEATURE(isRetryable = false, shouldOpenCircuit = false),
    SAFETY_REFUSAL(isRetryable = false, shouldOpenCircuit = false),
    PERMISSION_DENIED(isRetryable = false, shouldOpenCircuit = false),
    NETWORK_OFFLINE(isRetryable = false, shouldOpenCircuit = false),
    DUPLICATE_ACTION_BLOCKED(isRetryable = false, shouldOpenCircuit = false),
    NON_RETRYABLE(isRetryable = false, shouldOpenCircuit = false)
}

class SayanAiException(
    val kind: AiFailureKind,
    override val message: String,
    cause: Throwable? = null
) : IllegalStateException(message, cause)

data class ProviderQuotaState(
    val isRateLimited: Boolean = false,
    val rateLimitUntilMs: Long = 0L,
    val lastRateLimitReason: String? = null
) {
    fun remainingCooldownMs(nowMs: Long): Long =
        if (isRateLimited) (rateLimitUntilMs - nowMs).coerceAtLeast(0L) else 0L
}

data class ProviderCooldown(
    val untilMs: Long = 0L,
    val reason: String = ""
) {
    fun isActive(nowMs: Long): Boolean = untilMs > nowMs
    fun remainingMs(nowMs: Long): Long = (untilMs - nowMs).coerceAtLeast(0L)
}

data class ProviderHealth(
    val providerId: String,
    val displayName: String,
    val modelId: String,
    val configured: Boolean,
    val liveVerified: Boolean,
    val circuitState: CircuitState = CircuitState.CLOSED,
    val consecutiveFailures: Int = 0,
    val halfOpenSuccesses: Int = 0,
    val totalSuccesses: Int = 0,
    val totalFailures: Int = 0,
    val avgLatencyMs: Long = 0L,
    val lastErrorKind: AiFailureKind? = null,
    val lastSuccessMs: Long = 0L,
    val lastFailureMs: Long = 0L,
    val cooldown: ProviderCooldown = ProviderCooldown(),
    val quotaState: ProviderQuotaState = ProviderQuotaState(),
    val probeInFlight: Boolean = false
) {
    fun statusAt(nowMs: Long): ProviderStatus = when {
        !configured -> ProviderStatus.NOT_CONFIGURED
        lastErrorKind == AiFailureKind.INVALID_CREDENTIALS -> ProviderStatus.UNAVAILABLE
        quotaState.isRateLimited && quotaState.rateLimitUntilMs > nowMs -> ProviderStatus.RATE_LIMITED
        circuitState == CircuitState.OPEN && cooldown.isActive(nowMs) -> ProviderStatus.COOLDOWN
        circuitState == CircuitState.HALF_OPEN -> ProviderStatus.DEGRADED
        totalSuccesses > 0 -> ProviderStatus.ACTIVE
        !liveVerified -> ProviderStatus.LIVE_NOT_TESTED
        else -> ProviderStatus.ACTIVE
    }
}

data class ProviderAttemptTrace(
    val providerId: String,
    val modelId: String,
    val succeeded: Boolean,
    val outcome: String,
    val failureKind: AiFailureKind? = null,
    val latencyMs: Long = 0L
)

data class ProviderPoolEntry(
    val id: String,
    val displayName: String,
    val modelId: String,
    val priority: Int,
    val configured: Boolean,
    val liveVerified: Boolean,
    val status: ProviderStatus,
    val capabilities: Set<SayanAiCapability>,
    val supportedLanguages: Set<String> = emptySet(),
    val authorized: Boolean = true,
    val costTier: CostTier = CostTier.MEDIUM,
    val currentRole: ProviderRole = ProviderRole.STANDBY,
    val circuitState: CircuitState,
    val totalSuccesses: Int = 0,
    val totalFailures: Int = 0,
    val reliabilityScore: Float = 1.0f,
    val avgLatencyMs: Long,
    val isRateLimited: Boolean = false,
    val rateLimitReason: String? = null,
    val lastSuccessMs: Long = 0L,
    val lastFailureMs: Long = 0L,
    val lastFailureReason: String? = null,
    val remainingCooldownMs: Long
)

data class FallbackPolicy(
    val maxProvidersPerRequest: Int = 5,
    val perProviderTimeoutMs: Long = 20_000L,
    val globalDeadlineMs: Long = 45_000L,
    val baseCooldownMs: Long = 30_000L,
    val rateLimitCooldownMs: Long = 60_000L,
    val failureThreshold: Int = 2,
    val halfOpenProbeCount: Int = 2,
    val allowSideEffectFailover: Boolean = false,
    val maxIdempotencyEntries: Int = 128,
    val costPolicy: CostPolicy = CostPolicy.BALANCED
)

data class SayanAiRequest(
    val requestId: String,
    val idempotencyKey: String? = null,
    val actionName: String,
    val taskKind: AiTaskKind,
    val requiredCapabilities: Set<SayanAiCapability>,
    val prompt: String,
    val userContentToInspect: String = prompt,
    val systemInstruction: String = "",
    val expectedJsonMode: Boolean = false,
    val languageHint: String = "",
    val targetLanguageCode: String = "",
    val images: List<Bitmap> = emptyList(),
    val isSideEffectAction: Boolean = false,
    val guard: PrivacyGuardConfig,
    val timeoutOverrideMs: Long? = null
)

data class SayanAiResponse(
    val text: String,
    val providerId: String,
    val providerDisplayName: String,
    val modelId: String,
    val attempts: List<ProviderAttemptTrace>,
    val usedFailover: Boolean,
    val latencyMs: Long,
    val isLocalFallback: Boolean = false
)

interface SayanAiProvider {
    val id: String
    val displayName: String
    val modelId: String
    val priority: Int
    val capabilities: Set<SayanAiCapability>
    val supportedLanguages: Set<String>
        get() = emptySet() // empty = multilingual / unspecified
    val costTier: CostTier
        get() = CostTier.MEDIUM
    fun isAuthorized(): Boolean = true
    fun isConfigured(): Boolean
    fun isLiveVerified(): Boolean = false
    suspend fun execute(request: SayanAiRequest): Result<String>
    fun classifyFailure(error: Throwable): AiFailureKind
}
