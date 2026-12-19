package com.example

import android.content.Context
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import com.example.core.ai.GeminiAiService
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.security.PrivacyAuditLog
import com.example.core.universalvoice.AudioCaptureCapability
import com.example.core.universalvoice.ConversationDirection
import com.example.core.universalvoice.MovieOutputMode
import com.example.core.universalvoice.PlatformCapabilityManager
import com.example.core.universalvoice.TranslationRetention
import com.example.core.universalvoice.UniversalVoiceEngine
import com.example.core.universalvoice.UniversalVoiceLanguages
import com.example.core.universalvoice.UniversalVoiceMode
import com.example.core.universalvoice.UniversalVoiceScenario
import com.example.core.universalvoice.UniversalVoiceStatus
import com.example.core.universalvoice.VoiceProfile
import com.example.data.local.KeyboardPreferences
import com.example.data.local.LipiPreferencesRepository
import com.example.ime.KeyboardController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UniversalVoiceTest {

    private class FakeInputBridge(
        var text: String = "",
        var isPassword: Boolean = false
    ) : InputBridge {
        override fun commitText(text: String) {
            this.text += text
        }

        override fun setComposingText(text: String) {}
        override fun finishComposing() {}
        override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
            if (beforeLength > 0 && text.isNotEmpty()) {
                text = text.dropLast(beforeLength.coerceAtMost(text.length))
            }
        }

        override fun performEnter() {
            text += "\n"
        }

        override fun moveCursor(delta: Int) {}

        override fun getContextSnapshot(): InputContextSnapshot = InputContextSnapshot(
            textBeforeCursor = text,
            textAfterCursor = "",
            isPasswordField = isPassword
        )
    }

    private fun newEngine(ctx: Context): Triple<CoroutineScope, UniversalVoiceEngine, SpeechAndTtsManager> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val speechTts = SpeechAndTtsManager(ctx)
        val engine = UniversalVoiceEngine(scope, GeminiAiService(ctx), speechTts)
        return Triple(scope, engine, speechTts)
    }

    @Test
    fun `uv_01_platform_capability_honest_reporting`() {
        val phoneCap = PlatformCapabilityManager.evaluateCapability(
            scenario = UniversalVoiceScenario.PHONE_CALL,
            hasMicPermission = true
        )
        assertEquals(AudioCaptureCapability.HOST_RESTRICTED, phoneCap.level)
        assertTrue(phoneCap.headline.contains("Direct Call Translation Unavailable"))

        val activeCallCap = PlatformCapabilityManager.evaluateCapability(
            scenario = UniversalVoiceScenario.CONVERSATION,
            isInPhoneCall = true,
            hasMicPermission = true
        )
        assertEquals(AudioCaptureCapability.HOST_RESTRICTED, activeCallCap.level)

        val netflixCap = PlatformCapabilityManager.evaluateCapability(
            scenario = UniversalVoiceScenario.MOVIE_VIDEO,
            hostPackageName = "com.netflix.mediaclient",
            hasMicPermission = true
        )
        assertEquals(AudioCaptureCapability.HOST_RESTRICTED, netflixCap.level)

        val whatsappCap = PlatformCapabilityManager.evaluateCapability(
            scenario = UniversalVoiceScenario.SUPPORTED_APP,
            hostPackageName = "com.whatsapp",
            hasMicPermission = true
        )
        assertEquals(AudioCaptureCapability.ALTERNATIVE_MODE, whatsappCap.level)

        val telegramCap = PlatformCapabilityManager.evaluateCapability(
            scenario = UniversalVoiceScenario.SUPPORTED_APP,
            hostPackageName = "org.telegram.messenger",
            hasMicPermission = true
        )
        assertEquals(AudioCaptureCapability.ALTERNATIVE_MODE, telegramCap.level)

        val bankCap = PlatformCapabilityManager.evaluateCapability(
            scenario = UniversalVoiceScenario.CONVERSATION,
            hostPackageName = "com.bkash.customerapp",
            hasMicPermission = true
        )
        assertEquals(AudioCaptureCapability.HOST_RESTRICTED, bankCap.level)

        val passwordCap = PlatformCapabilityManager.evaluateCapability(
            scenario = UniversalVoiceScenario.CONVERSATION,
            isPasswordProtected = true,
            hasMicPermission = true
        )
        assertEquals(AudioCaptureCapability.HOST_RESTRICTED, passwordCap.level)

        val noMicCap = PlatformCapabilityManager.evaluateCapability(
            scenario = UniversalVoiceScenario.CONVERSATION,
            hasMicPermission = false
        )
        assertEquals(AudioCaptureCapability.ALTERNATIVE_MODE, noMicCap.level)

        val cameraCap = PlatformCapabilityManager.evaluateCapability(
            scenario = UniversalVoiceScenario.CAMERA_CONVERSATION,
            hasMicPermission = false
        )
        assertEquals(AudioCaptureCapability.DIRECT_AVAILABLE, cameraCap.level)

        val offlineCap = PlatformCapabilityManager.evaluateCapability(
            scenario = UniversalVoiceScenario.CONVERSATION,
            hasMicPermission = true,
            isCloudAiPermitted = false
        )
        assertEquals(AudioCaptureCapability.ALTERNATIVE_MODE, offlineCap.level)

        val directCap = PlatformCapabilityManager.evaluateCapability(
            scenario = UniversalVoiceScenario.CONVERSATION,
            hasMicPermission = true,
            isCloudAiPermitted = true
        )
        assertEquals(AudioCaptureCapability.DIRECT_AVAILABLE, directCap.level)
    }

    @Test
    fun `uv_02_language_detection_multilingual_and_rtl`() {
        assertEquals("bn", UniversalVoiceLanguages.resolveDetectedLanguage("আমি আজকে অফিসে যাব").code)
        assertEquals("en", UniversalVoiceLanguages.resolveDetectedLanguage("Hello, how are you today?").code)
        assertEquals("bn-Latn", UniversalVoiceLanguages.resolveDetectedLanguage("ami bangla bhalobashi").code)
        assertEquals("hi", UniversalVoiceLanguages.resolveDetectedLanguage("नमस्ते आप कैसे हैं").code)

        val arabic = UniversalVoiceLanguages.resolveDetectedLanguage("مرحبا كيف حالك")
        assertEquals("ar", arabic.code)
        assertTrue(arabic.isRtl)

        assertEquals("ja", UniversalVoiceLanguages.resolveDetectedLanguage("こんにちは元気ですか").code)
        assertEquals("zh", UniversalVoiceLanguages.resolveDetectedLanguage("你好世界").code)
        assertEquals("ko", UniversalVoiceLanguages.resolveDetectedLanguage("안녕하세요").code)
        assertEquals("ru", UniversalVoiceLanguages.resolveDetectedLanguage("Привет как дела").code)
    }

    @Test
    fun `uv_03_engine_lifecycle_guards_and_no_raw_audit_leak`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val originalMode = audioManager.mode
        val (scope, engine, _) = newEngine(ctx)

        try {
            assertEquals(UniversalVoiceStatus.OFF, engine.state.value.status)

            engine.markReady(hasMicPermission = true)
            assertEquals(UniversalVoiceStatus.READY, engine.state.value.status)

            // Password field strictly blocked
            assertFalse(engine.beginExplicitListening(isPasswordProtected = true, hasMicPermission = true))
            assertTrue(engine.state.value.errorMessage.orEmpty().contains("password", ignoreCase = true))

            // Missing mic permission strictly blocked
            assertFalse(engine.beginExplicitListening(hasMicPermission = false))
            assertTrue(engine.state.value.errorMessage.orEmpty().contains("permission", ignoreCase = true))

            // Active carrier call strictly blocked
            audioManager.mode = AudioManager.MODE_IN_CALL
            assertFalse(engine.beginExplicitListening(hasMicPermission = true))
            assertTrue(engine.state.value.errorMessage.orEmpty().contains("Direct Call Translation Unavailable"))
            audioManager.mode = originalMode

            // Offline Bangla -> Banglish translation + sensitive masking check
            val secretPhrase = "আমার ওটিপি কোড 482910 দয়া করে কাউকে দেবেন না"
            engine.syncPreferences(
                KeyboardPreferences(
                    allowCloudAi = false,
                    uvPreferredLanguageCode = "bn",
                    uvOtherLanguageCode = "bn-Latn",
                    uvAutoDetectLanguage = true,
                    uvTwoWayEnabled = true,
                    uvHistoryRetention = TranslationRetention.DELETE_AFTER_SESSION
                )
            )
            engine.setDirection(ConversationDirection.USER_TO_OTHER)
            engine.translateUtterance(rawText = secretPhrase, speakResult = false)

            val st = engine.state.value
            assertEquals(UniversalVoiceStatus.TRANSLATING, st.status)
            assertTrue(st.lastOriginalText.contains("REDACTED") || !st.lastOriginalText.contains("482910"))
            assertTrue(st.segments.isNotEmpty())
            assertTrue(st.segments.last().originalText.contains("REDACTED") || !st.segments.last().originalText.contains("482910"))

            // PrivacyAuditLog must never record raw spoken text
            assertTrue(
                PrivacyAuditLog.entries.value.none {
                    it.detail.contains("482910") || it.detail.contains("ওটিপি")
                }
            )

            // Same-language passthrough masks sensitive data in live subtitle
            engine.syncPreferences(
                KeyboardPreferences(
                    allowCloudAi = false,
                    uvPreferredLanguageCode = "en",
                    uvOtherLanguageCode = "en",
                    uvAutoDetectLanguage = true,
                    uvTwoWayEnabled = false
                )
            )
            engine.translateUtterance(rawText = "My OTP is 987654", speakResult = false)
            assertFalse("Subtitle must not expose unmasked OTP", engine.state.value.lastTranslatedText.contains("987654"))

            // Stop transitions back to READY and DELETE_AFTER_SESSION wipes segments
            engine.stopSession(generateSummaryIfMeeting = false)
            assertEquals(UniversalVoiceStatus.READY, engine.state.value.status)
            assertTrue(engine.state.value.segments.isEmpty())

            // Full shutdown transitions to OFF
            engine.turnOffCompletely()
            assertEquals(UniversalVoiceStatus.OFF, engine.state.value.status)
        } finally {
            audioManager.mode = originalMode
            engine.release()
            scope.cancel()
        }
    }

    @Test
    fun `uv_04_meeting_speaker_rotation_summary_retention_and_delete`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val (scope, engine, _) = newEngine(ctx)

        try {
            // Case A: DELETE_AFTER_SESSION produces summary but does not retain in history
            engine.syncPreferences(
                KeyboardPreferences(
                    allowCloudAi = false,
                    uvPreferredLanguageCode = "bn",
                    uvOtherLanguageCode = "bn-Latn",
                    uvTwoWayEnabled = true,
                    uvHistoryRetention = TranslationRetention.DELETE_AFTER_SESSION
                )
            )
            engine.selectScenario(UniversalVoiceScenario.MEETING, hostPackageName = "us.zoom.videomeetings")
            assertEquals("Speaker 1", engine.state.value.activeSpeakerLabel)
            engine.rotateNextSpeaker()
            assertEquals("Speaker 2", engine.state.value.activeSpeakerLabel)

            engine.translateUtterance("ami kal report submit korbo", speakResult = false)
            engine.stopSession(generateSummaryIfMeeting = true)

            val afterDeleteSession = engine.state.value
            val summary = afterDeleteSession.latestSessionSummary
            assertNotNull(summary)
            requireNotNull(summary)
            assertTrue(summary.summary.isNotBlank())
            assertTrue(summary.keyPoints.isNotEmpty())
            assertTrue(summary.actionItems.isNotEmpty())
            assertTrue(afterDeleteSession.savedSessionHistory.isEmpty())

            // Case B: HOUR_1 keeps session in encrypted history until deleted
            engine.syncPreferences(
                KeyboardPreferences(
                    allowCloudAi = false,
                    uvPreferredLanguageCode = "bn",
                    uvOtherLanguageCode = "bn-Latn",
                    uvTwoWayEnabled = true,
                    uvHistoryRetention = TranslationRetention.HOUR_1
                )
            )
            engine.selectScenario(UniversalVoiceScenario.MEETING)
            engine.translateUtterance("ami meeting e achhi", speakResult = false)
            engine.stopSession(generateSummaryIfMeeting = true)

            assertEquals(1, engine.state.value.savedSessionHistory.size)
            val savedId = engine.state.value.savedSessionHistory.first().id
            assertEquals(TranslationRetention.HOUR_1, engine.state.value.savedSessionHistory.first().retention)

            engine.deleteSessionHistory(savedId)
            assertTrue(engine.state.value.savedSessionHistory.isEmpty())
        } finally {
            engine.release()
            scope.cancel()
        }
    }

    @Test
    fun `uv_05_stale_host_epoch_rejects_translated_insert`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val controller = KeyboardController(
                scope = scope,
                dictionary = OfflineDictionaryEngine(),
                geminiAiService = GeminiAiService(ctx),
                onLearnWord = {}
            )
            val hostA = FakeInputBridge()
            controller.attachInputBridge(hostA)
            val epochA = controller.currentHostAttachEpoch()

            // Valid insert while on host A
            assertTrue(controller.insertTranslatedIfHostUnchanged("স্বাগতম", epochA))
            assertTrue(hostA.text.contains("স্বাগতম"))

            // Switch to host B (password/other chat)
            val hostB = FakeInputBridge()
            controller.attachInputBridge(hostB)

            // Stale insert targeting epoch A must be rejected
            assertFalse(controller.insertTranslatedIfHostUnchanged("stale translation", epochA))
            assertEquals("", hostB.text)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `uv_06_preferences_repository_round_trip_universal_voice_fields`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = LipiPreferencesRepository(ctx)
        try {
            val custom = KeyboardPreferences(
                universalVoiceMode = UniversalVoiceMode.MANUAL,
                uvPreferredLanguageCode = "ar",
                uvOtherLanguageCode = "ja",
                uvMyLanguagesCsv = "ar,ja,bn",
                uvAutoDetectLanguage = false,
                uvTwoWayEnabled = false,
                uvSubtitleEnabled = false,
                uvVoiceProfile = VoiceProfile.ENERGETIC,
                uvVoiceSpeed = 1.5f,
                uvMovieOutputMode = MovieOutputMode.SUBTITLE_ONLY,
                uvSpeakerIdEnabled = false,
                uvHistoryRetention = TranslationRetention.MINUTES_15,
                uvFloatingBubbleEnabled = true
            )
            repo.update { custom }
            ShadowLooper.idleMainLooper()

            val loaded = repo.preferences.first()
            assertEquals(UniversalVoiceMode.MANUAL, loaded.universalVoiceMode)
            assertEquals("ar", loaded.uvPreferredLanguageCode)
            assertEquals("ja", loaded.uvOtherLanguageCode)
            assertEquals("ar,ja,bn", loaded.uvMyLanguagesCsv)
            assertFalse(loaded.uvAutoDetectLanguage)
            assertFalse(loaded.uvTwoWayEnabled)
            assertFalse(loaded.uvSubtitleEnabled)
            assertEquals(VoiceProfile.ENERGETIC, loaded.uvVoiceProfile)
            assertEquals(1.5f, loaded.uvVoiceSpeed, 0.001f)
            assertEquals(MovieOutputMode.SUBTITLE_ONLY, loaded.uvMovieOutputMode)
            assertFalse(loaded.uvSpeakerIdEnabled)
            assertEquals(TranslationRetention.MINUTES_15, loaded.uvHistoryRetention)
            assertTrue(loaded.uvFloatingBubbleEnabled)
        } finally {
            repo.update { KeyboardPreferences() }
            ShadowLooper.idleMainLooper()
        }
    }
}
