package com.example

import android.content.Context
import android.os.Looper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.example.core.agent.CalculatorTool
import com.example.core.ai.EmailQuickIntent
import com.example.core.ai.GeminiAiService
import com.example.core.ai.ReplyLanguageChoice
import com.example.core.ai.ReplyStyleChoice
import com.example.core.ai.SmartReplyContextDetector
import com.example.core.ai.SmartReplyOption
import com.example.core.ai.SmartReplyResponse
import com.example.core.ai.SmartReplyUiState
import com.example.core.language.BanglishTransliterator
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.LanguageDetector
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandParser
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.platform.PlatformTarget
import com.example.core.security.SensitiveCategory
import com.example.core.security.SensitiveDataDetector
import com.example.core.universalvoice.UniversalVoiceEngine
import com.example.core.universalvoice.UniversalVoiceMode
import com.example.core.universalvoice.UniversalVoiceScenario
import com.example.core.universalvoice.UniversalVoiceStatus
import com.example.data.local.KeyboardPreferences
import com.example.ime.KeyboardController
import com.example.ime.LipiKeyboardPanel
import com.example.ime.StudioSmartReplyCard
import com.example.ui.theme.LipiAITheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FullSystemAuditRegressionTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class MemoryInputBridge(
        var passwordField: Boolean = false
    ) : InputBridge {
        val text = StringBuilder()
        var composing = ""

        override fun commitText(text: String) {
            if (composing.isNotEmpty()) {
                this.text.append(text)
                composing = ""
            } else {
                this.text.append(text)
            }
        }

        override fun setComposingText(text: String) {
            composing = text
        }

        override fun finishComposing() {
            this.text.append(composing)
            composing = ""
        }

        override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
            val drop = beforeLength.coerceAtMost(text.length)
            repeat(drop) { text.deleteCharAt(text.length - 1) }
        }

        override fun performEnter() {
            finishComposing()
            text.append('\n')
        }

        override fun moveCursor(delta: Int) = Unit

        override fun selectAllText(): Boolean = text.isNotEmpty()

        override fun getContextSnapshot(): InputContextSnapshot = InputContextSnapshot(
            textBeforeCursor = text.toString(),
            textAfterCursor = "",
            isPasswordField = passwordField,
            platformTarget = PlatformTarget.ANDROID_HANDHELD_IME
        )
    }

    @Test
    fun smartReply_supportsAllFiveLanguagesIncludingHindiAndArabic_andResetsStickyEmailMode() {
        val languages = ReplyLanguageChoice.entries.map { it.label }
        assertTrue(languages.containsAll(listOf("Auto", "Bangla", "English", "Banglish", "Hindi", "Arabic")))

        val hiPrompt = SmartReplyContextDetector.buildPrompt(
            incomingMessage = "कल ऑफिस आ रहे हैं?",
            isEmailContext = false,
            languageChoice = ReplyLanguageChoice.HINDI,
            styleChoice = ReplyStyleChoice.AUTO,
            emailIntent = null
        )
        assertTrue(hiPrompt.contains("Devanagari"))

        val arPrompt = SmartReplyContextDetector.buildPrompt(
            incomingMessage = "هل ستحضر الاجتماع غدا؟",
            isEmailContext = true,
            languageChoice = ReplyLanguageChoice.ARABIC,
            styleChoice = ReplyStyleChoice.PROFESSIONAL,
            emailIntent = EmailQuickIntent.CONFIRM
        )
        assertTrue(arPrompt.contains("Arabic"))
        assertTrue(arPrompt.contains("Confirm"))

        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val controller = KeyboardController(
                scope = scope,
                dictionary = OfflineDictionaryEngine(),
                geminiAiService = GeminiAiService(context),
                onLearnWord = {}
            )
            controller.attachInputBridge(MemoryInputBridge())

            // Paste an email first -> should activate Email mode
            assertTrue(
                controller.loadAuthorizedContextForSmartReply(
                    "Subject: Q4 Report\nDear Sayan, please find the report attached. Best regards, Karim"
                )
            )
            assertTrue(controller.state.value.smartReplyIsEmail)

            // Paste a short SMS afterwards -> MUST reset Email mode back to SMS/Chat!
            assertTrue(controller.loadAuthorizedContextForSmartReply("কাল কি অফিসে আসবেন?"))
            assertFalse(controller.state.value.smartReplyIsEmail)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun performanceIndicator_startsUnmeasuredDash_thenRecordsRealMeasuredScoreAfterTyping() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val controller = KeyboardController(
                scope = scope,
                dictionary = OfflineDictionaryEngine(),
                geminiAiService = GeminiAiService(context),
                onLearnWord = {}
            )
            controller.attachInputBridge(MemoryInputBridge())

            // Before any keystroke: honest unmeasured state (null -> "--")
            assertEquals(0, controller.state.value.measuredKeystrokeCount)
            assertNull(controller.state.value.perfScorePercent)
            assertNull(controller.state.value.avgCommitLatencyMs)

            // Type real characters
            "hello".forEach { controller.onKeyTap(it.toString()) }
            val after = controller.state.value
            assertEquals(5, after.measuredKeystrokeCount)
            assertNotNull(after.avgCommitLatencyMs)
            assertNotNull(after.perfScorePercent)
            assertTrue(after.perfScorePercent!! in 0..100)
            assertTrue(after.avgCommitLatencyMs!! > 0.0)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun voiceCommands_cancelAndBanglaStopAliases_andEmergencyStopAll() {
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("cancel"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("বাতিল"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("বাতিল করো"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("ক্যান্সেল"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("voice off koro"))
        assertEquals(VoiceCommand.DeleteWord, VoiceCommandParser.parse("আগের শব্দটা মুছে দাও"))
        assertEquals(VoiceCommand.UndoAction, VoiceCommandParser.parse("undo"))
        assertEquals(VoiceCommand.RedoAction, VoiceCommandParser.parse("redo"))

        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val speechTts = SpeechAndTtsManager(context)
        val engine = UniversalVoiceEngine(scope, GeminiAiService(context), speechTts)
        try {
            engine.selectScenario(UniversalVoiceScenario.MOVIE, hasMicPermission = true)
            engine.setMode(UniversalVoiceMode.AUTO)
            engine.emergencyStopAll()
            val st = engine.state.value
            assertFalse(st.isMicActive)
            assertFalse(st.isAutoLoopActive)
            assertFalse(st.isSessionActive)
            assertFalse(st.isTranslatingChunk)
            assertEquals(UniversalVoiceStatus.READY, st.status)
            assertTrue(st.statusMessage?.contains("Emergency stop") == true)
        } finally {
            engine.release()
            speechTts.release()
            scope.cancel()
        }
    }

    @Test
    fun unicodeGraphemeDeletion_handlesBanglaMarksEmojiZwjFlagsAndArabicCleanly() {
        // Bangla vowel sign deleted 1 mark cleanly for fast editing
        assertEquals(1, KeyboardController.trailingDeletionCodeUnitCount("কা"))
        // Flag emoji pair (🇧🇩 = 4 UTF-16 code units)
        assertEquals(4, KeyboardController.trailingDeletionCodeUnitCount("Hi 🇧🇩"))
        // Family ZWJ emoji cluster deleted whole
        val family = "👨‍👩‍👧"
        assertEquals(family.length, KeyboardController.trailingDeletionCodeUnitCount("ok $family"))
        // Surrogate pair emoji
        val rocket = "🚀"
        assertEquals(rocket.length, KeyboardController.trailingDeletionCodeUnitCount("go $rocket"))
        // Arabic RTL single character
        assertEquals(1, KeyboardController.trailingDeletionCodeUnitCount("مرحبا"))
    }

    @Test
    fun languageSeparation_andCalculator_andSensitiveDataMasking() {
        val dict = OfflineDictionaryEngine()
        val enSuggestions = dict.suggestForPrefix("hel", KeyboardLayoutKind.ENGLISH_QWERTY)
        assertTrue(enSuggestions.any { it.equals("hello", ignoreCase = true) })
        assertTrue(enSuggestions.all { word -> word.none { it.code in 0x0980..0x09FF } })

        val bnConverted = BanglishTransliterator.transliterateSentence("ami office e jabo")
        assertTrue(bnConverted.contains("আমি"))
        assertTrue(bnConverted.contains("office")) // English preserved cleanly

        assertEquals("bn", LanguageDetector.detect("আমি ভালো আছি").languageCode)
        assertEquals("hi", LanguageDetector.detect("नमस्ते आप कैसे हैं").languageCode)
        assertEquals("ar", LanguageDetector.detect("السلام عليكم").languageCode)

        assertEquals("12000", CalculatorTool.evaluate("25*480").getOrThrow())
        assertEquals("6750", CalculatorTool.evaluate("15% of 45000").getOrThrow())
        assertEquals("18432 kWh", CalculatorTool.evaluate("768 kW × 24 h").getOrThrow())
        assertEquals("2300 W", CalculatorTool.evaluate("230 V × 10 A").getOrThrow())

        val otp = SensitiveDataDetector.inspect("Your OTP is 482910")
        assertTrue(otp.hasSensitiveData)
        assertTrue(SensitiveCategory.OTP_OR_PASSWORD in otp.categories)
        assertTrue(otp.shouldBlockCloudUpload)
        assertTrue(otp.maskedText.contains("[REDACTED_CREDENTIAL]"))

        val key = SensitiveDataDetector.inspect("API key AIzaSyD1234567890abcdefghijklmnop")
        assertTrue(key.shouldBlockCloudUpload)
        assertTrue(key.maskedText.contains("[REDACTED_SECRET]"))
    }

    @Test
    fun ui_smartReplyPreviewEditApply_andPerformanceIndicatorRendersCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var appliedText = ""
        try {
            val sampleResponse = SmartReplyResponse(
                detectedLanguage = "Bangla",
                messageIntent = "Schedule",
                senderAsk = "Confirm meeting",
                recommendedTone = "Polite",
                replies = listOf(
                    SmartReplyOption("Reply 1", "Professional", "Bangla", "জি, আমি কাল অফিসে আসব।"),
                    SmartReplyOption("Reply 2", "Casual", "Bangla", "হ্যাঁ, কাল দেখা হবে।"),
                    SmartReplyOption("Reply 3", "Short", "Bangla", "জি, আসব।")
                )
            )
            composeRule.setContent {
                LipiAITheme(darkTheme = true, dynamicColor = false) {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        StudioSmartReplyCard(
                            sourceText = "কাল কি অফিসে আসবেন?",
                            isEmail = false,
                            languageChoice = ReplyLanguageChoice.AUTO,
                            styleChoice = ReplyStyleChoice.AUTO,
                            state = SmartReplyUiState.Success(sampleResponse),
                            selectedIndex = 0,
                            onSourceChange = {},
                            onEmailToggle = {},
                            onLanguageChange = {},
                            onStyleChange = {},
                            onPasteClick = {},
                            onGenerateClick = {},
                            onClearClick = {},
                            onSelectPreview = {},
                            onApplyReply = { appliedText = it }
                        )
                    }
                }
            }
            composeRule.onNodeWithTag("studio_sr_edit_box").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag("studio_sr_edit_input")
                .performScrollTo()
                .performTextReplacement("জি, অবশ্যই! সকাল ১০টায় অফিসে আসব।")
            composeRule.onNodeWithTag("studio_sr_apply_edited_btn").performScrollTo().performClick()
            assertEquals("জি, অবশ্যই! সকাল ১০টায় অফিসে আসব।", appliedText)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun ui_keyboardPanelShowsUnmeasuredPerfIndicatorPill() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val controller = KeyboardController(
                scope = scope,
                dictionary = OfflineDictionaryEngine(),
                geminiAiService = GeminiAiService(context),
                onLearnWord = {}
            )
            controller.attachInputBridge(MemoryInputBridge())

            composeRule.setContent {
                LipiAITheme(darkTheme = true, dynamicColor = false) {
                    LipiKeyboardPanel(
                        uiState = controller.state.value,
                        preferences = KeyboardPreferences(),
                        clipboardItems = emptyList(),
                        controller = controller,
                        onVoiceTap = {},
                        onSpeakDraftTap = {},
                        onPinClipboard = {},
                        onDeleteClipboard = {}
                    )
                }
            }
            composeRule.onNodeWithTag("ime_perf_indicator").assertIsDisplayed()
            composeRule.onNodeWithTag("key_space").assertTextContains("English", substring = true)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        } finally {
            scope.cancel()
        }
    }
}
