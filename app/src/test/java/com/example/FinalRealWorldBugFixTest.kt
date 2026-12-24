package com.example

import com.example.core.ai.GeminiAiService
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.KeyboardLayouts
import com.example.core.language.LanguageDetector
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandParser
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.platform.PlatformTarget
import com.example.data.local.KeyboardPreferences
import com.example.ime.KeyboardController
import com.example.ime.TypingSpeedTracker
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
@Config(sdk = [34])
class FinalRealWorldBugFixTest {

    private class FakeInputBridge(
        var packageName: String = "com.example.chat",
        var isPassword: Boolean = false
    ) : InputBridge {
        val committed = StringBuilder()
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
            isEmailField = false,
            isNumericField = false,
            isUriOrCodeField = false,
            imeNoPersonalizedLearning = false,
            packageName = packageName,
            platformTarget = PlatformTarget.ANDROID_HANDHELD_IME
        )
    }

    @Test
    fun typingSpeedTracker_startsZero_rampsSmoothly_andResetsAfterIdle() {
        var nowMs = 10_000L
        val tracker = TypingSpeedTracker(nowMsProvider = { nowMs })

        assertEquals(0, tracker.currentWpm(nowMs))

        // 5 chars over 3.333s = 18 WPM
        tracker.recordTyping(1, nowMs)
        nowMs += 833L; tracker.recordTyping(1, nowMs)
        nowMs += 833L; tracker.recordTyping(1, nowMs)
        nowMs += 833L; tracker.recordTyping(1, nowMs)
        nowMs += 834L
        val wpm18 = tracker.recordTyping(1, nowMs)
        assertTrue("Expected ~18 WPM, got $wpm18", wpm18 in 16..20)

        // Burst faster -> rises higher (30+ WPM)
        repeat(12) {
            nowMs += 250L
            tracker.recordTyping(1, nowMs)
        }
        val fastWpm = tracker.currentWpm(nowMs)
        assertTrue("Expected WPM to climb above 18, got $fastWpm", fastWpm > wpm18)

        // Wait past idle timeout -> resets cleanly to 0
        nowMs += tracker.idleTimeoutMs + 100L
        assertEquals(0, tracker.currentWpm(nowMs))
    }

    @Test
    fun keyboardController_wpmCountsRealTyping_excludesVoicePasteAndSuggestion_resetsOnSwitchAndTimeout() = runTest {
        var clockMs = 1_000L
        val tracker = TypingSpeedTracker(nowMsProvider = { clockMs })
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val gemini = GeminiAiService(RuntimeEnvironment.getApplication())
        val controller = KeyboardController(
            scope = scope,
            dictionary = OfflineDictionaryEngine(),
            geminiAiService = gemini,
            typingSpeedTracker = tracker,
            onLearnWord = {}
        )
        val bridge = FakeInputBridge()
        controller.attachInputBridge(bridge)

        // Initially 0 WPM
        assertEquals(0, controller.state.value.typingWpm)

        // Voice dictation / paste via commitTextDirect must NOT affect WPM
        controller.commitTextDirect("This is pasted or voice dictated text")
        assertEquals(0, controller.state.value.typingWpm)

        // Suggestion tap must NOT affect WPM
        controller.onSuggestionTap("hello")
        assertEquals(0, controller.state.value.typingWpm)

        // Real manual typing (English + space + enter) updates WPM live
        "hi ".forEach { ch ->
            clockMs += 220L
            if (ch == ' ') controller.onSpaceTap() else controller.onKeyTap(ch.toString())
        }
        controller.onEnterTap()
        assertTrue("Expected positive WPM after real typing, got ${controller.state.value.typingWpm}", controller.state.value.typingWpm > 0)

        // Keyboard switch resets WPM cleanly to 0
        controller.setLayout(KeyboardLayoutKind.BANGLA_FIXED)
        assertEquals(0, controller.state.value.typingWpm)

        // Bangla diacritics/conjuncts typing counts as real typing
        listOf("ক", "্", "ত", "া").forEach { glyph ->
            clockMs += 200L
            controller.onKeyTap(glyph)
        }
        assertTrue("Expected positive WPM for Bangla conjunct typing", controller.state.value.typingWpm > 0)

        // Idle timeout resets WPM to 0 automatically via controller coroutine
        clockMs += tracker.idleTimeoutMs + 50L
        scope.advanceTimeBy(tracker.idleTimeoutMs + 100L)
        scope.runCurrent()
        assertEquals(0, controller.state.value.typingWpm)

        // Re-type then background (onFinishInputSession) -> resets to 0
        controller.onKeyTap("ম")
        assertTrue(controller.state.value.typingWpm > 0)
        controller.onFinishInputSession()
        assertEquals(0, controller.state.value.typingWpm)

        // Re-type then reopen/switch host app -> resets to 0
        controller.attachInputBridge(FakeInputBridge(packageName = "com.example.other"))
        controller.onKeyTap("a")
        assertTrue(controller.state.value.typingWpm > 0)
        controller.attachInputBridge(FakeInputBridge(packageName = "com.example.third"))
        assertEquals(0, controller.state.value.typingWpm)
    }

    @Test
    fun keyboardController_backspaceDeletesWithoutInflatingWpm() = runTest {
        var clockMs = 5_000L
        val tracker = TypingSpeedTracker(nowMsProvider = { clockMs })
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val controller = KeyboardController(
            scope = scope,
            dictionary = OfflineDictionaryEngine(),
            geminiAiService = GeminiAiService(RuntimeEnvironment.getApplication()),
            typingSpeedTracker = tracker,
            onLearnWord = {}
        )
        controller.attachInputBridge(FakeInputBridge())
        repeat(5) {
            clockMs += 200L
            controller.onKeyTap("a")
        }
        val beforeDelete = controller.state.value.typingWpm
        assertTrue(beforeDelete > 0)

        repeat(5) {
            controller.onBackspaceTap()
        }
        assertEquals(0, controller.state.value.typingWpm)
    }

    @Test
    fun voiceCommands_allRealWorldUserPhrasesParseAccurately() {
        assertEquals(VoiceCommand.SwitchBangla, VoiceCommandParser.parse("বাংলায় টাইপ করো"))
        assertEquals(VoiceCommand.SwitchBangla, VoiceCommandParser.parse("বাংলায় টাইপ করো"))
        assertEquals(VoiceCommand.TranslateText("English", ""), VoiceCommandParser.parse("Translate this into English"))
        assertEquals(VoiceCommand.VoiceRewrite("Grammar & Spelling", ""), VoiceCommandParser.parse("এই লেখাটা ঠিক করে দাও"))
        assertEquals(VoiceCommand.SmartReply, VoiceCommandParser.parse("এই message-এর reply লিখো"))
        assertEquals(VoiceCommand.WriteEmailReply, VoiceCommandParser.parse("এই email-এর reply লিখো"))
        assertEquals(VoiceCommand.SwitchEnglish, VoiceCommandParser.parse("Keyboard English করো"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("Voice বন্ধ করো"))
        assertEquals(VoiceCommand.OpenMeetingMode, VoiceCommandParser.parse("Meeting mode চালু করো"))
        assertEquals(VoiceCommand.OpenMeetingMode, VoiceCommandParser.parse("মিটিং মোড চালু করো"))
        assertEquals(VoiceCommand.OpenMovieMode, VoiceCommandParser.parse("Movie translate করো"))
        assertEquals(VoiceCommand.OpenMovieMode, VoiceCommandParser.parse("মুভি ট্রান্সলেট করো"))
        // Destructive command still safely routes to ClearText (confirmed via IME banner)
        assertEquals(VoiceCommand.ClearText, VoiceCommandParser.parse("সব লেখা মুছে দাও"))
    }

    @Test
    fun banglaLayouts_includeHasantaFolaConjunctsAndSecondaryHints() {
        assertTrue(KeyboardLayouts.banglaDiacriticAndFolaStrip.containsAll(listOf("্", "্য", "্র", "্ব", "্ম", "া", "ি", "ী", "ু", "ূ", "ৃ", "ে", "ৈ", "ো", "ৌ", "ঁ", "ং", "ঃ", "ৎ", "।")))
        assertTrue(KeyboardLayouts.banglaConjunctStrip.containsAll(listOf("ক্ত", "ক্ষ", "জ্ঞ", "ত্র", "প্র", "স্ত")))
        assertEquals("1", KeyboardLayouts.secondaryHintForKey(KeyboardLayoutKind.ENGLISH_QWERTY, "q", false))
        assertEquals("0", KeyboardLayouts.secondaryHintForKey(KeyboardLayoutKind.ENGLISH_QWERTY, "p", false))
        assertNull(KeyboardLayouts.secondaryHintForKey(KeyboardLayoutKind.ENGLISH_QWERTY, "q", true))
        assertEquals("্র", KeyboardLayouts.secondaryHintForKey(KeyboardLayoutKind.BANGLA_FIXED, "র", false))
        assertEquals("্য", KeyboardLayouts.secondaryHintForKey(KeyboardLayoutKind.BANGLA_FIXED, "য", false))
        assertEquals("ে", KeyboardLayouts.secondaryHintForKey(KeyboardLayoutKind.BANGLA_PROVAT, "এ", false))
        assertEquals("আ", KeyboardLayouts.secondaryHintForKey(KeyboardLayoutKind.BANGLA_NATIONAL, "া", false))
        assertNotNull(KeyboardLayouts.secondaryHintForKey(KeyboardLayoutKind.ARABIC_STANDARD, "ا", false))
        assertNotNull(KeyboardLayouts.secondaryHintForKey(KeyboardLayoutKind.HINDI_DEVANAGARI, "ा", false))
        assertTrue(KeyboardLayouts.isBanglaLayout(KeyboardLayoutKind.BANGLA_FIXED))
        assertTrue(KeyboardLayouts.isBanglaLayout(KeyboardLayoutKind.BANGLA_PHONETIC))
        assertFalse(KeyboardLayouts.isBanglaLayout(KeyboardLayoutKind.ENGLISH_QWERTY))
    }

    @Test
    fun commonLanguageState_staysSynchronizedWithoutSelfCollisionAcrossSwitches() {
        var prefs = KeyboardPreferences()
        val sequence = listOf(
            KeyboardLayoutKind.ENGLISH_QWERTY,
            KeyboardLayoutKind.BANGLA_PHONETIC,
            KeyboardLayoutKind.ENGLISH_QWERTY,
            KeyboardLayoutKind.BANGLISH_HYBRID,
            KeyboardLayoutKind.HINDI_DEVANAGARI,
            KeyboardLayoutKind.ARABIC_STANDARD
        )
        for (layout in sequence) {
            prefs = prefs.withLayoutSwitched(layout)
            assertEquals(layout, prefs.activeLayout)
            assertTrue(
                "Preferred and other language collided for $layout: ${prefs.uvPreferredLanguageCode} == ${prefs.uvOtherLanguageCode}",
                !prefs.uvPreferredLanguageCode.equals(prefs.uvOtherLanguageCode, ignoreCase = true)
            )
            assertEquals("AUTO", prefs.voiceLanguageOverride)
        }
        assertEquals("ar-SA", prefs.resolveVoiceLocale(KeyboardLayoutKind.ARABIC_STANDARD))
        assertEquals("hi-IN", prefs.resolveVoiceLocale(KeyboardLayoutKind.HINDI_DEVANAGARI))
        assertEquals("bn-BD", prefs.resolveVoiceLocale(KeyboardLayoutKind.BANGLA_PHONETIC))
        assertEquals("en-US", prefs.resolveVoiceLocale(KeyboardLayoutKind.ENGLISH_QWERTY))
    }

    @Test
    fun languageDetector_handlesDominantMixedMultilingualSpeech() {
        val bnEn = LanguageDetector.detect("আমি আজকে office যাবো")
        assertTrue(bnEn.isMixedLanguage)
        assertEquals("bn-en", bnEn.languageCode)

        val banglishEn = LanguageDetector.detect("ami aaj office jabo meeting ache")
        assertTrue(banglishEn.isMixedLanguage)
        assertEquals("bn-Latn-en", banglishEn.languageCode)

        val hiDominant = LanguageDetector.detect("मैं कल मीटिंग में आऊंगा और सबको बताऊंगा ok হ্যাঁ")
        assertTrue(hiDominant.isMixedLanguage)
        assertEquals("hi-mixed", hiDominant.languageCode)

        val arDominant = LanguageDetector.detect("مرحبا كيف حالك اليوم أنا قادم للاجتماع হ্যাঁ")
        assertTrue(arDominant.isMixedLanguage)
        assertEquals("ar-mixed", arDominant.languageCode)
    }
}
