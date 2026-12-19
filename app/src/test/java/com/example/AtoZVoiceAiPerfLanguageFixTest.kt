package com.example

import android.content.Context
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import com.example.core.ai.GeminiAiService
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandParser
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.platform.PlatformTarget
import com.example.core.universalvoice.UniversalVoiceEngine
import com.example.core.universalvoice.UniversalVoiceMode
import com.example.core.universalvoice.UniversalVoiceScenario
import com.example.core.universalvoice.UniversalVoiceStatus
import com.example.ime.KeyboardController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AtoZVoiceAiPerfLanguageFixTest {

    @Test
    fun newVoiceCommands_parseCorrectlyAcrossEnBanglaBanglish_withFalseCommandGuards() {
        assertEquals(VoiceCommand.CutText, VoiceCommandParser.parse("cut this"))
        assertEquals(VoiceCommand.CutText, VoiceCommandParser.parse("কাট করো"))
        assertEquals(VoiceCommand.CutText, VoiceCommandParser.parse("cut koro"))

        assertEquals(VoiceCommand.UndoAction, VoiceCommandParser.parse("undo"))
        assertEquals(VoiceCommand.UndoAction, VoiceCommandParser.parse("আন্ডু করো"))
        assertEquals(VoiceCommand.RedoAction, VoiceCommandParser.parse("redo koro"))
        assertEquals(VoiceCommand.RedoAction, VoiceCommandParser.parse("রিডু করো"))

        assertEquals(VoiceCommand.InsertSpace, VoiceCommandParser.parse("space"))
        assertEquals(VoiceCommand.InsertSpace, VoiceCommandParser.parse("স্পেস দাও"))

        assertEquals(VoiceCommand.CloseKeyboard, VoiceCommandParser.parse("close keyboard"))
        assertEquals(VoiceCommand.CloseKeyboard, VoiceCommandParser.parse("keyboard bondho koro"))
        assertEquals(VoiceCommand.CloseKeyboard, VoiceCommandParser.parse("কিবোর্ড বন্ধ করো"))

        assertEquals(VoiceCommand.StartVoice, VoiceCommandParser.parse("voice on"))
        assertEquals(VoiceCommand.StartVoice, VoiceCommandParser.parse("মাইক চালু করো"))

        // False-command guards for normal dictation / questions / quotes
        assertNull(VoiceCommandParser.parse("I want to cut the budget tomorrow morning"))
        assertNull(VoiceCommandParser.parse("\"close keyboard\""))
        assertNull(VoiceCommandParser.parse("How to undo this?"))
    }

    @Test
    fun speechManager_stopListeningSetsStoppedByUserAndPreventsRestart() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = SpeechAndTtsManager(context)
        manager.stopListening()
        assertTrue(manager.isStoppedByUser())
        assertFalse(manager.isListening())
        manager.cancelListening()
        assertTrue(manager.isStoppedByUser())
        manager.release()
    }

    @Test
    fun universalVoice_selectScenarioPreservesAuto_andControlsWorkDeterministically() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = UniversalVoiceEngine(scope, GeminiAiService(context), SpeechAndTtsManager(context))

        try {
            engine.syncPreferences(
                com.example.data.local.KeyboardPreferences(
                    allowCloudAi = false,
                    universalVoiceMode = UniversalVoiceMode.AUTO,
                    uvPreferredLanguageCode = "bn",
                    uvOtherLanguageCode = "bn-Latn",
                    uvTwoWayEnabled = true
                )
            )
            engine.setMode(UniversalVoiceMode.AUTO)
            engine.selectScenario(UniversalVoiceScenario.MOVIE_VIDEO, hasMicPermission = true)
            assertEquals(UniversalVoiceMode.AUTO, engine.state.value.mode)

            // Offline BN -> Banglish translation must settle to READY (not stuck on TRANSLATING)
            engine.translateUtterance(
                rawText = "আমি ভালো আছি",
                speakResult = false,
                isPasswordProtected = false
            )
            assertEquals(UniversalVoiceStatus.READY, engine.state.value.status)
            assertFalse(engine.state.value.isMicActive)

            engine.pauseSession()
            assertEquals(UniversalVoiceStatus.PAUSED, engine.state.value.status)
            assertTrue(engine.state.value.isPaused)
            assertFalse(engine.state.value.isAutoLoopActive)

            engine.clearTranscript()
            assertTrue(engine.state.value.segments.isEmpty())
            assertEquals("", engine.state.value.lastTranslatedText)

            engine.endSession(generateSummaryIfMeeting = false)
            assertFalse(engine.state.value.isSessionActive)
            assertEquals(UniversalVoiceStatus.READY, engine.state.value.status)

            // Meeting transcript is preserved when keyboard closes/backgrounds
            engine.selectScenario(UniversalVoiceScenario.MEETING, hasMicPermission = true)
            engine.translateUtterance(
                rawText = "আমি কালকের মিটিংয়ে থাকব",
                speakResult = false,
                isPasswordProtected = false
            )
            assertEquals(1, engine.state.value.segments.size)
            engine.onInputSessionFinished()
            assertEquals(UniversalVoiceStatus.PAUSED, engine.state.value.status)
            assertEquals(1, engine.state.value.segments.size)
            assertFalse(engine.state.value.isMicActive)
            assertFalse(engine.state.value.isAutoLoopActive)

            // Transient error without active auto-loop must stop cleanly with message
            engine.onRecognitionTransientError(
                errorCode = SpeechRecognizer.ERROR_NO_MATCH,
                message = "No speech recognized."
            )
            assertFalse(engine.state.value.isAutoLoopActive)
            assertEquals("No speech recognized.", engine.state.value.errorMessage)
        } finally {
            engine.release()
            scope.cancel()
        }
    }

    @Test
    fun keyboardController_rapidTypingAndHoldBackspaceAvoidPerKeyIpc_andStayUnicodeSafe() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val buffer = StringBuilder()
        var composing = ""
        var ipcCount = 0

        val controller = KeyboardController(
            scope = scope,
            dictionary = OfflineDictionaryEngine(),
            geminiAiService = GeminiAiService(context),
            onLearnWord = {}
        )

        val bridge = object : InputBridge {
            override fun commitText(text: String) {
                composing = ""
                buffer.append(text)
            }
            override fun setComposingText(text: String) {
                composing = text
            }
            override fun finishComposing() {
                buffer.append(composing)
                composing = ""
            }
            override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
                val drop = beforeLength.coerceAtMost(buffer.length)
                if (drop > 0) buffer.delete(buffer.length - drop, buffer.length)
            }
            override fun performEnter() { buffer.append('\n') }
            override fun moveCursor(delta: Int) {}
            override fun selectAllText(): Boolean = false
            override fun getContextSnapshot(): InputContextSnapshot {
                ipcCount++
                return InputContextSnapshot(
                    textBeforeCursor = buffer.toString() + composing,
                    textAfterCursor = "",
                    platformTarget = PlatformTarget.ANDROID_HANDHELD_IME
                )
            }
        }

        controller.attachInputBridge(bridge)
        val ipcAfterAttach = ipcCount

        // Rapid typing must make ZERO cross-process IPC calls
        "hello".forEach { controller.onKeyTap(it.toString()) }
        assertEquals("Zero IPC calls expected during rapid composing keystrokes", ipcAfterAttach, ipcCount)
        assertEquals("hello", composing)

        // Commit and fast-repeat delete must also avoid per-keystroke IPC
        controller.onSpaceTap()
        val ipcBeforeHoldDelete = ipcCount
        repeat(6) { controller.onBackspaceTap(fastRepeat = true) }
        assertEquals("Zero IPC calls expected during fast-repeat backspace", ipcBeforeHoldDelete, ipcCount)
        assertEquals("", buffer.toString())

        // Unicode Bangla + emoji flag + ZWJ cluster deletion lengths
        assertEquals(1, KeyboardController.trailingDeletionCodeUnitCount("বাংলা")) // া vowel mark
        assertEquals(4, KeyboardController.trailingDeletionCodeUnitCount("hi🇧🇩")) // flag pair
        assertEquals(2, KeyboardController.trailingDeletionCodeUnitCount("ok😊")) // surrogate pair
        assertTrue(KeyboardController.trailingDeletionCodeUnitCount("👨‍👩‍👧") >= 5)
        assertEquals(1, KeyboardController.trailingDeletionCodeUnitCount("مرحبا")) // Arabic RTL letter

        scope.cancel()
    }

    @Test
    fun languageSeparation_englishBanglaBanglishHindiArabicStayStrict() {
        val dict = OfflineDictionaryEngine()
        dict.setPersonalWords(listOf("বাংলাদেশ" to 999, "keyboard" to 999), emptyList())

        val enSuggestions = dict.suggestForPrefix("th", KeyboardLayoutKind.ENGLISH_QWERTY, limit = 3)
        assertTrue(enSuggestions.all { ch -> ch.all { it.code < 0x0900 } })
        assertEquals("pls", dict.autocorrectWord("pls", KeyboardLayoutKind.ENGLISH_QWERTY))

        // Banglish Hybrid must not corrupt common English words
        assertEquals("meeting", dict.autocorrectWord("meeting", KeyboardLayoutKind.BANGLISH_HYBRID))
        assertEquals("project", dict.autocorrectWord("project", KeyboardLayoutKind.BANGLISH_HYBRID))
        val hybridMeetingSuggestions = dict.suggestForPrefix("meeting", KeyboardLayoutKind.BANGLISH_HYBRID, limit = 3)
        assertTrue(hybridMeetingSuggestions.contains("meeting"))

        // Bangla Fixed only yields Bengali-script suggestions
        val bnFixed = dict.suggestForPrefix("আ", KeyboardLayoutKind.BANGLA_FIXED, limit = 3)
        assertTrue(bnFixed.isNotEmpty())
        assertTrue(bnFixed.all { it[0].code in 0x0980..0x09FF })

        // Hindi & Arabic stay strictly in their scripts
        val hi = dict.suggestForPrefix("न", KeyboardLayoutKind.HINDI_DEVANAGARI, limit = 3)
        assertTrue(hi.isNotEmpty() && hi.all { it[0].code in 0x0900..0x097F })
        val ar = dict.suggestForPrefix("م", KeyboardLayoutKind.ARABIC_STANDARD, limit = 3)
        assertTrue(ar.isNotEmpty() && ar.all { it[0].code in 0x0600..0x06FF })
    }

    @Test
    fun geminiAiService_mapsAppCheck403AndNetworkAndTimeoutErrorsClearly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val service = GeminiAiService(context)

        val appCheckErr = service.formatAiErrorForTest(IllegalStateException("HTTP 403 App Check token rejected"))
        assertTrue(appCheckErr.contains("App Check", ignoreCase = true))
        assertTrue(appCheckErr.contains("403"))

        val authErr = service.formatAiErrorForTest(IllegalStateException("401 Unauthenticated"))
        assertTrue(authErr.contains("401"))

        val notFoundErr = service.formatAiErrorForTest(IllegalStateException("HTTP 404 model not found"))
        assertTrue(notFoundErr.contains("404"))

        val netErr = service.formatAiErrorForTest(java.net.UnknownHostException("Unable to resolve host"))
        assertTrue(netErr.contains("Network", ignoreCase = true))

        val quotaErr = service.formatAiErrorForTest(IllegalStateException("HTTP 429 quota exceeded"))
        assertTrue(quotaErr.contains("429"))
    }
}
