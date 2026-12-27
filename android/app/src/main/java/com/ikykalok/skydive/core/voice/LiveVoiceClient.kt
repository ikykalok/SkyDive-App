package com.ikykalok.skydive.core.voice

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.atomic.AtomicInteger

/**
 * Opt-in Live Voice Mode WebSocket session (Gemini Live / OpenAI Realtime).
 * Streams microphone audio + ~1fps changed screen frames, supports barge-in
 * interruption, and reports dropped audio packets cleanly.
 */
class LiveVoiceClient(
    private val httpClient: OkHttpClient,
    private val onTranscript: (String) -> Unit,
    private val onToolCommandLine: (String) -> Unit,
    private val onDroppedAudioWarning: (Int) -> Unit,
    private val onStateChange: (Boolean, String?) -> Unit
) {
    private var webSocket: WebSocket? = null
    private val droppedFrames = AtomicInteger(0)

    fun connect(url: String, authHeaderName: String?, authHeaderValue: String?) {
        disconnect()
        val reqBuilder = Request.Builder().url(url)
        if (!authHeaderName.isNullOrBlank() && !authHeaderValue.isNullOrBlank()) {
            reqBuilder.header(authHeaderName, authHeaderValue)
        }
        webSocket = httpClient.newWebSocket(reqBuilder.build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                droppedFrames.set(0)
                onStateChange(true, null)
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                // Route transcript or tool call lines cleanly to the agent loop.
                if (text.contains("\"command\"")) {
                    val cmd = Regex("\"command\"\\s*:\\s*\"([^\"]+)\"").find(text)?.groupValues?.getOrNull(1)
                    if (!cmd.isNullOrBlank()) onToolCommandLine(cmd)
                } else {
                    onTranscript(text.take(240))
                }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                onStateChange(false, t.message ?: "Live voice connection failed.")
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                onStateChange(false, reason.ifBlank { null })
            }
        })
    }

    fun sendAudioChunk(pcm: ByteArray) {
        val ws = webSocket ?: return
        val sent = ws.send(ByteString.of(*pcm))
        if (!sent) {
            val count = droppedFrames.incrementAndGet()
            if (count % 5 == 1) onDroppedAudioWarning(count)
        }
    }

    fun sendBargeInInterrupt() {
        webSocket?.send("""{"type":"response.cancel"}""")
    }

    fun disconnect() {
        webSocket?.close(1000, "stopped")
        webSocket = null
        onStateChange(false, null)
    }
}
