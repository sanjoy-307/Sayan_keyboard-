package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import com.example.core.agent.CalculatorTool
import com.example.core.ai.GeminiAiService
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.KeyboardLayouts
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandParser
import com.example.core.platform.AiThemeGeneratorEngine
import com.example.core.platform.DynamicThemeTrigger
import com.example.core.platform.InputBridge
import com.example.core.platform.InputContextSnapshot
import com.example.core.platform.KeyboardThemeId
import com.example.core.platform.UserOperatingMode
import com.example.data.local.ClipboardItemEntity
import com.example.data.local.KeyboardPreferences
import com.example.data.local.LipiDatabase
import com.example.ime.KeyboardController
import com.example.ime.paletteForTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SayanKeyboardRegressionTest {

    @Test
    fun `sayan_01_all_20_themes_and_ai_theme_generator_roundtrip`() {
        KeyboardThemeId.entries.forEach { themeId ->
            val palette = paletteForTheme(themeId)
            assertTrue(palette.boardBg != palette.textPrimary)
        }

        val spec = AiThemeGeneratorEngine.generateFromPrompt("Create a dark blue cyber glass keyboard")
        assertTrue(spec.useGradient)
        assertTrue(spec.keyAlpha < 0.85f)
        assertTrue(spec.keyBorderWidthDp >= 1.0f)

        val json = AiThemeGeneratorEngine.toJson(spec)
        val decoded = AiThemeGeneratorEngine.fromJson(json)
        assertNotNull(decoded)
        assertEquals(spec.accentHex, decoded!!.accentHex)
        assertEquals(spec.boardBgHex, decoded.boardBgHex)

        // Dynamic theme resolution + Private mode enforcement
        assertEquals(
            KeyboardThemeId.AMOLED,
            AiThemeGeneratorEngine.resolveEffectiveTheme(
                selectedTheme = KeyboardThemeId.CLASSIC,
                trigger = DynamicThemeTrigger.DAY_NIGHT_AUTO,
                operatingMode = UserOperatingMode.PRIVATE,
                isSystemDark = false,
                hourOfDay = 12
            )
        )
        assertEquals(
            KeyboardThemeId.NEON,
            AiThemeGeneratorEngine.resolveEffectiveTheme(
                selectedTheme = KeyboardThemeId.CLASSIC,
                trigger = DynamicThemeTrigger.GAMING_MODE,
                operatingMode = UserOperatingMode.STANDARD,
                isSystemDark = false,
                hourOfDay = 12
            )
        )
    }

    @Test
    fun `sayan_02_calculator_percent_energy_and_units_work_accurately`() {
        val pct = CalculatorTool.evaluate("15% of 45000")
        assertEquals("6750", pct.getOrNull())

        val energy = CalculatorTool.evaluate("768 kW × 24 h")
        assertEquals("18432 kWh", energy.getOrNull())

        val basic = CalculatorTool.evaluate("25*480")
        assertEquals("12000", basic.getOrNull())

        assertTrue(CalculatorTool.convertUnit(2.5, "kW->W").contains("2500 W"))
        assertTrue(CalculatorTool.convertUnit(100.0, "C->F").contains("212"))
    }

    @Test
    fun `sayan_03_multilingual_layouts_4slot_switching_and_word_backspace`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val dict = OfflineDictionaryEngine()
        val kb = KeyboardController(scope, dict, GeminiAiService(context)) {}

        val buffer = StringBuilder("Hello world")
        kb.attachInputBridge(object : InputBridge {
            override fun commitText(text: String) { buffer.append(text) }
            override fun setComposingText(text: String) {}
            override fun finishComposing() {}
            override fun deleteSurrounding(beforeLength: Int, afterLength: Int) {
                repeat(beforeLength.coerceAtMost(buffer.length)) { buffer.deleteCharAt(buffer.length - 1) }
            }
            override fun performEnter() { buffer.append("\n") }
            override fun moveCursor(delta: Int) {}
            override fun selectAllText(): Boolean = buffer.isNotEmpty()
            override fun getContextSnapshot(): InputContextSnapshot =
                InputContextSnapshot(buffer.toString(), "")
        })

        // Gesture backspace deletes whole trailing word
        kb.onBackspaceWord()
        assertEquals("Hello ", buffer.toString())

        // 4-slot cycling (EN -> BN-A -> PROVAT -> BN+EN -> EN)
        kb.updatePreferences(
            KeyboardPreferences(
                activeLanguageSlots = listOf(
                    KeyboardLayoutKind.ENGLISH_QWERTY,
                    KeyboardLayoutKind.BANGLA_PHONETIC,
                    KeyboardLayoutKind.BANGLA_PROVAT,
                    KeyboardLayoutKind.BANGLISH_HYBRID
                )
            ),
            emptyList()
        )
        assertEquals(KeyboardLayoutKind.ENGLISH_QWERTY, kb.state.value.activeLayout)
        kb.cycleLayout()
        assertEquals(KeyboardLayoutKind.BANGLA_PHONETIC, kb.state.value.activeLayout)
        kb.cycleLayout()
        assertEquals(KeyboardLayoutKind.BANGLA_PROVAT, kb.state.value.activeLayout)
        kb.cycleLayout()
        assertEquals(KeyboardLayoutKind.BANGLISH_HYBRID, kb.state.value.activeLayout)
        kb.cycleLayout()
        assertEquals(KeyboardLayoutKind.ENGLISH_QWERTY, kb.state.value.activeLayout)

        // Provat, National, Hindi & Arabic layouts produce distinct non-empty rows
        assertTrue(KeyboardLayouts.rowsForLayout(KeyboardLayoutKind.BANGLA_PROVAT, false, "").flatten().contains("র"))
        assertTrue(KeyboardLayouts.rowsForLayout(KeyboardLayoutKind.BANGLA_NATIONAL, false, "").flatten().contains("ঙ"))
        assertTrue(KeyboardLayouts.rowsForLayout(KeyboardLayoutKind.HINDI_DEVANAGARI, false, "").flatten().contains("क"))
        assertTrue(KeyboardLayouts.rowsForLayout(KeyboardLayoutKind.ARABIC_STANDARD, false, "").flatten().contains("ع"))

        // Offline Hindi & Arabic suggestions + contextual emoji predictions
        assertTrue(dict.predictNextWords("", KeyboardLayoutKind.HINDI_DEVANAGARI).isNotEmpty())
        assertTrue(dict.predictNextWords("", KeyboardLayoutKind.ARABIC_STANDARD).isNotEmpty())
        assertTrue(dict.suggestContextualEmojis("thank you").contains("🙏"))

        scope.cancel()
    }

    @Test
    fun `sayan_04_operating_modes_child_safe_and_private_block_cloud_ai`() {
        val childSafe = KeyboardPreferences(
            allowCloudAi = true,
            incognitoMode = false,
            operatingMode = UserOperatingMode.CHILD_SAFE
        )
        val privateMode = KeyboardPreferences(
            allowCloudAi = true,
            incognitoMode = false,
            operatingMode = UserOperatingMode.PRIVATE
        )
        val standard = KeyboardPreferences(
            allowCloudAi = true,
            incognitoMode = false,
            operatingMode = UserOperatingMode.STANDARD
        )
        assertFalse(childSafe.isCloudAiPermitted())
        assertFalse(privateMode.isCloudAiPermitted())
        assertTrue(standard.isCloudAiPermitted())
    }

    @Test
    fun `sayan_05_room_migration_1_to_2_and_expired_clipboard_purge`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "sayan_migration_test_${System.currentTimeMillis()}.db"

        // Create a real v1 SQLite file without category/expiresAt columns
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `clipboard_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `encryptedContent` TEXT NOT NULL, `previewMasked` TEXT NOT NULL, `isPinned` INTEGER NOT NULL, `isSensitive` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)"
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `personal_words` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `word` TEXT NOT NULL, `languageCode` TEXT NOT NULL, `frequency` INTEGER NOT NULL, `shortcutTrigger` TEXT, `isStyleLearned` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)"
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `knowledge_notes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `encryptedBody` TEXT NOT NULL, `sourceType` TEXT NOT NULL, `tagsCsv` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)"
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `memory_facts` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `category` TEXT NOT NULL, `subject` TEXT NOT NULL, `predicate` TEXT NOT NULL, `objectValue` TEXT NOT NULL, `userApproved` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)"
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `keyboard_profiles` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `themeId` TEXT NOT NULL, `layoutMode` TEXT NOT NULL, `keyShape` TEXT NOT NULL, `keyHeightDp` INTEGER NOT NULL, `keySpacingDp` INTEGER NOT NULL, `fontSizeSp` INTEGER NOT NULL, `hapticEnabled` INTEGER NOT NULL, `soundEnabled` INTEGER NOT NULL, `animationsEnabled` INTEGER NOT NULL, `customAiButtonsCsv` TEXT NOT NULL)"
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `workflow_rules` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `triggerCommand` TEXT NOT NULL, `stepsDescription` TEXT NOT NULL, `promptTemplate` TEXT NOT NULL, `enabled` INTEGER NOT NULL)"
                    )
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS `plugin_extensions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `commandPrefix` TEXT NOT NULL, `category` TEXT NOT NULL, `description` TEXT NOT NULL, `enabled` INTEGER NOT NULL)"
                    )
                    db.execSQL(
                        "INSERT INTO `clipboard_items` VALUES (1, 'enc_v1', 'Legacy V1 Clip', 1, 0, 1000)"
                    )
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            })
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        helper.writableDatabase.close()

        val roomDb = Room.databaseBuilder(context, LipiDatabase::class.java, dbName)
            .addMigrations(LipiDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()

        val now = System.currentTimeMillis()
        roomDb.clipboardDao().insert(
            ClipboardItemEntity(encryptedContent = "enc_expired", previewMasked = "Old", isPinned = false, expiresAt = now - 10_000L)
        )
        roomDb.clipboardDao().insert(
            ClipboardItemEntity(encryptedContent = "enc_fresh", previewMasked = "Fresh", isPinned = false, expiresAt = now + 60_000L)
        )
        roomDb.clipboardDao().deleteExpired(now)

        val remaining = roomDb.clipboardDao().observeAll().first()
        assertTrue(remaining.any { it.previewMasked == "Legacy V1 Clip" && it.category == "Text" })
        assertTrue(remaining.any { it.previewMasked == "Fresh" })
        assertFalse(remaining.any { it.previewMasked == "Old" })
        roomDb.close()
        context.deleteDatabase(dbName)
        Unit
    }

    @Test
    fun `sayan_06_voice_punctuation_and_extended_commands_parse_correctly`() {
        assertEquals("Hello, how are you?", VoiceCommandParser.applyVoicePunctuation("Hello comma how are you question mark"))
        assertTrue(VoiceCommandParser.parse("switch to hindi") is VoiceCommand.SwitchHindi)
        assertTrue(VoiceCommandParser.parse("switch to arabic") is VoiceCommand.SwitchArabic)
        assertTrue(VoiceCommandParser.parse("rewrite formal send report today") is VoiceCommand.VoiceRewrite)
        assertTrue(VoiceCommandParser.parse("search vault meeting notes") is VoiceCommand.VoiceSearch)
    }
}
