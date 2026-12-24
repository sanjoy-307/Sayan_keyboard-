package com.example

import com.example.core.ai.AdoptionStage
import com.example.core.ai.AiFailureKind
import com.example.core.ai.AiTaskKind
import com.example.core.ai.AuthorizedProviderDescriptor
import com.example.core.ai.CircuitState
import com.example.core.ai.CostPolicy
import com.example.core.ai.CostTier
import com.example.core.ai.FallbackPolicy
import com.example.core.ai.PrivacyGuardConfig
import com.example.core.ai.ProviderAdoptionPipeline
import com.example.core.ai.ProviderRole
import com.example.core.ai.ProviderStatus
import com.example.core.ai.SayanAiCapability
import com.example.core.ai.SayanAiException
import com.example.core.ai.SayanAiProvider
import com.example.core.ai.SayanAiRequest
import com.example.core.ai.SayanAiRouter
import com.example.core.ai.UniversalProviderCatalog
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UniversalMultiAiOrchestrationTest {

    private val allowCloudGuard = PrivacyGuardConfig(
        incognitoMode = false,
        allowCloudAi = true,
        autoBlockSensitiveData = true
    )

    private class ScriptedProvider(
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
            SayanAiCapability.CODING
        ),
        override val supportedLanguages: Set<String> = setOf("bn", "en", "hi"),
        override val costTier: CostTier = CostTier.MEDIUM,
        private val authorized: Boolean = true,
        private val configured: Boolean = true,
        private val handler: suspend (SayanAiRequest) -> Result<String>
    ) : SayanAiProvider {
        var callCount: Int = 0
        var lastRequest: SayanAiRequest? = null

        override fun isAuthorized(): Boolean = authorized
        override fun isConfigured(): Boolean = configured
        override fun isLiveVerified(): Boolean = false
        override fun classifyFailure(error: Throwable): AiFailureKind =
            (error as? SayanAiException)?.kind ?: AiFailureKind.TRANSIENT_ERROR

        override suspend fun execute(request: SayanAiRequest): Result<String> {
            callCount++
            lastRequest = request
            return handler(request)
        }
    }

    private fun sampleRequest(
        id: String = "req-1",
        caps: Set<SayanAiCapability> = setOf(SayanAiCapability.TEXT),
        taskKind: AiTaskKind = AiTaskKind.QUICK_GRAMMAR_FIX,
        targetLang: String = "bn",
        prompt: String = "Translate greeting to polite Bangla"
    ) = SayanAiRequest(
        requestId = id,
        actionName = "test_action",
        taskKind = taskKind,
        requiredCapabilities = caps,
        prompt = prompt,
        userContentToInspect = prompt,
        targetLanguageCode = targetLang,
        guard = allowCloudGuard
    )

    @Test
    fun dynamicRouting_lowestCost_prefersLowTierOverHigherPriorityHighTier() = runBlocking {
        val high = ScriptedProvider("p-high", "High", "m-high", priority = 10, costTier = CostTier.HIGH) {
            Result.success("from-high")
        }
        val low = ScriptedProvider("p-low", "Low", "m-low", priority = 50, costTier = CostTier.LOW) {
            Result.success("from-low")
        }
        val router = SayanAiRouter(
            providers = listOf(high, low),
            isNetworkOnline = { true },
            policy = FallbackPolicy(costPolicy = CostPolicy.LOWEST_COST)
        )

        val res = router.execute(sampleRequest()).getOrThrow()
        assertEquals("p-low", res.providerId)
        assertEquals(0, high.callCount)
        assertEquals(1, low.callCount)
        val report = router.getPoolReport().associateBy { it.id }
        assertEquals(ProviderRole.PRIMARY, report.getValue("p-low").currentRole)
        assertEquals(ProviderRole.SECONDARY, report.getValue("p-high").currentRole)
    }

    @Test
    fun dynamicRouting_fastest_prefersLowerLatencyProvider() = runBlocking {
        var now = 1_000L
        val slow = ScriptedProvider("p-slow", "Slow", "m-slow", priority = 10, costTier = CostTier.MEDIUM) {
            now += 1_800L
            Result.success("from-slow")
        }
        val fast = ScriptedProvider("p-fast", "Fast", "m-fast", priority = 20, costTier = CostTier.MEDIUM) {
            now += 120L
            Result.success("from-fast")
        }
        val router = SayanAiRouter(
            providers = listOf(slow, fast),
            isNetworkOnline = { true },
            policy = FallbackPolicy(costPolicy = CostPolicy.FASTEST),
            clockMs = { now }
        )

        // Warm up slow first (priority tie-break at 0ms avg latency)
        assertEquals("p-slow", router.execute(sampleRequest("w1")).getOrThrow().providerId)
        // Temporarily make slow fail once so fast gets a measurement
        val fastRouter = SayanAiRouter(
            providers = listOf(
                ScriptedProvider("p-a", "A", "m-a", priority = 10) {
                    if (now < 1_500L) {
                        now += 3_000L
                        Result.success("slow-ok")
                    } else {
                        now += 3_000L
                        Result.success("slow-ok-2")
                    }
                },
                ScriptedProvider("p-b", "B", "m-b", priority = 20) {
                    now += 80L
                    Result.success("fast-ok")
                }
            ),
            isNetworkOnline = { true },
            policy = FallbackPolicy(costPolicy = CostPolicy.FASTEST),
            clockMs = { now }
        )

        // After p-a records 3000ms avg latency, p-b (0ms unmeasured/faster) should be ranked ahead
        val first = fastRouter.execute(sampleRequest("r1")).getOrThrow()
        assertEquals("p-a", first.providerId)
        val second = fastRouter.execute(sampleRequest("r2")).getOrThrow()
        assertEquals("p-b", second.providerId)
        val third = fastRouter.execute(sampleRequest("r3")).getOrThrow()
        assertEquals("p-b", third.providerId)

        val report = fastRouter.getPoolReport().associateBy { it.id }
        assertTrue(report.getValue("p-a").avgLatencyMs >= 3_000L)
        assertTrue(report.getValue("p-b").avgLatencyMs <= 200L)
    }

    @Test
    fun dynamicRouting_highestReliability_demotesFlakyProvider() = runBlocking {
        var flakyShouldFail = true
        val flaky = ScriptedProvider("p-flaky", "Flaky", "m-1", priority = 10) {
            if (flakyShouldFail) {
                Result.failure(SayanAiException(AiFailureKind.SERVER_UNAVAILABLE, "503 backend down"))
            } else {
                Result.success("flaky-recovered")
            }
        }
        val steady = ScriptedProvider("p-steady", "Steady", "m-2", priority = 30) {
            Result.success("steady-ok")
        }
        var now = 10_000L
        val router = SayanAiRouter(
            providers = listOf(flaky, steady),
            isNetworkOnline = { true },
            policy = FallbackPolicy(
                failureThreshold = 1,
                baseCooldownMs = 5_000L,
                halfOpenProbeCount = 1,
                costPolicy = CostPolicy.HIGHEST_RELIABILITY
            ),
            clockMs = { now }
        )

        // Flaky fails -> failover to steady
        val r1 = router.execute(sampleRequest("f1")).getOrThrow()
        assertEquals("p-steady", r1.providerId)
        assertTrue(r1.usedFailover)

        // Advance past cooldown -> flaky becomes HALF_OPEN & steady stays PRIMARY
        now += 6_000L
        val midReport = router.getPoolReport().associateBy { it.id }
        assertEquals(ProviderRole.PRIMARY, midReport.getValue("p-steady").currentRole)
        assertTrue(midReport.getValue("p-flaky").reliabilityScore < midReport.getValue("p-steady").reliabilityScore)

        flakyShouldFail = false
        val r2 = router.execute(sampleRequest("f2")).getOrThrow()
        assertEquals("p-steady", r2.providerId)
        assertEquals(ProviderStatus.ACTIVE, router.getPoolReport().first { it.id == "p-steady" }.status)
    }

    @Test
    fun codingCapability_skipsNonCodingProviders() = runBlocking {
        val textOnly = ScriptedProvider(
            id = "p-text",
            displayName = "TextOnly",
            modelId = "m-text",
            priority = 10,
            capabilities = setOf(SayanAiCapability.TEXT, SayanAiCapability.TRANSLATION)
        ) { Result.success("wrong-provider") }

        val coder = ScriptedProvider(
            id = "p-coder",
            displayName = "Coder",
            modelId = "m-code",
            priority = 50,
            capabilities = setOf(SayanAiCapability.TEXT, SayanAiCapability.CODING)
        ) { Result.success("fun greet() = \"Hello\"") }

        val router = SayanAiRouter(listOf(textOnly, coder), isNetworkOnline = { true })
        val res = router.execute(
            sampleRequest(id = "code-1", caps = setOf(SayanAiCapability.CODING))
        ).getOrThrow()

        assertEquals("p-coder", res.providerId)
        assertEquals(0, textOnly.callCount)
        assertEquals(1, coder.callCount)
    }

    @Test
    fun diagnosticReport_populatesAllTelemetryFieldsIncludingRateLimitAndFailureReason() = runBlocking {
        var now = 50_000L
        val limited = ScriptedProvider("p-429", "RateLimited", "m-429", priority = 10, costTier = CostTier.LOW) {
            Result.failure(SayanAiException(AiFailureKind.RATE_LIMITED, "HTTP 429 quota exceeded"))
        }
        val healthy = ScriptedProvider("p-ok", "Healthy", "m-ok", priority = 20, costTier = CostTier.HIGH) {
            now += 150L
            Result.success("ok")
        }
        val unauth = ScriptedProvider(
            id = "p-unauth",
            displayName = "Unauthorized",
            modelId = "m-u",
            priority = 30,
            authorized = false
        ) { Result.success("should-never-run") }
        val router = SayanAiRouter(
            providers = listOf(limited, healthy, unauth),
            isNetworkOnline = { true },
            policy = FallbackPolicy(rateLimitCooldownMs = 60_000L),
            clockMs = { now }
        )

        val res = router.execute(sampleRequest("diag-1")).getOrThrow()
        assertEquals("p-ok", res.providerId)

        val byId = router.getPoolReport().associateBy { it.id }
        val limitedEntry = byId.getValue("p-429")
        assertTrue(limitedEntry.isRateLimited)
        assertEquals("HTTP 429 quota exceeded", limitedEntry.rateLimitReason)
        assertEquals("HTTP 429 quota exceeded", limitedEntry.lastFailureReason)
        assertEquals(1, limitedEntry.totalFailures)
        assertEquals(0, limitedEntry.totalSuccesses)
        assertEquals(50_000L, limitedEntry.lastFailureMs)
        assertEquals(59_850L, limitedEntry.remainingCooldownMs)
        assertEquals(ProviderRole.COOLING_DOWN, limitedEntry.currentRole)
        assertEquals(CostTier.LOW, limitedEntry.costTier)

        val okEntry = byId.getValue("p-ok")
        assertEquals(ProviderRole.PRIMARY, okEntry.currentRole)
        assertEquals(1, okEntry.totalSuccesses)
        assertTrue(okEntry.liveVerified)
        assertEquals(now, okEntry.lastSuccessMs)
        assertEquals(CostTier.HIGH, okEntry.costTier)
        assertEquals(setOf("bn", "en", "hi"), okEntry.supportedLanguages)

        val unauthEntry = byId.getValue("p-unauth")
        assertFalse(unauthEntry.authorized)
        assertEquals(ProviderRole.UNAUTHORIZED, unauthEntry.currentRole)
        assertEquals(0, unauth.callCount)
    }

    @Test
    fun eightStageAdoptionPipeline_happyPathPassesAllStagesAndJoinsRouter() = runBlocking {
        val descriptor = AuthorizedProviderDescriptor(
            id = "groq-test",
            displayName = "Groq Llama Test",
            modelId = "llama-3.3-70b-versatile",
            priority = 25,
            endpointUrl = "https://api.groq.com/openai/v1/chat/completions",
            capabilities = setOf(SayanAiCapability.TEXT, SayanAiCapability.CODING),
            costTier = CostTier.LOW,
            verifiedByAdmin = true
        )
        val report = ProviderAdoptionPipeline.adopt(
            descriptor = descriptor,
            apiKeySupplier = { "valid-test-token-123456" },
            requiredCapabilities = setOf(SayanAiCapability.TEXT, SayanAiCapability.CODING),
            healthCheck = { Result.success(Unit) },
            liveTestProbe = { Result.success("OK") },
            requireLiveProbe = true
        )

        assertTrue(report.adopted)
        assertNull(report.failedStage)
        assertNotNull(report.registeredProvider)
        assertEquals(AdoptionStage.entries, report.stages.map { it.stage })
        assertTrue(report.stages.all { it.passed })
    }

    @Test
    fun eightStageAdoptionPipeline_stopsAtEachInvalidStage() = runBlocking {
        val base = AuthorizedProviderDescriptor(
            id = "future-ai",
            displayName = "Future AI",
            modelId = "future-1",
            priority = 40,
            endpointUrl = "https://api.example.com/v1/chat/completions",
            capabilities = setOf(SayanAiCapability.TEXT),
            verifiedByAdmin = true
        )

        // Stage 1: DISCOVER
        val s1 = ProviderAdoptionPipeline.adopt(base.copy(id = " "), { "valid-key-999999" })
        assertFalse(s1.adopted)
        assertEquals(AdoptionStage.DISCOVER, s1.failedStage)

        // Stage 2: VERIFY (unverified, HTTP, localhost)
        assertEquals(
            AdoptionStage.VERIFY,
            ProviderAdoptionPipeline.adopt(base.copy(verifiedByAdmin = false), { "valid-key-999999" }).failedStage
        )
        assertEquals(
            AdoptionStage.VERIFY,
            ProviderAdoptionPipeline.adopt(base.copy(endpointUrl = "http://api.example.com/v1/chat"), { "valid-key-999999" }).failedStage
        )
        assertEquals(
            AdoptionStage.VERIFY,
            ProviderAdoptionPipeline.adopt(base.copy(endpointUrl = "https://localhost:8443/v1/chat"), { "valid-key-999999" }).failedStage
        )

        // Stage 3: AUTHORIZE
        assertEquals(
            AdoptionStage.AUTHORIZE,
            ProviderAdoptionPipeline.adopt(base, { "REPLACE_ME" }).failedStage
        )

        // Stage 4: CAPABILITY_CHECK
        assertEquals(
            AdoptionStage.CAPABILITY_CHECK,
            ProviderAdoptionPipeline.adopt(
                base,
                { "valid-key-999999" },
                requiredCapabilities = setOf(SayanAiCapability.VISION_OCR)
            ).failedStage
        )

        // Stage 5: HEALTH_CHECK
        assertEquals(
            AdoptionStage.HEALTH_CHECK,
            ProviderAdoptionPipeline.adopt(
                base,
                { "valid-key-999999" },
                healthCheck = { Result.failure(IllegalStateException("DNS failed")) }
            ).failedStage
        )

        // Stage 6: LIVE_TEST
        assertEquals(
            AdoptionStage.LIVE_TEST,
            ProviderAdoptionPipeline.adopt(
                base,
                { "valid-key-999999" },
                liveTestProbe = null,
                requireLiveProbe = true
            ).failedStage
        )
        assertEquals(
            AdoptionStage.LIVE_TEST,
            ProviderAdoptionPipeline.adopt(
                base,
                { "valid-key-999999" },
                liveTestProbe = { Result.failure(IllegalStateException("502 Bad Gateway")) },
                requireLiveProbe = true
            ).failedStage
        )
    }

    @Test
    fun universalCatalog_lists22UniqueEcosystemsWithHonestAdapterReadiness() {
        val entries = UniversalProviderCatalog.allEcosystems
        assertEquals(22, entries.size)
        assertEquals(entries.size, entries.map { it.id }.toSet().size)
        val byId = entries.associateBy { it.id }
        assertFalse(byId.getValue("amazon-bedrock").adapterReady)
        assertFalse(byId.getValue("ibm-watsonx").adapterReady)
        assertTrue(byId.getValue("openai").adapterReady)
        assertTrue(byId.getValue("anthropic-claude").adapterReady)
        assertTrue(byId.getValue("groq").adapterReady)
    }

    @Test
    fun failoverTimeoutAndHalfOpenRecovery_preserveLanguageAndTaskContract() = runBlocking {
        var now = 1_000L
        var p1Mode = "TIMEOUT"
        var p2Mode = "FAIL"

        val p1 = ScriptedProvider("p1", "Provider 1", "m1", priority = 10) {
            when (p1Mode) {
                "TIMEOUT" -> {
                    delay(500L)
                    Result.success("too-late")
                }
                else -> Result.success("""{"reply":"নমস্কার","lang":"bn"}""")
            }
        }
        val p2 = ScriptedProvider("p2", "Provider 2", "m2", priority = 20) {
            if (p2Mode == "FAIL") {
                Result.failure(SayanAiException(AiFailureKind.SERVER_UNAVAILABLE, "503"))
            } else {
                Result.success("""{"reply":"নমস্কার","lang":"bn"}""")
            }
        }
        val p3 = ScriptedProvider("p3", "Provider 3", "m3", priority = 30) {
            Result.success("""{"reply":"নমস্কার","lang":"bn"}""")
        }

        val router = SayanAiRouter(
            providers = listOf(p1, p2, p3),
            isNetworkOnline = { true },
            policy = FallbackPolicy(
                perProviderTimeoutMs = 80L,
                globalDeadlineMs = 2_000L,
                failureThreshold = 1,
                baseCooldownMs = 10_000L,
                halfOpenProbeCount = 1
            ),
            clockMs = { now }
        )

        // TEST 5, 6, 8, 12: p1 timeout -> p2 fail -> p3 success, preferred language preserved
        val req = sampleRequest(id = "chain-1", targetLang = "bn")
        val first = router.execute(req).getOrThrow()
        assertEquals("p3", first.providerId)
        assertTrue(first.usedFailover)
        assertEquals("bn", p3.lastRequest?.targetLanguageCode)
        assertEquals(listOf("p1", "p2", "p3"), first.attempts.map { it.providerId })
        assertEquals(AiFailureKind.TIMEOUT, first.attempts[0].failureKind)

        // TEST 10: All unavailable keeps local core alive, then cooldown elapses -> HALF_OPEN -> CLOSED
        now += 11_000L
        val soleRouter = SayanAiRouter(
            providers = listOf(p1),
            isNetworkOnline = { true },
            policy = FallbackPolicy(
                perProviderTimeoutMs = 80L,
                globalDeadlineMs = 1_000L,
                failureThreshold = 1,
                baseCooldownMs = 5_000L,
                halfOpenProbeCount = 1
            ),
            clockMs = { now }
        )
        p1Mode = "TIMEOUT"
        val fallbackResp = soleRouter.execute(
            sampleRequest(id = "all-down"),
            localFallback = { "LOCAL_CORE_OK" }
        ).getOrThrow()
        assertTrue(fallbackResp.isLocalFallback)
        assertEquals("LOCAL_CORE_OK", fallbackResp.text)
        assertEquals(CircuitState.OPEN, soleRouter.getPoolReport().first { it.id == "p1" }.circuitState)

        now += 6_000L
        p1Mode = "OK"
        val recovered = soleRouter.execute(sampleRequest(id = "recover-1")).getOrThrow()
        assertEquals("p1", recovered.providerId)
        assertEquals(CircuitState.CLOSED, soleRouter.getPoolReport().first { it.id == "p1" }.circuitState)

        // TEST 11: Same-task contract consistency across p1 and p3
        assertEquals(first.text, recovered.text)
    }
}
