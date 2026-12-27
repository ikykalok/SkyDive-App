package com.ikykalok.skydive.core.providers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

data class FreeLlmApiModels(
    val routers: List<String>,
    val pinned: List<String>,
    val allModels: List<String>,
    val defaultPlanner: String,
    val defaultDecider: String
)

class FreeLlmApiException(message: String, val httpCode: Int? = null) : IOException(message)

/**
 * First-class FreeLLMAPI adapter matching src/freefall/providers/freellmapi.py exactly:
 * - Probes GET <BASE>/models?available=true with Authorization: Bearer <KEY>.
 * - Router models listed first: auto, auto:fast, auto:smart, auto:reliable,
 *   auto:balanced, auto:cheap, plus any returned auto:* model.
 * - NEVER includes or selects "fusion".
 * - Pinned list capped at 150 chat/tool/vision models (excludes embedding,
 *   image-gen, TTS, whisper/audio-only, and claude-* aliases).
 * - Accepts short keys like "api" without complaint.
 */
object FreeLlmApiAdapter {
    const val DEFAULT_BASE_URL = "http://127.0.0.1:31415/v1"
    const val MAX_PINNED_MODELS = 150

    val routerOrder: List<String> = listOf(
        "auto",
        "auto:fast",
        "auto:smart",
        "auto:reliable",
        "auto:balanced",
        "auto:cheap"
    )

    private val excludedSubstrings = listOf(
        "embed", "embedding", "rerank", "whisper", "tts", "text-to-speech",
        "speech", "audio-only", "transcribe", "asr", "dall-e", "dalle",
        "imagen", "stable-diffusion", "flux", "sdxl", "midjourney",
        "ideogram", "recraft", "image-gen", "moderation", "bge-"
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun isForbiddenModel(modelId: String): Boolean {
        val m = modelId.trim().lowercase()
        return m == "fusion" || m.startsWith("fusion:") || m.endsWith("/fusion")
    }

    private fun isExcludedFromPinned(modelId: String, meta: JsonObject?): Boolean {
        val m = modelId.trim().lowercase()
        if (m.isEmpty() || isForbiddenModel(m)) return true
        if (m.startsWith("claude-")) return true
        if (excludedSubstrings.any { m.contains(it) }) return true
        val type = meta?.get("type")?.jsonPrimitive?.content?.lowercase()
            ?: meta?.get("object")?.jsonPrimitive?.content?.lowercase()
        if (type in setOf("embedding", "audio", "image", "tts", "stt", "moderation")) return true
        val caps = meta?.get("capabilities") as? JsonObject
        if (caps != null) {
            val chat = caps["chat"]?.jsonPrimitive?.content?.toBooleanStrictOrNull()
            val tools = caps["tools"]?.jsonPrimitive?.content?.toBooleanStrictOrNull()
            val vision = caps["vision"]?.jsonPrimitive?.content?.toBooleanStrictOrNull()
            if (chat == false && tools == false && vision == false) return true
        }
        return false
    }

    fun buildModelList(rawJson: String): FreeLlmApiModels {
        val parsed: JsonElement = runCatching { json.parseToJsonElement(rawJson) }.getOrNull()
            ?: return buildFromEntries(emptyList())
        val entries: List<JsonObject> = when (parsed) {
            is JsonObject -> (parsed["data"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
            is JsonArray -> parsed.mapNotNull { it as? JsonObject }
            else -> emptyList()
        }
        return buildFromEntries(entries)
    }

    private fun buildFromEntries(entries: List<JsonObject>): FreeLlmApiModels {
        val routers = linkedSetOf<String>()
        routerOrder.forEach { if (!isForbiddenModel(it)) routers.add(it) }

        val pinned = sortedSetOf<String>()
        val available = hashSetOf<String>()

        for (entry in entries) {
            val id = entry["id"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (id.isEmpty() || isForbiddenModel(id)) continue
            available.add(id)
            if (id.equals("auto", ignoreCase = true) || id.lowercase().startsWith("auto:")) {
                routers.add(id)
                continue
            }
            if (!isExcludedFromPinned(id, entry)) {
                pinned.add(id)
            }
        }

        val cappedPinned = pinned.take(MAX_PINNED_MODELS)
        val routerList = routers.toList()
        val plannerId = if (available.isEmpty() || "auto:smart" in available) "auto:smart" else "auto"
        val deciderId = if (available.isEmpty() || "auto:fast" in available) "auto:fast" else "auto"

        return FreeLlmApiModels(
            routers = routerList,
            pinned = cappedPinned,
            allModels = routerList + cappedPinned,
            defaultPlanner = "freellmapi:$plannerId",
            defaultDecider = "freellmapi:$deciderId"
        )
    }

    suspend fun probe(
        client: OkHttpClient,
        baseUrl: String,
        apiKey: String?
    ): FreeLlmApiModels = withContext(Dispatchers.IO) {
        val cleanBase = (baseUrl.ifBlank { DEFAULT_BASE_URL }).trim().trimEnd('/')
        val url = "$cleanBase/models?available=true"
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .get()
        if (!apiKey.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer ${apiKey.trim()}")
        }

        try {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.code == 401 || resp.code == 403) {
                    throw FreeLlmApiException(
                        "Invalid FreeLLMAPI API key. Please check your key and try again.",
                        resp.code
                    )
                }
                if (!resp.isSuccessful) {
                    throw FreeLlmApiException(
                        "FreeLLMAPI returned HTTP ${resp.code} from $cleanBase.",
                        resp.code
                    )
                }
                val body = resp.body?.string().orEmpty()
                buildModelList(body)
            }
        } catch (e: FreeLlmApiException) {
            throw e
        } catch (e: IOException) {
            throw FreeLlmApiException(
                "FreeLLMAPI is not running or unreachable at $cleanBase. Start FreeLLMAPI or check the IP/port."
            )
        }
    }
}
