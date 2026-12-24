package com.example

import com.example.core.ai.GeminiAiService
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandDispatcherGuard
import com.example.core.multimodal.VoiceCommandParser
import com.example.core.multimodal.VoicePipelineLog
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.platform.PlatformTarget
import com.example.core.universalvoice.UniversalVoiceEngine
import com.example.core.universalvoice.UniversalVoiceScenario
import com.example.core.universalvoice.UniversalVoiceStatus
import com.example.data.local.KeyboardPreferences
import com.example.ime.KeyboardController
import com.example.ime.TypingSpeedTracker
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class VoiceCommandAdversarialTest {

    private class FakeInputBridge(
        initialText: String = "",
        var isPassword: Boolean = false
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
            isEmailField = false,
            isNumericField = false,
            isUriOrCodeField = false,
            imeNoPersonalizedLearning = false,
            packageName = "com.example.chat",
            platformTarget = PlatformTarget.ANDROID_HANDHELD_IME
        )
    }

    @Test
    fun banglaMatrix_everyRequiredPhraseMapsToExactCommand() {
        val cases: List<Pair<String, VoiceCommand>> = listOf(
            "বাংলায় টাইপ করো" to VoiceCommand.SwitchBangla,
            "বাংলায় টাইপ করো" to VoiceCommand.SwitchBangla,
            "কীবোর্ড ইংরেজি করো" to VoiceCommand.SwitchEnglish,
            "কিবোর্ড ইংরেজি করো" to VoiceCommand.SwitchEnglish,
            "মিটিং মোড চালু করো" to VoiceCommand.OpenMeetingMode,
            "মুভি ট্রান্সলেট করো" to VoiceCommand.OpenMovieMode,
            "এই লেখাটা ঠিক করে দাও" to VoiceCommand.VoiceRewrite("Grammar & Spelling", ""),
            "এই মেসেজের রিপ্লাই লিখো" to VoiceCommand.SmartReply,
            "এই ইমেইলের রিপ্লাই লিখো" to VoiceCommand.WriteEmailReply,
            "ভয়েস বন্ধ করো" to VoiceCommand.StopListening,
            "ভয়েস বন্ধ করো" to VoiceCommand.StopListening
        )
        for ((spoken, expected) in cases) {
            assertEquals("Failed Bangla command: '$spoken'", expected, VoiceCommandParser.parse(spoken))
        }
    }

    @Test
    fun banglishMatrix_everyRequiredPhraseMapsToExactCommand() {
        val cases: List<Pair<String, VoiceCommand>> = listOf(
            "Banglay type koro" to VoiceCommand.SwitchBangla,
            "Keyboard English koro" to VoiceCommand.SwitchEnglish,
            "Meeting mode chalu koro" to VoiceCommand.OpenMeetingMode,
            "Movie translate koro" to VoiceCommand.OpenMovieMode,
            "Ei message er reply likho" to VoiceCommand.SmartReply,
            "Ei email er reply likho" to VoiceCommand.WriteEmailReply
        )
        for ((spoken, expected) in cases) {
            assertEquals("Failed Banglish command: '$spoken'", expected, VoiceCommandParser.parse(spoken))
        }
    }

    @Test
    fun englishMatrix_everyRequiredPhraseMapsToExactCommand() {
        val cases: List<Pair<String, VoiceCommand>> = listOf(
            "Switch to Bangla" to VoiceCommand.SwitchBangla,
            "Switch to English" to VoiceCommand.SwitchEnglish,
            "Start meeting mode" to VoiceCommand.OpenMeetingMode,
            "Translate the movie" to VoiceCommand.OpenMovieMode,
            "Reply to this message" to VoiceCommand.SmartReply,
            "Reply to this email" to VoiceCommand.WriteEmailReply,
            "Rewrite this text" to VoiceCommand.VoiceRewrite("Rewrite", ""),
            "Stop listening" to VoiceCommand.StopListening
        )
        for ((spoken, expected) in cases) {
            assertEquals("Failed English command: '$spoken'", expected, VoiceCommandParser.parse(spoken))
        }
    }

    @Test
    fun naturalVariationsAndOrthographicVariants_mapToExactCommands() {
        val cases: List<Pair<String, VoiceCommand>> = listOf(
            "বাংলা করে দাও" to VoiceCommand.SwitchBangla,
            "বাংলায় টাইপিং চালু কর" to VoiceCommand.SwitchBangla,
            "বাংলায় টাইপিং চালু কর" to VoiceCommand.SwitchBangla,
            "ইংরেজি কীবোর্ডে যাও" to VoiceCommand.SwitchEnglish,
            "ইংরেজি করো" to VoiceCommand.SwitchEnglish,
            "মিটিংটা চালু কর" to VoiceCommand.OpenMeetingMode,
            "মিটিং মোড অন কর" to VoiceCommand.OpenMeetingMode,
            "এই মুভিটা বাংলায় করে দাও" to VoiceCommand.OpenMovieMode,
            "এই মুভিটা বাংলায় করে দাও" to VoiceCommand.OpenMovieMode,
            "এই মেসেজটার একটা উত্তর লিখে দাও" to VoiceCommand.SmartReply,
            "মেসেজের রিপ্লাই লিখে দাও" to VoiceCommand.SmartReply,
            "এই মেইলটার রিপ্লাই বানিয়ে দাও" to VoiceCommand.WriteEmailReply,
            "এই ই-মেইলের রিপ্লাই লিখো" to VoiceCommand.WriteEmailReply,
            "ইমেইলের রিপ্লাই বানিয়ে দাও" to VoiceCommand.WriteEmailReply,
            "মেইলের রিপ্লাই লিখে দাও" to VoiceCommand.WriteEmailReply,
            "ভয়েসটা বন্ধ কর" to VoiceCommand.StopListening,
            "শোনা বন্ধ করো" to VoiceCommand.StopListening,
            "সব ক্লিয়ার করো" to VoiceCommand.ClearText,
            "um, please মিটিং মোড চালু করো!" to VoiceCommand.OpenMeetingMode,
            "stop stop" to VoiceCommand.StopListening,
            "বন্ধ বন্ধ" to VoiceCommand.StopListening
        )
        for ((spoken, expected) in cases) {
            assertEquals("Failed natural variation: '$spoken'", expected, VoiceCommandParser.parse(spoken))
        }
    }

    @Test
    fun rewriteAndTranslate_stripPlaceholderPronounsWhileKeepingRealPayload() {
        assertEquals(VoiceCommand.VoiceRewrite("Rewrite", ""), VoiceCommandParser.parse("Rewrite this text"))
        assertEquals(VoiceCommand.VoiceRewrite("Rewrite", ""), VoiceCommandParser.parse("Rewrite the message"))
        assertEquals(VoiceCommand.VoiceRewrite("Rewrite", ""), VoiceCommandParser.parse("Rewrite এটা"))
        assertEquals(
            VoiceCommand.VoiceRewrite("Rewrite", "I will reach late"),
            VoiceCommandParser.parse("Rewrite I will reach late")
        )
        assertEquals(
            VoiceCommand.TranslateText("English", ""),
            VoiceCommandParser.parse("Translate this into English")
        )
        assertEquals(
            VoiceCommand.TranslateText("English", "আমি ভালো আছি"),
            VoiceCommandParser.parse("Translate this into English আমি ভালো আছি")
        )
        assertEquals(
            VoiceCommand.TranslateText("English", ""),
            VoiceCommandParser.parse("Translate this text into English")
        )
    }

    @Test
    fun falseCommandDefense_narrativeAndQuotedSpeechReturnNull() {
        val falsePositives = listOf(
            "আজকে মিটিং মোড নিয়ে একটা কথা বলছিলাম",
            "আমি movie translate করার কথা ভাবছিলাম",
            "মিটিং মোড নিয়ে ভাবছিলাম",
            "movie translate করার কথা",
            "I was thinking about switch to Bangla later",
            "We are talking about meeting mode for my report",
            "\"Stop listening\"",
            "\"মিটিং মোড চালু করো\"",
            "আমি জানতে চাই কিভাবে মুভি ট্রান্সলেট করে?",
            "সে আমাকে বলেছিল ভয়েস বন্ধ করো",
            "কেন কীবোর্ড ইংরেজি করো কাজ করছে না?",
            "আজকে মিটিং মোড নিয়ে একটা প্ল্যান করছি"
        )
        for (sentence in falsePositives) {
            assertNull(
                "False positive command fired on dictation: '$sentence'",
                VoiceCommandParser.parse(sentence)
            )
        }
        // Protected narrative sentences must NOT be overridden by N-best alternative #2
        val (picked, cmd) = VoiceCommandParser.parseBest(
            listOf("আমি movie translate করার কথা ভাবছিলাম", "movie translate করো")
        )
        assertEquals("আমি movie translate করার কথা ভাবছিলাম", picked)
        assertNull(cmd)
    }

    @Test
    fun activeSessionOverrideCommands_parseCorrectlyDuringUvListening() {
        val activeOverrides = listOf(
            "বাংলায় টাইপ করো" to VoiceCommand.SwitchBangla,
            "ইংরেজি করো" to VoiceCommand.SwitchEnglish,
            "মিটিং মোড চালু করো" to VoiceCommand.OpenMeetingMode,
            "মুভি ট্রান্সলেট করো" to VoiceCommand.OpenMovieMode,
            "ভয়েস বন্ধ করো" to VoiceCommand.StopListening,
            "Banglish করো" to VoiceCommand.SetPreferredLanguage("bn-Latn")
        )
        for ((spoken, expected) in activeOverrides) {
            val parsed = VoiceCommandParser.parse(spoken)
            assertEquals("Active session command failed: '$spoken'", expected, parsed)
            val isOverride = parsed is VoiceCommand.StopListening ||
                parsed is VoiceCommand.StopSpeaking ||
                parsed is VoiceCommand.OpenMeetingMode ||
                parsed is VoiceCommand.OpenMovieMode ||
                parsed is VoiceCommand.SwitchBangla ||
                parsed is VoiceCommand.SwitchEnglish ||
                parsed is VoiceCommand.SwitchHindi ||
                parsed is VoiceCommand.SwitchArabic ||
                parsed is VoiceCommand.SetPreferredLanguage
            assertTrue("Expected UV override flag true for $parsed", isOverride)
        }
    }

    @Test
    fun nBestRecovery_recoversShortCorruptedCommandCandidate() {
        val (picked, cmd) = VoiceCommandParser.parseBest(
            listOf("কিবোর্ড ইংলিশ করে", "কীবোর্ড ইংরেজি করো")
        )
        assertEquals("কীবোর্ড ইংরেজি করো", picked)
        assertEquals(VoiceCommand.SwitchEnglish, cmd)
    }

    @Test
    fun duplicateCommandGuard_deduplicatesRapidRepeatsAndLogsDedup() {
        VoicePipelineLog.clear()
        var nowMs = 10_000L
        val guard = VoiceCommandDispatcherGuard(
            defaultCooldownMs = 1_200L,
            editCooldownMs = 750L,
            nowMsProvider = { nowMs }
        )

        // Rapid triple repeat of "মিটিং মোড চালু করো" -> only 1st executes
        assertTrue(guard.shouldExecute(VoiceCommand.OpenMeetingMode))
        nowMs += 300L
        assertFalse(guard.shouldExecute(VoiceCommand.OpenMeetingMode))
        nowMs += 500L
        assertFalse(guard.shouldExecute(VoiceCommand.OpenMeetingMode))
        assertTrue(VoicePipelineLog.events.value.any { it.stage == "DEDUP" && it.detail.contains("OpenMeetingMode") })

        // Different command executes immediately without waiting for cooldown
        nowMs += 100L
        assertTrue(guard.shouldExecute(VoiceCommand.SwitchEnglish))

        // After default cooldown expires, same command executes again
        nowMs += 1_300L
        assertTrue(guard.shouldExecute(VoiceCommand.SwitchEnglish))

        // Destructive ClearText uses edit cooldown (750ms)
        nowMs += 100L
        assertTrue(guard.shouldExecute(VoiceCommand.ClearText))
        nowMs += 400L
        assertFalse(guard.shouldExecute(VoiceCommand.ClearText))
        nowMs += 400L
        assertTrue(guard.shouldExecute(VoiceCommand.ClearText))
    }

    @Test
    fun dangerousClearText_requiresConfirmationAndPreservesText() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val controller = KeyboardController(
            scope = scope,
            dictionary = OfflineDictionaryEngine(),
            geminiAiService = GeminiAiService(RuntimeEnvironment.getApplication()),
            typingSpeedTracker = TypingSpeedTracker(),
            onLearnWord = {}
        )
        val bridge = FakeInputBridge(initialText = "Important draft message")
        controller.attachInputBridge(bridge)

        assertEquals(VoiceCommand.ClearText, VoiceCommandParser.parse("সব লেখা মুছে দাও"))
        controller.requestClearAllConfirmation()

        assertTrue("ClearText must set pendingClearAllConfirm = true", controller.state.value.pendingClearAllConfirm)
        assertEquals("Text must NOT be wiped before confirmation", "Important draft message", bridge.committed.toString())
    }

    @Test
    fun universalVoiceEngine_modeSwitchAndPausePreserveSafetyAndResetMeetingSpeaker() = runTest {
        val app = RuntimeEnvironment.getApplication()
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val engine = UniversalVoiceEngine(
            scope = scope,
            geminiAiService = GeminiAiService(app),
            speechTts = SpeechAndTtsManager(app)
        )

        engine.selectScenario(UniversalVoiceScenario.MOVIE_VIDEO, hasMicPermission = true)
        assertEquals(UniversalVoiceScenario.MOVIE_VIDEO, engine.state.value.scenario)

        engine.selectScenario(UniversalVoiceScenario.MEETING, hasMicPermission = true)
        assertEquals(UniversalVoiceScenario.MEETING, engine.state.value.scenario)
        assertEquals("Speaker 1", engine.state.value.activeSpeakerLabel)

        engine.pauseSession()
        assertEquals(UniversalVoiceStatus.PAUSED, engine.state.value.status)
        assertFalse(engine.state.value.isMicActive)
        assertFalse(engine.state.value.isTranslatingChunk)
        assertTrue(engine.state.value.isPaused)
        assertEquals(UniversalVoiceScenario.MEETING, engine.state.value.scenario)
    }

    @Test
    fun multilingualChain_staysSynchronizedAcrossFiveLanguagesAndBack() {
        var prefs = KeyboardPreferences()
        val steps: List<Pair<KeyboardLayoutKind, String>> = listOf(
            KeyboardLayoutKind.BANGLA_PHONETIC to "bn-BD",
            KeyboardLayoutKind.ENGLISH_QWERTY to "en-US",
            KeyboardLayoutKind.BANGLISH_HYBRID to "bn-BD",
            KeyboardLayoutKind.HINDI_DEVANAGARI to "hi-IN",
            KeyboardLayoutKind.ARABIC_STANDARD to "ar-SA",
            KeyboardLayoutKind.BANGLA_FIXED to "bn-BD"
        )
        for ((layout, expectedLocale) in steps) {
            prefs = prefs.withLayoutSwitched(layout)
            assertEquals(layout, prefs.activeLayout)
            assertEquals("AUTO", prefs.voiceLanguageOverride)
            assertTrue(
                "Self-collision detected for $layout: ${prefs.uvPreferredLanguageCode} == ${prefs.uvOtherLanguageCode}",
                !prefs.uvPreferredLanguageCode.equals(prefs.uvOtherLanguageCode, ignoreCase = true)
            )
            assertEquals(expectedLocale, prefs.resolveVoiceLocale(layout))
        }
    }
}
