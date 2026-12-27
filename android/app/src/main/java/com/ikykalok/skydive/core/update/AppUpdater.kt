package com.ikykalok.skydive.core.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.ikykalok.skydive.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

data class ReleaseInfo(
    val tag: String,
    val versionName: String,
    val title: String,
    val notes: String,
    val apkUrl: String,
    val apkFileName: String,
    val checksumUrl: String?
)

sealed class UpdateState {
    data object Idle : UpdateState()
    data object Checking : UpdateState()
    data class UpToDate(val currentVersion: String) : UpdateState()
    data class Available(val release: ReleaseInfo) : UpdateState()
    data class Downloading(val release: ReleaseInfo, val progress: Float) : UpdateState()
    data class ReadyToInstall(val release: ReleaseInfo, val apkFile: File) : UpdateState()
    data class Error(val message: String) : UpdateState()
}

/**
 * Seamless In-App Auto-Updater powered by GitHub Releases.
 * Checks https://api.github.com/repos/ikykalok/SkyDive-App/releases/latest,
 * downloads the signed APK with progress, verifies SHA-256 against SHA256SUMS.txt,
 * and launches Android's native installer via FileProvider (updates in-place with
 * zero uninstall because every release uses the permanent keystore!).
 */
class AppUpdater(
    private val context: Context,
    private val httpClient: OkHttpClient
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    companion object {
        const val REPO_LATEST_URL = "https://api.github.com/repos/ikykalok/SkyDive-App/releases/latest"

        fun isNewerVersion(remote: String, installed: String): Boolean {
            val r = parseSemver(remote)
            val l = parseSemver(installed)
            for (i in 0 until 3) {
                if (r[i] != l[i]) return r[i] > l[i]
            }
            return false
        }

        private fun parseSemver(v: String): List<Int> {
            val parts = v.trim().removePrefix("v").removePrefix("V").substringBefore("-").split(".")
            return listOf(
                parts.getOrNull(0)?.toIntOrNull() ?: 0,
                parts.getOrNull(1)?.toIntOrNull() ?: 0,
                parts.getOrNull(2)?.toIntOrNull() ?: 0
            )
        }
    }

    suspend fun checkForUpdates() = withContext(Dispatchers.IO) {
        _state.value = UpdateState.Checking
        try {
            val req = Request.Builder()
                .url(REPO_LATEST_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "SkyDive-Android/${BuildConfig.VERSION_NAME}")
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    _state.value = UpdateState.Error("Could not check updates (HTTP ${resp.code}).")
                    return@withContext
                }
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()) as? JsonObject
                    ?: throw IOException("Invalid release metadata.")
                val tag = root["tag_name"]?.jsonPrimitive?.content.orEmpty()
                val version = tag.removePrefix("v").removePrefix("V")
                val title = root["name"]?.jsonPrimitive?.content ?: "SkyDive $tag"
                val notes = root["body"]?.jsonPrimitive?.content.orEmpty().trim()
                val assets = root["assets"] as? JsonArray ?: JsonArray(emptyList())

                var apkUrl = ""
                var apkName = "SkyDive-$tag.apk"
                var sumUrl: String? = null

                for (el in assets) {
                    val obj = el as? JsonObject ?: continue
                    val name = obj["name"]?.jsonPrimitive?.content.orEmpty()
                    val url = obj["browser_download_url"]?.jsonPrimitive?.content.orEmpty()
                    if (name.endsWith(".apk", ignoreCase = true) && apkUrl.isEmpty()) {
                        apkUrl = url
                        apkName = name
                    } else if (name.equals("SHA256SUMS.txt", ignoreCase = true) || name.equals("SHA256SUMS", ignoreCase = true)) {
                        sumUrl = url
                    }
                }

                if (apkUrl.isBlank() || !isNewerVersion(version, BuildConfig.VERSION_NAME)) {
                    _state.value = UpdateState.UpToDate(BuildConfig.VERSION_NAME)
                } else {
                    _state.value = UpdateState.Available(
                        ReleaseInfo(tag, version, title, notes, apkUrl, apkName, sumUrl)
                    )
                }
            }
        } catch (e: Exception) {
            _state.value = UpdateState.Error(e.message ?: "Update check failed.")
        }
    }

    suspend fun downloadAndInstall(release: ReleaseInfo) = withContext(Dispatchers.IO) {
        try {
            _state.value = UpdateState.Downloading(release, 0f)
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val outFile = File(updatesDir, release.apkFileName.replace("/", "_"))

            val req = Request.Builder().url(release.apkUrl).build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("Download failed (HTTP ${resp.code}).")
                val body = resp.body ?: throw IOException("Empty APK response.")
                val total = body.contentLength()
                body.byteStream().use { input ->
                    FileOutputStream(outFile).use { output ->
                        val buf = ByteArray(16 * 1024)
                        var copied = 0L
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            copied += read
                            if (total > 0) {
                                _state.value = UpdateState.Downloading(release, (copied.toFloat() / total).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
            }

            // Optional strict SHA-256 verification when SHA256SUMS.txt is published
            release.checksumUrl?.let { sumUrl ->
                val expectedHash = fetchExpectedSha256(sumUrl, release.apkFileName)
                if (!expectedHash.isNullOrBlank()) {
                    val actualHash = sha256Of(outFile)
                    if (!actualHash.equals(expectedHash, ignoreCase = true)) {
                        outFile.delete()
                        _state.value = UpdateState.Error("Checksum verification failed. Update cancelled for safety.")
                        return@withContext
                    }
                }
            }

            _state.value = UpdateState.ReadyToInstall(release, outFile)
            withContext(Dispatchers.Main) {
                launchInstaller(outFile)
            }
        } catch (e: Exception) {
            _state.value = UpdateState.Error(e.message ?: "Update download failed.")
        }
    }

    fun launchInstaller(apkFile: File) {
        val uri: Uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { context.startActivity(intent) }
            .onFailure { _state.value = UpdateState.Error("Enable 'Install unknown apps' for SkyDive, then tap Update again.") }
    }

    private fun fetchExpectedSha256(url: String, apkFileName: String): String? = runCatching {
        val req = Request.Builder().url(url).build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val lines = resp.body?.string().orEmpty().lines()
            val match = lines.firstOrNull { it.contains(apkFileName, ignoreCase = true) }
                ?: lines.firstOrNull { it.contains(".apk", ignoreCase = true) }
                ?: return@use null
            match.trim().split(Regex("\\s+")).firstOrNull()?.takeIf { it.length == 64 }
        }
    }.getOrNull()

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
