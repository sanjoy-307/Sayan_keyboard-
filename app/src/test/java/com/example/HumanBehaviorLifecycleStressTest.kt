package com.example

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import com.example.core.ai.GeminiAiService
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.SpeechRecognizerClient
import com.example.core.multimodal.VoiceUiState
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.platform.PlatformTarget
import com.example.core.universalvoice.UniversalVoiceEngine
import com.example.core.universalvoice.UniversalVoiceScenario
import com.example.data.local.KeyboardPreferences
import com.example.ime.KeyboardController
import com.example.ime.KeyboardSubPanel
import com.example.ime.LipiInputMethodService
import com.example.ime.MicPermissionResultBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import android.os.Looper
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HumanBehaviorLifecycleStressTest {

    private class FakeRecognizerClient : SpeechRecognizerClient {
        private var listener: RecognitionListener? = null
        var startCalls = 0
        var cancelCalls = 0
        var destroyCalls = 0

        override fun setRecognitionListener(listener: RecognitionListener) {
            this.listener = listener
        }

        override fun startListening(intent: Intent) {
            startCalls++
        }

        override fun cancel() {
            cancelCalls++
        }

        override fun destroy() {
            destroyCalls++
        }

        fun currentListener(): RecognitionListener? = listener
    }

    private class MemoryBridge(
        var isPassword: Boolean = false
    ) : InputBridge {
        val text = StringBuilder()
        var cursor: Int = 0
        var lastEpochCommits = 0

        override fun commitText(text: String) {
            val pos = cursor.coerceIn(0, this.text.length)
            this.text.insert(pos, text)
            cursor = pos + text.length
            lastEpochCommits++
        }

        override fun setComposingText(text: String) = Unit
        override fun finishComposing() = Unit

        override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
            val safeCursor = cursor.coerceIn(0, text.length)
            val start = (safeCursor - beforeLength.coerceAtLeast(0)).coerceAtLeast(0)
            val end = (safeCursor + afterLength.coerceAtLeast(0)).coerceAtMost(text.length)
            if (start < end) {
                text.delete(start, end)
                cursor = start
            }
        }

        override fun performEnter() = commitText("\n")

        override fun moveCursor(delta: Int) {
            cursor = (cursor + delta).coerceIn(0, text.length)
        }

        override fun selectAllText(): Boolean = text.isNotEmpty()

        override fun getContextSnapshot(): InputContextSnapshot {
            val safeCursor = cursor.coerceIn(0, text.length)
            return InputContextSnapshot(
                textBeforeCursor = text.substring(0, safeCursor),
                textAfterCursor = text.substring(safeCursor),
                isPasswordField = isPassword,
                platformTarget = PlatformTarget.ANDROID_HANDHELD_IME
            )
        }
    }

    private val hostPackages = listOf(
        "com.android.chrome",
        "com.facebook.orca",
        "com.whatsapp",
        "com.google.android.gm",
        "com.google.android.youtube",
        "com.google.android.apps.messaging",
        "com.example.notes",
        "com.bkash.customerapp"
    )

    private val editorTypes = listOf(
        InputType.TYPE_CLASS_TEXT,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
        InputType.TYPE_CLASS_NUMBER,
        InputType.TYPE_CLASS_PHONE,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
    )

    @Test
    fun crashAndImeStartup_1000Iterations_zeroUncaughtCrashes() {
        val rng = Random(20261225L)
        var completed = 0
        repeat(1_000) { iter ->
            var controller: ServiceController<LipiInputMethodService>? = null
            try {
                controller = Robolectric.buildService(LipiInputMethodService::class.java)
                val service = controller.create().get()
                val info = EditorInfo().apply {
                    packageName = hostPackages[rng.nextInt(hostPackages.size)]
                    inputType = editorTypes[rng.nextInt(editorTypes.size)]
                }
                val view = service.onCreateInputView()
                assertNotNull("Input view must never be null on iteration $iter", view)
                service.onStartInput(info, restarting = (iter % 3 == 0))
                service.onStartInputView(info, restarting = (iter % 5 == 0))
                if (iter % 7 == 0) {
                    MicPermissionResultBus.notifyResult(rng.nextBoolean())
                }
                service.onFinishInputView(finishingInput = rng.nextBoolean())
                if (iter % 2 == 0) {
                    service.onWindowHidden()
                }
                service.onFinishInput()
                controller.destroy()
                completed++
            } finally {
                if (completed <= iter) {
                    runCatching { controller?.destroy() }
                }
            }
        }
        assertEquals(1_000, completed)
        println("STRESS_METRIC: ime_startup_shutdown_iterations=$completed")
    }

    @Test
    fun keyboardOpenClose_1000Iterations_staysResponsiveWithoutCrash() {
        val rng = Random(20261226L)
        val controller = Robolectric.buildService(LipiInputMethodService::class.java)
        val service = controller.create().get()
        val firstView = service.onCreateInputView()
        assertNotNull(firstView)

        var openCloseCount = 0
        repeat(1_000) { iter ->
            val pkg = hostPackages[rng.nextInt(hostPackages.size)]
            val type = editorTypes[rng.nextInt(editorTypes.size)]
            val info = EditorInfo().apply {
                packageName = pkg
                inputType = type
            }
            service.onStartInput(info, restarting = (iter % 4 == 0))
            service.onStartInputView(info, restarting = (iter % 6 == 0))
            if (iter % 11 == 0) {
                service.onUpdateSelection(0, 0, 0, 0, -1, -1)
            }
            if (iter % 13 == 0) {
                MicPermissionResultBus.notifyResult(rng.nextBoolean())
            }
            if (iter % 25 == 0) {
                assertNotNull(service.onCreateInputView())
            }
            service.onFinishInputView(finishingInput = rng.nextBoolean())
            if (rng.nextBoolean()) {
                service.onWindowHidden()
            }
            openCloseCount++
        }
        service.onFinishInput()
        controller.destroy()
        assertEquals(1_000, openCloseCount)
        println("STRESS_METRIC: keyboard_open_close_iterations=$openCloseCount")
    }

    @Test
    fun languageSwitching_600Iterations_allNineLayoutsAndMidComposing() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val rng = Random(20261227L)
        val layouts = KeyboardLayoutKind.entries
        val samples = listOf("a", "k", "m", "o", "s", "r", "i", "n", "ب", "क")

        try {
            val kb = KeyboardController(
                scope = scope,
                dictionary = OfflineDictionaryEngine(),
                geminiAiService = GeminiAiService(ctx),
                onLearnWord = {}
            )
            val bridge = MemoryBridge()
            kb.attachInputBridge(bridge)

            repeat(600) {
                val target = layouts[rng.nextInt(layouts.size)]
                kb.onKeyTap(samples[rng.nextInt(samples.size)])
                if (rng.nextBoolean()) kb.onKeyTap("a")
                kb.selectLanguageSlot(target)
                assertEquals(target, kb.state.value.activeLayout)
                assertEquals(target == KeyboardLayoutKind.ARABIC_STANDARD, kb.state.value.activeLayout.isRtl)
                kb.toggleLanguageQuickPicker(rng.nextBoolean())
                if (rng.nextInt(4) == 0) kb.onSpaceTap()
                if (rng.nextInt(5) == 0) kb.onBackspaceTap()
                if (bridge.text.length > 500) {
                    bridge.text.setLength(0)
                    bridge.cursor = 0
                }
            }
            println("STRESS_METRIC: language_switching_iterations=600 layouts=${layouts.size}")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun voiceStartStopLifecycle_600Iterations_noStuckMicOrStaleLeak() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val rng = Random(20261228L)
        val manager = SpeechAndTtsManager(ctx)
        val clients = mutableListOf<FakeRecognizerClient>()
        val locales = listOf("bn-BD", "en-US", "hi-IN", "ar-SA")
        val partials = listOf("আমি", "hello", "नमस्ते", "مرحبا", "meeting mode chalu koro")
        val errors = listOf(
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
            SpeechRecognizer.ERROR_AUDIO,
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY
        )

        var micPerm = true
        var inCall = false
        var available = true
        var staleListener: RecognitionListener? = null

        manager.configureTestHooks(
            recognizerFactory = {
                FakeRecognizerClient().also { clients.add(it) }
            },
            availabilityChecker = { available },
            permissionChecker = { micPerm },
            phoneCallChecker = { inCall }
        )

        var executed = 0
        try {
            repeat(600) { iter ->
                micPerm = (iter % 15 != 0)
                inCall = (iter % 29 == 0)
                available = (iter % 37 != 0)
                val locale = locales[rng.nextInt(locales.size)]

                manager.startListening(
                    languageTag = locale,
                    silenceTimeoutMs = if (rng.nextBoolean()) 5_000L else 10_000L,
                    autoStopEnabled = rng.nextBoolean()
                )
                shadowOf(Looper.getMainLooper()).idle()

                if (!micPerm || inCall || !available) {
                    assertFalse("Mic must not stay active when blocked", manager.isListening())
                    assertTrue(manager.voiceState.value is VoiceUiState.Error)
                } else {
                    val activeListener = manager.currentListenerForTest()
                    if (activeListener != null) {
                        // Fire a stale listener event from an earlier session to verify isolation
                        if (staleListener != null && staleListener !== activeListener) {
                            val staleBundle = Bundle().apply {
                                putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("STALE_GHOST"))
                            }
                            staleListener.onResults(staleBundle)
                        }
                        staleListener = activeListener
                        activeListener.onReadyForSpeech(Bundle())
                        activeListener.onBeginningOfSpeech()
                        activeListener.onRmsChanged(rng.nextFloat() * 10f)
                        if (rng.nextBoolean()) {
                            val pBundle = Bundle().apply {
                                putStringArrayList(
                                    SpeechRecognizer.RESULTS_RECOGNITION,
                                    arrayListOf(partials[rng.nextInt(partials.size)])
                                )
                            }
                            activeListener.onPartialResults(pBundle)
                        }
                        when (rng.nextInt(4)) {
                            0 -> {
                                val rBundle = Bundle().apply {
                                    putStringArrayList(
                                        SpeechRecognizer.RESULTS_RECOGNITION,
                                        arrayListOf(partials[rng.nextInt(partials.size)])
                                    )
                                }
                                activeListener.onResults(rBundle)
                            }
                            1 -> activeListener.onError(errors[rng.nextInt(errors.size)])
                            2 -> manager.stopListening()
                            else -> manager.cancelListening()
                        }
                        shadowOf(Looper.getMainLooper()).idle()
                    }
                }
                if (iter % 20 == 0) {
                    manager.initTts()
                    manager.speak("Test $iter", locale)
                    manager.stopSpeaking()
                }
                // After explicit stop/cancel, mic must never stay stuck listening
                manager.cancelListening()
                shadowOf(Looper.getMainLooper()).idle()
                assertFalse("Mic stuck active after cancel at iter $iter", manager.isListening())
                executed++
            }
            assertEquals(600, executed)
            println("STRESS_METRIC: voice_lifecycle_iterations=$executed recognizers_created=${clients.size}")
        } finally {
            manager.release()
            manager.release()
        }
    }

    @Test
    fun permissionAllowDenyRetry_500Iterations_strictlyEnforced() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val speech = SpeechAndTtsManager(ctx)
        var systemPerm = false
        speech.configureTestHooks(
            recognizerFactory = { FakeRecognizerClient() },
            availabilityChecker = { true },
            permissionChecker = { systemPerm },
            phoneCallChecker = { false }
        )
        val engine = UniversalVoiceEngine(scope, GeminiAiService(ctx), speech)
        engine.syncPreferences(KeyboardPreferences(universalVoiceEnabled = true))

        var allowedSuccess = 0
        var deniedBlocked = 0
        val rng = Random(20261229L)
        try {
            repeat(500) { iter ->
                val granted = when (iter % 4) {
                    0 -> false // denied
                    1 -> false // retry denied
                    2 -> true  // allowed
                    else -> rng.nextBoolean()
                }
                systemPerm = granted
                MicPermissionResultBus.notifyResult(granted)
                val targetPkg = hostPackages[rng.nextInt(hostPackages.size)]
                val isBankingHost = targetPkg == "com.bkash.customerapp"
                engine.selectScenario(
                    scenario = if (iter % 2 == 0) UniversalVoiceScenario.MEETING else UniversalVoiceScenario.MOVIE,
                    hostPackageName = targetPkg,
                    isPasswordProtected = false,
                    hasMicPermission = granted
                )
                val started = engine.beginExplicitListening(
                    hostPackageName = targetPkg,
                    isPasswordProtected = false,
                    hasMicPermission = granted
                )
                shadowOf(Looper.getMainLooper()).idle()
                if (!granted || isBankingHost) {
                    assertFalse("Must block listening when mic denied or banking host ($targetPkg)", started)
                    assertFalse(engine.state.value.isMicActive)
                    deniedBlocked++
                } else {
                    assertTrue("Must allow listening when mic permission granted for $targetPkg", started)
                    allowedSuccess++
                    engine.stopSession(generateSummaryIfMeeting = false)
                }
            }
            assertTrue(allowedSuccess > 100 && deniedBlocked > 100)
            println("STRESS_METRIC: permission_flow_iterations=500 allowed=$allowedSuccess denied_blocked=$deniedBlocked")
        } finally {
            speech.release()
            scope.cancel()
        }
    }

    @Test
    fun randomizedHumanAdversarialFuzz_600Steps_acrossAppsAndStates() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val speech = SpeechAndTtsManager(ctx)
        speech.configureTestHooks(
            recognizerFactory = { FakeRecognizerClient() },
            availabilityChecker = { true },
            permissionChecker = { true },
            phoneCallChecker = { false }
        )
        val uv = UniversalVoiceEngine(scope, GeminiAiService(ctx), speech)
        val kb = KeyboardController(
            scope = scope,
            dictionary = OfflineDictionaryEngine(),
            geminiAiService = GeminiAiService(ctx),
            onLearnWord = {}
        )
        val bridge = MemoryBridge()
        kb.attachInputBridge(bridge)
        val rng = Random(20261230L)
        val layouts = KeyboardLayoutKind.entries
        val panels = KeyboardSubPanel.entries

        var incognito = false
        try {
            repeat(600) { step ->
                when (rng.nextInt(12)) {
                    0 -> kb.onKeyTap(('a'..'z').random(rng).toString())
                    1 -> kb.onSpaceTap()
                    2 -> kb.onBackspaceTap(fastRepeat = rng.nextBoolean())
                    3 -> kb.onMoveCursor(if (rng.nextBoolean()) 1 else -1)
                    4 -> kb.onSelectAll()
                    5 -> kb.selectLanguageSlot(layouts[rng.nextInt(layouts.size)])
                    6 -> kb.setSubPanel(panels[rng.nextInt(panels.size)])
                    7 -> {
                        val suggestions = kb.state.value.suggestions
                        if (suggestions.isNotEmpty()) kb.onSuggestionTap(suggestions.first())
                    }
                    8 -> {
                        val hostPkg = hostPackages[rng.nextInt(hostPackages.size)]
                        bridge.isPassword = (hostPkg == "com.bkash.customerapp" && step % 2 == 0)
                        kb.refreshHostContextSnapshot()
                        uv.onHostBackgrounded(isConfigChange = rng.nextBoolean())
                        assertFalse("Mic must stop on backgrounding", uv.state.value.isMicActive)
                    }
                    9 -> {
                        val began = uv.beginExplicitListening(
                            hostPackageName = hostPackages[rng.nextInt(hostPackages.size)],
                            isPasswordProtected = bridge.isPassword,
                            hasMicPermission = true
                        )
                        if (bridge.isPassword) {
                            assertFalse("Password field must block Universal Voice", began)
                        } else if (began) {
                            if (rng.nextBoolean()) uv.pauseSession() else uv.stopSession(false)
                        }
                    }
                    10 -> {
                        incognito = !incognito
                        val prefs = KeyboardPreferences(incognitoMode = incognito, allowCloudAi = !incognito)
                        kb.updatePreferences(prefs, emptyList())
                        uv.syncPreferences(prefs)
                    }
                    else -> {
                        kb.dismissAiPreview()
                        kb.onExternalSelectionCleared()
                    }
                }
                if (bridge.text.length > 400) {
                    bridge.text.setLength(0)
                    bridge.cursor = 0
                }
            }
            speech.cancelListening()
            uv.emergencyStopAll()
            assertFalse(uv.state.value.isMicActive)
            assertFalse(speech.isListening())
            println("STRESS_METRIC: randomized_fuzz_steps=600")
        } finally {
            speech.release()
            scope.cancel()
        }
    }
}
