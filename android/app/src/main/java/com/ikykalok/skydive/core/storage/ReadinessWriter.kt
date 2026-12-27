package com.ikykalok.skydive.core.storage

import android.content.Context
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant

/**
 * Privacy-limited machine-readable readiness snapshot (ported from Anil-matcha/open-skydive).
 * Contains STATUS CATEGORIES ONLY — NEVER keys, model IDs, URLs, logs, prompts, or screen data.
 */
@Serializable
data class AppReadinessRecord(
    val version: Int = 1,
    @SerialName("checked_at") val checkedAt: String,
    @SerialName("app_version") val appVersion: String,
    val accessibility: Boolean,
    val overlay: Boolean,
    val microphone: String,
    @SerialName("screen_capture") val screenCapture: Boolean,
    val provider: String,
    @SerialName("approval_tier") val approvalTier: String,
    @SerialName("verification_mode") val verificationMode: String,
    @SerialName("crash_log_clean") val crashLogClean: Boolean,
    val problems: List<String>
)

object ReadinessWriter {
    private val json = Json { prettyPrint = true; encodeDefaults = true }

    fun file(context: Context): File = File(context.filesDir, "readiness.json")

    fun write(
        context: Context,
        appVersion: String,
        accessibility: Boolean,
        overlay: Boolean,
        microphoneGranted: Boolean,
        screenCapture: Boolean,
        apiConnected: Boolean,
        approvalTier: String,
        verificationMode: String,
        crashLogClean: Boolean
    ): AppReadinessRecord {
        val issues = mutableListOf<String>()
        if (!apiConnected) issues.add("api-connection")
        if (!accessibility) issues.add("accessibility")
        if (!overlay) issues.add("overlay")
        if (!microphoneGranted) issues.add("microphone")
        if (!crashLogClean) issues.add("recent-crash")

        val record = AppReadinessRecord(
            checkedAt = Instant.now().toString(),
            appVersion = appVersion,
            accessibility = accessibility,
            overlay = overlay,
            microphone = if (microphoneGranted) "granted" else "denied",
            screenCapture = screenCapture,
            provider = if (apiConnected) "connected" else "unconfigured",
            approvalTier = approvalTier,
            verificationMode = verificationMode,
            crashLogClean = crashLogClean,
            problems = issues
        )

        runCatching {
            val f = file(context)
            val tmp = File(context.filesDir, "readiness.json.tmp")
            tmp.writeText(json.encodeToString(record))
            tmp.renameTo(f)
        }
        return record
    }

    fun read(context: Context): String = runCatching {
        val f = file(context)
        if (f.exists()) f.readText() else ""
    }.getOrDefault("")
}
