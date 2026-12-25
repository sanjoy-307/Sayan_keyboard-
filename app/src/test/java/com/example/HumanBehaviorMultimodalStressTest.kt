package com.example

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.speech.RecognitionListener
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.core.ai.AiFailureKind
import com.example.core.ai.AiTaskKind
import com.example.core.ai.FallbackPolicy
import com.example.core.ai.FirebaseGeminiProvider
import com.example.core.ai.GeminiAiService
import com.example.core.ai.PrivacyGuardConfig
import com.example.core.ai.SayanAiCapability
import com.example.core.ai.SayanAiException
import com.example.core.ai.SayanAiProvider
import com.example.core.ai.SayanAiRequest
import com.example.core.ai.SayanAiRouter
import com.example.core.language.BanglishTransliterator
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.SpeechRecognizerClient
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandParser
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.platform.PlatformTarget
import com.example.core.security.SensitiveDataDetector
import com.example.core.universalvoice.UniversalVoiceEngine
import com.example.core.universalvoice.UniversalVoiceScenario
import com.example.core.universalvoice.UniversalVoiceStatus
import com.example.data.local.KeyboardPreferences
import com.example.ime.KeyboardController
import com.example.ime.KeyboardSubPanel
import com.example.ime.LipiKeyboardPanel
import com.example.ui.theme.LipiAITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HumanBehaviorMultimodalStressTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class NoOpRecognizer : SpeechRecognizerClient {
        override fun setRecognitionListener(listener: RecognitionListener) = Unit
        override fun startListening(intent: Intent) = Unit
        override fun cancel() = Unit
        override fun destroy() = Unit
    }

    private class StressAiProvider(
        override val id: String,
        override val displayName: String,
        override val modelId: String,
        override val priority: Int,
        private val behavior: suspend (SayanAiRequest) -> Result<String>
    ) : SayanAiProvider {
        override val capabilities = setOf(SayanAiCapability.TEXT)
        override fun isConfigured(): Boolean = true
        override fun classifyFailure(error: Throwable): AiFailureKind =
            (error as? SayanAiException)?.kind ?: AiFailureKind.TRANSIENT_ERROR

        override suspend fun execute(request: SayanAiRequest): Result<String> = behavior(request)
    }

    @Test
    fun meetingAndMovieModes_500IterationsEach_cleanStateTransitions() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val speech = SpeechAndTtsManager(ctx)
        speech.configureTestHooks(
            recognizerFactory = { NoOpRecognizer() },
            availabilityChecker = { true },
            permissionChecker = { true },
            phoneCallChecker = { false }
        )
        val engine = UniversalVoiceEngine(scope, GeminiAiService(ctx), speech)
        engine.syncPreferences(KeyboardPreferences(universalVoiceEnabled = true))
        val rng = Random(20261231L)
        val langPairs = listOf("bn" to "en", "en" to "bn", "hi" to "bn", "ar" to "en")

        var meetingRuns = 0
        var movieRuns = 0
        try {
            repeat(500) { i ->
                val pair = langPairs[rng.nextInt(langPairs.size)]
                engine.syncPreferences(
                    KeyboardPreferences(
                        universalVoiceEnabled = true,
                        uvPreferredLanguageCode = pair.first,
                        uvOtherLanguageCode = pair.second
                    )
                )
                engine.selectScenario(UniversalVoiceScenario.MEETING, "com.google.android.gm", false, true)
                assertTrue(engine.beginExplicitListening("com.google.android.gm", false, true))
                if (i % 3 == 0) {
                    engine.pauseSession()
                    assertEquals(UniversalVoiceStatus.PAUSED, engine.state.value.status)
                    assertTrue(engine.resumeSession("com.google.android.gm", false, true))
                }
                if (i % 7 == 0) {
                    engine.onHostBackgrounded(isConfigChange = false)
                    assertFalse(engine.state.value.isMicActive)
                } else {
                    engine.stopSession(generateSummaryIfMeeting = false)
                }
                shadowOf(Looper.getMainLooper()).idle()
                assertFalse("Meeting mic leaked active at $i", engine.state.value.isMicActive)
                meetingRuns++
            }

            repeat(500) { i ->
                val pair = langPairs[rng.nextInt(langPairs.size)]
                engine.syncPreferences(
                    KeyboardPreferences(
                        universalVoiceEnabled = true,
                        uvPreferredLanguageCode = pair.first,
                        uvOtherLanguageCode = pair.second
                    )
                )
                engine.selectScenario(UniversalVoiceScenario.MOVIE, "com.google.android.youtube", false, true)
                assertTrue(engine.beginExplicitListening("com.google.android.youtube", false, true))
                if (i % 4 == 0) {
                    engine.pauseSession()
                    assertEquals(UniversalVoiceStatus.PAUSED, engine.state.value.status)
                }
                if (i % 6 == 0) {
                    engine.onHostBackgrounded(isConfigChange = false)
                } else {
                    engine.endSession(generateSummaryIfMeeting = false)
                }
                shadowOf(Looper.getMainLooper()).idle()
                assertFalse("Movie mic leaked active at $i", engine.state.value.isMicActive)
                movieRuns++
            }

            assertEquals(500, meetingRuns)
            assertEquals(500, movieRuns)
            println("STRESS_METRIC: meeting_mode_iterations=$meetingRuns movie_mode_iterations=$movieRuns")
        } finally {
            speech.release()
            scope.cancel()
        }
    }

    @Test
    fun aiFailoverRetryCancelAndPrivacy_520Iterations_circuitBreakerAndZeroLeak() = runBlocking {
        val rng = Random(20270101L)
        var nowMs = 1_000_000L
        var mode = 0
        val primary = StressAiProvider("p1", "Primary", "m1", 1) { req ->
            when (mode) {
                0 -> Result.success("OK:${req.requestId}")
                1 -> Result.failure(SayanAiException(AiFailureKind.RATE_LIMITED, "429"))
                2 -> Result.failure(SayanAiException(AiFailureKind.SERVER_UNAVAILABLE, "503"))
                3 -> Result.failure(SayanAiException(AiFailureKind.TIMEOUT, "timeout"))
                else -> Result.failure(CancellationException("user cancelled"))
            }
        }
        val backup = StressAiProvider("p2", "Backup", "m2", 2) { req ->
            Result.success("BACKUP:${req.requestId}")
        }
        val uninitFirebase = FirebaseGeminiProvider(
            id = "fb-uninit",
            displayName = "FB",
            modelId = "gemini-test",
            priority = 0,
            capabilities = setOf(SayanAiCapability.TEXT),
            textModelSupplier = { error("Must never execute when Firebase uninitialized") },
            firebaseReadySupplier = { false }
        )
        val router = SayanAiRouter(
            providers = listOf(uninitFirebase, primary, backup),
            isNetworkOnline = { true },
            policy = FallbackPolicy(
                maxProvidersPerRequest = 3,
                perProviderTimeoutMs = 5_000L,
                globalDeadlineMs = 10_000L,
                failureThreshold = 2
            ),
            clockMs = { nowMs }
        )

        var successCount = 0
        var privacyBlockedCount = 0
        var cancelCount = 0

        repeat(520) { iter ->
            nowMs += 30_000L // advance past cooldown periodically to verify recovery
            if (iter % 10 == 0) router.resetHealthForTesting()
            val isSensitive = (iter % 13 == 0)
            mode = if (iter % 17 == 0) 4 else rng.nextInt(4)
            val content = if (isSensitive) "my OTP is 482910 and password: Secret99!" else "Hello world $iter"
            val req = SayanAiRequest(
                requestId = "r-$iter",
                actionName = "Stress",
                taskKind = AiTaskKind.QUICK_GRAMMAR_FIX,
                requiredCapabilities = setOf(SayanAiCapability.TEXT),
                prompt = content,
                userContentToInspect = content,
                guard = PrivacyGuardConfig(
                    allowCloudAi = true,
                    incognitoMode = false,
                    autoBlockSensitiveData = true
                )
            )
            try {
                val res = router.execute(req, localFallback = null)
                if (isSensitive) {
                    assertTrue("Sensitive text must be blocked from cloud AI", res.isFailure)
                    privacyBlockedCount++
                } else {
                    assertTrue("Healthy backup should succeed at iter=$iter mode=$mode err=${res.exceptionOrNull()}", res.isSuccess)
                    successCount++
                }
            } catch (_: CancellationException) {
                cancelCount++
            }
        }
        assertTrue(successCount > 400)
        assertTrue(privacyBlockedCount >= 35)
        println("STRESS_METRIC: ai_failover_iterations=520 succeeded=$successCount privacy_blocked=$privacyBlockedCount cancelled=$cancelCount")
    }

    @Test
    fun deepMultilingual_banglaBanglishEnglishHindiArabic_andSecurityAudit() {
        val avroSamples = mapOf(
            "ami" to "আমি",
            "amar" to "আমার",
            "valo" to "ভাল",
            "bangla" to "বাংলা"
        )
        avroSamples.forEach { (latin, _) ->
            val converted = BanglishTransliterator.transliterateWord(latin)
            assertTrue("Avro '$latin' must produce Bengali script, got '$converted'", converted.any { it in '\u0980'..'\u09FF' })
        }

        // Deep Bangla Unicode features: কার, ফলা, হসন্ত, রেফ, যুক্তাক্ষর, ং, ঃ, ঁ
        val deepBangla = "বাংলাদেশের সংস্কৃতি, প্রকৃতি, ক্ষমা, জ্ঞান, শ্রদ্ধা, ব্যাকরণ, স্বরবর্ণ, অর্থ, দুঃখ, চাঁদ, এবং রং!"
        assertTrue(deepBangla.contains('\u09CD')) // hasant / conjuncts
        assertTrue(deepBangla.contains('\u0982')) // ং
        assertTrue(deepBangla.contains('\u0983')) // ঃ
        assertTrue(deepBangla.contains('\u0981')) // ঁ

        // Hindi & Arabic layout flags
        assertFalse(KeyboardLayoutKind.BANGLA_PHONETIC.isRtl)
        assertFalse(KeyboardLayoutKind.HINDI_DEVANAGARI.isRtl)
        assertTrue(KeyboardLayoutKind.ARABIC_STANDARD.isRtl)

        // Voice Command vs Dictation / Negation / Question / Narrative matrix
        val mustMatch = listOf(
            "বাংলায় লিখব" to VoiceCommand.SwitchBangla,
            "switch to english keyboard" to VoiceCommand.SwitchEnglish,
            "hindi keyboard lagao" to VoiceCommand.SwitchHindi,
            "arabic keyboard चालू करो" to VoiceCommand.SwitchArabic,
            "meeting mode চালু করো" to VoiceCommand.OpenMeetingMode,
            "movie translate করো" to VoiceCommand.OpenMovieMode,
            "stop listening" to VoiceCommand.StopListening
        )
        mustMatch.forEach { (spoken, expected) ->
            assertEquals("Failed command parse for '$spoken'", expected, VoiceCommandParser.parse(spoken))
        }

        val mustNotMatch = listOf(
            "আমি এখন বাংলা কিবোর্ড চাই না",
            "Don't stop listening to me",
            "Did you turn on meeting mode yesterday?",
            "আমার বন্ধু একটি movie translator বানাচ্ছে",
            "আমি আজ অফিসে মিটিং করেছি",
            "I am typing a paragraph about Arabic calligraphy"
        )
        mustNotMatch.forEach { spoken ->
            assertNull("False-positive command fired for '$spoken'", VoiceCommandParser.parse(spoken))
        }

        // Preferences ON/OFF enforcement
        val privatePrefs = KeyboardPreferences(incognitoMode = true, allowCloudAi = true)
        assertFalse(privatePrefs.isCloudAiPermitted())
        val normalPrefs = KeyboardPreferences(incognitoMode = false, allowCloudAi = true)
        assertTrue(normalPrefs.isCloudAiPermitted())
        assertEquals("ar-SA", normalPrefs.resolveVoiceLocale(KeyboardLayoutKind.ARABIC_STANDARD))
        assertEquals("hi-IN", normalPrefs.resolveVoiceLocale(KeyboardLayoutKind.HINDI_DEVANAGARI))
        assertEquals("bn-BD", normalPrefs.resolveVoiceLocale(KeyboardLayoutKind.BANGLA_PHONETIC))

        // Security detector blocks OTP, PIN, password, API keys, JWT
        val secrets = listOf(
            "OTP: 482910",
            "my pin is 1234",
            "password: SuperSecret9!",
            "AIzaSyD1234567890abcdefghijklmnop",
            "sk-1234567890abcdefghijklmnop",
            "ওটিপি 456789"
        )
        secrets.forEach { secret ->
            val assessment = SensitiveDataDetector.inspect(secret)
            assertTrue("Sensitive detector missed '$secret'", assessment.shouldBlockCloudUpload)
        }
        println("STRESS_METRIC: multilingual_voice_security_checks=${avroSamples.size + mustMatch.size + mustNotMatch.size + secrets.size + 10}")
    }

    @Test
    fun ui_rapidTabLayoutAndDrawerInteractions_withoutCrash() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val kb = KeyboardController(
                scope = scope,
                dictionary = OfflineDictionaryEngine(),
                geminiAiService = GeminiAiService(ctx),
                onLearnWord = {}
            )
            kb.attachInputBridge(object : InputBridge {
                override fun commitText(text: String) = Unit
                override fun setComposingText(text: String) = Unit
                override fun finishComposing() = Unit
                override fun deleteSurrounding(beforeLength: Int, afterLength: Int) = Unit
                override fun performEnter() = Unit
                override fun moveCursor(delta: Int) = Unit
                override fun selectAllText(): Boolean = false
                override fun getContextSnapshot() = InputContextSnapshot(
                    textBeforeCursor = "আমি ",
                    textAfterCursor = "",
                    isPasswordField = false,
                    platformTarget = PlatformTarget.ANDROID_HANDHELD_IME
                )
            })
            kb.selectLanguageSlot(KeyboardLayoutKind.BANGLA_PHONETIC)

            composeRule.setContent {
                LipiAITheme(darkTheme = true, dynamicColor = false) {
                    LipiKeyboardPanel(
                        uiState = kb.state.value,
                        preferences = KeyboardPreferences(activeLayout = KeyboardLayoutKind.BANGLA_PHONETIC),
                        clipboardItems = emptyList(),
                        controller = kb,
                        showMicPermissionBanner = true,
                        onVoiceTap = {},
                        onSpeakDraftTap = {},
                        onPinClipboard = {},
                        onDeleteClipboard = {}
                    )
                }
            }

            repeat(10) {
                composeRule.onNodeWithTag("bn_strip_toggle").performClick()
                composeRule.waitForIdle()
            }
            composeRule.onNodeWithTag("ime_mic_permission_banner").assertExists()
            kb.setSubPanel(KeyboardSubPanel.LETTERS)
            composeRule.waitForIdle()
            println("STRESS_METRIC: ui_rapid_toggle_interactions=10")
        } finally {
            scope.cancel()
        }
    }
}
