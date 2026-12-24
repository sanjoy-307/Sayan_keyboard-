package com.example

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.core.ai.GeminiAiService
import com.example.core.ai.readLocalAppCheckDebugToken
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.language.SwipePoint
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.SpeechRecognizerClient
import com.example.core.multimodal.VoiceUiState
import com.example.core.universalvoice.UniversalVoiceEngine
import com.example.core.universalvoice.UniversalVoiceMode
import com.example.data.local.KeyboardPreferences
import com.example.data.local.LipiPreferencesRepository
import com.example.ime.KeyboardController
import com.example.ime.UniversalVoiceImePanel
import com.example.ime.isSignificantSwipeTrail
import com.example.ime.paletteForTheme
import com.example.ui.theme.LipiAITheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RealDeviceRootCauseRegressionTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeRecognizer : SpeechRecognizerClient {
        var listener: RecognitionListener? = null
        var startCount = 0
        override fun setRecognitionListener(listener: RecognitionListener) {
            this.listener = listener
        }
        override fun startListening(intent: Intent) { startCount++ }
        override fun cancel() {}
        override fun destroy() {}
    }

    @Test
    fun rc1_sharedSmartReplyHandoff_persistsConsumesOnceAndExpires() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = LipiPreferencesRepository(context)

        repo.setPendingSharedSmartReplyText("কাল কি অফিসে আসবেন?", nowMs = 1_000L)
        val first = repo.consumePendingSharedSmartReplyText(nowMs = 2_000L)
        assertEquals("কাল কি অফিসে আসবেন?", first)

        // Second read must return null (one-shot consume, never stale)
        assertNull(repo.consumePendingSharedSmartReplyText(nowMs = 3_000L))

        // Expired after 5 minutes must return null
        repo.setPendingSharedSmartReplyText("Old message", nowMs = 1_000L)
        assertNull(repo.consumePendingSharedSmartReplyText(nowMs = 1_000L + 301_000L))
    }

    @Test
    fun rc2_fanNoiseAndSingleRmsSpike_doNotFalselyTriggerSpeechStarted() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = SpeechAndTtsManager(context)
        val fake = FakeRecognizer()
        manager.configureTestHooks(
            recognizerFactory = { fake },
            availabilityChecker = { true },
            permissionChecker = { true },
            phoneCallChecker = { false }
        )

        manager.startListening(languageTag = "en-US", silenceTimeoutMs = 5_000L, autoStopEnabled = true)
        shadowOf(Looper.getMainLooper()).idle()
        val listener = manager.currentListenerForTest()
        assertNotNull(listener)
        listener?.onReadyForSpeech(null)

        // Fan / AC ambient noise (~3.2 dB) must NOT trigger speechStarted
        repeat(5) { listener?.onRmsChanged(3.2f) }
        assertFalse("Fan noise must not arm speechStarted", manager.hasSpeechStarted())

        // Single brief click/pop spike must NOT trigger speechStarted
        listener?.onRmsChanged(6.5f)
        assertFalse("Single RMS spike must not arm speechStarted", manager.hasSpeechStarted())

        // Drop back to quiet resets consecutive counter
        listener?.onRmsChanged(1.0f)
        listener?.onRmsChanged(6.5f)
        assertFalse("Non-consecutive spikes must not arm speechStarted", manager.hasSpeechStarted())

        // Real sustained speech (2 consecutive frames >= 4.5 dB) DOES trigger speechStarted
        listener?.onRmsChanged(6.2f)
        assertTrue("Sustained voice energy must trigger speechStarted", manager.hasSpeechStarted())
        assertTrue(manager.voiceState.value is VoiceUiState.Listening)

        assertTrue(SpeechAndTtsManager.PRE_SPEECH_RETRY_DELAY_MS >= 300L)
        manager.release()
    }

    @Test
    fun rc2b_preSpeechTimeoutWithAmbientNoise_keepsMicOpenInsteadOfErroring() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = SpeechAndTtsManager(context)
        val fake = FakeRecognizer()
        manager.configureTestHooks(
            recognizerFactory = { fake },
            availabilityChecker = { true },
            permissionChecker = { true },
            phoneCallChecker = { false }
        )

        manager.startListening(languageTag = "bn-BD", silenceTimeoutMs = 5_000L, autoStopEnabled = true)
        shadowOf(Looper.getMainLooper()).idle()
        val listener = manager.currentListenerForTest()
        listener?.onReadyForSpeech(null)
        listener?.onRmsChanged(3.5f)
        listener?.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)

        assertTrue("Must remain Listening during pre-speech retry", manager.voiceState.value is VoiceUiState.Listening)
        assertTrue("Mic flag must stay active", manager.isMicActive.value)
        manager.release()
    }

    @Test
    fun rc3_isSignificantSwipeTrail_rejectsAccidentalThumbRollAndAcceptsSwipe() {
        // 2-point tap jitter
        assertFalse(isSignificantSwipeTrail(listOf(SwipePoint(0.2f, 0.5f), SwipePoint(0.21f, 0.51f))))
        // 5-point tiny thumb roll (< 0.14 width and < 0.18 path)
        assertFalse(
            isSignificantSwipeTrail(
                listOf(
                    SwipePoint(0.30f, 0.40f),
                    SwipePoint(0.32f, 0.41f),
                    SwipePoint(0.33f, 0.42f),
                    SwipePoint(0.34f, 0.42f),
                    SwipePoint(0.35f, 0.41f)
                )
            )
        )
        // Intentional multi-key swipe
        assertTrue(
            isSignificantSwipeTrail(
                listOf(
                    SwipePoint(0.15f, 0.50f),
                    SwipePoint(0.25f, 0.50f),
                    SwipePoint(0.36f, 0.52f),
                    SwipePoint(0.48f, 0.50f)
                )
            )
        )
    }

    @Test
    fun rc4_readLocalAppCheckDebugToken_safeWithoutFirebaseInit() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val token = readLocalAppCheckDebugToken(context)
        assertNull(token)
    }

    @Test
    fun rc5_universalVoicePanel_autoIsMinimalAndManualIsFullCockpit() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val speechTts = SpeechAndTtsManager(context)
        val gemini = GeminiAiService(context)
        val controller = KeyboardController(
            scope = scope,
            dictionary = OfflineDictionaryEngine(),
            geminiAiService = gemini,
            onLearnWord = {}
        )
        val engine = UniversalVoiceEngine(scope, gemini, speechTts)
        engine.setMode(UniversalVoiceMode.AUTO)

        composeRule.setContent {
            LipiAITheme(darkTheme = true, dynamicColor = false) {
                UniversalVoiceImePanel(
                    uvState = engine.state.value,
                    preferences = KeyboardPreferences(universalVoiceMode = UniversalVoiceMode.AUTO),
                    palette = paletteForTheme(KeyboardPreferences().themeId),
                    controller = controller,
                    engine = engine,
                    hasMicPermission = true,
                    onRequestMicStart = {},
                    onUpdatePrefs = {},
                    onClose = {},
                    onFeedback = {}
                )
            }
        }

        // AUTO shows minimal bar and hides cluttered manual controls
        composeRule.onNodeWithTag("uv_auto_minimal_bar").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithTag("uv_manual_full_cockpit").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("uv_quick_input").fetchSemanticsNodes().isEmpty())

        // Switch to MANUAL button triggers engine mode change
        composeRule.onNodeWithTag("uv_mode_manual").performScrollTo().performClick()
        composeRule.runOnIdle {
            assertEquals(UniversalVoiceMode.MANUAL, engine.state.value.mode)
        }
        engine.release()
        speechTts.release()
    }

    @Test
    fun rc6_fileProviderPathsXmlAndManifestProviderExist() {
        val filePathsXml = File("src/main/res/xml/file_paths.xml")
        assertTrue("file_paths.xml must exist for full-res camera OCR", filePathsXml.exists())
        val pathsText = filePathsXml.readText()
        assertTrue(pathsText.contains("ocr_captures"))

        val manifestXml = File("src/main/AndroidManifest.xml")
        assertTrue(manifestXml.exists())
        val manifestText = manifestXml.readText()
        assertTrue(manifestText.contains("androidx.core.content.FileProvider"))
        assertTrue(manifestText.contains("\${applicationId}.fileprovider"))
    }
}
