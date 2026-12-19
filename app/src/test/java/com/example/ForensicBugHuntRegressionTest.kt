package com.example

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.core.agent.CalculatorTool
import com.example.core.ai.GeminiAiService
import com.example.core.language.BanglishTransliterator
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.language.SwipeGestureDecoder
import com.example.core.language.SwipePoint
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandParser
import com.example.core.multimodal.VoicePipelineLog
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.platform.KeyboardThemeId
import com.example.core.platform.UserOperatingMode
import com.example.data.local.KeyboardPreferences
import com.example.data.local.LipiPreferencesRepository
import com.example.ime.KeyboardController
import com.example.ime.KeyboardSubPanel
import com.example.ui.LipiStudioViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ForensicBugHuntRegressionTest {

    @Before
    @After
    fun resetState() {
        VoicePipelineLog.clear()
    }

    @Test
    fun `forensic_01_unicode_emoji_surrogate_and_bangla_kar_backspace`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val controller = KeyboardController(scope, OfflineDictionaryEngine(), GeminiAiService(context)) {}

        // Emoji surrogate pair counts >= 2 UTF-16 code units, Bangla vowel sign 'া' counts 1
        assertEquals(2, KeyboardController.trailingDeletionCodeUnitCount("Hello 😊"))
        assertEquals(1, KeyboardController.trailingDeletionCodeUnitCount("কা"))
        assertTrue(KeyboardController.trailingDeletionCodeUnitCount("👨‍👩‍👧") >= 2)

        val buffer = StringBuilder("Hi 😊 কা")
        controller.attachInputBridge(object : InputBridge {
            override fun commitText(text: String) { buffer.append(text) }
            override fun setComposingText(text: String) {}
            override fun finishComposing() {}
            override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
                repeat(beforeLength.coerceAtMost(buffer.length)) { buffer.deleteCharAt(buffer.length - 1) }
            }
            override fun performEnter() {}
            override fun moveCursor(delta: Int) {}
            override fun selectAllText(): Boolean = false
            override fun getContextSnapshot(): InputContextSnapshot =
                InputContextSnapshot(textBeforeCursor = buffer.toString(), textAfterCursor = "")
        })

        // First backspace removes 'া' only (keeping base 'ক')
        controller.onBackspaceTap()
        assertEquals("Hi 😊 ক", buffer.toString())

        // Remove 'ক' and space, then verify single backspace removes full emoji 😊 (no broken surrogate!)
        controller.onBackspaceTap()
        controller.onBackspaceTap()
        assertEquals("Hi 😊", buffer.toString())
        controller.onBackspaceTap()
        assertEquals("Hi ", buffer.toString())
        assertFalse(buffer.any { Character.isSurrogate(it) })

        scope.cancel()
    }

    @Test
    fun `forensic_02_provat_multi_char_key_and_zwj_composing_safe`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val controller = KeyboardController(scope, OfflineDictionaryEngine(), GeminiAiService(context)) {}
        val committed = StringBuilder()

        controller.attachInputBridge(object : InputBridge {
            override fun commitText(text: String) { committed.append(text) }
            override fun setComposingText(text: String) {}
            override fun finishComposing() {}
            override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {}
            override fun performEnter() {}
            override fun moveCursor(delta: Int) {}
            override fun selectAllText(): Boolean = false
            override fun getContextSnapshot(): InputContextSnapshot =
                InputContextSnapshot(textBeforeCursor = committed.toString(), textAfterCursor = "")
        })

        controller.setLayout(KeyboardLayoutKind.BANGLA_PROVAT)
        // Provat shifted row includes multi-codepoint conjunct key "শ্" (len 2)
        controller.onKeyTap("শ্")
        assertEquals("শ্", controller.state.value.composingWord)
        controller.onKeyTap("\u200D")
        assertEquals("শ্\u200D", controller.state.value.composingWord)
        controller.onSpaceTap()
        assertEquals("শ্\u200D ", committed.toString())

        scope.cancel()
    }

    @Test
    fun `forensic_03_banglish_url_email_decimal_and_technical_autocorrect_protection`() {
        val dict = OfflineDictionaryEngine()

        // URL, email, code identifiers, acronyms, short tokens must NEVER be mangled
        assertEquals("https://example.com", dict.autocorrectWord("https://example.com", KeyboardLayoutKind.ENGLISH_QWERTY))
        assertEquals("user@gmail.com", dict.autocorrectWord("user@gmail.com", KeyboardLayoutKind.ENGLISH_QWERTY))
        assertEquals("git", dict.autocorrectWord("git", KeyboardLayoutKind.ENGLISH_QWERTY))
        assertEquals("api", dict.autocorrectWord("api", KeyboardLayoutKind.ENGLISH_QWERTY))
        assertEquals("API", dict.autocorrectWord("API", KeyboardLayoutKind.ENGLISH_QWERTY))
        assertEquals("The", dict.autocorrectWord("Teh", KeyboardLayoutKind.ENGLISH_QWERTY))

        // Banglish sentence keeps decimals, emails, and URLs untouched while transliterating Bangla words
        val sentence = BanglishTransliterator.transliterateSentence("ami 3.14 ar user@gmail.com pathalam")
        assertTrue("Expected আমি in '$sentence'", sentence.contains("আমি"))
        assertTrue("Expected decimal 3.14 preserved in '$sentence'", sentence.contains("3.14"))
        assertTrue("Expected email preserved in '$sentence'", sentence.contains("user@gmail.com"))
        assertEquals("৩.১৪", BanglishTransliterator.transliterateWord("3.14"))

        // Banglish hybrid swipe preserves English tokens
        val swipePts = listOf(SwipePoint(0.55f, 0.4f), SwipePoint(0.25f, 0.2f), SwipePoint(0.85f, 0.2f))
        val candidates = SwipeGestureDecoder.decodePath(swipePts, dict, KeyboardLayoutKind.BANGLISH_HYBRID)
        assertTrue(candidates.isNotEmpty())
        assertTrue("Expected ASCII/English or Bangla hybrid candidate, got $candidates", candidates.any { cand -> cand.all { it.code < 128 } })
    }

    @Test
    fun `forensic_04_calculator_commas_and_postfix_percent_plus_modulo`() {
        assertEquals("3500", CalculatorTool.evaluate("1,000 + 2,500").getOrNull())
        assertEquals("20", CalculatorTool.evaluate("200 * 10%").getOrNull())
        assertEquals("1", CalculatorTool.evaluate("10 % 3").getOrNull())
        assertEquals("6750", CalculatorTool.evaluate("15% of 45,000").getOrNull())
    }

    @Test
    fun `forensic_05_host_editorinfo_suppression_and_ai_epoch_race_guard`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var learnedCount = 0
        val controller = KeyboardController(scope, OfflineDictionaryEngine(), GeminiAiService(context)) {
            learnedCount++
        }

        // Field 1: URI/Code + IME_FLAG_NO_PERSONALIZED_LEARNING -> no autocorrect, no learning
        val field1Buffer = StringBuilder()
        controller.attachInputBridge(object : InputBridge {
            override fun commitText(text: String) { field1Buffer.append(text) }
            override fun setComposingText(text: String) {}
            override fun finishComposing() {}
            override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {}
            override fun performEnter() {}
            override fun moveCursor(delta: Int) {}
            override fun selectAllText(): Boolean = false
            override fun getContextSnapshot(): InputContextSnapshot = InputContextSnapshot(
                textBeforeCursor = field1Buffer.toString(),
                textAfterCursor = "",
                isUriOrCodeField = true,
                imeNoPersonalizedLearning = true
            )
        })
        assertTrue(controller.state.value.isStructuredNoCorrectField)
        assertTrue(controller.state.value.isLearningRestrictedByHost)
        "teh".forEach { controller.onKeyTap(it.toString()) }
        controller.onSpaceTap()
        assertEquals("Structured URI/code field must NOT autocorrect 'teh'", "teh ", field1Buffer.toString())
        assertEquals("Host NO_PERSONALIZED_LEARNING must block learning", 0, learnedCount)

        // Start AI Banglish draft on Field 1, then switch host field BEFORE clicking Apply!
        controller.runInlineAiAction("Banglish")
        val previewBeforeSwitch = controller.state.value.aiInlinePreview
        assertNotNull(previewBeforeSwitch)

        val field2Buffer = StringBuilder("ExistingHost2Text")
        controller.attachInputBridge(object : InputBridge {
            override fun commitText(text: String) { field2Buffer.append(text) }
            override fun setComposingText(text: String) {}
            override fun finishComposing() {}
            override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
                repeat(beforeLength.coerceAtMost(field2Buffer.length)) { field2Buffer.deleteCharAt(field2Buffer.length - 1) }
            }
            override fun performEnter() {}
            override fun moveCursor(delta: Int) {}
            override fun selectAllText(): Boolean = true
            override fun getContextSnapshot(): InputContextSnapshot =
                InputContextSnapshot(textBeforeCursor = field2Buffer.toString(), textAfterCursor = "")
        })
        // Attempt stale apply
        controller.replaceFullTextInSandboxOrSelection(previewBeforeSwitch!!)
        assertEquals("Stale AI apply must NOT overwrite newly attached Field 2", "ExistingHost2Text", field2Buffer.toString())

        scope.cancel()
    }

    @Test
    fun `forensic_06_multilingual_voice_nlu_and_privacy_safe_pipeline_log`() {
        assertTrue(VoiceCommandParser.parse("Hey Sayan calculator open করো") is VoiceCommand.OpenCalculator)
        assertTrue(VoiceCommandParser.parse("calculator ta open koro") is VoiceCommand.OpenCalculator)
        assertTrue(VoiceCommandParser.parse("please open clipboard") is VoiceCommand.OpenClipboard)
        assertTrue(VoiceCommandParser.parse("ইমোজি খোলো") is VoiceCommand.OpenEmoji)
        assertTrue(VoiceCommandParser.parse("মাইক বন্ধ করো") is VoiceCommand.StopListening)
        assertTrue(VoiceCommandParser.parse("দয়া করে বাংলা কিবোর্ড চালু করো") is VoiceCommand.SwitchBangla)

        val calcBn = VoiceCommandParser.parse("হিসাব করো ২৫ * ৪")
        assertTrue("Expected Calculate command, got $calcBn", calcBn is VoiceCommand.Calculate)
        assertEquals("25 * 4", (calcBn as VoiceCommand.Calculate).expression)

        val trBn = VoiceCommandParser.parse("ইংরেজিতে অনুবাদ করো আমি ভালো আছি")
        assertTrue(trBn is VoiceCommand.TranslateText)
        assertEquals("English", (trBn as VoiceCommand.TranslateText).targetLanguage)
        assertEquals("আমি ভালো আছি", trBn.payload)

        VoicePipelineLog.record("MIC_RESULT", "len=12")
        assertEquals(1, VoicePipelineLog.events.value.size)
        assertEquals("MIC_RESULT", VoicePipelineLog.events.value.first().stage)
    }

    @Test
    fun `forensic_07_viewmodel_sandbox_cursor_selectall_and_mode_reset`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = LipiStudioViewModel(app)
        try {
            vm.updateSandboxText("HelloWorld")
            vm.keyboardController.onMoveCursor(-5)
            vm.keyboardController.commitTextDirect(" ")
            assertEquals("Hello World", vm.sandboxText.value)

            // Long text selectAll + replaceFullText must replace rather than append!
            val longText = "a".repeat(310)
            vm.updateSandboxText(longText)
            vm.keyboardController.replaceFullTextInSandboxOrSelection("Replaced Cleanly")
            assertEquals("Replaced Cleanly", vm.sandboxText.value)

            // Switching DEVELOPER -> STANDARD must restore number/function row off and default geometry
            vm.applyOperatingMode(UserOperatingMode.DEVELOPER)
            awaitCondition { vm.prefsRepo.preferences.first().operatingMode == UserOperatingMode.DEVELOPER }
            val devPrefs = vm.prefsRepo.preferences.first()
            assertTrue(devPrefs.showNumberRow)
            assertTrue(devPrefs.showFunctionRow)
            assertEquals(KeyboardThemeId.AMBER_TERMINAL, devPrefs.themeId)

            vm.applyOperatingMode(UserOperatingMode.STANDARD)
            awaitCondition { vm.prefsRepo.preferences.first().operatingMode == UserOperatingMode.STANDARD }
            val stdPrefs = vm.prefsRepo.preferences.first()
            assertFalse(stdPrefs.showNumberRow)
            assertFalse(stdPrefs.showFunctionRow)
            assertEquals(50, stdPrefs.keyHeightDp)
            assertEquals(KeyboardThemeId.MIDNIGHT_NEURAL, stdPrefs.themeId)
        } finally {
            vm.prefsRepo.update { KeyboardPreferences() }
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
        }
    }

    private suspend fun awaitCondition(timeoutMs: Long = 5000L, predicate: suspend () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            if (predicate()) return
            kotlinx.coroutines.delay(25)
        }
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertTrue("Condition timed out after ${timeoutMs}ms", predicate())
    }

    @Test
    fun `forensic_10_20_scenario_chaos_fuzz_matrix`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val controller = KeyboardController(scope, OfflineDictionaryEngine(), GeminiAiService(context)) {}
        val buffer = StringBuilder()

        controller.attachInputBridge(object : InputBridge {
            override fun commitText(text: String) { buffer.append(text) }
            override fun setComposingText(text: String) {}
            override fun finishComposing() {}
            override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
                repeat(beforeLength.coerceAtMost(buffer.length)) { buffer.deleteCharAt(buffer.length - 1) }
            }
            override fun performEnter() { buffer.append("\n") }
            override fun moveCursor(delta: Int) {}
            override fun selectAllText(): Boolean = buffer.isNotEmpty()
            override fun getContextSnapshot(): InputContextSnapshot =
                InputContextSnapshot(textBeforeCursor = buffer.toString(), textAfterCursor = "")
        })

        val rng = Random(20261218)
        val layouts = KeyboardLayoutKind.entries
        val keys = listOf("a", "b", "k", "o", "m", "i", ".", "😊", "শ্", "।", " ")
        val panels = KeyboardSubPanel.entries

        repeat(20) { iteration ->
            controller.setLayout(layouts[iteration % layouts.size])
            repeat(15) {
                when (rng.nextInt(7)) {
                    0 -> controller.onKeyTap(keys[rng.nextInt(keys.size)])
                    1 -> controller.onBackspaceTap()
                    2 -> controller.onBackspaceWord()
                    3 -> controller.onSpaceTap()
                    4 -> controller.toggleShift()
                    5 -> controller.setSubPanel(panels[rng.nextInt(panels.size)], toolTabIndex = rng.nextInt(4))
                    else -> controller.cycleLayout(reverse = rng.nextBoolean())
                }
            }
            controller.onFinishInputSession()
        }

        // Verify buffer never ends up with lone unmatched UTF-16 surrogates
        var idx = 0
        while (idx < buffer.length) {
            val c = buffer[idx]
            if (Character.isHighSurrogate(c)) {
                assertTrue("Unmatched high surrogate at $idx", idx + 1 < buffer.length && Character.isLowSurrogate(buffer[idx + 1]))
                idx += 2
            } else {
                assertFalse("Unmatched low surrogate at $idx", Character.isLowSurrogate(c))
                idx += 1
            }
        }
        scope.cancel()
    }
}
