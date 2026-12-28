package com.ikykalok.skydive.core.commands

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

sealed class DeepLinkAction {
    abstract val label: String
    abstract val targetPackage: String?
    abstract val remainingPrompt: String?

    data class YouTubeSearch(
        val query: String,
        override val remainingPrompt: String? = null
    ) : DeepLinkAction() {
        override val label: String = "YouTube: \"$query\""
        override val targetPackage: String = "com.google.android.youtube"
        fun searchUri(): String = "https://www.youtube.com/results?search_query=${urlEncode(query)}"
    }

    data class WebSearch(
        val query: String,
        val preferChrome: Boolean = true,
        override val remainingPrompt: String? = null
    ) : DeepLinkAction() {
        override val label: String = if (preferChrome) "Chrome: \"$query\"" else "Search: \"$query\""
        override val targetPackage: String? = if (preferChrome) "com.android.chrome" else null
        fun searchUrl(): String = "https://www.google.com/search?q=${urlEncode(query)}"
    }

    data class OpenUrl(
        val url: String,
        override val remainingPrompt: String? = null
    ) : DeepLinkAction() {
        override val label: String = "Open $url"
        override val targetPackage: String? = null
    }

    data class SystemSettings(
        val settingsAction: String,
        val title: String,
        override val remainingPrompt: String? = null
    ) : DeepLinkAction() {
        override val label: String = "$title Settings"
        override val targetPackage: String = "com.android.settings"
    }

    data class AppSearch(
        val packageName: String,
        val appTitle: String,
        val query: String,
        override val remainingPrompt: String? = null
    ) : DeepLinkAction() {
        override val label: String = "$appTitle: \"$query\""
        override val targetPackage: String = packageName
    }

    companion object {
        internal fun urlEncode(value: String): String =
            URLEncoder.encode(value, StandardCharsets.UTF_8.name())
    }
}

/**
 * Safe Android Deep-Link Fast-Path Router (`SkyDive v1.0.5`).
 * Converts multi-step open+search intents ("YouTube kholo aur Total Gaming search karo")
 * into 1 instant native Android Intent (~300ms, saving 4-6 LLM round-trips!), while keeping any
 * remaining follow-up steps ("aur pehla video play karo") queued seamlessly for the AI Planner!
 *
 * Strictly safe: never auto-places calls, sends messages/emails, or runs payments.
 */
object DeepLinkRouter {

    const val ACTION_WIFI_SETTINGS = "android.settings.WIFI_SETTINGS"
    const val ACTION_BLUETOOTH_SETTINGS = "android.settings.BLUETOOTH_SETTINGS"
    const val ACTION_DISPLAY_SETTINGS = "android.settings.DISPLAY_SETTINGS"
    const val ACTION_SOUND_SETTINGS = "android.settings.SOUND_SETTINGS"
    const val ACTION_BATTERY_SAVER_SETTINGS = "android.settings.BATTERY_SAVER_SETTINGS"

    private val stripPolitePrefix = Regex(
        """^(?:please|pls|plz|hey\s+skydive|skydive|brother|bhai|yaar|zara|can\s+you|could\s+you)\s+""",
        RegexOption.IGNORE_CASE
    )

    private val ytOpenAndSearchRegex = Regex(
        """^(?:open|launch|start|go\s+to)?\s*youtube(?:\s+(?:kholo|open\s+karo|chalao|pe|par|mein|me))?\s*(?:,|and|&|aur|then|phir|uske\s+baad|pe|par|mein|me)?\s*(?:search|find|look\s+up|dhundo|search\s+karo|nikalo|play|chalao)?\s+(.+?)(?:\s+(?:search\s+karo|search|dhundo|karo|dikhao|nikalo|chalao|play\s+karo))?$""",
        RegexOption.IGNORE_CASE
    )

    private val ytQueryOnRegex = Regex(
        """^(?:search|find|play|open|look\s+up|dhundo|chalao)\s+(.+?)\s+(?:on|in|pe|par|mein)\s+youtube(?:\s+(?:karo|par|mein))?$""",
        RegexOption.IGNORE_CASE
    )

    private val webQueryOnRegex = Regex(
        """^(?:search|find|google|look\s+up|dhundo)\s+(?:for\s+)?(.+?)\s+(?:on|in|pe|par|mein)\s+(?:chrome|google|browser)(?:\s+(?:karo|par|mein))?$""",
        RegexOption.IGNORE_CASE
    )

    private val webOpenAndSearchRegex = Regex(
        """^(?:open|launch|start|go\s+to)?\s*(?:chrome|google|browser)(?:\s+(?:kholo|open\s+karo|chalao|pe|par|mein|me))?\s*(?:,|and|&|aur|then|phir|uske\s+baad|pe|par|mein|me)?\s*(?:search|find|google|look\s+up|dhundo|search\s+karo|nikalo)?\s+(.+?)(?:\s+(?:search\s+karo|search|dhundo|karo|dikhao|nikalo|google\s+karo))?$""",
        RegexOption.IGNORE_CASE
    )

    private val bareWebSearchRegex = Regex(
        """^(?:search|google|look\s+up|dhundo)\s+(?:for\s+)?(.+?)(?:\s+(?:search\s+karo|karo))?$""",
        RegexOption.IGNORE_CASE
    )

    private val domainRegex = Regex(
        """^(?:open|go\s+to|visit|launch)\s+((?:https?://)?[a-z0-9-]+(?:\.[a-z0-9-]+)+(?:/\S*)?)\.?\s*$""",
        RegexOption.IGNORE_CASE
    )

    private val playStoreRegex = Regex(
        """^(?:(?:open\s+)?play\s*store(?:\s+(?:kholo|pe|par|mein))?\s*(?:,|and|aur|par|mein)?\s*)?(?:search|find|dhundo)\s+(.+?)(?:\s+(?:on|in)\s+play\s*store|\s+search\s+karo)?$""",
        RegexOption.IGNORE_CASE
    )

    private val mapsRegex = Regex(
        """^(?:(?:open\s+)?(?:google\s+)?maps(?:\s+(?:kholo|pe|par|mein))?\s*(?:,|and|aur|par|mein)?\s*)?(?:search|find|navigate\s+to|dhundo)\s+(.+?)(?:\s+(?:on|in)\s+(?:google\s+)?maps|\s+search\s+karo)?$""",
        RegexOption.IGNORE_CASE
    )

    private val followUpSplitRegex = Regex(
        """(?:\s*,\s*|\s+(?:and\s+then|and\s+also|then|after\s+that|aur\s+phir|phir|uske\s+baad|and|aur)\s+)(?=(?:open\s+(?:the\s+)?(?:first|second|third|top|latest|next|channel|video|link|result)|play\b|click\b|tap\b|scroll\b|subscribe\b|like\b|comment\b|summarize\b|read\b|check\b|pehla\b|doosra\b|dusra\b|ek\s+aur\b|naya\s+tab\b|new\s+tab\b|channel\s+kholo|video\s+chalao|video\s+play))""",
        RegexOption.IGNORE_CASE
    )

    private val blockingMultiClauseWords = setOf(
        "new tab", "naya tab", "doosra tab", "dusra tab", "second tab",
        "whatsapp", "instagram", "gmail", "message", "email", "send ", "bhejo", "call ", "pay "
    )

    fun match(rawPrompt: String): DeepLinkAction? {
        val cleaned = rawPrompt.trim()
            .replace(stripPolitePrefix, "")
            .trim()
        if (cleaned.length < 4 || cleaned.startsWith("/")) return null
        val low = cleaned.lowercase()

        // Split into initial search clause + optional remaining follow-up steps
        val splitIdx = followUpSplitRegex.find(cleaned)?.range?.first
        val primaryPart = if (splitIdx != null && splitIdx > 4) cleaned.substring(0, splitIdx).trim() else cleaned
        val remaining = if (splitIdx != null && splitIdx < cleaned.length - 2) {
            cleaned.substring(splitIdx)
                .replace(Regex("""^[,\s]+|(?:and\s+then|and\s+also|aur\s+phir|uske\s+baad|then|after\s+that|phir|and|aur)\s+""", RegexOption.IGNORE_CASE), "")
                .trim()
                .takeIf { it.isNotBlank() }
        } else null

        val primaryLow = primaryPart.lowercase()

        // Multi-tab Chrome tasks are complex workflows — hand cleanly to AI Planner!
        if ("chrome" in low && ("new tab" in primaryLow || "naya tab" in primaryLow || "tab" in primaryLow)) {
            return null
        }

        // 1. Settings Deep Links
        if ("settings" in low || "setting" in low || "wifi" in low || "bluetooth" in low || "brightness" in low) {
            if (remaining == null && low.split(Regex("\\s+")).size <= 5) {
                when {
                    "wifi" in low || "wi-fi" in low -> return DeepLinkAction.SystemSettings(ACTION_WIFI_SETTINGS, "Wi-Fi")
                    "bluetooth" in low -> return DeepLinkAction.SystemSettings(ACTION_BLUETOOTH_SETTINGS, "Bluetooth")
                    "display" in low || "brightness" in low -> return DeepLinkAction.SystemSettings(ACTION_DISPLAY_SETTINGS, "Display")
                    "sound" in low || "volume" in low -> return DeepLinkAction.SystemSettings(ACTION_SOUND_SETTINGS, "Sound")
                    "battery" in low -> return DeepLinkAction.SystemSettings(ACTION_BATTERY_SAVER_SETTINGS, "Battery")
                }
            }
        }

        // 2. YouTube Search (both "YouTube kholo aur X search karo" and "search X on YouTube")
        if ("youtube" in primaryLow) {
            ytQueryOnRegex.find(primaryPart)?.let { m ->
                val q = cleanQuery(m.groupValues[1])
                if (q.isNotBlank()) return DeepLinkAction.YouTubeSearch(q, remaining)
            }
            if (primaryLow.contains("search") || primaryLow.contains("dhundo") || primaryLow.contains("play") || primaryLow.contains("chalao")) {
                ytOpenAndSearchRegex.find(primaryPart)?.let { m ->
                    val q = cleanQuery(m.groupValues[1])
                    if (q.isNotBlank() && !q.equals("youtube", true) && q.split(' ').size <= 10) {
                        return DeepLinkAction.YouTubeSearch(q, remaining)
                    }
                }
            }
        }

        // If non-YouTube prompt mentions blocking multi-app words, let full AI Planner handle it
        if (blockingMultiClauseWords.any { it in primaryLow }) return null

        // 3. Direct URL ("open github.com")
        domainRegex.find(primaryPart)?.let { m ->
            val rawUrl = m.groupValues[1].trim()
            val fullUrl = if (rawUrl.startsWith("http", true)) rawUrl else "https://$rawUrl"
            return DeepLinkAction.OpenUrl(fullUrl, remaining)
        }

        // 4. Play Store / Maps
        if ("play store" in primaryLow || "playstore" in primaryLow) {
            playStoreRegex.find(primaryPart)?.let { m ->
                val q = cleanQuery(m.groupValues[1])
                if (q.isNotBlank()) return DeepLinkAction.AppSearch("com.android.vending", "Play Store", q, remaining)
            }
        }
        if ("maps" in primaryLow) {
            mapsRegex.find(primaryPart)?.let { m ->
                val q = cleanQuery(m.groupValues[1])
                if (q.isNotBlank()) return DeepLinkAction.AppSearch("com.google.android.apps.maps", "Maps", q, remaining)
            }
        }

        // 5. Chrome / Google Search ("chrome kholo aur jaipur weather search karo", "search X on Google")
        if ("chrome" in primaryLow || "google" in primaryLow || "browser" in primaryLow) {
            webQueryOnRegex.find(primaryPart)?.let { m ->
                val q = cleanQuery(m.groupValues[1])
                if (q.isNotBlank() && q.length >= 2) {
                    return DeepLinkAction.WebSearch(q, preferChrome = "chrome" in primaryLow, remainingPrompt = remaining)
                }
            }
            if ("search" in primaryLow || "dhundo" in primaryLow || "look up" in primaryLow || "find " in primaryLow) {
                webOpenAndSearchRegex.find(primaryPart)?.let { m ->
                    val q = cleanQuery(m.groupValues[1])
                    if (q.isNotBlank() && q.length >= 2 && q.lowercase() !in setOf("chrome", "google", "browser") && q.split(' ').size <= 12) {
                        return DeepLinkAction.WebSearch(q, preferChrome = "chrome" in primaryLow, remainingPrompt = remaining)
                    }
                }
            }
        }
        if (primaryLow.startsWith("search ") || primaryLow.startsWith("google ") || primaryLow.startsWith("dhundo ")) {
            bareWebSearchRegex.find(primaryPart)?.let { m ->
                val q = cleanQuery(m.groupValues[1])
                if (q.isNotBlank() && q.length >= 2 && q.split(' ').size <= 12) {
                    return DeepLinkAction.WebSearch(q, preferChrome = false, remainingPrompt = remaining)
                }
            }
        }

        return null
    }

    private fun cleanQuery(raw: String): String {
        return raw.trim()
            .removeSurrounding("\"")
            .removeSurrounding("'")
            .replace(Regex("""^(?:for|about|ke\s+baare\s+mein)\s+""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+(?:kholo|open\s+karo|karo|bhai|please)$""", RegexOption.IGNORE_CASE), "")
            .trim()
    }
}
