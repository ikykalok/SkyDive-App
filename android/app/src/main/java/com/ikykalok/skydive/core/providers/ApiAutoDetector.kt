package com.ikykalok.skydive.core.providers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

data class DetectionResult(
    val ok: Boolean,
    val providerId: String,
    val displayName: String,
    val baseUrl: String,
    val plannerSpec: String,
    val deciderSpec: String,
    val sttSpec: String,
    val latencyMs: Long,
    val availableModels: List<String> = emptyList(),
    val message: String = "",
    val error: String = "",
    val fixHint: String = ""
) {
    fun summaryBadge(): String = if (ok) {
        "Connected to $displayName • Planner: $plannerSpec • Fast Decider: $deciderSpec • Latency: ${latencyMs}ms"
    } else {
        error.ifBlank { "Connection failed" }
    }
}

/**
 * 1-field smart API auto-detection engine matching src/freefall/providers/autodetect.py.
 */
object ApiAutoDetector {
    private val json = Json { ignoreUnknownKeys = true }

    private val prefixMap: List<Pair<String, String>> = listOf(
        "sk-ant-" to "anthropic",
        "sk-or-" to "openrouter",
        "sk-proj-" to "openai",
        "sk-svcacct-" to "openai",
        "AIza" to "gemini",
        "gsk_" to "groq",
        "xai-" to "xai",
        "hf_" to "huggingface",
        "nvapi-" to "nvidia",
        "csk-" to "cerebras",
        "fw_" to "fireworks",
        "pplx-" to "perplexity",
        "vck_" to "vercel",
        "r8_" to "replicate"
    )

    private val portMap = mapOf(
        31415 to "freellmapi",
        11434 to "ollama",
        1234 to "lmstudio",
        8000 to "vllm",
        8080 to "llamacpp"
    )

    private val ambiguousSkCandidates = listOf("openai", "deepseek", "moonshot", "siliconflow", "together")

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
                    "openrouter.ai" in host -> "openrouter"
                    "api.openai.com" in host -> "openai"
                    "api.anthropic.com" in host -> "anthropic"
                    "generativelanguage.googleapis.com" in host -> "gemini"
                    "api.groq.com" in host -> "groq"
                    "api.deepseek.com" in host -> "deepseek"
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
                    "integrate.api.nvidia.com" in host -> "nvidia"
                    "api.moonshot" in host -> "moonshot"
                    "dashscope" in host -> "qwen"
                    "bigmodel.cn" in host -> "zhipu"
                    "openai.azure.com" in host -> "azure"
                    "ai-gateway.vercel.sh" in host -> "vercel"
                    else -> "openai-compatible"
                }
            }
            return "openai-compatible"
        }

        val key = apiKey.trim()
        if (key.isEmpty()) return null
        return prefixMap.firstOrNull { key.startsWith(it.first) }?.second
    }

    suspend fun detectAndTest(
        client: OkHttpClient,
        apiKey: String,
        baseUrl: String = ""
    ): DetectionResult = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        val url = normalizeUrl(baseUrl)
        val hint = detectHint(key, url)

        if (hint != null) {
            val spec = ProviderRegistry.byId(hint) ?: ProviderRegistry.byId("openai-compatible")!!
            return@withContext probeSingle(client, spec, key, url)
        }

        if (key.isEmpty() && url.isEmpty()) {
            return@withContext DetectionResult(
                ok = false,
                providerId = "",
                displayName = "",
                baseUrl = "",
                plannerSpec = "",
                deciderSpec = "local",
                sttSpec = "on-device",
                latencyMs = 0,
                error = "Paste an API key or enter a local server URL.",
                fixHint = "Or tap FreeLLMAPI / Ollama / Demo to start immediately."
            )
        }

        // Concurrent safe probe across ambiguous sk-* OpenAI-compatible vendors.
        val results = ambiguousSkCandidates.mapNotNull { ProviderRegistry.byId(it) }.map { spec ->
            async { probeSingle(client, spec, key, "") }
        }.awaitAll()

        results.firstOrNull { it.ok } ?: results.firstOrNull() ?: DetectionResult(
            ok = false,
            providerId = "openai-compatible",
            displayName = "Unknown Provider",
            baseUrl = url,
            plannerSpec = "",
            deciderSpec = "local",
            sttSpec = "on-device",
            latencyMs = 0,
            error = "Could not detect the provider for this API key.",
            fixHint = "Open Custom / Local Server URL and specify the endpoint manually."
        )
    }

    private suspend fun probeSingle(
        client: OkHttpClient,
        spec: ProviderSpec,
        apiKey: String,
        overrideUrl: String
    ): DetectionResult {
        val url = normalizeUrl(overrideUrl.ifBlank { spec.defaultBaseUrl })
        val t0 = System.nanoTime()

        if (spec.id == "fake") {
            return DetectionResult(
                ok = true,
                providerId = "fake",
                displayName = spec.displayName,
                baseUrl = "",
                plannerSpec = "fake:demo",
                deciderSpec = "local",
                sttSpec = "on-device",
                latencyMs = 0,
                availableModels = listOf("demo"),
                message = "Offline Demo ready (Dry-run & Guide only)."
            )
        }

        if (spec.id == "freellmapi") {
            return try {
                val curated = FreeLlmApiAdapter.probe(client, url, apiKey.ifBlank { null })
                val ms = (System.nanoTime() - t0) / 1_000_000L
                DetectionResult(
                    ok = true,
                    providerId = "freellmapi",
                    displayName = "FreeLLMAPI",
                    baseUrl = url,
                    plannerSpec = curated.defaultPlanner,
                    deciderSpec = curated.defaultDecider,
                    sttSpec = "on-device",
                    latencyMs = ms,
                    availableModels = curated.allModels,
                    message = "Ready with ${curated.routers.size} routers & ${curated.pinned.size} pinned models."
                )
            } catch (e: FreeLlmApiException) {
                val ms = (System.nanoTime() - t0) / 1_000_000L
                val safeMsg = SecretRedactor.redact(e.message ?: "FreeLLMAPI error", listOf(apiKey))
                DetectionResult(
                    ok = false,
                    providerId = "freellmapi",
                    displayName = "FreeLLMAPI",
                    baseUrl = url,
                    plannerSpec = "",
                    deciderSpec = "local",
                    sttSpec = "on-device",
                    latencyMs = ms,
                    error = safeMsg,
                    fixHint = if (e.httpCode == 401 || e.httpCode == 403)
                        "Check your FreeLLMAPI API key."
                    else
                        "Start FreeLLMAPI or verify the IP/port."
                )
            }
        }

        if (url.isBlank()) {
            return DetectionResult(
                ok = false,
                providerId = spec.id,
                displayName = spec.displayName,
                baseUrl = "",
                plannerSpec = "",
                deciderSpec = "local",
                sttSpec = "on-device",
                latencyMs = 0,
                error = "${spec.displayName} needs a Base URL.",
                fixHint = "Enter the endpoint URL under Custom / Local Server URL."
            )
        }

        val reqBuilder = Request.Builder()
            .url("$url/models")
            .header("Accept", "application/json")
            .get()
        when (spec.protocol) {
            ProviderProtocol.ANTHROPIC -> {
                if (apiKey.isNotBlank()) reqBuilder.header("x-api-key", apiKey)
                reqBuilder.header("anthropic-version", "2023-06-01")
            }
            ProviderProtocol.GEMINI -> {
                if (apiKey.isNotBlank()) reqBuilder.header("x-goog-api-key", apiKey)
            }
            else -> {
                if (apiKey.isNotBlank()) reqBuilder.header("Authorization", "Bearer $apiKey")
            }
        }

        return try {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                val ms = (System.nanoTime() - t0) / 1_000_000L
                if (resp.code == 401 || resp.code == 403) {
                    return DetectionResult(
                        ok = false,
                        providerId = spec.id,
                        displayName = spec.displayName,
                        baseUrl = url,
                        plannerSpec = "",
                        deciderSpec = "local",
                        sttSpec = "on-device",
                        latencyMs = ms,
                        error = "Invalid ${spec.displayName} API key (HTTP ${resp.code}).",
                        fixHint = "Double-check your API key and try again."
                    )
                }
                if (!resp.isSuccessful) {
                    return DetectionResult(
                        ok = false,
                        providerId = spec.id,
                        displayName = spec.displayName,
                        baseUrl = url,
                        plannerSpec = "",
                        deciderSpec = "local",
                        sttSpec = "on-device",
                        latencyMs = ms,
                        error = "${spec.displayName} returned HTTP ${resp.code}.",
                        fixHint = "Verify your Base URL and account status."
                    )
                }

                val models = parseModelIds(resp.body?.string().orEmpty())
                val chosenPlanner = if (spec.defaultPlanner in models || models.isEmpty()) {
                    spec.defaultPlanner
                } else {
                    models.first()
                }
                DetectionResult(
                    ok = true,
                    providerId = spec.id,
                    displayName = spec.displayName,
                    baseUrl = url,
                    plannerSpec = "${spec.id}:$chosenPlanner",
                    deciderSpec = spec.defaultDecider,
                    sttSpec = spec.defaultStt,
                    latencyMs = ms,
                    availableModels = models.take(150),
                    message = if (models.isNotEmpty()) "Verified ${models.size} models." else "Connected."
                )
            }
        } catch (e: IOException) {
            val ms = (System.nanoTime() - t0) / 1_000_000L
            DetectionResult(
                ok = false,
                providerId = spec.id,
                displayName = spec.displayName,
                baseUrl = url,
                plannerSpec = "",
                deciderSpec = "local",
                sttSpec = "on-device",
                latencyMs = ms,
                error = SecretRedactor.redact(
                    "${spec.displayName} unreachable: ${e.message ?: "connection failed"}",
                    listOf(apiKey)
                ),
                fixHint = "Check Wi-Fi/internet or confirm the local server is running."
            )
        }
    }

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
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        return if ("://" in trimmed) trimmed else "http://$trimmed"
    }
}
