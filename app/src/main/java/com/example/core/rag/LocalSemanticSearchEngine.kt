package com.example.core.rag

import com.example.core.security.KeystoreCryptoEngine
import com.example.data.local.KnowledgeNoteEntity
import com.example.data.local.MemoryFactEntity
import kotlin.math.sqrt

data class RagSearchResult(
    val title: String,
    val snippet: String,
    val sourceType: String,
    val score: Float
)

/**
 * Pure Kotlin on-device semantic search & Knowledge Graph engine.
 * Combines word-level TF-IDF token overlap with character trigram cosine similarity
 * so multilingual (English, Bangla, Banglish) queries match reliably offline.
 */
object LocalSemanticSearchEngine {

    fun searchNotes(
        query: String,
        notes: List<KnowledgeNoteEntity>,
        topK: Int = 4
    ): List<RagSearchResult> {
        if (query.isBlank() || notes.isEmpty()) return emptyList()
        val queryVec = buildCharTrigramVector(query)
        val queryTokens = tokenizeWords(query)

        return notes.mapNotNull { note ->
            val plainBody = KeystoreCryptoEngine.decrypt(note.encryptedBody)
            if (plainBody.isBlank() || plainBody == KeystoreCryptoEngine.UNAVAILABLE_PLACEHOLDER) return@mapNotNull null
            val combined = "${note.title} ${note.tagsCsv} $plainBody"
            val docVec = buildCharTrigramVector(combined)
            val cosine = cosineSimilarity(queryVec, docVec)
            val docTokens = tokenizeWords(combined)
            val lexicalHits = queryTokens.count { qt ->
                docTokens.any { dt ->
                    dt == qt || (qt.length >= 4 && dt.startsWith(qt)) || (dt.length >= 4 && qt.startsWith(dt))
                }
            }
            val lexicalBoost = if (queryTokens.isNotEmpty()) lexicalHits.toFloat() / queryTokens.size else 0f
            val finalScore = cosine * 0.55f + lexicalBoost * 0.45f
            if (finalScore > 0.08f) {
                RagSearchResult(
                    title = note.title,
                    snippet = plainBody.take(260),
                    sourceType = note.sourceType,
                    score = finalScore
                )
            } else null
        }
            .sortedByDescending { it.score }
            .take(topK)
    }

    fun queryKnowledgeGraph(
        query: String,
        facts: List<MemoryFactEntity>,
        topK: Int = 6
    ): List<MemoryFactEntity> {
        val approved = facts.filter { it.userApproved }
        if (approved.isEmpty()) return emptyList()
        if (query.isBlank()) return approved.take(topK)

        val queryTokens = tokenizeWords(query)
        val queryVec = buildCharTrigramVector(query)

        // 1-hop relevance
        val direct = approved.mapNotNull { fact ->
            val tripleText = "${fact.category} ${fact.subject} ${fact.predicate} ${fact.objectValue}"
            val sim = cosineSimilarity(queryVec, buildCharTrigramVector(tripleText))
            val tripleTokens = tokenizeWords(tripleText)
            val tokenMatch = queryTokens.any { qt ->
                tripleTokens.any { dt -> dt == qt || (qt.length >= 4 && dt.startsWith(qt)) }
            }
            val score = sim + if (tokenMatch) 0.35f else 0f
            if (score > 0.14f) fact to score else null
        }.sortedByDescending { it.second }.map { it.first }

        // 2-hop graph expansion via shared subject/object entities
        val seedEntities = direct.flatMap { listOf(it.subject.lowercase(), it.objectValue.lowercase()) }.toSet()
        val secondHop = approved.filter { fact ->
            fact !in direct && (fact.subject.lowercase() in seedEntities || fact.objectValue.lowercase() in seedEntities)
        }

        return (direct + secondHop).distinctBy { it.id }.take(topK)
    }

    /**
     * Heuristic on-device triple extractor for turning free-form memory text into
     * structured (Subject, Predicate, Object) Knowledge Graph nodes.
     */
    fun extractTriple(statement: String, category: String = "Personal"): Triple<String, String, String> {
        val clean = statement.trim()
        val lower = clean.lowercase()
        return when {
            " is " in lower -> {
                val parts = clean.split(Regex("(?i)\\s+is\\s+"), limit = 2)
                Triple(parts[0].trim(), "is", parts.getOrElse(1) { "" }.trim())
            }
            " works at " in lower -> {
                val parts = clean.split(Regex("(?i)\\s+works at\\s+"), limit = 2)
                Triple(parts[0].trim(), "works_at", parts.getOrElse(1) { "" }.trim())
            }
            " prefers " in lower -> {
                val parts = clean.split(Regex("(?i)\\s+prefers\\s+"), limit = 2)
                Triple(parts[0].trim(), "prefers", parts.getOrElse(1) { "" }.trim())
            }
            " lives in " in lower -> {
                val parts = clean.split(Regex("(?i)\\s+lives in\\s+"), limit = 2)
                Triple(parts[0].trim(), "lives_in", parts.getOrElse(1) { "" }.trim())
            }
            isKeyValueTriple(clean) -> {
                val idx = clean.indexOf(':')
                Triple("User", clean.substring(0, idx).trim(), clean.substring(idx + 1).trim())
            }
            else -> Triple("User", category.lowercase(), clean)
        }
    }

    private fun isKeyValueTriple(text: String): Boolean {
        val idx = text.indexOf(':')
        if (idx <= 0 || idx >= text.lastIndex) return false
        val after = text[idx + 1]
        val before = text[idx - 1]
        // Do not split URLs (http://, https://) or times (10:30)
        if (after == '/' || (before.isDigit() && after.isDigit())) return false
        val keyPart = text.substring(0, idx).trim()
        return keyPart.isNotEmpty() && !keyPart.contains("http", ignoreCase = true)
    }

    private fun tokenizeWords(text: String): List<String> =
        text.lowercase().split(Regex("[\\s,.!?;:\"'()\\[\\]{}]+")).filter { it.length >= 2 }

    private fun buildCharTrigramVector(text: String): Map<String, Float> {
        val norm = " ${text.lowercase().replace(Regex("\\s+"), " ").trim()} "
        if (norm.length < 3) return emptyMap()
        val map = mutableMapOf<String, Float>()
        for (i in 0..norm.length - 3) {
            val tri = norm.substring(i, i + 3)
            map[tri] = (map[tri] ?: 0f) + 1f
        }
        return map
    }

    private fun cosineSimilarity(a: Map<String, Float>, b: Map<String, Float>): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        var dot = 0f
        var normA = 0f
        var normB = 0f
        for ((k, va) in a) {
            normA += va * va
            b[k]?.let { vb -> dot += va * vb }
        }
        for (vb in b.values) {
            normB += vb * vb
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom == 0f) 0f else dot / denom
    }
}
