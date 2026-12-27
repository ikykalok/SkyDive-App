package com.ikykalok.skydive.core.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.ikykalok.skydive.core.config.SkyDiveSettings
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap

/**
 * Crash-proof Keystore-backed API key & settings storage.
 * Safely recovers from AEADBadTagException / KeyStoreException after device
 * backup/restore instead of crashing at app launch.
 */
class SecureKeyStore(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        encodeDefaults = true
    }

    private val memoryFallback = ConcurrentHashMap<String, String>()

    private val secretPrefs: SharedPreferences? by lazy {
        createEncryptedPrefsSafely(recover = true)
    }

    private val settingsPrefs: SharedPreferences by lazy {
        context.getSharedPreferences("skydive_settings", Context.MODE_PRIVATE)
    }

    private fun createEncryptedPrefsSafely(recover: Boolean): SharedPreferences? {
        return try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                "skydive_secure_keys",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (e: Exception) {
            CrashLogger.record(context, "KeyStoreInit", e)
            if (recover) {
                runCatching { context.deleteSharedPreferences("skydive_secure_keys") }
                createEncryptedPrefsSafely(recover = false)
            } else {
                null
            }
        }
    }

    fun saveApiKey(providerId: String, apiKey: String) {
        val cleaned = apiKey.trim()
        val k = keyName(providerId)
        val prefs = secretPrefs
        if (cleaned.isEmpty()) {
            memoryFallback.remove(k)
            runCatching { prefs?.edit()?.remove(k)?.apply() }
        } else {
            memoryFallback[k] = cleaned
            runCatching { prefs?.edit()?.putString(k, cleaned)?.apply() }
        }
    }

    fun getApiKey(providerId: String): String? {
        val k = keyName(providerId)
        val fromPrefs = runCatching { secretPrefs?.getString(k, null)?.trim() }.getOrNull()
        return fromPrefs?.takeIf { it.isNotEmpty() } ?: memoryFallback[k]?.takeIf { it.isNotEmpty() }
    }

    fun hasApiKey(providerId: String): Boolean = getApiKey(providerId) != null

    fun deleteApiKey(providerId: String) {
        val k = keyName(providerId)
        memoryFallback.remove(k)
        runCatching { secretPrefs?.edit()?.remove(k)?.apply() }
    }

    fun allSavedSecrets(): List<String> {
        val out = linkedSetOf<String>()
        out.addAll(memoryFallback.values)
        runCatching {
            secretPrefs?.all?.values?.filterIsInstance<String>()?.forEach { if (it.isNotBlank()) out.add(it) }
        }
        return out.toList()
    }

    fun loadSettings(): SkyDiveSettings {
        val raw = runCatching { settingsPrefs.getString("settings_json", null) }.getOrNull()
            ?: return SkyDiveSettings()
        return runCatching { json.decodeFromString<SkyDiveSettings>(raw) }
            .getOrElse { SkyDiveSettings() }
    }

    fun saveSettings(settings: SkyDiveSettings) {
        runCatching {
            settingsPrefs.edit()
                .putString("settings_json", json.encodeToString(settings))
                .apply()
        }
    }

    fun exportSettingsJson(): String = json.encodeToString(loadSettings())

    fun importSettingsJson(rawJson: String): Result<SkyDiveSettings> = runCatching {
        val parsed = json.decodeFromString<SkyDiveSettings>(rawJson)
        saveSettings(parsed)
        parsed
    }

    private fun keyName(providerId: String): String =
        "api_key_${providerId.lowercase().trim()}"
}
