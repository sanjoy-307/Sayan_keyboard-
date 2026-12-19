package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "clipboard_items")
data class ClipboardItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val encryptedContent: String,
    val previewMasked: String,
    val isPinned: Boolean = false,
    val isSensitive: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val category: String = "Text",
    val expiresAt: Long? = null
)

@Entity(tableName = "personal_words")
data class PersonalWordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val word: String,
    val languageCode: String,
    val frequency: Int = 600,
    val shortcutTrigger: String? = null,
    val isStyleLearned: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "knowledge_notes")
data class KnowledgeNoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val encryptedBody: String,
    val sourceType: String = "note", // note, pdf, screenshot, voice
    val tagsCsv: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "memory_facts")
data class MemoryFactEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val category: String,
    val subject: String,
    val predicate: String,
    val objectValue: String,
    val userApproved: Boolean = true,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "keyboard_profiles")
data class KeyboardProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val themeId: String,
    val layoutMode: String,
    val keyShape: String,
    val keyHeightDp: Int,
    val keySpacingDp: Int,
    val fontSizeSp: Int,
    val hapticEnabled: Boolean,
    val soundEnabled: Boolean,
    val animationsEnabled: Boolean,
    val customAiButtonsCsv: String = "Rewrite,Translate,Tone,Verify,Agent"
)

@Entity(tableName = "workflow_rules")
data class WorkflowRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val triggerCommand: String,
    val stepsDescription: String,
    val promptTemplate: String,
    val enabled: Boolean = true
)

@Entity(tableName = "plugin_extensions")
data class PluginExtensionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val commandPrefix: String,
    val category: String,
    val description: String,
    val enabled: Boolean = true
)
