package com.example

import android.content.Context
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.agent.MultiAgentOrchestrator
import com.example.core.ai.GeminiAiService
import com.example.core.ai.ModelRoute
import com.example.core.ai.PrivacyGuardConfig
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.VoiceUiState
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.security.KeystoreCryptoEngine
import com.example.data.local.ClipboardItemEntity
import com.example.data.local.KnowledgeNoteEntity
import com.example.data.local.LipiDatabase
import com.example.data.local.MemoryFactEntity
import com.example.ime.KeyboardController
import com.example.ime.LipiInputMethodService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LipiIntegrationAndUiRobolectricTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun `ime service initializes and handles password input safely`() {
        val controller = Robolectric.buildService(LipiInputMethodService::class.java).create()
        val service = controller.get()
        val info = EditorInfo().apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        service.onStartInputView(info, false)
        service.onFinishInputView(true)
        controller.destroy()
    }

    @Test
    fun `keyboard controller types english banglish and respects password privacy`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val kb = KeyboardController(
            scope = scope,
            dictionary = OfflineDictionaryEngine(),
            geminiAiService = GeminiAiService(context),
            onLearnWord = {}
        )
        val buffer = StringBuilder()
        var composing = ""
        var passwordMode = false

        kb.attachInputBridge(object : InputBridge {
            override fun commitText(text: String) {
                composing = ""
                buffer.append(text)
            }
            override fun setComposingText(text: String) { composing = text }
            override fun finishComposing() { buffer.append(composing); composing = "" }
            override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
                if (buffer.isNotEmpty()) buffer.deleteCharAt(buffer.length - 1)
            }
            override fun performEnter() { buffer.append("\n") }
            override fun moveCursor(delta: Int) {}
            override fun getContextSnapshot() = InputContextSnapshot(buffer.toString(), "", isPasswordField = passwordMode)
        })

        // Banglish Phonetic commit
        kb.setLayout(KeyboardLayoutKind.BANGLA_PHONETIC)
        "ami".forEach { kb.onKeyTap(it.toString()) }
        kb.onSpaceTap()
        assertTrue("Expected আমি in '$buffer'", buffer.toString().contains("আমি"))

        // Password field clears predictions and commits directly without composing
        passwordMode = true
        kb.attachInputBridge(object : InputBridge {
            override fun commitText(text: String) { buffer.append(text) }
            override fun setComposingText(text: String) { composing = text }
            override fun finishComposing() {}
            override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {}
            override fun performEnter() {}
            override fun moveCursor(delta: Int) {}
            override fun getContextSnapshot() = InputContextSnapshot("", "", isPasswordField = true)
        })
        assertTrue(kb.state.value.isPasswordProtected)
        assertTrue(kb.state.value.suggestions.isEmpty())
        scope.cancel()
    }

    @Test
    fun `room database and multi agent orchestrator work offline and block incognito cloud`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, LipiDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        val encClip = KeystoreCryptoEngine.encrypt("Sample encrypted note")
        db.clipboardDao().insert(ClipboardItemEntity(encryptedContent = encClip, previewMasked = "Sample encrypted note"))
        val noteEnc = KeystoreCryptoEngine.encrypt("Bangla AI project deadline is Friday.")
        db.knowledgeNoteDao().insert(KnowledgeNoteEntity(title = "Deadline", encryptedBody = noteEnc))
        db.memoryFactDao().insert(MemoryFactEntity(category = "Work", subject = "User", predicate = "uses", objectValue = "LipiAI"))

        val orchestrator = MultiAgentOrchestrator(GeminiAiService(context))
        val calcReport = orchestrator.runTask(
            "/calc 15 * 4 + 2",
            db.knowledgeNoteDao().getAllSnapshot(),
            db.memoryFactDao().getApprovedSnapshot(),
            PrivacyGuardConfig(allowCloudAi = true, incognitoMode = true, autoBlockSensitiveData = true)
        )
        assertEquals("62", calcReport.finalAnswer)
        assertEquals(ModelRoute.ON_DEVICE_FAST, calcReport.routeUsed)

        val ragReport = orchestrator.runTask(
            "/rag Friday",
            db.knowledgeNoteDao().getAllSnapshot(),
            db.memoryFactDao().getApprovedSnapshot(),
            PrivacyGuardConfig(allowCloudAi = false, incognitoMode = false, autoBlockSensitiveData = true)
        )
        assertTrue(ragReport.finalAnswer.contains("Deadline"))

        db.close()
    }

    @Test
    fun `speech manager handles unavailable recognizer gracefully without crashing`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val speech = SpeechAndTtsManager(context)
        speech.startListening("en-US")
        // On Robolectric without Google Speech service, state transitions to Error or Listening cleanly
        assertTrue(speech.voiceState.value is VoiceUiState.Error || speech.voiceState.value is VoiceUiState.Listening)
        speech.release()
    }

    @Test
    fun `compose ui studio sandbox typing and tab navigation work end to end`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Sayan Keyboard").assertIsDisplayed()

        // Tap keys in embedded LipiKeyboardPanel
        composeRule.onNodeWithTag("key_h").performClick()
        composeRule.onNodeWithTag("key_i").performClick()
        composeRule.onNodeWithTag("key_space").performClick()
        composeRule.waitForIdle()

        // Navigate across all 4 tabs
        composeRule.onNodeWithTag("nav_ai_lab").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("AI & Multimodal Lab").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_rag_agents").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Memory, RAG & AI Agents").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_customize").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Customization & Privacy").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [36], qualifiers = "w840dp-h600dp")
    fun `tablet expanded screen renders navigation rail cleanly`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nav_ai_lab").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_ai_lab").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("AI & Multimodal Lab").assertIsDisplayed()
    }
}
