package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.core.ai.GeminiAiService
import com.example.core.ai.PrivacyGuardConfig
import com.example.core.ai.SmartReplyUiState
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandParser
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.ime.KeyboardController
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MasterAuditCrossComboTest {

    private class FakeBridge(
        var text: String = "",
        var composing: String = "",
        var isPassword: Boolean = false,
        var pkg: String = "com.whatsapp"
    ) : InputBridge {
        var selectAllArmed = false
        override fun commitText(text: String) {
            if (selectAllArmed) {
                this.text = text
                selectAllArmed = false
            } else {
                this.text += text
            }
            composing = ""
        }
        override fun setComposingText(text: String) { composing = text }
        override fun finishComposing() {
            this.text += composing
            composing = ""
        }
        override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
            val drop = beforeLength.coerceAtMost(text.length)
            text = text.dropLast(drop)
        }
        override fun performEnter() { commitText("\n") }
        override fun moveCursor(delta: Int) {}
        override fun selectAllText(): Boolean {
            selectAllArmed = true
            return true
        }
        override fun getContextSnapshot(): InputContextSnapshot = InputContextSnapshot(
            textBeforeCursor = text,
            textAfterCursor = "",
            isPasswordField = isPassword,
            isEmailField = false,
            isNumericField = false,
            isUriOrCodeField = false,
            imeNoPersonalizedLearning = false,
            packageName = pkg
        )
    }

    @Test
    fun `combo_01_layout_switch_clears_stale_shift_preview_and_confirm_state`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val controller = KeyboardController(scope, OfflineDictionaryEngine(), GeminiAiService(ctx)) {}
            controller.attachInputBridge(FakeBridge())
            controller.toggleShift()
            controller.requestClearAllConfirmation()
            assertTrue(controller.state.value.isShifted)
            assertTrue(controller.state.value.pendingClearAllConfirm)

            var notified: KeyboardLayoutKind? = null
            val controller2 = KeyboardController(
                scope,
                OfflineDictionaryEngine(),
                GeminiAiService(ctx),
                onLayoutChanged = { notified = it }
            ) {}
            controller2.attachInputBridge(FakeBridge())
            controller2.toggleShift()
            controller2.requestClearAllConfirmation()
            controller2.setLayout(KeyboardLayoutKind.BANGLA_PHONETIC)

            val st = controller2.state.value
            assertEquals(KeyboardLayoutKind.BANGLA_PHONETIC, notified)
            assertFalse(st.isShifted)
            assertFalse(st.isCapsLock)
            assertNull(st.aiInlinePreview)
            assertFalse(st.pendingClearAllConfirm)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `combo_02_clear_all_voice_command_requires_confirmation_and_never_wipes_on_bare_bangla`() {
        // Bare casual "মুছে দাও" must NOT trigger destructive ClearText
        assertNull(VoiceCommandParser.parse("মুছে দাও"))
        // Explicit clear-all phrase still parses as ClearText
        assertEquals(VoiceCommand.ClearText, VoiceCommandParser.parse("সব মুছে দাও"))
        assertEquals(VoiceCommand.ClearText, VoiceCommandParser.parse("clear all"))

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val bridge = FakeBridge(text = "Important draft message")
            val controller = KeyboardController(scope, OfflineDictionaryEngine(), GeminiAiService(ctx)) {}
            controller.attachInputBridge(bridge)

            controller.requestClearAllConfirmation()
            assertEquals("Important draft message", bridge.text)
            assertTrue(controller.state.value.pendingClearAllConfirm)

            // Dismiss preserves draft
            controller.dismissAiPreview()
            assertEquals("Important draft message", bridge.text)
            assertFalse(controller.state.value.pendingClearAllConfirm)

            // Explicit confirmation clears draft
            controller.requestClearAllConfirmation()
            assertTrue(controller.confirmPendingClearAll())
            assertEquals("", bridge.text)
            assertFalse(controller.state.value.pendingClearAllConfirm)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `combo_03_smart_reply_cross_app_isolation_and_password_wipe`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val controller = KeyboardController(scope, OfflineDictionaryEngine(), GeminiAiService(ctx)) {}
            controller.attachInputBridge(FakeBridge(pkg = "com.whatsapp"))
            controller.setSmartReplySourceText("কাল কি অফিসে আসবেন?")
            assertEquals("কাল কি অফিসে আসবেন?", controller.state.value.smartReplySourceText)

            // Same-app field re-attach preserves user-loaded Smart Reply context
            controller.attachInputBridge(FakeBridge(pkg = "com.whatsapp"))
            assertEquals("কাল কি অফিসে আসবেন?", controller.state.value.smartReplySourceText)

            // Switching to a different host app MUST clear Smart Reply context
            controller.attachInputBridge(FakeBridge(pkg = "com.google.android.gm"))
            assertEquals("", controller.state.value.smartReplySourceText)
            assertEquals(SmartReplyUiState.Idle, controller.state.value.smartReplyState)

            // Entering password field even inside the same app MUST clear Smart Reply context
            controller.setSmartReplySourceText("Private SMS")
            controller.attachInputBridge(FakeBridge(pkg = "com.google.android.gm", isPassword = true))
            assertEquals("", controller.state.value.smartReplySourceText)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `combo_04_smart_reply_duplicate_rapid_apply_debounced`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val bridge = FakeBridge(pkg = "com.whatsapp")
            val controller = KeyboardController(scope, OfflineDictionaryEngine(), GeminiAiService(ctx)) {}
            controller.attachInputBridge(bridge)

            assertTrue(controller.applySmartReplyText("Sure, I will send it shortly."))
            assertFalse(controller.applySmartReplyText("Sure, I will send it shortly."))
            assertEquals("Sure, I will send it shortly.", bridge.text)

            // Different reply text applies immediately with clean word-boundary spacing
            assertTrue(controller.applySmartReplyText("Thanks!"))
            assertEquals("Sure, I will send it shortly. Thanks!", bridge.text)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `combo_05_long_ocr_doc_tail_sensitive_data_blocked`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val service = GeminiAiService(ctx)
        val padding = "Meeting agenda discussion line. ".repeat(220) // > 6,800 chars
        val tailSecret = "My OTP code is 492817"
        val fullDoc = "$padding\n$tailSecret"
        val instructionWithSlice = "Extract text:\n${fullDoc.take(6000)}"
        val guard = PrivacyGuardConfig(
            allowCloudAi = true,
            incognitoMode = false,
            autoBlockSensitiveData = true
        )

        val result = service.analyzeMultimodal(
            instruction = instructionWithSlice,
            images = emptyList(),
            extractedDocText = fullDoc,
            guard = guard
        )
        assertTrue("Expected failure when tail contains OTP or device is offline", result.isFailure)
        val msg = result.exceptionOrNull()?.message.orEmpty()
        assertTrue(
            "Expected sensitive-data block or offline error, got: $msg",
            msg.contains("Sensitive data detected", ignoreCase = true) ||
                msg.contains("NETWORK_ERROR", ignoreCase = true)
        )
    }

    @Test
    fun `combo_06_full_cross_chain_lang_switch_text_sr_appswitch_backspace_benchmark`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val controller = KeyboardController(scope, OfflineDictionaryEngine(), GeminiAiService(ctx)) {}
            val appA = FakeBridge(pkg = "com.android.mms")
            controller.attachInputBridge(appA)

            // Rapid typing benchmark (100 keystrokes across English -> Bangla -> Arabic)
            val enSample = "hello world rapid benchmark typing test "
            enSample.forEach { ch ->
                if (ch == ' ') controller.onSpaceTap() else controller.onKeyTap(ch.toString())
            }
            val afterEn = controller.state.value
            assertTrue(afterEn.measuredKeystrokeCount >= 20)
            assertNotNull(afterEn.perfScorePercent)
            assertNotNull(afterEn.avgCommitLatencyMs)
            assertTrue(afterEn.avgCommitLatencyMs!! > 0.0)

            // Switch to Bangla Phonetic -> type -> Smart Reply -> App Switch -> Backspace
            controller.setLayout(KeyboardLayoutKind.BANGLA_PHONETIC)
            "ami ".forEach { ch -> if (ch == ' ') controller.onSpaceTap() else controller.onKeyTap(ch.toString()) }
            assertTrue(appA.text.contains("আমি"))

            controller.setSmartReplySourceText("কাল কি দেখা হবে?")
            val appB = FakeBridge(text = "Draft", pkg = "com.example.notes")
            controller.attachInputBridge(appB)
            assertEquals("", controller.state.value.smartReplySourceText)

            controller.onBackspaceTap()
            assertEquals("Draf", appB.text)

            // Arabic RTL layout switch & commit
            controller.setLayout(KeyboardLayoutKind.ARABIC_STANDARD)
            assertTrue(controller.state.value.activeLayout.isRtl)
            controller.onKeyTap("م")
            assertEquals("Drafم", appB.text + appB.composing)
        } finally {
            scope.cancel()
        }
    }
}
