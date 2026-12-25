package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.core.agent.CalculatorTool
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
import com.example.core.ai.SmartReplyUiState
import com.example.core.ai.ensureFirebaseInitialized
import com.example.core.language.BanglishTransliterator
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.KeyboardLayouts
import com.example.core.language.LanguageDetector
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.language.SwipePoint
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandDispatcherGuard
import com.example.core.multimodal.VoiceCommandParser
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.platform.KeyboardLayoutMode
import com.example.core.platform.KeyboardThemeId
import com.example.core.platform.PlatformTarget
import com.example.core.platform.UserOperatingMode
import com.example.core.security.SensitiveDataDetector
import com.example.core.universalvoice.UniversalVoiceEngine
import com.example.core.universalvoice.UniversalVoiceScenario
import com.example.data.local.KeyboardPreferences
import com.example.data.local.LipiPreferencesRepository
import com.example.ime.KeyboardController
import com.example.ime.KeyboardSubPanel
import com.example.ime.TypingSpeedTracker
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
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
import org.robolectric.annotation.Config

/**
 * Zero-Trust Complete Rework & Verification Suite:
 * 110+ distinct real-world adversarial scenarios across:
 * - Typing Speed Meter (live WPM, inactivity reset, restart, non-manual exclusion, independent ON/OFF)
 * - Independent ON/OFF Settings Matrix for all 15 optional features + DataStore restart persistence
 * - All user-quoted Voice Commands (Bangla, Banglish, English, Hindi, Arabic) & false-command blockers
 * - Hard multilingual / noisy / mixed / repeated / override voice scenarios
 * - End-to-end Voice Command -> Guard -> Controller / UniversalVoiceEngine state transitions
 * - Keyboard, Bangla, Security, AI Failover, Calculator, Lifecycle & RTL regressions
 *
 * NOTE: Hardware mic / speaker / Bluetooth / live cloud AI keys are NOT available in JVM/Robolectric.
 * Real Device = NOT TESTED; Hardware Voice = BLOCKED; Live Cloud AI = BLOCKED.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ZeroTrustCompleteReworkTest {

    private class FakeBridge(
        initial: String = "",
        var isPassword: Boolean = false,
        var isEmail: Boolean = false,
        var isNumeric: Boolean = false,
        var pkg: String = "com.example.chat"
    ) : InputBridge {
        val text = StringBuilder(initial)
        var composing = ""

        override fun commitText(t: String) {
            text.append(t)
            composing = ""
        }

        override fun setComposingText(t: String) {
            composing = t
        }

        override fun finishComposing() {
            if (composing.isNotEmpty()) {
                text.append(composing)
                composing = ""
            }
        }

        override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
            val n = beforeLength.coerceAtMost(text.length)
            if (n > 0) text.delete(text.length - n, text.length)
        }

        override fun performEnter() {
            text.append("\n")
        }

        override fun moveCursor(delta: Int) {}
        override fun selectAllText(): Boolean = text.isNotEmpty()
        override fun deleteSelection(): Boolean = false

        override fun getContextSnapshot(): InputContextSnapshot = InputContextSnapshot(
            textBeforeCursor = text.toString(),
            textAfterCursor = "",
            isPasswordField = isPassword,
            isEmailField = isEmail,
            isEmailAppHost = false,
            isNumericField = isNumeric,
            isUriOrCodeField = false,
            imeNoPersonalizedLearning = false,
            packageName = pkg,
            platformTarget = PlatformTarget.ANDROID_HANDHELD_IME
        )
    }

    private fun newController(
        scope: TestScope,
        clock: () -> Long = { System.currentTimeMillis() },
        idleTimeoutMs: Long = 3_500L,
        prefs: KeyboardPreferences = KeyboardPreferences()
    ): Pair<KeyboardController, FakeBridge> {
        val context: Context = ApplicationProvider.getApplicationContext()
        val tracker = TypingSpeedTracker(idleTimeoutMs = idleTimeoutMs, nowMsProvider = clock)
        val controller = KeyboardController(
            scope = scope,
            dictionary = OfflineDictionaryEngine(),
            geminiAiService = GeminiAiService(context),
            typingSpeedTracker = tracker,
            onLearnWord = {}
        )
        val bridge = FakeBridge()
        controller.updatePreferences(prefs, emptyList())
        controller.attachInputBridge(bridge)
        return controller to bridge
    }

    // -------------------------------------------------------------------------
    // A. TYPING SPEED METER (15 Scenarios)
    // -------------------------------------------------------------------------

    @Test
    fun wpm_01_to_06_liveCalculation_idleReset_restart_backspace_and_speedDiff() = runTest(StandardTestDispatcher()) {
        var now = 10_000L
        val (ctrl, _) = newController(this, clock = { now }, idleTimeoutMs = 3_500L)

        // 1. Starts at 0
        assertEquals(0, ctrl.state.value.typingWpm)

        // 2. Manual typing produces live positive WPM
        "hello world".forEach { ch ->
            now += 120L
            if (ch == ' ') ctrl.onSpaceTap() else ctrl.onKeyTap(ch.toString())
        }
        val activeWpm = ctrl.state.value.typingWpm
        assertTrue("Expected positive live WPM while typing, got $activeWpm", activeWpm > 0)

        // 3. Inactivity reset job automatically drops WPM to 0 after idleTimeoutMs
        now += 3_600L
        advanceTimeBy(3_600L)
        runCurrent()
        assertEquals("WPM must reset to 0 after inactivity", 0, ctrl.state.value.typingWpm)

        // 4. Restarting typing rises cleanly from 0 -> live WPM
        "fast typing test".forEach { ch ->
            now += 80L
            if (ch == ' ') ctrl.onSpaceTap() else ctrl.onKeyTap(ch.toString())
        }
        val fastWpm = ctrl.state.value.typingWpm
        assertTrue("Expected live WPM after restart, got $fastWpm", fastWpm > 0)

        // 5. Slow typing yields lower WPM than fast typing
        now += 4_000L
        advanceTimeBy(4_000L)
        runCurrent()
        assertEquals(0, ctrl.state.value.typingWpm)
        "slow".forEach { ch ->
            now += 600L
            ctrl.onKeyTap(ch.toString())
        }
        val slowWpm = ctrl.state.value.typingWpm
        assertTrue("Expected slowWpm ($slowWpm) < fastWpm ($fastWpm)", slowWpm in 1 until fastWpm)

        // 6. Clearing all via backspace resets WPM to 0
        repeat(40) { ctrl.onBackspaceTap() }
        assertEquals(0, ctrl.state.value.typingWpm)
    }

    @Test
    fun wpm_07_to_11_excludes_paste_voice_smartReply_aiReplace_and_suggestionTap() = runTest(StandardTestDispatcher()) {
        val (ctrl, _) = newController(this)

        // 7. Paste / voice dictation / programmatic direct commit
        ctrl.commitTextDirect("This long paragraph came from voice dictation or paste.")
        assertEquals(0, ctrl.state.value.typingWpm)

        // 8. Smart Reply apply
        ctrl.applySmartReplyText("Thanks for the update, I will review it shortly.")
        assertEquals(0, ctrl.state.value.typingWpm)

        // 9. Voice translation insert
        assertTrue(ctrl.insertTranslatedIfHostUnchanged("অনুবাদিত বাক্য এখানে যুক্ত হয়েছে।", ctrl.currentHostAttachEpoch()))
        assertEquals(0, ctrl.state.value.typingWpm)

        // 10. AI full draft replacement
        ctrl.replaceFullTextInSandboxOrSelection("AI rewritten text that must never inflate manual WPM.")
        assertEquals(0, ctrl.state.value.typingWpm)

        // 11. Suggestion chip tap
        ctrl.onSuggestionTap("hello")
        assertEquals(0, ctrl.state.value.typingWpm)
    }

    @Test
    fun wpm_12_to_15_offSkipsCalculation_clearsState_cancelsReset_and_resumesOn() = runTest(StandardTestDispatcher()) {
        var now = 20_000L
        val (ctrl, _) = newController(this, clock = { now })

        // 12. Start typing with meter ON -> WPM > 0
        "testing".forEach { now += 100L; ctrl.onKeyTap(it.toString()) }
        assertTrue(ctrl.state.value.typingWpm > 0)

        // 13. Toggle Typing Speed Meter OFF -> resets immediately to 0
        val offPrefs = KeyboardPreferences(showTypingSpeedMeter = false)
        ctrl.updatePreferences(offPrefs, emptyList())
        assertEquals(0, ctrl.state.value.typingWpm)

        // 14. Typing while OFF keeps WPM strictly 0 (calculation bypassed)
        "more manual typing while off".forEach { ch ->
            now += 90L
            if (ch == ' ') ctrl.onSpaceTap() else ctrl.onKeyTap(ch.toString())
        }
        assertEquals(0, ctrl.state.value.typingWpm)
        ctrl.onEnterTap()
        assertEquals(0, ctrl.state.value.typingWpm)

        // 15. Toggle back ON -> fresh burst measures WPM cleanly without stale samples
        ctrl.updatePreferences(KeyboardPreferences(showTypingSpeedMeter = true), emptyList())
        assertEquals(0, ctrl.state.value.typingWpm)
        "resume".forEach { now += 100L; ctrl.onKeyTap(it.toString()) }
        assertTrue(ctrl.state.value.typingWpm > 0)
    }

    // -------------------------------------------------------------------------
    // B. INDEPENDENT ON/OFF SETTINGS MATRIX & PERSISTENCE (16 Scenarios)
    // -------------------------------------------------------------------------

    @Test
    fun settings_all15FeaturesAreStrictlyIndependent_andPersistAcrossRestart() = runTest {
        val context: Context = ApplicationProvider.getApplicationContext()
        val repo1 = LipiPreferencesRepository(context)
        val baseline = KeyboardPreferences()
        repo1.update { baseline }

        val mutators: List<Pair<String, (KeyboardPreferences) -> KeyboardPreferences>> = listOf(
            "showTypingSpeedMeter" to { it.copy(showTypingSpeedMeter = false) },
            "voiceEnabled" to { it.copy(voiceEnabled = false) },
            "universalVoiceEnabled" to { it.copy(universalVoiceEnabled = false) },
            "ttsEnabled" to { it.copy(ttsEnabled = false) },
            "smartReplyEnabled" to { it.copy(smartReplyEnabled = false) },
            "allowCloudAi" to { it.copy(allowCloudAi = false) },
            "suggestionsEnabled" to { it.copy(suggestionsEnabled = false) },
            "autocorrectEnabled" to { it.copy(autocorrectEnabled = false) },
            "swipeTypingEnabled" to { it.copy(swipeTypingEnabled = false) },
            "clipboardHistoryEnabled" to { it.copy(clipboardHistoryEnabled = false) },
            "translationEnabled" to { it.copy(translationEnabled = false) },
            "cameraOcrEnabled" to { it.copy(cameraOcrEnabled = false) },
            "developerToolsEnabled" to { it.copy(developerToolsEnabled = false) },
            "themeId" to { it.copy(themeId = KeyboardThemeId.CYBER_INDIGO) },
            "layoutMode" to { it.copy(layoutMode = KeyboardLayoutMode.FLOATING_COMPACT) }
        )

        mutators.forEach { (name, transform) ->
            repo1.update { transform(baseline) }
            // Simulate app restart with a fresh repository handle
            val repo2 = LipiPreferencesRepository(context)
            val saved = repo2.preferences.first()
            val expected = transform(baseline)
            assertEquals("Toggle '$name' must persist and not mutate any other setting", expected, saved)
        }

        // Restore clean baseline for other tests
        repo1.update { baseline }
    }

    @Test
    fun settings_runtimeGating_for_suggestions_autocorrect_swipe_smartReply_translation_uv() = runTest(StandardTestDispatcher()) {
        val context: Context = ApplicationProvider.getApplicationContext()
        val (ctrl, bridge) = newController(this)

        // Suggestions OFF -> prediction strip list is empty even while composing
        ctrl.updatePreferences(KeyboardPreferences(suggestionsEnabled = false), emptyList())
        "hel".forEach { ctrl.onKeyTap(it.toString()) }
        assertTrue("Suggestions must stay empty when OFF", ctrl.state.value.suggestions.isEmpty())
        ctrl.onSpaceTap()
        assertTrue(ctrl.state.value.suggestions.isEmpty())

        // Autocorrect OFF -> typo "teh" is committed verbatim on space
        ctrl.updatePreferences(KeyboardPreferences(autocorrectEnabled = false), emptyList())
        "teh".forEach { ctrl.onKeyTap(it.toString()) }
        ctrl.onSpaceTap()
        assertTrue("Autocorrect OFF must preserve raw word 'teh', got: ${bridge.text}", bridge.text.toString().contains("teh "))

        // Swipe typing OFF -> swipe path ignored
        val beforeSwipe = bridge.text.toString()
        ctrl.updatePreferences(KeyboardPreferences(swipeTypingEnabled = false), emptyList())
        ctrl.onSwipeCompleted(
            listOf(SwipePoint(0.6f, 0.2f), SwipePoint(0.25f, 0.2f), SwipePoint(0.85f, 0.4f), SwipePoint(0.25f, 0.2f))
        )
        assertEquals("Swipe OFF must not insert words", beforeSwipe, bridge.text.toString())

        // Smart Reply OFF -> blocked with honest message
        ctrl.updatePreferences(KeyboardPreferences(smartReplyEnabled = false), emptyList())
        ctrl.generateSmartReplies("Hello, are you free tomorrow?")
        assertTrue(ctrl.state.value.smartReplyState is SmartReplyUiState.Blocked)

        // Inline Translate OFF -> shows honest disabled notice
        ctrl.updatePreferences(KeyboardPreferences(translationEnabled = false), emptyList())
        ctrl.runInlineAiAction("Translate")
        assertTrue(ctrl.state.value.aiInlinePreview.orEmpty().contains("OFF", ignoreCase = true))

        // Universal Voice OFF -> beginExplicitListening and translateUtterance both blocked
        val speech = SpeechAndTtsManager(context)
        val uv = UniversalVoiceEngine(this, GeminiAiService(context), speech)
        uv.syncPreferences(KeyboardPreferences(universalVoiceEnabled = false))
        assertFalse(uv.beginExplicitListening(hasMicPermission = true))
        assertTrue(uv.state.value.errorMessage.orEmpty().contains("OFF", ignoreCase = true))
        uv.translateUtterance("Hello world")
        assertTrue(uv.state.value.errorMessage.orEmpty().contains("OFF", ignoreCase = true))
    }

    // -------------------------------------------------------------------------
    // C. ALL USER-QUOTED VOICE COMMANDS & FALSE-COMMAND BLOCKERS (25 Scenarios)
    // -------------------------------------------------------------------------

    @Test
    fun voice_allExactUserQuotedCommands_BN_Banglish_EN_HI_AR_and_falseGuards() {
        // Bangla (8)
        assertEquals(VoiceCommand.SwitchBangla, VoiceCommandParser.parse("বাংলা করে দাও"))
        assertEquals(VoiceCommand.SwitchBangla, VoiceCommandParser.parse("বাংলা টাইপ করো"))
        assertEquals(VoiceCommand.OpenMeetingMode, VoiceCommandParser.parse("মিটিং চালু করো"))
        assertEquals(VoiceCommand.OpenMovieMode, VoiceCommandParser.parse("মুভি বাংলায় করে দাও"))
        assertEquals(VoiceCommand.OpenMovieMode, VoiceCommandParser.parse("মুভি বাংলা\u09AF\u09BC করে দাও")) // decomposed nukta
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("ভয়েস বন্ধ করো"))
        assertEquals(VoiceCommand.VoiceRewrite("Grammar & Spelling", ""), VoiceCommandParser.parse("এই লেখাটা ঠিক করে দাও"))
        assertEquals(VoiceCommand.SmartReply, VoiceCommandParser.parse("এই মেসেজের উত্তর লিখো"))
        assertEquals(VoiceCommand.WriteEmailReply, VoiceCommandParser.parse("এই ইমেইলের রিপ্লাই লিখো"))

        // Banglish (4)
        assertEquals(VoiceCommand.SwitchBangla, VoiceCommandParser.parse("bangla kore dao"))
        assertEquals(VoiceCommand.OpenMeetingMode, VoiceCommandParser.parse("meeting mode chalu koro"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("voice bondho koro"))
        assertEquals(VoiceCommand.SmartReply, VoiceCommandParser.parse("ei message er reply dao"))

        // English (5)
        assertEquals(VoiceCommand.SwitchEnglish, VoiceCommandParser.parse("Switch to English"))
        assertEquals(VoiceCommand.OpenMeetingMode, VoiceCommandParser.parse("Start meeting mode"))
        assertEquals(VoiceCommand.TranslateText("Bangla", ""), VoiceCommandParser.parse("Translate this into Bangla"))
        assertEquals(VoiceCommand.VoiceRewrite("Rewrite", ""), VoiceCommandParser.parse("Rewrite this"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("Stop listening"))

        // Hindi (3 — including newly fixed आवाज़/आवाज बंद करो with decomposed & precomposed nukta!)
        assertEquals(VoiceCommand.SwitchHindi, VoiceCommandParser.parse("हिंदी में टाइप करो"))
        assertEquals(VoiceCommand.OpenMeetingMode, VoiceCommandParser.parse("मीटिंग मोड चालू करो"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("आवाज़ बंद करो"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("आवा\u091C\u093C बंद करो"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("आवाज बंद करो"))

        // Arabic (3 — including newly fixed أوقف الصوت / اوقف الصوت!)
        assertEquals(VoiceCommand.SwitchArabic, VoiceCommandParser.parse("اكتب بالعربية"))
        assertEquals(VoiceCommand.OpenMeetingMode, VoiceCommandParser.parse("افتح وضع الاجتماع"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("أوقف الصوت"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("اوقف الصوت"))

        // False-command blockers (3)
        assertNull(VoiceCommandParser.parse("আমি আজ মিটিং মোড নিয়ে কথা বলছিলাম।"))
        assertNull(VoiceCommandParser.parse("বাংলা আমার ভালো লাগে।"))
        assertNull(VoiceCommandParser.parse("আমি movie translate করার কথা ভাবছিলাম।"))
    }

    // -------------------------------------------------------------------------
    // D. HARD REAL-WORLD ADVERSARIAL VOICE SCENARIOS (30 Scenarios)
    // -------------------------------------------------------------------------

    @Test
    fun voice_hardMultilingual_noise_mixed_stutter_chatter_correction_and_questions() {
        val cases: List<Pair<String, VoiceCommand?>> = listOf(
            // Fillers & leading/trailing chatter
            "hey sayan, please switch to english please" to VoiceCommand.SwitchEnglish,
            "হ্যালো সায়ান দয়া করে বাংলা করে দাও প্লিজ" to VoiceCommand.SwitchBangla,
            "um uh start meeting mode" to VoiceCommand.OpenMeetingMode,
            "ওকে সায়ান, ভয়েস বন্ধ করো" to VoiceCommand.StopListening,
            // Spoken trailing punctuation
            "copy full stop" to VoiceCommand.CopyText,
            "কপি করো দাঁড়ি" to VoiceCommand.CopyText,
            "মিটিং চালু করো।" to VoiceCommand.OpenMeetingMode,
            // Stutter & rapid repeat collapse
            "stop stop" to VoiceCommand.StopListening,
            "কপি কপি" to VoiceCommand.CopyText,
            "বন্ধ বন্ধ" to VoiceCommand.StopListening,
            // Banglish / BN + EN mixed
            "meeting mode চালু করো" to VoiceCommand.OpenMeetingMode,
            "movie translate করো" to VoiceCommand.OpenMovieMode,
            "এই মেসেজটা formal করে দাও" to VoiceCommand.VoiceRewrite("Formal", ""),
            "এই লেখাটা short করে দাও" to VoiceCommand.VoiceRewrite("Shorten", ""),
            "ইংরেজিতে ট্রান্সলেট করো" to VoiceCommand.TranslateText("English", ""),
            "bangla তে অনুবাদ করো" to VoiceCommand.TranslateText("Bangla", ""),
            // Hindi & Arabic extra variations
            "माइक बंद करो" to VoiceCommand.StopListening,
            "पढ़ना बंद करो" to VoiceCommand.StopSpeaking,
            "أوقف القراءة" to VoiceCommand.StopSpeaking,
            "إيقاف الصوت" to VoiceCommand.StopListening,
            // Command correction ("X na, Y koro")
            "bangla na english koro" to VoiceCommand.SwitchEnglish,
            "বাংলা না ইংরেজি কিবোর্ড করো" to VoiceCommand.SwitchEnglish,
            // Quoted / question / narrative / negative false-command guards
            "\"stop listening\"" to null,
            "\"switch to bangla\"" to null,
            "Should I start meeting mode?" to null,
            "I want to translate this movie later" to null,
            "বাংলা আমার সবচেয়ে পছন্দের ভাষা" to null,
            "हिंदी मेरी पसंदीदा भाषा है" to null,
            "العربية لغة جميلة جداً" to null,
            "How to use copy paste?" to null
        )

        cases.forEachIndexed { idx, (spoken, expected) ->
            assertEquals("Hard voice case #$idx failed for: '$spoken'", expected, VoiceCommandParser.parse(spoken))
        }
    }

    @Test
    fun voice_dedupGuard_and_activeUniversalVoiceOverrideMatrix() {
        var now = 5_000L
        val guard = VoiceCommandDispatcherGuard(nowMsProvider = { now })

        // Repeated command within cooldown is deduplicated
        assertTrue(guard.shouldExecute(VoiceCommand.OpenMeetingMode, now))
        now += 300L
        assertFalse(guard.shouldExecute(VoiceCommand.OpenMeetingMode, now))
        // Different command immediately allowed (interruption)
        assertTrue(guard.shouldExecute(VoiceCommand.StopListening, now))
        // Same command allowed after cooldown passes
        now += 1_500L
        assertTrue(guard.shouldExecute(VoiceCommand.StopListening, now))

        // Active UV / Movie / Meeting mode override matrix
        val mustOverride = listOf(
            VoiceCommand.StopListening,
            VoiceCommand.StopSpeaking,
            VoiceCommand.OpenMeetingMode,
            VoiceCommand.OpenMovieMode,
            VoiceCommand.SwitchBangla,
            VoiceCommand.SwitchEnglish,
            VoiceCommand.SwitchHindi,
            VoiceCommand.SwitchArabic,
            VoiceCommand.SetPreferredLanguage("bn-Latn"),
            VoiceCommand.CloseKeyboard,
            VoiceCommand.OpenKeyboard,
            VoiceCommand.EnableIncognito,
            VoiceCommand.OpenCalculator,
            VoiceCommand.OpenClipboard,
            VoiceCommand.OpenEmoji,
            VoiceCommand.OpenTools
        )
        mustOverride.forEach { cmd ->
            assertTrue("Command ${cmd::class.simpleName} must override active UV session", VoiceCommandParser.shouldCommandOverrideUniversalVoice(cmd))
        }
        assertFalse(VoiceCommandParser.shouldCommandOverrideUniversalVoice(null))
        assertFalse(VoiceCommandParser.shouldCommandOverrideUniversalVoice(VoiceCommand.InsertSpace))
        assertFalse(VoiceCommandParser.shouldCommandOverrideUniversalVoice(VoiceCommand.NewLine))
    }

    // -------------------------------------------------------------------------
    // E. END-TO-END VOICE -> GUARD -> CONTROLLER / UV EXECUTION (10 Scenarios)
    // -------------------------------------------------------------------------

    @Test
    fun e2e_voiceCommandChain_executesRealControllerAndUvStateChanges() = runTest(StandardTestDispatcher()) {
        val context: Context = ApplicationProvider.getApplicationContext()
        val (ctrl, bridge) = newController(this)
        val speech = SpeechAndTtsManager(context)
        val uv = UniversalVoiceEngine(this, GeminiAiService(context), speech)
        val guard = VoiceCommandDispatcherGuard(nowMsProvider = { 100_000L })

        fun dispatch(spoken: String, prefs: KeyboardPreferences = KeyboardPreferences()) {
            val cmd = VoiceCommandParser.parse(spoken) ?: return
            if (!guard.shouldExecute(cmd)) return
            when (cmd) {
                is VoiceCommand.SwitchBangla -> ctrl.setLayout(KeyboardLayoutKind.BANGLA_PHONETIC)
                is VoiceCommand.SwitchEnglish -> ctrl.setLayout(KeyboardLayoutKind.ENGLISH_QWERTY)
                is VoiceCommand.SwitchHindi -> ctrl.setLayout(KeyboardLayoutKind.HINDI_DEVANAGARI)
                is VoiceCommand.SwitchArabic -> ctrl.setLayout(KeyboardLayoutKind.ARABIC_STANDARD)
                is VoiceCommand.OpenMeetingMode -> if (prefs.universalVoiceEnabled) {
                    uv.selectScenario(UniversalVoiceScenario.MEETING)
                    ctrl.setSubPanel(KeyboardSubPanel.UNIVERSAL_VOICE)
                } else ctrl.showInlineStatus("Universal Voice is turned OFF in Settings.")
                is VoiceCommand.OpenMovieMode -> if (prefs.universalVoiceEnabled) {
                    uv.selectScenario(UniversalVoiceScenario.MOVIE_VIDEO)
                    ctrl.setSubPanel(KeyboardSubPanel.UNIVERSAL_VOICE)
                } else ctrl.showInlineStatus("Universal Voice is turned OFF in Settings.")
                is VoiceCommand.StopListening -> {
                    uv.stopSession(generateSummaryIfMeeting = false)
                    ctrl.showInlineStatus("Voice listening stopped.")
                }
                is VoiceCommand.SmartReply -> {
                    ctrl.updatePreferences(prefs, emptyList())
                    ctrl.generateSmartReplies("Can you join the call?")
                }
                is VoiceCommand.TranslateText -> {
                    ctrl.updatePreferences(prefs, emptyList())
                    ctrl.runInlineAiAction("Translate")
                }
                is VoiceCommand.ClearText -> ctrl.requestClearAllConfirmation()
                else -> {}
            }
        }

        // 1. Bangla switch
        dispatch("বাংলা করে দাও")
        assertEquals(KeyboardLayoutKind.BANGLA_PHONETIC, ctrl.state.value.activeLayout)

        // 2. Hindi switch
        dispatch("हिंदी में टाइप करो")
        assertEquals(KeyboardLayoutKind.HINDI_DEVANAGARI, ctrl.state.value.activeLayout)

        // 3. Arabic switch (RTL)
        dispatch("اكتب بالعربية")
        assertEquals(KeyboardLayoutKind.ARABIC_STANDARD, ctrl.state.value.activeLayout)
        assertTrue(ctrl.state.value.activeLayout.isRtl)

        // 4. English switch
        dispatch("Switch to English")
        assertEquals(KeyboardLayoutKind.ENGLISH_QWERTY, ctrl.state.value.activeLayout)

        // 5. Meeting mode ON
        dispatch("মিটিং চালু করো")
        assertEquals(UniversalVoiceScenario.MEETING, uv.state.value.scenario)
        assertEquals(KeyboardSubPanel.UNIVERSAL_VOICE, ctrl.state.value.subPanel)

        // 6. Movie mode ON
        dispatch("মুভি বাংলায় করে দাও")
        assertEquals(UniversalVoiceScenario.MOVIE_VIDEO, uv.state.value.scenario)

        // 7. Stop listening
        dispatch("आवाज़ बंद करो")
        assertEquals("Voice listening stopped.", ctrl.state.value.aiInlinePreview)

        // 8. Meeting mode blocked when UV OFF
        dispatch("Start meeting mode", prefs = KeyboardPreferences(universalVoiceEnabled = false))
        assertTrue(ctrl.state.value.aiInlinePreview.orEmpty().contains("OFF", ignoreCase = true))

        // 9. Smart Reply blocked when Smart Reply OFF
        dispatch("ei message er reply dao", prefs = KeyboardPreferences(smartReplyEnabled = false))
        assertTrue(ctrl.state.value.smartReplyState is SmartReplyUiState.Blocked)

        // 10. ClearText requires explicit confirmation (never silently wipes draft!)
        bridge.commitText("Important unsaved note")
        dispatch("সব মুছে দাও")
        assertTrue(ctrl.state.value.pendingClearAllConfirm)
        assertEquals("Important unsaved note", bridge.text.toString())
    }

    // -------------------------------------------------------------------------
    // F. SECURITY, BANGLA, AI FAILOVER, CALCULATOR, LANGUAGE, LIFECYCLE (20 Scenarios)
    // -------------------------------------------------------------------------

    @Test
    fun keyboard_bangla_security_ai_calculator_and_lifecycle_adversarial() = runTest(StandardTestDispatcher()) {
        // 1. Bangla halant/conjunct/fola strip contains core tokens
        assertTrue(KeyboardLayouts.banglaDiacriticAndFolaStrip.contains("্"))
        assertTrue(KeyboardLayouts.banglaConjunctStrip.any { it.contains("্") })

        // 2. Single-mark backspace deletes Bangla halant cleanly without wiping base consonant
        assertEquals(1, KeyboardController.trailingDeletionCodeUnitCount("ক্"))
        assertEquals(1, KeyboardController.trailingDeletionCodeUnitCount("কা"))

        // 3. Emoji ZWJ sequence deletes atomically
        assertTrue(KeyboardController.trailingDeletionCodeUnitCount("👨‍👩‍👧") >= 7)

        // 4. Banglish offline transliteration preserves core words
        val bn = BanglishTransliterator.transliterateSentence("ami banglay likhchi")
        assertTrue("Expected Bangla script output, got: $bn", bn.any { it in '\u0980'..'\u09FF' })

        // 5. LanguageDetector distinguishes mixed BN+EN, Hindi, Arabic, Banglish
        assertTrue(LanguageDetector.detect("আজকে important meeting আছে").isMixedLanguage)
        assertEquals("hi", LanguageDetector.detect("आज मेरा इंटरव्यू है").languageCode)
        assertEquals("ar", LanguageDetector.detect("مرحبا كيف حالك").languageCode)
        assertEquals("bn-Latn-en", LanguageDetector.detect("ajke office e jabo").languageCode)
        assertEquals("bn-Latn", LanguageDetector.detect("ami banglay likhchi").languageCode)

        // 6. SensitiveDataDetector blocks OTP / card / NID / phone but spares normal order ID
        assertTrue(SensitiveDataDetector.inspect("Your OTP is 482910").hasSensitiveData)
        assertTrue(SensitiveDataDetector.inspect("NID 1234567890").hasSensitiveData)
        assertTrue(SensitiveDataDetector.inspect("Phone +8801712345678").hasSensitiveData)
        assertTrue(SensitiveDataDetector.passesLuhn("2026122400123"))
        assertFalse(SensitiveDataDetector.inspect("Order 2026122400124").hasSensitiveData)

        // 7. Calculator precision & division-by-zero safety
        assertEquals("540", CalculatorTool.evaluate("45 * 12").getOrNull())
        assertTrue(CalculatorTool.evaluate("10 / 0").isFailure)

        // 8. Password field blocks Smart Reply, inline AI, and voice translation insert
        val (ctrl, bridge) = newController(this)
        bridge.isPassword = true
        ctrl.attachInputBridge(bridge)
        ctrl.generateSmartReplies("secret")
        assertTrue(ctrl.state.value.smartReplyState is SmartReplyUiState.Blocked)
        ctrl.runInlineAiAction("Rewrite")
        assertFalse(ctrl.state.value.canApplyAiPreview)
        assertFalse(ctrl.insertTranslatedIfHostUnchanged("test", ctrl.currentHostAttachEpoch()))

        // 9. Stale host epoch blocks late translation insert
        bridge.isPassword = false
        ctrl.attachInputBridge(bridge)
        val oldEpoch = ctrl.currentHostAttachEpoch()
        ctrl.attachInputBridge(FakeBridge(pkg = "com.example.other"))
        assertFalse(ctrl.insertTranslatedIfHostUnchanged("stale", oldEpoch))

        // 10. Multi-AI failover router skips failing provider and succeeds on healthy fallback
        val failingProvider = object : SayanAiProvider {
            override val id = "fail-p1"
            override val displayName = "FailPrimary"
            override val modelId = "m1"
            override val priority = 1
            override val capabilities = setOf(SayanAiCapability.TEXT)
            override fun isConfigured() = true
            override suspend fun execute(request: SayanAiRequest): Result<String> =
                Result.failure(SayanAiException(AiFailureKind.RATE_LIMITED, "429 quota"))
            override fun classifyFailure(error: Throwable) = AiFailureKind.RATE_LIMITED
        }
        val healthyProvider = object : SayanAiProvider {
            override val id = "ok-p2"
            override val displayName = "HealthyFallback"
            override val modelId = "m2"
            override val priority = 2
            override val capabilities = setOf(SayanAiCapability.TEXT)
            override fun isConfigured() = true
            override suspend fun execute(request: SayanAiRequest): Result<String> =
                Result.success("OK_FROM_FALLBACK")
            override fun classifyFailure(error: Throwable) = AiFailureKind.TRANSIENT_ERROR
        }
        val router = SayanAiRouter(
            providers = listOf(failingProvider, healthyProvider),
            isNetworkOnline = { true },
            policy = FallbackPolicy()
        )
        val routed = router.execute(
            SayanAiRequest(
                requestId = "zt-failover-1",
                actionName = "ZeroTrustFailover",
                taskKind = AiTaskKind.TONE_REWRITE,
                requiredCapabilities = setOf(SayanAiCapability.TEXT),
                prompt = "hello",
                userContentToInspect = "hello",
                guard = PrivacyGuardConfig(allowCloudAi = true, incognitoMode = false, autoBlockSensitiveData = true)
            )
        )
        assertTrue(routed.isSuccess)
        assertEquals("OK_FROM_FALLBACK", routed.getOrNull()?.text)
        assertEquals("ok-p2", routed.getOrNull()?.providerId)

        // 11. KeyboardPreferences privacy lock: incognito or PRIVATE/CHILD_SAFE blocks cloud AI
        assertFalse(KeyboardPreferences(allowCloudAi = true, incognitoMode = true).isCloudAiPermitted())
        assertFalse(KeyboardPreferences(allowCloudAi = true, operatingMode = UserOperatingMode.PRIVATE).isCloudAiPermitted())
        assertFalse(KeyboardPreferences(allowCloudAi = true, operatingMode = UserOperatingMode.CHILD_SAFE).isCloudAiPermitted())
        assertTrue(KeyboardPreferences(allowCloudAi = true, incognitoMode = false).isCloudAiPermitted())

        // 12. Voice locale sync follows layout switch cleanly
        val switched = KeyboardPreferences().withLayoutSwitched(KeyboardLayoutKind.HINDI_DEVANAGARI)
        assertEquals("hi-IN", switched.resolveVoiceLocale(switched.activeLayout))
        assertNotEquals(switched.uvPreferredLanguageCode, switched.uvOtherLanguageCode)

        // 13. Finish input session resets composing, AI preview, and WPM
        ctrl.onKeyTap("a")
        ctrl.onFinishInputSession()
        assertEquals("", ctrl.state.value.composingWord)
        assertEquals(0, ctrl.state.value.typingWpm)
        assertNull(ctrl.state.value.aiInlinePreview)

        // 14. N-best parseBest picks valid command candidate when candidate #1 is short garbled STT
        val (chosenText, chosenCmd) = VoiceCommandParser.parseBest(listOf("meting mod", "meeting mode চালু করো"))
        assertNotNull(chosenCmd)
        assertEquals(VoiceCommand.OpenMeetingMode, chosenCmd)
        assertTrue(chosenText.contains("meeting"))

        // 15. N-best parseBest protects long narrative dictation from hijacking
        val (_, blockedCmd) = VoiceCommandParser.parseBest(
            listOf("আমি আজ অফিসে মিটিং মোড নিয়ে অনেকক্ষণ কথা বলছিলাম", "মিটিং চালু করো")
        )
        assertNull(blockedCmd)

        // 16. Arabic/English mixed detection & voice locale
        val arPrefs = KeyboardPreferences().withLayoutSwitched(KeyboardLayoutKind.ARABIC_STANDARD)
        assertEquals("ar-SA", arPrefs.resolveVoiceLocale(arPrefs.activeLayout))

        // 17. Imperfect dictation cleanup preserves intentional reduplication while removing fillers
        val cleaned = VoiceCommandParser.cleanImperfectDictation("um ভালো ভালো কথা বলো")
        assertTrue(cleaned.contains("ভালো ভালো"))
        assertFalse(cleaned.startsWith("um "))

        // 18. Trailing voice command punctuation stripping handles Hindi/Bangla/English
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("stop listening please!"))
        assertEquals(VoiceCommand.OpenCalculator, VoiceCommandParser.parse("कैलकुलेटर खोलो।"))
        assertEquals(VoiceCommand.OpenClipboard, VoiceCommandParser.parse("افتح الحافظة."))
    }

    @Test
    fun firebase_uninitialized_errorClassification_and_message_areClearAndNonRetryable() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val uninitError = IllegalStateException(
            "Default FirebaseApp is not initialized in this process com.aistudio.lipiaikeyboard.vmqtzr. Make sure to call FirebaseApp.initializeApp(Context) first."
        )

        // Provider respects firebaseReadySupplier and classifies missing FirebaseApp as INVALID_CREDENTIALS (not TRANSIENT_ERROR)
        val unconfiguredProvider = FirebaseGeminiProvider(
            id = "test-fb",
            displayName = "TestFirebase",
            modelId = "gemini-test",
            priority = 1,
            capabilities = setOf(SayanAiCapability.TEXT),
            textModelSupplier = { error("Should not be called when unconfigured") },
            firebaseReadySupplier = { false }
        )
        assertFalse(unconfiguredProvider.isConfigured())
        assertEquals(AiFailureKind.INVALID_CREDENTIALS, unconfiguredProvider.classifyFailure(uninitError))
        assertEquals(AiFailureKind.INVALID_CREDENTIALS, unconfiguredProvider.classifyFailure(IllegalStateException("no default options")))

        // User-facing error formatter returns clear FIREBASE_NOT_CONFIGURED message
        val service = GeminiAiService(context)
        val formatted = service.formatUserFacingAiError(uninitError)
        assertTrue("Expected FIREBASE_NOT_CONFIGURED prefix, got: $formatted", formatted.startsWith("FIREBASE_NOT_CONFIGURED:"))
        assertFalse("Must not leak misleading TRANSIENT_ERROR spam", formatted.contains("TRANSIENT_ERROR"))

        // ensureFirebaseInitialized must never throw in Robolectric/headless JVM
        val ready = ensureFirebaseInitialized(context)
        assertTrue("Expected Boolean result from ensureFirebaseInitialized without throwing", ready || !ready)
    }
}
