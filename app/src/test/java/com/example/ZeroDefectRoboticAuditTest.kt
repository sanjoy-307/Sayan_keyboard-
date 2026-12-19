package com.example

import android.content.Context
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import com.example.core.agent.CalculatorTool
import com.example.core.ai.GeminiAiService
import com.example.core.language.BanglishTransliterator
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.LanguageDetector
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.language.SwipeGestureDecoder
import com.example.core.language.SwipePoint
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandParser
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.security.KeystoreCryptoEngine
import com.example.core.security.PrivacyAuditLog
import com.example.core.security.SensitiveDataDetector
import com.example.core.universalvoice.ConversationDirection
import com.example.core.universalvoice.MovieOutputMode
import com.example.core.universalvoice.TranslationRetention
import com.example.core.universalvoice.UniversalVoiceEngine
import com.example.core.universalvoice.UniversalVoiceLanguages
import com.example.core.universalvoice.UniversalVoiceMode
import com.example.core.universalvoice.UniversalVoiceScenario
import com.example.core.universalvoice.UniversalVoiceStatus
import com.example.core.universalvoice.VoiceProfile
import com.example.data.local.KeyboardPreferences
import com.example.ime.KeyboardController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ZeroDefectRoboticAuditTest {

    private class ChaosInputBridge(
        var text: String = "",
        var composing: String = "",
        var cursor: Int = 0,
        var isPassword: Boolean = false,
        var pkg: String = "com.example.host",
        var allSelected: Boolean = false
    ) : InputBridge {
        private fun applyComposingCommit(value: String) {
            val safe = cursor.coerceIn(0, text.length)
            if (allSelected) {
                text = value
                cursor = value.length
                allSelected = false
            } else {
                text = text.substring(0, safe) + value + text.substring(safe)
                cursor = safe + value.length
            }
            composing = ""
        }

        override fun commitText(text: String) {
            applyComposingCommit(text)
        }

        override fun setComposingText(text: String) {
            composing = text
        }

        override fun finishComposing() {
            if (composing.isNotEmpty()) {
                applyComposingCommit(composing)
            }
        }

        override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
            if (allSelected) {
                text = ""
                cursor = 0
                allSelected = false
                return
            }
            val safe = cursor.coerceIn(0, text.length)
            val b = beforeLength.coerceIn(0, safe)
            val a = afterLength.coerceIn(0, text.length - safe)
            text = text.substring(0, safe - b) + text.substring(safe + a)
            cursor = safe - b
        }

        override fun performEnter() {
            commitText("\n")
        }

        override fun moveCursor(delta: Int) {
            allSelected = false
            cursor = (cursor + delta).coerceIn(0, text.length)
        }

        override fun selectAllText(): Boolean {
            allSelected = text.isNotEmpty()
            return allSelected
        }

        override fun getContextSnapshot(): InputContextSnapshot {
            val safe = cursor.coerceIn(0, text.length)
            return InputContextSnapshot(
                textBeforeCursor = text.substring(0, safe) + composing,
                textAfterCursor = text.substring(safe),
                isPasswordField = isPassword,
                packageName = pkg
            )
        }
    }

    private fun hasLoneSurrogate(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= s.length || !Character.isLowSurrogate(s[i + 1])) return true
                i += 2
            } else if (Character.isLowSurrogate(c)) {
                return true
            } else {
                i++
            }
        }
        return false
    }

    @Test
    fun `zd_01_typing_unicode_bangla_banglish_500x_robotic`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val controller = KeyboardController(scope, OfflineDictionaryEngine(), GeminiAiService(ctx)) {}
            val bridge = ChaosInputBridge()
            controller.attachInputBridge(bridge)

            // 500x English fast commit/backspace loop
            repeat(500) { i ->
                val word = if (i % 2 == 0) "hello" else "world"
                word.forEach { controller.onKeyTap(it.toString()) }
                controller.onSpaceTap()
                if (i % 5 == 0) controller.onBackspaceWord()
            }
            assertFalse("No lone surrogate after 500x EN typing", hasLoneSurrogate(bridge.text))
            assertTrue(bridge.text.isNotEmpty())

            // Bangla complex conjuncts, kar, fola, hasanta, reph
            bridge.text = ""
            bridge.cursor = 0
            val banglaSamples = listOf(
                "স্বাধীনতা", "ব্রাহ্মণবাড়িয়া", "ক্ষমা", "বিজ্ঞপ্তি", "র‍্যাব",
                "কৃষ্ণচূড়া", "বৈজ্ঞানিক", "অন্তর্জালে", "শুভেচ্ছা", "ধন্যবাদ"
            )
            repeat(50) { idx ->
                val s = banglaSamples[idx % banglaSamples.size]
                controller.commitTextDirect("$s ")
                assertFalse("Broken Unicode on Bangla sample $s", hasLoneSurrogate(bridge.text))
                assertTrue(bridge.text.contains(s))
            }

            // Banglish preserving English technical tokens, units, URLs, emails, decimals
            val techInput = "amar data center UPS AVR transformer 11kV 400V 2500kVA 32kW 0.97 PF https://example.com test@example.com 192.168.1.1"
            val transliterated = BanglishTransliterator.transliterateSentence(techInput)
            listOf("UPS", "AVR", "11kV", "400V", "2500kVA", "32kW", "0.97", "https://example.com", "test@example.com", "192.168.1.1")
                .forEach { token ->
                    assertTrue("Protected token damaged: $token -> $transliterated", transliterated.contains(token))
                }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `zd_02_emoji_grapheme_and_malformed_zwj_fuzz_250x`() {
        val validEmojis = listOf(
            "😀", "👍🏽", "👨‍👩‍👧", "👩🏽‍🔬", "👩‍⚕️", "🇧🇩", "🇺🇸", "🇮🇳", "1️⃣", "#️⃣", "❤️", "✨"
        )
        for (e in validEmojis) {
            val count = KeyboardController.trailingDeletionCodeUnitCount("ab$e")
            val after = ("ab$e").dropLast(count)
            assertEquals("Emoji '$e' must delete cleanly in one backspace", "ab", after)
            assertFalse("No lone surrogate after deleting '$e'", hasLoneSurrogate(after))
        }

        // Combined repeated emoji + Bangla + English deletion drain
        val mixed = "বাংলা 😀👍🏽🇧🇩👨‍👩‍👧1️⃣ ok"
        var cur = mixed
        var steps = 0
        while (cur.isNotEmpty() && steps < 100) {
            val drop = KeyboardController.trailingDeletionCodeUnitCount(cur)
            assertTrue("Drop count must be positive for '$cur'", drop > 0 && drop <= cur.length)
            cur = cur.dropLast(drop)
            assertFalse("Never leave lone surrogate while draining: '$cur'", hasLoneSurrogate(cur))
            steps++
        }
        assertEquals("", cur)

        // 250x randomized malformed ZWJ / variation selector fuzz
        val rng = Random(42)
        val atoms = listOf("a", "ক", "\u09BE", "\u09CD", "\u200D", "\uFE0F", "😀", "🇧", "🇩", "🏽", "\u20E3")
        repeat(250) {
            val sb = StringBuilder()
            repeat(rng.nextInt(1, 20)) { sb.append(atoms[rng.nextInt(atoms.size)]) }
            var fuzz = sb.toString()
            var guard = 0
            while (fuzz.isNotEmpty() && guard < 100) {
                val drop = KeyboardController.trailingDeletionCodeUnitCount(fuzz)
                assertTrue("Fuzz drop out of bounds: $drop len=${fuzz.length}", drop in 1..fuzz.length)
                fuzz = fuzz.dropLast(drop)
                guard++
            }
            assertEquals("", fuzz)
        }
    }

    @Test
    fun `zd_03_autocorrect_undo_and_stale_swap_guard_100x`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val controller = KeyboardController(scope, OfflineDictionaryEngine(), GeminiAiService(ctx)) {}
            val bridge = ChaosInputBridge()
            controller.attachInputBridge(bridge)

            // 100x cycle: typo -> autocorrect -> backspace undo -> re-space autocorrect
            repeat(100) {
                bridge.text = ""
                bridge.cursor = 0
                "teh".forEach { controller.onKeyTap(it.toString()) }
                controller.onSpaceTap()
                assertEquals("the ", bridge.text)
                controller.onBackspaceTap()
                assertEquals("teh", bridge.text)
            }

            // Stale swap guard: after autocorrect + commitTextDirect("the "), Backspace must NOT rewrite pasted text to "teh"
            bridge.text = ""
            bridge.cursor = 0
            "teh".forEach { controller.onKeyTap(it.toString()) }
            controller.onSpaceTap()
            assertEquals("the ", bridge.text)
            controller.commitTextDirect("the ")
            controller.onBackspaceTap()
            assertEquals("the the", bridge.text)

            // Same guard for onSuggestionTap("the")
            bridge.text = ""
            bridge.cursor = 0
            "teh".forEach { controller.onKeyTap(it.toString()) }
            controller.onSpaceTap()
            controller.onSuggestionTap("the")
            controller.onBackspaceTap()
            assertEquals("the the", bridge.text)

            // Protected tokens never corrupted by autocorrect
            val dict = OfflineDictionaryEngine()
            listOf("https://google.com", "user@mail.com", "11kV", "2500kVA", "0.97", "foo_bar()", "/etc/hosts")
                .forEach { tok ->
                    assertEquals(tok, dict.autocorrectWord(tok, KeyboardLayoutKind.ENGLISH_QWERTY))
                }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `zd_04_universal_voice_state_machine_and_banking_call_guards_100x`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val originalMode = audioManager.mode
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val speechTts = SpeechAndTtsManager(ctx)
        val engine = UniversalVoiceEngine(scope, GeminiAiService(ctx), speechTts)

        try {
            // 100x state transitions + scenarios + profiles + movie modes + retention
            repeat(100) { i ->
                engine.markReady(hasMicPermission = true)
                assertEquals(UniversalVoiceStatus.READY, engine.state.value.status)

                engine.setMode(if (i % 2 == 0) UniversalVoiceMode.AUTO else UniversalVoiceMode.MANUAL)
                val scenario = UniversalVoiceScenario.entries[i % UniversalVoiceScenario.entries.size]
                engine.selectScenario(scenario, hasMicPermission = true)
                assertEquals(scenario, engine.state.value.scenario)

                engine.setDirection(
                    if (i % 2 == 0) ConversationDirection.USER_TO_OTHER else ConversationDirection.OTHER_TO_USER
                )
                engine.rotateNextSpeaker()
                assertTrue(engine.state.value.activeSpeakerLabel.startsWith("Speaker "))

                engine.syncPreferences(
                    KeyboardPreferences(
                        allowCloudAi = false,
                        uvVoiceProfile = VoiceProfile.entries[i % VoiceProfile.entries.size],
                        uvVoiceSpeed = listOf(0.8f, 1.0f, 1.2f, 1.5f)[i % 4],
                        uvMovieOutputMode = MovieOutputMode.entries[i % MovieOutputMode.entries.size],
                        uvHistoryRetention = TranslationRetention.DELETE_AFTER_SESSION
                    )
                )

                engine.stopSession(generateSummaryIfMeeting = false)
                assertEquals(UniversalVoiceStatus.READY, engine.state.value.status)
                assertFalse(engine.state.value.isMicActive)

                engine.turnOffCompletely()
                assertEquals(UniversalVoiceStatus.OFF, engine.state.value.status)
            }

            // Banking app blocked inside beginExplicitListening
            assertFalse(engine.beginExplicitListening(hostPackageName = "com.bkash.customerapp", hasMicPermission = true))
            assertTrue(engine.state.value.errorMessage.orEmpty().contains("banking", ignoreCase = true))

            // Active call blocked
            audioManager.mode = AudioManager.MODE_IN_CALL
            assertFalse(engine.beginExplicitListening(hasMicPermission = true))
            assertTrue(engine.state.value.errorMessage.orEmpty().contains("Direct Call Translation Unavailable"))
            audioManager.mode = originalMode

            // stopSession(errorReason = ...) surfaces exact error reason
            engine.stopSession(generateSummaryIfMeeting = false, errorReason = "Speech network error.")
            assertEquals("Speech network error.", engine.state.value.errorMessage)
            assertEquals(UniversalVoiceStatus.READY, engine.state.value.status)

            // deleteSessionHistory clears everything cleanly
            engine.deleteSessionHistory(null)
            assertTrue(engine.state.value.savedSessionHistory.isEmpty())
            assertTrue(engine.state.value.segments.isEmpty())
            assertFalse(engine.state.value.isGeneratingSummary)
        } finally {
            audioManager.mode = originalMode
            engine.release()
            speechTts.release()
            scope.cancel()
        }
    }

    @Test
    fun `zd_05_voice_nlu_multilingual_variants_and_fuzz_300x`() {
        // Natural intent variants for calculator
        listOf(
            "calculator খুলো",
            "calculator open করো",
            "calculatorটা খুলে দাও",
            "open calculator",
            "একটা calculator চালু কর",
            "ক্যালকুলেটর খোলো"
        ).forEach { phrase ->
            val parsed = VoiceCommandParser.parse(phrase)
            assertEquals("Failed calculator intent for: $phrase", VoiceCommand.OpenCalculator, parsed)
        }

        // Bangla digit calculation
        val calcCmd = VoiceCommandParser.parse("হিসাব করো ২৫ * ৪") as? VoiceCommand.Calculate
        assertEquals("25 * 4", calcCmd?.expression)

        // Stop variants
        listOf("stop", "stop listening", "থামো", "mic bondho koro", "মাইক বন্ধ করো").forEach { phrase ->
            assertEquals("Failed stop intent for: $phrase", VoiceCommand.StopListening, VoiceCommandParser.parse(phrase))
        }

        // Punctuation normalization
        assertEquals("hello, world.", VoiceCommandParser.applyVoicePunctuation("hello comma world period"))
        assertTrue(VoiceCommandParser.applyVoicePunctuation("আমি আছি দাঁড়ি").contains("।"))

        // 300x randomized fuzz against parser and punctuation
        val rng = Random(99)
        val tokens = listOf(
            "hey sayan", "please", "bangla", "english", "translate to", "খোলো", "বন্ধ",
            "calculator", "হিসাব", "২৫", "৪২", "কমা", "দাঁড়ি", "😀", "مرحبا", "नमस्ते",
            "///", "@#$", "", "   ", "rewrite formal", "search vault"
        )
        repeat(300) {
            val phrase = (0 until rng.nextInt(0, 8)).joinToString(" ") { tokens[rng.nextInt(tokens.size)] }
            VoiceCommandParser.parse(phrase)
            VoiceCommandParser.applyVoicePunctuation(phrase)
        }
    }

    @Test
    fun `zd_06_cursor_selection_ai_apply_and_host_epoch_chaos_200x`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val controller = KeyboardController(scope, OfflineDictionaryEngine(), GeminiAiService(ctx)) {}
            val rng = Random(7)

            repeat(200) { i ->
                val hostA = ChaosInputBridge(text = "draftA_$i", cursor = 7 + i.toString().length, pkg = "com.whatsapp")
                controller.attachInputBridge(hostA)
                val epochA = controller.currentHostAttachEpoch()

                // Simulate AI or UV starting on host A
                controller.runInlineAiAction("Banglish")

                // Chaos action: move cursor / switch host / password field
                val hostB = ChaosInputBridge(text = "secretB_$i", cursor = 8, isPassword = (i % 3 == 0), pkg = "com.bank.app")
                if (i % 2 == 0) {
                    // Switch to host B before Apply / Translate insert
                    controller.attachInputBridge(hostB)
                    controller.replaceFullTextInSandboxOrSelection("STALE_AI_$i")
                    assertEquals("Host B must NEVER receive stale AI output", "secretB_$i", hostB.text)

                    val inserted = controller.insertTranslatedIfHostUnchanged("STALE_UV_$i", epochA)
                    assertFalse("Host B must reject stale UV insert", inserted)
                    assertEquals("secretB_$i", hostB.text)
                } else {
                    // Same host A, but draft edited
                    hostA.text = "user_edited_$i"
                    hostA.cursor = hostA.text.length
                    controller.replaceFullTextInSandboxOrSelection("STALE_DRIFT_$i")
                    assertEquals("Edited draft must block stale AI apply", "user_edited_$i", hostA.text)
                }

                // Random cursor + backspace chaos
                controller.onMoveCursor(rng.nextInt(-5, 5))
                if (rng.nextBoolean()) controller.onBackspaceTap()
                if (rng.nextBoolean()) controller.onSelectAll()
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `zd_07_crypto_sensitive_masking_and_fuzz_250x`() {
        val samples = listOf(
            "Hello Sayan Keyboard!",
            "বাংলাদেশের রাজধানী ঢাকা 🇧🇩",
            "مرحبا كيف حالك",
            "A".repeat(2048),
            "123!@#\n\t\r"
        )
        repeat(50) { r ->
            val src = samples[r % samples.size]
            val enc = KeystoreCryptoEngine.encrypt(src)
            assertNotEquals(src, enc)
            assertEquals(src, KeystoreCryptoEngine.decrypt(enc))
        }

        // Corrupted Base64 / truncated payloads must fail safely
        listOf("ENC1:", "ENC1:!!!", "ENC1:AAAA", "ENC1:YWJj", "").forEach { bad ->
            val dec = KeystoreCryptoEngine.decrypt(bad)
            assertTrue(dec.isEmpty() || dec == "[Encrypted payload unavailable]")
        }

        // Sensitive data masking across English & Bengali
        val secrets = listOf(
            "My OTP is 482910",
            "আমার ওটিপি কোড 482910",
            "পিন ৯৮৭৬",
            "পাসওয়ার্ড: SecretPass99",
            "Email: test.user@example.com",
            "Phone: +8801712345678",
            "Key: sk-1234567890abcdefghijklmnop"
        )
        for (s in secrets) {
            val res = SensitiveDataDetector.inspect(s)
            assertTrue("Should flag sensitive input: $s", res.hasSensitiveData)
            assertNotEquals("Should mask sensitive input: $s", s, res.maskedText)
        }

        // Ensure no raw OTP leaked to audit log
        assertTrue(PrivacyAuditLog.entries.value.none { it.detail.contains("482910") || it.detail.contains("SecretPass99") })
    }

    @Test
    fun `zd_08_calc_and_unicode_fuzz_300x`() {
        val exprs = listOf(
            "2+2", "100*5%", "2500/0", "((1+2)", "sqrt(-1)", "10^3", "sin(30)", "", "   ", "1e999*2",
            "0.97 * 2500", "-42 + 12"
        )
        repeat(300) { i ->
            CalculatorTool.evaluate(exprs[i % exprs.size])
        }

        val rng = Random(2026)
        val pool = listOf("ami", "bangla", "বাংলা", "স্বাধীন", "hello", "مرحبا", "नमस्ते", "こんにちは", "你好", "안녕", "Привет", "😀", "11kV", "0.97")
        val dict = OfflineDictionaryEngine()
        repeat(300) {
            val s = (0 until rng.nextInt(1, 7)).joinToString(" ") { pool[rng.nextInt(pool.size)] }
            LanguageDetector.detect(s)
            UniversalVoiceLanguages.resolveDetectedLanguage(s)
            BanglishTransliterator.transliterateSentence(s)
            BanglishTransliterator.toBanglish(s)
            dict.suggestForPrefix(s.take(4), KeyboardLayoutKind.ENGLISH_QWERTY, 3)
            val pts = (0 until 5).map { idx -> SwipePoint(idx * 25f, rng.nextFloat() * 100f) }
            SwipeGestureDecoder.decodePath(pts, dict, KeyboardLayoutKind.ENGLISH_QWERTY)
        }
    }
}
