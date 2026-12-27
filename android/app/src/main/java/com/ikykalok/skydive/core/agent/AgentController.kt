package com.ikykalok.skydive.core.agent

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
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
import com.ikykalok.skydive.core.storage.CrashLogger
import com.ikykalok.skydive.core.storage.RunHistoryStore
import com.ikykalok.skydive.core.storage.RunLogEntry
import com.ikykalok.skydive.core.storage.SecureKeyStore
import com.ikykalok.skydive.core.voice.VoiceController
import com.ikykalok.skydive.platform.accessibility.SkyDiveAccessibilityService
import com.ikykalok.skydive.platform.accessibility.UiElementNode
import com.ikykalok.skydive.platform.capture.ScreenCaptureService
import com.ikykalok.skydive.platform.overlay.TopHudOverlayService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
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

enum class HudPhase { IDLE, LISTENING, THINKING, ACTING, CONFIRMING, WATCHING, ERROR }

data class ConfirmationPrompt(
    val id: String,
    val description: String,
    val categoryLabel: String,
    val secondsRemaining: Int,
    val deferred: CompletableDeferred<Boolean>
)

data class GuideAnnotation(
    val kind: String,
    val x1: Float,
    val y1: Float,
    val x2: Float = 0f,
    val y2: Float = 0f,
    val radius: Float = 44f,
    val label: String = ""
)

data class AgentUiState(
    val phase: HudPhase = HudPhase.IDLE,
    val activeMode: ExecutionMode = ExecutionMode.AUTO,
    val isRunning: Boolean = false,
    val statusText: String = "Ready",
    val streamingResponse: String = "",
    val recentSteps: List<String> = emptyList(),
    val confirmation: ConfirmationPrompt? = null,
    val annotations: List<GuideAnnotation> = emptyList(),
    val showArrow: Boolean = false,
    val showNumbers: Boolean = false,
    val numberedNodes: List<UiElementNode> = emptyList(),
    val errorText: String? = null,
    val errorFixAction: String? = null,
    val elapsedSeconds: Int = 0,
    val requestCount: Int = 0,
    val lastClocks: ClockBreakdown = ClockBreakdown()
)

/**
 * SkyDive v1.0.1 Multi-Step Autonomous Android Agent Controller.
 * Includes:
 * - Animated Floating Navigation Arrow gliding before every tap/swipe
 * - Instant zero-LLM 15-language commands + local Accessibility button matcher
 * - True multi-step AI loop (Observe -> Plan -> Safety -> Animate -> Act -> Verify -> Repeat!)
 * - DeskDive Repeat-Action Loop Guard & Watch Mode
 * - OpenSky Numbered Controls Overlay, Close-Up Inspect & Saved Workflows with `expect`
 * - HUD/Arrow self-exclusion during capture
 * - Global CoroutineExceptionHandler (zero silent crashes!)
 */
class AgentController(
    private val context: Context,
    private val keyStore: SecureKeyStore,
    private val historyStore: RunHistoryStore,
    val llmClient: LlmClient,
    val voiceController: VoiceController
) {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        CrashLogger.record(context, "AgentCoroutine", throwable, keyStore.allSavedSecrets())
        showError(SecretRedactor.redact(throwable.message ?: "Unexpected error", keyStore.allSavedSecrets()))
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + exceptionHandler)
    private val instantCommands = InstantCommands()
    private val loopGuard = LoopGuard(maxRepeats = 2)

    private val _settings = MutableStateFlow(keyStore.loadSettings())
    val settings: StateFlow<SkyDiveSettings> = _settings.asStateFlow()

    private val _uiState = MutableStateFlow(AgentUiState(activeMode = _settings.value.defaultMode))
    val uiState: StateFlow<AgentUiState> = _uiState.asStateFlow()

    private var activeJob: Job? = null
    private var timerJob: Job? = null
    private var currentActionsLog = mutableListOf<String>()
    private var pendingInspectCrop: ByteArray? = null

    init {
        voiceController.onFinalTranscript = { transcript -> runPrompt(transcript) }
        voiceController.onError = { err -> showError(err, "Check Microphone Permission") }
    }

    fun currentSettings(): SkyDiveSettings = _settings.value

    fun updateSettings(transform: (SkyDiveSettings) -> SkyDiveSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        keyStore.saveSettings(next)
        _uiState.value = _uiState.value.copy(activeMode = next.defaultMode)
    }

    fun setMode(mode: ExecutionMode) {
        updateSettings { it.copy(defaultMode = mode) }
    }

    fun toggleNumberedControls() {
        val next = !_uiState.value.showNumbers
        val nodes = if (next) SkyDiveAccessibilityService.instance?.extractInteractiveNodes(null).orEmpty() else emptyList()
        _uiState.value = _uiState.value.copy(showNumbers = next, numberedNodes = nodes)
    }

    fun startSessionHud() {
        val s = currentSettings()
        if (s.topHudEnabled) TopHudOverlayService.start(context)
        _uiState.value = _uiState.value.copy(showArrow = s.showPointerArrow, statusText = "Ready")
        hapticTick()
    }

    fun startVoiceListening() {
        val s = currentSettings()
        if (s.topHudEnabled) TopHudOverlayService.start(context)
        _uiState.value = _uiState.value.copy(
            phase = HudPhase.LISTENING,
            statusText = "Listening…",
            streamingResponse = "",
            errorText = null,
            showArrow = s.showPointerArrow
        )
        startElapsedTimer()
        hapticTick()
        voiceController.startListening(s.sttLanguage)
    }

    fun runPrompt(rawPrompt: String) {
        val raw = rawPrompt.trim()
        if (raw.isEmpty()) return
        stopActiveRun(clearResponse = false)

        val s = currentSettings()
        val macroMatch = s.voiceMacros.firstOrNull { it.phrase.equals(raw, ignoreCase = true) }
        val prompt = macroMatch?.instruction?.trim()?.ifEmpty { raw } ?: raw
        val mode = s.defaultMode

        currentActionsLog = mutableListOf()
        loopGuard.reset()
        pendingInspectCrop = null

        if (s.topHudEnabled) TopHudOverlayService.start(context)

        // Check OpenSky Saved Workflows (with expect guards!)
        val wfMatch = s.savedWorkflows.firstOrNull { it.triggerPhrase.equals(raw, ignoreCase = true) }
        if (wfMatch != null) {
            runWorkflow(wfMatch.title, wfMatch.steps.map { it.action to it.expectText }, s, mode)
            return
        }

        // DeskDive Watch Mode (passive monitor — zero touches!)
        if (mode == ExecutionMode.WATCH || raw.lowercase().startsWith("watch ")) {
            val target = raw.removePrefix("watch ").removePrefix("Watch ").removePrefix("for ").trim()
            runWatchMode(target.ifBlank { raw }, s)
            return
        }

        _uiState.value = _uiState.value.copy(
            phase = HudPhase.THINKING,
            activeMode = mode,
            isRunning = true,
            showArrow = s.showPointerArrow,
            statusText = "Thinking…",
            streamingResponse = "",
            recentSteps = emptyList(),
            errorText = null,
            errorFixAction = null
        )
        startElapsedTimer()

        activeJob = scope.launch {
            val tStart = System.currentTimeMillis()
            try {
                // 1. Sub-25ms Instant Zero-LLM Command Grammar (15 languages!)
                if (s.instantCommandsEnabled) {
                    val metrics = context.resources.displayMetrics
                    val instant = instantCommands.match(prompt, metrics.widthPixels, metrics.heightPixels)
                    if (instant != null) {
                        val t0 = System.currentTimeMillis()
                        val nodes = SkyDiveAccessibilityService.instance?.extractInteractiveNodes(null).orEmpty()
                        for (cmd in instant) {
                            if (cmd is AgentCommand.Stop) { stopActiveRun(); return@launch }
                            executeSingleCommand(cmd, nodes, s, mode)
                        }
                        finishRun(prompt, mode, "local:instant", "Done", ClockBreakdown(dispatchMs = System.currentTimeMillis() - t0))
                        return@launch
                    }

                    // Instant local Accessibility button tap ("tap Search", "click Next")
                    val tapMatch = Regex("""^(?:tap|click|press)\s+(.+)$""", RegexOption.IGNORE_CASE).matchEntire(prompt)
                    if (tapMatch != null) {
                        val wanted = tapMatch.groupValues[1].trim().trim('"')
                        val nodes = SkyDiveAccessibilityService.instance?.extractInteractiveNodes(null).orEmpty()
                        val hit = nodes.firstOrNull { it.label.equals(wanted, true) }
                            ?: nodes.firstOrNull { it.label.contains(wanted, true) && wanted.length >= 3 }
                        if (hit != null && mode != ExecutionMode.GUIDE) {
                            val t0 = System.currentTimeMillis()
                            executeSingleCommand(AgentCommand.PressElement(hit.id, "press #${hit.id}"), nodes, s, mode)
                            finishRun(prompt, mode, "local:ax", "Tapped ${hit.label}", ClockBreakdown(dispatchMs = System.currentTimeMillis() - t0))
                            return@launch
                        }
                    }
                }

                // 2. Ensure API is connected for AI multi-step execution
                if (!s.apiConnected || s.providerId.isBlank()) {
                    showError("Paste your API key on Home and tap Connect first.", "Connect API")
                    return@launch
                }

                // 3. TRUE MULTI-STEP AUTONOMOUS LOOP
                val (vendor, parsedModel) = ProviderRegistry.splitSpec(s.plannerSpec)
                val activeVendor = vendor.ifBlank { s.providerId }
                val activeModel = s.modelId.ifBlank { parsedModel.ifBlank { "auto:smart" } }
                val apiKey = keyStore.getApiKey(activeVendor)
                val stepHistory = mutableListOf<String>()
                var taskDone = false
                var obsTotal = 0L; var infTotal = 0L; var actTotal = 0L

                val maxSteps = s.maxStepsPerTask.coerceIn(1, 30)
                for (stepIdx in 1..maxSteps) {
                    _uiState.value = _uiState.value.copy(
                        phase = HudPhase.THINKING,
                        statusText = "Step $stepIdx/$maxSteps • Looking…"
                    )

                    // DeskDive self-exclusion: briefly hide HUD & Arrow so AI never sees/clicks itself
                    val tObs0 = System.currentTimeMillis()
                    TopHudOverlayService.setCleanCaptureHidden(true)
                    delay(35L)
                    val ax = SkyDiveAccessibilityService.instance
                    val nodes = ax?.extractInteractiveNodes(
                        privatePackage = if (s.privateModeEnabled) s.privateAppPackage.ifBlank { null } else null
                    ).orEmpty()
                    val frameBytes = pendingInspectCrop ?: ScreenCaptureService.latestJpegFrame
                    pendingInspectCrop = null
                    val screenHash = (ax?.computeTreeHash(nodes) ?: 0) xor ScreenCaptureService.latestFrameHash
                    TopHudOverlayService.setCleanCaptureHidden(false)
                    obsTotal += (System.currentTimeMillis() - tObs0)

                    val systemPrompt = buildSystemPrompt(mode, nodes, s)
                    val userContent = buildString {
                        append("GOAL: ").append(prompt)
                        if (stepHistory.isNotEmpty()) {
                            append("\n\nCOMPLETED STEPS SO FAR:\n")
                            stepHistory.takeLast(6).forEachIndexed { i, h -> append("${i + 1}. $h\n") }
                        }
                        append("\nEmit the NEXT command line(s). When the goal is complete, output: done \"short answer\"")
                    }

                    val messages = listOf(
                        ChatMessage("system", systemPrompt),
                        ChatMessage("user", userContent)
                    )

                    val buffer = IncrementalLineBuffer()
                    val tInf0 = System.currentTimeMillis()
                    var sawFirst = false
                    var stepActed = false
                    var loopBreakHint: String? = null

                    llmClient.streamCompletion(
                        providerId = activeVendor,
                        model = activeModel,
                        baseUrl = s.baseUrl,
                        apiKey = apiKey,
                        messages = messages,
                        jpegFrame = frameBytes,
                        maxTokens = 450
                    ).collect { delta ->
                        if (!sawFirst) {
                            sawFirst = true
                            infTotal += (System.currentTimeMillis() - tInf0)
                            _uiState.value = _uiState.value.copy(
                                phase = HudPhase.ACTING,
                                requestCount = llmClient.requestCount.get()
                            )
                        }
                        val cmds = buffer.append(delta)
                        val td0 = System.currentTimeMillis()
                        for (cmd in cmds) {
                            if (cmd is AgentCommand.Done) {
                                executeSingleCommand(cmd, nodes, s, mode)
                                taskDone = true
                                break
                            }
                            if (cmd is AgentCommand.Stop) {
                                stopActiveRun()
                                taskDone = true
                                break
                            }
                            if (s.loopGuardEnabled && cmd.isMutating && loopGuard.recordAndCheckStuck(cmd.raw, screenHash)) {
                                loopBreakHint = "Previous action '${cmd.raw}' did not change the screen. Try scrolling, a different #N, or finish."
                                addStep("Loop guard: trying different path…")
                                break
                            }
                            executeSingleCommand(cmd, nodes, s, mode)
                            stepHistory.add(cmd.raw)
                            if (cmd.isMutating) stepActed = true
                        }
                        actTotal += (System.currentTimeMillis() - td0)
                    }

                    if (!taskDone) {
                        for (cmd in buffer.flush()) {
                            if (cmd is AgentCommand.Done) { executeSingleCommand(cmd, nodes, s, mode); taskDone = true; break }
                            if (cmd is AgentCommand.Stop) { stopActiveRun(); return@launch }
                            executeSingleCommand(cmd, nodes, s, mode)
                            stepHistory.add(cmd.raw)
                            if (cmd.isMutating) stepActed = true
                        }
                    }

                    if (loopBreakHint != null) stepHistory.add("NOTE: $loopBreakHint")
                    if (taskDone || !stepActed) break
                    if (mode == ExecutionMode.GUIDE) break

                    // Pacing delay so app animations & transitions settle before next observation
                    delay(s.pacing.delayMs)
                }

                val clocks = ClockBreakdown(obsTotal, 0L, infTotal, actTotal, 0L, System.currentTimeMillis() - tStart)
                finishRun(prompt, mode, s.plannerSpec, if (taskDone) "Done" else "Finished", clocks)
            } catch (e: Exception) {
                TopHudOverlayService.setCleanCaptureHidden(false)
                CrashLogger.record(context, "AgentRun", e, keyStore.allSavedSecrets())
                val safeErr = SecretRedactor.redact(e.message ?: "Error running task", keyStore.allSavedSecrets())
                showError(safeErr, if (safeErr.contains("key", true)) "Check API Key" else "Run Diagnostics")
                recordHistory(prompt, mode, s.plannerSpec, "Error: $safeErr", ClockBreakdown())
            }
        }
    }

    private fun runWorkflow(title: String, steps: List<Pair<String, String>>, s: SkyDiveSettings, mode: ExecutionMode) {
        _uiState.value = _uiState.value.copy(phase = HudPhase.ACTING, isRunning = true, showArrow = s.showPointerArrow, statusText = "Workflow: $title")
        activeJob = scope.launch {
            for ((actionLine, expectText) in steps) {
                val nodes = SkyDiveAccessibilityService.instance?.extractInteractiveNodes(null).orEmpty()
                CommandParser.parseLine(actionLine)?.let { executeSingleCommand(it, nodes, s, mode) }
                delay(s.pacing.delayMs)
                if (expectText.isNotBlank()) {
                    var found = false
                    repeat(5) {
                        if (SkyDiveAccessibilityService.instance?.screenContainsText(expectText) == true) { found = true; return@repeat }
                        delay(500L)
                    }
                    if (!found) {
                        showError("Workflow paused: expected \"$expectText\" on screen.")
                        return@launch
                    }
                }
            }
            finishRun(title, mode, "workflow", "Workflow done", ClockBreakdown())
        }
    }

    private fun runWatchMode(condition: String, s: SkyDiveSettings) {
        _uiState.value = _uiState.value.copy(phase = HudPhase.WATCHING, isRunning = true, statusText = "Watching for \"$condition\"…")
        startElapsedTimer()
        activeJob = scope.launch {
            repeat(60) {
                if (SkyDiveAccessibilityService.instance?.screenContainsText(condition) == true) {
                    hapticTick()
                    appendResponse("Watch alert: \"$condition\" appeared on screen!")
                    if (s.spokenReplies) voiceController.speak("Found $condition on screen", s.sttLanguage)
                    finishRun("watch $condition", ExecutionMode.WATCH, "local:watch", "Alert triggered", ClockBreakdown())
                    return@launch
                }
                delay(2_000L)
            }
            finishRun("watch $condition", ExecutionMode.WATCH, "local:watch", "Timed out", ClockBreakdown())
        }
    }

    fun confirmPending(allow: Boolean) {
        _uiState.value.confirmation?.deferred?.complete(allow)
        _uiState.value = _uiState.value.copy(confirmation = null, phase = if (_uiState.value.isRunning) HudPhase.ACTING else HudPhase.IDLE)
    }

    fun stopActiveRun(clearResponse: Boolean = false) {
        TopHudOverlayService.setCleanCaptureHidden(false)
        activeJob?.cancel(); activeJob = null
        timerJob?.cancel(); timerJob = null
        voiceController.cancelListening()
        voiceController.stopSpeaking()
        _uiState.value.confirmation?.deferred?.complete(false)
        _uiState.value = _uiState.value.copy(
            phase = HudPhase.IDLE,
            isRunning = false,
            statusText = "Ready",
            confirmation = null,
            elapsedSeconds = 0,
            streamingResponse = if (clearResponse) "" else _uiState.value.streamingResponse
        )
    }

    fun showError(message: String, fixAction: String? = null) {
        timerJob?.cancel()
        _uiState.value = _uiState.value.copy(
            phase = HudPhase.ERROR,
            isRunning = false,
            errorText = CommandParser.cleanDisplayText(message).ifBlank { message },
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

    private suspend fun executeSingleCommand(cmd: AgentCommand, nodes: List<UiElementNode>, s: SkyDiveSettings, mode: ExecutionMode) {
        if (!CommandParser.isAllowedInMode(cmd, mode)) {
            appendResponse("Guide/Watch mode will not click or type.")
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

        val verdict = SafetyGate.evaluate(cmd, targetNode?.label.orEmpty(), targetNode?.isPassword == true, s)
        if (verdict.requiresConfirmation && mode != ExecutionMode.GUIDE && mode != ExecutionMode.WATCH) {
            val allowed = requestConfirmation(verdict.reason, verdict.category?.label ?: "Confirm Action", s.confirmCountdownSeconds)
            if (!allowed) {
                addStep("Cancelled: ${verdict.reason}")
                return
            }
        }

        val safeLog = if (verdict.isSensitiveTypedText && cmd is AgentCommand.TypeText) SecretRedactor.redactTypedText(cmd.text, "credential")
        else if (verdict.isSensitiveTypedText && cmd is AgentCommand.TypeElement) SecretRedactor.redactTypedText(cmd.text, "credential")
        else cmd.raw

        val ax = SkyDiveAccessibilityService.instance

        when (cmd) {
            is AgentCommand.Say -> {
                val clean = CommandParser.cleanDisplayText(cmd.text)
                if (clean.isNotBlank()) {
                    appendResponse(clean)
                    if (s.spokenReplies) voiceController.speak(clean, s.sttLanguage)
                }
            }
            is AgentCommand.Done -> {
                val clean = CommandParser.cleanDisplayText(cmd.summary)
                if (clean.isNotBlank()) appendResponse(clean)
                hapticTick()
            }
            is AgentCommand.WaitMs -> delay(cmd.millis)
            is AgentCommand.Stop -> stopActiveRun()
            is AgentCommand.ClearOverlay -> _uiState.value = _uiState.value.copy(annotations = emptyList())
            is AgentCommand.ShowNumbers -> _uiState.value = _uiState.value.copy(showNumbers = true, numberedNodes = ax?.extractInteractiveNodes(null).orEmpty())
            is AgentCommand.HideNumbers -> _uiState.value = _uiState.value.copy(showNumbers = false, numberedNodes = emptyList())
            is AgentCommand.InspectRegion -> {
                val dm = context.resources.displayMetrics
                pendingInspectCrop = ScreenCaptureService.cropRegion(cmd.x, cmd.y, cmd.w, cmd.h, dm.widthPixels, dm.heightPixels)
                addStep("Zoomed close-up region")
            }

            is AgentCommand.PointElement -> targetNode?.let {
                TopHudOverlayService.animatePointerTap(it.bounds.exactCenterX(), it.bounds.exactCenterY(), cmd.label.ifBlank { it.label })
                addAnnotation(GuideAnnotation("circle", it.bounds.exactCenterX(), it.bounds.exactCenterY(), label = cmd.label))
            }
            is AgentCommand.PointAt -> {
                TopHudOverlayService.animatePointerTap(cmd.x, cmd.y, cmd.label)
                addAnnotation(GuideAnnotation("point", cmd.x, cmd.y, label = cmd.label))
            }
            is AgentCommand.Circle -> addAnnotation(GuideAnnotation("circle", cmd.x, cmd.y, radius = cmd.r, label = cmd.label))
            is AgentCommand.Arrow -> addAnnotation(GuideAnnotation("arrow", cmd.x1, cmd.y1, cmd.x2, cmd.y2, label = cmd.label))
            is AgentCommand.Highlight -> addAnnotation(GuideAnnotation("highlight", cmd.x, cmd.y, cmd.x + cmd.w, cmd.y + cmd.h, label = cmd.label))

            is AgentCommand.OpenTarget -> {
                launchTarget(cmd.target)
                addStep("Opening ${cmd.target}")
                delay(700L)
            }
            is AgentCommand.SystemAction -> {
                ax?.performSystemAction(cmd.action)
                addStep("Action: ${cmd.action}")
            }

            is AgentCommand.PressElement -> {
                targetNode?.let {
                    if (s.showPointerArrow) {
                        TopHudOverlayService.animatePointerTap(it.bounds.exactCenterX(), it.bounds.exactCenterY(), "Tapping ${it.label.take(18)}")
                        delay(260L)
                    }
                }
                val ok = ax?.performNodeClick(cmd.id, targetNode?.label, allowGestureFallback = true) == true
                hapticTick()
                addStep(if (ok) "Tapped ${targetNode?.label?.ifBlank { "#${cmd.id}" } ?: "#${cmd.id}"}" else "Target #${cmd.id} unavailable")
            }
            is AgentCommand.LongPressElement -> {
                targetNode?.let { if (s.showPointerArrow) { TopHudOverlayService.animatePointerTap(it.bounds.exactCenterX(), it.bounds.exactCenterY(), "Holding"); delay(260L) } }
                ax?.performNodeLongClick(cmd.id)
                addStep("Long-pressed #${cmd.id}")
            }
            is AgentCommand.TypeElement -> {
                targetNode?.let { if (s.showPointerArrow) { TopHudOverlayService.animatePointerTap(it.bounds.exactCenterX(), it.bounds.exactCenterY(), "Typing…"); delay(240L) } }
                ax?.performNodeSetText(cmd.id, cmd.text)
                addStep("Typed into #${cmd.id}")
            }
            is AgentCommand.FocusElement -> {
                ax?.performNodeFocus(cmd.id)
                addStep("Focused #${cmd.id}")
            }
            is AgentCommand.ScrollElement -> {
                ax?.performNodeScroll(cmd.id, cmd.forward)
                addStep("Scrolled #${cmd.id}")
            }

            is AgentCommand.Tap -> {
                if (s.showPointerArrow) { TopHudOverlayService.animatePointerTap(cmd.x, cmd.y, "Tapping"); delay(260L) }
                ax?.dispatchTap(cmd.x, cmd.y)
                hapticTick()
                addStep("Tapped (${cmd.x.toInt()}, ${cmd.y.toInt()})")
            }
            is AgentCommand.DoubleTap -> {
                if (s.showPointerArrow) { TopHudOverlayService.animatePointerTap(cmd.x, cmd.y, "Double-tap"); delay(260L) }
                ax?.dispatchDoubleTap(cmd.x, cmd.y)
                addStep("Double-tapped")
            }
            is AgentCommand.LongPress -> {
                if (s.showPointerArrow) { TopHudOverlayService.animatePointerTap(cmd.x, cmd.y, "Holding"); delay(260L) }
                ax?.dispatchLongPress(cmd.x, cmd.y)
                addStep("Long-pressed")
            }
            is AgentCommand.Drag -> {
                if (s.showPointerArrow) { TopHudOverlayService.animatePointerSwipe(cmd.x1, cmd.y1, cmd.x2, cmd.y2, "Dragging"); delay(280L) }
                ax?.dispatchSwipe(cmd.x1, cmd.y1, cmd.x2, cmd.y2, 320L)
                addStep("Dragged screen")
            }
            is AgentCommand.Scroll -> {
                val endY = (cmd.y - cmd.dy).coerceAtLeast(100f)
                if (s.showPointerArrow) { TopHudOverlayService.animatePointerSwipe(cmd.x, cmd.y, cmd.x, endY, "Scrolling"); delay(240L) }
                ax?.dispatchSwipe(cmd.x, cmd.y, cmd.x, endY, 270L)
                addStep("Scrolled")
            }
            is AgentCommand.Pinch -> {
                ax?.dispatchPinch(cmd.cx, cmd.cy, cmd.zoomIn)
                addStep("Pinched")
            }
            is AgentCommand.TypeText -> {
                ax?.performFocusedSetText(cmd.text)
                addStep("Typed text")
            }
        }
        currentActionsLog.add(safeLog)
    }

    private suspend fun requestConfirmation(reason: String, category: String, countdownSeconds: Int): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        _uiState.value = _uiState.value.copy(
            phase = HudPhase.CONFIRMING,
            confirmation = ConfirmationPrompt(UUID.randomUUID().toString(), reason, category, countdownSeconds.coerceIn(3, 15), deferred)
        )
        val cJob = scope.launch {
            for (rem in countdownSeconds downTo 1) {
                if (deferred.isCompleted) break
                _uiState.value = _uiState.value.copy(confirmation = _uiState.value.confirmation?.copy(secondsRemaining = rem))
                delay(1000L)
            }
            if (!deferred.isCompleted) deferred.complete(false)
        }
        val decision = withTimeoutOrNull((countdownSeconds + 1) * 1000L) { deferred.await() } ?: false
        cJob.cancel()
        _uiState.value = _uiState.value.copy(confirmation = null, phase = HudPhase.ACTING)
        return decision
    }

    private fun launchTarget(target: String) {
        if (target.startsWith("http://", true) || target.startsWith("https://", true) || target.startsWith("mailto:", true)) {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            return
        }
        val pm = context.packageManager
        val installed = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
        val match = instantCommands.fuzzyMatchApp(target, installed) ?: return
        pm.getLaunchIntentForPackage(match.first)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let {
            runCatching { context.startActivity(it) }
        }
    }

    private fun buildSystemPrompt(mode: ExecutionMode, nodes: List<UiElementNode>, s: SkyDiveSettings): String {
        val dm = context.resources.displayMetrics
        val nodeTable = if (nodes.isEmpty()) "(no accessibility nodes visible yet)"
        else nodes.take(48).joinToString("\n") {
            "#${it.id} [${it.role}] \"${it.label}\" @ (${it.bounds.centerX()},${it.bounds.centerY()})"
        }
        val langNote = if (s.sttLanguage != "auto") "Reply in language code '${s.sttLanguage}'. Commands stay English." else "Reply in the user's language."
        return """
            You are SkyDive, a fast Android phone agent (${dm.widthPixels}x${dm.heightPixels}) in ${mode.title} mode.
            Output ONE plain command per line (no markdown, no JSON, no XML tags):
            press #N | type #N "text" | focus #N | scroll #N down|up
            tap X Y | double X Y | drag X1 Y1 X2 Y2 | scroll X Y 0 DY
            open "App Name" | back | home | recents | notifications | wait MS
            inspect X Y W H | show numbers | hide numbers
            point #N "label" | circle X Y R "label" | arrow X1 Y1 X2 Y2 "label" | clear
            say "brief update" | done "final answer"
            In Guide mode ONLY use say, done, point, circle, arrow, highlight, clear.
            $langNote
            Current foreground app: ${SkyDiveAccessibilityService.currentForegroundPackage}
            Visible interactive elements:
            $nodeTable
        """.trimIndent()
    }

    private fun hapticTick() {
        if (!_settings.value.hapticsEnabled) return
        runCatching {
            val v = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION") context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                v.vibrate(VibrationEffect.createOneShot(18L, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        }
    }

    private fun appendResponse(text: String) {
        val cur = _uiState.value.streamingResponse
        _uiState.value = _uiState.value.copy(streamingResponse = if (cur.isBlank()) text else "$cur\n$text")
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
        _uiState.value = _uiState.value.copy(phase = HudPhase.IDLE, isRunning = false, statusText = status, lastClocks = clocks)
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
