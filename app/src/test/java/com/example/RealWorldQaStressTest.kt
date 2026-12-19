package com.example

import android.app.Application
import android.content.Context
import android.media.AudioManager
import androidx.compose.ui.graphics.luminance
import androidx.test.core.app.ApplicationProvider
import com.example.core.ai.GeminiAiService
import com.example.core.language.BanglishTransliterator
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.LanguageDetector
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.language.SwipeGestureDecoder
import com.example.core.language.SwipePoint
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandParser
import com.example.core.multimodal.VoicePipelineLog
import com.example.core.multimodal.VoiceUiState
import com.example.core.platform.HapticIntensity
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.platform.KeyShapeStyle
import com.example.core.platform.KeySoundPack
import com.example.core.platform.KeyboardLayoutMode
import com.example.core.platform.KeyboardThemeId
import com.example.core.platform.UserOperatingMode
import com.example.core.platform.WallpaperPreset
import com.example.data.local.KeyboardPreferences
import com.example.data.local.LipiPreferencesRepository
import com.example.ime.KeyboardController
import com.example.ime.KeyboardSubPanel
import com.example.ime.paletteForTheme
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RealWorldQaStressTest {

    @Before
    @After
    fun cleanLogs() {
        VoicePipelineLog.clear()
    }

    private fun newBufferBridge(buffer: StringBuilder): InputBridge = object : InputBridge {
        override fun commitText(text: String) { buffer.append(text) }
        override fun setComposingText(text: String) {}
        override fun finishComposing() {}
        override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
            repeat(beforeLength.coerceAtMost(buffer.length)) {
                if (buffer.isNotEmpty()) buffer.deleteCharAt(buffer.length - 1)
            }
        }
        override fun performEnter() { buffer.append("\n") }
        override fun moveCursor(delta: Int) {}
        override fun selectAllText(): Boolean = buffer.isNotEmpty()
        override fun getContextSnapshot(): InputContextSnapshot =
            InputContextSnapshot(textBeforeCursor = buffer.toString(), textAfterCursor = "")
    }

    private fun assertNoBrokenUtf16(text: String) {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (Character.isHighSurrogate(c)) {
                assertTrue("Unmatched high surrogate at $i in '$text'", i + 1 < text.length && Character.isLowSurrogate(text[i + 1]))
                i += 2
            } else {
                assertFalse("Unmatched low surrogate at $i in '$text'", Character.isLowSurrogate(c))
                i += 1
            }
        }
        assertFalse("Trailing dangling ZWJ in '$text'", text.endsWith("\u200D"))
    }

    private fun contrastRatio(a: androidx.compose.ui.graphics.Color, b: androidx.compose.ui.graphics.Color): Float {
        val l1 = a.luminance() + 0.05f
        val l2 = b.luminance() + 0.05f
        return max(l1, l2) / min(l1, l2)
    }

    private suspend fun awaitCondition(timeoutMs: Long = 5000L, predicate: suspend () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            if (predicate()) return
            kotlinx.coroutines.delay(25)
        }
        ShadowLooper.idleMainLooper()
        assertTrue("Condition timed out after ${timeoutMs}ms", predicate())
    }

    @Test
    fun `qa_p1_unicode_bangla_conjuncts_kar_fala_and_complex_emoji_backspace`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val controller = KeyboardController(scope, OfflineDictionaryEngine(), GeminiAiService(ctx)) {}

        // 1. Complex multi-codepoint emoji clusters delete cleanly in 1 backspace without orphan surrogates/ZWJ
        val emojiSamples = listOf("😊", "❤️", "👩🏽‍🔬", "👨‍👩‍👧", "👩‍⚕️", "🇧🇩")
        for (emoji in emojiSamples) {
            val buf = StringBuilder("Hi $emoji")
            controller.attachInputBridge(newBufferBridge(buf))
            controller.onBackspaceTap()
            assertEquals("Failed atomic backspace for emoji $emoji", "Hi ", buf.toString())
            assertNoBrokenUtf16(buf.toString())
        }

        // 2. Bangla কার, হসন্ত & যুক্তাক্ষর step-by-step editing (ক + ্ + ষ -> ক্ষ -> deleting শেষ mark leaves base intact)
        val banglaBuf = StringBuilder("ক্")
        controller.attachInputBridge(newBufferBridge(banglaBuf))
        assertEquals(1, KeyboardController.trailingDeletionCodeUnitCount("ক্"))
        controller.onBackspaceTap()
        assertEquals("ক", banglaBuf.toString())

        // কার deletion preserves base letter
        val karBuf = StringBuilder("বাংলা")
        controller.attachInputBridge(newBufferBridge(karBuf))
        controller.onBackspaceTap()
        assertEquals("বাংল", karBuf.toString())

        // 3. Phonetic Bangla conjuncts & Fala typing via KeyboardController
        val bnTyped = StringBuilder()
        controller.attachInputBridge(newBufferBridge(bnTyped))
        controller.setLayout(KeyboardLayoutKind.BANGLA_PHONETIC)
        "ami bangla likhchi ".forEach { ch ->
            if (ch == ' ') controller.onSpaceTap() else controller.onKeyTap(ch.toString())
        }
        assertTrue("Expected Bangla phonetic commit in '$bnTyped'", bnTyped.toString().contains("আমি") && bnTyped.toString().contains("বাংলা"))
        assertNoBrokenUtf16(bnTyped.toString())

        // Hindi & Arabic typing verification
        val hiTyped = StringBuilder()
        controller.attachInputBridge(newBufferBridge(hiTyped))
        controller.setLayout(KeyboardLayoutKind.HINDI_DEVANAGARI)
        listOf("न", "म", "स", "्", "त", "े").forEach { controller.onKeyTap(it) }
        controller.onSpaceTap()
        assertEquals("नमस्ते ", hiTyped.toString())

        val arTyped = StringBuilder()
        controller.attachInputBridge(newBufferBridge(arTyped))
        controller.setLayout(KeyboardLayoutKind.ARABIC_STANDARD)
        listOf("س", "ل", "ا", "م").forEach { controller.onKeyTap(it) }
        controller.onSpaceTap()
        assertEquals("سلام ", arTyped.toString())
        assertEquals("ar", LanguageDetector.detect(arTyped.toString()).languageCode)

        scope.cancel()
    }

    @Test
    fun `qa_p2_banglish_natural_variants_technical_preservation_and_autocorrect_undo`() = runBlocking {
        // Natural Banglish variations
        assertEquals("আমি", BanglishTransliterator.transliterateWord("ami"))
        assertEquals("আমার", BanglishTransliterator.transliterateWord("amr"))
        assertEquals("কেমন", BanglishTransliterator.transliterateWord("kemon"))
        assertEquals("কেমন", BanglishTransliterator.transliterateWord("kmn"))
        assertEquals("ভালো", BanglishTransliterator.transliterateWord("valo"))
        assertEquals("ভালো", BanglishTransliterator.transliterateWord("vlo"))
        assertEquals("ভালো", BanglishTransliterator.transliterateWord("bhalo"))
        assertEquals("করব", BanglishTransliterator.transliterateWord("korbo"))
        assertEquals("করো", BanglishTransliterator.transliterateWord("koro"))
        assertEquals("করছি", BanglishTransliterator.transliterateWord("korchi"))
        assertEquals("করতেছি", BanglishTransliterator.transliterateWord("kortechi"))
        assertEquals("যাচ্ছি", BanglishTransliterator.transliterateWord("jacchi"))
        assertEquals("আসছি", BanglishTransliterator.transliterateWord("aschi"))
        assertEquals("সবাই", BanglishTransliterator.transliterateWord("sobai"))

        // Code, URL, email, IP, Unix/Windows paths, handles, hashtags, decimals must stay intact inside sentences
        val mixed = BanglishTransliterator.transliterateSentence(
            "ami 192.168.1.1 ar /usr/local/bin user@gmail.com @sayan_dev #lipi 3.14 pathalam"
        )
        assertTrue(mixed.contains("আমি"))
        assertTrue(mixed.contains("192.168.1.1"))
        assertTrue(mixed.contains("/usr/local/bin"))
        assertTrue(mixed.contains("user@gmail.com"))
        assertTrue(mixed.contains("@sayan_dev"))
        assertTrue(mixed.contains("#lipi"))
        assertTrue(mixed.contains("3.14"))
        assertEquals("২০২৬।", BanglishTransliterator.transliterateWord("2026."))
        assertEquals("2026.", BanglishTransliterator.transliterateSentence("2026."))

        // Autocorrect Undo: "Teh" + Space -> "The ", then immediate Backspace restores "Teh"
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val controller = KeyboardController(scope, OfflineDictionaryEngine(), GeminiAiService(ctx)) {}
        val buf = StringBuilder()
        controller.attachInputBridge(newBufferBridge(buf))
        controller.setLayout(KeyboardLayoutKind.ENGLISH_QWERTY)

        "Teh".forEach { controller.onKeyTap(it.toString()) }
        controller.onSpaceTap()
        assertEquals("The ", buf.toString())
        controller.onBackspaceTap()
        assertEquals("Immediate backspace after autocorrect must undo back to 'Teh'", "Teh", buf.toString())

        scope.cancel()
    }

    @Test
    fun `qa_p3_full_customization_persistence_and_operating_mode_reset`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo1 = LipiPreferencesRepository(app)
        try {
            repo1.update {
                KeyboardPreferences(
                    activeLayout = KeyboardLayoutKind.BANGLA_PROVAT,
                    themeId = KeyboardThemeId.GLASSMORPHISM,
                    layoutMode = KeyboardLayoutMode.FLOATING_COMPACT,
                    keyShape = KeyShapeStyle.GLASS,
                    keyHeightDp = 60,
                    keySpacingDp = 8,
                    fontSizeSp = 22,
                    hapticEnabled = false,
                    hapticIntensity = HapticIntensity.STRONG,
                    soundEnabled = true,
                    soundPack = KeySoundPack.MECHANICAL,
                    animationsEnabled = false,
                    darkModeOverride = "LIGHT",
                    showNumberRow = true,
                    showFunctionRow = true,
                    keyAlpha = 0.62f,
                    keyBorderWidthDp = 1.8f,
                    keyShadowDp = 4.0f,
                    wallpaperPreset = WallpaperPreset.AURORA_GRADIENT,
                    customToolbarTools = listOf("AI", "Clip", "Tools"),
                    onboardingCompleted = true
                )
            }
            ShadowLooper.idleMainLooper()

            // Fresh repository instance reading back persisted DataStore
            val repo2 = LipiPreferencesRepository(app)
            val loaded = repo2.preferences.first()
            assertEquals(KeyboardLayoutKind.BANGLA_PROVAT, loaded.activeLayout)
            assertEquals(KeyboardThemeId.GLASSMORPHISM, loaded.themeId)
            assertEquals(KeyboardLayoutMode.FLOATING_COMPACT, loaded.layoutMode)
            assertEquals(KeyShapeStyle.GLASS, loaded.keyShape)
            assertEquals(60, loaded.keyHeightDp)
            assertEquals(8, loaded.keySpacingDp)
            assertEquals(22, loaded.fontSizeSp)
            assertFalse(loaded.hapticEnabled)
            assertEquals(HapticIntensity.STRONG, loaded.hapticIntensity)
            assertTrue(loaded.soundEnabled)
            assertEquals(KeySoundPack.MECHANICAL, loaded.soundPack)
            assertFalse(loaded.animationsEnabled)
            assertEquals("LIGHT", loaded.darkModeOverride)
            assertTrue(loaded.showNumberRow)
            assertTrue(loaded.showFunctionRow)
            assertEquals(0.62f, loaded.keyAlpha, 0.01f)
            assertEquals(1.8f, loaded.keyBorderWidthDp, 0.01f)
            assertEquals(4.0f, loaded.keyShadowDp, 0.01f)
            assertEquals(WallpaperPreset.AURORA_GRADIENT, loaded.wallpaperPreset)
            assertEquals(listOf("AI", "Clip", "Tools"), loaded.customToolbarTools)
            assertTrue(loaded.onboardingCompleted)

            // ViewModel operating mode switch: DEVELOPER -> AI_MODE must NOT keep developer rows/theme stuck
            val vm = LipiStudioViewModel(app)
            vm.applyOperatingMode(UserOperatingMode.DEVELOPER)
            awaitCondition { vm.prefsRepo.preferences.first().operatingMode == UserOperatingMode.DEVELOPER }
            vm.applyOperatingMode(UserOperatingMode.AI_MODE)
            awaitCondition { vm.prefsRepo.preferences.first().operatingMode == UserOperatingMode.AI_MODE }
            val aiPrefs = vm.prefsRepo.preferences.first()
            assertFalse(aiPrefs.showNumberRow)
            assertFalse(aiPrefs.showFunctionRow)
            assertNotEquals(KeyboardThemeId.AMBER_TERMINAL, aiPrefs.themeId)
        } finally {
            repo1.update { KeyboardPreferences() }
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun `qa_p4_all_20_keyboard_themes_luminance_and_onAccent_contrast_audit`() {
        for (themeId in KeyboardThemeId.entries) {
            val p = paletteForTheme(themeId)
            val keyContrast = contrastRatio(p.keyBg, p.textPrimary)
            val accentTextContrast = contrastRatio(p.accent, p.onAccent)
            assertTrue(
                "Theme $themeId keyBg/textPrimary contrast too low: $keyContrast",
                keyContrast >= 4.2f
            )
            assertTrue(
                "Theme $themeId accent/onAccent contrast too low: $accentTextContrast",
                accentTextContrast >= 4.2f
            )
        }
        // Specific regression check: LIGHT and WARM_PAPER_LIGHT use dark teal #0F766E -> must use bright white onAccent
        assertTrue(paletteForTheme(KeyboardThemeId.WARM_PAPER_LIGHT).onAccent.luminance() > 0.9f)
        assertTrue(paletteForTheme(KeyboardThemeId.LIGHT).onAccent.luminance() > 0.9f)
    }

    @Test
    fun `qa_p5_p9_voice_commands_barge_in_and_lifecycle_cleanup`() = runBlocking {
        // Every requested Banglish/Bangla/English natural command
        assertTrue(VoiceCommandParser.parse("আমার calculator খুলে দাও") is VoiceCommand.OpenCalculator)
        assertTrue(VoiceCommandParser.parse("calculator ta open koro") is VoiceCommand.OpenCalculator)
        assertTrue(VoiceCommandParser.parse("please open clipboard") is VoiceCommand.OpenClipboard)
        assertTrue(VoiceCommandParser.parse("clipboard kholo") is VoiceCommand.OpenClipboard)
        assertTrue(VoiceCommandParser.parse("আমার clipboard খুলে দাও") is VoiceCommand.OpenClipboard)
        assertTrue(VoiceCommandParser.parse("tools kholo") is VoiceCommand.OpenTools)
        assertTrue(VoiceCommandParser.parse("tools দেখাও") is VoiceCommand.OpenTools)
        assertTrue(VoiceCommandParser.parse("stop") is VoiceCommand.StopListening)
        assertTrue(VoiceCommandParser.parse("stop now") is VoiceCommand.StopListening)
        assertTrue(VoiceCommandParser.parse("mic off koro") is VoiceCommand.StopListening)
        assertTrue(VoiceCommandParser.parse("mic bondho koro") is VoiceCommand.StopListening)
        assertTrue(VoiceCommandParser.parse("listening bondho koro") is VoiceCommand.StopListening)
        assertTrue(VoiceCommandParser.parse("প্লিজ বন্ধ করো") is VoiceCommand.StopListening)
        assertTrue(VoiceCommandParser.parse("থামো") is VoiceCommand.StopListening)
        assertTrue(VoiceCommandParser.parse("বন্ধ করো") is VoiceCommand.StopListening)
        assertTrue(VoiceCommandParser.parse("listening বন্ধ করো") is VoiceCommand.StopListening)
        assertTrue(VoiceCommandParser.parse("আর শুনবে না") is VoiceCommand.StopListening)
        assertTrue(VoiceCommandParser.parse("আর শুনো না") is VoiceCommand.StopListening)
        assertTrue(VoiceCommandParser.parse("বাংলায় সুইচ করো") is VoiceCommand.SwitchBangla)
        assertTrue(VoiceCommandParser.parse("make it polite") is VoiceCommand.VoiceRewrite)
        assertTrue(VoiceCommandParser.parse("make it shorter") is VoiceCommand.VoiceRewrite)
        assertTrue(VoiceCommandParser.parse("grammar check") is VoiceCommand.VoiceRewrite)
        assertTrue(VoiceCommandParser.parse("note khojo meeting") is VoiceCommand.VoiceSearch)
        assertTrue(VoiceCommandParser.parse("search for invoice") is VoiceCommand.VoiceSearch)
        val trDraftBn = VoiceCommandParser.parse("বাংলায় অনুবাদ করো")
        assertTrue(trDraftBn is VoiceCommand.TranslateText && trDraftBn.targetLanguage == "Bangla" && trDraftBn.payload.isEmpty())
        val trMixed = VoiceCommandParser.parse("english e translate koro ami bhalo achi")
        assertTrue(trMixed is VoiceCommand.TranslateText && trMixed.targetLanguage == "English" && trMixed.payload == "ami bhalo achi")

        // Lifecycle & audio focus / call guard + TTS-to-Mic barge-in trace
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.mode = AudioManager.MODE_IN_CALL
        val speechTts = SpeechAndTtsManager(ctx)
        speechTts.initTts()
        ShadowLooper.idleMainLooper()

        speechTts.speak("Hello Sayan", "en-US")
        // Starting mic during active TTS must barge in (call stopSpeaking) and respect active call
        speechTts.startListening("en-US")
        assertTrue(speechTts.voiceState.value is VoiceUiState.Error)
        assertFalse(speechTts.isTtsSpeaking.value)
        assertTrue(VoicePipelineLog.events.value.any { it.stage == "MIC_BLOCKED" })

        am.mode = AudioManager.MODE_NORMAL
        speechTts.stopListening()
        assertEquals(VoiceUiState.Idle, speechTts.voiceState.value)

        speechTts.release()
        assertEquals(VoiceUiState.Idle, speechTts.voiceState.value)
        assertFalse(speechTts.isTtsSpeaking.value)
    }

    @Test
    fun `qa_p10_ai_apply_drift_and_password_safety`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val controller = KeyboardController(scope, OfflineDictionaryEngine(), GeminiAiService(ctx)) {}

        val buf = StringBuilder("ami bari jabo")
        controller.attachInputBridge(newBufferBridge(buf))
        controller.runInlineAiAction("Banglish")
        val preview = controller.state.value.aiInlinePreview
        assertNotNull(preview)
        assertTrue(controller.state.value.canApplyAiPreview)

        // User modifies same field AFTER AI started -> Apply must reject stale replacement
        controller.onKeyTap("a")
        controller.onSpaceTap()
        val afterUserEdit = buf.toString()
        controller.replaceFullTextInSandboxOrSelection(preview!!)
        assertEquals("User edit after AI start must cancel stale Apply", afterUserEdit, buf.toString())

        // User switches language AFTER AI started -> Apply must reject stale replacement
        val buf2 = StringBuilder("kemon acho")
        controller.attachInputBridge(newBufferBridge(buf2))
        controller.setLayout(KeyboardLayoutKind.ENGLISH_QWERTY)
        controller.runInlineAiAction("Banglish")
        val preview2 = controller.state.value.aiInlinePreview!!
        controller.setLayout(KeyboardLayoutKind.ARABIC_STANDARD)
        controller.replaceFullTextInSandboxOrSelection(preview2)
        assertEquals("Language drift after AI start must cancel stale Apply", "kemon acho", buf2.toString())

        // Password field must hard-block AI & learning
        val pwBuf = StringBuilder("s3cr3tPass")
        controller.attachInputBridge(object : InputBridge by newBufferBridge(pwBuf) {
            override fun getContextSnapshot(): InputContextSnapshot = InputContextSnapshot(
                textBeforeCursor = pwBuf.toString(),
                textAfterCursor = "",
                isPasswordField = true
            )
        })
        controller.runInlineAiAction("Rewrite")
        assertFalse(controller.state.value.canApplyAiPreview)
        assertTrue(controller.state.value.aiInlinePreview.orEmpty().contains("Blocked"))

        scope.cancel()
    }

    @Test
    fun `qa_p15_16_scenario_chaos_rapid_input_swipe_switch_stress_matrix`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dict = OfflineDictionaryEngine()
        val controller = KeyboardController(scope, dict, GeminiAiService(ctx)) {}
        val rng = Random(424242)
        val buf = StringBuilder()
        val emojiPool = listOf("😊", "👩🏽‍🔬", "👨‍👩‍👧", "❤️", "🇧🇩")

        controller.attachInputBridge(newBufferBridge(buf))

        // Stress across 16 rapid chaotic sessions combining typing, swipe, emoji, Bangla/Hindi/Arabic switch, subpanels, and session resets
        repeat(16) { scenario ->
            val targetLayout = KeyboardLayoutKind.entries[scenario % KeyboardLayoutKind.entries.size]
            controller.setLayout(targetLayout)
            repeat(20) {
                when (rng.nextInt(8)) {
                    0 -> controller.onKeyTap(('a' + rng.nextInt(26)).toString())
                    1 -> controller.onKeyTap(emojiPool[rng.nextInt(emojiPool.size)])
                    2 -> controller.onBackspaceTap()
                    3 -> controller.onBackspaceWord()
                    4 -> controller.onSpaceTap()
                    5 -> controller.onSwipeCompleted(
                        listOf(SwipePoint(0.15f, 0.3f), SwipePoint(0.5f, 0.5f), SwipePoint(0.8f, 0.25f))
                    )
                    6 -> controller.setSubPanel(KeyboardSubPanel.entries[rng.nextInt(KeyboardSubPanel.entries.size)])
                    else -> controller.cycleLayout(reverse = rng.nextBoolean())
                }
            }
            assertFalse(controller.state.value.suggestions.size > 4)
            controller.onFinishInputSession()
        }

        // Clean buffer verification: no orphan surrogates, no unclosed composing word, no crash
        assertNoBrokenUtf16(buf.toString())
        assertEquals("", controller.state.value.composingWord)
        assertFalse(controller.state.value.isAiRunning)
        scope.cancel()
    }
}
