package com.ikykalok.skydive.core.providers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

data class DetectionResult(
    val ok: Boolean,
    val providerId: String,
    val displayName: String,
    val baseUrl: String,
    val modelId: String = "",
    val plannerSpec: String = "",
    val supportsVision: Boolean = true,
    val latencyMs: Long = 0L,
    val availableModels: List<String> = emptyList(),
    val message: String = "",
    val error: String = "",
    val fixHint: String = ""
) {
    fun summaryBadge(): String = if (ok) {
        val cap = if (supportsVision) "Vision + Actions Ready" else "Accessibility Fast Mode"
        "Connected to $displayName • $modelId ($cap) • ${latencyMs}ms"
    } else {
        error.ifBlank { "Connection failed" }
    }
}

/**
 * 1-Box Universal API Auto-Detector & Live Ping Verifier (SkyDive v1.0.1).
 * User simply pastes ANY API key (Google, NVIDIA, Anthropic, OpenAI, DeepSeek,
 * xAI, OpenRouter, Groq, Mistral, Together, Moonshot, Qwen, Cohere, Cerebras,
 * Fireworks, SambaNova, DeepInfra, SiliconFlow, Zhipu, Hugging Face, etc.)
 * and taps Connect — ZERO Base URL fields required!
 */
object ApiAutoDetector {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private val prefixMap: List<Pair<String, String>> = listOf(
        "AIza" to "gemini",
        "sk-ant-" to "anthropic",
        "nvapi-" to "nvidia",
        "sk-or-v1-" to "openrouter",
        "sk-or-" to "openrouter",
        "gsk_" to "groq",
        "xai-" to "xai",
        "hf_" to "huggingface",
        "csk-" to "cerebras",
        "fw_" to "fireworks",
        "pplx-" to "perplexity",
        "r8_" to "replicate",
        "vck_" to "vercel",
        "sk-proj-" to "openai",
        "sk-svcacct-" to "openai"
    )

    private val ambiguousCandidates: List<String> = listOf(
        "openai",
        "deepseek",
        "openrouter",
        "together",
        "mistral",
        "moonshot",
        "qwen",
        "sambanova",
        "deepinfra",
        "cohere",
        "siliconflow",
        "zhipu",
        "fireworks",
        "cerebras",
        "groq",
        "nvidia"
    )

    private val portMap = mapOf(
        31415 to "freellmapi",
        11434 to "ollama",
        1234 to "lmstudio",
        8000 to "vllm",
        8080 to "llamacpp"
    )

    fun detectHint(apiKey: String = "", baseUrl: String = ""): String? {
        val cleanUrl = baseUrl.trim()
        if (cleanUrl.isNotEmpty()) {
            val normalized = if ("://" in cleanUrl) cleanUrl else "http://$cleanUrl"
            val parsed = normalized.toHttpUrlOrNull()
            if (parsed != null) {
                portMap[parsed.port]?.let { return it }
                val host = parsed.host.lowercase()
                return when {
                    "freellmapi" in normalized.lowercase() -> "freellmapi"
                    "generativelanguage.googleapis.com" in host -> "gemini"
                    "api.anthropic.com" in host -> "anthropic"
                    "integrate.api.nvidia.com" in host -> "nvidia"
                    "openrouter.ai" in host -> "openrouter"
                    "api.openai.com" in host -> "openai"
                    "api.deepseek.com" in host -> "deepseek"
                    "api.groq.com" in host -> "groq"
                    "api.mistral.ai" in host -> "mistral"
                    "api.x.ai" in host -> "xai"
                    "api.together.xyz" in host -> "together"
                    "api.fireworks.ai" in host -> "fireworks"
                    "api.perplexity.ai" in host -> "perplexity"
                    "api.cohere" in host -> "cohere"
                    "api.cerebras.ai" in host -> "cerebras"
                    "api.sambanova.ai" in host -> "sambanova"
                    "api.deepinfra.com" in host -> "deepinfra"
                    "router.huggingface.co" in host -> "huggingface"
                    "api.moonshot" in host -> "moonshot"
                    "dashscope" in host -> "qwen"
                    "bigmodel.cn" in host -> "zhipu"
                    else -> "openai-compatible"
                }
            }
            return "openai-compatible"
        }
        val key = apiKey.replace("\n", "").replace("\r", "").trim()
        if (key.isEmpty()) return null
        return prefixMap.firstOrNull { key.startsWith(it.first) }?.second
    }

    /** Picks the best actually-available fast model from a live /models list. */
    fun pickBestModel(providerId: String, models: List<String>, fallback: String): Pair<String, Boolean> {
        if (models.isEmpty()) return fallback to supportsVisionHeuristic(providerId, fallback)
        val filtered = models.filterNot { m ->
            val l = m.lowercase()
            l.contains("embed") || l.contains("whisper") || l.contains("tts") ||
                l.contains("dall-e") || l.contains("imagen") || l.contains("moderation") ||
                l.contains("rerank") || l == "fusion" || l.startsWith("fusion:")
        }.ifEmpty { models }

        val preferredTokens = when (providerId) {
            "gemini" -> listOf("gemini-2.5-flash", "gemini-2.0-flash", "gemini-2.5-pro", "gemini-1.5-flash")
            "anthropic" -> listOf("claude-sonnet-4", "claude-3-5-sonnet", "claude-3-5-haiku", "claude-3-haiku")
            "openai" -> listOf("gpt-4o-mini", "gpt-4.1-mini", "gpt-4o", "gpt-4.1")
            "openrouter" -> listOf("google/gemini-2.5-flash", "anthropic/claude-3.5-haiku", "openai/gpt-4o-mini", "meta-llama/llama-4-scout")
            "groq" -> listOf("llama-4-scout", "llama-4-maverick", "llama-3.3-70b", "qwen")
            "nvidia" -> listOf("llama-4-maverick", "llama-4-scout", "llama-3.2-90b-vision", "llama-3.3-70b", "qwen")
            "deepseek" -> listOf("deepseek-chat", "deepseek-v3", "deepseek-reasoner")
            "xai" -> listOf("grok-2-vision", "grok-4", "grok-3", "grok-2")
            "mistral" -> listOf("pixtral-large", "pixtral-12b", "mistral-small", "mistral-large")
            "freellmapi" -> listOf("auto:smart", "auto:fast", "auto")
            else -> listOf("vision", "vl", "gemini-2.5-flash", "gpt-4o", "llama-4-scout", "llama-3.3-70b", "chat")
        }

        val chosen = preferredTokens.firstNotNullOfOrNull { token ->
            filtered.firstOrNull { it.lowercase().contains(token) }
        } ?: fallback.takeIf { it in filtered } ?: filtered.first()

        return chosen to supportsVisionHeuristic(providerId, chosen)
    }

    fun supportsVisionHeuristic(providerId: String, modelId: String): Boolean {
        val m = modelId.lowercase()
        if (providerId in setOf("deepseek", "cerebras", "perplexity")) return false
        if (providerId in setOf("gemini", "anthropic", "openai", "openrouter", "freellmapi")) return true
        return m.contains("vision") || m.contains("-vl") || m.contains("vl-") ||
            m.contains("pixtral") || m.contains("4o") || m.contains("gemini") ||
            m.contains("claude") || m.contains("llama-4") || m.contains("gemma-3") ||
            m.contains("gpt-4.1") || m.contains("grok-2-vision")
    }

    suspend fun detectAndTest(
        client: OkHttpClient,
        apiKey: String,
        baseUrl: String = ""
    ): DetectionResult = withContext(Dispatchers.IO) {
        val key = apiKey.replace("\n", "").replace("\r", "").trim()
        val url = normalizeUrl(baseUrl)
        val hint = detectHint(key, url)

        if (hint != null) {
            val spec = ProviderRegistry.byId(hint) ?: ProviderRegistry.byId("openai-compatible")!!
            return@withContext probeAndPing(client, spec, key, url)
        }

        if (key.isEmpty() && url.isEmpty()) {
            return@withContext DetectionResult(
                ok = false, providerId = "", displayName = "", baseUrl = "",
                error = "Please paste your API key first.",
                fixHint = "Supports Google Gemini, NVIDIA, Anthropic, OpenAI, DeepSeek, xAI, OpenRouter, Groq & more."
            )
        }

        // Parallel concurrent probe across all ambiguous providers (6s cap!)
        val candidates = ambiguousCandidates.mapNotNull { ProviderRegistry.byId(it) }
        val results = withTimeoutOrNull(7_000L) {
            coroutineScope {
                candidates.map { spec ->
                    async { probeAndPing(client, spec, key, "", quickProbe = true) }
                }.awaitAll()
            }
        } ?: emptyList()

        results.firstOrNull { it.ok }
            ?: results.firstOrNull { it.error.contains("429") }
            ?: DetectionResult(
                ok = false,
                providerId = "",
                displayName = "Unrecognized Key",
                baseUrl = "",
                error = "Could not verify this API key on any supported provider.",
                fixHint = "Check that the full key was pasted without extra spaces, or check your internet."
            )
    }

    private suspend fun probeAndPing(
        client: OkHttpClient,
        spec: ProviderSpec,
        apiKey: String,
        overrideUrl: String,
        quickProbe: Boolean = false
    ): DetectionResult {
        val url = normalizeUrl(overrideUrl.ifBlank { spec.defaultBaseUrl })
        val t0 = System.nanoTime()

        if (spec.id == "fake") {
            return DetectionResult(
                ok = true, providerId = "fake", displayName = "Demo (Offline)",
                baseUrl = "", modelId = "demo", plannerSpec = "fake:demo",
                supportsVision = false, latencyMs = 0, availableModels = listOf("demo"),
                message = "Safe offline demo ready."
            )
        }

        if (spec.id == "freellmapi") {
            return try {
                val curated = FreeLlmApiAdapter.probe(client, url, apiKey.ifBlank { null })
                val ms = (System.nanoTime() - t0) / 1_000_000L
                val model = curated.defaultPlanner.substringAfter(':', "auto:smart")
                DetectionResult(
                    ok = true, providerId = "freellmapi", displayName = "FreeLLMAPI",
                    baseUrl = url, modelId = model, plannerSpec = curated.defaultPlanner,
                    supportsVision = true, latencyMs = ms, availableModels = curated.allModels,
                    message = "Ready (${curated.routers.size} routers, ${curated.pinned.size} models)."
                )
            } catch (e: FreeLlmApiException) {
                DetectionResult(
                    ok = false, providerId = "freellmapi", displayName = "FreeLLMAPI", baseUrl = url,
                    error = SecretRedactor.redact(e.message ?: "FreeLLMAPI unreachable", listOf(apiKey)),
                    fixHint = "Start FreeLLMAPI or check the LAN IP/port."
                )
            }
        }

        if (url.isBlank()) {
            return DetectionResult(
                ok = false, providerId = spec.id, displayName = spec.displayName, baseUrl = "",
                error = "${spec.displayName} needs a server URL."
            )
        }

        val modelsReq = buildModelsRequest(spec, url, apiKey)
        val modelsResult = runCatching {
            client.newCall(modelsReq).execute().use { resp ->
                if (resp.code == 401 || resp.code == 403) return@use Pair(resp.code, emptyList<String>())
                if (resp.code == 429) return@use Pair(429, emptyList<String>())
                if (!resp.isSuccessful) return@use Pair(resp.code, emptyList<String>())
                Pair(200, parseModelIds(resp.body?.string().orEmpty()))
            }
        }.getOrElse { e ->
            return DetectionResult(
                ok = false, providerId = spec.id, displayName = spec.displayName, baseUrl = url,
                error = if (quickProbe) "Unreachable" else "No internet or server unreachable: ${SecretRedactor.redact(e.message.orEmpty(), listOf(apiKey))}",
                fixHint = "Check your internet connection and try again."
            )
        }

        val (status, models) = modelsResult
        if (status == 401 || status == 403) {
            return DetectionResult(
                ok = false, providerId = spec.id, displayName = spec.displayName, baseUrl = url,
                error = "Invalid or expired ${spec.displayName} API key (HTTP $status).",
                fixHint = "Copy a fresh API key from ${spec.displayName} dashboard."
            )
        }
        if (status == 429) {
            return DetectionResult(
                ok = false, providerId = spec.id, displayName = spec.displayName, baseUrl = url,
                error = "Valid ${spec.displayName} key, but quota/rate limit reached (429).",
                fixHint = "Wait a moment or check your billing/quota."
            )
        }
        if (status != 200) {
            return DetectionResult(
                ok = false, providerId = spec.id, displayName = spec.displayName, baseUrl = url,
                error = "${spec.displayName} returned HTTP $status."
            )
        }

        val (bestModel, visionOk) = pickBestModel(spec.id, models, spec.defaultPlanner)
        var verifiedModel = bestModel
        var verifiedVision = visionOk

        // Quick live ping check ("OK") — if top model returns 404/400, automatically try next candidate!
        if (!quickProbe) {
            val candidates = (listOf(bestModel) + models.filterNot {
                it == bestModel || it.lowercase().contains("embed") || it.lowercase().contains("whisper") || it.lowercase().contains("tts")
            }.take(3)).distinct()
            var anyVerified = false
            var lastReason = ""
            for (cand in candidates) {
                val ping = runTinyCompletionPing(client, spec, url, apiKey, cand)
                if (ping.first) {
                    verifiedModel = cand
                    verifiedVision = supportsVisionHeuristic(spec.id, cand)
                    anyVerified = true
                    break
                }
                lastReason = ping.second
                if (ping.second.contains("401") || ping.second.contains("403")) {
                    return DetectionResult(
                        ok = false, providerId = spec.id, displayName = spec.displayName, baseUrl = url,
                        error = "Key rejected during live test (${ping.second})."
                    )
                }
            }
            if (!anyVerified && lastReason.contains("429")) {
                return DetectionResult(
                    ok = false, providerId = spec.id, displayName = spec.displayName, baseUrl = url,
                    error = "Valid ${spec.displayName} key, but rate-limited during test ($lastReason)."
                )
            }
        }

        val ms = (System.nanoTime() - t0) / 1_000_000L
        return DetectionResult(
            ok = true,
            providerId = spec.id,
            displayName = spec.displayName,
            baseUrl = url,
            modelId = verifiedModel,
            plannerSpec = "${spec.id}:$verifiedModel",
            supportsVision = verifiedVision,
            latencyMs = ms,
            availableModels = models.take(150),
            message = if (verifiedVision) "Vision + Accessibility ready" else "Accessibility Fast Mode ready"
        )
    }

    private fun buildModelsRequest(spec: ProviderSpec, url: String, apiKey: String): Request {
        val b = Request.Builder().url("$url/models").header("Accept", "application/json").get()
        when (spec.protocol) {
            ProviderProtocol.ANTHROPIC -> {
                if (apiKey.isNotBlank()) b.header("x-api-key", apiKey)
                b.header("anthropic-version", "2023-06-01")
            }
            ProviderProtocol.GEMINI -> if (apiKey.isNotBlank()) b.header("x-goog-api-key", apiKey)
            else -> {
                if (apiKey.isNotBlank()) b.header("Authorization", "Bearer $apiKey")
                if (spec.id == "openrouter") {
                    b.header("HTTP-Referer", "https://github.com/ikykalok/SkyDive-App")
                    b.header("X-Title", "SkyDive")
                }
            }
        }
        return b.build()
    }

    private fun runTinyCompletionPing(
        client: OkHttpClient,
        spec: ProviderSpec,
        url: String,
        apiKey: String,
        model: String
    ): Pair<Boolean, String> = runCatching {
        val req = when (spec.protocol) {
            ProviderProtocol.GEMINI -> {
                val clean = model.removePrefix("models/")
                val body = buildJsonObject {
                    put("contents", buildJsonArray {
                        add(buildJsonObject {
                            put("parts", buildJsonArray { add(buildJsonObject { put("text", "OK") }) })
                        })
                    })
                    put("generationConfig", buildJsonObject { put("maxOutputTokens", 4) })
                }
                Request.Builder().url("$url/models/$clean:generateContent")
                    .header("x-goog-api-key", apiKey)
                    .post(body.toString().toRequestBody(jsonMedia)).build()
            }
            ProviderProtocol.ANTHROPIC -> {
                val body = buildJsonObject {
                    put("model", model)
                    put("max_tokens", 4)
                    put("messages", buildJsonArray {
                        add(buildJsonObject { put("role", "user"); put("content", "OK") })
                    })
                }
                Request.Builder().url("$url/messages")
                    .header("x-api-key", apiKey)
                    .header("anthropic-version", "2023-06-01")
                    .post(body.toString().toRequestBody(jsonMedia)).build()
            }
            else -> {
                val body = buildJsonObject {
                    put("model", model)
                    put("max_tokens", 4)
                    put("messages", buildJsonArray {
                        add(buildJsonObject { put("role", "user"); put("content", "OK") })
                    })
                }
                Request.Builder().url("$url/chat/completions")
                    .header("Authorization", "Bearer $apiKey")
                    .post(body.toString().toRequestBody(jsonMedia)).build()
            }
        }
        client.newCall(req).execute().use { resp ->
            resp.isSuccessful to "HTTP ${resp.code}"
        }
    }.getOrElse { false to (it.message ?: "ping failed") }

    private fun parseModelIds(raw: String): List<String> {
        val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return emptyList()
        val arr = (root["data"] ?: root["models"]) as? JsonArray ?: return emptyList()
        return arr.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            (obj["id"] ?: obj["name"])?.jsonPrimitive?.content?.trim()?.removePrefix("models/")
                ?.takeIf { it.isNotEmpty() }
        }
    }

    private fun normalizeUrl(raw: String): String {
        val t = raw.trim().trimEnd('/')
        if (t.isEmpty()) return ""
        return if ("://" in t) t else "http://$t"
    }
}
