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
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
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
        val cap = if (supportsVision) "Vision + SoM Ready" else "Accessibility Fast Mode"
        "✓ Connected & Verified: $displayName • $modelId ($cap) • ${latencyMs}ms"
    } else {
        error.ifBlank { "Connection failed" }
    }
}

/**
 * 1-Box Universal API Auto-Detector & Real Completion Verifier (`SkyDive v1.0.4`):
 * CRITICAL FIXES FOR `Invalid openrouter API key (HTTP 401)`:
 * 1. OpenRouter `GET /models` is public & unauthenticated (returns 200 even on bogus keys!).
 *    We now explicitly verify OpenRouter via authenticated `GET /auth/key` BEFORE picking models.
 * 2. In BOTH deterministic and ambiguous detection, we NEVER trust `/models` alone and NEVER
 *    return `ok = true` without a REAL authenticated `POST` completion via `LlmClient.verifyCompletion(...)`!
 * 3. Strictly sanitizes pasted keys via `SecretRedactor.sanitizeApiKey()` (spaces, newlines, quotes, Bearer).
 * 4. Distinct clear error reporting for 401 vs 402 (credits) vs 403 vs 404 vs 429.
 */
object ApiAutoDetector {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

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

    // Note: providers with authenticated `/models` are probed first; OpenRouter uses `/auth/key`!
    private val ambiguousCandidates: List<String> = listOf(
        "openai",
        "deepseek",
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
        "nvidia",
        "openrouter"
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
            val parsed = normalized.toHttpUrlOrNullOrFallback(normalized)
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
        val key = SecretRedactor.sanitizeApiKey(apiKey)
        if (key.isEmpty()) return null
        return prefixMap.firstOrNull { key.startsWith(it.first) }?.second
    }

    private fun String.toHttpUrlOrNullOrFallback(raw: String): okhttp3.HttpUrl? =
        okhttp3.HttpUrl.Companion.run { raw.toHttpUrlOrNull() }

    /** Picks the best actually-available fast model from a live /models list. */
    fun pickBestModel(providerId: String, models: List<String>, fallback: String): Pair<String, Boolean> {
        if (models.isEmpty()) return fallback to supportsVisionHeuristic(providerId, fallback)
        val filtered = models.filterNot { m ->
            val l = m.lowercase()
            l.contains("embed") || l.contains("whisper") || l.contains("tts") ||
                l.contains("dall-e") || l.contains("imagen") || l.contains("moderation") ||
                l.contains("rerank") || l == "fusion" || l.startsWith("fusion:") || l == "openrouter/auto"
        }.ifEmpty { models }

        val preferredTokens = when (providerId) {
            "gemini" -> listOf("gemini-2.5-flash", "gemini-2.0-flash", "gemini-2.5-pro", "gemini-1.5-flash")
            "anthropic" -> listOf("claude-sonnet-4", "claude-3-5-sonnet", "claude-3-5-haiku", "claude-3-haiku")
            "openai" -> listOf("gpt-4o-mini", "gpt-4.1-mini", "gpt-4o", "gpt-4.1")
            "openrouter" -> listOf(
                "google/gemini-2.5-flash",
                "openai/gpt-4o-mini",
                "anthropic/claude-3.5-haiku",
                "google/gemini-2.0-flash-001",
                "qwen/qwen2.5-vl-72b-instruct",
                "meta-llama/llama-4-scout"
            )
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
        if (providerId in setOf("gemini", "anthropic", "openai", "freellmapi")) return true
        if (providerId == "openrouter") {
            return m.contains("gemini") || m.contains("gpt-4o") || m.contains("gpt-4.1") ||
                m.contains("claude") || m.contains("vision") || m.contains("-vl") ||
                m.contains("llama-4") || m.contains("pixtral") || m.contains("grok-2-vision")
        }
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
        val key = SecretRedactor.sanitizeApiKey(apiKey)
        val url = normalizeUrl(baseUrl)
        val hint = detectHint(key, url)
        val llm = LlmClient(client)

        if (hint != null) {
            val spec = ProviderRegistry.byId(hint) ?: ProviderRegistry.byId("openai-compatible")!!
            return@withContext probeAndVerifyCompletion(client, llm, spec, key, url, quickProbe = false)
        }

        if (key.isEmpty() && url.isEmpty()) {
            return@withContext DetectionResult(
                ok = false, providerId = "", displayName = "", baseUrl = "",
                error = "Please paste your API key first.",
                fixHint = "Supports Google Gemini, NVIDIA, Anthropic, OpenAI, DeepSeek, xAI, OpenRouter, Groq & more."
            )
        }

        // Parallel authenticated probe across ambiguous providers (9s cap!)
        val candidates = ambiguousCandidates.mapNotNull { ProviderRegistry.byId(it) }
        val results = withTimeoutOrNull(9_000L) {
            coroutineScope {
                candidates.map { spec ->
                    async { probeAndVerifyCompletion(client, llm, spec, key, "", quickProbe = true) }
                }.awaitAll()
            }
        } ?: emptyList()

        // ONLY accept providers whose authenticated completion / auth check truly succeeded!
        results.firstOrNull { it.ok }
            ?: results.firstOrNull { it.error.contains("402") || it.error.contains("429") }
            ?: results.firstOrNull { it.error.contains("401") && results.none { r -> r.ok } }?.takeIf { results.count { r -> !r.error.contains("Unreachable") } == 1 }
            ?: DetectionResult(
                ok = false,
                providerId = "",
                displayName = "Unrecognized Key",
                baseUrl = "",
                error = "Could not verify this API key (${SecretRedactor.maskKeyPreview(key)}) on any provider.",
                fixHint = "Check that the key is active, has no extra text, and your phone has internet."
            )
    }

    private suspend fun probeAndVerifyCompletion(
        client: OkHttpClient,
        llm: LlmClient,
        spec: ProviderSpec,
        apiKey: String,
        overrideUrl: String,
        quickProbe: Boolean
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
                val model = curated.defaultPlanner.substringAfter(':', "auto:smart")
                // Verify real completion!
                val pingRes = llm.verifyCompletion("freellmapi", model, url, apiKey)
                if (pingRes.isFailure) {
                    val err = pingRes.exceptionOrNull()?.message ?: "FreeLLMAPI completion failed"
                    return DetectionResult(
                        ok = false, providerId = "freellmapi", displayName = "FreeLLMAPI", baseUrl = url,
                        error = SecretRedactor.redact(err, listOf(apiKey)),
                        fixHint = "Check FreeLLMAPI key and running server."
                    )
                }
                val ms = (System.nanoTime() - t0) / 1_000_000L
                DetectionResult(
                    ok = true, providerId = "freellmapi", displayName = "FreeLLMAPI",
                    baseUrl = url, modelId = model, plannerSpec = curated.defaultPlanner,
                    supportsVision = true, latencyMs = ms, availableModels = curated.allModels,
                    message = "Verified (${curated.routers.size} routers, ${curated.pinned.size} models)."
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

        // CRITICAL OPENROUTER FIX: verify auth against GET /auth/key BEFORE trusting public /models!
        if (spec.id == "openrouter") {
            val authReq = Request.Builder()
                .url("$url/auth/key")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer $apiKey")
                .header("HTTP-Referer", "https://github.com/ikykalok/SkyDive-App")
                .header("X-Title", "SkyDive")
                .get()
                .build()
            val authCode = runCatching {
                client.newCall(authReq).execute().use { it.code to it.body?.string().orEmpty() }
            }.getOrElse { e ->
                return DetectionResult(
                    ok = false, providerId = spec.id, displayName = spec.displayName, baseUrl = url,
                    error = if (quickProbe) "Unreachable" else "Network error checking OpenRouter: ${SecretRedactor.redact(e.message.orEmpty(), listOf(apiKey))}"
                )
            }
            if (authCode.first != 200) {
                return DetectionResult(
                    ok = false, providerId = spec.id, displayName = spec.displayName, baseUrl = url,
                    error = LlmClient.formatHttpError(authCode.first, "openrouter", spec.defaultPlanner, authCode.second, apiKey),
                    fixHint = "Create or copy an active OpenRouter key from openrouter.ai/keys."
                )
            }
        }

        // Step 1: Fetch live catalog (tolerate restricted /models if real completion succeeds)
        val modelsReq = buildModelsRequest(spec, url, apiKey)
        val modelsResult = runCatching {
            client.newCall(modelsReq).execute().use { resp ->
                if (resp.code in setOf(401, 402, 403, 429)) return@use Pair(resp.code, emptyList<String>())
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
        if (status == 401 || status == 403 || status == 402) {
            return DetectionResult(
                ok = false, providerId = spec.id, displayName = spec.displayName, baseUrl = url,
                error = LlmClient.formatHttpError(status, spec.id, spec.defaultPlanner, "", apiKey),
                fixHint = "Check key & account status on ${spec.displayName}."
            )
        }
        if (status == 429) {
            return DetectionResult(
                ok = false, providerId = spec.id, displayName = spec.displayName, baseUrl = url,
                error = "Valid ${spec.displayName} key, but rate-limited (HTTP 429).",
                fixHint = "Wait a moment or check your quota."
            )
        }

        val (bestModel, _) = pickBestModel(spec.id, models, spec.defaultPlanner)
        val candidates = (listOf(bestModel, spec.defaultPlanner) + models.filterNot {
            it == bestModel || it.lowercase().contains("embed") || it.lowercase().contains("whisper") || it.lowercase().contains("tts")
        }.take(2)).distinct()

        // Step 2: MANDATORY REAL AUTHENTICATED COMPLETION PING via LlmClient (NEVER return green without 200 OK!)
        var verifiedModel: String? = null
        var lastErrorMsg = ""
        var lastHttpCode: Int? = null
        for (cand in candidates) {
            val res = llm.verifyCompletion(spec.id, cand, url, apiKey)
            if (res.isSuccess) {
                verifiedModel = cand
                break
            }
            val ex = res.exceptionOrNull()
            lastHttpCode = (ex as? HttpStatusException)?.code
            lastErrorMsg = ex?.message ?: "Verification ping failed"
            if (lastHttpCode == 401 || lastHttpCode == 402 || lastHttpCode == 403) {
                return DetectionResult(
                    ok = false,
                    providerId = spec.id,
                    displayName = spec.displayName,
                    baseUrl = url,
                    error = SecretRedactor.redact(lastErrorMsg, listOf(apiKey)),
                    fixHint = if (lastHttpCode == 402) "Add credits on ${spec.displayName} or pick a free model." else "Paste a fresh active key from ${spec.displayName}."
                )
            }
        }

        if (verifiedModel == null) {
            return DetectionResult(
                ok = false,
                providerId = spec.id,
                displayName = spec.displayName,
                baseUrl = url,
                error = SecretRedactor.redact(lastErrorMsg.ifBlank { "${spec.displayName} did not respond to verification test." }, listOf(apiKey)),
                fixHint = "Verify your key permissions and internet connection."
            )
        }

        val visionOk = supportsVisionHeuristic(spec.id, verifiedModel)
        val ms = (System.nanoTime() - t0) / 1_000_000L
        return DetectionResult(
            ok = true,
            providerId = spec.id,
            displayName = spec.displayName,
            baseUrl = url,
            modelId = verifiedModel,
            plannerSpec = "${spec.id}:$verifiedModel",
            supportsVision = visionOk,
            latencyMs = ms,
            availableModels = models.take(150),
            message = if (visionOk) "Vision + Set-of-Mark ready" else "Accessibility Fast Mode ready"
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
