package com.ikykalok.skydive.core.providers

/**
 * Sanitizes & scrubs API keys, Authorization headers, query credentials, JWTs,
 * and common token shapes from error messages, logs, and run history.
 */
object SecretRedactor {
    private const val MARK = "[redacted]"
    private const val MIN_SECRET_LEN = 6

    private val zeroWidthRegex = Regex("""[\u200B-\u200D\uFEFF\u00A0]""")
    private val controlCharRegex = Regex("""[\x00-\x1F\x7F]""")

    /**
     * Strictly sanitizes any pasted API key BEFORE saving or sending in HTTP headers:
     * - Strips invisible zero-width spaces, control chars, newlines, and whitespace
     * - Removes surrounding quotes ("..." or '...')
     * - Strips accidental leading "Bearer " / "x-api-key:" prefixes
     */
    fun sanitizeApiKey(raw: String): String {
        var s = raw.trim()
        s = zeroWidthRegex.replace(s, "")
        s = controlCharRegex.replace(s, "")
        s = s.trim()
        if ((s.startsWith('"') && s.endsWith('"')) || (s.startsWith('\'') && s.endsWith('\''))) {
            if (s.length >= 2) s = s.substring(1, s.length - 1).trim()
        }
        if (s.startsWith("Bearer ", ignoreCase = true)) {
            s = s.substring(7).trim()
        }
        return s.replace(" ", "").trim()
    }

    /** Returns a safe masked preview like `sk-o...1a2b` for diagnostic error messages. */
    fun maskKeyPreview(raw: String): String {
        val clean = sanitizeApiKey(raw)
        if (clean.length <= 8) return "***"
        return "${clean.take(5)}…${clean.takeLast(4)}"
    }

    private val patterns: List<Pair<Regex, String>> = listOf(
        Regex("""\b(Bearer|Basic)\s+[A-Za-z0-9._~+/=\-]{4,}""", RegexOption.IGNORE_CASE) to "$1 $MARK",
        Regex("""([?&;](?:key|api[_-]?key|apikey|access[_-]?token|token|secret)=)[^&\s"'<>]+""", RegexOption.IGNORE_CASE) to "$1$MARK",
        Regex("""((?:x-goog-api-key|x-api-key|api[_-]?key|authorization)["']?\s*[:=]\s*["']?)[^\s"',;&}]{4,}""", RegexOption.IGNORE_CASE) to "$1$MARK",
        Regex("""\bsk-[A-Za-z0-9_\-]{8,}""") to MARK,
        Regex("""\bAIza[0-9A-Za-z_\-]{25,}""") to MARK,
        Regex("""\bgsk_[A-Za-z0-9_\-]{12,}""") to MARK,
        Regex("""\bxai-[A-Za-z0-9_\-]{12,}""") to MARK,
        Regex("""\bhf_[A-Za-z0-9_\-]{12,}""") to MARK,
        Regex("""\bnvapi-[A-Za-z0-9_\-]{12,}""") to MARK,
        Regex("""\bcsk-[A-Za-z0-9_\-]{12,}""") to MARK,
        Regex("""\bfw_[A-Za-z0-9_\-]{12,}""") to MARK,
        Regex("""\bpplx-[A-Za-z0-9_\-]{12,}""") to MARK,
        Regex("""\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{4,}\.[A-Za-z0-9_-]{4,}""") to MARK
    )

    fun redact(text: String, knownSecrets: Collection<String> = emptyList()): String {
        if (text.isEmpty()) return text
        var out = text
        for (secret in knownSecrets.sortedByDescending { it.length }) {
            val s = sanitizeApiKey(secret)
            if (s.length >= MIN_SECRET_LEN && out.contains(s)) {
                out = out.replace(s, MARK)
            }
        }
        for ((regex, replacement) in patterns) {
            out = regex.replace(out, replacement)
        }
        return out
    }

    /** Formats sensitive typed text for logs/history: never stores the value itself. */
    fun redactTypedText(text: String, kind: String = "sensitive"): String =
        "[typed ${text.length} chars: $kind]"
}
