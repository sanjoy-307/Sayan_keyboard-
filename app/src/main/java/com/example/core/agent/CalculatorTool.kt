package com.example.core.agent

import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Kotlin recursive-descent math, percentage, and engineering unit evaluator
 * for Sayan Keyboard (/calc agent & inline calculator).
 * Examples:
 * - "25*480" -> "12000"
 * - "15% of 45000" -> "6750"
 * - "768 kW × 24 h" -> "18432 kWh"
 */
object CalculatorTool {

    private val percentOfRegex = Regex(
        """^\s*([+-]?\d+(?:\.\d+)?)\s*%\s*of\s*([+-]?\d+(?:\.\d+)?)\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val powerTimeRegex = Regex(
        """^\s*([+-]?\d+(?:\.\d+)?)\s*(kw|w)\s*[×*x]\s*([+-]?\d+(?:\.\d+)?)\s*(h|hr|hrs)\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val ohmsPowerRegex = Regex(
        """^\s*([+-]?\d+(?:\.\d+)?)\s*(v)\s*[×*x]\s*([+-]?\d+(?:\.\d+)?)\s*(a)\s*$""",
        RegexOption.IGNORE_CASE
    )

    fun evaluate(expression: String): Result<String> {
        return runCatching {
            val normalized = expression
                .replace(",", "")
                .replace("×", "*")
                .replace("÷", "/")
                .replace("−", "-")
                .trim()
            if (normalized.isEmpty()) throw IllegalArgumentException("Empty expression")

            percentOfRegex.matchEntire(normalized)?.let { match ->
                val pct = match.groupValues[1].toDouble()
                val base = match.groupValues[2].toDouble()
                return@runCatching formatNumber((pct / 100.0) * base)
            }

            powerTimeRegex.matchEntire(normalized)?.let { match ->
                val p = match.groupValues[1].toDouble()
                val unit = match.groupValues[2].lowercase()
                val hrs = match.groupValues[3].toDouble()
                val outUnit = if (unit == "kw") "kWh" else "Wh"
                return@runCatching "${formatNumber(p * hrs)} $outUnit"
            }

            ohmsPowerRegex.matchEntire(normalized)?.let { match ->
                val v = match.groupValues[1].toDouble()
                val a = match.groupValues[3].toDouble()
                return@runCatching "${formatNumber(v * a)} W"
            }

            val clean = normalized.replace(" ", "").lowercase()
            val parser = Parser(clean)
            val value = parser.parseExpression()
            if (parser.pos < clean.length) {
                throw IllegalArgumentException("Unexpected character '${clean[parser.pos]}'")
            }
            formatNumber(value)
        }
    }

    private fun formatNumber(value: Double): String {
        return if (value % 1.0 == 0.0 && value in -1e12..1e12) {
            value.toLong().toString()
        } else {
            String.format(java.util.Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')
        }
    }

    fun convertUnit(value: Double, kind: String): String = when (kind) {
        "kW->W" -> "${formatNumber(value * 1000.0)} W"
        "C->F" -> "${formatNumber((value * 9.0 / 5.0) + 32.0)} °F"
        "km->mi" -> "${formatNumber(value * 0.621371)} mi"
        "kg->lb" -> "${formatNumber(value * 2.20462)} lb"
        "USD->BDT (ref)" -> "${formatNumber(value * 121.0)} ৳ (approx ref)"
        "EUR->USD (ref)" -> "${formatNumber(value * 1.08)} $ (approx ref)"
        else -> formatNumber(value)
    }

    private class Parser(private val s: String) {
        var pos = 0

        fun parseExpression(): Double {
            var x = parseTerm()
            while (pos < s.length) {
                x = when (s[pos]) {
                    '+' -> { pos++; x + parseTerm() }
                    '-' -> { pos++; x - parseTerm() }
                    else -> return x
                }
            }
            return x
        }

        private fun parseTerm(): Double {
            var x = parseFactor()
            while (pos < s.length) {
                x = when (s[pos]) {
                    '*' -> { pos++; x * parseFactor() }
                    '/' -> {
                        pos++
                        val d = parseFactor()
                        if (d == 0.0) throw ArithmeticException("Division by zero")
                        x / d
                    }
                    '%' -> { pos++; x % parseFactor() }
                    else -> return x
                }
            }
            return x
        }

        private fun parseFactor(): Double {
            if (pos < s.length && s[pos] == '+') { pos++; return parseFactor() }
            if (pos < s.length && s[pos] == '-') { pos++; return -parseFactor() }
            var x: Double
            val startPos = pos
            if (pos < s.length && s[pos] == '(') {
                pos++
                x = parseExpression()
                if (pos >= s.length || s[pos] != ')') throw IllegalArgumentException("Missing ')'")
                pos++
            } else if (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) {
                while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
                x = s.substring(startPos, pos).toDouble()
            } else if (pos < s.length && s[pos].isLetter()) {
                while (pos < s.length && s[pos].isLetter()) pos++
                val func = s.substring(startPos, pos)
                val arg = parseFactor()
                x = when (func) {
                    "sqrt" -> sqrt(arg)
                    "sin" -> sin(Math.toRadians(arg))
                    "cos" -> cos(Math.toRadians(arg))
                    else -> throw IllegalArgumentException("Unknown function: $func")
                }
            } else {
                throw IllegalArgumentException("Invalid syntax at position $pos")
            }
            while (pos < s.length && s[pos] == '%') {
                val next = if (pos + 1 < s.length) s[pos + 1] else '\u0000'
                if (next.isDigit() || next == '(' || next == '.' || next.isLetter()) {
                    break // Binary modulo operator handled by parseTerm()
                }
                pos++
                x /= 100.0
            }
            if (pos < s.length && s[pos] == '^') {
                pos++
                x = x.pow(parseFactor())
            }
            return x
        }
    }
}
