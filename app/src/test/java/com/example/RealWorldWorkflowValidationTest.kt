package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.core.ai.EmailQuickIntent
import com.example.core.ai.GeminiAiService
import com.example.core.ai.ReplyLanguageChoice
import com.example.core.ai.ReplyStyleChoice
import com.example.core.ai.SmartReplyContextDetector
import com.example.core.ai.SmartReplyUiState
import com.example.core.language.BanglishTransliterator
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.LanguageDetector
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.SpeechRecognizerClient
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandParser
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.security.SensitiveDataDetector
import com.example.core.agent.CalculatorTool
import com.example.core.universalvoice.ConversationDirection
import com.example.core.universalvoice.MovieOutputMode
import com.example.core.universalvoice.UniversalVoiceEngine
import com.example.core.universalvoice.UniversalVoiceMode
import com.example.core.universalvoice.UniversalVoiceScenario
import com.example.data.local.KeyboardPreferences
import com.example.ime.KeyboardController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RealWorldWorkflowValidationTest {

    private class RecordingBridge(
        var text: String = "",
        val isPassword: Boolean = false,
        val isEmailApp: Boolean = false,
        val pkg: String = ""
    ) : InputBridge {
        override fun commitText(text: String) { this.text += text }
        override fun setComposingText(text: String) {}
        override fun finishComposing() {}
        override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
            if (beforeLength > 0 && text.isNotEmpty()) {
                text = text.dropLast(beforeLength.coerceAtMost(text.length))
            }
        }
        override fun performEnter() { text += "\n" }
        override fun moveCursor(delta: Int) {}
        override fun getContextSnapshot(): InputContextSnapshot = InputContextSnapshot(
            textBeforeCursor = text,
            textAfterCursor = "",
            isPasswordField = isPassword,
            isEmailAppHost = isEmailApp,
            packageName = pkg
        )
    }

    @Test
    fun `rw_voice_commands_exact_user_script_all_nine_commands`() {
        val c1 = VoiceCommandParser.parse("Hey Shuvo, English করো।")
        assertEquals("Hey Shuvo, English করো।", VoiceCommand.SwitchEnglish, c1)

        val c2 = VoiceCommandParser.parse("বাংলায় ফিরে যাও।")
        assertEquals("বাংলায় ফিরে যাও।", VoiceCommand.SwitchBangla, c2)

        val c3 = VoiceCommandParser.parse("এই লেখাটা ইংরেজিতে অনুবাদ করো।")
        assertTrue(
            "Expected TranslateText(English), got $c3",
            c3 is VoiceCommand.TranslateText && c3.targetLanguage.equals("English", ignoreCase = true)
        )

        val c4 = VoiceCommandParser.parse("এই message-এর একটা reply দাও।")
        assertTrue(
            "Expected SmartReply command, got $c4",
            c4 is VoiceCommand.SmartReply
        )

        val c5 = VoiceCommandParser.parse("এই email-এর উত্তর লিখে দাও।")
        assertTrue(
            "Expected WriteEmailReply command, got $c5",
            c5 is VoiceCommand.WriteEmailReply
        )

        val c6 = VoiceCommandParser.parse("Speak বন্ধ করো।")
        assertTrue(
            "Expected StopSpeaking or StopListening, got $c6",
            c6 is VoiceCommand.StopSpeaking || c6 is VoiceCommand.StopListening
        )

        val c7 = VoiceCommandParser.parse("আবার শুনো।")
        assertEquals("আবার শুনো।", VoiceCommand.StartVoice, c7)

        val c8 = VoiceCommandParser.parse("Movie mode চালু করো।")
        assertTrue(
            "Expected OpenMovieMode command, got $c8",
            c8 is VoiceCommand.OpenMovieMode
        )

        val c9 = VoiceCommandParser.parse("Preferred language Bangla করো।")
        assertTrue(
            "Expected SetPreferredLanguage(bn) or SwitchBangla, got $c9",
            (c9 is VoiceCommand.SetPreferredLanguage && c9.languageCode == "bn") || c9 is VoiceCommand.SwitchBangla
        )

        val c9b = VoiceCommandParser.parse("Preferred language Banglish করো।")
        assertTrue(
            "Expected SetPreferredLanguage(bn-Latn), got $c9b",
            c9b is VoiceCommand.SetPreferredLanguage && c9b.languageCode.equals("bn-Latn", ignoreCase = true)
        )

        val c9c = VoiceCommandParser.parse("এই লেখাটা বাংলায় অনুবাদ করো।")
        assertTrue(
            "Expected TranslateText(Bangla), got $c9c",
            c9c is VoiceCommand.TranslateText && c9c.targetLanguage.equals("Bangla", ignoreCase = true)
        )

        // Dictation safety guards: quoted/narrative sentences must STILL return null!
        assertNull(VoiceCommandParser.parse("\"Movie mode চালু করো\""))
        assertNull(VoiceCommandParser.parse("\"Speak বন্ধ করো\""))
        assertNull(VoiceCommandParser.parse("I want to write an email reply later?"))
        assertNull(VoiceCommandParser.parse("আমি চাই একটা reply দিতে পরে?"))
    }

    @Test
    fun `rw_movie_video_dialogue_workflow_bn_en_mixed_and_output_modes`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val speechTts = SpeechAndTtsManager(ctx)
        val engine = UniversalVoiceEngine(scope, GeminiAiService(ctx), speechTts)
        val startedLocales = mutableListOf<String?>()
        val fakeClient = object : SpeechRecognizerClient {
            override fun setRecognitionListener(listener: android.speech.RecognitionListener) {}
            override fun startListening(intent: android.content.Intent) {
                startedLocales += intent.getStringExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE)
            }
            override fun cancel() {}
            override fun destroy() {}
        }
        speechTts.configureTestHooks(
            recognizerFactory = { fakeClient },
            availabilityChecker = { true },
            permissionChecker = { true },
            phoneCallChecker = { false }
        )
        try {
            engine.markReady(hasMicPermission = true)
            engine.selectScenario(UniversalVoiceScenario.MOVIE_VIDEO, hasMicPermission = true)

            // 1. Bangla movie dialogue with Preferred=bn, Other=en
            engine.syncPreferences(
                KeyboardPreferences(
                    allowCloudAi = false,
                    universalVoiceMode = UniversalVoiceMode.AUTO,
                    uvPreferredLanguageCode = "bn",
                    uvOtherLanguageCode = "en",
                    uvMovieOutputMode = MovieOutputMode.SUBTITLE_ONLY
                )
            )
            engine.setDirection(ConversationDirection.USER_TO_OTHER)
            assertTrue(engine.beginExplicitListening(hasMicPermission = true, insertIntoField = false))
            assertEquals("bn-BD", startedLocales.lastOrNull())
            val bnMovie = engine.resolveTurnLanguages("তুমি এখন কোথায় যাচ্ছো?", engine.state.value)
            assertEquals("bn", bnMovie.first.code)
            assertEquals("en", bnMovie.second.code)

            // 2. English movie dialogue with Preferred=bn, Other=en
            val enMovie = engine.resolveTurnLanguages("We have to leave before sunrise!", engine.state.value)
            assertEquals("en", enMovie.first.code)
            assertEquals("bn", enMovie.second.code)

            // 3. Bangla-English mixed movie dialogue
            val mixedSample = "আমি তোমাকে বলেছিলাম tomorrow meeting আছে"
            val mixedDetect = LanguageDetector.detect(mixedSample)
            assertTrue("Mixed Bangla+English dialogue should be flagged mixed or bn", mixedDetect.isMixedLanguage || mixedDetect.languageCode.startsWith("bn"))
            val mixedTurn = engine.resolveTurnLanguages(mixedSample, engine.state.value)
            assertNotNull(mixedTurn.first.code)
            assertNotNull(mixedTurn.second.code)
            assertTrue("Source and target must never collapse in mixed movie dialogue", mixedTurn.first.code != mixedTurn.second.code)

            // 4. Offline Bangla -> Banglish movie subtitle executes REAL transliteration (not mock!)
            engine.syncPreferences(
                KeyboardPreferences(
                    allowCloudAi = false,
                    universalVoiceMode = UniversalVoiceMode.AUTO,
                    uvPreferredLanguageCode = "bn",
                    uvOtherLanguageCode = "bn-Latn",
                    uvMovieOutputMode = MovieOutputMode.SUBTITLE_ONLY
                )
            )
            engine.translateUtterance("আমি ভালো আছি", speakResult = false)
            assertTrue(
                "Offline bn->bn-Latn must produce real transliterated output",
                engine.state.value.lastTranslatedText.lowercase().contains("ami")
            )
        } finally {
            engine.release()
            scope.cancel()
        }
    }

    @Test
    fun `rw_sms_and_email_real_context_detection_prompt_and_insert_workflow`() {
        val smsBangla = "ভাই, আজকে বিকেল ৫টায় দেখা হবে তো?"
        val smsEnglish = "Hey, are we still meeting at 5 PM today?"
        val smsMixed = "Bro, আজকে 5 PM এ confirm তো?"
        assertFalse(SmartReplyContextDetector.looksLikeEmail(smsBangla))
        assertFalse(SmartReplyContextDetector.looksLikeEmail(smsEnglish))
        assertEquals("Bangla", SmartReplyContextDetector.detectReadableLanguage(smsBangla))
        assertEquals("English", SmartReplyContextDetector.detectReadableLanguage(smsEnglish))
        assertTrue(
            "Mixed SMS must detect Mixed or Bangla",
            SmartReplyContextDetector.detectReadableLanguage(smsMixed).let { it.startsWith("Mixed") || it == "Bangla" }
        )

        val realisticEmail = """
            From: manager@company.com
            Subject: Urgent: Q4 Report Deadline Update
            Dear Sanjoy,
            Could you please send the updated Q4 summary report by 4 PM today?
            Best regards,
            Rafiq
        """.trimIndent()
        assertTrue("Realistic email must be detected as email", SmartReplyContextDetector.looksLikeEmail(realisticEmail))
        assertTrue(SmartReplyContextDetector.isEmailHostApp("com.google.android.gm"))
        assertTrue(SmartReplyContextDetector.isEmailHostApp("com.microsoft.office.outlook"))

        val emailPrompt = SmartReplyContextDetector.buildPrompt(
            incomingMessage = realisticEmail,
            isEmailContext = true,
            languageChoice = ReplyLanguageChoice.AUTO,
            styleChoice = ReplyStyleChoice.PROFESSIONAL,
            emailIntent = EmailQuickIntent.REPLY_PROFESSIONALLY,
            keyboardLanguageHint = "English"
        )
        assertTrue(emailPrompt.contains("email", ignoreCase = true))
        assertTrue(emailPrompt.contains("Q4 Report Deadline Update"))
        assertTrue(emailPrompt.contains("Professional", ignoreCase = true))

        // Controller Smart Reply + Email + Password Block + Real Insert check
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val controller = KeyboardController(
            scope = scope,
            dictionary = OfflineDictionaryEngine(),
            geminiAiService = GeminiAiService(ctx),
            onLearnWord = {}
        )
        try {
            val gmailBridge = RecordingBridge(text = "", isPassword = false, isEmailApp = true, pkg = "com.google.android.gm")
            controller.attachInputBridge(gmailBridge)
            assertTrue(controller.state.value.smartReplyIsEmail)

            // User selects/edits/inserts reply into Gmail compose body
            val editedDraft = "Dear Rafiq, I will send the updated Q4 summary report by 4 PM today. Best regards, Sanjoy."
            gmailBridge.commitText(editedDraft)
            assertTrue(gmailBridge.text.contains("Q4 summary report"))

            // Password field inside Gmail strictly blocks Smart Reply
            val pwBridge = RecordingBridge(text = "", isPassword = true, isEmailApp = true, pkg = "com.google.android.gm")
            controller.attachInputBridge(pwBridge)
            assertFalse(controller.state.value.smartReplyIsEmail)
            controller.generateSmartReplies(incomingOverride = realisticEmail)
            assertTrue(controller.state.value.smartReplyState is SmartReplyUiState.Blocked)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `rw_typing_languages_transliteration_dictionary_calculator_and_security`() {
        val dict = OfflineDictionaryEngine()

        // 1. Real Banglish -> Bangla & Bangla -> Banglish offline round-trip
        val bnFromBanglish = BanglishTransliterator.transliterateSentence("ami bangla bhalobashi")
        assertTrue("Expected Bengali script output, got: $bnFromBanglish", bnFromBanglish.any { it in '\u0980'..'\u09FF' })
        val banglishFromBn = BanglishTransliterator.toBanglish("আমি বাংলা ভালোবাসি")
        assertTrue("Expected Romanized output, got: $banglishFromBn", banglishFromBn.lowercase().contains("ami"))

        // 2. Autocorrect / Shortcut / Suggestions (intentional English typo + Banglish shorthand)
        assertEquals("keyboard", dict.autocorrectWord("keybord", KeyboardLayoutKind.ENGLISH_QWERTY))
        assertEquals("hello", dict.autocorrectWord("helo", KeyboardLayoutKind.ENGLISH_QWERTY))
        assertEquals("pls", dict.autocorrectWord("pls", KeyboardLayoutKind.ENGLISH_QWERTY))
        assertEquals("কেমন", dict.autocorrectWord("kmn", KeyboardLayoutKind.BANGLISH_HYBRID))
        val nextEn = dict.predictNextWords("good", KeyboardLayoutKind.ENGLISH_QWERTY)
        assertTrue("Expected next-word suggestion after 'good', got $nextEn", nextEn.isNotEmpty())
        val nextBn = dict.predictNextWords("আমি", KeyboardLayoutKind.BANGLA_PHONETIC)
        assertTrue("Expected Bangla next-word suggestion after 'আমি', got $nextBn", nextBn.isNotEmpty())

        // 3. Calculator real expression evaluation
        val calcRes = CalculatorTool.evaluate("125 * 4 + 50")
        assertEquals(550.0, calcRes.getOrThrow().toDouble(), 0.001)

        // 4. Sensitive data detection blocks real OTP/card exposure
        val otp = SensitiveDataDetector.inspect("My OTP is 492817 please don't share")
        assertTrue(otp.hasSensitiveData)
        assertFalse(otp.maskedText.contains("492817"))
    }
}
