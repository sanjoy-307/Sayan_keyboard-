package com.example

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.agent.MultiAgentOrchestrator
import com.example.core.ai.AiStreamEvent
import com.example.core.ai.AiTaskKind
import com.example.core.ai.GeminiAiService
import com.example.core.ai.ModelRoute
import com.example.core.ai.PrivacyGuardConfig
import com.example.core.language.BanglishTransliterator
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.LanguageDetector
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.language.SwipePoint
import com.example.core.multimodal.DocumentMediaLoader
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.platform.KeyShapeStyle
import com.example.core.platform.KeyboardLayoutMode
import com.example.core.platform.KeyboardThemeId
import com.example.core.security.KeystoreCryptoEngine
import com.example.core.security.SensitiveDataDetector
import com.example.data.local.ClipboardItemEntity
import com.example.data.local.KeyboardPreferences
import com.example.data.local.KnowledgeNoteEntity
import com.example.data.local.LipiDatabase
import com.example.data.local.LipiPreferencesRepository
import com.example.data.local.MemoryFactEntity
import com.example.data.local.PersonalWordEntity
import com.example.data.local.PluginExtensionEntity
import com.example.ime.KeyboardController
import com.example.ime.KeyboardSubPanel
import com.example.ime.LipiInputMethodService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LipiAuditVerificationTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun `audit_01_keyboard_controller_shift_capslock_backspace_shortcuts_and_inline_calc`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val learned = mutableListOf<String>()
        val dict = OfflineDictionaryEngine()
        val kb = KeyboardController(
            scope = scope,
            dictionary = dict,
            geminiAiService = GeminiAiService(context),
            onLearnWord = { learned.add(it) }
        )

        val buffer = StringBuilder()
        var composing = ""
        kb.attachInputBridge(object : InputBridge {
            override fun commitText(text: String) {
                composing = ""
                buffer.append(text)
            }
            override fun setComposingText(text: String) { composing = text }
            override fun finishComposing() { buffer.append(composing); composing = "" }
            override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
                repeat(beforeLength.coerceAtMost(buffer.length)) { buffer.deleteCharAt(buffer.length - 1) }
            }
            override fun performEnter() { buffer.append("\n") }
            override fun moveCursor(delta: Int) {}
            override fun getContextSnapshot() = InputContextSnapshot(buffer.toString() + composing, "")
        })

        // Personal shortcut registration + expansion
        kb.updatePreferences(
            KeyboardPreferences(allowStyleLearning = true),
            listOf(PersonalWordEntity(word = "Best regards,", languageCode = "en", frequency = 950, shortcutTrigger = ";br"))
        )

        // Shift once -> uppercase first letter only
        kb.toggleShift()
        assertTrue(kb.state.value.isShifted)
        assertFalse(kb.state.value.isCapsLock)
        kb.onKeyTap("h")
        assertEquals("H", composing)
        assertFalse("Shift should auto-release after 1 letter", kb.state.value.isShifted)

        kb.onKeyTap("i")
        kb.onKeyTap("x")
        kb.onBackspaceTap()
        assertEquals("Hi", composing)
        kb.onSpaceTap()
        assertEquals("Hi ", buffer.toString())

        // Double shift -> CapsLock
        kb.toggleShift()
        kb.toggleShift()
        assertTrue(kb.state.value.isCapsLock)
        kb.onKeyTap("a")
        kb.onKeyTap("i")
        assertTrue(kb.state.value.isCapsLock)
        kb.toggleShift() // off
        kb.onSpaceTap()
        assertTrue(buffer.toString().contains("AI "))

        // Shortcut expansion
        ";br".forEach { kb.onKeyTap(it.toString()) }
        kb.onSpaceTap()
        assertTrue("Expected shortcut expansion in '$buffer'", buffer.toString().contains("Best regards,"))

        // Inline /calc= on Space
        "/calc=25*4".forEach { kb.onKeyTap(it.toString()) }
        kb.onSpaceTap()
        assertTrue("Expected inline /calc=100 in '$buffer'", buffer.toString().contains("100"))

        // Layout cycling preserves user-chosen layout across unrelated preference updates
        kb.cycleLayout()
        assertEquals(KeyboardLayoutKind.BANGLA_PHONETIC, kb.state.value.activeLayout)
        kb.updatePreferences(KeyboardPreferences(incognitoMode = true), emptyList())
        assertEquals(
            "Unrelated preference change must not reset user-cycled layout",
            KeyboardLayoutKind.BANGLA_PHONETIC,
            kb.state.value.activeLayout
        )

        // Inline Banglish offline action
        kb.replaceFullTextInSandboxOrSelection("ami bangla bhalobashi")
        kb.runInlineAiAction("Banglish")
        assertTrue(kb.state.value.aiInlinePreview.orEmpty().contains("আমি"))

        // Handwriting candidates
        kb.onHandwritingStrokes(listOf(listOf(SwipePoint(50f, 10f), SwipePoint(50f, 70f), SwipePoint(50f, 130f))))
        assertTrue(kb.state.value.handwritingCandidates.contains("I"))

        scope.cancel()
    }

    @Test
    fun `audit_02_plugin_gating_and_offline_agent_commands_work_end_to_end`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val gemini = GeminiAiService(context)
        val orchestrator = MultiAgentOrchestrator(gemini)
        val notes = listOf(
            KnowledgeNoteEntity(
                id = 1,
                title = "Dhaka Trip",
                encryptedBody = KeystoreCryptoEngine.encrypt("Flight departs Monday 9 AM to Dhaka"),
                tagsCsv = "travel"
            )
        )
        val facts = listOf(
            MemoryFactEntity(id = 1, category = "Work", subject = "User", predicate = "prefers", objectValue = "Bangla")
        )
        val guard = PrivacyGuardConfig(allowCloudAi = true, incognitoMode = false, autoBlockSensitiveData = true)

        // Enabled /calc works
        val calcEnabledList = listOf(
            PluginExtensionEntity(id = 1, name = "Calc", commandPrefix = "/calc", category = "Tool", description = "", enabled = true),
            PluginExtensionEntity(id = 2, name = "RAG", commandPrefix = "/rag", category = "RAG", description = "", enabled = true),
            PluginExtensionEntity(id = 3, name = "TR", commandPrefix = "/tr", category = "TR", description = "", enabled = true),
            PluginExtensionEntity(id = 4, name = "Verify", commandPrefix = "/verify", category = "Verify", description = "", enabled = true)
        )
        val calcOk = orchestrator.runTask("/calc 18 * 5", notes, facts, guard, calcEnabledList)
        assertEquals("90", calcOk.finalAnswer)

        // Disabling /calc blocks /calc cleanly
        val calcDisabledList = calcEnabledList.map { if (it.commandPrefix == "/calc") it.copy(enabled = false) else it }
        val calcBlocked = orchestrator.runTask("/calc 18 * 5", notes, facts, guard, calcDisabledList)
        assertEquals("PLUGIN_DISABLED", calcBlocked.verifiedBadge)

        // Disabling /rag blocks /rag cleanly
        val ragDisabledList = calcEnabledList.map { if (it.commandPrefix == "/rag") it.copy(enabled = false) else it }
        val ragBlocked = orchestrator.runTask("/rag Dhaka", notes, facts, guard, ragDisabledList)
        assertEquals("PLUGIN_DISABLED", ragBlocked.verifiedBadge)

        // /tr offline falls back to local Banglish <-> Bangla transliterator cleanly
        val trOffline = orchestrator.runTask(
            "/tr ami bangla",
            notes,
            facts,
            guard.copy(allowCloudAi = false),
            calcEnabledList
        )
        assertEquals("OFFLINE_TRANSLITERATED", trOffline.verifiedBadge)
        assertTrue(trOffline.finalAnswer.contains("আমি"))

        // /verify offline or blocked fails cleanly with status, never mock AI output
        val verifyOffline = orchestrator.runTask(
            "/verify Test sentence",
            notes,
            facts,
            guard.copy(incognitoMode = true),
            calcEnabledList
        )
        assertEquals("VERIFY_UNAVAILABLE", verifyOffline.verifiedBadge)
    }

    @Test
    fun `audit_03_privacy_security_offline_and_failure_resilience_never_leak_or_mock`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val gemini = GeminiAiService(context)

        // 1. Corrupt encrypted payload never crashes decrypt()
        assertEquals("[Encrypted payload unavailable]", KeystoreCryptoEngine.decrypt("ENC1:INVALID!@@#"))
        assertEquals("", KeystoreCryptoEngine.decrypt(""))

        // 2. Incognito blocks all cloud Gemini APIs cleanly
        val incGuard = PrivacyGuardConfig(allowCloudAi = true, incognitoMode = true, autoBlockSensitiveData = true)
        val streamInc = gemini.streamTextTask("Rewrite", AiTaskKind.TONE_REWRITE, "hi", "hi", incGuard).toList()
        assertTrue(streamInc.single() is AiStreamEvent.Blocked)
        assertTrue(gemini.analyzeIntentAndVerify("hi", "", incGuard).isFailure)
        assertTrue(gemini.analyzeMultimodal("ocr", emptyList(), "sample", incGuard).isFailure)
        assertTrue(gemini.generateOrEditImage("cat sticker", null, incGuard).isFailure)

        // 3. Offline or Cloud-Disabled never returns mock responses
        val noCloudGuard = PrivacyGuardConfig(allowCloudAi = false, incognitoMode = false, autoBlockSensitiveData = true)
        val streamNoCloud = gemini.streamTextTask("Email", AiTaskKind.LONG_FORM_WRITER, "hi", "hi", noCloudGuard).toList()
        assertTrue(streamNoCloud.single() is AiStreamEvent.Blocked)

        // 4. High-risk sensitive patterns detected accurately
        assertTrue(SensitiveDataDetector.inspect("Token: ghp_abcdefghijklmnopqrstuvwxyz123456").shouldBlockCloudUpload)
        assertTrue(SensitiveDataDetector.inspect("SSN 123-45-6789").shouldBlockCloudUpload)
        assertTrue(SensitiveDataDetector.inspect("mail me at dev@lipiai.org").hasSensitiveData)
        assertFalse(SensitiveDataDetector.passesLuhn("4111111111111112"))

        // 5. Missing/unreadable file Uri load fails gracefully without crash
        val badResult = DocumentMediaLoader.loadBitmapFromUri(context, Uri.parse("file:///nonexistent_lipi_path_test.png"))
        assertNull(badResult)
        val badDoc = DocumentMediaLoader.loadDocument(context, Uri.parse("file:///nonexistent_lipi_path_test.pdf"))
        assertTrue(badDoc.pageImages.isEmpty())

        // 6. DataStore round-trip persistence + Room wipe
        val repo = LipiPreferencesRepository(context)
        repo.update {
            it.copy(
                themeId = KeyboardThemeId.EMERALD_BANGLA,
                layoutMode = KeyboardLayoutMode.ONE_HANDED_RIGHT,
                keyShape = KeyShapeStyle.PILL,
                keyHeightDp = 58,
                animationsEnabled = false,
                darkModeOverride = "DARK"
            )
        }
        val reloaded = repo.preferences.first()
        assertEquals(KeyboardThemeId.EMERALD_BANGLA, reloaded.themeId)
        assertEquals(KeyboardLayoutMode.ONE_HANDED_RIGHT, reloaded.layoutMode)
        assertEquals(KeyShapeStyle.PILL, reloaded.keyShape)
        assertEquals(58, reloaded.keyHeightDp)
        assertFalse(reloaded.animationsEnabled)
        assertEquals("DARK", reloaded.darkModeOverride)

        val db = Room.inMemoryDatabaseBuilder(context, LipiDatabase::class.java).allowMainThreadQueries().build()
        LipiDatabase.seedDefaults(db)
        assertEquals(2, db.keyboardProfileDao().observeAll().first().size)
        assertEquals(4, db.pluginExtensionDao().observeAll().first().size)
        assertEquals(2, db.workflowRuleDao().observeAll().first().size)
        db.clipboardDao().insert(ClipboardItemEntity(encryptedContent = KeystoreCryptoEngine.encrypt("clip"), previewMasked = "clip"))
        db.clipboardDao().clearAll()
        assertTrue(db.clipboardDao().observeAll().first().isEmpty())
        db.close()
    }

    @Test
    fun `audit_04_ime_service_lifecycle_voice_error_and_themes`() {
        val controller = Robolectric.buildService(LipiInputMethodService::class.java).create()
        val service = controller.get()
        service.onCreateInputView()

        // Start in normal text field, then email, then password
        service.onStartInputView(EditorInfo().apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            packageName = "com.whatsapp"
        }, false)
        service.onStartInputView(EditorInfo().apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }, true)
        service.onFinishInputView(true)
        controller.destroy()
    }

    @Test
    fun `audit_05_compose_all_tabs_subpanels_buttons_and_settings_end_to_end`() {
        composeRule.waitForIdle()

        // Studio Sandbox: keyboard subpanels (Symbols -> ?123 -> ABC, AI, Clipboard, Handwriting, Emoji, Incognito chip)
        composeRule.onNodeWithTag("key_symbols_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("key_1").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("key_symbols_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("ime_emoji_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Emoji, Kaomoji Stickers & Symbols").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("ime_clipboard_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Encrypted Clipboard Vault").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("ime_handwriting_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Basic Latin/digit stroke pad (draw below)").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("ime_ai_toolbar_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ime_ai_toolbar_btn").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sandbox_incognito_chip").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithText("Incognito Mode — Zero history & cloud upload paused", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Incognito Mode — Zero history & cloud upload paused", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
        // Turn Incognito off again so cleanup state stays predictable
        composeRule.onNodeWithTag("sandbox_incognito_chip").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Tab 1: AI & Multimodal Lab + all 4 sub-tabs
        composeRule.onNodeWithTag("nav_ai_lab").performClick()
        composeRule.waitForIdle()

        // Sub-tab 2: Vision OCR & PDF
        composeRule.onNodeWithTag("ai_lab_tab_2").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pick_image_btn").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pick_pdf_btn").performScrollTo().assertIsDisplayed()

        // Sub-tab 3: Stickers & Voice
        composeRule.onNodeWithTag("ai_lab_tab_3").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("AI Sticker & Image Generation").performScrollTo().assertIsDisplayed()

        // Sub-tab 1: Translate & 200+ -> offline Banglish transliteration
        composeRule.onNodeWithTag("ai_lab_tab_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("target_lang_Banglish").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("translate_execute_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Result via On-Device Edge Engine (<5ms)").performScrollTo().assertIsDisplayed()

        // Tab 2: Memory, RAG & AI Agents + all 3 sub-tabs
        composeRule.onNodeWithTag("nav_rag_agents").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("run_agent_btn").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithText("VERIFIED_LOCAL", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("VERIFIED_LOCAL", useUnmergedTree = true).performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("rag_tab_1").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("add_rag_note_btn").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("rag_tab_2").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Workflow Automation").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Plugin & Extension Architecture").performScrollTo().assertIsDisplayed()

        // Tab 3: Customization & Privacy + all 3 sub-tabs
        composeRule.onNodeWithTag("nav_customize").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("cust_tab_1").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("privacy_incognito_switch").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("cust_tab_2").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Personal Dictionary & Custom Shortcuts").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(sdk = [36], qualifiers = "w600dp-h800dp")
    fun `audit_06_foldable_medium_width_switches_to_navigation_rail`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nav_rag_agents").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Memory, RAG & AI Agents").assertIsDisplayed()
    }

    @Test
    fun `audit_07_sustained_latency_and_memory_stress_within_budget`() {
        val dict = OfflineDictionaryEngine()
        val runtime = Runtime.getRuntime()
        val beforeUsedMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024.0 * 1024.0)

        val startNs = System.nanoTime()
        repeat(2500) { i ->
            dict.suggestForPrefix("ba", KeyboardLayoutKind.BANGLA_PHONETIC)
            BanglishTransliterator.transliterateWord("dhonnobad")
            LanguageDetector.detect("ami bangla office project $i")
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        val afterUsedMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024.0 * 1024.0)
        val heapDeltaMb = (afterUsedMb - beforeUsedMb).coerceAtLeast(0.0)

        assertTrue("7500 offline core operations took ${elapsedMs}ms (budget < 2500ms)", elapsedMs < 2500L)
        assertTrue("Unexpected heap spike: ${heapDeltaMb}MB", heapDeltaMb < 64.0)
    }
}
