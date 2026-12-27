package com.ikykalok.skydive.core.providers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

data class ChatMessage(
    val role: String, // "system", "user", "assistant"
    val content: String
)

/**
 * Pooled HTTP/2 streaming SSE LLM client supporting OpenAI-compatible
 * (including FreeLLMAPI, Ollama, LM Studio, vLLM, Groq, OpenRouter, DeepSeek, etc.),
 * Anthropic Messages (including custom Anthropic-compatible), and Google Gemini.
 */
class LlmClient(
    val httpClient: OkHttpClient = createDefaultClient()
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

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
        val spec = ProviderRegistry.byId(providerId) ?: ProviderRegistry.byId("openai-compatible")!!
        if (spec.id == "freellmapi" && FreeLlmApiAdapter.isForbiddenModel(model)) {
            throw IOException("Model \"fusion\" is disabled for FreeLLMAPI. Use auto:smart or auto:fast.")
        }
        if (spec.protocol == ProviderProtocol.FAKE) {
            emit("say \"Demo mode: I see your screen and would scroll down safely.\"\n")
            emit("done \"Demo dry-run completed\"\n")
            return@flow
        }

        val cleanBase = baseUrl.trim().ifBlank { spec.defaultBaseUrl }.trimEnd('/')
        if (cleanBase.isEmpty()) {
            throw IOException("No Base URL configured for ${spec.displayName}.")
        }

        when (spec.protocol) {
            ProviderProtocol.ANTHROPIC -> streamAnthropic(cleanBase, model, apiKey, messages, jpegFrame, maxTokens, customHeaders).collect { emit(it) }
            ProviderProtocol.GEMINI -> streamGemini(cleanBase, model, apiKey, messages, jpegFrame, maxTokens, customHeaders).collect { emit(it) }
            else -> streamOpenAi(spec.id, cleanBase, model, apiKey, messages, jpegFrame, maxTokens, customHeaders).collect { emit(it) }
        }
    }.flowOn(Dispatchers.IO)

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
        val payload = buildJsonObject {
            put("model", model.ifBlank { "auto:smart" })
            put("stream", true)
            put("max_tokens", maxTokens)
            put("temperature", if (model.lowercase().contains("kimi-")) 1 else 0.2)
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
        if (!apiKey.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer ${apiKey.trim()}")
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
            put("model", model.ifBlank { "claude-sonnet-4-5" })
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
            .url("$baseUrl/messages")
            .header("Accept", "text/event-stream")
            .header("anthropic-version", "2023-06-01")
            .post(payload.toString().toRequestBody(jsonMedia))
        if (!apiKey.isNullOrBlank()) reqBuilder.header("x-api-key", apiKey.trim())
        customHeaders.forEach { (k, v) -> if (k.isNotBlank()) reqBuilder.header(k.trim(), v) }

        executeSse(reqBuilder.build(), apiKey, "anthropic") { data ->
            val obj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return@executeSse null
            if (obj["type"]?.jsonPrimitive?.content == "content_block_delta") {
                val delta = obj["delta"] as? JsonObject ?: return@executeSse null
                delta["text"]?.jsonPrimitive?.content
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
            put("generationConfig", buildJsonObject { put("maxOutputTokens", maxTokens) })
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
                    resp.code == 429 -> "$vendor rate limit reached. Wait a moment or pick another model."
                    else -> "HTTP ${resp.code} from $vendor: $safeErr"
                }
                throw IOException(friendly)
            }

            val source = resp.body?.source() ?: throw IOException("Empty response stream from $vendor.")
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

    companion object {
        private val sharedPool = okhttp3.ConnectionPool(8, 5, TimeUnit.MINUTES)

        fun createDefaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectionPool(sharedPool)
            .addInterceptor(SkyDiveNetworkPolicy())
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /** Pre-warms DNS/TCP/TLS connection pool off the main thread for lower TTFT. */
    fun warmConnection(baseUrl: String) {
        val clean = baseUrl.trim().trimEnd('/')
        if (clean.isEmpty() || !clean.startsWith("http")) return
        runCatching {
            val req = Request.Builder().url(clean).head().build()
            httpClient.newCall(req).enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: IOException) {}
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    response.close()
                }
            })
        }
    }
}
