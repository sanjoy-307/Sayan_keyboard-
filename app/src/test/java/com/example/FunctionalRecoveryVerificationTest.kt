package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.core.ai.GeminiAiService
import com.example.core.ai.SmartReplyContextDetector
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.universalvoice.ConversationDirection
import com.example.core.universalvoice.UniversalVoiceEngine
import com.example.core.universalvoice.UniversalVoiceMode
import com.example.core.universalvoice.UniversalVoiceScenario
import com.example.core.universalvoice.UniversalVoiceStatus
import com.example.data.local.KeyboardPreferences
import com.example.ime.KeyboardController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FunctionalRecoveryVerificationTest {

    private class FakeBridge(
        val snapshot: InputContextSnapshot
    ) : InputBridge {
        var committed = ""
        override fun commitText(text: String) { committed += text }
        override fun setComposingText(text: String) {}
        override fun finishComposing() {}
        override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {}
        override fun performEnter() {}
        override fun moveCursor(delta: Int) {}
        override fun getContextSnapshot(): InputContextSnapshot = snapshot
    }

    private fun newEngine(ctx: Context): Triple<CoroutineScope, UniversalVoiceEngine, SpeechAndTtsManager> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val speechTts = SpeechAndTtsManager(ctx)
        val engine = UniversalVoiceEngine(scope, GeminiAiService(ctx), speechTts)
        return Triple(scope, engine, speechTts)
    }

    @Test
    fun `func03_withPreferredLanguage_and_withLayoutSwitched_single_source_of_truth`() {
        val initial = KeyboardPreferences(
            activeLayout = KeyboardLayoutKind.ENGLISH_QWERTY,
            uvPreferredLanguageCode = "bn",
            uvOtherLanguageCode = "en",
            voiceLanguageOverride = "hi-IN"
        )

        // Switching preferred language to English auto-swaps partner to Bangla, updates layout, resets override
        val toEn = initial.withPreferredLanguage("en")
        assertEquals("en", toEn.uvPreferredLanguageCode)
        assertEquals("bn", toEn.uvOtherLanguageCode)
        assertEquals(KeyboardLayoutKind.ENGLISH_QWERTY, toEn.activeLayout)
        assertEquals("AUTO", toEn.voiceLanguageOverride)
        assertEquals("en-US", toEn.resolvePreferredTtsLocale(toEn.activeLayout))
        assertEquals("English", toEn.preferredLanguageLabel(toEn.activeLayout))

        // Switching preferred language to Bangla preserves non-Banglish Bangla layout if already Bangla
        val provat = toEn.withLayoutSwitched(KeyboardLayoutKind.BANGLA_PROVAT)
        assertEquals("bn", provat.uvPreferredLanguageCode)
        assertEquals("en", provat.uvOtherLanguageCode)
        assertEquals(KeyboardLayoutKind.BANGLA_PROVAT, provat.activeLayout)
        assertEquals("AUTO", provat.voiceLanguageOverride)
        assertEquals("bn-BD", provat.resolvePreferredTtsLocale(provat.activeLayout))
        assertEquals("Bangla", provat.preferredLanguageLabel(provat.activeLayout))

        // Re-applying "bn" keeps BANGLA_PROVAT instead of resetting to BANGLA_PHONETIC
        val stayProvat = provat.withPreferredLanguage("bn")
        assertEquals(KeyboardLayoutKind.BANGLA_PROVAT, stayProvat.activeLayout)
        assertNotEquals(stayProvat.uvPreferredLanguageCode, stayProvat.uvOtherLanguageCode)

        // Switching to Banglish maps to BANGLISH_HYBRID and never collides with other
        val banglish = stayProvat.withPreferredLanguage("bn-Latn")
        assertEquals("bn-latn", banglish.uvPreferredLanguageCode)
        assertEquals("en", banglish.uvOtherLanguageCode)
        assertEquals(KeyboardLayoutKind.BANGLISH_HYBRID, banglish.activeLayout)
        assertEquals("Banglish", banglish.preferredLanguageLabel(banglish.activeLayout))
        assertEquals("en-US", banglish.resolvePreferredTtsLocale(banglish.activeLayout))

        // Switching from Banglish back to Bangla selects BANGLA_PHONETIC
        val backToBn = banglish.withPreferredLanguage("bn")
        assertEquals(KeyboardLayoutKind.BANGLA_PHONETIC, backToBn.activeLayout)
        assertEquals("bn", backToBn.uvPreferredLanguageCode)

        // Hindi and Arabic layout switching syncs preferred language + TTS locale
        val hi = backToBn.withLayoutSwitched(KeyboardLayoutKind.HINDI_DEVANAGARI)
        assertEquals("hi", hi.uvPreferredLanguageCode)
        assertEquals("hi-IN", hi.resolvePreferredTtsLocale(hi.activeLayout))
        assertEquals("Hindi", hi.preferredLanguageLabel(hi.activeLayout))

        val ar = hi.withLayoutSwitched(KeyboardLayoutKind.ARABIC_STANDARD)
        assertEquals("ar", ar.uvPreferredLanguageCode)
        assertEquals("ar-SA", ar.resolvePreferredTtsLocale(ar.activeLayout))
        assertEquals("Arabic", ar.preferredLanguageLabel(ar.activeLayout))

        // Collision when both were equal falls back safely to opposite of en/bn
        val collided = KeyboardPreferences(
            uvPreferredLanguageCode = "en",
            uvOtherLanguageCode = "en"
        ).withPreferredLanguage("en")
        assertEquals("en", collided.uvPreferredLanguageCode)
        assertEquals("bn", collided.uvOtherLanguageCode)

        val collidedBn = KeyboardPreferences(
            uvPreferredLanguageCode = "bn",
            uvOtherLanguageCode = "bn"
        ).withPreferredLanguage("bn")
        assertEquals("bn", collidedBn.uvPreferredLanguageCode)
        assertEquals("en", collidedBn.uvOtherLanguageCode)
    }

    @Test
    fun `func01_resolveTurnLanguages_never_collapses_bangla_english_to_same_language`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val (scope, engine, _) = newEngine(ctx)
        try {
            // Case 1: User prefers Bangla, other is English, direction USER_TO_OTHER
            engine.syncPreferences(
                KeyboardPreferences(
                    uvPreferredLanguageCode = "bn",
                    uvOtherLanguageCode = "en",
                    uvAutoDetectLanguage = true,
                    uvTwoWayEnabled = true
                )
            )
            engine.setDirection(ConversationDirection.USER_TO_OTHER)

            val bnTurn = engine.resolveTurnLanguages("আমি আজকে অফিসে যাব", engine.state.value)
            assertEquals("bn", bnTurn.first.code)
            assertEquals("en", bnTurn.second.code)

            // Previously collapsed to en -> en! Now must flip cleanly to en -> bn!
            val enTurnWhileUserToOther = engine.resolveTurnLanguages("Hello, how are you today?", engine.state.value)
            assertEquals("en", enTurnWhileUserToOther.first.code)
            assertEquals("bn", enTurnWhileUserToOther.second.code)

            // Case 2: User prefers English, other is Bangla, direction USER_TO_OTHER
            engine.syncPreferences(
                KeyboardPreferences(
                    uvPreferredLanguageCode = "en",
                    uvOtherLanguageCode = "bn",
                    uvAutoDetectLanguage = true,
                    uvTwoWayEnabled = true
                )
            )
            engine.setDirection(ConversationDirection.USER_TO_OTHER)

            val enPrefSpeakEn = engine.resolveTurnLanguages("Please send the report tomorrow", engine.state.value)
            assertEquals("en", enPrefSpeakEn.first.code)
            assertEquals("bn", enPrefSpeakEn.second.code)

            // Previously collapsed to bn -> bn! Now must flip cleanly to bn -> en!
            val enPrefHearBn = engine.resolveTurnLanguages("আপনি কেমন আছেন?", engine.state.value)
            assertEquals("bn", enPrefHearBn.first.code)
            assertEquals("en", enPrefHearBn.second.code)

            // Case 3: Movie/Video mode with other="auto" fallback
            engine.selectScenario(UniversalVoiceScenario.MOVIE_VIDEO, hasMicPermission = true)
            engine.syncPreferences(
                KeyboardPreferences(
                    uvPreferredLanguageCode = "bn",
                    uvOtherLanguageCode = "auto",
                    uvAutoDetectLanguage = true,
                    uvTwoWayEnabled = true
                )
            )
            val movieEn = engine.resolveTurnLanguages("We need to leave now!", engine.state.value)
            assertEquals("en", movieEn.first.code)
            assertEquals("bn", movieEn.second.code)

            val movieBn = engine.resolveTurnLanguages("আমাদের এখনই যেতে হবে", engine.state.value)
            assertEquals("bn", movieBn.first.code)
            assertEquals("en", movieBn.second.code)

            // Case 4: Manual direction (autoDetectLanguage = false)
            engine.syncPreferences(
                KeyboardPreferences(
                    uvPreferredLanguageCode = "bn",
                    uvOtherLanguageCode = "en",
                    uvAutoDetectLanguage = false,
                    uvTwoWayEnabled = true
                )
            )
            engine.setDirection(ConversationDirection.USER_TO_OTHER)
            val manualU2O = engine.resolveTurnLanguages("any text", engine.state.value)
            assertEquals("bn", manualU2O.first.code)
            assertEquals("en", manualU2O.second.code)

            engine.setDirection(ConversationDirection.OTHER_TO_USER)
            val manualO2U = engine.resolveTurnLanguages("any text", engine.state.value)
            assertEquals("en", manualO2U.first.code)
            assertEquals("bn", manualO2U.second.code)
        } finally {
            engine.release()
            scope.cancel()
        }
    }

    @Test
    fun `func04_syncPreferences_cancels_stale_active_session_only_on_language_pair_change`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val (scope, engine, speechTts) = newEngine(ctx)
        val startedLocales = mutableListOf<String?>()
        var cancelCount = 0
        var destroyCount = 0
        val fakeClient = object : com.example.core.multimodal.SpeechRecognizerClient {
            override fun setRecognitionListener(listener: android.speech.RecognitionListener) {}
            override fun startListening(intent: android.content.Intent) {
                startedLocales += intent.getStringExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE)
            }
            override fun cancel() { cancelCount++ }
            override fun destroy() { destroyCount++ }
        }
        speechTts.configureTestHooks(
            recognizerFactory = { fakeClient },
            availabilityChecker = { true },
            permissionChecker = { true },
            phoneCallChecker = { false }
        )
        try {
            engine.markReady(hasMicPermission = true)
            engine.syncPreferences(
                KeyboardPreferences(
                    uvPreferredLanguageCode = "bn",
                    uvOtherLanguageCode = "en",
                    universalVoiceMode = UniversalVoiceMode.AUTO
                )
            )
            engine.setDirection(ConversationDirection.USER_TO_OTHER)
            assertEquals("bn", engine.state.value.activeRecognitionLangCode)
            assertEquals("en", engine.state.value.activeTargetLangCode)

            // Start an explicit listening session -> must send bn-BD to SpeechRecognizer
            assertTrue(engine.beginExplicitListening(hasMicPermission = true, insertIntoField = false))
            assertTrue(engine.state.value.isMicActive)
            assertEquals("bn-BD", startedLocales.lastOrNull())

            // Changing an unrelated preference (e.g. keyHeightDp) MUST NOT kill the active session!
            val cancelsBeforeUnrelated = cancelCount
            val destroysBeforeUnrelated = destroyCount
            engine.syncPreferences(
                KeyboardPreferences(
                    uvPreferredLanguageCode = "bn",
                    uvOtherLanguageCode = "en",
                    universalVoiceMode = UniversalVoiceMode.AUTO,
                    keyHeightDp = 56
                )
            )
            assertTrue(
                "Unrelated preference update must not interrupt active mic session",
                engine.state.value.isMicActive
            )
            assertEquals(cancelsBeforeUnrelated, cancelCount)
            assertEquals(destroysBeforeUnrelated, destroyCount)

            // Changing preferred/other language mid-session MUST cancel active session and update pair
            engine.syncPreferences(
                KeyboardPreferences(
                    uvPreferredLanguageCode = "en",
                    uvOtherLanguageCode = "bn",
                    universalVoiceMode = UniversalVoiceMode.AUTO
                )
            )
            assertFalse("Language switch must stop stale active mic", engine.state.value.isMicActive)
            assertFalse("Language switch must clear stale auto-loop", engine.state.value.isAutoLoopActive)
            assertTrue(
                "Language switch must stop active SpeechRecognizer",
                cancelCount > cancelsBeforeUnrelated || destroyCount > destroysBeforeUnrelated
            )
            assertEquals(UniversalVoiceStatus.READY, engine.state.value.status)
            assertEquals("en", engine.state.value.activeRecognitionLangCode)
            assertEquals("bn", engine.state.value.activeTargetLangCode)
            assertTrue(
                engine.state.value.statusMessage.orEmpty().contains("Language updated")
            )

            // Restarting in Movie/Video mode must send en-US and label session as Media audio
            engine.selectScenario(UniversalVoiceScenario.MOVIE_VIDEO, hasMicPermission = true)
            assertTrue(engine.beginExplicitListening(hasMicPermission = true, insertIntoField = false))
            assertEquals("en-US", startedLocales.lastOrNull())
            assertTrue(engine.state.value.statusMessage.orEmpty().contains("Media audio"))

            // Swapping direction mid-session cancels stale recognizer and flips active pair
            val cancelsBeforeSwap = cancelCount
            val destroysBeforeSwap = destroyCount
            engine.setDirection(ConversationDirection.OTHER_TO_USER)
            assertEquals("bn", engine.state.value.activeRecognitionLangCode)
            assertEquals("en", engine.state.value.activeTargetLangCode)
            assertTrue(
                "Direction swap must cancel stale SpeechRecognizer",
                cancelCount > cancelsBeforeSwap || destroyCount > destroysBeforeSwap
            )
        } finally {
            engine.release()
            scope.cancel()
        }
    }

    @Test
    fun `func05_email_host_detection_and_password_override`() {
        // Real email host apps must be detected
        val emailPackages = listOf(
            "com.google.android.gm",
            "com.google.android.gm.lite",
            "com.microsoft.office.outlook",
            "com.yahoo.mobile.client.android.mail",
            "ch.protonmail.android",
            "com.fsck.k9",
            "net.thunderbird.android",
            "com.samsung.android.email.provider",
            "com.readdle.spark",
            "me.bluemail.mail",
            "com.zoho.mail",
            "com.example.webmail"
        )
        for (pkg in emailPackages) {
            assertTrue("Expected email host detected for $pkg", SmartReplyContextDetector.isEmailHostApp(pkg))
        }

        // Non-email apps must NOT be falsely detected as email
        val nonEmailPackages = listOf(
            "",
            "com.whatsapp",
            "org.telegram.messenger",
            "com.android.chrome",
            "com.bkash.customerapp",
            "com.netflix.mediaclient"
        )
        for (pkg in nonEmailPackages) {
            assertFalse("Unexpected email detection for $pkg", SmartReplyContextDetector.isEmailHostApp(pkg))
        }

        // Controller integration: email body compose field enables Email Smart Reply without breaking text input
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val controller = KeyboardController(
            scope = scope,
            dictionary = OfflineDictionaryEngine(),
            geminiAiService = GeminiAiService(ctx),
            onLearnWord = {}
        )
        try {
            controller.attachInputBridge(
                FakeBridge(
                    InputContextSnapshot(
                        textBeforeCursor = "Hi team, please review the attached update.",
                        textAfterCursor = "",
                        packageName = "com.google.android.gm",
                        isEmailAppHost = true,
                        isPasswordField = false,
                        isEmailField = false
                    )
                )
            )
            assertTrue("Gmail compose body must enable Email mode", controller.state.value.smartReplyIsEmail)
            assertFalse("Gmail compose body must keep autocorrect/typing enabled", controller.state.value.isStructuredNoCorrectField)
            assertFalse(controller.state.value.isPasswordProtected)

            // Password field inside Gmail must ALWAYS override Email mode and block Smart Reply
            controller.attachInputBridge(
                FakeBridge(
                    InputContextSnapshot(
                        textBeforeCursor = "",
                        textAfterCursor = "",
                        packageName = "com.google.android.gm",
                        isEmailAppHost = true,
                        isPasswordField = true,
                        isEmailField = false
                    )
                )
            )
            assertFalse("Password field must override Email mode", controller.state.value.smartReplyIsEmail)
            assertTrue(controller.state.value.isPasswordProtected)
            assertTrue(controller.state.value.isStructuredNoCorrectField)

            // Switching to non-email host app (WhatsApp) resets Email mode
            controller.attachInputBridge(
                FakeBridge(
                    InputContextSnapshot(
                        textBeforeCursor = "hello",
                        textAfterCursor = "",
                        packageName = "com.whatsapp",
                        isEmailAppHost = false,
                        isPasswordField = false,
                        isEmailField = false
                    )
                )
            )
            assertFalse("Switching to WhatsApp must clear Email mode", controller.state.value.smartReplyIsEmail)
            assertFalse(controller.state.value.isPasswordProtected)
        } finally {
            scope.cancel()
        }
    }
}
