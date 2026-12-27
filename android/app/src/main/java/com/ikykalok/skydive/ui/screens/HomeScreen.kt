package com.ikykalok.skydive.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ikykalok.skydive.SkyDiveApplication
import com.ikykalok.skydive.core.agent.HudPhase
import com.ikykalok.skydive.core.config.ExecutionMode
import com.ikykalok.skydive.core.providers.ApiAutoDetector
import com.ikykalok.skydive.core.providers.DetectionResult
import com.ikykalok.skydive.core.update.UpdateState
import com.ikykalok.skydive.platform.accessibility.SkyDiveAccessibilityService
import com.ikykalok.skydive.platform.overlay.TopHudOverlayService
import com.ikykalok.skydive.ui.components.CapsuleGhostButton
import com.ikykalok.skydive.ui.components.CapsulePrimaryButton
import com.ikykalok.skydive.ui.components.ModeSelectorCard
import com.ikykalok.skydive.ui.components.StationeryCard
import com.ikykalok.skydive.ui.components.StatusPill
import com.ikykalok.skydive.ui.components.WaveformBars
import com.ikykalok.skydive.ui.theme.SkyDiveColors
import kotlinx.coroutines.launch

/**
 * SkyDive v1.0.2 Warm Stationery Home Screen (DESIGN.md Light Theme ONLY):
 * - ALL 4 primary modes (Drive, Auto, Guide, Dry-run) unlocked & 1-tap selectable directly here!
 * - Quick Watch pill + # Numbers & Grid tools right at your fingertips.
 * - Clean 1-box "Paste your API key" -> Connect (ZERO Base URL clutter).
 * - Seamless in-app zero-uninstall updater banner.
 */
@Composable
fun HomeScreen(
    app: SkyDiveApplication,
    onOpenSettings: () -> Unit,
    onRequestScreenCapture: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val uiState by app.agentController.uiState.collectAsState()
    val settings by app.agentController.settings.collectAsState()
    val voiceState by app.agentController.voiceController.state.collectAsState()
    val updateState by app.appUpdater.state.collectAsState()

    var apiKeyInput by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var connecting by remember { mutableStateOf(false) }
    var connectResult by remember { mutableStateOf<DetectionResult?>(null) }
    // User draft stays completely untouched by voice UI status updates!
    var taskText by remember { mutableStateOf("") }

    val axOk = SkyDiveAccessibilityService.instance != null
    val overlayOk = Settings.canDrawOverlays(context)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SkyDiveColors.PaperBg)
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header: Wordmark + Live Connection Pill + Settings Gear
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("SkyDive", style = MaterialTheme.typography.displayLarge)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusPill(
                    label = if (settings.apiConnected) settings.providerDisplayName.ifBlank { settings.providerId } else "Connect API",
                    ok = settings.apiConnected,
                    onClick = onOpenSettings
                )
                IconButton(onClick = onOpenSettings) {
                    Icon(Icons.Default.Settings, contentDescription = "Settings", tint = SkyDiveColors.Ink)
                }
            }
        }

        // Seamless In-App Update Banner (zero uninstall!)
        when (val upd = updateState) {
            is UpdateState.Available -> {
                StationeryCard(containerColor = SkyDiveColors.CardActive, borderColor = SkyDiveColors.AccentTeal) {
                    Text("Update Available: ${upd.release.title}", style = MaterialTheme.typography.titleMedium, color = SkyDiveColors.AccentTeal)
                    if (upd.release.notes.isNotBlank()) {
                        Text(upd.release.notes.lines().take(3).joinToString("\n"), style = MaterialTheme.typography.bodySmall, color = SkyDiveColors.Ink)
                    }
                    CapsulePrimaryButton(
                        text = "Update Now (No Uninstall)",
                        onClick = { scope.launch { app.appUpdater.downloadAndInstall(upd.release) } }
                    )
                }
            }
            is UpdateState.Downloading -> {
                StationeryCard(containerColor = SkyDiveColors.CardActive, borderColor = SkyDiveColors.AccentTeal) {
                    Text("Downloading ${upd.release.title} (${(upd.progress * 100).toInt()}%)", style = MaterialTheme.typography.titleMedium)
                    LinearProgressIndicator(progress = { upd.progress }, modifier = Modifier.fillMaxWidth(), color = SkyDiveColors.AccentTeal)
                }
            }
            else -> {}
        }

        // 1-Box Universal API Connect Card (shown cleanly whenever not connected yet!)
        if (!settings.apiConnected) {
            StationeryCard(borderColor = SkyDiveColors.AccentTeal) {
                Text("Connect Any AI API", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Paste any key (Gemini, NVIDIA, Anthropic, OpenAI, DeepSeek, xAI, OpenRouter, Groq & more). Custom/local servers are inside Settings.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { apiKeyInput = it; connectResult = null },
                    label = { Text("Paste your API key") },
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        Row {
                            IconButton(onClick = { showKey = !showKey }) {
                                Icon(if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = "Toggle key visibility")
                            }
                            IconButton(onClick = {
                                apiKeyInput = clipboard.getText()?.text?.trim().orEmpty()
                                connectResult = null
                            }) {
                                Icon(Icons.Default.ContentPaste, contentDescription = "Paste key")
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                CapsulePrimaryButton(
                    text = if (connecting) "Detecting & verifying API…" else "Connect",
                    enabled = !connecting && apiKeyInput.isNotBlank(),
                    onClick = {
                        connecting = true
                        scope.launch {
                            val res = ApiAutoDetector.detectAndTest(app.agentController.llmClient.httpClient, apiKeyInput)
                            connectResult = res
                            connecting = false
                            if (res.ok) {
                                app.keyStore.saveApiKey(res.providerId, apiKeyInput.trim())
                                app.agentController.updateSettings {
                                    it.copy(
                                        apiConnected = true,
                                        providerId = res.providerId,
                                        providerDisplayName = res.displayName,
                                        baseUrl = res.baseUrl,
                                        modelId = res.modelId,
                                        plannerSpec = res.plannerSpec,
                                        modelSupportsVision = res.supportsVision,
                                        lastLatencyMs = res.latencyMs,
                                        availableModels = res.availableModels,
                                        activeCustomProviderId = ""
                                    )
                                }
                                apiKeyInput = ""
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                connectResult?.let { res ->
                    Text(
                        text = res.summaryBadge(),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (res.ok) SkyDiveColors.AccentTeal else SkyDiveColors.ErrorCrimson
                    )
                }
            }
        }

        // Missing-Permissions-Only Readiness Banner
        if (!axOk || !overlayOk) {
            StationeryCard(containerColor = SkyDiveColors.Blush.copy(alpha = 0.45f)) {
                Text("Quick permissions needed", style = MaterialTheme.typography.titleMedium)
                if (!axOk) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Accessibility Control (taps, typing & paste)", fontSize = 12.5.sp, color = SkyDiveColors.Ink, modifier = Modifier.weight(1f))
                        CapsuleGhostButton("Fix", onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } })
                    }
                }
                if (!overlayOk) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Floating Capsule HUD & Navigation Arrow", fontSize = 12.5.sp, color = SkyDiveColors.Ink, modifier = Modifier.weight(1f))
                        CapsuleGhostButton("Fix", onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))) } })
                    }
                }
            }
        }

        // Center Hero Start / Stop Card
        StationeryCard {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            voiceState.transcribing -> "Transcribing…"
                            voiceState.listening -> voiceState.partialTranscript.ifBlank { "Listening…" }
                            uiState.isRunning || TopHudOverlayService.isRunning -> uiState.statusText
                            else -> "Ready • ${uiState.activeMode.title} Mode"
                        },
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = buildString {
                            if (settings.apiConnected) append("${settings.providerDisplayName} • ${settings.modelId}")
                            else append("Connect an API above to start")
                            append(" • Safety: ${settings.approvalTier.title}")
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                WaveformBars(active = voiceState.listening || uiState.phase == HudPhase.ACTING, rms = voiceState.rmsLevel)
            }

            if (voiceState.statusNote.isNotBlank() && !voiceState.listening && !uiState.isRunning) {
                Text(voiceState.statusNote, fontSize = 11.5.sp, color = SkyDiveColors.SoftInk)
            }

            val active = uiState.isRunning || voiceState.listening
            CapsulePrimaryButton(
                text = if (active) "Stop SkyDive" else "Start SkyDive",
                containerColor = if (active) SkyDiveColors.ErrorCrimson else SkyDiveColors.AccentTeal,
                onClick = {
                    if (active) {
                        app.agentController.stopActiveRun()
                    } else {
                        if (!overlayOk) {
                            runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))) }
                            return@CapsulePrimaryButton
                        }
                        if (!axOk) {
                            runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                            return@CapsulePrimaryButton
                        }
                        app.agentController.startSessionHud()
                        onRequestScreenCapture()
                        app.agentController.startVoiceListening()
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = taskText,
                    onValueChange = { taskText = it },
                    label = { Text("Ask, type, or /slash command…") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = {
                    app.agentController.startSessionHud()
                    app.agentController.startVoiceListening()
                }) {
                    Icon(Icons.Default.Mic, contentDescription = "Voice", tint = SkyDiveColors.AccentTeal)
                }
            }
            if (taskText.isNotBlank()) {
                CapsulePrimaryButton(
                    text = "Run Task",
                    onClick = {
                        app.agentController.runPrompt(taskText)
                        taskText = ""
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Instant tool chips
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CapsuleGhostButton("# Numbers", onClick = {
                    app.agentController.startSessionHud()
                    app.agentController.toggleNumberedControls()
                })
                CapsuleGhostButton("⊞ Grid", onClick = {
                    app.agentController.startSessionHud()
                    app.agentController.toggleGrid()
                })
                CapsuleGhostButton("Watch", onClick = {
                    app.agentController.setMode(ExecutionMode.WATCH)
                })
            }
        }

        // Inline Live Response Card
        if (uiState.streamingResponse.isNotBlank() || uiState.errorText != null || uiState.recentSteps.isNotEmpty()) {
            StationeryCard(
                containerColor = if (uiState.errorText != null) SkyDiveColors.Blush else SkyDiveColors.PaperElevated,
                borderColor = if (uiState.errorText != null) SkyDiveColors.ErrorCrimson else SkyDiveColors.Hairline
            ) {
                if (uiState.errorText != null) {
                    Text(uiState.errorText!!, color = SkyDiveColors.ErrorCrimson, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                } else {
                    if (uiState.streamingResponse.isNotBlank()) Text(uiState.streamingResponse, color = SkyDiveColors.Ink, fontSize = 13.5.sp)
                    uiState.recentSteps.takeLast(5).forEach { step -> Text("• $step", color = SkyDiveColors.CardSoftInk, fontSize = 12.sp) }
                }
            }
        }

        // Unified 1-Tap 4-Mode Switcher (ZERO Settings lockouts!)
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Mode (1-Tap Instant Switch)", style = MaterialTheme.typography.titleMedium)
            if (uiState.activeMode == ExecutionMode.WATCH) {
                StatusPill("Watch Active", ok = true, onClick = { app.agentController.setMode(ExecutionMode.DRIVE) })
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ModeSelectorCard(ExecutionMode.DRIVE.title, ExecutionMode.DRIVE.shortDescription, uiState.activeMode == ExecutionMode.DRIVE, true, { app.agentController.setMode(ExecutionMode.DRIVE) }, Modifier.weight(1f))
                ModeSelectorCard(ExecutionMode.AUTO.title, ExecutionMode.AUTO.shortDescription, uiState.activeMode == ExecutionMode.AUTO, true, { app.agentController.setMode(ExecutionMode.AUTO) }, Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ModeSelectorCard(ExecutionMode.GUIDE.title, ExecutionMode.GUIDE.shortDescription, uiState.activeMode == ExecutionMode.GUIDE, true, { app.agentController.setMode(ExecutionMode.GUIDE) }, Modifier.weight(1f))
                ModeSelectorCard(ExecutionMode.DRY_RUN.title, ExecutionMode.DRY_RUN.shortDescription, uiState.activeMode == ExecutionMode.DRY_RUN, true, { app.agentController.setMode(ExecutionMode.DRY_RUN) }, Modifier.weight(1f))
            }
        }

        // Recent Tasks Replay
        val recent = remember(uiState.isRunning) { app.historyStore.list().take(3) }
        if (recent.isNotEmpty()) {
            Text("Recent Tasks", style = MaterialTheme.typography.titleMedium)
            recent.forEach { entry ->
                StationeryCard {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(entry.prompt, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = SkyDiveColors.Ink)
                            Text("${entry.status} • ${entry.mode} • ${entry.clocks.feedbackMs.coerceAtLeast(entry.clocks.dispatchMs)}ms", fontSize = 11.sp, color = SkyDiveColors.SoftInk)
                        }
                        CapsuleGhostButton("Replay", onClick = { app.agentController.runPrompt(entry.prompt) })
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
    }
}
