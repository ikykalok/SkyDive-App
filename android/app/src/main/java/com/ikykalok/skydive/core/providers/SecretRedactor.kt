package com.ikykalok.skydive.core.providers

/**
 * Scrubs API keys, Authorization headers, query credentials, JWTs, and common
 * token shapes from error messages, logs, and run history.
 */
object SecretRedactor {
    private const val MARK = "[redacted]"
    private const val MIN_SECRET_LEN = 6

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
            val s = secret.trim()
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
