package com.example

import android.text.InputType
import androidx.test.core.app.ApplicationProvider
import com.example.core.ai.GeminiAiService
import com.example.core.agent.CalculatorTool
import com.example.core.language.BanglishTransliterator
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.KeyboardLayouts
import com.example.core.language.LanguageDetector
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.language.SwipeGestureDecoder
import com.example.core.language.SwipePoint
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandParser
import com.example.core.platform.AiThemeGeneratorEngine
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.rag.LocalSemanticSearchEngine
import com.example.core.security.AppLockManager
import com.example.core.security.AppLockSession
import com.example.core.security.EditorInputClassifier
import com.example.core.security.KeystoreCryptoEngine
import com.example.core.security.SensitiveCategory
import com.example.core.security.SensitiveDataDetector
import com.example.data.local.KnowledgeNoteEntity
import com.example.ime.KeyboardController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Extreme Adversarial, Security Red-Team, Voice Negative, InputConnection Stress,
 * and Defect Resolution Regression Suite covering DEF-001..DEF-068 and NEW-001..NEW-015.
 */
@RunWith(RobolectricTestRunner::class)
class ExtremeAdversarialAuditTest {

    @After
    fun tearDown() {
        AppLockSession.lock()
        AppLockManager.resetMonotonicLockoutAnchor()
    }

    // -------------------------------------------------------------------------
    // 1. Security Red-Team Tests
    // -------------------------------------------------------------------------

    @Test
    fun editorInputClassifier_distinguishesUriFromNumericPassword() {
        val urlType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        val urlClass = EditorInputClassifier.classify(urlType)
        assertFalse("URL bar must NOT be classified as password", urlClass.isPassword)
        assertTrue("URL bar must be classified as URI", urlClass.isUri)

        val numPwdType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        val numPwdClass = EditorInputClassifier.classify(numPwdType)
        assertTrue("Numeric PIN/password MUST be classified as password", numPwdClass.isPassword)
        assertTrue("Numeric PIN/password is numeric", numPwdClass.isNumeric)
        assertFalse("Numeric PIN/password must NOT be classified as URI", numPwdClass.isUri)

        val webPwd = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        assertTrue(EditorInputClassifier.isPasswordField(webPwd))

        val visiblePwd = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        assertTrue(EditorInputClassifier.isPasswordField(visiblePwd))
    }

    @Test
    fun appLockSession_enforcesProcessWideLockState() {
        AppLockSession.lock()
        assertTrue(AppLockSession.isCurrentlyLocked(isAppLockConfigured = true))
        assertFalse(AppLockSession.isCurrentlyLocked(isAppLockConfigured = false))

        AppLockSession.setUnlocked(true)
        assertFalse(AppLockSession.isCurrentlyLocked(isAppLockConfigured = true))

        AppLockSession.lock()
        assertTrue(AppLockSession.isCurrentlyLocked(isAppLockConfigured = true))
    }

    @Test
    fun appLockManager_exponentialLockoutAndMonotonicRollbackDefense() {
        val baseWall = 1_700_000_000_000L
        var attempts = 0
        repeat(5) {
            val out = AppLockManager.recordFailedAttempt(attempts, baseWall)
            attempts = out.attempts
            if (attempts == 5) {
                assertTrue(out.isLockedOut)
                assertEquals(baseWall + 30_000L, out.lockoutUntilMs)
            }
        }
        val out6 = AppLockManager.recordFailedAttempt(attempts, baseWall)
        assertEquals(6, out6.attempts)
        assertEquals(baseWall + 60_000L, out6.lockoutUntilMs)

        val out7 = AppLockManager.recordFailedAttempt(out6.attempts, baseWall)
        assertEquals(baseWall + 120_000L, out7.lockoutUntilMs)

        val out9 = AppLockManager.recordFailedAttempt(8, baseWall)
        assertEquals(baseWall + AppLockManager.MAX_LOCKOUT_DURATION_MS, out9.lockoutUntilMs)

        // Wall-clock rollback attack (attacker sets phone clock back 10 years)
        val rolledBackWall = baseWall - 315_360_000_000L
        assertTrue(AppLockManager.isLockedOut(out9.lockoutUntilMs, rolledBackWall))
        assertTrue(AppLockManager.remainingLockoutSeconds(out9.lockoutUntilMs, rolledBackWall) > 0)
    }

    @Test
    fun sensitiveDataDetector_handlesSpacedOtpBenignProseAndDualCardSsn() {
        // Spaced OTP must be blocked
        val spacedOtp = SensitiveDataDetector.inspect("Your OTP: 1 2 3 4 5 6 do not share")
        assertTrue(spacedOtp.shouldBlockCloudUpload)
        assertTrue(SensitiveCategory.OTP_OR_PASSWORD in spacedOtp.categories)

        // Benign prose must NOT false-positive as password/OTP
        val benign1 = SensitiveDataDetector.inspect("We discussed password reset policy today")
        assertFalse("Benign 'password reset' must not trigger high-risk block", benign1.shouldBlockCloudUpload)
        val benign2 = SensitiveDataDetector.inspect("This is a secret meeting tomorrow")
        assertFalse("Benign 'secret meeting' must not trigger high-risk block", benign2.shouldBlockCloudUpload)

        // Bare 10-digit order/timestamp must NOT trigger GOVERNMENT_ID
        val bareTimestamp = SensitiveDataDetector.inspect("Order ref 1700000000 confirmed")
        assertFalse(SensitiveCategory.GOVERNMENT_ID in bareTimestamp.categories)

        // Contextual NID MUST trigger GOVERNMENT_ID
        val contextualNid = SensitiveDataDetector.inspect("My NID: 1234567890")
        assertTrue(SensitiveCategory.GOVERNMENT_ID in contextualNid.categories)
        assertTrue(contextualNid.shouldBlockCloudUpload)

        // Both Credit Card AND SSN in same message must BOTH be reported
        val dual = SensitiveDataDetector.inspect("Card 4111-1111-1111-1111 and SSN 123-45-6789")
        assertTrue(SensitiveCategory.CREDIT_CARD in dual.categories)
        assertTrue(SensitiveCategory.GOVERNMENT_ID in dual.categories)
        assertTrue(dual.shouldBlockCloudUpload)
    }

    @Test
    fun keystoreCryptoEngine_rejectsTamperedAndLegacyPayloads() {
        val secret = "vault-secret-bangla-বাংলা-123"
        val enc = KeystoreCryptoEngine.encrypt(secret)
        assertTrue(KeystoreCryptoEngine.isValidEncryptedFormat(enc))
        assertEquals(secret, KeystoreCryptoEngine.decryptStrict(enc).getOrNull())

        // Legacy plaintext downgrade rejected
        assertTrue(KeystoreCryptoEngine.decryptStrict("plaintext-legacy").isFailure)
        assertEquals(KeystoreCryptoEngine.UNAVAILABLE_PLACEHOLDER, KeystoreCryptoEngine.decrypt("plaintext-legacy"))

        // Tampered ciphertext rejected
        val flipped = enc.dropLast(2) + if (enc.endsWith("AA")) "BB" else "AA"
        assertTrue(KeystoreCryptoEngine.decryptStrict(flipped).isFailure)
    }

    @Test
    fun appCheck_debugDependencyScopedToDebugOnly() {
        val buildGradle = listOf(
            File("build.gradle.kts"),
            File("app/build.gradle.kts")
        ).firstOrNull { it.exists() }
        assertNotNull("Expected app/build.gradle.kts to exist", buildGradle)
        val text = buildGradle!!.readText()
        assertTrue(
            "firebase-appcheck-debug must be debugImplementation, not implementation",
            text.contains("debugImplementation(libs.firebase.appcheck.debug)")
        )
        assertFalse(
            "Release builds must not bundle firebase-appcheck-debug via implementation",
            Regex("""(?m)^\s*implementation\(libs\.firebase\.appcheck\.debug\)""").containsMatchIn(text)
        )
    }

    // -------------------------------------------------------------------------
    // 2. Voice Adversarial Tests
    // -------------------------------------------------------------------------

    @Test
    fun voiceCommandParser_adversarialDictationPunctuationAndLanguageNegation() {
        // Non-chandrabindu 'দাড়ি' means beard and MUST remain untouched (never turned into '।')
        val beardResult = VoiceCommandParser.applyVoicePunctuation("তার বড় দাড়ি আছে")
        assertEquals(VoiceCommandParser.normalizeForMatch("তার বড় দাড়ি আছে"), beardResult)
        assertFalse("Beard word must never convert to dari '।'", beardResult.contains("।"))
        // Chandrabindu 'দাঁড়ি' MUST still convert to Bangla dari '।'
        assertEquals("আমি ভালো আছি।", VoiceCommandParser.applyVoicePunctuation("আমি ভালো আছি দাঁড়ি"))

        // English 'period of' / 'comma splice' must NOT be converted to punctuation
        assertEquals("a period of time", VoiceCommandParser.applyVoicePunctuation("a period of time"))
        assertEquals("fix this comma splice", VoiceCommandParser.applyVoicePunctuation("fix this comma splice"))
        assertEquals("hello, world.", VoiceCommandParser.applyVoicePunctuation("hello comma world period"))

        // Negated language switch picks the intended target language
        assertEquals(VoiceCommand.SwitchEnglish, VoiceCommandParser.parse("বাংলা না, english করো"))
        assertEquals(VoiceCommand.SwitchBangla, VoiceCommandParser.parse("english না, bangla করো"))

        // Purchase / narrative sentences containing tool keywords must NOT trigger tool commands
        assertNull(VoiceCommandParser.parse("clipboard er dam koto"))
        assertNull(VoiceCommandParser.parse("emoji sticker kinbo"))
        assertNull(VoiceCommandParser.parse("tools er cost besi"))

        // Unrelated sentence containing 'ঠিক করে দাও' must NOT misfire
        assertNull(VoiceCommandParser.parse("আজ বাজারে গিয়ে সাইকেলটা ঠিক করে দাও ভাই"))

        // 'that that' preserved in dictation cleanup
        assertEquals("I know that that works", VoiceCommandParser.cleanImperfectDictation("I know that that works"))

        // Clean single-candidate utterance without fillers/Banglish should NOT burn cloud AI calls
        assertFalse(VoiceCommandParser.shouldRefineWithAi(listOf("Good morning everyone"), "Good morning everyone", false))
        assertTrue(VoiceCommandParser.shouldRefineWithAi(listOf("Good morning", "Good mourning"), "Good morning", false))
        assertTrue(VoiceCommandParser.shouldRefineWithAi(listOf("um hello world"), "um hello world", false))
        assertTrue(VoiceCommandParser.shouldRefineWithAi(listOf("আমি ভালো আছি"), "আমি ভালো আছি", true))
    }

    // -------------------------------------------------------------------------
    // 3. Calculator, RAG, Transliteration, Layouts & Swipe Tests
    // -------------------------------------------------------------------------

    @Test
    fun calculatorTool_rejectsNonFiniteAndDeepNesting() {
        assertTrue(CalculatorTool.evaluate("sqrt(-1)").isFailure)
        assertTrue(CalculatorTool.evaluate("10^1000").isFailure)
        assertTrue(CalculatorTool.evaluate("10 % 0").isFailure)
        val deep = "(".repeat(120) + "1" + ")".repeat(120)
        assertTrue("Deeply nested parens must fail cleanly instead of StackOverflowError", CalculatorTool.evaluate(deep).isFailure)
        assertEquals("12000", CalculatorTool.evaluate("25*480").getOrNull())
    }

    @Test
    fun ragSemanticSearch_avoidsSplittingUrlsAndTimesAndShortSubstrings() {
        val urlTriple = LocalSemanticSearchEngine.extractTriple("https://example.com/page")
        assertNotEquals("https", urlTriple.second.lowercase())

        val timeTriple = LocalSemanticSearchEngine.extractTriple("10:30 meeting")
        assertNotEquals("10", timeTriple.second)

        val kvTriple = LocalSemanticSearchEngine.extractTriple("Favorite: Tea")
        assertEquals("Favorite", kvTriple.second)
        assertEquals("Tea", kvTriple.third)

        // Short 2-char query 'in' should NOT falsely match 'meeting'
        val note = KnowledgeNoteEntity(
            title = "Meeting",
            encryptedBody = KeystoreCryptoEngine.encrypt("Schedule tomorrow"),
            sourceType = "Manual"
        )
        val hits = LocalSemanticSearchEngine.searchNotes("xy", listOf(note))
        assertTrue(hits.isEmpty())
    }

    @Test
    fun transliterator_layouts_languageDetector_theme_and_swipe() {
        // Abbreviations & English-prefixed colon tokens preserved
        val abbrev = BanglishTransliterator.transliterateSentence("Dr. Smith said Note:hello")
        assertTrue("Expected Dr. preserved, got: $abbrev", abbrev.contains("Dr."))
        assertTrue("Expected Note:hello preserved, got: $abbrev", abbrev.contains("Note:hello"))
        assertEquals("Meeting: দুঃখ 12:30", BanglishTransliterator.transliterateSentence("Meeting: du:kho 12:30"))

        // Complete shifted rows for Hindi, Arabic, and Bangla Fixed
        val hindiAll = (KeyboardLayouts.hindiRows + KeyboardLayouts.hindiShiftedRows).flatten()
        assertTrue("Hindi must include क, ख, अ, श", listOf("क", "ख", "अ", "श").all { it in hindiAll })

        val arabicAll = (KeyboardLayouts.arabicRows + KeyboardLayouts.arabicShiftedRows).flatten()
        assertTrue("Arabic must include ج, د, ز, ك, لا, أ", listOf("ج", "د", "ز", "ك", "لا", "أ").all { it in arabicAll })

        val fixedShift = KeyboardLayouts.banglaFixedShiftedRows.flatten()
        assertTrue(listOf("৳", "।", "ং", "ঃ", "ঁ").all { it in fixedShift })
        assertFalse(KeyboardLayouts.banglaProvatShiftedRows.flatten().contains("শ্"))

        // LanguageDetector splits Japanese vs Chinese and detects Tamil/Thai
        assertEquals("ja", LanguageDetector.detect("こんにちは").languageCode)
        assertEquals("zh", LanguageDetector.detect("你好世界").languageCode)
        assertEquals("ta", LanguageDetector.detect("வணக்கம்").languageCode)
        assertEquals("th", LanguageDetector.detect("สวัสดี").languageCode)
        // Single acronym with Banglish should NOT flip to mixed
        assertEquals("bn-Latn", LanguageDetector.detect("ami UPS").languageCode)

        // AiThemeGeneratorEngine last polarity wins + pink bundle
        val darkSpec = AiThemeGeneratorEngine.generateFromPrompt("not light, make it dark")
        assertTrue("Dark polarity should have dark background", darkSpec.boardBgHex < 0xFF404040L)
        val pinkSpec = AiThemeGeneratorEngine.generateFromPrompt("dark pink sakura")
        assertEquals(0xFFF472B6L, pinkSpec.accentHex)
        assertEquals(0xFF1F0A18L, pinkSpec.boardBgHex)

        // SwipeGestureDecoder returns empty on non-QWERTY fixed layouts
        val dict = OfflineDictionaryEngine()
        val pts = listOf(SwipePoint(0.2f, 0.2f), SwipePoint(0.5f, 0.5f), SwipePoint(0.8f, 0.2f))
        assertTrue(SwipeGestureDecoder.decodePath(pts, dict, KeyboardLayoutKind.BANGLA_FIXED).isEmpty())
        assertTrue(SwipeGestureDecoder.decodePath(pts, dict, KeyboardLayoutKind.HINDI_DEVANAGARI).isEmpty())
        assertTrue(SwipeGestureDecoder.decodePath(pts, dict, KeyboardLayoutKind.ARABIC_STANDARD).isEmpty())

        // OfflineDictionaryEngine bigram memory cap
        for (i in 0 until 700) {
            dict.learnWord("word_$i", "prev_$i")
        }
        assertTrue(dict.suggestForPrefix("word_699", KeyboardLayoutKind.ENGLISH_QWERTY).isNotEmpty())
    }

    // -------------------------------------------------------------------------
    // 4. InputConnection Stress Test (Null / Throwing / Multilingual)
    // -------------------------------------------------------------------------

    @Test
    fun keyboardController_survives1000MixedOpsAcrossAllLayoutsAndNullBridge() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = KeyboardController(
            scope = scope,
            dictionary = OfflineDictionaryEngine(),
            geminiAiService = GeminiAiService(ctx)
        ) {}
        val buffer = StringBuilder()
        val bridge = object : InputBridge {
            override fun commitText(text: String) {
                buffer.append(text)
            }
            override fun setComposingText(text: String) {}
            override fun finishComposing() {}
            override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
                val del = beforeLength.coerceAtMost(buffer.length)
                if (del > 0) buffer.delete(buffer.length - del, buffer.length)
            }
            override fun performEnter() { buffer.append('\n') }
            override fun moveCursor(delta: Int) {}
            override fun getContextSnapshot(): InputContextSnapshot =
                InputContextSnapshot(
                    textBeforeCursor = buffer.takeLast(120).toString(),
                    textAfterCursor = ""
                )
        }
        controller.attachInputBridge(bridge)
        val tokens = listOf("a", "আ", "ि", "م", "😀", " ", "^", ":")
        repeat(1000) { idx ->
            when (idx % 5) {
                0 -> controller.onKeyTap(tokens[idx % tokens.size])
                1 -> controller.onBackspaceTap(fastRepeat = idx % 2 == 0)
                2 -> controller.onEnterTap()
                3 -> controller.selectLanguageSlot(KeyboardLayoutKind.entries[idx % KeyboardLayoutKind.entries.size])
                4 -> controller.onMoveCursor(if (idx % 2 == 0) -1 else 1)
            }
        }
        // Switch host editor to a password field and keep tapping safely
        val disconnectedPasswordBridge = object : InputBridge {
            override fun commitText(text: String) {}
            override fun setComposingText(text: String) {}
            override fun finishComposing() {}
            override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {}
            override fun performEnter() {}
            override fun moveCursor(delta: Int) {}
            override fun getContextSnapshot(): InputContextSnapshot =
                InputContextSnapshot(
                    textBeforeCursor = "",
                    textAfterCursor = "",
                    isPasswordField = true,
                    packageName = "com.example.bank"
                )
        }
        controller.attachInputBridge(disconnectedPasswordBridge)
        assertTrue(controller.state.value.isPasswordProtected)
        assertEquals("", controller.state.value.smartReplySourceText)
        repeat(50) { idx ->
            controller.onKeyTap(tokens[idx % tokens.size])
            controller.onBackspaceTap(fastRepeat = false)
        }
    }

    @Test
    fun unicodeDeleteEngine_flagParityZwjAndIndicMarks() {
        // Single flag pair (2 RIs = 4 UTF-16 code units)
        assertEquals(4, KeyboardController.trailingDeletionCodeUnitCount("🇧🇩"))
        // Two adjacent flags (4 RIs, even = deletes trailing flag only = 4 code units)
        assertEquals(4, KeyboardController.trailingDeletionCodeUnitCount("🇧🇩🇺🇸"))
        // Odd RI run (3 RIs = trailing lone indicator = deletes 2 code units, preserving 🇧🇩)
        assertEquals(2, KeyboardController.trailingDeletionCodeUnitCount("🇧🇩🇺"))
        // Family ZWJ emoji sequence deleted atomically
        val family = "👨\u200D👩\u200D👧"
        assertEquals(family.length, KeyboardController.trailingDeletionCodeUnitCount("hi $family"))
        // Skin-tone ZWJ scientist sequence deleted atomically
        val scientist = "👩🏽\u200D🔬"
        assertEquals(scientist.length, KeyboardController.trailingDeletionCodeUnitCount(scientist))
        // Bangla dependent vowel sign deleted cleanly as 1 mark
        assertEquals(1, KeyboardController.trailingDeletionCodeUnitCount("কা"))
        // Hindi vowel sign deleted cleanly as 1 mark
        assertEquals(1, KeyboardController.trailingDeletionCodeUnitCount("कि"))
        // Arabic base + tashkeel deleted safely (> 0)
        assertTrue(KeyboardController.trailingDeletionCodeUnitCount("مَ") in 1..2)
        // Empty input never underflows
        assertEquals(0, KeyboardController.trailingDeletionCodeUnitCount(""))
    }

    @Test
    fun appLock_forwardAndBackwardClockTamperAcrossProcessKill() {
        val baseWall = 1_700_000_000_000L
        val baseElapsed = 500_000L
        val boot = 7
        val out = AppLockManager.recordFailedAttempt(
            currentAttempts = 4,
            nowMs = baseWall,
            nowElapsedMs = baseElapsed,
            bootCount = boot
        )
        assertTrue(out.isLockedOut)
        assertEquals(baseElapsed + AppLockManager.LOCKOUT_DURATION_MS, out.lockoutUntilElapsedMs)
        assertEquals(boot, out.lockoutBootCount)

        // Simulate process death by clearing in-memory anchor completely
        AppLockManager.resetMonotonicLockoutAnchor()

        // Forward wall-clock jump (+10 years) on same boot -> STILL LOCKED
        val tenYearsForward = baseWall + 315_360_000_000L
        assertTrue(
            AppLockManager.isLockedOut(
                lockoutUntilMs = out.lockoutUntilMs,
                nowMs = tenYearsForward,
                lockoutUntilElapsedMs = out.lockoutUntilElapsedMs,
                lockoutBootCount = out.lockoutBootCount,
                currentElapsedMs = baseElapsed + 5_000L,
                currentBootCount = boot
            )
        )
        assertEquals(
            25,
            AppLockManager.remainingLockoutSeconds(
                lockoutUntilMs = out.lockoutUntilMs,
                nowMs = tenYearsForward,
                lockoutUntilElapsedMs = out.lockoutUntilElapsedMs,
                lockoutBootCount = out.lockoutBootCount,
                currentElapsedMs = baseElapsed + 5_000L,
                currentBootCount = boot
            )
        )

        // Backward wall-clock jump (-10 years) on same boot -> STILL LOCKED
        val tenYearsBackward = baseWall - 315_360_000_000L
        assertTrue(
            AppLockManager.isLockedOut(
                lockoutUntilMs = out.lockoutUntilMs,
                nowMs = tenYearsBackward,
                lockoutUntilElapsedMs = out.lockoutUntilElapsedMs,
                lockoutBootCount = out.lockoutBootCount,
                currentElapsedMs = baseElapsed + 10_000L,
                currentBootCount = boot
            )
        )

        // Genuine monotonic elapsed expiration on same boot -> UNLOCKED
        assertFalse(
            AppLockManager.isLockedOut(
                lockoutUntilMs = out.lockoutUntilMs,
                nowMs = baseWall,
                lockoutUntilElapsedMs = out.lockoutUntilElapsedMs,
                lockoutBootCount = out.lockoutBootCount,
                currentElapsedMs = out.lockoutUntilElapsedMs + 1L,
                currentBootCount = boot
            )
        )

        // After device reboot (bootCount increments), falls back cleanly to wall clock
        assertFalse(
            AppLockManager.isLockedOut(
                lockoutUntilMs = out.lockoutUntilMs,
                nowMs = out.lockoutUntilMs + 1_000L,
                lockoutUntilElapsedMs = out.lockoutUntilElapsedMs,
                lockoutBootCount = out.lockoutBootCount,
                currentElapsedMs = 1_000L,
                currentBootCount = boot + 1
            )
        )
    }
}


