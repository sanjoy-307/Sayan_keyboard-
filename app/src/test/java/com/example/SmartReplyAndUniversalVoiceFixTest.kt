package com.example

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.core.ai.EmailQuickIntent
import com.example.core.ai.GeminiAiService
import com.example.core.ai.ReplyLanguageChoice
import com.example.core.ai.ReplyStyleChoice
import com.example.core.ai.SmartReplyContextDetector
import com.example.core.ai.SmartReplyUiState
import com.example.core.ai.parseSmartReplyJson
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.platform.PlatformTarget
import com.example.core.universalvoice.AudioCaptureCapability
import com.example.core.universalvoice.PlatformCapabilityManager
import com.example.core.universalvoice.UniversalVoiceEngine
import com.example.core.universalvoice.UniversalVoiceScenario
import com.example.ime.KeyboardController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmartReplyAndUniversalVoiceFixTest {

    private class FakeInputBridge(
        var passwordField: Boolean = false
    ) : InputBridge {
        var committed = StringBuilder()

        override fun commitText(text: String) {
            committed.append(text)
        }

        override fun setComposingText(text: String) = Unit

        override fun finishComposing() = Unit

        override fun deleteSurrounding(beforeLength: Int, afterLength: Int) = Unit

        override fun performEnter() = Unit

        override fun moveCursor(delta: Int) = Unit

        override fun selectAllText(): Boolean = false

        override fun getContextSnapshot(): InputContextSnapshot = InputContextSnapshot(
            textBeforeCursor = committed.toString(),
            textAfterCursor = "",
            isPasswordField = passwordField,
            platformTarget = PlatformTarget.ANDROID_HANDHELD_IME
        )
    }

    @Test
    fun smartReplyPrompt_distinguishesBanglaEnglishBanglishAndNeverTranslates() {
        val bnPrompt = SmartReplyContextDetector.buildPrompt(
            incomingMessage = "কাল কি অফিসে আসবেন?",
            isEmailContext = false,
            languageChoice = ReplyLanguageChoice.AUTO,
            styleChoice = ReplyStyleChoice.AUTO,
            emailIntent = null
        )
        assertTrue(bnPrompt.contains("Do NOT translate"))
        assertTrue(bnPrompt.contains("Bangla"))
        assertTrue(bnPrompt.contains("Reply 1"))
        assertTrue(bnPrompt.contains("Reply 3"))

        val emailPrompt = SmartReplyContextDetector.buildPrompt(
            incomingMessage = "Subject: Weekly Report\nDear Sayan, please find the report deadline attached.",
            isEmailContext = true,
            languageChoice = ReplyLanguageChoice.ENGLISH,
            styleChoice = ReplyStyleChoice.PROFESSIONAL,
            emailIntent = EmailQuickIntent.ACCEPT
        )
        assertTrue(emailPrompt.contains("Email Response Assistant"))
        assertTrue(emailPrompt.contains("Accept"))
        assertTrue(emailPrompt.contains("English"))
        assertTrue(emailPrompt.contains("professional"))

        val banglishPrompt = SmartReplyContextDetector.buildPrompt(
            incomingMessage = "bhai kal office e ashben?",
            isEmailContext = false,
            languageChoice = ReplyLanguageChoice.BANGLISH,
            styleChoice = ReplyStyleChoice.SHORT,
            emailIntent = null
        )
        assertTrue(banglishPrompt.contains("Banglish"))
        assertTrue(banglishPrompt.contains("ultra-concise"))
    }

    @Test
    fun smartReplyEmailDetector_identifiesEmailsAndShortChatsAccurately() {
        assertTrue(
            SmartReplyContextDetector.looksLikeEmail(
                "Subject: Q4 Budget\nDear team, please send me the report by Friday. Best regards, Karim"
            )
        )
        assertFalse(SmartReplyContextDetector.looksLikeEmail("কাল কি অফিসে আসবেন?"))
        assertFalse(SmartReplyContextDetector.looksLikeEmail("Ok see you"))
    }

    @Test
    fun parseSmartReplyJson_parsesValidThreeRepliesAndRejectsEmptyOrMalformed() {
        val validJson = """
            {
              "detectedLanguage": "Bangla",
              "messageIntent": "Schedule Confirmation",
              "senderAsk": "Asking if you will come to the office tomorrow",
              "recommendedTone": "Polite",
              "replies": [
                {"label": "Reply 1", "tone": "Professional", "language": "Bangla", "text": "জি, অবশ্যই। আমি কাল অফিসে আসব।"},
                {"label": "Reply 2", "tone": "Casual", "language": "Bangla", "text": "হ্যাঁ, কাল দেখা হবে অফিসে।"},
                {"label": "Reply 3", "tone": "Short", "language": "Bangla", "text": "জি, আসব।"}
              ]
            }
        """.trimIndent()

        val parsed = parseSmartReplyJson(validJson).getOrThrow()
        assertEquals("Bangla", parsed.detectedLanguage)
        assertEquals("Schedule Confirmation", parsed.messageIntent)
        assertEquals(3, parsed.replies.size)
        assertEquals("জি, অবশ্যই। আমি কাল অফিসে আসব।", parsed.replies[0].text)

        assertTrue(parseSmartReplyJson("").isFailure)
        assertTrue(parseSmartReplyJson("{invalid").isFailure)
        assertTrue(parseSmartReplyJson("""{"replies":[]}""").isFailure)
        assertTrue(
            parseSmartReplyJson(
                """{"detectedLanguage":"English","replies":[{"label":"Reply 1","text":"   "}]}"""
            ).isFailure
        )
    }

    @Test
    fun keyboardController_emptyContextShowsPrivacyFallback_andPasswordBlocksSmartReply() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val controller = KeyboardController(
                scope = scope,
                dictionary = OfflineDictionaryEngine(),
                geminiAiService = GeminiAiService(context),
                onLearnWord = {}
            )
            val bridge = FakeInputBridge(passwordField = false)
            controller.attachInputBridge(bridge)

            controller.generateSmartReplies(incomingOverride = "   ")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val errState = controller.state.value.smartReplyState as SmartReplyUiState.Error
            assertTrue(errState.message.contains("Select, Share or Paste the message text to generate Smart Reply."))

            assertFalse(controller.loadAuthorizedContextForSmartReply("   "))
            assertTrue(controller.loadAuthorizedContextForSmartReply("Please send me the report."))
            assertEquals("Please send me the report.", controller.state.value.smartReplySourceText)

            assertTrue(controller.applySmartReplyText("Sure, I will send the report shortly."))
            assertEquals("Sure, I will send the report shortly.", bridge.committed.toString())

            bridge.passwordField = true
            controller.attachInputBridge(bridge)
            controller.generateSmartReplies(incomingOverride = "Please send me the report.")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(controller.state.value.smartReplyState is SmartReplyUiState.Blocked)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun universalVoice_primaryModesAlwaysExposeMovieDramaVideoMeetingConversationTranslation() {
        val modes = UniversalVoiceScenario.primaryModes
        assertEquals(
            listOf(
                UniversalVoiceScenario.MOVIE,
                UniversalVoiceScenario.DRAMA,
                UniversalVoiceScenario.VIDEO,
                UniversalVoiceScenario.MEETING,
                UniversalVoiceScenario.CONVERSATION,
                UniversalVoiceScenario.LIVE_TRANSLATION
            ),
            modes
        )
        assertTrue(UniversalVoiceScenario.MOVIE.isMediaScenario())
        assertTrue(UniversalVoiceScenario.DRAMA.isMediaScenario())
        assertTrue(UniversalVoiceScenario.VIDEO.isMediaScenario())
        assertTrue(UniversalVoiceScenario.MOVIE_VIDEO.isMediaScenario())
        assertFalse(UniversalVoiceScenario.MEETING.isMediaScenario())
        assertFalse(UniversalVoiceScenario.CONVERSATION.isMediaScenario())
    }

    @Test
    fun platformCapabilityManager_reportsHonestDrmNoticeForMovieDramaVideo() {
        val drmNetflix = PlatformCapabilityManager.evaluateCapability(
            scenario = UniversalVoiceScenario.MOVIE,
            hostPackageName = "com.netflix.mediaclient",
            isPasswordProtected = false,
            hasMicPermission = true
        )
        assertEquals(AudioCaptureCapability.HOST_RESTRICTED, drmNetflix.level)
        assertTrue(drmNetflix.headline.contains("DRM"))
        assertTrue(drmNetflix.detail.contains("No fake audio"))

        val genericDrama = PlatformCapabilityManager.evaluateCapability(
            scenario = UniversalVoiceScenario.DRAMA,
            hostPackageName = "com.example.player",
            isPasswordProtected = false,
            hasMicPermission = true
        )
        assertEquals(AudioCaptureCapability.ALTERNATIVE_MODE, genericDrama.level)
        assertTrue(genericDrama.recommendedAlternative.contains("AUTO/MANUAL"))

        val meetingCap = PlatformCapabilityManager.evaluateCapability(
            scenario = UniversalVoiceScenario.MEETING,
            hostPackageName = "com.google.android.apps.meetings",
            isPasswordProtected = false,
            hasMicPermission = true
        )
        assertEquals(AudioCaptureCapability.ALTERNATIVE_MODE, meetingCap.level)
        assertTrue(meetingCap.headline.contains("Meeting"))
    }

    @Test
    fun universalVoiceEngine_selectsMovieDramaVideoAndMeetingNotesCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val speechTts = SpeechAndTtsManager(context)
        val engine = UniversalVoiceEngine(scope, GeminiAiService(context), speechTts)
        try {
            engine.selectScenario(UniversalVoiceScenario.DRAMA, hostPackageName = "com.google.android.youtube", hasMicPermission = true)
            assertEquals(UniversalVoiceScenario.DRAMA, engine.state.value.scenario)
            assertEquals(AudioCaptureCapability.HOST_RESTRICTED, engine.state.value.capability.level)

            engine.selectScenario(UniversalVoiceScenario.VIDEO, hostPackageName = "", hasMicPermission = true)
            assertEquals(UniversalVoiceScenario.VIDEO, engine.state.value.scenario)

            engine.selectScenario(UniversalVoiceScenario.MEETING, hostPackageName = "", hasMicPermission = true)
            engine.updateMeetingNotes("Follow up with design team on Tuesday.")
            assertEquals("Follow up with design team on Tuesday.", engine.state.value.meetingNotes)
        } finally {
            engine.release()
            speechTts.release()
            scope.cancel()
        }
    }

    @Test
    fun androidManifest_declaresShareAndProcessTextIntentFilters() {
        val manifestFile = File("src/main/AndroidManifest.xml").let {
            if (it.exists()) it else File("app/src/main/AndroidManifest.xml")
        }
        assertTrue("Expected AndroidManifest.xml to exist", manifestFile.exists())
        val xml = manifestFile.readText()
        assertTrue(xml.contains("android.intent.action.SEND"))
        assertTrue(xml.contains("android.intent.action.PROCESS_TEXT"))
        assertTrue(xml.contains("android:launchMode=\"singleTop\""))
    }
}
