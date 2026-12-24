package com.example

import android.content.Context
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import com.example.core.agent.CalculatorTool
import com.example.core.ai.AiFailureKind
import com.example.core.ai.AiTaskKind
import com.example.core.ai.FallbackPolicy
import com.example.core.ai.GeminiAiService
import com.example.core.ai.PrivacyGuardConfig
import com.example.core.ai.SayanAiCapability
import com.example.core.ai.SayanAiException
import com.example.core.ai.SayanAiProvider
import com.example.core.ai.SayanAiRequest
import com.example.core.ai.SayanAiRouter
import com.example.core.language.BanglishTransliterator
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.KeyboardLayouts
import com.example.core.language.LanguageDetector
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.language.SwipeGestureDecoder
import com.example.core.language.SwipePoint
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandDispatcherGuard
import com.example.core.multimodal.VoiceCommandParser
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.platform.PlatformTarget
import com.example.core.platform.UserOperatingMode
import com.example.core.security.SensitiveCategory
import com.example.core.security.SensitiveDataDetector
import com.example.core.universalvoice.AudioCaptureCapability
import com.example.core.universalvoice.PlatformCapabilityManager
import com.example.core.universalvoice.TranslationRetention
import com.example.core.universalvoice.UniversalVoiceEngine
import com.example.core.universalvoice.UniversalVoiceMode
import com.example.core.universalvoice.UniversalVoiceScenario
import com.example.data.local.KeyboardPreferences
import com.example.data.local.LipiPreferencesRepository
import com.example.data.local.PersonalWordEntity
import com.example.ime.KeyboardController
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FiftyPlusDeepBugHuntTest {

    private class TestInputBridge(
        initialText: String = "",
        var isPassword: Boolean = false,
        var isEmail: Boolean = false,
        var isNumeric: Boolean = false,
        var isUriOrCode: Boolean = false,
        var noLearn: Boolean = false,
        var pkg: String = "com.example.chat"
    ) : InputBridge {
        val committed = StringBuilder(initialText)
        var composing = ""

        override fun commitText(text: String) {
            committed.append(text)
            composing = ""
        }

        override fun setComposingText(text: String) {
            composing = text
        }

        override fun finishComposing() {
            committed.append(composing)
            composing = ""
        }

        override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
            val drop = beforeLength.coerceAtMost(committed.length)
            if (drop > 0) committed.setLength(committed.length - drop)
        }

        override fun performEnter() {
            committed.append("\n")
        }

        override fun moveCursor(delta: Int) {}
        override fun selectAllText(): Boolean = committed.isNotEmpty()
        override fun deleteSelection(): Boolean = false

        override fun getContextSnapshot(): InputContextSnapshot = InputContextSnapshot(
            textBeforeCursor = committed.toString() + composing,
            textAfterCursor = "",
            isPasswordField = isPassword,
            isEmailField = isEmail,
            isNumericField = isNumeric,
            isUriOrCodeField = isUriOrCode,
            imeNoPersonalizedLearning = noLearn,
            packageName = pkg,
            platformTarget = PlatformTarget.ANDROID_HANDHELD_IME
        )
    }

    // ---------------------------------------------------------
    // VOICE COMMAND & AUDIO REGRESSION TESTS (VOICE-01..VOICE-23)
    // ---------------------------------------------------------

    @Test
    fun voice06_dispatcherGuardDistinguishesTranslateAndRewritePayloads() {
        var now = 1_000L
        val guard = VoiceCommandDispatcherGuard(nowMsProvider = { now })

        val t1 = VoiceCommand.TranslateText("English", "আমি ভালো আছি")
        val t2 = VoiceCommand.TranslateText("English", "ধন্যবাদ")
        assertTrue(guard.shouldExecute(t1, now))
        assertFalse("Identical payload must be deduped", guard.shouldExecute(t1, now + 100L))
        assertTrue("Different payload must NOT be deduped", guard.shouldExecute(t2, now + 150L))

        now = 5_000L
        val r1 = VoiceCommand.VoiceRewrite("Formal", "hey boss")
        val r2 = VoiceCommand.VoiceRewrite("Formal", "see you tomorrow")
        assertTrue(guard.shouldExecute(r1, now))
        assertFalse("Identical rewrite payload must be deduped", guard.shouldExecute(r1, now + 100L))
        assertTrue("Different rewrite payload must NOT be deduped", guard.shouldExecute(r2, now + 150L))
    }

    @Test
    fun voice07_hindiDevanagariVoiceCommands() {
        val cases = listOf(
            "बोलना बंद करो" to VoiceCommand.StopListening,
            "पढ़ना बंद करो" to VoiceCommand.StopSpeaking,
            "सब मिटा दो" to VoiceCommand.ClearText,
            "सब चुनो" to VoiceCommand.SelectAll,
            "पिछला शब्द मिटाओ" to VoiceCommand.DeleteWord,
            "कॉपी करो" to VoiceCommand.CopyText,
            "कट करो" to VoiceCommand.CutText,
            "पेस्ट करो" to VoiceCommand.PasteText,
            "अनडू करो" to VoiceCommand.UndoAction,
            "रीडू करो" to VoiceCommand.RedoAction,
            "नई लाइन" to VoiceCommand.NewLine,
            "कीबोर्ड खोलो" to VoiceCommand.OpenKeyboard,
            "कीबोर्ड बंद करो" to VoiceCommand.CloseKeyboard,
            "माइक चालू करो" to VoiceCommand.StartVoice,
            "कैलकुलेटर खोलो" to VoiceCommand.OpenCalculator,
            "क्लिपबोर्ड खोलो" to VoiceCommand.OpenClipboard,
            "इमोजी खोलो" to VoiceCommand.OpenEmoji,
            "मीटिंग मोड चालू करो" to VoiceCommand.OpenMeetingMode,
            "मूवी मोड चालू करो" to VoiceCommand.OpenMovieMode,
            "हिंदी में टाइप करो" to VoiceCommand.SwitchHindi,
            "अंग्रेजी में टाइप करो" to VoiceCommand.SwitchEnglish,
            "बांग्ला में टाइप करो" to VoiceCommand.SwitchBangla,
            "अरबी में टाइप करो" to VoiceCommand.SwitchArabic,
            "ईमेल का जवाब लिखो" to VoiceCommand.WriteEmailReply,
            "स्मार्ट रिप्लाई" to VoiceCommand.SmartReply,
            "अंग्रेजी में अनुवाद करो" to VoiceCommand.TranslateText("English", ""),
            "प्रोफेशनल बनाओ" to VoiceCommand.VoiceRewrite("Professional", "")
        )
        for ((spoken, expected) in cases) {
            assertEquals("Hindi command failed: $spoken", expected, VoiceCommandParser.parse(spoken))
        }
    }

    @Test
    fun voice08_arabicVoiceCommands() {
        val cases = listOf(
            "توقف عن الاستماع" to VoiceCommand.StopListening,
            "توقف عن الكلام" to VoiceCommand.StopSpeaking,
            "امسح الكل" to VoiceCommand.ClearText,
            "حدد الكل" to VoiceCommand.SelectAll,
            "احذف الكلمة" to VoiceCommand.DeleteWord,
            "انسخ" to VoiceCommand.CopyText,
            "قص" to VoiceCommand.CutText,
            "الصق" to VoiceCommand.PasteText,
            "تراجع" to VoiceCommand.UndoAction,
            "إعادة" to VoiceCommand.RedoAction,
            "سطر جديد" to VoiceCommand.NewLine,
            "افتح لوحة المفاتيح" to VoiceCommand.OpenKeyboard,
            "أغلق لوحة المفاتيح" to VoiceCommand.CloseKeyboard,
            "شغل الميكروفون" to VoiceCommand.StartVoice,
            "افتح الآلة الحاسبة" to VoiceCommand.OpenCalculator,
            "افتح الحافظة" to VoiceCommand.OpenClipboard,
            "افتح الإيموجي" to VoiceCommand.OpenEmoji,
            "افتح وضع الاجتماع" to VoiceCommand.OpenMeetingMode,
            "افتح وضع الفيلم" to VoiceCommand.OpenMovieMode,
            "اكتب بالعربي" to VoiceCommand.SwitchArabic,
            "اكتب بالإنجليزي" to VoiceCommand.SwitchEnglish,
            "رد على الإيميل" to VoiceCommand.WriteEmailReply,
            "رد ذكي" to VoiceCommand.SmartReply,
            "ترجم للإنجليزية" to VoiceCommand.TranslateText("English", ""),
            "اجعله احترافيا" to VoiceCommand.VoiceRewrite("Professional", "")
        )
        for ((spoken, expected) in cases) {
            assertEquals("Arabic command failed: $spoken", expected, VoiceCommandParser.parse(spoken))
        }
    }

    @Test
    fun voice09_and_voice10_noFalsePositiveLanguageSwitchOrNegationLeak() {
        val falsePositives = listOf(
            "আমি বাংলা কাজ করছি",
            "আমি বাংলা পছন্দ করি",
            "bangla kaj korchi",
            "english pochondo kori",
            "বাংলা কিবোর্ড না",
            "ইংরেজি ভাষা নয়",
            "বাংলা না"
        )
        for (phrase in falsePositives) {
            assertNull("Should NOT trigger language switch: '$phrase'", VoiceCommandParser.parse(phrase))
        }
        assertEquals(VoiceCommand.SwitchBangla, VoiceCommandParser.parse("বাংলা কিবোর্ড চালু করো"))
        assertEquals(VoiceCommand.SwitchEnglish, VoiceCommandParser.parse("english keyboard কর"))
    }

    @Test
    fun voice11_to_voice15_naturalMultilingualCommands() {
        // VOICE-11 Meeting / Movie natural variants
        assertEquals(VoiceCommand.OpenMeetingMode, VoiceCommandParser.parse("মিটিং শুরু করো"))
        assertEquals(VoiceCommand.OpenMeetingMode, VoiceCommandParser.parse("turn on the meeting mode"))
        assertEquals(VoiceCommand.OpenMovieMode, VoiceCommandParser.parse("মুভি ট্রান্সলেট শুরু করো"))
        assertEquals(VoiceCommand.OpenMovieMode, VoiceCommandParser.parse("মুভি মোড অন করো"))
        assertEquals(VoiceCommand.OpenMovieMode, VoiceCommandParser.parse("মুভিটা অনুবাদ করো"))
        assertEquals(VoiceCommand.OpenMovieMode, VoiceCommandParser.parse("ভিডিওটা অনুবাদ করো"))
        assertEquals(VoiceCommand.OpenMovieMode, VoiceCommandParser.parse("turn on movie mode"))
        assertEquals(VoiceCommand.OpenMovieMode, VoiceCommandParser.parse("start the movie mode"))

        // VOICE-12 Open/Close Keyboard natural variants
        assertEquals(VoiceCommand.CloseKeyboard, VoiceCommandParser.parse("কিবোর্ডটা বন্ধ করো"))
        assertEquals(VoiceCommand.CloseKeyboard, VoiceCommandParser.parse("কিবোর্ড হাইড কর"))
        assertEquals(VoiceCommand.OpenKeyboard, VoiceCommandParser.parse("কিবোর্ডটা খোলো"))
        assertEquals(VoiceCommand.OpenKeyboard, VoiceCommandParser.parse("কিবোর্ডটা ওপেন করো"))

        // VOICE-13 StartVoice variants
        assertEquals(VoiceCommand.StartVoice, VoiceCommandParser.parse("listen"))
        assertEquals(VoiceCommand.StartVoice, VoiceCommandParser.parse("mic chalu kor"))
        assertEquals(VoiceCommand.StartVoice, VoiceCommandParser.parse("voice on kor"))
        assertEquals(VoiceCommand.StartVoice, VoiceCommandParser.parse("abar shono"))
        assertEquals(VoiceCommand.StartVoice, VoiceCommandParser.parse("আবার শোন"))
        assertEquals(VoiceCommand.StartVoice, VoiceCommandParser.parse("ভয়েসটা চালু করো"))
        assertEquals(VoiceCommand.StartVoice, VoiceCommandParser.parse("মাইকটা অন কর"))

        // VOICE-14 Rewrite natural variants
        assertEquals(VoiceCommand.VoiceRewrite("Formal", ""), VoiceCommandParser.parse("make this email formal"))
        assertEquals(VoiceCommand.VoiceRewrite("Professional", ""), VoiceCommandParser.parse("make this message professional"))
        assertEquals(VoiceCommand.VoiceRewrite("Polite", ""), VoiceCommandParser.parse("make this email polite"))
        assertEquals(VoiceCommand.VoiceRewrite("Friendly", ""), VoiceCommandParser.parse("make this message friendly"))
        assertEquals(VoiceCommand.VoiceRewrite("Formal", ""), VoiceCommandParser.parse("ইমেইলটা ফর্মাল করো"))
        assertEquals(VoiceCommand.VoiceRewrite("Shorten", ""), VoiceCommandParser.parse("মেসেজটা ছোট করো"))
        assertEquals(VoiceCommand.VoiceRewrite("Rewrite", ""), VoiceCommandParser.parse("লেখাটা সুন্দর করো"))
        assertEquals(VoiceCommand.VoiceRewrite("Professional", ""), VoiceCommandParser.parse("এই লেখাটা প্রফেশনাল করে দাও"))
        assertEquals(VoiceCommand.VoiceRewrite("Grammar & Spelling", ""), VoiceCommandParser.parse("বানানগুলো ঠিক করে দাও"))
        assertEquals(VoiceCommand.VoiceRewrite("Grammar & Spelling", ""), VoiceCommandParser.parse("ভুলগুলো ঠিক করে দাও"))
        assertEquals(VoiceCommand.VoiceRewrite("Polite", ""), VoiceCommandParser.parse("ভদ্রভাবে লেখো"))

        // VOICE-15 Translate from-X-to-Y & mixed variants
        assertEquals(VoiceCommand.TranslateText("English", ""), VoiceCommandParser.parse("translate from bangla to english"))
        assertEquals(VoiceCommand.TranslateText("English", ""), VoiceCommandParser.parse("বাংলা থেকে ইংরেজি অনুবাদ করো"))
        assertEquals(VoiceCommand.TranslateText("Bangla", ""), VoiceCommandParser.parse("ইংরেজি থেকে বাংলা অনুবাদ করো"))
        assertEquals(VoiceCommand.TranslateText("English", ""), VoiceCommandParser.parse("ইংরেজিতে ট্রান্সলেট করো"))
        assertEquals(VoiceCommand.TranslateText("Bangla", ""), VoiceCommandParser.parse("বাংলাতে ট্রান্সলেট করো"))
        assertEquals(VoiceCommand.TranslateText("English", ""), VoiceCommandParser.parse("English এ অনুবাদ করো"))
        assertEquals(VoiceCommand.TranslateText("Bangla", ""), VoiceCommandParser.parse("Bangla তে অনুবাদ করো"))
        assertEquals(VoiceCommand.TranslateText("Hindi", ""), VoiceCommandParser.parse("হিন্দিতে ট্রান্সলেট করো"))
        assertEquals(VoiceCommand.TranslateText("Arabic", ""), VoiceCommandParser.parse("আরবিতে ট্রান্সলেট করো"))
    }

    @Test
    fun voice16_translateAndRewriteNarrativeGuard() {
        val narrative = listOf(
            "translate is a great feature",
            "translate was broken yesterday",
            "translate feature needs internet",
            "rewrite mode is useful",
            "translate to english?",
            "rewrite this message?"
        )
        for (s in narrative) {
            assertNull("Narrative/question must NOT trigger command: '$s'", VoiceCommandParser.parse(s))
        }
    }

    @Test
    fun voice17_punctuationStartOfStringDandaAndBrandNewLine() {
        assertEquals("।", VoiceCommandParser.applyVoicePunctuation("দাঁড়ি"))
        assertEquals(VoiceCommandParser.normalizeForMatch("তার বড় দাড়ি আছে"), VoiceCommandParser.applyVoicePunctuation("তার বড় দাড়ি আছে"))
        assertEquals(",", VoiceCommandParser.applyVoicePunctuation("কমা"))
        assertEquals("brand new line of phones", VoiceCommandParser.applyVoicePunctuation("brand new line of phones"))
        assertEquals("hello\nworld", VoiceCommandParser.applyVoicePunctuation("hello new line world"))
    }

    @Test
    fun voice20_to_voice22_fillersPlaceholderAndTrailingSpokenPunctuation() {
        // VOICE-20 prefix/suffix fillers (safe non-dictation fillers only)
        assertEquals(VoiceCommand.OpenMeetingMode, VoiceCommandParser.parse("ওকে সায়ান, মিটিং মোড চালু করো প্লিজ"))
        assertEquals(VoiceCommand.CopyText, VoiceCommandParser.parse("হ্যালো copy koro please"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("হুমম stop listening please"))

        // VOICE-21 placeholder payloads stripped
        assertEquals(VoiceCommand.TranslateText("English", ""), VoiceCommandParser.parse("translate to english eta"))
        assertEquals(VoiceCommand.TranslateText("English", ""), VoiceCommandParser.parse("translate to english this paragraph"))
        assertEquals(VoiceCommand.VoiceRewrite("Rewrite", ""), VoiceCommandParser.parse("rewrite এই প্যারাগ্রাফটা"))

        // VOICE-22 trailing spoken punctuation stripped (even when called directly with decomposed nukta)
        assertEquals("stop listening", VoiceCommandParser.stripTrailingSpokenPunctuation("stop listening full stop"))
        assertEquals("কপি করো", VoiceCommandParser.stripTrailingSpokenPunctuation("কপি করো দাঁড়ি"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("stop listening full stop"))
    }

    @Test
    fun voice04_voice18_voice19_voice23_speechManagerSafeLifecycleInRobolectric() {
        val ctx = RuntimeEnvironment.getApplication()
        val mgr = SpeechAndTtsManager(ctx)
        assertFalse(mgr.isListening())
        // Should not crash in Robolectric when audio devices / BT hardware absent
        assertFalse(mgr.hasBluetoothAudioRoute())
        // bn-Latn normalization branch in speak() executes safely without IllegalArgumentException
        mgr.speak("Hello", "bn-Latn")
        mgr.release()
        assertFalse(mgr.isListening())
    }

    // ---------------------------------------------------------
    // UNIVERSAL VOICE ENGINE TESTS (UV-01..UV-05)
    // ---------------------------------------------------------

    @Test
    fun uv01_uv02_uv03_uv04_uv05_universalVoiceStateGuards() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val ctx = RuntimeEnvironment.getApplication()
        val engine = UniversalVoiceEngine(scope, GeminiAiService(ctx), SpeechAndTtsManager(ctx))

        // UV-03: Leaving MEETING clears activeSpeakerLabel
        engine.selectScenario(UniversalVoiceScenario.MEETING)
        assertEquals("Speaker 1", engine.state.value.activeSpeakerLabel)
        engine.selectScenario(UniversalVoiceScenario.CONVERSATION)
        assertEquals("", engine.state.value.activeSpeakerLabel)

        // UV-04: syncPreferences detects pair change against UI state reliably
        engine.syncPreferences(KeyboardPreferences(uvPreferredLanguageCode = "bn", uvOtherLanguageCode = "en"))
        assertEquals("bn", engine.state.value.preferredLanguageCode)
        engine.syncPreferences(KeyboardPreferences(uvPreferredLanguageCode = "hi", uvOtherLanguageCode = "en"))
        assertEquals("hi", engine.state.value.preferredLanguageCode)

        // UV-02: ERROR_RECOGNIZER_BUSY retries once when AUTO & auto-loop enabled
        engine.syncPreferences(KeyboardPreferences(universalVoiceMode = UniversalVoiceMode.AUTO, uvHistoryRetention = TranslationRetention.DELETE_AFTER_SESSION))
        engine.setMode(UniversalVoiceMode.AUTO)
        val busyBefore = engine.state.value.consecutiveEmptyRetries
        // Without an active mic session, it gracefully stops without throwing
        engine.onRecognitionTransientError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY, "Busy")
        assertFalse(engine.state.value.isMicActive)
        assertEquals(0, busyBefore)

        // UV-05: Password-protected translateUtterance blocks immediately and does not invoke callback
        var inserted = false
        engine.translateUtterance(
            rawText = "Hello world",
            speakResult = false,
            isPasswordProtected = true,
            insertIntoField = true,
            onInsertReady = { _, _ -> inserted = true }
        )
        assertFalse(inserted)
        assertTrue(engine.state.value.errorMessage.orEmpty().contains("password", ignoreCase = true))

        // UV-01: stopSession clears in-memory segments under DELETE_AFTER_SESSION
        engine.stopSession(generateSummaryIfMeeting = true)
        assertTrue(engine.state.value.segments.isEmpty())
    }

    // ---------------------------------------------------------
    // KEYBOARD CONTROLLER TESTS (KB-01..KB-11)
    // ---------------------------------------------------------

    @Test
    fun kb01_caseInsensitiveInlineCalcPrefix() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val bridge = TestInputBridge()
        val ctrl = KeyboardController(scope, OfflineDictionaryEngine(), GeminiAiService(RuntimeEnvironment.getApplication()), onLearnWord = {})
        ctrl.attachInputBridge(bridge)
        for (ch in "/CALC=25*4") {
            ctrl.onKeyTap(ch.toString())
        }
        ctrl.onSpaceTap()
        assertTrue("Expected '100 ' in '${bridge.committed}'", bridge.committed.toString().contains("100"))
    }

    @Test
    fun kb02_kb03_kb05_kb08_kb09_kb10_kb11_controllerFixes() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val dict = OfflineDictionaryEngine()
        dict.setPersonalWords(emptyList(), listOf(" ;br " to "Best regards,"))
        val bridge = TestInputBridge()
        val ctrl = KeyboardController(scope, dict, GeminiAiService(RuntimeEnvironment.getApplication()), onLearnWord = {})
        ctrl.attachInputBridge(bridge)

        // KB-03: refreshHostContextSnapshot updates isStructuredNoCorrectField & isLearningRestrictedByHost
        bridge.isUriOrCode = true
        bridge.noLearn = true
        ctrl.refreshHostContextSnapshot()
        assertTrue(ctrl.state.value.isStructuredNoCorrectField)
        assertTrue(ctrl.state.value.isLearningRestrictedByHost)

        // KB-08: Shortcut skipped in structured/no-correct field
        assertEquals("Best regards,", dict.resolveShortcut(";br")) // trim worked in DICT-01
        ctrl.onKeyTap(";"); ctrl.onKeyTap("b"); ctrl.onKeyTap("r"); ctrl.onSpaceTap()
        assertFalse("Shortcut must NOT expand in URI/code field", bridge.committed.toString().contains("Best regards,"))

        // Switch back to regular field
        bridge.committed.clear()
        bridge.isUriOrCode = false
        bridge.noLearn = false
        ctrl.refreshHostContextSnapshot()

        // KB-05: commitTextDirect inserts boundary space after non-empty composing text
        ctrl.onKeyTap("h"); ctrl.onKeyTap("i")
        ctrl.commitTextDirect("there")
        assertEquals("hi there", bridge.committed.toString())

        // KB-02: setLayout clears stale AI running state cleanly
        ctrl.setLayout(KeyboardLayoutKind.BANGLA_PHONETIC)
        assertFalse(ctrl.state.value.isAiRunning)

        // KB-09: Bengali au-length mark (0x09D7) and Hindi nukta (0x093C) delete single combining mark cleanly
        assertEquals(1, KeyboardController.trailingDeletionCodeUnitCount("ক\u09D7"))
        assertEquals(1, KeyboardController.trailingDeletionCodeUnitCount("क\u093C"))

        // KB-10: onBackspaceWord with trailing whitespace does not crash
        bridge.committed.clear()
        bridge.committed.append("hello   ")
        ctrl.onBackspaceWord()
        assertTrue(bridge.committed.isEmpty())

        // KB-11: Arabic punctuation has no forced leading space in applySmartReplyText
        bridge.committed.clear()
        bridge.committed.append("مرحبا")
        ctrl.applySmartReplyText("، شكرا")
        assertEquals("مرحبا، شكرا", bridge.committed.toString())

        // KB-04 & KB-05: Calling onEnterTap / commitTextDirect with detached bridge does not crash
        val detached = KeyboardController(scope, dict, GeminiAiService(RuntimeEnvironment.getApplication()), onLearnWord = {})
        detached.onEnterTap()
        detached.commitTextDirect("test")
    }

    @Test
    fun kb06_privateOperatingModeDisablesCloudAiPermit() {
        val prefs = KeyboardPreferences(
            allowCloudAi = true,
            incognitoMode = false,
            operatingMode = UserOperatingMode.PRIVATE
        )
        assertFalse(prefs.isCloudAiPermitted())
    }

    // ---------------------------------------------------------
    // LANGUAGE, BANGLA, SWIPE, DICT, LAYOUT TESTS
    // ---------------------------------------------------------

    @Test
    fun swipe01_banglishHybridStaysLatin() {
        val dict = OfflineDictionaryEngine()
        // Swipe approximate path across "ami" (a -> m -> i)
        val a = SwipeGestureDecoder.defaultQwertyCenters.first { it.char == 'a' }
        val m = SwipeGestureDecoder.defaultQwertyCenters.first { it.char == 'm' }
        val i = SwipeGestureDecoder.defaultQwertyCenters.first { it.char == 'i' }
        val pts = listOf(SwipePoint(a.x, a.y), SwipePoint(m.x, m.y), SwipePoint(i.x, i.y))
        val results = SwipeGestureDecoder.decodePath(pts, dict, KeyboardLayoutKind.BANGLISH_HYBRID)
        assertTrue("Expected Latin results only, got $results", results.all { w -> w.all { it.code < 128 } })
    }

    @Test
    fun bn01_bn02_bn03_banglishTransliteratorFixes() {
        assertEquals("করতে", BanglishTransliterator.transliterateWord("korte"))
        assertEquals("করতাম", BanglishTransliterator.transliterateWord("kortam"))
        assertEquals("সত্য", BanglishTransliterator.transliterateWord("sotyo"))
        assertEquals("বিশ্ব", BanglishTransliterator.transliterateWord("bishwo"))
        assertTrue("Trailing '.' after Bangla must become danda", BanglishTransliterator.transliterateSentence("ami bhalo achi.").endsWith("।"))
        val rev = BanglishTransliterator.toBanglish("ক্ষ")
        assertEquals("ksh", rev)
        assertEquals("gy", BanglishTransliterator.toBanglish("জ্ঞ"))
    }

    @Test
    fun ld01_ld02_ld03_languageDetectorFixes() {
        // LD-01: "MON meeting at 10" and "ETA check on flight" must be English
        assertEquals("en", LanguageDetector.detect("MON meeting at 10").languageCode)
        assertEquals("en", LanguageDetector.detect("ETA check on flight").languageCode)
        assertEquals("bn-Latn", LanguageDetector.detect("ami eta chai").languageCode)

        // LD-02: Arabic presentation forms detected as Arabic
        assertEquals("ar", LanguageDetector.detect("\uFE8D\uFEDF\uFEB3\uFEFC\uFEE1").languageCode)

        // LD-03: Mixed Tamil / Thai / Cyrillic scripts detected properly
        assertEquals("ta", LanguageDetector.detect("வணக்கம்").languageCode)
        assertEquals("th", LanguageDetector.detect("สวัสดี").languageCode)
        assertEquals("ru", LanguageDetector.detect("Привет").languageCode)
    }

    @Test
    fun dict01_dict02_offlineDictionaryFixes() {
        val dict = OfflineDictionaryEngine()
        // DICT-01: BANGLISH_HYBRID preserves SMS shorthand contract (kmn -> কেমন) and Arabic extended forms/trimmed shortcuts
        assertEquals("কেমন", dict.autocorrectWord("kmn", KeyboardLayoutKind.BANGLISH_HYBRID))
        dict.setPersonalWords(listOf("\uFE8D\uFEDF\uFEB3\uFEFC\uFEE1" to 100), listOf("  ;omw  " to "On my way!"))
        assertEquals("On my way!", dict.resolveShortcut(";omw"))
        assertTrue(dict.suggestForPrefix("\uFE8D", KeyboardLayoutKind.ARABIC_STANDARD).contains("\uFE8D\uFEDF\uFEB3\uFEFC\uFEE1"))

        // DICT-02: Preserve ALL-CAPS on corrected 2+ letter words (length > 5 so acronym bypass doesn't skip)
        assertEquals("MEETING", dict.autocorrectWord("MEETINGX", KeyboardLayoutKind.ENGLISH_QWERTY))
        assertEquals("IMPORTANT", dict.autocorrectWord("IMPORTNAT", KeyboardLayoutKind.ENGLISH_QWERTY))
    }

    @Test
    fun layout01_banglaCustomShiftAndHints() {
        val shifted = KeyboardLayouts.rowsForLayout(KeyboardLayoutKind.BANGLA_CUSTOM, isShifted = true, customBanglaCsv = "")
        assertEquals(KeyboardLayouts.banglaFixedShiftedRows, shifted)
        assertNotNull(KeyboardLayouts.secondaryHintForKey(KeyboardLayoutKind.HINDI_DEVANAGARI, "क", false))
        assertNotNull(KeyboardLayouts.secondaryHintForKey(KeyboardLayoutKind.ARABIC_STANDARD, "ض", false))
        assertEquals("ড়", KeyboardLayouts.secondaryHintForKey(KeyboardLayoutKind.BANGLA_FIXED, "ড", false))
    }

    // ---------------------------------------------------------
    // AI ROUTER, SECURITY, PREFS, CALCULATOR, CAPABILITY TESTS
    // ---------------------------------------------------------

    @Test
    fun ai01_nonSideEffectImmediateFailureReleasesIdempotencyKey() = runTest {
        var calls = 0
        val provider = object : SayanAiProvider {
            override val id = "p1"
            override val displayName = "Test P1"
            override val modelId = "m1"
            override val priority = 1
            override val capabilities = setOf(SayanAiCapability.TEXT)
            override fun isConfigured() = true
            override suspend fun execute(request: SayanAiRequest): Result<String> {
                calls++
                return if (calls == 1) {
                    Result.failure(SayanAiException(AiFailureKind.MALFORMED_REQUEST, "Bad request"))
                } else {
                    Result.success("Recovered")
                }
            }
            override fun classifyFailure(error: Throwable) = AiFailureKind.MALFORMED_REQUEST
        }
        val router = SayanAiRouter(listOf(provider), isNetworkOnline = { true })
        val req = SayanAiRequest(
            requestId = "r1",
            idempotencyKey = "idem-non-side-effect",
            actionName = "rewrite",
            taskKind = AiTaskKind.TONE_REWRITE,
            requiredCapabilities = setOf(SayanAiCapability.TEXT),
            prompt = "Fix this",
            isSideEffectAction = false,
            guard = PrivacyGuardConfig(allowCloudAi = true, incognitoMode = false, autoBlockSensitiveData = true)
        )
        assertTrue(router.execute(req).isFailure)
        val second = router.execute(req)
        assertTrue("Expected retry to succeed instead of DUPLICATE_ACTION_BLOCKED, got $second", second.isSuccess)
        assertEquals("Recovered", second.getOrNull()?.text)
    }

    @Test
    fun ai02_perProviderBudgetDoesNotExceedRemainingGlobalDeadline() = runTest {
        var clock = 1000L
        var executed = 0
        val slowProvider = object : SayanAiProvider {
            override val id = "slow"
            override val displayName = "Slow"
            override val modelId = "m"
            override val priority = 1
            override val capabilities = setOf(SayanAiCapability.TEXT)
            override fun isConfigured() = true
            override suspend fun execute(request: SayanAiRequest): Result<String> {
                executed++
                clock += 20L
                return Result.failure(SayanAiException(AiFailureKind.TRANSIENT_ERROR, "fail"))
            }
            override fun classifyFailure(error: Throwable) = AiFailureKind.TRANSIENT_ERROR
        }
        val router = SayanAiRouter(
            providers = listOf(slowProvider),
            isNetworkOnline = { true },
            policy = FallbackPolicy(globalDeadlineMs = 20L, perProviderTimeoutMs = 5_000L),
            clockMs = { clock }
        )
        val res = router.execute(
            SayanAiRequest(
                requestId = "r2",
                actionName = "test",
                taskKind = AiTaskKind.TONE_REWRITE,
                requiredCapabilities = setOf(SayanAiCapability.TEXT),
                prompt = "hi",
                guard = PrivacyGuardConfig(allowCloudAi = true, incognitoMode = false, autoBlockSensitiveData = true)
            )
        )
        assertTrue(res.isFailure)
        assertEquals(1, executed)
    }

    @Test
    fun sec01_sec02_sensitiveDataDetectorHardening() {
        // SEC-01: 13-digit order ID must NOT be flagged as phone
        val orderCheck = SensitiveDataDetector.inspect("Order ID: 1700000000123")
        assertFalse("Order ID should not match phoneRegex", SensitiveCategory.PHONE in orderCheck.categories)

        // SEC-02a: Card with NBSP separators detected
        val cardNbsp = SensitiveDataDetector.inspect("4532\u00A00151\u00A01283\u00A00366")
        assertTrue(cardNbsp.shouldBlockCloudUpload)
        assertTrue(SensitiveCategory.CREDIT_CARD in cardNbsp.categories)

        // SEC-02b: Hindi & Arabic OTP / Password detected
        val hiOtp = SensitiveDataDetector.inspect("ओटीपी: 482913")
        assertTrue("Hindi OTP must be blocked", hiOtp.shouldBlockCloudUpload)
        val arPass = SensitiveDataDetector.inspect("كلمة المرور: 992817")
        assertTrue("Arabic password must be blocked", arPass.shouldBlockCloudUpload)

        // SEC-02c: Bengali-digit NID detected
        val bnNid = SensitiveDataDetector.inspect("এনআইডি: ১৯৯০১২৩৪৫৬")
        assertTrue("Bengali NID must be blocked", bnNid.shouldBlockCloudUpload)
        assertTrue(SensitiveCategory.GOVERNMENT_ID in bnNid.categories)
    }

    @Test
    fun pref01_repositoryPreservesSpeedTimeoutAndPreventsLanguageCollision() = runTest {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        val repo = LipiPreferencesRepository(ctx)
        repo.update {
            it.copy(
                uvPreferredLanguageCode = "en",
                uvOtherLanguageCode = "en",
                uvVoiceSpeed = 1.8f,
                voiceSilenceTimeoutSec = 15
            )
        }
        val saved = repo.preferences.first()
        assertNotEquals("Preferred and other language must not collide", saved.uvPreferredLanguageCode, saved.uvOtherLanguageCode)
        assertEquals(1.8f, saved.uvVoiceSpeed, 0.001f)
        assertEquals(15, saved.voiceSilenceTimeoutSec)
    }

    @Test
    fun calc01_localizedDigitsAndTan() {
        assertEquals("15", CalculatorTool.evaluate("১২+৩").getOrThrow())
        assertEquals("20", CalculatorTool.evaluate("१५+५").getOrThrow())
        assertEquals("9", CalculatorTool.evaluate("٤+٥").getOrThrow())
        assertEquals("1", CalculatorTool.evaluate("tan(45)").getOrThrow())
        assertTrue(CalculatorTool.evaluate("tan(90)").isFailure)
    }

    @Test
    fun cap01_bankingPackagePrecisionAndOfflineHeadlines() {
        val rocketChat = PlatformCapabilityManager.evaluateCapability(
            scenario = UniversalVoiceScenario.SUPPORTED_APP,
            hostPackageName = "com.rocket.chat",
            isCloudAiPermitted = true
        )
        assertNotEquals(AudioCaptureCapability.HOST_RESTRICTED, rocketChat.level)

        val playerApp = PlatformCapabilityManager.evaluateCapability(
            scenario = UniversalVoiceScenario.VIDEO,
            hostPackageName = "com.example.player",
            isCloudAiPermitted = true
        )
        assertNotEquals(AudioCaptureCapability.HOST_RESTRICTED, playerApp.level)

        val realBkash = PlatformCapabilityManager.evaluateCapability(
            scenario = UniversalVoiceScenario.SUPPORTED_APP,
            hostPackageName = "com.bKash.customerapp",
            isCloudAiPermitted = true
        )
        assertEquals(AudioCaptureCapability.HOST_RESTRICTED, realBkash.level)

        val dbblRocket = PlatformCapabilityManager.evaluateCapability(
            scenario = UniversalVoiceScenario.SUPPORTED_APP,
            hostPackageName = "com.dbbl.mbs.apps.main",
            isCloudAiPermitted = true
        )
        assertEquals(AudioCaptureCapability.HOST_RESTRICTED, dbblRocket.level)

        val offlineMeeting = PlatformCapabilityManager.evaluateCapability(
            scenario = UniversalVoiceScenario.MEETING,
            isCloudAiPermitted = false
        )
        assertTrue(offlineMeeting.headline.contains("Offline", ignoreCase = true))

        val offlineMovie = PlatformCapabilityManager.evaluateCapability(
            scenario = UniversalVoiceScenario.MOVIE,
            isCloudAiPermitted = false
        )
        assertTrue(offlineMovie.headline.contains("Offline", ignoreCase = true))
    }
}
