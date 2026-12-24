package com.example

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.test.core.app.ApplicationProvider
import com.example.core.ai.GeminiAiService
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.VoiceUiState
import com.example.core.multimodal.voiceStatusLabel
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.platform.PlatformTarget
import com.example.core.universalvoice.UniversalVoiceEngine
import com.example.core.universalvoice.UniversalVoiceMode
import com.example.core.universalvoice.UniversalVoiceScenario
import com.example.core.universalvoice.UniversalVoiceStatus
import com.example.data.local.KeyboardPreferences
import com.example.data.local.LipiDatabase
import com.example.data.local.LipiPreferencesRepository
import com.example.ime.KeyboardController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CriticalFinalFixTest {

    @Test
    fun voiceStatusLabel_matchesExactCanonicalStatesAndNeverShowsListeningWhenStopped() {
        assertEquals("Speak Now", voiceStatusLabel(VoiceUiState.Idle, isTtsSpeaking = false))
        assertEquals("Speak Now", voiceStatusLabel(VoiceUiState.FinalResult("hello", null), isTtsSpeaking = false))
        assertEquals("Listening...", voiceStatusLabel(VoiceUiState.Listening, isTtsSpeaking = false))
        assertEquals("Listening...", voiceStatusLabel(VoiceUiState.PartialResult("hi"), isTtsSpeaking = false))
        assertEquals("Processing...", voiceStatusLabel(VoiceUiState.Processing, isTtsSpeaking = false))
        assertEquals("Speaking...", voiceStatusLabel(VoiceUiState.Idle, isTtsSpeaking = true))
        assertEquals("Speaking...", voiceStatusLabel(VoiceUiState.Listening, isTtsSpeaking = true))
        assertEquals(
            "Microphone permission required.",
            voiceStatusLabel(VoiceUiState.Error("Microphone permission required."), isTtsSpeaking = false)
        )
    }

    @Test
    fun voicePreferences_roundTripTimeoutAutoStopLanguageAndPerformanceMode() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = LipiPreferencesRepository(context)

        val defaults = KeyboardPreferences()
        assertEquals(5, defaults.voiceSilenceTimeoutSec)
        assertTrue(defaults.voiceAutoStopEnabled)
        assertEquals("AUTO", defaults.voiceLanguageOverride)
        assertFalse(defaults.performanceModeEnabled)

        // AUTO locale follows active layout
        assertEquals("en-US", defaults.resolveVoiceLocale(KeyboardLayoutKind.ENGLISH_QWERTY))
        assertEquals("bn-BD", defaults.resolveVoiceLocale(KeyboardLayoutKind.BANGLA_PHONETIC))
        assertEquals("bn-BD", defaults.resolveVoiceLocale(KeyboardLayoutKind.BANGLISH_HYBRID))
        assertEquals("hi-IN", defaults.resolveVoiceLocale(KeyboardLayoutKind.HINDI_DEVANAGARI))
        assertEquals("ar-SA", defaults.resolveVoiceLocale(KeyboardLayoutKind.ARABIC_STANDARD))

        repo.update {
            it.copy(
                voiceSilenceTimeoutSec = 10,
                voiceAutoStopEnabled = false,
                voiceLanguageOverride = "bn-BD",
                performanceModeEnabled = true
            )
        }
        val saved = repo.preferences.first()
        assertEquals(10, saved.voiceSilenceTimeoutSec)
        assertFalse(saved.voiceAutoStopEnabled)
        assertEquals("bn-BD", saved.voiceLanguageOverride)
        assertTrue(saved.performanceModeEnabled)
        // Explicit override takes priority over active layout
        assertEquals("bn-BD", saved.resolveVoiceLocale(KeyboardLayoutKind.ENGLISH_QWERTY))

        // Clamp invalid timeout back to 5s
        repo.update { it.copy(voiceSilenceTimeoutSec = 2) }
        assertEquals(5, repo.preferences.first().voiceSilenceTimeoutSec)
    }

    @Test
    fun speechManager_repeatedStartStopCycles_andPermissionDenied_neverStickListening() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = Shadows.shadowOf(context as android.app.Application)
        app.denyPermissions(Manifest.permission.RECORD_AUDIO)

        val manager = SpeechAndTtsManager(context)
        try {
            repeat(3) {
                manager.startListening(languageTag = "en-US", silenceTimeoutMs = 5_000L, autoStopEnabled = true)
                assertFalse(manager.isListening())
                assertTrue(manager.voiceState.value is VoiceUiState.Error)
                manager.stopListening()
                assertTrue(manager.isStoppedByUser())
                assertFalse(manager.isListening())
                assertEquals(VoiceUiState.Idle, manager.voiceState.value)
                assertEquals("Speak Now", voiceStatusLabel(manager.voiceState.value, false))
            }
        } finally {
            manager.release()
        }
    }

    @Test
    fun meetingMode_preservesTranscriptAndNotesAcrossRotationAndBackground_andIncludesNotesInSummary() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = UniversalVoiceEngine(scope, GeminiAiService(context), SpeechAndTtsManager(context))
        try {
            engine.syncPreferences(
                KeyboardPreferences(
                    allowCloudAi = false,
                    universalVoiceMode = UniversalVoiceMode.MANUAL,
                    uvPreferredLanguageCode = "bn",
                    uvOtherLanguageCode = "bn-Latn"
                )
            )
            engine.selectScenario(UniversalVoiceScenario.MEETING, hasMicPermission = true)
            engine.updateMeetingNotes("Follow up with team tomorrow at 10 AM")
            engine.translateUtterance(
                rawText = "আমি কালকের মিটিংয়ে থাকব",
                speakResult = false,
                isPasswordProtected = false
            )
            assertEquals(1, engine.state.value.segments.size)

            // Simulate rotation (config change)
            engine.onHostBackgrounded(isConfigChange = true)
            assertEquals(UniversalVoiceStatus.PAUSED, engine.state.value.status)
            assertFalse(engine.state.value.isMicActive)
            assertFalse(engine.state.value.isAutoLoopActive)
            assertEquals(1, engine.state.value.segments.size)
            assertEquals("Follow up with team tomorrow at 10 AM", engine.state.value.meetingNotes)

            // Simulate app backgrounding
            engine.onHostBackgrounded(isConfigChange = false)
            assertFalse(engine.state.value.isMicActive)
            assertEquals(1, engine.state.value.segments.size)
            assertEquals("Follow up with team tomorrow at 10 AM", engine.state.value.meetingNotes)

            // Generate offline summary and verify notes are included
            engine.generateMeetingSummaryNow()
            val summary = engine.state.value.latestSessionSummary
            assertNotNull(summary)
            assertTrue(summary!!.summary.contains("notes", ignoreCase = true))
            assertTrue(summary.keyPoints.any { it.contains("Follow up with team") })

            // Clear clears both transcript and notes
            engine.clearTranscript()
            assertTrue(engine.state.value.segments.isEmpty())
            assertEquals("", engine.state.value.meetingNotes)
        } finally {
            engine.release()
            scope.cancel()
        }
    }

    @Test
    fun performanceMode_capsSuggestionsAndSkipsEmptyNextWordPredictions() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = KeyboardController(
            scope = scope,
            dictionary = OfflineDictionaryEngine(),
            geminiAiService = GeminiAiService(context),
            onLearnWord = {}
        )
        controller.attachInputBridge(object : InputBridge {
            override fun commitText(text: String) {}
            override fun setComposingText(text: String) {}
            override fun finishComposing() {}
            override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {}
            override fun performEnter() {}
            override fun moveCursor(delta: Int) {}
            override fun selectAllText(): Boolean = false
            override fun getContextSnapshot() = InputContextSnapshot(
                textBeforeCursor = "hello ",
                textAfterCursor = "",
                platformTarget = PlatformTarget.ANDROID_HANDHELD_IME
            )
        })

        controller.updatePreferences(KeyboardPreferences(performanceModeEnabled = true), emptyList())
        assertTrue(controller.state.value.suggestions.isEmpty())

        controller.onKeyTap("t")
        controller.onKeyTap("h")
        assertTrue(controller.state.value.suggestions.size <= 2)
        scope.cancel()
    }

    @Test
    fun dataIsolation_manifestDisablesBackup_andRoomHasExplicitMigrationWithoutDestructiveFallback() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appInfo = context.applicationInfo
        assertEquals(
            "android:allowBackup must remain false for per-device user data isolation",
            0,
            appInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP
        )
        assertNotNull(LipiDatabase.MIGRATION_1_2)

        val dbSource = File("src/main/java/com/example/data/local/LipiDatabase.kt")
        if (dbSource.exists()) {
            val content = dbSource.readText()
            assertFalse("Must never use destructive migration fallback", content.contains("fallbackToDestructiveMigration"))
            assertTrue("Must keep explicit MIGRATION_1_2", content.contains("MIGRATION_1_2"))
        }
    }
}
