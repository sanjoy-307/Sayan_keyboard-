package com.example.core.language

import kotlin.math.abs

/**
 * On-device geometric handwriting stroke recognizer for rapid character & digit input.
 * Uses normalized stroke topology (stroke count, aspect ratio, loop closure, quadrant transitions).
 */
object HandwritingRecognizer {

    fun recognizeStrokes(strokes: List<List<SwipePoint>>): List<String> {
        if (strokes.isEmpty()) return emptyList()
        val allPoints = strokes.flatten()
        if (allPoints.size < 3) return emptyList()

        val minX = allPoints.minOf { it.x }
        val maxX = allPoints.maxOf { it.x }
        val minY = allPoints.minOf { it.y }
        val maxY = allPoints.maxOf { it.y }
        val width = (maxX - minX).coerceAtLeast(1f)
        val height = (maxY - minY).coerceAtLeast(1f)
        val aspect = width / height

        val firstStroke = strokes.first()
        val startX = (firstStroke.first().x - minX) / width
        val startY = (firstStroke.first().y - minY) / height
        val endX = (firstStroke.last().x - minX) / width
        val endY = (firstStroke.last().y - minY) / height
        val closedLoop = abs(startX - endX) < 0.28f && abs(startY - endY) < 0.28f && strokes.size == 1

        val totalDx = allPoints.zipWithNext { a, b -> b.x - a.x }.sumOf { abs(it).toDouble() }.toFloat()
        val totalDy = allPoints.zipWithNext { a, b -> b.y - a.y }.sumOf { abs(it).toDouble() }.toFloat()

        return when {
            strokes.size == 1 && aspect < 0.35f && totalDy > totalDx * 2.0f ->
                listOf("I", "l", "1", "।")
            strokes.size == 1 && aspect > 2.2f && totalDx > totalDy * 2.0f ->
                listOf("-", "_", "—")
            strokes.size == 1 && closedLoop ->
                listOf("O", "o", "0", "০")
            strokes.size == 1 && startX > 0.55f && endX > 0.55f && startY < 0.4f && endY > 0.6f ->
                listOf("C", "c", "(")
            strokes.size == 1 && startY < 0.35f && endY < 0.35f && totalDy > totalDx * 0.8f ->
                listOf("U", "V", "u")
            strokes.size == 1 && startY > 0.6f && endY > 0.6f ->
                listOf("A", "n", "m")
            strokes.size == 1 && startX < 0.4f && endX > 0.6f && endY > 0.6f ->
                listOf("L", "Z", "2")
            strokes.size == 2 && aspect < 1.2f && totalDx > 10f ->
                listOf("T", "X", "+", "t")
            strokes.size == 3 ->
                listOf("A", "H", "F", "ক")
            else -> listOf("e", "a", "s", "ন")
        }
    }
}
