package com.ikykalok.skydive.core.agent

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.ikykalok.skydive.BuildConfig
import com.ikykalok.skydive.core.commands.AgentCommand
import com.ikykalok.skydive.core.commands.CommandParser
import com.ikykalok.skydive.core.commands.GridMath
import com.ikykalok.skydive.core.commands.GridState
import com.ikykalok.skydive.core.commands.IncrementalLineBuffer
import com.ikykalok.skydive.core.commands.InstantCommands
import com.ikykalok.skydive.core.commands.LocalTools
import com.ikykalok.skydive.core.config.ApprovalTier
import com.ikykalok.skydive.core.config.ExecutionMode
import com.ikykalok.skydive.core.config.SkyDiveSettings
import com.ikykalok.skydive.core.config.SttEngine
import com.ikykalok.skydive.core.config.VerificationMode
import com.ikykalok.skydive.core.providers.ChatMessage
import com.ikykalok.skydive.core.providers.LlmClient
import com.ikykalok.skydive.core.providers.ProviderRegistry
import com.ikykalok.skydive.core.providers.SecretRedactor
import com.ikykalok.skydive.core.safety.SafetyGate
import com.ikykalok.skydive.core.storage.ClockBreakdown
import com.ikykalok.skydive.core.storage.CrashLogger
import com.ikykalok.skydive.core.storage.JsonlTraceLogger
import com.ikykalok.skydive.core.storage.RunHistoryStore
import com.ikykalok.skydive.core.storage.RunLogEntry
import com.ikykalok.skydive.core.storage.SecureKeyStore
import com.ikykalok.skydive.core.storage.TraceEvent
import com.ikykalok.skydive.core.voice.VoiceController
import com.ikykalok.skydive.platform.accessibility.SkyDiveAccessibilityService
import com.ikykalok.skydive.platform.accessibility.UiElementNode
import com.ikykalok.skydive.platform.capture.ScreenCaptureService
import com.ikykalok.skydive.platform.ocr.ScreenOcrEngine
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
import java.util.ArrayDeque
import java.util.UUID

enum class HudPhase { IDLE, LISTENING, THINKING, ACTING, CONFIRMING, WATCHING, DONE, ERROR }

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
    val activeMode: ExecutionMode = ExecutionMode.DRIVE,
    val isRunning: Boolean = false,
    val statusText: String = "Ready",
    val streamingResponse: String = "",
    val recentSteps: List<String> = emptyList(),
    val confirmation: ConfirmationPrompt? = null,
    val annotations: List<GuideAnnotation> = emptyList(),
    val showArrow: Boolean = false,
    val showNumbers: Boolean = false,
    val numberedNodes: List<UiElementNode> = emptyList(),
    val gridState: GridState = GridState(),
    val queuedFollowUps: Int = 0,
    val errorText: String? = null,
    val errorFixAction: String? = null,
    val elapsedSeconds: Int = 0,
    val requestCount: Int = 0,
    val lastClocks: ClockBreakdown = ClockBreakdown()
)

/**
 * SkyDive v1.0.2 Production Autonomous Android Agent Controller.
 * Integrates:
 * - Valen-Team/open-skydive: 3x3 recursive aiming grid, 1–48 numbered controls, 3 approval tiers
 *   (session-only Turbo auto-resetting to Smart on Stop!), mid-task steering, slash commands,
 *   offline math, calendar draft helper, Dual/Verified mode, and Skywing companion states.
 * - Anil-matcha/open-skydive: check_steps pre/post UI-change verification + auto-retry gesture,
 *   per-app memory/notes injection (matching foreground app ONLY), redacted JSONL run traces,
 *   queued voice follow-ups, and interruptible spoken replies.
 * - On-device Google ML Kit Latin + Devanagari OCR merging when Accessibility misses labels.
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
    private val followUpQueue = ArrayDeque<String>()

    private val _settings = MutableStateFlow(sanitizeRestoredSettings(keyStore.loadSettings()))
    val settings: StateFlow<SkyDiveSettings> = _settings.asStateFlow()

    private val _uiState = MutableStateFlow(AgentUiState(activeMode = _settings.value.defaultMode))
    val uiState: StateFlow<AgentUiState> = _uiState.asStateFlow()

    private var activeJob: Job? = null
    private var timerJob: Job? = null
    private var currentActionsLog = mutableListOf<String>()
    private var pendingInspectCrop: ByteArray? = null
    private var currentRunId: String = ""

    init {
        voiceController.onFinalTranscript = { transcript -> onVoiceTranscriptReceived(transcript) }
        voiceController.onError = { err -> showError(err, "Check Microphone Permission") }
    }

    /** Never restore session-only TURBO tier across app restarts (Valen safety contract). */
    private fun sanitizeRestoredSettings(loaded: SkyDiveSettings): SkyDiveSettings =
        if (loaded.approvalTier == ApprovalTier.TURBO) loaded.copy(approvalTier = ApprovalTier.SMART) else loaded

    fun currentSettings(): SkyDiveSettings = _settings.value

    fun updateSettings(transform: (SkyDiveSettings) -> SkyDiveSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        // Persist non-Turbo tier so Turbo stays strictly session-only!
        keyStore.saveSettings(if (next.approvalTier == ApprovalTier.TURBO) next.copy(approvalTier = ApprovalTier.SMART) else next)
        _uiState.value = _uiState.value.copy(activeMode = next.defaultMode)
    }

    /** Directly switches to ANY of the 4 primary modes (or Watch) with ZERO Settings lockouts! */
    fun setMode(mode: ExecutionMode) {
        updateSettings { it.copy(defaultMode = mode) }
        _uiState.value = _uiState.value.copy(
            activeMode = mode,
            statusText = "${mode.title} mode ready",
            annotations = if (mode == ExecutionMode.GUIDE || mode == ExecutionMode.DRY_RUN) _uiState.value.annotations else emptyList()
        )
        hapticTick()
    }

    fun toggleNumberedControls() {
        val next = !_uiState.value.showNumbers
        val nodes = if (next) SkyDiveAccessibilityService.instance?.extractInteractiveNodes(null).orEmpty().take(48) else emptyList()
        _uiState.value = _uiState.value.copy(showNumbers = next, numberedNodes = nodes, gridState = if (next) GridState() else _uiState.value.gridState)
    }

    fun toggleGrid(digits: String = "") {
        val cur = _uiState.value.gridState
        if (!cur.active || digits.isNotEmpty()) {
            val nextPath = if (cur.active && digits.isNotEmpty()) GridMath.appendPath(cur.path, digits) else digits
            val nextGrid = GridMath.compute(nextPath)
            _uiState.value = _uiState.value.copy(gridState = nextGrid, showNumbers = false, numberedNodes = emptyList())
            val dm = context.resources.displayMetrics
            if (nextGrid.path.isNotEmpty()) {
                val (gx, gy) = GridMath.toScreenPoint(nextGrid, dm.widthPixels, dm.heightPixels)
                TopHudOverlayService.animatePointerTap(gx, gy, "Grid ${nextGrid.path}")
            }
        } else {
            _uiState.value = _uiState.value.copy(gridState = GridState())
        }
    }

    fun startSessionHud() {
        val s = currentSettings()
        if (s.topHudEnabled) TopHudOverlayService.start(context)
        _uiState.value = _uiState.value.copy(showArrow = s.showPointerArrow, statusText = "${s.defaultMode.title} ready")
        hapticTick()
    }

    fun startVoiceListening() {
        val s = currentSettings()
        if (s.topHudEnabled) TopHudOverlayService.start(context)
        val cloudCfg = buildCloudSttConfig(s)
        _uiState.value = _uiState.value.copy(
            phase = HudPhase.LISTENING,
            statusText = "Listening…",
            errorText = null,
            showArrow = s.showPointerArrow
        )
        startElapsedTimer()
        hapticTick()
        voiceController.startListening(
            languageCode = s.sttLanguage,
            sttMode = s.sttMode,
            wideEndpointing = s.wideEndpointing,
            cloud = cloudCfg
        )
    }

    private fun buildCloudSttConfig(s: SkyDiveSettings): VoiceController.CloudSttConfig? {
        val engine = when {
            s.sttEngine != SttEngine.ON_DEVICE -> s.sttEngine
            s.providerId == "groq" -> SttEngine.GROQ
            s.providerId == "openai" -> SttEngine.OPENAI
            s.providerId == "gemini" -> SttEngine.GEMINI
            s.baseUrl.isNotBlank() && s.providerId in setOf("freellmapi", "openai-compatible") -> SttEngine.CUSTOM
            else -> SttEngine.OPENAI
        }
        val key = keyStore.getApiKey(s.providerId) ?: return null
        return VoiceController.CloudSttConfig(engine, s.baseUrl, key, s.sttLanguage)
    }

    private fun onVoiceTranscriptReceived(transcript: String) {
        val clean = transcript.trim()
        if (clean.isEmpty()) return
        val lower = clean.lowercase()
        // Immediate voice stop/cancel
        if (lower in setOf("stop", "cancel", "ruko", "ruk jao", "band karo")) {
            stopActiveRun()
            return
        }
        // Mid-task queuing / steering (Anil queued voice follow-ups + Valen mid-task steering!)
        if (_uiState.value.isRunning) {
            if (lower.startsWith("wait") || lower.startsWith("instead") || lower.startsWith("actually") || lower.startsWith("change")) {
                appendResponse("Steering: $clean")
                runPrompt(clean)
            } else {
                followUpQueue.addLast(clean)
                _uiState.value = _uiState.value.copy(queuedFollowUps = followUpQueue.size)
                appendResponse("Queued follow-up: \"$clean\"")
            }
            return
        }
        runPrompt(clean)
    }

    fun runPrompt(rawPrompt: String) {
        val raw = rawPrompt.trim()
        if (raw.isEmpty()) return
        stopActiveRun(clearResponse = false, keepQueue = true, resetTurbo = false)

        val s = currentSettings()
        val macroMatch = s.voiceMacros.firstOrNull { it.phrase.equals(raw, ignoreCase = true) }
        val prompt = macroMatch?.instruction?.trim()?.ifEmpty { raw } ?: raw
        val mode = s.defaultMode

        currentActionsLog = mutableListOf()
        currentRunId = JsonlTraceLogger.newRunId()
        loopGuard.reset()
        pendingInspectCrop = null

        if (s.topHudEnabled) TopHudOverlayService.start(context)
        trace("task_start", mode, 0, prompt)

        // Check Saved Workflows with expect guards
        val wfMatch = s.savedWorkflows.firstOrNull { it.triggerPhrase.equals(raw, ignoreCase = true) }
        if (wfMatch != null) {
            runWorkflow(wfMatch.title, wfMatch.steps.map { it.action to it.expectText }, s, mode)
            return
        }

        // Watch Mode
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
            statusText = "${mode.title} • Thinking…",
            streamingResponse = "",
            recentSteps = emptyList(),
            errorText = null,
            errorFixAction = null
        )
        startElapsedTimer()

        activeJob = scope.launch {
            val tStart = System.currentTimeMillis()
            try {
                // 1. Instant Zero-LLM Command Grammar (15 languages, /slash commands, grid, numbers, math!)
                if (s.instantCommandsEnabled || raw.startsWith("/")) {
                    val metrics = context.resources.displayMetrics
                    val instant = instantCommands.match(
                        input = prompt,
                        screenWidth = metrics.widthPixels,
                        screenHeight = metrics.heightPixels,
                        gridActive = _uiState.value.gridState.active
                    )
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
                        if (hit != null && mode != ExecutionMode.GUIDE && mode != ExecutionMode.DRY_RUN) {
                            val t0 = System.currentTimeMillis()
                            executeSingleCommand(AgentCommand.PressElement(hit.id, "press #${hit.id}"), nodes, s, mode)
                            finishRun(prompt, mode, "local:ax", "Tapped ${hit.label}", ClockBreakdown(dispatchMs = System.currentTimeMillis() - t0))
                            return@launch
                        }
                    }
                }

                // 2. Ensure API is connected
                if (!s.apiConnected || s.providerId.isBlank()) {
                    showError("Paste your API key on Home and tap Connect first.", "Connect API")
                    return@launch
                }

                // 3. Multi-Step Autonomous Loop with ML Kit OCR & check_steps verification!
                val (vendor, parsedModel) = ProviderRegistry.splitSpec(s.plannerSpec)
                val activeVendor = vendor.ifBlank { s.providerId }
                val activeModel = s.modelId.ifBlank { parsedModel.ifBlank { "auto:smart" } }
                val customProvider = s.customProviders.firstOrNull { it.id == s.activeCustomProviderId }
                val apiKey = if (customProvider != null) keyStore.getApiKey("custom_${customProvider.id}") ?: keyStore.getApiKey(activeVendor)
                else keyStore.getApiKey(activeVendor)
                val customHeaders = customProvider?.customHeaders.orEmpty()

                val stepHistory = mutableListOf<String>()
                var taskDone = false
                var obsTotal = 0L; var infTotal = 0L; var actTotal = 0L
                val maxSteps = s.maxStepsPerTask.coerceIn(1, 30)
                val dm = context.resources.displayMetrics

                for (stepIdx in 1..maxSteps) {
                    _uiState.value = _uiState.value.copy(
                        phase = HudPhase.THINKING,
                        statusText = "${mode.title} • Step $stepIdx/$maxSteps"
                    )

                    val tObs0 = System.currentTimeMillis()
                    TopHudOverlayService.setCleanCaptureHidden(true)
                    delay(32L)
                    val ax = SkyDiveAccessibilityService.instance
                    val fgPkg = SkyDiveAccessibilityService.currentForegroundPackage
                    var nodes = ax?.extractInteractiveNodes(
                        privatePackage = if (s.privateModeEnabled) s.privateAppPackage.ifBlank { null } else null
                    ).orEmpty()
                    val frameBytes = pendingInspectCrop ?: ScreenCaptureService.latestJpegFrame
                    pendingInspectCrop = null
                    TopHudOverlayService.setCleanCaptureHidden(false)

                    // On-device Google ML Kit OCR merges unlabeled text boxes (games/WebViews/canvas!)
                    if (s.useOcrFallback && frameBytes != null && nodes.size < 40) {
                        val includeDevanagari = s.sttLanguage in setOf("auto", "hi", "hi-Latn")
                        nodes = ScreenOcrEngine.mergeOcrNodes(
                            jpegBytes = frameBytes,
                            existingNodes = nodes,
                            screenWidth = dm.widthPixels,
                            screenHeight = dm.heightPixels,
                            currentPackage = fgPkg,
                            includeDevanagari = includeDevanagari
                        )
                    }
                    val preHash = (ax?.computeTreeHash(nodes) ?: 0) xor ScreenCaptureService.latestFrameHash
                    obsTotal += (System.currentTimeMillis() - tObs0)

                    val systemPrompt = buildSystemPrompt(mode, nodes, s, fgPkg)
                    val userContent = buildString {
                        append("GOAL: ").append(prompt)
                        if (stepHistory.isNotEmpty()) {
                            append("\n\nCOMPLETED STEPS SO FAR:\n")
                            stepHistory.takeLast(6).forEachIndexed { i, h -> append("${i + 1}. $h\n") }
                        }
                        append("\nEmit the NEXT command line(s). When complete, output: done \"concise fact-grounded answer\"")
                    }

                    val messages = listOf(ChatMessage("system", systemPrompt), ChatMessage("user", userContent))
                    val buffer = IncrementalLineBuffer()
                    val tInf0 = System.currentTimeMillis()
                    var sawFirst = false
                    var stepActed = false
                    var lastMutatingCmd: AgentCommand? = null
                    var loopBreakHint: String? = null

                    llmClient.streamCompletion(
                        providerId = activeVendor,
                        model = activeModel,
                        baseUrl = s.baseUrl,
                        apiKey = apiKey,
                        messages = messages,
                        jpegFrame = frameBytes,
                        maxTokens = 480,
                        customHeaders = customHeaders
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
                            if (s.loopGuardEnabled && cmd.isMutating && loopGuard.recordAndCheckStuck(cmd.raw, preHash)) {
                                loopBreakHint = "Previous action '${cmd.raw}' did not change the screen. Try scrolling, show grid, a different #N, or finish."
                                addStep("Loop guard: trying different path…")
                                break
                            }
                            executeSingleCommand(cmd, nodes, s, mode)
                            stepHistory.add(cmd.raw)
                            if (cmd.isMutating) {
                                stepActed = true
                                lastMutatingCmd = cmd
                            }
                        }
                        actTotal += (System.currentTimeMillis() - td0)
                    }

                    if (!taskDone) {
                        for (cmd in buffer.flush()) {
                            if (cmd is AgentCommand.Done) { executeSingleCommand(cmd, nodes, s, mode); taskDone = true; break }
                            if (cmd is AgentCommand.Stop) { stopActiveRun(); return@launch }
                            executeSingleCommand(cmd, nodes, s, mode)
                            stepHistory.add(cmd.raw)
                            if (cmd.isMutating) {
                                stepActed = true
                                lastMutatingCmd = cmd
                            }
                        }
                    }

                    if (loopBreakHint != null) stepHistory.add("NOTE: $loopBreakHint")
                    if (taskDone || !stepActed) break
                    if (mode == ExecutionMode.GUIDE || mode == ExecutionMode.DRY_RUN) break

                    // Pacing delay + Anil check_steps / Valen Dual Verification!
                    delay(s.pacing.delayMs)
                    val retry = lastMutatingCmd
                    if ((s.checkEachStep || s.verificationMode == VerificationMode.DUAL) && retry != null) {
                        val postNodes = ax?.extractInteractiveNodes(null).orEmpty()
                        val postHash = (ax?.computeTreeHash(postNodes) ?: 0) xor ScreenCaptureService.latestFrameHash
                        if (postHash == preHash) {
                            if (retry is AgentCommand.PressElement) {
                                val target = nodes.firstOrNull { it.id == retry.id }
                                if (target != null) {
                                    addStep("Verify retry: gesture tap #${retry.id}")
                                    ax?.dispatchTap(target.bounds.exactCenterX(), target.bounds.exactCenterY())
                                    delay(350L)
                                }
                            } else {
                                stepHistory.add("VERIFY: Screen did not visibly change after '${retry.raw}'.")
                            }
                        }
                    }
                }

                val clocks = ClockBreakdown(obsTotal, 0L, infTotal, actTotal, 0L, System.currentTimeMillis() - tStart)
                finishRun(prompt, mode, s.plannerSpec, if (taskDone) "Done" else "Finished", clocks)
            } catch (e: Exception) {
                TopHudOverlayService.setCleanCaptureHidden(false)
                CrashLogger.record(context, "AgentRun", e, keyStore.allSavedSecrets())
                val safeErr = SecretRedactor.redact(e.message ?: "Error running task", keyStore.allSavedSecrets())
                trace("task_error", mode, 0, prompt, verdict = "error", reason = safeErr)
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

    fun stopActiveRun(clearResponse: Boolean = false, keepQueue: Boolean = false, resetTurbo: Boolean = true) {
        TopHudOverlayService.setCleanCaptureHidden(false)
        activeJob?.cancel(); activeJob = null
        timerJob?.cancel(); timerJob = null
        voiceController.cancelListening()
        voiceController.stopSpeaking()
        if (!keepQueue) followUpQueue.clear()
        // Valen safety contract: session-only Turbo resets to Smart on Stop!
        if (resetTurbo && _settings.value.approvalTier == ApprovalTier.TURBO) {
            updateSettings { it.copy(approvalTier = ApprovalTier.SMART) }
        }
        _uiState.value.confirmation?.deferred?.complete(false)
        _uiState.value = _uiState.value.copy(
            phase = HudPhase.IDLE,
            isRunning = false,
            statusText = "Ready",
            confirmation = null,
            elapsedSeconds = 0,
            queuedFollowUps = followUpQueue.size,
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
            appendResponse("${mode.title} mode will not click or type.")
            return
        }

        // Handle local Slash commands instantly
        if (cmd is AgentCommand.SlashCommand) {
            handleSlashCommand(cmd, s)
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

        // Dry-run safe preview: glides arrow & announces what it WOULD do, zero real input!
        if (mode == ExecutionMode.DRY_RUN && cmd.isMutating) {
            val previewLabel = targetNode?.label?.ifBlank { "#${targetNode.id}" } ?: cmd.raw
            targetNode?.let {
                TopHudOverlayService.animatePointerTap(it.bounds.exactCenterX(), it.bounds.exactCenterY(), "Preview: ${previewLabel.take(18)}")
                addAnnotation(GuideAnnotation("circle", it.bounds.exactCenterX(), it.bounds.exactCenterY(), radius = 48f, label = "Would tap"))
            }
            addStep("Dry-run preview: $previewLabel")
            appendResponse("Dry-run preview: would run \"$previewLabel\".")
            return
        }

        val fgPkg = SkyDiveAccessibilityService.currentForegroundPackage
        val verdict = SafetyGate.evaluate(cmd, targetNode?.label.orEmpty(), targetNode?.isPassword == true, s, fgPkg)
        if (verdict.blockedByPrivacy) {
            appendResponse(verdict.reason)
            addStep(verdict.reason)
            trace("privacy_block", mode, currentActionsLog.size, cmd.raw, verdict = "blocked", reason = verdict.reason)
            return
        }
        if (verdict.requiresConfirmation && mode != ExecutionMode.GUIDE && mode != ExecutionMode.WATCH) {
            val allowed = requestConfirmation(verdict.reason, verdict.category?.label ?: "Confirm Action", s.confirmCountdownSeconds)
            if (!allowed) {
                addStep("Cancelled: ${verdict.reason}")
                trace("confirm_denied", mode, currentActionsLog.size, cmd.raw, verdict = "denied", reason = verdict.reason)
                return
            }
        }

        val safeLog = if (verdict.isSensitiveTypedText && cmd is AgentCommand.TypeText) SecretRedactor.redactTypedText(cmd.text, "credential")
        else if (verdict.isSensitiveTypedText && cmd is AgentCommand.TypeElement) SecretRedactor.redactTypedText(cmd.text, "credential")
        else cmd.raw

        val ax = SkyDiveAccessibilityService.instance
        val dm = context.resources.displayMetrics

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
                if (clean.isNotBlank()) {
                    appendResponse(clean)
                    if (s.spokenReplies) voiceController.speak(clean, s.sttLanguage)
                }
                hapticTick()
            }
            is AgentCommand.WaitMs -> delay(cmd.millis)
            is AgentCommand.Stop -> stopActiveRun()
            is AgentCommand.ClearOverlay -> _uiState.value = _uiState.value.copy(annotations = emptyList(), gridState = GridState(), showNumbers = false, numberedNodes = emptyList())
            is AgentCommand.ShowNumbers -> _uiState.value = _uiState.value.copy(showNumbers = true, numberedNodes = ax?.extractInteractiveNodes(null).orEmpty().take(48), gridState = GridState())
            is AgentCommand.HideNumbers -> _uiState.value = _uiState.value.copy(showNumbers = false, numberedNodes = emptyList())
            is AgentCommand.ShowGrid -> toggleGrid(cmd.digits)
            is AgentCommand.HideGrid -> _uiState.value = _uiState.value.copy(gridState = GridState())
            is AgentCommand.GridClick -> {
                val gs = _uiState.value.gridState
                if (gs.active) {
                    val (gx, gy) = GridMath.toScreenPoint(gs, dm.widthPixels, dm.heightPixels)
                    _uiState.value = _uiState.value.copy(gridState = GridState())
                    if (s.showPointerArrow) { TopHudOverlayService.animatePointerTap(gx, gy, "Grid tap"); delay(240L) }
                    ax?.dispatchTap(gx, gy)
                    hapticTick()
                    addStep("Grid tapped (${gx.toInt()}, ${gy.toInt()})")
                }
            }
            is AgentCommand.CalendarDraft -> {
                val ok = LocalTools.openCalendarDraft(context, cmd.title, _uiState.value.streamingResponse)
                addStep(if (ok) "Opened calendar draft" else "Could not open Calendar")
            }
            is AgentCommand.InspectRegion -> {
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
                        delay(240L)
                    }
                }
                val ok = ax?.performNodeClick(cmd.id, targetNode?.label, allowGestureFallback = true) == true
                hapticTick()
                addStep(if (ok) "Tapped ${targetNode?.label?.ifBlank { "#${cmd.id}" } ?: "#${cmd.id}"}" else "Target #${cmd.id} unavailable")
            }
            is AgentCommand.LongPressElement -> {
                targetNode?.let { if (s.showPointerArrow) { TopHudOverlayService.animatePointerTap(it.bounds.exactCenterX(), it.bounds.exactCenterY(), "Holding"); delay(240L) } }
                ax?.performNodeLongClick(cmd.id)
                addStep("Long-pressed #${cmd.id}")
            }
            is AgentCommand.TypeElement -> {
                targetNode?.let { if (s.showPointerArrow) { TopHudOverlayService.animatePointerTap(it.bounds.exactCenterX(), it.bounds.exactCenterY(), "Typing…"); delay(220L) } }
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
                if (s.showPointerArrow) { TopHudOverlayService.animatePointerTap(cmd.x, cmd.y, "Tapping"); delay(240L) }
                ax?.dispatchTap(cmd.x, cmd.y)
                hapticTick()
                addStep("Tapped (${cmd.x.toInt()}, ${cmd.y.toInt()})")
            }
            is AgentCommand.DoubleTap -> {
                if (s.showPointerArrow) { TopHudOverlayService.animatePointerTap(cmd.x, cmd.y, "Double-tap"); delay(240L) }
                ax?.dispatchDoubleTap(cmd.x, cmd.y)
                addStep("Double-tapped")
            }
            is AgentCommand.LongPress -> {
                if (s.showPointerArrow) { TopHudOverlayService.animatePointerTap(cmd.x, cmd.y, "Holding"); delay(240L) }
                ax?.dispatchLongPress(cmd.x, cmd.y)
                addStep("Long-pressed")
            }
            is AgentCommand.Drag -> {
                if (s.showPointerArrow) { TopHudOverlayService.animatePointerSwipe(cmd.x1, cmd.y1, cmd.x2, cmd.y2, "Dragging"); delay(260L) }
                ax?.dispatchSwipe(cmd.x1, cmd.y1, cmd.x2, cmd.y2, 320L)
                addStep("Dragged screen")
            }
            is AgentCommand.Scroll -> {
                val endY = (cmd.y - cmd.dy).coerceAtLeast(100f)
                if (s.showPointerArrow) { TopHudOverlayService.animatePointerSwipe(cmd.x, cmd.y, cmd.x, endY, "Scrolling"); delay(220L) }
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
            is AgentCommand.SlashCommand -> {}
        }
        currentActionsLog.add(safeLog)
        trace("step", mode, currentActionsLog.size, safeLog)
    }

    private fun handleSlashCommand(cmd: AgentCommand.SlashCommand, s: SkyDiveSettings) {
        when (cmd.name) {
            "numbers" -> toggleNumberedControls()
            "grid" -> toggleGrid(cmd.arg)
            "watch" -> runWatchMode(cmd.arg.ifBlank { "update" }, s)
            "undo" -> {
                stopActiveRun()
                SkyDiveAccessibilityService.instance?.performSystemAction("back")
                appendResponse("Stopped & navigated back.")
            }
            "budget" -> appendResponse("Session requests: ${llmClient.requestCount.get()} • Provider: ${s.providerDisplayName.ifBlank { "None" }} • Model: ${s.modelId.ifBlank { "—" }}")
            "notes" -> {
                val fg = SkyDiveAccessibilityService.currentForegroundPackage
                val note = s.appNotes[fg]
                appendResponse(if (note.isNullOrBlank()) "No memory note saved for $fg." else "Note for $fg: $note")
            }
            "clear" -> _uiState.value = _uiState.value.copy(annotations = emptyList(), gridState = GridState(), showNumbers = false, numberedNodes = emptyList(), streamingResponse = "")
            "doctor" -> appendResponse("SkyDive v${BuildConfig.VERSION_NAME} • AX=${SkyDiveAccessibilityService.instance != null} • Vision=${ScreenCaptureService.isCapturing} • Tier=${s.approvalTier.title}")
            else -> appendResponse("Commands: /numbers, /grid, /watch <text>, /undo, /budget, /notes, /doctor, /clear")
        }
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

    private fun buildSystemPrompt(mode: ExecutionMode, nodes: List<UiElementNode>, s: SkyDiveSettings, fgPkg: String): String {
        val dm = context.resources.displayMetrics
        val nodeTable = if (nodes.isEmpty()) "(no accessibility or OCR nodes visible yet)"
        else nodes.take(48).joinToString("\n") {
            "#${it.id} [${it.role}] \"${it.label}\" @ (${it.bounds.centerX()},${it.bounds.centerY()})"
        }
        val langNote = if (s.sttLanguage != "auto") "Reply in language code '${s.sttLanguage}'. Commands stay English." else "Reply in the user's language."
        // Per-app memory/note injected STRICTLY when that exact app is in the foreground!
        val appNote = s.appNotes.entries.firstOrNull { it.key.equals(fgPkg, ignoreCase = true) }?.value?.trim().orEmpty()
        val noteLine = if (appNote.isNotBlank()) "\nUSER NOTE FOR THIS APP ($fgPkg): $appNote" else ""
        return """
            You are SkyDive, a fast Android phone agent (${dm.widthPixels}x${dm.heightPixels}) in ${mode.title} mode.
            Output ONE plain command per line (no markdown, no JSON, no XML tags):
            press #N | type #N "text" | focus #N | scroll #N down|up
            tap X Y | double X Y | drag X1 Y1 X2 Y2 | scroll X Y 0 DY
            open "App Name" | back | home | recents | notifications | wait MS
            inspect X Y W H | show numbers | hide numbers | show grid | grid 1..9 | grid click | calendar "Title"
            point #N "label" | circle X Y R "label" | arrow X1 Y1 X2 Y2 "label" | clear
            say "brief update" | done "final concise fact-grounded answer"
            In Guide mode ONLY use say, done, point, circle, arrow, highlight, clear.
            $langNote$noteLine
            Current foreground app: $fgPkg
            Visible interactive & OCR elements:
            $nodeTable
        """.trimIndent()
    }

    private fun trace(event: String, mode: ExecutionMode, step: Int, cmd: String, verdict: String = "ok", reason: String = "") {
        JsonlTraceLogger.append(
            context,
            TraceEvent(
                ts = System.currentTimeMillis(),
                runId = currentRunId.ifBlank { "misc" },
                event = event,
                mode = mode.title,
                step = step,
                command = cmd,
                verdict = verdict,
                reason = reason
            ),
            secrets = keyStore.allSavedSecrets()
        )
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
        _uiState.value = _uiState.value.copy(recentSteps = (_uiState.value.recentSteps + step).takeLast(12))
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
        trace("task_done", mode, currentActionsLog.size, status)
        _uiState.value = _uiState.value.copy(
            phase = HudPhase.DONE,
            isRunning = false,
            statusText = status,
            lastClocks = clocks
        )
        recordHistory(prompt, mode, spec, status, clocks)
        // Return smoothly to IDLE after showing Done badge — or run next queued voice follow-up!
        scope.launch {
            delay(1800L)
            val next = followUpQueue.pollFirst()
            if (next != null) {
                _uiState.value = _uiState.value.copy(queuedFollowUps = followUpQueue.size)
                runPrompt(next)
            } else if (_uiState.value.phase == HudPhase.DONE) {
                _uiState.value = _uiState.value.copy(phase = HudPhase.IDLE, statusText = "Ready")
            }
        }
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
