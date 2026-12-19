package com.example

import android.content.Context
import android.os.StrictMode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.agent.MultiAgentOrchestrator
import com.example.core.ai.AiModelRouter
import com.example.core.ai.AiTaskKind
import com.example.core.ai.GeminiAiService
import com.example.core.ai.PrivacyGuardConfig
import com.example.core.language.BanglishTransliterator
import com.example.core.language.HandwritingRecognizer
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.LanguageRegistry
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.language.SwipeGestureDecoder
import com.example.core.language.SwipePoint
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.security.KeystoreCryptoEngine
import com.example.core.security.PrivacyAuditLog
import com.example.data.local.KeyboardPreferences
import com.example.data.local.LipiDatabase
import com.example.data.local.LipiPreferencesRepository
import com.example.ime.KeyboardController
import com.example.ui.LipiStudioViewModel
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LipiUltimateReleaseGateTest {

    @Test
    fun `gate_01_banglish_reverse_mixed_punctuation_and_boundary_inputs`() {
        assertEquals("", BanglishTransliterator.toBanglish(""))
        assertEquals("", BanglishTransliterator.transliterateSentence(""))
        assertEquals("😊 123!", BanglishTransliterator.transliterateSentence("😊 123!"))

        // Punctuation and digits in Bangla phonetic
        val digits = BanglishTransliterator.transliterateWord("2026.")
        assertEquals("২০২৬।", digits)

        // Reverse transliteration covers consonants and inherent vowels
        val rev = BanglishTransliterator.toBanglish("ধন্যবাদ বাংলাদেশ ২০২৬।")
        assertTrue("Expected digits preserved in '$rev'", rev.contains("2026."))

        // Mixed sentence keeps English workplace terms intact
        val mixed = BanglishTransliterator.transliterateSentence("ami email send korbo tomorrow", preserveEnglishWords = true)
        assertTrue(mixed.contains("আমি"))
        assertTrue(mixed.contains("email"))
        assertTrue(mixed.contains("tomorrow"))
    }

    @Test
    fun `gate_02_swipe_and_handwriting_geometry_and_edge_cases`() {
        val dict = OfflineDictionaryEngine()

        // Less than 2 swipe points returns empty safely
        assertTrue(SwipeGestureDecoder.decodePath(emptyList(), dict, KeyboardLayoutKind.ENGLISH_QWERTY).isEmpty())
        assertTrue(SwipeGestureDecoder.decodePath(listOf(SwipePoint(0.2f, 0.2f)), dict, KeyboardLayoutKind.ENGLISH_QWERTY).isEmpty())

        // Bangla phonetic swipe transliterates output candidate
        val aC = SwipeGestureDecoder.defaultQwertyCenters.first { it.char == 'a' }
        val mC = SwipeGestureDecoder.defaultQwertyCenters.first { it.char == 'm' }
        val iC = SwipeGestureDecoder.defaultQwertyCenters.first { it.char == 'i' }
        val bnSwipe = SwipeGestureDecoder.decodePath(
            listOf(SwipePoint(aC.x, aC.y), SwipePoint(mC.x, mC.y), SwipePoint(iC.x, iC.y)),
            dict,
            KeyboardLayoutKind.BANGLA_PHONETIC
        )
        assertTrue("Bangla phonetic swipe should yield candidate or empty cleanly without crash", bnSwipe.all { it.isNotBlank() })

        // Handwriting boundary & geometric strokes
        assertTrue(HandwritingRecognizer.recognizeStrokes(emptyList()).isEmpty())
        assertTrue(HandwritingRecognizer.recognizeStrokes(listOf(listOf(SwipePoint(1f, 1f), SwipePoint(2f, 2f)))).isEmpty())

        val horizontal = listOf(listOf(SwipePoint(10f, 50f), SwipePoint(80f, 50f), SwipePoint(160f, 50f)))
        assertTrue(HandwritingRecognizer.recognizeStrokes(horizontal).contains("-"))

        val closedLoop = listOf(
            listOf(
                SwipePoint(50f, 10f),
                SwipePoint(90f, 50f),
                SwipePoint(50f, 90f),
                SwipePoint(10f, 50f),
                SwipePoint(52f, 12f)
            )
        )
        assertTrue(HandwritingRecognizer.recognizeStrokes(closedLoop).contains("O"))

        val twoStroke = listOf(
            listOf(SwipePoint(20f, 20f), SwipePoint(80f, 20f)),
            listOf(SwipePoint(50f, 20f), SwipePoint(50f, 120f))
        )
        assertTrue(HandwritingRecognizer.recognizeStrokes(twoStroke).contains("T"))

        val threeStroke = listOf(
            listOf(SwipePoint(20f, 100f), SwipePoint(50f, 20f)),
            listOf(SwipePoint(50f, 20f), SwipePoint(80f, 100f)),
            listOf(SwipePoint(30f, 65f), SwipePoint(70f, 65f))
        )
        assertTrue(HandwritingRecognizer.recognizeStrokes(threeStroke).contains("A"))
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : Exception> newFirebaseEx(clazz: Class<T>, msg: String): T {
        val ctor = clazz.declaredConstructors.first { c ->
            c.parameterTypes.isNotEmpty() && c.parameterTypes[0] == String::class.java
        }
        ctor.isAccessible = true
        val args = ctor.parameterTypes.mapIndexed { idx, pType ->
            when {
                idx == 0 -> msg
                List::class.java.isAssignableFrom(pType) -> emptyList<Any>()
                else -> null
            }
        }.toTypedArray()
        return ctor.newInstance(*args) as T
    }

    @Test
    fun `gate_03_gemini_failover_policy_429_503_400_403_timeout_and_cancellation`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val gemini = GeminiAiService(context)

        // 1. Transient failure classification
        assertTrue(gemini.isTransientErrorForTest(newFirebaseEx(QuotaExceededException::class.java, "429 rate limit")))
        assertTrue(gemini.isTransientErrorForTest(newFirebaseEx(RequestTimeoutException::class.java, "Request timed out")))
        assertTrue(gemini.isTransientErrorForTest(newFirebaseEx(ServerException::class.java, "503 Service Unavailable")))
        assertTrue(gemini.isTransientErrorForTest(newFirebaseEx(ServerException::class.java, "Model overloaded under high demand")))

        // 2. Non-transient failure classification (App Check / 400 / 403 / generic)
        assertFalse(gemini.isTransientErrorForTest(newFirebaseEx(ServerException::class.java, "403 App Check token rejected")))
        assertFalse(gemini.isTransientErrorForTest(newFirebaseEx(ServerException::class.java, "400 Invalid argument")))
        assertFalse(gemini.isTransientErrorForTest(IllegalStateException("Local failure")))

        // 3. Failover triggers on TimeoutCancellationException & QuotaExceededException & 503
        val timeoutResult = gemini.executeFailoverForTest(
            primary = {
                withTimeout(10L) { delay(200L) }
                "PRIMARY"
            },
            fallback = { "FALLBACK_OK" }
        )
        assertEquals("FALLBACK_OK", timeoutResult)

        val quotaResult = gemini.executeFailoverForTest(
            primary = { throw newFirebaseEx(QuotaExceededException::class.java, "429 resource exhausted") },
            fallback = { "FALLBACK_QUOTA" }
        )
        assertEquals("FALLBACK_QUOTA", quotaResult)

        // 4. Non-transient 403 App Check MUST NOT silently fall back
        try {
            gemini.executeFailoverForTest(
                primary = { throw newFirebaseEx(ServerException::class.java, "403 App Check verification failed") },
                fallback = { "SHOULD_NOT_RUN" }
            )
            fail("Expected ServerException to propagate without fallback")
        } catch (expected: ServerException) {
            assertTrue(expected.message.orEmpty().contains("403"))
        }

        // 5. Coroutine CancellationException must rethrow immediately without running fallback
        var fallbackExecuted = false
        try {
            gemini.executeFailoverForTest(
                primary = { throw CancellationException("User cancelled") },
                fallback = {
                    fallbackExecuted = true
                    "BAD"
                }
            )
            fail("Expected CancellationException to rethrow")
        } catch (_: CancellationException) {
            assertFalse("Fallback must never run on CancellationException", fallbackExecuted)
        }
    }

    @Test
    fun `gate_04_password_field_blocks_inline_ai_and_preferences_clamp_48dp_and_honest_offline_packs`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val kb = KeyboardController(
            scope = scope,
            dictionary = OfflineDictionaryEngine(),
            geminiAiService = GeminiAiService(context),
            onLearnWord = {}
        )

        val buffer = StringBuilder("mySecretPass123")
        kb.attachInputBridge(object : InputBridge {
            override fun commitText(text: String) { buffer.append(text) }
            override fun setComposingText(text: String) {}
            override fun finishComposing() {}
            override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {}
            override fun performEnter() {}
            override fun moveCursor(delta: Int) {}
            override fun getContextSnapshot() = InputContextSnapshot(buffer.toString(), "", isPasswordField = true)
        })

        // Triggering inline AI in a password field must be strictly blocked
        kb.runInlineAiAction("Rewrite")
        val preview = kb.state.value.aiInlinePreview.orEmpty()
        assertTrue("Expected password field block notice, got '$preview'", preview.contains("disabled in password fields", ignoreCase = true))
        assertFalse(kb.state.value.isAiRunning)

        // Key height < 48dp must clamp up to 48dp for Material touch-target compliance
        val repo = LipiPreferencesRepository(context)
        repo.update { it.copy(keyHeightDp = 30, keySpacingDp = 0, fontSizeSp = 8) }
        val clamped = repo.preferences.first()
        assertEquals(48, clamped.keyHeightDp)
        assertEquals(2, clamped.keySpacingDp)
        assertEquals(13, clamped.fontSizeSp)

        // Honest offline pack flags: only en, bn, bn-Latn have bundled offline engines
        assertTrue(LanguageRegistry.findByCode("bn")!!.offlinePackAvailable)
        assertTrue(LanguageRegistry.findByCode("en")!!.offlinePackAvailable)
        assertTrue(LanguageRegistry.findByCode("bn-Latn")!!.offlinePackAvailable)
        assertFalse(LanguageRegistry.findByCode("hi")!!.offlinePackAvailable)
        assertFalse(LanguageRegistry.findByCode("ar")!!.offlinePackAvailable)
        assertFalse(LanguageRegistry.findByCode("ja")!!.offlinePackAvailable)

        scope.cancel()
    }

    private fun awaitCondition(timeoutMs: Long = 3000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            if (predicate()) return
            Thread.sleep(25)
        }
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertTrue("Timed out waiting for async ViewModel state condition", predicate())
    }

    @Test
    fun `gate_05_viewmodel_e2e_persistence_wipe_and_strictmode_check`() = runBlocking {
        val oldThreadPolicy = StrictMode.getThreadPolicy()
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder()
                .detectNetwork()
                .penaltyLog()
                .build()
        )
        try {
            val app = ApplicationProvider.getApplicationContext<android.app.Application>()
            val vm = LipiStudioViewModel(app)

            // Offline preferences & incognito disabled
            vm.updatePrefs { it.copy(incognitoMode = false, allowCloudAi = false) }
            awaitCondition { !vm.preferences.value.incognitoMode && !vm.preferences.value.allowCloudAi }

            // Typing + inline calc + RAG + Memory + Wipe
            vm.updateSandboxText("Meeting at Dhaka Office")
            vm.copySandboxToEncryptedVault()
            vm.addKnowledgeNote("Dhaka Office", "Room 402 at 11 AM Monday", "work")
            vm.addMemoryFact("Sanjoy prefers Bangla summaries", "Preference")
            awaitCondition {
                runBlocking {
                    vm.database.knowledgeNoteDao().getAllSnapshot().isNotEmpty() &&
                        vm.database.memoryFactDao().observeAll().first().isNotEmpty()
                }
            }

            // Blank verify fails cleanly without crash
            vm.runIntentAndSelfVerify("   ")
            assertNotNull(vm.intentVerifyState.value)
            assertTrue(vm.intentVerifyState.value!!.isFailure)

            // Agent offline /calc and /bmail
            vm.runAgentTask("/calc 45 * 2 + 10")
            awaitCondition { vm.agentReport.value?.finalAnswer == "100" }
            assertEquals("100", vm.agentReport.value?.finalAnswer)

            // Toggle approved memory fact and search local RAG
            val facts = vm.database.memoryFactDao().observeAll().first()
            assertTrue(facts.isNotEmpty())
            vm.toggleMemoryApproval(facts.first())
            vm.searchLocalRag("Monday Room 402")
            awaitCondition { vm.ragResults.value.isNotEmpty() }
            assertTrue(vm.ragResults.value.isNotEmpty())

            // Full wipe removes clipboard, notes, memory, and audit log
            vm.clearAllEncryptedUserData()
            awaitCondition {
                runBlocking {
                    vm.database.clipboardDao().observeAll().first().isEmpty() &&
                        vm.database.knowledgeNoteDao().getAllSnapshot().isEmpty() &&
                        vm.database.memoryFactDao().observeAll().first().isEmpty() &&
                        PrivacyAuditLog.entries.value.isEmpty()
                }
            }

            // Recreate ViewModel (simulating app restart / process recreation)
            val vmRestarted = LipiStudioViewModel(app)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            assertTrue(vmRestarted.database.clipboardDao().observeAll().first().isEmpty())
            assertTrue(vmRestarted.database.knowledgeNoteDao().getAllSnapshot().isEmpty())
            assertEquals(KeystoreCryptoEngine.decrypt(KeystoreCryptoEngine.encrypt("reset-check")), "reset-check")
        } finally {
            StrictMode.setThreadPolicy(oldThreadPolicy)
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            LipiPreferencesRepository(ctx).update { KeyboardPreferences() }
        }
    }

    @Test
    fun `gate_06_bangla_fixed_composing_swipe_spacing_apply_guard_and_replace_composing`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val kb = KeyboardController(
            scope = scope,
            dictionary = OfflineDictionaryEngine(),
            geminiAiService = GeminiAiService(context),
            onLearnWord = {}
        )
        val committed = StringBuilder()
        var composing = ""
        kb.attachInputBridge(object : InputBridge {
            override fun commitText(text: String) {
                composing = ""
                committed.append(text)
            }
            override fun setComposingText(text: String) { composing = text }
            override fun finishComposing() {
                if (composing.isNotEmpty()) {
                    committed.append(composing)
                    composing = ""
                }
            }
            override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
                if (beforeLength > 0 && committed.isNotEmpty()) {
                    committed.delete(
                        (committed.length - beforeLength).coerceAtLeast(0),
                        committed.length
                    )
                }
            }
            override fun performEnter() {}
            override fun moveCursor(delta: Int) {}
            override fun getContextSnapshot() = InputContextSnapshot(committed.toString() + composing, "")
        })

        // 1. Bangla fixed consonant + combining matra stays in composing buffer together
        kb.commitTextDirect("Draft ")
        kb.setLayout(KeyboardLayoutKind.BANGLA_FIXED)
        kb.onKeyTap("ক")
        kb.onKeyTap("া")
        assertEquals("কা", composing)
        assertEquals("কা", kb.state.value.composingWord)

        // 2. Replace full text finishes composing before snapshotting so no orphan prefix remains
        kb.runInlineAiAction("Banglish")
        assertTrue(kb.state.value.canApplyAiPreview)
        kb.replaceFullTextInSandboxOrSelection("Replaced Cleanly")
        assertEquals("Replaced Cleanly", committed.toString())
        assertEquals("", composing)
        assertFalse(kb.state.value.canApplyAiPreview)

        // 3. Blank/error inline AI preview must keep canApplyAiPreview = false
        committed.clear()
        kb.runInlineAiAction("Rewrite")
        assertFalse(kb.state.value.canApplyAiPreview)
        assertTrue(kb.state.value.aiInlinePreview.orEmpty().contains("Type some text first"))
        kb.dismissAiPreview()

        // 4. Swipe completion after active composing inserts a space separator instead of gluing words
        kb.setLayout(KeyboardLayoutKind.ENGLISH_QWERTY)
        kb.onKeyTap("h")
        val tCenter = SwipeGestureDecoder.defaultQwertyCenters.first { it.char == 't' }
        val hCenter = SwipeGestureDecoder.defaultQwertyCenters.first { it.char == 'h' }
        val eCenter = SwipeGestureDecoder.defaultQwertyCenters.first { it.char == 'e' }
        kb.onSwipeCompleted(
            listOf(
                SwipePoint(tCenter.x, tCenter.y),
                SwipePoint(hCenter.x, hCenter.y),
                SwipePoint(eCenter.x, eCenter.y)
            )
        )
        assertTrue("Expected space between flushed prefix and swiped word in '${committed}'", committed.toString().startsWith("h "))

        // 5. Banglish hybrid layout autocorrects common typos
        committed.clear()
        kb.setLayout(KeyboardLayoutKind.BANGLISH_HYBRID)
        "meetng".forEach { kb.onKeyTap(it.toString()) }
        kb.onSpaceTap()
        assertEquals("meeting ", committed.toString())

        scope.cancel()
    }

    @Test
    fun `gate_07_agent_date_regex_bare_slash_commands_and_corrupted_crypto_safety`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val orchestrator = MultiAgentOrchestrator(GeminiAiService(context))
        val offlineGuard = PrivacyGuardConfig(allowCloudAi = false, incognitoMode = false, autoBlockSensitiveData = true)

        // Bare slash command without payload returns structured invalid-args instead of passing raw "/calc" to LLM
        val bareCalc = orchestrator.runTask("/calc", emptyList(), emptyList(), offlineGuard)
        assertEquals("INVALID_ARGS", bareCalc.verifiedBadge)

        // ISO date string must NOT falsely trigger subtraction math tool (2026 - 12 - 18)
        val dateReport = orchestrator.runTask("Schedule review on 2026-12-18", emptyList(), emptyList(), offlineGuard)
        assertTrue(
            "Expected no MathTool trace on ISO date, traces=${dateReport.traces.map { it.agentName }}",
            dateReport.traces.none { it.agentName == "MathTool" }
        )

        // Corrupted or truncated Base64 payload returns safe placeholder without crashing
        assertEquals("[Encrypted payload unavailable]", KeystoreCryptoEngine.decrypt("ENC1:short"))
        assertEquals("[Encrypted payload unavailable]", KeystoreCryptoEngine.decrypt("ENC1:!!!not_base64!!!"))
    }
}
