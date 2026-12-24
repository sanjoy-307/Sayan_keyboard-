package com.example.ime

import kotlin.math.roundToInt

/**
 * Tracks real manual typing speed (WPM) using a rolling 10-second sliding window
 * with an automatic inactivity reset timeout.
 *
 * Counts genuine manual keystrokes (letters, Bangla conjuncts/diacritics, digits,
 * punctuation, space, enter, and swipe-typed words). Paste, voice dictation,
 * handwriting, and AI-inserted text MUST NOT call [recordTyping].
 *
 * Standard touch-typing formula: WPM = (characters / 5.0) / elapsedMinutes.
 */
class TypingSpeedTracker(
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
    private val minElapsedMs: Long = DEFAULT_MIN_ELAPSED_MS,
    private val maxWpm: Int = DEFAULT_MAX_WPM,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val keystrokeTimestamps = ArrayDeque<Long>()
    private var lastActivityMs: Long = 0L

    @Synchronized
    fun recordTyping(charCount: Int = 1, nowMs: Long = nowMsProvider()): Int {
        if (charCount <= 0) return currentWpm(nowMs)
        // If user was idle past timeout, start a fresh burst cleanly.
        if (lastActivityMs > 0L && (nowMs - lastActivityMs) >= idleTimeoutMs) {
            keystrokeTimestamps.clear()
        }
        val safeCount = charCount.coerceAtMost(32)
        repeat(safeCount) {
            keystrokeTimestamps.addLast(nowMs)
        }
        lastActivityMs = nowMs
        pruneExpired(nowMs)
        return computeWpmLocked(nowMs)
    }

    @Synchronized
    fun recordBackspace(nowMs: Long = nowMsProvider()): Int {
        if (lastActivityMs > 0L && (nowMs - lastActivityMs) >= idleTimeoutMs) {
            keystrokeTimestamps.clear()
            lastActivityMs = 0L
            return 0
        }
        if (keystrokeTimestamps.isNotEmpty()) {
            keystrokeTimestamps.removeLast()
        }
        if (keystrokeTimestamps.isEmpty()) {
            lastActivityMs = 0L
            return 0
        }
        pruneExpired(nowMs)
        return computeWpmLocked(nowMs)
    }

    @Synchronized
    fun currentWpm(nowMs: Long = nowMsProvider()): Int {
        if (keystrokeTimestamps.isEmpty() || lastActivityMs == 0L) return 0
        if ((nowMs - lastActivityMs) >= idleTimeoutMs) {
            keystrokeTimestamps.clear()
            lastActivityMs = 0L
            return 0
        }
        pruneExpired(nowMs)
        return computeWpmLocked(nowMs)
    }

    @Synchronized
    fun reset() {
        keystrokeTimestamps.clear()
        lastActivityMs = 0L
    }

    @Synchronized
    fun hasActiveSamples(): Boolean = keystrokeTimestamps.isNotEmpty()

    private fun pruneExpired(nowMs: Long) {
        val cutoff = nowMs - windowMs
        while (keystrokeTimestamps.isNotEmpty() && keystrokeTimestamps.first() < cutoff) {
            keystrokeTimestamps.removeFirst()
        }
        while (keystrokeTimestamps.size > MAX_SAMPLES) {
            keystrokeTimestamps.removeFirst()
        }
    }

    private fun computeWpmLocked(nowMs: Long): Int {
        if (keystrokeTimestamps.isEmpty()) return 0
        val oldest = keystrokeTimestamps.first()
        val rawSpanMs = (nowMs - oldest).coerceAtLeast(0L)
        val effectiveElapsedMs = rawSpanMs.coerceIn(minElapsedMs, windowMs)
        val words = keystrokeTimestamps.size / 5.0
        val minutes = effectiveElapsedMs / 60_000.0
        return (words / minutes).roundToInt().coerceIn(0, maxWpm)
    }

    companion object {
        const val DEFAULT_WINDOW_MS = 10_000L
        const val DEFAULT_IDLE_TIMEOUT_MS = 3_500L
        const val DEFAULT_MIN_ELAPSED_MS = 1_500L
        const val DEFAULT_MAX_WPM = 250
        private const val MAX_SAMPLES = 400
    }
}
