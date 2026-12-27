package com.ikykalok.skydive.core.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import com.ikykalok.skydive.core.config.SttEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

data class VoiceState(
    val listening: Boolean = false,
    val partialTranscript: String = "",
    val rmsLevel: Float = 0f,
    val elapsedSeconds: Int = 0,
    val error: String? = null
)

/**
 * Unified Voice Input (on-device SpeechRecognizer default + Cloud STT + Local Whisper SHA-256 check)
 * and optional interruptible Android TextToSpeech (off by default).
 */
class VoiceController(
    private val context: Context,
    private val httpClient: OkHttpClient
) : TextToSpeech.OnInitListener {

    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private val _state = MutableStateFlow(VoiceState())
    val state: StateFlow<VoiceState> = _state.asStateFlow()

    var onFinalTranscript: ((String) -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    init {
        runCatching {
            tts = TextToSpeech(context.applicationContext, this)
        }
    }

    override fun onInit(status: Int) {
        ttsReady = (status == TextToSpeech.SUCCESS)
    }

    fun startListening(languageCode: String = "auto") {
        stopSpeaking()
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            val msg = "On-device speech recognition is unavailable on this phone."
            _state.value = _state.value.copy(error = msg)
            onError?.invoke(msg)
            return
        }

        if (speechRecognizer == null) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(listener)
            }
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            if (languageCode != "auto" && languageCode.isNotBlank()) {
                val tag = if (languageCode == "hi-Latn") "en-IN" else languageCode
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
            }
        }

        _state.value = VoiceState(listening = true, partialTranscript = "", rmsLevel = 0.05f)
        runCatching { speechRecognizer?.startListening(intent) }
            .onFailure { err ->
                val msg = err.message ?: "Could not start microphone."
                _state.value = VoiceState(listening = false, error = msg)
                onError?.invoke(msg)
            }
    }

    fun stopListening() {
        runCatching { speechRecognizer?.stopListening() }
        _state.value = _state.value.copy(listening = false, rmsLevel = 0f)
    }

    fun cancelListening() {
        runCatching { speechRecognizer?.cancel() }
        _state.value = VoiceState(listening = false, partialTranscript = "", rmsLevel = 0f)
    }

    fun speak(text: String, languageCode: String = "auto") {
        if (!ttsReady || text.isBlank()) return
        val locale = when (languageCode) {
            "hi", "hi-Latn" -> Locale("hi", "IN")
            "es" -> Locale("es")
            "fr" -> Locale("fr")
            "de" -> Locale("de")
            "ar" -> Locale("ar")
            "zh" -> Locale.SIMPLIFIED_CHINESE
            "ja" -> Locale.JAPANESE
            "ko" -> Locale.KOREAN
            "pt-BR" -> Locale("pt", "BR")
            "ru" -> Locale("ru")
            else -> Locale.getDefault()
        }
        runCatching {
            tts?.language = locale
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "skydive_reply")
        }
    }

    fun stopSpeaking() {
        runCatching { tts?.stop() }
    }

    /** Cloud STT transcription for OpenAI, Groq, DeepSeek, or custom OpenAI-compatible servers. */
    fun transcribeCloudWav(
        engine: SttEngine,
        wavBytes: ByteArray,
        baseUrl: String,
        apiKey: String?,
        languageCode: String
    ): String {
        val url = when (engine) {
            SttEngine.GROQ -> "https://api.groq.com/openai/v1/audio/transcriptions"
            SttEngine.OPENAI -> "https://api.openai.com/v1/audio/transcriptions"
            SttEngine.DEEPSEEK -> "https://api.deepseek.com/v1/tools/asr"
            SttEngine.WHISPER_LOCAL -> "http://127.0.0.1:8178/v1/audio/transcriptions"
            else -> "${baseUrl.trimEnd('/')}/audio/transcriptions"
        }
        val model = engine.id.substringAfter(':', "whisper-1")
        val bodyBuilder = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", model)
            .addFormDataPart("response_format", "json")
            .addFormDataPart("file", "audio.wav", wavBytes.toRequestBody("audio/wav".toMediaType()))
        if (languageCode != "auto" && languageCode.isNotBlank() && languageCode != "hi-Latn") {
            bodyBuilder.addFormDataPart("language", languageCode.substringBefore('-'))
        }
        val reqBuilder = Request.Builder().url(url).post(bodyBuilder.build())
        if (!apiKey.isNullOrBlank()) reqBuilder.header("Authorization", "Bearer ${apiKey.trim()}")

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Cloud STT returned HTTP ${resp.code}.")
            val text = resp.body?.string().orEmpty()
            return Regex("\"text\"\\s*:\\s*\"([^\"]*)\"").find(text)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        }
    }

    /** Verifies downloaded offline Whisper/ONNX model checksum before loading. */
    fun verifyModelSha256(file: File, expectedHex: String): Boolean {
        if (!file.exists()) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        return actual.equals(expectedHex.trim(), ignoreCase = true)
    }

    fun release() {
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = null
        runCatching { tts?.shutdown() }
        tts = null
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            _state.value = _state.value.copy(listening = true, error = null)
        }
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {
            val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            _state.value = _state.value.copy(rmsLevel = normalized)
        }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {
            _state.value = _state.value.copy(listening = false, rmsLevel = 0f)
        }
        override fun onError(error: Int) {
            val msg = when (error) {
                SpeechRecognizer.ERROR_AUDIO -> "Microphone audio error."
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission needed."
                SpeechRecognizer.ERROR_NO_MATCH -> ""
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> ""
                else -> "Speech recognition error ($error)."
            }
            _state.value = VoiceState(listening = false, error = msg.ifBlank { null })
            if (msg.isNotBlank()) onError?.invoke(msg)
        }
        override fun onResults(results: Bundle?) {
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
            _state.value = VoiceState(listening = false, partialTranscript = text, rmsLevel = 0f)
            if (text.isNotEmpty()) onFinalTranscript?.invoke(text)
        }
        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            _state.value = _state.value.copy(partialTranscript = partial)
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }
}
