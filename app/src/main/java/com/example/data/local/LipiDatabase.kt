package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Database(
    entities = [
        ClipboardItemEntity::class,
        PersonalWordEntity::class,
        KnowledgeNoteEntity::class,
        MemoryFactEntity::class,
        KeyboardProfileEntity::class,
        WorkflowRuleEntity::class,
        PluginExtensionEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class LipiDatabase : RoomDatabase() {
    abstract fun clipboardDao(): ClipboardDao
    abstract fun personalWordDao(): PersonalWordDao
    abstract fun knowledgeNoteDao(): KnowledgeNoteDao
    abstract fun memoryFactDao(): MemoryFactDao
    abstract fun keyboardProfileDao(): KeyboardProfileDao
    abstract fun workflowRuleDao(): WorkflowRuleDao
    abstract fun pluginExtensionDao(): PluginExtensionDao

    companion object {
        @Volatile
        private var INSTANCE: LipiDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE clipboard_items ADD COLUMN category TEXT NOT NULL DEFAULT 'Text'")
                db.execSQL("ALTER TABLE clipboard_items ADD COLUMN expiresAt INTEGER DEFAULT NULL")
            }
        }

        fun getInstance(context: Context): LipiDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    LipiDatabase::class.java,
                    "lipiai_secure_vault.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .addCallback(SeedCallback())
                    .build()
                    .also { INSTANCE = it }
            }
        }

        private class SeedCallback : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                INSTANCE?.let { database ->
                    CoroutineScope(Dispatchers.IO).launch {
                        try {
                            seedDefaults(database)
                        } catch (t: Throwable) {
                            android.util.Log.e("LipiDatabase", "Non-fatal seedDefaults failure", t)
                        }
                    }
                }
            }
        }

        suspend fun seedDefaults(db: LipiDatabase) {
            db.keyboardProfileDao().insert(
                KeyboardProfileEntity(
                    name = "Work & Focus",
                    themeId = "MIDNIGHT_NEURAL",
                    layoutMode = "STANDARD_QWERTY",
                    keyShape = "ROUNDED",
                    keyHeightDp = 50,
                    keySpacingDp = 4,
                    fontSizeSp = 17,
                    hapticEnabled = true,
                    soundEnabled = false,
                    animationsEnabled = true,
                    customAiButtonsCsv = "Rewrite,Translate,Tone,Verify,Agent"
                )
            )
            db.keyboardProfileDao().insert(
                KeyboardProfileEntity(
                    name = "Bangla Fast Writer",
                    themeId = "EMERALD_BANGLA",
                    layoutMode = "STANDARD_QWERTY",
                    keyShape = "PILL",
                    keyHeightDp = 54,
                    keySpacingDp = 5,
                    fontSizeSp = 18,
                    hapticEnabled = true,
                    soundEnabled = true,
                    animationsEnabled = true,
                    customAiButtonsCsv = "Banglish,Translate,Grammar,Voice,Agent"
                )
            )
            db.personalWordDao().insert(
                PersonalWordEntity(
                    word = "ধন্যবাদ",
                    languageCode = "bn",
                    frequency = 900,
                    shortcutTrigger = ";tyb"
                )
            )
            db.personalWordDao().insert(
                PersonalWordEntity(
                    word = "Best regards,",
                    languageCode = "en",
                    frequency = 850,
                    shortcutTrigger = ";br"
                )
            )
            db.workflowRuleDao().insert(
                WorkflowRuleEntity(
                    name = "Banglish → Formal Bangla Email",
                    triggerCommand = "/bmail",
                    stepsDescription = "Detect Banglish -> Transliterate -> Polish formal Bangla email -> Verify clarity",
                    promptTemplate = "Convert this Banglish/draft into a polite, formal Bangla email and verify clarity."
                )
            )
            db.workflowRuleDao().insert(
                WorkflowRuleEntity(
                    name = "Smart Reply + Fact Check",
                    triggerCommand = "/reply",
                    stepsDescription = "Analyze intent -> Search Personal RAG -> Draft concise reply -> Self-verify",
                    promptTemplate = "Draft a crisp professional reply using relevant personal context and verify accuracy."
                )
            )
            db.pluginExtensionDao().insert(
                PluginExtensionEntity(
                    name = "Math & Expression Solver",
                    commandPrefix = "/calc",
                    category = "On-Device Tool",
                    description = "Instant offline math evaluation (+, -, *, /, ^, sqrt, sin, cos, %)."
                )
            )
            db.pluginExtensionDao().insert(
                PluginExtensionEntity(
                    name = "Personal RAG Retriever",
                    commandPrefix = "/rag",
                    category = "Knowledge Graph",
                    description = "Searches your encrypted notes & personal memory triples locally."
                )
            )
            db.pluginExtensionDao().insert(
                PluginExtensionEntity(
                    name = "Bangla ↔ English Translator",
                    commandPrefix = "/tr",
                    category = "Translation",
                    description = "Translates mixed Bangla/Banglish/English sentences cleanly."
                )
            )
            db.pluginExtensionDao().insert(
                PluginExtensionEntity(
                    name = "Self-Verify Fact Checker",
                    commandPrefix = "/verify",
                    category = "Verification Agent",
                    description = "Cross-checks claims & grammar before inserting text."
                )
            )
        }
    }
}
