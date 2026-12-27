package com.ikykalok.skydive.core.commands

/**
 * Multi-language Instant Zero-LLM Command Grammar (`SkyDive v1.0.4`):
 * ULTRA-STRICT RULE:
 * InstantCommands ONLY executes tiny, single-intent atomic commands (<= 3 words for open,
 * zero multi-step connectors). EVERY compound, Hindi/Hinglish multi-clause, or search/type/
 * navigate instruction (e.g. "Open YouTube and search Total Gaming", "YouTube kholo aur
 * Total Gaming search karo", "Chrome open karo, naya tab kholo aur weather search karo")
 * returns `null` so 100% goes straight to the Full Autonomous Multi-Step AI Planner!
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

        // Any connector, multi-step verb, Hindi postposition, or punctuation -> Full AI Planner!
        private val taskyConnectorRegex = Regex(
            """\b(?:and|then|after|before|until|while|into|onto|with|for|from|aur|phir|fir|uske\s+baad|ke\s+baad|par|pe|mein|me|ko|karke|kar\s+ke|karo\s+aur|search|find|dhundo|khojo|play|chalao|type|likho|send|bhejo|tab|naya|new|check|dekho|batao|weather|score|news|message|msg|call|email|download|install|order|buy|book|click|tap|press|select|choose|open\s+kar|scroll|read|summarize|explain|what|how|why|who|where|kya|kaise)\b|[,;!?]|और|फिर|बाद|खोजो|सर्च|टैब|बजाओ|भेजो|लिखो|देखो|बताओ|क्या|कैसे""",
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
        private val openHindiSuffixRegex = Regex("""^(.+?)\s+(?:kholo|khol|खोलो)$""", RegexOption.IGNORE_CASE)
        private val typeRegex = Regex("""^(?:type|write|likho)\s+(.+)$""", RegexOption.IGNORE_CASE)
        private val tapNumberRegex = Regex("""^(?:tap|click|press)\s+(?:number\s+)?#?([1-9]\d?)$""", RegexOption.IGNORE_CASE)
        private val gridRegex = Regex("""^(?:show\s+grid|grid|grid\s+dikhao)\s*([1-9]*)$""", RegexOption.IGNORE_CASE)
        private val domainRegex = Regex("""^[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)+(?:[/?#].*)?$""")

        private val hindiAppAliases = mapOf(
            "यूट्यूब" to "YouTube",
            "youtube" to "YouTube",
            "क्रोम" to "Chrome",
            "इंस्टाग्राम" to "Instagram",
            "इंस्टा" to "Instagram",
            "व्हाट्सएप" to "WhatsApp",
            "वाट्सएप" to "WhatsApp",
            "व्हाट्सऐप" to "WhatsApp",
            "सेटिंग्स" to "Settings",
            "सेटिंग" to "Settings",
            "प्ले स्टोर" to "Play Store",
            "गूगल" to "Google",
            "मैप्स" to "Maps",
            "गूगल मैप्स" to "Maps",
            "कैमरा" to "Camera",
            "गैलरी" to "Gallery",
            "जीमेल" to "Gmail",
            "टेलीग्राम" to "Telegram",
            "स्पॉटिफाई" to "Spotify"
        )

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

    fun normalizeAppAlias(name: String): String =
        hindiAppAliases[name.trim().lowercase()] ?: name.trim()

    fun looksCompoundOrTasky(input: String): Boolean {
        val trimmed = input.trim()
        if (taskyConnectorRegex.containsMatchIn(trimmed)) return true
        val words = trimmed.split(Regex("""\s+""")).filter { it.isNotEmpty() }
        return words.size >= 4
    }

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

        LocalTools.tryEvalMath(rawTrim)?.let { answer ->
            return listOf(AgentCommand.Done(answer, "done \"$answer\""))
        }

        val cleaned = politePrefix.replace(rawTrim.trimEnd('.', '!', '।', '。'), "").trim()
        if (cleaned.isEmpty()) return null
        val lower = cleaned.lowercase()
        val cx = screenWidth / 2f
        val cy = screenHeight / 2f

        if (lower in stopPhrases) return listOf(AgentCommand.Stop("stop"))

        // If it looks compound or 4+ words, NEVER match instant commands (even if it starts with "open")
        if (looksCompoundOrTasky(cleaned) && lower !in setOf("show numbers", "hide numbers", "show grid", "hide grid", "grid click")) {
            return null
        }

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

        repeatRegex.matchEntire(lower)?.let { m ->
            val prev = lastScroll ?: return null
            if (nowMs - prev.first > REPEAT_WINDOW_MS) return null
            val phrase = m.groupValues[1]
            val scale = if ("little" in phrase || "tiny" in phrase || "thoda" in phrase) 0.5f else 1.0f
            val dy = prev.third * scale
            lastScroll = Triple(nowMs, 0f, dy)
            return listOf(AgentCommand.Scroll(cx, cy, 0f, dy, "scroll $cx $cy 0 $dy"))
        }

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

        if (lower in setOf("tap", "click")) return listOf(AgentCommand.Tap(cx, cy, "tap $cx $cy"))
        if (lower in setOf("double tap", "double click")) return listOf(AgentCommand.DoubleTap(cx, cy, "double $cx $cy"))
        if (lower in setOf("long press", "hold")) return listOf(AgentCommand.LongPress(cx, cy, "longpress $cx $cy"))

        // Atomic single open ONLY (1-2 word target, zero tasky connectors)
        val withoutLeadingOpen = openRegex.matchEntire(cleaned)?.groupValues?.getOrNull(1)?.trim()
            ?: openHindiSuffixRegex.matchEntire(cleaned)?.groupValues?.getOrNull(1)?.trim()
        if (withoutLeadingOpen != null) {
            var target = withoutLeadingOpen.removeSurrounding("\"").trim()
            target = target.replace(Regex("""^(?:the|my)\s+""", RegexOption.IGNORE_CASE), "")
            target = target.replace(Regex("""\s+(?:app|application)$""", RegexOption.IGNORE_CASE), "").trim()
            if (target.endsWith(".") && !target.endsWith("..")) target = target.dropLast(1).trim()
            if (target.isEmpty() || looksCompoundOrTasky(target)) return null
            target = normalizeAppAlias(target)
            if (target.startsWith("mailto:", true) || target.startsWith("http://", true) || target.startsWith("https://", true)) {
                return listOf(AgentCommand.OpenTarget(target, "open \"$target\""))
            }
            if (domainRegex.matches(target)) return listOf(AgentCommand.OpenTarget("https://$target", "open \"https://$target\""))
            if (target.length in 1..30 && target.split(Regex("""\s+""")).size <= 2) {
                return listOf(AgentCommand.OpenTarget(target, "open \"$target\""))
            }
            return null
        }

        typeRegex.matchEntire(cleaned)?.let { m ->
            val text = m.groupValues[1].trim().removeSurrounding("\"")
            if (text.isNotEmpty() && text.length <= 40) {
                return listOf(AgentCommand.TypeText(text, "type \"$text\""))
            }
        }
        return null
    }

    fun fuzzyMatchApp(query: String, installedApps: List<Pair<String, String>>): Pair<String, String>? {
        val q = normalizeAppAlias(query).trim().lowercase()
        if (q.isEmpty()) return null
        return installedApps.firstOrNull { it.second.lowercase() == q }
            ?: installedApps.firstOrNull { it.second.lowercase().startsWith(q) }
            ?: installedApps.firstOrNull { it.second.lowercase().contains(q) }
            ?: installedApps.firstOrNull { it.first.lowercase().contains(q) }
    }
}
