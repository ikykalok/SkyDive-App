package com.ikykalok.skydive.core.commands

/**
 * Zero-LLM instant command grammar (~10–25ms local match).
 * Supports English + common Hindi/Hinglish voice phrases, repeats within 15s,
 * fuzzy installed-app opening, URL auto-https, and mailto: links.
 */
class InstantCommands {
    private var lastScroll: Triple<Long, Float, Float>? = null // (timestampMs, dx, dy)

    companion object {
        const val REPEAT_WINDOW_MS = 15_000L
        const val NOTCH_PX = 240f
        const val DEFAULT_NOTCHES = 2

        private val politePrefix = Regex("""^(?:please\s+|hey\s+skydive[,\s]+|skydive[,\s]+|can\s+you\s+|could\s+you\s+)+""", RegexOption.IGNORE_CASE)
        private val scrollRegex = Regex("""^(?:scroll|go|swipe)\s+(up|down|neeche|niche|upar|ooper)(?:\s+(?:by\s+)?(\d{1,2})|\s+(a\s+(?:little\s+)?bit|a\s+little|thoda|more|a\s+lot))?$""", RegexOption.IGNORE_CASE)
        private val scrollReverseRegex = Regex("""^(neeche|niche|upar|ooper|up|down)\s+(?:scroll|swipe|karo|jao)$""", RegexOption.IGNORE_CASE)
        private val repeatRegex = Regex("""^(again|once\s+more|one\s+more\s+time|keep\s+scrolling|aur|phir\s+se|a\s+(?:little|tiny)(?:\s+bit)?\s+more|thoda\s+aur)$""", RegexOption.IGNORE_CASE)
        private val openRegex = Regex("""^(?:open|launch|kholo|start)\s+(.+)$""", RegexOption.IGNORE_CASE)
        private val typeRegex = Regex("""^(?:type|write|likho)\s+(.+)$""", RegexOption.IGNORE_CASE)
        private val domainRegex = Regex("""^[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)+(?:[/?#].*)?$""")
    }

    fun match(
        input: String,
        screenWidth: Int = 1080,
        screenHeight: Int = 2400,
        nowMs: Long = System.currentTimeMillis()
    ): List<AgentCommand>? {
        val cleaned = politePrefix.replace(input.trim().trimEnd('.', '!'), "").trim()
        if (cleaned.isEmpty()) return null
        val lower = cleaned.lowercase()
        val cx = screenWidth / 2f
        val cy = screenHeight / 2f

        // Instant stop/cancel
        if (lower in setOf("stop", "cancel", "ruk jao", "ruko", "band karo")) {
            return listOf(AgentCommand.Stop("stop"))
        }

        // System navigation
        if (lower in setOf("go back", "back", "piche jao", "peeche jao", "wapas jao")) {
            return listOf(AgentCommand.SystemAction("back", "back"))
        }
        if (lower in setOf("go home", "home", "home screen")) {
            return listOf(AgentCommand.SystemAction("home", "home"))
        }
        if (lower in setOf("recent apps", "recents", "switch apps", "app switcher")) {
            return listOf(AgentCommand.SystemAction("recents", "recents"))
        }
        if (lower in setOf("open notifications", "notifications", "show notifications")) {
            return listOf(AgentCommand.SystemAction("notifications", "notifications"))
        }

        // Scroll repeats within 15s
        repeatRegex.matchEntire(lower)?.let { m ->
            val prev = lastScroll ?: return null
            if (nowMs - prev.first > REPEAT_WINDOW_MS) return null
            val phrase = m.groupValues[1]
            val scale = if ("little" in phrase || "tiny" in phrase || "thoda" in phrase) 0.5f else 1.0f
            val dy = prev.third * scale
            lastScroll = Triple(nowMs, 0f, dy)
            return listOf(AgentCommand.Scroll(cx, cy, 0f, dy, "scroll $cx $cy 0 $dy"))
        }

        // Scroll up/down [N]
        scrollRegex.matchEntire(lower)?.let { m ->
            val dir = m.groupValues[1]
            val countStr = m.groupValues[2]
            val qual = m.groupValues[3]
            val down = dir in setOf("down", "neeche", "niche")
            val multiplier = when {
                countStr.isNotEmpty() -> countStr.toIntOrNull()?.coerceIn(1, 10) ?: DEFAULT_NOTCHES
                qual.contains("little") || qual.contains("bit") || qual.contains("thoda") -> 1
                qual.contains("lot") -> 5
                else -> DEFAULT_NOTCHES
            }
            val dy = (if (down) 1f else -1f) * multiplier * NOTCH_PX
            lastScroll = Triple(nowMs, 0f, dy)
            return listOf(AgentCommand.Scroll(cx, cy, 0f, dy, "scroll $cx $cy 0 $dy"))
        }

        // Reverse Hinglish scroll ("neeche scroll", "upar jao")
        scrollReverseRegex.matchEntire(lower)?.let { m ->
            val dir = m.groupValues[1]
            val down = dir in setOf("down", "neeche", "niche")
            val dy = (if (down) 1f else -1f) * DEFAULT_NOTCHES * NOTCH_PX
            lastScroll = Triple(nowMs, 0f, dy)
            return listOf(AgentCommand.Scroll(cx, cy, 0f, dy, "scroll $cx $cy 0 $dy"))
        }

        // Basic center taps (handy when user points manually or tests)
        if (lower in setOf("tap", "click")) {
            return listOf(AgentCommand.Tap(cx, cy, "tap $cx $cy"))
        }
        if (lower in setOf("double tap", "double click")) {
            return listOf(AgentCommand.DoubleTap(cx, cy, "double $cx $cy"))
        }
        if (lower in setOf("long press", "hold")) {
            return listOf(AgentCommand.LongPress(cx, cy, "longpress $cx $cy"))
        }

        // Type literal text
        typeRegex.matchEntire(cleaned)?.let { m ->
            val text = m.groupValues[1].trim().removeSurrounding("\"")
            if (text.isNotEmpty()) {
                return listOf(AgentCommand.TypeText(text, "type \"$text\""))
            }
        }

        // Open app / URL / mailto
        openRegex.matchEntire(cleaned)?.let { m ->
            var target = m.groupValues[1].trim().removeSurrounding("\"")
            // Strip spoken trailing period from domains
            if (target.endsWith(".") && !target.endsWith("..")) {
                target = target.dropLast(1).trim()
            }
            // Reject multi-clause tasks like "open WhatsApp and message mom"
            if (Regex("""\b(and|then|to|with|for|aur|phir)\b""", RegexOption.IGNORE_CASE).containsMatchIn(target)) {
                return null
            }
            if (target.startsWith("mailto:", ignoreCase = true) ||
                target.startsWith("http://", ignoreCase = true) ||
                target.startsWith("https://", ignoreCase = true)
            ) {
                return listOf(AgentCommand.OpenTarget(target, "open \"$target\""))
            }
            if (domainRegex.matches(target)) {
                val url = "https://$target"
                return listOf(AgentCommand.OpenTarget(url, "open \"$url\""))
            }
            if (target.length in 1..40 && target.split(" ").size <= 4) {
                return listOf(AgentCommand.OpenTarget(target, "open \"$target\""))
            }
        }

        return null
    }

    /** Fuzzy-matches a spoken app name against installed launcher apps (label or package). */
    fun fuzzyMatchApp(query: String, installedApps: List<Pair<String, String>>): Pair<String, String>? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        // 1. Exact label match
        installedApps.firstOrNull { it.second.lowercase() == q }?.let { return it }
        // 2. Prefix label match
        installedApps.firstOrNull { it.second.lowercase().startsWith(q) }?.let { return it }
        // 3. Contains label match
        installedApps.firstOrNull { it.second.lowercase().contains(q) }?.let { return it }
        // 4. Package name match
        return installedApps.firstOrNull { it.first.lowercase().contains(q) }
    }
}
