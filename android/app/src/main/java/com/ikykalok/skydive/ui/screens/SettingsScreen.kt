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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ikykalok.skydive.BuildConfig
import com.ikykalok.skydive.SkyDiveApplication
import com.ikykalok.skydive.core.config.ControlPacing
import com.ikykalok.skydive.core.config.ExecutionMode
import com.ikykalok.skydive.core.config.VoiceMacro
import com.ikykalok.skydive.core.providers.ApiAutoDetector
import com.ikykalok.skydive.core.providers.DetectionResult
import com.ikykalok.skydive.core.storage.CrashLogger
import com.ikykalok.skydive.core.update.UpdateState
import com.ikykalok.skydive.platform.doctor.DoctorCheck
import com.ikykalok.skydive.platform.doctor.SkyDiveDoctor
import com.ikykalok.skydive.ui.components.CapsuleGhostButton
import com.ikykalok.skydive.ui.components.CapsulePrimaryButton
import com.ikykalok.skydive.ui.components.StationeryCard
import com.ikykalok.skydive.ui.components.StatusPill
import com.ikykalok.skydive.ui.theme.SkyDiveColors
import kotlinx.coroutines.launch

/**
 * Clean 7-Card Organized Settings (SkyDive v1.0.1 — DESIGN.md Warm Light Theme).
 */
@Composable
fun SettingsScreen(
    app: SkyDiveApplication,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val settings by app.agentController.settings.collectAsState()
    val updateState by app.appUpdater.state.collectAsState()

    var apiKeyInput by remember { mutableStateOf("") }
    var showAdvancedLocal by remember { mutableStateOf(false) }
    var localBaseUrl by remember { mutableStateOf("http://127.0.0.1:31415/v1") }
    var connecting by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<DetectionResult?>(null) }
    var doctorResults by remember { mutableStateOf<List<DoctorCheck>>(emptyList()) }
    var crashText by remember { mutableStateOf(CrashLogger.readLast(context)) }
    var newMacroPhrase by remember { mutableStateOf("") }
    var newMacroAction by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SkyDiveColors.PaperBg)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = SkyDiveColors.Ink)
            }
            Text("Settings", style = MaterialTheme.typography.headlineMedium)
        }

        // 1. API Connection (1-Box Universal Connect + collapsed Local Server drawer)
        StationeryCard {
            Text("1. API Connection", style = MaterialTheme.typography.titleMedium)
            if (settings.apiConnected) {
                Text(
                    "✓ Connected to ${settings.providerDisplayName} • ${settings.modelId} (${settings.lastLatencyMs}ms)",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SkyDiveColors.AccentTeal
                )
            }
            OutlinedTextField(
                value = apiKeyInput,
                onValueChange = { apiKeyInput = it; testResult = null },
                label = { Text("Paste any API key") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            CapsulePrimaryButton(
                text = if (connecting) "Connecting…" else "Connect",
                enabled = !connecting && (apiKeyInput.isNotBlank() || showAdvancedLocal),
                onClick = {
                    connecting = true
                    scope.launch {
                        val url = if (showAdvancedLocal) localBaseUrl else ""
                        val res = ApiAutoDetector.detectAndTest(app.agentController.llmClient.httpClient, apiKeyInput, url)
                        testResult = res
                        connecting = false
                        if (res.ok) {
                            if (apiKeyInput.isNotBlank()) app.keyStore.saveApiKey(res.providerId, apiKeyInput.trim())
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
                                    availableModels = res.availableModels
                                )
                            }
                            apiKeyInput = ""
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
            testResult?.let { res ->
                Text(res.summaryBadge(), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (res.ok) SkyDiveColors.AccentTeal else SkyDiveColors.ErrorCrimson)
            }
            TextButton(onClick = { showAdvancedLocal = !showAdvancedLocal }) {
                Text(if (showAdvancedLocal) "Hide local server options" else "Advanced: Connect a local server (FreeLLMAPI / Ollama)")
            }
            if (showAdvancedLocal) {
                OutlinedTextField(value = localBaseUrl, onValueChange = { localBaseUrl = it }, label = { Text("Local Server URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CapsuleGhostButton("FreeLLMAPI", onClick = { localBaseUrl = "http://127.0.0.1:31415/v1" })
                    CapsuleGhostButton("Ollama", onClick = { localBaseUrl = "http://127.0.0.1:11434/v1" })
                }
            }
        }

        // 2. Pointer & Actions
        StationeryCard {
            Text("2. Pointer & Actions", style = MaterialTheme.typography.titleMedium)
            SettingSwitchRow("Show Animated Navigation Arrow", "Glides visibly to every button before tapping.", settings.showPointerArrow) { c ->
                app.agentController.updateSettings { it.copy(showPointerArrow = c) }
            }
            SettingSwitchRow("Repeat-Action Loop Guard", "Breaks stuck loops automatically if screen doesn't change.", settings.loopGuardEnabled) { c ->
                app.agentController.updateSettings { it.copy(loopGuardEnabled = c) }
            }
            SettingSwitchRow("Instant Local Commands (<25ms)", "Scroll, back, home, open app, tap #N without API calls.", settings.instantCommandsEnabled) { c ->
                app.agentController.updateSettings { it.copy(instantCommandsEnabled = c) }
            }
            Text("Control Pacing: ${settings.pacing.label}", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ControlPacing.entries.forEach { p ->
                    CapsuleGhostButton(p.name.lowercase().replaceFirstChar { it.uppercase() }, onClick = { app.agentController.updateSettings { it.copy(pacing = p) } })
                }
            }
            Text("Default Mode: ${settings.defaultMode.title}", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ExecutionMode.entries.forEach { m ->
                    CapsuleGhostButton(m.title, onClick = { app.agentController.setMode(m) })
                }
            }
        }

        // 3. Voice & Language
        StationeryCard {
            Text("3. Voice & Language", style = MaterialTheme.typography.titleMedium)
            SettingSwitchRow("Spoken Replies", "Read answers aloud via Android Text-to-Speech.", settings.spokenReplies) { c ->
                app.agentController.updateSettings { it.copy(spokenReplies = c) }
            }
            SettingSwitchRow("Auto-Mute Mic in Settings", "OpenSky privacy: pauses mic when editing Settings.", settings.autoMuteInSettings) { c ->
                app.agentController.updateSettings { it.copy(autoMuteInSettings = c) }
            }
            SettingSwitchRow("Volume Down x2 Kill Switch", "Double-press Volume Down within 1s to abort immediately.", settings.volumeKillSwitchEnabled) { c ->
                app.agentController.updateSettings { it.copy(volumeKillSwitchEnabled = c) }
            }
            Text("Language: ${settings.sttLanguage}", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("auto", "en", "hi", "hi-Latn", "es").forEach { code ->
                    CapsuleGhostButton(code, onClick = { app.agentController.updateSettings { it.copy(sttLanguage = code) } })
                }
            }
        }

        // 4. Safety & Privacy
        StationeryCard {
            Text("4. Safety & Privacy", style = MaterialTheme.typography.titleMedium)
            Text("Payments, logins, OTPs & signatures ALWAYS ask — even in 15+ languages.", fontSize = 12.sp, color = SkyDiveColors.AccentTeal, fontWeight = FontWeight.Medium)
            SettingSwitchRow("Ask before sending messages/emails", null, settings.confirmSend) { c -> app.agentController.updateSettings { it.copy(confirmSend = c) } }
            SettingSwitchRow("Ask before deleting / Don't Save", null, settings.confirmDelete) { c -> app.agentController.updateSettings { it.copy(confirmDelete = c) } }
            SettingSwitchRow("Ask before uninstall / reset", null, settings.confirmCloseOrUninstall) { c -> app.agentController.updateSettings { it.copy(confirmCloseOrUninstall = c) } }
            SettingSwitchRow("Hide passwords & password managers", "Blacks out password fields & manager apps before capture.", settings.hidePasswordsAndManagers) { c -> app.agentController.updateSettings { it.copy(hidePasswordsAndManagers = c) } }
            SettingSwitchRow("Private Single-App Mode", "Restrict SkyDive to one chosen app package.", settings.privateModeEnabled) { c -> app.agentController.updateSettings { it.copy(privateModeEnabled = c) } }
            if (settings.privateModeEnabled) {
                OutlinedTextField(value = settings.privateAppPackage, onValueChange = { pkg -> app.agentController.updateSettings { it.copy(privateAppPackage = pkg.trim()) } }, label = { Text("Allowed package (e.g. com.android.chrome)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        }

        // 5. Workflows & Macros
        StationeryCard {
            Text("5. Workflows & Macros", style = MaterialTheme.typography.titleMedium)
            settings.savedWorkflows.forEach { wf ->
                Text("Workflow: \"${wf.triggerPhrase}\" (${wf.steps.size} steps with expect checks)", fontSize = 12.sp, color = SkyDiveColors.Ink)
            }
            settings.voiceMacros.forEach { m ->
                Text("Macro: \"${m.phrase}\" → ${m.instruction}", fontSize = 12.sp, color = SkyDiveColors.SoftInk)
            }
            OutlinedTextField(value = newMacroPhrase, onValueChange = { newMacroPhrase = it }, label = { Text("New phrase") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = newMacroAction, onValueChange = { newMacroAction = it }, label = { Text("Action") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            CapsuleGhostButton("Add Macro", onClick = {
                if (newMacroPhrase.isNotBlank() && newMacroAction.isNotBlank()) {
                    app.agentController.updateSettings { it.copy(voiceMacros = it.voiceMacros + VoiceMacro(newMacroPhrase.trim(), newMacroAction.trim())) }
                    newMacroPhrase = ""; newMacroAction = ""
                }
            })
        }

        // 6. Permissions & Diagnostics (with Crash Log Viewer!)
        StationeryCard {
            Text("6. Permissions & Diagnostics", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CapsuleGhostButton("Accessibility", onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } })
                CapsuleGhostButton("Overlay", onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))) } })
                CapsulePrimaryButton("Self-Check", onClick = {
                    doctorResults = SkyDiveDoctor.run(context, settings, app.keyStore)
                    crashText = CrashLogger.readLast(context)
                })
            }
            doctorResults.forEach { chk ->
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    StatusPill(chk.name, chk.ok)
                    Text(chk.detail, fontSize = 11.5.sp, color = SkyDiveColors.CardSoftInk)
                }
            }
            if (crashText.isNotBlank()) {
                Text("Last Saved Crash Log (scrubbed):", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = SkyDiveColors.ErrorCrimson)
                Text(crashText.take(400), fontSize = 10.5.sp, color = SkyDiveColors.SoftInk)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CapsuleGhostButton("Copy Log", onClick = { clipboard.setText(AnnotatedString(crashText)) })
                    CapsuleGhostButton("Clear", onClick = { CrashLogger.clear(context); crashText = "" })
                }
            }
        }

        // 7. Updates & About
        StationeryCard {
            Text("7. Updates & About", style = MaterialTheme.typography.titleMedium)
            Text("SkyDive v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE}) • ${BuildConfig.APPLICATION_ID}", style = MaterialTheme.typography.bodySmall)
            Text("Signed with our permanent release keystore — future updates install directly over this app with zero uninstall.", fontSize = 11.5.sp, color = SkyDiveColors.SoftInk)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CapsulePrimaryButton("Check for Updates", onClick = { scope.launch { app.appUpdater.checkForUpdates() } })
                if (updateState is UpdateState.Available) {
                    val rel = (updateState as UpdateState.Available).release
                    CapsuleGhostButton("Install ${rel.tag}", onClick = { scope.launch { app.appUpdater.downloadAndInstall(rel) } })
                }
            }
            when (val st = updateState) {
                is UpdateState.Checking -> Text("Checking GitHub Releases…", fontSize = 12.sp, color = SkyDiveColors.SoftInk)
                is UpdateState.UpToDate -> Text("You are on the latest version (v${st.currentVersion}).", fontSize = 12.sp, color = SkyDiveColors.AccentTeal)
                is UpdateState.Available -> Text("New release available: ${st.release.title}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = SkyDiveColors.AccentTeal)
                is UpdateState.Error -> Text(st.message, fontSize = 12.sp, color = SkyDiveColors.ErrorCrimson)
                else -> {}
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SettingSwitchRow(title: String, subtitle: String?, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = SkyDiveColors.Ink)
            if (!subtitle.isNullOrBlank()) Text(subtitle, fontSize = 11.5.sp, color = SkyDiveColors.SoftInk)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedThumbColor = SkyDiveColors.White, checkedTrackColor = SkyDiveColors.AccentTeal)
        )
    }
}
