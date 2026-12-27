package com.ikykalok.skydive.core.commands

/**
 * Multi-language Instant Zero-LLM Command Grammar (<25ms) modeled cleanly after `freefall-main`:
 * STRICT RULE: InstantCommands MUST ONLY match pure single-intent atomic commands
 * (e.g. "open youtube", "scroll down", "go back", "stop").
 * Any compound / multi-step prompt (containing "and", "then", "aur", "phir", "search",
 * "tab", "play", "type", commas, or >4 words) returns null so 100% goes to the Full
 * Multi-Step AI Planner!
 */
class InstantCommands {
    private var lastScroll: Triple<Long, Float, Float>? = null

    companion object {
        const val REPEAT_WINDOW_MS = 15_000L
        const val NOTCH_PX = 240f
        const val DEFAULT_NOTCHES = 2

        private val politePrefix = Regex(
            """^(?:please\s+|hey\s+skydive[,\s]+|skydive[,\s]+|can\s+you\s+|could\s+you\s+)+""",
            RegexOption.IGNORE_CASE
        )

        // Words/punctuation that indicate a multi-step task -> ALWAYS send to Full AI Planner!
        private val taskyConnectorRegex = Regex(
            """\b(?:and|then|after|before|until|while|into|onto|with|for|from|aur|phir|fir|uske\s+baad|par|pe|mein|me|ko|karke|kar\s+ke|search|find|dhundo|khojo|play|chalao|type|likho|send|bhejo|tab|naya|new|check|dekho|batao|weather|score|message|msg|call|email|download|install|order|buy|book|open\s+kar|click|tap|press|select|choose|scroll)\b|[,;!?]|और|फिर|बाद|खोजो|सर्च|टैब|बजाओ|भेजो|लिखो|देखो""",
            RegexOption.IGNORE_CASE
        )

        private val scrollRegex = Regex(
            """^(?:scroll|go|swipe)\s+(up|down|neeche|niche|upar|ooper)(?:\s+(?:by\s+)?(\d{1,2})|\s+(a\s+(?:little\s+)?bit|a\s+little|thoda|more|a\s+lot))?$""",
            RegexOption.IGNORE_CASE
        )
        private val scrollReverseRegex = Regex(
            """^(neeche|niche|upar|ooper|up|down)\s+(?:scroll|swipe|karo|jao)$""",
            RegexOption.IGNORE_CASE
        )
        private val repeatRegex = Regex(
            """^(again|once\s+more|one\s+more\s+time|keep\s+scrolling|aur|phir\s+se|a\s+(?:little|tiny)(?:\s+bit)?\s+more|thoda\s+aur)$""",
            RegexOption.IGNORE_CASE
        )
        private val openRegex = Regex("""^(?:open|launch|start)\s+(.+)$""", RegexOption.IGNORE_CASE)
        private val openHindiSuffixRegex = Regex("""^(.+?)\s+(?:kholo|khol|open\s+karo|chalao)$""", RegexOption.IGNORE_CASE)
        private val typeRegex = Regex("""^(?:type|write|likho)\s+(.+)$""", RegexOption.IGNORE_CASE)
        private val tapNumberRegex = Regex("""^(?:tap|click|press)\s+(?:number\s+)?#?([1-9]\d?)$""", RegexOption.IGNORE_CASE)
        private val gridRegex = Regex("""^(?:show\s+grid|grid|grid\s+dikhao)\s*([1-9]*)$""", RegexOption.IGNORE_CASE)
        private val domainRegex = Regex("""^[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)+(?:[/?#].*)?$""")

        private val stopPhrases = setOf(
            "stop", "cancel", "ruk jao", "ruko", "band karo",
            "parar", "arrête", "stopp", "ferma", "остановись",
            "توقف", "停止", "中止", "멈춰", "থামো", "detente"
        )
        private val scrollDownPhrases = setOf(
            "scroll down", "baja", "descends", "nach unten scrollen", "scendi",
            "role para baixo", "مرر للأسفل", "向下滚动", "下にスクロール", "아래로 스크롤",
            "নিচে স্ক্রল করো", "прокрути вниз", "scroll omlaag"
        )
        private val scrollUpPhrases = setOf(
            "scroll up", "sube", "monte", "nach oben scrollen", "sali",
            "role para cima", "مرر للأعلى", "向上滚动", "上にスクロール", "위로 스크롤",
            "উপরে স্ক্রল করো", "прокрути вверх", "scroll omhoog"
        )
    }

    fun looksCompoundOrTasky(input: String): Boolean =
        taskyConnectorRegex.containsMatchIn(input) || input.count { it == ',' } > 0

    fun match(
        input: String,
        screenWidth: Int = 1080,
        screenHeight: Int = 2400,
        nowMs: Long = System.currentTimeMillis(),
        gridActive: Boolean = false
    ): List<AgentCommand>? {
        val rawTrim = input.trim()
        if (rawTrim.startsWith("/")) {
            val parts = rawTrim.removePrefix("/").trim().split(" ", limit = 2)
            return listOf(AgentCommand.SlashCommand(parts[0].lowercase(), parts.getOrNull(1)?.trim().orEmpty(), rawTrim))
        }

        // Zero-API arithmetic math tool ("what is 45 * 8 + 27")
        LocalTools.tryEvalMath(rawTrim)?.let { answer ->
            return listOf(AgentCommand.Done(answer, "done \"$answer\""))
        }

        val cleaned = politePrefix.replace(rawTrim.trimEnd('.', '!', '।', '。'), "").trim()
        if (cleaned.isEmpty()) return null
        val lower = cleaned.lowercase()
        val cx = screenWidth / 2f
        val cy = screenHeight / 2f

        if (lower in stopPhrases) return listOf(AgentCommand.Stop("stop"))

        // Recursive 3x3 Aiming Grid commands
        if (lower in setOf("hide grid", "grid off", "grid hatao", "关闭网格", "隐藏网格")) {
            return listOf(AgentCommand.HideGrid("hide grid"))
        }
        if (lower in setOf("grid click", "click grid", "tap grid", "点击网格")) {
            return listOf(AgentCommand.GridClick("grid click"))
        }
        gridRegex.matchEntire(lower)?.let { m ->
            val digits = m.groupValues[1]
            return listOf(AgentCommand.ShowGrid(digits, "show grid $digits".trim()))
        }
        if (gridActive && Regex("""^[1-9]{1,4}$""").matches(lower)) {
            return listOf(AgentCommand.ShowGrid(lower, "grid $lower"))
        }

        // Numbered Controls Overlay commands (1..48)
        if (lower in setOf("show numbers", "show the numbers", "numbers on", "number dikhao", "显示编号")) {
            return listOf(AgentCommand.ShowNumbers("show numbers"))
        }
        if (lower in setOf("hide numbers", "hide the numbers", "numbers off", "number hatao", "隐藏编号")) {
            return listOf(AgentCommand.HideNumbers("hide numbers"))
        }
        tapNumberRegex.matchEntire(lower)?.let { m ->
            val num = m.groupValues[1].toIntOrNull() ?: return null
            return listOf(AgentCommand.PressElement(num, "press #$num"))
        }

        // Atomic System navigation
        if (lower in setOf("go back", "back", "piche jao", "peeche jao", "wapas jao", "atrás", "retour", "zurück")) {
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

        // Multilingual exact scroll phrases
        if (lower in scrollDownPhrases) {
            val dy = DEFAULT_NOTCHES * NOTCH_PX
            lastScroll = Triple(nowMs, 0f, dy)
            return listOf(AgentCommand.Scroll(cx, cy, 0f, dy, "scroll $cx $cy 0 $dy"))
        }
        if (lower in scrollUpPhrases) {
            val dy = -DEFAULT_NOTCHES * NOTCH_PX
            lastScroll = Triple(nowMs, 0f, dy)
            return listOf(AgentCommand.Scroll(cx, cy, 0f, dy, "scroll $cx $cy 0 $dy"))
        }

        // Repeat within 15s
        repeatRegex.matchEntire(lower)?.let { m ->
            val prev = lastScroll ?: return null
            if (nowMs - prev.first > REPEAT_WINDOW_MS) return null
            val phrase = m.groupValues[1]
            val scale = if ("little" in phrase || "tiny" in phrase || "thoda" in phrase) 0.5f else 1.0f
            val dy = prev.third * scale
            lastScroll = Triple(nowMs, 0f, dy)
            return listOf(AgentCommand.Scroll(cx, cy, 0f, dy, "scroll $cx $cy 0 $dy"))
        }

        // Scroll regex (English + Hinglish)
        scrollRegex.matchEntire(lower)?.let { m ->
            val dir = m.groupValues[1]
            val countStr = m.groupValues[2]
            val qual = m.groupValues[3]
            val down = dir in setOf("down", "neeche", "niche")
            val mult = when {
                countStr.isNotEmpty() -> countStr.toIntOrNull()?.coerceIn(1, 10) ?: DEFAULT_NOTCHES
                qual.contains("little") || qual.contains("bit") || qual.contains("thoda") -> 1
                qual.contains("lot") -> 5
                else -> DEFAULT_NOTCHES
            }
            val dy = (if (down) 1f else -1f) * mult * NOTCH_PX
            lastScroll = Triple(nowMs, 0f, dy)
            return listOf(AgentCommand.Scroll(cx, cy, 0f, dy, "scroll $cx $cy 0 $dy"))
        }

        scrollReverseRegex.matchEntire(lower)?.let { m ->
            val down = m.groupValues[1] in setOf("down", "neeche", "niche")
            val dy = (if (down) 1f else -1f) * DEFAULT_NOTCHES * NOTCH_PX
            lastScroll = Triple(nowMs, 0f, dy)
            return listOf(AgentCommand.Scroll(cx, cy, 0f, dy, "scroll $cx $cy 0 $dy"))
        }

        // Atomic center tap / long press
        if (lower in setOf("tap", "click")) return listOf(AgentCommand.Tap(cx, cy, "tap $cx $cy"))
        if (lower in setOf("double tap", "double click")) return listOf(AgentCommand.DoubleTap(cx, cy, "double $cx $cy"))
        if (lower in setOf("long press", "hold")) return listOf(AgentCommand.LongPress(cx, cy, "longpress $cx $cy"))

        // If ANYTHING looks multi-step or tasky -> route directly to Full Multi-Step AI Planner!
        val withoutLeadingOpen = openRegex.matchEntire(cleaned)?.groupValues?.getOrNull(1)?.trim()
            ?: openHindiSuffixRegex.matchEntire(cleaned)?.groupValues?.getOrNull(1)?.trim()
        if (withoutLeadingOpen != null) {
            if (looksCompoundOrTasky(withoutLeadingOpen)) return null
            var target = withoutLeadingOpen.removeSurrounding("\"").trim()
            target = target.replace(Regex("""^(?:the|my)\s+""", RegexOption.IGNORE_CASE), "")
            target = target.replace(Regex("""\s+(?:app|application)$""", RegexOption.IGNORE_CASE), "").trim()
            if (target.endsWith(".") && !target.endsWith("..")) target = target.dropLast(1).trim()
            if (target.isEmpty()) return null
            if (target.startsWith("mailto:", true) || target.startsWith("http://", true) || target.startsWith("https://", true)) {
                return listOf(AgentCommand.OpenTarget(target, "open \"$target\""))
            }
            if (domainRegex.matches(target)) return listOf(AgentCommand.OpenTarget("https://$target", "open \"https://$target\""))
            if (target.length in 1..40 && target.split(Regex("""\s+""")).size <= 3) {
                return listOf(AgentCommand.OpenTarget(target, "open \"$target\""))
            }
            return null
        }

        // Atomic "type <text>" ONLY when no multi-step words remain after type (e.g. skip "type X and press send")
        if (!looksCompoundOrTasky(cleaned)) {
            typeRegex.matchEntire(cleaned)?.let { m ->
                val text = m.groupValues[1].trim().removeSurrounding("\"")
                if (text.isNotEmpty() && text.length <= 60) {
                    return listOf(AgentCommand.TypeText(text, "type \"$text\""))
                }
            }
        }
        return null
    }

    fun fuzzyMatchApp(query: String, installedApps: List<Pair<String, String>>): Pair<String, String>? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        return installedApps.firstOrNull { it.second.lowercase() == q }
            ?: installedApps.firstOrNull { it.second.lowercase().startsWith(q) }
            ?: installedApps.firstOrNull { it.second.lowercase().contains(q) }
            ?: installedApps.firstOrNull { it.first.lowercase().contains(q) }
    }
}
