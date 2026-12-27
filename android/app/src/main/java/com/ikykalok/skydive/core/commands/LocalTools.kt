package com.ikykalok.skydive.core.commands

import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import java.util.Locale

/**
 * Instant zero-API local tools (ported from Valen-Team/open-skydive):
 * - Safe recursive-descent arithmetic evaluator ("what is 45 * 8 + 27")
 * - Android Calendar Draft extractor via Intent.ACTION_INSERT (opens Calendar for user review — zero sensitive perms!)
 */
object LocalTools {

    private val mathPrefixRegex = Regex(
        """^(?:what(?:'s|\s+is)\s+|calculate\s+|compute\s+|eval\s+|solve\s+)?([0-9+\-*/().\s×÷]+?)\s*[=?]?$""",
        RegexOption.IGNORE_CASE
    )
    private val hasOperatorRegex = Regex("""[+\-*/×÷]""")

    /** Evaluates plain arithmetic offline without any LLM call; returns null if not a math expression. */
    fun tryEvalMath(input: String): String? {
        val trimmed = input.trim().trimEnd('?')
        val m = mathPrefixRegex.matchEntire(trimmed) ?: return null
        val exprRaw = m.groupValues[1].trim()
        if (!hasOperatorRegex.containsMatchIn(exprRaw)) return null
        if (!exprRaw.any { it.isDigit() }) return null
        val expr = exprRaw.replace('×', '*').replace('÷', '/').replace(" ", "")
        return runCatching {
            val value = MathParser(expr).parse()
            if (!value.isFinite()) return@runCatching null
            val formatted = if (value % 1.0 == 0.0 && kotlin.math.abs(value) < 1e14) {
                value.toLong().toString()
            } else {
                String.format(Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')
            }
            "$exprRaw = $formatted"
        }.getOrNull()
    }

    /** Creates an editable Android Calendar event draft (user confirms inside Calendar app). */
    fun openCalendarDraft(context: Context, title: String, description: String = "", startMs: Long = System.currentTimeMillis() + 3_600_000L): Boolean {
        return runCatching {
            val intent = Intent(Intent.ACTION_INSERT).apply {
                data = CalendarContract.Events.CONTENT_URI
                putExtra(CalendarContract.Events.TITLE, title.trim().ifBlank { "SkyDive Reminder" })
                if (description.isNotBlank()) putExtra(CalendarContract.Events.DESCRIPTION, description.take(500))
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, startMs + 3_600_000L)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    private class MathParser(private val s: String) {
        private var pos = 0

        fun parse(): Double {
            val v = parseExpr()
            if (pos != s.length) throw IllegalArgumentException("Unexpected char at $pos")
            return v
        }

        private fun parseExpr(): Double {
            var x = parseTerm()
            while (pos < s.length) {
                when (s[pos]) {
                    '+' -> { pos++; x += parseTerm() }
                    '-' -> { pos++; x -= parseTerm() }
                    else -> return x
                }
            }
            return x
        }

        private fun parseTerm(): Double {
            var x = parseFactor()
            while (pos < s.length) {
                when (s[pos]) {
                    '*' -> { pos++; x *= parseFactor() }
                    '/' -> { pos++; val d = parseFactor(); if (d == 0.0) throw ArithmeticException("div0"); x /= d }
                    else -> return x
                }
            }
            return x
        }

        private fun parseFactor(): Double {
            if (pos >= s.length) throw IllegalArgumentException("EOF")
            return when {
                s[pos] == '+' -> { pos++; parseFactor() }
                s[pos] == '-' -> { pos++; -parseFactor() }
                s[pos] == '(' -> {
                    pos++
                    val x = parseExpr()
                    if (pos >= s.length || s[pos] != ')') throw IllegalArgumentException("Missing )")
                    pos++
                    x
                }
                else -> {
                    val start = pos
                    while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
                    if (start == pos) throw IllegalArgumentException("Expected number")
                    s.substring(start, pos).toDouble()
                }
            }
        }
    }
}
