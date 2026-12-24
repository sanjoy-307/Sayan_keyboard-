package com.example

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import androidx.test.core.app.ApplicationProvider
import com.example.core.ai.GeminiAiService
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.SpeechRecognizerClient
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandParser
import com.example.core.multimodal.VoiceUiState
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.platform.PlatformTarget
import com.example.core.universalvoice.AudioCaptureCapability
import com.example.core.universalvoice.PlatformCapabilityManager
import com.example.core.universalvoice.UniversalVoiceScenario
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RealDeviceRecoveryAuditTest {

    private class FakeRecognizerClient : SpeechRecognizerClient {
        var listener: RecognitionListener? = null
        var startedIntent: Intent? = null
        var startCount = 0
        var cancelCount = 0
        var destroyCount = 0

        override fun setRecognitionListener(listener: RecognitionListener) {
            this.listener = listener
        }

        override fun startListening(intent: Intent) {
            startCount++
            startedIntent = intent
        }

        override fun cancel() {
            cancelCount++
        }

        override fun destroy() {
            destroyCount++
        }
    }

    private fun createManager(clients: MutableList<FakeRecognizerClient>): SpeechAndTtsManager {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        return SpeechAndTtsManager(ctx).also { mgr ->
            mgr.configureTestHooks(
                recognizerFactory = { FakeRecognizerClient().also { clients.add(it) } },
                availabilityChecker = { true },
                permissionChecker = { true },
                phoneCallChecker = { false }
            )
        }
    }

    @Test
    fun voiceIntentExtras_neverForceStrictLanguageOnly_andClampSilenceExtrasSafely() {
        val clients = mutableListOf<FakeRecognizerClient>()
        val mgr = createManager(clients)
        try {
            listOf(1_500L, 3_000L, 5_000L, 10_000L).forEach { timeoutMs ->
                mgr.startListening(languageTag = "bn-BD", silenceTimeoutMs = timeoutMs, autoStopEnabled = true)
                val intent = clients.last().startedIntent
                assertNotNull(intent)
                assertFalse(
                    "EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE must be false to avoid Error 12/13 & mixed BN-EN failure",
                    intent!!.getBooleanExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, true)
                )
                assertEquals("bn-BD", intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
                assertEquals("bn-BD", intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE))

                val complete = intent.getLongExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, -1L)
                val possible = intent.getLongExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, -1L)
                val minimum = intent.getLongExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, -1L)
                assertEquals(timeoutMs, complete)
                assertTrue("possible ($possible) must be <= complete ($complete)", possible in 1L..complete)
                assertTrue("minimum ($minimum) must be <= complete ($complete)", minimum in 1L..complete)
                mgr.stopListening()
            }
        } finally {
            mgr.release()
        }
    }

    @Test
    fun rmsNoiseSpike_singleSpikeDoesNotFalselyStartSpeech_twoSustainedFramesDo() {
        val clients = mutableListOf<FakeRecognizerClient>()
        val mgr = createManager(clients)
        val looper = Shadows.shadowOf(Looper.getMainLooper())
        try {
            mgr.startListening(languageTag = "en-US", silenceTimeoutMs = 5_000L, autoStopEnabled = true)
            val fake = clients.last()
            fake.listener?.onReadyForSpeech(Bundle())

            // Single isolated noise burst (cough/tap/fan pop) must NOT trigger speechStarted
            fake.listener?.onRmsChanged(5.0f)
            assertFalse("Single RMS spike must not falsely arm speech detection", mgr.hasSpeechStarted())
            fake.listener?.onRmsChanged(0.0f)
            looper.idleFor(Duration.ofMillis(6_000))
            assertTrue("Mic must remain open after brief noise burst", mgr.isMicActive.value)

            // Two consecutive high-RMS frames preserve existing speech detection contract
            fake.listener?.onRmsChanged(5.0f)
            fake.listener?.onRmsChanged(5.2f)
            assertTrue("2 sustained RMS frames should mark speechStarted", mgr.hasSpeechStarted())
        } finally {
            mgr.release()
        }
    }

    @Test
    fun readyWatchdog_tolerates6SecColdStart_andTimesOutAt7Point5Sec() {
        val clients = mutableListOf<FakeRecognizerClient>()
        val mgr = createManager(clients)
        val looper = Shadows.shadowOf(Looper.getMainLooper())
        try {
            mgr.startListening(languageTag = "bn-BD", silenceTimeoutMs = 5_000L, autoStopEnabled = true)
            assertEquals(VoiceUiState.Starting, mgr.voiceState.value)

            looper.idleFor(Duration.ofMillis(6_000))
            assertEquals("Budget-phone cold start at 6s must still be Starting", VoiceUiState.Starting, mgr.voiceState.value)
            assertTrue(mgr.isListening())

            looper.idleFor(Duration.ofMillis(1_600))
            val state = mgr.voiceState.value
            assertTrue("Must emit error after 7.5s watchdog, got $state", state is VoiceUiState.Error)
            assertTrue((state as VoiceUiState.Error).message.contains("SPEECH_RECOGNIZER_UNAVAILABLE"))
            assertFalse(mgr.isListening())
        } finally {
            mgr.release()
        }
    }

    @Test
    fun speedMeterExactLatency_andEnglishAutocorrectAuditEvidence() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val dict = OfflineDictionaryEngine()
        val controller = KeyboardController(
            scope = scope,
            dictionary = dict,
            geminiAiService = GeminiAiService(ctx),
            onLearnWord = {}
        )
        try {
            // Before first keystroke: strictly unmeasured (no fake %)
            assertEquals(0, controller.state.value.measuredKeystrokeCount)
            assertNull(controller.state.value.perfScorePercent)
            assertNull(controller.state.value.lastCommitLatencyExactMs)

            controller.attachInputBridge(object : InputBridge {
                override fun commitText(text: String) {}
                override fun setComposingText(text: String) {}
                override fun finishComposing() {}
                override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {}
                override fun performEnter() {}
                override fun moveCursor(delta: Int) {}
                override fun selectAllText(): Boolean = false
                override fun getContextSnapshot(): InputContextSnapshot =
                    InputContextSnapshot(
                        textBeforeCursor = "",
                        textAfterCursor = "",
                        platformTarget = PlatformTarget.ANDROID_HANDHELD_IME
                    )
            })

            controller.onKeyTap("a")
            assertEquals(1, controller.state.value.measuredKeystrokeCount)
            assertNotNull(controller.state.value.lastCommitLatencyExactMs)
            assertTrue(controller.state.value.lastCommitLatencyExactMs!! > 0.0)
            assertNotNull(controller.state.value.perfScorePercent)

            // Record exact observed English autocorrect behavior (core dict = 109 words, NO on-device grammar checker)
            val eng = KeyboardLayoutKind.ENGLISH_QWERTY
            assertEquals("the", dict.autocorrectWord("teh", eng))
            assertEquals("because", dict.autocorrectWord("becuase", eng))
            assertEquals("message", dict.autocorrectWord("mesage", eng))
            assertEquals("tomorrow", dict.autocorrectWord("tomorow", eng))
            // Known real gaps (not fixed by 109-word dict):
            assertEquals("recieve", dict.autocorrectWord("recieve", eng))
            assertEquals("definately", dict.autocorrectWord("definately", eng))
            assertEquals("i", dict.autocorrectWord("i", eng))
            println(
                "ENGLISH_AUDIT: teh->${dict.autocorrectWord("teh", eng)}, " +
                    "becuase->${dict.autocorrectWord("becuase", eng)}, " +
                    "recieve->${dict.autocorrectWord("recieve", eng)}, " +
                    "definately->${dict.autocorrectWord("definately", eng)}, " +
                    "i->${dict.autocorrectWord("i", eng)}"
            )
            // Voice command delete behavior: "delete" maps to DeleteWord (no single-char DeleteChar command)
            assertEquals(VoiceCommand.DeleteWord, VoiceCommandParser.parse("delete"))
            assertEquals(VoiceCommand.DeleteWord, VoiceCommandParser.parse("delete word"))
            assertEquals(VoiceCommand.SelectAll, VoiceCommandParser.parse("select all"))
            assertEquals(VoiceCommand.CopyText, VoiceCommandParser.parse("copy"))
            assertEquals(VoiceCommand.PasteText, VoiceCommandParser.parse("paste"))
            assertEquals(VoiceCommand.NewLine, VoiceCommandParser.parse("new line"))
            assertEquals(VoiceCommand.MoveCursor(-1), VoiceCommandParser.parse("move left"))
            assertEquals(VoiceCommand.ClearText, VoiceCommandParser.parse("clear text"))
            assertEquals(VoiceCommand.OpenKeyboard, VoiceCommandParser.parse("open keyboard"))
            assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("stop listening"))

            // Universal Voice honest platform restrictions
            val netflixCap = PlatformCapabilityManager.evaluateCapability(
                scenario = UniversalVoiceScenario.MOVIE,
                hostPackageName = "com.netflix.mediaclient",
                isPasswordProtected = false,
                hasMicPermission = true
            )
            assertEquals(AudioCaptureCapability.HOST_RESTRICTED, netflixCap.level)
            val bankCap = PlatformCapabilityManager.evaluateCapability(
                scenario = UniversalVoiceScenario.CONVERSATION,
                hostPackageName = "com.bkash.customerapp",
                isPasswordProtected = false,
                hasMicPermission = true
            )
            assertEquals(AudioCaptureCapability.HOST_RESTRICTED, bankCap.level)
            val callCap = PlatformCapabilityManager.evaluateCapability(
                scenario = UniversalVoiceScenario.PHONE_CALL,
                hasMicPermission = true
            )
            assertEquals(AudioCaptureCapability.HOST_RESTRICTED, callCap.level)
            val convCap = PlatformCapabilityManager.evaluateCapability(
                scenario = UniversalVoiceScenario.CONVERSATION,
                hasMicPermission = true,
                isCloudAiPermitted = true
            )
            assertEquals(AudioCaptureCapability.DIRECT_AVAILABLE, convCap.level)
        } finally {
            scope.cancel()
        }
    }
}
