package com.ikykalok.skydive.core.storage

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class ClockBreakdown(
    val observationMs: Long = 0,
    val transportMs: Long = 0,
    val inferenceMs: Long = 0,
    val dispatchMs: Long = 0,
    val appResponseMs: Long = 0,
    val feedbackMs: Long = 0
)

@Serializable
data class RunLogEntry(
    val id: String,
    val timestampMs: Long,
    val prompt: String,
    val mode: String,
    val providerSpec: String,
    val actions: List<String>,
    val status: String,
    val clocks: ClockBreakdown = ClockBreakdown()
)

/**
 * Local redacted activity log (up to 200 entries).
 * NEVER stores API keys or typed sensitive/password text.
 */
class RunHistoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("skydive_history", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val maxEntries = 200

    fun list(): List<RunLogEntry> {
        val raw = prefs.getString("entries", null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<RunLogEntry>>(raw) }.getOrDefault(emptyList())
    }

    fun append(entry: RunLogEntry) {
        val updated = (listOf(entry) + list()).take(maxEntries)
        prefs.edit().putString("entries", json.encodeToString(updated)).apply()
    }

    fun clear() {
        prefs.edit().remove("entries").apply()
    }
}
