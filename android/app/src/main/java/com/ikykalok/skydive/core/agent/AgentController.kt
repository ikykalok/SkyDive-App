package com.ikykalok.skydive.core.agent

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.ikykalok.skydive.core.commands.AgentCommand
import com.ikykalok.skydive.core.commands.CommandParser
import com.ikykalok.skydive.core.commands.IncrementalLineBuffer
import com.ikykalok.skydive.core.commands.InstantCommands
import com.ikykalok.skydive.core.config.ExecutionMode
import com.ikykalok.skydive.core.config.SkyDiveSettings
import com.ikykalok.skydive.core.providers.ChatMessage
import com.ikykalok.skydive.core.providers.LlmClient
import com.ikykalok.skydive.core.providers.ProviderRegistry
import com.ikykalok.skydive.core.providers.SecretRedactor
import com.ikykalok.skydive.core.safety.SafetyGate
import com.ikykalok.skydive.core.storage.ClockBreakdown
import com.ikykalok.skydive.core.storage.RunHistoryStore
import com.ikykalok.skydive.core.storage.RunLogEntry
import com.ikykalok.skydive.core.storage.SecureKeyStore
import com.ikykalok.skydive.core.voice.VoiceController
import com.ikykalok.skydive.platform.accessibility.SkyDiveAccessibilityService
import com.ikykalok.skydive.platform.accessibility.UiElementNode
import com.ikykalok.skydive.platform.capture.ScreenCaptureService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

enum class HudPhase { IDLE, LISTENING, THINKING, ACTING, CONFIRMING, ERROR }

data class ConfirmationPrompt(
    val id: String,
    val description: String,
    val categoryLabel: String,
    val secondsRemaining: Int,
    val deferred: CompletableDeferred<Boolean>
)

data class GuideAnnotation(
    val kind: String, // "circle", "arrow", "highlight", "point"
    val x1: Float,
    val y1: Float,
    val x2: Float = 0f,
    val y2: Float = 0f,
    val radius: Float = 44f,
    val label: String = ""
)

data class AgentUiState(
    val phase: HudPhase = HudPhase.IDLE,
    val activeMode: ExecutionMode = ExecutionMode.BACKGROUND,
    val isRunning: Boolean = false,
    val statusText: String = "Ready",
    val streamingResponse: String = "",
    val recentSteps: List<String> = emptyList(),
    val confirmation: ConfirmationPrompt? = null,
    val annotations: List<GuideAnnotation> = emptyList(),
    val errorText: String? = null,
    val errorFixAction: String? = null,
    val elapsedSeconds: Int = 0,
    val lastClocks: ClockBreakdown = ClockBreakdown()
)

/**
 * Full standalone on-device Android Agent Controller.
 * Coordinates:
 * - Instant zero-LLM commands (~10-25ms)
 * - Continuous changed-frame screen capture
 * - Accessibility tree grounding (#N nodes, passwords excluded)
 * - Streaming line-by-line LLM command dispatch
 * - Safety gate confirmation countdown (Cancel / Now)
 * - Guide / Dry-run visual overlay annotations
 * - Kill switch (Stop button, Volume Down double-press, manual touch in Drive)
 */
class AgentController(
    private val context: Context,
    private val keyStore: SecureKeyStore,
    private val historyStore: RunHistoryStore,
    val llmClient: LlmClient,
    val voiceController: VoiceController
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val instantCommands = InstantCommands()
    private val remoteBrain = RemoteBrainClient(
        httpClient = llmClient.httpClient,
        onCommands = { lines -> scope.launch { executeRawLines(lines, currentSettings()) } },
        onSay = { msg -> appendResponse(msg) },
        onStatus = { status -> _uiState.value = _uiState.value.copy(statusText = status) }
    )

    private val _uiState = MutableStateFlow(AgentUiState(activeMode = keyStore.loadSettings().defaultMode))
    val uiState: StateFlow<AgentUiState> = _uiState.asStateFlow()

    private val _settings = MutableStateFlow(keyStore.loadSettings())
    val settings: StateFlow<SkyDiveSettings> = _settings.asStateFlow()

    private var activeJob: Job? = null
    private var timerJob: Job? = null
    private var currentActionsLog = mutableListOf<String>()

    init {
        voiceController.onFinalTranscript = { transcript ->
            runPrompt(transcript)
        }
        voiceController.onError = { err ->
            showError(err, "Check Microphone Permission")
        }
    }

    fun currentSettings(): SkyDiveSettings = _settings.value

    fun updateSettings(transform: (SkyDiveSettings) -> SkyDiveSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        keyStore.saveSettings(next)
        _uiState.value = _uiState.value.copy(activeMode = effectiveMode(next))
    }

    fun setMode(mode: ExecutionMode) {
        val effective = if (mode == ExecutionMode.DRIVE && !_settings.value.driveAllowed) {
            ExecutionMode.BACKGROUND
        } else mode
        updateSettings { it.copy(defaultMode = effective) }
    }

    private fun effectiveMode(s: SkyDiveSettings): ExecutionMode {
        if (s.providerId == "fake") return if (s.defaultMode == ExecutionMode.GUIDE) ExecutionMode.GUIDE else ExecutionMode.DRY_RUN
        if (s.defaultMode == ExecutionMode.DRIVE && !s.driveAllowed) return ExecutionMode.BACKGROUND
        return s.defaultMode
    }

    fun startVoiceListening() {
        val s = currentSettings()
        _uiState.value = _uiState.value.copy(
            phase = HudPhase.LISTENING,
            statusText = "Listening…",
            streamingResponse = "",
            errorText = null
        )
        startElapsedTimer()
        voiceController.startListening(s.sttLanguage)
    }

    fun runPrompt(rawPrompt: String) {
        val raw = rawPrompt.trim()
        if (raw.isEmpty()) return
        stopActiveRun(clearResponse = false)

        val s = currentSettings()
        // Expand custom Voice Macros before instant grammar / LLM call.
        val macroMatch = s.voiceMacros.firstOrNull { it.phrase.equals(raw, ignoreCase = true) }
        val prompt = macroMatch?.instruction?.trim()?.ifEmpty { raw } ?: raw
        val mode = effectiveMode(s)
        currentActionsLog = mutableListOf()

        // Enforce first-run plain-English disclosure before sending any data.
        if (!s.disclosureAccepted && s.providerId != "fake") {
            showError("Accept the privacy disclosure before starting.", "Open Onboarding")
            return
        }

        _uiState.value = _uiState.value.copy(
            phase = HudPhase.THINKING,
            activeMode = mode,
            isRunning = true,
            statusText = "Working…",
            streamingResponse = "",
            recentSteps = emptyList(),
            errorText = null,
            errorFixAction = null
        )
        startElapsedTimer()

        activeJob = scope.launch {
            val tStart = System.currentTimeMillis()
            var observationMs = 0L
            var inferenceMs = 0L
            var dispatchMs = 0L

            try {
                // 1. Instant zero-LLM local grammar (~10-25ms)
                if (s.instantCommandsEnabled) {
                    val metrics = context.resources.displayMetrics
                    val instant = instantCommands.match(prompt, metrics.widthPixels, metrics.heightPixels)
                    if (instant != null) {
                        val t0 = System.currentTimeMillis()
                        for (cmd in instant) {
                            if (cmd is AgentCommand.Stop) {
                                stopActiveRun()
                                return@launch
                            }
                            executeSingleCommand(cmd, emptyList(), s, mode)
                        }
                        dispatchMs = System.currentTimeMillis() - t0
                        finishRun(prompt, mode, "local:instant", "Done", ClockBreakdown(dispatchMs = dispatchMs))
                        return@launch
                    }
                }

                // 2. Optional Remote Brain Mode
                if (s.remoteBrainEnabled) {
                    remoteBrain.connect(s.remoteBrainUrl, mode)
                    remoteBrain.sendTextPrompt(prompt)
                    ScreenCaptureService.latestJpegFrame?.let { remoteBrain.sendScreenFrame(it) }
                    return@launch
                }

                // 3. Standalone On-Device Agent Loop
                val (vendor, model) = ProviderRegistry.splitSpec(s.plannerSpec)
                val activeVendor = vendor.ifBlank { s.providerId }
                val apiKey = keyStore.getApiKey(activeVendor)
                val tObs0 = System.currentTimeMillis()
                val axService = SkyDiveAccessibilityService.instance
                val nodes = axService?.extractInteractiveNodes(
                    privatePackage = if (s.privateModeEnabled) s.privateAppPackage.ifBlank { null } else null
                ).orEmpty()
                val frameBytes = ScreenCaptureService.latestJpegFrame
                observationMs = System.currentTimeMillis() - tObs0

                val systemPrompt = buildSystemPrompt(mode, nodes, s)
                val messages = listOf(
                    ChatMessage("system", systemPrompt),
                    ChatMessage("user", prompt)
                )

                val lineBuffer = IncrementalLineBuffer()
                val tInf0 = System.currentTimeMillis()
                var sawFirstToken = false

                llmClient.streamCompletion(
                    providerId = activeVendor,
                    model = model.ifBlank { "auto:smart" },
                    baseUrl = s.baseUrl,
                    apiKey = apiKey,
                    messages = messages,
                    jpegFrame = frameBytes,
                    maxTokens = 600
                ).collect { delta ->
                    if (!sawFirstToken) {
                        sawFirstToken = true
                        inferenceMs = System.currentTimeMillis() - tInf0
                        _uiState.value = _uiState.value.copy(phase = HudPhase.ACTING)
                    }
                    val cmds = lineBuffer.append(delta)
                    val td0 = System.currentTimeMillis()
                    for (cmd in cmds) {
                        executeSingleCommand(cmd, nodes, s, mode)
                    }
                    dispatchMs += (System.currentTimeMillis() - td0)
                }

                for (cmd in lineBuffer.flush()) {
                    executeSingleCommand(cmd, nodes, s, mode)
                }

                val clocks = ClockBreakdown(
                    observationMs = observationMs,
                    inferenceMs = inferenceMs,
                    dispatchMs = dispatchMs,
                    feedbackMs = System.currentTimeMillis() - tStart
                )
                finishRun(prompt, mode, s.plannerSpec, "Completed", clocks)
            } catch (e: Exception) {
                val safeErr = SecretRedactor.redact(e.message ?: "Unexpected error", keyStore.allSavedSecrets())
                showError(safeErr, if (safeErr.contains("key", true)) "Check API Key" else "Run Doctor")
                recordHistory(prompt, mode, s.plannerSpec, "Error: $safeErr", ClockBreakdown(observationMs, 0, inferenceMs, dispatchMs))
            }
        }
    }

    fun confirmPending(allow: Boolean) {
        _uiState.value.confirmation?.deferred?.complete(allow)
        _uiState.value = _uiState.value.copy(confirmation = null, phase = if (_uiState.value.isRunning) HudPhase.ACTING else HudPhase.IDLE)
    }

    fun stopActiveRun(clearResponse: Boolean = false) {
        activeJob?.cancel()
        activeJob = null
        timerJob?.cancel()
        timerJob = null
        voiceController.cancelListening()
        voiceController.stopSpeaking()
        _uiState.value.confirmation?.deferred?.complete(false)
        remoteBrain.disconnect()
        _uiState.value = _uiState.value.copy(
            phase = HudPhase.IDLE,
            isRunning = false,
            statusText = "Ready",
            confirmation = null,
            elapsedSeconds = 0,
            streamingResponse = if (clearResponse) "" else _uiState.value.streamingResponse
        )
    }

    fun clearAnnotations() {
        _uiState.value = _uiState.value.copy(annotations = emptyList())
    }

    fun showError(message: String, fixAction: String? = null) {
        timerJob?.cancel()
        _uiState.value = _uiState.value.copy(
            phase = HudPhase.ERROR,
            isRunning = false,
            errorText = message,
            errorFixAction = fixAction,
            statusText = "Error"
        )
        scope.launch {
            delay(6_000L)
            if (_uiState.value.phase == HudPhase.ERROR) {
                _uiState.value = _uiState.value.copy(phase = HudPhase.IDLE, errorText = null, errorFixAction = null, statusText = "Ready")
            }
        }
    }

    private suspend fun executeRawLines(lines: List<String>, s: SkyDiveSettings) {
        val mode = effectiveMode(s)
        val nodes = SkyDiveAccessibilityService.instance?.extractInteractiveNodes(null).orEmpty()
        for (line in lines) {
            CommandParser.parseLine(line)?.let { executeSingleCommand(it, nodes, s, mode) }
        }
    }

    private suspend fun executeSingleCommand(
        cmd: AgentCommand,
        nodes: List<UiElementNode>,
        s: SkyDiveSettings,
        mode: ExecutionMode
    ) {
        // Strict Guide-mode refusal
        if (!CommandParser.isAllowedInMode(cmd, mode)) {
            appendResponse("Guide mode only shows steps and will not click or type.")
            return
        }

        val targetNode = when (cmd) {
            is AgentCommand.PressElement -> nodes.firstOrNull { it.id == cmd.id }
            is AgentCommand.LongPressElement -> nodes.firstOrNull { it.id == cmd.id }
            is AgentCommand.TypeElement -> nodes.firstOrNull { it.id == cmd.id }
            is AgentCommand.FocusElement -> nodes.firstOrNull { it.id == cmd.id }
            is AgentCommand.ScrollElement -> nodes.firstOrNull { it.id == cmd.id }
            is AgentCommand.PointElement -> nodes.firstOrNull { it.id == cmd.id }
            else -> null
        }

        // Safety gate check
        val verdict = SafetyGate.evaluate(
            command = cmd,
            targetLabel = targetNode?.label.orEmpty(),
            targetIsPassword = targetNode?.isPassword == true,
            settings = s
        )
        if (verdict.requiresConfirmation && mode != ExecutionMode.DRY_RUN && mode != ExecutionMode.GUIDE) {
            val allowed = requestConfirmation(verdict.reason, verdict.category?.label ?: "Confirm Action", s.confirmCountdownSeconds)
            if (!allowed) {
                addStep("Cancelled: ${verdict.reason}")
                return
            }
        }

        val safeLogLine = if (verdict.isSensitiveTypedText && cmd is AgentCommand.TypeText) {
            SecretRedactor.redactTypedText(cmd.text, "credential")
        } else if (verdict.isSensitiveTypedText && cmd is AgentCommand.TypeElement) {
            SecretRedactor.redactTypedText(cmd.text, "credential")
        } else {
            cmd.raw
        }

        val ax = SkyDiveAccessibilityService.instance

        when (cmd) {
            is AgentCommand.Say -> {
                appendResponse(cmd.text)
                if (s.spokenReplies) voiceController.speak(cmd.text, s.sttLanguage)
            }
            is AgentCommand.Done -> {
                if (cmd.summary.isNotBlank()) appendResponse(cmd.summary)
                addStep("Done: ${cmd.summary.ifBlank { "Task finished" }}")
            }
            is AgentCommand.WaitMs -> delay(cmd.millis)
            is AgentCommand.Stop -> stopActiveRun()
            is AgentCommand.ClearOverlay -> clearAnnotations()

            // Guide / Overlay drawing annotations
            is AgentCommand.PointElement -> targetNode?.let {
                addAnnotation(GuideAnnotation("circle", it.bounds.centerX().toFloat(), it.bounds.centerY().toFloat(), radius = 48f, label = cmd.label.ifBlank { it.label }))
            }
            is AgentCommand.PointAt -> addAnnotation(GuideAnnotation("point", cmd.x, cmd.y, radius = 40f, label = cmd.label))
            is AgentCommand.Circle -> addAnnotation(GuideAnnotation("circle", cmd.x, cmd.y, radius = cmd.r, label = cmd.label))
            is AgentCommand.Arrow -> addAnnotation(GuideAnnotation("arrow", cmd.x1, cmd.y1, cmd.x2, cmd.y2, label = cmd.label))
            is AgentCommand.Highlight -> addAnnotation(GuideAnnotation("highlight", cmd.x, cmd.y, cmd.x + cmd.w, cmd.y + cmd.h, label = cmd.label))

            // Open App / URL
            is AgentCommand.OpenTarget -> {
                if (mode == ExecutionMode.DRY_RUN) {
                    addStep("Dry-run: would open ${cmd.target}")
                } else {
                    launchTarget(cmd.target)
                    addStep("Opened ${cmd.target}")
                }
            }

            // System Actions
            is AgentCommand.SystemAction -> {
                if (mode == ExecutionMode.DRY_RUN) {
                    addStep("Dry-run: would trigger ${cmd.action}")
                } else {
                    ax?.performSystemAction(cmd.action)
                    addStep("Action: ${cmd.action}")
                }
            }

            // Element (#N) Actions — Background default
            is AgentCommand.PressElement -> {
                if (mode == ExecutionMode.DRY_RUN) {
                    targetNode?.let { addAnnotation(GuideAnnotation("circle", it.bounds.centerX().toFloat(), it.bounds.centerY().toFloat(), label = "Would tap")) }
                    addStep("Dry-run: would tap #${cmd.id}")
                } else {
                    val ok = ax?.performNodeClick(cmd.id, targetNode?.label) == true
                    addStep(if (ok) "Tapped #${cmd.id}" else "Node #${cmd.id} changed/unavailable")
                }
            }
            is AgentCommand.LongPressElement -> {
                if (mode != ExecutionMode.DRY_RUN) ax?.performNodeLongClick(cmd.id)
                addStep("Long-pressed #${cmd.id}")
            }
            is AgentCommand.TypeElement -> {
                if (mode == ExecutionMode.DRY_RUN) {
                    addStep("Dry-run: would type into #${cmd.id}")
                } else {
                    ax?.performNodeSetText(cmd.id, cmd.text)
                    addStep("Typed into #${cmd.id}: $safeLogLine")
                }
            }
            is AgentCommand.FocusElement -> {
                if (mode != ExecutionMode.DRY_RUN) ax?.performNodeFocus(cmd.id)
                addStep("Focused #${cmd.id}")
            }
            is AgentCommand.ScrollElement -> {
                if (mode != ExecutionMode.DRY_RUN) ax?.performNodeScroll(cmd.id, cmd.forward)
                addStep("Scrolled #${cmd.id}")
            }

            // Gestures — Drive mode (Dry-run marks instead of acting)
            is AgentCommand.Tap -> {
                if (mode == ExecutionMode.DRY_RUN) {
                    addAnnotation(GuideAnnotation("circle", cmd.x, cmd.y, label = "Would tap"))
                    addStep("Dry-run: tap (${cmd.x.toInt()}, ${cmd.y.toInt()})")
                } else if (mode == ExecutionMode.DRIVE) {
                    ax?.dispatchTap(cmd.x, cmd.y)
                    addStep("Tapped (${cmd.x.toInt()}, ${cmd.y.toInt()})")
                } else {
                    addStep("Skipped coordinate tap in Background mode (switch to Drive for gestures)")
                }
            }
            is AgentCommand.DoubleTap -> {
                if (mode == ExecutionMode.DRIVE) ax?.dispatchDoubleTap(cmd.x, cmd.y)
                addStep("Double-tapped (${cmd.x.toInt()}, ${cmd.y.toInt()})")
            }
            is AgentCommand.LongPress -> {
                if (mode == ExecutionMode.DRIVE) ax?.dispatchLongPress(cmd.x, cmd.y)
                addStep("Long-pressed (${cmd.x.toInt()}, ${cmd.y.toInt()})")
            }
            is AgentCommand.Drag -> {
                if (mode == ExecutionMode.DRIVE) ax?.dispatchSwipe(cmd.x1, cmd.y1, cmd.x2, cmd.y2, 320L)
                addStep("Dragged screen")
            }
            is AgentCommand.Scroll -> {
                if (mode == ExecutionMode.DRY_RUN) {
                    val endY = (cmd.y - cmd.dy).coerceAtLeast(100f)
                    addAnnotation(GuideAnnotation("arrow", cmd.x, cmd.y, cmd.x, endY, label = "Would scroll"))
                    addStep("Dry-run: scroll")
                } else {
                    val endY = (cmd.y - cmd.dy).coerceAtLeast(80f)
                    ax?.dispatchSwipe(cmd.x, cmd.y, cmd.x, endY, 260L)
                    addStep("Scrolled screen")
                }
            }
            is AgentCommand.Pinch -> {
                if (mode == ExecutionMode.DRIVE) ax?.dispatchPinch(cmd.cx, cmd.cy, cmd.zoomIn)
                addStep("Pinch gesture")
            }
            is AgentCommand.TypeText -> {
                if (mode == ExecutionMode.DRY_RUN) {
                    addStep("Dry-run: would type text")
                } else {
                    ax?.performFocusedSetText(cmd.text)
                    addStep("Typed: $safeLogLine")
                }
            }
        }
        currentActionsLog.add(safeLogLine)
    }

    private suspend fun requestConfirmation(reason: String, category: String, countdownSeconds: Int): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        val promptId = UUID.randomUUID().toString()
        _uiState.value = _uiState.value.copy(
            phase = HudPhase.CONFIRMING,
            confirmation = ConfirmationPrompt(promptId, reason, category, countdownSeconds.coerceIn(1, 10), deferred)
        )
        val countdownJob = scope.launch {
            for (rem in countdownSeconds downTo 1) {
                if (deferred.isCompleted) break
                _uiState.value = _uiState.value.copy(
                    confirmation = _uiState.value.confirmation?.copy(secondsRemaining = rem)
                )
                delay(1000L)
            }
            if (!deferred.isCompleted) deferred.complete(false) // Safe default: never auto-execute
        }
        val decision = withTimeoutOrNull((countdownSeconds + 1) * 1000L) { deferred.await() } ?: false
        countdownJob.cancel()
        _uiState.value = _uiState.value.copy(confirmation = null, phase = HudPhase.ACTING)
        return decision
    }

    private fun launchTarget(target: String) {
        if (target.startsWith("http://", true) || target.startsWith("https://", true) || target.startsWith("mailto:", true)) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
            return
        }
        val pm = context.packageManager
        val launchIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val installed = pm.queryIntentActivities(launchIntent, 0).map { info ->
            info.activityInfo.packageName to info.loadLabel(pm).toString()
        }
        val match = instantCommands.fuzzyMatchApp(target, installed) ?: return
        pm.getLaunchIntentForPackage(match.first)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let {
            runCatching { context.startActivity(it) }
        }
    }

    private fun buildSystemPrompt(mode: ExecutionMode, nodes: List<UiElementNode>, s: SkyDiveSettings): String {
        val nodeTable = if (nodes.isEmpty()) "(no accessibility nodes available)"
        else nodes.take(60).joinToString("\n") { "#${it.id} [${it.role}] \"${it.label}\" @ (${it.bounds.centerX()},${it.bounds.centerY()})" }
        val langNote = if (s.sttLanguage != "auto") "Respond to the user in language code '${s.sttLanguage}'. Commands stay in English." else ""
        return """
            You are SkyDive, a fast, safe Android screen agent running in ${mode.title} mode.
            Output one command per line. Available commands:
            - press #N | type #N "text" | focus #N | scroll #N down|up
            - tap X Y | double X Y | drag X1 Y1 X2 Y2 | scroll X Y 0 DY
            - open "App Name" | back | home | recents | notifications
            - point #N "label" | circle X Y R "label" | arrow X1 Y1 X2 Y2 "label" | highlight X Y W H "label" | clear
            - say "clear helpful answer to user" | done "short summary"
            In Guide mode ONLY use say, done, point, circle, arrow, highlight, clear. Never read or type passwords without asking.
            $langNote
            Visible interactive elements:
            $nodeTable
        """.trimIndent()
    }

    private fun appendResponse(text: String) {
        val current = _uiState.value.streamingResponse
        val next = if (current.isBlank()) text else "$current\n$text"
        _uiState.value = _uiState.value.copy(streamingResponse = next)
    }

    private fun addStep(step: String) {
        _uiState.value = _uiState.value.copy(recentSteps = (_uiState.value.recentSteps + step).takeLast(8))
    }

    private fun addAnnotation(ann: GuideAnnotation) {
        _uiState.value = _uiState.value.copy(annotations = (_uiState.value.annotations + ann).takeLast(12))
    }

    private fun startElapsedTimer() {
        timerJob?.cancel()
        _uiState.value = _uiState.value.copy(elapsedSeconds = 0)
        timerJob = scope.launch {
            while (true) {
                delay(1000L)
                _uiState.value = _uiState.value.copy(elapsedSeconds = _uiState.value.elapsedSeconds + 1)
            }
        }
    }

    private fun finishRun(prompt: String, mode: ExecutionMode, spec: String, status: String, clocks: ClockBreakdown) {
        timerJob?.cancel()
        _uiState.value = _uiState.value.copy(
            phase = HudPhase.IDLE,
            isRunning = false,
            statusText = status,
            lastClocks = clocks
        )
        recordHistory(prompt, mode, spec, status, clocks)
    }

    private fun recordHistory(prompt: String, mode: ExecutionMode, spec: String, status: String, clocks: ClockBreakdown) {
        historyStore.append(
            RunLogEntry(
                id = UUID.randomUUID().toString(),
                timestampMs = System.currentTimeMillis(),
                prompt = SecretRedactor.redact(prompt, keyStore.allSavedSecrets()),
                mode = mode.title,
                providerSpec = spec,
                actions = currentActionsLog.toList(),
                status = status,
                clocks = clocks
            )
        )
    }
}
