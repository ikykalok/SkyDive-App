package com.ikykalok.skydive.core.storage

import android.content.Context
import com.ikykalok.skydive.core.providers.SecretRedactor
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable
data class TraceEvent(
    val ts: Long,
    val runId: String,
    val event: String,
    val mode: String,
    val step: Int = 0,
    val command: String = "",
    val verdict: String = "ok",
    val reason: String = "",
    val latencyMs: Long = 0L
)

/**
 * Redacted JSONL run traces stored strictly on-device under filesDir/runs/
 * (ported from Anil-matcha/open-skydive).
 * Automatically rotates to keep only the 10 most recent trace files.
 */
object JsonlTraceLogger {
    private val json = Json { encodeDefaults = true }
    private const val MAX_TRACE_FILES = 10

    private fun dir(context: Context): File = File(context.filesDir, "runs").apply { mkdirs() }

    fun newRunId(): String = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())

    fun append(context: Context, event: TraceEvent, secrets: List<String> = emptyList()) {
        runCatching {
            val safe = event.copy(
                command = SecretRedactor.redact(event.command, secrets).take(220),
                reason = SecretRedactor.redact(event.reason, secrets).take(220)
            )
            val f = File(dir(context), "run-${safe.runId}.jsonl")
            f.appendText(json.encodeToString(safe) + "\n")
            rotateOld(context)
        }
    }

    fun listRecentFiles(context: Context): List<File> = runCatching {
        dir(context).listFiles { f -> f.extension == "jsonl" }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
    }.getOrDefault(emptyList())

    fun readLatestTrace(context: Context, maxChars: Int = 2400): String = runCatching {
        listRecentFiles(context).firstOrNull()?.readText()?.takeLast(maxChars).orEmpty()
    }.getOrDefault("")

    fun clearAll(context: Context) {
        runCatching {
            dir(context).listFiles()?.forEach { it.delete() }
        }
    }

    private fun rotateOld(context: Context) {
        val files = listRecentFiles(context)
        if (files.size > MAX_TRACE_FILES) {
            files.drop(MAX_TRACE_FILES).forEach { it.delete() }
        }
    }
}
