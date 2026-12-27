package com.ikykalok.skydive.core.providers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class ChatMessage(
    val role: String,
    val content: String
)

/**
 * Pooled HTTP/2 streaming SSE LLM client ported from `freefall-main`:
 * - Exact Gemini generation support: THINKING_HEADROOM (+2048 tokens) so thinking never starves
 *   commands, Gemini 2/3/3.8/4 thinkingConfig rules, skipping `thought=true` parts, temperature rules,
 *   and automatic HTTP-400 retry without `thinkingConfig`.
 * - Coordinate space detection (`usesNorm1000`) matching `freefall-main` (Gemini, Qwen-VL, etc.).
 * - Automatic HTTP 400/422 recovery across ALL OpenAI-compatible providers: strips optional
 *   thinking/effort params OR drops image_url to Accessibility+OCR text-only seamlessly!
 * - Inspects inline SSE JSON error objects inside HTTP 200 streams cleanly.
 */
class LlmClient(
    val httpClient: OkHttpClient = createDefaultClient()
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    val requestCount = AtomicInteger(0)

    fun streamCompletion(
        providerId: String,
        model: String,
        baseUrl: String,
        apiKey: String?,
        messages: List<ChatMessage>,
        jpegFrame: ByteArray? = null,
        maxTokens: Int = 550,
        customHeaders: Map<String, String> = emptyMap()
    ): Flow<String> = flow {
        val spec = ProviderRegistry.byId(providerId) ?: ProviderRegistry.byId("openai-compatible")!!
        if (spec.id == "freellmapi" && FreeLlmApiAdapter.isForbiddenModel(model)) {
            throw IOException("Model \"fusion\" is disabled for FreeLLMAPI. Use auto:smart or auto:fast.")
        }
        if (spec.protocol == ProviderProtocol.FAKE) {
            emit("say \"Demo mode active — scrolling down safely.\"\n")
            emit("scroll 540 1200 0 420\n")
            emit("done \"Demo dry-run finished!\"\n")
            return@flow
        }

        val cleanBase = baseUrl.trim().ifBlank { spec.defaultBaseUrl }.trimEnd('/')
        if (cleanBase.isEmpty()) throw IOException("No API endpoint configured. Paste your API key and tap Connect.")

        requestCount.incrementAndGet()
        val initialUseImage = jpegFrame != null && ApiAutoDetector.supportsVisionHeuristic(spec.id, model)

        var useImage = initialUseImage
        var includeThinkingOpts = true
        var lastError: IOException? = null

        // Up to 3 clean recovery attempts (full -> drop thinking options -> drop image payload)
        for (attempt in 0 until 3) {
            var emittedAny = false
            try {
                dispatchByProtocol(
                    spec = spec,
                    baseUrl = cleanBase,
                    model = model,
                    apiKey = apiKey,
                    messages = messages,
                    jpegFrame = if (useImage) jpegFrame else null,
                    maxTokens = maxTokens,
                    includeThinkingOpts = includeThinkingOpts,
                    customHeaders = customHeaders
                ).collect { delta ->
                    emittedAny = true
                    emit(delta)
                }
                return@flow
            } catch (e: IOException) {
                lastError = e
                if (emittedAny) throw e
                val msg = e.message.orEmpty().lowercase()
                val isClientSchemaErr = msg.contains("http 400") || msg.contains("http 422") ||
                    msg.contains("invalid argument") || msg.contains("unknown") || msg.contains("extra inputs")
                if (!isClientSchemaErr) throw e

                if (includeThinkingOpts && (attempt == 0)) {
                    includeThinkingOpts = false
                    if (msg.contains("image") || msg.contains("vision") || msg.contains("multimodal")) {
                        useImage = false
                    }
                    continue
                }
                if (useImage) {
                    useImage = false
                    continue
                }
                throw e
            }
        }
        throw (lastError ?: IOException("Unknown API error"))
    }.flowOn(Dispatchers.IO)

    private fun dispatchByProtocol(
        spec: ProviderSpec,
        baseUrl: String,
        model: String,
        apiKey: String?,
        messages: List<ChatMessage>,
        jpegFrame: ByteArray?,
        maxTokens: Int,
        includeThinkingOpts: Boolean,
        customHeaders: Map<String, String>
    ): Flow<String> = when (spec.protocol) {
        ProviderProtocol.ANTHROPIC -> streamAnthropic(baseUrl, model, apiKey, messages, jpegFrame, maxTokens, customHeaders)
        ProviderProtocol.GEMINI -> streamGemini(baseUrl, model, apiKey, messages, jpegFrame, maxTokens, includeThinkingOpts, customHeaders)
        else -> streamOpenAi(spec.id, baseUrl, model, apiKey, messages, jpegFrame, maxTokens, includeThinkingOpts, customHeaders)
    }

    private fun streamOpenAi(
        vendor: String,
        baseUrl: String,
        model: String,
        apiKey: String?,
        messages: List<ChatMessage>,
        jpegFrame: ByteArray?,
        maxTokens: Int,
        includeThinkingOpts: Boolean,
        customHeaders: Map<String, String>
    ): Flow<String> = flow {
        val modelName = model.ifBlank { "auto:smart" }
        val payload = buildJsonObject {
            put("model", modelName)
            put("stream", true)
            put("max_tokens", maxTokens)
            put("temperature", if (modelName.lowercase().contains("kimi-")) 1 else 0.15)
            if (includeThinkingOpts) {
                if (vendor in setOf("ollama", "qwen", "siliconflow")) {
                    put("enable_thinking", false)
                }
                if (vendor == "openai" && (modelName.startsWith("o") || modelName.contains("gpt-5"))) {
                    put("reasoning_effort", "low")
                }
            }
            put("messages", buildJsonArray {
                messages.forEachIndexed { idx, msg ->
                    add(buildJsonObject {
                        put("role", msg.role)
                        if (jpegFrame != null && idx == messages.lastIndex && msg.role == "user") {
                            val b64 = Base64.getEncoder().encodeToString(jpegFrame)
                            put("content", buildJsonArray {
                                add(buildJsonObject {
                                    put("type", "image_url")
                                    put("image_url", buildJsonObject { put("url", "data:image/jpeg;base64,$b64") })
                                })
                                add(buildJsonObject {
                                    put("type", "text")
                                    put("text", msg.content)
                                })
                            })
                        } else {
                            put("content", msg.content)
                        }
                    })
                }
            })
        }

        val reqBuilder = Request.Builder()
            .url("$baseUrl/chat/completions")
            .header("Accept", "text/event-stream")
            .post(payload.toString().toRequestBody(jsonMedia))
        if (!apiKey.isNullOrBlank()) reqBuilder.header("Authorization", "Bearer ${apiKey.trim()}")
        if (vendor == "openrouter") {
            reqBuilder.header("HTTP-Referer", "https://github.com/ikykalok/SkyDive-App")
            reqBuilder.header("X-Title", "SkyDive")
        }
        customHeaders.forEach { (k, v) -> if (k.isNotBlank()) reqBuilder.header(k.trim(), v) }

        executeSse(reqBuilder.build(), apiKey, vendor) { data ->
            val obj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return@executeSse null
            (obj["error"] as? JsonObject)?.let { errObj ->
                val errMsg = errObj["message"]?.jsonPrimitive?.content ?: errObj.toString()
                throw IOException("$vendor error: ${SecretRedactor.redact(errMsg, listOfNotNull(apiKey))}")
            }
            val choices = obj["choices"] as? JsonArray ?: return@executeSse null
            val first = choices.firstOrNull() as? JsonObject ?: return@executeSse null
            val delta = (first["delta"] ?: first["message"]) as? JsonObject ?: return@executeSse null
            delta["content"]?.jsonPrimitive?.content
        }.collect { emit(it) }
    }

    private fun streamAnthropic(
        baseUrl: String,
        model: String,
        apiKey: String?,
        messages: List<ChatMessage>,
        jpegFrame: ByteArray?,
        maxTokens: Int,
        customHeaders: Map<String, String>
    ): Flow<String> = flow {
        val systemText = messages.filter { it.role == "system" }.joinToString("\n\n") { it.content }
        val nonSystem = messages.filter { it.role != "system" }
        val cleanModel = model.ifBlank { "claude-3-5-sonnet-latest" }
        val budget = maxOf(maxTokens, (maxTokens + 1500).coerceAtMost(32000))

        val payload = buildJsonObject {
            put("model", cleanModel)
            put("max_tokens", budget)
            put("stream", true)
            if (systemText.isNotBlank()) put("system", systemText)
            put("messages", buildJsonArray {
                nonSystem.forEachIndexed { idx, msg ->
                    add(buildJsonObject {
                        put("role", msg.role)
                        if (jpegFrame != null && idx == nonSystem.lastIndex && msg.role == "user") {
                            val b64 = Base64.getEncoder().encodeToString(jpegFrame)
                            put("content", buildJsonArray {
                                add(buildJsonObject {
                                    put("type", "image")
                                    put("source", buildJsonObject {
                                        put("type", "base64")
                                        put("media_type", "image/jpeg")
                                        put("data", b64)
                                    })
                                })
                                add(buildJsonObject { put("type", "text"); put("text", msg.content) })
                            })
                        } else {
                            put("content", msg.content)
                        }
                    })
                }
            })
        }

        val reqBuilder = Request.Builder()
            .url("$baseUrl/messages")
            .header("Accept", "text/event-stream")
            .header("anthropic-version", "2023-06-01")
            .post(payload.toString().toRequestBody(jsonMedia))
        if (!apiKey.isNullOrBlank()) reqBuilder.header("x-api-key", apiKey.trim())
        customHeaders.forEach { (k, v) -> if (k.isNotBlank()) reqBuilder.header(k.trim(), v) }

        executeSse(reqBuilder.build(), apiKey, "anthropic") { data ->
            val obj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return@executeSse null
            if (obj["type"]?.jsonPrimitive?.content == "error") {
                val msg = (obj["error"] as? JsonObject)?.get("message")?.jsonPrimitive?.content ?: "Anthropic error"
                throw IOException(SecretRedactor.redact(msg, listOfNotNull(apiKey)))
            }
            if (obj["type"]?.jsonPrimitive?.content == "content_block_delta") {
                val delta = obj["delta"] as? JsonObject ?: return@executeSse null
                if (delta["type"]?.jsonPrimitive?.content == "text_delta") {
                    delta["text"]?.jsonPrimitive?.content
                } else null
            } else null
        }.collect { emit(it) }
    }

    private fun streamGemini(
        baseUrl: String,
        model: String,
        apiKey: String?,
        messages: List<ChatMessage>,
        jpegFrame: ByteArray?,
        maxTokens: Int,
        includeThinkingOpts: Boolean,
        customHeaders: Map<String, String>
    ): Flow<String> = flow {
        val cleanModel = model.ifBlank { "gemini-2.5-flash" }.removePrefix("models/")
        val systemText = messages.filter { it.role == "system" }.joinToString("\n\n") { it.content }
        val nonSystem = messages.filter { it.role != "system" }

        val (major, minor) = geminiModelVersion(cleanModel)
        val isFlash = "flash" in cleanModel.lowercase()
        val supportsTemp = major < 3 || (major == 3 && minor < 5) || (!isFlash && major == 3)
        // freefall-main THINKING_HEADROOM (+2048 tokens) so thinking never starves command lines!
        val outputBudget = maxOf(maxTokens, (maxTokens + 2048).coerceAtMost(32768))

        val payload = buildJsonObject {
            if (systemText.isNotBlank()) {
                put("systemInstruction", buildJsonObject {
                    put("parts", buildJsonArray { add(buildJsonObject { put("text", systemText) }) })
                })
            }
            put("generationConfig", buildJsonObject {
                put("maxOutputTokens", outputBudget)
                if (supportsTemp) put("temperature", 0.2)
                if (includeThinkingOpts) {
                    when {
                        major >= 4 -> put("thinkingConfig", buildJsonObject { put("thinkingLevel", "low") })
                        isFlash && major < 3 -> put("thinkingConfig", buildJsonObject { put("thinkingBudget", 0) })
                        isFlash && major == 3 && minor >= 8 -> put("thinkingConfig", buildJsonObject { put("thinkingLevel", "low") })
                        isFlash && major == 3 -> put("thinkingConfig", buildJsonObject { put("thinkingLevel", "minimal") })
                    }
                }
            })
            put("contents", buildJsonArray {
                nonSystem.forEachIndexed { idx, msg ->
                    add(buildJsonObject {
                        put("role", if (msg.role == "assistant") "model" else "user")
                        put("parts", buildJsonArray {
                            if (jpegFrame != null && idx == nonSystem.lastIndex && msg.role == "user") {
                                val b64 = Base64.getEncoder().encodeToString(jpegFrame)
                                add(buildJsonObject {
                                    put("inline_data", buildJsonObject {
                                        put("mime_type", "image/jpeg")
                                        put("data", b64)
                                    })
                                })
                            }
                            add(buildJsonObject { put("text", msg.content) })
                        })
                    })
                }
            })
        }

        val reqBuilder = Request.Builder()
            .url("$baseUrl/models/$cleanModel:streamGenerateContent?alt=sse")
            .header("Accept", "text/event-stream")
            .post(payload.toString().toRequestBody(jsonMedia))
        if (!apiKey.isNullOrBlank()) reqBuilder.header("x-goog-api-key", apiKey.trim())
        customHeaders.forEach { (k, v) -> if (k.isNotBlank()) reqBuilder.header(k.trim(), v) }

        executeSse(reqBuilder.build(), apiKey, "gemini") { data ->
            val obj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return@executeSse null
            (obj["error"] as? JsonObject)?.let { errObj ->
                val status = errObj["status"]?.jsonPrimitive?.content ?: "ERROR"
                val msg = errObj["message"]?.jsonPrimitive?.content ?: errObj.toString()
                throw IOException("Gemini $status: ${SecretRedactor.redact(msg, listOfNotNull(apiKey))}")
            }
            val candidates = obj["candidates"] as? JsonArray ?: return@executeSse null
            val parts = ((candidates.firstOrNull() as? JsonObject)?.get("content") as? JsonObject)
                ?.get("parts") as? JsonArray ?: return@executeSse null
            // Skip Gemini thought parts cleanly (freefall-main gemini.py)
            parts.mapNotNull { partEl ->
                val pObj = partEl as? JsonObject ?: return@mapNotNull null
                val isThought = pObj["thought"]?.jsonPrimitive?.booleanOrNull == true
                if (isThought) null else pObj["text"]?.jsonPrimitive?.content
            }.joinToString("").takeIf { it.isNotEmpty() }
        }.collect { emit(it) }
    }

    private fun geminiModelVersion(model: String): Pair<Int, Int> {
        val low = model.lowercase()
        val m = Regex("""gemini-(\d+)(?:\.(\d+))?""").find(low)
        if (m != null) {
            return (m.groupValues[1].toIntOrNull() ?: 2) to (m.groupValues[2].toIntOrNull() ?: 0)
        }
        val tail = low.substringAfter("gemini-", "")
        if (tail.isNotEmpty() && !tail.any { it.isDigit() }) return 4 to 0
        return 2 to 0
    }

    private fun executeSse(
        request: Request,
        apiKey: String?,
        vendor: String,
        extractDelta: (String) -> String?
    ): Flow<String> = flow {
        val secrets = listOfNotNull(apiKey)
        httpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string().orEmpty().take(360)
                val safeErr = SecretRedactor.redact(errBody, secrets)
                val friendly = when {
                    resp.code == 401 || resp.code == 403 -> "Invalid $vendor API key (HTTP ${resp.code})."
                    resp.code == 429 -> "$vendor rate limit reached (HTTP 429). Wait a moment or try another model."
                    else -> "HTTP ${resp.code} from $vendor: $safeErr"
                }
                throw IOException(friendly)
            }

            val source = resp.body?.source() ?: throw IOException("Empty stream from $vendor.")
            while (!source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data.isEmpty() || data == "[DONE]") continue
                val delta = extractDelta(data)
                if (!delta.isNullOrEmpty()) emit(delta)
            }
        }
    }

    fun warmConnection(baseUrl: String) {
        val clean = baseUrl.trim().trimEnd('/')
        if (clean.isEmpty() || !clean.startsWith("http")) return
        runCatching {
            val req = Request.Builder().url(clean).head().build()
            httpClient.newCall(req).enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: IOException) {}
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) { response.close() }
            })
        }
    }

    companion object {
        private val sharedPool = ConnectionPool(8, 5, TimeUnit.MINUTES)

        /** Matches `freefall-main/src/freefall/commands.py` model_space / gemini coordinate_space. */
        fun usesNorm1000(providerId: String, modelId: String): Boolean {
            val p = providerId.lowercase()
            val m = modelId.lowercase()
            return p == "gemini" || "gemini" in m || "qwen" in m || "glm-" in m
        }

        fun createDefaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectionPool(sharedPool)
            .addInterceptor(SkyDiveNetworkPolicy())
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(50, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
