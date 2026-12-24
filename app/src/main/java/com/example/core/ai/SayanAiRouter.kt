package com.example.core.ai

import com.example.core.security.AuditRoute
import com.example.core.security.PrivacyAuditLog
import com.example.core.security.SensitiveDataDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeout

/**
 * Provider-neutral, health-aware Multi-AI Automatic Failover Router.
 *
 * Flow:
 * Feature -> SayanAiRouter -> Privacy/Network Gate -> Capability & Health Filter
 *   -> Provider 1 -> (retryable failure/timeout/rate-limit) -> Provider 2 -> ... -> Local Fallback
 *
 * Guarantees:
 * - Never bypasses provider quotas or limits; legally fails over across approved configured providers.
 * - Never sends sensitive data (passwords/OTP/PIN/banking) to ANY external AI provider.
 * - Enforces circuit breaker cooldowns & gradual HALF_OPEN canary recovery.
 * - Protects side-effect requests from duplicate execution via idempotency keys.
 * - Never loops infinitely (strict provider count + global deadline budget).
 */
class SayanAiRouter(
    private val providers: List<SayanAiProvider>,
    private val isNetworkOnline: () -> Boolean,
    private val policy: FallbackPolicy = FallbackPolicy(),
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private val healthMap = linkedMapOf<String, ProviderHealth>()

    private enum class ActionExecutionState { IN_FLIGHT, COMPLETED, UNKNOWN_OUTCOME }
    private val completedResults = object : LinkedHashMap<String, SayanAiResponse>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SayanAiResponse>?): Boolean =
            size > policy.maxIdempotencyEntries
    }
    private val idempotencyStates = object : LinkedHashMap<String, ActionExecutionState>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ActionExecutionState>?): Boolean =
            size > policy.maxIdempotencyEntries
    }

    private val _healthState = MutableStateFlow<Map<String, ProviderHealth>>(emptyMap())
    val healthState: StateFlow<Map<String, ProviderHealth>> = _healthState.asStateFlow()

    init {
        synchronized(lock) {
            providers.sortedBy { it.priority }.forEach { p ->
                healthMap[p.id] = ProviderHealth(
                    providerId = p.id,
                    displayName = p.displayName,
                    modelId = p.modelId,
                    configured = p.isConfigured(),
                    liveVerified = p.isLiveVerified()
                )
            }
            publishHealthSnapshotLocked()
        }
    }

    private val lastFailureReasons = mutableMapOf<String, String>()

    private fun computeReliability(h: ProviderHealth): Float {
        val total = h.totalSuccesses + h.totalFailures
        if (total == 0) return 1.0f
        // Laplace-smoothed reliability so a single blip doesn't nuke a strong provider forever
        return (h.totalSuccesses + 2f) / (total + 2f)
    }

    private fun computeRole(p: SayanAiProvider, h: ProviderHealth, now: Long, healthyRank: Int): ProviderRole = when {
        !p.isAuthorized() -> ProviderRole.UNAUTHORIZED
        !h.configured -> ProviderRole.UNCONFIGURED
        h.quotaState.isRateLimited && h.quotaState.rateLimitUntilMs > now -> ProviderRole.COOLING_DOWN
        h.circuitState == CircuitState.OPEN && h.cooldown.isActive(now) -> ProviderRole.COOLING_DOWN
        h.circuitState == CircuitState.HALF_OPEN -> ProviderRole.RECOVERING
        healthyRank == 0 -> ProviderRole.PRIMARY
        healthyRank == 1 -> ProviderRole.SECONDARY
        else -> ProviderRole.STANDBY
    }

    private fun routingScore(p: SayanAiProvider, h: ProviderHealth): Double {
        val reliability = computeReliability(h).toDouble()
        val latencyPenalty = (h.avgLatencyMs.coerceIn(0L, 10_000L) / 2_000.0)
        val costPenalty = p.costTier.rank.toDouble()
        val priorityBias = p.priority / 100.0
        val halfOpenPenalty = if (h.circuitState == CircuitState.HALF_OPEN) 100.0 else 0.0
        val failurePenalty = h.consecutiveFailures * 2.0
        return halfOpenPenalty + failurePenalty + when (policy.costPolicy) {
            CostPolicy.BALANCED -> (1.0 - reliability) * 6.0 + latencyPenalty * 1.2 + costPenalty * 0.4 + priorityBias
            CostPolicy.LOWEST_COST -> costPenalty * 5.0 + (1.0 - reliability) * 4.0 + latencyPenalty * 0.5 + priorityBias * 0.3
            CostPolicy.FASTEST -> latencyPenalty * 5.0 + (1.0 - reliability) * 4.0 + costPenalty * 0.3 + priorityBias * 0.3
            CostPolicy.HIGHEST_RELIABILITY -> (1.0 - reliability) * 12.0 + latencyPenalty * 0.8 + priorityBias * 0.4
        }
    }

    fun getPoolReport(): List<ProviderPoolEntry> {
        val now = clockMs()
        return synchronized(lock) {
            val rankedHealthyIds = providers
                .filter { p ->
                    val h = syncConfiguredLocked(p)
                    p.isAuthorized() &&
                        h.configured &&
                        !(h.lastErrorKind == AiFailureKind.INVALID_CREDENTIALS && h.cooldown.isActive(now)) &&
                        !(h.quotaState.isRateLimited && h.quotaState.rateLimitUntilMs > now) &&
                        h.circuitState == CircuitState.CLOSED
                }
                .sortedBy { p -> routingScore(p, healthMap.getValue(p.id)) }
                .mapIndexed { idx, p -> p.id to idx }
                .toMap()

            providers.sortedBy { it.priority }.map { p ->
                val h = syncConfiguredLocked(p)
                val status = h.statusAt(now)
                val cooldownLeft = maxOf(h.cooldown.remainingMs(now), h.quotaState.remainingCooldownMs(now))
                val healthyRank = rankedHealthyIds[p.id] ?: -1
                ProviderPoolEntry(
                    id = p.id,
                    displayName = p.displayName,
                    modelId = p.modelId,
                    priority = p.priority,
                    configured = h.configured,
                    liveVerified = h.liveVerified,
                    status = status,
                    capabilities = p.capabilities,
                    supportedLanguages = p.supportedLanguages,
                    authorized = p.isAuthorized(),
                    costTier = p.costTier,
                    currentRole = computeRole(p, h, now, healthyRank),
                    circuitState = h.circuitState,
                    totalSuccesses = h.totalSuccesses,
                    totalFailures = h.totalFailures,
                    reliabilityScore = computeReliability(h),
                    avgLatencyMs = h.avgLatencyMs,
                    isRateLimited = h.quotaState.isRateLimited && h.quotaState.rateLimitUntilMs > now,
                    rateLimitReason = h.quotaState.lastRateLimitReason,
                    lastSuccessMs = h.lastSuccessMs,
                    lastFailureMs = h.lastFailureMs,
                    lastFailureReason = lastFailureReasons[p.id],
                    remainingCooldownMs = cooldownLeft
                )
            }
        }
    }

    fun resetHealthForTesting() {
        synchronized(lock) {
            providers.forEach { p ->
                healthMap[p.id] = ProviderHealth(
                    providerId = p.id,
                    displayName = p.displayName,
                    modelId = p.modelId,
                    configured = p.isConfigured(),
                    liveVerified = p.isLiveVerified()
                )
            }
            idempotencyStates.clear()
            completedResults.clear()
            lastFailureReasons.clear()
            publishHealthSnapshotLocked()
        }
    }

    suspend fun execute(
        request: SayanAiRequest,
        localFallback: ((reason: String) -> String?)? = null
    ): Result<SayanAiResponse> {
        // 1. Privacy gate (applies identically to EVERY provider in the pool)
        val safeRequest = applyPrivacyAndNetworkGate(request, localFallback)
            ?: return runLocalFallbackOrFailure(
                request = request,
                reason = lastGateBlockReason(request),
                failureKind = if (!isNetworkOnline()) AiFailureKind.NETWORK_OFFLINE else AiFailureKind.PERMISSION_DENIED,
                attempts = emptyList(),
                localFallback = localFallback
            )

        // 2. Duplicate side-effect action guard (prevents double send email/message/file edit)
        val idemKey = safeRequest.idempotencyKey?.takeIf { it.isNotBlank() }
        if (idemKey != null) {
            synchronized(lock) {
                when (idempotencyStates[idemKey]) {
                    ActionExecutionState.COMPLETED -> {
                        completedResults[idemKey]?.let { cached ->
                            return Result.success(cached)
                        }
                    }
                    ActionExecutionState.IN_FLIGHT, ActionExecutionState.UNKNOWN_OUTCOME -> {
                        return Result.failure(
                            SayanAiException(
                                AiFailureKind.DUPLICATE_ACTION_BLOCKED,
                                "Duplicate action blocked: previous attempt outcome is already recorded or uncertain."
                            )
                        )
                    }
                    null -> idempotencyStates[idemKey] = ActionExecutionState.IN_FLIGHT
                }
            }
        }

        val startClock = clockMs()
        val deadlineMs = startClock + policy.globalDeadlineMs
        val attempts = mutableListOf<ProviderAttemptTrace>()
        val candidates = selectEligibleProviders(safeRequest, startClock)

        if (candidates.isEmpty()) {
            releaseInFlightOnNoCandidate(idemKey)
            return runLocalFallbackOrFailure(
                request = safeRequest,
                reason = "No healthy configured provider supports ${safeRequest.requiredCapabilities.joinToString { it.name }}.",
                failureKind = AiFailureKind.UNSUPPORTED_FEATURE,
                attempts = attempts,
                localFallback = localFallback
            )
        }

        val maxAttempts = if (safeRequest.isSideEffectAction && !policy.allowSideEffectFailover) {
            1
        } else {
            policy.maxProvidersPerRequest.coerceAtLeast(1)
        }

        var lastFailure: SayanAiException? = null
        var dispatchedAny = false

        for (candidate in candidates.take(maxAttempts)) {
            currentCoroutineContext().ensureActive()
            val remainingGlobalMs = deadlineMs - clockMs()
            if (remainingGlobalMs <= 0L) {
                lastFailure = SayanAiException(AiFailureKind.TIMEOUT, "Global failover deadline exceeded.")
                break
            }

            val perProviderBudgetMs = (safeRequest.timeoutOverrideMs ?: policy.perProviderTimeoutMs)
                .coerceAtMost(remainingGlobalMs)
                .coerceAtLeast(1L)

            val isHalfOpenProbe = acquireHalfOpenProbeSlotIfNeeded(candidate.id)
            if (isHalfOpenProbe == null) {
                // Another concurrent request is already probing this recovering provider
                continue
            }

            val callStart = clockMs()
            dispatchedAny = true
            try {
                val result = withTimeout(perProviderBudgetMs) {
                    candidate.execute(safeRequest)
                }
                val latency = (clockMs() - callStart).coerceAtLeast(0L)
                val text = result.getOrElse { err ->
                    throw err
                }
                if (text.isBlank()) {
                    throw SayanAiException(AiFailureKind.TRANSIENT_ERROR, "Provider ${candidate.displayName} returned an empty response.")
                }

                recordSuccess(candidate, latency, isHalfOpenProbe)
                attempts += ProviderAttemptTrace(
                    providerId = candidate.id,
                    modelId = candidate.modelId,
                    succeeded = true,
                    outcome = "OK",
                    latencyMs = latency
                )
                val response = SayanAiResponse(
                    text = text,
                    providerId = candidate.id,
                    providerDisplayName = candidate.displayName,
                    modelId = candidate.modelId,
                    attempts = attempts.toList(),
                    usedFailover = attempts.size > 1,
                    latencyMs = (clockMs() - startClock).coerceAtLeast(0L),
                    isLocalFallback = false
                )
                if (idemKey != null) {
                    synchronized(lock) {
                        idempotencyStates[idemKey] = ActionExecutionState.COMPLETED
                        completedResults[idemKey] = response
                    }
                }
                PrivacyAuditLog.record(
                    action = safeRequest.actionName,
                    route = AuditRoute.CLOUD_GEMINI_APPROVED,
                    detail = "provider=${candidate.id} model=${candidate.modelId} failover=${response.usedFailover} attempts=${attempts.size}"
                )
                return Result.success(response)
            } catch (toe: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                val latency = (clockMs() - callStart).coerceAtLeast(0L)
                recordFailure(candidate, AiFailureKind.TIMEOUT, "Timed out after ${perProviderBudgetMs}ms", isHalfOpenProbe)
                attempts += ProviderAttemptTrace(
                    providerId = candidate.id,
                    modelId = candidate.modelId,
                    succeeded = false,
                    outcome = "TIMEOUT",
                    failureKind = AiFailureKind.TIMEOUT,
                    latencyMs = latency
                )
                lastFailure = SayanAiException(AiFailureKind.TIMEOUT, "${candidate.displayName} timed out.", toe)
                if (safeRequest.isSideEffectAction && !policy.allowSideEffectFailover) {
                    markUnknownOutcome(idemKey)
                    return Result.failure(lastFailure)
                }
            } catch (ce: CancellationException) {
                releaseProbeFlag(candidate.id, isHalfOpenProbe)
                if (idemKey != null && dispatchedAny) markUnknownOutcome(idemKey)
                throw ce
            } catch (t: Throwable) {
                val latency = (clockMs() - callStart).coerceAtLeast(0L)
                val kind = if (t is SayanAiException) t.kind else candidate.classifyFailure(t)
                recordFailure(candidate, kind, t.message ?: kind.name, isHalfOpenProbe)
                attempts += ProviderAttemptTrace(
                    providerId = candidate.id,
                    modelId = candidate.modelId,
                    succeeded = false,
                    outcome = kind.name,
                    failureKind = kind,
                    latencyMs = latency
                )
                lastFailure = SayanAiException(kind, t.message ?: "${candidate.displayName} failed ($kind).", t)

                // Non-retryable request/safety/permission errors stop immediately (never spam other providers)
                val shouldStopImmediately = when (kind) {
                    AiFailureKind.MALFORMED_REQUEST,
                    AiFailureKind.SAFETY_REFUSAL,
                    AiFailureKind.PERMISSION_DENIED,
                    AiFailureKind.DUPLICATE_ACTION_BLOCKED,
                    AiFailureKind.NETWORK_OFFLINE,
                    AiFailureKind.NON_RETRYABLE -> true
                    // Invalid credentials on ONE provider skips to the next configured provider (never retries the broken one)
                    AiFailureKind.INVALID_CREDENTIALS -> false
                    AiFailureKind.TRANSIENT_ERROR,
                    AiFailureKind.TIMEOUT,
                    AiFailureKind.RATE_LIMITED,
                    AiFailureKind.SERVER_UNAVAILABLE,
                    AiFailureKind.UNSUPPORTED_FEATURE -> false
                }
                if (shouldStopImmediately || (safeRequest.isSideEffectAction && !policy.allowSideEffectFailover)) {
                    if (idemKey != null) {
                        if (safeRequest.isSideEffectAction) {
                            markUnknownOutcome(idemKey)
                        } else {
                            synchronized(lock) {
                                if (idempotencyStates[idemKey] == ActionExecutionState.IN_FLIGHT) {
                                    idempotencyStates.remove(idemKey)
                                }
                            }
                        }
                    }
                    return Result.failure(lastFailure)
                }
            }
        }

        if (idemKey != null) {
            synchronized(lock) {
                if (idempotencyStates[idemKey] == ActionExecutionState.IN_FLIGHT) {
                    idempotencyStates.remove(idemKey)
                }
            }
        }

        val finalError = lastFailure ?: SayanAiException(
            AiFailureKind.SERVER_UNAVAILABLE,
            "All eligible AI providers failed."
        )
        return runLocalFallbackOrFailure(
            request = safeRequest,
            reason = finalError.message,
            failureKind = finalError.kind,
            attempts = attempts,
            localFallback = localFallback
        )
    }

    private fun applyPrivacyAndNetworkGate(
        request: SayanAiRequest,
        localFallback: ((String) -> String?)?
    ): SayanAiRequest? {
        if (request.guard.incognitoMode) {
            PrivacyAuditLog.record(request.actionName, AuditRoute.BLOCKED_INCOGNITO, "Incognito mode blocked all AI providers")
            return null
        }
        if (!request.guard.allowCloudAi) {
            PrivacyAuditLog.record(request.actionName, AuditRoute.BLOCKED_CLOUD_DISABLED, "Cloud AI disabled by user")
            return null
        }
        if (!isNetworkOnline()) {
            PrivacyAuditLog.record(request.actionName, AuditRoute.ON_DEVICE_ONLY, "Offline — no network")
            return null
        }
        val assessment = SensitiveDataDetector.inspect(request.userContentToInspect)
        if (request.guard.autoBlockSensitiveData && assessment.shouldBlockCloudUpload) {
            PrivacyAuditLog.record(
                request.actionName,
                AuditRoute.BLOCKED_SENSITIVE_DATA,
                "Blocked upload across all providers: ${assessment.categories.joinToString { it.label }}"
            )
            return null
        }
        val maskedPrompt = if (request.guard.autoBlockSensitiveData) {
            if (assessment.hasSensitiveData && request.userContentToInspect.isNotEmpty() && request.prompt.contains(request.userContentToInspect)) {
                request.prompt.replace(request.userContentToInspect, assessment.maskedText)
            } else {
                SensitiveDataDetector.inspect(request.prompt).maskedText
            }
        } else {
            request.prompt
        }
        return request.copy(
            prompt = maskedPrompt,
            userContentToInspect = if (request.guard.autoBlockSensitiveData && assessment.hasSensitiveData) {
                assessment.maskedText
            } else {
                request.userContentToInspect
            }
        )
    }

    private fun lastGateBlockReason(request: SayanAiRequest): String {
        if (request.guard.incognitoMode) {
            return "Incognito Mode is active. Cloud AI is paused; using on-device engine only."
        }
        if (!request.guard.allowCloudAi) {
            return "Cloud AI is turned off in Privacy Controls. Enable Cloud AI to use AI providers."
        }
        if (!isNetworkOnline()) {
            return "NETWORK_ERROR: Device is offline. Reconnect to use cloud AI."
        }
        val assessment = SensitiveDataDetector.inspect(request.userContentToInspect)
        return "Sensitive data detected (${assessment.categories.joinToString { it.label }}). Blocked cloud transmission for your safety."
    }

    private fun runLocalFallbackOrFailure(
        request: SayanAiRequest,
        reason: String,
        failureKind: AiFailureKind,
        attempts: List<ProviderAttemptTrace>,
        localFallback: ((String) -> String?)?
    ): Result<SayanAiResponse> {
        val localText = localFallback?.invoke(reason)?.takeIf { it.isNotBlank() }
        if (localText != null) {
            PrivacyAuditLog.record(request.actionName, AuditRoute.ON_DEVICE_ONLY, "Local fallback used after provider failure")
            return Result.success(
                SayanAiResponse(
                    text = localText,
                    providerId = "on-device-local",
                    providerDisplayName = "On-Device Local Engine",
                    modelId = "local",
                    attempts = attempts,
                    usedFailover = attempts.isNotEmpty(),
                    latencyMs = 0L,
                    isLocalFallback = true
                )
            )
        }
        val summary = if (attempts.isEmpty()) {
            reason
        } else {
            "$reason (tried: ${attempts.joinToString { "${it.providerId}:${it.outcome}" }})"
        }
        return Result.failure(SayanAiException(failureKind, summary))
    }

    private fun selectEligibleProviders(request: SayanAiRequest, nowMs: Long): List<SayanAiProvider> {
        return synchronized(lock) {
            providers.filter { p ->
                val h = syncConfiguredLocked(p)
                if (!p.isAuthorized()) return@filter false
                if (!h.configured) return@filter false
                if (!p.capabilities.containsAll(request.requiredCapabilities)) return@filter false
                if (request.targetLanguageCode.isNotBlank() && p.supportedLanguages.isNotEmpty()) {
                    val reqLang = request.targetLanguageCode.lowercase().trim()
                    val baseLang = reqLang.substringBefore('-')
                    val supported = p.supportedLanguages.any {
                        val s = it.lowercase().trim()
                        s == "*" || s == reqLang || s == baseLang
                    }
                    if (!supported) return@filter false
                }
                if (h.lastErrorKind == AiFailureKind.INVALID_CREDENTIALS && h.cooldown.isActive(nowMs)) return@filter false
                if (h.quotaState.isRateLimited && h.quotaState.rateLimitUntilMs > nowMs) return@filter false
                when (h.circuitState) {
                    CircuitState.CLOSED -> true
                    CircuitState.OPEN -> {
                        if (!h.cooldown.isActive(nowMs)) {
                            // Cooldown elapsed: transition to HALF_OPEN for gradual recovery probe
                            healthMap[p.id] = h.copy(
                                circuitState = CircuitState.HALF_OPEN,
                                halfOpenSuccesses = 0,
                                probeInFlight = false,
                                lastErrorKind = if (h.lastErrorKind == AiFailureKind.INVALID_CREDENTIALS) null else h.lastErrorKind,
                                quotaState = if (h.quotaState.rateLimitUntilMs <= nowMs) ProviderQuotaState() else h.quotaState
                            )
                            publishHealthSnapshotLocked()
                            true
                        } else {
                            false
                        }
                    }
                    CircuitState.HALF_OPEN -> !h.probeInFlight
                }
            }.sortedBy { p ->
                val h = healthMap[p.id]
                if (h != null) routingScore(p, h) else Double.MAX_VALUE
            }
        }
    }

    private fun acquireHalfOpenProbeSlotIfNeeded(providerId: String): Boolean? {
        synchronized(lock) {
            val h = healthMap[providerId] ?: return false
            if (h.circuitState != CircuitState.HALF_OPEN) return false
            if (h.probeInFlight) return null
            healthMap[providerId] = h.copy(probeInFlight = true)
            publishHealthSnapshotLocked()
            return true
        }
    }

    private fun releaseProbeFlag(providerId: String, wasProbe: Boolean) {
        if (!wasProbe) return
        synchronized(lock) {
            val h = healthMap[providerId] ?: return
            healthMap[providerId] = h.copy(probeInFlight = false)
            publishHealthSnapshotLocked()
        }
    }

    private fun recordSuccess(provider: SayanAiProvider, latencyMs: Long, wasProbe: Boolean) {
        val now = clockMs()
        synchronized(lock) {
            val h = healthMap[provider.id] ?: return
            val nextAvg = if (h.avgLatencyMs <= 0L) latencyMs else ((h.avgLatencyMs * 3L) + latencyMs) / 4L
            val nextHalfOpenOk = if (h.circuitState == CircuitState.HALF_OPEN || wasProbe) h.halfOpenSuccesses + 1 else 0
            val closeCircuit = h.circuitState == CircuitState.CLOSED || nextHalfOpenOk >= policy.halfOpenProbeCount
            healthMap[provider.id] = h.copy(
                liveVerified = true,
                circuitState = if (closeCircuit) CircuitState.CLOSED else CircuitState.HALF_OPEN,
                consecutiveFailures = 0,
                halfOpenSuccesses = if (closeCircuit) 0 else nextHalfOpenOk,
                totalSuccesses = h.totalSuccesses + 1,
                avgLatencyMs = nextAvg,
                lastErrorKind = null,
                lastSuccessMs = now,
                cooldown = if (closeCircuit) ProviderCooldown() else h.cooldown,
                quotaState = ProviderQuotaState(),
                probeInFlight = false
            )
            publishHealthSnapshotLocked()
        }
    }

    private fun recordFailure(provider: SayanAiProvider, kind: AiFailureKind, reason: String, wasProbe: Boolean) {
        val now = clockMs()
        synchronized(lock) {
            val h = healthMap[provider.id] ?: return
            val nextConsec = h.consecutiveFailures + 1
            val isRateLimit = kind == AiFailureKind.RATE_LIMITED
            val openCircuit = when {
                kind == AiFailureKind.INVALID_CREDENTIALS -> true
                isRateLimit -> true
                wasProbe && kind.shouldOpenCircuit -> true
                kind.shouldOpenCircuit && nextConsec >= policy.failureThreshold -> true
                else -> false
            }
            val cooldownMs = when {
                kind == AiFailureKind.INVALID_CREDENTIALS -> 10 * 60_000L
                isRateLimit -> policy.rateLimitCooldownMs
                else -> policy.baseCooldownMs * (1L shl (nextConsec - policy.failureThreshold).coerceIn(0, 3))
            }
            lastFailureReasons[provider.id] = reason.take(140)
            healthMap[provider.id] = h.copy(
                circuitState = if (openCircuit) CircuitState.OPEN else h.circuitState,
                consecutiveFailures = nextConsec,
                halfOpenSuccesses = 0,
                totalFailures = h.totalFailures + 1,
                lastErrorKind = kind,
                lastFailureMs = now,
                cooldown = if (openCircuit) ProviderCooldown(now + cooldownMs, reason.take(120)) else h.cooldown,
                quotaState = if (isRateLimit) {
                    ProviderQuotaState(isRateLimited = true, rateLimitUntilMs = now + cooldownMs, lastRateLimitReason = reason.take(120))
                } else {
                    h.quotaState
                },
                probeInFlight = false
            )
            publishHealthSnapshotLocked()
        }
    }

    private fun markUnknownOutcome(idemKey: String?) {
        if (idemKey == null) return
        synchronized(lock) {
            idempotencyStates[idemKey] = ActionExecutionState.UNKNOWN_OUTCOME
        }
    }

    private fun releaseInFlightOnNoCandidate(idemKey: String?) {
        if (idemKey == null) return
        synchronized(lock) {
            if (idempotencyStates[idemKey] == ActionExecutionState.IN_FLIGHT) {
                idempotencyStates.remove(idemKey)
            }
        }
    }

    private fun syncConfiguredLocked(provider: SayanAiProvider): ProviderHealth {
        val current = healthMap[provider.id] ?: ProviderHealth(
            providerId = provider.id,
            displayName = provider.displayName,
            modelId = provider.modelId,
            configured = provider.isConfigured(),
            liveVerified = provider.isLiveVerified()
        )
        val liveConfigured = provider.isConfigured()
        val updated = if (current.configured != liveConfigured) {
            current.copy(configured = liveConfigured)
        } else {
            current
        }
        healthMap[provider.id] = updated
        return updated
    }

    private fun publishHealthSnapshotLocked() {
        _healthState.value = healthMap.toMap()
    }
}
