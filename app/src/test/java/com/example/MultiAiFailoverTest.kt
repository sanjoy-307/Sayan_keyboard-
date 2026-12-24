package com.example

import com.example.core.ai.AiFailureKind
import com.example.core.ai.AiTaskKind
import com.example.core.ai.CircuitState
import com.example.core.ai.FallbackPolicy
import com.example.core.ai.PrivacyGuardConfig
import com.example.core.ai.ProviderCredentialGuard
import com.example.core.ai.ProviderStatus
import com.example.core.ai.SayanAiCapability
import com.example.core.ai.SayanAiException
import com.example.core.ai.SayanAiProvider
import com.example.core.ai.SayanAiRequest
import com.example.core.ai.SayanAiRouter
import com.example.core.ai.SmartReplyContextDetector
import com.example.core.ai.classifyHttpStatus
import com.example.core.ai.extractJsonObjectText
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MultiAiFailoverTest {

    private class FakeProvider(
        override val id: String,
        override val displayName: String,
        override val modelId: String,
        override val priority: Int,
        override val capabilities: Set<SayanAiCapability> = setOf(
            SayanAiCapability.TEXT,
            SayanAiCapability.TRANSLATION,
            SayanAiCapability.SMART_REPLY,
            SayanAiCapability.EMAIL_REPLY,
            SayanAiCapability.STRUCTURED_OUTPUT,
            SayanAiCapability.VISION_OCR
        ),
        var configured: Boolean = true,
        val handler: suspend (SayanAiRequest) -> Result<String>
    ) : SayanAiProvider {
        var callCount = 0
        var lastPromptSeen: String? = null
        override fun isConfigured(): Boolean = configured
        override fun classifyFailure(error: Throwable): AiFailureKind =
            (error as? SayanAiException)?.kind ?: AiFailureKind.TRANSIENT_ERROR

        override suspend fun execute(request: SayanAiRequest): Result<String> {
            callCount++
            lastPromptSeen = request.prompt
            return handler(request)
        }
    }

    private fun baseGuard(allowCloud: Boolean = true, incognito: Boolean = false) = PrivacyGuardConfig(
        allowCloudAi = allowCloud,
        incognitoMode = incognito,
        autoBlockSensitiveData = true
    )

    private fun req(
        prompt: String,
        taskKind: AiTaskKind = AiTaskKind.TRANSLATION,
        caps: Set<SayanAiCapability> = setOf(SayanAiCapability.TRANSLATION),
        expectedJson: Boolean = false,
        idempotencyKey: String? = null,
        isSideEffect: Boolean = false,
        guard: PrivacyGuardConfig = baseGuard()
    ) = SayanAiRequest(
        requestId = "req-${System.nanoTime()}",
        idempotencyKey = idempotencyKey,
        actionName = "MultiAI Test",
        taskKind = taskKind,
        requiredCapabilities = caps,
        prompt = prompt,
        userContentToInspect = prompt,
        expectedJsonMode = expectedJson,
        isSideEffectAction = isSideEffect,
        guard = guard
    )

    @Test
    fun `failover_timeout_rateLimit_and_multiHop_chain`() = runBlocking {
        var nowMs = 1_000L
        val p1 = FakeProvider("p1", "Provider 1", "m1", priority = 10) {
            delay(250L)
            Result.success("late-p1")
        }
        val p2 = FakeProvider("p2", "Provider 2", "m2", priority = 20) {
            Result.failure(SayanAiException(AiFailureKind.RATE_LIMITED, "429 quota exceeded"))
        }
        val p3 = FakeProvider("p3", "Provider 3", "m3", priority = 30) {
            Result.success("Hello, how are you?")
        }
        val router = SayanAiRouter(
            providers = listOf(p1, p2, p3),
            isNetworkOnline = { true },
            policy = FallbackPolicy(
                maxProvidersPerRequest = 4,
                perProviderTimeoutMs = 80L,
                globalDeadlineMs = 5_000L,
                rateLimitCooldownMs = 60_000L,
                failureThreshold = 1
            ),
            clockMs = { nowMs }
        )

        // First call: P1 times out -> P2 hits 429 -> P3 succeeds with SAME request!
        val first = router.execute(req("আমি কেমন আছি?")).getOrThrow()
        assertEquals("p3", first.providerId)
        assertEquals("Hello, how are you?", first.text)
        assertTrue(first.usedFailover)
        assertEquals(3, first.attempts.size)
        assertEquals(AiFailureKind.TIMEOUT, first.attempts[0].failureKind)
        assertEquals(AiFailureKind.RATE_LIMITED, first.attempts[1].failureKind)

        // Verify P1 and P2 circuits opened / rate-limited
        val report = router.getPoolReport().associateBy { it.id }
        assertEquals(ProviderStatus.COOLDOWN, report["p1"]?.status)
        assertEquals(ProviderStatus.RATE_LIMITED, report["p2"]?.status)
        assertEquals(ProviderStatus.ACTIVE, report["p3"]?.status)

        // Second call immediately goes straight to P3 (does NOT re-hammer P1 or P2!)
        val second = router.execute(req("তুমি কেমন আছো?")).getOrThrow()
        assertEquals("p3", second.providerId)
        assertFalse(second.usedFailover)
        assertEquals(1, p1.callCount)
        assertEquals(1, p2.callCount)
        assertEquals(2, p3.callCount)
    }

    @Test
    fun `gradual_halfOpen_recovery_restores_primary_only_after_probe_successes`() = runBlocking {
        var nowMs = 10_000L
        var p1Healthy = false
        val p1 = FakeProvider("p1", "Primary", "m1", priority = 10) {
            if (p1Healthy) Result.success("from-p1")
            else Result.failure(SayanAiException(AiFailureKind.SERVER_UNAVAILABLE, "503"))
        }
        val p2 = FakeProvider("p2", "Secondary", "m2", priority = 20) {
            Result.success("from-p2")
        }
        val router = SayanAiRouter(
            providers = listOf(p1, p2),
            isNetworkOnline = { true },
            policy = FallbackPolicy(
                baseCooldownMs = 30_000L,
                failureThreshold = 1,
                halfOpenProbeCount = 2
            ),
            clockMs = { nowMs }
        )

        // Fail P1 -> P2 handles request; P1 circuit OPEN
        assertEquals("p2", router.execute(req("hi")).getOrThrow().providerId)
        assertEquals(CircuitState.OPEN, router.healthState.value["p1"]?.circuitState)

        // Advance past cooldown -> P1 moves to HALF_OPEN; healthy P2 still runs FIRST (gradual recovery!)
        nowMs += 31_000L
        p1Healthy = true
        val resWhileRecovering = router.execute(req("hi")).getOrThrow()
        assertEquals("p2", resWhileRecovering.providerId)
        assertEquals(CircuitState.HALF_OPEN, router.healthState.value["p1"]?.circuitState)

        // If P2 goes down during recovery, P1 canary probe takes the call and progresses toward CLOSED
        val p2FailRouter = SayanAiRouter(
            providers = listOf(
                p1,
                FakeProvider("p2", "Secondary", "m2", priority = 20) {
                    Result.failure(SayanAiException(AiFailureKind.SERVER_UNAVAILABLE, "503"))
                }
            ),
            isNetworkOnline = { true },
            policy = FallbackPolicy(baseCooldownMs = 1_000L, failureThreshold = 1, halfOpenProbeCount = 2),
            clockMs = { nowMs }
        )
        p1Healthy = false
        assertTrue(p2FailRouter.execute(req("x")).isFailure)
        assertEquals(CircuitState.OPEN, p2FailRouter.healthState.value["p1"]?.circuitState)

        nowMs += 2_000L
        p1Healthy = true
        assertEquals("p1", p2FailRouter.execute(req("probe1")).getOrThrow().providerId)
        assertEquals(CircuitState.HALF_OPEN, p2FailRouter.healthState.value["p1"]?.circuitState)
        assertEquals("p1", p2FailRouter.execute(req("probe2")).getOrThrow().providerId)
        assertEquals(CircuitState.CLOSED, p2FailRouter.healthState.value["p1"]?.circuitState)
    }

    @Test
    fun `all_providers_fail_uses_local_fallback_or_honest_failure`() = runBlocking {
        val p1 = FakeProvider("p1", "P1", "m1", 10) { Result.failure(SayanAiException(AiFailureKind.SERVER_UNAVAILABLE, "503")) }
        val p2 = FakeProvider("p2", "P2", "m2", 20) { Result.failure(SayanAiException(AiFailureKind.RATE_LIMITED, "429")) }
        val router = SayanAiRouter(providers = listOf(p1, p2), isNetworkOnline = { true }, policy = FallbackPolicy(failureThreshold = 1))

        val withLocal = router.execute(req("ami bhalo"), localFallback = { "আমি ভালো" }).getOrThrow()
        assertTrue(withLocal.isLocalFallback)
        assertEquals("আমি ভালো", withLocal.text)
        assertEquals("on-device-local", withLocal.providerId)

        // Reset and verify honest failure when no local fallback applies
        router.resetHealthForTesting()
        val noLocal = router.execute(req("translate complex essay"))
        assertTrue(noLocal.isFailure)
        assertTrue(noLocal.exceptionOrNull()?.message.orEmpty().contains("p1:"))
    }

    @Test
    fun `non_retryable_stops_immediately_and_invalid_credentials_skips_provider`() = runBlocking {
        val p1Malformed = FakeProvider("p1", "P1", "m1", 10) {
            Result.failure(SayanAiException(AiFailureKind.MALFORMED_REQUEST, "400 bad request"))
        }
        val p2Ok = FakeProvider("p2", "P2", "m2", 20) { Result.success("should-not-run") }
        val router1 = SayanAiRouter(providers = listOf(p1Malformed, p2Ok), isNetworkOnline = { true })
        val malformedRes = router1.execute(req("bad"))
        assertTrue(malformedRes.isFailure)
        assertEquals(1, p1Malformed.callCount)
        assertEquals(0, p2Ok.callCount)

        // Invalid credentials on P1 marks P1 UNAVAILABLE and safely skips to P2
        val p1BadAuth = FakeProvider("p1", "P1", "m1", 10) {
            Result.failure(SayanAiException(AiFailureKind.INVALID_CREDENTIALS, "401 unauthorized"))
        }
        val p2Good = FakeProvider("p2", "P2", "m2", 20) { Result.success("ok-from-p2") }
        val router2 = SayanAiRouter(providers = listOf(p1BadAuth, p2Good), isNetworkOnline = { true })
        assertEquals("p2", router2.execute(req("hello")).getOrThrow().providerId)
        assertEquals(ProviderStatus.UNAVAILABLE, router2.getPoolReport().first { it.id == "p1" }.status)
        // Next request must NOT re-call bad-auth P1
        assertEquals("p2", router2.execute(req("world")).getOrThrow().providerId)
        assertEquals(1, p1BadAuth.callCount)
        assertEquals(2, p2Good.callCount)
    }

    @Test
    fun `capability_matrix_skips_non_vision_providers_and_unconfigured_providers`() = runBlocking {
        val unconfigured = FakeProvider("unconf", "Unconfigured", "m0", 5, configured = false) {
            Result.success("should-never-run")
        }
        val textOnly = FakeProvider(
            "deepseek", "DeepSeek", "deepseek-chat", 10,
            capabilities = setOf(SayanAiCapability.TEXT, SayanAiCapability.TRANSLATION)
        ) { Result.success("wrong-no-vision") }
        val visionCapable = FakeProvider(
            "claude", "Anthropic Claude", "claude-3-5-sonnet-latest", 20,
            capabilities = setOf(SayanAiCapability.TEXT, SayanAiCapability.VISION_OCR)
        ) { Result.success("OCR extracted text") }

        val router = SayanAiRouter(providers = listOf(unconfigured, textOnly, visionCapable), isNetworkOnline = { true })
        val res = router.execute(req("Read image text", taskKind = AiTaskKind.MULTIMODAL_VISION_OCR, caps = setOf(SayanAiCapability.VISION_OCR))).getOrThrow()
        assertEquals("claude", res.providerId)
        assertEquals("OCR extracted text", res.text)
        assertEquals(0, unconfigured.callCount)
        assertEquals(0, textOnly.callCount)
        assertEquals(ProviderStatus.NOT_CONFIGURED, router.getPoolReport().first { it.id == "unconf" }.status)
    }

    @Test
    fun `duplicate_side_effect_action_is_blocked_after_ambiguous_failure_and_cached_after_success`() = runBlocking {
        var failP1 = true
        val p1 = FakeProvider("p1", "P1", "m1", 10) {
            if (failP1) Result.failure(SayanAiException(AiFailureKind.TIMEOUT, "timeout after dispatch"))
            else Result.success("sent-once")
        }
        val p2 = FakeProvider("p2", "P2", "m2", 20) { Result.success("double-send-bad") }
        val router = SayanAiRouter(providers = listOf(p1, p2), isNetworkOnline = { true })

        val r1 = router.execute(req("send email", idempotencyKey = "mail-101", isSideEffect = true))
        assertTrue(r1.isFailure)
        assertEquals(0, p2.callCount) // Must NOT replay side-effect on P2!

        val replay = router.execute(req("send email", idempotencyKey = "mail-101", isSideEffect = true))
        assertTrue(replay.isFailure)
        assertEquals(AiFailureKind.DUPLICATE_ACTION_BLOCKED, (replay.exceptionOrNull() as SayanAiException).kind)

        // Successful idempotent request caches result without invoking provider twice
        failP1 = false
        p1.callCount = 0
        router.resetHealthForTesting()
        val ok1 = router.execute(req("send email", idempotencyKey = "mail-102", isSideEffect = true)).getOrThrow()
        val ok2 = router.execute(req("send email", idempotencyKey = "mail-102", isSideEffect = true)).getOrThrow()
        assertEquals(ok1.text, ok2.text)
        assertEquals(1, p1.callCount)
    }

    @Test
    fun `privacy_gate_blocks_sensitive_data_incognito_and_offline_across_all_providers`() = runBlocking {
        val p1 = FakeProvider("p1", "P1", "m1", 10) { Result.success("leak") }
        val p2 = FakeProvider("p2", "P2", "m2", 20) { Result.success("leak") }
        val router = SayanAiRouter(providers = listOf(p1, p2), isNetworkOnline = { true })

        // Incognito blocks all
        assertTrue(router.execute(req("hello", guard = baseGuard(incognito = true))).isFailure)
        // Cloud disabled blocks all
        assertTrue(router.execute(req("hello", guard = baseGuard(allowCloud = false))).isFailure)
        // Password/OTP/credit card blocked across ALL providers
        assertTrue(router.execute(req("my password is SuperSecretPassword123!")).isFailure)
        assertEquals(0, p1.callCount)
        assertEquals(0, p2.callCount)

        // Offline blocks all providers
        val offlineRouter = SayanAiRouter(providers = listOf(p1, p2), isNetworkOnline = { false })
        assertTrue(offlineRouter.execute(req("hello")).isFailure)
        assertEquals(0, p1.callCount)
        assertEquals(0, p2.callCount)
    }

    @Test
    fun `same_task_consistency_and_json_fence_normalization_across_providers`() = runBlocking {
        val jsonPayload = """{"detectedLanguage":"Bangla","messageIntent":"Question","senderAsk":"Meeting time","recommendedTone":"Friendly","replies":[{"label":"Reply 1","tone":"Friendly","language":"Bangla","text":"হ্যাঁ, ৫টায় দেখা হবে।"}]}"""
        val fencedJson = "```json\n$jsonPayload\n```"
        assertEquals(jsonPayload, extractJsonObjectText(fencedJson))

        val prompt = SmartReplyContextDetector.buildPrompt(
            incomingMessage = "ভাই, আজকে বিকেল ৫টায় দেখা হবে তো?",
            isEmailContext = false,
            languageChoice = com.example.core.ai.ReplyLanguageChoice.AUTO,
            styleChoice = com.example.core.ai.ReplyStyleChoice.CASUAL,
            emailIntent = null,
            keyboardLanguageHint = "Bangla"
        )
        val p1 = FakeProvider("gemini", "Gemini", "gemini-4-hydrogen", 10) {
            Result.failure(SayanAiException(AiFailureKind.RATE_LIMITED, "429"))
        }
        val p2 = FakeProvider("openai", "OpenAI", "gpt-4o-mini", 20) {
            Result.success(fencedJson)
        }
        val router = SayanAiRouter(providers = listOf(p1, p2), isNetworkOnline = { true })
        val res = router.execute(
            req(
                prompt = prompt,
                taskKind = AiTaskKind.REPLY_AND_INTENT,
                caps = setOf(SayanAiCapability.SMART_REPLY, SayanAiCapability.STRUCTURED_OUTPUT),
                expectedJson = true
            )
        ).getOrThrow()

        // Same full prompt & context reached fallback provider verbatim
        assertEquals("openai", res.providerId)
        assertEquals(p1.lastPromptSeen, p2.lastPromptSeen)
        assertEquals(jsonPayload, extractJsonObjectText(res.text))

        // Credential guard & HTTP classifier sanity
        assertFalse(ProviderCredentialGuard.isValidKey(""))
        assertFalse(ProviderCredentialGuard.isValidKey("YOUR_API_KEY_HERE"))
        assertTrue(ProviderCredentialGuard.isValidKey("sk-proj-1234567890abcdef"))
        assertEquals(AiFailureKind.INVALID_CREDENTIALS, classifyHttpStatus(401, "unauthorized"))
        assertEquals(AiFailureKind.RATE_LIMITED, classifyHttpStatus(429, "rate limit"))
        assertEquals(AiFailureKind.SERVER_UNAVAILABLE, classifyHttpStatus(503, "unavailable"))
        assertEquals(AiFailureKind.MALFORMED_REQUEST, classifyHttpStatus(400, "bad request"))
    }

    @Test
    fun `live_verified_stays_false_until_real_success_and_transitions_to_active`() = runBlocking {
        var shouldFail = true
        val p1 = FakeProvider("p1", "Primary", "m1", 10) {
            if (shouldFail) Result.failure(SayanAiException(AiFailureKind.SERVER_UNAVAILABLE, "503"))
            else Result.success("OK")
        }
        val router = SayanAiRouter(providers = listOf(p1), isNetworkOnline = { true })

        val before = router.getPoolReport().first { it.id == "p1" }
        assertFalse(before.liveVerified)
        assertEquals(ProviderStatus.LIVE_NOT_TESTED, before.status)

        assertTrue(router.execute(req("ping")).isFailure)
        val afterFail = router.getPoolReport().first { it.id == "p1" }
        assertFalse(afterFail.liveVerified)

        shouldFail = false
        assertTrue(router.execute(req("ping")).isSuccess)
        val afterSuccess = router.getPoolReport().first { it.id == "p1" }
        assertTrue(afterSuccess.liveVerified)
        assertEquals(ProviderStatus.ACTIVE, afterSuccess.status)
    }

    @Test
    fun `default_service_pool_honesty_image_lane_and_privacy_gated_probe_and_refine`() = runBlocking {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val service = com.example.core.ai.GeminiAiService(ctx)

        val pool = service.getProviderPoolReport()
        assertEquals(6, pool.size)
        assertEquals(listOf("gemini-hydrogen", "gemini-flash-lite", "openai", "anthropic-claude", "xai-grok", "deepseek"), pool.map { it.id })
        assertEquals(2, pool.count { it.configured })
        assertEquals(4, pool.count { !it.configured && it.status == ProviderStatus.NOT_CONFIGURED })
        assertEquals(0, pool.count { it.liveVerified })

        val imageLane = service.getImageLaneStatus()
        assertEquals("gemini-nano-banana-2.1", imageLane.modelId)
        assertTrue(SayanAiCapability.IMAGE_GEN in imageLane.capabilities)
        assertFalse(imageLane.liveVerified)
        assertEquals(ProviderStatus.LIVE_NOT_TESTED, imageLane.status)

        // Probe & dictation refine must honor Incognito / Cloud-disabled privacy gates
        val incognitoGuard = baseGuard(incognito = true)
        assertTrue(service.probeProviderPool(incognitoGuard).isFailure)
        assertEquals(null, service.refineDictationTranscript(listOf("hello world"), "English", "English", "", incognitoGuard))

        val cloudOffGuard = baseGuard(allowCloud = false)
        assertTrue(service.probeProviderPool(cloudOffGuard).isFailure)
        assertEquals(null, service.refineDictationTranscript(listOf("hello world"), "English", "English", "", cloudOffGuard))
    }
}

