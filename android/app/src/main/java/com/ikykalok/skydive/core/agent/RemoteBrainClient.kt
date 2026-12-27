package com.ikykalok.skydive.core.agent

import com.ikykalok.skydive.core.config.ExecutionMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Optional Remote Brain Mode client speaking protocol/freefall-protocol.v1.json.
 * Default Android mode is 100% standalone on-device with no PC required.
 */
class RemoteBrainClient(
    private val httpClient: OkHttpClient,
    private val onCommands: (List<String>) -> Unit,
    private val onSay: (String) -> Unit,
    private val onStatus: (String) -> Unit
) {
    private val json = Json { ignoreUnknownKeys = true }
    private var webSocket: WebSocket? = null
    private var frameSeq = 0

    fun connect(wsUrl: String, mode: ExecutionMode) {
        disconnect()
        val req = Request.Builder().url(wsUrl).build()
        webSocket = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val hello = buildJsonObject {
                    put("type", "session.create")
                    put("data", buildJsonObject {
                        put("client", "skydive-android/0.3.1")
                        put("platform", "android")
                        put("mode", mode.wireName)
                        put("capabilities", buildJsonArray {
                            add("ax.elements")
                            add("draw")
                            add("say.stream")
                        })
                    })
                }
                webSocket.send(hello.toString())
                onStatus("Connected to remote brain")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val env = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                val type = env["type"]?.jsonPrimitive?.content.orEmpty()
                val data = env["data"] as? JsonObject ?: return
                when (type) {
                    "computer.commands" -> {
                        val lines = (data["commands"] as? JsonArray)
                            ?.mapNotNull { (it as? JsonObject)?.get("line")?.jsonPrimitive?.content }
                            .orEmpty()
                        if (lines.isNotEmpty()) onCommands(lines)
                    }
                    "say", "say.partial" -> {
                        val msg = data["text"]?.jsonPrimitive?.content.orEmpty()
                        if (msg.isNotBlank()) onSay(msg)
                    }
                    "error" -> {
                        onStatus(data["message"]?.jsonPrimitive?.content ?: "Remote brain error")
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                onStatus("Remote brain error: ${t.message ?: "unreachable"}")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                onStatus("Remote brain disconnected")
            }
        })
    }

    fun sendTextPrompt(text: String) {
        val env = buildJsonObject {
            put("type", "input.text.append")
            put("data", buildJsonObject { put("text", text) })
        }
        webSocket?.send(env.toString())
    }

    /** Sends binary frame with protocol v1 header (>BdI: kind=1, ts=float64, seq=uint32). */
    fun sendScreenFrame(jpeg: ByteArray) {
        val ws = webSocket ?: return
        val buf = ByteBuffer.allocate(13 + jpeg.size).order(ByteOrder.BIG_ENDIAN)
        buf.put(1.toByte()) // screen_frame
        buf.putDouble(System.currentTimeMillis() / 1000.0)
        buf.putInt(frameSeq++)
        buf.put(jpeg)
        ws.send(ByteString.of(*buf.array()))
    }

    fun disconnect() {
        webSocket?.close(1000, "closed")
        webSocket = null
    }
}
