package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.core.ai.GeminiAiService
import com.example.core.language.BanglishTransliterator
import com.example.core.language.LanguageDetector
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandParser
import com.example.core.multimodal.VoicePipelineLog
import com.example.core.multimodal.VoiceUiState
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.security.SensitiveCategory
import com.example.core.security.SensitiveDataDetector
import com.example.core.universalvoice.UniversalVoiceEngine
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
class VoiceForensicAuditTest {

    @Test
    fun `bangla natural commands and dictation separation`() {
        // Core editing & navigation commands
        assertEquals(VoiceCommand.SelectAll, VoiceCommandParser.parse("সব লেখা সিলেক্ট করো"))
        assertEquals(VoiceCommand.SelectAll, VoiceCommandParser.parse("সব সিলেক্ট করো"))
        assertEquals(VoiceCommand.SelectAll, VoiceCommandParser.parse("সবগুলো নির্বাচন করো"))
        assertEquals(VoiceCommand.DeleteWord, VoiceCommandParser.parse("আগের শব্দটা মুছে দাও"))
        assertEquals(VoiceCommand.DeleteWord, VoiceCommandParser.parse("শেষের কথাটা মুছে দাও"))
        assertEquals(VoiceCommand.DeleteWord, VoiceCommandParser.parse("আগের কথাটা ডিলিট করো"))
        assertEquals(VoiceCommand.CopyText, VoiceCommandParser.parse("কপি করো"))
        assertEquals(VoiceCommand.CopyText, VoiceCommandParser.parse("কপি করে দাও"))
        assertEquals(VoiceCommand.PasteText, VoiceCommandParser.parse("পেস্ট করো"))
        assertEquals(VoiceCommand.NewLine, VoiceCommandParser.parse("এন্টার দাও"))
        assertEquals(VoiceCommand.NewLine, VoiceCommandParser.parse("নতুন লাইনে যাও"))
        assertEquals(VoiceCommand.MoveCursor(-1), VoiceCommandParser.parse("পেছনে যাও"))
        assertEquals(VoiceCommand.MoveCursor(1), VoiceCommandParser.parse("সামনে যাও"))
        assertEquals(VoiceCommand.OpenKeyboard, VoiceCommandParser.parse("খুলো"))
        assertEquals(VoiceCommand.OpenKeyboard, VoiceCommandParser.parse("খুলেন"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("বন্ধ করো"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("ভয়েস বন্ধ করো")) // decomposed য়
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("ভয়েস বন্ধ করো")) // precomposed য়

        // AI Writer Bangla commands
        assertTrue(VoiceCommandParser.parse("এই লেখাটা ঠিক করে দাও") is VoiceCommand.VoiceRewrite)
        assertTrue(VoiceCommandParser.parse("বানান ঠিক করো") is VoiceCommand.VoiceRewrite)

        // Trailing punctuation from Android SpeechRecognizer
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("বন্ধ করো।"))
        assertEquals(VoiceCommand.CopyText, VoiceCommandParser.parse("কপি করো।"))
        assertEquals(VoiceCommand.SelectAll, VoiceCommandParser.parse("সব লেখা সিলেক্ট করো!"))

        // Normal Bangla dictation must NEVER trigger commands
        assertNull(VoiceCommandParser.parse("হ্যালো"))
        assertNull(VoiceCommandParser.parse("কেমন আছো"))
        assertNull(VoiceCommandParser.parse("আজকে আবহাওয়া কেমন"))
        assertNull(VoiceCommandParser.parse("আমার জন্য একটা মেসেজ লিখো"))
    }

    @Test
    fun `banglish commands and spelling variations`() {
        assertEquals(VoiceCommand.OpenKeyboard, VoiceCommandParser.parse("keyboard ta kholo"))
        assertEquals(VoiceCommand.OpenKeyboard, VoiceCommandParser.parse("keyboard ta khulo"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("voice off koro"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("voice off kor"))
        assertEquals(VoiceCommand.DeleteWord, VoiceCommandParser.parse("ager word ta delete koro"))
        assertEquals(VoiceCommand.DeleteWord, VoiceCommandParser.parse("ager word ta del koro"))
        assertEquals(VoiceCommand.SelectAll, VoiceCommandParser.parse("sob text select koro"))
        assertEquals(VoiceCommand.SelectAll, VoiceCommandParser.parse("shob lekha select koro"))
        assertEquals(VoiceCommand.CopyText, VoiceCommandParser.parse("copy kore dao"))
        assertEquals(VoiceCommand.CopyText, VoiceCommandParser.parse("kopi koro"))
        assertEquals(VoiceCommand.PasteText, VoiceCommandParser.parse("paste koro"))
        assertEquals(VoiceCommand.PasteText, VoiceCommandParser.parse("pest koro"))
        assertEquals(VoiceCommand.NewLine, VoiceCommandParser.parse("new line dao"))
        assertEquals(VoiceCommand.NewLine, VoiceCommandParser.parse("notun line e jao"))

        val trEn = VoiceCommandParser.parse("English e translate koro")
        assertTrue(trEn is VoiceCommand.TranslateText && trEn.targetLanguage == "English")

        val trBn = VoiceCommandParser.parse("Banglay likho")
        assertTrue(trBn is VoiceCommand.TranslateText && trBn.targetLanguage == "Bangla")

        val trMixed = VoiceCommandParser.parse("eta English e translate kore dao")
        assertTrue(trMixed is VoiceCommand.TranslateText && trMixed.targetLanguage == "English")

        val fixCmd = VoiceCommandParser.parse("eta thik kore dao")
        assertTrue(fixCmd is VoiceCommand.VoiceRewrite)

        // Dictation containing Banglish words must NOT falsely switch keyboard
        assertNull(VoiceCommandParser.parse("message ta likhe dao"))
        assertNull(VoiceCommandParser.parse("amar jonno ekta professional message likho"))
        assertNull(VoiceCommandParser.parse("ami bangla e message likhe dao"))
    }

    @Test
    fun `english and mixed language commands plus false command protection`() {
        assertEquals(VoiceCommand.OpenTools, VoiceCommandParser.parse("Open the keyboard settings"))
        assertEquals(VoiceCommand.DeleteWord, VoiceCommandParser.parse("Delete the previous word"))
        assertEquals(VoiceCommand.SelectAll, VoiceCommandParser.parse("Select all"))
        assertEquals(VoiceCommand.CopyText, VoiceCommandParser.parse("Copy this"))
        assertEquals(VoiceCommand.PasteText, VoiceCommandParser.parse("Paste it"))
        assertEquals(VoiceCommand.NewLine, VoiceCommandParser.parse("Go to the next line"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("Turn voice off"))

        val trIntoBn = VoiceCommandParser.parse("Translate this into Bangla")
        assertTrue(trIntoBn is VoiceCommand.TranslateText && trIntoBn.targetLanguage == "Bangla")
        val rwProf = VoiceCommandParser.parse("Rewrite this professionally")
        assertTrue(rwProf is VoiceCommand.VoiceRewrite && rwProf.tone == "Professional")
        val shorten = VoiceCommandParser.parse("Make this shorter")
        assertTrue(shorten is VoiceCommand.VoiceRewrite && shorten.tone == "Shorten")

        // Mixed-language technical dictation stays dictation (no accidental action)
        assertNull(VoiceCommandParser.parse("UPS এর full form লিখো"))
        assertNull(VoiceCommandParser.parse("400 volt three phase current calculate করো"))

        // False command prevention (VF-01)
        assertNull(VoiceCommandParser.parse("I want to copy this message later"))
        assertNull(VoiceCommandParser.parse("select all of the products"))
        assertNull(VoiceCommandParser.parse("I used incognito browser yesterday"))
        assertNull(VoiceCommandParser.parse("search is not working properly"))
        assertNull(VoiceCommandParser.parse("search engines are very fast"))
        assertNull(VoiceCommandParser.parse("calculator er dam ta dao"))
        assertNull(VoiceCommandParser.parse("\"select all\""))
        assertNull(VoiceCommandParser.parse("how to open calculator?"))
        assertNull(VoiceCommandParser.parse("should I clear text?"))
    }

    @Test
    fun `voice punctuation and unicode normalization work across english and bangla`() {
        assertEquals("hello, world.", VoiceCommandParser.applyVoicePunctuation("hello comma world period"))
        assertEquals("line1\nline2", VoiceCommandParser.applyVoicePunctuation("line1 new line line2"))
        assertEquals("আমি ভালো আছি।", VoiceCommandParser.applyVoicePunctuation("আমি ভালো আছি দাঁড়ি")) // decomposed
        assertEquals("আমি ভালো আছি।", VoiceCommandParser.applyVoicePunctuation("আমি ভালো আছি দাঁড়ি")) // precomposed
        assertEquals("হ্যালো, কেমন?", VoiceCommandParser.applyVoicePunctuation("হ্যালো কমা কেমন প্রশ্নবোধক চিহ্ন"))
        assertEquals("লাইন এক\nলাইন দুই", VoiceCommandParser.applyVoicePunctuation("লাইন এক নতুন লাইন লাইন দুই"))
    }

    @Test
    fun `fuzz variations of core commands parse deterministically`() {
        val fillers = listOf("", "please ", "Hey Sayan ", "হেই সায়ান ", "প্লিজ ", "দয়া করে ")
        val endings = listOf("", ".", "!", "।", "   ")
        var totalChecked = 0
        for (f in fillers) {
            for (e in endings) {
                totalChecked++
                assertEquals("Failed for '$f'+'$e'", VoiceCommand.SelectAll, VoiceCommandParser.parse("${f}select all${e}"))
                assertEquals("Failed for '$f'+'$e'", VoiceCommand.CopyText, VoiceCommandParser.parse("${f}copy this${e}"))
                assertEquals("Failed for '$f'+'$e'", VoiceCommand.PasteText, VoiceCommandParser.parse("${f}paste it${e}"))
                assertEquals("Failed for '$f'+'$e'", VoiceCommand.DeleteWord, VoiceCommandParser.parse("${f}আগের শব্দটা মুছে দাও${e}"))
                assertEquals("Failed for '$f'+'$e'", VoiceCommand.StopListening, VoiceCommandParser.parse("${f}voice off koro${e}"))
                assertEquals("Failed for '$f'+'$e'", VoiceCommand.OpenKeyboard, VoiceCommandParser.parse("${f}keyboard ta kholo${e}"))
            }
        }
        assertTrue(VoiceCommandParser.parse("পুনরায় লেখো") is VoiceCommand.VoiceRewrite)
        assertTrue(VoiceCommandParser.parse("পুনরায় লেখো") is VoiceCommand.VoiceRewrite)
        assertTrue(totalChecked >= 30)
    }

    @Test
    fun `language detector and sensitive detector handle banglish voice inputs`() {
        val det1 = LanguageDetector.detect("eta thik kore dao")
        assertTrue("Expected Banglish, got ${det1.languageCode}", det1.languageCode.startsWith("bn-Latn"))
        val det2 = LanguageDetector.detect("sob text select koro")
        assertTrue("Expected Banglish, got ${det2.languageCode}", det2.languageCode.startsWith("bn-Latn"))
        val det3 = LanguageDetector.detect("eta English e translate kore dao")
        assertTrue("Expected Banglish/Mixed, got ${det3.languageCode}", det3.languageCode.startsWith("bn-Latn"))

        // Sensitive data masking in English, Bangla, and Banglish
        val s1 = SensitiveDataDetector.inspect("amar otp ta 482910")
        assertTrue(s1.hasSensitiveData)
        assertTrue(SensitiveCategory.OTP_OR_PASSWORD in s1.categories)
        assertFalse(s1.maskedText.contains("482910"))

        val s2 = SensitiveDataDetector.inspect("verification code 582910")
        assertTrue(s2.hasSensitiveData)
        assertFalse(s2.maskedText.contains("582910"))

        val s3 = SensitiveDataDetector.inspect("pin number 4321")
        assertTrue(s3.hasSensitiveData)
        assertFalse(s3.maskedText.contains("4321"))

        val s4 = SensitiveDataDetector.inspect("আমার ওটিপি ৪৮২৯১০")
        assertTrue(s4.hasSensitiveData)
        assertFalse(s4.maskedText.contains("৪৮২৯১০"))

        // Banglish technical acronyms preserved
        assertEquals("UPS এবং AVR", BanglishTransliterator.transliterateSentence("UPS ebong AVR"))
    }

    @Test
    fun `speech and tts manager handles rapid start stop cancel release without leaks or raw logging`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        VoicePipelineLog.clear()
        val mgr = SpeechAndTtsManager(context)

        // Rapid 60-cycle stress: start/stop/cancel/barge-in in environment without mic/permission
        repeat(60) {
            mgr.startListening("bn-BD")
            assertFalse(mgr.isListening()) // Permission denied or recognizer unavailable in JVM
            assertTrue(mgr.voiceState.value is VoiceUiState.Error)
            mgr.stopSpeaking()
            mgr.cancelListening()
            assertEquals(VoiceUiState.Idle, mgr.voiceState.value)
        }

        // Verify pipeline log does not exceed bound (25) and stores no raw spoken secrets
        val events = VoicePipelineLog.events.value
        assertTrue(events.size <= 25)
        assertTrue(events.none { it.detail.contains("482910") })

        mgr.release()
        assertEquals(VoiceUiState.Idle, mgr.voiceState.value)
    }

    @Test
    fun `voice ai preview supports apply and blocks stale host updates`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var currentText = "hello rough draft"
        val bridge = object : InputBridge {
            override fun commitText(text: String) { currentText += text }
            override fun setComposingText(text: String) {}
            override fun finishComposing() {}
            override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
                if (beforeLength > 0) currentText = currentText.dropLast(beforeLength.coerceAtMost(currentText.length))
            }
            override fun performEnter() { currentText += "\n" }
            override fun moveCursor(delta: Int) {}
            override fun selectAllText(): Boolean = currentText.isNotEmpty()
            override fun getContextSnapshot(): InputContextSnapshot =
                InputContextSnapshot(textBeforeCursor = currentText, textAfterCursor = "")
        }

        try {
            val controller = KeyboardController(
                scope = scope,
                dictionary = OfflineDictionaryEngine(),
                geminiAiService = GeminiAiService(context),
                onLearnWord = {}
            )
            controller.attachInputBridge(bridge)

            val epoch = controller.beginVoiceAiPreview("Rewriting (Professional)...", currentText)
            assertTrue(controller.state.value.isAiRunning)
            assertFalse(controller.state.value.canApplyAiPreview)

            val accepted = controller.showInlineAiResult("Hello, here is a polished draft.", epoch)
            assertTrue(accepted)
            assertFalse(controller.state.value.isAiRunning)
            assertTrue(controller.state.value.canApplyAiPreview)

            controller.replaceFullTextInSandboxOrSelection(controller.state.value.aiInlinePreview.orEmpty())
            assertEquals("Hello, here is a polished draft.", currentText)

            // Switching host invalidates stale Voice AI results
            val staleEpoch = controller.beginVoiceAiPreview("Translating...", currentText)
            controller.attachInputBridge(bridge)
            assertFalse(controller.showInlineAiResult("Stale translation", staleEpoch))
            assertNull(controller.state.value.aiInlinePreview)

            // Universal Voice returns false honestly when mic/recognizer unavailable
            val speech = SpeechAndTtsManager(context)
            val uv = UniversalVoiceEngine(scope, GeminiAiService(context), speech)
            assertFalse(uv.beginExplicitListening(hasMicPermission = true))
            assertFalse(uv.state.value.isMicActive)
            assertNotNull(uv.state.value.errorMessage)
            uv.release()
            speech.release()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `nbest parseBest rescues short misrecognized commands without hijacking dictation`() {
        // Short STT misrecognition rescued from candidate #2 / #3
        val (sel1, cmd1) = VoiceCommandParser.parseBest(listOf("Select Paul", "select all"))
        assertEquals("select all", sel1)
        assertEquals(VoiceCommand.SelectAll, cmd1)

        val (sel2, cmd2) = VoiceCommandParser.parseBest(listOf("boys off koro", "boyce off koro", "voice off koro"))
        assertEquals("voice off koro", sel2)
        assertEquals(VoiceCommand.StopListening, cmd2)

        // Primary match still wins when valid
        val (sel3, cmd3) = VoiceCommandParser.parseBest(listOf("copy this", "paste it"))
        assertEquals("copy this", sel3)
        assertEquals(VoiceCommand.CopyText, cmd3)

        // Long dictation (>= 7 words), quoted text, questions, and narrative sentences MUST NOT be hijacked
        val (sel4, cmd4) = VoiceCommandParser.parseBest(
            listOf("today I went to the market and bought apples", "select all")
        )
        assertEquals("today I went to the market and bought apples", sel4)
        assertNull(cmd4)

        val (sel5, cmd5) = VoiceCommandParser.parseBest(listOf("\"select all\"", "select all"))
        assertEquals("\"select all\"", sel5)
        assertNull(cmd5)

        val (sel6, cmd6) = VoiceCommandParser.parseBest(listOf("how to select all?", "select all"))
        assertEquals("how to select all?", sel6)
        assertNull(cmd6)

        val (sel7, cmd7) = VoiceCommandParser.parseBest(listOf("I want to copy this", "copy this"))
        assertEquals("I want to copy this", sel7)
        assertNull(cmd7)

        // Empty list returns empty pair safely
        val (selEmpty, cmdEmpty) = VoiceCommandParser.parseBest(emptyList())
        assertEquals("", selEmpty)
        assertNull(cmdEmpty)
    }

    @Test
    fun `hesitations stutters khulen silect and mixed rewrite commands parse cleanly`() {
        // Hesitation fillers (EN + Bangla)
        assertEquals(VoiceCommand.SelectAll, VoiceCommandParser.parse("um uh select all"))
        assertEquals(VoiceCommand.CopyText, VoiceCommandParser.parse("erm copy this"))
        assertEquals(VoiceCommand.OpenKeyboard, VoiceCommandParser.parse("ইয়ে মানে keyboard ta khulen"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("মানে বন্ধ করো"))

        // Immediate command word stutter collapse (does NOT alter normal dictation)
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("stop stop"))
        assertEquals(VoiceCommand.CopyText, VoiceCommandParser.parse("copy copy"))
        assertEquals(VoiceCommand.SelectAll, VoiceCommandParser.parse("select select all"))
        assertEquals(VoiceCommand.CopyText, VoiceCommandParser.parse("কপি কপি"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("বন্ধ বন্ধ"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("বন্ধ বন্ধ করো"))
        assertNull(VoiceCommandParser.parse("বন্ধ"))
        assertNull(VoiceCommandParser.parse("very very good morning"))
        assertNull(VoiceCommandParser.parse("খুব খুব ভালো আছি"))

        // Banglish khulen & silect phonetic variations
        assertEquals(VoiceCommand.OpenKeyboard, VoiceCommandParser.parse("keyboard ta khulen"))
        assertEquals(VoiceCommand.OpenCalculator, VoiceCommandParser.parse("calculator khulen"))
        assertEquals(VoiceCommand.OpenClipboard, VoiceCommandParser.parse("clipboard khulen"))
        assertEquals(VoiceCommand.SelectAll, VoiceCommandParser.parse("sob text silect koro"))
        assertEquals(VoiceCommand.SelectAll, VoiceCommandParser.parse("shob silect koro"))
        assertEquals(VoiceCommand.SelectAll, VoiceCommandParser.parse("silect all"))

        // Mixed Bangla + English rewrite commands
        val profMixed = VoiceCommandParser.parse("এই মেসেজটা professional করে দাও")
        assertTrue(profMixed is VoiceCommand.VoiceRewrite && profMixed.tone == "Professional")
        val shortMixed = VoiceCommandParser.parse("Please eta short kore dao")
        assertTrue(shortMixed is VoiceCommand.VoiceRewrite && shortMixed.tone == "Shorten")
        val formalMixed = VoiceCommandParser.parse("এই লেখাটা formal করে দাও")
        assertTrue(formalMixed is VoiceCommand.VoiceRewrite && formalMixed.tone == "Formal")
        val polishMixed = VoiceCommandParser.parse("এই মেসেজটা polish করে দাও")
        assertTrue(polishMixed is VoiceCommand.VoiceRewrite && polishMixed.tone == "Grammar & Spelling")
    }
}

