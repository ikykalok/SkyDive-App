package com.ikykalok.skydive.core.providers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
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

class HttpStatusException(
    val code: Int,
    val vendor: String,
    override val message: String
) : IOException(message)

/**
 * Pooled HTTP/2 streaming SSE LLM client (`SkyDive v1.0.4`):
 * - Uses ONE shared pipeline for BOTH `Connect` verification (`verifyCompletion`) and live tasks!
 * - Sanitizes API keys via `SecretRedactor.sanitizeApiKey()` before putting them into ANY header.
 * - Distinct human-readable error classification for 401 vs 402 (credits) vs 403 vs 404 vs 429 vs 400.
 * - Exact Gemini THINKING_HEADROOM (+2048 tokens) + `thought` skipping + Anthropic/OpenAI retry recovery.
 */
class LlmClient(
    val httpClient: OkHttpClient = createDefaultClient()
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    val requestCount = AtomicInteger(0)

    /**
     * Runs a real 1-turn authenticated completion using the EXACT runtime code path.
     * Used by BOTH `ApiAutoDetector` (during Connect) and Home's "Verify AI Brain" check!
     */
    suspend fun verifyCompletion(
        providerId: String,
        model: String,
        baseUrl: String,
        apiKey: String?,
        promptText: String = "Reply with OK only.",
        customHeaders: Map<String, String> = emptyMap()
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val out = StringBuilder()
            streamCompletion(
                providerId = providerId,
                model = model,
                baseUrl = baseUrl,
                apiKey = apiKey,
                messages = listOf(ChatMessage("user", promptText)),
                jpegFrame = null,
                maxTokens = 32,
                customHeaders = customHeaders
            ).collect { out.append(it) }
            val txt = out.toString().trim()
            if (txt.isEmpty()) throw IOException("$providerId returned an empty reply for model '$model'.")
            txt
        }
    }

    fun streamCompletion(
        providerId: String,
        model: String,
        baseUrl: String,
        apiKey: String?,
        messages: List<ChatMessage>,
        jpegFrame: ByteArray? = null,
        maxTokens: Int = 600,
        customHeaders: Map<String, String> = emptyMap()
    ): Flow<String> = flow {
        val normalizedId = providerId.trim().lowercase()
        val spec = ProviderRegistry.byId(normalizedId) ?: ProviderRegistry.byId("openai-compatible")!!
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

        val cleanKey = apiKey?.let { SecretRedactor.sanitizeApiKey(it) }?.takeIf { it.isNotEmpty() }
        if (!spec.keyOptional && cleanKey == null) {
            throw HttpStatusException(401, spec.id, "Missing ${spec.displayName} API key. Please paste and connect your key.")
        }

        requestCount.incrementAndGet()
        val initialUseImage = jpegFrame != null && ApiAutoDetector.supportsVisionHeuristic(spec.id, model)

        var useImage = initialUseImage
        var includeThinkingOpts = true
        var lastError: IOException? = null

        for (attempt in 0 until 3) {
            var emittedAny = false
            try {
                dispatchByProtocol(
                    spec = spec,
                    baseUrl = cleanBase,
                    model = model,
                    apiKey = cleanKey,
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
                val httpCode = (e as? HttpStatusException)?.code
                val msg = e.message.orEmpty().lowercase()
                val isClientSchemaErr = httpCode == 400 || httpCode == 422 ||
                    msg.contains("http 400") || msg.contains("http 422") ||
                    msg.contains("invalid argument") || msg.contains("extra inputs")
                if (!isClientSchemaErr) throw e

                if (includeThinkingOpts && attempt == 0) {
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
                if (vendor in setOf("groq", "cerebras") && ("qwen" in modelName.lowercase() || "deepseek" in modelName.lowercase())) {
                    put("reasoning_effort", "none")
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
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMedia))
        if (!apiKey.isNullOrBlank()) reqBuilder.header("Authorization", "Bearer $apiKey")
        if (vendor == "openrouter") {
            reqBuilder.header("HTTP-Referer", "https://github.com/ikykalok/SkyDive-App")
            reqBuilder.header("X-Title", "SkyDive")
        }
        customHeaders.forEach { (k, v) -> if (k.isNotBlank()) reqBuilder.header(k.trim(), v) }

        executeSse(reqBuilder.build(), apiKey, vendor, modelName) { data ->
            val obj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return@executeSse null
            (obj["error"] as? JsonObject)?.let { errObj ->
                val code = errObj["code"]?.jsonPrimitive?.content?.toIntOrNull() ?: 500
                val errMsg = errObj["message"]?.jsonPrimitive?.content ?: errObj.toString()
                throw HttpStatusException(code, vendor, formatHttpError(code, vendor, modelName, errMsg, apiKey))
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
            .header("Content-Type", "application/json")
            .header("anthropic-version", "2023-06-01")
            .post(payload.toString().toRequestBody(jsonMedia))
        if (!apiKey.isNullOrBlank()) reqBuilder.header("x-api-key", apiKey)
        customHeaders.forEach { (k, v) -> if (k.isNotBlank()) reqBuilder.header(k.trim(), v) }

        executeSse(reqBuilder.build(), apiKey, "anthropic", cleanModel) { data ->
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
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMedia))
        if (!apiKey.isNullOrBlank()) reqBuilder.header("x-goog-api-key", apiKey)
        customHeaders.forEach { (k, v) -> if (k.isNotBlank()) reqBuilder.header(k.trim(), v) }

        executeSse(reqBuilder.build(), apiKey, "gemini", cleanModel) { data ->
            val obj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return@executeSse null
            (obj["error"] as? JsonObject)?.let { errObj ->
                val code = errObj["code"]?.jsonPrimitive?.content?.toIntOrNull() ?: 400
                val status = errObj["status"]?.jsonPrimitive?.content ?: "ERROR"
                val msg = errObj["message"]?.jsonPrimitive?.content ?: errObj.toString()
                throw HttpStatusException(code, "gemini", "Gemini $status (HTTP $code): ${SecretRedactor.redact(msg, listOfNotNull(apiKey))}")
            }
            val candidates = obj["candidates"] as? JsonArray ?: return@executeSse null
            val parts = ((candidates.firstOrNull() as? JsonObject)?.get("content") as? JsonObject)
                ?.get("parts") as? JsonArray ?: return@executeSse null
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
        modelName: String,
        extractDelta: (String) -> String?
    ): Flow<String> = flow {
        httpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string().orEmpty().take(360)
                throw HttpStatusException(resp.code, vendor, formatHttpError(resp.code, vendor, modelName, errBody, apiKey))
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

        fun formatHttpError(
            code: Int,
            vendor: String,
            modelName: String,
            rawBody: String,
            apiKey: String?
        ): String {
            val secrets = listOfNotNull(apiKey)
            val serverMsg = runCatching {
                val root = Json { ignoreUnknownKeys = true; isLenient = true }.parseToJsonElement(rawBody) as? JsonObject
                ((root?.get("error") as? JsonObject)?.get("message") ?: root?.get("message"))?.jsonPrimitive?.content
            }.getOrNull()?.take(180) ?: rawBody.take(160)
            val safeMsg = SecretRedactor.redact(serverMsg, secrets).trim()
            val masked = if (!apiKey.isNullOrBlank()) " (${SecretRedactor.maskKeyPreview(apiKey)})" else ""

            return when (code) {
                401 -> "Invalid $vendor API key$masked (HTTP 401)${if (safeMsg.isNotBlank()) ": $safeMsg" else "."}"
                402 -> "Insufficient credits / billing required on $vendor (HTTP 402)${if (safeMsg.isNotBlank()) ": $safeMsg" else "."}"
                403 -> "Access denied or blocked on $vendor (HTTP 403)${if (safeMsg.isNotBlank()) ": $safeMsg" else "."}"
                404 -> "Model '$modelName' not found on $vendor (HTTP 404)."
                429 -> "$vendor rate limit / quota reached (HTTP 429). Wait a moment or switch model."
                else -> "HTTP $code from $vendor: $safeMsg"
            }
        }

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
