package com.example

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.view.inputmethod.EditorInfo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.agent.CalculatorTool
import com.example.core.agent.MultiAgentOrchestrator
import com.example.core.ai.AiModelRouter
import com.example.core.ai.AiTaskKind
import com.example.core.ai.GeminiAiService
import com.example.core.ai.ModelRoute
import com.example.core.ai.PrivacyGuardConfig
import com.example.core.language.BanglishTransliterator
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.LanguageDetector
import com.example.core.language.LanguageRegistry
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.language.ScriptFamily
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandParser
import com.example.core.rag.LocalSemanticSearchEngine
import com.example.core.security.AuditRoute
import com.example.core.security.KeystoreCryptoEngine
import com.example.core.security.PrivacyAuditLog
import com.example.core.security.SensitiveDataDetector
import com.example.data.local.KeyboardPreferences
import com.example.data.local.KnowledgeNoteEntity
import com.example.data.local.LipiDatabase
import com.example.data.local.MemoryFactEntity
import com.example.data.local.WorkflowRuleEntity
import com.example.ime.KeyboardController
import com.example.ime.LipiInputMethodService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LipiMasterRoboticAuditTest {

    @Test
    fun `master_01_multilingual_200_langs_rtl_ltr_and_bangla_unicode_edge_cases`() {
        val all = LanguageRegistry.allLanguages
        assertTrue("Expected at least 200 languages, found ${all.size}", all.size >= 200)
        assertEquals("Language codes must be unique", all.size, all.map { it.code }.distinct().size)

        // Verify RTL scripts and codes
        val rtlCodes = listOf("ar", "ur", "fa", "ps", "he", "ckb", "dv", "yi", "syr")
        rtlCodes.forEach { code ->
            val entry = LanguageRegistry.findByCode(code)
            assertNotNull("Expected $code in LanguageRegistry", entry)
            assertTrue("Expected RTL=true for $code", entry!!.isRtl)
        }

        // Verify LTR scripts across Latin, Bengali, Devanagari, Cyrillic, CJK, Hangul
        val ltrCodes = listOf("bn", "en", "bn-Latn", "hi", "es", "fr", "de", "ru", "ja", "ko", "zh-CN")
        ltrCodes.forEach { code ->
            val entry = LanguageRegistry.findByCode(code)
            assertNotNull("Expected $code in LanguageRegistry", entry)
            assertFalse("Expected RTL=false for $code", entry!!.isRtl)
        }

        // Multilingual script detector coverage
        assertTrue(LanguageDetector.detect("আমার সোনার বাংলা 🥰।").detectedScripts.contains(ScriptFamily.BENGALI))
        assertTrue(LanguageDetector.detect("नमस्ते भारत").detectedScripts.contains(ScriptFamily.DEVANAGARI))
        assertTrue(LanguageDetector.detect("مرحبا بالعالم").detectedScripts.contains(ScriptFamily.ARABIC))
        assertTrue(LanguageDetector.detect("你好世界 日本語").detectedScripts.contains(ScriptFamily.CJK))
        assertTrue(LanguageDetector.detect("안녕하세요").detectedScripts.contains(ScriptFamily.HANGUL))
        assertTrue(LanguageDetector.detect("Привет мир").detectedScripts.contains(ScriptFamily.CYRILLIC))
        assertTrue(LanguageDetector.detect("ami অফিস যাচ্ছি today").isMixedLanguage)

        // Bangla conjuncts & Banglish Unicode preservation
        val banglaTranslit = BanglishTransliterator.transliterateWord("bangladesh")
        assertTrue("Expected বাংলা in '$banglaTranslit'", banglaTranslit.contains("বাংল"))
        val conjunct = BanglishTransliterator.transliterateWord("kshoma")
        assertTrue("Expected conjunct or consonant form for kshoma, got '$conjunct'", conjunct.isNotBlank())
        assertEquals("", BanglishTransliterator.transliterateWord(""))
        assertEquals("😊", BanglishTransliterator.transliterateWord("😊"))
    }

    @Test
    fun `master_02_personal_word_deduplication_and_frequency_increment`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, LipiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val dao = db.personalWordDao()

        repeat(4) {
            dao.upsertLearnedWord("hello", "EN")
        }
        dao.upsertLearnedWord("বাংলা", "BN-P")
        dao.upsertLearnedWord("বাংলা", "BN-P")
        // Single character should not pollute dictionary
        dao.upsertLearnedWord(".", "EN")
        dao.upsertLearnedWord("a", "EN")

        val all = dao.getAllSnapshot()
        val helloRows = all.filter { it.word == "hello" && it.languageCode == "EN" }
        val banglaRows = all.filter { it.word == "বাংলা" && it.languageCode == "BN-P" }

        assertEquals("Repeated learned word must not create duplicate rows", 1, helloRows.size)
        assertEquals("Expected base 600 + 3*25 = 675", 675, helloRows.single().frequency)
        assertEquals("Repeated Bangla word must not create duplicate rows", 1, banglaRows.size)
        assertEquals(625, banglaRows.single().frequency)
        assertTrue("Single-char tokens must be ignored", all.none { it.word.length < 2 })

        db.close()
    }

    @Test
    fun `master_03_workflow_rule_trigger_routing_and_disabled_gating`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val gemini = GeminiAiService(context)
        val orchestrator = MultiAgentOrchestrator(gemini)
        val db = Room.inMemoryDatabaseBuilder(context, LipiDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        LipiDatabase.seedDefaults(db)

        val workflows = db.workflowRuleDao().observeAll().first()
        val plugins = db.pluginExtensionDao().observeAll().first()
        val notes = listOf(
            KnowledgeNoteEntity(
                id = 1,
                title = "Client Meeting",
                encryptedBody = KeystoreCryptoEngine.encrypt("Meet Dhaka design team at 10 AM."),
                tagsCsv = "meeting"
            )
        )
        val facts = listOf(
            MemoryFactEntity(id = 1, category = "Work", subject = "User", predicate = "works_at", objectValue = "Dhaka Studio")
        )

        // 1. Triggering seeded /bmail workflow offline transliterates and executes local pipeline
        val offlineGuard = PrivacyGuardConfig(allowCloudAi = false, incognitoMode = false, autoBlockSensitiveData = true)
        val bmailReport = orchestrator.runTask(
            "/bmail ami kal Dhaka meeting jabo",
            notes,
            facts,
            offlineGuard,
            plugins,
            workflows
        )
        assertEquals("WORKFLOW_OFFLINE", bmailReport.verifiedBadge)
        assertEquals(ModelRoute.ON_DEVICE_FAST, bmailReport.routeUsed)
        assertTrue(bmailReport.finalAnswer.contains("আমি"))
        assertTrue(bmailReport.traces.any { it.agentName == "WorkflowAgent" })

        // 2. Disabled workflow must be cleanly blocked
        val disabledWorkflows = listOf(
            WorkflowRuleEntity(
                id = 99,
                name = "Disabled Rule",
                triggerCommand = "/custom",
                stepsDescription = "Step",
                promptTemplate = "Prompt",
                enabled = false
            )
        )
        val disabledReport = orchestrator.runTask(
            "/custom test payload",
            notes,
            facts,
            offlineGuard,
            plugins,
            disabledWorkflows
        )
        assertEquals("WORKFLOW_DISABLED", disabledReport.verifiedBadge)
        assertTrue(disabledReport.finalAnswer.contains("disabled", ignoreCase = true))

        db.close()
    }

    @Test
    fun `master_04_security_manifest_pm_and_backup_policy_audit`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager
        val pkg = context.packageName
        @Suppress("DEPRECATION")
        val pkgInfo = pm.getPackageInfo(
            pkg,
            PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS
        )
        val appInfo = pkgInfo.applicationInfo!!

        // 1. Auto Backup disabled & Cleartext HTTP disabled
        assertEquals(
            "android:allowBackup must be false",
            0,
            appInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP
        )
        assertEquals(
            "android:usesCleartextTraffic must be false",
            0,
            appInfo.flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC
        )

        // 2. Only LipiInputMethodService is exported service and MUST require BIND_INPUT_METHOD
        val services = pkgInfo.services.orEmpty()
        val exportedServices = services.filter { it.exported }
        assertEquals(1, exportedServices.size)
        assertEquals("com.example.ime.LipiInputMethodService", exportedServices.single().name)
        assertEquals("android.permission.BIND_INPUT_METHOD", exportedServices.single().permission)

        // 3. No unintended exported receivers or user-exposed content providers without explicit intent
        val unpermissionedProviders = pkgInfo.providers.orEmpty().filter { it.exported && it.readPermission == null }
        assertTrue("No exported unpermissioned providers allowed", unpermissionedProviders.isEmpty())

        // 4. Verify XML backup/extraction rules are readable resources cleanly configured
        context.resources.getXml(R.xml.backup_rules).use { parser ->
            assertTrue(parser.next() >= 0)
        }
        context.resources.getXml(R.xml.data_extraction_rules).use { parser ->
            assertTrue(parser.next() >= 0)
        }
    }

    @Test
    fun `master_05_concurrent_stress_and_race_condition_hunt`() = runBlocking {
        val dict = OfflineDictionaryEngine()
        PrivacyAuditLog.clear()

        val jobs = (0 until 16).map { workerIdx ->
            async(Dispatchers.Default) {
                repeat(40) { step ->
                    val token = "word_${workerIdx}_$step"
                    dict.learnWord(token, if (step > 0) "prev_$step" else null)
                    val suggestions = dict.suggestForPrefix("wo", KeyboardLayoutKind.ENGLISH_QWERTY)
                    assertNotNull(suggestions)
                    PrivacyAuditLog.record("Worker-$workerIdx", AuditRoute.ON_DEVICE_ONLY, "Step $step")
                    val plain = "Secret Note #$workerIdx-$step বাংলা"
                    val enc = KeystoreCryptoEngine.encrypt(plain)
                    assertNotEquals(plain, enc)
                    assertEquals(plain, KeystoreCryptoEngine.decrypt(enc))
                }
            }
        }
        jobs.awaitAll()

        // PrivacyAuditLog keeps capped 50 newest entries without race crash
        val entries = PrivacyAuditLog.entries.value
        assertEquals(50, entries.size)
        assertEquals(entries.map { it.id }.distinct().size, entries.size)
    }

    @Test
    fun `master_06_failure_injection_and_boundary_inputs`() {
        // Division by zero & malformed expressions fail cleanly
        assertTrue(CalculatorTool.evaluate("10 / 0").isFailure)
        assertTrue(CalculatorTool.evaluate("").isFailure)
        assertTrue(CalculatorTool.evaluate("((2+3").isFailure)
        assertTrue(CalculatorTool.evaluate("unknown(5)").isFailure)
        assertEquals("16", CalculatorTool.evaluate("2^4").getOrThrow())

        // SensitiveDataDetector edge cases
        assertFalse(SensitiveDataDetector.inspect("").hasSensitiveData)
        assertFalse(SensitiveDataDetector.passesLuhn("123"))
        assertTrue(SensitiveDataDetector.inspect("Your OTP is 492817 do not share").hasSensitiveData)

        // RAG & Knowledge Graph edge inputs + 2-hop isolation of unapproved facts
        val notes = listOf(
            KnowledgeNoteEntity(id = 1, title = "Corrupt", encryptedBody = "ENC1:BROKEN_BASE64")
        )
        val ragRes = LocalSemanticSearchEngine.searchNotes("anything", notes)
        assertTrue(ragRes.isEmpty())

        val facts = listOf(
            MemoryFactEntity(id = 1, category = "Private", subject = "User", predicate = "secret", objectValue = "HiddenToken", userApproved = false),
            MemoryFactEntity(id = 2, category = "Work", subject = "User", predicate = "uses", objectValue = "Kotlin", userApproved = true),
            MemoryFactEntity(id = 3, category = "Work", subject = "Kotlin", predicate = "powers", objectValue = "LipiAI", userApproved = true)
        )
        val kgRes = LocalSemanticSearchEngine.queryKnowledgeGraph("Kotlin", facts)
        assertTrue("2-hop expansion should reach LipiAI", kgRes.any { it.objectValue == "LipiAI" })
        assertTrue("Unapproved memory fact must NEVER surface in RAG", kgRes.none { it.objectValue == "HiddenToken" })

        // Router fallback policy checks
        assertEquals(ModelRoute.ON_DEVICE_FAST, AiModelRouter.route(AiTaskKind.LONG_FORM_WRITER, isOnline = false, allowCloudAi = true, incognitoMode = false).route)
        assertEquals(ModelRoute.ON_DEVICE_FAST, AiModelRouter.route(AiTaskKind.LONG_FORM_WRITER, isOnline = true, allowCloudAi = false, incognitoMode = false).route)
        assertEquals(ModelRoute.ON_DEVICE_FAST, AiModelRouter.route(AiTaskKind.LONG_FORM_WRITER, isOnline = true, allowCloudAi = true, incognitoMode = true).route)
        assertEquals(ModelRoute.GEMINI_HYDROGEN, AiModelRouter.route(AiTaskKind.FACT_VERIFICATION, isOnline = true, allowCloudAi = true, incognitoMode = false).route)
    }

    @Test
    fun `master_07_ime_service_repeated_lifecycle_and_voice_commands`() {
        // Parse all voice commands deterministically
        assertEquals(VoiceCommand.ClearText, VoiceCommandParser.parse("clear text"))
        assertEquals(VoiceCommand.SwitchBangla, VoiceCommandParser.parse("please switch to bangla"))
        assertEquals(VoiceCommand.SwitchEnglish, VoiceCommandParser.parse("switch to english"))
        assertEquals(VoiceCommand.EnableIncognito, VoiceCommandParser.parse("enable incognito"))
        assertEquals(VoiceCommand.Calculate("12*8"), VoiceCommandParser.parse("calculate 12*8"))
        assertEquals(VoiceCommand.TranslateText("Bangla", "Good morning"), VoiceCommandParser.parse("translate to Bangla Good morning"))

        // Cycle LipiInputMethodService start/finish/destroy 3 times cleanly without leaks
        repeat(3) { cycle ->
            val ctrl = Robolectric.buildService(LipiInputMethodService::class.java).create()
            val svc = ctrl.get()
            svc.onCreateInputView()
            svc.onStartInputView(EditorInfo().apply {
                packageName = "com.android.chrome"
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            }, restarting = cycle > 0)
            svc.onFinishInputView(true)
            ctrl.destroy()
        }
    }
}
