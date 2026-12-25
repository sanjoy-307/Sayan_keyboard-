package com.example

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.core.ai.AiFailureKind
import com.example.core.ai.AiTaskKind
import com.example.core.ai.FirebaseGeminiProvider
import com.example.core.ai.GeminiAiService
import com.example.core.ai.PrivacyGuardConfig
import com.example.core.ai.SayanAiCapability
import com.example.core.ai.SayanAiException
import com.example.core.ai.SayanAiRequest
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandParser
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.platform.KeyboardThemeId
import com.example.core.platform.PlatformTarget
import com.example.data.local.KeyboardPreferences
import com.example.ime.KeyboardController
import com.example.ime.LipiInputMethodService
import com.example.ime.LipiKeyboardPanel
import com.example.ime.MicPermissionActivity
import com.example.ime.MicPermissionResultBus
import com.example.ime.paletteForTheme
import com.example.ui.theme.LipiAITheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MasterProductRebuildTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun speechManagerSurvivesRepeatedCreationAndReleaseWithoutHandlerNpe() {
        val ctx = RuntimeEnvironment.getApplication()
        repeat(5) {
            val manager = SpeechAndTtsManager(ctx)
            assertNotNull(manager.audioRouteState.value)
            manager.cancelListening()
            manager.stopSpeaking()
            manager.release()
            manager.release()
        }
    }

    @Test
    fun imeServiceSurvivesFullRepeatedLifecycleAndMissingMicWithoutCrashing() {
        val controller = Robolectric.buildService(LipiInputMethodService::class.java)
        val service = controller.create().get()
        val info = EditorInfo().apply {
            packageName = "com.android.chrome"
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        repeat(3) {
            val view = service.onCreateInputView()
            assertNotNull(view)
            service.onStartInput(info, restarting = it > 0)
            service.onStartInputView(info, restarting = it > 0)
            service.onFinishInputView(finishingInput = false)
            service.onWindowHidden()
        }
        // Broadcast permission result through bus and destroy safely
        MicPermissionResultBus.notifyResult(false)
        MicPermissionResultBus.notifyResult(true)
        service.onFinishInput()
        controller.destroy()
    }

    @Test
    fun micPermissionActivityIsRegisteredTranslucentAndNonExported() {
        val ctx = RuntimeEnvironment.getApplication()
        val pm = ctx.packageManager
        val intent = Intent(ctx, MicPermissionActivity::class.java)
        val resolved = pm.resolveActivity(intent, 0)
        assertNotNull("MicPermissionActivity must be declared in AndroidManifest.xml", resolved)
        val info: ActivityInfo = resolved!!.activityInfo
        assertFalse("MicPermissionActivity must not be exported", info.exported)
        assertTrue(
            "MicPermissionActivity must exclude from recents",
            (info.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS) != 0
        )
        assertTrue(
            "MicPermissionActivity must be noHistory",
            (info.flags and ActivityInfo.FLAG_NO_HISTORY) != 0
        )
    }

    @Test
    fun firebaseGeminiProviderFailsFastWithClearConfigErrorWhenFirebaseUninitialized() = runBlocking {
        val provider = FirebaseGeminiProvider(
            id = "gemini-test",
            displayName = "Test Gemini",
            modelId = "gemini-test",
            priority = 10,
            capabilities = setOf(SayanAiCapability.TEXT),
            textModelSupplier = { error("Should not be called when Firebase is not ready") },
            firebaseReadySupplier = { false }
        )
        val res = provider.execute(
            SayanAiRequest(
                requestId = "req-1",
                actionName = "Test",
                taskKind = AiTaskKind.QUICK_GRAMMAR_FIX,
                requiredCapabilities = setOf(SayanAiCapability.TEXT),
                prompt = "Hello",
                userContentToInspect = "Hello",
                guard = PrivacyGuardConfig(allowCloudAi = true, incognitoMode = false, autoBlockSensitiveData = true)
            )
        )
        assertTrue(res.isFailure)
        val ex = res.exceptionOrNull() as SayanAiException
        assertEquals(AiFailureKind.INVALID_CREDENTIALS, ex.kind)
        assertTrue(ex.message.orEmpty().contains("FIREBASE_NOT_CONFIGURED"))
    }

    @Test
    fun sunsetHorizonPaletteHasStrongContrastAndFrostedTranslucency() {
        val p = paletteForTheme(KeyboardThemeId.SUNSET_HORIZON)
        assertTrue("SUNSET_HORIZON keyBg should remain translucent frosted glass", p.keyBg.alpha in 0.4f..0.85f)
        // Raw RGB contrast of dark slate-teal against white must stay well above WCAG AA
        assertTrue("SUNSET_HORIZON text should be pure white", p.textPrimary.red > 0.98f && p.textPrimary.green > 0.98f)
        assertTrue("SUNSET_HORIZON key base RGB must be dark enough for bright sunset backdrop", p.keyBg.red < 0.15f && p.keyBg.green < 0.2f)
    }

    @Test
    fun ui_missingMicShowsOnlySingleBannerAndBanglaToggleOpensInlineWithoutDeadRow() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val controller = KeyboardController(
                scope = scope,
                dictionary = OfflineDictionaryEngine(),
                geminiAiService = GeminiAiService(context),
                onLearnWord = {}
            )
            controller.attachInputBridge(object : InputBridge {
                private val buffer = StringBuilder()
                override fun commitText(text: String) { buffer.append(text) }
                override fun setComposingText(text: String) = Unit
                override fun finishComposing() = Unit
                override fun deleteSurrounding(beforeLength: Int, afterLength: Int) = Unit
                override fun performEnter() { buffer.append('\n') }
                override fun moveCursor(delta: Int) = Unit
                override fun selectAllText(): Boolean = buffer.isNotEmpty()
                override fun getContextSnapshot() = InputContextSnapshot(
                    textBeforeCursor = buffer.toString(),
                    textAfterCursor = "",
                    isPasswordField = false,
                    platformTarget = PlatformTarget.ANDROID_HANDHELD_IME
                )
            })
            controller.selectLanguageSlot(KeyboardLayoutKind.BANGLA_PHONETIC)

            composeRule.setContent {
                LipiAITheme(darkTheme = true, dynamicColor = false) {
                    LipiKeyboardPanel(
                        uiState = controller.state.value,
                        preferences = KeyboardPreferences(activeLayout = KeyboardLayoutKind.BANGLA_PHONETIC),
                        clipboardItems = emptyList(),
                        controller = controller,
                        showMicPermissionBanner = true,
                        onVoiceTap = {},
                        onSpeakDraftTap = {},
                        onPinClipboard = {},
                        onDeleteClipboard = {}
                    )
                }
            }

            // Single sleek mic banner only — no duplicate inline card containing "Grant Mic"
            composeRule.onNodeWithTag("ime_mic_permission_banner").assertIsDisplayed()
            composeRule.onAllNodesWithText("Grant Mic", substring = true).assertCountEquals(1)

            // Bangla conjunct toggle lives cleanly in header and expands drawer on tap
            composeRule.onNodeWithTag("bn_strip_toggle").assertIsDisplayed()
            composeRule.onNodeWithTag("bn_strip_toggle").performClick()
            composeRule.onNodeWithTag("bn_strip_mode_switch").assertIsDisplayed()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun voiceAdversarialMultilingualAndGuardMatrix() {
        // Explicit commands across languages
        assertEquals(VoiceCommand.SwitchBangla, VoiceCommandParser.parse("বাংলায় লিখতে চাই"))
        assertEquals(VoiceCommand.SwitchEnglish, VoiceCommandParser.parse("switch keyboard to english"))
        assertEquals(VoiceCommand.SwitchHindi, VoiceCommandParser.parse("हिंदी keyboard चालू करो"))
        assertEquals(VoiceCommand.SwitchArabic, VoiceCommandParser.parse("arabic keyboard chalu koro"))
        assertEquals(VoiceCommand.OpenMeetingMode, VoiceCommandParser.parse("meeting mode on koro"))
        assertEquals(VoiceCommand.OpenMovieMode, VoiceCommandParser.parse("এই movie-টা বাংলায় translate করো"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("শোনা বন্ধ কর"))

        // Negations, questions & narrative speech must NEVER misfire as commands
        assertNull(VoiceCommandParser.parse("আমি এখন বাংলা কিবোর্ড চাই না"))
        assertNull(VoiceCommandParser.parse("তুমি কি meeting mode চালু করার কথা বলছিলে?"))
        assertNull(VoiceCommandParser.parse("গতকালের মিটিং মোড নিয়ে আমরা অনেক আলোচনা করেছি"))
        assertNull(VoiceCommandParser.parse("I am writing a story about a movie translator"))
    }
}
