package com.ikykalok.skydive.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.NearMe
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
 * SkyDive v1.0.3 Warm Stationery Home Screen (DESIGN.md Light Theme ONLY):
 * - ALL 4 modes (Drive, Auto, Guide, Dry-run) + Live Mode live cleanly HERE (never cluttering Top HUD!).
 * - Every Home arrow (Submit Arrow ->, Pointer Glide Preview Arrow, Quick Example Chevrons ->,
 *   and History Replay Chevrons ->) is wired to an active, instant action!
 * - True Hands-Free Start flow: starts MediaProjection cleanly FIRST, then continuous mic + gliding arrow!
 */
@Composable
fun HomeScreen(
    app: SkyDiveApplication,
    onOpenSettings: () -> Unit,
    onStartSession: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val uiState by app.agentController.uiState.collectAsState()
    val settings by app.agentController.settings.collectAsState()
    val voiceState by app.agentController.voiceController.state.collectAsState()
    val updateState by app.appUpdater.state.collectAsState()
    val brainVerify by app.agentController.brainVerify.collectAsState()

    var apiKeyInput by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var connecting by remember { mutableStateOf(false) }
    var connectResult by remember { mutableStateOf<DetectionResult?>(null) }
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

        // Connected API Quick-Verify & Change-Key Card OR 1-Box Connect Card
        if (settings.apiConnected) {
            StationeryCard(borderColor = SkyDiveColors.Hairline) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("✓ Connected: ${settings.providerDisplayName}", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = SkyDiveColors.AccentTeal)
                        Text("${settings.modelId} • ${if (settings.modelSupportsVision) "Vision + SoM" else "Accessibility Fast"} • ${settings.lastLatencyMs}ms", style = MaterialTheme.typography.bodySmall)
                    }
                    CapsuleGhostButton("Change Key", onClick = { app.agentController.disconnectApi() })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CapsuleGhostButton(
                        text = if (brainVerify.checking) "Testing Brain…" else "Verify AI Brain",
                        enabled = !brainVerify.checking,
                        onClick = { app.agentController.verifyAiBrain() }
                    )
                }
                if (brainVerify.message.isNotBlank()) {
                    Text(
                        text = brainVerify.message,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (brainVerify.ok == true) SkyDiveColors.AccentTeal else if (brainVerify.ok == false) SkyDiveColors.ErrorCrimson else SkyDiveColors.SoftInk
                    )
                }
            }
        } else {
            StationeryCard(borderColor = SkyDiveColors.AccentTeal) {
                Text("Connect Any AI API", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Paste any key (Gemini, NVIDIA, Anthropic, OpenAI, DeepSeek, xAI, OpenRouter, Groq & more). Local servers are in Settings.",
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

        // Missing-Permissions-Only Banner
        if (!axOk || !overlayOk) {
            StationeryCard(containerColor = SkyDiveColors.Blush.copy(alpha = 0.45f)) {
                Text("Quick permissions needed", style = MaterialTheme.typography.titleMedium)
                if (!axOk) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Accessibility Control (taps, typing & search)", fontSize = 12.5.sp, color = SkyDiveColors.Ink, modifier = Modifier.weight(1f))
                        CapsuleGhostButton("Fix", onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } })
                    }
                }
                if (!overlayOk) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Floating Pill HUD & Gliding Arrow", fontSize = 12.5.sp, color = SkyDiveColors.Ink, modifier = Modifier.weight(1f))
                        CapsuleGhostButton("Fix", onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))) } })
                    }
                }
            }
        }

        // Center Hero Start / Stop + Task Bar with Working Submit Arrow (->) & Pointer Arrow Test
        StationeryCard {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            voiceState.transcribing -> "Understanding speech…"
                            voiceState.listening -> voiceState.partialTranscript.ifBlank { "Hands-Free Listening…" }
                            uiState.isRunning || TopHudOverlayService.isRunning -> uiState.statusText
                            else -> "Ready • ${uiState.activeMode.title}${if (settings.liveModeEnabled) " + Live" else ""}"
                        },
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = if (settings.apiConnected) "${settings.providerDisplayName} • ${settings.modelId} • ${if (settings.ultraFastAccessibilityMode) "Ultra-Fast AX" else settings.speedProfile.label}"
                        else "Connect any AI key above to unlock full tasks",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                // Interactive Navigation Arrow Preview Button — works immediately!
                IconButton(onClick = {
                    if (!overlayOk) {
                        runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))) }
                    } else {
                        app.agentController.demoPointerGlide()
                    }
                }) {
                    Icon(Icons.Default.NearMe, contentDescription = "Test Floating Arrow", tint = SkyDiveColors.AccentTeal)
                }
                WaveformBars(active = voiceState.listening || uiState.phase == HudPhase.ACTING, rms = voiceState.rmsLevel)
            }

            val active = uiState.sessionActive || uiState.isRunning || voiceState.listening || TopHudOverlayService.isRunning
            CapsulePrimaryButton(
                text = if (active) "Stop SkyDive" else "Start SkyDive (Floating Mic)",
                containerColor = if (active) SkyDiveColors.ErrorCrimson else SkyDiveColors.AccentTeal,
                onClick = {
                    if (active) {
                        app.agentController.stopActiveRun()
                        TopHudOverlayService.stop(context)
                    } else {
                        if (!overlayOk) {
                            runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))) }
                            return@CapsulePrimaryButton
                        }
                        if (!axOk) {
                            runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                            return@CapsulePrimaryButton
                        }
                        onStartSession()
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            // Ask / Type Bar with ALWAYS-VISIBLE clickable Submit Arrow (->) + Mic Button!
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = taskText,
                    onValueChange = { taskText = it },
                    label = { Text("Ask in Hindi, Hinglish or English…") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                FilledIconButton(
                    onClick = {
                        val query = taskText.trim()
                        if (query.isNotEmpty()) {
                            taskText = ""
                            app.agentController.runPrompt(query)
                        } else {
                            app.agentController.startVoiceListening()
                        }
                    },
                    shape = CircleShape,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = if (taskText.isNotBlank()) SkyDiveColors.AccentTeal else SkyDiveColors.SurfaceBand,
                        contentColor = if (taskText.isNotBlank()) SkyDiveColors.White else SkyDiveColors.AccentTeal
                    ),
                    modifier = Modifier.size(44.dp)
                ) {
                    Icon(
                        imageVector = if (taskText.isNotBlank()) Icons.AutoMirrored.Filled.ArrowForward else Icons.Default.Mic,
                        contentDescription = if (taskText.isNotBlank()) "Run task" else "Speak"
                    )
                }
            }
        }

        // Inline Live Task Progress, Multi-Step Checklist & Answer Card
        if (uiState.streamingResponse.isNotBlank() || uiState.errorText != null || uiState.recentSteps.isNotEmpty() || uiState.tasks.isNotEmpty()) {
            StationeryCard(
                containerColor = if (uiState.errorText != null) SkyDiveColors.Blush else SkyDiveColors.PaperElevated,
                borderColor = if (uiState.errorText != null) SkyDiveColors.ErrorCrimson else SkyDiveColors.Hairline
            ) {
                if (uiState.errorText != null) {
                    Text(uiState.errorText!!, color = SkyDiveColors.ErrorCrimson, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                } else {
                    if (uiState.streamingResponse.isNotBlank()) Text(uiState.streamingResponse, color = SkyDiveColors.Ink, fontSize = 13.5.sp)
                    uiState.tasks.forEach { t ->
                        val badge = when (t.status) {
                            "done" -> "✓"
                            "active" -> "▶"
                            else -> "○"
                        }
                        Text("$badge ${t.title}", color = if (t.status == "active") SkyDiveColors.AccentTeal else SkyDiveColors.CardSoftInk, fontSize = 12.sp, fontWeight = if (t.status == "active") FontWeight.SemiBold else FontWeight.Normal)
                    }
                    uiState.recentSteps.takeLast(5).forEach { step -> Text("• $step", color = SkyDiveColors.CardSoftInk, fontSize = 12.sp) }
                }
            }
        }

        // Unified 1-Tap 4-Mode Switcher (Strictly inside Main App — ZERO clutter on Top HUD!)
        Text("Mode", style = MaterialTheme.typography.titleMedium)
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

        // 1-Tap Hands-Free Live Mode Card right on Home
        StationeryCard(containerColor = if (settings.liveModeEnabled) SkyDiveColors.CardActive else SkyDiveColors.PaperElevated) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Live Hands-Free Mode", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = SkyDiveColors.Ink)
                    Text("Continuous mic + live screen stream across ALL providers. Speak anytime without tapping Mic.", fontSize = 11.5.sp, color = SkyDiveColors.SoftInk)
                }
                Switch(
                    checked = settings.liveModeEnabled,
                    onCheckedChange = { app.agentController.setLiveMode(it) },
                    colors = SwitchDefaults.colors(checkedThumbColor = SkyDiveColors.White, checkedTrackColor = SkyDiveColors.AccentTeal)
                )
            }
        }

        // Try a Multi-Step Example (every arrow chevron runs immediately!)
        val quickExamples = listOf(
            "YouTube kholo aur Total Gaming search karo",
            "Chrome open karo, naya tab kholo aur weather search karo",
            "Open Settings and check Wi-Fi status"
        )
        Text("Try Multi-Step Tasks", style = MaterialTheme.typography.titleMedium)
        StationeryCard {
            quickExamples.forEach { sample ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { app.agentController.runPrompt(sample) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(sample, fontSize = 12.5.sp, color = SkyDiveColors.Ink, modifier = Modifier.weight(1f).padding(end = 8.dp))
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Run example", tint = SkyDiveColors.AccentTeal, modifier = Modifier.size(18.dp))
                }
            }
        }

        // Recent Tasks with active Arrow trigger
        val recent = remember(uiState.isRunning) { app.historyStore.list().take(3) }
        if (recent.isNotEmpty()) {
            Text("Recent Tasks", style = MaterialTheme.typography.titleMedium)
            recent.forEach { entry ->
                StationeryCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { app.agentController.runPrompt(entry.prompt) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(entry.prompt, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = SkyDiveColors.Ink)
                            Text("${entry.status} • ${entry.mode} • ${entry.clocks.feedbackMs.coerceAtLeast(entry.clocks.dispatchMs)}ms", fontSize = 11.sp, color = SkyDiveColors.SoftInk)
                        }
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Replay task", tint = SkyDiveColors.AccentTeal, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
    }
}
