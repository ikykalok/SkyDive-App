package com.ikykalok.skydive.ui.screens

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ikykalok.skydive.SkyDiveApplication
import com.ikykalok.skydive.core.agent.HudPhase
import com.ikykalok.skydive.core.config.ExecutionMode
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
 * Clean, welcoming SkyDive Main Dashboard (DESIGN.md Light Theme).
 */
@Composable
fun HomeScreen(
    app: SkyDiveApplication,
    onOpenSettings: () -> Unit,
    onRequestScreenCapture: () -> Unit
) {
    val context = LocalContext.current
    val uiState by app.agentController.uiState.collectAsState()
    val settings by app.agentController.settings.collectAsState()
    val voiceState by app.agentController.voiceController.state.collectAsState()
    val updateState by app.appUpdater.state.collectAsState()
    val scope = rememberCoroutineScope()
    var taskText by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SkyDiveColors.PaperBg)
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header: Wordmark + Active Provider Pill + Settings Gear
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("SkyDive", style = MaterialTheme.typography.displayLarge)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusPill(
                    label = settings.plannerSpec.substringBefore(':').ifBlank { settings.providerId },
                    ok = true,
                    onClick = onOpenSettings
                )
                IconButton(onClick = onOpenSettings) {
                    Icon(Icons.Default.Settings, contentDescription = "Settings", tint = SkyDiveColors.Ink)
                }
            }
        }

        // Seamless In-App Update Banner (zero uninstall required!)
        when (val upd = updateState) {
            is UpdateState.Available -> {
                StationeryCard(containerColor = SkyDiveColors.CardActive, borderColor = SkyDiveColors.AccentTeal) {
                    Text("Update Available: ${upd.release.title}", style = MaterialTheme.typography.titleMedium, color = SkyDiveColors.AccentTeal)
                    if (upd.release.notes.isNotBlank()) {
                        Text(upd.release.notes.lines().take(4).joinToString("\n"), style = MaterialTheme.typography.bodySmall, color = SkyDiveColors.Ink)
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
                    LinearProgressIndicator(
                        progress = { upd.progress },
                        modifier = Modifier.fillMaxWidth(),
                        color = SkyDiveColors.AccentTeal
                    )
                }
            }
            else -> {}
        }

        // Live Readiness Strip
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            StatusPill(
                label = "Accessibility",
                ok = SkyDiveAccessibilityService.instance != null,
                onClick = onOpenSettings
            )
            StatusPill(
                label = "Top HUD",
                ok = Settings.canDrawOverlays(context),
                onClick = onOpenSettings
            )
        }

        // Center Hero Start / Stop + Waveform + Quick Task Input
        StationeryCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (uiState.isRunning || voiceState.listening) uiState.statusText else "Ready to listen",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = if (settings.privateModeEnabled) "Private: ${settings.privateAppLabel.ifBlank { settings.privateAppPackage }}" else "Whole screen • ${uiState.activeMode.title}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                WaveformBars(active = voiceState.listening || uiState.phase == HudPhase.ACTING, rms = voiceState.rmsLevel)
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val active = uiState.isRunning || voiceState.listening
                CapsulePrimaryButton(
                    text = if (active) "Stop" else "Start Listening",
                    containerColor = if (active) SkyDiveColors.ErrorCrimson else SkyDiveColors.AccentTeal,
                    onClick = {
                        if (active) {
                            app.agentController.stopActiveRun()
                        } else {
                            if (settings.topHudEnabled) TopHudOverlayService.start(context)
                            onRequestScreenCapture()
                            app.agentController.startVoiceListening()
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }

            OutlinedTextField(
                value = taskText,
                onValueChange = { taskText = it },
                label = { Text("Or type a task…") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (taskText.isNotBlank()) {
                CapsulePrimaryButton(
                    text = "Run Task",
                    onClick = {
                        if (settings.topHudEnabled) TopHudOverlayService.start(context)
                        app.agentController.runPrompt(taskText)
                        taskText = ""
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // Inline Response Card (streams text responses clearly!)
        if (uiState.streamingResponse.isNotBlank() || uiState.errorText != null || uiState.recentSteps.isNotEmpty()) {
            StationeryCard(
                containerColor = if (uiState.errorText != null) SkyDiveColors.Blush else SkyDiveColors.PaperElevated,
                borderColor = if (uiState.errorText != null) SkyDiveColors.ErrorCrimson else SkyDiveColors.Hairline
            ) {
                if (uiState.errorText != null) {
                    Text(uiState.errorText!!, color = SkyDiveColors.ErrorCrimson, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                } else {
                    if (uiState.streamingResponse.isNotBlank()) {
                        Text(uiState.streamingResponse, color = SkyDiveColors.Ink, fontSize = 13.5.sp)
                    }
                    uiState.recentSteps.takeLast(4).forEach { step ->
                        Text("• $step", color = SkyDiveColors.CardSoftInk, fontSize = 12.sp)
                    }
                }
            }
        }

        // 4 Execution Modes
        Text("Execution Mode", style = MaterialTheme.typography.titleMedium)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ModeSelectorCard(
                    title = ExecutionMode.BACKGROUND.title,
                    description = ExecutionMode.BACKGROUND.shortDescription,
                    selected = uiState.activeMode == ExecutionMode.BACKGROUND,
                    onClick = { app.agentController.setMode(ExecutionMode.BACKGROUND) },
                    modifier = Modifier.weight(1f)
                )
                ModeSelectorCard(
                    title = ExecutionMode.DRY_RUN.title,
                    description = ExecutionMode.DRY_RUN.shortDescription,
                    selected = uiState.activeMode == ExecutionMode.DRY_RUN,
                    onClick = { app.agentController.setMode(ExecutionMode.DRY_RUN) },
                    modifier = Modifier.weight(1f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ModeSelectorCard(
                    title = ExecutionMode.DRIVE.title,
                    description = if (settings.driveAllowed) ExecutionMode.DRIVE.shortDescription else "Enable in Settings > Modes",
                    selected = uiState.activeMode == ExecutionMode.DRIVE,
                    enabled = settings.driveAllowed,
                    onClick = { app.agentController.setMode(ExecutionMode.DRIVE) },
                    modifier = Modifier.weight(1f)
                )
                ModeSelectorCard(
                    title = ExecutionMode.GUIDE.title,
                    description = ExecutionMode.GUIDE.shortDescription,
                    selected = uiState.activeMode == ExecutionMode.GUIDE,
                    onClick = { app.agentController.setMode(ExecutionMode.GUIDE) },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Quick Commands Strip
        Text("Quick Commands", style = MaterialTheme.typography.titleMedium)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("Scroll down", "Open Calculator", "Go back").forEach { cmd ->
                CapsuleGhostButton(
                    text = cmd,
                    onClick = {
                        if (settings.topHudEnabled) TopHudOverlayService.start(context)
                        app.agentController.runPrompt(cmd)
                    }
                )
            }
        }

        // Recent Command Replay & Latency Pill
        val recentHistory = remember(uiState.isRunning) { app.historyStore.list().take(3) }
        if (recentHistory.isNotEmpty()) {
            Text("Recent Replay", style = MaterialTheme.typography.titleMedium)
            recentHistory.forEach { entry ->
                StationeryCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(entry.prompt, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = SkyDiveColors.Ink)
                            val ms = if (entry.providerSpec == "local:instant") "${entry.clocks.dispatchMs}ms instant"
                            else "${entry.clocks.feedbackMs}ms • ${entry.mode}"
                            Text(ms, fontSize = 11.sp, color = SkyDiveColors.SoftInk)
                        }
                        CapsuleGhostButton("Replay", onClick = {
                            if (settings.topHudEnabled) TopHudOverlayService.start(context)
                            app.agentController.runPrompt(entry.prompt)
                        })
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
    }
}
