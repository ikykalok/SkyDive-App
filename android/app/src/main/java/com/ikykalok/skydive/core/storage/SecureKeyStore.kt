package com.ikykalok.skydive.core.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.ikykalok.skydive.core.config.SkyDiveSettings
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Stores API keys strictly in Android Keystore via EncryptedSharedPreferences.
 * API keys are NEVER written to plain prefs, logs, SQLite, or run history.
 */
class SecureKeyStore(context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val secretPrefs: SharedPreferences by lazy {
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
    }

    private val settingsPrefs: SharedPreferences by lazy {
        context.getSharedPreferences("skydive_settings", Context.MODE_PRIVATE)
    }

    fun saveApiKey(providerId: String, apiKey: String) {
        val cleaned = apiKey.trim()
        if (cleaned.isEmpty()) {
            secretPrefs.edit().remove(keyName(providerId)).apply()
        } else {
            secretPrefs.edit().putString(keyName(providerId), cleaned).apply()
        }
    }

    fun getApiKey(providerId: String): String? {
        val value = secretPrefs.getString(keyName(providerId), null)?.trim()
        return value?.takeIf { it.isNotEmpty() }
    }

    fun hasApiKey(providerId: String): Boolean = getApiKey(providerId) != null

    fun deleteApiKey(providerId: String) {
        secretPrefs.edit().remove(keyName(providerId)).apply()
    }

    fun allSavedSecrets(): List<String> =
        secretPrefs.all.values.filterIsInstance<String>().filter { it.isNotBlank() }

    fun loadSettings(): SkyDiveSettings {
        val raw = settingsPrefs.getString("settings_json", null) ?: return SkyDiveSettings()
        return runCatching { json.decodeFromString<SkyDiveSettings>(raw) }
            .getOrDefault(SkyDiveSettings())
    }

    fun saveSettings(settings: SkyDiveSettings) {
        settingsPrefs.edit()
            .putString("settings_json", json.encodeToString(settings))
            .apply()
    }

    /** Key-free JSON export (strictly excludes all API keys). */
    fun exportSettingsJson(): String = json.encodeToString(loadSettings())

    /** Imports key-free settings JSON cleanly. */
    fun importSettingsJson(rawJson: String): Result<SkyDiveSettings> = runCatching {
        val parsed = json.decodeFromString<SkyDiveSettings>(rawJson)
        saveSettings(parsed)
        parsed
    }

    private fun keyName(providerId: String): String =
        "api_key_${providerId.lowercase().trim()}"
}
