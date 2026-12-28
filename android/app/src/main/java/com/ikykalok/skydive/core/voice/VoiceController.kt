package com.ikykalok.skydive.core.voice

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.ikykalok.skydive.core.config.SttEngine
import com.ikykalok.skydive.core.config.SttMode
import com.ikykalok.skydive.core.config.VoiceEngineMode
import com.ikykalok.skydive.core.providers.SecretRedactor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import kotlin.math.max
import kotlin.math.sqrt

data class VoiceState(
    val listening: Boolean = false,
    val bufferingPause: Boolean = false,
    val transcribing: Boolean = false,
    val partialTranscript: String = "",
    val rmsLevel: Float = 0f,
    val elapsedSeconds: Int = 0,
    val activeBackend: String = "on-device",
    val statusNote: String = "",
    val error: String? = null
)

data class OfflineSpeechPack(
    val id: String,
    val label: String,
    val sizeLabel: String,
    val expectedSha256: String
)

/**
 * Bulletproof Multi-Engine Voice Controller (`SkyDive v1.0.4`):
 * 1. Smart Utterance Stitcher (1.6s pause grace window) so OEM SpeechRecognizers NEVER
 *    chop long Hindi / Hinglish / English prompts in half during natural pauses!
 * 2. Studio-Grade 16kHz PCM Mono AudioRecord + 300ms Noise-Floor Adaptive VAD (2.2s true
 *    silence window) + Cloud Whisper/Gemini Audio transcription — zero premature cutoffs!
 * 3. Bilingual `en-IN` / `hi-IN` configuration, gentle silent restart on timeouts, and
 *    1-tap "Run Buffered Now" flush support!
 */
class VoiceController(
    private val context: Context,
    private val httpClient: OkHttpClient
) : TextToSpeech.OnInitListener {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var audioRecord: AudioRecord? = null
    private var recordJob: Job? = null
    private var stitchFlushJob: Job? = null
    private var stitcher = UtteranceStitcher(1600L)

    @Volatile
    private var recordingCloud = false
    @Volatile
    private var lastPartialSegment: String = ""
    @Volatile
    private var manualStopPending = false
    private var manualStopFlushJob: Job? = null
    private var cloudConfig: CloudSttConfig? = null
    private var activeLanguageCode: String = "auto"
    private var activeWideEndpointing: Boolean = true
    private var activeVoiceEngineMode: VoiceEngineMode = VoiceEngineMode.AUTO
    private var activeSttMode: SttMode = SttMode.AUTO
    private var consecutiveLocalFailures = 0

    @Volatile
    var continuousAutoRestart: Boolean = true

    private val _state = MutableStateFlow(VoiceState())
    val state: StateFlow<VoiceState> = _state.asStateFlow()

    var onFinalTranscript: ((String) -> Unit)? = null
    var onSilenceRestartNeeded: (() -> Unit)? = null
    var onTtsDone: (() -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    data class CloudSttConfig(
        val engine: SttEngine,
        val baseUrl: String,
        val apiKey: String?,
        val languageCode: String
    )

    companion object {
        val availableOfflinePacks = listOf(
            OfflineSpeechPack("whisper-tiny-en", "Whisper Tiny (EN)", "75 MB", ""),
            OfflineSpeechPack("whisper-base-multi", "Whisper Base (Multilingual)", "148 MB", ""),
            OfflineSpeechPack("sherpa-bilingual", "Sherpa Bilingual (ZH/EN)", "134 MB", "")
        )
    }

    init {
        runOnMain {
            runCatching {
                tts = TextToSpeech(context.applicationContext, this).apply {
                    setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) { runOnMain { onTtsDone?.invoke() } }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) { runOnMain { onTtsDone?.invoke() } }
                    })
                }
            }
        }
    }

    override fun onInit(status: Int) {
        ttsReady = (status == TextToSpeech.SUCCESS)
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block()
        else mainHandler.post(block)
    }

    fun startListening(
        languageCode: String = "auto",
        sttMode: SttMode = SttMode.AUTO,
        voiceEngineMode: VoiceEngineMode = VoiceEngineMode.AUTO,
        stitchWindowMs: Long = 1600L,
        wideEndpointing: Boolean = true,
        cloud: CloudSttConfig? = null,
        continuous: Boolean = true
    ) {
        continuousAutoRestart = continuous
        activeLanguageCode = languageCode
        activeWideEndpointing = wideEndpointing
        activeVoiceEngineMode = voiceEngineMode
        activeSttMode = sttMode
        cloudConfig = cloud

        if (stitchWindowMs != 1600L || !stitcher.hasPending()) {
            stitchFlushJob?.cancel()
            stitcher = UtteranceStitcher(stitchWindowMs.coerceIn(600L, 3500L))
        }
        stopSpeaking()

        val hasCloudKey = cloud != null && !cloud.apiKey.isNullOrBlank()
        val preferVadAudio = (voiceEngineMode == VoiceEngineMode.VAD_AUDIO || sttMode == SttMode.CLOUD) && hasCloudKey
        if (preferVadAudio) {
            startCloudVadRecording(cloud!!)
            return
        }

        runOnMain {
            if (!SpeechRecognizer.isRecognitionAvailable(context) || (consecutiveLocalFailures >= 2 && hasCloudKey)) {
                if (hasCloudKey) {
                    startCloudVadRecording(cloud!!)
                } else {
                    val msg = "On-device speech recognition is unavailable. Connect Gemini, OpenAI, or Groq for high-accuracy voice."
                    _state.value = VoiceState(listening = false, error = msg)
                    onError?.invoke(msg)
                }
                return@runOnMain
            }

            startAndroidRecognizerSession(forceRecreate = false)
        }
    }

    private fun startAndroidRecognizerSession(forceRecreate: Boolean) {
        lastPartialSegment = ""
        manualStopPending = false
        manualStopFlushJob?.cancel()
        recreateRecognizerIfNeeded(forceRecreate)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            if (activeWideEndpointing) {
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2600L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 4000L)
            } else {
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1100L)
            }
            val tag = when (activeLanguageCode) {
                "auto", "hi-Latn" -> "en-IN"
                "hi" -> "hi-IN"
                else -> activeLanguageCode
            }
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, tag)
        }

        val combinedSoFar = stitcher.currentCombined()
        _state.value = VoiceState(
            listening = true,
            bufferingPause = stitcher.hasPending(),
            partialTranscript = combinedSoFar,
            rmsLevel = 0.06f,
            activeBackend = "on-device",
            statusNote = if (stitcher.hasPending()) "Keep speaking or pause to run…" else "Listening… speak naturally"
        )

        runCatching { speechRecognizer?.startListening(intent) }
            .onFailure {
                recreateRecognizerIfNeeded(forceRecreate = true)
                runCatching { speechRecognizer?.startListening(intent) }
                    .onFailure { err ->
                        val msg = err.message ?: "Could not start microphone."
                        _state.value = VoiceState(listening = false, error = msg)
                        onError?.invoke(msg)
                    }
            }
    }

    /** Immediately flushes any buffered paused speech segments AND preserves partial spoken words! */
    fun flushBufferedNow() {
        stitchFlushJob?.cancel()
        manualStopFlushJob?.cancel()
        val extraPartial = lastPartialSegment.trim()
        lastPartialSegment = ""
        val buffered = stitcher.flush()
        val full = listOf(buffered, extraPartial)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (full.isNotEmpty()) {
            runOnMain { runCatching { speechRecognizer?.cancel() } }
            _state.value = VoiceState(listening = false, bufferingPause = false, partialTranscript = full)
            onFinalTranscript?.invoke(full)
        } else {
            _state.value = VoiceState(listening = false, bufferingPause = false, partialTranscript = "")
        }
    }

    private fun recreateRecognizerIfNeeded(forceRecreate: Boolean) {
        if (forceRecreate || speechRecognizer == null) {
            runCatching {
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
            }
            speechRecognizer = runCatching {
                SpeechRecognizer.createSpeechRecognizer(context).apply {
                    setRecognitionListener(listener)
                }
            }.getOrNull()
        }
    }

    /**
     * Adaptive Noise-Floor 16kHz PCM Mono VAD Recording (`SkyDive v1.0.4`):
     * Calibrates ambient room noise in the first 300ms, captures clear voice without
     * premature OEM cutoffs, waits 2.2s of true silence before finalizing, and transcribes
     * accurately via Gemini Audio / Groq Whisper / OpenAI Transcribe!
     */
    @SuppressLint("MissingPermission")
    private fun startCloudVadRecording(config: CloudSttConfig) {
        stopCloudRecording(transcribe = false)
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
        }.getOrNull() ?: runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
        }.getOrNull()

        if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
            val msg = "Microphone busy or permission denied."
            _state.value = VoiceState(listening = false, error = msg)
            onError?.invoke(msg)
            return
        }

        audioRecord = recorder
        recordingCloud = true
        _state.value = VoiceState(
            listening = true,
            activeBackend = "vad:${config.engine.id.substringBefore(':')}",
            statusNote = "Listening (High-Accuracy VAD)…"
        )

        recordJob = ioScope.launch {
            val pcmOut = ByteArrayOutputStream()
            val buf = ShortArray(1024)
            runCatching { recorder.startRecording() }.onFailure {
                recordingCloud = false
                _state.value = VoiceState(listening = false, error = "Could not start microphone recorder.")
                return@launch
            }

            var noiseFloor = 0.04f
            var calibrationSamples = 0
            var silenceMs = 0L
            var heardSpeech = false
            val startMs = System.currentTimeMillis()

            while (recordingCloud && System.currentTimeMillis() - startMs < 28_000L) {
                val read = recorder.read(buf, 0, buf.size)
                if (read > 0) {
                    var sum = 0.0
                    val byteBuf = ByteBuffer.allocate(read * 2).order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until read) {
                        val s = buf[i]
                        sum += s.toDouble() * s.toDouble()
                        byteBuf.putShort(s)
                    }
                    pcmOut.write(byteBuf.array())
                    val rms = (sqrt(sum / read) / 7000.0).toFloat().coerceIn(0f, 1f)
                    _state.value = _state.value.copy(rmsLevel = rms)

                    // First ~300ms learns room ambient noise automatically!
                    if (calibrationSamples < 5) {
                        calibrationSamples++
                        noiseFloor = max(0.03f, (noiseFloor + rms) / 2f)
                        continue
                    }

                    val speechThreshold = max(0.075f, noiseFloor * 2.1f)
                    if (rms > speechThreshold) {
                        heardSpeech = true
                        silenceMs = 0L
                    } else if (heardSpeech) {
                        silenceMs += (read * 1000L) / sampleRate
                        if (silenceMs >= 2200L) break // 2.2s patient pause window!
                    }
                }
            }

            runCatching { recorder.stop(); recorder.release() }
            audioRecord = null
            val wasRecording = recordingCloud
            recordingCloud = false
            val pcmBytes = pcmOut.toByteArray()

            if (wasRecording && heardSpeech && pcmBytes.size > 4000) {
                _state.value = VoiceState(listening = false, transcribing = true, statusNote = "Transcribing Hindi / Hinglish / English…")
                val wav = wrapPcmAsWav(pcmBytes, sampleRate)
                val transcript = runCatching {
                    transcribeCloudWav(config.engine, wav, config.baseUrl, config.apiKey, config.languageCode)
                }.getOrElse { err ->
                    val safeMsg = SecretRedactor.redact(err.message ?: "Cloud STT failed.", listOfNotNull(config.apiKey))
                    _state.value = VoiceState(listening = false, error = safeMsg)
                    onError?.invoke(safeMsg)
                    return@launch
                }
                _state.value = VoiceState(listening = false, partialTranscript = transcript)
                if (transcript.isNotBlank()) runOnMain { onFinalTranscript?.invoke(transcript) }
                else if (continuousAutoRestart) runOnMain { onSilenceRestartNeeded?.invoke() }
            } else {
                _state.value = VoiceState(listening = false, statusNote = "")
                if (wasRecording && continuousAutoRestart) runOnMain { onSilenceRestartNeeded?.invoke() }
            }
        }
    }

    private fun stopCloudRecording(transcribe: Boolean) {
        if (!transcribe) {
            recordingCloud = false
            recordJob?.cancel()
            runCatching { audioRecord?.stop(); audioRecord?.release() }
            audioRecord = null
        } else {
            recordingCloud = false
        }
    }

    fun stopListening() {
        stitchFlushJob?.cancel()
        if (recordingCloud) {
            stopCloudRecording(transcribe = true)
            return
        }
        manualStopPending = true
        runOnMain {
            runCatching { speechRecognizer?.stopListening() }
            _state.value = _state.value.copy(listening = false, rmsLevel = 0f, statusNote = "Processing speech…")
        }
        // If user tapped Mic OFF mid-sentence and OEM SpeechRecognizer delays/skips onResults, flush preserved partial words cleanly!
        manualStopFlushJob?.cancel()
        manualStopFlushJob = scope.launch {
            delay(280L)
            if (manualStopPending && (stitcher.hasPending() || lastPartialSegment.isNotBlank())) {
                manualStopPending = false
                flushBufferedNow()
            } else {
                manualStopPending = false
                if (_state.value.statusNote == "Processing speech…") {
                    _state.value = _state.value.copy(statusNote = "")
                }
            }
        }
    }

    fun cancelListening() {
        continuousAutoRestart = false
        manualStopPending = false
        manualStopFlushJob?.cancel()
        lastPartialSegment = ""
        stitchFlushJob?.cancel()
        stitcher.clear()
        stopCloudRecording(transcribe = false)
        runOnMain {
            runCatching { speechRecognizer?.cancel() }
            _state.value = VoiceState(listening = false, partialTranscript = "", rmsLevel = 0f)
        }
    }

    fun speak(text: String, languageCode: String = "auto") {
        if (!ttsReady || text.isBlank()) {
            onTtsDone?.invoke()
            return
        }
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
        runOnMain {
            runCatching {
                tts?.language = locale
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "skydive_reply")
            }.onFailure { onTtsDone?.invoke() }
        }
    }

    fun stopSpeaking() {
        runOnMain { runCatching { tts?.stop() } }
    }

    fun transcribeCloudWav(
        engine: SttEngine,
        wavBytes: ByteArray,
        baseUrl: String,
        apiKey: String?,
        languageCode: String
    ): String {
        val cleanKey = apiKey?.let { SecretRedactor.sanitizeApiKey(it) }.orEmpty()
        if (engine == SttEngine.GEMINI) {
            val b64 = Base64.getEncoder().encodeToString(wavBytes)
            val langHint = if (languageCode != "auto" && languageCode.isNotBlank()) " ($languageCode)" else " (may be Hindi, Hinglish, or English)"
            val payload = buildJsonObject {
                put("contents", buildJsonArray {
                    add(buildJsonObject {
                        put("parts", buildJsonArray {
                            add(buildJsonObject { put("text", "Transcribe this speech accurately$langHint. Preserve English app names and search terms clearly. Output ONLY the spoken words.") })
                            add(buildJsonObject {
                                put("inlineData", buildJsonObject {
                                    put("mimeType", "audio/wav")
                                    put("data", b64)
                                })
                            })
                        })
                    })
                })
            }
            val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent"
            val req = Request.Builder().url(url)
                .header("x-goog-api-key", cleanKey)
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("Gemini audio STT returned HTTP ${resp.code}.")
                val root = runCatching { json.parseToJsonElement(resp.body?.string().orEmpty()) as? JsonObject }.getOrNull()
                val candidates = root?.get("candidates") as? JsonArray
                val parts = ((candidates?.firstOrNull() as? JsonObject)?.get("content") as? JsonObject)?.get("parts") as? JsonArray
                return parts?.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.content }?.joinToString("")?.trim().orEmpty()
            }
        }

        val url = when (engine) {
            SttEngine.GROQ -> "https://api.groq.com/openai/v1/audio/transcriptions"
            SttEngine.OPENAI -> "https://api.openai.com/v1/audio/transcriptions"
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
        if (cleanKey.isNotBlank()) reqBuilder.header("Authorization", "Bearer $cleanKey")

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Cloud STT returned HTTP ${resp.code}.")
            val text = resp.body?.string().orEmpty()
            return Regex("\"text\"\\s*:\\s*\"([^\"]*)\"").find(text)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        }
    }

    private fun wrapPcmAsWav(pcm: ByteArray, sampleRate: Int): ByteArray {
        val totalLen = pcm.size + 36
        val byteRate = sampleRate * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(totalLen)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(1)
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(pcm.size)
        return header.array() + pcm
    }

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

    fun installedOfflinePacks(): List<File> =
        File(context.filesDir, "speech_models").listFiles()?.toList().orEmpty()

    fun release() {
        continuousAutoRestart = false
        stitchFlushJob?.cancel()
        stitcher.clear()
        stopCloudRecording(transcribe = false)
        runOnMain {
            runCatching { speechRecognizer?.destroy() }
            speechRecognizer = null
            runCatching { tts?.shutdown() }
            tts = null
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            _state.value = _state.value.copy(listening = true, error = null)
        }
        override fun onBeginningOfSpeech() {
            stitchFlushJob?.cancel()
        }
        override fun onRmsChanged(rmsdB: Float) {
            val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            _state.value = _state.value.copy(rmsLevel = normalized)
        }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {
            _state.value = _state.value.copy(listening = false, rmsLevel = 0f)
        }
        override fun onError(error: Int) {
            manualStopFlushJob?.cancel()
            val hasSpeech = stitcher.hasPending() || lastPartialSegment.isNotBlank()
            when (error) {
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> {
                    consecutiveLocalFailures++
                    recreateRecognizerIfNeeded(forceRecreate = true)
                    if (hasSpeech) {
                        manualStopPending = false
                        flushBufferedNow()
                    } else {
                        manualStopPending = false
                        _state.value = VoiceState(listening = false, statusNote = "")
                        if (continuousAutoRestart) onSilenceRestartNeeded?.invoke()
                    }
                }
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    if (hasSpeech) {
                        manualStopPending = false
                        flushBufferedNow()
                    } else {
                        manualStopPending = false
                        _state.value = VoiceState(listening = false, statusNote = "")
                        if (continuousAutoRestart) onSilenceRestartNeeded?.invoke()
                    }
                }
                SpeechRecognizer.ERROR_AUDIO -> {
                    manualStopPending = false
                    _state.value = VoiceState(listening = false, error = "Microphone audio error.")
                    onError?.invoke("Microphone audio error.")
                }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    manualStopPending = false
                    _state.value = VoiceState(listening = false, error = "Microphone permission needed.")
                    onError?.invoke("Microphone permission needed.")
                }
                else -> {
                    consecutiveLocalFailures++
                    if (hasSpeech) {
                        manualStopPending = false
                        flushBufferedNow()
                    } else {
                        manualStopPending = false
                        _state.value = VoiceState(listening = false, statusNote = "")
                        if (continuousAutoRestart) onSilenceRestartNeeded?.invoke()
                    }
                }
            }
        }
        override fun onResults(results: Bundle?) {
            consecutiveLocalFailures = 0
            manualStopFlushJob?.cancel()
            lastPartialSegment = ""
            val wasManualStop = manualStopPending
            manualStopPending = false
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
            if (text.isEmpty()) {
                if (stitcher.hasPending()) flushBufferedNow()
                else if (continuousAutoRestart && !wasManualStop) onSilenceRestartNeeded?.invoke()
                return
            }

            // If user tapped Mic OFF to finalize immediately, run full combined text right now!
            if (wasManualStop) {
                val combinedNow = listOf(stitcher.flush(), text).filter { it.isNotBlank() }.joinToString(" ").trim()
                stitchFlushJob?.cancel()
                _state.value = VoiceState(listening = false, bufferingPause = false, partialTranscript = combinedNow, rmsLevel = 0f)
                onFinalTranscript?.invoke(combinedNow)
                return
            }

            when (val decision = stitcher.pushSegment(text)) {
                is UtteranceStitcher.PushDecision.Empty -> {}
                is UtteranceStitcher.PushDecision.FlushImmediately -> {
                    stitchFlushJob?.cancel()
                    _state.value = VoiceState(listening = false, partialTranscript = decision.combined, rmsLevel = 0f)
                    onFinalTranscript?.invoke(decision.combined)
                }
                is UtteranceStitcher.PushDecision.WaitForMore -> {
                    // Display accumulated full sentence & reopen recognizer cleanly for continuation or 2.2s auto-run!
                    _state.value = VoiceState(
                        listening = true,
                        bufferingPause = true,
                        partialTranscript = decision.partialCombined,
                        rmsLevel = 0f,
                        statusNote = "Keep speaking or pause 2.2s / tap Mic to run"
                    )
                    if (activeVoiceEngineMode != VoiceEngineMode.VAD_AUDIO) {
                        startAndroidRecognizerSession(forceRecreate = false)
                    }
                    stitchFlushJob?.cancel()
                    stitchFlushJob = scope.launch {
                        delay(decision.waitMs.coerceAtLeast(2000L))
                        if (stitcher.hasPending()) flushBufferedNow()
                    }
                }
            }
        }
        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
            if (partial.isNotBlank()) lastPartialSegment = partial
            val prefix = stitcher.currentCombined()
            val combined = if (prefix.isBlank()) partial else "$prefix $partial".trim()
            _state.value = _state.value.copy(partialTranscript = combined)
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }
}
