package com.example.core.language

import kotlin.math.abs
import kotlin.math.hypot

data class SwipePoint(val x: Float, val y: Float)

data class KeyCenter(val char: Char, val x: Float, val y: Float)

/**
 * Spatial Swipe / Glide Typing path decoder.
 * Maps normalized (0..1, 0..1) stroke coordinates across QWERTY key positions
 * to ranked candidate words.
 */
object SwipeGestureDecoder {

    private val qwertyRows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")

    val defaultQwertyCenters: List<KeyCenter> by lazy {
        buildList {
            qwertyRows.forEachIndexed { rowIdx, row ->
                val y = (rowIdx + 0.5f) / 3.0f
                val xOffset = if (rowIdx == 1) 0.05f else if (rowIdx == 2) 0.15f else 0f
                val span = 1f - xOffset * 2f
                row.forEachIndexed { colIdx, ch ->
                    val x = xOffset + ((colIdx + 0.5f) / row.length.toFloat()) * span
                    add(KeyCenter(ch, x, y))
                }
            }
        }
    }

    fun decodePath(
        points: List<SwipePoint>,
        dictionary: OfflineDictionaryEngine,
        layout: KeyboardLayoutKind,
        centers: List<KeyCenter> = defaultQwertyCenters
    ): List<String> {
        if (!layout.usesQwertyKeys) return emptyList()
        if (points.size < 2) return emptyList()

        // Resample points to smooth noisy touch input
        val sampled = resample(points, targetCount = 24)
        val hitSequence = StringBuilder()
        var lastChar: Char? = null

        for (pt in sampled) {
            val nearest = centers.minByOrNull { hypot(pt.x - it.x, pt.y - it.y) }?.char ?: continue
            if (nearest != lastChar) {
                hitSequence.append(nearest)
                lastChar = nearest
            }
        }

        val compressed = hitSequence.toString()
        if (compressed.isEmpty()) return emptyList()

        val firstChar = compressed.first()
        val lastHitChar = compressed.last()

        val candidates = dictionary.allKnownWords(layout)
            .filter { word ->
                val w = word.lowercase()
                w.length >= 2 && w.all { it in 'a'..'z' } &&
                    (w.first() == firstChar || isAdjacentKey(w.first(), firstChar, centers)) &&
                    (w.last() == lastHitChar || isAdjacentKey(w.last(), lastHitChar, centers))
            }
            .map { word ->
                val score = scoreWordAgainstPath(word.lowercase(), compressed, sampled, centers)
                word to score
            }
            .sortedBy { it.second }
            .map { it.first }
            .take(3)

        return when (layout) {
            KeyboardLayoutKind.BANGLA_PHONETIC -> candidates.map { BanglishTransliterator.transliterateWord(it) }
            KeyboardLayoutKind.BANGLISH_HYBRID -> candidates
            else -> candidates
        }
    }

    private fun isAdjacentKey(a: Char, b: Char, centers: List<KeyCenter>): Boolean {
        val ca = centers.firstOrNull { it.char == a } ?: return false
        val cb = centers.firstOrNull { it.char == b } ?: return false
        return hypot(ca.x - cb.x, ca.y - cb.y) < 0.22f
    }

    private fun scoreWordAgainstPath(
        word: String,
        compressedHits: String,
        sampled: List<SwipePoint>,
        centers: List<KeyCenter>
    ): Float {
        // Subsequence match bonus + spatial path distance
        var hitIdx = 0
        var matched = 0
        for (ch in word) {
            val found = compressedHits.indexOf(ch, startIndex = hitIdx)
            if (found >= 0) {
                matched++
                hitIdx = found
            }
        }
        val missingPenalty = (word.length - matched) * 0.45f

        var spatialDist = 0f
        word.forEachIndexed { idx, ch ->
            val targetPt = sampled[(idx * (sampled.lastIndex)) / (word.length - 1).coerceAtLeast(1)]
            val center = centers.firstOrNull { it.char == ch }
            if (center != null) {
                spatialDist += hypot(targetPt.x - center.x, targetPt.y - center.y)
            }
        }
        val avgSpatial = spatialDist / word.length
        val lengthDiff = abs(word.length - compressedHits.length) * 0.04f
        return avgSpatial + missingPenalty + lengthDiff
    }

    private fun resample(points: List<SwipePoint>, targetCount: Int): List<SwipePoint> {
        if (points.size < 2 || targetCount <= 1) return points
        val cumDist = FloatArray(points.size)
        for (i in 1 until points.size) {
            cumDist[i] = cumDist[i - 1] + hypot(points[i].x - points[i - 1].x, points[i].y - points[i - 1].y)
        }
        val totalDist = cumDist.last()
        if (totalDist <= 1e-5f) return List(targetCount) { points.first() }
        return List(targetCount) { i ->
            val targetD = (i.toFloat() / (targetCount - 1)) * totalDist
            var seg = 0
            while (seg < cumDist.lastIndex - 1 && cumDist[seg + 1] < targetD) {
                seg++
            }
            val segLen = (cumDist[seg + 1] - cumDist[seg]).coerceAtLeast(1e-5f)
            val t = ((targetD - cumDist[seg]) / segLen).coerceIn(0f, 1f)
            SwipePoint(
                x = points[seg].x + (points[seg + 1].x - points[seg].x) * t,
                y = points[seg].y + (points[seg + 1].y - points[seg].y) * t
            )
        }
    }
}
