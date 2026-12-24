package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ClipboardDao {
    @Query("SELECT * FROM clipboard_items ORDER BY isPinned DESC, createdAt DESC")
    fun observeAll(): Flow<List<ClipboardItemEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: ClipboardItemEntity)

    @Update
    suspend fun update(item: ClipboardItemEntity)

    @Query("DELETE FROM clipboard_items WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM clipboard_items WHERE isPinned = 0")
    suspend fun clearUnpinned()

    @Query("DELETE FROM clipboard_items WHERE isPinned = 0 AND expiresAt IS NOT NULL AND expiresAt <= :now")
    suspend fun deleteExpired(now: Long)

    @Query(
        "DELETE FROM clipboard_items WHERE isPinned = 0 AND id NOT IN " +
            "(SELECT id FROM clipboard_items WHERE isPinned = 0 ORDER BY createdAt DESC LIMIT :maxCount)"
    )
    suspend fun trimUnpinnedToLimit(maxCount: Int = 100)

    @Query("DELETE FROM clipboard_items")
    suspend fun clearAll()
}

@Dao
interface PersonalWordDao {
    @Query("SELECT * FROM personal_words ORDER BY frequency DESC")
    fun observeAll(): Flow<List<PersonalWordEntity>>

    @Query("SELECT * FROM personal_words")
    suspend fun getAllSnapshot(): List<PersonalWordEntity>

    @Query("SELECT * FROM personal_words WHERE word = :word AND languageCode = :languageCode LIMIT 1")
    suspend fun findByWordAndLang(word: String, languageCode: String): PersonalWordEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(word: PersonalWordEntity)

    @Update
    suspend fun update(word: PersonalWordEntity)

    @Transaction
    suspend fun upsertLearnedWord(word: String, languageCode: String) {
        val clean = word.trim()
        if (clean.length < 2) return
        val existing = findByWordAndLang(clean, languageCode)
        if (existing != null) {
            update(
                existing.copy(
                    frequency = (existing.frequency + 25).coerceAtMost(10_000),
                    updatedAt = System.currentTimeMillis()
                )
            )
        } else {
            insert(
                PersonalWordEntity(
                    word = clean,
                    languageCode = languageCode,
                    isStyleLearned = true
                )
            )
        }
    }

    @Query("DELETE FROM personal_words WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM personal_words WHERE isStyleLearned = 1")
    suspend fun clearLearnedStyleWords()
}

@Dao
interface KnowledgeNoteDao {
    @Query("SELECT * FROM knowledge_notes ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<KnowledgeNoteEntity>>

    @Query("SELECT * FROM knowledge_notes ORDER BY createdAt DESC")
    suspend fun getAllSnapshot(): List<KnowledgeNoteEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(note: KnowledgeNoteEntity)

    @Query("DELETE FROM knowledge_notes WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM knowledge_notes")
    suspend fun clearAll()
}

@Dao
interface MemoryFactDao {
    @Query("SELECT * FROM memory_facts ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<MemoryFactEntity>>

    @Query("SELECT * FROM memory_facts WHERE userApproved = 1 ORDER BY updatedAt DESC")
    suspend fun getApprovedSnapshot(): List<MemoryFactEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(fact: MemoryFactEntity)

    @Update
    suspend fun update(fact: MemoryFactEntity)

    @Query("DELETE FROM memory_facts WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM memory_facts")
    suspend fun clearAll()
}

@Dao
interface KeyboardProfileDao {
    @Query("SELECT * FROM keyboard_profiles ORDER BY id ASC")
    fun observeAll(): Flow<List<KeyboardProfileEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(profile: KeyboardProfileEntity): Long

    @Update
    suspend fun update(profile: KeyboardProfileEntity)

    @Query("DELETE FROM keyboard_profiles WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface WorkflowRuleDao {
    @Query("SELECT * FROM workflow_rules ORDER BY id ASC")
    fun observeAll(): Flow<List<WorkflowRuleEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(rule: WorkflowRuleEntity)

    @Update
    suspend fun update(rule: WorkflowRuleEntity)

    @Query("DELETE FROM workflow_rules WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface PluginExtensionDao {
    @Query("SELECT * FROM plugin_extensions ORDER BY id ASC")
    fun observeAll(): Flow<List<PluginExtensionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(plugin: PluginExtensionEntity)

    @Update
    suspend fun update(plugin: PluginExtensionEntity)

    @Query("DELETE FROM plugin_extensions WHERE id = :id")
    suspend fun deleteById(id: Long)
}
