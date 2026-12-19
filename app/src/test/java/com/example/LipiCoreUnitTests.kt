package com.example

import com.example.core.agent.CalculatorTool
import com.example.core.ai.AiModelRouter
import com.example.core.ai.AiTaskKind
import com.example.core.ai.ModelRoute
import com.example.core.language.BanglishTransliterator
import com.example.core.language.HandwritingRecognizer
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.LanguageDetector
import com.example.core.language.LanguageRegistry
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.language.SwipeGestureDecoder
import com.example.core.language.SwipePoint
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandParser
import com.example.core.rag.LocalSemanticSearchEngine
import com.example.core.security.KeystoreCryptoEngine
import com.example.core.security.SensitiveCategory
import com.example.core.security.SensitiveDataDetector
import com.example.data.local.KnowledgeNoteEntity
import com.example.data.local.MemoryFactEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LipiCoreUnitTests {

    @Test
    fun `language registry has over 200 world and regional languages`() {
        assertTrue(
            "Expected >= 200 languages, found ${LanguageRegistry.allLanguages.size}",
            LanguageRegistry.allLanguages.size >= 200
        )
        val banglaHits = LanguageRegistry.search("Bangla")
        assertTrue(banglaHits.any { it.code == "bn" })
        assertTrue(LanguageRegistry.search("Sylheti").any { it.code == "syl" })
    }

    @Test
    fun `banglish transliteration converts words mixed sentences and reverses`() {
        assertEquals("আমি", BanglishTransliterator.transliterateWord("ami"))
        assertEquals("বাংলা", BanglishTransliterator.transliterateWord("bangla"))
        assertEquals("ধন্যবাদ", BanglishTransliterator.transliterateWord("dhonnobad"))

        val mixed = BanglishTransliterator.transliterateSentence("ami office e jabo", preserveEnglishWords = true)
        assertTrue("Expected office preserved in '$mixed'", mixed.contains("office"))
        assertTrue("Expected আমি in '$mixed'", mixed.contains("আমি"))

        val backToBanglish = BanglishTransliterator.toBanglish("আমি বাংলা")
        assertTrue(backToBanglish.contains("ami"))
    }

    @Test
    fun `language detector identifies bangla english banglish and mixed`() {
        assertEquals("bn", LanguageDetector.detect("আমি ভালো আছি").languageCode)
        assertEquals("en", LanguageDetector.detect("Meeting starts at ten").languageCode)
        assertEquals("bn-Latn", LanguageDetector.detect("ami kemon achho").languageCode)
        assertTrue(LanguageDetector.detect("আমি আজকে office যাব").isMixedLanguage)
        assertTrue(LanguageDetector.detect("ajke office e meeting achhe").isMixedLanguage)
    }

    @Test
    fun `dictionary engine supports prefix autocorrect next word and shortcuts`() {
        val dict = OfflineDictionaryEngine()
        dict.setPersonalWords(listOf("LipiAI" to 999), listOf(";tyb" to "ধন্যবাদ জানাই"))

        assertEquals("ধন্যবাদ জানাই", dict.resolveShortcut(";tyb"))
        assertTrue(dict.suggestForPrefix("Lip", KeyboardLayoutKind.ENGLISH_QWERTY).contains("LipiAI"))
        assertEquals("meeting", dict.autocorrectWord("meetng", KeyboardLayoutKind.ENGLISH_QWERTY))
        assertTrue(dict.predictNextWords("good", KeyboardLayoutKind.ENGLISH_QWERTY).contains("morning"))
    }

    @Test
    fun `swipe decoder and handwriting recognizer produce valid candidates`() {
        val dict = OfflineDictionaryEngine()
        // Trace across t -> h -> e positions in QWERTY
        val tCenter = SwipeGestureDecoder.defaultQwertyCenters.first { it.char == 't' }
        val hCenter = SwipeGestureDecoder.defaultQwertyCenters.first { it.char == 'h' }
        val eCenter = SwipeGestureDecoder.defaultQwertyCenters.first { it.char == 'e' }
        val swipePts = listOf(
            SwipePoint(tCenter.x, tCenter.y),
            SwipePoint(hCenter.x, hCenter.y),
            SwipePoint(eCenter.x, eCenter.y)
        )
        val decoded = SwipeGestureDecoder.decodePath(swipePts, dict, KeyboardLayoutKind.ENGLISH_QWERTY)
        assertTrue("Expected 'the' in $decoded", decoded.contains("the"))

        // Vertical stroke handwriting
        val vertical = listOf(listOf(SwipePoint(50f, 10f), SwipePoint(50f, 60f), SwipePoint(50f, 120f)))
        assertTrue(HandwritingRecognizer.recognizeStrokes(vertical).contains("I"))
    }

    @Test
    fun `sensitive data detector catches luhn cards tokens otp and masks pii`() {
        val cardRes = SensitiveDataDetector.inspect("Pay with 4111 1111 1111 1111 now")
        assertTrue(cardRes.hasSensitiveData)
        assertTrue(cardRes.shouldBlockCloudUpload)
        assertTrue(cardRes.categories.contains(SensitiveCategory.CREDIT_CARD))
        assertFalse(cardRes.maskedText.contains("4111 1111 1111 1111"))

        val keyRes = SensitiveDataDetector.inspect("My key is sk-abcdef1234567890xyz")
        assertTrue(keyRes.shouldBlockCloudUpload)
        assertTrue(keyRes.maskedText.contains("[REDACTED_SECRET]"))

        val otpRes = SensitiveDataDetector.inspect("OTP: 492810")
        assertTrue(otpRes.shouldBlockCloudUpload)
    }

    @Test
    fun `aes 256 gcm crypto round trip preserves utf8 bangla and english`() {
        val secret = "Secret note: আমার অফিসের পাসকোড নয়, শুধু নোট।"
        val encrypted = KeystoreCryptoEngine.encrypt(secret)
        assertNotEquals(secret, encrypted)
        assertTrue(encrypted.startsWith("ENC1:"))
        assertEquals(secret, KeystoreCryptoEngine.decrypt(encrypted))
    }

    @Test
    fun `ai model router enforces privacy offline and task complexity rules`() {
        val incognito = AiModelRouter.route(AiTaskKind.LONG_FORM_WRITER, isOnline = true, allowCloudAi = true, incognitoMode = true)
        assertEquals(ModelRoute.ON_DEVICE_FAST, incognito.route)

        val offline = AiModelRouter.route(AiTaskKind.AGENT_WORKFLOW, isOnline = false, allowCloudAi = true, incognitoMode = false)
        assertEquals(ModelRoute.ON_DEVICE_FAST, offline.route)

        val quick = AiModelRouter.route(AiTaskKind.QUICK_GRAMMAR_FIX, isOnline = true, allowCloudAi = true, incognitoMode = false)
        assertEquals(ModelRoute.GEMINI_FLASH_LITE, quick.route)

        val deep = AiModelRouter.route(AiTaskKind.MULTIMODAL_VISION_OCR, isOnline = true, allowCloudAi = true, incognitoMode = false)
        assertEquals(ModelRoute.GEMINI_HYDROGEN, deep.route)

        val img = AiModelRouter.route(AiTaskKind.IMAGE_GENERATION, isOnline = true, allowCloudAi = true, incognitoMode = false)
        assertEquals(ModelRoute.GEMINI_NANO_BANANA, img.route)
    }

    @Test
    fun `calculator tool and voice command parser handle expressions and errors`() {
        assertEquals("20", CalculatorTool.evaluate("(2 + 3) * 4").getOrNull())
        assertEquals("12", CalculatorTool.evaluate("sqrt(144)").getOrNull())
        assertTrue(CalculatorTool.evaluate("10 / 0").isFailure)

        assertTrue(VoiceCommandParser.parse("switch to bangla") is VoiceCommand.SwitchBangla)
        val calcCmd = VoiceCommandParser.parse("calculate 25 * 4") as? VoiceCommand.Calculate
        assertEquals("25 * 4", calcCmd?.expression)
    }

    @Test
    fun `rag semantic search and 2-hop knowledge graph retrieve relevant context`() {
        val notes = listOf(
            KnowledgeNoteEntity(id = 1, title = "Project Alpha", encryptedBody = KeystoreCryptoEngine.encrypt("Meeting every Monday at 10 AM in Dhaka."), tagsCsv = "work"),
            KnowledgeNoteEntity(id = 2, title = "Grocery", encryptedBody = KeystoreCryptoEngine.encrypt("Buy rice, tea, and mangoes."), tagsCsv = "home")
        )
        val hits = LocalSemanticSearchEngine.searchNotes("Dhaka Monday meeting", notes)
        assertEquals("Project Alpha", hits.firstOrNull()?.title)

        val facts = listOf(
            MemoryFactEntity(id = 1, category = "Work", subject = "Sanjoy", predicate = "works_at", objectValue = "Dhaka Lab", userApproved = true),
            MemoryFactEntity(id = 2, category = "Work", subject = "Dhaka Lab", predicate = "focuses_on", objectValue = "AI Keyboards", userApproved = true),
            MemoryFactEntity(id = 3, category = "Private", subject = "Sanjoy", predicate = "prefers", objectValue = "Hidden", userApproved = false)
        )
        val kg = LocalSemanticSearchEngine.queryKnowledgeGraph("Sanjoy", facts)
        assertTrue(kg.any { it.objectValue == "Dhaka Lab" })
        assertTrue("Expected 2-hop expansion to Dhaka Lab -> AI Keyboards", kg.any { it.objectValue == "AI Keyboards" })
        assertFalse("Unapproved memory must never leak", kg.any { it.objectValue == "Hidden" })
    }

    @Test
    fun `performance benchmark dictionary and banglish latency stay ultra fast`() {
        val dict = OfflineDictionaryEngine()
        val startNs = System.nanoTime()
        repeat(500) {
            dict.suggestForPrefix("me", KeyboardLayoutKind.ENGLISH_QWERTY)
            BanglishTransliterator.transliterateWord("bangladesh")
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue("1000 offline ops took ${elapsedMs}ms (expected < 500ms)", elapsedMs < 500L)
    }
}
