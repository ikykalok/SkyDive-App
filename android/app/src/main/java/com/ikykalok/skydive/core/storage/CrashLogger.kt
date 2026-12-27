package com.ikykalok.skydive.core.storage

import android.content.Context
import com.ikykalok.skydive.core.providers.SecretRedactor
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Global scrubbed crash & error recorder (filesDir/last_crash.txt).
 * Never stores API keys, passwords, or Authorization headers.
 */
object CrashLogger {
    private const val FILE_NAME = "last_crash.txt"

    fun record(context: Context, tag: String, throwable: Throwable, secrets: Collection<String> = emptyList()) {
        runCatching {
            val sw = StringWriter()
            throwable.printStackTrace(PrintWriter(sw))
            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            val body = "[$ts] $tag\n${sw}\n"
            val scrubbed = SecretRedactor.redact(body, secrets).take(12_000)
            File(context.filesDir, FILE_NAME).writeText(scrubbed)
        }
    }

    fun readLast(context: Context): String = runCatching {
        val f = File(context.filesDir, FILE_NAME)
        if (f.exists()) f.readText().trim() else ""
    }.getOrDefault("")

    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE_NAME).delete() }
    }

    fun installUncaughtHandler(context: Context, secretsProvider: () -> Collection<String>) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            record(context, "Uncaught (${thread.name})", throwable, runCatching { secretsProvider() }.getOrDefault(emptyList()))
            previous?.uncaughtException(thread, throwable)
        }
    }
}
