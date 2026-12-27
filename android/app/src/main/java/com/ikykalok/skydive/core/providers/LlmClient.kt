package com.ikykalok.skydive.core.providers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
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
 * Pooled HTTP/2 streaming SSE LLM client (SkyDive v1.0.1):
 * - Thinking-off grounding (DeskDive optimization) for ~1s fast actions!
 * - Automatic HTTP-400 image rejection retry in Accessibility-Tree Fast Mode!
 * - Lenient JSON parsing across 20+ global providers.
 * - Live request counter for DeskDive quota awareness.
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
        maxTokens: Int = 512,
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
        val useImage = jpegFrame != null && ApiAutoDetector.supportsVisionHeuristic(spec.id, model)

        try {
            dispatchByProtocol(spec, cleanBase, model, apiKey, messages, if (useImage) jpegFrame else null, maxTokens, customHeaders)
                .collect { emit(it) }
        } catch (e: IOException) {
            // Auto-retry in Accessibility-Tree text-only mode if provider rejected image payload (HTTP 400/422)
            val msg = e.message.orEmpty().lowercase()
            if (useImage && (msg.contains("400") || msg.contains("422") || msg.contains("image") || msg.contains("vision") || msg.contains("multimodal"))) {
                dispatchByProtocol(spec, cleanBase, model, apiKey, messages, null, maxTokens, customHeaders)
                    .collect { emit(it) }
            } else {
                throw e
            }
        }
    }.flowOn(Dispatchers.IO)

    private fun dispatchByProtocol(
        spec: ProviderSpec,
        baseUrl: String,
        model: String,
        apiKey: String?,
        messages: List<ChatMessage>,
        jpegFrame: ByteArray?,
        maxTokens: Int,
        customHeaders: Map<String, String>
    ): Flow<String> = when (spec.protocol) {
        ProviderProtocol.ANTHROPIC -> streamAnthropic(baseUrl, model, apiKey, messages, jpegFrame, maxTokens, customHeaders)
        ProviderProtocol.GEMINI -> streamGemini(baseUrl, model, apiKey, messages, jpegFrame, maxTokens, customHeaders)
        else -> streamOpenAi(spec.id, baseUrl, model, apiKey, messages, jpegFrame, maxTokens, customHeaders)
    }

    private fun streamOpenAi(
        vendor: String,
        baseUrl: String,
        model: String,
        apiKey: String?,
        messages: List<ChatMessage>,
        jpegFrame: ByteArray?,
        maxTokens: Int,
        customHeaders: Map<String, String>
    ): Flow<String> = flow {
        val modelName = model.ifBlank { "auto:smart" }
        val payload = buildJsonObject {
            put("model", modelName)
            put("stream", true)
            put("max_tokens", maxTokens)
            put("temperature", if (modelName.lowercase().contains("kimi-")) 1 else 0.1)
            // DeskDive fast grounding: minimize thinking latency on reasoning models
            if (vendor in setOf("ollama", "qwen", "siliconflow", "nvidia")) {
                put("enable_thinking", false)
            }
            if (vendor == "openai" && (modelName.startsWith("o") || modelName.contains("gpt-5"))) {
                put("reasoning_effort", "low")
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
            val choices = obj["choices"] as? JsonArray ?: return@executeSse null
            val first = choices.firstOrNull() as? JsonObject ?: return@executeSse null
            val delta = first["delta"] as? JsonObject ?: return@executeSse null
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

        val payload = buildJsonObject {
            put("model", model.ifBlank { "claude-3-5-sonnet-latest" })
            put("max_tokens", maxTokens)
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
            if (obj["type"]?.jsonPrimitive?.content == "content_block_delta") {
                (obj["delta"] as? JsonObject)?.get("text")?.jsonPrimitive?.content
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
        customHeaders: Map<String, String>
    ): Flow<String> = flow {
        val cleanModel = model.ifBlank { "gemini-2.5-flash" }.removePrefix("models/")
        val systemText = messages.filter { it.role == "system" }.joinToString("\n\n") { it.content }
        val nonSystem = messages.filter { it.role != "system" }

        val payload = buildJsonObject {
            if (systemText.isNotBlank()) {
                put("systemInstruction", buildJsonObject {
                    put("parts", buildJsonArray { add(buildJsonObject { put("text", systemText) }) })
                })
            }
            put("generationConfig", buildJsonObject {
                put("maxOutputTokens", maxTokens)
                put("temperature", 0.1)
                if (cleanModel.contains("2.5-flash")) {
                    put("thinkingConfig", buildJsonObject { put("thinkingBudget", 0) })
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
                                    put("inlineData", buildJsonObject {
                                        put("mimeType", "image/jpeg")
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
            val candidates = obj["candidates"] as? JsonArray ?: return@executeSse null
            val parts = ((candidates.firstOrNull() as? JsonObject)?.get("content") as? JsonObject)
                ?.get("parts") as? JsonArray ?: return@executeSse null
            parts.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.content }.joinToString("")
                .takeIf { it.isNotEmpty() }
        }.collect { emit(it) }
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
                val errBody = resp.body?.string().orEmpty().take(300)
                val safeErr = SecretRedactor.redact(errBody, secrets)
                val friendly = when {
                    resp.code == 401 || resp.code == 403 -> "Invalid $vendor API key (HTTP ${resp.code})."
                    resp.code == 429 -> "$vendor rate limit reached (429). Wait a moment or try another model."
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

        fun createDefaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectionPool(sharedPool)
            .addInterceptor(SkyDiveNetworkPolicy())
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
