package com.example

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.SpeechRecognizerClient
import com.example.core.multimodal.VoiceSessionPhase
import com.example.core.multimodal.VoiceUiState
import com.example.core.multimodal.voiceStatusLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VoiceListeningBugFixTest {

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

    private fun createManagerWithFake(clients: MutableList<FakeRecognizerClient>): SpeechAndTtsManager {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return SpeechAndTtsManager(context).also { mgr ->
            mgr.configureTestHooks(
                recognizerFactory = {
                    FakeRecognizerClient().also { clients.add(it) }
                },
                availabilityChecker = { true },
                permissionChecker = { true },
                phoneCallChecker = { false }
            )
        }
    }

    private fun bundleOfText(vararg values: String): Bundle = Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, ArrayList(values.toList()))
    }

    @Test
    fun start_wait3SecAndEven7SecBeforeSpeech_doesNotPrematurelyStop_thenAutoStops5SecAfterSpeech() {
        val clients = mutableListOf<FakeRecognizerClient>()
        val mgr = createManagerWithFake(clients)
        val looper = Shadows.shadowOf(Looper.getMainLooper())
        try {
            mgr.startListening(languageTag = "bn-BD", silenceTimeoutMs = 5_000L, autoStopEnabled = true)
            assertEquals(VoiceUiState.Starting, mgr.voiceState.value)
            assertFalse("Mic MUST NOT claim active before onReadyForSpeech fires", mgr.isMicActive.value)
            assertTrue(mgr.isListening())
            assertEquals(VoiceSessionPhase.WAITING_FOR_SPEECH, mgr.sessionPhase.value)
            assertEquals("Starting mic...", voiceStatusLabel(mgr.voiceState.value, false))
            assertFalse(mgr.hasSpeechStarted())

            val fake = clients.last()
            assertEquals(
                5_000L,
                fake.startedIntent?.getLongExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, -1L)
            )
            assertEquals(
                3_000L,
                fake.startedIntent?.getLongExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, -1L)
            )

            // Recognizer is ready, user waits 3 seconds, then 7 seconds total before speaking
            fake.listener?.onReadyForSpeech(Bundle())
            assertEquals(VoiceUiState.Listening, mgr.voiceState.value)
            assertTrue(mgr.isMicActive.value)
            looper.idleFor(Duration.ofMillis(3_000))
            assertTrue("Mic MUST stay active while waiting 3s before speech", mgr.isMicActive.value)
            assertTrue(mgr.isListening())
            assertEquals("Listening...", voiceStatusLabel(mgr.voiceState.value, false))

            looper.idleFor(Duration.ofMillis(4_000))
            assertTrue("Mic MUST NOT auto-stop via silence timeout before first speech", mgr.isMicActive.value)
            assertTrue(mgr.isListening())

            // User starts speaking and emits partial transcript
            fake.listener?.onBeginningOfSpeech()
            assertTrue(mgr.hasSpeechStarted())
            assertEquals(VoiceSessionPhase.SPEAKING_DETECTED, mgr.sessionPhase.value)
            fake.listener?.onRmsChanged(6.0f)
            fake.listener?.onPartialResults(bundleOfText("আমি ভালো আছি"))
            assertTrue(mgr.isMicActive.value)

            // User finishes speaking; silence begins
            fake.listener?.onRmsChanged(0.0f)
            assertEquals(VoiceSessionPhase.SILENCE_COUNTDOWN, mgr.sessionPhase.value)
            looper.idleFor(Duration.ofMillis(4_000))
            assertTrue("Should still be listening at 4s post-speech silence", mgr.isMicActive.value)

            // Reaching 5s post-speech silence triggers auto-stop & rescues partial result!
            looper.idleFor(Duration.ofMillis(1_100))
            assertFalse("Mic MUST be OFF after 5s post-speech silence", mgr.isMicActive.value)
            assertFalse(mgr.isListening())
            assertEquals(1, fake.destroyCount)
            val finalState = mgr.voiceState.value
            assertTrue("Expected FinalResult with rescued partial, got $finalState", finalState is VoiceUiState.FinalResult)
            assertEquals("আমি ভালো আছি", (finalState as VoiceUiState.FinalResult).text)

            // After collector handles result, UI returns cleanly to Speak Now
            mgr.resetVoiceState()
            assertEquals(VoiceUiState.Idle, mgr.voiceState.value)
            assertEquals("Speak Now", voiceStatusLabel(mgr.voiceState.value, false))
        } finally {
            mgr.release()
        }
    }

    @Test
    fun start_speak_pause3Sec_speakAgain_resetsSilenceTimer_andStops5SecAfterFinalPause() {
        val clients = mutableListOf<FakeRecognizerClient>()
        val mgr = createManagerWithFake(clients)
        val looper = Shadows.shadowOf(Looper.getMainLooper())
        try {
            mgr.startListening(languageTag = "en-US", silenceTimeoutMs = 5_000L, autoStopEnabled = true)
            val fake = clients.last()
            fake.listener?.onReadyForSpeech(Bundle())

            // Speak phrase 1
            fake.listener?.onBeginningOfSpeech()
            fake.listener?.onRmsChanged(5.5f)
            fake.listener?.onPartialResults(bundleOfText("hello world"))

            // Pause 3 seconds
            fake.listener?.onRmsChanged(0.0f)
            looper.idleFor(Duration.ofMillis(3_000))
            assertTrue("Must remain listening during 3s pause", mgr.isMicActive.value)

            // Speak again — timer must cancel/reset!
            fake.listener?.onRmsChanged(6.2f)
            assertEquals(VoiceSessionPhase.SPEAKING_DETECTED, mgr.sessionPhase.value)
            fake.listener?.onPartialResults(bundleOfText("hello world how are you"))
            looper.idleFor(Duration.ofMillis(3_000))
            assertTrue("Must NOT cut off at 5s from first pause after user resumed speaking", mgr.isMicActive.value)

            // Final stop speaking — repeated silence RMS must NOT keep resetting countdown
            fake.listener?.onRmsChanged(0.0f)
            looper.idleFor(Duration.ofMillis(2_000))
            fake.listener?.onRmsChanged(-1.0f)
            looper.idleFor(Duration.ofMillis(2_000))
            assertTrue("Should still be listening at 4s post-speech silence", mgr.isMicActive.value)
            fake.listener?.onRmsChanged(0.2f)
            looper.idleFor(Duration.ofMillis(1_100))

            assertFalse("Must auto-stop at 5s after final speech", mgr.isMicActive.value)
            val finalState = mgr.voiceState.value as VoiceUiState.FinalResult
            assertEquals("hello world how are you", finalState.text)
        } finally {
            mgr.release()
        }
    }

    @Test
    fun silenceTimeout10Sec_staysActivePast6Sec_andStopsAt10Sec() {
        val clients = mutableListOf<FakeRecognizerClient>()
        val mgr = createManagerWithFake(clients)
        val looper = Shadows.shadowOf(Looper.getMainLooper())
        try {
            mgr.startListening(languageTag = "en-US", silenceTimeoutMs = 10_000L, autoStopEnabled = true)
            val fake = clients.last()
            fake.listener?.onReadyForSpeech(Bundle())
            fake.listener?.onBeginningOfSpeech()
            fake.listener?.onRmsChanged(5.0f)
            fake.listener?.onRmsChanged(0.0f)

            looper.idleFor(Duration.ofMillis(6_000))
            assertTrue("10s timeout must stay listening at 6s silence", mgr.isMicActive.value)

            looper.idleFor(Duration.ofMillis(4_100))
            assertFalse("10s timeout must auto-stop at 10s silence", mgr.isMicActive.value)
            assertEquals(VoiceUiState.Idle, mgr.voiceState.value)
            assertEquals("Speak Now", voiceStatusLabel(mgr.voiceState.value, false))
        } finally {
            mgr.release()
        }
    }

    @Test
    fun prematureErrorBeforeFirstSpeech_retriesBounded_thenStopsCleanly_andRespectsManualStop() {
        val clients = mutableListOf<FakeRecognizerClient>()
        val mgr = createManagerWithFake(clients)
        val looper = Shadows.shadowOf(Looper.getMainLooper())
        try {
            mgr.startListening(languageTag = "en-US", silenceTimeoutMs = 5_000L, autoStopEnabled = true)
            assertEquals(1, clients.size)

            // Premature SpeechRecognizer timeout before user starts speaking -> retry #1
            clients.last().listener?.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
            assertEquals("UI must remain Listening while retrying pre-speech", VoiceUiState.Listening, mgr.voiceState.value)
            looper.idleFor(Duration.ofMillis(400))
            assertEquals(2, clients.size)

            // Premature NO_MATCH before speech -> retry #2
            clients.last().listener?.onError(SpeechRecognizer.ERROR_NO_MATCH)
            looper.idleFor(Duration.ofMillis(400))
            assertEquals(3, clients.size)

            // Third premature timeout exhausts bounded budget -> cleanly stops to Speak Now (no background loop!)
            clients.last().listener?.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
            assertFalse(mgr.isMicActive.value)
            assertFalse(mgr.isListening())
            assertEquals(VoiceUiState.Idle, mgr.voiceState.value)
            assertEquals("Speak Now", voiceStatusLabel(mgr.voiceState.value, false))

            // Verify Stop cancels pending pre-speech retry immediately (no stale restart!)
            mgr.startListening(languageTag = "en-US", silenceTimeoutMs = 5_000L, autoStopEnabled = true)
            assertEquals(4, clients.size)
            val staleListener = clients.last().listener
            staleListener?.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
            mgr.stopListening()
            looper.idleFor(Duration.ofMillis(500))
            assertEquals("Stop MUST cancel pending retry without creating a new recognizer", 4, clients.size)
            assertFalse(mgr.isMicActive.value)
            assertFalse(mgr.isListening())

            // Stale callback from canceled recognizer must be ignored
            staleListener?.onReadyForSpeech(Bundle())
            staleListener?.onResults(bundleOfText("stale background speech"))
            assertEquals(VoiceUiState.Idle, mgr.voiceState.value)
            assertFalse(mgr.isMicActive.value)
        } finally {
            mgr.release()
        }
    }

    @Test
    fun rapidStartStopStartStopStart_andEndOfSpeechProcessingWatchdog_behaveDeterministically() {
        val clients = mutableListOf<FakeRecognizerClient>()
        val mgr = createManagerWithFake(clients)
        val looper = Shadows.shadowOf(Looper.getMainLooper())
        try {
            repeat(3) {
                mgr.startListening(languageTag = "en-US", silenceTimeoutMs = 5_000L, autoStopEnabled = true)
                assertFalse(mgr.isMicActive.value)
                assertTrue(mgr.isListening())
                clients.last().listener?.onReadyForSpeech(Bundle())
                assertTrue(mgr.isMicActive.value)
                mgr.stopListening()
                assertFalse(mgr.isMicActive.value)
                assertFalse(mgr.isListening())
                assertEquals("Speak Now", voiceStatusLabel(mgr.voiceState.value, false))
            }

            // Test Processing watchdog rescues partial if recognizer hangs after onEndOfSpeech
            mgr.startListening(languageTag = "en-US", silenceTimeoutMs = 5_000L, autoStopEnabled = true)
            val fake = clients.last()
            fake.listener?.onReadyForSpeech(Bundle())
            fake.listener?.onPartialResults(bundleOfText("good morning"))
            fake.listener?.onEndOfSpeech()
            assertFalse("Mic must be marked inactive once onEndOfSpeech fires", mgr.isMicActive.value)
            assertEquals(VoiceUiState.Processing, mgr.voiceState.value)
            assertEquals("Processing...", voiceStatusLabel(mgr.voiceState.value, false))

            looper.idleFor(Duration.ofMillis(8_100))
            val rescued = mgr.voiceState.value as VoiceUiState.FinalResult
            assertEquals("good morning", rescued.text)
        } finally {
            mgr.release()
        }
    }

    @Test
    fun androidManifest_declaresSpeechAndTtsQueriesForAndroid11Plus() {
        val manifest = File("src/main/AndroidManifest.xml")
        if (manifest.exists()) {
            val xml = manifest.readText()
            assertTrue("Must declare RecognitionService query for Android 11+", xml.contains("android.speech.RecognitionService"))
            assertTrue("Must declare TTS_SERVICE query for Android 11+", xml.contains("android.intent.action.TTS_SERVICE"))
        }
    }
}
